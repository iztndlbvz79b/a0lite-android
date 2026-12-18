# Emoji / pictograph sweep — a0lite

Swept: `app/src/main/java`, `app/src/main/python`, `app/src/main/res`.
Command (Git Bash, PCRE):

```bash
LC_ALL=en_US.UTF-8 grep -rnIP --exclude-dir=__pycache__ \
  '[\x{1F000}-\x{1FAFF}\x{2600}-\x{27BF}\x{2B00}-\x{2BFF}\x{2190}-\x{21FF}\x{25A0}-\x{25FF}\x{FE0F}]' \
  app/src/main/java app/src/main/python app/src/main/res
```

Ranges: U+1F000–U+1FAFF, U+2600–U+27BF, U+2B00–U+2BFF, U+2190–U+21FF,
U+25A0–U+25FF, plus U+FE0F. `__pycache__/` and binary files excluded.
Line numbers are from the latest `tools/emoji_lint.py .` run (exit 1: **82
pictograph occurrences in 19 files**). Java/Python are being refactored in
parallel, so line numbers may drift; the characters are the stable facts.

Replacements are (or will be) the tintable monoline vectors in
`app/src/main/res/drawable/ic_*.xml` (24dp viewport, strokeWidth 2, round
caps/joins, white stroke for runtime tint).

## Findings — Java (Android UI)

| File:Line | Char(s) | Context |
|---|---|---|
| `CardState.java:71` | ⬡ U+2B21 | thinking-state glyph `return "⬡";` |
| `CardState.java:73` | ▾ U+25BE, ▸ U+25B8 | card expand/collapse arrows |
| `CardState.java:85` | ✓ U+2713 | javadoc: outcome `"✓ 0 · 1.2s"` (the `·` is allowed) |
| `CardState.java:98` | ■ U+25A0 | `"  ■ stopped"` header outcome |
| `CardState.java:101` | ✓ U+2713 | terminal-call outcome `"  ✓"` |
| `CardState.java:104` | ✗ U+2717, ⏱ U+23F1* | `"  ✗ ⏱ timed out"` |
| `CardState.java:107` | ✗ U+2717 | failed / exit-code outcome |
| `MainActivity.java:150` | ⬡ U+2B21 | work indicator `"⬡ Thinking… Ns"` (… allowed) |
| `MainActivity.java:190` | ⚡ U+26A1 | thinking-level chip text |
| `MainActivity.java:329` | ⚡ U+26A1 | thinking-level chip text (update path) |
| `MainActivity.java:1153` | ✔ U+2714 | comment: status line `"Done ✔"` |
| `MainActivity.java:1167` | ✔ U+2714 | `text.startsWith("✔")` plan-offer detection |
| `MainActivity.java:1170` | ▶ U+25B6 | action row `"▶ Switch to Build and run this plan"` |
| `MainActivity.java:1313` | ⬡ U+2B21 | work indicator reset |
| `MainActivity.java:1551` | ✗ U+2717 | outcome text color detection |
| `MainActivity.java:1552` | ⬡ U+2B21 | outcome text color detection |
| `MainActivity.java:1561` | ▸ U+25B8 | `"▸ show N more lines"` |
| `MainActivity.java:1716` | ▶ U+25B6 | action row SpannableString |
| `layout/activity_main.xml:150` | ↓ U+2193 | `android:text="↓ Latest"` (layout — owned by the parallel UI task) |
| `layout/activity_main.xml:180` | ⚡ U+26A1 | `android:text="⚡ Default"` (layout — owned by the parallel UI task) |

## Findings — Python (desktop TUI + Android bridge)

These glyphs are drawn by the terminal TUI (pure-Python, renders its own
box-drawing UI); they are not rendered by Android views. They are flagged for
completeness; the Android app only inherits the ones echoed into chat text.

| File:Line | Char(s) | Context |
|---|---|---|
| `core/AGENTS.md:16` | → U+2192 ×2 | dispatch chain `attempt` → `handle` → `message` |
| `extensions/AGENTS.md:66` | ↵ U+21B5, ⇧ U+21E7, ↑ U+2191 | input hints `↵ Send`, `⇧↵ Line`, `↑ Previous` |
| `extensions/AGENTS.md:79` | → U+2192 ×2 | key-table docs `bytes → key name` |
| `extensions/AGENTS.md:162` | ▲ U+25B2 | untrusted-folder warning row |
| `extensions/AGENTS.md:239` | ↻ ↑ ↓ ✔ ■ ▲ ✻ | response-end marks, token counters |
| `extensions/AGENTS.md:240` | ⬢ U+2B22 | step state mark |
| `extensions/AGENTS.md:243` | ⬢ U+2B22 ×9 | compact step dots doc |
| `extensions/AGENTS.md:299` | ⇥ U+21E5 | `⇥ Queue` hint |
| `extensions/AGENTS.md:337` | ❯ U+276F | `terminals` status item |
| `extensions/AGENTS.md:395` | ✻ ❯ ↺ (⏳ U+23F3*) | status items `model`, `terminals`, `cache`, `wait` |
| `extensions/AGENTS.md:396` | ✻ U+273B | status-item mark doc |
| `extensions/android.py:998` | ⚡ U+26A1 | reasoning-token fact `⚡N` |
| `extensions/background.py:58` | ❯ U+276F | running-terminals item |
| `extensions/cache.py:48` | ↺ U+21BA | cache-hit item `↺ N%` |
| `extensions/header.py:60` | ▲ U+25B2 | untrusted-CWD warning |
| `extensions/input.py:662,664` | ↵ ⇧ ↑ | key hints |
| `extensions/model.py:127` | ✻ U+273B | model status item |
| `extensions/plugins.py:289` | ▲ U+25B2 | plugins warning row |
| `extensions/progress.py:24,25,26` | ✔ ■ ▲ | ENDS marks Done / Interrupted / Failed |
| `extensions/progress.py:30,88` | ⬢ U+2B22 ×4 | step ICONS |
| `extensions/progress.py:158` | ✻ U+273B | unknown-end fallback mark |
| `extensions/progress.py:165,167` | ↻ ↑ ↓ | request/token counters |
| `extensions/statusline.py:122` | ← → U+2190/2192 | dialog label "← → move" |
| `extensions/steer.py:193` | ⇥ U+21E5 | `⇥ Queue` |
| `plugins/a0lite/AGENTS.md:91,121` | ◎ U+25CE, ▲ U+25B2 | goal item, update notice |
| `plugins/a0lite/goal/extensions/goal.py:89` | ◎ U+25CE | goal status item |
| `plugins/a0lite/update/extensions/update.py:153` | ▲ U+25B2 | update notice mark |
| `a0lite_android/bridge.py:90` | ✔ U+2714 | docstring: status line `Done ✔` |

## Allowed punctuation (present, not flagged)

| Char | Code point | Where |
|---|---|---|
| … | U+2026 HORIZONTAL ELLIPSIS | `CardState.java` truncations, `"Thinking…"` |
| · | U+00B7 MIDDLE DOT | `CardState.java` price/exit separators `" · "` |
| • | U+2022 BULLET | `MainActivity.java` `"••••"` redaction / masked echo |
| » | U+00BB | outside swept ranges (Latin-1); user-echo marker, **KEEP as text**; only other hit is `paste.py:27` `«class PNGf»` (AppleScript doc string) |

Box-drawing (`─ ├ └`, U+2500 block) and ⏱/⏳ (U+23F1–U+23F3) fall **outside the
swept ranges** — see "Range gaps" below.

## Range gaps (follow-up suggestion)

- `⏱` U+23F1 / `⏳` U+23F3 (Miscellaneous Technical) sit below U+2600 and are
  missed by the current ranges; a future sweep should add `U+23E9-U+23FA`.
- Box-drawing `U+2500-U+257F` is missed; add it if the TUI glyphs ever reach
  Android-rendered text. The lint script intentionally keeps the exact ranges
  specified for this sweep; extend `RANGES` there together with the grep above.

## Mapping — current glyph → suggested `ic_*` replacement

| Current glyph | Replacement | Notes |
|---|---|---|
| ⬡ / ⬢ (hexagon) | `ic_thinking` | thinking indicator / step marks |
| ⚡ | `ic_thinking_bolt` | thinking-level chip, reasoning tokens |
| ▾ | `ic_chevron_down` | card collapse |
| ▸ / ▶ | `ic_chevron_right` / `ic_play` | card arrow / play-plan action row |
| ✓ / ✔ | `ic_check` | outcomes, status lines |
| ✗ | `ic_cross` | failed / exit |
| ■ | `ic_stopped` | stopped / interrupted marker |
| ⏱ | `ic_clock` | timed out |
| ⏳ | `ic_hourglass` | wait item (outside ranges; map when swept) |
| ↓ | `ic_arrow_down` | jump to latest |
| ↑ / ↓ (tokens) | `ic_arrow_out` / `ic_arrow_in` | sent / received tokens |
| ↻ / ↺ | `ic_loop` | requests / cache-hit counters |
| ▲ | `ic_warning` | failed / update / untrusted warnings |
| ❯ | `ic_terminal` | prompt chevron |
| ⇥ / ↵ / ⇧ | — keep | keyboard hints, terminal-only |
| ✻ / ◎ / ← / → / ‖ / ─ ├ └ | — keep | TUI-only marks, box drawing, navigation |

## Status

- Applied in v0.15.0: the app's own UI surfaces (MainActivity, CardState, bridge.py,
  android.py, layout XML) carry no pictographs; the icons are `drawable/ic_*.xml`
  vectors instead. `tools/emoji_lint.py` (the same paths and ranges, plus U+2300-U+23FF)
  now reports **0 findings** and gates every build.
- The vendored a0lite core, its extensions and plugins keep their TUI glyphs by
  design; the lint excludes them (android.py and a0lite_android stay covered).

## Wiring

Wired since v0.15.0 — `app/build.gradle.kts` runs the lint on every build via
`preBuild` (a pictograph in the app's own UI strings fails the build):

```kotlin
val emojiLint by tasks.registering(Exec::class) {
    group = "verification"
    description = "Fails the build if emoji/pictograph glyphs remain in app sources."
    workingDir = rootDir
    commandLine("python", "tools/emoji_lint.py", rootDir.absolutePath)
}

tasks.named("preBuild") { dependsOn(emojiLint) }
```

`python` must resolve on the machine running the build (it is the default
interpreter name on Windows; on Linux/macOS use `python3` in `commandLine`).
