package ai.agentzero.a0lite;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

/**
 * Liquid Glass surfaces without a per-frame blur pipeline.
 *
 * The drawables are translucent on every API level, which is the fallback for phones
 * without window blur. Android 12+ can additionally blur the window behind a surface;
 * scrollable content is never given a render effect, so scrolling stays sharp and cheap.
 */
final class Glass {
    private static final int BLUR_RADIUS = 24;

    private Glass() {
    }

    static boolean blurSupported() {
        return Build.VERSION.SDK_INT >= 31;
    }

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** Lighten the fill without reducing its alpha; the highlight must not become a hole. */
    private static int highlight(int fill) {
        return Color.argb(Color.alpha(fill),
                Math.min(255, Color.red(fill) + 28),
                Math.min(255, Color.green(fill) + 24),
                Math.min(255, Color.blue(fill) + 32));
    }

    /** A subtle dark-purple screen gradient; the alpha lets the window blur show through. */
    static GradientDrawable screen(Context context) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Theme.GLASS_SCREEN_TOP, Theme.GLASS_SCREEN_BOTTOM});
    }

    /** Translucent card/bar/drawer fill with a soft top highlight and border. */
    static GradientDrawable surface(Context context, float radiusDp) {
        return surface(context, radiusDp, false);
    }

    static GradientDrawable surface(Context context, float radiusDp, boolean strong) {
        int fill = strong ? Theme.GLASS_SURFACE_STRONG : Theme.GLASS_SURFACE;
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{highlight(fill), fill, fill});
        drawable.setGradientType(GradientDrawable.LINEAR_GRADIENT);
        drawable.setCornerRadius(dp(context, radiusDp));
        drawable.setStroke(Math.max(1, dp(context, 1)), strong ? Theme.GLASS_EDGE : Theme.GLASS_BORDER);
        return drawable;
    }

    /** A darker, quieter well for code, output and form fields. */
    static GradientDrawable well(Context context, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(Theme.GLASS_WELL);
        drawable.setCornerRadius(dp(context, radiusDp));
        drawable.setStroke(Math.max(1, dp(context, 1)), Theme.GLASS_BORDER);
        return drawable;
    }

    /** Accent-tinted pill/button fill, still translucent rather than a flat opaque button. */
    static GradientDrawable accent(Context context, float radiusDp) {
        int base = Theme.ACCENT_SOFT;
        int fill = Color.argb(Theme.isDark(context) ? 0xB0 : 0xFF,
                Color.red(base), Color.green(base), Color.blue(base));
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{highlight(fill), fill, fill});
        drawable.setGradientType(GradientDrawable.LINEAR_GRADIENT);
        drawable.setCornerRadius(dp(context, radiusDp));
        drawable.setStroke(Math.max(1, dp(context, 1)), Theme.GLASS_EDGE);
        return drawable;
    }

    /** The user's message bubble, distinct from assistant cards but still glassy. */
    static GradientDrawable user(Context context, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{highlight(Theme.GLASS_USER), Theme.GLASS_USER, Theme.GLASS_USER});
        drawable.setGradientType(GradientDrawable.LINEAR_GRADIENT);
        drawable.setCornerRadius(dp(context, radiusDp));
        drawable.setStroke(Math.max(1, dp(context, 1)), Theme.GLASS_BORDER);
        return drawable;
    }

    /** A translucent tinted chip using an existing semantic color. */
    static GradientDrawable tint(Context context, int color, float radiusDp) {
        int alpha = Theme.isDark(context) ? 0x38 : 0x26;
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)));
        drawable.setCornerRadius(dp(context, radiusDp));
        drawable.setStroke(Math.max(1, dp(context, 1)), Theme.GLASS_BORDER);
        return drawable;
    }

    /** Apply a glass surface and the pre-31 elevation/shadow fallback. */
    static void apply(View view, Context context, float radiusDp, boolean strong) {
        if (view == null) {
            return;
        }
        view.setBackground(surface(context, radiusDp, strong));
        view.setClipToOutline(true);
        if (Build.VERSION.SDK_INT >= 21) {
            view.setElevation(dp(context, strong ? 4 : 2));
        }
    }

    /** A translucent circular send/stop button with a soft edge and elevation fallback. */
    static GradientDrawable button(Context context, boolean stop) {
        int base = stop ? Theme.STOP_BG : Theme.SEND_BG;
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(Color.argb(Theme.isDark(context) ? 0xD9 : 0xFF,
                Color.red(base), Color.green(base), Color.blue(base)));
        drawable.setStroke(Math.max(1, dp(context, 1)), Theme.GLASS_BORDER);
        return drawable;
    }

    /**
     * Android 12+ window blur. This blurs the window behind the content, not the text or
     * scrolling views themselves. Any unsupported/device-specific failure leaves the
     * translucent drawable fallback intact.
     */
    static void windowBlur(Window window, boolean behind) {
        if (window == null || !blurSupported()) {
            return;
        }
        try {
            window.setBackgroundBlurRadius(BLUR_RADIUS);
            if (behind) {
                try {
                    // Not public in every compile SDK; use it when the device exposes it.
                    Window.class.getMethod("setBlurBehindRadius", int.class)
                            .invoke(window, BLUR_RADIUS);
                } catch (Throwable ignored) {
                    // Background blur and the translucent fallback still work.
                }
            }
        } catch (Throwable ignored) {
            // Some Android 12+ devices expose the API but do not implement backdrop blur.
        }
    }

    /** Hide both scrollbar axes on a view tree without disabling any scrolling behavior. */
    static void hideScrollbars(View root) {
        if (root == null) {
            return;
        }
        root.setVerticalScrollBarEnabled(false);
        root.setHorizontalScrollBarEnabled(false);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                hideScrollbars(group.getChildAt(i));
            }
        }
    }
}
