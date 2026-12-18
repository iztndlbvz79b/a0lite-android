package ai.agentzero.a0lite;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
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

    // The palette of docs/ui-style.md (designed in Figma, file "a0lite Android — v0.13 UI").
    private static final int BG0 = 0xFF0B0E14;          // the screen
    private static final int CARD_BG = 0xFF11151C;      // cards, chips, pills
    private static final int CARD_OUT_BG = 0xFF161C26;  // the output well inside a card, code blocks
    private static final int STROKE = 0xFF232B38;       // card borders, dividers
    private static final int TEXT_COLOR = 0xFFD8DEE9;   // normal output
    private static final int MUTED_COLOR = 0xFF8A94A6;  // status lines, hints, dim
    private static final int ERROR_COLOR = 0xFFF87171;  // errors and failed exits only
    private static final int ECHO_COLOR = 0xFF7AA2F7;   // what the user said, echoed
    private static final int OK_COLOR = 0xFF4ADE80;     // success, the active tab, actions
    private static final int WARN_COLOR = 0xFFF9E2AF;   // thinking level, plan, timeouts
    private static final int THINK_COLOR = 0xFFC4B5FD;  // the model's reasoning
    private static final int TAB_COLOR = 0xFF89B4FA;    // links and copy affordances

    private static final String WELCOME = "A0 Lite is ready. Configure a provider with /provider if this is your first run.";

    // Segment kinds: what a piece of the chat is, and so how it is painted.
    private static final String K_TEXT = "text";
    private static final String K_NOTE = "note";       // dim system notes, such as the no-pty notice
    private static final String K_ERROR = "error";
    private static final String K_ECHO = "echo";
    private static final String K_MASKED = "masked";
    private static final String K_MD = "md";
    private static final String K_TOOL = "tool";      // [0]=command [2]=output [3]=state [4]=id
    private static final String K_THINK = "think";    // [0]=reasoning [2]=seconds
    private static final String K_STATUS = "status";
    private static final String K_MODE = "mode";    // the one dim line that names Build/Plan
    private static final String K_ACTION = "action";  // the switch-to-Build button under a plan

    // The chat as segments: {text, kind, extra, state, id}, kept for the process's lifetime:
    // a rotation or a tab switch rebuilds the view, the conversation stays.
    private static final java.util.ArrayDeque<String[]> SEGMENTS = new java.util.ArrayDeque<>();
    private static int segmentChars = 0;
    private static final int MAX_SEGMENTS = 400;
    private static final int MAX_SEGMENT_CHARS = 60_000;

    private LinearLayout chatList; // one view per segment; cards fold by visibility, never by re-appending
    private final java.util.IdentityHashMap<String[], View> blockOf = new java.util.IdentityHashMap<>();
    private TextView mdBlock; // the reply being streamed: consecutive md segments land in one view
    private final java.util.HashMap<String, ToolCard> cards = new java.util.HashMap<>();
    private EditText input;
    private ScrollView scroll;
    private TextView jumpLatest;
    private TextView workIndicator;
    private TextView chipThinking;
    private TextView chipMode;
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
    private static final String PREF_THINKING = "thinking";
    private static final String PREF_MODE = "mode";
    private static final String[] THINKING_LEVELS = {"default", "low", "medium", "high", "max"};
    private int fontIndex = 1;

    private boolean atBottom = true; // the user reads the latest: new output may scroll
    private static int thinkSeq = 0; // static: a rotation replays old "think#N" ids, so counting must not restart
    private boolean planOffered; // one switch-to-Build button per turn

    private final Handler ticker = new Handler(Looper.getMainLooper());
    private static long thinkingSince; // static: a rotation mid-thinking keeps the timer, instead of aging 55 years
    private final Runnable tick = new Runnable() {
        public void run() {
            if (workIndicator == null) {
                return;
            }
            long seconds = (System.currentTimeMillis() - thinkingSince) / 1000;
            workIndicator.setText("⬡ Thinking… " + seconds + "s");
            ticker.postDelayed(this, 1000);
        }
    };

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
        chatList = findViewById(R.id.chat_list);
        input = findViewById(R.id.input);
        scroll = findViewById(R.id.scroll);
        jumpLatest = findViewById(R.id.jump_latest);
        workIndicator = findViewById(R.id.work_indicator);
        chipThinking = findViewById(R.id.chip_thinking);
        chipMode = findViewById(R.id.chip_mode);
        GradientDrawable chipShape = new GradientDrawable(); // the design's 16dp-radius chips
        chipShape.setColor(CARD_BG);
        chipShape.setCornerRadius(dip(16));
        chipThinking.setBackground(chipShape);
        chipMode.setBackground(chipShape);
        Button send = findViewById(R.id.send);
        markdown = new Md();

        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        fontIndex = Math.max(0, Math.min(FONT_SIZES.length - 1, prefs.getInt(PREF_FONT, 1)));
        chipThinking.setText("⚡ " + labelOf(prefs.getString(PREF_THINKING, "default")));
        applyModeChip(prefs.getString(PREF_MODE, "build"));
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
        findViewById(R.id.new_chat).setOnClickListener(v -> requestNewChat());
        chipThinking.setOnClickListener(v -> thinkingDialog());
        chipMode.setOnClickListener(v -> setMode(!planMode(), true));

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
        for (int i = 0; i < chatList.getChildCount(); i++) {
            applyFontSizeTo(chatList.getChildAt(i));
        }
    }

    private void applyFontSizeTo(View block) {
        if (block instanceof ToolCard) {
            ((ToolCard) block).applyFontSize();
        } else if (block instanceof TextView) {
            ((TextView) block).setTextSize(TypedValue.COMPLEX_UNIT_SP, FONT_SIZES[fontIndex]);
        }
    }

    private void cycleFontSize() {
        fontIndex = (fontIndex + 1) % FONT_SIZES.length;
        applyFontSize();
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(PREF_FONT, fontIndex).apply();
        Toast.makeText(this, "Font size: " + (fontIndex == 0 ? "small" : fontIndex == 1 ? "medium" : "large"),
                Toast.LENGTH_SHORT).show();
    }

    // --- Thinking level and mode ------------------------------------------------------------------

    private static String labelOf(String level) {
        switch (level) {
            case "low":
                return "Low";
            case "medium":
                return "Medium";
            case "high":
                return "High";
            case "max":
                return "Max";
            default:
                return "Default";
        }
    }

    private String thinkingLevel() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_THINKING, "default");
    }

    private void thinkingDialog() {
        String currentLevel = thinkingLevel();
        String[] labels = new String[THINKING_LEVELS.length];
        for (int i = 0; i < THINKING_LEVELS.length; i++) {
            labels[i] = labelOf(THINKING_LEVELS[i]);
        }
        int picked = java.util.Arrays.asList(THINKING_LEVELS).indexOf(currentLevel);
        new AlertDialog.Builder(this)
                .setTitle("Thinking level")
                .setMessage("Higher levels reason longer: they cost more tokens and are slower. "
                        + "Default sends no reasoning parameter and lets the model decide.")
                .setSingleChoiceItems(labels, picked, (d, which) -> {
                    d.dismiss();
                    applyThinking(THINKING_LEVELS[which]);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void applyThinking(String level) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(PREF_THINKING, level).apply();
        chipThinking.setText("⚡ " + labelOf(level));
        if (!ready) {
            return;
        }
        runBg(() -> {
            try {
                Object note = boot.callAttr("set_thinking", level);
                String text = note == null ? "" : note.toString();
                if (!text.isEmpty()) {
                    runUi(() -> chatNote("Note: " + text));
                }
            } catch (Exception e) {
                String reason = pythonMessage(e);
                runUi(() -> chatNote("The thinking level could not be set: " + reason));
            }
        });
    }

    private boolean planMode() {
        return "plan".equals(getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_MODE, "build"));
    }

    private void setMode(boolean plan, boolean tell) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(PREF_MODE, plan ? "plan" : "build").apply();
        applyModeChip(plan ? "plan" : "build");
        planOffered = false;
        if (tell && ready) {
            runBg(() -> {
                try {
                    boot.callAttr("set_mode", plan ? "plan" : "build");
                } catch (Exception ignored) {
                }
            });
            // One dim line that updates in place and moves to the end: toggling never adds lines.
            updateModeLine(plan ? "Plan mode: the agent can only read, research and plan until you switch back to Build."
                                : "Build mode: the agent may edit files and run commands again.");
        }
    }

    /** The single mode line: the existing one is rewritten and moved to the end of the chat;
     * only the first toggle adds a line at all. */
    private void updateModeLine(String text) {
        String[] found = null;
        synchronized (SEGMENTS) {
            for (String[] segment : SEGMENTS) {
                if (K_MODE.equals(segment[1])) {
                    found = segment;
                    break;
                }
            }
        }
        if (found == null) {
            append(text, K_MODE, null, null, null);
            return;
        }
        View view = blockOf.get(found);
        boolean stale = view == null; // its view was evicted: replace the whole line
        synchronized (SEGMENTS) {
            SEGMENTS.remove(found);
            if (!stale) {
                SEGMENTS.addLast(found);
            }
        }
        if (stale) {
            append(text, K_MODE, null, null, null);
            return;
        }
        if (view instanceof TextView) {
            ((TextView) view).setText(text);
        }
        chatList.removeView(view); // the view moves with the segment: live order matches the replay
        chatList.addView(view);
        scrollAfter();
    }

    private void applyModeChip(String mode) {
        boolean plan = "plan".equals(mode);
        chipMode.setText(plan ? "Plan" : "Build");
        chipMode.setTextColor(plan ? WARN_COLOR : OK_COLOR);
    }

    private static final java.util.regex.Pattern NUMBERED =
            java.util.regex.Pattern.compile("(?m)^\\s*\\d{1,3}[.)]\\s+\\S");

    /** Whether the current turn's reply is a plan: at least three numbered steps since the
     * user's last message. A plain answer (a curl result, a sentence) offers no button. */
    private boolean looksLikePlan() {
        int steps = 0;
        synchronized (SEGMENTS) {
            for (String[] segment : SEGMENTS) { // head is the oldest: the turn's own reply counts
                if (K_ECHO.equals(segment[1]) || K_MASKED.equals(segment[1])) {
                    steps = 0; // a new turn begins: only what follows it can be its plan
                    continue;
                }
                if (!K_MD.equals(segment[1])) {
                    continue;
                }
                java.util.regex.Matcher matcher = NUMBERED.matcher(segment[0]);
                while (matcher.find()) {
                    steps++;
                }
            }
        }
        return steps >= 3;
    }

    private void requestNewChat() {
        if (!ready) {
            chatNote("The session is still starting. Try again in a moment.");
            return;
        }
        if (sessionEnded) {
            chatNote("The session has ended. Close and reopen the app to start a new one.");
            return;
        }
        runBg(() -> { // the busy ask is a Python call: never on the UI thread
            final boolean busy = chatBusy();
            runUi(() -> {
                if (busy) {
                    new AlertDialog.Builder(this)
                            .setTitle("A task is running")
                            .setMessage("A task is still running. Stop it and start a new chat?")
                            .setPositiveButton("Stop and start", (d, w) -> clearAndStart())
                            .setNegativeButton("Cancel", null)
                            .show();
                } else {
                    clearAndStart();
                }
            });
        });
    }

    /** Whether a turn is being answered: Python is asked once the session exists. */
    private boolean chatBusy() {
        if (!ready) {
            return false;
        }
        try {
            Object busy = boot.callAttr("chat_busy");
            return busy != null && Boolean.parseBoolean(busy.toString());
        } catch (Exception e) {
            return false;
        }
    }

    private void clearAndStart() {
        welcomeShown = false; // the fresh chat gets its own welcome line
        synchronized (SEGMENTS) {
            SEGMENTS.clear();
            segmentChars = 0;
        }
        blockOf.clear();
        cards.clear();
        mdBlock = null;
        chatList.removeAllViews();
        planOffered = false;
        stopThinking();
        markdown = new Md();
        atBottom = true;
        if (jumpLatest != null) {
            jumpLatest.setVisibility(View.GONE);
        }
        if (input != null) {
            input.setText("");
        }
        CrashReporter.clearLog(); // the old chat's output is not context for a crash of the new one
        runBg(() -> {
            try {
                boot.callAttr("new_chat");
            } catch (Exception e) {
                String reason = pythonMessage(e);
                runUi(() -> chatNote("The new chat could not be started: " + reason));
            }
        });
        showWelcome();
    }

    private static boolean welcomeShown; // one welcome per chat: a re-ready never repeats it

    private void showWelcome() {
        if (welcomeShown) {
            return;
        }
        welcomeShown = true;
        append(WELCOME, K_TEXT, null, null, null);
    }

    private void stopThinking() {
        ticker.removeCallbacks(tick);
        if (workIndicator != null) {
            workIndicator.setText("");
        }
    }

    // --- Reading position -------------------------------------------------------------------------

    /** Whether the latest output is on screen; new output scrolls only then. */
    private void updateBottom() {
        int limit = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        boolean bottom = scroll.getScrollY() + limit >= chatList.getHeight() - dip(48);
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
            tabs[i].setTextColor(on ? OK_COLOR : MUTED_COLOR);
            tabs[i].setBackgroundColor(on ? CARD_BG : Color.TRANSPARENT);
            tabs[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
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
        view.setTypeface(Typeface.MONOSPACE);
        view.setPadding(8, 16, 8, 16);
        return view;
    }

    private View skillRow(JSONObject skill) {
        String name = skill.optString("name", "?");
        boolean enabled = skill.optBoolean("enabled", true);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(8, 12, 8, 12);
        row.setBackground(cardBackdrop());

        TextView title = new TextView(this);
        title.setText((enabled ? "" : "[disabled] ") + name);
        title.setTextColor(enabled ? OK_COLOR : MUTED_COLOR);
        title.setTextSize(14);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        row.addView(title);

        String description = skill.optString("description", "");
        if (!description.isEmpty()) {
            TextView desc = new TextView(this);
            desc.setText(description);
            desc.setTextColor(MUTED_COLOR);
            desc.setTextSize(12);
            desc.setTypeface(Typeface.MONOSPACE);
            desc.setMaxLines(2);
            row.addView(desc);
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.addView(skillButton("View", v -> viewSkill(name)));
        buttons.addView(skillButton(enabled ? "Disable" : "Enable", v -> toggleSkill(name, !enabled)));
        buttons.addView(skillButton("Delete", v -> deleteSkill(name)));
        row.addView(buttons);

        LinearLayout.LayoutParams wrap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wrap.setMargins(0, 0, 0, dip(8));
        row.setLayoutParams(wrap);
        return row;
    }

    /** The rounded card backdrop the design gives cards, chips and pills. */
    private GradientDrawable cardBackdrop() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(CARD_BG);
        drawable.setCornerRadius(dip(8));
        drawable.setStroke(dip(1), STROKE);
        return drawable;
    }

    private Button skillButton(String label, View.OnClickListener onClick) {
        Button button = new Button(this, null, 0);
        button.setText(label);
        button.setTextColor(TEXT_COLOR);
        button.setTextSize(12);
        button.setTypeface(Typeface.MONOSPACE);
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
        view.setTypeface(Typeface.MONOSPACE);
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
        error.setTypeface(Typeface.MONOSPACE);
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
        content.setTypeface(Typeface.MONOSPACE);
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

    /** A note in the chat, for what the tabs and buttons did: seen when the user switches back. */
    private void chatNote(String text) {
        append(text, K_TEXT, null, null, null);
    }

    private void submit() {
        String text = input.getText().toString();
        input.setText("");
        if (sessionEnded) {
            append("The session has ended. Close and reopen the app to start a new one.", K_ERROR, null, null, null);
            return;
        }
        if (!ready) {
            append("(starting...)", K_ERROR, null, null, null);
            return;
        }
        String trimmed = text.trim().toLowerCase();
        if (trimmed.equals("/new") || trimmed.equals("/clear")) { // the app's own new chat: upstream would exec a new process
            CrashReporter.log("› (user message, " + text.length() + " chars)");
            append("› " + text.trim(), K_ECHO, null, null, null);
            clearAndStart();
            return;
        }
        try {
            boot.callAttr("submit", text);
        } catch (Exception e) {
            // A Python-side refusal must never take the app down; report asynchronously:
            // the process is alive here, so a blocking send would only freeze the UI.
            append("Could not deliver that: " + e.getMessage(), K_ERROR, null, null, null);
            CrashReporter.report("[crash] submit() failed in Python",
                    Log.getStackTraceString(e) + "\nuser input: " + redactInput(text));
        }
    }

    /** The user's words out of a report: only that input happened, and how long it was. */
    private static String redactInput(String text) {
        return "(user input of " + (text == null ? 0 : text.length()) + " characters, not reported)";
    }

    private static void runOnUi(Runnable task) {
        MainActivity me = current;
        if (me != null) {
            me.runOnUiThread(task);
        }
    }

    private void copyText(String label, String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
        Toast.makeText(this, label + " copied", Toast.LENGTH_SHORT).show();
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
                    me.append(text, error ? K_ERROR : K_TEXT, null, null, null);
                }
            });
        }

        // A dim system note, such as the once-per-session no-pty notice: never inside
        // the output of a command, which is what the card body shows.
        public void note(final String text) {
            CrashReporter.log(text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, K_NOTE, null, null, null);
                }
            });
        }

        // What the user typed, echoed as its own line. ONE fragment: the marker and the text
        // together, so the turn gap lands once, not per fragment. The text itself never
        // reaches the crash log: only that a message of that length was echoed.
        public void writeEcho(final String text) {
            CrashReporter.log("› (user message, " + text.length() + " chars)");
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.planOffered = false; // a new turn: its plan may end with a button again
                    me.append("› " + text, "••••".equals(text) ? K_MASKED : K_ECHO, null, null, null);
                }
            });
        }

        // A piece of the agent's reply, as markdown: rendered styled.
        public void writeMd(final String text) {
            CrashReporter.log(text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, K_MD, null, null, null);
                }
            });
        }

        // A status line, such as "Done ✔": quieter than the reply around it.
        public void writeStatus(final String text) {
            CrashReporter.log(text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, K_STATUS, null, null, null);
                    // Only a real plan (a numbered list in this turn's reply) offers the button;
                    // a plain answer in Plan mode ends without one.
                    if (text != null && text.startsWith("✔") && me.planMode() && !me.planOffered
                            && me.looksLikePlan()) {
                        me.planOffered = true; // a plan is on the table: offer to run it, once
                        me.append("▶ Switch to Build and run this plan", K_ACTION, null, null, null);
                    }
                }
            });
        }

        // A tool call begins: a card opens in its header line, live while it runs.
        public void toolStart(final String id, final String tool, final String text) {
            CrashReporter.log("tool " + tool + ": " + text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, K_TOOL, null, "run", id); // the id already names the tool: "terminal#17"
                }
            });
        }

        // Output of a running terminal command, streamed into the open card.
        public void toolLive(final String id, final String tail) {
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.cardLive(id == null ? "" : id, tail);
                }
            });
        }

        // A tool call ended: the card settles to its outcome, open when it failed.
        public void toolEnd(final String id, final Boolean ok, final double took, final String output) {
            CrashReporter.log("tool ended: " + (output == null ? 0 : output.length()) + " chars");
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.cardEnd(id == null ? "" : id, ok == null ? "bg" : ok ? "ok" : "fail", took, output == null ? "" : output);
                }
            });
        }

        // The model began to think: a live indicator with a running timer.
        public void thinkingStart() {
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.startThinking();
                }
            });
        }

        // The model's visible reasoning, as one collapsible block above its answer. A blank
        // one is hidden: a dim note says why, once per session, instead of an empty block
        // on every turn.
        public void thinkingEnd(final String reasoning) {
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.stopThinking();
                    String text = reasoning == null ? "" : reasoning.trim();
                    if (text.isEmpty()) {
                        me.noteEmptyThinkingOnce();
                        return;
                    }
                    long seconds = Math.max(1, (System.currentTimeMillis() - thinkingSince) / 1000);
                    me.append(text, K_THINK, String.valueOf(seconds), "ok", "think#" + (thinkSeq++));
                }
            });
        }

        // A fatal Python error: reported to the crash endpoint as well as shown.
        public void report(final String title, final String body) {
            CrashReporter.report(title, body);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(title, K_ERROR, null, null, null);
                }
            });
        }

        public void ready() {
            ready = true;
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.showWelcome();
                    me.syncSettingsToPython();
                }
            });
        }

        // Whatever the outcome, the Python session is over: block further submits.
        public void sessionEnded() {
            sessionEnded = true;
            runOnUi(() -> { // a reply that ended inside a code block is kept as text, shown whole
                MainActivity me = current;
                if (me != null) {
                    me.stopThinking(); // no session left to think: the ⬡ ticker must not tick on
                    if (me.markdown != null) {
                        String rest = me.markdown.flush(); // the open block back as markdown
                        if (!rest.isEmpty()) {
                            me.append(rest, K_MD, null, null, null); // stored and painted: the render re-buffers it
                            me.append(null, K_MD, me.markdown.flush(), null, null); // closed for the live view now
                        }
                    }
                }
            });
            try { // a session that ended cleanly is not an unclean exit, whatever happens next
                markerFile().delete();
            } catch (Throwable ignored) {
            }
        }
    }

    /** The chip choices reach the session once it exists: the mode it starts in, and the
     * thinking level it should send. The level is PUSHED from the saved pref, not pulled
     * from Python: a level chosen before `ready` would otherwise be silently reverted. */
    private void syncSettingsToPython() {
        runBg(() -> {
            try {
                boot.callAttr("set_mode", planMode() ? "plan" : "build");
            } catch (Exception ignored) {
            }
            try {
                String level = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getString(PREF_THINKING, "default");
                boot.callAttr("set_thinking", level);
            } catch (Exception ignored) {
            }
        });
    }

    private void startThinking() {
        thinkingSince = System.currentTimeMillis();
        workIndicator.setText("⬡ Thinking… 0s");
        ticker.removeCallbacks(tick);
        ticker.post(tick);
    }

    private static boolean emptyReasoningNoted; // the "no reasoning text" line goes out once

    /** A dim note that the model sent no reasoning text, once per session, in place of a block. */
    private void noteEmptyThinkingOnce() {
        if (emptyReasoningNoted) {
            return;
        }
        emptyReasoningNoted = true;
        append("This model returned no reasoning text; thinking blocks stay hidden until it does.",
                K_NOTE, null, null, null);
    }


    // --- The chat as blocks -----------------------------------------------------------------------

    /** One piece of the conversation lands here: it is stored as a segment for the replays,
     * and painted as its own view, so every block starts on its own line by construction. */
    private void append(final String text, final String kind, final String extra, final String state, final String id) {
        if (K_MD.equals(kind) && text == null && extra != null) { // rendered elsewhere: live view only
            if (mdBlock != null) {
                mdBlock.append(extra);
            } else {
                addBlock(textView(extra, TEXT_COLOR, true, false), null, false);
            }
            scrollAfter();
            return;
        }
        if ((text == null || text.isEmpty()) && !K_THINK.equals(kind)) {
            return; // an empty thinking block still paints: its placeholder says why it is empty
        }
        String[] segment = {text, kind,
                extra == null ? "" : extra,
                state == null ? "" : state,
                id == null ? "" : id};
        java.util.List<String[]> dropped = new java.util.ArrayList<>();
        synchronized (SEGMENTS) {
            SEGMENTS.addLast(segment);
            segmentChars += Math.min(text.length(), 200);
            while (SEGMENTS.size() > MAX_SEGMENTS || segmentChars > MAX_SEGMENT_CHARS && SEGMENTS.size() > 1) {
                String[] dead = SEGMENTS.removeFirst();
                segmentChars -= Math.min(dead[0].length(), 200);
                dropped.add(dead);
            }
        }
        for (String[] dead : dropped) { // the live view keeps pace with the kept segments
            View view = blockOf.remove(dead);
            if (view != null) {
                if (view == mdBlock) {
                    mdBlock = null;
                            }
                chatList.removeView(view);
            }
        }
        paint(segment);
    }

    /** The kept chat, replayed into the fresh view after a rotation or a tab switch. */
    private void replaySegments() {
        markdown = new Md();
        mdBlock = null;
        synchronized (SEGMENTS) {
            for (String[] segment : SEGMENTS) {
                paint(segment);
            }
        }
        CharSequence rest = markdown.flush(); // a reply that ended inside a fence renders whole again
        if (rest.length() > 0) {
            if (mdBlock != null) {
                mdBlock.append(rest);
            } else {
                addBlock(textView(rest.toString(), TEXT_COLOR, true, false), null, false);
            }
        }
        scroll.post(() -> {
            scroll.fullScroll(View.FOCUS_DOWN);
            updateBottom();
        });
    }

    private void paint(final String[] segment) {
        final String text = segment[0], kind = segment[1];
        if (!K_MD.equals(kind)) { // a new block kind ends the reply that was being streamed
            mdBlock = null;
            }
        switch (kind) {
            case K_MD -> paintMd(segment, text);
            case K_TOOL -> paintCard(segment, segment[4], segment[3], segment[2]);
            case K_THINK -> paintCard(segment, segment[4], "ok", text); // the reasoning rides as the output
            case K_ACTION -> addBlock(planButtonView(), segment, false);
            case K_STATUS, K_NOTE, K_MODE -> addBlock(textView(text, MUTED_COLOR, false, true), segment, false);
            case K_ERROR -> addBlock(textView(text, ERROR_COLOR, true, false), segment, false);
            case K_ECHO -> addBlock(textView(text, ECHO_COLOR, true, false), segment, true);
            case K_MASKED -> addBlock(textView(text, MUTED_COLOR, true, false), segment, true);
            default -> addBlock(textView(text, TEXT_COLOR, true, false), segment, false);
        }
        scrollAfter();
    }

    /** A piece of the agent's reply: consecutive md segments stream into one block, so a
     * fenced block that arrives in pieces still renders as one. */
    private void paintMd(final String[] segment, final String text) {
        if (mdBlock == null) {
                TextView view = textView("", TEXT_COLOR, true, false);
            mdBlock = view;
            addBlock(view, segment, false);
        }
        CharSequence rendered = markdown.render(text);
        if (rendered.length() > 0) {
            mdBlock.append(rendered);
        }
    }

    private TextView textView(String text, int color, boolean selectable, boolean small) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(color);
        if (small) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11, FONT_SIZES[fontIndex] - 3));
            view.setTypeface(Typeface.MONOSPACE);
        } else {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, FONT_SIZES[fontIndex]);
        }
        view.setTextIsSelectable(selectable);
        if (selectable) {
            // selectable alone installs ArrowKeyMovementMethod, which never dispatches
            // ClickableSpan taps: the Copy buttons inside fenced code blocks would be dead.
            view.setMovementMethod(LinkMovementMethod.getInstance());
        }
        return view;
    }

    /** A block joins the list: every block is its own line, a gap opens before a new turn. */
    private void addBlock(View view, String[] segment, boolean turnGap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dip(turnGap ? 10 : 3), 0, 0);
        view.setLayoutParams(params);
        chatList.addView(view);
        if (segment != null) {
            blockOf.put(segment, view);
        }
    }

    // --- Tool cards: real views -------------------------------------------------------------------

    /** One call of a tool, or one thinking block, as a card: a stable header view and a stable
     * body view. Folding changes visibility only — it never re-appends text to the chat, which
     * is what doubled the content before. */
    private class ToolCard extends LinearLayout {
        final CardState st; // everything shown is decided here, host-tested in CardStateTest
        final TextView arrow, title, outcome, outputView, moreView, exitView;
        final LinearLayout body, buttons;
        String[] segment; // the segment this card paints, so its end state is replayed

        ToolCard(String id, String tool, String command, String output, String state) {
            super(MainActivity.this);
            st = new CardState(id, tool, command, output, state);
            setOrientation(LinearLayout.VERTICAL);
            setBackground(cardBackdrop());
            setPadding(dip(10), dip(4), dip(10), dip(6));

            LinearLayout head = new LinearLayout(MainActivity.this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setMinimumHeight(dip(48)); // the tap target the design asks for
            head.setPadding(0, dip(6), 0, dip(6));
            arrow = monoText(13, MUTED_COLOR);
            title = monoText(13, TEXT_COLOR);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleParams.setMargins(dip(6), 0, dip(6), 0);
            outcome = monoText(12, MUTED_COLOR);
            head.addView(arrow);
            head.addView(title, titleParams);
            head.addView(outcome);
            head.setOnClickListener(v -> {
                st.toggle();
                applyAll();
            });
            head.setOnLongClickListener(v -> { // the long-press that expands or collapses all
                toggleAllCards();
                return true;
            });
            addView(head);

            body = new LinearLayout(MainActivity.this);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(0, dip(6), 0, 0);
            View divider = new View(MainActivity.this);
            divider.setBackgroundColor(STROKE);
            body.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dip(1)));
            outputView = monoText(12, TEXT_COLOR);
            outputView.setBackground(wellBackdrop());
            outputView.setPadding(dip(8), dip(6), dip(8), dip(6));
            outputView.setTextIsSelectable(true);
            body.addView(outputView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            moreView = monoText(12, TAB_COLOR);
            moreView.setPadding(0, dip(6), 0, 0);
            moreView.setOnClickListener(v -> {
                st.fullOutput = !st.fullOutput;
                applyAll();
            });
            body.addView(moreView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            exitView = monoText(12, MUTED_COLOR);
            exitView.setPadding(0, dip(6), 0, 0);
            body.addView(exitView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            buttons = new LinearLayout(MainActivity.this);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            TextView cmdCopy = smallButton("⧉ Copy command");
            cmdCopy.setOnClickListener(v ->
                    copyText("Command", (st.terminal() ? "$ " : "") + nullSafe(st.command)));
            TextView outCopy = smallButton("⧉ Copy output");
            outCopy.setOnClickListener(v -> copyText("Output", nullSafe(st.output)));
            buttons.addView(cmdCopy);
            buttons.addView(outCopy);
            body.addView(buttons, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addView(body);
            applyAll();
        }

        /** The one place views change from state: fold by visibility, text by setText. */
        void applyAll() {
            arrow.setText(st.headerArrow());
            title.setText(st.headerTitle());
            String outcomeText = st.headerOutcome();
            outcome.setText(outcomeText);
            outcome.setTextColor(outcomeText.contains("✗") ? ERROR_COLOR
                    : outcomeText.contains("⬡") ? WARN_COLOR : OK_COLOR);
            title.setTextColor(st.thinking() ? THINK_COLOR : TEXT_COLOR);
            arrow.setTextColor(st.thinking() ? THINK_COLOR : MUTED_COLOR);
            boolean open = st.bodyVisible();
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            outputView.setText(st.thinking() ? st.thinkingText() : st.visibleOutput());
            outputView.setTextColor(st.thinking() ? THINK_COLOR : TEXT_COLOR);
            int more = st.moreLines();
            moreView.setText("▸ show " + more + " more lines");
            moreView.setVisibility(!st.thinking() && open && more > 0 ? View.VISIBLE : View.GONE);
            String exit = st.exitLine();
            exitView.setText(exit == null ? "" : exit);
            exitView.setVisibility(exit == null ? View.GONE : View.VISIBLE);
            exitView.setTextColor("ok".equals(st.state) ? MUTED_COLOR : ERROR_COLOR);
            boolean withButtons = !st.thinking() && open && !st.running();
            buttons.setVisibility(withButtons ? View.VISIBLE : View.GONE); // copy buttons only when open
        }

        void applyFontSize() {
            arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, FONT_SIZES[fontIndex] - 2);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, FONT_SIZES[fontIndex] - 2);
            outcome.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11, FONT_SIZES[fontIndex] - 3));
            outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11, FONT_SIZES[fontIndex] - 3));
            moreView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11, FONT_SIZES[fontIndex] - 3));
            exitView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11, FONT_SIZES[fontIndex] - 3));
        }
    }

    /** A well inside a card: where the output or the reasoning sits. */
    private GradientDrawable wellBackdrop() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(CARD_OUT_BG);
        drawable.setCornerRadius(dip(6));
        return drawable;
    }

    private TextView monoText(int sp, int color) {
        TextView view = new TextView(this);
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTypeface(Typeface.MONOSPACE);
        return view;
    }

    private TextView smallButton(String label) {
        TextView view = monoText(11, MUTED_COLOR);
        view.setText(label);
        view.setBackground(wellBackdrop());
        view.setPadding(dip(10), dip(6), dip(10), dip(6));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dip(6), dip(8), 0);
        view.setLayoutParams(params);
        return view;
    }

    private static String nullSafe(String text) {
        return text == null ? "" : text;
    }

    /** Paint a card: new ones join the list; known ones (the live start already painted them)
     * only take the newer state. */
    private void paintCard(final String[] segment, final String id, final String state, final String outputText) {
        boolean thinking = K_THINK.equals(segment[1]);
        ToolCard card = cards.get(id);
        if (card == null) {
            card = new ToolCard(id, thinking ? "thinking" : toolOf(id), thinking ? null : segment[0],
                    thinking ? segment[0] : outputText, state);
            if (thinking) {
                try {
                    card.st.took = Double.parseDouble(segment[2]);
                } catch (NumberFormatException ignored) {
                }
            }
            if (id != null && !id.isEmpty()) {
                cards.put(id, card);
            }
            addBlock(card, segment, false);
        } else {
            blockOf.put(segment, card); // the replay hands the segment over to the live card
        }
        card.segment = segment; // the ToolCard field: the replay sees the end state through it
        if (state != null && !state.isEmpty()) {
            card.st.state = state;
        }
        if (outputText != null && !outputText.isEmpty() && !card.st.running()) {
            card.st.output = outputText;
        }
        if ("run".equals(card.st.state)) {
            card.st.expanded = true; // a card is open while it runs, then folds, unless it failed
        } else if ("fail".equals(card.st.state) || card.st.timedOut() || "fail".equals(segment[3])) {
            card.st.expanded = true; // a failure stays open, so the error is visible
        }
        card.applyAll();
    }

    /** Which tool a card key belongs to: the key is `<tool>#<id>`. */
    private static String toolOf(String id) {
        int at = id == null ? -1 : id.indexOf('#');
        return at <= 0 ? "" : id.substring(0, at);
    }

    /** The output a running command has printed so far, into the open card. */
    private void cardLive(String id, String tail) {
        ToolCard card = cards.get(id);
        if (card == null || !card.st.running()) {
            return;
        }
        card.st.output = tail;
        card.applyAll();
    }

    /** A call ended: the card settles to its outcome, open when it failed. */
    private void cardEnd(String id, String state, double took, String outputText) {
        // Keep memory bounded: the card and its replay data hold the tail, not the whole output.
        if (outputText != null && outputText.length() > 20000) {
            outputText = "…(older output cut, " + (outputText.length() - 20000) + " chars)…\n"
                    + outputText.substring(outputText.length() - 20000);
        }
        ToolCard card = cards.get(id);
        if (card == null) { // its segment was dropped with the view: show the result as text
            append(outputText, K_TEXT, null, null, null);
            return;
        }
        card.st.state = state;
        card.st.took = took;
        card.st.output = outputText;
        card.st.expanded = "fail".equals(state) || card.st.timedOut();
        if (card.segment != null) {
            card.segment[2] = outputText; // the replay sees the end state, whatever happened since
            card.segment[3] = state;
        }
        card.applyAll();
    }

    /** Long-press on any card header: open every settled card, or fold them all. */
    private void toggleAllCards() {
        boolean anyClosed = false;
        for (ToolCard card : cards.values()) {
            if (!card.st.running() && !card.st.expanded) {
                anyClosed = true;
                break;
            }
        }
        for (ToolCard card : cards.values()) {
            if (card.st.running()) {
                continue;
            }
            card.st.expanded = anyClosed;
            card.applyAll();
        }
        Toast.makeText(this, anyClosed ? "Expanded all" : "Collapsed all", Toast.LENGTH_SHORT).show();
    }

    /** The button under a plan: switches to Build and runs the plan above. */
    private TextView planButtonView() {
        TextView view = new TextView(this);
        SpannableString span = new SpannableString("▶ Switch to Build and run this plan");
        span.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                if (!planMode()) {
                    return; // already switched: the replayed button does nothing
                }
                if (!looksLikePlan()) { // an old replayed button under a plain answer: no plan to run
                    chatNote("No plan found in this reply to run.");
                    return;
                }
                setMode(false, true);
                input.setText("Execute the plan above.");
                submit();
            }

            @Override
            public void updateDrawState(android.text.TextPaint ds) {
                ds.setColor(OK_COLOR);
                ds.setUnderlineText(false);
            }
        }, 0, span.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.setText(span);
        view.setMovementMethod(LinkMovementMethod.getInstance());
        view.setPadding(0, dip(10), 0, dip(10)); // a comfortable tap target
        return view;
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
