<h1 align="center">Free-Friday</h1>

<p align="center">
  <b>Open-source BYOK (Bring Your Own Key) voice and screen agent for Windows Desktop, Android, and CLI.</b>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/Windows-Free--Friday.exe-0078D6?logo=windows" alt="Windows Desktop">
  <img src="https://img.shields.io/badge/Android-Free--Friday.apk-3DDC84?logo=android" alt="Android APK">
  <img src="https://img.shields.io/badge/Python-3.11%2B-3776AB?logo=python" alt="Python 3.11+">
</p>

**Free-Friday** (built on Freefall `0.3.0`) lets you control your computer or Android phone using voice or text commands. It watches your screen in real time, plans actions with your chosen AI provider (or runs instant local commands offline), checks every step through a safety gate, and executes actions for you.

Every user brings their own API key (**BYOK**) or runs local/offline models — no subscription required and no keys leave your device except directly to the provider you select.

---

## Downloads

Pre-built binaries are published on the **[Releases page](https://github.com/omkumar3337/Free-Friday/releases)**:

- **Windows Desktop:** `Free-Friday.exe` (standalone GUI with encrypted key vault, floating status pill, and voice commands)
- **Android App:** `Free-Friday.apk` (signed APK with Accessibility automation, screen capture, voice input, and floating overlay)

> [!TIP]
> You can download either binary directly from [Releases](https://github.com/omkumar3337/Free-Friday/releases) without installing Python or Android Studio.

---

## Windows Desktop App (`Free-Friday.exe`)

Located in [`desktop/`](desktop/):

- **Encrypted BYOK Key Vault:** API keys are stored locally using **Windows DPAPI** (`~/.freefall/desktop-vault.dat`) and preferences in `~/.freefall/desktop-settings.json`.
- **Supported AI Providers:**
  - **Google Gemini** (`gemini-3.1-flash-lite`, `gemini-2.5-flash`, `gemini-3-flash-preview`, `gemini-3.5-flash`)
  - **OpenRouter** (`nvidia/nemotron-3.5-super-vl:free` free vision model, `anthropic/claude-haiku-5.5`, `google/gemini-3.1-flash-lite`, `google/gemini-2.5-flash`)
  - **OpenAI** (`gpt-6-luna`, `gpt-4o-mini`)
  - **Anthropic Claude** (`claude-haiku-5-5`, `claude-sonnet-4-20250514`)
  - **DeepSeek** (`deepseek-flash`)
  - **Ollama (Local)** (`qwen3:1.7b`, `qwen3-vl:4b`, `llava:latest` via `http://localhost:11434/v1`)
  - **Offline Fast (No Internet)** (`local-fast` — deterministic instant commands with zero network calls)
  - **Offline Demo** (`fake:demo`)
- **Voice & Speech-to-Text (`--stt`):**
  - **Offline Whisper (`whisper-offline`)** — on-device transcription, no internet required
  - **Windows Command Voice (`windows-offline`)** — offline Windows speech recognition
  - **Gemini Audio**, **OpenAI Transcribe**, **DeepSeek ASR**, or **Local Whisper Server (`whisper-local`)**
- **Safety Controls:**
  - **Dry-Run Mode** (default) previews planned actions without moving the mouse or typing.
  - **Live Mode** asks confirmation before risky actions (sending messages/emails, deleting files, payments, passwords, closing/quitting apps).
  - **Panic Stop:** Press **`Esc` twice** within 1 second (or move the mouse / type) to stop execution immediately.

---

## Android App (`Free-Friday.apk`)

Located in [`android/`](android/):

- **100% Shareable BYOK APK:** Each user enters and saves their own API key inside the app's **KeyVault** (stored with Android Jetpack Security `EncryptedSharedPreferences`).
- **Supported AI Providers:**
  - **Google Gemini** (`gemini-2.5-flash` default)
  - **OpenRouter** (`nvidia/nemotron-3.5-super-vl:free` default — includes free vision-capable models)
  - **OpenAI** (`gpt-4o-mini`)
  - **Anthropic Claude** (`claude-sonnet-4-20250514`)
  - **Custom / Ollama** (`qwen2.5vl:7b` or any OpenAI-compatible endpoint)
  - **Offline Demo** (`fake:demo`, no API key needed)
- **Voice Input:** Built-in **Android Speech**, **Gemini Audio**, or **OpenAI Whisper**.
- **Modes:**
  - **Dry-Run:** Plans actions without tapping or typing.
  - **Guide:** Explains and highlights screen targets without acting.
  - **Live:** Controls apps via **Android Accessibility Service** (`FreefallAccessibilityService`), **MediaProjection** screen capture, and a **Floating Companion Overlay**, with confirmation prompts on risky actions.

---

## How It Works

```mermaid
flowchart LR
    S[Screen Capture<br/>change-gated, timestamped] --> P
    V[Voice / Text Input<br/>STT + Instant Matcher] --> D
    D{Decision & Safety Gate<br/>rules, risk, confirmation} --> P
    P[Planner Model<br/>streams commands line by line] --> D
    D --> E[Executor<br/>Mouse/Keyboard or Android Accessibility]
    E --> OS[Windows / Android / macOS]
    OS -->|fresh frames| S
    U[You: Esc twice or manual input] -.->|instant stop| E
```

1. **Observe:** Captures screen frames only when pixels change (downscaled for low latency).
2. **Understand:** Converts voice to text (offline Whisper, Android Speech, or cloud STT) and checks fast offline commands first.
3. **Plan & Stream:** Sends screen context + goal to your selected AI model, executing commands as each line streams in.
4. **Protect:** Enforces safety rules and prompts for confirmation before destructive, financial, messaging, or credential actions.

---

## Running & Building from Source

### 1. Python Core & CLI

Requires **Python 3.11+**:

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -e ".[dev,voice]"
```

Run a dry-run or live CLI session:

```powershell
# Dry-run (safe preview, injects no input)
freefall run --dry-run --text "open Notepad" --provider gemini:gemini-3.1-flash-lite --decider local

# Live voice control with Gemini
freefall run --voice --stt gemini:gemini-3.1-flash-lite --provider gemini:gemini-3.1-flash-lite --decider local --live
```

### 2. Windows Desktop App (`Free-Friday.exe`)

Run the desktop GUI from source:

```powershell
.\.venv\Scripts\python.exe desktop\main.py
```

Run desktop tests:

```powershell
.\.venv\Scripts\python.exe -m pytest desktop\tests\test_desktop.py -v
```

Build the standalone `desktop\dist\Free-Friday.exe` with PyInstaller:

```powershell
.\.venv\Scripts\pyinstaller.exe desktop\Free-Friday.spec --distpath desktop\dist --workpath desktop\build --noconfirm
```

### 3. Android App (`Free-Friday.apk`)

Requires **Android SDK** (configured in `android/local.properties`) and **JDK 17+**:

```powershell
cd android
.\gradlew.bat testReleaseUnitTest assembleRelease
```

The signed release APK is output to `android/dist/Free-Friday.apk` (when `android/keystore/freefall-release.jks` is configured) or `android/app/build/outputs/apk/release/`.

---

## Command Grammar & Instant Offline Commands

The planner streams single-line commands validated by the safety gate:

```text
move X Y            click X Y [left|right|middle] [xN]     double X Y
drag X1 Y1 X2 Y2    scroll X Y DX DY                        type "text"
press KEY[+KEY]     hold KEY | release KEY                  wait MS
inspect X Y W H     say "short spoken reply"                done "summary"
open "AppName"      open "https://example.com"
```

Common phrases run immediately offline without calling a cloud model:

- `open Notepad` / `open Chrome` / `open calculator`
- `open Notepad and type hello`
- `scroll up` / `scroll down` / `again`
- `volume up` / `volume down` / `mute`
- `minimize` / `switch app` / `next tab` / `previous tab`
- `click` / `double click` / `right click`

---

## Privacy & Security

- **Local Key Storage:** Desktop keys are encrypted via Windows DPAPI (`~/.freefall/desktop-vault.dat`); Android keys are stored in `EncryptedSharedPreferences`. Neither is committed to Git or logged.
- **No Built-in Telemetry:** Logs stay locally under `runs/` unless you remove them.
- **Passwords Excluded:** Password/secure fields are filtered out from accessibility reads.
- **macOS & Linux Support:** Original macOS (`app/`) and cross-platform CLI/MCP (`src/freefall/`, `clients/`) components from Freefall remain included in this repository. See [SECURITY.md](SECURITY.md) and [CONTRIBUTING.md](CONTRIBUTING.md).

---

## License

MIT — see [LICENSE](LICENSE).
