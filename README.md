<p align="center"><img src="docs/icon.png" width="96" alt="a0lite icon"></p>

<h1 align="center">a0lite-android</h1>

<p align="center">
  <a href="https://developer.android.com"><img alt="Platform" src="https://img.shields.io/badge/platform-Android%208.0%2B-3ddc84?logo=android&logoColor=white"></a>
  <a href="https://www.python.org"><img alt="Python" src="https://img.shields.io/badge/python-3.13-3776AB?logo=python&logoColor=white"></a>
  <a href="https://chaquo.com/chaquopy/"><img alt="Chaquopy" src="https://img.shields.io/badge/Chaquopy-17.0-blue"></a>
  <a href="LICENSE"><img alt="License" src="https://img.shields.io/badge/license-MIT-green"></a>
</p>

<p align="center"><strong>A real terminal AI agent, in your pocket.</strong><br>
The complete <a href="https://github.com/agent0ai/a0lite">Agent Zero Lite</a> — a minimal, extensible, pure-Python (stdlib-only) terminal AI agent — running as a native Android app. No rewrite, no port of the agent itself: the unmodified upstream core is vendored and embedded via <a href="https://chaquo.com/chaquopy/">Chaquopy</a>, with one thin extension adapting it to Android.</p>

## Features

- **Full a0lite agent, unmodified** — the entire upstream core plus extensions are vendored as-is, zero Python dependencies.
- **Native Python 3.13 on device** — embedded with the open-source Chaquopy plugin; no server, no SSH round-trip.
- **Dark terminal-style chat UI** — a single-Activity, Java-only interface built around the agent's plain-text protocol.
- **One new extension, minimal footprint** — `a0lite/extensions/android.py` bridges `ui.read`/`ui.write` to the chat views, shims config locking (no `fcntl` on Android), and disables the session-socket machinery (single-process app).
- **Batteries-included agent loop** — the agent's terminal tool runs on-device via Android's toybox shell.
- **Terminal page** — a plain shell beside the chat (drawer → Terminal): run commands in the workspace, `cd` persists between commands, feed input to a running command, stop it, clear or reset the session. Colors mark commands, output, notes and errors; the working directory is shown above the output.
- **Browser page** — an in-app browser (drawer → Browser): one bar takes a URL or a search, reload doubles as Go for a new address, links stay in the page or hand off to another app (`mailto:`, `tel:`, ...), and Back walks the page history before closing the page. Pages render inside the app's theme (algorithmic darkening follows the theme on Android 10 and later).

## Quick start

1. Grab the prebuilt debug APK from the [GitHub Releases](https://github.com/iztndlbvz79b/a0lite-android/releases) (~33 MB) and install it. (Or [build from source](#build-from-source).)
2. Open **A0 Lite**.
3. Type `/provider` and follow the plain-text prompts to pick a provider and enter your API key.
   Bundled presets include Slexer (Slexer AI Gateway); Settings -> Provider & model also has an
   "Add gateway..." action for your own OpenAI/Anthropic-compatible gateways (chat completions
   or Anthropic Messages protocol).
4. Chat. `/help` lists all commands.

## Build from source

Requirements:

- JDK 17
- Android SDK (compileSdk 36)
- A local Python 3.12+ (used by Chaquopy's build-time pip resolution)

```bash
git clone https://github.com/iztndlbvz79b/a0lite-android.git
cd a0lite-android
./gradlew :app:assembleDebug
```

The APK lands at `app/build/outputs/apk/debug/app-debug.apk` (~33 MB).

Build targets both **arm64-v8a** (physical phones) and **x86_64** (emulator). Runs on Android 8.0+ (`minSdk 26`, `targetSdk 36`).

### Signing (fixed keystore)

Every APK this repo releases is signed with **one fixed keystore**, so each new version installs over the previous one without a signature conflict. The keystore is **not in git** (losing it means no more updates over installed copies — back it up):

```bash
# once: generate the keystore OUTSIDE the repo (validity ~27 years, RSA-4096)
keytool -genkeypair -v -keystore "$HOME/.vibe/keystores/a0lite.jks" -alias a0lite \
  -keyalg RSA -keysize 4096 -validity 10000
```

Then point the build at it with a properties file next to it (also outside git), same handling as `crash.properties`:

```ini
# $SIGNING_PROPERTIES, or ~/.vibe/keystores/signing.properties by default
storeFile=C:/path/to/a0lite.jks   # absolute path
storePassword=...
keyAlias=a0lite
keyPassword=...                   # keep equal to storePassword (PKCS12)
```

`app/build.gradle.kts` applies this config to **both** debug and release build types when the file exists; without it a build falls back to Android's machine-generated debug key (fine for local testing, but those APKs cannot update a fixed-key install). One consequence to know: if a phone has a copy installed that was signed with a *different* key (for example the old auto-generated debug key), the new signed APK shows only "App not installed" — uninstall the old copy once, and every later version updates cleanly.

## How it works

```
a0lite-android/
├── app/src/main/java/ai/agentzero/a0lite/
│   └── MainActivity.java      # chat UI + Chaquopy glue (single Activity)
├── app/src/main/python/
│   ├── a0lite/                # vendored a0lite core + extensions, unmodified
│   │   └── extensions/
│   │       └── android.py     # the one new extension: Android adapter
│   └── a0lite_android/        # boot code + Java bridge
│       └── term_ui.py         # the Terminal page's shell session (transcript, cwd, stop)
```

- `android.py` replaces `ui.read`/`ui.write` with a bridge into the app's chat views, shims config locking (Android has no `fcntl`), and disables the session-socket machinery since the app is single-process.
- `MainActivity.java` hosts a dark terminal-style chat UI and calls into Python through Chaquopy; the agent loop runs in-process.
- The agent's terminal tool executes Android's **toybox** shell directly on the device.

## Usage

- `/provider` — pick an AI provider and enter its API key (plain-text prompts, first run). Includes the Slexer gateway preset; use "Add gateway..." in the provider picker to add your own named gateways (chat-completions or Anthropic-Messages protocol, key stored in `.env`, never in the config or chat).
- `/help` — list all commands
- Drawer entries: **Skills**, **Instructions**, **Terminal** (a shell in the workspace, separate from the agent's own shells), **Browser** (in-app pages, URL or search), **Connectors**, **Settings**, **About**.
- Everything else: just talk to the agent. It reads, writes, and runs commands through the on-device terminal tool.

## Crash reporting

- **Debug builds include a built-in crash reporter**: uncaught Java exceptions and fatal Python errors are automatically filed as GitHub issues on this repository, labeled `crash` (see the issue tracker for live reports).
- Each report includes the stack trace, device info (Android version, model, ABI, app version) and the last ~80 lines of agent output, so crashes can be diagnosed and fixed quickly.
- Rate limited to 5 reports per session, 1 per minute, with duplicate suppression.
- **Privacy:** only crash data and agent output go out, and only to this repo's issue tracker. To build without reporting, delete `crash.properties` before running `gradlew` — the token lives only in that gitignored file (it is compiled into the APK of builds made with it present).
- Crashes reported in the UI are also shown on screen.

## Limitations

- The terminal tool runs Android's **toybox** (`ls`, `cat`, `grep`, ...) — far more limited than a desktop shell; many familiar tools are missing or reduced. The Terminal page uses the same device shell, one command per line.
- No TUI: a0lite's terminal interface is replaced with a plain-text chat UI.
- The Browser page is a single WebView: no tabs, no downloads manager (file links open another app), and no private mode. It shares the app's network access (`INTERNET` only).
- Releases are **debug-signed** builds.
- Connector (MCP) servers are **remote only** (a URL); stdio servers cannot run on Android. OAuth is not supported yet — use a bearer token if the server offers one. Server resources and prompts are not offered; tools are.
- Prompt-injection defense is framing, not a sandbox: every connector result is delivered to the model wrapped as untrusted data, but a model can still be fooled — only add servers you trust.

## Manifest and permissions

- `INTERNET` — talking to the model provider and to connector (MCP) servers. The only permission the app asks for. The camera is used through an INTENT (no CAMERA permission), and nothing else is requested.
- `android:fullBackupContent="@xml/backup_rules"` — Android backup and device transfer exclude the conversation archive (`files/history`) and all shared preferences, so chats and connector tokens never leave the phone. Backing up preferences instead of excluding them would risk carrying connector credentials to a new device; the cost is that UI settings (theme, font, thinking level) reset on restore.

## Signing

- Builds are signed with the **debug key** (no release keystore exists in this repository, and none is committed). The debug keystore is generated per machine, so an APK built elsewhere has a different signature: when updating from such a build, **uninstall the old app once** (chat history is app-private and is removed with it — export important conversations first).
- To release with a stable signature: create a keystore with `keytool -genkeypair -v -keystore a0lite-release.keystore -alias a0lite -keyalg RSA -keysize 2048 -validity 10000`, keep it OUTSIDE the repository, and wire `signingConfigs` in `app/build.gradle.kts` with the passwords from a gitignored properties file, same rule as `crash.properties`.

## Credits

- Upstream project: [agent0ai/a0lite](https://github.com/agent0ai/a0lite) — a minimal, extensible terminal AI agent in pure Python. MIT licensed.
- Python on Android made possible by [Chaquopy](https://chaquo.com/chaquopy/).
- Icons: Material Symbols (Apache 2.0, https://fonts.google.com/icons) redrawn as minimal monoline vector drawables.
- Launcher icon and docs/icon.png: generated from this repository vector foreground.

This port is also licensed under the [MIT License](LICENSE).
