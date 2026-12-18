package ai.agentzero.a0lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.TypefaceSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {

    private static final int TEXT_COLOR = 0xFFE6E9EF;   // normal output
    private static final int ERROR_COLOR = 0xFFF38BA8;  // errors only
    private static final int ACCENT_COLOR = 0xFFA6E3A1; // what the user said, echoed
    private static final int MUTED_COLOR = 0xFF6C7086;  // status lines, tool rows, hints
    private static final int TAB_COLOR = 0xFF89B4FA;    // the selected tab

    // Segment kinds: what a piece of the chat is, and so how it is painted.
    private static final String K_TEXT = "text";
    private static final String K_ERROR = "error";
    private static final String K_ECHO = "echo";
    private static final String K_MASKED = "masked";
    private static final String K_MD = "md";
    private static final String K_TOOL = "tool";
    private static final String K_STATUS = "status";

    // The chat as segments (text, kind, and for a tool call its whole text), kept for the
    // Activity's lifetime: a rotation or a tab switch rebuilds the view, the conversation
    // stays. The process holds it.
    private static final java.util.ArrayDeque<String[]> SEGMENTS = new java.util.ArrayDeque<>();
    private static int segmentChars = 0;
    private static final int MAX_SEGMENTS = 400;
    private static final int MAX_SEGMENT_CHARS = 60_000;

    private TextView output;
    private EditText input;
    private ScrollView scroll;
    private TextView jumpLatest;
    private PyObject boot;
    private PyObject manage;
    private Md markdown; // the renderer, replayed and continued in order with the segments

    // Session state lives with the process, not the Activity: a rotation rebuilds the
    // views, the Python session goes on, and the new views show what it says next.
    private static volatile boolean ready;
    private static volatile boolean sessionEnded;
    private static boolean bootStarted;
    private static MainActivity current; // the activity whose views the Python bridge paints into

    private View[] pages = new View[3];
    private TextView[] tabs = new TextView[3];
    private LinearLayout skillList;
    private EditText instructions;
    private TextView instructionsCount;
    private boolean instructionsDirty;
    private boolean loadingInstructions; // true while the editor is filled from disk, not typed in

    private static final int[] FONT_SIZES = {13, 15, 17}; // sp, small to large; remembered
    private static final String PREFS = "ui";
    private static final String PREF_FONT = "font_size";
    private int fontIndex = 1;

    private boolean atBottom = true; // the user reads the latest: new output may scroll

    private static final int PICK_SKILL_FILE = 7001;
    private String pendingSkillName = ""; // the Add dialog the picked file belongs to
    private AlertDialog addDialog; // that dialog, dismissed once the file installed

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        current = this; // before anything can paint: writes from now on land here
        if (savedInstanceState != null) {
            pendingSkillName = savedInstanceState.getString("pendingSkillName", "");
        }
        setContentView(R.layout.activity_main);
        CrashReporter.configure(BuildConfig.CRASH_REPO, BuildConfig.CRASH_TOKEN);
        CrashReporter.install();
        checkUncleanExit();
        output = findViewById(R.id.output);
        input = findViewById(R.id.input);
        scroll = findViewById(R.id.scroll);
        jumpLatest = findViewById(R.id.jump_latest);
        Button send = findViewById(R.id.send);
        output.setMovementMethod(LinkMovementMethod.getInstance()); // tap: tool rows, copy actions
        markdown = new Md();

        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        fontIndex = Math.max(0, Math.min(FONT_SIZES.length - 1, prefs.getInt(PREF_FONT, 1)));
        applyFontSize();
        output.setOnScrollChangeListener((v, x, y, oldX, oldY) -> updateBottom());
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> updateBottom());
        jumpLatest.setOnClickListener(v -> {
            atBottom = true;
            jumpLatest.setVisibility(View.GONE);
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        });
        replaySegments();

        tabs[0] = findViewById(R.id.tab_chat);
        tabs[1] = findViewById(R.id.tab_skills);
        tabs[2] = findViewById(R.id.tab_instructions);
        pages[0] = findViewById(R.id.page_chat);
        pages[1] = findViewById(R.id.page_skills);
        pages[2] = findViewById(R.id.page_instructions);
        skillList = findViewById(R.id.skill_list);
        instructions = findViewById(R.id.instructions);
        instructionsCount = findViewById(R.id.instructions_count);
        for (int i = 0; i < 3; i++) {
            final int which = i;
            tabs[i].setOnClickListener(v -> setTab(which));
        }
        setTab(0);
        findViewById(R.id.font_toggle).setOnClickListener(v -> cycleFontSize());

        instructions.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
                instructionsCount.setText(s.length() + " characters");
                if (!loadingInstructions) {
                    instructionsDirty = true;
                }
            }

            public void afterTextChanged(Editable s) {
            }
        });
        findViewById(R.id.instructions_save).setOnClickListener(v -> saveInstructions());
        findViewById(R.id.instructions_reset).setOnClickListener(v -> resetInstructions());
        findViewById(R.id.skill_add).setOnClickListener(v -> addSkillDialog());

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
        manage = Python.getInstance().getModule("a0lite_android.manage");
        boot = Python.getInstance().getModule("a0lite_android.boot");
        Bridge bridge = new Bridge();
        if (bootStarted) {
            // A rotation or a recreate, not a first launch: the session keeps running,
            // only its output is aimed at the new views. Starting it again would not.
            boot.callAttr("reattach", bridge);
        } else {
            bootStarted = true;
            new Thread(() -> boot.callAttr("start", getFilesDir().getAbsolutePath(), bridge), "a0lite").start();
        }
    }

    // --- Font size --------------------------------------------------------------------------------

    private void applyFontSize() {
        output.setTextSize(TypedValue.COMPLEX_UNIT_SP, FONT_SIZES[fontIndex]);
    }

    private void cycleFontSize() {
        fontIndex = (fontIndex + 1) % FONT_SIZES.length;
        applyFontSize();
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(PREF_FONT, fontIndex).apply();
        Toast.makeText(this, "Font size: " + (fontIndex == 0 ? "small" : fontIndex == 1 ? "medium" : "large"),
                Toast.LENGTH_SHORT).show();
    }

    // --- Reading position -------------------------------------------------------------------------

    /** Whether the latest output is on screen; new output scrolls only then. */
    private void updateBottom() {
        View content = scroll.getChildAt(0);
        if (content == null) {
            return;
        }
        int limit = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        boolean bottom = scroll.getScrollY() + limit >= content.getHeight() - dip(48);
        atBottom = bottom;
        jumpLatest.setVisibility(bottom ? View.GONE : View.VISIBLE);
    }

    private int dip(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // --- Tabs ------------------------------------------------------------------------------------

    private void setTab(int which) {
        for (int i = 0; i < 3; i++) {
            boolean on = i == which;
            pages[i].setVisibility(on ? View.VISIBLE : View.GONE);
            tabs[i].setTextColor(on ? TAB_COLOR : MUTED_COLOR);
            tabs[i].setBackgroundColor(on ? 0xFF313244 : Color.TRANSPARENT);
            tabs[i].setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
        if (which == 1) {
            refreshSkills();
        } else if (which == 2) {
            if (!instructionsDirty) {
                loadInstructions();
            }
        }
    }

    // --- Skills ----------------------------------------------------------------------------------

    /** The installed skills, listed again after every change. Python side, off the UI thread. */
    private void refreshSkills() {
        skillList.removeAllViews();
        skillList.addView(hintRow("Loading skills..."));
        runBg(() -> {
            final String json;
            try {
                json = manage.callAttr("listing").toString();
            } catch (Exception e) {
                runUi(() -> {
                    skillList.removeAllViews();
                    skillList.addView(hintRow("Skills could not be loaded: " + e.getMessage()));
                });
                return;
            }
            runUi(() -> {
                skillList.removeAllViews();
                try {
                    JSONArray skills = new JSONArray(json);
                    if (skills.length() == 0) {
                        skillList.addView(hintRow("No skills installed. Add one with the button below: a SKILL.md with 'name:' and 'description:' front matter."));
                    }
                    for (int i = 0; i < skills.length(); i++) {
                        skillList.addView(skillRow(skills.getJSONObject(i)));
                    }
                } catch (Exception e) {
                    skillList.addView(hintRow("Skills could not be read: " + e.getMessage()));
                }
            });
        });
    }

    private TextView hintRow(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(MUTED_COLOR);
        view.setTextSize(13);
        view.setTypeface(android.graphics.Typeface.MONOSPACE);
        view.setPadding(8, 16, 8, 16);
        return view;
    }

    private View skillRow(JSONObject skill) {
        String name = skill.optString("name", "?");
        boolean enabled = skill.optBoolean("enabled", true);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(8, 12, 8, 12);

        TextView title = new TextView(this);
        title.setText((enabled ? "" : "[disabled] ") + name);
        title.setTextColor(enabled ? ACCENT_COLOR : MUTED_COLOR);
        title.setTextSize(14);
        title.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        row.addView(title);

        String description = skill.optString("description", "");
        if (!description.isEmpty()) {
            TextView desc = new TextView(this);
            desc.setText(description);
            desc.setTextColor(MUTED_COLOR);
            desc.setTextSize(12);
            desc.setTypeface(android.graphics.Typeface.MONOSPACE);
            desc.setMaxLines(2);
            row.addView(desc);
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.addView(skillButton("View", v -> viewSkill(name)));
        buttons.addView(skillButton(enabled ? "Disable" : "Enable", v -> toggleSkill(name, !enabled)));
        buttons.addView(skillButton("Delete", v -> deleteSkill(name)));
        row.addView(buttons);
        return row;
    }

    private Button skillButton(String label, View.OnClickListener onClick) {
        Button button = new Button(this, null, 0);
        button.setText(label);
        button.setTextColor(TEXT_COLOR);
        button.setTextSize(12);
        button.setTypeface(android.graphics.Typeface.MONOSPACE);
        button.setBackgroundResource(android.R.drawable.btn_default_small);
        button.setPadding(24, 8, 24, 8);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 8, 12, 0);
        button.setLayoutParams(params);
        button.setOnClickListener(onClick);
        return button;
    }

    private void skillCall(String label, String action, Object[] args) {
        runBg(() -> {
            try {
                manage.callAttr(action, args);
                runUi(() -> {
                    chatNote(label + " done.");
                    refreshSkills();
                });
            } catch (Exception e) {
                String reason = pythonMessage(e);
                runUi(() -> chatNote(label + " failed: " + reason));
            }
        });
    }

    private void viewSkill(String name) {
        runBg(() -> {
            final String text;
            try {
                text = manage.callAttr("read", name).toString();
            } catch (Exception e) {
                runUi(() -> chatNote("Skill could not be read: " + pythonMessage(e)));
                return;
            }
            runUi(() -> showTextDialog(name, text));
        });
    }

    private void showTextDialog(String title, String text) {
        ScrollView wrap = new ScrollView(this);
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextIsSelectable(true);
        view.setTextColor(TEXT_COLOR);
        view.setTextSize(12);
        view.setTypeface(android.graphics.Typeface.MONOSPACE);
        view.setPadding(24, 24, 24, 24);
        wrap.addView(view);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton("Close", null)
                .show();
    }

    private void toggleSkill(String name, boolean on) {
        skillCall((on ? "Enabled " : "Disabled ") + name, "toggle", new Object[]{name, on});
    }

    private void deleteSkill(String name) {
        new AlertDialog.Builder(this)
                .setTitle("Delete skill")
                .setMessage("Delete '" + name + "' for good? This cannot be undone.")
                .setPositiveButton("Delete", (d, w) ->
                        skillCall("Deleted " + name, "delete", new Object[]{name}))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void addSkillDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 24, 48, 0);
        TextView error = new TextView(this);
        error.setTextColor(ERROR_COLOR);
        error.setTextSize(12);
        error.setTypeface(android.graphics.Typeface.MONOSPACE);
        EditText name = new EditText(this);
        name.setHint("Folder name (letters, digits, dots, dashes)");
        name.setTextColor(TEXT_COLOR);
        name.setHintTextColor(MUTED_COLOR);
        EditText content = new EditText(this);
        content.setHint("SKILL.md: starts with '---', has 'name:' and 'description:'");
        content.setTextColor(TEXT_COLOR);
        content.setHintTextColor(MUTED_COLOR);
        content.setMinLines(4);
        content.setGravity(Gravity.TOP);
        content.setTypeface(android.graphics.Typeface.MONOSPACE);
        Button pick = new Button(this, null, 0);
        pick.setText("Pick a SKILL.md file...");
        pick.setTextColor(TAB_COLOR);
        pick.setOnClickListener(v -> {
            pendingSkillName = name.getText().toString();
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, PICK_SKILL_FILE);
        });
        box.addView(error);
        box.addView(name);
        box.addView(pick);
        box.addView(content);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Add skill")
                .setView(box)
                .setPositiveButton("Install", null) // set below: a click must not close on an error
                .setNegativeButton("Cancel", null)
                .create();
        addDialog = dialog;
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String skillName = name.getText().toString().trim();
            String text = content.getText().toString();
            runBg(() -> {
                try {
                    final String installed = manage.callAttr("add", skillName, text).toString();
                    runUi(() -> {
                        chatNote("Skill '" + installed + "' installed.");
                        dialog.dismiss();
                        refreshSkills();
                    });
                } catch (Exception e) {
                    String reason = pythonMessage(e);
                    runUi(() -> error.setText(reason));
                }
            });
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_SKILL_FILE || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        runBg(() -> { // read the file here, validate and install in Python, where the rules live
            String text;
            try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while (in != null && (n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                }
                text = out.toString("UTF-8");
            } catch (Exception e) {
                runUi(() -> chatNote("The picked file could not be read: " + e.getMessage()));
                return;
            }
            try {
                final String installed = manage.callAttr("add", pendingSkillName, text).toString();
                runUi(() -> {
                    chatNote("Skill '" + installed + "' installed from file.");
                    dismissAddDialog();
                    refreshSkills();
                });
            } catch (Exception e) {
                String reason = pythonMessage(e);
                runUi(() -> new AlertDialog.Builder(this)
                        .setTitle("Skill not installed")
                        .setMessage(reason)
                        .setPositiveButton("OK", null)
                        .show());
            }
        });
    }

    // --- Instructions ----------------------------------------------------------------------------

    private void loadInstructions() {
        runBg(() -> {
            final String text;
            try {
                text = manage.callAttr("instructions_read").toString();
            } catch (Exception e) {
                runUi(() -> chatNote("Instructions could not be loaded: " + pythonMessage(e)));
                return;
            }
            runUi(() -> {
                loadingInstructions = true;
                instructionsDirty = false;
                instructions.setText(text);
                loadingInstructions = false;
            });
        });
    }

    private void saveInstructions() {
        String text = instructions.getText().toString();
        runBg(() -> {
            try {
                manage.callAttr("instructions_write", text);
                runUi(() -> {
                    instructionsDirty = false;
                    instructionsCount.setText(text.length() + " characters, saved. They apply from the next message.");
                    chatNote("Instructions saved. They apply from your next message.");
                });
            } catch (Exception e) {
                runUi(() -> chatNote("Instructions could not be saved: " + pythonMessage(e)));
            }
        });
    }

    private void resetInstructions() {
        new AlertDialog.Builder(this)
                .setTitle("Reset instructions")
                .setMessage("Delete your instructions? The agent goes back to its default behavior from the next message.")
                .setPositiveButton("Reset", (d, w) -> runBg(() -> {
                    try {
                        manage.callAttr("instructions_reset");
                        runUi(() -> {
                            loadingInstructions = true;
                            instructionsDirty = false;
                            instructions.setText("");
                            loadingInstructions = false;
                            instructionsCount.setText("0 characters");
                            chatNote("Instructions reset. The default applies from your next message.");
                        });
                    } catch (Exception e) {
                        runUi(() -> chatNote("Instructions could not be reset: " + pythonMessage(e)));
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    // --- Plumbing --------------------------------------------------------------------------------

    /** Work off the UI thread: Python calls block, and only the UI thread may touch views. */
    private void runBg(Runnable task) {
        new Thread(task, "manage").start();
    }

    private void runUi(Runnable task) {
        runOnUiThread(task);
    }

    /** The reason a Python call failed: the message of the exception, its chain read out. */
    private static String pythonMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isEmpty()) {
            message = e.getClass().getSimpleName();
        }
        return message;
    }

    /** A note in the chat, for what the tabs did: seen when the user switches back. */
    private void chatNote(String text) {
        append(text + "\n", K_TEXT, null);
    }

    private void submit() {
        String text = input.getText().toString();
        input.setText("");
        if (sessionEnded) {
            append("The session has ended. Close and reopen the app to start a new one.\n", K_ERROR, null);
            return;
        }
        if (!ready) {
            append("(starting...)\n", K_ERROR, null);
            return;
        }
        try {
            boot.callAttr("submit", text);
        } catch (Exception e) {
            // A Python-side refusal must never take the app down; report asynchronously:
            // the process is alive here, so a blocking send would only freeze the UI.
            append("Could not deliver that: " + e.getMessage() + "\n", K_ERROR, null);
            CrashReporter.report("[crash] submit() failed in Python",
                    Log.getStackTraceString(e) + "\nuser input: " + redactInput(text));
        }
    }

    /** The user's words out of a report: only that input happened, and how long it was. */
    private static String redactInput(String text) {
        return "(user input of " + (text == null ? 0 : text.length()) + " characters, not reported)";
    }

    private class Bridge {
        // Called from Python on its own thread; all UI updates hop to the UI thread and
        // land in whichever activity is current when the hop runs, so a rotation that
        // happens mid-write loses nothing: the text is kept in the segments either way.
        public void write(final String text, final boolean error) {
            CrashReporter.log(text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, error ? K_ERROR : K_TEXT, null);
                }
            });
        }

        // What the user typed, echoed as its own line. ONE fragment: the marker and the text
        // together, so the own-line rule and the turn gap land once, not per fragment. The
        // text itself never reaches the crash log: only that a message of that length was echoed.
        public void writeEcho(final String text) {
            CrashReporter.log("› (user message, " + text.length() + " chars)");
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append("› " + text, "••••".equals(text) ? K_MASKED : K_ECHO, null);
                }
            });
        }

        // A piece of the agent's reply, as markdown: rendered styled.
        public void writeMd(final String text) {
            CrashReporter.log(text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, K_MD, null);
                }
            });
        }

        // A tool call: one collapsed line, tapped to see the whole of it.
        public void writeTool(final String text) {
            CrashReporter.log(text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, K_TOOL, text);
                }
            });
        }

        // A status line, such as Done: quieter than the reply around it.
        public void writeStatus(final String text) {
            CrashReporter.log(text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, K_STATUS, null);
                }
            });
        }

        // A fatal Python error: reported to the crash endpoint as well as shown.
        public void report(final String title, final String body) {
            CrashReporter.report(title, body);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(title + "\n", K_ERROR, null);
                }
            });
        }

        public void ready() {
            ready = true;
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append("A0 Lite is ready. Configure a provider with /provider if this is your first run.\n", K_TEXT, null);
                }
            });
        }

        // Whatever the outcome, the Python session is over: block further submits.
        public void sessionEnded() {
            sessionEnded = true;
            runOnUi(() -> { // a reply that ended inside a code block is kept as text, shown whole
                MainActivity me = current;
                if (me != null && me.markdown != null) {
                    String rest = me.markdown.flush(); // the open block back as markdown
                    if (!rest.isEmpty()) {
                        me.append(rest, K_MD, null); // stored and painted: the render re-buffers it
                        me.append(null, K_MD, me.markdown.flush()); // closed for the live view now
                    }
                }
            });
            try { // a session that ended cleanly is not an unclean exit, whatever happens next
                markerFile().delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void runOnUi(Runnable task) {
        MainActivity me = current;
        if (me != null) {
            me.runOnUiThread(task);
        }
    }

    // --- The chat text, kept across rotations and tab switches ------------------------------------

    /** Every block on its own line: a newline when the last one did not end, and a gap before
     * each new turn (the user's echo). One place: live appends and replays go through here. */
    private void ensureOwnLine(final String kind) {
        if (output == null) {
            return;
        }
        if (!(output.getText() instanceof Editable)) {
            return; // nothing appended yet: there is no previous line to end
        }
        Editable out = (Editable) output.getText();
        if (out.length() == 0) {
            return;
        }
        if (K_ECHO.equals(kind)) {
            out.append("\n\n"); // a small gap between turns, whatever the line before ended with
        } else if (out.charAt(out.length() - 1) != '\n') {
            out.append('\n');
        }
    }

    private synchronized void append(final String text, final String kind, final CharSequence pre) {
        if (K_MD.equals(kind) && pre != null) { // rendered elsewhere: kept as it will be shown
            if (output != null) {
                ensureOwnLine(kind);
                output.append(pre);
            }
            scrollAfter();
            return;
        }
        if (text == null || text.isEmpty()) {
            return;
        }
        SEGMENTS.addLast(new String[]{text, kind, kind.equals(K_TOOL) ? text : null});
        segmentChars += Math.min(text.length(), 200);
        while (SEGMENTS.size() > MAX_SEGMENTS || segmentChars > MAX_SEGMENT_CHARS && SEGMENTS.size() > 1) {
            String[] dropped = SEGMENTS.removeFirst();
            segmentChars -= Math.min(dropped[0].length(), 200);
        }
        if (output != null) {
            paint(text, kind);
        }
    }

    /** The kept chat, replayed into the fresh view after a rotation or a tab switch. */
    private synchronized void replaySegments() {
        markdown = new Md();
        for (String[] segment : SEGMENTS) {
            paint(segment[0], segment[1]);
        }
        CharSequence rest = markdown.flush(); // a reply that ended inside a fence renders whole again
        if (rest.length() > 0) {
            ensureOwnLine(K_MD);
            output.append(rest);
            scrollAfter();
        }
        scroll.post(() -> {
            scroll.fullScroll(View.FOCUS_DOWN);
            updateBottom();
        });
    }

    private void paint(final String text, final String kind) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ensureOwnLine(kind);
        switch (kind) {
            case K_MD -> {
                CharSequence rendered = markdown.render(text);
                if (rendered.length() > 0) {
                    output.append(rendered);
                }
            }
            case K_TOOL -> output.append(toolLine(text));
            case K_STATUS -> output.append(colored(text, MUTED_COLOR));
            case K_ERROR -> output.append(colored(text, ERROR_COLOR));
            case K_ECHO -> output.append(colored(text, ACCENT_COLOR));
            case K_MASKED -> output.append(colored(text, MUTED_COLOR));
            default -> output.append(colored(text, TEXT_COLOR));
        }
        scrollAfter();
    }

    /** A tool call collapsed to one dim monospace line: "▸ ran: …", tapped to unfold in place. */
    private static String toolCollapsed(final String full) {
        String first = full.split("\n", 2)[0].trim();
        String shown = first.length() > 60 ? first.substring(0, 60) + "…" : first;
        return "▸ " + shown;
    }

    private SpannableStringBuilder toolLine(final String full) {
        String collapsed = toolCollapsed(full);
        SpannableStringBuilder line = new SpannableStringBuilder(collapsed);
        line.setSpan(new ToolSpan(full), 0, line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return line;
    }

    /** The tap target of a tool row: dim gray monospace, no link underline; the row unfolds to
     * the whole command and output in place (the arrow turns ▸ to ▾), and folds back on a tap. */
    private class ToolSpan extends ClickableSpan {
        final String full;
        boolean expanded;

        ToolSpan(final String full) {
            this.full = full;
        }

        @Override
        public void onClick(final View widget) {
            if (!(output.getText() instanceof Editable)) {
                return;
            }
            Editable out = (Editable) output.getText();
            int from = out.getSpanStart(this);
            int to = out.getSpanEnd(this);
            if (from < 0 || to < 0) {
                return;
            }
            out.removeSpan(this);
            expanded = !expanded;
            String replacement = expanded ? "▾ " + full : toolCollapsed(full);
            for (Object stale : out.getSpans(from, to, TypefaceSpan.class)) { // my own styling from
                if (out.getSpanStart(stale) >= from && out.getSpanEnd(stale) <= to) { // a fold before
                    out.removeSpan(stale);
                }
            }
            for (Object stale : out.getSpans(from, to, BackgroundColorSpan.class)) {
                if (out.getSpanStart(stale) >= from && out.getSpanEnd(stale) <= to) {
                    out.removeSpan(stale);
                }
            }
            out.replace(from, to, replacement);
            int end = from + replacement.length();
            out.setSpan(new TypefaceSpan("monospace"), from, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (expanded) {
                out.setSpan(new BackgroundColorSpan(0xFF11111B), from, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            out.setSpan(this, from, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); // taps fold it back
            scrollAfter();
        }

        @Override
        public void updateDrawState(final android.text.TextPaint ds) {
            ds.setColor(MUTED_COLOR);
            ds.setUnderlineText(false); // a row, not a link
            ds.bgColor = 0xFF11111B;
        }
    }

    private static SpannableString colored(final String text, final int color) {
        SpannableString span = new SpannableString(text);
        span.setSpan(new ForegroundColorSpan(color), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    private void scrollAfter() {
        scroll.post(() -> {
            updateBottom();
            if (atBottom) {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });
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

    /** The Add dialog, if its window still exists: a rotation leaves the field pointing at a dead one. */
    private void dismissAddDialog() {
        AlertDialog dialog = addDialog;
        addDialog = null;
        if (dialog != null) {
            try {
                dialog.dismiss();
            } catch (Throwable ignored) { // its window is already gone
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("pendingSkillName", pendingSkillName);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        addDialog = null;
        if (isFinishing()) { // a real exit, not a rotation: the session will not clean up after itself
            try {
                markerFile().delete();
            } catch (Throwable ignored) {
            }
        }
    }
}
