#!/usr/bin/env python3
"""Host checks for the persistent task-long cursor (REQ B).

Pins the task lifecycle wiring (show on first action, no idle-hide while a task is
active, hide on turn end / Stop / page-leave / close), the drag trackTo follow, the
key label, non-touch-blocking flags, screenshot exclusion + PixelCopy restore,
reduced-motion snap, and dispose safety. Source-pin style follows
tools/test_browser_controls.py; the pure clamp helper is host-tested in
hosttest/BrowserCoordsTest.java.
"""

from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parent.parent
JAVA = ROOT / "app/src/main/java/ai/agentzero/a0lite"

failures = 0
passed = 0


def check(name, ok, detail=""):
    global failures, passed
    if ok:
        passed += 1
        print("ok   " + name)
    else:
        failures += 1
        print("FAIL " + name + (f" -- {str(detail)[:500]}" if detail else ""))


def region(source, start, end):
    """The source between two anchors; a missing anchor fails the pin loudly."""
    if start not in source:
        return ""
    tail = source.split(start, 1)[1]
    return tail.split(end, 1)[0] if end else tail


def main():
    cursor = (JAVA / "AgentCursorView.java").read_text(encoding="utf-8")
    bridge = (JAVA / "BrowserBridge.java").read_text(encoding="utf-8")
    main_src = (JAVA / "MainActivity.java").read_text(encoding="utf-8")
    coords = (JAVA / "BrowserCoords.java").read_text(encoding="utf-8")
    layout = (ROOT / "app/src/main/res/layout/activity_main.xml").read_text(encoding="utf-8")
    bt = (ROOT / "app/src/main/python/a0lite/extensions/browser_tools.py").read_text(encoding="utf-8")

    # --- cursor API: trackTo / setLabel / resumeAfterShot / hasPosition ----------------------
    check("trackTo exists", "void trackTo(float x, float y)" in cursor)
    check("setLabel exists", "void setLabel(String verb)" in cursor)
    check("resumeAfterShot exists", "void resumeAfterShot()" in cursor)
    check("resume API exists", "void resume()" in cursor)
    check("hasPosition accessor exists", "boolean hasPosition()" in cursor)

    track = region(cursor, "void trackTo(", "void setLabel(")
    check("trackTo cancels any entry glide", "glide.cancel()" in track, track[:200])
    check("trackTo never starts a glide animator",
          "ValueAnimator" not in track and ".start()" not in track, track[:300])
    check("trackTo sets the position directly", "currentX = targetX" in track and "currentY = targetY" in track)
    check("trackTo clamps like showAt", "BrowserCoords.clampPoint" in track)
    check("trackTo keeps label and ripple untouched",
          "action =" not in track and "pulse" not in track, track[:300])

    show = region(cursor, "void showAt(", "void trackTo(")
    check("showAt retargets from the current position (smooth mid-glide)",
          "fromX = currentX" in show and "fromY = currentY" in show)
    check("showAt snaps under reduced motion", "!hasPosition || !Motion.enabled(getContext())" in show)
    check("showAt clamps via the pure helper", "BrowserCoords.clampPoint" in show)
    check("transitionDuration is zero under reduced motion",
          "Motion.enabled(getContext()) ? GLIDE_MS : 0L" in cursor)
    ripple = region(cursor, "void ripple()", "void hide()")
    check("ripple suppressed under reduced motion",
          "!Motion.enabled(getContext())" in ripple and "rippleProgress = 1f" in ripple)

    # --- non-touch-blocking ------------------------------------------------------------------
    draw = region(cursor, "protected void onDraw(", "public boolean onTouchEvent(")
    check("pointer tip is the translated hotspot", "pointer.quadTo(-16 * u, -12 * u, 38 * u, -2 * u)" in cursor
          and "canvas.translate(currentX, currentY)" in draw)
    check("persistent glyph is an outlined pointer, not a circle",
          "canvas.drawPath(pointer, outline)" in draw and "canvas.drawPath(pointer, fill)" in draw
          and draw.count("drawCircle(") == region(draw, "if (rippleProgress < 1f)", "}").count("drawCircle("))
    check("cursor not clickable", "setClickable(false)" in cursor)
    check("cursor not focusable", "setFocusable(false)" in cursor)
    check("cursor hidden from accessibility", "IMPORTANT_FOR_ACCESSIBILITY_NO" in cursor)
    touch = region(cursor, "public boolean onTouchEvent(MotionEvent event)",
                   "protected void onDetachedFromWindow")
    check("onTouchEvent never consumes", "return false;" in touch and "return true;" not in touch)
    cursor_block = region(layout, 'android:id="@+id/agent_cursor"', "/>")
    check("layout pins non-blocking flags",
          'android:clickable="false"' in cursor_block and 'android:focusable="false"' in cursor_block
          and 'android:importantForAccessibility="no"' in cursor_block, cursor_block)
    check("cursor starts gone", 'android:visibility="gone"' in cursor_block)

    # --- dispose safety ------------------------------------------------------------------------
    check("disposed flag exists", "private boolean disposed" in cursor)
    check("showAt no-ops after dispose",
          region(cursor, "void showAt(float x, float y, String verb) {",
                 "cancelAnimators();").strip().startswith("if (disposed)"))
    check("trackTo no-ops after dispose", "if (disposed)" in track)
    check("setLabel no-ops after dispose",
          "if (disposed)" in region(cursor, "void setLabel(", "boolean hasPosition()"))
    check("resume no-ops after dispose or without a position",
          "if (disposed || !hasPosition)" in region(cursor, "void resume()", "long transitionDuration()"))
    check("resumeAfterShot delegates to resume",
          "resume();" in region(cursor, "void resumeAfterShot()", "void resume()"))
    dispose = region(cursor, "void dispose()", "private void cancelAnimators")
    check("dispose resets position and label", "hasPosition = false" in dispose and 'action = ""' in dispose)
    check("dispose marks the view disposed", "disposed = true" in dispose)
    check("detach disposes", "dispose();" in region(cursor, "protected void onDetachedFromWindow", "}"))

    # --- task lifecycle: start on first action, persist across actions ---------------------------
    check("taskActive flag is volatile", "private volatile boolean taskActive" in bridge)
    check("turnRunning flag is volatile", "private volatile boolean turnRunning" in bridge)
    check("idle safety net is 30 s", "IDLE_HIDE_MS = 30_000" in bridge)
    op = region(bridge, "private String operation(", "private static String textResult")
    check("first action starts the task", "taskActive = true" in op)
    check("new action cancels the idle net", "ui.removeCallbacks(idleHide)" in op)
    check("no hide-after-each-action in operation()", ".hide()" not in op and "hideImmediate" not in op,
          op[-400:])
    check("idle net armed only for a detached task", "taskActive && !turnRunning && !closed" in op)
    check("idle net armed after the op completes", "ui.postDelayed(idleHide, IDLE_HIDE_MS)" in op)
    idle = region(bridge, "this.idleHide = () -> {", "active = this;")
    check("idle hide never fires mid-turn or mid-op",
          "!taskActive || turnRunning || current.get() != null" in idle, idle[:300])
    check("idle hide ends the task and fades", "taskActive = false" in idle and "cursor.hide()" in idle)

    # --- task end signals ------------------------------------------------------------------------
    turn_done = region(bridge, "public void turnDone()", "public void endTask()")
    check("turnDone ends the task", "finishTask(false)" in turn_done)
    check("endTask (page-leave) exists", "public void endTask()" in bridge)
    finish = region(bridge, "private void finishTask(", "void close()")
    check("finishTask clears the task and the idle net",
          "taskActive = false" in finish and "ui.removeCallbacks(idleHide)" in finish)
    check("finishTask hides fade or immediate", "cursor.hide()" in finish and "cursor.hideImmediate()" in finish)
    cancel = region(bridge, "public void cancelAll()", "public void turnDone()")
    check("Stop clears the task", "taskActive = false" in cancel)
    check("Stop cancels the idle net", "ui.removeCallbacks(idleHide)" in cancel)
    check("Stop hides via stopUi or finishTask(true)", "stopUi(op)" in cancel and "finishTask(true)" in cancel)
    stop = region(bridge, "private void stopUi(Op op)", "/** Stop and turn-end entry point")
    check("stopUi ends the task and hides immediately",
          "taskActive = false" in stop and "cursor.hideImmediate()" in stop)
    turn_hook = region(bridge, "void turnBusy(boolean on)", "/** Shared task end")
    check("turn-busy hook tracks the model turn", "turnRunning = on" in turn_hook)
    check("turn end via the hook hides", "turnDone();" in turn_hook)
    check("turn start cancels a detached idle net", "ui.removeCallbacks(idleHide)" in turn_hook)
    close = region(bridge, "void close()", "/** Main-frame navigation")
    check("close clears the task and cancels", "taskActive = false" in close and "cancelAll()" in close)
    page = region(bridge, "void pageStarted()", "void pageFinished()")
    check("navigation keeps the cursor (no hide)", "hideImmediate" not in page and ".hide()" not in page, page)
    check("navigation clears only the label", 'cursor.setLabel("")' in page)
    check("generation semantics unchanged on navigation", "generation++" in page)
    open_region = region(bridge, "public String open(String rawUrl)", "private static String elementHelpers")
    check("generation semantics unchanged on open", "generation++" in open_region)

    # --- MainActivity wiring -----------------------------------------------------------------------
    show_page = region(main_src, "private void showPage(int which)", "private void openDrawer")
    check("leaving the browser ends the task", "which != PAGE_BROWSER" in show_page
          and "browserBridge.endTask()" in show_page, show_page[:300])
    turn_busy = region(main_src, "private void setTurnBusy(boolean on)", "private void applySendMode")
    check("setTurnBusy wires the bridge turn hook", "browserBridge.turnBusy(on)" in turn_busy)
    destroy = region(main_src, "protected void onDestroy()", "protected void onResume")
    if not destroy:
        destroy = main_src.split("protected void onDestroy()", 1)[1][:3000]
    check("onDestroy closes the bridge", "browserBridge.close()" in destroy)
    check("onDestroy disposes the cursor", "agentCursor.dispose()" in destroy)
    check("DEBUG dispatch gate intact", "BuildConfig.DEBUG" in main_src and "a0lite_tool" in main_src)

    # --- screenshot exclusion + restore --------------------------------------------------------------
    shot = region(bridge, "public String screenshot()", "// --- Coordinate controls")
    check("draw path captures only the WebView", "view.draw(new Canvas(bitmap))" in shot)
    webview_block = region(layout, "<WebView", "/>")
    check("WebView has no child views (overlay is a sibling)", "AgentCursorView" not in webview_block)
    check("cursor overlay is a sibling in the layout",
          layout.index('android:id="@+id/browser_view"') < layout.index('android:id="@+id/agent_cursor"'))
    pixel = region(bridge, "private void pixelCopy(", "private String saveScreenshot")
    check("PixelCopy hides the cursor before capture",
          "hideImmediate()" in pixel and pixel.index("hideImmediate()") < pixel.index("PixelCopy.request"))
    check("PixelCopy restores after capture when the task is active",
          "cursor.resumeAfterShot()" in pixel and "taskActive && !closed" in pixel)
    check("PixelCopy restores on success AND failure paths", pixel.count("resumeAfterShot()") >= 2,
          pixel.count("resumeAfterShot()"))
    check("restore precedes finishing the op",
          pixel.index("resumeAfterShot()") < pixel.index("op.finish(shot)"))

    # --- drag follow + key label + glide between actions ----------------------------------------------
    drag = region(bridge, "public String drag(", "/** Named key or one printable character")
    check("drag labels the cursor Dragging", '"Dragging"' in drag)
    check("drag MOVE chain tracks every step", "cursor.trackTo(" in drag)
    move_chain = drag.split("gesture.send(MotionEvent.ACTION_DOWN", 1)[1]
    check("drag MOVE chain never restarts the glide", "cursor.showAt(" not in move_chain, move_chain[:400])
    check("drag keeps the ripple at UP", "cursor.ripple()" in drag)
    key = region(bridge, "public String key(", None)
    check("key labels the cursor Typing", 'setLabel("Typing")' in key)
    check("key keeps the last position when it has one", "cursor.hasPosition()" in key)
    check("key re-shows after an idle hide", "cursor.resume()" in key)
    check("key falls back to the viewport centre", "view.getWidth() / 2f" in key and "view.getHeight() / 2f" in key)
    check("key never reads a field value", ".value" not in key)
    tap = region(bridge, "public String tapXY(", "public String mouseMove(")
    check("tap glides and ripples", "cursor.showAt(" in tap and "cursor.ripple()" in tap and '"Clicking"' in tap)
    move = region(bridge, "public String mouseMove(", "/** Drag between two screenshot-pixel points")
    check("hover glides with the Hover label", "cursor.showAt(" in move and '"Hover"' in move)
    click = region(bridge, "public String click(String ref)", "private static String typeScript")
    check("DOM click still glides", "cursor.showAt(" in click and '"Clicking"' in click)
    typed = region(bridge, "public String type(String ref", "private static String scrollScript")
    check("DOM type still glides", "cursor.showAt(" in typed and '"Typing"' in typed)
    check("no UI-thread sleeps in the bridge", "Thread.sleep" not in bridge)

    # --- Python turn/stop hooks unchanged ---------------------------------------------------------------
    check("python turn end still detaches turnDone",
          '@after("extensions.agent.turn")' in bt and '_detach("turnDone")' in bt)
    check("python cancel/timeout still detaches cancelAll", '_detach("cancelAll")' in bt)

    # --- pure clamp helper stays pure ---------------------------------------------------------------------
    check("clamp helper is pure", "import android" not in coords and "static float[] clampPoint" in coords)

    print(f"test_browser_cursor {'PASS' if failures == 0 else 'FAIL'} ({passed} passed, {failures} failed)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
