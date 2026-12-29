# Step 3 notes - persistent task-long cursor (REQ B), baseline e215370

Scope: REQ B only. Built ON TOP of the uncommitted step-2 controls changes (nothing
reverted). REQ A dispatch/mapping/safety/approval logic, the 7 DOM tools, OAuth, theme,
Sounds, and the DEBUG gate are untouched. Generation semantics unchanged (pageStarted
and open still generation++ exactly once), so the step-2 first-action re-arm heuristic
(_control_max_generation) needs no revisit. No canvas test page (step 4 owns it).
All changes uncommitted on branch terminal-spike.

## Task lifecycle (the exact signals wired)

A "task" = the agent driving the browser, from the first browser op until task end.
State lives in BrowserBridge: `volatile boolean taskActive` + `volatile boolean
turnRunning`.

- START: every `operation()` sets `taskActive = true` in its UI runnable (before the
  task body) and cancels any pending idle-hide. The first op of a task starts it;
  later ops keep it. Visibility itself comes from the positioned actions (tap/move/
  click/type/drag call showAt; key labels or centre-places, below). Read/open/scroll/
  back/screenshot never hide and never show on their own.
- END (all clear taskActive + cancel the idle net + hide):
  - `turnDone()` (Python @after("extensions.agent.turn") -> _detach("turnDone")): fade.
  - `MainActivity.setTurnBusy(on)` -> `BrowserBridge.turnBusy(on)`: NEW Java-side hook.
    on=true sets turnRunning (a model turn owns the task end; the idle net is removed
    and cannot fire mid-turn, even during a slow model round). on=false calls
    turnDone() - the cursor hides at turn end even if the Python hook is late.
  - `cancelAll()` (Stop button / requestStop / Python cancel+timeout): immediate hide
    via stopUi (op in flight) or finishTask(true) (idle). stopUi also ends the task on
    Java-side timeout/interrupt; the next op restarts it.
  - `showPage(which != PAGE_BROWSER)` -> `BrowserBridge.endTask()`: leaving the browser
    page (nav tabs, back key closing the page) ends the task, not just the visual hide.
  - `close()` (onDestroy / rotation): clears the task, cancels the net, cancelAll().
- REMOVED hides: the per-op `cursor.hide()` in operation() finally (replaced by the
  idle-net arming below) and `hideImmediate()` in pageStarted() (navigation now keeps
  the cursor at its last position and only clears the label via setLabel("")).
- DEBUG model-free path (a0lite_tool intent -> boot.tool_invoke): NO model turn runs,
  so turnDone never fires. Behavior: the cursor shows during the operation and persists
  between successive dispatched ops; a 30 s idle safety net (`IDLE_HIDE_MS = 30_000`,
  `idleHide` runnable) is armed after each op completes ONLY when no turn is running,
  and hides + ends the task if no new op arrives. Any new op cancels it; it never fires
  mid-turn or while an op is in flight (re-checks taskActive/turnRunning/current).
  Stop / page-leave / close hide immediately. This also covers a crashed turn.
  Documented consequence: on device, dispatched ops more than 30 s apart show the
  cursor hiding in between - that is the safety net, not a persistence bug.

## Cursor API (AgentCursorView)

- `showAt(x, y, verb)`: unchanged glide (300 ms decelerate) from the CURRENT position;
  retargeting mid-glide is smooth (fromX/fromY = currentX/currentY, no jump). Reduced
  motion (Motion.enabled false) snaps. Clamping now uses the pure helper below.
- `trackTo(x, y)`: NEW. Cancels any entry glide and sets the position DIRECTLY (no
  glide restart, no 300 ms lag), clamps, ensures visibility, invalidate. Label and
  ripple untouched. Wired into the Gesture MOVE chain on EVERY step (was: showAt every
  4th step, which restarted the glide and lagged the path). The drag entry showAt glide
  is superseded by the first tracked MOVE (~16 ms in) - functional tracking wins over
  decoration, per plan. Runs even under reduced motion (position is functional).
- `setLabel(verb)`: NEW. Updates the action chip without moving or animating.
- `hasPosition()`: NEW accessor.
- `resume()` / `resumeAfterShot()`: NEW. Re-show at the LAST position after a temporary
  hide (idle net, screenshot capture). resumeAfterShot delegates to resume.
- `disposed` flag: NEW. dispose() (onDestroy + onDetachedFromWindow) cancels animators,
  clears position/label, marks disposed; showAt/trackTo/setLabel/ripple/resume no-op
  afterwards. No use-after-dispose; MainActivity also nulls its references.
- Labels kept from the existing vocabulary: "Clicking" (tap/click), "Hover" (move),
  "Dragging" (drag), "Typing" (type AND browser_key). The plan suggested "Key" for
  browser_key; "Typing" was chosen for consistency with DOM type and the lead's example.
- browser_key: setLabel("Typing") at the last position + resume() (an idle hide may
  have left it gone - a new action re-shows; this gap was found and fixed ON DEVICE).
  With no position yet it appears at the WebView centre (overlay space). No focused-
  element rect probe was added (kept cheap; no value ever read).
- Non-blocking unchanged: setClickable(false), setFocusable(false),
  IMPORTANT_FOR_ACCESSIBILITY_NO, onTouchEvent returns false; layout flags unchanged.

## Screenshot exclusion + restore

- WebView.draw path: captures only the WebView; the cursor is a SIBLING in the same
  FrameLayout (verified in layout), so it is excluded by construction and NOT hidden
  (no flicker). Verified on device: the PNG taken with the cursor visible was
  byte-identical (114007 bytes) to the cursor-less shot, 0 accent pixels.
- PixelCopy fallback: hideImmediate before capture (unchanged), then
  `cursor.resumeAfterShot()` in the callback on SUCCESS OR FAILURE, guarded by
  `taskActive && !closed`; the catch block (request itself failed) also restores.
  The old hide-forever bug is fixed. NOTE: the draw path was used in all emulator
  runs (example.com renders), so the PixelCopy restore is source-pinned but was not
  exercised on device - step 4 could force it on a blank-draw page if desired.

## Pure helper + host tests

- `BrowserCoords.clampPoint(x, y, width, height, margin)`: NEW, no Android imports,
  shared by showAt/trackTo. Zero/negative size passes through (view not laid out).
  Tiny-view semantics improved: margin is capped at half the size so the range never
  inverts (old code could clamp outside a <32dp view). Host-tested.
- hosttest/BrowserCoordsTest.java: 32 -> 40 checks (8 clamp checks). PASS.
- tools/test_browser_cursor.py: NEW, 85 source pins - lifecycle wiring (start on first
  op, no per-op hide, idle net gating, turnDone/Stop/page-leave/close ends), trackTo
  direct-set/no-glide-restart + drag wiring, key setLabel/resume/centre fallback,
  non-blocking flags (code + layout), dispose guards, screenshot hide-before-capture +
  restore ordering (restore precedes op.finish), reduced-motion snap, sibling-overlay
  exclusion, generation semantics unchanged, Python turn/stop hooks intact. PASS.

## Build

`bash ./gradlew :app:assembleDebug --console=plain` -> BUILD SUCCESSFUL.
APK: app/build/outputs/apk/debug/app-debug.apk, 30,806,309 bytes,
SHA-256 34c7bbe26826f65434376d9794b4f23f2cf6d107fa97eb9f7043994176f08c2e.
(This is the exact APK installed and observed on emulator-5554.)

## Test results (all on the final code)

- test_agent_browser: 102/102 PASS. test_browser_controls: 96/96 PASS.
- test_browser_cursor: 85/85 PASS (new). host_tests (incl. section E): PASS.
- test_sounds: OK. test_chat_ui: OK. test_android_surfaces: PASS. emoji_lint: OK.
- BrowserCoordsTest: 40 PASS. BrowserUrlsTest: 126 PASS. git diff --check clean.
- New/changed Java ASCII-only (MainActivity's pre-existing non-ASCII untouched;
  0 non-ASCII added lines).
- Known pre-existing failures NOT fixed: test_android_tools.py check 16 (Ask-mode
  timeout), test_plan_allowlist.py checks 33+34.

## Emulator observations (emulator-5554, 720x1280 @320dpi, WebView view 656x1000)

Installed -r alongside the spike app (spike untouched, verified pm list packages).
This model has NO image input, so verification used a pure-Python PNG decoder +
accent-pixel cluster analysis (Theme.ACCENT B69CFF / light 6D28D9, tol 40). The
cursor ring is a ~51x51 px accent cluster; page links are wider bands. Observed:

1. Persistence: tap (300,400) -> ring centroid (332,568) screen; IDENTICAL 712 accent
   pixels at +1.5 s, +5.5 s, +9.5 s (no idle-hide while active). Also unchanged after
   a browser_key op and after a browser_screenshot op.
2. Drag follow (2500 ms, (200,700)->(500,300)): mid-drag centroids at path fraction
   ~0.33 and ~0.75, endpoint (500,300) after UP - the cursor tracks the pointer
   continuously (old APK) and re-verified on the final APK (fraction ~0.36 mid-drag).
3. Key: after browser_key the ring stayed at the exact last position (712 px, same
   centroid) and stayed visible 6 s later. The resume() fix was required: before it,
   a key op after an idle hide only labelled a GONE view (found on device, fixed).
4. Screenshot exclusion: PNG with cursor visible = 0 accent pixels, byte-identical to
   the cursor-less shot; the on-screen cursor survived the screenshot (draw path).
5. Stop mid-drag (5000 ms drag, Stop at ~2 s): result "browser operation cancelled",
   ring gone (only the page's own accent links remained). Stop button content-desc
   "Stop browser automation", bounds [496,64][592,160] while an op runs.
6. Navigation: tool-tap on "Learn more" navigated to iana.org; the ring stayed at the
   tap point on the NEW page (pageStarted no longer hides).
7. Idle safety net: 33 s after the last detached op the ring was gone (0 px).
8. Non-blocking: `adb shell input tap` at the exact cursor position left the ring
   intact (701 px before and after) and the page received the touch (no navigation -
   plain text spot). Structural guarantee is the pinned flags; the rigorous
   canvas-event assertion belongs to step 4.
9. Approval flow (session with ask mode): first coordinate action showed the
   six-arg Allow-once/Deny card; Allow once completed the op; an unanswered card
   timed out at 120 s ("Approval timed out", op declined). Bonus: the keyboard
   (URL-bar focus, adjustResize) triggered the fail-closed "view resized since the
   screenshot" rejection on device.

NOT observed (honestly): the 300 ms glide motion and 380 ms ripple are too brief for
the screencap cadence used - retarget smoothness and ripple are source-pinned only.
Reduced-motion snap not toggled on device (pinned). PixelCopy restore path not
exercised (draw path always used). Rotation/recreate not exercised on device; the
teardown is source-pinned (onDestroy close+dispose, detach dispose, disposed guards).

## For step 4 (tester)

- Timing: dispatched DEBUG ops more than 30 s apart WILL show the cursor hidden in
  between (idle safety net, by design). Keep assertion sequences tight or account
  for it. A new op re-shows via showAt/trackTo/resume.
- Grants: a config-level browser "allow" skips ALL cards INCLUDING the sensitive
  first-action card (ask_once returns at mode==allow before approval_required -
  existing step-2 semantics, unchanged here). To exercise the cards use ask mode and
  answer within 120 s. The effective config roots on device are the workspace project
  root files/workspace/.a0lite/config.json (closest trusted root) and the mirror
  files/.a0lite/config/data/data/ai.agentzero.a0lite/files/workspace/.a0lite/config.json;
  a grant written ONLY to files/.a0lite/config.json did not reliably take effect
  across restarts. All temporary grants from this step were REMOVED and the mirror
  restored to {"history": {}}; default ask is back.
- Pitfalls found: tapping the URL bar raises the keyboard (adjustResize) -> aspect
  rejection until a fresh screenshot; BACK dismisses it. A stray tap while the
  keyboard is up can type into the URL bar. The Stop button only exists while an op
  runs; after it completes the same screen region is the URL bar.
- Cursor ring = ~51 px accent cluster (B69CFF dark / 6D28D9 light); page links share
  the accent, so filter by cluster shape/position. /tmp/png_check.py (session-local,
  not in the repo) is a reusable pure-Python PNG accent locator if still present.
- The browser was left on iana.org (then the app restarted fresh during cleanup);
  no chats were touched; the spike app was never uninstalled.

## For step 5 (reviewer)

- Files changed by THIS step: AgentCursorView.java (new API + dispose guards),
  BrowserBridge.java (lifecycle, idle net, hide-point removals, PixelCopy restore,
  drag trackTo, key label/resume), BrowserCoords.java (clampPoint),
  MainActivity.java (showPage endTask + setTurnBusy turnBusy hook),
  hosttest/BrowserCoordsTest.java (+8), tools/test_browser_cursor.py (new, 85).
  The other diff entries (browser_tools.py, android_tools.py, docs/tools.md, the
  shotToView helpers) are step 2's, untouched.
- Rotation: the task does NOT survive rotation - bridge.close() cancels ops and the
  cursor is disposed; a fresh bridge starts taskActive=false, generation=0. The
  step-2 generation-regression re-arm of first-action cards still applies.
- Threading: taskActive/turnRunning are volatile; all cursor show/hide happens on the
  UI thread (runUi). idleHide re-checks state at fire time; cancelAll/stopUi/finally
  ordering is safe in both directions (arm checks taskActive; stop removes callbacks).
- hosttest/out/*.class remain untracked step-2 artifacts; nothing staged or committed.
