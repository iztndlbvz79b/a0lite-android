package ai.agentzero.a0lite;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.util.Log;

/**
 * The one factory for the app's AlertDialogs, with a debug-build guard for the bug that
 * broke the thinking sheet: an AlertDialog built with both a message and a list renders
 * only the message on many Android versions, so the choices vanish.
 *
 * Every builder in the app comes from here; in debug builds, show() logs an error when a
 * dialog carries both, so a regression surfaces in the logcat before it ships. In release
 * builds this is a plain newBuilder pass-through.
 */
public final class Dialogs {

    private Dialogs() {
    }

    public static AlertDialog.Builder newBuilder(Context context) {
        return BuildConfig.DEBUG ? new Guarded(context) : new AlertDialog.Builder(context);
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
        int pad = (int) (16 * context.getResources().getDisplayMetrics().density);
        field.setPadding(pad, pad / 2, pad, pad / 2);
        final boolean[] answered = {false};
        android.app.AlertDialog dialog = newBuilder(context)
                .setTitle(title)
                .setView(field)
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
    private static final class Guarded extends AlertDialog.Builder {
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
