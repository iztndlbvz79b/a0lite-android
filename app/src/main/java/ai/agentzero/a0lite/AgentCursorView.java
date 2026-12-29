package ai.agentzero.a0lite;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Non-interactive native cursor shown only while the agent acts in the WebView. */
public final class AgentCursorView extends View {
    private static final long GLIDE_MS = 420L;
    private static final long RIPPLE_MS = 380L;
    private static final float POINTER_WIDTH_DP = 20f;
    private static final float POINTER_HEIGHT_DP = 22f;
    private final Path pointer = new Path();
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripple = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private float currentX;
    private float currentY;
    private float fromX;
    private float fromY;
    private float targetX;
    private float targetY;
    private float rippleProgress = 1f;
    private boolean hasPosition;
    private boolean disposed;
    private String action = "";
    private ValueAnimator glide;
    private ValueAnimator pulse;
    // Direction of travel in screen degrees (y down), and how far the tip has turned to it.
    private float heading;
    private float turn;
    private ValueAnimator unturn;
    private final Runnable relax = () -> {
        unturn = ValueAnimator.ofFloat(turn, 0f);
        unturn.setDuration(180L);
        unturn.addUpdateListener(animator -> {
            turn = (Float) animator.getAnimatedValue();
            invalidate();
        });
        unturn.start();
    };

    public AgentCursorView(Context context) {
        this(context, null);
    }

    public AgentCursorView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        // Local origin is the hotspot. Construct the silhouette once, not per MOVE.
        // Rounded, tailless pointer: traced in 260 units = POINTER_HEIGHT_DP.
        float u = dp(POINTER_HEIGHT_DP) / 260f;
        pointer.moveTo(-4 * u, 28 * u);
        pointer.quadTo(-16 * u, -12 * u, 38 * u, -2 * u);
        pointer.lineTo(211 * u, 58 * u);
        pointer.cubicTo(251 * u, 73 * u, 251 * u, 128 * u, 206 * u, 141 * u);
        pointer.lineTo(166 * u, 155 * u);
        pointer.quadTo(146 * u, 163 * u, 141 * u, 185 * u);
        pointer.lineTo(121 * u, 233 * u);
        pointer.cubicTo(106 * u, 263 * u, 56 * u, 263 * u, 44 * u, 223 * u);
        pointer.close();
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeJoin(Paint.Join.ROUND);
        outline.setStrokeWidth(dp(2.4f));
        ripple.setStyle(Paint.Style.STROKE);
        ripple.setStrokeWidth(dp(2));
        chip.setStyle(Paint.Style.FILL);
        label.setTypeface(android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
        label.setTextSize(dp(12));
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(GONE);
    }

    private float dp(float value) {
        return value * density;
    }

    /**
     * Glide to an overlay point from the CURRENT position (retargeting mid-glide is
     * smooth: the new glide starts where the last one left off), or snap when reduced
     * motion is active. Successive task actions reuse this; the cursor stays visible.
     */
    void showAt(float x, float y, String verb) {
        if (disposed) {
            return;
        }
        cancelAnimators();
        float[] clamped = BrowserCoords.clampPoint(x, y, getWidth(), getHeight(), 0f);
        targetX = clamped[0];
        targetY = clamped[1];
        action = verb == null ? "" : verb;
        if (!hasPosition || !Motion.enabled(getContext())) {
            currentX = targetX;
            currentY = targetY;
            hasPosition = true;
        } else {
            fromX = currentX;
            fromY = currentY;
            float dx = targetX - fromX;
            float dy = targetY - fromY;
            boolean far = Math.hypot(dx, dy) > dp(8);
            float startTurn = turn;
            float startHeading = startTurn > 0f ? heading : (float) Math.toDegrees(Math.atan2(dy, dx));
            float swing = far ? shortest((float) Math.toDegrees(Math.atan2(dy, dx)) - startHeading) : 0f;
            glide = ValueAnimator.ofFloat(0f, 1f);
            glide.setDuration(GLIDE_MS);
            glide.setInterpolator(new DecelerateInterpolator(1.4f));
            glide.addUpdateListener(animator -> {
                float fraction = (Float) animator.getAnimatedValue();
                float time = animator.getAnimatedFraction();
                float in = Math.min(1f, time / 0.25f);
                float out = Math.min(1f, (1f - time) / 0.35f);
                heading = startHeading + swing * in;
                turn = Math.min(far ? startTurn + (1f - startTurn) * in : startTurn, out);
                currentX = fromX + (targetX - fromX) * fraction;
                currentY = fromY + (targetY - fromY) * fraction;
                invalidate();
            });
            glide.start();
        }
        Motion.fadeVisibility(this, true);
        invalidate();
    }

    /**
     * Follow a drag path: set the position DIRECTLY on every MOVE, without restarting
     * the 300 ms glide (which would lag the pointer). Any entry glide is superseded on
     * the first tracked point; the label and ripple are left untouched. This is
     * functional tracking, so it runs even when reduced motion disables decoration.
     */
    void trackTo(float x, float y) {
        if (disposed) {
            return;
        }
        if (glide != null) {
            glide.cancel();
            glide = null;
        }
        float[] clamped = BrowserCoords.clampPoint(x, y, getWidth(), getHeight(), 0f);
        targetX = clamped[0];
        targetY = clamped[1];
        face(targetX - currentX, targetY - currentY);
        currentX = targetX;
        currentY = targetY;
        hasPosition = true;
        if (getVisibility() != VISIBLE) {
            Motion.setVisibilityImmediate(this, true);
        }
        invalidate();
    }

    /** Update the action chip without moving the cursor (browser_key at its last position). */
    void setLabel(String verb) {
        if (disposed) {
            return;
        }
        action = verb == null ? "" : verb;
        invalidate();
    }

    /** Whether the cursor already has a position to keep (key label vs first placement). */
    boolean hasPosition() {
        return hasPosition;
    }

    /**
     * Re-show at the LAST position after a screenshot hid the cursor for capture.
     * The caller (BrowserBridge.pixelCopy) only calls this while the task is active.
     */
    void resumeAfterShot() {
        resume();
        if (!disposed && hasPosition) {
            Motion.setVisibilityImmediate(this, true); // no fade-in flicker after each capture
        }
    }

    /**
     * Re-show at the last position after any temporary hide (idle safety net, screenshot
     * capture). A new task action may arrive while the cursor is gone but still positioned.
     */
    void resume() {
        if (disposed || !hasPosition) {
            return;
        }
        Motion.fadeVisibility(this, true);
        invalidate();
    }

    long transitionDuration() {
        return Motion.enabled(getContext()) ? GLIDE_MS : 0L;
    }

    /** A click ripple centered on the element; reduced motion suppresses the pulse. */
    void ripple() {
        if (disposed) {
            return;
        }
        if (pulse != null) {
            pulse.cancel();
            pulse = null;
        }
        if (!Motion.enabled(getContext())) {
            rippleProgress = 1f;
            invalidate();
            return;
        }
        pulse = ValueAnimator.ofFloat(0f, 1f);
        pulse.setDuration(RIPPLE_MS);
        pulse.addUpdateListener(animator -> {
            rippleProgress = (Float) animator.getAnimatedValue();
            invalidate();
        });
        pulse.start();
    }

    void hide() {
        settle();
        cancelAnimators();
        turn = 0f;
        rippleProgress = 1f;
        Motion.fadeVisibility(this, false);
    }

    void hideImmediate() {
        settle();
        cancelAnimators();
        turn = 0f;
        rippleProgress = 1f;
        Motion.setVisibilityImmediate(this, false);
    }

    void dispose() {
        hideImmediate();
        hasPosition = false;
        action = "";
        disposed = true; // no use-after-dispose: every visual entry point becomes a no-op
    }

    /** A hide mid-glide must not strand the pointer between its old and new targets. */
    private void settle() {
        if (glide != null) {
            currentX = targetX;
            currentY = targetY;
        }
    }

    private static float shortest(float degrees) {
        return ((degrees % 360f) + 540f) % 360f - 180f;
    }

    private void face(float dx, float dy) {
        removeCallbacks(relax);
        if (unturn != null) {
            unturn.cancel();
        }
        if (hasPosition && Motion.enabled(getContext()) && Math.hypot(dx, dy) > dp(1)) {
            float to = (float) Math.toDegrees(Math.atan2(dy, dx));
            heading = turn > 0f ? heading + shortest(to - heading) * 0.5f : to;
            turn = 1f;
        }
        postDelayed(relax, 160L);
    }

    private void cancelAnimators() {
        removeCallbacks(relax);
        if (unturn != null) {
            unturn.cancel();
            unturn = null;
        }
        if (glide != null) {
            glide.cancel();
            glide = null;
        }
        if (pulse != null) {
            pulse.cancel();
            pulse = null;
        }
        rippleProgress = 1f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!hasPosition) {
            return;
        }
        int accent = Theme.ACCENT;
        outline.setColor(0xFFFFFFFF);
        fill.setColor(0xFF050508);
        ripple.setColor(accent);
        chip.setColor(Theme.SURFACE);
        label.setColor(Theme.TEXT);
        if (rippleProgress < 1f) {
            ripple.setAlpha((int) (190 * (1f - rippleProgress)));
            canvas.drawCircle(currentX, currentY, dp(14 + 34 * rippleProgress), ripple);
        }
        // Turn the body inward at the edges without moving the tip off its target.
        boolean flipX = currentX + dp(POINTER_WIDTH_DP + 1) > getWidth();
        boolean flipY = currentY + dp(POINTER_HEIGHT_DP + 1) > getHeight();
        if (!action.isEmpty()) {
            float width = label.measureText(action) + dp(18);
            float height = dp(25);
            float left = Math.max(0, Math.min(getWidth() - width, currentX + dp(17)));
            float top = Math.max(0, Math.min(getHeight() - height, currentY - height - dp(17)));
            canvas.drawRoundRect(left, top, left + width, top + height,
                    dp(7), dp(7), chip);
            canvas.drawText(action, left + dp(9), top + dp(17), label);
        }
        canvas.save();
        canvas.translate(currentX, currentY);
        // Point the tip along the direction of travel. The pivot is the tip, so it stays on target.
        // Its resting direction is up-left (mirrored at the edges), the opposite of the body.
        float rest = (float) Math.toDegrees(Math.atan2(flipY ? 120 : -120, flipX ? 110 : -110));
        canvas.rotate(shortest(heading - rest) * turn);
        canvas.scale(flipX ? -1f : 1f, flipY ? -1f : 1f);
        float press = rippleProgress < 0.5f
                ? 1f - 0.22f * (float) Math.sin(2 * Math.PI * rippleProgress) : 1f;
        canvas.scale(press, press);
        canvas.drawPath(pointer, fill);
        canvas.drawPath(pointer, outline);
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return false;
    }

    @Override
    protected void onDetachedFromWindow() {
        dispose();
        super.onDetachedFromWindow();
    }
}
