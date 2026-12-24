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
  - MainActivity holds no emoji or pictograph glyphs (emoji_lint's ranges);
  - v0.18.1: the pre-registered OAuth detail section (GitHub) is wired: the
    Authentication section with its two actions, the credentials dialog (an
    empty secret field leaves a configured one untouched; clearing is an
    explicit button) and the personal-access-token fallback;
  - the deep link captures any a0lite:// URI while a flow is pending, so
    configurable redirect URIs work on-device; redirects without a state
    parameter are ignored silently, and dialog validation never discards
    the typed values.

Standard library only, no network, no Android.
"""

import os
import json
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
    check("manifest host/path pinning dropped",
          'android:host="oauth"' not in activity
          and 'android:path="/callback"' not in activity)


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
        "gateway_add": "add a named custom gateway (v0.19.0)",
    }
    for name, why in sorted(wanted.items()):
        check("callAttr " + name + " (" + why + ")", name in calls, sorted(calls))
    check("onNewIntent override present", "protected void onNewIntent(Intent intent)" in MAIN)
    check("callback guarded by scheme plus a state parameter (v0.20.8: works from a cold start too)",
          '"a0lite".equals(data.getScheme())' in MAIN
          and "pendingOauthId.isEmpty()" not in MAIN.split("private void dispatchOauthCallback")[-1].split("private void runOauthCallback")[0]
          and "flushOauthCallback()" in MAIN)
    check("host/path pinning dropped for configurable redirects",
          '"oauth".equals(data.getHost())' not in MAIN
          and '"/callback".equals(data.getPath())' not in MAIN)
    check("stray redirects without a state are ignored silently",
          'data.getQueryParameter("state")' in MAIN)
    check("an unknown-state rejection is suppressed by structured code only",
          '!"unknown_state".equals(code)' in MAIN
          and 'data2.optString("code", "")' in MAIN
          and '"unknown state".equals(' not in MAIN)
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


def part_pre_registered():
    """v0.18.1: the GitHub-style pre-registered OAuth detail page and its bridge."""
    check("callback URI constant in MainActivity",
          'private static final String OAUTH_CALLBACK = "a0lite://oauth/callback";' in MAIN)
    check("pre-registered catalog flag read",
          '"pre-registered".equals(entry.optString("registration"))' in MAIN)
    check("catalog entry matched for saved connectors", "catalogEntryFor" in MAIN)
    check("libraryJson is volatile (read on runBg, written on runUi)",
          "private volatile String libraryJson" in MAIN)
    check("Authentication section header", '"Authentication"' in MAIN)
    check("section explains the own OAuth App setup",
          "does not support automatic app registration" in MAIN
          and "callback URL" in MAIN)
    check("credentials state shown, never the secret",
          "Client secret: " in MAIN and '"configured" : "not set"' in MAIN)
    check("Enter OAuth credentials action", '"Enter OAuth credentials"' in MAIN)
    check("personal access token action", '"Use personal access token instead"' in MAIN)
    check("credentials dialog asks for client id and secret",
          '"Client ID"' in MAIN and "Client secret (stored encrypted" in MAIN)
    check("empty secret field leaves a configured secret untouched",
          "secretText.isEmpty() ? null : secretText" in MAIN)
    check("clearing is an explicit button, labeled with what it clears",
          '"Clear secret"' in MAIN and '"Clear client ID"' in MAIN
          and '"Clear saved credentials"' in MAIN)
    check("clearing does not auto-start the OAuth flow",
          "currentRedirect, false, onSaved)" in MAIN
          and "if (startFlow && onSaved != null)" in MAIN)
    check("clearing keeps unrelated fields via null",
          "idSet ? \"\" : null, secretSet ? \"\" : null" in MAIN)
    check("credentials dialog knows whether a secret is set",
          "boolean secretSet" in MAIN)
    check("dialog validation keeps the typed values on screen",
          '"Save", null) // replaced below: Save only after the fields check out' in MAIN
          and "BUTTON_POSITIVE).setOnClickListener" in MAIN)
    check("token dialog keeps the value secret",
          "Personal access token" in MAIN
          and "TYPE_TEXT_VARIATION_PASSWORD" in MAIN)
    check("credentials saved through the update bridge",
          'boot.callAttr("connectors_oauth_credentials"' in MAIN)
    check("default redirect never pinned into the config",
          "OAUTH_CALLBACK.equals(currentRedirect)) ? null : currentRedirect" in MAIN
          and 'clientSecret, redirect).toString();' in MAIN
          and 'clientSecret, OAUTH_CALLBACK)' not in MAIN)
    check("the connector's redirect override reaches the save path",
          'c.optString("redirect_uri", "")' in MAIN
          and 'installed.optString("redirect_uri", "")' in MAIN)
    check("bearer switch through connectors_update",
          'boot.callAttr("connectors_update", cid, "", "", "bearer"' in MAIN)
    check("fallback install passes the token as the key",
          "installFromLibrary(entry, token" in MAIN)
    check("library install then credentials for uninstalled entries",
          "installThenCredentials" in MAIN)
    check("connect after saving the credentials",
          "oauthCredentialsDialog(cid, name, \"\", () -> oauthStart(cid, name))" in MAIN
          or "() -> oauthStart(cid, name)" in MAIN)
    check("catalog metadata surfaced to the UI", "docsUrl" in MAIN
          and "authAlternativesNote" in MAIN)


def part_render_tables():
    """v0.20.12: pipe tables render as aligned rows; the bottom sheet scrolls when tall."""
    md = read("app/src/main/java/ai/agentzero/a0lite/Md.java")
    sheet = read("app/src/main/java/ai/agentzero/a0lite/Sheet.java")
    check("pipe table rows detected", "isTableRow" in md and 'startsWith("|")' in md)
    check("markdown separator row recognised", "isTableRule" in md and '"-{1,}"' not in md)
    check("table block flushed into the reply", "flushTable" in md and "table.clear()" in md)
    check("sheet body scrolls inside a capped ScrollView",
          "MaxScrollView" in sheet and "0.75f" in sheet)
    codex = read("app/src/main/python/a0lite/plugins/a0lite/codex/extensions/codex.py")
    check("responses API registered as an API-key protocol",
          'llm.APIS["responses"] = responses' in codex)
    check("gateway protocol picker offers Responses API",
          '"Responses API (wire_api = responses)"' in MAIN
          and 'responsesChoice.isChecked() ? "responses"' in MAIN)


def part_settings_visual():
    """Settings rows keep a clear, tappable card hierarchy in both themes."""
    check("settings rows have rounded surface cards and 48dp+ tap targets",
          "Glass.surface(this, 18)" in MAIN and "row.setMinimumHeight(dip(72))" in MAIN
          and "row.setElevation(dip(2))" in MAIN)
    check("settings rows show leading icons and a trailing navigation cue",
          "settingsIcon(label)" in MAIN and "R.drawable.ic_chevron_right" in MAIN)
    check("settings row entrance still respects reduced motion",
          "if (open != null)" in MAIN and "enterView(row, 6, Motion.SMALL)" in MAIN
          and "return !replaying && !archiveReplay && Motion.enabled(this)" in MAIN)


def part_jelly_touch_feedback():
    """Spring feedback stays on compact controls; content and drags stay steady."""
    motion = read("app/src/main/java/ai/agentzero/a0lite/Motion.java")
    touch = read("app/src/main/java/ai/agentzero/a0lite/TouchFeedback.java")
    entrance = motion.split("static void enter(", 1)[1].split("static void press(", 1)[0]
    check("entrances never scale or overshoot content",
          "setInterpolator(JELLY)" not in entrance and "setScaleX(0.97f)" not in entrance
          and "setInterpolator(EASE)" in entrance)
    check("motion durations stay in the requested range",
          "static final long PRESS = 120" in motion
          and "static final long SMALL = 180" in motion
          and "static final long ENTRANCE = 280" in motion)
    check("system remove-animations setting disables motion",
          "Settings.Global.ANIMATOR_DURATION_SCALE" in motion
          and "== 0f" in motion and "PREF_MOTION" in motion)
    check("content excluded from press feedback",
          "view instanceof android.webkit.WebView" in motion
          and "text.isTextSelectable()" in motion and "text.getMovementMethod()" in motion
          and "view.getHeight() <= dp(view, 64)" in motion)
    check("new chat blocks enter once without replay animation",
          "enterView(view, 6, Motion.SMALL)" in MAIN
          and "!K_REPLY_ACTIONS.equals(segment[1])" in MAIN
          and "!replaying && !archiveReplay && Motion.enabled(this)" in MAIN
          and "Motion.enter(view, 8, Motion.ENTRANCE)" not in MAIN)
    check("activity and tool folds use the short standard motion gate",
          "Motion.fold(rows, open)" in MAIN and "Motion.fold(body, open)" in MAIN
          and "!canAnimate() || !Motion.isFolding" in MAIN
          and "static final long SMALL = 180" in motion
          and "FOLD_EASE" in motion and "AccelerateDecelerateInterpolator" in motion)
    check("archive replay restores motion only after the transcript",
          "me.archiveReplay = true" in MAIN and "me.archiveReplay = false" in MAIN
          and "replayScrollRequested" in MAIN and "scroll.fullScroll(View.FOCUS_DOWN)" in MAIN)
    check("scroll and multitouch cancel press without a bounce",
          "getScaledTouchSlop()" in MAIN and "ACTION_POINTER_DOWN" in MAIN
          and "Motion.cancelPress(touchTarget)" in MAIN and "touchFeedback.cancel()" in MAIN)
    check("global touch halo pulses at the pointer and fades away",
          "touchFeedback.pulse(x, y)" in MAIN and "canvas.drawCircle(x, y" in touch
          and "setDuration(420)" in touch)
    check("clickable targets spring on down/up with reduced-motion gate",
          "Motion.clickableAt(content, x, y)" in MAIN
          and "Motion.press(touchTarget, true)" in MAIN
          and "Motion.press(touchTarget, false)" in MAIN
          and "if (!enabled(view.getContext()))" in motion)


def part_image_generation_and_fonts():
    """Image generation is a guarded Images API tool; chat supports system and imported fonts."""
    main = MAIN
    tools = read("app/src/main/python/a0lite/extensions/android_tools.py")
    check("image generation is exposed through the Images API and disabled by default",
          '@tool("image_generation"' in tools and '"/images/generations"' in tools
          and '"image_generation": (False' in tools
          and '_ASK_KEYS = _ASK_ONCE | set(_SUBAGENT_ASK.values()) | {"image_generation"}' in tools)
    check("generated image is saved in workspace and previews in its tool card",
          'root / "generated_images"' in tools and 'Image file: {output}' in tools
          and '"image_generation".equals(st.tool)' in main and "attachGeneratedPreview" in main)
    check("system and imported font families are offered",
          'settingsAdd("Font family"' in main and '"font_import"' in main
          and 'endsWith(".ttf")' in main and 'endsWith(".otf")' in main
          and 'endsWith(".ttc")' in main and "watchFontFamilyTree" in main)


def part_android_trust_startup():
    """The app trusts its private workspace after Android's fcntl-free config lock is loaded."""
    boot = read("app/src/main/python/a0lite_android/boot.py")
    trust = read("app/src/main/python/a0lite/extensions/trust.py")
    check("Android extensions load before private workspace trust is saved",
          boot.index("extensions.load([])") < boot.index("manage.ensure_workspace()"))
    check("trust acceptance never execs a new process inside Android",
          "in_app = bridge.sink is not None" in trust
          and "if in_app:" in trust and "commands.restart(sys.argv[1:])" in trust
          and trust.index("else:") > trust.index("if in_app:"))


def part_freellmapi_provider():
    """FreeLLMAPI (Experimental) is a first-class preset and uses the generic provider UI path."""
    provider_config = json.loads(read("app/src/main/python/a0lite/config.json"))["providers"]["freellmapi"]
    check("FreeLLMAPI (Experimental) preset is declared", provider_config.get("title") == "FreeLLMAPI (Experimental)")
    check("FreeLLMAPI (Experimental) defaults to the local router",
          provider_config.get("url") == "http://localhost:3001/v1")
    check("FreeLLMAPI (Experimental) asks for a configurable endpoint",
          provider_config.get("ask") == ["url"])
    check("FreeLLMAPI (Experimental) advertises server-side routing and failover",
          "automatic failover" in provider_config.get("description", "").lower())
    check("provider settings expose dynamic model discovery",
          'boot.callAttr("models_list", name)' in MAIN
          and 'boot.callAttr("provider_apply", theName, values.toString())' in MAIN)
    check("FreeLLMAPI (Experimental) save action performs an explicit connection test",
          'String saveLabel = "freellmapi".equals(name) ? "Save & test" : "Save"' in MAIN)
    check("FreeLLMAPI (Experimental) remote HTTP guard is present",
          "FreeLLMAPI (Experimental) remote endpoints must use https://" in read("app/src/main/python/a0lite_android/boot.py"))


def part_liquid_glass():
    """Liquid Glass keeps readable dark surfaces and a safe pre-31 fallback."""
    glass = read("app/src/main/java/ai/agentzero/a0lite/Glass.java")
    theme = read("app/src/main/java/ai/agentzero/a0lite/Theme.java")
    dialogs = read("app/src/main/java/ai/agentzero/a0lite/Dialogs.java")
    sheet = read("app/src/main/java/ai/agentzero/a0lite/Sheet.java")
    gradle = read("app/build.gradle.kts")
    check("Liquid Glass does not raise minSdk", "minSdk = 26" in gradle)
    check("real blur is gated to Android 12+",
          "Build.VERSION.SDK_INT >= 31" in glass and "setBackgroundBlurRadius" in glass
          and "!blurSupported()" in glass)
    check("pre-31 fallback has gradients, highlight edges and shadows",
          "GLASS_SCREEN_TOP" in theme and "GLASS_EDGE" in glass
          and "setElevation" in glass and "Build.VERSION.SDK_INT >= 21" in glass)
    check("glass surfaces use larger radii and retain the purple accent",
          "Glass.surface(this, 18)" in MAIN and "Glass.surface(this, 30, true)" in MAIN
          and "ACCENT = 0xFFB69CFF" in theme)
    scroll_tags = re.findall(r"<(?:ScrollView|HorizontalScrollView)\b[^>]*>", LAYOUT)
    check("every XML scroll container hides scrollbars",
          bool(scroll_tags) and all('android:scrollbars="none"' in tag for tag in scroll_tags))
    java = MAIN + glass + dialogs + sheet
    check("programmatic scroll containers keep scrolling but hide bars",
          "setHorizontalScrollBarEnabled(true)" not in java
          and "setVerticalScrollBarEnabled(true)" not in java
          and "Glass.hideScrollbars" in dialogs and "Glass.hideScrollbars" in sheet
          and "setVerticalScrollBarEnabled(false)" in java)
    lowered = java.lower()
    check("no Apple fonts, symbols or asset names are introduced",
          not any(token in lowered for token in ("sf pro", "sf symbols", "san francisco", ".sf2", ".sfns")))


def part_no_emoji():
    """MainActivity holds no pictographs, outside the lint's punctuation allowlist."""
    findings = []
    for lineno, line in enumerate(MAIN.splitlines(), start=1):
        for ch in line:
            if emoji_lint.is_pictograph(ch) and ord(ch) not in emoji_lint.ALLOWED:
                findings.append((lineno, hex(ord(ch)), line.strip()[:80]))
    check("no emoji or pictographs in MainActivity", not findings, findings[:3])


def main():
    for part in (part_manifest, part_callattrs, part_library_page, part_pre_registered,
                 part_resources, part_render_tables, part_settings_visual,
                 part_jelly_touch_feedback, part_image_generation_and_fonts,
                 part_android_trust_startup, part_freellmapi_provider, part_liquid_glass,
                 part_no_emoji):
        part()
    print("library_ui " + ("PASS" if failures == 0 else "FAIL (%d)" % failures))
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
