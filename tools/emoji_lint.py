#!/usr/bin/env python3
"""emoji_lint.py - fail the build if emoji/pictograph glyphs are used in app sources.

a0lite is a dark-terminal-style app: pictographs render inconsistently across
Android versions and cannot be tinted like vector drawables. Icon-like glyphs
must be replaced by res/drawable/ic_*.xml vector icons.

Scanned paths (relative to the repo root):
    app/src/main/java
    app/src/main/python
    app/src/main/res

Ranges scanned: U+1F000-U+1FAFF, U+2600-U+27BF, U+2B00-U+2BFF,
                U+2190-U+21FF, U+25A0-U+25FF, plus U+FE0F (variation selector).

Allowlist (pure punctuation, intentionally not flagged): U+2026 ellipsis,
U+00B7 middle dot, U+2022 bullet.

Usage:
    python tools/emoji_lint.py <repo-root>

Exit status: 0 = clean (only allowlisted characters), 1 = pictographs found,
2 = usage or filesystem error.

Wired into build.gradle.kts since v0.15.0: every preBuild runs this lint and
a pictograph in the app's own UI strings fails the build.
"""

import os
import sys

# Windows consoles default to a legacy codepage (cp1252); force UTF-8 so
# printing glyph context never crashes the lint itself.
for _stream in (sys.stdout, sys.stderr):
    if hasattr(_stream, "reconfigure"):
        _stream.reconfigure(encoding="utf-8", errors="replace")

# Characters that are plain punctuation and allowed to stay as text.
ALLOWED = {
    0x2026,  # HORIZONTAL ELLIPSIS ...
    0x00B7,  # MIDDLE DOT ·
    0x2022,  # BULLET •
}

# Inclusive code point ranges treated as emoji/pictographs.
RANGES = (
    (0x1F000, 0x1FAFF),  # mahjong..symbols & pictographs extended-A
    (0x2300, 0x23FF),    # misc technical: the clocks and hourglasses this app just swept out
    (0x2600, 0x27BF),    # misc symbols, dingbats
    (0x2B00, 0x2BFF),    # misc symbols and arrows
    (0x2190, 0x21FF),    # arrows
    (0x25A0, 0x25FF),    # geometric shapes
    (0xFE0F, 0xFE0F),    # VARIATION SELECTOR-16 (emoji presentation)
)

SCAN_DIRS = ("app/src/main/java", "app/src/main/python", "app/src/main/res")

SKIP_DIRS = {"__pycache__", ".git", "build", ".gradle"}
# The vendored a0lite core and its own docs are not the app's UI strings. Everything under
# a0lite/core and a0lite/extensions is vendored EXCEPT android.py, which is the app's own
# Android extension and stays under the lint (the bridge lives in a0lite_android, ours too).
SKIP_PREFIXES = ("app/src/main/python/a0lite/core/", "app/src/main/python/a0lite/extensions/",
                 "app/src/main/python/a0lite/plugins/")
OURS = {"app/src/main/python/a0lite/extensions/android.py"}


def is_vendored(rel):
    return rel not in OURS and rel.startswith(SKIP_PREFIXES)
TEXT_EXTS = {".java", ".kt", ".kts", ".py", ".xml", ".md", ".txt",
             ".properties", ".pro", ".json", ".cfg", ".ini", ".gradle"}
SKIP_EXTS = {".pyc", ".pyo", ".png", ".jpg", ".jpeg", ".gif", ".webp",
             ".jar", ".class", ".so", ".bin"}


def is_pictograph(ch):
    cp = ord(ch)
    for lo, hi in RANGES:
        if lo <= cp <= hi:
            return True
    return False


def iter_files(root):
    for sub in SCAN_DIRS:
        base = os.path.join(root, sub)
        if not os.path.isdir(base):
            sys.stderr.write("emoji_lint: missing directory: %s\n" % base)
            continue
        for dirpath, dirnames, filenames in os.walk(base):
            dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
            for fn in sorted(filenames):
                ext = os.path.splitext(fn)[1].lower()
                if ext in SKIP_EXTS:
                    continue
                if ext not in TEXT_EXTS:
                    continue
                full = os.path.join(dirpath, fn)
                rel = os.path.relpath(full, root).replace("\\", "/")
                if is_vendored(rel):
                    continue  # vendored a0lite core and its docs: not the app's UI strings
                yield full


def scan(root):
    findings = []   # (relpath, lineno, char, context) not on allowlist
    allowed = []    # same tuple, allowlisted characters
    for path in iter_files(root):
        try:
            with open(path, "rb") as fh:
                text = fh.read().decode("utf-8", errors="replace")
        except OSError as exc:
            sys.stderr.write("emoji_lint: cannot read %s: %s\n" % (path, exc))
            continue
        rel = os.path.relpath(path, root).replace(os.sep, "/")
        for lineno, line in enumerate(text.splitlines(), start=1):
            for ch in line:
                if is_pictograph(ch):
                    entry = (rel, lineno, ch, line.strip())
                    if ord(ch) in ALLOWED:
                        allowed.append(entry)
                    else:
                        findings.append(entry)
    return findings, allowed


def main(argv):
    root = argv[1] if len(argv) > 1 else "."
    if not os.path.isdir(root):
        sys.stderr.write("emoji_lint: not a directory: %s\n" % root)
        return 2
    findings, allowed = scan(root)

    def show(entry):
        rel, lineno, ch, ctx = entry
        if len(ctx) > 110:
            ctx = ctx[:107] + "..."
        tag = "allowed" if ord(ch) in ALLOWED else "FLAG"
        return "%s:%d: U+%04X %r [%s] %s" % (rel, lineno, ord(ch), ch, tag, ctx)

    for entry in findings:
        print(show(entry))
    for entry in allowed:
        print(show(entry))

    files = sorted({e[0] for e in findings})
    print("")
    print("emoji_lint: %d pictograph finding(s) in %d file(s); "
          "%d allowlisted occurrence(s) (U+2026, U+00B7, U+2022)"
          % (len(findings), len(files), len(allowed)))
    if files:
        print("emoji_lint: files with findings:")
        for f in files:
            n = sum(1 for e in findings if e[0] == f)
            print("emoji_lint:   %3d  %s" % (n, f))
        print("emoji_lint: FAIL - replace pictographs with res/drawable/ic_*.xml"
              " vectors (see docs/emoji-sweep.md)")
        return 1
    print("emoji_lint: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
