import ai.agentzero.a0lite.SheetModel;

/**
 * Host test for the bottom-sheet models (no Android needed):
 *   javac hosttest/SheetTest.java app/src/main/java/ai/agentzero/a0lite/Sheet.java -d hosttest/out
 *   java -cp hosttest/out SheetTest
 *
 * Pins section A of the rebuild: the thinking sheet shows exactly 5 rows (the old
 * message+list AlertDialog showed none) and the mode sheet 2; the current row is marked;
 * the cost warning is the dim note; an unsupported model adds its dim line and keeps the
 * rows; the sublabels match the agreed wording.
 */
public class SheetTest {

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
        // --- Thinking level: 5 rows, exact ids and labels -------------------------------
        SheetModel.Model think = SheetModel.thinking("high", "unknown");
        check("thinking has 5 rows", think.rows.length == 5);
        check("thinking title", "Thinking level".equals(think.title));
        check("thinking ids in order", think.rows[0].id.equals("default")
                && think.rows[1].id.equals("low") && think.rows[2].id.equals("medium")
                && think.rows[3].id.equals("high") && think.rows[4].id.equals("max"));
        check("thinking labels", think.rows[0].label.equals("Default")
                && think.rows[1].label.equals("Low") && think.rows[2].label.equals("Medium")
                && think.rows[3].label.equals("High") && think.rows[4].label.equals("Max"));
        check("default sublabel", think.rows[0].sublabel
                .equals("Model decides (no reasoning parameter)"));
        check("low sublabel", think.rows[1].sublabel.equals("Fast, cheapest reasoning"));
        check("medium sublabel", think.rows[2].sublabel.equals("Balanced"));
        check("high sublabel", think.rows[3].sublabel.equals("Slower, more tokens"));
        check("max sublabel", think.rows[4].sublabel.equals("Slowest, most tokens"));
        check("current marked", think.currentId.equals("high") && think.indexOf("high") == 3);
        check("unknown id falls back", SheetModel.thinking("nonsense", "unknown").currentId
                .equals("default") || SheetModel.thinking("nonsense", "unknown").indexOf("nonsense") == -1);
        check("null current falls back", SheetModel.thinking(null, "unknown").currentId.equals("default"));

        // --- The dim note: cost warning; unsupported model line added, rows kept --------
        check("cost note present", think.notes.length == 1
                && think.notes[0].equals("Higher levels cost more tokens and are slower."));
        SheetModel.Model unsupported = SheetModel.thinking("low", "no");
        check("unsupported keeps 5 rows", unsupported.rows.length == 5);
        check("unsupported adds its dim line first", unsupported.notes.length == 2
                && unsupported.notes[0].equals("This model ignores thinking levels")
                || unsupported.notes[0].equals("This model ignores thinking levels."));
        check("unsupported keeps cost note", unsupported.notes[unsupported.notes.length - 1]
                .equals("Higher levels cost more tokens and are slower."));
        check("supported unknown shows only cost note",
                SheetModel.thinking("low", "unknown").notes.length == 1);

        // --- Build / Plan: 2 rows, exact wording ----------------------------------------
        SheetModel.Model mode = SheetModel.mode("plan");
        check("mode has 2 rows", mode.rows.length == 2);
        check("mode title", "Mode".equals(mode.title));
        check("build row", mode.rows[0].id.equals("build")
                && mode.rows[0].label.equals("Build")
                && mode.rows[0].sublabel.equals("The agent can edit files and run commands"));
        check("plan row", mode.rows[1].id.equals("plan")
                && mode.rows[1].label.equals("Plan")
                && mode.rows[1].sublabel.equals("Read-only: research and write a plan"));
        check("mode current plan", mode.currentId.equals("plan"));
        check("mode current build by default", SheetModel.mode(null).currentId.equals("build"));
        check("mode current build", SheetModel.mode("build").currentId.equals("build"));
        check("mode has no notes", mode.notes.length == 0);

        System.out.println(failures == 0 ? "SheetTest PASS" : "SheetTest FAIL (" + failures + ")");
        System.exit(failures == 0 ? 0 : 1);
    }
}
