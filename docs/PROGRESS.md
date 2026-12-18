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

## Half-done

(none — every section below this line is either done or not started)

## Not started

- B Tool availability (docs/environment.md is written; the probe, prompt section and
  missing-tool handling are not yet)
- C Custom connectors (MCP servers)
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
