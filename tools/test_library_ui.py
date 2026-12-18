#!/usr/bin/env python3
"""Host tests for the Connector Library UI (python tools/test_library_ui.py).

The Android surfaces suite (test_android_surfaces.py) exercises Python behavior
headlessly; there is no Android device or JVM here, so this suite instead pins
the Java/XML wiring of the library page, the connector detail actions and the
OAuth browser round trip the way a compile would catch them, plus the repo's
no-pictograph rule for MainActivity:

  - the manifest carries launchMode="singleTask" and the a0lite://oauth/callback
    VIEW filter with DEFAULT + BROWSABLE categories;
  - MainActivity overrides onNewIntent and calls the connectors_library /
    connectors_install / connectors_oauth_* boot functions through callAttr;
  - every R.id / R.drawable / R.layout / R.style reference in MainActivity
    resolves to a resource that exists;
  - MainActivity holds no emoji or pictograph glyphs (emoji_lint's ranges).

Standard library only, no network, no Android.
"""

import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

# Windows consoles default to a legacy codepage (cp1252); force UTF-8 so any
# finding context prints instead of crashing the suite itself.
for _stream in (sys.stdout, sys.stderr):
    if hasattr(_stream, "reconfigure"):
        _stream.reconfigure(encoding="utf-8", errors="replace")

sys.path.insert(0, HERE)
import emoji_lint  # noqa: E402  (the repo's own ranges and allowlist)

failures = 0


def check(name, ok, detail=""):
    global failures
    if ok:
        print("ok   " + name)
    else:
        failures += 1
        print("FAIL " + name + (("  -- " + str(detail)[:300]) if detail else ""))


def read(rel):
    with open(os.path.join(ROOT, rel), "rb") as fh:
        return fh.read().decode("utf-8", errors="replace")


MANIFEST = read("app/src/main/AndroidManifest.xml")
MAIN = read("app/src/main/java/ai/agentzero/a0lite/MainActivity.java")
LAYOUT = read("app/src/main/res/layout/activity_main.xml")


def part_manifest():
    """The OAuth round trip needs a singleTask activity with the callback filter."""
    check("manifest launchMode singleTask", 'android:launchMode="singleTask"' in MANIFEST)
    activity = MANIFEST[MANIFEST.index("<activity"):MANIFEST.index("</activity>")]
    check("manifest VIEW filter inside the activity",
          'android:name="android.intent.action.VIEW"' in activity)
    check("manifest BROWSABLE category", "android.intent.category.BROWSABLE" in activity)
    check("manifest DEFAULT category", "android.intent.category.DEFAULT" in activity)
    check("manifest callback scheme a0lite", 'android:scheme="a0lite"' in activity)
    check("manifest callback host oauth", 'android:host="oauth"' in activity)
    check("manifest callback path /callback", 'android:path="/callback"' in activity)


def part_callattrs():
    """The boot functions the library UI and the OAuth flow are coded against."""
    calls = set(re.findall(r'boot\.callAttr\(\s*"([a-z_]+)"', MAIN))
    wanted = {
        "connectors_library": "the catalog fetch",
        "connectors_install": "library install",
        "connectors_list": "installed matching",
        "connectors_test": "anonymous library test",
        "connectors_test_stored": "stored-credential test",
        "connectors_oauth_start": "oauth start",
        "connectors_oauth_callback": "oauth callback",
        "connectors_set_enabled": "disconnect",
        "connectors_refresh": "reconnect",
        "connectors_delete": "remove",
    }
    for name, why in sorted(wanted.items()):
        check("callAttr " + name + " (" + why + ")", name in calls, sorted(calls))
    check("onNewIntent override present", "protected void onNewIntent(Intent intent)" in MAIN)
    check("callback guarded by scheme/host/path",
          all(s in MAIN for s in ('"a0lite".equals(data.getScheme())',
                                  '"oauth".equals(data.getHost())',
                                  '"/callback".equals(data.getPath())')))
    check("callback never runs without a pending flow", "pendingOauthId.isEmpty()" in MAIN)
    check("authorization URL opened with ACTION_VIEW",
          "ACTION_VIEW" in MAIN and "authorization_url" in MAIN)


def part_library_page():
    """The seventh overlay page: declared, wired, and reachable from Connectors."""
    check("page_library in the layout", 'android:id="@+id/page_library"' in LAYOUT)
    check("page_library in the layout XML, seventh page wired",
          "overlayPages[6] = findViewById(R.id.page_library)" in MAIN)
    for rid in ("library_list", "library_chips", "library_search", "back_library",
                "connector_browse"):
        check("id " + rid + " declared", 'android:id="@+id/%s"' % rid in LAYOUT)
        check("id " + rid + " referenced", "R.id." + rid in MAIN)
    check("Browse library button labeled", 'android:text="Browse library"' in LAYOUT)
    check("showPage(6) refreshes the library", "refreshLibrary()" in MAIN
          and "which == 6" in MAIN)
    check("search filters live", "librarySearch.addTextChangedListener" in MAIN)
    check("category chips row rendered", "renderLibraryChips" in MAIN)
    check("old footnote gone", "OAuth is not supported" not in MAIN)


def part_resources():
    """Every app R reference in MainActivity resolves; a rename cannot ship broken.
    android.R.* constants are platform resources and are skipped."""
    ids = set(re.findall(r"(?<!android\.)R\.id\.([A-Za-z0-9_]+)", MAIN))
    declared = set(re.findall(r'"@\+id/([A-Za-z0-9_]+)"', LAYOUT))
    check("all R.id references declared in the layout", ids <= declared,
          sorted(ids - declared))
    drawables = set(re.findall(r"(?<!android\.)R\.drawable\.([A-Za-z0-9_]+)", MAIN))
    have = {os.path.splitext(f)[0]
            for f in os.listdir(os.path.join(ROOT, "app/src/main/res/drawable"))}
    check("all R.drawable references exist", drawables <= have, sorted(drawables - have))
    layouts = set(re.findall(r"(?<!android\.)R\.layout\.([A-Za-z0-9_]+)", MAIN))
    have = {os.path.splitext(f)[0]
            for f in os.listdir(os.path.join(ROOT, "app/src/main/res/layout"))}
    check("all R.layout references exist", layouts <= have, sorted(layouts - have))
    styles = set(re.findall(r'(?<!android\.)R\.style\.([A-Za-z0-9_]+)', MAIN))
    declared_styles = set()
    for values in ("styles.xml", "themes.xml"):
        path = os.path.join(ROOT, "app/src/main/res/values", values)
        if os.path.exists(path):
            declared_styles |= set(re.findall(r'<style name="([A-Za-z0-9_.]+)"', read(
                "app/src/main/res/values/" + values)))
    check("all R.style references exist", styles <= declared_styles, sorted(styles - declared_styles))


def part_no_emoji():
    """MainActivity holds no pictographs, outside the lint's punctuation allowlist."""
    findings = []
    for lineno, line in enumerate(MAIN.splitlines(), start=1):
        for ch in line:
            if emoji_lint.is_pictograph(ch) and ord(ch) not in emoji_lint.ALLOWED:
                findings.append((lineno, hex(ord(ch)), line.strip()[:80]))
    check("no emoji or pictographs in MainActivity", not findings, findings[:3])


def main():
    for part in (part_manifest, part_callattrs, part_library_page, part_resources,
                 part_no_emoji):
        part()
    print("library_ui " + ("PASS" if failures == 0 else "FAIL (%d)" % failures))
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
