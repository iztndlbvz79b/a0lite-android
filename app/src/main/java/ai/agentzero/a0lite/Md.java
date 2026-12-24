package ai.agentzero.a0lite;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.View;
import android.view.ViewGroup;
import android.text.method.LinkMovementMethod;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Markdown of the agent's reply as styled text, one chunk at a time.
 *
 * Chunks arrive as whole lines; a fenced block that a chunk opens is kept until a chunk
 * closes it, so a block always renders as one native code view, whatever arrived in how
 * many pieces. Inline styling covers bold, italic,
 * bold-italic, strikethrough and inline code; whole lines cover headings, quotes,
 * bullet and numbered lists and rules.
 */
final class Md {

    private static final Pattern FENCE = Pattern.compile("^\\s*```");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern RULE = Pattern.compile("^\\s*(?:---+|\\*\\*\\*+)\\s*$");
    private static final Pattern QUOTE = Pattern.compile("^>\\s?(.*)$");
    private static final Pattern ITEM = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern NUMBERED = Pattern.compile("^(\\s*)(\\d+)[.)]\\s+(.*)$");
    private static final Pattern INLINE = Pattern.compile(
            "\\*\\*\\*(.+?)\\*\\*\\*"      // 1: bold italic
            + "|\\*\\*(.+?)\\*\\*"          // 2: bold
            + "|(?<![\\w*])\\*(?![\\s*])(.+?)(?<![\\s*])\\*(?![\\w*])" // 3: italic
            + "|~~(.+?)~~"                  // 4: strikethrough
            + "|`([^`\\n]+)`");             // 5: inline code

    // colors come from Theme at paint time: one palette for the whole app

    private boolean inFence;
    private boolean afterBlock; // suppress blank lines next to a completed fence
    private final StringBuilder fence = new StringBuilder();
    private final java.util.List<String> table = new java.util.ArrayList<>(); // open | ... | block

    /** One rendered piece: prose with spans, or raw code for a native code-block view. */
    static final class Part {
        final CharSequence text;
        final String code;
        final boolean rule;
        final String table;

        private Part(CharSequence text, String code) {
            this(text, code, false);
        }

        private Part(CharSequence text, String code, boolean rule) {
            this(text, code, rule, null);
        }

        private Part(CharSequence text, String code, boolean rule, String table) {
            this.text = text;
            this.code = code;
            this.rule = rule;
            this.table = table;
        }

        static Part text(CharSequence text) {
            return new Part(text, null);
        }

        static Part code(String code) {
            return new Part(null, code);
        }

        static Part rule() {
            return new Part(null, null, true);
        }

        static Part table(String table) {
            return new Part(null, null, false, table);
        }

        boolean isCode() {
            return code != null;
        }

        boolean isRule() {
            return rule;
        }

        boolean isTable() {
            return table != null;
        }
    }

    /** Render one chunk into ordered prose/code parts. Empty fences are boundaries, not blocks. */
    java.util.List<Part> renderParts(String chunk) {
        java.util.List<Part> parts = new java.util.ArrayList<>();
        SpannableStringBuilder out = new SpannableStringBuilder();
        String body = chunk.replace("\r", "");
        if (body.endsWith("\n")) { // the newline ended the last line: not a blank line of its own
            body = body.substring(0, body.length() - 1);
        }
        for (String line : body.split("\n", -1)) {
            if (inFence) {
                if (FENCE.matcher(line).lookingAt()) { // the block is whole
                    inFence = false;
                    String code = fence.toString();
                    fence.setLength(0);
                    trimTrailingBlankLines(out);
                    flushText(out, parts);
                    if (!code.trim().isEmpty()) {
                        parts.add(Part.code(code));
                    }
                    afterBlock = true;
                } else {
                    fence.append(line).append('\n');
                }
            } else if (FENCE.matcher(line).lookingAt()) {
                flushTablePart(out, parts);
                trimTrailingBlankLines(out);
                inFence = true;
                fence.setLength(0);
            } else if (isTableRow(line)) {
                // table rows arrive line by line: held until the block ends so the columns
                // can be aligned (the widths need every row), like a fenced block
                afterBlock = false;
                table.add(line);
                continue;
            } else {
                if (afterBlock && line.strip().isEmpty()) {
                    continue; // the native code view supplies the spacing, not blank markdown lines
                }
                afterBlock = false;
                flushTablePart(out, parts);
                if (RULE.matcher(line).matches()) {
                    flushText(out, parts);
                    parts.add(Part.rule());
                    continue;
                }
                out.append(renderLine(line)).append('\n');
            }
        }
        flushTablePart(out, parts);
        flushText(out, parts);
        return parts;
    }

    private static void flushText(SpannableStringBuilder out, java.util.List<Part> parts) {
        if (out.length() == 0 || out.toString().trim().isEmpty()) {
            out.delete(0, out.length());
            return;
        }
        parts.add(Part.text(new SpannableStringBuilder(out)));
        out.delete(0, out.length());
    }

    private void flushTablePart(SpannableStringBuilder out, java.util.List<Part> parts) {
        if (table.isEmpty()) return;
        flushText(out, parts);
        parts.add(Part.table(String.join("\n", table) + "\n"));
        table.clear();
    }

    /** Keep one line ending before a native block, but do not leave a blank markdown gap. */
    private static void trimTrailingBlankLines(SpannableStringBuilder out) {
        if (out.toString().trim().isEmpty()) {
            out.delete(0, out.length());
            return;
        }
        while (out.length() > 1 && out.charAt(out.length() - 1) == '\n'
                && out.charAt(out.length() - 2) == '\n') {
            out.delete(out.length() - 1, out.length());
        }
    }

    /** A reply that ended inside a fence: the open block back as markdown, so the caller can
     * keep it as text, render it now, and have a replay reproduce it from the same text. */
    String flush() {
        if (inFence) {
            inFence = false;
            String raw = "```\n" + fence; // re-opened: a render of this buffers it, a flush closes it
            fence.setLength(0);
            return raw;
        }
        if (!table.isEmpty()) { // an open table at the end of a reply: back as its markdown rows
            String raw = String.join("\n", table) + "\n";
            table.clear();
            return raw;
        }
        return "";
    }

    // --- Tables ---------------------------------------------------------------------------------

    private static boolean isTableRow(String line) {
        String t = line.strip();
        return t.length() >= 2 && t.startsWith("|") && t.endsWith("|");
    }

    private static String[] tableCells(String line) {
        String t = line.strip();
        String[] raw = t.substring(1, t.length() - 1).split("\\|", -1);
        for (int i = 0; i < raw.length; i++) {
            raw[i] = raw[i].trim();
        }
        return raw;
    }

    private static boolean isTableRule(String[] cells) {
        for (String cell : cells) {
            if (!cell.matches(":?-{1,}:?")) {
                return false;
            }
        }
        return cells.length > 0;
    }

    /** The open table as an aligned monospace block: the header row bold and accent when the
     * markdown carried a --- rule, the rule as a dim +-+- line, every cell padded to its
     * column's widest cell. */
    private void flushTable(SpannableStringBuilder out) {
        if (table.isEmpty()) {
            return;
        }
        java.util.List<String[]> rows = new java.util.ArrayList<>();
        int headerAt = -1;
        boolean ruleAfterFirst = false;
        for (String line : table) {
            String[] cells = tableCells(line);
            if (isTableRule(cells)) {
                if (rows.size() == 1) {
                    ruleAfterFirst = true;
                }
                continue;
            }
            rows.add(cells);
        }
        table.clear();
        if (rows.isEmpty()) {
            return;
        }
        if (ruleAfterFirst) {
            headerAt = 0;
        }
        int cols = 0;
        for (String[] row : rows) {
            cols = Math.max(cols, row.length);
        }
        int[] width = new int[cols];
        for (String[] row : rows) {
            for (int c = 0; c < row.length; c++) {
                width[c] = Math.max(width[c], row[c].length());
            }
        }
        out.append('\n');
        int blockStart = out.length();
        int headerStart = -1;
        int headerEnd = -1;
        int ruleStart = -1;
        int ruleEnd = -1;
        for (int r = 0; r < rows.size(); r++) {
            String[] row = rows.get(r);
            int lineStart = out.length();
            for (int c = 0; c < cols; c++) {
                String cell = c < row.length ? row[c] : "";
                out.append(cell);
                for (int pad = cell.length(); pad < width[c]; pad++) {
                    out.append(' ');
                }
                if (c < cols - 1) {
                    out.append(" | ");
                }
            }
            out.append('\n');
            if (r == headerAt) {
                headerStart = lineStart;
                headerEnd = out.length() - 1;
            }
            if (r == headerAt) { // the markdown rule sits straight under its header
                ruleStart = out.length();
                for (int c = 0; c < cols; c++) {
                    for (int dash = 0; dash < width[c]; dash++) {
                        out.append('-');
                    }
                    if (c < cols - 1) {
                        out.append("-+-");
                    }
                }
                out.append('\n');
                ruleEnd = out.length() - 1;
            }
        }
        out.setSpan(new TypefaceSpan("monospace"), blockStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new BackgroundColorSpan(Theme.SURFACE_WELL), blockStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new ForegroundColorSpan(Theme.TEXT), blockStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (headerStart >= 0) {
            out.setSpan(new StyleSpan(Typeface.BOLD), headerStart, headerEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new ForegroundColorSpan(Theme.ACCENT), headerStart, headerEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (ruleStart >= 0) {
            out.setSpan(new ForegroundColorSpan(Theme.DIM), ruleStart, ruleEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static CharSequence renderLine(String line) {
        if (line.strip().isEmpty()) {
            return "";
        }
        SpannableStringBuilder out = new SpannableStringBuilder();
        Matcher heading = HEADING.matcher(line);
        if (heading.matches()) {
            int depth = Math.min(heading.group(1).length(), 3);
            int start = out.length();
            out.append(inline(heading.group(2)));
            out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new RelativeSizeSpan(depth == 1 ? 1.35f : depth == 2 ? 1.2f : 1.1f), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return out;
        }
        if (RULE.matcher(line).matches()) {
            // renderParts turns rules into native full-width views; never emit a
            // fixed-width string that wraps on a narrow phone.
            return "";
        }
        Matcher quote = QUOTE.matcher(line);
        if (quote.matches()) {
            int start = out.length();
            out.append("▏ ");
            out.setSpan(new ForegroundColorSpan(Theme.DIM), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.append(inline(quote.group(1)));
            out.setSpan(new ForegroundColorSpan(Theme.DIM), start + 2, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return out;
        }
        Matcher item = ITEM.matcher(line);
        if (item.matches()) {
            out.append(item.group(1).replace("\t", "    "));
            int start = out.length();
            out.append("• ");
            out.setSpan(new ForegroundColorSpan(Theme.ACCENT), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.append(inline(item.group(2)));
            return out;
        }
        Matcher numbered = NUMBERED.matcher(line);
        if (numbered.matches()) {
            out.append(numbered.group(1).replace("\t", "    "));
            int start = out.length();
            out.append(numbered.group(2)).append(". ");
            out.setSpan(new ForegroundColorSpan(Theme.ACCENT), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.append(inline(numbered.group(3)));
            return out;
        }
        return inline(line);
    }

    /** Inline styles over one line: markers leave the text, their style stays on what they marked. */
    private static CharSequence inline(String text) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        Matcher matcher = INLINE.matcher(text);
        int at = 0;
        while (matcher.find()) {
            out.append(text, at, matcher.start());
            String content;
            StyleSpan style = null;
            boolean strike = false;
            boolean code = false;
            int markers = 1;
            if (matcher.group(1) != null) { // ***bold italic***
                content = matcher.group(1);
                style = new StyleSpan(Typeface.BOLD_ITALIC);
                markers = 3;
            } else if (matcher.group(2) != null) { // **bold**
                content = matcher.group(2);
                style = new StyleSpan(Typeface.BOLD);
                markers = 2;
            } else if (matcher.group(3) != null) { // *italic*
                content = matcher.group(3);
                style = new StyleSpan(Typeface.ITALIC);
            } else if (matcher.group(4) != null) { // ~~strike~~
                content = matcher.group(4);
                strike = true;
                markers = 2;
            } else { // `code`
                content = matcher.group(5);
                code = true;
            }
            int start = out.length();
            out.append(content);
            if (code) {
                out.setSpan(new TypefaceSpan("monospace"), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new BackgroundColorSpan(Theme.USER_BLOCK), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (style != null) {
                out.setSpan(style, start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (strike) {
                out.setSpan(new StrikethroughSpan(), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            at = matcher.end();
        }
        out.append(text, at, text.length());
        return out;
    }

    public Md() {
    }
    private static void appendBlock(SpannableStringBuilder out, String code) {
        out.append('\n');
        int start = out.length();
        out.append(code.endsWith("\n") ? code : code + "\n");
        out.setSpan(new TypefaceSpan("monospace"), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new BackgroundColorSpan(Theme.SURFACE), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new ForegroundColorSpan(Theme.TEXT), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int copyAt = out.length();
        out.append("⧉ copy");
        out.setSpan(copySpan(code), copyAt, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new ForegroundColorSpan(Theme.ACCENT), copyAt, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.append('\n');
    }

    private static ClickableSpan copySpan(String code) {
        return new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                Context context = widget.getContext();
                ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("code", code));
                }
                Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show();
            }
        };
    }

    /** Rebuild a streamed assistant reply as ordinary markdown blocks and real table views. */
    static void renderDocument(Context context, LinearLayout container, float fontSize, String source) {
        container.removeAllViews();
        container.setOrientation(LinearLayout.VERTICAL);
        String body = source == null ? "" : source.replace("\r", "");
        List<String> lines = Arrays.asList(body.split("\n", -1));
        SpannableStringBuilder text = new SpannableStringBuilder();
        StringBuilder code = new StringBuilder();
        boolean inFence = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (inFence) {
                if (FENCE.matcher(line).lookingAt()) {
                    inFence = false;
                    appendTextBlock(context, container, fontSize, text);
                    text = new SpannableStringBuilder();
                    appendCodeBlock(context, container, fontSize, code.toString());
                    code.setLength(0);
                } else {
                    code.append(line).append('\n');
                }
                continue;
            }
            if (FENCE.matcher(line).lookingAt()) {
                appendTextBlock(context, container, fontSize, text);
                text = new SpannableStringBuilder();
                inFence = true;
                code.setLength(0);
                continue;
            }
            if (RULE.matcher(line).matches()) {
                appendTextBlock(context, container, fontSize, text);
                text = new SpannableStringBuilder();
                appendRule(context, container);
                continue;
            }
            TableData table = parseTable(lines, i);
            if (table != null) {
                appendTextBlock(context, container, fontSize, text);
                text = new SpannableStringBuilder();
                appendTable(context, container, fontSize, table);
                i = table.end;
            } else {
                text.append(renderLine(line)).append('\n');
            }
        }
        if (inFence) {
            appendTextBlock(context, container, fontSize, text);
            appendCodeBlock(context, container, fontSize, code.toString());
        } else {
            appendTextBlock(context, container, fontSize, text);
        }
    }

    private static void appendRule(Context context, LinearLayout container) {
        View divider = new View(context);
        divider.setBackgroundColor(Theme.DIM);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1));
        params.setMargins(0, dp(context, 6), 0, dp(context, 6));
        container.addView(divider, params);
    }

    private static void appendTextBlock(Context context, LinearLayout container, float fontSize,
                                        SpannableStringBuilder text) {
        if (text == null || text.length() == 0) return;
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(Theme.TEXT);
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSize);
        view.setLineSpacing(0f, 1.4f);
        view.setTextIsSelectable(true);
        view.setMovementMethod(LinkMovementMethod.getInstance());
        container.addView(view, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static void appendCodeBlock(Context context, LinearLayout container, float fontSize,
                                        String code) {
        SpannableStringBuilder rendered = new SpannableStringBuilder();
        appendBlock(rendered, code);
        appendTextBlock(context, container, fontSize, rendered);
    }

    private static final class TableData {
        final List<String[]> rows;
        final int end;
        TableData(List<String[]> rows, int end) { this.rows = rows; this.end = end; }
    }

    private static TableData parseTable(List<String> lines, int headerAt) {
        if (headerAt + 1 >= lines.size()) return null;
        String[] header = splitCellsLenient(lines.get(headerAt));
        String[] rule = splitCellsLenient(lines.get(headerAt + 1));
        if (header.length < 2 || rule.length != header.length || !isTableRuleLenient(rule)) {
            return null;
        }
        List<String[]> rows = new ArrayList<>();
        rows.add(header);
        int end = headerAt + 1;
        for (int i = headerAt + 2; i < lines.size(); i++) {
            String rowLine = lines.get(i).trim();
            if (rowLine.isEmpty() || !looksLikeTableRow(rowLine)) break;
            String[] row = splitCellsLenient(rowLine);
            if (row.length != header.length) return null;
            rows.add(row);
            end = i;
        }
        return new TableData(rows, end);
    }

    private static boolean looksLikeTableRow(String line) {
        return line.indexOf('|') >= 0 || (line.startsWith("|") && line.endsWith("|"));
    }

    private static String[] splitCellsLenient(String line) {
        String value = line == null ? "" : line.trim();
        if (value.startsWith("|")) value = value.substring(1);
        if (value.endsWith("|")) value = value.substring(0, value.length() - 1);
        String delimiter = value.indexOf('|') >= 0 ? "\\|"
                : value.indexOf('+') >= 0 ? "\\+" : null;
        if (delimiter == null) return new String[] {value.trim()};
        String[] cells = value.split(delimiter, -1);
        for (int i = 0; i < cells.length; i++) cells[i] = cells[i].trim();
        return cells;
    }

    private static boolean isTableRuleLenient(String[] cells) {
        if (cells == null || cells.length < 2) return false;
        for (String cell : cells) {
            if (!cell.matches(":?-{3,}:?")) return false;
        }
        return true;
    }

    private static void appendTable(Context context, LinearLayout container, float fontSize,
                                    TableData table) {
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(true);
        scroll.setFillViewport(false);
        scroll.setContentDescription("Scrollable markdown table");
        LinearLayout rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setBackgroundColor(Theme.SURFACE_WELL);
        for (int r = 0; r < table.rows.size(); r++) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (String cellText : table.rows.get(r)) {
                TextView cell = new TextView(context);
                cell.setText(inline(cellText));
                cell.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSize);
                cell.setTextColor(r == 0 ? Theme.ACCENT : Theme.TEXT);
                if (r == 0) cell.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                int pad = dp(context, 10);
                cell.setPadding(pad, dp(context, 7), pad, dp(context, 7));
                cell.setMinWidth(dp(context, 72));
                cell.setTextIsSelectable(true);
                cell.setMovementMethod(LinkMovementMethod.getInstance());
                row.addView(cell, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            rows.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        scroll.addView(rows, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, 4);
        params.bottomMargin = dp(context, 4);
        container.addView(scroll, params);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

}
