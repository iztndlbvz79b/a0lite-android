# Standard agent tools (stage K)

The on-device model is a third-party model (OpenRouter or another provider), so vendor-hosted
tools (OpenAI's `web_search`/`file_search`/`code_interpreter`/`shell`; Anthropic's
`web_search`/`web_fetch`/`code_execution`) cannot be used. Every capability below is an
ordinary OpenAI-compatible function tool executed by the app, with names and argument shapes
modeled on the vendor tools so trained models find them familiar.

## Vendor docs consulted (July 2025 versions)

| Vendor tool | Docs consulted | What we matched | Where we differ |
|---|---|---|---|
| Anthropic `bash_20250124` | Bash tool guide (persistent, client-executed) | `command`, persistent session, restart, timeout | Session is the terminal extension's Shell (pty, or pipes on devices without /dev/ptmx); 60 s default / 300 s max |
| Anthropic `text_editor_20250728` | Text editor tool guide | `view` (+`view_range`), `str_replace` (exact-once), `create`, `insert` | Tool name `text_editor`; files under 200 KB; scoped to the workspace |
| Anthropic `memory_20250818` | Memory tool guide (Claude 4+, /memories directory) | commands `view`, `create`, `str_replace`, `delete`, `rename` | extra `insert`; OFF by default; redaction before every write; 100 KB/file, 2 MB total |
| Anthropic tool search | Tool use: deferred discovery | core tools always loaded, others discovered via a search tool | threshold ~3K estimated schema tokens instead of 10K tools count |
| OpenAI `apply_patch` | GPT-5.1 / codex `apply_patch` docs | `*** Begin Patch` / `*** Add File` / `*** Update File` (`@@` hunks, `-`/`+` lines) / `*** Delete File` / `*** End Patch` | all-or-nothing with rollback on any failed hunk; workspace-scoped |
| OpenAI `shell` | Responses API built-in tools | persistent shell, output caps, timeout kill | runs the app's persistent sh via the terminal extension, no PTY framing beyond sentinel exit-code capture |
| OpenAI/Anthropic `web_search` | web search tool docs | `query`, `max_results` | backends are user-configured (Brave REST, SearXNG, or an MCP connector); OpenRouter's own web plugin is server-side (see below) |
| Anthropic `web_fetch` | web fetch tool docs | `url`, `max_chars`, HTML-to-text | HTTPS-only, 20 s, 300 KB, no cookies, SSRF guard (private/link-local refused, also after redirects and DNS) |
| OpenAI Images API | Images generations endpoint | `prompt`, `model`, `size` | OFF by default; uses current provider's `/images/generations`, asks before each call, saves PNG/JPEG/WebP under `generated_images/` |
| OpenAI `code_interpreter` / Anthropic `code_execution` | code execution tool docs | `code` argument, 60 s, output cap | OFF by default; confirmation card with the full code on every run; not a security boundary |

## Web search backend decision (item 2.5a)

OpenRouter's web search is a **server-side plugin** (`plugins: [{"id": "web"}]`, engines
`native`/`exa`/`auto`, `max_results` 1-25) appended to chat completions. It works for any model
on OpenRouter, but it bypasses our function-tool flow entirely: results never arrive as a tool
call, costs are billed by OpenRouter per request, and it cannot be turned into a portable
function tool for other providers. Recommendation: **(b) a user-supplied search API** - Brave
Search API (documented REST GET `https://api.search.brave.com/res/v1/web/search?q=&count=`,
key in the `X-Subscription-Token` header, free tier available, stdlib-only) or a self-hosted
SearXNG (`/search?q=&format=json`, no key). (c) an MCP connector that provides search also
works. Until configured the tool returns a short "isn't configured" message so the model does
not loop.

## code_execution: separate process?

No. The app's Python is a Chaquopy embed; Android ships no `python3` binary and cannot exec
one from an app (W^X restrictions), so code runs in a worker thread of the embedded
interpreter with the workspace as cwd. Consequences, stated plainly in Settings: this is NOT a
security boundary (model-written code runs with the app's own permissions and could read the
app's private files), and a runaway thread cannot be hard-killed - Stop cancels waiting on the
result and the run is recorded as cancelled; a busy CPU loop ends at the 60 s join. The tool
is OFF by default and asks with the full code on EVERY run ("Run once / Deny", no
allow-for-chat). Blocked in Plan mode.

## Tool table

| Tool | Follows | Arguments | Policy (Build mode) | Plan mode | Est. tokens* |
|---|---|---|---|---|---|
| `bash` | OpenAI shell / Anthropic bash_20250124 | `command`, `restart`, `timeout_s` (60, max 300) | ask once per chat | read-only allowlist only | ~120 |
| `text_editor` | Anthropic text_editor_20250728 | `command`, `path`, `file_text`/`old_str`/`new_str`/`insert_line`/`view_range` | allowed in scope | `view` only | ~230 |
| `apply_patch` | OpenAI apply_patch | `patch` | allowed in scope | blocked | ~180 |
| `file_search` | OpenAI file_search | `command` (`regex`/`keyword`/`list_dir`), `pattern`, `path`, `glob`, `depth`, `max_matches` | allowed | allowed | ~150 |
| `web_fetch` | Anthropic web_fetch | `url`, `max_chars` | ask once per chat | allowed | ~110 |
| `web_search` | vendor web search | `query`, `max_results` (5, max 8) | ask once per chat (needs setup) | allowed | ~100 |
| `memory` | Anthropic memory_20250818 | `command`, `path`, `file_text`/`old_str`/`new_str`/`insert_line`/`new_path` | ask once per chat; OFF by default | `view` only | ~200 |
| `image_generation` | OpenAI Images API | `prompt`, `model` (`gpt-image-1`), `size` | ask before each generation; OFF by default; provider must support `/images/generations` | blocked | ~100 |
| `code_execution` | OpenAI code_interpreter | `code` | ask every time; OFF by default | blocked | ~90 |
| `tool_search` | Anthropic tool search | `query` | allowed | allowed | ~60 (only when schemas exceed ~3K tokens) |
| `computer_use` | vendor computer-use tools | - | **Not available on Android** (needs accessibility and screen capture) | - | - |

\* schema estimates; live per-tool numbers are in Settings > Tools (bytes/4 heuristic).

The Policy column shows the defaults: each tool's row in Settings > Tools also has a
permission choice of Allow (runs at once), Ask (the Allow card first, once per chat;
code_execution asks every run) or Deny (its calls are refused; Deny always wins, also for a
subagent). Saved per tool as `tools.<name>.permission` in the config, beside the on/off
switch. "Allow for this chat" covers the whole row (a big text overwrite too) and dies when
another chat opens or the tool's permission changes. Subagents run as many
at once as the model asks for (no fixed concurrency cap); only the turns per child
(MAX_TURNS) and its time limit apply.

Existing mechanisms kept: the terminal tool (unchanged), MCP connectors, Skills, attachments
and file cards; permission prompts use the same card as connectors; all tool arguments,
results, cards, history and crash output pass through `bridge.redact`.

Host tests: `tools/test_android_tools.py` (bash persistence/truncation/timeout, text_editor
edge cases and path escapes, apply_patch rollback, memory caps/traversal/redaction, web_fetch
against a local fake server with a test-only localhost allowance, web_search unconfigured +
fake backend, tool_search savings, multi-call ids, plan-mode blocks, secret-leak scan).
