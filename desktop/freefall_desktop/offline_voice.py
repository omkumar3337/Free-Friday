"""Offline Windows Speech engines (zero internet required):
1. OfflineWhisperVoice: local faster-whisper (tiny.en) + sounddevice VAD (accurate).
2. OfflineWindowsVoice: Windows SAPI command-only fallback (no dictation gibberish).
"""

from __future__ import annotations

import os
import subprocess
import threading
import time
from typing import Callable

import numpy as np
import sounddevice as sd

_PS_COMMAND_ONLY = r"""
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Speech
$rec = New-Object System.Speech.Recognition.SpeechRecognitionEngine([System.Globalization.CultureInfo]::new('en-US'))

$commands = @(
    'open notepad', 'open calculator', 'open chrome', 'open edge', 'open paint',
    'open settings', 'open explorer', 'open downloads', 'open documents',
    'open task manager', 'open youtube', 'open google', 'open github',
    'scroll down', 'scroll up', 'scroll down a bit', 'scroll up a bit',
    'again', 'a little more', 'page down', 'page up',
    'click', 'double click', 'right click',
    'next tab', 'previous tab', 'zoom in', 'zoom out',
    'go back', 'undo', 'copy', 'paste', 'select all', 'save',
    'switch app', 'minimize', 'maximize', 'show desktop',
    'close tab', 'close window',
    'volume up', 'volume down', 'mute', 'pause', 'next track', 'previous track'
)
$choices = New-Object System.Speech.Recognition.Choices($commands)
$cmdGrammar = New-Object System.Speech.Recognition.Grammar((New-Object System.Speech.Recognition.GrammarBuilder($choices)))
$cmdGrammar.Name = 'FreefallCommands'
$rec.LoadGrammar($cmdGrammar)
$rec.InitialSilenceTimeout = [TimeSpan]::FromSeconds(7)
$rec.BabbleTimeout = [TimeSpan]::FromSeconds(3)
$rec.EndSilenceTimeout = [TimeSpan]::FromMilliseconds(500)
$rec.SetInputToDefaultAudioDevice()

$result = $rec.Recognize([TimeSpan]::FromSeconds(8))
$rec.Dispose()
if ($null -ne $result -and $result.Confidence -ge 0.55 -and $result.Text) {
    [Console]::Out.WriteLine($result.Text.Trim())
}
"""


class OfflineWindowsVoice:
    """Command-only Windows SAPI recognizer (zero downloads, zero internet)."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._proc: subprocess.Popen[str] | None = None

    def listen_once(self) -> str:
        flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        proc = subprocess.Popen(
            ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", _PS_COMMAND_ONLY],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            creationflags=flags,
        )
        with self._lock:
            self._proc = proc
        try:
            out, err = proc.communicate(timeout=12)
        finally:
            with self._lock:
                if self._proc is proc:
                    self._proc = None

        if proc.returncode != 0 and err.strip():
            raise RuntimeError(err.strip().splitlines()[-1])
        return out.strip()

    def stop(self) -> None:
        with self._lock:
            proc = self._proc
        if proc is not None and proc.poll() is None:
            proc.terminate()


class OfflineWhisperVoice:
    """Accurate offline speech-to-text using cached faster-whisper (tiny.en) on CPU."""

    def __init__(self) -> None:
        self._model = None
        self._model_lock = threading.Lock()
        self._stop_event = threading.Event()

    def _get_model(self):
        with self._model_lock:
            if self._model is not None:
                return self._model
            os.environ.setdefault("HF_HUB_DISABLE_SYMLINKS_WARNING", "1")
            from faster_whisper import WhisperModel

            for model_name in ("base.en", "tiny.en"):
                try:
                    self._model = WhisperModel(
                        model_name,
                        device="cpu",
                        compute_type="int8",
                        cpu_threads=4,
                        local_files_only=True,
                    )
                    return self._model
                except Exception:
                    continue
            self._model = WhisperModel(
                "base.en",
                device="cpu",
                compute_type="int8",
                cpu_threads=4,
                local_files_only=False,
            )
            return self._model

    def warm_up_async(self) -> None:
        threading.Thread(target=lambda: self._safe_warm(), daemon=True).start()

    def _safe_warm(self) -> None:
        try:
            self._get_model()
        except Exception:
            pass

    def listen_once(self, on_status: Callable[[str], None] | None = None) -> str:
        self._stop_event.clear()
        model = self._get_model()
        if on_status:
            on_status("Listening on microphone...")

        from freefall.audio.vad import EnergyVAD

        vad = EnergyVAD(
            rate=16000,
            margin_db=8.0,
            min_db=-54.0,
            start_ms=90,
            hangover_ms=700,
            max_utterance_s=10.0,
            noise_db=-62.0,
        )
        sample_rate = 16000
        block_size = 480  # 30 ms PCM16 chunks
        pcm_utterance: bytes | None = None
        all_pcm = bytearray()
        start_t = time.monotonic()

        with sd.RawInputStream(samplerate=sample_rate, channels=1, dtype="int16", blocksize=block_size) as stream:
            while not self._stop_event.is_set():
                raw, _ = stream.read(block_size)
                chunk = bytes(raw)
                elapsed = time.monotonic() - start_t
                # Skip first 250 ms click/Bluetooth-SCO wake pop
                if elapsed < 0.25:
                    continue
                all_pcm.extend(chunk)
                for ev in vad.feed(chunk, emit_speech=False):
                    if ev.kind == "start" and on_status:
                        on_status("Hearing speech...")
                    elif ev.kind == "end":
                        pcm_utterance = ev.pcm
                        break
                if pcm_utterance is not None:
                    break
                if not vad._active and elapsed >= 7.5:
                    break
                if elapsed >= 10.5:
                    break

        if self._stop_event.is_set():
            return ""

        if pcm_utterance is None:
            if vad._active and len(vad._buf) > 3200:
                pcm_utterance = bytes(vad._buf)
            elif len(all_pcm) > 16000:
                # Fallback: check if mic captured quiet speech without triggering VAD end
                arr = np.frombuffer(bytes(all_pcm), dtype=np.int16).astype(np.float32) / 32768.0
                if float(np.max(np.abs(arr))) >= 0.008:
                    pcm_utterance = bytes(all_pcm)

        if not pcm_utterance:
            return ""

        if on_status:
            on_status("Transcribing offline...")

        audio = np.frombuffer(pcm_utterance, dtype=np.int16).astype(np.float32) / 32768.0
        peak = float(np.max(np.abs(audio)))
        if peak < 0.003:
            return ""
        if peak < 0.4:
            audio = np.clip(audio * min(12.0, 0.45 / peak), -1.0, 1.0)

        segments, _ = model.transcribe(
            audio,
            beam_size=1,
            best_of=1,
            temperature=0.0,
            vad_filter=True,
            repetition_penalty=1.2,
            no_repeat_ngram_size=3,
            no_speech_threshold=0.6,
            condition_on_previous_text=False,
            initial_prompt=(
                "Open Microsoft Edge, Chrome, Notepad, Calculator, "
                "go to YouTube and play songs, scroll down, scroll up, "
                "volume up, volume down, mute, minimize, maximize, close window."
            ),
        )
        text = " ".join(seg.text.strip() for seg in segments).strip()
        return text

    def stop(self) -> None:
        self._stop_event.set()
