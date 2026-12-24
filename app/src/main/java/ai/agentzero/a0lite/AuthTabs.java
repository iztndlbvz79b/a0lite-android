package ai.agentzero.a0lite;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;

import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsIntent;

/** Opens authorization pages in the user's browser, never in the app's WebView. */
final class AuthTabs {

    private AuthTabs() {
    }

    /** Uses a Custom Tabs provider when one exists, otherwise the plain external browser. */
    static void open(Activity activity, String url) {
        Uri uri = Uri.parse(url);
        String provider = null;
        try {
            provider = CustomTabsClient.getPackageName(activity, null);
        } catch (RuntimeException ignored) {
            // A broken provider lookup must not prevent sign-in through the external browser.
        }
        if (provider != null && !provider.isEmpty()) {
            try {
                CustomTabsIntent tabs = new CustomTabsIntent.Builder()
                        .setShowTitle(true)
                        .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                        .setUrlBarHidingEnabled(false)
                        .setToolbarColor(Theme.SURFACE)
                        .setColorScheme(Theme.isDark(activity)
                                ? CustomTabsIntent.COLOR_SCHEME_DARK
                                : CustomTabsIntent.COLOR_SCHEME_LIGHT)
                        .build();
                tabs.intent.setPackage(provider);
                tabs.launchUrl(activity, uri);
                return;
            } catch (RuntimeException ignored) {
                // The provider may have disappeared since lookup; retain the ACTION_VIEW fallback.
            }
        }
        activity.startActivity(new Intent(Intent.ACTION_VIEW, uri));
    }
}
