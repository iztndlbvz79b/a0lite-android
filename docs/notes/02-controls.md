# Step 2 notes - coordinate browser controls (REQ A), baseline e215370

Scope: the four coordinate tools only. REQ B (persistent cursor) and REQ C (canvas test
page) were NOT touched. All changes uncommitted on branch terminal-spike.

## What was implemented

- `BrowserCoords.java`: pure helpers `shotToView`, `inShotBounds`, `aspectDrift`,
  `overlayPoint` (no Android imports; host-tested).
- `BrowserBridge.java`:
  - `ShotMeta {shotW, shotH, viewW, viewH, generation, url}` recorded as `volatile
    lastShot` at the end of `saveScreenshot()` (success only). `Shot` now carries the
    capture-time view dims + generation; screenshot JSON adds `view_width`/`view_height`
    and its `generation` is now the CAPTURE-time generation (was the live value at save
    time; normally identical).
  - `controlProbe()`: one evaluateJavascript returning url/title/generation +
    `password_present` (querySelector('input[type=password]') presence) +
    `focused_tag`/`focused_type` (activeElement attributes ONLY). Never reads `.value`.
  - `tapXY(x, y)`: finger DOWN, UP after 70 ms via Handler, ripple, 500 ms settle,
    basicMetadata + x/y echo.
  - `mouseMove(x, y)`: ACTION_HOVER_MOVE + TOOL_TYPE_MOUSE + SOURCE_MOUSE via
    `dispatchGenericMotionEvent`; if it returns false, documented fallback ACTION_MOVE +
    TOOL_TYPE_MOUSE via dispatchTouchEvent. Result includes `hover_fallback`. 300 ms settle.
  - `drag(x1, y1, x2, y2, durationMs)`: DOWN, `steps = clamp(round(duration/16), 2, 120)`
    interpolated MOVEs posted at absolute times (`postAtTime`, ~16 ms cadence, capped),
    UP at the end, 500 ms settle. Duration clamped 50..5000 in Java AND Python.
  - `key(name, holdMs)`: named-key table (enter, tab, escape, backspace=DEL,
    delete=FORWARD_DEL, space, arrow*, home/end=MOVE_HOME/END, pageup/down, shift,
    control, alt, meta, f1-f12) or ONE printable char via
    `KeyCharacterMap.load(VIRTUAL_KEYBOARD).getEvents` (shift meta preserved). All DOWNs
    now, all UPs (reverse order) after hold_ms (clamped 0..5000), 300 ms settle. No
    auto-repeat. Echoes only the model-supplied key name + hold_ms. No screenshot needed
    (no coordinates), but the approval probe still gates it.
  - Cancellation: `Op` is now an inner class with `volatile Runnable onCancel`; `fail()`
    posts the hook to the UI thread before counting the latch down. Touch ops use a
    `Gesture` (per-op token; every posted step checks `op.done`): early exit dispatches
    exactly ONE ACTION_CANCEL if DOWN was sent and UP was not, then
    `removeCallbacksAndMessages(token)`. Key ops release with ACTION_UP on cancel.
    Timeout/Stop/rotation (`close()` -> `cancelAll()`) all route through `op.fail`.
    No UI-thread sleeps anywhere.
  - `shotPoint()` fail-closed order: no shot -> "take browser_screenshot first;
    coordinates are screenshot pixels"; generation mismatch -> "screenshot is from a
    previous page; take a new browser_screenshot"; URL mismatch -> "screenshot is from a
    different URL; take a new browser_screenshot"; out of bounds -> "coordinates are
    outside the screenshot; use pixels within W x H from browser_screenshot" (REJECTED,
    never clamped; NaN/inf fail the bounds test); aspect drift > 1% -> "view resized
    since the screenshot; take a new browser_screenshot".
- `browser_tools.py`: four `@tool` registrations (schemas below), shared
  `_coordinate_action()` = probe -> approval policy -> `_call(method, ..., timeout)`.
  Python validates finite numbers (bools/strings rejected), clamps duration/hold,
  validates key names. Timeouts: tap/move 30 s; drag 30 + duration/1000; key 30 +
  hold/1000 (Java: 25 s + duration/hold). `safe_browser_title` entries added.
- `android_tools.py`: the four names added to `_WRITE_TOOLS` (serialized). NOT in
  `_CORE_TOOLS` (tool_search-discoverable). `_ASK_ONCE`/`_owner` unchanged (browser row).
- `MainActivity.java`: four sink delegates for parity (browserTapXY/browserMouseMove/
  browserDrag/browserKey); Python uses BrowserBridge.active() as before. DEBUG dispatch
  gate untouched.
- `docs/tools.md`: new tool-table row + coordinate-safety paragraph.

## Coordinate mapping (the crux)

`vx = sx * viewW_now / shotW`, `vy = sy * viewH_now / shotH` - pure per-axis scale, NO
getScale()/density term (the capture bitmap already is view pixels). MotionEvent uses
view-local `(vx, vy)` directly. Cursor overlay point = `overlayPoint(vx, vy,
view.getLeft(), view.getTop())` - the offset term is cursor-only. Aspect drift =
`|shotAspect - viewAspect| / max(...)`, tolerance 0.01 (boundary accepted, > rejected).

## Approval policy (exact keys)

- All four: ordinary path = `ask_once("browser_<tool>", card)` on the browser Settings
  row (default ask once per chat; allow/deny honored; plan mode blocked; `_off()` gate).
- Sensitive path (FIRST coordinate action per `(generation, url)`, OR password input
  present anywhere on the page, OR browser_key with focused_type == "password"):
  `_permit(..., sensitive=True)` -> unique key `browser_action_<time.monotonic_ns()>`,
  six-arg `approval_required=True` card (Allow once / Deny only; chat grant cannot
  satisfy it). State: `_control_first_done: set[(generation, url)]`, marked only after an
  allow. Cleared on `extensions.agent.restart`, `set_engine_for_tests`, and when a probe
  reports a generation LOWER than the max seen (bridge restart after rotation re-arms
  the first-action card). Password presence is probed EVERY action (not cached per
  generation: dynamic DOM can add a password field; cost is one evaluateJavascript).
- Cards carry coordinates/key name + url + a "value is never shown" note; never a value.
  Results are `_action_frame` (frame_untrusted + redact_text) with settled
  url/title/generation + arg echo + "Call browser_screenshot to see the result."

## Schemas

- browser_tap_xy(x:number, y:number) - both required.
- browser_mouse_move(x:number, y:number) - both required.
- browser_drag(x1, y1, x2, y2:number required; duration_ms:int default 300, 50..5000).
- browser_key(key:string required - allowlist name or one printable char;
  hold_ms:int default 60, 0..5000).
Defaults follow the PLAN's table (300/60), not the lead message's "e.g." 500/0.

## Cursor feedback (existing API only, lifecycle UNCHANGED)

showAt labels: "Clicking" (tap), "Hover" (move), "Dragging" (drag); ripple on tap/UP.
Drag cursor re-showAt every 4th MOVE and at UP (showAt restarts the 300 ms glide, so it
lags the path; step 3's trackTo fixes this). browser_key does not move the cursor (no
coordinate; "Key" label at last position needs step 3's setLabel). The per-op hide in
operation() finally, pageStarted hideImmediate, and PixelCopy hide-forever are all
untouched - step 3 owns them. The new ops ride the same operation() pattern, so step 3's
hide-point removals apply to them automatically.

## Tests

- hosttest/BrowserCoordsTest.java: 6 -> 32 checks (shot identity/downscale/rounding/
  resize, bounds edges + NaN/inf, zero-size guards, aspect 1% boundary/keyboard/
  rotation, overlay offset). PASS.
- tools/test_browser_controls.py: NEW, 96 checks - schemas/registration/write class/
  tool_search discovery, finite-number rejection, duration/hold clamps + defaults, key
  name validation/case, five fail-closed shot errors, framing/echo/hint/titles,
  first-action six-arg card, ordinary card then chat grant, new generation/url re-ask,
  password-page escalation (3 actions -> 3 cards), key focus probe policy, deny,
  generation-regression re-arm, plan mode + off gate + schema drop, timeout scaling,
  Java source pins (ShotMeta, hover/fallback, MOVE chain cap, ACTION_CANCEL + onCancel +
  removeCallbacksAndMessages, KeyCharacterMap, no Thread.sleep, probe/key never .value,
  zero addJavascriptInterface, DEBUG gate). PASS.
- tools/test_agent_browser.py: 102/102 unchanged. host_tests.py (section E),
  test_sounds.py, test_chat_ui.py, test_android_surfaces.py, emoji_lint.py: all PASS.
  BrowserUrlsTest 126 checks PASS. git diff --check clean; new/changed Java ASCII-only.
- Known pre-existing failures NOT fixed: test_android_tools.py check 16 (Ask-mode
  timeout; 112 pass / 1 fail; check 13's _ASK_ONCE expectation unchanged and passing).
  test_plan_allowlist.py: NOTE - baseline e215370 actually fails TWO checks (33 and 34,
  both "tr a-z A-Z < f" redirection), verified in a pristine worktree; the lead's "33/34"
  note understates it. Not caused by this step.

## Build

`bash ./gradlew :app:assembleDebug --console=plain` -> BUILD SUCCESSFUL.
APK: app/build/outputs/apk/debug/app-debug.apk, 30,806,309 bytes,
SHA-256 1b60d0b5980b1b6112eedb30b988c12659630d4177346eaa663b527c8409b94f.

## Emulator smoke (emulator-5554, 720x1280 @320dpi, WebView view 656x1000)

Installed -r alongside the spike app (spike untouched). Temporary run-as config
pre-grant {"tools":{"browser":{"enabled":true,"permission":"allow"}}} at
files/.a0lite/config/.a0lite/config.json was REMOVED afterwards (default ask restored).
Via DEBUG a0lite_tool intents:
- browser_open example.com: ok, generation 2.
- browser_screenshot: 656 x 1000 PNG (factor 1 here: view <= 1280).
- browser_tap_xy (328, 500) page center: ok, settled, no navigation.
- browser_tap_xy (328, 914) on "Learn more" (located by pixel-cluster analysis of the
  PNG; this model has no image input): NAVIGATED to
  https://www.iana.org/help/example-domains, generation 3. Coordinate pipeline verified
  end-to-end on device.
- Repeat tap with the old shot: "Error: screenshot is from a previous page; take a new
  browser_screenshot" (fail-closed verified on device).
- Fresh shot then tap x=700: "Error: coordinates are outside the screenshot; use pixels
  within 656 x 1000 from browser_screenshot".
- browser_mouse_move (300, 400), browser_drag (200,600)->(400,300) 400 ms,
  browser_key enter hold 100: all ok with settled metadata. Page-level event assertions
  (mousemove vs pointermove, touch counts, key hold timing) await the step-4 canvas page.
The browser page was left on iana.org; no chats were touched.

## Open issues / handoff

For step 3 (cursor): hide points and PixelCopy restore are untouched as agreed; drag
cursor lag (showAt glide restart) is the main thing trackTo should fix; browser_key
needs setLabel("Key") at the last position; the new ops already use overlayPoint for
cursor space and view-local for dispatch, so cursor and input agree by construction.
For step 4 (tester): verify hover delivery (hover_fallback flag in the mouse_move
result says which path was used), shifted-char getEvents on device ('A'), drag
touchcancel on Stop mid-drag, keyboard-resize aspect rejection, and the first-action /
password approval cards on device (smoke used a temporary allow grant). The
generation-regression heuristic re-arms first-action cards after rotation; if step 3
changes generation semantics, revisit `_control_max_generation` in browser_tools.py.
No canvas test page or __canvas_test_page branch was added (step 4 owns it).
