package ai.agentzero.a0lite;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/**
 * The theme tokens (section E): every color the UI uses, defined once, no hard-coded
 * colors in views. Dark is the default; Settings offer Dark, Light and System plus a
 * Dark uses the original navy background; there is no pure-black mode.
 *
 * The constants are refreshed by refresh(Context) before any view reads them (onCreate,
 * and again when the user changes the theme, which then recreates the activity). Views
 * never cache a token across a theme change; they read at paint time.
 *
 * Flat neutral palette (2026-12-25): charcoal or white, one blue for links, no glass shine.
 * tools/host_tests.py checks text contrast.
 */
public final class Theme {

    // Dark (default).
    public static int BG = 0xFF141414;          // the screen
    public static int SURFACE = 0xFF1E1E1E;     // cards, chips, pills, top bar, drawer
    public static int SURFACE_WELL = 0xFF181818; // output well inside a card, code blocks
    public static int USER_BLOCK = 0xFF2A2A2A;  // the user's own message bubble (elevated)
    public static int BORDER = 0xFF303030;      // card borders, dividers
    public static int TEXT = 0xFFEDEDED;        // normal text
    public static int DIM = 0xFFA0A0A0;         // status lines, hints, notes
    public static int ACCENT = 0xFFE4E4E4;      // actions, active marks, links (light purple)
    public static int ACCENT_SOFT = 0x1AFFFFFF; // translucent deep-purple fill: selected rows, chips
    public static int ERROR = 0xFFF28B82;       // errors, stop
    public static int LINK = 0xFF8AB4F8;        // links, copy affordances
    public static int THINK = 0xFFB4B4B4;       // the model's reasoning
    public static int WARN = 0xFFF9E2AF;        // thinking level, plan, timeouts
    public static int SEND_BG = 0xFF333333;     // the circular send button (deep purple well)
    public static int STOP_BG = 0xFF3A1515;     // the same button as STOP (dark red well)

    // Liquid Glass tokens. Text and accent tokens above stay unchanged and contrast-tested;
    // these translucent fills are only for surfaces, never for body text.
    public static int GLASS_SURFACE = 0xFF1E1E1E;
    public static int GLASS_SURFACE_STRONG = 0xFF1E1E1E;
    public static int GLASS_WELL = 0xFF181818;
    public static int GLASS_USER = 0xFF2A2A2A;
    public static int GLASS_BORDER = 0xFF303030;
    public static int GLASS_HIGHLIGHT = 0x00FFFFFF;
    public static int GLASS_EDGE = 0x00FFFFFF;
    public static int GLASS_SCREEN_TOP = 0xFF141414;
    public static int GLASS_SCREEN_BOTTOM = 0xFF141414;

    // Light.
    public static int L_BG = 0xFFFFFFFF;
    public static int L_SURFACE = 0xFFF7F7F7;
    public static int L_SURFACE_WELL = 0xFFF0F0F0;
    public static int L_USER_BLOCK = 0xFFEDEDED;
    public static int L_BORDER = 0xFFE3E3E3;
    public static int L_TEXT = 0xFF1A1A1A;
    public static int L_DIM = 0xFF636363;
    public static int L_ACCENT = 0xFF222222;
    public static int L_ACCENT_SOFT = 0x14000000;
    public static int L_ERROR = 0xFFB3261E;
    public static int L_LINK = 0xFF1A5FD0;
    public static int L_THINK = 0xFF555555;
    public static int L_WARN = 0xFF8A6D1A;
    public static int L_SEND_BG = 0xFFE8E8E8;
    public static int L_STOP_BG = 0xFFF6DBD8;
    public static int L_GLASS_SURFACE = 0xFFF7F7F7;
    public static int L_GLASS_SURFACE_STRONG = 0xFFF7F7F7;
    public static int L_GLASS_WELL = 0xFFF0F0F0;
    public static int L_GLASS_USER = 0xFFEDEDED;
    public static int L_GLASS_BORDER = 0xFFE3E3E3;
    public static int L_GLASS_HIGHLIGHT = 0x00FFFFFF;
    public static int L_GLASS_EDGE = 0x00FFFFFF;
    public static int L_GLASS_SCREEN_TOP = 0xFFFFFFFF;
    public static int L_GLASS_SCREEN_BOTTOM = 0xFFFFFFFF;

    public static final String PREFS = "ui";
    public static final String PREF_THEME = "theme";        // dark | light | system

    // Spacing and corner radii are dp, converted by each view's current display density.
    // Like colors, views read these tokens when built or painted; no view caches them.
    public static final int SPACE_XS = 4;
    public static final int SPACE_S = 8;
    public static final int SPACE_M = 12;
    public static final int SPACE_L = 16;
    public static final int SPACE_XL = 24;

    public static final int RADIUS_CARD = 14;
    public static final int RADIUS_WELL = 10;
    public static final int RADIUS_PILL = 22;

    // Type scale (sp): titles are 16sp bold; body copy defaults to 15sp and follows the
    // chat's font setting where applicable (15/16sp guidance); metadata is 11-12sp.
    public static final int TYPE_TITLE = 16;
    public static final int TYPE_BODY = 15;
    public static final int TYPE_META = 12;
    public static final int TYPE_META_SMALL = 11;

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
        if (isDark(context)) {
            BG = 0xFF141414;
            SURFACE = 0xFF1E1E1E;
            SURFACE_WELL = 0xFF181818;
            USER_BLOCK = 0xFF2A2A2A;
            BORDER = 0xFF303030;
            TEXT = 0xFFEDEDED;
            DIM = 0xFFA0A0A0;
            ACCENT = 0xFFE4E4E4;
            ACCENT_SOFT = 0x1AFFFFFF;
            ERROR = 0xFFF28B82;
            LINK = 0xFF8AB4F8;
            THINK = 0xFFB4B4B4;
            WARN = 0xFFF9E2AF;
            SEND_BG = 0xFF333333;
            STOP_BG = 0xFF3A1515;
            GLASS_SURFACE = 0xFF1E1E1E;
            GLASS_SURFACE_STRONG = 0xFF1E1E1E;
            GLASS_WELL = 0xFF181818;
            GLASS_USER = 0xFF2A2A2A;
            GLASS_BORDER = 0xFF303030;
            GLASS_HIGHLIGHT = 0x00FFFFFF;
            GLASS_EDGE = 0x00FFFFFF;
            GLASS_SCREEN_TOP = 0xFF141414;
            GLASS_SCREEN_BOTTOM = 0xFF141414;
        } else {
            BG = L_BG;
            SURFACE = L_SURFACE;
            SURFACE_WELL = L_SURFACE_WELL;
            USER_BLOCK = L_USER_BLOCK;
            BORDER = L_BORDER;
            TEXT = L_TEXT;
            DIM = L_DIM;
            ACCENT = L_ACCENT;
            ACCENT_SOFT = L_ACCENT_SOFT;
            ERROR = L_ERROR;
            LINK = L_LINK;
            THINK = L_THINK;
            WARN = L_WARN;
            SEND_BG = L_SEND_BG;
            STOP_BG = L_STOP_BG;
            GLASS_SURFACE = L_GLASS_SURFACE;
            GLASS_SURFACE_STRONG = L_GLASS_SURFACE_STRONG;
            GLASS_WELL = L_GLASS_WELL;
            GLASS_USER = L_GLASS_USER;
            GLASS_BORDER = L_GLASS_BORDER;
            GLASS_HIGHLIGHT = L_GLASS_HIGHLIGHT;
            GLASS_EDGE = L_GLASS_EDGE;
            GLASS_SCREEN_TOP = L_GLASS_SCREEN_TOP;
            GLASS_SCREEN_BOTTOM = L_GLASS_SCREEN_BOTTOM;
        }
    }

    /** The window background and bar colors for the activity, from the tokens. */
    public static void applyWindow(Activity activity) {
        refresh(activity);
        activity.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        activity.findViewById(android.R.id.content).setBackgroundColor(BG);
    }
}
