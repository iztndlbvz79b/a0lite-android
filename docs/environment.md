# Environment probe

Probed at rebuild start (host machine = this build machine). Probe method: `command -v` on the
host, a short `--version` call for each tool. Phone probe: run by the app itself at first start
(`a0lite/extensions/android.py`, `probe_device_tools`), cached in `filesDir/device_tools.json`
and refreshed when the app version changes — see item 11.

| Tool | Where | Available | Fallback used |
|---|---|---|---|
| git | host | yes | — |
| java (JDK 17) | host | yes | — |
| python3 (3.12) | host | yes | — |
| gradle (system + wrapper) | host | yes | — |
| Android SDK (platform 36, build-tools) | host | yes | — |
| adb | host | yes, at `C:\Android\android-sdk\platform-tools\adb.exe`, not on PATH | full path used |
| emulator / device | host | **no** (no AVD, no USB device) | untested-on-device items go to the phone checklist |
| Figma connector | host | **no** | `docs/ui-style.md` is written/followed by hand |
| review sub-agent | host | **no** | diff reviewed by self with checklist (races, leaks, null cases, secrets, permissions) |
| crash.properties (crash-report token) | host | **missing** | built with empty token = crash reporting disabled. Create `crash.properties` in the repo root (gitignored) with `crashToken=<fine-grained GitHub token, Issues only on this repo>` and `crashRepo=<owner/repo>`, then rebuild |
| signing keystore (signing.properties) | host | **missing** | built with the debug key. Create a keystore outside git, e.g. `C:\Users\kazama\.vibe\keystores\a0lite.jks` via `keytool -genkeypair -v -keystore a0lite.jks -alias a0lite -keyalg RSA -keysize 2048 -validity 10000`, and a `signing.properties` next to it with `storeFile`, `storePassword`, `keyAlias`, `keyPassword` (set `SIGNING_PROPERTIES` to its absolute path or leave it at `~/.vibe/keystores/signing.properties`). Until then: users must uninstall the old app once, because the debug-key signature differs from the fixed key |

## Phone sandbox (the app's terminal tool)

Android toybox shell only. `python3`, `lsof` and other desktop tools do not exist there;
`ps`, `pgrep`, `setsid`, `timeout`, `pm`, `am`, `/proc` and `/dev/pts` may be missing, limited
or restricted depending on the device. Rule: **probe before use** (`command -v <tool>` on the
phone, a short version/help call on the host), and pick an available alternative on the first
try from the device-tools list the app caches at start.

Fallbacks that never assume a desktop tool (all via the app's own Python, try/except around
everything, "can't read /proc" is a valid result):

- process / fd / PTY checks: Python `os`, `/proc` parsing.
- timeouts and Stop: Python `subprocess`, `os.killpg`, `threading` — never `timeout`/`pkill`.
- workspace snapshots: `os.scandir` — never `find`.
- PDFs and big files: if no extractor exists on the device, say so plainly and offer
  plain-text files only.
