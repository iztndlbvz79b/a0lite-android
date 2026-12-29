# Handoff — browser coordinate controls + persistent cursor

Branch `terminal-spike`. Baseline commit **e215370** ("Add agent browser tools, native
cursor overlay, and safety layer"). All work below is **UNCOMMITTED** on top of that
baseline. No push/tag/release has been performed (requires explicit user approval).

Companion docs: `docs/PLAN-browser-controls.md` (design), `docs/notes/01-planner.md`,
`02-controls.md`, `03-cursor.md`, and [04-tester.md](notes/04-tester.md) (recovered device-test results).

## Pipeline status

| Step | Role | Model / provider | Status |
|---|---|---|---|
| 1 | Planner (read code, write plan, no edits) | qwen4-max / bailian-key-2 | DONE |
| 2 | Controls: 4 coordinate tools | qwen4-max / bailian-key-2 | DONE |
| 3 | Persistent task-long cursor | qwen4-max / bailian-key-2 | DONE |
| 4 | Tester: canvas page + device tests | qwen4-max / bailian-key-2 | Results recorded; open failures and incomplete checks |
| 5 | Reviewer: bugs/security, fix, rebuild | high-tier on keys 1–6 | PENDING |

Provider note: the original `bailian` provider's credentials failed (AUTH 401/403), so
per explicit user instruction the pipeline uses high-tier models on `bailian-key-1..6`
(`qwen4-max` on key-2; `qwen-max` on keys 1/3/4/5). A first cursor attempt on
key-1/qwen-max produced a corrupted report and no changes; it was retried successfully
on key-2/qwen4-max. The originally requested kimi-k3.1-pro / qwen3.8-max / glm-5.4 were
only authorized under the broken `bailian` provider and were substituted as above.

## What is implemented

### Req A — coordinate controls (step 2)
Four tools in `browser_tools.py`, dispatched natively to the WebView via
`BrowserBridge.java` (real Chromium input pipeline, so canvas JS handlers receive
trusted touch/mouse/pointer/key events):
- `browser_tap_xy(x, y)` — finger DOWN/UP ~70 ms.
- `browser_mouse_move(x, y)` — ACTION_HOVER_MOVE + TOOL_TYPE_MOUSE via
  dispatchGenericMotionEvent; documented ACTION_MOVE+MOUSE fallback (`hover_fallback`
  flag in the result says which path fired).
- `browser_drag(x1, y1, x2, y2, duration_ms=300, 50..5000)` — interpolated MOVE chain
  (~16 ms, <=120 steps) via postAtTime; ONE ACTION_CANCEL on early exit.
- `browser_key(key, hold_ms=60, 0..5000)` — keyCode table or one printable char via
  KeyCharacterMap.getEvents; DOWN, hold, UP; never returns a field value.

Coordinate space = **browser_screenshot pixels**. `ShotMeta {shotW,shotH,viewW,viewH,
generation,url}` recorded at capture. Mapping `vx = sx*viewW_now/shotW` (pure per-axis
scale, no density/zoom term). MotionEvent uses view-local coords; the cursor overlay
adds view.getLeft()/getTop() (`BrowserCoords.overlayPoint`). Fail-closed: no shot /
generation mismatch / URL mismatch / out-of-bounds (REJECTED, never clamped; NaN/inf
fail) / aspect drift >1% (keyboard adjustResize). Pure helpers in `BrowserCoords.java`
(`shotToView`, `inShotBounds`, `aspectDrift`, `overlayPoint`, `clampPoint`), host-tested.

Safety: all four are WRITE tools on the `browser` Settings row (default ask once per
chat; plan mode blocked; serialized). FIRST coordinate action per (generation,url) ->
six-arg `approval_required=True` card (Allow once / Deny only; unique
`browser_action_<ns>` key). Password input present anywhere on page -> EVERY action
asks. `browser_key` with password focus -> asks every time. Probe reads element TYPES
only, never `.value`. Results untrusted-framed + redacted. Zero addJavascriptInterface.

### Req B — persistent cursor (step 3)
`AgentCursorView.java` + `BrowserBridge.java` lifecycle:
- The requested visual change is from a ring-and-dot marker to an arrow pointer. The step 2–4 device observations below are **pre-arrow** evidence, not visual acceptance of the new cursor.
- Task = agent driving the browser, first op until task end. `taskActive`/`turnRunning`
  volatile flags. START on every operation(); END on turnDone() / setTurnBusy(false) ->
  turnBusy(false) / cancelAll()+Stop / showPage away from browser -> endTask() /
  close()+onDestroy.
- Removed per-op hide and pageStarted hide (navigation keeps position, clears label).
- DEBUG model-free path: shows during ops, persists between ops, 30 s idle safety net
  (`IDLE_HIDE_MS`) hides when no turn is running and no new op arrives; immediate on
  Stop/page-leave/close.
- `trackTo(x,y)` sets position directly on EVERY drag MOVE (fixes glide-restart lag);
  `setLabel`, `hasPosition`, `resume`, `resumeAfterShot`, `disposed` no-op guards.
- Glide 300 ms retargets smoothly from current position; reduced motion snaps (drag
  tracking still updates). Labels: Clicking / Hover / Dragging / Typing (key uses
  Typing + resume; centre placement if never positioned).
- Non-touch-blocking: clickable=false, focusable=false, onTouchEvent=false, a11y=no.
- Screenshot exclusion: WebView.draw captures only the WebView (sibling overlay
  excluded by construction, no hide/flicker). PixelCopy hides before capture then
  `resumeAfterShot()` on success/failure/catch (fixes the old hide-forever bug).
- Task does NOT survive rotation (bridge closed, cursor disposed, fresh generation 0).

### Req C — canvas test page (step 4)
`app/src/main/assets/canvas_test.html` + a BuildConfig.DEBUG-gated `__canvas_test_page`
(and `__canvas_dump`) branch in the MainActivity a0lite_tool intent dispatch: loads
about:blank then evaluateJavascript document.open/write/close of the asset. The page
logs touch/mouse/pointer/key events to window.__log, a visible <pre>, and document.title
counters. Local HTTP server was rejected (targetSdk 36 cleartext to 127.0.0.1 blocked);
file:// refused by BrowserUrls guards. DEBUG-only; release never exposes it.

## Builds (debug APK after each coding step)

`export PATH=/tmp/bin:$PATH ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk;
bash ./gradlew :app:assembleDebug --console=plain` -> `app/build/outputs/apk/debug/app-debug.apk`
(package `ai.agentzero.a0lite`, installs ALONGSIDE the spike app).

| After step | Size (bytes) | SHA-256 |
|---|---|---|
| 2 controls | 30,806,309 | 1b60d0b5980b1b6112eedb30b988c12659630d4177346eaa663b527c8409b94f |
| 3 cursor | 30,806,309 | 34c7bbe26826f65434376d9794b4f23f2cf6d107fa97eb9f7043994176f08c2e |
| 4 tester (pre-arrow) | 30,806,378 | f179c73be30b51333fe200282999641a7aba0adb4c27030c4c33daddc5cdc581 |

## Host tests (step 4, pre-arrow)

test_agent_browser 102/102; test_browser_controls 96/96; test_browser_cursor 85/85;
host_tests (section E contrast 14/14); test_sounds; test_chat_ui; test_android_surfaces;
emoji_lint; BrowserCoordsTest 40; BrowserUrlsTest 126; git diff --check clean.

KNOWN PRE-EXISTING failures — DO NOT FIX (verified pre-existing at baseline e215370):
- tools/test_android_tools.py check 16 (Ask-mode timeout).
- tools/test_plan_allowlist.py checks **33 AND 34** (both "tr a-z A-Z < f" redirection).
  NOTE: baseline fails TWO checks, not one; earlier "33/34" wording understated it.

## Emulator verification so far (emulator-5554, 720x1280 @320dpi, WebView 656x1000)

Step 2: browser_open example.com -> screenshot 656x1000 -> tap_xy(328,914) on "Learn
more" NAVIGATED to iana.org (generation 3). Stale-shot tap and x=700 tap rejected
fail-closed with exact errors. mouse_move/drag/key all ok. Coordinate pipeline verified
end-to-end on device.

Step 3 (pure-Python PNG accent-cluster analysis; model has no image input): cursor ring
persists identically at +1.5/+5.5/+9.5 s between actions and across key/screenshot ops;
drag centroid tracks path (fraction ~0.33->0.75->endpoint); key holds position; Stop
mid-5s-drag cancels + hides; cursor survives navigation to iana.org; idle net hides after
~33 s; first-action Allow-once card + 120 s timeout exercised; keyboard-resize fail-closed
rejection fired; user tap at cursor position left ring intact (non-blocking). Screenshot
with cursor visible = 0 accent pixels, byte-identical to cursor-less shot.

Step 4: canvas taps, native hover, drag, key identity and hold timing were observed.
Reduced-motion drag tracking and timed Stop passed. The blank-page screenshot test
did **not** establish overlay exclusion: three captures contained 692 accent pixels
each. First-action approval, rotation recovery, and back navigation also need follow-up.
See [tester results](notes/04-tester.md) for what each run actually established.

## Bugs / issues found by the subagents

### Fixed during the pipeline
1. (Step 3, found ON DEVICE) browser_key after an idle-hide only labelled a GONE cursor
   view — fixed with `resume()` (re-show at last position).
2. (Step 3) PixelCopy screenshot path hid the cursor FOREVER — fixed with
   `resumeAfterShot()` on success/failure/catch, guarded by taskActive && !closed.
3. (Step 3) Drag cursor lagged the path (showAt restarted the 300 ms glide every 4th
   MOVE) — fixed with `trackTo()` on every MOVE.
4. (Step 2->3) browser_key left the cursor unmoved/unlabeled — fixed with
   setLabel("Typing") + resume; centre placement if never positioned.
5. (Step 3) Tiny-view clamp could invert the range (<32dp view) — `clampPoint` caps
   margin at half the size.

### Open limitations / risks (for reviewer + tester)
A. **Config-level `allow` bypasses the sensitive first-action card.** ask_once returns
   at mode==allow BEFORE approval_required, so a user who sets the browser row to Allow
   skips ALL cards including the sensitive first-coordinate-action gate. Existing
   step-2 semantics, unchanged. Security-relevant — reviewer to assess whether the
   sensitive gate should override a config-level allow.
B. **Hover:** this emulator delivered page-level mousemove and mouse pointermove with
   no button down. Behavior on other WebView builds is not established.
C. **Key compatibility:** shifted `A` arrived with Shift, but `KeyboardEvent.code`
   was empty for all four tested keys. Handlers that require physical codes may not work.
D. **Canvas pixels cannot be content-classified** (password-adjacent taps, canvas "Pay"
   buttons). Residual risk; mitigated by first-action approval + password-presence
   escalation + key-focus probe. Documented limitation.
E. **Generation-regression re-arm:** after rotation the bridge restarts at generation 0,
   which re-arms the first-action approval card (by design). Revisit
   `_control_max_generation` in browser_tools.py if generation semantics ever change.
F. **Task does not survive rotation** (bridge closed, cursor disposed, fresh state) —
   acceptable, documented.
G. **DEBUG idle net:** dispatched ops >30 s apart show the cursor hidden in between (by
   design). Keep test sequences tight.
H. **DEBUG dispatch hook callable by any app in debug builds** (permission gate still
   applies); strictly BuildConfig.DEBUG-gated, never in release.
I. **Tap hold ~70 ms** may be too short for long-press canvas handlers; not in v1 schema
   — expose a hold param later if required.
J. **Password-presence probe runs every action** (one evaluateJavascript) rather than
   cached per generation — chosen for dynamic DOM that can add a password field; cost
   trade-off.

### Process issues
- `bailian` provider AUTH 401/403 -> substituted high-tier models on bailian-key-N.
- key-1/qwen-max cursor attempt: corrupted report, no changes -> retried on key-2/qwen4-max.

## Working tree (uncommitted)

Modified: AgentCursorView.java, BrowserBridge.java, BrowserCoords.java, MainActivity.java,
android_tools.py, browser_tools.py, docs/tools.md, hosttest/BrowserCoordsTest.java.
New: assets/canvas_test.html, docs/PLAN-browser-controls.md, docs/notes/,
tools/test_browser_controls.py, tools/test_browser_cursor.py.
Untracked build artifacts (do NOT commit): hosttest/out/*.class.

## How to continue / constraints

- Start from the open checks in [04-tester.md](notes/04-tester.md). Verify screenshot
  exclusion on the fallback path and repeat approval tests from a fresh page with a
  confirmed screenshot. Do not treat the step-4 host passes as device sign-off.
- Device testing: install -r app-debug.apk on emulator-5554 (package ai.agentzero.a0lite)
  ALONGSIDE the spike app. NEVER uninstall/touch ai.agentzero.a0lite.spike or any chats
  (the spike keystore is gone; uninstalling would wipe chats). Effective grant roots:
  files/workspace/.a0lite/config.json + the HOME/config mirror (HOME alone unreliable).
  Remove temp grants afterwards. Keep DEBUG op sequences <30 s apart.
- ASCII-only in new/changed Java and UI strings (emojiLint preBuild). No new
  dependencies/permissions. Do not fix the two known pre-existing failures.
- No commit/push/tag/release without explicit user approval. When committing, exclude
  keys and build folders (hosttest/out/*.class, .gradle/, build/, app/build/).
