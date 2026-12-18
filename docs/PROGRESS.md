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
