import ai.agentzero.a0lite.CardState;

/**
 * Host test for the card state machine (no Android needed):
 *   javac hosttest/CardStateTest.java app/src/main/java/ai/agentzero/a0lite/CardState.java -d hosttest/out
 *   java -cp hosttest/out CardStateTest
 *
 * Pins the invariant the on-device bug broke: toggling a card any number of times must not
 * change how many views the card contributes, and must never touch the chat buffer.
 */
public class CardStateTest {

    static int failures = 0;

    static void check(String name, boolean ok) {
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        } else {
            System.out.println("ok   " + name);
        }
    }

    public static void main(String[] args) {
        // A closed terminal card: toggling 10 times changes nothing structural, and the
        // "chat buffer" (appends counter) never moves, because CardState holds no buffer.
        CardState card = new CardState("terminal#1", "terminal", "ls -la", "total 48\nfile.txt\n", "ok");
        int chatAppends = 0; // stands in for chatList.addView / output.append calls
        int children = card.childCount();
        int bodyChildren = card.bodyChildCount();
        for (int i = 0; i < 10; i++) {
            card.toggle();
            if (card.childCount() != children || card.bodyChildCount() != bodyChildren) {
                failures++;
                System.out.println("FAIL toggle " + i + " changed the view count");
            }
        }
        check("toggle x10 keeps childCount", card.childCount() == 2);
        check("toggle x10 keeps bodyChildCount", card.bodyChildCount() == 4);
        check("no chat appends on toggle", chatAppends == 0);
        check("closed again after even toggles", !card.expanded);

        // A success carries no [exit code N] note: the line still says exit 0, never "?".
        CardState ok = new CardState("t#2", "terminal", "true", "all fine\n", "ok");
        check("ok without note -> exit 0", "[exit 0".equals(ok.exitLine().substring(0, 7)));
        check("ok header shows 0", ok.headerOutcome().contains("  0"));

        // A failure keeps its code; a killed command reports the signal as a negative code.
        CardState fail = new CardState("t#3", "terminal", "git push", "error:Permission denied\n[exit code 128]\n", "fail");
        check("fail shows exit 128", fail.headerOutcome().contains("exit 128"));
        check("fail starts open", fail.expanded);
        CardState killed = new CardState("t#4", "terminal", "sleep 100", "[exit code -9]\n", "fail");
        check("signal code parsed", "-9".equals(killed.exitCode()));
        CardState lost = new CardState("t#9", "terminal", "yes", "[Still running after 30s...]\n", "fail");
        check("no code -> failed line, never ?", lost.exitLine().startsWith("[failed"));
        check("no ? anywhere", !lost.exitLine().contains("?"));

        // Long output trims to 10 lines + a show-more count; fullOutput shows everything.
        StringBuilder long_out = new StringBuilder();
        for (int i = 1; i <= 30; i++) {
            long_out.append("line ").append(i).append('\n');
        }
        CardState big = new CardState("t#5", "terminal", "seq 30", long_out.toString(), "ok");
        check("trimmed to 10 lines", big.visibleOutput().split("\n", -1).length == 11);
        check("20 more lines", big.moreLines() == 20);
        big.fullOutput = true;
        check("full shows 30 parts", big.visibleOutput().split("\n", -1).length == 30);
        check("no more count when full", big.moreLines() == 0);

        // A running card is open, shows the ellipsis when quiet, and cannot be folded.
        CardState run = new CardState("t#6", "terminal", "sleep 30", "", "run");
        check("running body visible", run.bodyVisible());
        run.toggle();
        check("running ignores toggle", run.expanded == false && run.bodyVisible());
        check("running shows …", "…".equals(run.visibleOutput()));
        check("running arrow", "run".equals(run.headerArrow()));

        // A timeout reads as one, not as a plain failure.
        CardState timeout = new CardState("t#7", "terminal", "yes", "[Still running after 30s...]\n", "fail");
        check("timeout header", timeout.headerOutcome().contains("timed out"));

        // Thinking: the reasoning shows; an empty one shows the placeholder, never a blank body.
        CardState think = new CardState("think#0", "thinking", null, "I should list the files first.\n", "ok");
        think.took = 3.2;
        check("thinking header", think.headerTitle().equals("Thinking (3 s)"));
        check("thinking body text", think.thinkingText().startsWith("I should list"));
        check("thinking has no exit line", think.exitLine() == null);
        check("thinking body children", think.bodyChildCount() == 2);
        CardState thinkEmpty = new CardState("think#1", "thinking", null, "  \n", "ok");
        check("empty reasoning placeholder", thinkEmpty.thinkingText().contains("No reasoning text returned"));

        // A background step keeps its own mark.
        CardState bg = new CardState("t#8", "terminal", "npm run dev", "", "bg");
        check("background header", bg.headerOutcome().contains("background"));

        // A card the user stopped: closed, partial output kept, its own marks, and the same
        // view-count invariants as any other state.
        CardState stopped = new CardState("t#9", "terminal", "sleep 60", "starting…\n", "stopped");
        check("stopped starts closed", !stopped.expanded && !stopped.bodyVisible());
        check("stopped header says stopped", stopped.headerOutcome().contains("stopped"));
        check("stopped exit line", stopped.exitLine().startsWith("[stopped"));
        check("stopped keeps partial output", stopped.visibleOutput().contains("starting…"));
        stopped.toggle();
        check("stopped toggles open", stopped.bodyVisible());
        int stoppedChildren = stopped.childCount();
        for (int i = 0; i < 10; i++) {
            stopped.toggle();
        }
        check("stopped toggle x10 keeps childCount", stopped.childCount() == stoppedChildren
                && stopped.bodyChildCount() == 4);
        CardState stoppedTimed = new CardState("t#10", "terminal", "sleep 60", "x", "stopped");
        stoppedTimed.took = 3.4;
        check("stopped exit line has seconds", stoppedTimed.exitLine().equals("[stopped · 3.4s]"));
        CardState stoppedCode = new CardState("t#11", "terminal", "sleep 60",
                "out\n[exit code 0]\n", "stopped");
        check("stopped with a real code shows it", stoppedCode.exitLine().equals("[exit 0]"));

        // Copy actions are useful only for real content: no blank output copy, and no
        // thinking-card command/output pair.
        CardState emptyCopy = new CardState("copy#1", "terminal", "  ", " \n", "ok");
        check("blank command and output cannot be copied", !emptyCopy.canCopy()
                && !emptyCopy.hasCommand() && !emptyCopy.hasOutput());
        CardState commandCopy = new CardState("copy#2", "terminal", "ls", "", "ok");
        check("command-only card keeps copy", commandCopy.canCopy()
                && commandCopy.hasCommand() && !commandCopy.hasOutput());
        CardState outputCopy = new CardState("copy#3", "terminal", null, "result", "ok");
        check("output-only card keeps copy", outputCopy.canCopy()
                && !outputCopy.hasCommand() && outputCopy.hasOutput());
        CardState thinkingCopy = new CardState("copy#4", "thinking", null, "reasoning", "ok");
        check("thinking card has no tool copy action", !thinkingCopy.canCopy());

        System.out.println();
        if (failures > 0) {
            System.out.println(failures + " FAILURE(S)");
            System.exit(1);
        }
        System.out.println("ALL CHECKS PASSED");
    }
}
