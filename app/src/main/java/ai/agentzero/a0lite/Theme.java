package ai.agentzero.a0lite;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/**
 * The theme tokens (section E): every color the UI uses, defined once, no hard-coded
 * colors in views. Dark is the default; Settings offer Dark, Light and System plus a
 * "Pure black" switch for dark (#000000, OLED).
 *
 * The constants are refreshed by refresh(Context) before any view reads them (onCreate,
 * and again when the user changes the theme, which then recreates the activity). Views
 * never cache a token across a theme change; they read at paint time.
 *
 * Contrast (WCAG relative luminance, computed by tools/host_tests.py, which pins these):
 *   dark  text E6E6E6 on bg 15171E = 14.3:1, on surface 1D2029 = 13.0:1, on user block = 11.5:1
 *   dark  dim 9AA0AE on bg = 6.8:1; accent 11.7:1; error 7.5:1; link 8.5:1   (all over 4.5 / 3)
 *   light text 1A1A1A on bg FAFAF8 = 16.7:1; dim 5.5:1; accent 5.2:1; error 6.3:1; link 6.0:1
 *   borders 2E3340/FA.. on their backgrounds are 1.2-1.4:1: decorative 1dp outlines (the
 *   card's meaning never rests on them), not text or icons - body text and icons all pass.
 */
public final class Theme {

    // Dark (default) - docs/ui-style.md, section E of the rebuild spec.
    public static int BG = 0xFF15171E;          // the screen
    public static int SURFACE = 0xFF1D2029;     // cards, chips, pills, top bar, drawer
    public static int SURFACE_WELL = 0xFF161B24; // output well inside a card, code blocks
    public static int USER_BLOCK = 0xFF262A36;  // the user's own message bubble
    public static int BORDER = 0xFF2E3340;      // card borders, dividers
    public static int TEXT = 0xFFE6E6E6;        // normal text
    public static int DIM = 0xFF9AA0AE;         // status lines, hints, notes
    public static int ACCENT = 0xFF8FE3A0;      // actions, send, active marks
    public static int ERROR = 0xFFF28B82;       // errors, stop
    public static int LINK = 0xFF8AB4F8;        // links, copy affordances
    public static int THINK = 0xFFC4B5FD;       // the model's reasoning
    public static int WARN = 0xFFF9E2AF;        // thinking level, plan, timeouts
    public static int SEND_BG = 0xFF12331F;     // the circular send button (dark green well)
    public static int STOP_BG = 0xFF3A1515;     // the same button as STOP (dark red well)

    // Light.
    public static int L_BG = 0xFFFAFAF8;
    public static int L_SURFACE = 0xFFF1F0EE;
    public static int L_SURFACE_WELL = 0xFFE9E7E3;
    public static int L_USER_BLOCK = 0xFFE5E3DF;
    public static int L_BORDER = 0xFFE5E3DF;
    public static int L_TEXT = 0xFF1A1A1A;
    public static int L_DIM = 0xFF5F6672;
    public static int L_ACCENT = 0xFF1E7A38;
    public static int L_ERROR = 0xFFB3261E;
    public static int L_LINK = 0xFF1A5FB8;
    public static int L_THINK = 0xFF6D5BB8;
    public static int L_WARN = 0xFF8A6D1A;
    public static int L_SEND_BG = 0xFFD7EADD;
    public static int L_STOP_BG = 0xFFF6DBD8;

    public static final String PREFS = "ui";
    public static final String PREF_THEME = "theme";        // dark | light | system
    public static final String PREF_PURE_BLACK = "pure_black";

    private Theme() {
    }

    /** True when the views should paint dark: the setting, or the system for "system". */
    public static boolean isDark(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String mode = prefs.getString(PREF_THEME, "dark");
        if ("light".equals(mode)) {
            return false;
        }
        if ("system".equals(mode)) {
            int night = context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK;
            return night != Configuration.UI_MODE_NIGHT_NO;
        }
        return true; // dark is the default
    }

    /** Loads the tokens for the current setting. Call before views are built or rebuilt. */
    public static void refresh(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean pure = prefs.getBoolean(PREF_PURE_BLACK, false);
        if (isDark(context)) {
            BG = pure ? 0xFF000000 : 0xFF15171E;
            SURFACE = 0xFF1D2029;
            SURFACE_WELL = 0xFF161B24;
            USER_BLOCK = 0xFF262A36;
            BORDER = 0xFF2E3340;
            TEXT = 0xFFE6E6E6;
            DIM = 0xFF9AA0AE;
            ACCENT = 0xFF8FE3A0;
            ERROR = 0xFFF28B82;
            LINK = 0xFF8AB4F8;
            THINK = 0xFFC4B5FD;
            WARN = 0xFFF9E2AF;
            SEND_BG = 0xFF12331F;
            STOP_BG = 0xFF3A1515;
        } else {
            BG = L_BG;
            SURFACE = L_SURFACE;
            SURFACE_WELL = L_SURFACE_WELL;
            USER_BLOCK = L_USER_BLOCK;
            BORDER = L_BORDER;
            TEXT = L_TEXT;
            DIM = L_DIM;
            ACCENT = L_ACCENT;
            ERROR = L_ERROR;
            LINK = L_LINK;
            THINK = L_THINK;
            WARN = L_WARN;
            SEND_BG = L_SEND_BG;
            STOP_BG = L_STOP_BG;
        }
    }

    /** The window background and bar colors for the activity, from the tokens. */
    public static void applyWindow(Activity activity) {
        refresh(activity);
        activity.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        activity.findViewById(android.R.id.content).setBackgroundColor(BG);
    }
}
