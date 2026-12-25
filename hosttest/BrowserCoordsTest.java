import java.lang.reflect.Method;
import java.util.Arrays;

/** Pure host checks for BrowserCoords; compile beside BrowserCoords.java, no Android runtime. */
public class BrowserCoordsTest {
    static int checks;
    static int failures;
    static Method VIEW_POINT;

    static {
        try {
            Class<?> type = Class.forName("ai.agentzero.a0lite.BrowserCoords");
            Class<?>[] args = new Class<?>[7];
            Arrays.fill(args, float.class);
            VIEW_POINT = type.getDeclaredMethod("viewPoint", args);
            VIEW_POINT.setAccessible(true);
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    static float[] point(float cssX, float cssY, float offsetX, float offsetY,
                         float scale, float viewX, float viewY) {
        try {
            return (float[]) VIEW_POINT.invoke(null, cssX, cssY, offsetX, offsetY,
                    scale, viewX, viewY);
        } catch (ReflectiveOperationException error) {
            throw new RuntimeException(error);
        }
    }

    static void same(String name, float[] actual, float expectedX, float expectedY) {
        checks++;
        boolean ok = Math.abs(actual[0] - expectedX) < 0.0001f
                && Math.abs(actual[1] - expectedY) < 0.0001f;
        if (ok) {
            System.out.println("ok   " + name);
        } else {
            failures++;
            System.out.println("FAIL " + name + ": got " + Arrays.toString(actual)
                    + ", want [" + expectedX + ", " + expectedY + "]");
        }
    }

    public static void main(String[] args) {
        same("identity plus view offset", point(40, 60, 0, 0, 1, 10, 20), 50, 80);
        same("zoom two", point(40, 60, 0, 0, 2, 10, 20), 90, 140);
        // getBoundingClientRect() is viewport relative and WebView.getScrollX/Y() mirrors the
        // same page scroll: a scrolled element centred in a 510 px tall view at density 2 maps
        // to the view centre, never one page scroll higher.
        same("scrolled element centred at density two", point(255, 255, 0, 0, 2, 0, 0), 510, 510);
        same("visual viewport offset", point(50, 80, 10, 20, 2, 1, 2), 81, 122);
        same("combined zoom offsets and view offset",
                point(72.5f, 91.25f, 2.5f, 3.75f, 1.5f, 7, 9), 112, 140.25f);
        same("zero scale remains finite", point(10, 20, 1, 2, 0, 5, 6), 5, 6);
        System.out.println("BrowserCoordsTest " + (failures == 0 ? "PASS" : "FAIL")
                + " (" + checks + " checks)");
        if (failures != 0) {
            System.exit(1);
        }
    }
}
