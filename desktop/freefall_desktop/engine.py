"""Async bridge connecting Freefall's Python brain to the Windows desktop GUI."""

from __future__ import annotations

import asyncio
import sys
import threading
import time
from contextlib import aclosing
from pathlib import Path
from typing import Callable

from freefall import __version__
from freefall.act.backend import make_input_backend
from freefall.act.executor import Executor
from freefall.audio import VoicePipeline, make_stt, mic_chunks
from freefall.audio.early import early_enabled
from freefall.audio.stt import missing_key
from freefall.audio.voice import TranscriptionFailed, VoiceDecisionFailed
from freefall.brain import Brain, BrainConfig, timing_table
from freefall.capture.backends import make_backend
from freefall.capture.capturer import Capturer
from freefall.capture.displays import cursor_position, list_displays, pick_display
from freefall.capture.gate import ChangeGate
from freefall.capture.ring import FrameRing
from freefall.cli import _ping, _vendor_has_key, watch_user_input
from freefall.clock import SessionClock
from freefall.commands import describe_command
from freefall.config import Config, load_config, split_spec
from freefall.decide import get_decider
from freefall.providers import _http as freefall_http
from freefall.providers import get_provider
from freefall.providers._http import aclose_all
import httpx
from freefall.safety import KillSwitch, SafetyGate
from freefall.tasks import TaskStore
from freefall.telemetry import Telemetry

from .local_fast import try_run_local
from .offline_voice import OfflineWhisperVoice, OfflineWindowsVoice
from .vault import DesktopSettings, DesktopVault, PROVIDERS


class GuiPrinter:
    def __init__(self, clock: SessionClock, emit: Callable[[str], None]) -> None:
        self.clock = clock
        self._emit = emit

    def __call__(self, text: str) -> None:
        self._emit(f"[{self.clock.now():7.3f}] {text}")

    def raw(self, text: str) -> None:
        self._emit(text)


_HTTP_PATCHED = False


def _ensure_resilient_http() -> None:
    """Increase connect timeout for slow DNS and prefer IPv4 on non-loopback HTTPS."""
    global _HTTP_PATCHED
    if _HTTP_PATCHED:
        return
    _HTTP_PATCHED = True
    freefall_http.DEFAULT_TIMEOUT = httpx.Timeout(connect=25.0, read=60.0, write=30.0, pool=10.0)
    orig_client = freefall_http.client

    def desktop_client(base_url: str = "") -> httpx.AsyncClient:
        loop = asyncio.get_running_loop()
        entry = freefall_http._clients.get(base_url)
        if entry is None or entry[0] is not loop or entry[1].is_closed:
            host = httpx.URL(base_url).host if base_url else None
            is_local = freefall_http._is_loopback(host)
            transport = None if is_local else httpx.AsyncHTTPTransport(local_address="0.0.0.0")
            c = httpx.AsyncClient(
                timeout=freefall_http.timeout_for(base_url),
                headers={"user-agent": freefall_http.USER_AGENT},
                trust_env=not is_local,
                transport=transport,
            )
            freefall_http._clients[base_url] = (loop, c)
            return c
        return orig_client(base_url)

    freefall_http.client = desktop_client
    for mod_name in (
        "freefall.audio.stt",
        "freefall.decide.gemini_decisions",
        "freefall.decide.nemotron",
        "freefall.decide.openai_decisions",
    ):
        mod = sys.modules.get(mod_name)
        if mod is not None and hasattr(mod, "client"):
            setattr(mod, "client", desktop_client)


class DesktopEngine:
    def __init__(
        self,
        vault: DesktopVault,
        on_log: Callable[[str], None],
        on_status: Callable[[str, str], None],
        on_reply: Callable[[str], None],
        on_confirm: Callable[[str, Callable[[bool], None]], None],
        on_finished: Callable[[], None],
    ) -> None:
        self.vault = vault
        self.on_log = on_log
        self.on_status = on_status
        self.on_reply = on_reply
        self.on_confirm = on_confirm
        self.on_finished = on_finished

        self._lock = threading.Lock()
        self._running = False
        self._loop: asyncio.AbstractEventLoop | None = None
        self._killswitch: KillSwitch | None = None
        self._main_task: asyncio.Task | None = None
        self._confirm_guard_until = 0.0
        self._offline_voice = OfflineWindowsVoice()
        self._whisper_voice = OfflineWhisperVoice()
        self._whisper_voice.warm_up_async()

    @property
    def is_running(self) -> bool:
        with self._lock:
            return self._running

    def _build_config(self, settings: DesktopSettings) -> Config:
        _ensure_resilient_http()
        self.vault.apply_to_env()
        overrides = {
            "provider": settings.provider_spec(),
            "decider": settings.decider_spec,
            "stt": settings.stt_spec,
            "stt_language": settings.stt_language,
            "max_turns": settings.max_turns,
        }
        cfg = load_config(None, overrides)
        if settings.provider_id == "ollama" and settings.ollama_base_url.strip():
            cfg.base_urls["ollama"] = settings.ollama_base_url.strip()
        return cfg

    def test_connection(self, settings: DesktopSettings, done: Callable[[bool, str], None]) -> None:
        def worker() -> None:
            try:
                if settings.provider_id == "offline":
                    done(True, "Offline Fast ready (no internet or API key required)")
                    return
                cfg = self._build_config(settings)
                spec = cfg.provider
                if split_spec(spec)[0] == "fake":
                    done(True, "Offline Demo ready (no key required)")
                    return
                ok, msg = asyncio.run(_ping(spec, cfg))
                done(ok, self.vault.redact(f"{spec}: {msg}"))
            except Exception as exc:
                done(False, self.vault.redact(str(exc)))

        threading.Thread(target=worker, daemon=True).start()

    def build_diagnostics(self, settings: DesktopSettings) -> str:
        self.vault.apply_to_env()
        lines = [f"Free-Friday Desktop {__version__}", ""]
        try:
            displays = list_displays()
            lines.append("Displays:")
            for d in displays:
                tag = " (main)" if d.is_main else ""
                lines.append(f"  id {d.display_id}{tag}: {d.width_pt:.0f}x{d.height_pt:.0f} px @{d.scale:g}x")
            cx, cy = cursor_position()
            lines.append(f"  cursor: ({cx:.0f}, {cy:.0f})")
        except Exception as exc:
            lines.append(f"Displays: error ({exc})")

        lines.append("")
        try:
            import sounddevice as sd

            info = sd.query_devices(kind="input")
            lines.append(f"Microphone: ok ({info.get('name', 'default input')})")
        except Exception as exc:
            lines.append(f"Microphone: unavailable ({exc})")

        lines.append("")
        lines.append("Provider API Keys (values never shown):")
        for p in PROVIDERS:
            if not p.requires_key:
                continue
            lines.append(f"  {p.name:<20} {self.vault.key_source(p.id)}")

        lines.append("")
        lines.append(f"Active provider: {settings.provider_spec()}")
        lines.append(f"Voice STT:       {settings.stt_spec}")
        lines.append(f"Safety decider:  {settings.decider_spec}")
        lines.append(f"Data folder:     {Path.home() / '.freefall'}")
        whisper_cache = Path.home() / ".cache" / "huggingface" / "hub" / "models--Systran--faster-whisper-base.en"
        lines.append(f"Offline Whisper: {'cached (base.en)' if whisper_cache.is_dir() else 'will download on first use'}")
        return "\n".join(lines)

    def start_run(self, settings: DesktopSettings, task_text: str | None, voice: bool) -> bool:
        with self._lock:
            if self._running:
                return False
            self._running = True

        threading.Thread(
            target=self._run_thread,
            args=(settings, (task_text or "").strip(), voice),
            daemon=True,
        ).start()
        return True

    def stop(self) -> None:
        self._offline_voice.stop()
        self._whisper_voice.stop()
        with self._lock:
            loop = self._loop
            ks = self._killswitch
            task = self._main_task
        if ks is not None:
            ks.trigger("Stopped by user")
        if loop is not None and task is not None:
            loop.call_soon_threadsafe(task.cancel)

    def _run_thread(self, settings: DesktopSettings, task_text: str, voice: bool) -> None:
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        with self._lock:
            self._loop = loop
        try:
            loop.run_until_complete(self._run_async(settings, task_text, voice))
        except asyncio.CancelledError:
            self.on_status("idle", "Stopped")
            self.on_log("[stopped]")
        except Exception as exc:
            msg = self.vault.redact(str(exc))
            self.on_status("error", msg[:70])
            self.on_log(f"[error] {msg}")
        finally:
            try:
                loop.run_until_complete(aclose_all())
            except Exception:
                pass
            loop.close()
            with self._lock:
                self._loop = None
                self._killswitch = None
                self._main_task = None
                self._running = False
            self.on_finished()

    async def _run_async(self, settings: DesktopSettings, task_text: str, voice: bool) -> None:
        with self._lock:
            self._main_task = asyncio.current_task()

        cfg = self._build_config(settings)
        live = settings.live_mode
        if live and split_spec(cfg.provider)[0] == "fake":
            self.on_status("error", "Offline Demo runs in Dry-Run only")
            self.on_log("Offline Demo is scripted and runs in Dry-Run only. Select Offline Fast or a real provider for Live mode.")
            return

        clock = SessionClock()

        def emit_log(msg: str) -> None:
            clean = self.vault.redact(msg)
            self.on_log(clean)
            if "say: " in clean:
                idx = clean.find("say: ")
                self.on_reply(clean[idx + 5 :].strip().strip('"'))

        out = GuiPrinter(clock, emit_log)
        loop = asyncio.get_running_loop()

        # 1. Capture voice first if requested (supports Offline Whisper & Windows Speech with zero internet)
        prompt_text = task_text
        if voice:
            self.on_status("listening", "Preparing microphone...")
            if settings.stt_spec == "whisper-offline":
                out("voice: microphone -> Offline Whisper base.en (no internet)")
                spoken = await asyncio.to_thread(
                    self._whisper_voice.listen_once,
                    lambda msg: self.on_status("listening", msg),
                )
                if not spoken:
                    out("voice: no speech detected")
                    self.on_status("idle", "No command heard")
                    return
                out(f"voice heard: {spoken!r}")
                prompt_text = spoken
            elif settings.stt_spec == "windows-offline":
                out("voice: microphone -> Windows Command Voice (no internet)")
                spoken = await asyncio.to_thread(self._offline_voice.listen_once)
                if not spoken:
                    out("voice: no command matched")
                    self.on_status("idle", "No command heard")
                    return
                out(f"voice heard: {spoken!r}")
                prompt_text = spoken
            else:
                decider_spec = cfg.decider if _vendor_has_key(cfg, cfg.decider) else "local"
                decider_v = get_decider(decider_spec, cfg)
                prompt_text = await self._listen_voice_standalone(cfg, decider_v, out)
                if not prompt_text:
                    self.on_status("idle", "No command heard")
                    return

        if not prompt_text:
            self.on_status("error", "Enter a task or use Speak")
            return

        # 2. Fast offline local execution (<50ms, zero internet, zero LLM delay)
        def ask_local_confirm(reason: str) -> bool:
            ev = threading.Event()
            ans = [False]
            self._confirm_guard_until = float("inf")
            self.on_status("confirm", reason)

            def resolve(ok: bool) -> None:
                self._confirm_guard_until = time.monotonic() + 0.65
                ans[0] = ok
                ev.set()

            self.on_confirm(reason, resolve)
            ev.wait(timeout=60)
            return ans[0]

        local_res = await asyncio.to_thread(
            try_run_local,
            prompt_text,
            dry_run=not live,
            confirm_risky=settings.confirm_risky,
            ask_confirm=ask_local_confirm,
            log=out,
            allow_partial_web_select=(settings.provider_id in {"offline", "fake"}),
        )
        if local_res.handled:
            self.on_reply(local_res.summary)
            self.on_status("done" if local_res.ok else "idle", local_res.summary[:70])
            return

        if settings.provider_id == "offline":
            msg = (
                "Offline Fast did not match that phrase. Try: 'open Notepad', "
                "'open Notepad and type hello', 'scroll down', 'volume up', 'minimize', 'switch app', "
                "or switch AI Provider to Gemini / OpenRouter."
            )
            out(msg)
            self.on_reply(msg)
            self.on_status("idle", "Try an offline command")
            return

        tele = Telemetry(cfg.runs_dir, clock)
        mode_str = "LIVE" if live else "dry-run (nothing injected)"
        out(f"freefall {__version__} | mode={mode_str} | session {tele.session_id}")

        provider = get_provider(cfg.provider, cfg)
        decider_spec = cfg.decider
        if not _vendor_has_key(cfg, decider_spec):
            out(f"decider {decider_spec}: key missing, using offline 'local' decider")
            decider_spec = "local"
        decider = get_decider(decider_spec, cfg)
        out(f"provider={provider.name} decider={getattr(decider, 'name', decider_spec)}")

        display = pick_display(cfg.display)
        backend = make_backend("auto", cfg.exclude_bundle_ids)
        killswitch = KillSwitch()
        with self._lock:
            self._killswitch = killswitch

        exec_backend = make_input_backend(live)
        executor = Executor(exec_backend, clock, killswitch, live=live)

        def capture_lost() -> None:
            killswitch.trigger("screen capture failed")
            loop.call_soon_threadsafe(executor.release_all)

        ring = FrameRing(cfg.ring_size)
        capturer = Capturer(
            backend,
            display,
            clock,
            ring,
            fps=cfg.fps,
            max_edge=cfg.max_edge,
            jpeg_quality=cfg.jpeg_quality,
            gate=ChangeGate(cfg.change_threshold, cfg.heartbeat_s),
            on_capture_lost=capture_lost,
        )
        out(f"capture: {backend.name} display {display.display_id} {display.width_pt:.0f}x{display.height_pt:.0f} px")
        capturer.start()

        async def gui_confirm(cmd, verdict) -> bool:
            reason = verdict.reason or "Confirmation required"
            prompt = f"{describe_command(cmd)}\n({reason})"
            self._confirm_guard_until = float("inf")
            self.on_status("confirm", f"Confirm: {describe_command(cmd)}")
            fut: asyncio.Future[bool] = loop.create_future()

            def resolve(allowed: bool) -> None:
                self._confirm_guard_until = time.monotonic() + 0.65
                if not fut.done():
                    loop.call_soon_threadsafe(fut.set_result, allowed)

            self.on_confirm(prompt, resolve)
            try:
                async with asyncio.timeout(60):
                    ok = await fut
            except TimeoutError:
                self._confirm_guard_until = time.monotonic() + 0.3
                ok = False
            self.on_status("acting" if live else "thinking", "Resuming..." if ok else "Cancelled")
            return ok

        gate = SafetyGate(
            decider,
            threshold=cfg.risk_threshold,
            timeout_s=cfg.risk_timeout_s,
            mode=cfg.risk_check,
            confirm=gui_confirm,
            live=live,
            confirmations=settings.confirm_risky,
            fast_path=cfg.risk_fast_path,
        )
        tasks = TaskStore(Path(cfg.data_dir) / "tasks.sqlite", session=tele.session_id)

        brain = Brain(
            provider=provider,
            decider=decider,
            ring=ring,
            executor=executor,
            gate=gate,
            clock=clock,
            telemetry=tele,
            tasks=tasks,
            killswitch=killswitch,
            printer=out,
            cursor=cursor_position,
            config=BrainConfig(
                max_turns=settings.max_turns,
                max_seconds=cfg.max_seconds,
                max_tokens=cfg.max_tokens,
                frames_per_turn=cfg.frames_per_turn,
                app_response_timeout_s=cfg.app_response_timeout_s,
                coordinate_space=cfg.coordinate_space,
                language=cfg.stt_language,
                dry_run=not live,
                show_events=True,
            ),
        )

        monitor = None
        if sys.platform == "win32":
            from freefall.act.interrupt import UserInputMonitor

            raw_user_input = watch_user_input(brain, executor, loop)

            def guarded_user_input(kind, keycode=None, at=None):
                if time.monotonic() <= self._confirm_guard_until:
                    return
                raw_user_input(kind, keycode, at)

            monitor = UserInputMonitor(
                killswitch,
                on_user_input=guarded_user_input if live else None,
                on_kill=lambda: loop.call_soon_threadsafe(
                    lambda: (out("KILL SWITCH: Esc x2, stopping"), self.on_status("idle", "Esc x2 stopped"))
                ),
            ).start()
            brain.user_idle = monitor.idle_for
            if monitor.error:
                out(f"warning: {monitor.error}")
                if live:
                    monitor.stop()
                    capturer.stop()
                    tasks.close()
                    tele.close()
                    self.on_status("error", "Live requires input hooks")
                    return
            else:
                out("input tap on: Esc twice within 1 s stops everything")

        try:
            request = tasks.add(prompt_text, activate=True)
            brain.note_task_id = request.id
            self.on_status("thinking", f"Running: {prompt_text[:45]}")
            out(f"task: {prompt_text}")
            result = await brain.run(prompt_text)

            if result.status == "done" and (record := tasks.get(request.id)) and record.status != "done":
                tasks.done(request.id)

            summary = result.summary or result.error or result.status
            out(f"result: {result.status} after {result.turns} turn(s), {result.commands} command(s): {summary}")
            out(timing_table(result.timings))
            if result.summary:
                self.on_reply(result.summary)
            self.on_status("done" if result.status in {"done", "asked"} else "error", summary[:70])
        finally:
            executor.release_all()
            capturer.stop()
            if monitor:
                monitor.stop()
            tasks.close()
            tele.close()

    async def _listen_voice_standalone(self, cfg: Config, decider, out: GuiPrinter) -> str | None:
        if split_spec(cfg.stt)[0] == "off":
            raise RuntimeError("Voice STT is set to Off. Select Windows Offline Speech, Gemini, or OpenAI STT.")
        stt = make_stt(cfg.stt, cfg)
        if missing_key(stt):
            vendor = split_spec(stt.name)[0]
            raise RuntimeError(f"Missing API key for voice STT ({vendor}). Add it or switch to Windows Offline Speech.")

        first: asyncio.Future[str] = asyncio.get_running_loop().create_future()

        def on_intent(text: str) -> None:
            out(f"voice intent: {text!r}")
            if not first.done():
                first.set_result(text)

        def on_final(text: str) -> None:
            out(f"voice final: {text!r}")

        pipe = VoicePipeline(
            stt,
            decider,
            partial_every_s=cfg.partial_every_s,
            on_intent=on_intent,
            on_final=on_final,
            early=early_enabled(cfg),
        )
        out(f"voice: microphone -> VAD -> {stt.name}")

        async def pump() -> None:
            warned = False
            async with aclosing(mic_chunks()) as stream:
                async for chunk in stream:
                    await pipe.feed(chunk)
                    if not warned and not first.done() and pipe.stt_failures:
                        out(f"speech-to-text note: {pipe.stt_failures[-1]} (still listening)")
                        warned = True

        voice_task = asyncio.create_task(pump())
        try:
            return await first
        except TranscriptionFailed as exc:
            raise RuntimeError(f"Speech-to-text failed: {exc}") from exc
        except VoiceDecisionFailed as exc:
            raise RuntimeError("Could not determine if speech was directed at Freefall") from exc
        finally:
            voice_task.cancel()
