#!/usr/bin/env python3
"""Host tests for a0lite-android (run with python3 tools/host_tests.py).

Section A of the rebuild: the thinking-level -> reasoning-parameter mapping the app
sends to the provider for each sheet row, and the boot surface the Java side calls.
No Android, no network: the modules import cleanly off-device.
"""

import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python", "a0lite"))
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"))

failures = 0


def check(name, ok):
    global failures
    if not ok:
        failures += 1
        print("FAIL " + name)
    else:
        print("ok   " + name)


def main():
    import extensions.android as android

    # Default sends no reasoning parameter at all; every other level sends its effort,
    # and "max" rides on effort alone (never max_tokens next to it).
    check("default -> no reasoning parameter", android.reasoning_param("default") is None)
    check("low -> effort low", android.reasoning_param("low") == {"effort": "low"})
    check("medium -> effort medium", android.reasoning_param("medium") == {"effort": "medium"})
    check("high -> effort high", android.reasoning_param("high") == {"effort": "high"})
    check("max -> effort max only", android.reasoning_param("max") == {"effort": "max"})
    check("unknown level raises", _raises(lambda: android.reasoning_param("ultra")))
    check("level names are case-normalized", android.reasoning_param(" High ") == {"effort": "high"})

    # thinking_supported: unknown unless a provider config says otherwise; never raises.
    check("thinking_supported never raises", android.thinking_supported() in ("yes", "no", "unknown"))

    # The boot surface: every function MainActivity may call exists (the STOP lesson).
    import a0lite_android.boot as boot
    missing = [n for n in boot.JAVA_SURFACE if not callable(getattr(boot, n, None))]
    check("boot surface complete", missing == [])
    check("boot.thinking_supported exists", callable(getattr(boot, "thinking_supported", None)))

    # --- Section B: the device-tool probe and the prompt section it feeds -------------------
    android._probe_cache = {"version": "t", "available": ["sh", "ls", "cat", "grep", "sed"],
                            "missing": ["python3", "lsof"], "pty": False}
    android._missing_tools.clear()
    call = type("C", (), {"result": {}})()
    android.device_tools_section(call)
    section = call.result["device_tools"]
    check("section names the device", "Tools on this device" in section)
    check("section lists available", "sh, ls, cat, grep, sed" in section)
    check("section lists missing", "python3, lsof" in section)
    check("section hints python3 alternative", "use sh/awk/sed" in section)
    check("section hints pipes without PTY", "No PTY: commands run through pipes" in section)
    check("section says no PDF extractor", "plain-text files only" in section)
    check("section stays small", len(section) // 4 < 150)
    check("probe cache reused, not reprobed", android._probe_cache["version"] == "t")

    # Missing-tool guard: a known miss answers at once, never runs again.
    android._missing_tools.update({"python3"})
    terminal = type("T", (), {"name": "terminal"})()
    call = type("C", (), {"args": (terminal, {"command": "python3 -V"}), "result": None})()
    android.missing_tool_guard(call)
    check("known miss is blocked", call.result is not None and "command not found: python3" in call.result.text)
    call = type("C", (), {"args": (terminal, {"command": "ls -la"}), "result": None})()
    android.missing_tool_guard(call)
    check("available command not blocked", call.result is None)
    # Learning: a not-found result adds the name.
    call = type("C", (), {"result": type("R", (), {"text": "sh: wget: not found"})()})()
    android.missing_tool_learn(call)
    check("not-found result learned", "wget" in android._missing_tools)
    android._probe_cache = None
    android._missing_tools.clear()

    print("host_tests " + ("PASS" if failures == 0 else f"FAIL ({failures})"))
    return 0 if failures == 0 else 1


def _raises(fn):
    try:
        fn()
        return False
    except ValueError:
        return True


if __name__ == "__main__":
    sys.exit(main())
