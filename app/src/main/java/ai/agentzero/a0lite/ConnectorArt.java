package ai.agentzero.a0lite;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.view.View;

/** Local illustration for the connector setup screen. No service icons are fetched. */
final class ConnectorArt extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final PixelCat cat = new PixelCat(false);
    private final Path wires = new Path();
    private final Drawable[] icons = new Drawable[4];
    private ValueAnimator entrance;
    private float progress = 1f;

    ConnectorArt(Context context) {
        super(context);
        int[] ids = {R.drawable.connector_github, R.drawable.connector_slack,
                R.drawable.connector_figma, R.drawable.connector_gitlab};
        for (int i = 0; i < ids.length; i++) {
            icons[i] = context.getDrawable(ids[i]).mutate();
            icons[i].setBounds(-60, -60, 60, 60);
        }
        wires.moveTo(27, 26);
        wires.cubicTo(82, 26, 56, 66, 110, 66);
        wires.moveTo(46, 108);
        wires.cubicTo(89, 108, 65, 74, 110, 74);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (entrance != null) entrance.cancel();
        progress = 1f;
        if (visible && Motion.enabled(getContext())) {
            entrance = ValueAnimator.ofFloat(0f, 1f);
            entrance.setDuration(760);
            entrance.setInterpolator(new android.view.animation.LinearInterpolator());
            entrance.addUpdateListener(frame -> {
                progress = (float) frame.getAnimatedValue();
                invalidate();
            });
            entrance.start();
        }
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        if (entrance != null) entrance.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        float scale = Math.min(getWidth() / 288f, getHeight() / 140f);
        canvas.save();
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(scale, scale);
        canvas.translate(-144, -70);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setColor(Theme.BORDER);
        canvas.drawPath(wires, paint);
        canvas.save();
        canvas.scale(-1, -1, 144, 70);
        canvas.drawPath(wires, paint);
        canvas.restore();
        tile(canvas, 27, 26, -9, 0);
        tile(canvas, 46, 108, 7, 1);
        tile(canvas, 242, 32, 8, 2);
        tile(canvas, 261, 114, -8, 3);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.SURFACE);
        canvas.drawCircle(144, 70, 47, paint);
        paint.setColor(Theme.BORDER);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawCircle(144, 70, 47, paint);
        canvas.restore();
        int r = Math.round(31 * scale);
        int x = getWidth() / 2, y = getHeight() / 2;
        cat.setBounds(x - r, y - r, x + r, y + r);
        cat.draw(canvas);
    }

    private void tile(Canvas canvas, int x, int y, int angle, int index) {
        canvas.save();
        // Stagger the tiles as they spring out along the wires, then stop drawing.
        float t = Math.min(1f, Math.max(0f, progress * 1.55f - index * .17f));
        float u = t - 1f;
        float spring = 1f + u * u * (2.35f * u + 1.35f);
        canvas.translate(144 + (x - 144) * spring, 70 + (y - 70) * spring);
        canvas.scale(spring, spring);
        canvas.rotate(angle * spring);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.SURFACE);
        canvas.drawRoundRect(-20, -20, 20, 20, 12, 12, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Theme.BORDER);
        canvas.drawRoundRect(-20, -20, 20, 20, 12, 12, paint);
        canvas.scale(0.25f, 0.25f);
        icons[index].draw(canvas);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
    }
}
