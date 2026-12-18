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
