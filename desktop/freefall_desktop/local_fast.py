"""Ultra-fast (<50ms) local Windows action engine that runs without internet or LLM calls."""

from __future__ import annotations

import os
import re
import subprocess
import time
import urllib.parse
import webbrowser
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from freefall import instant as ff_instant
from freefall.act.events import HeldState, OSEvent, plan_events
from freefall.act.keys import parse_combo
from freefall.act.mapping import Mapping
from freefall.act.windows import WindowsBackend
from freefall.capture.displays import cursor_position, pick_display
from freefall.commands import parse_line as parse_cmd_line

_POLITE = re.compile(r"^(?:please\s+|hey\s+freefall[,\s]+|freefall[,\s]+|can you\s+|could you\s+)+", re.I)
_PLEASE_END = re.compile(r"\s+please[.!]*$", re.I)
_OPEN_AND_TYPE = re.compile(r"^open\s+([a-z0-9 ._-]{1,40}?)[,.\s]+(?:and\s+|then\s+)?type\s+(.+)$", re.I)
_BROWSER_PREFIX = re.compile(
    r"^(?:open\s+(?:microsoft\s+edge|edge|google\s+chrome|chrome|firefox|brave)[.,;\s]*(?:(?:and|then)\s+)?)+",
    re.I,
)
_YT_SEARCH = re.compile(
    r"^(?:(?:open|go\s+to)\s+youtube[.,;\s]+(?:(?:and|then)\s+)?(?:search(?:\s+for)?|play)|(?:search|play)\s+youtube\s+(?:for\s+)?)(.+)$",
    re.I,
)
_GOOGLE_SEARCH = re.compile(
    r"^(?:(?:open|go\s+to)\s+google[.,;\s]+(?:(?:and|then)\s+)?search(?:\s+for)?|search(?:\s+google)?(?:\s+for)?)\s+(.+?)(?:\s+on\s+google)?$",
    re.I,
)
_YT_OPEN_ONLY = re.compile(r"^(?:open|go\s+to)\s+youtube$", re.I)
_TRAILING_SELECT = re.compile(r"[.,;\s]+(?:and\s+)?(?:select|click|play|open)\s+(?:the\s+)?first\s+(?:one|video|result).*$", re.I)
_SEARCH_ON_YT = re.compile(r"^(?:search|play)\s+(.+?)\s+(?:on|in)\s+youtube$", re.I)
_OPEN_RE = re.compile(r"^(?:open|go\s+to)\s+(?:the\s+)?(.+?)(?:\s+app|\s+folder|\s+website|\s+site)?$", re.I)
_PRESS_RE = re.compile(r"^press\s+(.+)$", re.I)
_TYPE_RE = re.compile(r"^type\s+(.+)$", re.I)

_BUILTIN_APPS: dict[str, str] = {
    "notepad": "notepad.exe",
    "calculator": "calc.exe",
    "calc": "calc.exe",
    "paint": "mspaint.exe",
    "mspaint": "mspaint.exe",
    "cmd": "cmd.exe",
    "command prompt": "cmd.exe",
    "powershell": "powershell.exe",
    "terminal": "wt.exe",
    "windows terminal": "wt.exe",
    "explorer": "explorer.exe",
    "file explorer": "explorer.exe",
    "files": "explorer.exe",
    "task manager": "taskmgr.exe",
    "control panel": "control.exe",
    "settings": "ms-settings:",
    "snipping tool": "snippingtool.exe",
    "wordpad": "write.exe",
    "chrome": "chrome.exe",
    "google chrome": "chrome.exe",
    "edge": "msedge.exe",
    "microsoft edge": "msedge.exe",
    "firefox": "firefox.exe",
    "brave": "brave.exe",
    "vscode": "code",
    "vs code": "code",
    "visual studio code": "code",
}

_FOLDERS: dict[str, Path] = {
    "downloads": Path.home() / "Downloads",
    "download": Path.home() / "Downloads",
    "documents": Path.home() / "Documents",
    "document": Path.home() / "Documents",
    "desktop": Path.home() / "Desktop",
    "pictures": Path.home() / "Pictures",
    "music": Path.home() / "Music",
    "videos": Path.home() / "Videos",
    "home": Path.home(),
}

_WEB_SHORTCUTS: dict[str, str] = {
    "youtube": "https://www.youtube.com",
    "google": "https://www.google.com",
    "gmail": "https://mail.google.com",
    "github": "https://github.com",
    "chatgpt": "https://chatgpt.com",
    "maps": "https://maps.google.com",
    "google maps": "https://maps.google.com",
    "instagram": "https://www.instagram.com",
    "facebook": "https://www.facebook.com",
    "twitter": "https://x.com",
    "x": "https://x.com",
    "reddit": "https://www.reddit.com",
    "wikipedia": "https://www.wikipedia.org",
    "amazon": "https://www.amazon.com",
    "flipkart": "https://www.flipkart.com",
    "netflix": "https://www.netflix.com",
    "spotify": "https://open.spotify.com",
    "whatsapp": "https://web.whatsapp.com",
    "linkedin": "https://www.linkedin.com",
    "twitch": "https://www.twitch.tv",
    "hotstar": "https://www.hotstar.com",
    "jiohotstar": "https://www.hotstar.com",
    "prime video": "https://www.primevideo.com",
    "claude": "https://claude.ai",
    "gemini": "https://gemini.google.com",
}

# Windows virtual-key codes for media keys (not in freefall.act.keys.VK_NAMES)
_MEDIA_VK = {
    "volume_mute": 0xAD,
    "volume_down": 0xAE,
    "volume_up": 0xAF,
    "media_next": 0xB0,
    "media_prev": 0xB1,
    "media_play_pause": 0xB3,
}

_START_MENU_CACHE: dict[str, Path] | None = None
_LAST_SCROLL: tuple[float, int, int] | None = None


def _scan_start_menu() -> dict[str, Path]:
    global _START_MENU_CACHE
    if _START_MENU_CACHE is not None:
        return _START_MENU_CACHE
    found: dict[str, Path] = {}
    roots = [
        Path(os.environ.get("ProgramData", r"C:\ProgramData")) / "Microsoft" / "Windows" / "Start Menu" / "Programs",
        Path(os.environ.get("APPDATA", "")) / "Microsoft" / "Windows" / "Start Menu" / "Programs",
    ]
    for root in roots:
        if not root.is_dir():
            continue
        for lnk in root.rglob("*.lnk"):
            key = lnk.stem.lower().strip()
            if key and key not in found and "uninstall" not in key:
                found[key] = lnk
    _START_MENU_CACHE = found
    return found


def _open_url(url: str, browser_exe: str | None) -> None:
    if browser_exe:
        subprocess.Popen(
            ["cmd", "/c", "start", "", browser_exe, url],
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    else:
        webbrowser.open(url)


def _launch_target(
    raw_name: str,
    dry_run: bool,
    log: Callable[[str], None],
    browser_exe: str | None = None,
    assume_web: bool = False,
) -> tuple[bool, str]:
    name = raw_name.strip().strip('"').strip("'")
    low = name.lower()

    if low in _FOLDERS:
        folder = _FOLDERS[low]
        if dry_run:
            log(f"[dry-run] would open folder: {folder}")
            return True, f"Would open {folder.name}"
        os.startfile(str(folder))
        return True, f"Opened {folder.name}"

    if low in _WEB_SHORTCUTS:
        url = _WEB_SHORTCUTS[low]
        if dry_run:
            log(f"[dry-run] would open URL ({browser_exe or 'default'}): {url}")
            return True, f"Would open {name}"
        _open_url(url, browser_exe)
        return True, f"Opened {name}"

    # Handle dictated "example dot com" -> "example.com"
    normalized_domain = re.sub(r"\s+dot\s+", ".", low)
    if re.match(r"^https?://", normalized_domain) or re.match(r"^[a-z0-9.-]+\.[a-z]{2,10}(/.*)?$", normalized_domain):
        url = normalized_domain if re.match(r"^https?://", normalized_domain) else f"https://{normalized_domain}"
        if dry_run:
            log(f"[dry-run] would open URL ({browser_exe or 'default'}): {url}")
            return True, f"Would open {url}"
        _open_url(url, browser_exe)
        return True, f"Opened {url}"

    if low in _BUILTIN_APPS:
        exe = _BUILTIN_APPS[low]
        if dry_run:
            log(f"[dry-run] would launch: {exe}")
            return True, f"Would open {name}"
        try:
            os.startfile(exe)
        except OSError:
            subprocess.Popen([exe], shell=False)
        return True, f"Opened {name}"

    # Check Start Menu shortcuts (exact then substring)
    apps = _scan_start_menu()
    match = apps.get(low)
    if match is None:
        match = next((path for k, path in apps.items() if low in k), None)
    if match is not None:
        if dry_run:
            log(f"[dry-run] would launch shortcut: {match.name}")
            return True, f"Would open {match.stem}"
        os.startfile(str(match))
        return True, f"Opened {match.stem}"

    # Fallback for "go to <any site>" or "open <browser>, go to <any site>"
    if assume_web and re.fullmatch(r"[a-z0-9 -]{2,32}", low):
        slug = re.sub(r"\s+", "", low)
        url = f"https://www.{slug}.com"
        if dry_run:
            log(f"[dry-run] would open URL ({browser_exe or 'default'}): {url}")
            return True, f"Would open {url}"
        _open_url(url, browser_exe)
        return True, f"Opened {url}"

    return False, f"Could not find local app '{name}'"


def _send_media_vk(vk: int) -> None:
    import ctypes
    from freefall.act.windows import KEYEVENTF_KEYUP, WindowsBackend

    backend = WindowsBackend()
    backend._dispatch(backend._vk_inputs(vk, up=False))
    backend._dispatch(backend._vk_inputs(vk, up=True))


def _post_events(events: list[OSEvent], dry_run: bool, log: Callable[[str], None]) -> None:
    if dry_run:
        desc = " ".join(e.describe() for e in events if e.kind != "sleep")
        if desc:
            log(f"[dry-run] would post: {desc}")
        return
    backend = WindowsBackend()
    for e in events:
        backend.post(e)


def _press_combo(keys: tuple[str, ...], dry_run: bool, log: Callable[[str], None]) -> None:
    events = [OSEvent("key_down", key=k) for k in keys] + [OSEvent("key_up", key=k) for k in reversed(keys)]
    _post_events(events, dry_run, log)


@dataclass
class LocalFastResult:
    handled: bool
    ok: bool = True
    summary: str = ""


def try_run_local(
    raw_task: str,
    *,
    dry_run: bool,
    confirm_risky: bool,
    ask_confirm: Callable[[str], bool],
    log: Callable[[str], None],
    allow_partial_web_select: bool = True,
) -> LocalFastResult:
    """Attempt to execute `raw_task` completely offline in <50ms. Returns handled=False if unknown."""
    global _LAST_SCROLL
    text = _POLITE.sub("", raw_task.strip()).strip()
    text = _PLEASE_END.sub("", text).strip()
    # Whisper adds trailing sentence punctuation ("Open Notepad.", "Scroll down.")
    if not text.endswith('"') and not re.search(r"\.[a-z]{2,6}$", text, re.I):
        text = text.rstrip(".,!?").strip()
    if not text:
        return LocalFastResult(False)
    low = text.lower()

    # 1. Compound: "open notepad and type hello world"
    if m := _OPEN_AND_TYPE.match(text):
        app_name = m.group(1).strip()
        to_type = m.group(2).strip().strip('"')
        ok, msg = _launch_target(app_name, dry_run, log)
        if ok:
            if not dry_run:
                time.sleep(0.8)
            _post_events([OSEvent("unicode", text=to_type)], dry_run, log)
            log(f"[local-fast] {msg} and typed {len(to_type)} chars")
            return LocalFastResult(True, True, f"{msg} and typed text")

    # 2. Browser + YouTube search/open: "Open Microsoft Edge, go to YouTube and play ... and select the first one"
    browser_exe: str | None = None
    if re.search(r"\b(?:microsoft\s+edge|edge)\b", low):
        browser_exe = "msedge"
    elif re.search(r"\b(?:google\s+chrome|chrome)\b", low):
        browser_exe = "chrome"
    elif re.search(r"\bfirefox\b", low):
        browser_exe = "firefox"
    elif re.search(r"\bbrave\b", low):
        browser_exe = "brave"

    after_browser = _BROWSER_PREFIX.sub("", text).strip()
    if not allow_partial_web_select and _TRAILING_SELECT.search(after_browser):
        return LocalFastResult(False)

    yt_query = None
    if m := _YT_SEARCH.match(after_browser):
        yt_query = _TRAILING_SELECT.sub("", m.group(1)).strip()
    elif m := _SEARCH_ON_YT.match(after_browser):
        yt_query = _TRAILING_SELECT.sub("", m.group(1)).strip()

    if yt_query:
        url = "https://www.youtube.com/results?search_query=" + urllib.parse.quote_plus(yt_query)
        if dry_run:
            log(f"[dry-run] would open YouTube search ({browser_exe or 'default'}): {url}")
            return LocalFastResult(True, True, f"Would search YouTube for '{yt_query}'")
        if browser_exe:
            subprocess.Popen(["cmd", "/c", "start", "", browser_exe, url], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        else:
            webbrowser.open(url)
        log(f"[local-fast] opened YouTube search for {yt_query!r}")
        return LocalFastResult(True, True, f"Searched YouTube for '{yt_query}'")

    if _YT_OPEN_ONLY.match(after_browser):
        url = "https://www.youtube.com"
        if dry_run:
            log(f"[dry-run] would open YouTube ({browser_exe or 'default'})")
            return LocalFastResult(True, True, "Would open YouTube")
        _open_url(url, browser_exe)
        log("[local-fast] opened YouTube")
        return LocalFastResult(True, True, "Opened YouTube")

    if m := _GOOGLE_SEARCH.match(after_browser):
        query = m.group(1).strip()
        if query:
            url = "https://www.google.com/search?q=" + urllib.parse.quote_plus(query)
            if dry_run:
                log(f"[dry-run] would search Google ({browser_exe or 'default'}): {url}")
                return LocalFastResult(True, True, f"Would search Google for '{query}'")
            _open_url(url, browser_exe)
            log(f"[local-fast] searched Google for {query!r}")
            return LocalFastResult(True, True, f"Searched Google for '{query}'")

    # 3. Simple Window & Media controls (offline)
    simple_combos: dict[str, tuple[tuple[str, ...], str, bool]] = {
        "copy": (("control", "c"), "Copied", False),
        "paste": (("control", "v"), "Pasted", False),
        "cut": (("control", "x"), "Cut", False),
        "select all": (("control", "a"), "Selected all", False),
        "save": (("control", "s"), "Saved", False),
        "switch app": (("alt", "tab"), "Switched window", False),
        "next window": (("alt", "tab"), "Switched window", False),
        "show desktop": (("win", "d"), "Toggled desktop", False),
        "minimize": (("win", "down"), "Minimized window", False),
        "maximize": (("win", "up"), "Maximized window", False),
        "close tab": (("control", "w"), "Closed tab", True),
        "close window": (("alt", "f4"), "Closed window", True),
    }
    if low in simple_combos:
        keys, summary, risky = simple_combos[low]
        if not dry_run and risky and confirm_risky:
            if not ask_confirm(f"Run {summary.lower()} ({'+'.join(keys)})?"):
                return LocalFastResult(True, False, "Cancelled by user")
        _press_combo(keys, dry_run, log)
        log(f"[local-fast] {summary}")
        return LocalFastResult(True, True, summary)

    media_map = {
        "volume up": (_MEDIA_VK["volume_up"], "Volume up"),
        "increase volume": (_MEDIA_VK["volume_up"], "Volume up"),
        "volume down": (_MEDIA_VK["volume_down"], "Volume down"),
        "decrease volume": (_MEDIA_VK["volume_down"], "Volume down"),
        "mute": (_MEDIA_VK["volume_mute"], "Toggled mute"),
        "unmute": (_MEDIA_VK["volume_mute"], "Toggled mute"),
        "play pause": (_MEDIA_VK["media_play_pause"], "Play/Pause"),
        "pause": (_MEDIA_VK["media_play_pause"], "Play/Pause"),
        "next track": (_MEDIA_VK["media_next"], "Next track"),
        "previous track": (_MEDIA_VK["media_prev"], "Previous track"),
    }
    if low in media_map:
        vk, summary = media_map[low]
        if dry_run:
            log(f"[dry-run] would send media key: {summary}")
            return LocalFastResult(True, True, f"Would trigger {summary}")
        _send_media_vk(vk)
        log(f"[local-fast] {summary}")
        return LocalFastResult(True, True, summary)

    # 4. Direct "open / go to <app/folder/site>" (including after a browser prefix)
    open_candidate = after_browser if after_browser else text
    if m := _OPEN_RE.match(open_candidate):
        target = m.group(1).strip()
        if not re.search(r"\b(and|then|with|for|to)\b", target, re.I):
            is_goto = open_candidate.lower().startswith("go to ") or browser_exe is not None
            ok, msg = _launch_target(target, dry_run, log, browser_exe=browser_exe, assume_web=is_goto)
            if ok:
                log(f"[local-fast] {msg}")
                return LocalFastResult(True, True, msg)

    # 5. Direct "type <text>"
    if m := _TYPE_RE.match(text):
        raw_val = m.group(1).strip()
        val = raw_val[1:-1] if (raw_val.startswith('"') and raw_val.endswith('"') and len(raw_val) >= 2) else raw_val
        if val:
            _post_events([OSEvent("unicode", text=val)], dry_run, log)
            log(f"[local-fast] typed {len(val)} chars")
            return LocalFastResult(True, True, f"Typed '{val[:30]}'")

    # 6. Direct "press <combo>"
    if m := _PRESS_RE.match(text):
        keys = parse_combo(m.group(1).strip())
        if keys:
            tkeys = tuple(keys)
            if not dry_run and confirm_risky and tkeys in {("alt", "f4"), ("control", "w"), ("shift", "delete")}:
                if not ask_confirm(f"Press {'+'.join(tkeys)}?"):
                    return LocalFastResult(True, False, "Cancelled by user")
            _press_combo(tkeys, dry_run, log)
            log(f"[local-fast] pressed {'+'.join(tkeys)}")
            return LocalFastResult(True, True, f"Pressed {'+'.join(tkeys)}")

    # 7. Freefall's built-in instant grammar (scroll, page scroll, click, zoom, next tab, again, etc.)
    display = pick_display(0)
    w_pt = max(1, int(display.width_pt))
    h_pt = max(1, int(display.height_pt))
    cx, cy = cursor_position()
    sx = int(round(cx)) if (0 <= cx < w_pt) else (w_pt // 2)
    sy = int(round(cy)) if (0 <= cy < h_pt) else (h_pt // 2)

    intent = ff_instant.match(text, platform="windows", last_scroll=_LAST_SCROLL, now=time.monotonic())
    if intent is not None:
        if intent.kind == "open":
            ok, msg = _launch_target(intent.text, dry_run, log)
            if ok:
                log(f"[local-fast] {msg}")
                return LocalFastResult(True, True, msg)
        try:
            lines = ff_instant.plan(intent, w_pt, h_pt, pointer=(sx, sy))
            mapping = Mapping(
                shot_w=w_pt,
                shot_h=h_pt,
                origin_x=display.x,
                origin_y=display.y,
                width_pt=display.width_pt,
                height_pt=display.height_pt,
                display_id=display.display_id,
            )
            for line in lines:
                cmd = parse_cmd_line(line)
                if cmd is None:
                    continue
                if cmd.verb == "scroll":
                    _LAST_SCROLL = (time.monotonic(), int(cmd.args.get("dx", 0)), int(cmd.args.get("dy", 0)))
                evs = plan_events(cmd, mapping, HeldState())
                _post_events(evs, dry_run, log)
                log(f"[local-fast] {line}")
            return LocalFastResult(True, True, lines[-1] if lines else "Done")
        except Exception as exc:
            log(f"[local-fast] skipped ({exc})")

    return LocalFastResult(False)
