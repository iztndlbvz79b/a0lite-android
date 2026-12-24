# a0lite-android handoff

## Current task / status
- Implemented GitHub device authorization and the requested Connector/chat UI changes.
- The work is built and installed on `emulator-5554`; it is still uncommitted and has NOT been pushed, tagged, published, or released.
- User approval is required before any commit, push, tag, release, visibility change, merge, or destructive cleanup.
- Branch at the start of this work: `terminal-spike`; starting HEAD was `f813bd9`.
- Existing uncommitted animation, history, terminal, and Liquid Glass work was preserved.

## Repo / device
- Repo: `/data/workspace/a0lite-android`
- Device: `emulator-5554` (x86_64 Android 14 / SDK 34). A real arm64 phone is not available.
- Package: `ai.agentzero.a0lite.spike`
- Build:
  `export PATH=/tmp/bin:$PATH ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk; bash ./gradlew :app:assembleSpike --console=plain`
- Install/launch:
  `adb -s emulator-5554 install -r app/build/outputs/apk/spike/app-spike.apk`
  `adb -s emulator-5554 shell am start -n ai.agentzero.a0lite.spike/ai.agentzero.a0lite.MainActivity`

## GitHub device authorization
- The GitHub catalog entry now uses the public client ID supplied by the user, device-flow registration, and scopes `repo workflow read:org gist user`.
- `oauth.py` implements RFC 8628 device start/poll/cancel with no client secret or redirect URI. The device code is stored only in the encrypted pending record under a random flow handle and is never returned to the Android UI or model.
- The app shows the one-time user code with Copy and Open `github.com/login/device` actions. Polling handles `authorization_pending`, increases the interval by five seconds on `slow_down`, and handles denial, expiry, cancellation, and transport errors.
- Successful polls store access and refresh tokens through the existing Android Keystore AES/GCM `Secrets` backend, record expiry, fetch only the GitHub username, and refresh the connector. The ordinary OAuth refresh path automatically renews expiring access tokens and rotates refresh tokens when supplied.
- UI/model payloads contain status, connector metadata, and username only. Token and device-code values are registered for exact-string redaction before connector refresh or output.
- Connected GitHub entries show the username and Disconnect. Disconnect revokes when possible and clears local authorization without deleting the installed connector. PAT bearer authentication remains as a fallback.
- Push, delete, merge, release, file-content update, and visibility-changing GitHub calls require a fresh approval even after “Allow for chat,” including renamed GitHub connectors. Their cards offer only Allow once and Deny; ordinary tools retain the existing permission behavior.

## UI changes
- Pure black mode was removed. Dark uses the original navy background and matching navy glass gradients; the purple accent and API 31+ real-blur behavior remain. `minSdk` remains 26.
- GitHub’s detail screen has one large “Sign in with GitHub” action and a quiet PAT fallback. The old GitHub client ID/client secret/redirect URI form and duplicate generic Connect action are not shown for device-flow entries.
- Connector library cards use compact spacing and full wrapping text instead of clipped titles/descriptions/metadata. Detail actions use readable vertical rows and dialogs retain glass panels and hidden scrollbars.
- Markdown horizontal rules are native 1dp full-width views instead of fixed 40-character strings, so they no longer wrap on narrow screens.
- Replies again have direct Copy and Regenerate actions under them; Share remains in the overflow menu without duplicate Copy/Retry items.

## Validation done
- `python3 tools/test_github_device.py` -> 10 tests, OK (fake HTTP only; no real GitHub request or token).
- `python3 tools/test_github_ui.py` -> 7 tests, OK.
- `python3 tools/test_catalog.py` -> PASS.
- `python3 tools/test_oauth.py` -> 50 tests, OK.
- `python3 tools/test_connectors.py` -> PASS.
- `python3 tools/test_library_ui.py` -> `library_ui PASS`.
- `python3 tools/test_android_surfaces.py` -> `android_surfaces PASS`.
- `python3 tools/test_history_ids.py` -> 6 tests, OK.
- `python3 tools/test_chat_ui.py` -> 3 tests, OK.
- `python3 tools/test_terminal_ui.py` -> PASS, 101 passed, 0 failed.
- `python3 tools/host_tests.py` -> PASS.
- `python3 tools/emoji_lint.py` -> OK.
- `git diff --check` -> clean.
- `bash ./gradlew :app:assembleSpike --console=plain` -> BUILD SUCCESSFUL.
- Final APK:
  - Path: `app/build/outputs/apk/spike/app-spike.apk`
  - Size: `30624717` bytes
  - SHA-256: `05d3e851227a516246c199aa5e2bc61072606f5825c1e3aa66bfb8fd57654412`
- Installed with `adb install -r` on `emulator-5554`; the app launched and the Connector library/GitHub detail screens were inspected.
- Before screenshot: `/tmp/a0lite-github-before.png`.
- Final screenshots: `/tmp/a0lite-github-final-running.png`, `/tmp/a0lite-github-detail-final-3.png`, and `/tmp/a0lite-github-detail-scrolled-final.png`; additional captures are `/tmp/a0lite-github-library.png`, `/tmp/a0lite-github-connectors-final.png`, and `/tmp/a0lite-github-drawer.png`.
- No real GitHub sign-in, push, delete, merge, release, or visibility change was performed. Device-flow network behavior was tested with an in-memory fake HTTP server.
- Real arm64 behavior and a live GitHub authorization/refresh round trip remain unverified; validation was on the x86_64 emulator.

## Emulator data / cautions
- Existing emulator chats were not automatically deleted, merged, renamed, or restored. Opening/navigating chats can update normal archive metadata; no cleanup was performed.
- `motiontest01` has a previously noted archive/upstream divergence and is not a clean visual fixture.
- `uiautomator dump` can intermittently return `ERROR: could not get idle state`; use fresh screenshots/coordinate checks.
- ADB `run-as ... sh -c` and unquoted `input text` commands are error-prone; use separate `run-as <pkg> cat ...` commands or carefully quoted remote commands.

## Known unrelated failures -- do not fix in this task
- `tools/test_android_tools.py`: the pre-existing Ask-mode timeout in `16 bash in Ask mode shows the card once per chat and then runs` recurred; result was `112 passed, 1 skipped, 1 failed`.
- `tools/test_plan_allowlist.py`: known checks 33/34 for `tr a-z A-Z < f`; redirection/command substitution is refused.

## Next steps
1. Review the GitHub device flow and UI screenshots; wait for explicit user approval before committing or publishing.
2. If desired, perform a live GitHub sign-in manually and verify username display, automatic refresh, Disconnect, and high-risk approval cards on a real phone.
3. Test on a real arm64 phone and an API 31+ device when available.
4. Rebuild and reinstall after any further source edit, then report the new APK size and SHA-256. Do not push until approved.
