package ai.agentzero.a0lite;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The editable, beginner-friendly FreeLLMAPI (Experimental) guide shown from the provider tab. */
public final class FreeLLMApiGuide {

    private FreeLLMApiGuide() {
    }

    public static void show(Activity activity) {
        show(activity, false, false, 0, false);
    }

    public static void show(Activity activity, boolean endpointSet, boolean tokenSet,
                            int modelCount, boolean testCompleted) {
        Context context = activity;
        int pad = dp(context, 16);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(pad, pad / 2, pad, 0);

        addHeading(context, content, R.string.freellmapi_guide_title);
        addBody(context, content, R.string.freellmapi_guide_intro);
        addBody(context, content, R.string.freellmapi_experimental_note);
        addDiagram(context, content, R.string.freellmapi_guide_diagram);
        addHeading(context, content, R.string.freellmapi_guide_where_title);
        addBody(context, content, R.string.freellmapi_guide_where_text);
        addBody(context, content, R.string.freellmapi_guide_localhost);
        addHeading(context, content, R.string.freellmapi_guide_token_title);
        addBody(context, content, R.string.freellmapi_guide_token_text);
        addHeading(context, content, R.string.freellmapi_guide_models_title);
        addBody(context, content, R.string.freellmapi_guide_models_text);
        addHeading(context, content, R.string.freellmapi_guide_images_title);
        addBody(context, content, R.string.freellmapi_guide_images_text);
        addHeading(context, content, R.string.freellmapi_guide_faq_title);
        addBody(context, content, R.string.freellmapi_guide_faq);
        addHeading(context, content, R.string.freellmapi_guide_checklist_title);
        addCheck(context, content, R.string.freellmapi_guide_check_endpoint, endpointSet);
        addCheck(context, content, R.string.freellmapi_guide_check_token, tokenSet);
        addCheck(context, content, R.string.freellmapi_guide_check_models, modelCount > 0);
        addCheck(context, content, R.string.freellmapi_guide_check_test, testCompleted);

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Dialogs.newBuilder(activity)
                .setTitle(activity.getString(R.string.freellmapi_guide_title))
                .setView(scroll)
                .setPositiveButton(activity.getString(R.string.freellmapi_guide_done), null)
                .show();
    }

    private static void addHeading(Context context, LinearLayout parent, int id) {
        TextView view = text(context, context.getString(id), true);
        view.setTextColor(Theme.ACCENT);
        view.setPadding(0, dp(context, 14), 0, dp(context, 4));
        parent.addView(view);
    }

    private static void addBody(Context context, LinearLayout parent, int id) {
        TextView view = text(context, context.getString(id), false);
        view.setTextColor(Theme.TEXT);
        view.setPadding(0, 0, 0, dp(context, 8));
        parent.addView(view);
    }

    private static void addDiagram(Context context, LinearLayout parent, int id) {
        TextView view = text(context, context.getString(id), false);
        view.setTextColor(Theme.LINK);
        view.setBackgroundColor(Theme.SURFACE_WELL);
        int pad = dp(context, 12);
        view.setPadding(pad, pad, pad, pad);
        view.setContentDescription(context.getString(id));
        parent.addView(view);
    }

    private static void addCheck(Context context, LinearLayout parent, int id, boolean checked) {
        CheckBox box = new CheckBox(context);
        box.setText(context.getString(id));
        box.setChecked(checked);
        box.setEnabled(false);
        box.setTextColor(Theme.TEXT);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(context, 14));
        box.setContentDescription(context.getString(id) + (checked ? ", complete" : ", incomplete"));
        parent.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static TextView text(Context context, String value, boolean heading) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(context, heading ? 15 : 14));
        view.setTypeface(typeface(context), heading ? Typeface.BOLD : Typeface.NORMAL);
        view.setLineSpacing(0, 1.12f);
        view.setTextIsSelectable(true);
        view.setEllipsize(null);
        view.setMaxLines(Integer.MAX_VALUE);
        return view;
    }

    private static Typeface typeface(Context context) {
        String family = context.getSharedPreferences(Theme.PREFS, Context.MODE_PRIVATE)
                .getString("font_family", "sans-serif");
        return Typeface.create(TextUtils.isEmpty(family) ? "sans-serif" : family, Typeface.NORMAL);
    }

    private static float scaledSp(Context context, int base) {
        int index = context.getSharedPreferences(Theme.PREFS, Context.MODE_PRIVATE)
                .getInt("font_size", 1);
        return base + (Math.max(0, Math.min(2, index)) - 1) * 2;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
