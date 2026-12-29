package ai.agentzero.a0lite;

import android.app.Activity;
import android.content.res.Configuration;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Resize existing views so rotation preserves drafts, open forms and the running session. */
final class WideLayout {
    private final Activity activity;
    private boolean wide;
    private Runnable resizeForm;

    WideLayout(Activity activity) {
        this.activity = activity;
    }

    boolean isWide() { return wide; }

    private int dp(int value) { return Glass.dp(activity, value); }

    boolean update(Configuration config) {
        boolean next = config.orientation == Configuration.ORIENTATION_LANDSCAPE
                && config.screenWidthDp >= 520 && config.fontScale <= 1.4f;
        if (wide == next) return false;
        wide = next;
        chat();
        drawer();
        connectors();
        if (resizeForm != null) resizeForm.run();
        return true;
    }

    void bindConnectorForm(android.app.AlertDialog dialog, LinearLayout fields) {
        resizeForm = () -> {
            int width = wide ? Math.min(dp(720), activity.getResources().getDisplayMetrics().widthPixels)
                    : ViewGroup.LayoutParams.WRAP_CONTENT;
            dialog.getWindow().setLayout(width, WRAP_CONTENT);
            fields.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            for (int n = 0; n < fields.getChildCount(); n++) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(wide ? 0 : MATCH_PARENT,
                        WRAP_CONTENT, wide ? 1 : 0);
                if (wide && n > 0) params.setMarginStart(dp(16));
                fields.getChildAt(n).setLayoutParams(params);
            }
        };
        dialog.setOnDismissListener(d -> resizeForm = null);
        resizeForm.run();
    }

    private void chat() {
        LinearLayout bar = activity.findViewById(R.id.top_bar);
        LinearLayout.LayoutParams top = (LinearLayout.LayoutParams) bar.getLayoutParams();
        top.height = dp(wide ? 48 : 56);
        top.topMargin = top.bottomMargin = dp(wide ? 4 : 8);
        bar.setLayoutParams(top);
        LinearLayout modes = activity.findViewById(R.id.chat_modes);
        View pill = activity.findViewById(R.id.input_pill);
        LinearLayout base = (LinearLayout) pill.getParent();
        ((ViewGroup) modes.getParent()).removeView(modes);
        LinearLayout parent = wide ? bar : base;
        int position = wide ? bar.indexOfChild(activity.findViewById(R.id.new_chat)) : base.indexOfChild(pill);
        parent.addView(modes, position, new LinearLayout.LayoutParams(wide ? WRAP_CONTENT : MATCH_PARENT, WRAP_CONTENT));
        modes.setPadding(dp(wide ? 4 : 12), wide ? 0 : dp(2), dp(wide ? 4 : 12), 0);
        TextView status = activity.findViewById(R.id.work_indicator);
        status.setLayoutParams(new LinearLayout.LayoutParams(wide ? WRAP_CONTENT : 0, WRAP_CONTENT, wide ? 0 : 1));
        status.setMaxWidth(wide ? dp(96) : Integer.MAX_VALUE);
        status.setPaddingRelative(wide ? dp(6) : 0, 0, 0, 0);
        for (int id : new int[]{R.id.chip_thinking, R.id.chip_mode}) {
            TextView chip = activity.findViewById(id);
            chip.setMaxWidth(wide ? dp(108) : Integer.MAX_VALUE);
            chip.setSingleLine();
            chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        LinearLayout.LayoutParams composer = (LinearLayout.LayoutParams) pill.getLayoutParams();
        composer.topMargin = dp(wide ? 2 : 6);
        composer.bottomMargin = dp(wide ? 4 : 10);
        pill.setLayoutParams(composer);
        TextView input = activity.findViewById(R.id.input);
        input.setMaxLines(wide ? 2 : 5);
        input.setImeOptions(wide ? android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI : 0);
        View logo = activity.findViewById(R.id.empty_logo);
        int size = dp(wide ? 72 : 128);
        logo.setLayoutParams(new LinearLayout.LayoutParams(size, size));
    }

    private void drawer() {
        LinearLayout panel = activity.findViewById(R.id.drawer);
        ViewGroup.LayoutParams size = panel.getLayoutParams();
        size.width = dp(wide ? 436 : 280);
        panel.setLayoutParams(size);
        panel.animate().cancel();
        panel.setTranslationX(activity.findViewById(R.id.drawer_scrim).getVisibility() == View.VISIBLE
                ? 0 : -size.width - dp(32));
        ScrollView rail = activity.findViewById(R.id.drawer_shortcuts);
        ViewGroup history = activity.findViewById(R.id.drawer_scroll_body);
        View nav = activity.findViewById(R.id.drawer_nav);
        ((ViewGroup) nav.getParent()).removeView(nav);
        rail.setVisibility(wide ? View.VISIBLE : View.GONE);
        (wide ? rail : history).addView(nav, MATCH_PARENT, WRAP_CONTENT);
    }

    private void connectors() {
        LinearLayout content = activity.findViewById(R.id.connector_content);
        content.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        content.setPadding(0, dp(wide ? 8 : 16), 0, dp(wide ? 8 : 16));
        View list = activity.findViewById(R.id.connector_list);
        View actions = activity.findViewById(R.id.connector_actions);
        list.setLayoutParams(new LinearLayout.LayoutParams(wide ? 0 : MATCH_PARENT, WRAP_CONTENT, wide ? 1.15f : 0));
        LinearLayout.LayoutParams buttons = new LinearLayout.LayoutParams(wide ? 0 : MATCH_PARENT,
                WRAP_CONTENT, wide ? 1 : 0);
        buttons.setMarginStart(wide ? dp(24) : 0);
        actions.setLayoutParams(buttons);
        LinearLayout page = activity.findViewById(R.id.page_library);
        LinearLayout header = activity.findViewById(R.id.library_header);
        View search = activity.findViewById(R.id.library_search);
        boolean focused = search.hasFocus();
        ((ViewGroup) search.getParent()).removeView(search);
        LinearLayout.LayoutParams field = new LinearLayout.LayoutParams(wide ? 0 : MATCH_PARENT,
                dp(wide ? 40 : 44), wide ? 1 : 0);
        field.setMargins(dp(wide ? 16 : 4), wide ? 0 : dp(8), dp(4), wide ? 0 : dp(4));
        if (wide) header.addView(search, field);
        else page.addView(search, 2, field);
        if (focused) search.requestFocus();
    }
}
