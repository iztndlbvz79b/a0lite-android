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
 * Contrast (WCAG relative luminance, computed by tools/host_tests.py, which pins these):
 *   dark  text F5F3FF on bg 11111B = 16.5:1, on surface 1B1B2A = 14.9:1, on user block = 12.9:1
 *   dark  dim  A5A1B8 on bg = 7.4:1; accent B69CFF 8.2:1; error 7.5:1   (all over 4.5 / 3)
 *   light text 1A1A1A on bg FAFAF8 = 16.7:1; dim 5.5:1; accent 6D28D9 9.0:1; error 6.3:1
 *   borders 353347/FA.. on their backgrounds are 1.2-1.4:1: decorative 1dp outlines (the
 *   card's meaning never rests on them), not text or icons - body text and icons all pass.
 */
public final class Theme {

    // Dark (default) - premium purple design system (docs/ui-style.md).
    // ACCENT (B69CFF) is the light purple used for text, icons and active marks; the
    // deep purple 8B5CF6 is reserved for translucent fills (ACCENT_SOFT) and wells,
    // because 8B5CF6 on the background is 4.4:1 - below the 4.5:1 text/icon target.
    public static int BG = 0xFF11111B;          // the screen
    public static int SURFACE = 0xFF1B1B2A;     // cards, chips, pills, top bar, drawer
    public static int SURFACE_WELL = 0xFF131320; // output well inside a card, code blocks
    public static int USER_BLOCK = 0xFF252538;  // the user's own message bubble (elevated)
    public static int BORDER = 0xFF353347;      // card borders, dividers
    public static int TEXT = 0xFFF5F3FF;        // normal text
    public static int DIM = 0xFFA5A1B8;         // status lines, hints, notes
    public static int ACCENT = 0xFFB69CFF;      // actions, active marks, links (light purple)
    public static int ACCENT_SOFT = 0x2E8B5CF6; // translucent deep-purple fill: selected rows, chips
    public static int ERROR = 0xFFF28B82;       // errors, stop
    public static int LINK = 0xFFB69CFF;        // links, copy affordances
    public static int THINK = 0xFFC4B5FD;       // the model's reasoning
    public static int WARN = 0xFFF9E2AF;        // thinking level, plan, timeouts
    public static int SEND_BG = 0xFF2B2350;     // the circular send button (deep purple well)
    public static int STOP_BG = 0xFF3A1515;     // the same button as STOP (dark red well)

    // Liquid Glass tokens. Text and accent tokens above stay unchanged and contrast-tested;
    // these translucent fills are only for surfaces, never for body text.
    public static int GLASS_SURFACE = 0xD81B1B2A;
    public static int GLASS_SURFACE_STRONG = 0xF21B1B2A;
    public static int GLASS_WELL = 0xC0131320;
    public static int GLASS_USER = 0xD9252538;
    public static int GLASS_BORDER = 0x806A638A;
    public static int GLASS_HIGHLIGHT = 0x24FFFFFF;
    public static int GLASS_EDGE = 0x59FFFFFF;
    public static int GLASS_SCREEN_TOP = 0xB01A1626;
    public static int GLASS_SCREEN_BOTTOM = 0xB00D0D16;

    // Light.
    public static int L_BG = 0xFFFAFAF8;
    public static int L_SURFACE = 0xFFF1F0EE;
    public static int L_SURFACE_WELL = 0xFFE9E7E3;
    public static int L_USER_BLOCK = 0xFFE5E3DF;
    public static int L_BORDER = 0xFFE5E3DF;
    public static int L_TEXT = 0xFF1A1A1A;
    public static int L_DIM = 0xFF5F6672;
    public static int L_ACCENT = 0xFF6D28D9;
    public static int L_ACCENT_SOFT = 0x1F8B5CF6;
    public static int L_ERROR = 0xFFB3261E;
    public static int L_LINK = 0xFF6D28D9;
    public static int L_THINK = 0xFF6D5BB8;
    public static int L_WARN = 0xFF8A6D1A;
    public static int L_SEND_BG = 0xFFE4DBFF;
    public static int L_STOP_BG = 0xFFF6DBD8;
    public static int L_GLASS_SURFACE = 0xD9F1F0EE;
    public static int L_GLASS_SURFACE_STRONG = 0xFFF1F0EE;
    public static int L_GLASS_WELL = 0xCCE9E7E3;
    public static int L_GLASS_USER = 0xFFE5E3DF;
    public static int L_GLASS_BORDER = 0xFFE5E3DF;
    public static int L_GLASS_HIGHLIGHT = 0x80FFFFFF;
    public static int L_GLASS_EDGE = 0x99FFFFFF;
    public static int L_GLASS_SCREEN_TOP = 0xD9FAFAF8;
    public static int L_GLASS_SCREEN_BOTTOM = 0xD9F1F0EE;

    public static final String PREFS = "ui";
    public static final String PREF_THEME = "theme";        // dark | light | system

    // Spacing and corner radii are dp, converted by each view's current display density.
    // Like colors, views read these tokens when built or painted; no view caches them.
    public static final int SPACE_XS = 4;
    public static final int SPACE_S = 8;
    public static final int SPACE_M = 12;
    public static final int SPACE_L = 16;
    public static final int SPACE_XL = 24;

    public static final int RADIUS_CARD = 20;
    public static final int RADIUS_WELL = 16;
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
            BG = 0xFF11111B;
            SURFACE = 0xFF1B1B2A;
            SURFACE_WELL = 0xFF131320;
            USER_BLOCK = 0xFF252538;
            BORDER = 0xFF353347;
            TEXT = 0xFFF5F3FF;
            DIM = 0xFFA5A1B8;
            ACCENT = 0xFFB69CFF;
            ACCENT_SOFT = 0x2E8B5CF6;
            ERROR = 0xFFF28B82;
            LINK = 0xFFB69CFF;
            THINK = 0xFFC4B5FD;
            WARN = 0xFFF9E2AF;
            SEND_BG = 0xFF2B2350;
            STOP_BG = 0xFF3A1515;
            GLASS_SURFACE = 0xD81B1B2A;
            GLASS_SURFACE_STRONG = 0xF21B1B2A;
            GLASS_WELL = 0xC0131320;
            GLASS_USER = 0xD9252538;
            GLASS_BORDER = 0x806A638A;
            GLASS_HIGHLIGHT = 0x24FFFFFF;
            GLASS_EDGE = 0x59FFFFFF;
            GLASS_SCREEN_TOP = 0xB01A1626;
            GLASS_SCREEN_BOTTOM = 0xB00D0D16;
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
