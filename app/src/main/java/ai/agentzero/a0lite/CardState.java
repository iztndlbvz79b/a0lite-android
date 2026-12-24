package ai.agentzero.a0lite;

/**
 * Everything a tool card or thinking block shows, decided without views: the header line,
 * the trimmed output, the exit line. A {@code ToolCard} view renders these strings and
 * folds by visibility, so a toggle can never add or remove views or re-append text.
 *
 * Pure Java on purpose: the host test (hosttest/CardStateTest.java) compiles this file
 * alone and pins the invariants the on-device doubling bug broke.
 */
public class CardState {

    public final String id;     // the key the Python side gave the card, "" when none
    public final String tool;   // "terminal", another tool's name, or "thinking"
    public final String command; // what runs; null for a thinking block
    public String output = "";
    public String state;        // run | ok | fail | bg | stopped
    public double took;
    public boolean expanded;
    public boolean fullOutput;

    public CardState(String id, String tool, String command, String output, String state) {
        this.id = id == null ? "" : id;
        this.tool = tool == null ? "" : tool;
        this.command = command;
        this.output = output == null ? "" : output;
        this.state = state == null ? "ok" : state;
        this.expanded = "fail".equals(this.state); // a failure starts open, so the error is seen
    }

    public boolean running() {
        return "run".equals(state);
    }

    public boolean terminal() {
        return "terminal".equals(tool);
    }

    public boolean thinking() {
        return "thinking".equals(tool);
    }

    /** Whether the header's copy menu has a real command or output to copy. */
    public boolean hasCommand() {
        return command != null && !command.trim().isEmpty();
    }

    public boolean hasOutput() {
        return !thinking() && output != null && !output.trim().isEmpty();
    }

    public boolean canCopy() {
        return !thinking() && (hasCommand() || hasOutput());
    }

    /** Whether the body shows: open, or still streaming. */
    public boolean bodyVisible() {
        return expanded || running();
    }

    /** Fold or unfold. A running card stays open until its command ends. */
    public void toggle() {
        if (!running()) {
            expanded = !expanded;
        }
    }

    // --- The view-count invariants ------------------------------------------------------------------

    /** The card contributes exactly one view to the chat, whatever its fold: header + body. */
    public int childCount() {
        return 2;
    }

    /** The body's children are built once and only change visibility, never count. */
    public int bodyChildCount() {
        return thinking() ? 2 : 4; // thinking: text + show-more slot; tool: divider, output, more, exit
    }

    // --- What the header shows ----------------------------------------------------------------------

    public String headerArrow() {
        if (running()) {
            return "run"; // the view shows the thinking spinner icon
        }
        return expanded ? "down" : "right"; // the view shows the matching chevron icon
    }

    public String headerTitle() {
        if (thinking()) {
            return "Thinking (" + Math.round(took) + " s)";
        }
        String first = command == null ? "" : command.split("\n", 2)[0].trim();
        String shown = first.length() > 60 ? first.substring(0, 60) + "…" : first;
        if ("bash".equals(tool)) {
            return "Runs in Terminal: " + shown;
        }
        return (terminal() ? "$ " : "") + shown;
    }

    /** The outcome at the end of the header, as words: "" for thinking, "0 · 1.2s" for a
     * clean terminal call, "exit N", "failed", "timed out", "background", "stopped".
     * The view colors it and carries the icon; no pictographs in the strings. */
    public String headerOutcome() {
        if (thinking()) {
            return "";
        }
        String price = took > 0 ? " · " + secondsOf(took) : "";
        if (running()) {
            return "  running…";
        }
        if ("bg".equals(state)) {
            return "  background" + price;
        }
        if ("stopped".equals(state)) { // the user pressed STOP while this ran: partial output kept
            return "  stopped" + price;
        }
        if ("ok".equals(state)) {
            return "  " + (terminal() ? nullToZero(exitCode()) : "") + price;
        }
        if (timedOut()) {
            return "  timed out";
        }
        String code = exitCode();
        return "  " + (code == null ? "failed" : "exit " + code) + price;
    }

    // --- What the body shows ------------------------------------------------------------------------

    /** The output as lines, without the phantom empty line a trailing newline would make. */
    private String[] lines() {
        String body = output == null ? "" : output;
        if (body.endsWith("\n")) {
            body = body.substring(0, body.length() - 1);
        }
        return body.split("\n", -1);
    }

    /** The output text for the body: the whole of it, or its first ten lines. */
    public String visibleOutput() {
        String body = output == null ? "" : output;
        if (body.isEmpty() && running()) {
            return "…";
        }
        String[] parts = lines();
        if (!fullOutput && parts.length > 15) {
            StringBuilder kept = new StringBuilder();
            for (int i = 0; i < 10; i++) {
                kept.append(parts[i]).append('\n');
            }
            return kept.toString();
        }
        return String.join("\n", parts);
    }

    /** How many lines the show-more toggle would add; 0 when the output is shown whole. */
    public int moreLines() {
        String[] parts = lines();
        return !fullOutput && parts.length > 15 ? parts.length - 10 : 0;
    }

    /** The reasoning text of a thinking block, or the placeholder when the model sent none. */
    public String thinkingText() {
        String text = output == null ? "" : output.trim();
        return text.isEmpty() ? "No reasoning text returned by this model" : text;
    }

    /** The "[exit N · time]" line under a terminal result; null when there is none. */
    public String exitLine() {
        if (thinking() || !terminal() || running()) {
            return null;
        }
        String code = exitCode();
        if (code == null) {
            if ("ok".equals(state)) {
                code = "0"; // the core writes no note for a clean exit
            } else if ("stopped".equals(state)) {
                // Killed by STOP before it could end: no exit code exists, and none is invented.
                return "[stopped" + (took > 0 ? " · " + secondsOf(took) : "") + "]";
            } else {
                // A command with no code in its result was killed or lost: no number to invent.
                return "[failed" + (took > 0 ? " · " + secondsOf(took) : "") + "]";
            }
        }
        return "[exit " + code + (took > 0 ? " · " + secondsOf(took) : "") + "]";
    }

    // --- Reading the result -------------------------------------------------------------------------

    /** The exit code the terminal result carries in its `[exit code N]` note; signals included. */
    public String exitCode() {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\\[exit code (-?\\d+)]").matcher(output == null ? "" : output);
        String found = null;
        while (matcher.find()) {
            found = matcher.group(1);
        }
        return found;
    }

    public boolean timedOut() {
        return (output == null ? "" : output).contains("[Still running after");
    }

    private static String nullToZero(String code) {
        return code == null ? "0" : code;
    }

    /** Seconds as "1.2s" or "2m 5s", "" when nothing was measured. */
    public static String secondsOf(double took) {
        if (took <= 0) {
            return "";
        }
        long whole = (long) took;
        long tenth = Math.round((took - whole) * 10);
        return whole >= 60 ? (whole / 60) + "m " + (whole % 60) + "s" : whole + (tenth > 0 ? "." + tenth : "") + "s";
    }
}
