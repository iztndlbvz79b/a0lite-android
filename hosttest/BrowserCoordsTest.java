import java.lang.reflect.Method;
import java.util.Arrays;

/** Pure host checks for BrowserCoords; compile beside BrowserCoords.java, no Android runtime. */
public class BrowserCoordsTest {
    static int checks;
    static int failures;
    static Method VIEW_POINT;
    static Method SHOT_TO_VIEW;
    static Method IN_SHOT_BOUNDS;
    static Method ASPECT_DRIFT;
    static Method OVERLAY_POINT;
    static Method CLAMP_POINT;

    static {
        try {
            Class<?> type = Class.forName("ai.agentzero.a0lite.BrowserCoords");
            Class<?>[] args = new Class<?>[7];
            Arrays.fill(args, float.class);
            VIEW_POINT = type.getDeclaredMethod("viewPoint", args);
            VIEW_POINT.setAccessible(true);
            Class<?>[] six = new Class<?>[6];
            Arrays.fill(six, float.class);
            SHOT_TO_VIEW = type.getDeclaredMethod("shotToView", six);
            SHOT_TO_VIEW.setAccessible(true);
            Class<?>[] four = new Class<?>[4];
            Arrays.fill(four, float.class);
            IN_SHOT_BOUNDS = type.getDeclaredMethod("inShotBounds", four);
            IN_SHOT_BOUNDS.setAccessible(true);
            ASPECT_DRIFT = type.getDeclaredMethod("aspectDrift", four);
            ASPECT_DRIFT.setAccessible(true);
            OVERLAY_POINT = type.getDeclaredMethod("overlayPoint", four);
            OVERLAY_POINT.setAccessible(true);
            Class<?>[] five = new Class<?>[5];
            Arrays.fill(five, float.class);
            CLAMP_POINT = type.getDeclaredMethod("clampPoint", five);
            CLAMP_POINT.setAccessible(true);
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

    static float[] shot(float sx, float sy, float shotW, float shotH, float viewW, float viewH) {
        try {
            return (float[]) SHOT_TO_VIEW.invoke(null, sx, sy, shotW, shotH, viewW, viewH);
        } catch (ReflectiveOperationException error) {
            throw new RuntimeException(error);
        }
    }

    static boolean bounds(float x, float y, float shotW, float shotH) {
        try {
            return (Boolean) IN_SHOT_BOUNDS.invoke(null, x, y, shotW, shotH);
        } catch (ReflectiveOperationException error) {
            throw new RuntimeException(error);
        }
    }

    static float drift(float shotW, float shotH, float viewW, float viewH) {
        try {
            return (Float) ASPECT_DRIFT.invoke(null, shotW, shotH, viewW, viewH);
        } catch (ReflectiveOperationException error) {
            throw new RuntimeException(error);
        }
    }

    static float[] clamp(float x, float y, float width, float height, float margin) {
        try {
            return (float[]) CLAMP_POINT.invoke(null, x, y, width, height, margin);
        } catch (ReflectiveOperationException error) {
            throw new RuntimeException(error);
        }
    }

    static void truth(String name, boolean actual, boolean expected) {
        checks++;
        if (actual == expected) {
            System.out.println("ok   " + name);
        } else {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + ", want " + expected);
        }
    }

    static boolean rejectsIllegalArgument(Runnable call) {
        try {
            call.run();
            return false;
        } catch (RuntimeException error) {
            Throwable cause = error.getCause(); // RuntimeException(InvocationTargetException(target))
            if (cause != null && cause.getCause() != null) {
                cause = cause.getCause();
            }
            return cause instanceof IllegalArgumentException;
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

        // --- shot -> view mapping: pure per-axis scale, no density/zoom term ---------------
        same("shot identity at capture size", shot(100, 200, 1080, 1920, 1080, 1920), 100, 200);
        same("shot 720x1280 of a 1080x1920 view", shot(360, 640, 720, 1280, 1080, 1920), 540, 960);
        same("shot corner maps to view corner", shot(719, 1279, 720, 1280, 1080, 1920), 1078.5f, 1918.5f);
        same("fractional scale rounds in float", shot(100, 100, 576, 1280, 1080, 2400), 187.5f, 187.5f);
        same("uniform resize since capture scales both axes", shot(360, 640, 720, 1280, 1440, 2560), 720, 1280);
        same("shot origin stays the view origin", shot(0, 0, 720, 1280, 1080, 1920), 0, 0);
        truth("zero shot width is rejected",
                rejectsIllegalArgument(() -> shot(10, 10, 0, 1280, 1080, 1920)), true);
        truth("zero view height is rejected",
                rejectsIllegalArgument(() -> shot(10, 10, 720, 1280, 1080, 0)), true);

        // --- bounds: reject, never clamp ----------------------------------------------------
        truth("origin is in bounds", bounds(0, 0, 720, 1280), true);
        truth("last pixel is in bounds", bounds(719.999f, 1279.999f, 720, 1280), true);
        truth("x at shot width is out", bounds(720, 640, 720, 1280), false);
        truth("y at shot height is out", bounds(360, 1280, 720, 1280), false);
        truth("negative x is out", bounds(-0.5f, 640, 720, 1280), false);
        truth("negative y is out", bounds(360, -1, 720, 1280), false);
        truth("NaN is out", bounds(Float.NaN, 640, 720, 1280), false);
        truth("infinity is out", bounds(Float.POSITIVE_INFINITY, 640, 720, 1280), false);
        truth("zero-size shot has no bounds", bounds(0, 0, 0, 0), false);

        // --- aspect drift: >1% fails closed, the 1% boundary passes -------------------------
        truth("same aspect has zero drift", drift(720, 1280, 1080, 1920) == 0f, true);
        truth("uniform resize keeps aspect", drift(720, 1280, 1440, 2560) < 0.0001f, true);
        truth("one percent drift is accepted", drift(100, 100, 99, 100) <= 0.01f, true);
        truth("two percent drift is rejected", drift(100, 100, 98, 100) > 0.01f, true);
        truth("keyboard resize is rejected", drift(720, 1280, 1080, 1200) > 0.01f, true);
        truth("rotation is rejected", drift(720, 1280, 1920, 1080) > 0.01f, true);
        truth("invalid sizes fail closed", drift(0, 1280, 1080, 1920) == Float.MAX_VALUE, true);

        // --- overlay point: cursor space adds the WebView left/top --------------------------
        try {
            same("overlay adds view offset", (float[]) OVERLAY_POINT.invoke(null, 540f, 960f, 10f, 20f), 550, 980);
            same("overlay zero offset is identity", (float[]) OVERLAY_POINT.invoke(null, 540f, 960f, 0f, 0f), 540, 960);
        } catch (ReflectiveOperationException error) {
            throw new RuntimeException(error);
        }

        // --- cursor clamp: keep the ring/chip on screen (showAt and trackTo share it) ------
        same("clamp keeps an interior point", clamp(100, 200, 720, 1280, 32), 100, 200);
        same("clamp left edge to the margin", clamp(-10, 200, 720, 1280, 32), 32, 200);
        same("clamp top edge to the margin", clamp(100, -5, 720, 1280, 32), 100, 32);
        same("clamp right edge to width minus margin", clamp(800, 200, 720, 1280, 32), 688, 200);
        same("clamp bottom edge to height minus margin", clamp(100, 2000, 720, 1280, 32), 100, 1248);
        same("clamp margin boundary is exact", clamp(32, 1248, 720, 1280, 32), 32, 1248);
        same("clamp passes through an unlaid-out view", clamp(100, 200, 0, 0, 32), 100, 200);
        same("clamp centres a tiny view instead of inverting", clamp(100, 200, 20, 20, 32), 10, 10);
        System.out.println("BrowserCoordsTest " + (failures == 0 ? "PASS" : "FAIL")
                + " (" + checks + " checks)");
        if (failures != 0) {
            System.exit(1);
        }
    }
}
