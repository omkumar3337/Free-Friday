"""Automated unit and integration tests for Freefall Desktop."""

from __future__ import annotations

import sys
import threading
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "desktop"))
sys.path.insert(0, str(ROOT / "src"))

from freefall_desktop.engine import DesktopEngine
from freefall_desktop.local_fast import try_run_local
from freefall_desktop.offline_voice import OfflineWhisperVoice
from freefall_desktop.vault import (
    PROVIDER_BY_ID,
    DesktopSettings,
    DesktopVault,
    _dpapi_protect,
    _dpapi_unprotect,
)


def test_dpapi_roundtrip_and_redaction(tmp_path, monkeypatch):
    monkeypatch.setattr("freefall_desktop.vault.DATA_DIR", tmp_path)
    monkeypatch.setattr("freefall_desktop.vault.VAULT_FILE", tmp_path / "vault.dat")
    monkeypatch.setattr("freefall_desktop.vault.SETTINGS_FILE", tmp_path / "settings.json")

    raw = b"sk-test-secret-key-987654"
    enc = _dpapi_protect(raw)
    assert enc != raw
    assert _dpapi_unprotect(enc) == raw

    vault = DesktopVault()
    vault.set_key("gemini", "AIzaTestSecretKey12345")
    assert vault.get_key("gemini") == "AIzaTestSecretKey12345"
    assert vault.key_source("gemini") == "encrypted vault"
    assert "AIzaTestSecretKey12345" not in vault.redact("error using AIzaTestSecretKey12345")

    settings = DesktopSettings(provider_id="openrouter", live_mode=True, max_turns=18)
    vault.save_settings(settings)
    loaded = vault.load_settings()
    assert loaded.provider_id == "openrouter"
    assert loaded.live_mode is True
    assert loaded.max_turns == 18
    assert loaded.provider_spec() == "openrouter:nvidia/nemotron-3.5-super-vl:free"


def test_openrouter_has_free_vision_preset():
    assert "nvidia/nemotron-3.5-super-vl:free" in PROVIDER_BY_ID["openrouter"].presets


def test_local_fast_apps_sites_and_controls():
    cases = [
        ("open notepad", "Would open notepad"),
        ("Open Notepad.", "Would open Notepad"),
        ("Open Notepad, and type hello world.", "Would open Notepad and typed text"),
        ("open downloads", "Would open Downloads"),
        ("open youtube", "Would open YouTube"),
        ("Open Microsoft Edge. Go to Flipkart.", "Would open Flipkart"),
        ("Open Chrome, go to amazon.in", "Would open https://amazon.in"),
        ("Open Google and search for python tutorials", "Would search Google for 'python tutorials'"),
        ("Open chatgpt dot com", "Would open https://chatgpt.com"),
        ("scroll down", None),
        ("again", None),
        ("volume up!", "Would trigger Volume up"),
        ("minimize", "Minimized window"),
        ("copy", "Copied"),
    ]
    for phrase, expected in cases:
        logs: list[str] = []
        res = try_run_local(
            phrase,
            dry_run=True,
            confirm_risky=True,
            ask_confirm=lambda _p: True,
            log=logs.append,
        )
        assert res.handled, f"Expected local_fast to handle: {phrase!r}"
        assert res.ok
        if expected is not None:
            assert res.summary == expected


def test_local_fast_defers_first_video_selection_to_vision_ai():
    phrase = "Open Microsoft Edge, go to YouTube and play Tamil movie songs and select the first one."
    res_offline = try_run_local(
        phrase,
        dry_run=True,
        confirm_risky=True,
        ask_confirm=lambda _p: True,
        log=lambda _m: None,
        allow_partial_web_select=True,
    )
    assert res_offline.handled
    assert "Tamil movie songs" in res_offline.summary

    res_vision = try_run_local(
        phrase,
        dry_run=True,
        confirm_risky=True,
        ask_confirm=lambda _p: True,
        log=lambda _m: None,
        allow_partial_web_select=False,
    )
    assert not res_vision.handled


def test_local_fast_confirmation_cancellation():
    res = try_run_local(
        "close window",
        dry_run=False,
        confirm_risky=True,
        ask_confirm=lambda _p: False,
        log=lambda _m: None,
    )
    assert res.handled
    assert not res.ok
    assert "Cancelled" in res.summary


def test_offline_whisper_cache_loads():
    wv = OfflineWhisperVoice()
    model = wv._get_model()
    assert model is not None


def test_engine_offline_and_demo_and_diagnostics(tmp_path, monkeypatch):
    monkeypatch.setattr("freefall_desktop.vault.DATA_DIR", tmp_path)
    monkeypatch.setattr("freefall_desktop.vault.VAULT_FILE", tmp_path / "vault.dat")
    monkeypatch.setattr("freefall_desktop.vault.SETTINGS_FILE", tmp_path / "settings.json")

    v = DesktopVault()
    # 1. Offline Fast path
    s_off = DesktopSettings(provider_id="offline", live_mode=False)
    ev = threading.Event()
    statuses: list[tuple[str, str]] = []
    eng = DesktopEngine(v, lambda _m: None, lambda k, m: statuses.append((k, m)), lambda _r: None, lambda _p, cb: cb(False), ev.set)
    assert eng.start_run(s_off, "open notepad", voice=False)
    assert ev.wait(5)
    assert statuses[-1][0] == "done"

    # 2. Offline Demo (full Brain + Capturer + SafetyGate)
    s_demo = DesktopSettings(provider_id="fake", live_mode=False, max_turns=3)
    ev2 = threading.Event()
    statuses2: list[tuple[str, str]] = []
    eng2 = DesktopEngine(v, lambda _m: None, lambda k, m: statuses2.append((k, m)), lambda _r: None, lambda _p, cb: cb(False), ev2.set)
    assert eng2.start_run(s_demo, "show me a dry run", voice=False)
    assert ev2.wait(15)
    assert any(k == "done" for k, _ in statuses2)

    # 3. Diagnostics & ping
    diag = eng2.build_diagnostics(s_off)
    assert "Offline Whisper:" in diag
    ping_ev = threading.Event()
    ping_res: list[tuple[bool, str]] = []
    eng2.test_connection(s_off, lambda ok, msg: (ping_res.append((ok, msg)), ping_ev.set()))
    assert ping_ev.wait(5)
    assert ping_res[0][0] is True
