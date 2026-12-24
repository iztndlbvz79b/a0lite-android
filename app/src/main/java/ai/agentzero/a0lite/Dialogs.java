package ai.agentzero.a0lite;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.util.Log;
import android.view.Window;

/**
 * The one factory for the app's AlertDialogs, with two jobs.
 *
 * Every builder in the app comes from here, and every dialog it shows sits on the app's
 * own panel (v0.20.10): the platform's Material dialog background is a near-black square
 * with no border, which made the picker, form and confirm dialogs read as black boxes
 * beside the app's rounded surface cards. The panel is painted from the live Theme
 * tokens (surface fill, 1dp border, card radius, inset from the screen edges) so Dark,
 * Light and dark navy all match.
 *
 * It also carries a debug-build guard for the bug that broke the thinking sheet: an
 * AlertDialog built with both a message and a list renders only the message on many
 * Android versions, so the choices vanish. In debug builds show() logs an error when a
 * dialog carries both, so a regression surfaces in the logcat before it ships.
 */
public final class Dialogs {

    private Dialogs() {
    }

    public static AlertDialog.Builder newBuilder(Context context) {
        return BuildConfig.DEBUG ? new Guarded(context) : new Styled(context);
    }

    /** Paints the app panel behind a dialog: surface fill, 1dp border, card radius,
     *  inset 16dp from the sides and 24dp from the top and bottom (the platform inset). */
    static void style(AlertDialog dialog) {
        if (dialog == null || dialog.getWindow() == null) {
            return;
        }
        Window window = dialog.getWindow();
        Context context = dialog.getContext();
        GradientDrawable panel = Glass.surface(context, Theme.RADIUS_CARD, true);
        int side = Glass.dp(context, Theme.SPACE_L);
        int edge = Glass.dp(context, Theme.SPACE_XL);
        window.setBackgroundDrawable(new InsetDrawable(panel, side, edge, side, edge));
        Glass.windowBlur(window, true);
        Glass.hideScrollbars(window.getDecorView());
        for (int id : new int[]{android.R.id.button1, android.R.id.button2, android.R.id.button3}) {
            android.view.View raw = dialog.findViewById(id);
            if (raw instanceof android.widget.Button) {
                android.widget.Button button = (android.widget.Button) raw;
                button.setBackground(id == android.R.id.button1
                        ? Glass.accent(context, Theme.RADIUS_PILL)
                        : Glass.surface(context, Theme.RADIUS_PILL));
                button.setTextColor(Theme.ACCENT);
                button.setAllCaps(false);
                button.setMinHeight(Glass.dp(context, 48));
                button.setElevation(Glass.dp(context, 2));
            }
        }
    }

    /** A builder whose dialogs get the app panel, whether shown directly or built then shown. */
    private static class Styled extends AlertDialog.Builder {

        Styled(Context context) {
            super(context);
        }

        @Override
        public AlertDialog create() {
            AlertDialog dialog = super.create();
            style(dialog);
            return dialog;
        }

        @Override
        public AlertDialog show() {
            AlertDialog dialog = super.show();
            style(dialog); // after show: the content is installed and nothing overrides it later
            return dialog;
        }
    }

    /** A confirmation with one action; Cancel does nothing. */
    public interface Action {
        void run();
    }

    /** A line of text asked from the user; null when the dialog was left. */
    public interface Answer {
        void run(String value);
    }

    public static void confirm(Context context, String title, String message, String positive, Action action) {
        newBuilder(context)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(positive, (d, w) -> action.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** One EditText field in a dialog: rename, timeouts, tokens. Leaving the dialog
     * (back, tap outside, Cancel) answers null, exactly like Cancel does. */
    public static void prompt(Context context, String title, String initial, Answer answer) {
        final android.widget.EditText field = new android.widget.EditText(context);
        field.setText(initial);
        field.setSelection(field.getText().length());
        field.setSingleLine(true);
        int pad = Glass.dp(context, Theme.SPACE_L);
        int vertical = Glass.dp(context, Theme.SPACE_S);
        GradientDrawable well = Glass.well(context, Theme.RADIUS_WELL);
        field.setBackground(well);
        field.setPadding(pad, vertical, pad, vertical);
        field.setTextColor(Theme.TEXT);
        field.setHintTextColor(Theme.DIM);
        field.setTextSize(Theme.TYPE_BODY);
        android.widget.FrameLayout box = new android.widget.FrameLayout(context);
        box.setPadding(pad, vertical, pad, 0);
        box.addView(field, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        final boolean[] answered = {false};
        android.app.AlertDialog dialog = newBuilder(context)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    answered[0] = true;
                    answer.run(field.getText().toString());
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    answered[0] = true;
                    answer.run(null);
                })
                .show();
        dialog.setOnDismissListener(d -> {
            if (!answered[0]) {
                answer.run(null);
            }
        });
    }

    /** A builder that remembers whether a message and a list were both set. */
    private static final class Guarded extends Styled {
        private boolean hasMessage;
        private boolean hasList;

        Guarded(Context context) {
            super(context);
        }

        @Override
        public AlertDialog show() {
            if (hasMessage && hasList) {
                Log.e("a0lite-dialogs", "Dialog built with a message AND a list: the list will "
                        + "not render. Put the text in the sheet rows or the title instead.");
            }
            return super.show();
        }

        @Override
        public AlertDialog.Builder setMessage(CharSequence message) {
            hasMessage = true;
            return super.setMessage(message);
        }

        @Override
        public AlertDialog.Builder setMessage(int messageId) {
            hasMessage = true;
            return super.setMessage(messageId);
        }

        @Override
        public AlertDialog.Builder setItems(CharSequence[] items, DialogInterface.OnClickListener listener) {
            hasList = true;
            return super.setItems(items, listener);
        }

        @Override
        public AlertDialog.Builder setItems(int itemsId, DialogInterface.OnClickListener listener) {
            hasList = true;
            return super.setItems(itemsId, listener);
        }

        @Override
        public AlertDialog.Builder setSingleChoiceItems(CharSequence[] items, int checkedItem,
                                                        DialogInterface.OnClickListener listener) {
            hasList = true;
            return super.setSingleChoiceItems(items, checkedItem, listener);
        }

        @Override
        public AlertDialog.Builder setMultiChoiceItems(CharSequence[] items, boolean[] checkedItems,
                                                       DialogInterface.OnMultiChoiceClickListener listener) {
            hasList = true;
            return super.setMultiChoiceItems(items, checkedItems, listener);
        }
    }
}
