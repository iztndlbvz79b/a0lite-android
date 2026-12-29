# Plan: coordinate browser controls, persistent task cursor, canvas test page

Inspection-only plan for branch `terminal-spike`, baseline HEAD `e215370`. No app source is
changed by this document. Line refs are to that HEAD. New work: REQ A (four coordinate
tools), REQ B (task-long cursor), REQ C (local canvas test page + assertions).

## 1. Overview

Add `browser_tap_xy`, `browser_mouse_move`, `browser_drag`, `browser_key` so a model can
drive CANVAS pages (no DOM refs) using the pixel coordinates it sees in
`browser_screenshot`. Input is delivered as native `MotionEvent`/`KeyEvent` sequences to
the WebView so canvas JS handlers (touch/mouse/key/pointer listeners) receive real events.
The native cursor stops hiding after each action and stays visible for the whole task,
gliding between targets and following drag paths. A debug-only local canvas test page
records every event so each control is assertable on emulator-5554 without a model.

## 2. Current architecture findings (what to reuse)

### Screenshot coordinate space and scale (the crux)
- `BrowserBridge.screenshot()` (`BrowserBridge.java:706-724`) creates the bitmap at
  EXACTLY the WebView view size: `Bitmap.createBitmap(view.getWidth(), view.getHeight(),
  ARGB_8888)` then `view.draw(new Canvas(bitmap))` (:715-717). Bitmap pixels are therefore
  WebView VIEW pixels, view-local (origin at the WebView's top-left), already including
  density and pinch zoom. The `Shot` holder (:98-108) carries the live url/title.
- Blank-draw fallback `pixelCopy()` (:613-634) copies the WebView's window rect
  (`getLocationInWindow`) into the SAME view-sized bitmap, so its pixels are also
  view-local. It hides the cursor first (:616-619) and never restores it.
- `saveScreenshot()` (:636-704) downscales UNIFORMLY: `factor = min(1, 1280/max(w,h))`
  (:647), then a 0.8x shrink loop until PNG <= 1.5 MB or longest side <= 320 (:660-676).
  The returned `width`/`height` (:684-685) are the FINAL scaled dimensions. The result does
  NOT include the view size today, and the bridge keeps no record of the last shot.
- Consequence: screenshot px -> view px is a pure per-axis scale, NO density/zoom term:
  `vx = sx * viewW / shotW`, `vy = sy * viewH / shotH`. At capture time `viewW/shotW` is
  exactly `1/factor_total` (modulo rounding). CSS<->view conversion (density x zoom) is a
  SEPARATE concern handled by `WebView.getScale()` in the existing DOM path.

### Existing coordinate helper and cursor space
- `BrowserCoords.viewPoint()` (`BrowserCoords.java:16-22`):
  `x = (cssX - vpOffsetX) * webScale + viewOffsetX`. The recent fix (comment :9-15):
  `getBoundingClientRect()` is viewport-relative, so WebView scroll is NOT subtracted.
  Pinned by `hosttest/BrowserCoordsTest.java` (reflection style, 6 checks).
- `BrowserBridge.point()` (:425-433) passes `view.getLeft()/getTop()` as the offset:
  that is the CURSOR OVERLAY space. The cursor is a `match_parent` SIBLING of the WebView
  in the same FrameLayout (`activity_main.xml:1030-1058`), so overlay coords = view-local
  coords + WebView left/top (both 0 in this layout, but keep the term).
- IMPORTANT: `MotionEvent` dispatched to `WebView.dispatchTouchEvent()` uses VIEW-LOCAL
  coords: do NOT add left/top there. Only the cursor position adds the offset.

### Cursor lifecycle today (hide-after-each-action)
- `AgentCursorView.java`: glide 300 ms (`GLIDE_MS` :15), `showAt()` :62-93 (16 dp clamp,
  snap when `Motion.enabled()` false), `transitionDuration()` :95-97, `ripple()` :100-117,
  `hide()` :119-123 (fade), `hideImmediate()` :125-129, `dispose()` :131-134.
  Non-blocking: `setClickable(false)` :51, `onTouchEvent()` returns false :176-179,
  `importantForAccessibility=no` (layout :1056).
- Hide points: `operation()` finally hides when no op is in flight
  (`BrowserBridge.java:177-185`); `stopUi()` :206-209; `cancelAll()` :222-228;
  `turnDone()` :232-239 (wired from `browser_tools.py:86-88`
  `@after("extensions.agent.turn")`); `pageStarted()` :253-259 (generation++ AND
  hideImmediate); `showPage()` away from browser (`MainActivity.java:1888-1890`);
  `onDestroy` dispose (:8666-8669).

### Threading / single-flight / cancellation
- `BrowserBridge.operation(timeoutMs, UiTask, Mapper)` (:130-187): `busy` CAS single-flight
  (:136, "browser busy"), `cancelEpoch` registration race guard (:134, :141), worker blocks
  on `Op.latch` (:155, `TIMEOUT_MS` 25 s :29 / `OPEN_TIMEOUT_MS` 40 s :30), UI work via
  `runUi` (:114-120); timeout/cancel -> `stopUi` (stopLoading + hideImmediate + busy false).
  `cancelAll()` (:215-230) is the Stop/turn-end entry; `close()` (:241-250) on `onDestroy`.
- Python: `_call()` (`browser_tools.py:91-117`) = `run_in_executor` + `asyncio.wait_for`
  (`TIMEOUT` 30 s :22); `CancelledError`/timeout -> `_detach("cancelAll")`. Approvals settle
  on the free session loop (`android_tools.ask_once` :247-276). Never block the loop or UI.
- Rotation: manifest has NO `configChanges` (`AndroidManifest.xml:15-19`), so rotation
  recreates MainActivity; `onDestroy` (:8646-8688) closes the bridge (cancels ops), disposes
  the cursor, destroys the WebView. `windowSoftInputMode="adjustResize"` (:19) means the
  keyboard RESIZES the WebView between a screenshot and a later tap.

### Dispatch, safety, testing hooks
- DOM actions use `evaluateJavascript` only; zero `addJavascriptInterface` (pinned by
  `tools/test_agent_browser.py:375`). Click = `el.click()` after cursor glide
  (`BrowserBridge.click` :435-472); no touch injection exists yet.
- Safety: `_WRITE_TOOLS`/`_READ_TOOLS` (`android_tools.py:49-51`), `_owner()` maps
  `browser_*` -> `browser` row (:111-122), default ask once per chat (`_ASK_ONCE` :52);
  sensitive actions use unique key `browser_action_<ns>` + `approval_required=True`
  (`browser_tools._permit` :233-240; chat grant cannot satisfy it,
  `android_tools.py:260, :286-288`). `classify_action` :174-190 fails closed on missing
  metadata. Untrusted framing `frame_untrusted` :193-202; `redact_text` everywhere.
- URL guards: `BrowserUrls.inApp` = http/https/about only (`BrowserUrls.java:63-66`);
  `browser_open` additionally requires http/https (`BrowserBridge.open` :321-332).
  NO `networkSecurityConfig`/cleartext flag in the manifest -> with targetSdk 36,
  `http://127.0.0.1` is BLOCKED by default (ERR_CLEARTEXT_NOT_PERMITTED).
- DEBUG model-free dispatch: `dispatchAgentToolIntent`/`runAgentTool`
  (`MainActivity.java:4809-4866`, `BuildConfig.DEBUG`-gated, extra `a0lite_tool`, logcat
  `a0lite-tooltest`) -> `boot.tool_invoke` (`boot.py:188-220`, `tools.run`, 180 s future).
  Stop: `requestStop()` (:6421-6448) -> `cancelAll()` + `boot.stop`; `android.py:1459-1461`
  also calls `cancelAll`. Browser Stop button visibility: `applySendMode` :6384-6387.

## 3. REQ A - four coordinate tools

### Canonical coordinate space and mapping formula
Canonical space = `browser_screenshot` PIXELS (the returned `width` x `height`).
- Bridge records the last shot: `volatile ShotMeta {int w, h, viewW, viewH, generation}`
  set at the end of `saveScreenshot()` (final scaled dims + the view size at capture).
  Also add `view_width`/`view_height` to the screenshot JSON for transparency.
- Mapping (new pure helper, host-tested):
  `vx = sx * viewW_now / shotW`, `vy = sy * viewH_now / shotH`
  (`BrowserCoords.shotToView(sx, sy, shotW, shotH, viewW, viewH)`).
  No `getScale()`/density term: the bitmap is already view pixels. Cursor overlay point =
  `(vx + view.getLeft(), vy + view.getTop())` (reuse `viewPoint` with scale 1 or a new
  `overlayPoint` helper). MotionEvent/KeyEvent use `(vx, vy)` view-local.
- Fail-closed preconditions (Java, before any dispatch):
  1. no recorded shot -> error "take browser_screenshot first; coordinates are screenshot pixels";
  2. `generation != shotMeta.generation` -> error "screenshot is from a previous page; take a new browser_screenshot" (mirrors stale-ref policy);
  3. out of bounds (`x < 0 || x >= shotW`, same for y) -> REJECT, never clamp (a clamped tap hits the wrong target);
  4. view aspect ratio changed > 1% since capture (keyboard/resize reflow) -> error "view resized; take a new browser_screenshot". Uniform per-axis scaling otherwise.
- New `BrowserCoords` methods (no Android imports): `shotToView`, `inShotBounds`,
  `overlayPoint`. Extend `hosttest/BrowserCoordsTest.java`: identity; 1080x1920 view ->
  720x1280 shot, shot(360,640) -> view(540,960); rounding; bounds edges; zero-size guard.

### Canvas dispatch: native MotionEvent/KeyEvent (recommended)
Synthetic JS `Event` dispatch is rejected: untrusted (`isTrusted:false`), many canvas
engines ignore it, and it cannot produce real touch/pointer sequences or key hold timing.
Native dispatch into the WebView reaches Chromium's real input pipeline, which synthesizes
touch AND compatibility mouse AND pointer events for page listeners.
- `browser_tap_xy`: UI thread, `MotionEvent.obtain(downTime, eventTime, ACTION_DOWN, vx, vy,
  0)`, `setSource(SOURCE_TOUCHSCREEN)`, tool type FINGER, `webView.dispatchTouchEvent(ev)`;
  `ui.postDelayed(~70 ms)` -> ACTION_UP (SAME downTime, fresh eventTime); recycle after
  dispatch. Chromium emits touchstart/touchend + mousedown/mouseup/click. Settle ~500 ms,
  then `basicMetadata`.
- `browser_mouse_move`: hover without press = ACTION_HOVER_MOVE, tool type MOUSE,
  `setSource(SOURCE_MOUSE)`, buttonState 0, via `webView.dispatchGenericMotionEvent(ev)`
  (hover is a generic motion event, not a touch action) -> mousemove/pointermove, buttons 0.
  Fallback if a build drops hover: ACTION_MOVE + TOOL_TYPE_MOUSE via dispatchTouchEvent
  (test page asserts which path lands).
- `browser_drag`: DOWN at (x1,y1); `N = clamp(round(duration_ms/16), 2, 120)` MOVE steps via
  a `Handler.postDelayed` chain (~16 ms cadence, linear interpolation, same downTime,
  eventTime = downTime + elapsed); UP at (x2,y2) at duration_ms. NO UI-thread sleeps. Cursor
  `trackTo()` on every MOVE. Every posted step checks `op.done` first; if DOWN was sent and
  UP was not, dispatch ONE `ACTION_CANCEL` (timeout/Stop/rotation) - no stuck pointer.
- `browser_key`: name -> keyCode table (enter, tab, escape, backspace=KEYCODE_DEL,
  delete=KEYCODE_FORWARD_DEL, space, arrowup/down/left/right, home, end, pageup, pagedown,
  shift, control, alt, meta, f1-f12); single printable chars via
  `KeyCharacterMap.load(VIRTUAL_KEYBOARD).getEvents(new char[]{c})` (keyCode + shift meta).
  `dispatchKeyEvent(ACTION_DOWN)` (repeat 0), `ui.postDelayed(hold_ms)` -> ACTION_UP -> DOM
  keydown/keyup with real hold timing; no auto-repeat (documented). BEFORE dispatch, a probe
  returns `document.activeElement` tag/type ONLY (never `.value`) for password classification.

### Per-tool schemas and returns (Python `@tool`, OpenAI-compatible)
| tool | arguments | defaults / bounds |
|---|---|---|
| `browser_tap_xy` | `x:number, y:number` (required) | screenshot px; reject out of bounds |
| `browser_mouse_move` | `x:number, y:number` (required) | same |
| `browser_drag` | `x1,y1,x2,y2:number` (required), `duration_ms:int` | duration default 300, min 50, max 5000; all four points in bounds |
| `browser_key` | `key:string` (required), `hold_ms:int` | hold default 60, min 0, max 5000; key = allowlist name or ONE printable char |
Return (all four): `{ok, url, title, generation, ...echo of args (x/y or key/hold_ms or
endpoints/duration), hint:"call browser_screenshot to see the result"}`. Python wraps with
`frame_untrusted` + `redact_text` (url/title are page-derived = untrusted). Never return
page text, input values, or screenshots from these tools. Descriptions end with `SAFETY`.
Timeouts: Python `_call(..., timeout = TIMEOUT + duration_ms/1000)` (drag) / `+ hold_ms/1000`
(key); Java `operation(TIMEOUT_MS + duration_ms, ...)`. Single-flight, plan-mode block,
`_off()` gate, and `safe_browser_title` entries ("Tap (x, y)", "Key a (300 ms)") reuse the
existing patterns.

### Safety policy (coordinate actions are writes)
- All four join `_WRITE_TOOLS` (serialized; `concurrency` wrap) and map to the `browser`
  Settings row (default ask once per chat; allow/ask/deny honored; plan mode blocked).
- Canvas pixels carry NO DOM metadata, so login/submit/purchase/delete cannot be
  classified. Fail-closed compromise:
  1. FIRST coordinate action on a page (per generation+url) uses the sensitive path:
     unique key `browser_action_<ns>`, `approval_required=True` (Allow once / Deny only).
     Later coordinate actions on the SAME generation use the ordinary chat grant.
  2. Password-page escalation: a cheap probe (`document.querySelector('input[type=password]')`
     presence, no values) runs with the first action; if a password field exists on the
     page, EVERY coordinate action asks every time (a tap near it cannot be ruled out).
  3. `browser_key`: if the focused element is `input[type=password]` (probe returns type
     only), ask every time. NO tool ever reads back a password value; the key result echoes
     only the model-supplied key name and hold time.
- Documented limitation: pixel targets cannot be content-classified; a canvas "Pay" button
  looks like any other pixel. Mitigations above + the per-chat Allow card itself + Settings
  deny. No `addJavascriptInterface`; `evaluateJavascript` probes only.

## 4. REQ B - persistent task-long cursor

Lifecycle: show on the first browser action of a task, persist across actions, hide on
task end. Changes to the hide points found in section 2:
- REMOVE the per-op hide in `operation()` finally (`BrowserBridge.java:177-185`); keep
  `agentBrowserBusy(false)`. REMOVE `hideImmediate` from `pageStarted()` (:253-259):
  navigation keeps the cursor at its last position (label cleared); the next action glides.
- KEEP hides: `turnDone()` (turn end, already wired), `cancelAll()`/`stopUi()` (Stop),
  `showPage()` away from browser, `onDestroy` dispose, browser page closed.
- Idle safety net: after each op completes, schedule `ui.postDelayed(hideIfIdle, 30_000)`;
  any new op cancels it. Needed because DEBUG `tool_invoke` runs NO turn, so `turnDone`
  never fires there; also covers a crashed turn.
- New `AgentCursorView` API: `moveTo(x, y, verb)` (glide from current position; existing
  `showAt` already glides when `hasPosition`), `trackTo(x, y)` (direct position set +
  invalidate, used on every drag MOVE so the cursor follows the path continuously instead
  of lagging 300 ms behind), `setLabel(verb)`, `resumeAfterShot()`. Labels: "Tap", "Hover",
  "Drag", "Key" (ASCII). `browser_key` keeps the cursor at its last position, label "Key".
- Coordinate mapping reuse: cursor point = `shotToView(...)` + WebView left/top
  (`overlayPoint`), the same mapping the dispatch uses, so cursor and input always agree.
- Reduced motion (`Motion.enabled`): glide becomes a snap (existing behavior); drag
  tracking still updates per MOVE (functional position, not decoration); ripple suppressed.
- Non-blocking: unchanged (`clickable=false`, `onTouchEvent=false`, accessibility no).
- Screenshots: `view.draw` excludes the sibling overlay by construction. PixelCopy fallback:
  hide before capture, then `resumeAfterShot()` in the PixelCopy callback (success OR
  failure) re-shows at the last position only if a task is still active - today it hides
  forever (:616-619), which would break persistence.

## 5. REQ C - local canvas test page + testing

### Loading approach (decision)
RECOMMENDED: debug-only injection into `about:blank` via `evaluateJavascript`
`document.open/write/close`. Why it wins over the alternatives:
- `file://`/assets URL: refused by `BrowserUrls.inApp` and `setAllowFileAccess(false)`.
- Local HTTP server on 127.0.0.1: targetSdk 36 + no networkSecurityConfig means cleartext
  is blocked (ERR_CLEARTEXT_NOT_PERMITTED); would need a manifest/config change AND a
  server thread. Rejected for the test path.
- `WebViewAssetLoader` (https appassets): reliable but adds an androidx.webkit dependency
  and a `shouldInterceptRequest` override. Keep as a future option if a real origin is
  needed (storage/cookies); not needed for event recording.
- `document.write` into about:blank: zero deps, zero network, zero permission changes,
  deterministic; inline scripts execute during the write; origin "null" is irrelevant for
  canvas/events/title. `about:blank` load fires `onPageStarted` (generation bump) but the
  write does not, so the generation stays stable for the coordinate tools.
Mechanism: new asset `app/src/main/assets/canvas_test.html`; a `BuildConfig.DEBUG`-gated
branch in the existing intent dispatch (`MainActivity.runAgentTool` :4835): tool name
`__canvas_test_page` (NOT a registered model tool) -> read the asset, load `about:blank`,
then `evaluateJavascript("document.open();document.write(" + JSONObject.quote(html) +
");document.close();")`. Release builds never expose it. No new model-facing tool.

### Test page design
Full-viewport `<canvas>` sized to `innerWidth/innerHeight` (CSS px). Listeners on the
canvas/window: touchstart/touchmove/touchend/touchcancel, mousedown/mousemove/mouseup,
click, pointerdown/pointermove/pointerup, keydown/keyup. Each event appends
`{t: performance.now(), type, x, y, key, code, buttons}` to `window.__log`, mirrors the
last ~40 lines into a VISIBLE `<pre id="log">` (so `browser_read` innerText sees it), and
sets `document.title` to compact counts ("T:3 M:5 D:1 K:2"). Canvas draws markers: tap =
circle, move = dot, drag = polyline, key = label. `window.__reset()` clears log/markers
between assertions. Coords recorded relative to `getBoundingClientRect()` (CSS px).

### Assertions (emulator-5554, model-free via `a0lite_tool` intents)
Setup: `assembleDebug` -> `adb install -r` (package `ai.agentzero.a0lite`, ALONGSIDE the
spike app; never uninstall spike). Optional pre-grant via `run-as` config
`{"tools":{"browser":{"enabled":true,"permission":"allow"}}}`; also exercise the ask card
once. Load page (`__canvas_test_page`), `browser_screenshot` -> note Ws x Hs; expected CSS
point = `(sx * viewW/Ws) / webView.getScale()` (assert within 2 px).
1. tap_xy at shot center: touchstart+touchend (and compat mousedown/mouseup/click) at the
   expected coords; title T count +1; marker visible in the next screenshot.
2. mouse_move: mousemove/pointermove with buttons 0 at the expected point, NO mousedown;
   cursor glides (screencap).
3. drag (400 ms): down at start, >= 3 interpolated moves, up at end; `t_up - t_down >= 350`;
   polyline drawn; screencap mid-drag shows the ring on the path.
4. key "a" hold 300: keydown+keyup key "a"/code "KeyA", `t_keyup - t_keydown >= 250`;
   "Enter" maps correctly; no value ever in results/logcat.
5. Fail-closed: tap `x = Ws + 10` -> Error, no log entry; old shot after navigation ->
   generation error; raise keyboard then tap -> resize error.
6. Cursor: screencap mid-task shows the ring, persisting between two taps; the
   `browser_screenshot` PNG has NO cursor pixels; after Stop/turn end no cursor; with the
   cursor visible, `adb shell input tap` on the canvas still registers (non-blocking).
7. Stop mid-drag (duration 3000): browser Stop -> op cancelled, touchcancel (or no mouseup),
   cursor hidden, next op not "browser busy".
Results land in logcat `a0lite-tooltest` + tool cards; `browser_read` returns the log text.

## 6. File-by-file change list

| file | change |
|---|---|
| `app/src/main/java/.../BrowserCoords.java` | add pure `shotToView`, `inShotBounds`, `overlayPoint` (no Android imports) |
| `hosttest/BrowserCoordsTest.java` | pin the new mappings (downscale, bounds, rounding, zero-size) |
| `app/src/main/java/.../BrowserBridge.java` | `ShotMeta lastShot` + record dims in `saveScreenshot`; `view_width/height` in screenshot JSON; ops `tapXY/mouseMove/drag/key` + `focusedField`/password-presence probes; Handler-step gesture runner with ACTION_CANCEL on early exit; remove per-op cursor hide; idle-hide timer; PixelCopy cursor restore; `pageStarted` keeps cursor |
| `app/src/main/java/.../AgentCursorView.java` | `moveTo`, `trackTo`, `setLabel`, `resumeAfterShot`; keep non-blocking + reduced-motion snap |
| `app/src/main/java/.../MainActivity.java` | optional sink delegates for the 4 ops (Python uses `BrowserBridge.active()`); DEBUG `__canvas_test_page` branch in `runAgentTool`; asset read |
| `app/src/main/assets/canvas_test.html` | NEW event-recording canvas page (section 5) |
| `app/src/main/python/a0lite/extensions/browser_tools.py` | 4 `@tool` registrations + schemas; first-action-per-generation approval + password-page escalation + key focus probe; per-tool timeouts; `safe_browser_title` entries |
| `app/src/main/python/a0lite/extensions/android_tools.py` | `_WRITE_TOOLS` += the 4 names; keep them OUT of `_CORE_TOOLS` (discoverable via `tool_search`, saves schema tokens) |
| `tools/test_agent_browser.py` (or new `tools/test_browser_controls.py`) | schemas/bounds/approval policy/framing/plan-mode/concurrency with FakeEngine; grep guards (no addJavascriptInterface, DEBUG gate) |
| `docs/tools.md` | tool table rows + coordinate-safety policy paragraph |

No changes to `BrowserUrls`, `web_fetch`, `Motion`, `Theme`, `Sounds`, the manifest, or
dependencies. New Java must be ASCII-only (emojiLint on preBuild; `extensions/` is exempt
but keep ASCII anyway).

## 7. Build & test commands

```sh
export PATH=/tmp/bin:$PATH ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk
bash ./gradlew :app:assembleDebug --console=plain   # -> app/build/outputs/apk/debug/app-debug.apk
PYTHONPATH="app/src/main/python/a0lite:app/src/main/python" python tools/test_agent_browser.py
javac hosttest/BrowserCoordsTest.java app/src/main/java/ai/agentzero/a0lite/BrowserCoords.java -d hosttest/out
java -cp hosttest/out BrowserCoordsTest
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 shell am start -n ai.agentzero.a0lite/.MainActivity \
  --es a0lite_tool '{"tool":"browser_tap_xy","args":{"x":360,"y":640}}'
adb -s emulator-5554 logcat -s a0lite-tooltest
```
KNOWN PRE-EXISTING FAILURES, do not fix: `tools/test_android_tools.py` (Ask-mode timeout),
`tools/test_plan_allowlist.py` (33/34). Spike keystore is gone: never uninstall the spike
app; the debug package installs alongside it.

## 8. Risks & mitigations

1. Coordinate drift (resize/zoom between shot and action): `adjustResize` keyboard and
   rotation change the view; fail closed on aspect change + generation mismatch; the
   mapping is a pure host-tested scale; on-device calibration at zoom 1.0 and ~2.0.
2. Hover/mouse delivery varies by Chromium build: ACTION_HOVER_MOVE via
   dispatchGenericMotionEvent is the primary path; the test page asserts mousemove vs
   pointermove and a documented ACTION_MOVE fallback exists; touch synthesis covers most
   canvas engines regardless.
3. Stuck gesture / ANR on cancel or rotation: every posted step checks `op.done` and sends
   ONE ACTION_CANCEL if UP was not delivered; no UI-thread sleeps; latch timeouts +
   `cancelEpoch` + `close()` on destroy release workers; single-flight prevents overlap.
4. Unclassifiable canvas targets (password-adjacent taps, canvas "Pay" buttons): first
   coordinate action per page asks with Allow-once-only; password-page escalation asks
   every time; key focus probe never reads values; residual pixel-level risk is documented
   and bounded by the chat grant card and Settings deny.
5. (minor) Persistent cursor leaking into PixelCopy screenshots or never hiding in DEBUG
   runs: `resumeAfterShot()` only when a task is active; 30 s idle-hide timer; turnDone /
   Stop / page-leave hides retained.
