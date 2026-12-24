#!/usr/bin/env python3
"""Run the local static-page JavaScript snapshot test with the installed Node runtime."""

from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parent.parent
result = subprocess.run(
    ["node", str(ROOT / "tools" / "test_browser_snapshot.mjs")],
    cwd=ROOT, text=True, capture_output=True)
if result.stdout:
    print(result.stdout, end="")
if result.stderr:
    print(result.stderr, end="", file=sys.stderr)
if result.returncode:
    print("browser_snapshot_js=FAIL")
    sys.exit(result.returncode)
print("browser_snapshot_py=PASS")
