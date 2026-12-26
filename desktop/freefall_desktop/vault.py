"""Windows DPAPI-encrypted BYOK API key storage and desktop preferences."""

from __future__ import annotations

import base64
import ctypes
import json
import os
from ctypes import wintypes
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Dict

DATA_DIR = Path.home() / ".freefall"
VAULT_FILE = DATA_DIR / "desktop-vault.dat"
SETTINGS_FILE = DATA_DIR / "desktop-settings.json"


class DATA_BLOB(ctypes.Structure):
    _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]


def _dpapi_protect(raw: bytes) -> bytes:
    if not raw:
        return b""
    crypt32 = ctypes.windll.crypt32
    kernel32 = ctypes.windll.kernel32
    in_buf = ctypes.create_string_buffer(raw, len(raw))
    in_blob = DATA_BLOB(len(raw), in_buf)
    out_blob = DATA_BLOB()
    if not crypt32.CryptProtectData(
        ctypes.byref(in_blob), "FreefallBYOK", None, None, None, 0x01, ctypes.byref(out_blob)
    ):
        raise OSError("Windows DPAPI CryptProtectData failed")
    try:
        return ctypes.string_at(out_blob.pbData, out_blob.cbData)
    finally:
        kernel32.LocalFree(out_blob.pbData)


def _dpapi_unprotect(enc: bytes) -> bytes:
    if not enc:
        return b""
    crypt32 = ctypes.windll.crypt32
    kernel32 = ctypes.windll.kernel32
    in_buf = ctypes.create_string_buffer(enc, len(enc))
    in_blob = DATA_BLOB(len(enc), in_buf)
    out_blob = DATA_BLOB()
    if not crypt32.CryptUnprotectData(
        ctypes.byref(in_blob), None, None, None, None, 0x01, ctypes.byref(out_blob)
    ):
        raise OSError("Windows DPAPI CryptUnprotectData failed")
    try:
        return ctypes.string_at(out_blob.pbData, out_blob.cbData)
    finally:
        kernel32.LocalFree(out_blob.pbData)


@dataclass(frozen=True)
class ProviderInfo:
    id: str
    name: str
    env_var: str
    default_model: str
    presets: tuple[str, ...]
    requires_key: bool = True


PROVIDERS: tuple[ProviderInfo, ...] = (
    ProviderInfo(
        id="offline",
        name="Offline Fast (No Internet)",
        env_var="",
        default_model="local-fast",
        presets=("local-fast",),
        requires_key=False,
    ),
    ProviderInfo(
        id="gemini",
        name="Google Gemini",
        env_var="GEMINI_API_KEY",
        default_model="gemini-3.1-flash-lite",
        presets=("gemini-3.1-flash-lite", "gemini-2.5-flash", "gemini-3-flash-preview", "gemini-3.5-flash"),
    ),
    ProviderInfo(
        id="openrouter",
        name="OpenRouter",
        env_var="OPENROUTER_API_KEY",
        default_model="nvidia/nemotron-3.5-super-vl:free",
        presets=(
            "nvidia/nemotron-3.5-super-vl:free",
            "anthropic/claude-haiku-5.5",
            "google/gemini-3.1-flash-lite",
            "google/gemini-2.5-flash",
        ),
    ),
    ProviderInfo(
        id="openai",
        name="OpenAI",
        env_var="OPENAI_API_KEY",
        default_model="gpt-6-luna",
        presets=("gpt-6-luna", "gpt-4o-mini"),
    ),
    ProviderInfo(
        id="anthropic",
        name="Anthropic Claude",
        env_var="ANTHROPIC_API_KEY",
        default_model="claude-haiku-5-5",
        presets=("claude-haiku-5-5", "claude-sonnet-4-20250514"),
    ),
    ProviderInfo(
        id="deepseek",
        name="DeepSeek",
        env_var="DEEPSEEK_API_KEY",
        default_model="deepseek-flash",
        presets=("deepseek-flash",),
    ),
    ProviderInfo(
        id="ollama",
        name="Ollama (Local)",
        env_var="OLLAMA_API_KEY",
        default_model="qwen3:1.7b",
        presets=("qwen3:1.7b", "qwen3-vl:4b", "llava:latest"),
        requires_key=False,
    ),
    ProviderInfo(
        id="fake",
        name="Offline Demo (No Key)",
        env_var="",
        default_model="demo",
        presets=("demo",),
        requires_key=False,
    ),
)

PROVIDER_BY_ID: Dict[str, ProviderInfo] = {p.id: p for p in PROVIDERS}

STT_OPTIONS: tuple[tuple[str, str], ...] = (
    ("Offline Whisper (Accurate, No Internet)", "whisper-offline"),
    ("Windows Command Voice (Fast, No Internet)", "windows-offline"),
    ("Gemini Audio", "gemini:gemini-3.1-flash-lite"),
    ("OpenAI Transcribe", "openai:gpt-4o-mini-transcribe"),
    ("DeepSeek ASR", "deepseek:asr"),
    ("Local Whisper Server", "whisper-local"),
    ("Voice Off", "off"),
)

DECIDER_OPTIONS: tuple[tuple[str, str], ...] = (
    ("Local (Offline)", "local"),
    ("Gemini Decisions", "gemini-decision:gemini-decision-2"),
    ("OpenAI Decisions", "openai:gpt-6-luna"),
)


@dataclass
class DesktopSettings:
    provider_id: str = "gemini"
    models: Dict[str, str] = field(
        default_factory=lambda: {p.id: p.default_model for p in PROVIDERS}
    )
    ollama_base_url: str = "http://localhost:11434/v1"
    stt_spec: str = "whisper-offline"
    decider_spec: str = "local"
    live_mode: bool = False
    confirm_risky: bool = True
    max_turns: int = 15
    stt_language: str = ""

    def provider_spec(self) -> str:
        info = PROVIDER_BY_ID.get(self.provider_id, PROVIDERS[0])
        model = (self.models.get(info.id) or info.default_model).strip()
        return f"{info.id}:{model}"


class DesktopVault:
    def __init__(self) -> None:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        self._keys: Dict[str, str] = self._load_keys()

    def _load_keys(self) -> Dict[str, str]:
        if not VAULT_FILE.exists():
            return {}
        try:
            raw = base64.b64decode(VAULT_FILE.read_bytes())
            plain = _dpapi_unprotect(raw)
            data = json.loads(plain.decode("utf-8"))
            if isinstance(data, dict):
                return {str(k): str(v) for k, v in data.items() if isinstance(v, str)}
        except Exception:
            pass
        return {}

    def _save_keys(self) -> None:
        plain = json.dumps(self._keys).encode("utf-8")
        enc = base64.b64encode(_dpapi_protect(plain))
        VAULT_FILE.write_bytes(enc)

    def get_key(self, provider_id: str) -> str:
        info = PROVIDER_BY_ID.get(provider_id)
        if not info or not info.env_var:
            return ""
        saved = self._keys.get(provider_id, "").strip()
        if saved:
            return saved
        return os.environ.get(info.env_var, "").strip()

    def key_source(self, provider_id: str) -> str:
        info = PROVIDER_BY_ID.get(provider_id)
        if not info or not info.env_var:
            return "not needed"
        if self._keys.get(provider_id, "").strip():
            return "encrypted vault"
        if os.environ.get(info.env_var, "").strip():
            return f"${info.env_var}"
        return "missing"

    def set_key(self, provider_id: str, key: str) -> None:
        clean = key.strip()
        if clean:
            self._keys[provider_id] = clean
        else:
            self._keys.pop(provider_id, None)
        self._save_keys()
        self.apply_to_env()

    def apply_to_env(self) -> None:
        for p in PROVIDERS:
            if not p.env_var:
                continue
            val = self._keys.get(p.id, "").strip()
            if val:
                os.environ[p.env_var] = val

    def redact(self, text: str) -> str:
        out = str(text)
        for p in PROVIDERS:
            k = self.get_key(p.id)
            if len(k) >= 6:
                out = out.replace(k, f"[REDACTED_{p.id.upper()}_KEY]")
        return out

    def load_settings(self) -> DesktopSettings:
        if not SETTINGS_FILE.exists():
            return DesktopSettings()
        try:
            raw = json.loads(SETTINGS_FILE.read_text(encoding="utf-8"))
            defaults = DesktopSettings()
            models = dict(defaults.models)
            if isinstance(raw.get("models"), dict):
                for k, v in raw["models"].items():
                    if isinstance(v, str) and v.strip():
                        models[str(k)] = v.strip()
            return DesktopSettings(
                provider_id=str(raw.get("provider_id", defaults.provider_id)),
                models=models,
                ollama_base_url=str(raw.get("ollama_base_url", defaults.ollama_base_url)),
                stt_spec=str(raw.get("stt_spec", defaults.stt_spec)),
                decider_spec=str(raw.get("decider_spec", defaults.decider_spec)),
                live_mode=bool(raw.get("live_mode", defaults.live_mode)),
                confirm_risky=bool(raw.get("confirm_risky", defaults.confirm_risky)),
                max_turns=max(3, min(30, int(raw.get("max_turns", defaults.max_turns)))),
                stt_language=str(raw.get("stt_language", defaults.stt_language)),
            )
        except Exception:
            return DesktopSettings()

    def save_settings(self, settings: DesktopSettings) -> None:
        SETTINGS_FILE.write_text(json.dumps(asdict(settings), indent=2), encoding="utf-8")
