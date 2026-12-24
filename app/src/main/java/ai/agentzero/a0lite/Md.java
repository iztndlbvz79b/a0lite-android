package ai.agentzero.a0lite;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

        private Part(CharSequence text, String code) {
            this(text, code, false);
        }

        private Part(CharSequence text, String code, boolean rule) {
            this.text = text;
            this.code = code;
            this.rule = rule;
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

        boolean isCode() {
            return code != null;
        }

        boolean isRule() {
            return rule;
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
                flushTable(out);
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
                flushTable(out);
                if (RULE.matcher(line).matches()) {
                    flushText(out, parts);
                    parts.add(Part.rule());
                    continue;
                }
                out.append(renderLine(line)).append('\n');
            }
        }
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
}
