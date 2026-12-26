"""CustomTkinter Windows desktop UI + floating always-on-top companion pill."""

from __future__ import annotations

import tkinter as tk
from typing import Callable

import customtkinter as ctk

from .engine import DesktopEngine
from .vault import (
    DECIDER_OPTIONS,
    PROVIDER_BY_ID,
    PROVIDERS,
    STT_OPTIONS,
    DesktopSettings,
    DesktopVault,
)

STATUS_COLORS = {
    "idle": "#38BDF8",
    "listening": "#22C55E",
    "thinking": "#A855F7",
    "acting": "#3B82F6",
    "confirm": "#F59E0B",
    "done": "#10B981",
    "error": "#EF4444",
}


class FloatingMiniPill(ctk.CTkToplevel):
    """Draggable always-on-top mini bar for voice/stop control while working in other apps."""

    def __init__(
        self,
        master: ctk.CTk,
        on_speak: Callable[[], None],
        on_stop: Callable[[], None],
        on_show_main: Callable[[], None],
    ) -> None:
        super().__init__(master)
        self.overrideredirect(True)
        self.attributes("-topmost", True)
        self.configure(fg_color="#0F172A")
        self.geometry("+36+36")

        self._drag_x = 0
        self._drag_y = 0

        frame = ctk.CTkFrame(
            self,
            fg_color="#0F172A",
            border_color="#38BDF8",
            border_width=1,
            corner_radius=14,
        )
        frame.pack(fill="both", expand=True, padx=2, pady=2)

        self.dot = ctk.CTkLabel(frame, text="●", text_color="#38BDF8", font=ctk.CTkFont(size=14, weight="bold"))
        self.dot.pack(side="left", padx=(10, 4), pady=6)

        self.label = ctk.CTkLabel(
            frame,
            text="Free-Friday Ready",
            text_color="#F8FAFC",
            font=ctk.CTkFont(size=12, weight="bold"),
            width=155,
            anchor="w",
        )
        self.label.pack(side="left", padx=(0, 8), pady=6)

        self.speak_btn = ctk.CTkButton(
            frame,
            text="Speak",
            width=64,
            height=28,
            fg_color="#0284C7",
            hover_color="#0369A1",
            command=on_speak,
        )
        self.speak_btn.pack(side="left", padx=3, pady=6)

        self.stop_btn = ctk.CTkButton(
            frame,
            text="STOP",
            width=60,
            height=28,
            fg_color="#DC2626",
            hover_color="#B91C1C",
            command=on_stop,
        )
        self.stop_btn.pack(side="left", padx=3, pady=6)

        show_btn = ctk.CTkButton(
            frame,
            text="Open",
            width=54,
            height=28,
            fg_color="#1E293B",
            hover_color="#334155",
            command=on_show_main,
        )
        show_btn.pack(side="left", padx=(3, 10), pady=6)

        for widget in (frame, self.dot, self.label):
            widget.bind("<ButtonPress-1>", self._start_drag)
            widget.bind("<B1-Motion>", self._on_drag)

    def _start_drag(self, event: tk.Event) -> None:
        self._drag_x = event.x
        self._drag_y = event.y

    def _on_drag(self, event: tk.Event) -> None:
        x = self.winfo_x() + event.x - self._drag_x
        y = self.winfo_y() + event.y - self._drag_y
        self.geometry(f"+{x}+{y}")

    def update_state(self, kind: str, text: str, running: bool) -> None:
        color = STATUS_COLORS.get(kind, "#38BDF8")
        self.dot.configure(text_color=color)
        short = text if len(text) <= 24 else text[:21] + "..."
        self.label.configure(text=short)
        self.speak_btn.configure(state="disabled" if running else "normal")
        self.stop_btn.configure(state="normal" if running else "disabled")


class ConfirmDialog(ctk.CTkToplevel):
    """On-screen safety confirmation popup (Cancel / Allow)."""

    def __init__(self, master: ctk.CTk, prompt: str, resolve: Callable[[bool], None]) -> None:
        super().__init__(master)
        self.title("Free-Friday Safety Confirmation")
        self.attributes("-topmost", True)
        self.resizable(False, False)
        self.geometry("430x195")
        self.configure(fg_color="#0F172A")
        self._resolve = resolve
        self._done = False

        ctk.CTkLabel(
            self,
            text="Confirm Action",
            font=ctk.CTkFont(size=16, weight="bold"),
            text_color="#FBBF24",
        ).pack(anchor="w", padx=18, pady=(16, 6))

        ctk.CTkLabel(
            self,
            text=prompt,
            wraplength=390,
            justify="left",
            text_color="#E2E8F0",
            font=ctk.CTkFont(size=13),
        ).pack(anchor="w", padx=18, pady=(0, 16))

        btn_row = ctk.CTkFrame(self, fg_color="transparent")
        btn_row.pack(fill="x", padx=18, pady=(0, 16))

        ctk.CTkButton(
            btn_row,
            text="Cancel",
            fg_color="#475569",
            hover_color="#334155",
            command=lambda: self._finish(False),
        ).pack(side="left", expand=True, fill="x", padx=(0, 8))

        ctk.CTkButton(
            btn_row,
            text="Allow",
            fg_color="#F59E0B",
            hover_color="#D97706",
            text_color="#0F172A",
            font=ctk.CTkFont(weight="bold"),
            command=lambda: self._finish(True),
        ).pack(side="left", expand=True, fill="x")

        self.protocol("WM_DELETE_WINDOW", lambda: self._finish(False))
        self.lift()
        self.focus_force()

    def _finish(self, allowed: bool) -> None:
        if self._done:
            return
        self._done = True
        self._resolve(allowed)
        self.destroy()


class FreefallDesktopApp(ctk.CTk):
    def __init__(self) -> None:
        super().__init__()
        ctk.set_appearance_mode("dark")
        ctk.set_default_color_theme("blue")

        self.title("Free-Friday — Voice & Screen Agent (BYOK)")
        self.geometry("860x680")
        self.minsize(760, 580)
        self.configure(fg_color="#0B1120")

        self.vault = DesktopVault()
        self.vault.apply_to_env()
        self.settings: DesktopSettings = self.vault.load_settings()

        self.engine = DesktopEngine(
            vault=self.vault,
            on_log=lambda line: self.after(0, self._append_log, line),
            on_status=lambda kind, msg: self.after(0, self._set_status, kind, msg),
            on_reply=lambda text: self.after(0, self._set_reply, text),
            on_confirm=lambda prompt, res: self.after(0, self._show_confirm, prompt, res),
            on_finished=lambda: self.after(0, self._on_run_finished),
        )

        self.mini_pill: FloatingMiniPill | None = None
        self._show_key = False
        self._build_ui()
        self._sync_provider_fields()
        self._refresh_diagnostics()
        self.protocol("WM_DELETE_WINDOW", self._on_close)

    def _build_ui(self) -> None:
        # Header
        header = ctk.CTkFrame(self, fg_color="#131C31", corner_radius=12)
        header.pack(fill="x", padx=16, pady=(14, 10))

        left = ctk.CTkFrame(header, fg_color="transparent")
        left.pack(side="left", padx=14, pady=10)
        ctk.CTkLabel(
            left,
            text="Free-Friday",
            font=ctk.CTkFont(size=20, weight="bold"),
            text_color="#F8FAFC",
        ).pack(anchor="w")
        ctk.CTkLabel(
            left,
            text="Bring Your Own API Key • Windows Voice & Screen Agent (v0.3.0)",
            font=ctk.CTkFont(size=12),
            text_color="#94A3B8",
        ).pack(anchor="w")

        right = ctk.CTkFrame(header, fg_color="transparent")
        right.pack(side="right", padx=14, pady=10)

        self.status_dot = ctk.CTkLabel(right, text="●", text_color="#38BDF8", font=ctk.CTkFont(size=14))
        self.status_dot.pack(side="left", padx=(0, 6))
        self.status_label = ctk.CTkLabel(right, text="Ready", text_color="#E2E8F0", font=ctk.CTkFont(size=13, weight="bold"))
        self.status_label.pack(side="left", padx=(0, 12))

        self.pill_btn = ctk.CTkButton(
            right,
            text="Floating Mini-Bar",
            width=130,
            height=30,
            fg_color="#1E293B",
            hover_color="#334155",
            command=self._toggle_mini_pill,
        )
        self.pill_btn.pack(side="left")

        # Command & Mode Bar
        cmd_card = ctk.CTkFrame(self, fg_color="#131C31", corner_radius=12)
        cmd_card.pack(fill="x", padx=16, pady=(0, 10))

        row1 = ctk.CTkFrame(cmd_card, fg_color="transparent")
        row1.pack(fill="x", padx=14, pady=(12, 8))

        self.task_entry = ctk.CTkEntry(
            row1,
            placeholder_text='Ask Freefall to do anything (e.g. "open Notepad" or "open YouTube and play Doomsday trailer in Tamil")',
            height=38,
        )
        self.task_entry.pack(side="left", fill="x", expand=True, padx=(0, 8))
        self.task_entry.bind("<Return>", lambda _e: self._run_text())

        self.run_btn = ctk.CTkButton(row1, text="Run", width=84, height=38, command=self._run_text)
        self.run_btn.pack(side="left", padx=(0, 6))

        self.speak_btn = ctk.CTkButton(
            row1,
            text="Speak",
            width=88,
            height=38,
            fg_color="#0284C7",
            hover_color="#0369A1",
            command=self._run_voice,
        )
        self.speak_btn.pack(side="left", padx=(0, 6))

        self.stop_btn = ctk.CTkButton(
            row1,
            text="STOP",
            width=76,
            height=38,
            fg_color="#DC2626",
            hover_color="#B91C1C",
            state="disabled",
            command=self._stop_run,
        )
        self.stop_btn.pack(side="left")

        row2 = ctk.CTkFrame(cmd_card, fg_color="transparent")
        row2.pack(fill="x", padx=14, pady=(0, 10))

        self.mode_switch = ctk.CTkSegmentedButton(
            row2,
            values=["Dry-Run (Preview)", "Live (Act on PC)"],
            command=self._on_mode_changed,
        )
        self.mode_switch.set("Live (Act on PC)" if self.settings.live_mode else "Dry-Run (Preview)")
        self.mode_switch.pack(side="left", padx=(0, 14))

        self.confirm_var = tk.BooleanVar(value=self.settings.confirm_risky)
        ctk.CTkCheckBox(
            row2,
            text="Confirm risky actions (Esc x2 always stops)",
            variable=self.confirm_var,
            command=self._save_quick_flags,
        ).pack(side="left")

        # Quick task chips
        chips = ctk.CTkFrame(cmd_card, fg_color="transparent")
        chips.pack(fill="x", padx=14, pady=(0, 12))
        ctk.CTkLabel(chips, text="Try:", text_color="#94A3B8", font=ctk.CTkFont(size=12)).pack(side="left", padx=(0, 8))
        for label, prompt in (
            ("Open Notepad", "open Notepad"),
            ("Notepad + Type", "open Notepad and type hello from Freefall"),
            ("Scroll down", "scroll down"),
            ("Volume Up", "volume up"),
            ("Open YouTube", "open youtube"),
            ("YouTube Search", "open youtube and search doomsday trailer in tamil"),
        ):
            ctk.CTkButton(
                chips,
                text=label,
                height=26,
                fg_color="#1E293B",
                hover_color="#334155",
                font=ctk.CTkFont(size=11),
                command=lambda p=prompt: self._fill_task(p),
            ).pack(side="left", padx=(0, 6))

        # Tabs
        tabs = ctk.CTkTabview(self, fg_color="#131C31", corner_radius=12)
        tabs.pack(fill="both", expand=True, padx=16, pady=(0, 14))

        tab_console = tabs.add("Console & Replies")
        tab_keys = tabs.add("API Keys & Models (BYOK)")
        tab_doctor = tabs.add("Diagnostics")

        # --- Tab 1: Console & Replies ---
        self.reply_banner = ctk.CTkLabel(
            tab_console,
            text="Reply: Ready — enter a task or press Speak.",
            fg_color="#0F172A",
            corner_radius=8,
            padx=12,
            pady=8,
            anchor="w",
            justify="left",
            wraplength=760,
            text_color="#7DD3FC",
        )
        self.reply_banner.pack(fill="x", padx=8, pady=(6, 8))

        self.log_box = ctk.CTkTextbox(tab_console, font=ctk.CTkFont(family="Consolas", size=12), fg_color="#060A14")
        self.log_box.pack(fill="both", expand=True, padx=8, pady=(0, 8))
        self.log_box.configure(state="disabled")

        ctk.CTkButton(
            tab_console,
            text="Clear Log",
            width=96,
            height=28,
            fg_color="#1E293B",
            hover_color="#334155",
            command=self._clear_log,
        ).pack(anchor="e", padx=8, pady=(0, 6))

        # --- Tab 2: API Keys & Models (BYOK) ---
        keys_scroll = ctk.CTkScrollableFrame(tab_keys, fg_color="transparent")
        keys_scroll.pack(fill="both", expand=True, padx=6, pady=6)

        ctk.CTkLabel(
            keys_scroll,
            text="Every user provides their own API key. Keys are encrypted locally with Windows DPAPI and never sent anywhere except your selected AI provider.",
            wraplength=760,
            justify="left",
            text_color="#94A3B8",
        ).pack(anchor="w", pady=(0, 12))

        provider_names = [p.name for p in PROVIDERS]
        cur_p = PROVIDER_BY_ID.get(self.settings.provider_id, PROVIDERS[0])

        p_row = ctk.CTkFrame(keys_scroll, fg_color="transparent")
        p_row.pack(fill="x", pady=4)
        ctk.CTkLabel(p_row, text="AI Provider:", width=140, anchor="w").pack(side="left")
        self.provider_menu = ctk.CTkOptionMenu(
            p_row,
            values=provider_names,
            command=self._on_provider_selected,
            width=260,
        )
        self.provider_menu.set(cur_p.name)
        self.provider_menu.pack(side="left", padx=(0, 12))
        self.key_source_lbl = ctk.CTkLabel(p_row, text="", text_color="#38BDF8")
        self.key_source_lbl.pack(side="left")

        m_row = ctk.CTkFrame(keys_scroll, fg_color="transparent")
        m_row.pack(fill="x", pady=4)
        ctk.CTkLabel(m_row, text="Model ID:", width=140, anchor="w").pack(side="left")
        self.model_entry = ctk.CTkEntry(m_row, width=300)
        self.model_entry.pack(side="left", padx=(0, 8))
        self.preset_menu = ctk.CTkOptionMenu(m_row, values=list(cur_p.presets), command=self._on_preset_selected, width=220)
        self.preset_menu.pack(side="left")

        k_row = ctk.CTkFrame(keys_scroll, fg_color="transparent")
        k_row.pack(fill="x", pady=4)
        ctk.CTkLabel(k_row, text="API Key:", width=140, anchor="w").pack(side="left")
        self.key_entry = ctk.CTkEntry(k_row, width=380, show="*", placeholder_text="Paste your API key here")
        self.key_entry.pack(side="left", padx=(0, 8))
        self.eye_btn = ctk.CTkButton(k_row, text="Show", width=66, fg_color="#1E293B", command=self._toggle_show_key)
        self.eye_btn.pack(side="left")

        url_row = ctk.CTkFrame(keys_scroll, fg_color="transparent")
        url_row.pack(fill="x", pady=4)
        ctk.CTkLabel(url_row, text="Ollama URL:", width=140, anchor="w").pack(side="left")
        self.ollama_entry = ctk.CTkEntry(url_row, width=380)
        self.ollama_entry.insert(0, self.settings.ollama_base_url)
        self.ollama_entry.pack(side="left")

        stt_row = ctk.CTkFrame(keys_scroll, fg_color="transparent")
        stt_row.pack(fill="x", pady=4)
        ctk.CTkLabel(stt_row, text="Voice STT:", width=140, anchor="w").pack(side="left")
        self.stt_menu = ctk.CTkOptionMenu(stt_row, values=[x[0] for x in STT_OPTIONS], width=260)
        stt_name = next((n for n, s in STT_OPTIONS if s == self.settings.stt_spec), STT_OPTIONS[0][0])
        self.stt_menu.set(stt_name)
        self.stt_menu.pack(side="left")

        dec_row = ctk.CTkFrame(keys_scroll, fg_color="transparent")
        dec_row.pack(fill="x", pady=4)
        ctk.CTkLabel(dec_row, text="Safety Decider:", width=140, anchor="w").pack(side="left")
        self.decider_menu = ctk.CTkOptionMenu(dec_row, values=[x[0] for x in DECIDER_OPTIONS], width=260)
        dec_name = next((n for n, s in DECIDER_OPTIONS if s == self.settings.decider_spec), DECIDER_OPTIONS[0][0])
        self.decider_menu.set(dec_name)
        self.decider_menu.pack(side="left")

        turns_row = ctk.CTkFrame(keys_scroll, fg_color="transparent")
        turns_row.pack(fill="x", pady=4)
        ctk.CTkLabel(turns_row, text="Max Turns:", width=140, anchor="w").pack(side="left")
        self.turns_entry = ctk.CTkEntry(turns_row, width=80)
        self.turns_entry.insert(0, str(self.settings.max_turns))
        self.turns_entry.pack(side="left")

        btn_row = ctk.CTkFrame(keys_scroll, fg_color="transparent")
        btn_row.pack(fill="x", pady=(14, 6))
        ctk.CTkButton(btn_row, text="Save Settings & Key", command=self._save_key_settings).pack(side="left", padx=(0, 10))
        ctk.CTkButton(
            btn_row,
            text="Test Connection",
            fg_color="#1E293B",
            hover_color="#334155",
            command=self._test_connection,
        ).pack(side="left")

        self.test_status = ctk.CTkLabel(keys_scroll, text="", text_color="#38BDF8", wraplength=740, justify="left")
        self.test_status.pack(anchor="w", pady=(6, 0))

        # --- Tab 3: Diagnostics ---
        self.doctor_box = ctk.CTkTextbox(tab_doctor, font=ctk.CTkFont(family="Consolas", size=12), fg_color="#060A14")
        self.doctor_box.pack(fill="both", expand=True, padx=8, pady=(8, 8))
        ctk.CTkButton(tab_doctor, text="Refresh Diagnostics", command=self._refresh_diagnostics).pack(
            anchor="e", padx=8, pady=(0, 6)
        )

    def _fill_task(self, prompt: str) -> None:
        self.task_entry.delete(0, "end")
        self.task_entry.insert(0, prompt)

    def _on_mode_changed(self, value: str) -> None:
        self.settings.live_mode = value.startswith("Live")
        self.vault.save_settings(self.settings)

    def _save_quick_flags(self) -> None:
        self.settings.confirm_risky = bool(self.confirm_var.get())
        self.vault.save_settings(self.settings)

    def _on_provider_selected(self, name: str) -> None:
        info = next((p for p in PROVIDERS if p.name == name), PROVIDERS[0])
        self.settings.provider_id = info.id
        self._sync_provider_fields()

    def _on_preset_selected(self, model_id: str) -> None:
        self.model_entry.delete(0, "end")
        self.model_entry.insert(0, model_id)

    def _sync_provider_fields(self) -> None:
        info = PROVIDER_BY_ID.get(self.settings.provider_id, PROVIDERS[0])
        model = self.settings.models.get(info.id, info.default_model)
        self.model_entry.delete(0, "end")
        self.model_entry.insert(0, model)
        self.preset_menu.configure(values=list(info.presets))
        if model in info.presets:
            self.preset_menu.set(model)
        else:
            self.preset_menu.set(info.presets[0])

        self.key_entry.delete(0, "end")
        saved = self.vault.get_key(info.id)
        if saved:
            self.key_entry.insert(0, saved)
        self.key_entry.configure(state="normal" if info.requires_key or info.id == "ollama" else "disabled")
        self.key_source_lbl.configure(text=f"Key status: {self.vault.key_source(info.id)}")

    def _toggle_show_key(self) -> None:
        self._show_key = not self._show_key
        self.key_entry.configure(show="" if self._show_key else "*")
        self.eye_btn.configure(text="Hide" if self._show_key else "Show")

    def _collect_key_settings(self) -> DesktopSettings:
        info = PROVIDER_BY_ID.get(self.settings.provider_id, PROVIDERS[0])
        if info.requires_key or info.id == "ollama":
            self.vault.set_key(info.id, self.key_entry.get())
        model = self.model_entry.get().strip() or info.default_model
        self.settings.models[info.id] = model
        self.settings.ollama_base_url = self.ollama_entry.get().strip() or "http://localhost:11434/v1"
        self.settings.stt_spec = next((s for n, s in STT_OPTIONS if n == self.stt_menu.get()), "gemini:gemini-3.1-flash-lite")
        self.settings.decider_spec = next((s for n, s in DECIDER_OPTIONS if n == self.decider_menu.get()), "local")
        try:
            self.settings.max_turns = max(3, min(30, int(self.turns_entry.get().strip())))
        except ValueError:
            self.settings.max_turns = 15
        self.settings.live_mode = self.mode_switch.get().startswith("Live")
        self.settings.confirm_risky = bool(self.confirm_var.get())
        self.vault.save_settings(self.settings)
        self.key_source_lbl.configure(text=f"Key status: {self.vault.key_source(info.id)}")
        return self.settings

    def _save_key_settings(self) -> None:
        s = self._collect_key_settings()
        self.test_status.configure(text=f"Saved encrypted settings ({s.provider_spec()}).", text_color="#10B981")
        self._refresh_diagnostics()

    def _test_connection(self) -> None:
        s = self._collect_key_settings()
        self.test_status.configure(text="Testing connection...", text_color="#38BDF8")

        def done(ok: bool, msg: str) -> None:
            self.after(
                0,
                lambda: self.test_status.configure(
                    text=msg,
                    text_color="#10B981" if ok else "#EF4444",
                ),
            )

        self.engine.test_connection(s, done)

    def _run_text(self) -> None:
        task = self.task_entry.get().strip()
        if not task:
            self._set_status("error", "Enter a task first")
            return
        s = self._collect_key_settings()
        if self.engine.start_run(s, task, voice=False):
            self._set_running_ui(True)

    def _run_voice(self) -> None:
        s = self._collect_key_settings()
        if self.engine.start_run(s, None, voice=True):
            self._set_running_ui(True)

    def _stop_run(self) -> None:
        self.engine.stop()

    def _set_running_ui(self, running: bool) -> None:
        self.run_btn.configure(state="disabled" if running else "normal")
        self.speak_btn.configure(state="disabled" if running else "normal")
        self.stop_btn.configure(state="normal" if running else "disabled")
        if self.mini_pill is not None:
            self.mini_pill.update_state("thinking" if running else "idle", self.status_label.cget("text"), running)

    def _on_run_finished(self) -> None:
        self._set_running_ui(False)

    def _set_status(self, kind: str, msg: str) -> None:
        self.status_dot.configure(text_color=STATUS_COLORS.get(kind, "#38BDF8"))
        self.status_label.configure(text=msg if len(msg) <= 44 else msg[:41] + "...")
        if self.mini_pill is not None:
            self.mini_pill.update_state(kind, msg, self.engine.is_running)

    def _set_reply(self, text: str) -> None:
        self.reply_banner.configure(text=f"Reply: {text}")

    def _append_log(self, line: str) -> None:
        self.log_box.configure(state="normal")
        self.log_box.insert("end", line + "\n")
        self.log_box.see("end")
        self.log_box.configure(state="disabled")

    def _clear_log(self) -> None:
        self.log_box.configure(state="normal")
        self.log_box.delete("1.0", "end")
        self.log_box.configure(state="disabled")

    def _show_confirm(self, prompt: str, resolve: Callable[[bool], None]) -> None:
        ConfirmDialog(self, prompt, resolve)

    def _refresh_diagnostics(self) -> None:
        report = self.engine.build_diagnostics(self.settings)
        self.doctor_box.configure(state="normal")
        self.doctor_box.delete("1.0", "end")
        self.doctor_box.insert("1.0", report)
        self.doctor_box.configure(state="disabled")

    def _toggle_mini_pill(self) -> None:
        if self.mini_pill is not None:
            self.mini_pill.destroy()
            self.mini_pill = None
            self.pill_btn.configure(text="Floating Mini-Bar")
            return
        self.mini_pill = FloatingMiniPill(
            self,
            on_speak=self._run_voice,
            on_stop=self._stop_run,
            on_show_main=lambda: (self.deiconify(), self.lift()),
        )
        self.mini_pill.update_state("idle", self.status_label.cget("text"), self.engine.is_running)
        self.pill_btn.configure(text="Hide Mini-Bar")

    def _on_close(self) -> None:
        self.engine.stop()
        self.destroy()


def main() -> None:
    app = FreefallDesktopApp()
    app.mainloop()
