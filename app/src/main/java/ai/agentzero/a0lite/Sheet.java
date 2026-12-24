package ai.agentzero.a0lite;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The compact bottom sheet the thinking-level and Build/Plan chips open.
 *
 * Rows are about 48dp, the current one carries a check icon and a "selected" content
 * description for TalkBack, the cost warning is a one-line dim note at the bottom, and
 * Cancel or tapping outside closes without changes. Colors are the palette constants of
 * MainActivity (theme tokens once section E lands).
 *
 * The model (rows, note, current) is a plain static structure so the host tests can pin
 * that the thinking sheet has 5 rows and the mode sheet 2 without an Android device.
 */
public class Sheet {

    /** dp to px, from the context's density (MainActivity.dip is an instance helper). */
    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /**
     * Builds and shows the sheet; picks reports the chosen row id. Cancel, back and
     * tapping outside dismiss with no call to picks.
     */
    public static Dialog show(Context context, SheetModel.Model model, String currentId,
                              DialogInterface.OnClickListener picks) {
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable panel = Glass.surface(context, Theme.RADIUS_CARD, true);
        root.setBackground(panel);
        root.setClipToOutline(true);
        root.setElevation(dp(context, 4));
        int side = dp(context, Theme.SPACE_S);
        root.setPadding(side, dp(context, Theme.SPACE_XS), side, dp(context, Theme.SPACE_XS));

        TextView title = new TextView(context);
        title.setText(model.title);
        title.setTextSize(Theme.TYPE_TITLE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Theme.DIM);
        title.setMinHeight(dp(context, 40));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(context, Theme.SPACE_M), dp(context, Theme.SPACE_S),
                dp(context, Theme.SPACE_M), dp(context, Theme.SPACE_XS));
        root.addView(title);

        // the rows scroll (v0.20.12): the Font and theme sheet carries 7 rows, which is
        // taller than a short screen and used to cut off its bottom rows with no way to reach them
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        MaxScrollView scroll = new MaxScrollView(context,
                Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.75f));
        scroll.addView(body, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Dialog[] holder = new Dialog[1];
        int current = model.indexOf(model.currentId);
        for (int i = 0; i < model.rows.length; i++) {
            final SheetModel.Row row = model.rows[i];
            final boolean isCurrent = i == current;
            LinearLayout line = new LinearLayout(context);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setMinimumHeight(dp(context, 48)); // the tap target
            line.setPadding(dp(context, Theme.SPACE_M), 0, dp(context, Theme.SPACE_M), 0);
            GradientDrawable ripple = isCurrent ? Glass.accent(context, Theme.RADIUS_WELL)
                    : Glass.surface(context, Theme.RADIUS_WELL);
            line.setBackground(ripple);
            line.setElevation(dp(context, 1));

            LinearLayout text = new LinearLayout(context);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setPadding(0, dp(context, Theme.SPACE_S), 0, dp(context, Theme.SPACE_S));
            TextView label = new TextView(context);
            label.setText(row.label);
            label.setTextSize(Theme.TYPE_BODY);
            label.setTextColor(Theme.TEXT);
            label.setSingleLine(true);
            text.addView(label);
            TextView sub = new TextView(context);
            sub.setText(row.sublabel);
            sub.setTextSize(Theme.TYPE_META_SMALL);
            sub.setTextColor(Theme.DIM);
            sub.setMaxLines(2);
            sub.setPadding(0, dp(context, 1), 0, 0);
            text.addView(sub);
            LinearLayout.LayoutParams textSpan = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            line.addView(text, textSpan);

            ImageView check = new ImageView(context);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(Theme.ACCENT);
            check.setContentDescription(row.label + " selected");
            check.setVisibility(isCurrent ? View.VISIBLE : View.GONE);
            LinearLayout.LayoutParams checkSize = new LinearLayout.LayoutParams(
                    dp(context, Theme.SPACE_XL), dp(context, Theme.SPACE_XL));
            line.addView(check, checkSize);

            // TalkBack reads the state with the row: "High, selected" on the current one.
            line.setContentDescription(row.label + (isCurrent ? ", selected" : ""));
            line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            line.setOnClickListener(v -> {
                holder[0].dismiss();
                picks.onClick(holder[0], model.indexOf(row.id));
            });
            LinearLayout.LayoutParams rowSpan = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowSpan.topMargin = dp(context, Theme.SPACE_S);
            body.addView(line, rowSpan);
        }

        for (String note : model.notes) {
            TextView dim = new TextView(context);
            dim.setText(note);
            dim.setTextSize(Theme.TYPE_META_SMALL);
            dim.setTextColor(Theme.DIM);
            dim.setPadding(dp(context, Theme.SPACE_M), dp(context, Theme.SPACE_XS),
                    dp(context, Theme.SPACE_M), dp(context, Theme.SPACE_XS));
            body.addView(dim);
        }

        TextView cancel = new TextView(context);
        cancel.setText("Cancel");
        cancel.setTextSize(13);
        cancel.setTextColor(Theme.DIM);
        cancel.setGravity(Gravity.CENTER);
        cancel.setMinHeight(dp(context, 48));
        cancel.setPadding(dp(context, Theme.SPACE_M), 0, dp(context, Theme.SPACE_M), 0);
        cancel.setContentDescription("Cancel, closes without changes");
        cancel.setBackground(Glass.surface(context, Theme.RADIUS_PILL));
        cancel.setElevation(dp(context, 2));
        cancel.setOnClickListener(v -> holder[0].dismiss());
        body.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new GradientDrawable() {{
                setColor(Color.TRANSPARENT);
            }});
            Glass.windowBlur(window, true);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.setWindowAnimations(android.R.style.Animation_InputMethod); // subtle slide-up
            // once the root is attached to the dialog window, its params are the window's
            // FrameLayout.LayoutParams - never assume the LinearLayout kind here (crashed
            // on device, issue #17): accept any MarginLayoutParams, else make fresh ones
            ViewGroup.LayoutParams lp = root.getLayoutParams();
            ViewGroup.MarginLayoutParams pad = lp instanceof ViewGroup.MarginLayoutParams
                    ? (ViewGroup.MarginLayoutParams) lp
                    : new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            pad.setMargins(dp(context, Theme.SPACE_S), 0,
                    dp(context, Theme.SPACE_S), dp(context, Theme.SPACE_S));
            root.setLayoutParams(pad);
        }
        dialog.setCanceledOnTouchOutside(true); // outside closes without changes
        dialog.setOnCancelListener(d -> { /* no pick: nothing saved */ });
        holder[0] = dialog;
        Glass.hideScrollbars(root);
        dialog.show();
        if (dialog.getWindow() != null) {
            Glass.hideScrollbars(dialog.getWindow().getDecorView());
        }
        return dialog;
    }

    /** A ScrollView that never grows taller than maxHeight: short sheets stay wrap-content,
     *  tall ones scroll inside the panel instead of running off the screen. */
    private static final class MaxScrollView extends android.widget.ScrollView {
        private final int maxHeight;

        MaxScrollView(Context context, int maxHeight) {
            super(context);
            this.maxHeight = maxHeight;
            setVerticalScrollBarEnabled(false);
            setHorizontalScrollBarEnabled(false);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
        }
    }
}
