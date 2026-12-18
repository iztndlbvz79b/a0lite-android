package ai.agentzero.a0lite;

/**
 * The data behind the bottom sheets: rows, current, dim notes. No Android imports, so the
 * host tests can pin the thinking sheet to 5 rows and the mode sheet to 2 (section A).
 * The view half is Sheet.java.
 */
public class SheetModel {

    /** One selectable row of the sheet. */
    public static class Row {
        public final String id;       // what selection reports back, e.g. "high" or "plan"
        public final String label;    // the bold lead, e.g. "High"
        public final String sublabel; // the dim description, e.g. "Slower, more tokens"

        public Row(String id, String label, String sublabel) {
            this.id = id;
            this.label = label;
            this.sublabel = sublabel;
        }
    }

    /** The plain data a sheet shows; the builders below are what the host tests pin. */
    public static class Model {
        public final String title;
        public final Row[] rows;
        public final String currentId;  // the row drawn with the check icon
        public final String[] notes;    // dim lines at the bottom (cost warning, unsupported)

        public Model(String title, Row[] rows, String currentId, String[] notes) {
            this.title = title;
            this.rows = rows;
            this.currentId = currentId;
            this.notes = notes;
        }

        public int indexOf(String id) {
            for (int i = 0; i < rows.length; i++) {
                if (rows[i].id.equals(id)) {
                    return i;
                }
            }
            return -1;
        }
    }

    /** The thinking-level sheet: Default, Low, Medium, High, Max, with the cost note. */
    public static Model thinking(String current, String supported) {
        Row[] rows = new Row[]{
                new Row("default", "Default", "Model decides (no reasoning parameter)"),
                new Row("low", "Low", "Fast, cheapest reasoning"),
                new Row("medium", "Medium", "Balanced"),
                new Row("high", "High", "Slower, more tokens"),
                new Row("max", "Max", "Slowest, most tokens"),
        };
        String[] notes = {"Higher levels cost more tokens and are slower."};
        if ("no".equals(supported)) {
            notes = new String[]{"This model ignores thinking levels",
                    "Higher levels cost more tokens and are slower."};
        }
        String currentId = current == null || indexOf(rows, current) == -1 ? "default" : current;
        return new Model("Thinking level", rows, currentId, notes);
    }

    /** The Build/Plan sheet: two rows, the current one marked. */
    public static Model mode(String current) {
        Row[] rows = new Row[]{
                new Row("build", "Build", "The agent can edit files and run commands"),
                new Row("plan", "Plan", "Read-only: research and write a plan"),
        };
        String currentId = "plan".equals(current) ? "plan" : "build";
        return new Model("Mode", rows, currentId, new String[0]);
    }

    private static int indexOf(Row[] rows, String id) {
        for (int i = 0; i < rows.length; i++) {
            if (rows[i].id.equals(id)) {
                return i;
            }
        }
        return -1;
    }
}
