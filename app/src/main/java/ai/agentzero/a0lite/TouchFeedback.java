package ai.agentzero.a0lite;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/** A short, non-interactive touch halo over the app content. */
final class TouchFeedback extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private float x;
    private float y;
    private float progress = 1f;
    private ValueAnimator animator;

    TouchFeedback(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        setLayerType(View.LAYER_TYPE_HARDWARE, null);
    }

    void pulse(float x, float y) {
        if (animator != null) {
            animator.cancel();
        }
        this.x = x;
        this.y = y;
        progress = 0f;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(420);
        animator.setInterpolator(new OvershootInterpolator(1.15f));
        animator.addUpdateListener(value -> {
            progress = (float) value.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (progress >= 1f) {
            return;
        }
        int color = Theme.ACCENT;
        float fade = Math.max(0f, 1f - progress);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(withAlpha(color, 0.14f * fade));
        canvas.drawCircle(x, y, 12f * density * Math.max(0f, 1f - progress), paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f * density);
        paint.setColor(withAlpha(color, 0.66f * fade));
        float radius = 7f * density + 25f * density * progress;
        canvas.drawCircle(x, y, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    void cancel() {
        if (animator != null) animator.cancel();
        animator = null;
        progress = 1f;
        invalidate();
    }

    private static int withAlpha(int color, float alpha) {
        int a = Math.min(255, Math.max(0, Math.round(255f * alpha)));
        return (color & 0x00ffffff) | (a << 24);
    }
}
