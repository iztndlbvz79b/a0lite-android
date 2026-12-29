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

    /**
     * Map a browser_screenshot pixel into WebView view-local device pixels.
     * The capture bitmap is created at exactly the WebView view size and then
     * downscaled UNIFORMLY, so this is a pure per-axis scale: no getScale(),
     * density or zoom term belongs here (the bitmap already is view pixels).
     * Zero or negative sizes are rejected; the caller fails closed.
     */
    static float[] shotToView(float sx, float sy, float shotW, float shotH,
                              float viewW, float viewH) {
        if (!(shotW > 0f) || !(shotH > 0f) || !(viewW > 0f) || !(viewH > 0f)) {
            throw new IllegalArgumentException("invalid screenshot or view size");
        }
        return new float[]{sx * (viewW / shotW), sy * (viewH / shotH)};
    }

    /** Screenshot-pixel bounds: [0, shotW) x [0, shotH). Out-of-bounds is rejected, never clamped. */
    static boolean inShotBounds(float x, float y, float shotW, float shotH) {
        return shotW > 0f && shotH > 0f && x >= 0f && y >= 0f && x < shotW && y < shotH;
    }

    /**
     * Relative aspect-ratio drift between the captured shot and the live view.
     * The shot is a uniform scale of the view at capture time, so its aspect is
     * the capture-time view aspect; a keyboard resize or rotation changes it.
     * Invalid sizes fail closed with a maximal drift.
     */
    static float aspectDrift(float shotW, float shotH, float viewW, float viewH) {
        if (!(shotW > 0f) || !(shotH > 0f) || !(viewW > 0f) || !(viewH > 0f)) {
            return Float.MAX_VALUE;
        }
        float shotAspect = shotW / shotH;
        float viewAspect = viewW / viewH;
        return Math.abs(shotAspect - viewAspect) / Math.max(shotAspect, viewAspect);
    }

    /**
     * Cursor-overlay point for a view-local coordinate. The cursor is a sibling
     * of the WebView in the same FrameLayout, so overlay = view-local + left/top.
     * MotionEvent dispatch must NOT use this: it takes view-local coords directly.
     */
    static float[] overlayPoint(float vx, float vy, float viewLeft, float viewTop) {
        return new float[]{vx + viewLeft, vy + viewTop};
    }

    /**
     * Clamp a cursor point into the overlay with an optional edge margin. The pointer
     * uses zero to preserve its hotspot. A zero/negative size passes the point
     * through unchanged; the margin never inverts the range on a tiny view.
     */
    static float[] clampPoint(float x, float y, float width, float height, float margin) {
        float cx = x;
        float cy = y;
        if (width > 0f) {
            float lo = Math.min(margin, width / 2f);
            cx = Math.max(lo, Math.min(width - lo, x));
        }
        if (height > 0f) {
            float lo = Math.min(margin, height / 2f);
            cy = Math.max(lo, Math.min(height - lo, y));
        }
        return new float[]{cx, cy};
    }
}
