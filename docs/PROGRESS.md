# Rebuild progress (branch `wip/rebuild`)

Base: main @ v0.15.1 (versionCode 17). Released features are kept working and re-verified in
section I. Never commit directly to main.

## Done

- **0 Setup**: cloned repo, `main` = v0.15.1 / versionCode 17, newest release = v0.15.1
  ("STOP fixed, compact cards"). Branch `wip/rebuild` created; environment probed
  (docs/environment.md). crash.properties and the signing keystore are missing -> building
  with empty crash token and the debug key (users must uninstall the old app once).
- **A Dialog fix** (all of items 1-8):
  - Cause of the bug: `thinkingDialog()` (MainActivity) built one AlertDialog with
    `setMessage(...)` + `setSingleChoiceItems(...)`; with a message set the list does not
    render on many Android versions, so no level could be picked. It was the only dialog in
    the app mixing message+list (checked all 7; the rest use message+buttons only).
  - `Sheet.java` / `SheetModel.java`: new bottom sheet, compact dark style, ~48dp rows, check
    icon on the current row, dim cost note at the bottom, Cancel row + tap-outside close
    without changes. Thinking sheet: 5 rows with the agreed sublabels; Mode sheet: 2 rows
    (Build/Plan) opened from the chip (previously the chip toggled directly).
  - Item 5: `thinking_supported()` (extensions/android.py, boot.py forwarder) -> dim line
    "This model ignores thinking levels" when the provider says no; rows stay, choice saves.
  - Item 6: theme palette constants, vector icons (ic_check), 48dp targets, content
    descriptions with ", selected" for TalkBack, sublabels wrap (no clipping).
  - Item 7: `hosttest/SheetTest.java` (5/2 rows pinned) and `tools/host_tests.py`
    (reasoning_param mapping: default->none, low/medium/high->effort, max->effort:max;
    boot surface complete). Debug-build guard `Dialogs.java` logs an error when any dialog
    is built with both a message and a list; all builders routed through it.
  - Item 8: `boot.stop()` already exists (v0.15.1) with the startup `_self_check()` logging
    loudly for any missing Java-facing function; verified, extended with
    `thinking_supported` in JAVA_SURFACE.

- **B Tool availability**:
  - docs/environment.md: host tool table + phone sandbox rules + fallbacks (items 10, 14, 15).
  - Item 11: `probe_device_tools()` in extensions/android.py, run from the app's own Python at
    boot (boot.start calls it before extensions load; version passed from
    BuildConfig.VERSION_NAME), 27 tools (sh..python3, pm, am), shutil.which + direct-spawn
    fallback, JSON cache at filesDir/device_tools.json, refreshed when the version changes,
    everything in try/except.
  - Item 12: `device_tools_section` hook adds a "Tools on this device" system-prompt section
    from the cache (measured ~74 tokens; hints: no python3 -> sh/awk/sed; no PTY -> pipes;
    no PDF extractor -> plain text only).
  - Item 13: `missing_tool_guard` (@before tools.invoke) answers a known-miss command with
    "command not found: <name>" without running it; `missing_tool_learn` (@after) adds names
    from "x: not found" terminal results to the session's missing set; never retried twice.
  - Item 14: workspace snapshots rewritten on os.scandir; PTY/pipe fallback, /proc probing,
    os.killpg Stop already in place from earlier releases and kept; PDF rule in the prompt.
  - Item 15: host fallbacks documented in environment.md (no Figma -> ui-style.md; no review
    sub-agent -> self-review checklist; no adb device -> phone checklist).
  - Host tests: probe output/section/guard/learn pinned in tools/host_tests.py (PASS).

- **E Theme**:
  - Theme.java: tokens defined once (dark default #15171E family per spec, light #FAFAF8
    family, pure-black switch sets bg #000000), Dark/Light/System + Pure black in the Aa
    sheet (the Settings screen arrives with D and will absorb it); status/navigation bar
    from tokens; recreate() re-applies.
  - Every hard-coded color removed from activity_main.xml (0 left) and MainActivity/Sheet
    read Theme tokens; the chrome (top bar, tabs, chips, input, send, jump pill, pages) is
    painted by paintChrome() from tokens.
  - Body 16sp default (FONT_SIZES {14,16,18}), chat line spacing 1.4, sans for chat text
    (monospace only for code/terminal/cards).
  - Contrast computed and pinned in tools/host_tests.py: dark text 14.3:1 on bg, 13.0:1 on
    cards, 11.5:1 on user block; dim 6.8:1; accent 11.7:1; error 7.5:1; link 8.5:1. Light:
    text 16.7:1; dim 5.5:1; accent 5.2:1; error 6.3:1; link 6.0:1. All over the 4.5:1 body
    and 3:1 icon targets. 1dp borders are decorative (1.2-1.4:1) and said so.

- **D Layout**:
  - Top bar 48dp (item 31): menu icon, centered one-line title ("A0 Lite" until the first
    user message, then its first 40 chars), New chat icon, 3-dot overflow (New chat,
    Settings, About). Old tab bar removed.
  - Drawer (item 32): New chat button, search field, history list region (rows arrive with
    F), then Skills / Instructions / Connectors / Settings / About; slides in 180ms with a
    scrim; back closes pages then drawer. Full-screen pages with back arrows replace the
    tabs; Settings screen has theme, font, default thinking level, connector timeout,
    history note; About has version + icon license.
  - Messages (item 33): agent replies plain left text 16dp padding, 1.4 spacing; user
    messages a right-aligned rounded block (user-block token, 16dp radius, max 85% width).
  - Markdown was already there (v0.11); code blocks and chips keep their look under tokens.
  - Action row (item 35): copy / retry / more under the last agent reply (24dp icons, 48dp
    targets, Share in "more"); status line is one dim 11sp line, tap expands.
  - Input pill (item 36): 28dp-radius outlined pill, 12dp margins, circular + button
    (Photo/Camera/File menu), "Message" placeholder, grows to 5 lines, circular send button
    that becomes the red STOP; attachment chips sit inside the pill above the field.
  - Chips (item 37) above the pill open the section-A sheets. Scroll-to-bottom is a 40dp
    circle centered above the pill (item 38). Empty screen (item 39): centered icon,
    welcome line, dim provider/model line (new boot.model_line forwarder).

## Half-done

(none — every section below this line is either done or not started)

## Not started

- C Custom connectors (MCP servers) — sub-agent `mcp-dev` building the new-file parts
  (a0lite_android/mcp.py, extensions/connectors.py, tools/fake_mcp_server.py,
  tools/test_connectors.py); MainActivity wiring not started
- D Layout (top bar, drawer, messages, input pill)
- E Theme tokens + contrast report
- F Chat history save/resume
- G Cards/icons/accessibility sweep
- H Test suite expansion (fake MCP server, redaction, history round trip)
- I Verify released features still work
- J Version bump, final build, report, push for review

## Next step

Section C: MCP Streamable HTTP client (stdlib-only) + connectors screen; sub-agents build the
self-contained new-file parts (MCP client, history store) while the main session keeps
MainActivity wiring.
