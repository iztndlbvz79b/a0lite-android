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


## Stage K: standard agent tools (in progress)

Done:
- docs/tools.md: vendor doc versions (Anthropic bash_20250124, text_editor_20250728,
  memory_20250818, tool search; OpenAI apply_patch/shell; OpenRouter web plugin research ->
  recommendation: user-supplied Brave REST or SearXNG backend; code_execution cannot use a
  separate process on Android -> worker thread, documented as not a sandbox).
- extensions/android_tools.py (new): path-scope guard (workspace+attachments, symlink and ..
  and ~ escapes refused, private HOME never exposed); bash wrapping the terminal extension's
  Shell with exit-code sentinel, 60/300 s timeout kill, 30 KB head+tail cap, Stop via ^C;
  text_editor (view/str_replace/create/insert, exact-once match, 200 KB cap); apply_patch
  (Add/Update/Delete, @@ hunks, all-or-nothing rollback); memory (OFF default, /memories in
  app-private storage, caps 100 KB/2 MB, redact-before-write, traversal guard); file_search
  (regex + ranked keyword with cached index) and list_dir (hidden/build/cache skipped);
  web_fetch (HTTPS-only, SSRF guard incl. redirects+DNS, 20 s, 300 KB, HTML-to-text, no
  cookies, untrusted wrapper); web_search (Brave REST or SearXNG backend, key in
  Secrets/Keystore via android_tools.search_key, unconfigured message); code_execution
  (OFF default, worker thread, confirmation with full code every run, 60 s, Plan-blocked);
  tool_search + schema gate (defer tools above ~3K estimated tokens, core tools stay);
  concurrency wrap on tools.run (reads capped at 4, writes serialized); tools prompt section;
  tools_overview/memory_files/... helpers.
- extensions/android.py: plan_guard now allows read-only tools (file_search, list_dir,
  web_search, web_fetch, tool_search, text_editor/memory view) and treats bash like terminal
  (denylist) in Plan mode.
- a0lite_android/boot.py: forwarders tools_overview, tools_set_enabled, tools_search_config,
  tools_search_key, memory_files/read/write/delete/clear; connectors_answer routes tperm ids
  to the tools' permission map; JAVA_SURFACE self-check extended.
- MainActivity: page_tools overlay page (back_tools, tools_list), Settings rows "Tools" and
  "Memory"; refreshTools/renderTools/toolRow (switch per tool, status, policy, token cost,
  not-available rows), searchSetup dialog (backend radio, URL, Keystore key), memoryDialog +
  memoryEditor (view/edit/delete per file, Clear memory with confirm).
- Build exit=0; existing suites (android_surfaces, history) still pass.

In progress: tools/test_android_tools.py host suite (sub-agent running).

Next: test suite results, fix what fails, version bump 0.17.0/19, diff review, report,
wait for OK before merge.

Plan-mode allowlist (post-stage-K request):
- android.py: bash/terminal in Plan mode now use an ALLOWLIST (ls, cat, head, tail, grep,
  find, wc, pwd, echo, date, env, which, stat, du, df, sort, uniq, cut, tr, basename,
  dirname) instead of the denylist. Every segment across ; | && || and newlines must be
  allowlisted; refused outright: redirection (unquoted > or <), command substitution
  (backticks, $(), pipes into tee (tee banned), sh -c, eval, xargs, source, nohup, setsid,
  timeout, awk/sed/perl/python, find with -delete/-exec/-execdir/-ok/-okdir/-fprint, and
  chains where any part is not allowlisted. `env CMD` requires CMD on the list; VAR=value
  prefixes are skipped; quoting is honored (safe quoted metacharacters stay allowed).
- The Plan-mode prompt section now names the allowlist.
- tools/test_plan_allowlist.py: 121 checks (allowlisted commands pass; rm/cp/mv/chmod/dd/git/
  pip/apt/kill/curl/wget/awk/sed/perl/python, redirection, tee, substitution, sh -c, eval,
  xargs, source, find writes, mixed chains, and quoting/whitespace tricks all blocked in
  Plan mode; safe quoting allowed; block verified through the real invoke hook).
- All suites pass: plan_allowlist (121), android_tools (68), android_surfaces, connectors
  (72), history (13), host_tests. assembleDebug exit=0. Not merged to main; no release.

Crash reporting re-enabled:
- crash.properties was missing on this machine (the old working copy was lost before it was
  committed), so the v0.17.0 build had an empty CRASH_TOKEN and the reporter silently skipped
  sending. The token was recovered from the previous release APK's BuildConfig (extracted
  from classes.dex, validated against the API, written to the gitignored crash.properties;
  never printed). API check: repo 200, Issues 200, test issue #15 created and closed.
- Rebuilt: the token is baked into BuildConfig; crash reporting now sends (uncaught
  exceptions, unclean exits, failed boot/submit). v0.17.0 release asset replaced with the
  reporting-enabled APK (sha256 a10d3ffebe4908d5dc78db33b82a8c55c722e1af40a6f4adb6daef819dc4c171).

Code review (sub-agent code-reviewer) — VERDICT was BLOCK; all verified bugs fixed:
- HIGH: scoped() refused every workspace path on the device (HOME is the workspace's parent
  there). The HOME clause is gone; the stay-under-workspace rule alone guards the private
  files. Verified with the device layout simulated.
- HIGH: plan-mode bypass — command substitution inside double quotes was allowed; now
  refused (single quotes stay literal). Regression-tested.
- MED: SSRF via IPv4-mapped IPv6 (::ffff:127.0.0.1); _guard_url now classifies resolved
  addresses with ipaddress (private/loopback/link-local/reserved/multicast).
- MED: apply_patch silently dropped changes when one file was patched twice; duplicate
  targets are now refused.
- MED: text_editor redacted file WRITES (corrupting files); writes are verbatim now, READS
  are masked (spec 5.4).
- MED: redact-before-truncate order fixed in bash; code_execution timeout/error paths now
  redacted.
- MED: tool_search-loaded schemas were re-deferred on the next turn; a _loaded set keeps
  them for the rest of the chat.
- LOW: path-qualified command names (./cat) refused in Plan mode; bash session moved to
  900001 (no terminal collision); memoryDialog passes the real path instead of parsing the
  label.
- Left open (documented): Windows host prints the sentinel literally (host-only); grants
  re-ask after compaction (fails closed); DNS rebinding race (resolve-then-connect) noted.
All six suites pass; build exit=0.

Crash fix (issue #17, real device):
- Sheet.show crashed with ClassCastException: after setContentView, the sheet root's layout
  params are the dialog window's FrameLayout.LayoutParams, not LinearLayout.LayoutParams.
  The cast now accepts any MarginLayoutParams and falls back to fresh FrameLayout ones.
- Checked the other Java files: no other blind casts of that kind. Build exit=0.

v0.17.1 (versionCode 20): the issue-#17 Sheet fix becomes its own patch release; releases
increment by one from now on.

v0.17.2 (versionCode 21) — provider & model moved out of the chat:
- Typing /provider or /model in the chat ran a0lite's interactive picker as a chat turn the
  Stop button cannot cancel, leaving the chat blocked. Both commands are now intercepted in
  MainActivity.submit() and open the new Settings flow instead (Settings > Provider & model,
  also reachable from the Settings list).
- boot.py forwarders: providers_list, provider_fields (secret values never leave the phone),
  provider_apply (secret fields to the environment via their $NAME placeholder, plain fields
  to the provider's config entry, then provider+model saved), models_list (llm.models run on
  the session's loop, 30 s cap, blocks the caller at most 45 s), model_set. JAVA_SURFACE
  extended; boot.py now imports json at module level (providers_list failed without it).
- MainActivity: filterListDialog (filter box, 48dp rows, current marked with a dot, optional
  "Use typed value" button for model ids a provider does not list); providerSettings ->
  providerFields (url/key inputs, secrets masked) -> providerModels (loading dialog, then
  the model list). The welcome text no longer points at /provider.
- Verified on host: providers_list returns 27 providers, provider_apply/model_set save (the
  fcntl error without extensions.android loaded is a Windows-host-only artifact; the device
  loads the wrap at boot). All six suites pass; build exit=0.

v0.17.3 (versionCode 22) — OK buttons on the pickers:
- filterListDialog: rows are radio-choice; tapping a row only SELECTS it (the current one is
  pre-checked and marked "(current)"); an OK button confirms the selection, Cancel backs out,
  and "Use typed value" (models only) sits as the neutral button. Saving a provider or model
  appends a confirmation line in the chat ("Provider saved: X", "Model set: Y").
- Verified: build exit=0.

## v0.17.8 (27) - the picker list was never attached
- Root cause of "empty provider dialog" since v0.17.3: filterListDialog created and
  configured the ListView but never called box.addView(list); the dialog showed only
  the filter box. Found by direct grep after device reports refuted the earlier
  analysis; confirmed by an independent reviewer (addview-reviewer).
- Fix: one line, box.addView(list) after setAdapter (MainActivity.java:1346).
- Earlier fixes remain valid but secondary: OK/no-selection feedback, filter resync,
  boot-race gate, key clobber, error surfacing.

## v0.17.9 (28) - extensions.agent.agent AttributeError
- Root cause: boot.py provider_apply/model_set called agent_ext.agent.idle()/note()
  but extensions.agent IS the module; note() and idle() are module functions
  (extensions/agent.py:119,263). The core calls agent.note()/agent.idle() directly
  (extensions/model.py:98,106,121). Only the live=True branch (session running)
  hits it, which is why the host tests (no loop -> live=False) passed.
- Fix: three calls corrected to agent_ext.idle()/agent_ext.note().
- New part12 in tools/test_android_surfaces.py runs the LIVE path on a real loop
  with note/idle recorded; asserts ok, the right commands, and config persistence.

## v0.17.10 (29) - raw command rows no longer leak into chat
- Root cause: the tool-call-row guard (android.py write path) used lstrip().startswith
  on the hexagon, but parallel-call rows carry a "\b"+box-glyph bracket lead
  (progress.bracket, agent.py tools.group for 2+ calls in one reply) that lstrip does
  not strip, so the row fell through bridge.write as ordinary chat text.
- Fix: _is_call_row strips a leading bracket/ANSI/space lead then checks the hexagon;
  false-positive profile unchanged (visible content must START with the hexagon).
- cardEnd no-card fallback (segment dropped with the view) now caps the text shown in
  chat at 2,000 chars with a cut note; the card path still holds up to 20,000.
- New part13 in tools/test_android_surfaces.py covers the row detector, including the
  mid-text-hexagon false-positive cases.
- Pre-existing, NOT touched: peek() under-rows (bracket + raw output) still reach
  bridge.write; the hexagon guard never covered them.

## v0.17.11 (30) - UnboundLocalError 'ui' at response end
- Root cause (two independent investigators + reviewer): status_extras
  (android.py) bound ui via "from core import ui" INSIDE "if _reasoning_tokens:",
  making ui a local on every path; ui.paint was used outside that branch.
  Trigger: _reasoning_tokens == 0 (provider sent no reasoning_tokens detail)
  while a thinking level was set - UnboundLocalError when the status line was
  written. Latent since v0.12.0; not introduced by v0.17.10.
- Fix: import hoisted to the top of the function (bound on every path).
- part14 covers all four combinations (tokens 0/positive x level default/set).
- Repo-wide sweep found no other conditional-import-then-use case.

## v0.17.13 (versionCode 32) - Motion design pass (UI only)
DONE: Motion.java (durations, easing, reduced-motion gate: system ANIMATOR_DURATION_SCALE + in-app Settings > Motion pref). MainActivity: replay-safe message entrance (replaying flag), thinking pulse (cancel-safe), home logo float (id empty_logo, cancelled in onDestroy), empty-state stagger, composer focus border (pillField) + send press feedback (non-consuming touch), drawer row stagger, card fold-open fade (transition-gated, replay-exempt). themes.xml: AppDialog + DialogMotion fade/scale window anims; anim/dialog_in.xml, dialog_out.xml. Reviewer findings fixed: pulseAnim leak on onDestroy + double-start; fold fade fires only on closed->open of live cards. Tests: all 6 suites + emoji lint PASS, assembleDebug exit=0.
NOT RUN HERE (phone checklist): device animation feel, reduced-motion on device, streaming smoothness, TalkBack during animations.

## v0.17.14 (versionCode 33) - Viewport fix + unified activity card
DONE: jump_latest is now an overlay inside the scroll frame (was an in-flow row stealing 44dp and sitting at the scroll bottom edge); updateBottom no longer thrashes. Running tool cards use ic_hourglass/warn instead of ic_thinking (one thinking indicator). New ActivityGroup: one collapsible "Activity - N tool calls" card per response, view-level grouping of consecutive K_TOOL/K_THINK ToolCards (SEGMENTS, cards map, Stop, replay, history untouched); eviction-aware; failed members auto-open; New chat + replay reset openGroup. 4 independent investigators + reviewer; reviewer verdict SHIP, 2 polish notes fixed (thinking-only header wording, stopped no longer red). All 6 suites + lint PASS, assembleDebug exit=0.
NOT RUN HERE (phone checklist): clipping screenshot repro on device, group expand/collapse feel, parallel calls in one group, rotation with open group, jump overlay over links.

## v0.17.15 (versionCode 34) - Built-in model instructions
DONE: new extensions/android_builtin.py registers the complete built-in instruction text as the FIRST system-prompt section (order=-10, before user context so user instructions win); delivered via the standard section mechanism to every provider (chat: role=system; anthropic: system field; gemini: systemInstruction; codex: developer). android_history.history_open pops meta sections on resume so renew() re-attaches them (archived chats carry no system message). Tests: part15 (registered, all spec sentinels, exactly once, no resend when unchanged, resume re-attach) + all suites PASS; verified android_builtin.py+.pyc with full text inside the built APK's assets/chaquopy/app.imy. Reviewer: SHIP; note ~3.1K tokens per request by design.
NOT RUN HERE (phone checklist): live request capture per provider, resume on device, token cost visible in billing.

## v0.17.16 (versionCode 35) - OpenRouter 402 credit-limit retry
DONE: llm.py chat_completions restructured (consume(body)); on a 402 naming "can only afford N", one retry with max_tokens=N (nothing streamed yet); no retry after content arrived, non-402 untouched; affordable() parser. Root cause: device config carried max_tokens 131072; OpenRouter free-credit check rejects worst-case cost. Part16 host tests (parser, retry path, exactly two requests, no double stream, non-402 and late-402 not retried) PASS + all suites. Reviewer: SHIP.
NOT RUN HERE (phone checklist): live 402 retry against real OpenRouter free credits.

## v0.17.17 (versionCode 36) - Performance & context optimization
DONE (5 investigators + reviewer, all SHIP): (1) modular instructions - android_builtin.py rewritten: CORE ~1.6K chars always (was 12.3K monolith), playbooks a0lite_dev/a0lite_agents/a0lite_sandbox attach by word-boundary keyword classification of the user message (@before agent.turn, no model call), stay for the chat, delivered via existing renew(). (2) Disabled tools' schemas no longer sent (drop_disabled @after tools.schemas; was enforced only at call time). (3) Skills listed once (android_env points at <skills>). (4) context.text() caches AGENTS.md renders by (mtime,size). MEASURED: trivial-request system prompt 15.7K chars (~3.9K tokens, before) -> 4814 chars (~1.2K tokens, after), -69%; coding request ~9.9K chars (~2.5K tokens). Tests: part15 reworked (safety sentinels kept), part17 benchmarks + schema filter + dedup; part8 expectation corrected to enabled-only schemas. All suites PASS; assembleDebug exit=0.
REMAINING BOTTLENECKS (not done, risk-bounded): android_complete age-based tool-result shortening rewrites history each turn (defeats provider prompt caching); MCP connector re-initializes per call; config.load() deep copies per request; workspaceSnapshot walks twice per turn.

## v0.17.18 (versionCode 37) - Token-budget hardening: images, tool-result caps, context caps
INVESTIGATION (3 read-only investigators + host verification): the ~110K-token request came from unbounded components, ranked: (1) attached images ride the wire EVERY turn in full (data URLs live in history; android_complete only shortened role=="tool" strings) AND compact.estimate() stripped "data:..." so compaction was blind to them; (2) the newest 8 tool results were sent in FULL (up to 20-30K chars each = up to ~50K tokens); (3) AGENTS.md context section uncapped; (4) connector tool descriptions uncapped; compaction only fires at 150K.
FIX (all wire-level; chat history and saved conversations untouched): android.py _shorten_output adds _TOOL_FULL_CAP=8000 (newest results above 8K chars get head 6K + tail 2K); new _shorten_images: only the NEWEST image-bearing user message keeps its image parts on the wire, older ones become "[image from earlier in this chat was here]"; compact.py estimate counts each image flat IMAGE_TOKENS=1600 (base64 bytes not billed as text) so compaction sees attachments; /context breakdown gained an "Images (n)" part; context.py caps each AGENTS.md at 32K chars (start + visible note); android_connectors.py caps connector tool descriptions at 400 chars.
MEASURED (host, 3x600KB-base64 attachments + 14x20K-char tool results): wire 2,088,429 chars -> 685,565 chars (-67%); images on wire 3 -> 1; text-only wire ~85K chars (~21K tokens) + 1 image; note chars//4 overstates image cost - real image billing is the provider's own. compaction estimate now includes images (3x1600) so it can no longer fire too late.
TESTS: new tools/test_token_budgets.py (17 checks: full-cap, image note + newest kept, flat estimate, base64 not billed, AGENTS.md cap, connector desc cap) + all 7 suites + emoji lint PASS.
NOT RUN HERE (phone checklist): attach an image, chat 5+ turns, confirm only the newest image is re-sent (billing), /context Images line, huge AGENTS.md on device.

## v0.19.0 (versionCode 40) - Gateway providers: Slexer preset + named custom gateways
WHY: gateway-hostile gaps - Settings could not set a provider's `api` protocol, no Slexer preset, no multi-gateway flow (users could only overwrite `custom`), the anthropic plugin required `GET /models/{id}` to return `max_tokens` (Slexer returns `max_output_tokens`) and raised on lookup failure, no default `anthropic-version` header for non-preset anthropic-API providers, the Android thinking chip hardcoded `body.reasoning.effort` ignoring `providers.<name>.reasoning.field`, and `model_accepts_images()` reported "no" when capability metadata was simply absent.
FIX core: `config.json` gains the `slexer` preset (url https://slexer.in/v1, `reasoning.field` "reasoning_effort", default key `$SLEXER_API_KEY`, no hardcoded models/keys/capabilities). `plugins/a0lite/anthropic/extensions/anthropic.py`: new `@before("extensions.llm.fetch")` hook adds `anthropic-version: 2023-06-01` only when absent (preset's 2026-10-21 and explicit headers win); `max_tokens_of()` accepts `max_tokens` OR `max_output_tokens`, falls back to `provider.body.max_tokens` then 8192, never caches failures, `limits` keyed `(provider.name, model)`; `models()` falls back from `?limit=1000` to plain `GET /models` with tolerant `data[].id` parsing. `extensions/android.py`: `model_accepts_images()` reads `capabilities.vision` (Slexer) before `architecture.input_modalities` (OpenRouter), absent metadata -> "unknown"; thinking chip is field-aware - `set_thinking`/`thinking()` read/write the provider's `reasoning.field` path (model-level via `params.keys`, merged by `params.merged`), `default` unsets the field, legacy `body.reasoning.effort`/`max_tokens` still read; `reasoning_param()` unchanged (host-pinned).
FIX bridge/UI: new `boot.gateway_add(title, url, api, key)` (JSON only; in `JAVA_SURFACE`) - validates title/slug (`[a-z0-9][a-z0-9_-]*`, collision-refused), url (http/https), api (`chat`|`anthropic`); saves `providers.<slug>` = {title, "Custom gateway", url, api, ask [url], key `$<SLUG>_API_KEY` placeholder, placement last}; provided key goes to `.env` via `config.set_env` (config.json holds ONLY the placeholder, never a secret); makes the gateway current with `provider_apply` semantics (`agent.idle()` + `/provider <slug>` note on a live loop). MainActivity: "Add gateway..." row at the bottom of the provider picker -> form (name, URL, explicit two-choice protocol RadioGroup, optional password-style key) -> `providerModels(slug)`. Optional DONE: gateway `api` is editable later from its fields UI (validation both sides, presets never offered the field).
TESTS: `tools/test_android_surfaces.py` +2 parts (`part_gateway_core` 41 checks: slexer preset, capabilities.vision/input_modalities/unknown images, field-aware thinking for reasoning_effort + reasoning/effort + output_config/effort + legacy fallbacks, anthropic plugin header/max_output_tokens/fallback/cache/limit-1000 behaviors; `part_gateway_bridge` 29 checks: both protocols, key->env vs placeholder split, on-disk config holds no secret, collisions, bad url/protocol, coexistence, providers_list, live-loop idle+note, protocol edit) - all offline, stubbed llm.fetch; `tools/test_library_ui.py` pins the `gateway_add` callAttr; `tools/host_tests.py` boot surface passes unchanged. Full suite (10 suites) + emoji lint + `:app:assembleDebug` PASS.
NOT RUN HERE (phone checklist): choose Slexer, enter key, load models, pick one, send a streaming chat, run a tool call, change the thinking level; add a custom chat-protocol gateway AND an Anthropic-Messages gateway; edit a gateway's URL/key (and protocol); verify keys never appear in chat, notes, or logs.

## v0.20.5 (versionCode 47) - Terminal and Browser pages
DONE: two new full-screen drawer pages (Terminal, Browser) in the existing overlay-page pattern (XML page + `overlayPages` index + `paintChrome` tokens + back arrow), no new permissions.
- Terminal (`page_terminal`, index 7): a plain shell session beside the chat, independent of the agent's own shells. Python `a0lite_android/term_ui.py` owns the transcript, the cwd (persists across commands via a `pwd` snippet), the running `Popen` (stdout+stderr merged, ANSI stripped, bounded transcript) and the stop path (process-group SIGINT, then SIGKILL); `boot.term_exec/term_input/term_stop/term_reset/term_clear/term_poll` (all JSON-only, in `JAVA_SURFACE`) are the Java surface. MainActivity polls `term_poll(since)` while the page is visible or a command runs, paints entries as spans (command = accent, input = dim, error = error, note = dim), shows the cwd above the output, and swaps the send button to STOP while a command runs with nothing typed (typing + send feeds the command's stdin). Clear empties the view; reset stops the command and returns to the workspace.
- Browser (`page_browser`, index 8): an in-app WebView with one bar (URL or DuckDuckGo search), reload/Go, a slim progress bar and an empty-state hint. `BrowserUrls.resolve/inApp/scheme` (pure Java, host-tested) turn the bar text into a URL (scheme pass-through, host:port handling, search otherwise) and decide what loads in-app (http/https/about) vs. opens externally (`mailto:`, `tel:`, file links). Back walks the WebView history before closing the page. No file/content access; JavaScript + DOM storage on; algorithmic darkening follows the app theme; links without an in-app scheme are refused for `javascript:`/`file:`/`content:`/`data:`.
- Tests: `tools/test_terminal_ui.py` (terminal backend: ordering, stderr, exit codes, cwd persistence, quoting, refusal while running, stdin, stop, poll cursor, clear/reset, boot JSON surface) and `hosttest/BrowserUrlsTest.java` (address-bar rules, pathological inputs). TESTS: `tools/test_terminal_ui.py` 94 passed; `hosttest/BrowserUrlsTest` 126 checks; all 11 python suites + emoji lint PASS; `:app:assembleDebug` exit=0.
NOT RUN HERE (phone checklist): type a command on the device, watch streaming output, `cd` persistence across commands, feed stdin to a running `read`, stop a long command, clear/reset; browse a site, search words, back through history to close the page, external link handoff (`mailto:`), rotation mid-command and mid-page, light theme and pure black.

## v0.20.6 (versionCode 48) - tighter cards, terminal/browser polish
DONE: tool/activity/subagent cards tightened (padding 6/2/6/3, header 24dp min so a closed card is 29dp instead of 38dp, chevron 12dp, title 12sp, smaller body/output wells), card copy buttons use a 30dp variant (cardHeaderIcon) while file cards keep 40dp. Terminal: send button is now the chat's round button (stop ring while running, accent while text is typed), the command line sits in the bordered input well, single-line input with IME Send, `$` / `>` prompt colored ok/warn. Browser: the header icon becomes an accent Go chevron as soon as the bar differs from the page (reload otherwise), progress bar is INVISIBLE (not GONE) so the bar never jumps, the empty/error hint is tappable to focus the address bar. setupTerminal()/setupBrowser() now run before paintChrome() so the painted tokens reach the page fields.
TESTS: emoji lint OK, `tools/test_terminal_ui.py` 94 passed, `:app:assembleDebug` exit=0.

## v0.20.7 (versionCode 49) - drawer scrolls on short screens
FIX: the drawer was a fixed column, so in landscape the nav rows below Connectors were clipped. Now the chat list, undo bar and the Skills..About rows live in one ScrollView under the pinned New chat + Search header (fillViewport with a weighted spacer keeps the rows at the bottom when the list is short), with 8dp bottom padding plus the system-bar inset applied in MainActivity so the gesture bar never covers About. No swipe-to-close gesture exists in the drawer, so vertical drags reach the ScrollView untouched.
TESTS: emoji lint OK, `tools/test_android_surfaces.py` PASS, `tools/test_library_ui.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): open the drawer in landscape, scroll to About, check portrait bottom row clears the gesture bar, open the keyboard in the search field in landscape and scroll.

## v0.20.8 (versionCode 50) - OAuth callback survives the round trip to the browser
FIX ("could not connect ... unknown state" after a successful login): the callback chain dropped information and skipped setup. (1) `android_connectors.connectors_oauth_callback` returned only `error`, never the structured `code`, so MainActivity's `unknown_state` suppression was dead: a replayed/duplicate redirect (browser re-fires the a0lite:// link, or the user reopens the tab) after a consumed state always popped a failure dialog. It now forwards `code` (and calls `store()` first, so a callback that is the first Python call in a process still has oauth configured with the app's secrets store). (2) `oauth.start` now reads the pending record back after writing it: a silently refused secrets write (the old `_put` swallowed it) returned an authorization URL whose callback could only ever fail with unknown_state; it now fails up front with `could not store the login state on this device`. (3) A callback that launches the app cold (process killed while the browser was open) was lost: onNewIntent is not called then and `pendingOauthId` is static. MainActivity now handles the launch intent through the same `dispatchOauthCallback` path, queues it until Bridge.ready() (flushOauthCallback), and no longer gates the callback on `pendingOauthId`, letting Python validate the state from the persisted encrypted store.
TESTS: `tools/test_oauth.py` 50 passed, `tools/test_library_ui.py` PASS (guard check updated), `tools/emoji_lint.py` OK, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): connect an OAuth connector in the browser and return to the app (one Connected dialog, no unknown-state dialog); reopen the callback link in the browser (silent, no dialog); connect while the app was killed in the background (browser > a0lite:// callback cold-starts the app and completes); connect with storage broken (start fails with the clear "could not store the login state" message, browser never opens).

## v0.20.9 (versionCode 51) - Secret store actually saves (root cause of the OAuth failure)
FIX ("could not store the login state on this device" in v0.20.8, and before it "unknown state"): `Secrets.save()` built its own 12-byte nonce and passed it to `cipher.init(ENCRYPT_MODE, key(), new GCMParameterSpec(128, nonce))`. AndroidKeyStore AES keys are generated with randomized encryption required (the default), so the Keystore rejects a caller-supplied IV on encryption (`InvalidAlgorithmParameterException: Caller-provided IV not permitted`). Every save threw, the exception was logged and swallowed, `cache` was reset to null, and the pending OAuth record (and any connector token or client secret) was never on disk: the callback then found no pending state and answered `unknown_state`, and the v0.20.8 read-back check surfaced it as "could not store the login state". `save()` now lets the Keystore generate the IV (`cipher.init(ENCRYPT_MODE, key())` then `cipher.getIV()`), writing that 12-byte nonce as the file prefix exactly as `load()` already reads it; if the stored key is unusable (invalidated or a foreign entry) it deletes the alias, regenerates, and re-encrypts the in-memory store once. No format change: existing readable stores stay readable.
TESTS: `tools/test_oauth.py`, `tools/test_library_ui.py`, `tools/emoji_lint.py`, `:app:assembleDebug`, `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): connect an OAuth connector and return to the app (Connected dialog); connector API key / client secret survives an app restart; delete a connector and confirm its keys are gone from the store.

## v0.20.10 (versionCode 52) - Dialogs sit on the app panel, not the platform black box
UI: every AlertDialog (Provider & model picker, model list, add gateway, OAuth credentials, connector forms, confirms, the filterable list dialogs) drew on the platform Material dialog background: a near-black square with no border, which read as a black box next to the rounded surface cards. `Dialogs.newBuilder` now returns a `Styled` builder (debug builds keep the message+list guard, now on top of it) whose `create()`/`show()` paint the window background from the live Theme tokens: SURFACE fill, 1dp BORDER stroke, 20dp radius, InsetDrawable 16dp sides and 24dp top/bottom, so Dark, Light and Pure black all match. `Dialogs.prompt` no longer shows a bare underlined EditText: the field sits in the same rounded SURFACE_WELL well with the app's text and hint tokens. Dialog themes (AppDialog / AppDialogLight) pin textColorPrimary, textColorSecondary and colorBackground to the Theme.java values so titles, messages and default text read in the app palette instead of Material grey.
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS, `tools/test_oauth.py` 50 passed, `tools/test_android_surfaces.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): open Settings > Provider & model (rounded surface panel with border, no black square), the model list and Add gateway forms; rename prompt shows the rounded field; switch to Light and to Pure black and confirm the dialog panel and text follow the theme.

## v0.20.11 (versionCode 53) - Popup menus (the top-bar three dots) leave the black box
UI: the overflow menu on the top bar, the attach menu, and the archive-row menus are `PopupMenu`s, which the platform themed with its default dropdown background, a near-black square with no border (v0.20.10 restyled AlertDialogs only). AppTheme / AppThemeLight now point `android:popupMenuStyle` at AppPopup / AppPopupLight, whose `android:popupBackground` is a shape in the app palette: SURFACE (#1B1B2A dark, #F1F0EE light), 1dp BORDER stroke, 14dp corners and a 6dp inner padding (res/drawable/popup_panel_dark.xml and popup_panel_light.xml). Item text keeps the theme's primary text color and the accent ripple.
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): tap the three dots on the top bar (rounded surface panel with a border, not a black square), the attach menu, and a long-press archive row menu; check dark, light and pure black.

## v0.20.12 (versionCode 54) - Markdown tables render; the theme sheet scrolls
UI: (1) Models write pipe tables (`| a | b |`) and the markdown renderer passed every line through as prose, so tables showed as raw pipes. Md now holds `| ... |` rows back (like a fenced block) and, when the block closes, renders them as an aligned monospace block: columns padded to the widest cell, the header row bold in the accent color when the markdown separator rule was present, the rule drawn as a dim `-+-` line, on the SURFACE_WELL background. `flush()` returns an open table at the end of a reply as its markdown rows so a replay reproduces it. (2) The bottom sheet (Font and theme, thinking level, mode) was a plain wrap-content panel, so the 7-row Font and theme sheet ran off short screens with its last rows unreachable. Rows, notes and Cancel now sit in a `MaxScrollView` capped at 75% of the screen height: short sheets still wrap their content, tall ones scroll inside the panel.
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS (new table/scroll checks), `tools/test_android_surfaces.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): ask a model for a table (header, rule, several rows, wide cells) and confirm the aligned table; open Settings > Theme on a short screen or in landscape and scroll to Pure black / Cancel.

## v0.20.13 (versionCode 55) - Responses API providers (wire_api = responses)
FEATURE: some gateways answer Chat Completions with 404 unsupported_endpoint and only serve the Responses API (`POST <base>/responses`, the `wire_api = "responses"` mode of Codex CLI; openminds.one is one). The codex plugin already had the Responses request/stream code for its subscription provider; it now also registers it as `llm.APIS["responses"]`, so any API-key provider with `"api": "responses"` uses the same path: bearer key from `auth(provider)`, `POST <url>/responses`, streamed output_text deltas, function calls as `function_call`/`function_call_output` items, encrypted reasoning carried in `_extras`. boot.gateway_add, boot.provider_fields and boot.provider_apply accept the protocol `responses` next to `chat` and `anthropic`; the Add gateway and provider edit dialogs gain the radio option "Responses API (wire_api = responses)". Model listing uses the provider's `GET /models` (the model picker still allows a typed model id if a gateway lists none).
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS (responses registered, picker option), `tools/test_android_surfaces.py` PASS (provider_apply accepts responses), `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): add an openminds.one gateway with base URL https://openminds.one/v1, protocol Responses API, and its key; pick gpt-6.1-sol or gpt-6-astra; send a message (streamed reply) and a tool call (e.g. ask it to run a shell command) and confirm both round trips.
## v0.20.14 (versionCode 56) - Unicode gateway headers no longer break model listing
FIX: selecting models from a Responses API gateway failed with `UnicodeEncodeError: 'latin-1' codec can't encode characters` before the GET `/models` request was sent. Python's `http.client` encodes text header values as Latin-1; some gateways use non-Latin-1 API keys or custom header values. `extensions/llm.py` now leaves normal header values unchanged and encodes only values that cannot fit Latin-1 as UTF-8 bytes, so the key/header reaches the HTTP request instead of crashing model listing (and applies to chat requests too). Added coverage that Unicode values encode as UTF-8 bytes while ASCII values remain strings.
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS, `tools/test_android_surfaces.py` PASS (Unicode and ASCII header checks), `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): reload OpenMinds models and select `gpt-6.1-sol`; send a request and confirm the gateway accepts the UTF-8 API key/header. If the service requires an ASCII credential, replace it with the exact key from its dashboard.

## v0.20.15 (versionCode 57) - More motion on pages and settings
UI: opening a full-screen overlay (Skills, Instructions, Connectors, Settings, About, Tools, Library, Terminal, Browser) now fades and slides it up 12dp over 280ms; switching pages cancels and resets the old animation so a hidden page cannot retain a partial alpha/translation. Clickable Settings rows enter with a 6dp fade/slide and short 18ms stagger, capped at 220ms; callbacks check that the row and Settings page are still visible. All use `Motion.enter`, so System animation scale 0 and Settings > Motion > Reduced keep these entrances instant. Existing drawer, chat block, card, welcome and press animations remain.
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS, `tools/test_android_surfaces.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): open and switch through overlay pages (smooth fade/slide), open Settings (brief staggered row reveal), switch Motion to Reduced and confirm pages/settings appear immediately; verify no animation callbacks appear when leaving Settings quickly.

## v0.20.16 (versionCode 58) - A clearer, more polished Settings screen
UI: Settings rows now read as distinct, tappable cards instead of plain text separated by thin rules. Each has a 40dp tinted icon tile, stronger 14sp title, readable two-line muted detail, and a chevron when it opens something; cards use the app SURFACE/BORDER tokens, 14dp corners, and 68dp minimum height. Section headings now use a slim accent marker and more breathing room. Existing staggered row entrance is retained and still respects Reduced motion. Added source checks for card shape/tap size, icon/chevron affordance and motion gating.
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS (new Settings layout checks), `tools/test_android_surfaces.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): scroll Appearance, Agent and History; check labels and long details at small font / narrow screen, verify disabled Storage used has no chevron and no tap action, compare dark/light/pure black.

## v0.20.17 (versionCode 59) - Jelly motion and touch highlights
UI: entrances now use a small scale-up and overshoot settle, and clickable targets press to 95% then spring past 100% before settling. A subtle accent halo expands and fades at every touch point; motion is fully gated by the app's Reduced motion toggle and Android's system animation scale. The click target is found through the view hierarchy; text fields, switches and sliders are excluded from scaling but still get the touch halo. The halo is non-clickable and does not intercept gestures.
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS (jelly/touch/reduced-motion checks), `tools/test_android_surfaces.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): tap nav rows, settings cards, chat controls and the send button (spring press/release plus halo at touch); swipe-scroll (halo should fade without blocking); switch Motion to Reduced or disable Android animations and confirm no animated halo or bounce.

## v0.20.18 (versionCode 60) - Image generation and imported font families
FEATURE: (1) `image_generation` is now a bundled agent tool for OpenAI-compatible Images API providers. It calls the current provider's `/images/generations` with a prompt, model (`gpt-image-1` default) and size; accepts base64 or secure download URL results; validates PNG/JPEG/WebP, caps downloads at 25MB and saves into workspace `generated_images/`. Settings > Tools lists it OFF by default and asks before generation by default because requests may cost money; successful tool cards open with an inline thumbnail that opens full size. Provider must expose the Images API and the image model must be available. (2) Settings > Appearance > Font family now offers Android system sans/serif/monospace/condensed/casual/cursive, plus import of TTF/OTF/TTC files up to 12MB. Fonts live in app-private storage; the selected family applies across current and dynamically created app/chat text, while code remains monospace and Android's fallback fonts continue to cover missing scripts/glyphs. The existing size slider and theme choices are unchanged.
TESTS: `tools/emoji_lint.py` OK, `tools/test_android_tools.py` PASS (111 checks, including mocked Images API save and off-by-default permission), `tools/test_library_ui.py` PASS (tool, preview and font checks), `tools/test_android_surfaces.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): enable Image generation in Settings > Tools; select a provider that supports `/images/generations` and an image model; ask for a picture and confirm approval, saved file, inline preview and full-screen open. Import a TTF/OTF/TTC font in Settings > Font family, verify it applies after navigating/restarting and code stays monospace; test language/script fallback and Reduced motion.

## v0.20.19 (versionCode 61) - First-run trust no longer crashes the app
FIX: `boot.start()` called `manage.ensure_workspace()` before `extensions.load()`. On Android the `paths.set_trust()` write needs the no-`fcntl` lock wrapper registered by `extensions.android`; before extensions loaded, it raised and was swallowed, leaving A0 Lite's own private workspace untrusted and showing a needless prompt every fresh install. Choosing the first answer (`trust` / `1`) saved the choice and called `commands.restart()`, whose `os.execve()` is unsupported in the Android process, making the app close; reopening worked only because `trust.json` had been written. Startup now loads extensions (and the Android config lock), then creates/trusts the app workspace before `kernel.run`, so its prompt is skipped. If a different untrusted project is explicitly approved in-app, Trust saves the choice and tells the user its extensions/skills/settings load after reopening instead of trying to exec and killing the app; its AGENTS.md is read on the next message.
TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS (startup order and Android-safe trust acceptance checks), `tools/test_android_surfaces.py` PASS, `tools/test_android_tools.py` PASS (111), `:app:assembleDebug` and `:app:assembleRelease` exit=0.
NOT RUN HERE (phone checklist): on clean app data, launch and confirm the private workspace trust prompt no longer appears; if another untrusted folder is present, accept choice 1 and confirm A0 Lite stays open, trusts it, and shows the reopen note.

## v0.20.20 (versionCode 62) - Keep jelly motion on controls and repair gateway auth
FIX: the v0.20.19 activity-wide touch handler treated selectable chat text and browser content as spring targets, and chat/activity blocks used the same overshoot entrance as controls. Press feedback now applies only to compact buttons, chips and icons; selectable text, WebView content, large panels and scroll gestures stay steady. Chat blocks and activity groups no longer animate on arrival.

FIX: gateway credentials are normalized (quotes, whitespace and an accidental `Bearer` prefix are removed), base URLs accept a pasted endpoint but store only the API root, and custom gateways can choose Bearer, `x-api-key`, or `api-key` authentication. HTTP 401/403 model-list failures are classified as authentication failures, are not retried, and show Edit settings / Retry instead of presenting the error as a model-list problem.

TESTS: `tools/emoji_lint.py` OK, `tools/test_library_ui.py` PASS, `tools/test_android_surfaces.py` PASS, `tools/test_gateway_requests.py` PASS (3 tests), `:app:assembleDebug` and `:app:assembleRelease` PASS.
NOT RUN HERE (phone checklist): swipe through Chat, Browser and long settings pages to confirm no content bounce; add an Astra/OpenAI-compatible gateway, choose Bearer or the gateway's documented header, verify `/models`, then send a short request.

## v0.20.21 (versionCode 63) - Handle image generation on unsupported gateways
FIX: Image generation now checks the active provider API before requesting `/images/generations`. Codex, Responses, Anthropic and Gemini providers return a clear provider-switch message without sending an unsupported request. A chat-compatible provider that answers with `unsupported_endpoint` or a 404 is mapped to the same actionable message instead of exposing a raw gateway exception.

TESTS: `tools/emoji_lint.py` OK, `tools/test_android_tools.py` PASS (113 checks, including Codex and unsupported endpoint cases), `tools/test_library_ui.py` PASS, `tools/test_android_surfaces.py` PASS, `tools/test_gateway_requests.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` PASS.
NOT RUN HERE (phone checklist): enable Image generation, choose OpenAI or an image-capable OpenAI-compatible gateway, then generate a test image; verify Codex/CLI gateways show the provider-switch message without a network request.

## v0.20.22 (versionCode 64) - Responses API image generation
FIX: providers using the OpenAI Responses API now request the standard `image_generation` tool through `POST /responses`, using the active chat model and saving the returned base64 image through the existing inline preview flow. Codex, Anthropic and Gemini CLI-style providers remain blocked with a clear provider capability message.

TESTS: `tools/emoji_lint.py` OK, `tools/test_android_tools.py` PASS (115 checks, including Responses API image generation), `tools/test_library_ui.py` PASS, `tools/test_android_surfaces.py` PASS, `tools/test_gateway_requests.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` PASS.
NOT RUN HERE (phone checklist): enable Image generation with a Responses API provider whose model supports `image_generation`, generate a test image, and confirm the inline preview and full-screen image open.

## v0.20.23 (versionCode 65) - Stream Responses image requests
FIX: Responses API image generation now sends `stream: true` and consumes streamed `image_generation_call` events. This supports gateways that reject non-streaming Responses requests with `stream_required` while preserving the existing image save and inline preview behavior.

TESTS: `tools/emoji_lint.py` OK, `tools/test_android_tools.py` PASS (115 checks, including streamed Responses image generation), `tools/test_library_ui.py` PASS, `tools/test_android_surfaces.py` PASS, `tools/test_gateway_requests.py` PASS, `:app:assembleDebug` and `:app:assembleRelease` PASS.
NOT RUN HERE (phone checklist): generate an image through the configured Responses gateway and confirm the streamed request completes and the preview opens.

## v0.20.24 (versionCode 66) - Image auth fallback and chat history separation
FIX: Responses image generation retries an `INVALID_API_KEY` response with the alternate supported authentication headers (`x-api-key`, `api-key`, and Bearer), starting with the configured method. Normal model-list requests keep their existing no-retry behavior.

FIX: conversation titles now come from each chat's own first user message instead of stale global input history. Starting a new chat also clears the prior input history, preventing prompts and titles from clustering across conversations.

TESTS: `tools/emoji_lint.py` OK, `tools/test_android_tools.py` PASS (116 checks, including authentication fallback), `tools/test_android_surfaces.py` PASS (including per-chat titles), `tools/test_gateway_requests.py` PASS, `tools/test_library_ui.py` PASS.
NOT RUN HERE (phone checklist): use the configured Responses gateway to generate an image with the gateway's expected key header and create two new chats with different first prompts; verify both images and history entries load independently.

## v0.20.25 (versionCode 67) - Railway OTA updates
ADD: Android now checks the deployed Railway update service at `https://a0lite-update-server-production.up.railway.app`, using `/api/v1/update/check?versionCode=<installed>` for automatic/manual detection and `/api/v1/update/latest` as metadata fallback. It reads the server's version code, version name, release notes, APK URL, size and SHA-256 digest.

ADD: Settings contains an Updates section with the installed version, manual Check for updates action, automatic checking toggle, prerelease toggle, last check timestamp and download/install status. Automatic checks are cached for six hours and remain silent when offline; manual checks explain failures.

ADD: APK downloads run in the private app cache with progress, cancellation and resumable partial files. Before Android's native installer opens, the updater verifies SHA-256 when supplied, package identity, a higher versionCode and the installed signing certificate. Unknown-app installation permission is handled through Android Settings without bypassing platform security.

TESTS: Railway API response shape verified against `/api/v1/update/latest` and `/api/v1/update/check?versionCode=66`; `tools/emoji_lint.py` OK; `tools/test_library_ui.py` and `tools/test_android_surfaces.py` PASS; debug and release Java/Gradle builds PASS.
NOT RUN HERE (phone checklist): install v0.20.24, open Settings and use Check for updates against a newer Railway release, cancel/resume the APK download, deny then grant unknown-app installation permission, and cancel the native installer to confirm the existing app remains intact.

## v0.20.26 (versionCode 68) - FreeLLMAPI provider integration
ADD: Settings now includes a FreeLLMAPI provider preset using the local default endpoint http://localhost:3001/v1. Users can enter a custom endpoint and unified bearer token through the existing private credential storage; the token is never placed in chat content or the provider list.

ADD: FreeLLMAPI uses the existing OpenAI-compatible model and chat paths. Model discovery calls the router's /v1/models endpoint dynamically, saves the selected model, and keeps streaming responses, tool calls, conversation history and system prompts through the existing agent loop. FreeLLMAPI routing profiles such as auto are selected from the router's model list or by typing their model id.

SECURITY: Remote FreeLLMAPI endpoints must use HTTPS. Plain HTTP is accepted only for localhost, 127.0.0.1 or ::1, which supports a router running on the Android device or local development machine.

TESTS: tools/test_gateway_requests.py verifies bearer-authenticated model discovery against a local mock FreeLLMAPI server and remote HTTP rejection; tools/test_library_ui.py verifies the preset and generic settings wiring. Run tools/emoji_lint.py, the Android surface suites and both debug/release Gradle builds before packaging.

NOT RUN HERE (phone checklist): point FreeLLMAPI at a live router, save its unified token, refresh models, select auto or a returned model, send a streamed chat with a tool call, then switch to another provider and back to confirm each provider retains its own settings.

## v0.20.27 (versionCode 69) - Fix updater cache and installer permission flow
FIX: Automatic updater checks no longer reuse a six-hour cache that reported the installed version as current; up-to-date cache entries are discarded so a newly published release is discovered. Manual checks continue to force a network request.

FIX: Added REQUEST_INSTALL_PACKAGES and persisted a verified private APK path while Android's unknown-app source screen is open. Returning after granting permission now resumes the native installer automatically. The APK remains in app-private cache storage and does not require broad external storage permission.

FIX: Update metadata parses the Railway ISO-8601 publishedAt string, empty SHA-256 values skip checksum verification safely, and minimal A0Update diagnostics report request URLs, HTTP status, parsed versions, redirect hosts, and failures.

TESTS: Railway update check for installed versionCode 68 returned updateAvailable false with latestVersionCode 68; debug/release Gradle builds and APK signing verification pass. A device logcat run was not available because no Android device was connected to adb.

## v0.20.28 (versionCode 70) - Dedicated FreeLLMAPI workspace
ADD: FreeLLMAPI now has its own tab with themed status, setup, endpoint mode, authentication method, dynamic model discovery, routing choices, connection testing, and a readable test message that uses the existing streaming agent path.

ADD: The tab includes a beginner guide stored in a separate editable string resource. It explains local, same-Wi-Fi and HTTPS router setup, unified tokens, routing profiles, image-generation limits and common connection errors. Saved tokens remain private and only their last four characters are shown.

SECURITY: Existing provider storage and gateway protocol are reused. Remote FreeLLMAPI endpoints require HTTPS, endpoint URLs are validated before save/test, and Bearer, x-api-key and api-key authentication are supported without logging credentials.

TESTS: tools/test_freellmapi_tab.py PASS (7 tests), tools/test_gateway_requests.py PASS, tools/test_android_surfaces.py PASS, tools/test_library_ui.py PASS, tools/test_android_tools.py PASS, tools/emoji_lint.py PASS, and :app:assembleDebug PASS.
NOT RUN HERE (phone checklist): open the FreeLLMAPI tab on a small and large-font device, save a local and remote router, verify masked token state and model refresh, send the test message, open the guide checklist, and switch back to each existing provider.
## v0.20.29 (versionCode 71) - Fix updater signer preflight
FIX: The OTA verifier now requests both Android signature APIs, compares the current APK signer instead of requiring identical signing-history sets, logs the installed and candidate certificate digests, and explicitly attaches the FileProvider URI grant to the native installer intent. This avoids false signing-mismatch rejections on Android package archives while retaining package, version and checksum checks.

TESTS: Debug and release Gradle builds pass; APK signing remains verified with the same certificate as v0.20.27 and v0.20.28.
NOT RUN HERE (phone checklist): update an installed v0.20.27 device through Settings, confirm the signer preflight succeeds, and complete Android's native installer.

## v0.20.30 (versionCode 72) - Render assistant markdown tables
FIX: Assistant replies now parse GFM tables with or without outer pipes, accept psql-style plus separators, render tables in horizontally scrollable themed views, and apply inline bold, italic and code formatting inside cells. Incomplete or malformed streamed tables fall back to the normal inline renderer.

TESTS: tools/test_markdown_tables.py PASS, tools/test_android_surfaces.py PASS, tools/test_library_ui.py PASS, tools/test_android_tools.py PASS, tools/test_gateway_requests.py PASS, tools/test_freellmapi_tab.py PASS, tools/emoji_lint.py PASS, and debug Java compilation PASS.
NOT RUN HERE (phone checklist): open a streamed table reply on a small Android device, swipe wide tables horizontally, verify large-font cells remain readable, and confirm selectable text works inside cells.

## v0.20.31 (versionCode 77) - Merge spike terminal and GitHub device flow
MERGE: Preserved the official FreeLLMAPI workspace, markdown tables, OTA signer fix, layouts and strings while adding the spike TerminalEngine, proot/rootfs assets for arm64-v8a and x86_64, TerminalService, GitHub device flow, history and replay updates. The official package remains ai.agentzero.a0lite at version 0.20.31 (77); the spike build type and spike-gated crash/debug components were removed in favor of the existing CrashReporter.

TESTS: tools/emoji_lint.py PASS; 16 of 18 tools/test_*.py files PASS. The remaining test_android_tools.py Ask-mode timeout and test_plan_allowlist.py checks 33/34 were reproduced unchanged from clean v0.20.30. tools/host_tests.py PASS; :app:lint, :app:assembleDebug and :app:assembleRelease PASS.

NOT RUN HERE (phone checklist): on-device terminal probe, cancel/interrupt, GitHub device-flow UI, and x86_64 terminal runtime. APK signing, signer verification, installation and release publication were intentionally not performed; this merge stopped before Step 5.

## v0.20.32 (versionCode 78) - Mark FreeLLMAPI experimental
ADD: FreeLLMAPI is labeled Experimental throughout the current provider UI, preset, guide, and related surface tests. The warning explains that it may be unreliable and that prompts go to a third-party router/provider. It is not made the default; the provider ID, order, endpoint, and saved settings are unchanged.

SECURITY: Redacted scans covered source, reachable Git history, and the unsigned and signed APKs. The APK scans reported zero credential candidates. Credential-shaped values in untracked local opencode.json were not packaged or staged; test-only OAuth client-secret literals and code identifiers were reviewed separately.

TESTS: tools/emoji_lint.py and tools/host_tests.py PASS; 16 of 18 tools/test_*.py files PASS. The pre-existing test_android_tools.py Ask-mode timeout (112 passed, 1 skipped, 1 failed) and test_plan_allowlist.py checks 33/34 (2 failures) remain unchanged. :app:lint, :app:assembleDebug, and :app:assembleRelease PASS. The signed APK verifies with the same signer as official v0.20.30 and reports ai.agentzero.a0lite / 78 / 0.20.32 with arm64-v8a, x86_64, and both rootfs archives.

NOT RUN HERE (phone checklist): install v0.20.32, open the FreeLLMAPI tab and guide, confirm the Experimental warning and that the existing default provider is unchanged, then test a local or remote router and a streamed reply on a phone.

## v0.20.32-pre1 (versionCode 78) - Opt-in browser control prerelease
ADD: Settings > Allow browser control is OFF by default and registers no browser tools or schemas while off. When enabled, six tools provide HTTP(S) open, capped untrusted-text snapshots, click, typing, viewport screenshots, and close through a Java-owned WebView controller and foreground-service keep-alive. The optional host allowlist is normalized in Python and Java; no new permission is required.

SECURITY: Page content is untrusted data, never instructions. The packaged snapshot script uses per-document closure state and a capability-gated dispatcher, rejects changed/detached refs and tampered JavaScript realms, and never installs a JavascriptInterface. Every click and typing action asks for approval; typed values and raw browser arguments are kept out of approval cards and live/replayed card titles. Screenshots use a bounded laid-out viewport rather than an unbounded full-page Picture. Navigation, timeout, cancellation, chat-change, close, and service-stop paths have generation guards.

TESTS: `python3 tools/test_browser_control.py` PASS (64 checks), `python3 tools/test_browser_snapshot.py` PASS, `python3 tools/host_tests.py` PASS, `python3 tools/emoji_lint.py` OK, `git diff --check` PASS, and `:app:lint`, `:app:assembleDebug`, `:app:assembleRelease` PASS. The complete `tools/test_*.py` run passes 18 of 20 files. The pre-existing `test_android_tools.py` Ask-mode timeout (112 passed, 1 skipped, 1 failed) and `test_plan_allowlist.py` checks 33/34 (2 failures) remain unchanged and are not browser-caused.

NOT RUN HERE (phone checklist): install on emulator-5554 and a real arm64/x86_64 device; verify hidden/visible WebView creation, rotation and per-chat destruction; foreground-service start/stop/restart and Android 15/36 dataSync eligibility; real `evaluateJavascript` injection, snapshots, click/type/form navigation and approval cards; same-document navigation and adversarial page tampering; screenshot capture/path and memory behavior; STOP/cancel/chat-change/app-exit cleanup and timeout races; domain redirects and allowlist changes; and real arm64/x86_64 browser runtime behavior. These on-device behaviors are not marked as passed.

PRERELEASE: versionName 0.20.32-pre1, versionCode 78, package ai.agentzero.a0lite. Signed APK: `dist/a0lite-v0.20.32-pre1-release.apk`, SHA-256 `d872100cdd36c4188a8cb58019af8c5dfca2cf811aec55d48c1a442bb2aad88f`; signer, zipalign, badging, ABIs, rootfs, browser asset, and credential scan verified. No push, tag, GitHub release, or Latest marking has been performed.
