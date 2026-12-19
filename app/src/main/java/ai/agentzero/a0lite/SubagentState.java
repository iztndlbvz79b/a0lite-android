package ai.agentzero.a0lite;

/**
 * Everything a subagent card shows, decided without views: the task line, the status chip,
 * elapsed time, turn count, the stored transcript and its fold. Pure Java on purpose, like
 * CardState: the view only renders these strings and toggles visibility.
 */
public class SubagentState {

    public final String id;
    public String task = "";
    public String status = "running"; // running | done | stopped | failed | interrupted
    public String summary = "";
    public double started;  // unix seconds
    public double ended;    // unix seconds, 0 while running
    public int turns;
    public boolean expanded;
    public String transcript;          // null until fetched
    public boolean loadingTranscript;
    public String transcriptError = "";
    public boolean cancelling;

    public SubagentState(String id) {
        this.id = id == null ? "" : id;
    }

    public boolean running() {
        return "running".equals(status);
    }

    /** Seconds the child ran: live while running, measured once ended. */
    public double elapsed(double now) {
        if (running()) {
            return Math.max(0, now - started);
        }
        return ended > started ? ended - started : 0;
    }

    /** Elapsed as "3s" / "1.2s" / "2m 5s"; "0s" before anything was measured. */
    public String elapsedLabel(double now) {
        String shown = CardState.secondsOf(elapsed(now));
        return shown.isEmpty() ? "0s" : shown;
    }

    public String turnsLabel() {
        return turns + (turns == 1 ? " turn" : " turns");
    }

    public String chipText() {
        return status == null || status.isEmpty() ? "failed" : status;
    }

    /** The task's first line, for the card header. */
    public String taskLine() {
        String text = task == null ? "" : task.trim();
        int newline = text.indexOf('\n');
        if (newline >= 0) {
            text = text.substring(0, newline).trim();
        }
        return text;
    }

    public void toggle() {
        expanded = !expanded;
    }

    /** Strips control characters (CRLF normalized, tabs and newlines kept) and bidi overrides,
     * so a transcript or a task can never drive the views' terminal or reorder what is shown. */
    public static String clean(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    continue; // CRLF becomes the LF that follows
                }
                out.append('\n');
            } else if (c == '\n' || c == '\t') {
                out.append(c);
            } else if (Character.isISOControl(c)) {
                continue;
            } else if ((c >= '\u202A' && c <= '\u202E') || (c >= '\u2066' && c <= '\u2069')) {
                continue;
            } else if (c >= '\uFDD0' && c <= '\uFDEF' || c == '\uFEFF' || c == '\uFFFE' || c == '\uFFFF') {
                continue;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
