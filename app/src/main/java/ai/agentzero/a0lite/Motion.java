package ai.agentzero.a0lite;

import android.content.Context;
import android.provider.Settings;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * The motion system: durations, easing and the reduced-motion gate, in one place.
 *
 * Motion respects BOTH signals: the system "remove animations" setting
 * (ANIMATOR_DURATION_SCALE == 0) and the in-app Settings > Motion toggle ("reduced").
 * When disabled, every helper here becomes a no-op, so callers need no branches.
 * Durations follow the motion spec: press 100-150ms, small transitions 150-200ms,
 * entrances 250-300ms, the ambient float 3-4s. Easing is decelerate, never linear.
 */
final class Motion {

    static final String PREF_MOTION = "motion"; // "full" (default) | "reduced"
    static final long PRESS = 120;
    static final long SMALL = 180;
    static final long ENTRANCE = 280;
    static final long FLOAT = 3400;

    private static final DecelerateInterpolator EASE = new DecelerateInterpolator(1.4f);
    private static final OvershootInterpolator JELLY = new OvershootInterpolator(1.25f);

    private Motion() {
    }

    /** Whether decorative motion may run: system animations on AND the in-app toggle on "full". */
    static boolean enabled(Context context) {
        if (Settings.Global.getFloat(context.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) {
            return false;
        }
        return !"reduced".equals(context.getSharedPreferences(Theme.PREFS, Context.MODE_PRIVATE)
                .getString(PREF_MOTION, "full"));
    }

    /** A block enters: fades in and slides up a little. No-op when motion is reduced. */
    static void enter(View view, float fromYDp, long ms) {
        if (view == null) {
            return;
        }
        view.animate().cancel();
        if (!enabled(view.getContext())) {
            view.setAlpha(1f);
            view.setTranslationY(0f);
            view.setScaleX(1f);
            view.setScaleY(1f);
            return;
        }
        view.setAlpha(0f);
        view.setTranslationY(dp(view, fromYDp));
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.animate().alpha(1f).translationY(0f).setDuration(ms)
                .setInterpolator(EASE).start();
    }

    /** Press feedback: the view dips slightly. The touch listener must NOT consume the event. */
    static void press(View view, boolean down) {
        float target = down ? 0.95f : 1f;
        if (view == null) {
            return;
        }
        view.animate().cancel();
        if (!enabled(view.getContext())) {
            view.setScaleX(1f);
            view.setScaleY(1f);
            return;
        }
        if (down) {
            view.animate().scaleX(target).scaleY(target).setDuration(PRESS)
                    .setInterpolator(EASE).start();
        } else {
            view.animate().scaleX(1f).scaleY(1f).setDuration(SMALL)
                    .setInterpolator(JELLY).start();
        }
    }

    /** A drag or cancelled gesture ends feedback immediately, without a release bounce. */
    static void cancelPress(View view) {
        if (view == null) return;
        view.animate().cancel();
        view.setScaleX(1f);
        view.setScaleY(1f);
    }

    /** Only compact controls get spring feedback. Content can be clickable for selection or links. */
    static boolean pressTarget(View view) {
        if (!view.isEnabled() || !view.isClickable()
                || view instanceof android.widget.EditText
                || view instanceof android.widget.CompoundButton) return false;
        if (!(view instanceof android.widget.TextView)
                && !(view instanceof android.widget.ImageView)) return false;
        if (view instanceof android.widget.TextView) {
            android.widget.TextView text = (android.widget.TextView) view;
            if (text.isTextSelectable() || text.getMovementMethod() != null) return false;
        }
        return view.getWidth() > 0 && view.getWidth() <= dp(view, 280)
                && view.getHeight() > 0 && view.getHeight() <= dp(view, 64);
    }

    /** Deepest compact control under a point. Web content owns its entire touch subtree. */
    static View clickableAt(View view, float x, float y) {
        if (view == null || view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0f
                || !view.isEnabled() || view instanceof android.webkit.WebView) {
            return null;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                float left = child.getX() - group.getScrollX();
                float top = child.getY() - group.getScrollY();
                if (x >= left && x < left + child.getWidth()
                        && y >= top && y < top + child.getHeight()) {
                    View target = clickableAt(child, x - left, y - top);
                    if (target != null) {
                        return target;
                    }
                }
            }
        }
        if (pressTarget(view)) {
            return view;
        }
        return null;
    }

    private static float dp(View view, float value) {
        return value * view.getResources().getDisplayMetrics().density;
    }
}
