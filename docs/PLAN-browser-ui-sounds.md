# Plan: in-app browser routing, UI polish, sound effects

Inspection-only plan for branch `terminal-spike` (HEAD 4b1e230). No app source is changed by
this document. All line references are to that HEAD.

## Overview

Three tasks, in order of risk: (1) route general http/https links into the **already existing**
in-app Browser page while OAuth stays external; (2) additive theme/spacing/typography polish
with zero feature removal; (3) script-generated sounds played via SoundPool with a persisted
off switch. The app is a single Activity (`MainActivity.java`, 9906 lines) with overlay pages
in `app/src/main/res/layout/activity_main.xml` (1041 lines); Java 17, minSdk 26, Chaquopy
Python 3.13, sole dependency `androidx.core:core:1.13.1` (`app/build.gradle.kts:110-112`).

## Current architecture findings

- **In-app browser already exists.** `PAGE_BROWSER = 8` (`MainActivity.java:182`), drawer entry
  `nav_browser` (`MainActivity.java:410`, layout line 402), page layout lines 962-1040
  (address bar, reload/Go icon, 3dp progress bar, WebView, empty/error hint).
  `setupBrowser()` at `MainActivity.java:9654-9765`: JS + DOM storage on, file/content access
  off (9701-9702), algorithmic darkening API 33+ / forceDark 29+ (9703-9707),
  `shouldOverrideUrlLoading` hands non-http schemes to `openExternalUrl` (9710-9717),
  download listener hands off externally (9763-9764). Back walks WebView history first
  (8368-8372); WebView destroyed in `onDestroy` (8448-8454). URL/search rules live in
  pure-Java `BrowserUrls.java` (resolve/inApp/scheme), pinned by `hosttest/BrowserUrlsTest.java`.
- **General external link call sites (only two):** connector-library docs link
  `MainActivity.java:4197-4203` (`ACTION_VIEW` at 4199) and OAuth-app docs link
  `MainActivity.java:4997-5003` (`ACTION_VIEW` at 4999). `openExternalUrl`
  (`MainActivity.java:9881-9895`) is the browser page's own handoff for non-http schemes and
  downloads; it already refuses javascript/file/content/data/about.
- **Auth call sites (must stay external):** `oauthStart()` `MainActivity.java:4519-4551`
  opens `authorization_url` via `ACTION_VIEW` (4537-4538); GitHub device dialog
  "Open github.com/login/device" at 4619-4625 (`ACTION_VIEW` at 4621). Callback returns via
  `a0lite://` intent filter (`AndroidManifest.xml:28-33`), `onNewIntent` 4729-4734,
  `dispatchOauthCallback` 4740+ (state validated in Python).
- **No androidx.browser / CustomTabs anywhere.** OAuth today uses the plain external browser,
  which already satisfies the security requirement; Custom Tabs would be an upgrade, not a fix.
- **Chat text links are not clickable:** `Md.java` emits no URLSpan/Linkify; the only
  ClickableSpan is the plan action (`MainActivity.java:8215`) and LinkMovementMethod at 6864
  serves code-block Copy buttons. No chat-link routing is needed for task 1.
- **Theming:** `Theme.java` is the single token source (dark navy BG `11111B`, SURFACE
  `1B1B2A`, ACCENT `B69CFF`, full light set; `refresh()` 105-157, `isDark()` 90-102 reads
  prefs `"ui"/"theme"`, default dark). `Glass.java` builds translucent gradient surfaces and
  API 31+ window blur with safe fallbacks (131-149). `MainActivity.onCreate` picks
  `AppTheme`/`AppThemeLight` (line 301); `paintChrome()` 548+ and `paintTerminalAndBrowser()`
  705+ repaint from tokens. `res/values/themes.xml` hard-codes the same hex values;
  `Dialogs.java` styles every AlertDialog panel; `Sheet.java`/`SheetModel.java` are the bottom
  sheets; `Motion.java` gates animation on system animator scale + prefs `"motion"`.
  Contrast pairs are pinned by `tools/host_tests.py` section E; `docs/ui-style.md` is the guide
  (its v0.13 palette section is stale; the v0.17.12 section matches Theme.java).
- **Settings:** `buildSettings()` `MainActivity.java:827-872`, helpers `settingsSection` 1106 /
  `settingsAdd` 1129, `themedSwitch` 800. Prefs file `"ui"` (`PREFS`, line 228). The Motion row
  (838-845) is the exact pattern to copy for a Sounds toggle.
- **TouchFeedback is visual only** (`TouchFeedback.java`): an accent halo animated from
  `dispatchTouchEvent` (`MainActivity.java:511-546`), pulsed on ACTION_DOWN over a clickable
  target (523), gated by `Motion.enabled`. **No haptics, SoundPool, MediaPlayer or Vibrator
  exist anywhere in the codebase.** No `res/raw/` directory exists yet.
- **Sound-relevant events:** send button listener 474 -> `submit()` 6294 (Python submit at
  6357/6367); turn end -> `setTurnBusy(false)` 6218-6224 (bridge `busy()` 6562); tool result ->
  `cardEnd()` 7723 ("ok"/"fail"); GitHub connected 4684-4693; connector test OK ~4483;
  all chat errors funnel through `append(..., K_ERROR, ...)` (6726, render branch 6827).

## Task 1 — In-app browser for general links

No new Activity/WebView needed; reuse the Browser page. File-by-file:

1. `MainActivity.java`
   - Add `openInAppBrowser(String url)`: if `BrowserUrls.inApp(url)`, set `browserUrl` text,
     `showPage(PAGE_BROWSER)`, `browserView.loadUrl(url)` (reuse `browserGo()` body, 9809-9828);
     otherwise fall back to `openExternalUrl(url)`.
   - Route the two general sites through it: docs link 4199 and docsUrl link 4999 (keep the
     existing try/catch + `chatNote` fallback).
   - **Leave 4537-4538 and 4621 untouched** (auth). Optionally wrap them in Custom Tabs (below).
   - Harden `openExternalUrl` (9881): refuse or sanitize `intent:` URIs
     (`Intent.parseUri(..., URI_INTENT_SCHEME)`, strip selector, add CATEGORY_BROWSABLE,
     `setComponent(null)`); today they go straight to `ACTION_VIEW`.
   - In `setupBrowser()` add explicit `setMixedContentMode(NEVER_ALLOW)`,
     `setAllowFileAccessFromFileURLs(false)`, `setAllowUniversalAccessFromFileURLs(false)`;
     keep JS on (general web needs it) but never add `addJavascriptInterface`; safe browsing
     stays at WebView default (on). Downloads keep the external handoff (9763).
2. `app/build.gradle.kts` — only if Custom Tabs is adopted:
   `implementation("androidx.browser:browser:1.8.0")`. **Not currently present; must be added.**
3. Optional Custom Tabs helper (new small `AuthTabs.java` or inline): `CustomTabsIntent` with
   `COLOR_SCHEME` from `Theme.isDark`, toolbar color `Theme.SURFACE`, no share state, no URL
   bar hiding; fall back to plain `ACTION_VIEW` when no browser supports it. Use at 4537/4621
   only. The `a0lite://` callback is unaffected (external browser still fires the VIEW intent).
4. Tests: `hosttest/BrowserUrlsTest.java` (rules unchanged), `tools/test_android_surfaces.py`,
   `tools/test_library_ui.py`, `tools/test_github_ui.py`, `tools/test_oauth.py`,
   `tools/test_github_device.py`. Emulator: docs link opens Browser page; GitHub sign-in and a
   Google-style OAuth still leave the app; `a0lite://oauth/callback` still lands in `onNewIntent`.

Auth-vs-general routing table:

| Call site | Kind | Route after change |
|---|---|---|
| MainActivity.java:4199 (library docs) | general | in-app Browser page |
| MainActivity.java:4999 (OAuth-app docs) | general | in-app Browser page |
| MainActivity.java:4537 (authorization_url) | auth | Custom Tabs / external (unchanged) |
| MainActivity.java:4621 (github.com/login/device) | auth | Custom Tabs / external (unchanged) |
| MainActivity.java:9891 (openExternalUrl) | handoff | external for non-http only (unchanged) |
| MainActivity.java:9147 (file open), 2119/7166 (share) | files | unchanged |

## Task 2 — UI redesign (additive, no feature removal)

Lowest-risk path: **do not change existing color hex values** (they are contrast-pinned by
`tools/host_tests.py` section E and referenced in `docs/ui-style.md`). Instead:

1. `Theme.java`: add spacing tokens `SPACE_XS=4, S=8, M=12, L=16, XL=24` (dp) and radius tokens
   (card 20, well 16, pill 22 — matching current Glass usage) plus a type scale note
   (title 16sp bold, body 15/16sp per font setting, meta 11-12sp). Views read them at paint
   time like colors; no caching across theme changes.
2. `MainActivity.java` paint/build methods: replace scattered `dip(2/6/10/12)` literals with
   the spacing tokens in `paintChrome`, `buildSettings`, library cards/detail, dialogs and
   sheets — one consistent 16dp screen edge, 8dp between rows, 12dp card padding. Keep the
   intentional compact card headers (29dp) and 48dp tap targets from `docs/ui-style.md`.
3. Dark/light parity: audit every `Theme.*` read has an `L_*` counterpart (they do today);
   keep `themes.xml` hex in sync with `Theme.java` (or move both into `colors.xml` +
   `values-night` — optional, higher risk; the manual `setTheme` at line 301 already works).
   Verify Settings > Theme Dark/Light/System recreate repaints all pages incl. terminal and
   browser (`paintTerminalAndBrowser` 705).
4. `Glass.java`: no behavior change; keep API 31+ blur + translucent fallback. Optionally
   centralize the `highlight()` constants as tokens.
5. `docs/ui-style.md`: append a v0.20.x section documenting spacing/type tokens; mark the
   stale v0.13 palette as historical.
6. Preserve every screen and feature: chat, skills, instructions, connectors, settings, about,
   tools, library, GitHub detail, terminal, browser, all dialogs/sheets/drawer rows.
7. Tests: `tools/host_tests.py` (section E must stay green), `tools/test_chat_ui.py`,
   `tools/test_library_ui.py`, `tools/test_github_ui.py`, `tools/test_terminal_ui.py`,
   `tools/test_android_surfaces.py`; screenshot both themes on emulator-5554.

## Task 3 — Sound effects (generated assets + SoundPool + off switch)

1. **Generator script** `tools/gen_sounds.py` (stdlib only: `wave`, `math`, `struct`):
   synthesizes four short 44.1kHz 16-bit mono WAVs into `app/src/main/res/raw/`
   (directory created by the script): `tap.wav` (~25ms soft 2kHz blip, fast exponential
   decay), `send.wav` (~80ms rising 600->900Hz sweep), `success.wav` (~150ms two-note major
   ding), `error.wav` (~120ms low dull double thud). Deterministic (seeded), peak-normalized
   to ~0.5, <20KB each. Run `python tools/gen_sounds.py`; **commit the generated WAVs** (the
   build needs them; the script is the source of truth). No emoji in any new UI string
   (emojiLint runs on preBuild).
2. **Playback** new `Sounds.java` (~100 lines): one `SoundPool`
   (`SoundPool.Builder`, maxStreams 4, `AudioAttributes` USAGE_ASSISTANCE_SONIFICATION /
   CONTENT_TYPE_SONIFICATION), preload the four ids in `MainActivity.onCreate`, `release()`
   in `onDestroy` next to the WebView teardown (8448). `play(context, id)` checks the pref
   and plays at volume ~0.35; throttle tap to >=60ms apart.
3. **Off switch**: prefs `"ui"` key `"sounds"` (boolean, default on). In `buildSettings()`
   Appearance section, right after the Motion row (838-845), add
   `settingsAdd("Sounds", on ? "On: subtle tap, send, success, error" : "Off", v -> { prefs.edit().putBoolean("sounds", !on).apply(); buildSettings(); })`
   — same pattern as Motion; `Sounds.play` reads the same key so no restart is needed.
4. **Hook points** (sounds complement the visual halo; there are no haptics to duplicate):
   - tap: `dispatchTouchEvent` ACTION_UP branch (536-538) when `touchTarget != null` —
     confirmed clicks only, never scroll/drag (do NOT hook the ACTION_DOWN pulse at 523).
   - send: `submit()` after a successful `boot.callAttr("submit", ...)` (6357 and 6367);
     not on STOP (`requestStop`).
   - success: `setTurnBusy(false)` (6221) for turn end; GitHub "connected" (4684);
     connector test OK (~4483). Optionally `cardEnd` "ok" (7723) — keep off by default to
     avoid a sound per tool call.
   - error: the single `K_ERROR` render branch in `append()` (6827) covers chat errors,
     failed submits and `report()`; add `oauthFailure` if it does not route through append.
5. Tests: optional `tools/test_sounds.py` asserting the four WAVs exist, parse (RIFF header,
   duration bounds) and regenerate byte-identically; existing suites unaffected. Emulator:
   toggle off -> silence; toggle on -> subtle sounds; rotate/recreate -> no leak or crash.

## Build & test commands

```sh
export PATH=/tmp/bin:$PATH ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk
bash ./gradlew :app:assembleSpike --console=plain        # debug line = spike build type
adb -s emulator-5554 install -r app/build/outputs/apk/spike/app-spike.apk
adb -s emulator-5554 shell am start -n ai.agentzero.a0lite.spike/ai.agentzero.a0lite.MainActivity
```

- `emojiLint` runs on preBuild (`python tools/emoji_lint.py .`, `app/build.gradle.kts:117-123`);
  `python` must be on PATH (`/tmp/bin`). UI strings: no pictograph emoji; icons are vectors.
- Host suites: `python3 tools/host_tests.py` plus the relevant `tools/test_*.py` named above.
  Pure-Java rules: `javac hosttest/BrowserUrlsTest.java app/src/main/java/ai/agentzero/a0lite/BrowserUrls.java -d hosttest/out && java -cp hosttest/out BrowserUrlsTest`.
- **Known pre-existing failures — do NOT fix:** `tools/test_android_tools.py` (Ask-mode
  timeout) and `tools/test_plan_allowlist.py` (checks 33/34).
- Keys/keystores live OUTSIDE the repo (`~/.vibe/keystores/signing.properties` or
  `SIGNING_PROPERTIES`); never commit keys or build folders. Per `handoff.md`, any commit,
  push, tag or release needs explicit user approval (AGENTS.md's release rule is gated by it).

## Risks & mitigations

1. **OAuth regression** — routing an auth URL into the WebView breaks Google's embedded-browser
   policy and the `a0lite://` callback. Mitigation: only 4199/4999 change; 4537/4621 stay
   external; verify device flow + callback on emulator before/after.
2. **Theme/test breakage** — color changes fail `host_tests.py` section E contrast pins and UI
   suites that pin strings/structure. Mitigation: additive spacing/type tokens only, no hex
   changes; run all named suites; update `docs/ui-style.md` in the same change.
3. **Sound noise/lifecycle** — tap sounds on every scroll, or a SoundPool leak across theme
   recreates. Mitigation: hook ACTION_UP on clickable targets only, throttle, low volume,
   preload once / release in `onDestroy`, persisted off switch.
4. **WebView attack surface** — JS is on for general web. Mitigation: no JS bridge, file/content
   access off, mixed content never, sanitize/refuse `intent:` in `openExternalUrl`, downloads
   handed to the system; auth never enters the WebView.
5. **Process risk** — uncommitted work exists on the branch; generated WAVs and any new
   dependency must be committed deliberately, and nothing is pushed/released without approval.
