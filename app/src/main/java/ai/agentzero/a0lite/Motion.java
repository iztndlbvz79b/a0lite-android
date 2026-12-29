package ai.agentzero.a0lite;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import java.util.WeakHashMap;

/**
 * The motion system: durations, easing and the reduced-motion gate, in one place.
 *
 * Motion respects BOTH signals: the system "remove animations" setting
 * (ANIMATOR_DURATION_SCALE == 0) and the in-app Settings > Motion toggle ("reduced").
 * When disabled, every helper here becomes a no-op, so callers need no branches.
 * Durations follow the motion spec: press 100-150ms, small transitions and entrances
 * 150-300ms, the ambient float 3-4s. Easing is standard decelerate/accelerate-decelerate.
 */
final class Motion {

    static final String PREF_MOTION = "motion"; // "full" (default) | "reduced"
    static final long PRESS = 120;
    static final long SMALL = 180;
    static final long ENTRANCE = 280;
    static final long FLOAT = 3400;

    // Fast start, long soft landing: reads as weight rather than a linear slide.
    static final android.view.animation.Interpolator EASE =
            new android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    private static final OvershootInterpolator JELLY = new OvershootInterpolator(2.6f);
    private static final AccelerateDecelerateInterpolator FOLD_EASE = new AccelerateDecelerateInterpolator();
    private static final WeakHashMap<View, Fold> FOLDS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> FADE_TARGETS = new WeakHashMap<>();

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
        view.setTranslationY(dp(view, fromYDp * 2.5f));
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.animate().alpha(1f).translationY(0f).setDuration(ms)
                .setInterpolator(EASE).start();
    }

    /** A compact send/stop or approval-state change: a quick dip, never a layout change. */
    static void stateChange(final View view) {
        if (view == null) {
            return;
        }
        view.animate().cancel();
        if (!enabled(view.getContext())) {
            view.setAlpha(1f);
            view.setScaleX(1f);
            view.setScaleY(1f);
            return;
        }
        view.setAlpha(.65f);
        view.setScaleX(.6f);
        view.setScaleY(.6f);
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ENTRANCE)
                .setInterpolator(EASE).start();
    }

    /** Set overlay visibility immediately and invalidate any older fade end action. */
    static void setVisibilityImmediate(View view, boolean show) {
        if (view == null) {
            return;
        }
        FADE_TARGETS.put(view, show);
        view.animate().cancel();
        view.setVisibility(show ? View.VISIBLE : View.GONE);
        view.setAlpha(1f);
        view.setScaleX(1f);
        view.setScaleY(1f);
    }

    /** Fade an overlay such as the jump-to-bottom button or drawer scrim in or out. */
    static void fadeVisibility(final View view, final boolean show) {
        if (view == null) {
            return;
        }
        FADE_TARGETS.put(view, show);
        view.animate().cancel();
        if (!enabled(view.getContext())) {
            setVisibilityImmediate(view, show);
            return;
        }
        if (show) {
            if (view.getVisibility() != View.VISIBLE) {
                view.setVisibility(View.VISIBLE);
                view.setAlpha(0f);
                view.setScaleX(.92f);
                view.setScaleY(.92f);
            }
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(SMALL)
                    .setInterpolator(EASE).start();
        } else {
            view.animate().alpha(0f).scaleX(.92f).scaleY(.92f).setDuration(SMALL)
                    .setInterpolator(EASE).withEndAction(() -> {
                        if (Boolean.FALSE.equals(FADE_TARGETS.get(view))) {
                            view.setVisibility(View.GONE);
                            view.setAlpha(1f);
                            view.setScaleX(1f);
                            view.setScaleY(1f);
                        }
                    }).start();
        }
    }

    /** Smoothly fold a wrap-content view by animating its height and alpha. */
    static void fold(final View view, final boolean expand) {
        if (view == null) {
            return;
        }
        Fold previous = FOLDS.get(view);
        if (previous != null && previous.target == expand) {
            return; // repeated streaming paints must not restart the fold
        }
        int from = previous != null ? previous.currentHeight : heightOf(view);
        if (previous != null) {
            previous.cancelled = true;
            previous.animator.cancel();
            FOLDS.remove(view);
        }
        if (!enabled(view.getContext())) {
            setFolded(view, expand);
            return;
        }
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null) {
            setFolded(view, expand);
            return;
        }
        final int to = expand ? measureHeight(view, params) : 0;
        from = Math.max(0, from);
        if (from == to) {
            setFolded(view, expand);
            return;
        }
        view.setVisibility(View.VISIBLE);
        params.height = from;
        view.setLayoutParams(params);
        final ValueAnimator animator = ValueAnimator.ofInt(from, to);
        final Fold fold = new Fold();
        fold.target = expand;
        fold.animator = animator;
        fold.currentHeight = from;
        FOLDS.put(view, fold);
        animator.setDuration(SMALL);
        animator.setInterpolator(FOLD_EASE);
        animator.addUpdateListener(a -> {
            if (fold.cancelled) {
                return;
            }
            fold.currentHeight = (Integer) a.getAnimatedValue();
            params.height = fold.currentHeight;
            view.setLayoutParams(params);
            float fraction = a.getAnimatedFraction();
            view.setAlpha(expand ? Math.max(.01f, fraction) : 1f - fraction);
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (fold.cancelled) {
                    return;
                }
                FOLDS.remove(view);
                setFolded(view, expand);
            }
        });
        animator.start();
    }

    /** Set a fold's final state without animation; also used for replay and reduced motion. */
    static void setFolded(View view, boolean expand) {
        if (view == null) {
            return;
        }
        Fold active = FOLDS.remove(view);
        if (active != null) {
            active.cancelled = true;
            active.animator.cancel();
        }
        view.animate().cancel();
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params != null) {
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            view.setLayoutParams(params);
        }
        view.setVisibility(expand ? View.VISIBLE : View.GONE);
        view.setAlpha(1f);
    }

    static boolean isFolding(View view) {
        Fold active = view == null ? null : FOLDS.get(view);
        return active != null && !active.cancelled;
    }

    private static int heightOf(View view) {
        if (view.getVisibility() != View.VISIBLE) {
            return 0; // a collapsed fold starts at zero, not at its measured full height
        }
        if (view.getHeight() > 0) {
            return view.getHeight();
        }
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params != null && params.height == 0) {
            return 0;
        }
        if (params != null && params.height > 0) {
            return params.height;
        }
        return measureHeight(view, params);
    }

    private static int measureHeight(View view, ViewGroup.LayoutParams params) {
        int width = view.getWidth();
        if (width <= 0 && view.getParent() instanceof View) {
            width = ((View) view.getParent()).getWidth();
        }
        if (width <= 0) {
            width = view.getResources().getDisplayMetrics().widthPixels;
        }
        int oldHeight = params == null ? ViewGroup.LayoutParams.WRAP_CONTENT : params.height;
        int oldVisibility = view.getVisibility();
        if (params != null) {
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        }
        view.setVisibility(View.VISIBLE);
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int height = view.getMeasuredHeight();
        if (params != null) {
            params.height = oldHeight;
            view.setLayoutParams(params);
        }
        view.setVisibility(oldVisibility);
        return Math.max(0, height);
    }

    /** Press feedback: the view dips slightly. The touch listener must NOT consume the event. */
    static void press(View view, boolean down) {
        float target = down ? 0.91f : 1f;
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
            view.animate().scaleX(1f).scaleY(1f).setDuration(ENTRANCE)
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

    private static final class Fold {
        ValueAnimator animator;
        boolean target;
        boolean cancelled;
        int currentHeight;
    }

    private static float dp(View view, float value) {
        return value * view.getResources().getDisplayMetrics().density;
    }
}
