package ai.agentzero.a0lite;

/** Pure coordinate mapping for the agent cursor; no Android imports, so host tests run it. */
final class BrowserCoords {

    private BrowserCoords() {
    }

    /**
     * Map a CSS viewport point into the cursor overlay's view coordinates.
     * getBoundingClientRect() is already relative to the visible viewport, and the
     * WebView's own getScrollX/Y() mirrors that same page scroll, so it must not be
     * subtracted again (verified on device: the cursor landed one page scroll too high).
     * webScale includes density and WebView zoom; the offsets are view pixels.
     */
    static float[] viewPoint(float cssX, float cssY,
                             float viewportOffsetX, float viewportOffsetY,
                             float webScale, float viewOffsetX, float viewOffsetY) {
        float x = (cssX - viewportOffsetX) * webScale + viewOffsetX;
        float y = (cssY - viewportOffsetY) * webScale + viewOffsetY;
        return new float[]{x, y};
    }
}
