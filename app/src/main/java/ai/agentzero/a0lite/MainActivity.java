package ai.agentzero.a0lite;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.method.ScrollingMovementMethod;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

public class MainActivity extends Activity {

    private static final int TEXT_COLOR = 0xFFE6E9EF;  // normal output
    private static final int ERROR_COLOR = 0xFFF38BA8; // errors only

    private TextView output;
    private EditText input;
    private ScrollView scroll;
    private PyObject boot;
    private volatile boolean ready;
    private volatile boolean sessionEnded;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        CrashReporter.configure(BuildConfig.CRASH_REPO, BuildConfig.CRASH_TOKEN);
        CrashReporter.install();
        checkUncleanExit();
        output = findViewById(R.id.output);
        input = findViewById(R.id.input);
        scroll = findViewById(R.id.scroll);
        Button send = findViewById(R.id.send);
        output.setMovementMethod(new ScrollingMovementMethod());

        send.setOnClickListener(v -> submit());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                submit();
                return true;
            }
            return false;
        });

        if (!Python.isStarted()) {
            Python.start(new AndroidPlatform(getApplicationContext()));
        }
        Bridge bridge = new Bridge();
        boot = Python.getInstance().getModule("a0lite_android.boot");
        new Thread(() -> boot.callAttr("start", getFilesDir().getAbsolutePath(), bridge), "a0lite").start();
    }

    /**
     * A native crash, an ANR/OOM kill or a force stop never reaches the uncaught-exception
     * handler, and can also swallow a report that was being sent. The marker written at launch
     * survives all of them, so the next launch reports what the dead one left behind.
     */
    private void checkUncleanExit() {
        java.io.File marker = markerFile();
        CrashReporter.setLogFile(new java.io.File(getFilesDir(), "crash-log.txt")); // first: the tail below needs it
        CrashReporter.setMarkerFile(marker);
        if (marker.exists()) {
            String previous = readText(marker);
            String firstLine = previous.split("\n", 2)[0];
            if (!firstLine.equals("pid=" + android.os.Process.myPid())) { // exact match: pids share prefixes
                String fault = readText(new java.io.File(getFilesDir(), ".a0lite/faulthandler.log"));
                CrashReporter.reportUncleanExit(previous, fault);
            }
            marker.delete();
        }
        writeText(marker, "pid=" + android.os.Process.myPid()
                + "\nat=" + new java.util.Date()
                + "\nversion=" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n");
    }

    private java.io.File markerFile() {
        return new java.io.File(getFilesDir(), "crash-marker.txt");
    }

    private static String readText(java.io.File file) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(file))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private static void writeText(java.io.File file, String text) {
        try (java.io.FileWriter w = new java.io.FileWriter(file, false)) {
            w.write(text);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isFinishing()) { // a real exit, not a rotation: the session will not clean up after itself
            try {
                markerFile().delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private void submit() {
        String text = input.getText().toString();
        input.setText("");
        if (sessionEnded) {
            append("The session has ended. Close and reopen the app to start a new one.\n", true);
            return;
        }
        if (!ready) {
            append("(starting...)\n", true);
            return;
        }
        try {
            boot.callAttr("submit", text);
        } catch (Exception e) {
            // A Python-side refusal must never take the app down; report asynchronously:
            // the process is alive here, so a blocking send would only freeze the UI.
            append("Could not deliver that: " + e.getMessage() + "\n", true);
            CrashReporter.report("[crash] submit() failed in Python",
                    Log.getStackTraceString(e) + "\nuser input: " + text);
        }
    }

    private class Bridge {
        // Called from Python on its own thread; all UI updates hop to the UI thread.
        public void write(final String text, final boolean error) {
            CrashReporter.log(text);
            runOnUiThread(() -> append(text, error));
        }

        // A fatal Python error: reported to the crash endpoint as well as shown.
        public void report(final String title, final String body) {
            CrashReporter.report(title, body);
            runOnUiThread(() -> append(title + "\n", true));
        }

        public void ready() {
            runOnUiThread(() -> {
                ready = true;
                append("A0 Lite is ready. Configure a provider with /provider if this is your first run.\n", false);
            });
        }

        // Whatever the outcome, the Python session is over: block further submits.
        public void sessionEnded() {
            sessionEnded = true;
            try { // a session that ended cleanly is not an unclean exit, whatever happens next
                markerFile().delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private void append(final String text, final boolean error) {
        if (text.isEmpty()) {
            return;
        }
        // Color per message, not per view: one red error must not repaint the whole log.
        SpannableString span = new SpannableString(text);
        span.setSpan(new ForegroundColorSpan(error ? ERROR_COLOR : TEXT_COLOR),
                0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        output.append(span);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }
}
