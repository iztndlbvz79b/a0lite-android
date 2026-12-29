# Planner notes - browser coordinate controls (baseline e215370)

Key decisions (details + line refs in docs/PLAN-browser-controls.md):

1. Canonical coordinate space = browser_screenshot PIXELS. The capture bitmap is exactly
   WebView view size (BrowserBridge.java:715-717), uniformly downscaled to <=1280 longest
   side (+0.8 loop for 1.5 MB). Mapping is a pure per-axis scale:
   `vx = sx * viewW_now / shotW` (NO getScale/density term - the bitmap is already view
   px). Bridge must record last-shot dims + view dims + generation (it keeps none today).
   MotionEvent uses view-local coords; the CURSOR adds view.getLeft()/getTop() (overlay is
   a sibling). Do not confuse the two spaces.
2. Dispatch = native WebView.dispatchTouchEvent / dispatchKeyEvent (real Chromium input ->
   touch + compat mouse + pointer events). Synthetic JS Events rejected (isTrusted:false).
   Hover = ACTION_HOVER_MOVE + TOOL_TYPE_MOUSE via dispatchGenericMotionEvent (hover is a
   generic motion event, NOT a touch action); fallback ACTION_MOVE+MOUSE if a build drops
   it. Drag = Handler postDelayed MOVE chain (~16 ms, <=120 steps), never sleep on UI.
   Key = keyCode table + KeyCharacterMap.getEvents for printable chars; DOWN, postDelayed
   hold_ms, UP; no auto-repeat.
3. Fail-closed preconditions: no shot yet / generation changed / out-of-bounds (REJECT,
   never clamp) / view aspect changed >1% (keyboard adjustResize!). Cancellation mid-gesture
   must send ONE ACTION_CANCEL if UP was not delivered (stuck pointer risk).
4. Safety: all four are writes on the `browser` row (default ask once per chat). FIRST
   coordinate action per generation+url -> approval_required card (Allow once/Deny).
   Password input present on page -> EVERY coordinate action asks every time. browser_key
   probes activeElement type (never value); password focus -> ask every time. Canvas pixels
   cannot be content-classified - documented limitation.
5. Cursor: remove per-op hide (operation finally :177-185) and pageStarted hide; keep
   turnDone/cancelAll/showPage-leave/onDestroy hides; add 30 s idle-hide (DEBUG tool_invoke
   has NO turn end). trackTo() per drag MOVE (no 300 ms lag). PixelCopy must RESTORE the
   cursor after capture (today it hides forever). Reduced motion: snap, but drag tracking
   still updates.
6. Test page load: about:blank + evaluateJavascript document.write, DEBUG-gated intent
   branch `__canvas_test_page` + assets/canvas_test.html. Local HTTP server REJECTED:
   targetSdk 36, no networkSecurityConfig -> cleartext to 127.0.0.1 blocked. file:// refused
   by inApp + AllowFileAccess(false). WebViewAssetLoader = future option (new dep).
7. Keep the 4 tools OUT of _CORE_TOOLS (tool_search-discoverable) to save schema tokens.
   Rotation recreates the activity (no configChanges); bridge.close() cancels ops - cursor
   state is not preserved across rotation (acceptable).

Open questions for implementers:
- Does dispatchGenericMotionEvent(ACTION_HOVER_MOVE) reach the page on the emulator's
  Chromium? Verify with the test page FIRST; wire the fallback only if needed.
- Tap hold duration (~70 ms) and settle delay (~500 ms): tune on device; long-press canvas
  handlers may need a longer hold - expose later if required (not in v1 schema).
- Exact password-presence probe cost: run once per generation and cache, or per action?
  Recommend once per generation (cached with the shot meta).
- Idle-hide timeout (30 s) vs long model thinking gaps: turnDone is the real end; the timer
  is only a safety net - confirm it does not hide mid-task during a slow model round.
- KeyCharacterMap on Chaquopy/emulator: confirm getEvents works for shifted chars; if not,
  fall back to a manual keyCode+META_SHIFT_ON table for A-Z.
- Whether to also add sink delegates in MainActivity.Bridge (Python uses jclass active()
  today; delegates are optional parity, not required).

Build: export PATH=/tmp/bin:$PATH ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk;
bash ./gradlew :app:assembleDebug --console=plain. ASCII-only new Java (emojiLint preBuild).
Do NOT fix tools/test_android_tools.py / tools/test_plan_allowlist.py (known failures).
Never uninstall the spike app (keystore gone); debug package installs alongside.