# a0lite Android — UI style guide (v0.13)

Design source: Figma file "a0lite Android — v0.13 UI"
(https://www.figma.com/design/gtAqFoQF9BKR4cdVoz56Hx), frames on page *Screens*:
`Chat / v0.13`, `Skills / v0.13`, `Instructions / v0.13`, `States / v0.13`.
This document is the flattened token list the implementation follows.

## Palette (historical v0.13)

> Historical reference only: this v0.13 palette is retained to preserve the original design
> record. It is superseded by the v0.17.12 token list below and must not be used for new work.

| Token | Hex | Used for |
|---|---|---|
| bg0 | `#0B0E14` | app background |
| card | `#11151C` | tool/thinking card background |
| output-well | `#161C26` | command output well inside a card, inputs |
| stroke | `#232B38` | 1px dividers, card and well borders |
| text | `#D8DEE9` | default text, agent reply body |
| muted | `#8A94A6` | status lines, meta text, arrows, exit lines |
| red | `#F87171` | errors, non-zero exits, timeouts |
| blue | `#7AA2F7` | user echo `›` lines, links |
| green | `#4ADE80` | success ticks, selected tab, plan button |
| yellow | `#F9E2AF` | warnings (timeouts use red, warnings this) |
| purple | `#C4B5FD` | thinking blocks (header and body) |

Selected tab text is `green` (matches the `OK_COLOR` accent used by the welcome
line and chips); `tab-link #89B4FA` stays reserved for in-text links only.

## Type

- Chat body: Android sans by default, 15 sp (small 14 / medium 16 / large 18); Settings also offers system font families and imported TTF/OTF/TTC fonts, with Android script fallback.
- Cards, code, tool lines: Roboto Mono. Card header 13 sp, output 12 sp.
- Status ("Done ✔") 12 sp muted; system notes 12 sp muted italic.

## Spacing and shape

- Screen padding 12 dp; gap between turns 8 dp (blank line in the buffer).
- Cards: radius 8 dp, padding 10 dp h / 6 dp v; output well radius 6 dp, padding 8 dp.
- Divider: 1 dp, `stroke`, full width.
- Chips (thinking level, Build/Plan): height 32 dp, radius 16 dp, 12 sp text,
  selected = filled `card` with accent text; unselected = `bg0` with `muted`.

## Tap targets

- Minimum interactive height 48 dp (card headers, buttons, list rows, tab bar:
  the tab row is 48 dp tall — 14 dp vertical padding around 13 sp text).
- Card header is one 48 dp row: `▸ $ command…  ✓ 0 · 1.2s`. Tap toggles;
  long-press expands/collapses all cards.
- Copy buttons: ≥ 40 dp tall combined padding, on the card body only when open.

## States

- Card running: open, arrow `⬡`, outcome "running…", outcome text muted.
- Card done (exit 0): closed by default, `▸`, green `✓ 0 · t`; the exit code is
  part of the closed line. Failed: open, `✗ exit N` red; no code at all shows
  `[failed · t]` in the body and `✗ failed` in the header — never `[exit ?]`.
  Timed out shows `✗ ⏱ timed out`.
- Thinking: purple header `Thinking (N s)`, body = reasoning text. A block with
  no reasoning text is hidden entirely; a dim system note explains that once
  per session.
- Mode: one dim system line for Build/Plan that updates in place and moves to
  the end on every toggle — toggling never adds chat lines (the chip is the
  badge).
- Plan button: only under a reply that is an actual numbered plan (≥ 3 numbered
  steps) written in Plan mode, once per turn; green, tap target ≥ 48 dp (top bar); compact cards: card header rows 29dp and copy icon buttons 30dp (tightened in v0.20.5 from 38/40dp); file cards keep 40dp buttons.
- Jump pill `↓ Latest`: 11 sp, in the flow above the chips row, right-aligned,
  never overlaying chat text; hidden when the chat is at the bottom.
- Show-more: `▸ show N more lines` in `tab-link` under a 10-line preview.

## Rules

- One view per block; folding changes visibility only — never re-appends text.
- Every block (echo, reply, status, note) starts on its own line.
- Secrets (`sk-…`, Bearer tokens, `*_API_KEY` values) are redacted from every
  block, reasoning text and crash reports before render or send.

## Premium purple design system (v0.17.12)
Tokens (Theme.java, single source; dark default):
- BG #11111B (pure-black option #000000) | SURFACE #1B1B2A | SURFACE_WELL #131320
- USER_BLOCK #252538 (elevated: user bubble, inline-code chips) | BORDER #353347
- TEXT #F5F3FF | DIM #A5A1B8 | ACCENT #B69CFF (text/icons/marks, 8.2:1 on BG)
- ACCENT_SOFT #2E8B5CF6 (translucent deep-purple fill: selected sheet rows) - deep
  purple #8B5CF6 itself is 4.4:1 on BG, so it is never used for text or icons
- ERROR #F28B82 | LINK #B69CFF | THINK #C4B5FD | WARN #F9E2AF
- SEND_BG #2B2350 (icon ACCENT, 6.3:1) | STOP_BG #3A1515
- Light: unchanged surfaces; accent/link #6D28D9 (9.0:1), send well #E4DBFF
All markdown colors now come from Theme (Md.java's private palette removed).
Contrast pinned by tools/host_tests.py Section E (14 pairs, dark+light).

## Consistent spacing, radii and type (v0.20.x)

The current implementation reads these values from `Theme.java` when views are built or
painted. Dimensions are dp and type sizes are sp; views do not cache tokens across an Activity
recreate or theme change. This pass is additive: every existing color and its contrast pair
stays unchanged.

### Spacing

| Token | Value | Primary use |
|---|---:|---|
| `SPACE_XS` | 4 dp | Compact inset, metadata separation, small container padding |
| `SPACE_S` | 8 dp | Gap between rows/cards, vertical card and form-field padding |
| `SPACE_M` | 12 dp | Card padding, horizontal field inset, section separation |
| `SPACE_L` | 16 dp | Shared screen edge and dialog-content edge |
| `SPACE_XL` | 24 dp | Large dialog/window inset and spacious content padding |

Overlay pages own the 16dp screen edge; their list containers do not add a second horizontal
inset. Cards use 12dp padding and adjacent rows/cards use an 8dp gap. The shared form-field
rhythm is 12dp horizontally and 8dp vertically.

### Corner radii

| Token | Value | Primary use |
|---|---:|---|
| `RADIUS_CARD` | 20 dp | Cards, connector details, AlertDialog and bottom-sheet panels |
| `RADIUS_WELL` | 16 dp | Input/output wells and selected sheet rows |
| `RADIUS_PILL` | 22 dp | Buttons, pills and overlay-page headers |

Specialized floating surfaces keep their intentional shapes (for example the 24dp top bar,
28dp drawer and 30dp composer). `Glass.java` behavior is unchanged: API 31+ window blur remains
optional and every API level retains the translucent gradient, border and elevation fallback.

### Type and targets

- Titles: `TYPE_TITLE` = 16sp, bold. This covers Settings, connector/library cards, tools and
  sheet titles; XML page titles already use the same size and weight.
- Body: `TYPE_BODY` = 15sp by default. Chat and other font-aware body surfaces continue to
  follow the user's font setting; 15/16sp is the normal-body guidance.
- Metadata: `TYPE_META` = 12sp and `TYPE_META_SMALL` = 11sp for hints, status and publisher
  lines. Monospace tool output keeps its established compact scale.
- Preserve 48dp minimum interactive rows and buttons. The intentional compact chat-card
  headers stay 29dp, copy icon buttons stay 30dp, and file-card buttons stay 40dp; these are
  existing compact-chat exceptions, not a reduction made by this token pass.

### Dark/light parity

Every active color has an `L_*` light counterpart, including `L_ACCENT_SOFT`. Dark, Light and
System selection still recreates the Activity; `onCreate` refreshes tokens, binds every page,
and calls `paintChrome()`, which reaches `paintTerminalAndBrowser()` as well as chat, drawer,
Settings, connector, library and tool chrome. `themes.xml` keeps the same dark/light hex values
as `Theme.java` for platform windows and dialogs.
