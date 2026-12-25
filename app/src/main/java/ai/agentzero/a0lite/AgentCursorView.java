package ai.agentzero.a0lite;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Non-interactive native cursor shown only while the agent acts in the WebView. */
public final class AgentCursorView extends View {
    private static final long GLIDE_MS = 300L;
    private static final long RIPPLE_MS = 380L;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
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
    private String action = "";
    private ValueAnimator glide;
    private ValueAnimator pulse;

    public AgentCursorView(Context context) {
        this(context, null);
    }

    public AgentCursorView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(dp(2));
        dot.setStyle(Paint.Style.FILL);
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

    /** Glide to a WebView-local point, or snap when reduced motion is active. */
    void showAt(float x, float y, String verb) {
        cancelAnimators();
        targetX = x;
        targetY = y;
        if (getWidth() > 0) {
            targetX = Math.max(dp(16), Math.min(getWidth() - dp(16), targetX));
        }
        if (getHeight() > 0) {
            targetY = Math.max(dp(16), Math.min(getHeight() - dp(16), targetY));
        }
        action = verb == null ? "" : verb;
        if (!hasPosition || !Motion.enabled(getContext())) {
            currentX = targetX;
            currentY = targetY;
            hasPosition = true;
        } else {
            fromX = currentX;
            fromY = currentY;
            glide = ValueAnimator.ofFloat(0f, 1f);
            glide.setDuration(GLIDE_MS);
            glide.setInterpolator(new DecelerateInterpolator(1.4f));
            glide.addUpdateListener(animator -> {
                float fraction = (Float) animator.getAnimatedValue();
                currentX = fromX + (targetX - fromX) * fraction;
                currentY = fromY + (targetY - fromY) * fraction;
                invalidate();
            });
            glide.start();
        }
        Motion.fadeVisibility(this, true);
        invalidate();
    }

    long transitionDuration() {
        return Motion.enabled(getContext()) ? GLIDE_MS : 0L;
    }

    /** A click ripple centered on the element; reduced motion suppresses the pulse. */
    void ripple() {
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
        cancelAnimators();
        rippleProgress = 1f;
        Motion.fadeVisibility(this, false);
    }

    void hideImmediate() {
        cancelAnimators();
        rippleProgress = 1f;
        Motion.setVisibilityImmediate(this, false);
    }

    void dispose() {
        hideImmediate();
        hasPosition = false;
    }

    private void cancelAnimators() {
        if (glide != null) {
            glide.cancel();
            glide = null;
        }
        if (pulse != null) {
            pulse.cancel();
            pulse = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!hasPosition) {
            return;
        }
        int accent = Theme.ACCENT;
        ring.setColor(accent);
        dot.setColor(accent);
        ripple.setColor(accent);
        chip.setColor(Theme.SURFACE);
        label.setColor(Theme.TEXT);
        if (rippleProgress < 1f) {
            ripple.setAlpha((int) (190 * (1f - rippleProgress)));
            canvas.drawCircle(currentX, currentY, dp(14 + 34 * rippleProgress), ripple);
        }
        canvas.drawCircle(currentX, currentY, dp(12), ring);
        canvas.drawCircle(currentX, currentY, dp(4), dot);
        if (!action.isEmpty()) {
            float width = label.measureText(action) + dp(18);
            float height = dp(25);
            float left = Math.max(0, Math.min(getWidth() - width, currentX + dp(17)));
            float top = Math.max(0, Math.min(getHeight() - height, currentY - height - dp(17)));
            canvas.drawRoundRect(new RectF(left, top, left + width, top + height),
                    dp(7), dp(7), chip);
            canvas.drawText(action, left + dp(9), top + dp(17), label);
        }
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
