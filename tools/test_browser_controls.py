#!/usr/bin/env python3
"""Host checks for the four coordinate browser controls (REQ A).

Pins schemas/registration/write classification, coordinate validation, fail-closed
stale-shot errors, the first-action approval + password escalation + key-focus policy,
hold/duration bounds, untrusted framing, and the Java dispatch/safety source pins.
"""

import asyncio
import json
import os
from pathlib import Path
import sys
import tempfile

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "app/src/main/python"))
sys.path.insert(0, str(ROOT / "app/src/main/python/a0lite"))
HOME = tempfile.mkdtemp(prefix="a0lite-controls-home-")
WORKSPACE = tempfile.mkdtemp(prefix="a0lite-controls-ws-")
os.environ["HOME"] = HOME
os.environ["A0LITE_HOME"] = HOME
os.chdir(WORKSPACE)

import extensions.android as android  # noqa: E402
import extensions.android_tools as at  # noqa: E402
import extensions.browser_tools as bt  # noqa: E402
from a0lite_android import bridge  # noqa: E402
from core import config  # noqa: E402
from extensions import tools  # noqa: E402

failures = 0
passed = 0

CONTROLS = {"browser_tap_xy", "browser_mouse_move", "browser_drag", "browser_key"}


def check(name, ok, detail=""):
    global failures, passed
    if ok:
        passed += 1
        print("ok   " + name)
    else:
        failures += 1
        print("FAIL " + name + (f" -- {str(detail)[:500]}" if detail else ""))


def run(coro):
    return asyncio.run(coro)


def call(name, **arguments):
    return {"function": {"name": name, "arguments": json.dumps(arguments)}}


def text(result):
    return result if isinstance(result, str) else result.text


class FakeEngine:
    """Stands in for BrowserBridge: probe + the four coordinate ops, no Android."""

    def __init__(self):
        self.generation = 5
        self.url = "https://canvas.example/"
        self.password_present = False
        self.focused_type = ""
        self.dispatches = []
        self.probes = 0
        self.cancels = 0
        self.shot_error = None  # when set, coordinate ops answer this fail-closed error

    def controlProbe(self):
        self.probes += 1
        return json.dumps({"ok": True, "url": self.url, "title": "Canvas",
                           "generation": self.generation,
                           "password_present": self.password_present,
                           "focused_tag": "input" if self.focused_type else "",
                           "focused_type": self.focused_type})

    def _coord(self, method, args, echo):
        if self.shot_error:
            return json.dumps({"ok": False, "error": self.shot_error})
        self.dispatches.append((method, args))
        return json.dumps({"ok": True, "url": self.url, "title": "Canvas",
                           "generation": self.generation, **echo})

    def tapXY(self, x, y):
        return self._coord("tapXY", (x, y), {"x": x, "y": y})

    def mouseMove(self, x, y):
        return self._coord("mouseMove", (x, y), {"x": x, "y": y})

    def drag(self, x1, y1, x2, y2, duration):
        return self._coord("drag", (x1, y1, x2, y2, duration),
                           {"x1": x1, "y1": y1, "x2": x2, "y2": y2, "duration_ms": duration})

    def key(self, name, hold):
        return self._coord("key", (name, hold), {"key": name, "hold_ms": hold})

    def cancelAll(self):
        self.cancels += 1

    def turnDone(self):
        pass


class FakeSink:
    def __init__(self, decision="once"):
        self.requests = []
        self.decision = decision

    def permissionRequest(self, *args):
        self.requests.append(args)
        at.answer_permission(args[0], self.decision)

    def toolStart(self, *args):
        pass

    def toolEnd(self, *args):
        pass

    def write(self, *args):
        pass


def action_cards(sink):
    return [request for request in sink.requests if str(request[2]).startswith("browser_action_")]


def reset_policy(engine):
    bt._control_first_done.clear()
    bt._control_max_generation = 0
    at._allowed_chat.clear()
    engine.password_present = False
    engine.focused_type = ""
    engine.shot_error = None


def main():
    engine = FakeEngine()
    bt.set_engine_for_tests(engine)

    # --- registration, schemas, classification -------------------------------------------------
    check("browser permission defaults to ask", at.permission("browser_tap_xy") == "ask")
    config.save({"tools": {"browser": {"enabled": True, "permission": "allow"}}})
    registry = tools.list_tools()
    check("all four control tools registered", CONTROLS <= set(registry),
          sorted(CONTROLS - set(registry)))
    for name in sorted(CONTROLS):
        schema = registry[name].parameters
        check(name + " schema is JSON", isinstance(json.dumps(schema), str))
        check(name + " description has untrusted rule", registry[name].description.endswith(bt.SAFETY))
    check("tap schema requires x and y", registry["browser_tap_xy"].parameters["required"] == ["x", "y"])
    check("move schema requires x and y", registry["browser_mouse_move"].parameters["required"] == ["x", "y"])
    check("drag schema requires four points",
          registry["browser_drag"].parameters["required"] == ["x1", "y1", "x2", "y2"])
    check("key schema requires key", registry["browser_key"].parameters["required"] == ["key"])
    drag_ms = registry["browser_drag"].parameters["properties"]["duration_ms"]
    check("drag duration bounds", (drag_ms["default"], drag_ms["minimum"], drag_ms["maximum"]) == (300, 50, 5000))
    hold_ms = registry["browser_key"].parameters["properties"]["hold_ms"]
    check("key hold bounds", (hold_ms["default"], hold_ms["minimum"], hold_ms["maximum"]) == (60, 0, 5000))
    check("controls are serialized writes", CONTROLS <= at._WRITE_TOOLS)
    check("controls are not reads", not (CONTROLS & at._READ_TOOLS))
    check("controls stay behind tool_search", not (CONTROLS & at._CORE_TOOLS))
    check("controls map to the browser row", all(at._owner(name) == "browser" for name in CONTROLS))
    check("controls honor the browser allow", all(at.permission(name) == "allow" for name in CONTROLS))
    found = run(tools.run(call("tool_search", query="tap canvas coordinates")))
    check("tool_search discovers the controls", "browser_tap_xy" in found, found[:200])

    # --- argument validation: rejected before any probe or dispatch ------------------------------
    probes_before = engine.probes
    for label, args in [("NaN x", {"x": float("nan"), "y": 10}),
                        ("infinite y", {"x": 10, "y": float("inf")}),
                        ("string x", {"x": "360", "y": 10}),
                        ("bool x", {"x": True, "y": 10})]:
        result = text(run(tools.run(call("browser_tap_xy", **args))))
        check("tap rejects " + label, result.startswith("Error:") and engine.probes == probes_before, result)
    result = text(run(tools.run(call("browser_drag", x1=0, y1=0, x2=10, y2=10, duration_ms="soon"))))
    check("drag rejects non-numeric duration", result.startswith("Error:"), result)
    result = text(run(tools.run(call("browser_key", key="foobar"))))
    check("key rejects unknown name", result.startswith("Error:") and not engine.dispatches, result)
    result = text(run(tools.run(call("browser_key", key=""))))
    check("key rejects empty name", result.startswith("Error:"), result)
    result = text(run(tools.run(call("browser_key", key="ab"))))
    check("key rejects multi-char string", result.startswith("Error:"), result)
    result = text(run(tools.run(call("browser_key", key="a", hold_ms="long"))))
    check("key rejects non-numeric hold", result.startswith("Error:"), result)

    # --- bounds clamping for durations, exact pass-through for coordinates -----------------------
    run(tools.run(call("browser_drag", x1=1, y1=2, x2=3, y2=4, duration_ms=10)))
    check("drag duration clamps up to 50", engine.dispatches[-1] == ("drag", (1.0, 2.0, 3.0, 4.0, 50)),
          engine.dispatches[-1])
    run(tools.run(call("browser_drag", x1=1, y1=2, x2=3, y2=4, duration_ms=99999)))
    check("drag duration clamps down to 5000", engine.dispatches[-1][1][-1] == 5000)
    run(tools.run(call("browser_drag", x1=1, y1=2, x2=3, y2=4)))
    check("drag duration defaults to 300", engine.dispatches[-1][1][-1] == 300)
    run(tools.run(call("browser_key", key="Enter", hold_ms=-5)))
    check("key hold clamps up to 0", engine.dispatches[-1] == ("key", ("enter", 0)), engine.dispatches[-1])
    run(tools.run(call("browser_key", key="a", hold_ms=99999)))
    check("key hold clamps down to 5000", engine.dispatches[-1][1][-1] == 5000)
    run(tools.run(call("browser_key", key="a")))
    check("key hold defaults to 60", engine.dispatches[-1][1][-1] == 60)
    run(tools.run(call("browser_key", key="A")))
    check("single char keeps its case", engine.dispatches[-1][1][0] == "A")
    run(tools.run(call("browser_key", key="ArrowLeft")))
    check("named keys are case-normalized", engine.dispatches[-1][1][0] == "arrowleft")
    run(tools.run(call("browser_tap_xy", x=360.5, y=640)))
    check("fractional screenshot pixels pass through", engine.dispatches[-1] == ("tapXY", (360.5, 640.0)),
          engine.dispatches[-1])

    # --- fail-closed shot errors from the bridge --------------------------------------------------
    for label, message in [
            ("no shot", "take browser_screenshot first; coordinates are screenshot pixels"),
            ("stale generation", "screenshot is from a previous page; take a new browser_screenshot"),
            ("wrong url", "screenshot is from a different URL; take a new browser_screenshot"),
            ("out of bounds", "coordinates are outside the screenshot; use pixels within 720 x 1280 from browser_screenshot"),
            ("resized view", "view resized since the screenshot; take a new browser_screenshot")]:
        engine.shot_error = message
        before = len(engine.dispatches)
        result = text(run(tools.run(call("browser_tap_xy", x=360, y=640))))
        check("fail-closed " + label, result.startswith("Error:") and "browser_screenshot" in result
              and len(engine.dispatches) == before, result)
    engine.shot_error = None

    # --- results: untrusted framing, echo, hint, no values ----------------------------------------
    tapped = text(run(tools.run(call("browser_tap_xy", x=360, y=640))))
    check("tap result untrusted framed", tapped.startswith("UNTRUSTED DATA:"), tapped[:120])
    check("tap result names the settled page", "canvas.example" in tapped)
    check("tap result hints a fresh screenshot", "Call browser_screenshot to see the result." in tapped)
    keyed = text(run(tools.run(call("browser_key", key="a", hold_ms=300))))
    check("key result echoes only name and hold", "Pressed key a (hold 300 ms)." in keyed, keyed[:200])
    dragged = text(run(tools.run(call("browser_drag", x1=10, y1=20, x2=30, y2=40, duration_ms=400))))
    check("drag result echoes endpoints and duration",
          "Dragged from (10, 20) to (30, 40) over 400 ms." in dragged, dragged[:200])

    # --- titles ------------------------------------------------------------------------------------
    check("tap title", tools.title("browser_tap_xy", {"x": 10, "y": 20}) == "Tap (10, 20)")
    check("move title", tools.title("browser_mouse_move", {"x": 10, "y": 20}) == "Hover (10, 20)")
    check("drag title", tools.title("browser_drag", {"x1": 1, "y1": 2, "x2": 3, "y2": 4})
          == "Drag (1, 2) to (3, 4)")
    check("key title", tools.title("browser_key", {"key": "a", "hold_ms": 300}) == "Key a (300 ms)")

    # --- approval policy: first action per generation+url ------------------------------------------
    config.save({"tools": {"browser": {"enabled": True, "permission": "ask"}}})
    reset_policy(engine)
    engine.generation = 20
    sink = FakeSink()
    bridge.sink = sink
    try:
        first = text(run(tools.run(call("browser_tap_xy", x=10, y=10))))
        check("first coordinate action asks with a six-arg approval card",
              len(action_cards(sink)) == 1 and len(action_cards(sink)[0]) == 6
              and action_cards(sink)[0][5] is True, sink.requests)
        check("first action completed after allow once", not first.startswith("Error:"), first[:150])
        check("approval precedes dispatch", engine.dispatches[-1][0] == "tapXY")
        sink.requests.clear()
        run(tools.run(call("browser_tap_xy", x=11, y=11)))
        check("second action without chat grant uses the ordinary card",
              not action_cards(sink) and any(r[2] == "browser_tap_xy" for r in sink.requests), sink.requests)
        at._allowed_chat.add("browser")
        sink.requests.clear()
        run(tools.run(call("browser_tap_xy", x=12, y=12)))
        check("later action with chat grant asks nothing", not sink.requests, sink.requests)
        engine.generation = 21
        sink.requests.clear()
        run(tools.run(call("browser_tap_xy", x=13, y=13)))
        check("new generation asks again", len(action_cards(sink)) == 1, sink.requests)
        engine.url = "https://canvas.example/other"
        sink.requests.clear()
        run(tools.run(call("browser_mouse_move", x=14, y=14)))
        check("new url asks again", len(action_cards(sink)) == 1, sink.requests)
    finally:
        bridge.sink = None

    # --- password-page escalation: every coordinate action asks ------------------------------------
    reset_policy(engine)
    engine.generation = 30
    engine.password_present = True
    at._allowed_chat.add("browser")
    sink = FakeSink()
    bridge.sink = sink
    try:
        run(tools.run(call("browser_tap_xy", x=10, y=10)))
        run(tools.run(call("browser_drag", x1=1, y1=1, x2=2, y2=2)))
        run(tools.run(call("browser_mouse_move", x=3, y=3)))
        check("password page asks every coordinate action", len(action_cards(sink)) == 3, sink.requests)
        check("password cards are approval-required", all(r[5] is True for r in action_cards(sink)))
        check("password cards carry no value", all('"value"' not in str(r[3]) for r in sink.requests), sink.requests)
    finally:
        bridge.sink = None

    # --- browser_key focus probe: password focus asks every time -----------------------------------
    reset_policy(engine)
    engine.generation = 40
    engine.focused_type = "password"
    at._allowed_chat.add("browser")
    sink = FakeSink()
    bridge.sink = sink
    try:
        run(tools.run(call("browser_key", key="a")))
        run(tools.run(call("browser_key", key="b")))
        check("password focus asks every key", len(action_cards(sink)) == 2, sink.requests)
        engine.focused_type = "text"
        engine.generation = 41
        sink.requests.clear()
        run(tools.run(call("browser_key", key="a")))
        check("text focus first key asks once", len(action_cards(sink)) == 1, sink.requests)
        sink.requests.clear()
        run(tools.run(call("browser_key", key="b")))
        check("text focus later key uses chat grant", not action_cards(sink), sink.requests)
    finally:
        bridge.sink = None

    # --- deny ---------------------------------------------------------------------------------------
    reset_policy(engine)
    engine.generation = 50
    sink = FakeSink(decision="deny")
    bridge.sink = sink
    try:
        before = len(engine.dispatches)
        denied = text(run(tools.run(call("browser_tap_xy", x=10, y=10))))
        check("deny refuses the coordinate action", "declined" in denied
              and len(engine.dispatches) == before, denied)
    finally:
        bridge.sink = None

    # --- generation regression (rotation restarts the bridge) re-arms the first-action card --------
    reset_policy(engine)
    config.save({"tools": {"browser": {"enabled": True, "permission": "allow"}}})
    engine.generation = 60
    run(tools.run(call("browser_tap_xy", x=10, y=10)))
    engine.generation = 1  # a fresh bridge after rotation
    config.save({"tools": {"browser": {"enabled": True, "permission": "ask"}}})
    sink = FakeSink()
    bridge.sink = sink
    try:
        run(tools.run(call("browser_tap_xy", x=10, y=10)))
        check("bridge restart re-arms the first-action card", len(action_cards(sink)) == 1, sink.requests)
    finally:
        bridge.sink = None

    # --- plan mode and the off gate -------------------------------------------------------------------
    config.save({"tools": {"browser": {"enabled": True, "permission": "allow"}}})
    android.set_mode("plan")
    try:
        for name, args in [("browser_tap_xy", {"x": 1, "y": 1}),
                           ("browser_mouse_move", {"x": 1, "y": 1}),
                           ("browser_drag", {"x1": 1, "y1": 1, "x2": 2, "y2": 2}),
                           ("browser_key", {"key": "a"})]:
            before = len(engine.dispatches)
            blocked = text(run(tools.run(call(name, **args))))
            check("plan mode blocks " + name, "Plan mode" in blocked
                  and len(engine.dispatches) == before, blocked)
    finally:
        android.set_mode("build")
    config.save({"tools": {"browser": {"enabled": False, "permission": "allow"}}})
    off = text(run(tools.run(call("browser_tap_xy", x=1, y=1))))
    check("off gate blocks the controls", "off in Settings" in off, off)
    shown_off = {(schema.get("function") or {}).get("name") for schema in tools.schemas()}
    check("browser row disables control schemas", not (CONTROLS & shown_off), sorted(CONTROLS & shown_off))
    config.save({"tools": {"browser": {"enabled": True, "permission": "allow"}}})

    # --- timeouts scale with duration/hold --------------------------------------------------------------
    real_call = bt._call
    seen = []

    async def spy(method, *args, timeout=bt.TIMEOUT):
        seen.append((method, timeout))
        return await real_call(method, *args, timeout=timeout)

    bt._call = spy
    try:
        run(tools.run(call("browser_drag", x1=1, y1=1, x2=2, y2=2, duration_ms=5000)))
        run(tools.run(call("browser_key", key="a", hold_ms=5000)))
        run(tools.run(call("browser_tap_xy", x=1, y=1)))
    finally:
        bt._call = real_call
    drag_timeouts = [t for m, t in seen if m == "drag"]
    key_timeouts = [t for m, t in seen if m == "key"]
    tap_timeouts = [t for m, t in seen if m == "tapXY"]
    check("drag timeout exceeds max duration", drag_timeouts and drag_timeouts[-1] >= bt.TIMEOUT + 5.0, seen)
    check("key timeout exceeds max hold", key_timeouts and key_timeouts[-1] >= bt.TIMEOUT + 5.0, seen)
    check("tap timeout is the base timeout", tap_timeouts and tap_timeouts[-1] == bt.TIMEOUT, seen)

    # --- Java source pins --------------------------------------------------------------------------------
    java_root = ROOT / "app/src/main/java"
    sources = "\n".join(path.read_text(encoding="utf-8") for path in java_root.rglob("*.java"))
    check("zero addJavascriptInterface", "addJavascriptInterface" not in sources)
    bridge_source = (java_root / "ai/agentzero/a0lite/BrowserBridge.java").read_text(encoding="utf-8")
    coords_source = (java_root / "ai/agentzero/a0lite/BrowserCoords.java").read_text(encoding="utf-8")
    main_source = (java_root / "ai/agentzero/a0lite/MainActivity.java").read_text(encoding="utf-8")
    check("shot meta recorded", "ShotMeta" in bridge_source and "lastShot" in bridge_source)
    check("shot meta carries view dims and generation",
          "view_width" in bridge_source and "view_height" in bridge_source)
    check("native touch dispatch", "dispatchTouchEvent" in bridge_source
          and "TOOL_TYPE_FINGER" in bridge_source and "SOURCE_TOUCHSCREEN" in bridge_source)
    check("hover via generic motion with mouse tool type",
          "ACTION_HOVER_MOVE" in bridge_source and "dispatchGenericMotionEvent" in bridge_source
          and "TOOL_TYPE_MOUSE" in bridge_source and "SOURCE_MOUSE" in bridge_source)
    check("hover fallback documented and present", "ACTION_MOVE" in bridge_source
          and "hover_fallback" in bridge_source)
    check("drag uses interpolated MOVE chain", "ACTION_MOVE" in bridge_source
          and "postAtTime" in bridge_source and "Math.min(120" in bridge_source)
    check("cancel sends one ACTION_CANCEL", "ACTION_CANCEL" in bridge_source
          and "op.onCancel" in bridge_source and "removeCallbacksAndMessages" in bridge_source)
    check("key dispatch with hold", "dispatchKeyEvent" in bridge_source
          and "KeyCharacterMap" in bridge_source and "KEYCODE_FORWARD_DEL" in bridge_source)
    check("no UI-thread sleeps in the bridge", "Thread.sleep" not in bridge_source)
    check("coordinate helper stays pure", "import android" not in coords_source
          and "shotToView" in coords_source and "aspectDrift" in coords_source)
    check("debug dispatch gate intact", "BuildConfig.DEBUG" in main_source and "a0lite_tool" in main_source)
    probe_region = bridge_source.split("public String controlProbe()", 1)[1].split("private float[] shotPoint", 1)[0]
    check("probe reads password presence and focus type only",
          "input[type=password]" in probe_region and "focused_type" in probe_region
          and ".value" not in probe_region, probe_region[:300])
    key_region = bridge_source.split("public String key(", 1)[1]
    check("key op never reads a field value", ".value" not in key_region)
    check("stale shot fails closed in Java",
          "screenshot is from a previous page" in bridge_source
          and "take browser_screenshot first" in bridge_source
          and "view resized since the screenshot" in bridge_source)
    check("out-of-bounds rejected not clamped in Java",
          "coordinates are outside the screenshot" in bridge_source
          and "inShotBounds" in bridge_source)
    bt_source = (ROOT / "app/src/main/python/a0lite/extensions/browser_tools.py").read_text(encoding="utf-8")
    check("python policy keys first action per generation and url",
          "_control_first_done" in bt_source and "password_present" in bt_source
          and "focused_type" in bt_source)
    check("python never reads a value in the control flow",
          ".value" not in bt_source.split("_coordinate_action", 1)[1].split("@tool", 1)[0])

    bt.set_engine_for_tests(None)
    print(f"test_browser_controls {'PASS' if failures == 0 else 'FAIL'} ({passed} passed, {failures} failed)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
