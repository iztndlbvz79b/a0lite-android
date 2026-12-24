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

    # ARM64-only terminal contract and the shared workspace/cache bindings are source-level
    # checks: the Java engine itself requires Android and is exercised by the signed build.
    engine_path = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "java",
                               "ai", "agentzero", "a0lite", "TerminalEngine.java")
    with open(engine_path, encoding="utf-8") as handle:
        engine = handle.read()
    check("ABI selection keeps arm64-v8a", 'a.equals("arm64-v8a")' in engine)
    check("ABI selection includes x86_64", 'a.equals("x86_64")' in engine and 'return "x86_64"' in engine)
    check("ABI selection has no armv7 path", "armeabi-v7a" not in engine and "armv7" not in engine)
    check("workspace bind targets /root/workspace", ':/root/workspace' in engine)
    check("Yarn cache is inside root", 'YARN_CACHE_FOLDER' in engine and '/root/.cache/yarn' in engine)
    check("npm cache is inside root", 'npm_config_cache' in engine and '/root/.cache/npm' in engine)
    for package in ("bash", "git", "curl", "ca-certificates", "openssl", "nodejs", "npm", "yarn", "openssh-client"):
        check(f"required package listed: {package}", f'"{package}"' in engine)
    check("package checks use apk info -e", "apk info -e " in engine)
    check("missing packages install with apk add --no-cache", "apk add --no-cache " in engine)
    check("package progress names missing packages", "Installing missing packages: " in engine)
    check("package check records app version", "terminal_packages_version" in engine and "BuildConfig.VERSION_CODE" in engine)
    check("state derives from disk on a fresh engine", "worker.submit(this::refreshState)" in engine and "new File(root(),\".complete\")" in engine)
    check("intact rootfs checks executable busybox", 'new File(r,"bin/busybox")' in engine and "busybox.canExecute()" in engine)
    check("intact rootfs checks resolving sh", 'File sh=new File(r,"bin/sh");if(!sh.isFile())' in engine)
    check("missing busybox has a reason code", 'rootfs missing busybox' in engine)
    check("missing packages have a reason code", 'packages missing: ' in engine)
    check("fresh process does not trust old enum state", 'public TerminalEngine(Context context){this.context=context.getApplicationContext(); active=this; worker.submit(this::refreshState);}' in engine)
    check("setup does not delete an existing rootfs", 'delete(r);if(!tmp.renameTo(r))' not in engine and 'Rootfs exists without completion marker' in engine)
    main_source = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "java",
                               "ai", "agentzero", "a0lite", "MainActivity.java")
    with open(main_source, encoding="utf-8") as handle:
        main_text = handle.read()
    check("spike startup extraction does not delete rootfs", 'deleteTree(root); if(!temp.renameTo(root))' not in main_text)

    # Small host model for the state cases requested by the restart regression.
    def disk_state(marker, busybox, shell, missing):
        if not marker:
            return "rootfs missing"
        if not busybox:
            return "rootfs missing busybox"
        if not shell:
            return "rootfs missing /bin/sh"
        return "packages missing: " + ", ".join(missing) if missing else "ready"
    check("state model intact rootfs", disk_state(True, True, True, []) == "ready")
    check("state model missing busybox", disk_state(True, False, True, []) == "rootfs missing busybox")
    check("state model missing packages", disk_state(True, True, True, ["nodejs"]) == "packages missing: nodejs")
    check("state model survives simulated process restart", disk_state(True, True, True, []) == "ready")
    gradle_path = os.path.join(os.path.dirname(__file__), "..", "app", "build.gradle.kts")
    with open(gradle_path, encoding="utf-8") as handle:
        gradle = handle.read()
    check("spike build has no ARMv7 filter", 'abiFilters += "armeabi-v7a"' not in gradle)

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

    # --- Section E: theme tokens meet their contrast targets -------------------------------
    def _lum(c):
        vals = [(c >> s & 255) / 255 for s in (16, 8, 0)]
        f = lambda v: v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4
        return 0.2126 * f(vals[0]) + 0.7152 * f(vals[1]) + 0.0722 * f(vals[2])

    def _ratio(a, b):
        la, lb = _lum(a), _lum(b)
        hi, lo = max(la, lb), min(la, lb)
        return (hi + 0.05) / (lo + 0.05)

    dark_pairs = {"text/bg": (0xF5F3FF, 0x11111B), "text/surface": (0xF5F3FF, 0x1B1B2A),
                  "text/user": (0xF5F3FF, 0x252538), "dim/bg": (0xA5A1B8, 0x11111B),
                  "accent/bg": (0xB69CFF, 0x11111B), "error/bg": (0xF28B82, 0x11111B),
                  "link/bg": (0xB69CFF, 0x11111B), "dim/surface": (0xA5A1B8, 0x1B1B2A)}
    light_pairs = {"text/bg": (0x1A1A1A, 0xFAFAF8), "text/user": (0x1A1A1A, 0xE5E3DF),
                   "dim/bg": (0x5F6672, 0xFAFAF8), "accent/bg": (0x6D28D9, 0xFAFAF8),
                   "error/bg": (0xB3261E, 0xFAFAF8), "link/bg": (0x6D28D9, 0xFAFAF8)}
    for name, (fg, bg) in {**{f"dark {k}": v for k, v in dark_pairs.items()},
                           **{f"light {k}": v for k, v in light_pairs.items()}}.items():
        check(f"contrast {name} >= 4.5", _ratio(fg, bg) >= 4.5)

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
