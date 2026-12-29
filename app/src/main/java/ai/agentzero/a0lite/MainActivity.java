package ai.agentzero.a0lite;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.text.Editable;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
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
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.IOException;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

import java.util.ArrayList;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {

    // The palette is the theme tokens of Theme.java (section E): dark default, light and
    // Dark navy, light, and system themes. These shorthands exist for the many call sites.
    private static int BG0() { return Theme.BG; }
    private static int SURFACE() { return Theme.SURFACE; }
    private static int SURFACE_WELL() { return Theme.SURFACE_WELL; }
    private static int CARD_BG() { return Theme.SURFACE; }
    private static int CARD_OUT_BG() { return Theme.SURFACE_WELL; }
    private static int STROKE() { return Theme.BORDER; }
    private static int TEXT_COLOR() { return Theme.TEXT; }
    private static int MUTED_COLOR() { return Theme.DIM; }
    private static int USER_BLOCK() { return Theme.USER_BLOCK; }
    private static int ERROR_COLOR() { return Theme.ERROR; }
    private static int ECHO_COLOR() { return Theme.LINK; }
    private static int OK_COLOR() { return Theme.ACCENT; }
    private static int WARN_COLOR() { return Theme.WARN; }
    private static int THINK_COLOR() { return Theme.THINK; }
    private static int TAB_COLOR() { return Theme.LINK; }

    private static final String WELCOME = "A0 Lite is ready. Configure a provider in Settings > Provider & model if this is your first run.";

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
    private static final String K_FILE = "file";      // a file card: agent-made or a sent attachment
    private static final String K_SUBAGENT = "subagent"; // [0]=record JSON [3]=status [4]=id
    private static final String K_PERMISSION = "permission"; // [0]=connector/tool [2]=arguments [3]=mode:status [4]=request id
    private static final String K_REPLY_ACTIONS = "reply_actions"; // one replayable row for the latest reply

    // The chat as segments: {text, kind, extra, state, id}, kept for the process's lifetime:
    // a rotation or a tab switch rebuilds the view, the conversation stays.
    private static final java.util.ArrayDeque<String[]> SEGMENTS = new java.util.ArrayDeque<>();
    private static int segmentChars = 0;
    private static final int MAX_SEGMENTS = 400;
    private static final int MAX_SEGMENT_CHARS = 60_000;

    private LinearLayout chatList; // one view per segment; cards fold by visibility, never by re-appending
    private final java.util.IdentityHashMap<String[], View> blockOf = new java.util.IdentityHashMap<>();
    private MdReply mdBlock; // the reply being streamed: consecutive md segments land in one view
    private final java.util.HashMap<String, ToolCard> cards = new java.util.HashMap<>();
    private final java.util.HashMap<String, PermissionCard> permissionCards = new java.util.HashMap<>();
    private final java.util.HashMap<String, SubagentCard> subagentCards = new java.util.HashMap<>();
    private EditText input;
    private static final int REQ_VOICE = 5381;
    private ScrollView scroll;
    private ImageView jumpLatest;
    private TextView workIndicator;
    private ImageView sendButton; // Send, or STOP (red) while an answer or command runs
    private TextView titleBar;
    private LinearLayout drawer;
    private View drawerScrim;
    private LinearLayout historyList;
    private EditText drawerSearch;
    private View emptyState;
    private TextView emptyProvider;
    private LinearLayout settingsList;
    private LinearLayout settingsPair;
    private int settingsRevision;
    private TextView aboutText;
    private final WideLayout wideLayout = new WideLayout(this);
    private String connectorPayload;
    private LinearLayout connectorList;
    private View closingConnectorPage;
    private LinearLayout toolsList;
    private View[] overlayPages = new View[9]; // skills, instructions, connectors, settings, about, tools, library, terminal, browser
    private LinearLayout libraryList;
    private final java.util.HashMap<String, String> libraryDocs = new java.util.HashMap<>();
    private LinearLayout libraryChips;
    private EditText librarySearch;
    private volatile String libraryJson = "";   // the catalog payload as last fetched, "" = not loaded
    private String installedJson = ""; // connectors_list as of the library's last fetch
    private String libraryCategory = "All"; // the selected chip
    private String libraryDetailId = "";    // the expanded library card, "" = none
    private static volatile String pendingOauthId = ""; // survives rotation, like turnBusy
    private static volatile String pendingOauthCallback = ""; // a0lite:// redirect that beat Python's boot
    private static String handledLaunchOauthUri = ""; // the launch redirect handled, so a recreate does not repeat it
    private static final String OAUTH_CALLBACK = "a0lite://oauth/callback";
    private GithubDeviceFlow githubDeviceFlow; // the visible device-code dialog and its poller
    private static volatile boolean turnBusy; // static: survives rotation; Python re-asserts it anyway
    private static volatile boolean stopPressed; // STOP was pressed, or the session ended under the turn: the busy(false) that follows is not a success
    private TouchFeedback touchFeedback;
    private View touchTarget;
    private float touchDownX, touchDownY;
    private TextView chipThinking;
    private TextView chipMode;
    private PyObject boot;
    private PyObject manage;
    private TerminalEngine terminalEngine;
    private java.util.concurrent.Future<?> terminalSetupFuture;
    private AlertDialog terminalDialog;
    private TextView terminalDialogStatus;
    private TextView terminalDialogDiagnose;
    private ProgressBar terminalDialogProgress;
    private Button terminalDialogCancel;
    private final UpdateManager updateManager = new UpdateManager();
    private boolean updateCheckInFlight;
    private AlertDialog updateDialog;
    private AlertDialog downloadDialog;
    private File pendingUpdateInstall;
    private Md markdown; // the renderer, replayed and continued in order with the segments

    // --- Terminal page ----------------------------------------------------------------------------
    // The transcript lives in Python (a0lite_android/term_ui.py); this side polls it and paints.
    private static final int PAGE_TERMINAL = 7;
    private static final int PAGE_BROWSER = 8;
    private static final int TERMINAL_MAX_CHARS = 120_000; // the painted buffer is trimmed beyond this
    private TextView terminalCwd;
    private TextView terminalPrompt;
    private TextView terminalOutput;
    private ScrollView terminalScroll;
    private EditText terminalInput;
    private ImageView terminalSend;
    private final SpannableStringBuilder terminalSpans = new SpannableStringBuilder();
    private boolean terminalRunning;
    private boolean terminalPolling;
    private boolean terminalNeedSync = true; // the next poll takes a full snapshot (since 0)
    private int terminalSeq; // the highest transcript entry id painted
    private int terminalEpoch; // bumped in onDestroy: a poll in flight drops its result
    private final Handler terminalTicker = new Handler(Looper.getMainLooper());
    private final Runnable terminalTick = new Runnable() {
        public void run() {
            terminalPoll();
        }
    };

    // --- Browser page -----------------------------------------------------------------------------
    private EditText browserUrl;
    private TextView browserEmpty;
    private android.widget.ProgressBar browserProgress;
    private WebView browserView;
    private BrowserBridge browserBridge;
    private AgentCursorView agentCursor;
    private boolean returnToBrowser;
    private final ReadAloud readAloud = new ReadAloud();
    private ImageView browserStop;
    private static volatile boolean browserAgentBusy;
    private static volatile String pendingAgentToolPayload = "";

    // Session state lives with the process, not the Activity: a rotation rebuilds the
    // views, the Python session goes on, and the new views show what it says next.
    private static volatile boolean ready;
    private static volatile boolean sessionEnded;
    private static boolean bootStarted;
    private static volatile boolean terminalVersionCheckStarted;
    private static MainActivity current; // the activity whose views the Python bridge paints into
    private static boolean spikeProcessSeen; // survives rotation, not a fresh process
    private boolean previousSpikeUnfinished;

    private LinearLayout skillList;
    private EditText instructions;
    private TextView instructionsCount;
    private boolean instructionsDirty;
    private boolean settingsGroupStart; // true right after a section header: no divider before its first row
    private boolean loadingInstructions; // true while the editor is filled from disk, not typed in

    // SP units retain Android's system fontScale; these are slightly tighter than before.
    private static final int[] FONT_SIZES = {13, 15, 17}; // sp, small to large; 15sp body default
    private static final String PREFS = "ui";
    private static final String PREF_TOOL_TIMEOUT = "tool_timeout"; // connector calls, seconds
    private static final String PREF_FREE_MODELS = "free_models"; // model picker: list free models only
    private static final String PREF_FONT = "font_size";
    private static final String PREF_FONT_FAMILY = "font_family";
    private static final String PREF_THINKING = "thinking";
    private static final String PREF_MODE = "mode";
    private static final String PREF_UPDATE_AUTO = "update_auto";
    private static final String PREF_UPDATE_PRERELEASE = "update_prerelease";
    private static final String[] THINKING_LEVELS = {"default", "low", "medium", "high", "max"};
    // the provider picker's fixed "Add gateway..." row: a tag no provider name can carry
    // (names are slugs of [a-z0-9_-], this starts with a control character)
    private static final String GATEWAY_ROW_TAG = "\u0000add-gateway";
    private int fontIndex = 1;
    private Typeface fontTypeface = Typeface.create("sans-serif", Typeface.NORMAL);

    private boolean atBottom = true;
    private boolean jumpShown; // desired jump-button state, separate from its fade animation
    private boolean scrollingToBottom; // suppress jump-button flicker during programmatic scrolling
    private boolean suppressScrollMotion; // replay/rotation positioning is intentionally instant
    private boolean replayScrollRequested; // coalesce replay scrolling into one instant pass
    private boolean followBottom = true; // the latest scrollAfter request's follow preference
    private String lastUserText; // for the retry action under the last reply // the user reads the latest: new output may scroll
    private static int thinkSeq = 0; // static: a rotation replays old "think#N" ids, so counting must not restart
    private boolean replaying; // true while the transcript is being rebuilt: entrances stay off
    private boolean archiveReplay; // true from clearView until replayDone: archive rows stay still
    private int sendModeState = -1; // -1 means the first paint of a new Activity: no replay animation
    private int terminalSendState = -1;
    private boolean planOffered; // one switch-to-Build button per turn
    private static final String PREF_BROWSER_HOME = "browser_home_each_turn";
    private static final String BROWSER_HOME = "https://duckduckgo.com/";

    private final Handler ticker = new Handler(Looper.getMainLooper());
    private android.animation.ValueAnimator pulseAnim; // the thinking label's breathing
    private android.animation.ValueAnimator floatAnim; // the home logo's gentle float
    private GradientDrawable pillField; // the composer pill's outline, swapped on focus
    private static long thinkingSince; // static: a rotation mid-thinking keeps the timer, instead of aging 55 years
    private final Runnable tick = new Runnable() {
        public void run() {
            if (workIndicator == null) {
                return;
            }
            long seconds = (System.currentTimeMillis() - thinkingSince) / 1000;
            workIndicator.setText("Thinking… " + seconds + "s");
            thinkingIcon();
            ticker.postDelayed(this, 1000);
        }
    };
    private final Runnable subagentTick = new Runnable() {
        public void run() {
            boolean any = false;
            for (SubagentCard card : subagentCards.values()) {
                if (card.st.running()) {
                    card.applyMeta();
                    any = true;
                }
            }
            if (any && !isFinishing() && !isDestroyed()) {
                ticker.postDelayed(this, 1000);
            }
        }
    };

    private static double nowSeconds() {
        return System.currentTimeMillis() / 1000.0;
    }

    private static final int PICK_SKILL_FILE = 7001;
    private static final int PICK_FONT_FILE = 7002;
    private String pendingSkillName = ""; // the Add dialog the picked file belongs to
    private AlertDialog addDialog; // that dialog, dismissed once the file installed

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // a light Android theme in light mode, so switches, dialogs and lists match the tokens
        setTheme(Theme.isDark(this) ? R.style.AppTheme : R.style.AppThemeLight);
        super.onCreate(savedInstanceState);
        current = this; // before anything can paint: writes from now on land here
        boolean firstSpikeActivity = isSpikeBuild() && !spikeProcessSeen;
        if (isSpikeBuild()) spikeProcessSeen = true;
        previousSpikeUnfinished = firstSpikeActivity && spikeRunUnfinished(spikeLogFile());
        spikeLog("MainActivity.onCreate");
        if (savedInstanceState != null) {
            pendingSkillName = savedInstanceState.getString("pendingSkillName", "");
        }
        Theme.refresh(this); // before any view paints: the tokens every color reads
        setContentView(R.layout.activity_main);
        installSpikeDiagnostics();
        ViewGroup content = findViewById(android.R.id.content);
        touchFeedback = new TouchFeedback(this);
        content.addView(touchFeedback, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        touchFeedback.bringToFront();
        Sounds.init(this); // the four subtle UI sounds, preloaded: released in onDestroy
        getWindow().setStatusBarColor(Theme.BG);
        getWindow().setNavigationBarColor(Theme.BG);
        findViewById(android.R.id.content).setBackground(Glass.screen(this));
        Glass.windowBlur(getWindow(), false);
        CrashReporter.configure(BuildConfig.CRASH_REPO, BuildConfig.CRASH_TOKEN);
        CrashReporter.install();
        checkUncleanExit();
        chatList = findViewById(R.id.chat_list);
        input = findViewById(R.id.input);
        ImageView mic = new ImageView(this);
        mic.setImageResource(R.drawable.ic_mic);
        mic.setColorFilter(TEXT_COLOR());
        mic.setContentDescription("Voice input");
        mic.setPadding(dip(10), dip(10), dip(10), dip(10));
        mic.setOnClickListener(v -> {
            // Android's speech activity owns microphone access, only after a tap.
            Intent voice = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            voice.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            try {
                startActivityForResult(voice, REQ_VOICE);
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                android.widget.Toast.makeText(this, "Voice input unavailable on this device", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout bar = (LinearLayout) input.getParent();
        bar.addView(mic, bar.indexOfChild(input) + 1, new LinearLayout.LayoutParams(dip(42), dip(42)));
        scroll = findViewById(R.id.scroll);
        installChatInsets();
        jumpLatest = findViewById(R.id.jump_latest);
        workIndicator = findViewById(R.id.work_indicator);
        chipThinking = findViewById(R.id.chip_thinking);
        chipMode = findViewById(R.id.chip_mode);
        chipThinking.setBackground(Glass.surface(this, 18));
        chipMode.setBackground(Glass.surface(this, 18));
        sendButton = findViewById(R.id.send);
        attachScroll = findViewById(R.id.attach_scroll);
        attachChips = findViewById(R.id.attach_chips);
        findViewById(R.id.attach).setOnClickListener(v -> attachMenu());
        applySendMode(); // a rotation mid-turn must not leave a green Send that would stop the turn
        markdown = new Md();

        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        fontIndex = Math.max(0, Math.min(FONT_SIZES.length - 1, prefs.getInt(PREF_FONT, 1)));
        fontTypeface = loadFontTypeface(prefs.getString(PREF_FONT_FAMILY, "sans-serif"));
        if (isSpikeBuild()) new Handler(Looper.getMainLooper()).post(() -> showSpikeCrashIfPresent());
        chipThinking.setText(labelOf(prefs.getString(PREF_THINKING, "default")));
        leadingIcon(chipThinking, R.drawable.ic_thinking_bolt, THINK_COLOR(), 12);
        applyModeChip(prefs.getString(PREF_MODE, "build"));
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> updateBottom());
        jumpLatest.setOnClickListener(v -> {
            atBottom = true;
            setJumpVisible(false, true);
            scrollAfter();
        });
        replaySegments();

        // The tab bar is gone (item 32): the drawer and full-screen pages replace it.
        skillList = findViewById(R.id.skill_list);
        instructions = findViewById(R.id.instructions);
        instructionsCount = findViewById(R.id.instructions_count);
        titleBar = findViewById(R.id.title);
        drawer = findViewById(R.id.drawer);
        drawerScrim = findViewById(R.id.drawer_scrim);
        historyList = findViewById(R.id.history_list);
        drawerSearch = findViewById(R.id.drawer_search);
        // Edge-to-edge devices draw the drawer under the gesture bar: pad the scroll column by
        // the system-bar inset so the last nav row (About) is never cut off.
        View drawerBody = findViewById(R.id.drawer_scroll_body);
        if (drawerBody != null) {
            final int drawerBaseBottom = drawerBody.getPaddingBottom();
            drawerBody.setOnApplyWindowInsetsListener((v, insets) -> {
                int bottom = Build.VERSION.SDK_INT >= 30
                        ? insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom
                        : insets.getSystemWindowInsetBottom();
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(),
                        drawerBaseBottom + Math.max(0, bottom));
                return insets;
            });
        }
        emptyState = findViewById(R.id.empty_state);
        LinearLayout suggestions = new LinearLayout(this);
        suggestions.setGravity(android.view.Gravity.CENTER_HORIZONTAL); // CENTER clipped the chips
        for (String label : new String[]{"Search the web", "Run a command", "Explain a file"}) {
            TextView chip = new TextView(this);
            chip.setText(label);
            chip.setGravity(android.view.Gravity.CENTER);
            chip.setTextSize(12);
            chip.setTextColor(TEXT_COLOR());
            chip.setBackground(Glass.surface(this, Theme.RADIUS_CARD));
            chip.setPadding(dip(6), dip(5), dip(6), dip(5));
            chip.setMinHeight(dip(44));
            chip.setOnClickListener(v -> insertDraft(label + ": "));
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
            cell.setMargins(dip(3), dip(8), dip(3), 0);
            suggestions.addView(chip, cell);
        }
        ((LinearLayout) emptyState).addView(suggestions);
        emptyProvider = findViewById(R.id.empty_provider);
        settingsList = findViewById(R.id.settings_list);
        aboutText = findViewById(R.id.about_text);
        connectorList = findViewById(R.id.connector_list);
        overlayPages[0] = findViewById(R.id.page_skills);
        overlayPages[1] = findViewById(R.id.page_instructions);
        overlayPages[2] = findViewById(R.id.page_connectors);
        overlayPages[3] = findViewById(R.id.page_settings);
        overlayPages[4] = findViewById(R.id.page_about);
        toolsList = findViewById(R.id.tools_list);
        overlayPages[5] = findViewById(R.id.page_tools);
        libraryList = findViewById(R.id.library_list);
        libraryChips = findViewById(R.id.library_chips);
        librarySearch = findViewById(R.id.library_search);
        overlayPages[6] = findViewById(R.id.page_library);
        overlayPages[PAGE_TERMINAL] = findViewById(R.id.page_terminal);
        overlayPages[PAGE_BROWSER] = findViewById(R.id.page_browser);
        findViewById(R.id.menu_button).setOnClickListener(v -> openDrawer(true));
        drawerScrim.setOnClickListener(v -> openDrawer(false));
        findViewById(R.id.drawer_new_chat).setOnClickListener(v -> {
            openDrawer(false);
            requestNewChat();
        });
        findViewById(R.id.nav_skills).setOnClickListener(v -> showPage(0));
        findViewById(R.id.nav_instructions).setOnClickListener(v -> showPage(1));
        findViewById(R.id.nav_connectors).setOnClickListener(v -> showPage(2));
        findViewById(R.id.nav_settings).setOnClickListener(v -> showPage(3));
        findViewById(R.id.nav_terminal).setOnClickListener(v -> showPage(PAGE_TERMINAL));
        findViewById(R.id.nav_browser).setOnClickListener(v -> showPage(PAGE_BROWSER));
        findViewById(R.id.connector_add).setOnClickListener(v -> connectorForm(null, "", null));
        findViewById(R.id.connector_custom).setOnClickListener(v -> connectorForm(null, "", null));
        findViewById(R.id.connector_browse).setOnClickListener(v -> showPage(6));
        findViewById(R.id.nav_about).setOnClickListener(v -> showPage(4));
        int[] backs = {R.id.back_skills, R.id.back_instructions, R.id.back_connectors,
                R.id.back_settings, R.id.back_about, R.id.back_tools, R.id.back_library,
                R.id.back_terminal, R.id.back_browser};
        for (int id : backs) {
            findViewById(id).setOnClickListener(v -> {
                if (closingConnectorPage == null) showPage(id == R.id.back_library ? 2 : -1);
            });
        }
        findViewById(R.id.overflow).setOnClickListener(v -> overflowMenu());
        findViewById(R.id.new_chat).setOnClickListener(v -> requestNewChat());
        chipThinking.setOnClickListener(v -> thinkingDialog());
        chipMode.setOnClickListener(v -> modeDialog());
        drawerSearch.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s2, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s2, int a, int b, int c) {
                refreshHistory();
            }

            public void afterTextChanged(Editable s2) {
            }
        });

        // The library search filters client-side: the catalog is already on the phone.
        librarySearch.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
                renderLibrary();
            }

            public void afterTextChanged(Editable s) {
            }
        });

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
        setupTerminal(); // bind the page fields first, so paintChrome reaches them all
        setupBrowser();
        paintChrome(); // after every page view is bound, so the theme tokens reach them all
        wideLayout.update(getResources().getConfiguration());
        applyFontFamilyTree(content);
        watchFontFamilyTree(content);

        sendButton.setOnClickListener(v -> submit());

        if (!Python.isStarted()) {
            Python.start(new AndroidPlatform(getApplicationContext()));
        }
        manage = Python.getInstance().getModule("a0lite_android.manage");
        boot = Python.getInstance().getModule("a0lite_android.boot");
        terminalEngine = TerminalEngine.active();
        if (terminalEngine == null) terminalEngine = new TerminalEngine(this);
        scheduleTerminalVersionCheck();
        Secrets.init(this); // the Keystore-backed store Python's connector backend calls into
        Intent launch = getIntent(); // a cold start from an a0lite:// OAuth redirect lands here
        if (launch != null && launch.getData() != null
                && !launch.getData().toString().equals(handledLaunchOauthUri)) {
            handledLaunchOauthUri = launch.getData().toString();
            dispatchOauthCallback(launch.getData());
        }
        Bridge bridge = new Bridge();
        if (bootStarted) {
            // A rotation or a recreate, not a first launch: the session keeps running,
            // only its output is aimed at the new views. Starting it again would not.
            boot.callAttr("reattach", bridge);
        } else {
            bootStarted = true;
            new Thread(() -> boot.callAttr("start", getFilesDir().getAbsolutePath(), bridge, BuildConfig.VERSION_NAME), "a0lite").start();
        }
        publishShortcuts();
        if (!receiveShare(launch)) {
            if (savedInstanceState == null) runShortcut(launch, 0);
            dispatchAgentToolIntent(launch);
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> checkForUpdates(false, false), 1800);
        if (previousSpikeUnfinished) new Handler(Looper.getMainLooper()).postDelayed(() -> { if (!new File(getFilesDir(), "spike-crash.txt").isFile()) showSpikeReport("Last run did not finish\n\n" + readSpikeFile(spikeLogFile())); }, 400);
    }

    // --- Font size --------------------------------------------------------------------------------

    /**
     * Every color of the static chrome comes from the theme tokens here, so a theme change
     * (Dark / Light / System) is a recreate away. Shapes stay in the XML.
     */
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        // An outgoing page is still visible. Do not let a tap activate one of its controls.
        if (closingConnectorPage != null && event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
            return true;
        }
        if (touchFeedback != null && Motion.enabled(this)) {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                ViewGroup content = findViewById(android.R.id.content);
                int[] origin = new int[2];
                content.getLocationOnScreen(origin);
                float x = event.getRawX() - origin[0];
                float y = event.getRawY() - origin[1];
                touchDownX = event.getRawX();
                touchDownY = event.getRawY();
                touchTarget = Motion.clickableAt(content, x, y);
                if (touchTarget != null) touchFeedback.pulse(x, y);
                Motion.press(touchTarget, true);
            } else if (action == android.view.MotionEvent.ACTION_MOVE
                    || action == android.view.MotionEvent.ACTION_POINTER_DOWN
                    || action == android.view.MotionEvent.ACTION_CANCEL) {
                int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
                if (action != android.view.MotionEvent.ACTION_MOVE
                        || Math.abs(event.getRawX() - touchDownX) > slop
                        || Math.abs(event.getRawY() - touchDownY) > slop) {
                    Motion.cancelPress(touchTarget);
                    touchTarget = null;
                    touchFeedback.cancel();
                }
            } else if (action == android.view.MotionEvent.ACTION_UP) {
                if (touchTarget != null) {
                    Sounds.play(this, Sounds.TAP); // a confirmed click only: sound beside the halo
                }
                Motion.press(touchTarget, false);
                touchTarget = null;
            }
        } else {
            Motion.cancelPress(touchTarget);
            touchTarget = null;
            if (touchFeedback != null) touchFeedback.cancel();
        }
        return super.dispatchTouchEvent(event);
    }

    private void paintChrome() {
        findViewById(android.R.id.content).setBackground(Glass.screen(this));
        Glass.windowBlur(getWindow(), false);
        screenEdgeMargins(findViewById(R.id.top_bar));
        screenEdgeMargins(drawer);
        chatList.setPadding(dip(Theme.SPACE_L), dip(Theme.SPACE_S),
                dip(Theme.SPACE_L), dip(Theme.SPACE_XL));
        int[][] colored = {
                {R.id.top_bar, Color.TRANSPARENT}, {R.id.divider_top, STROKE()},
                {R.id.page_skills, BG0()}, {R.id.page_instructions, BG0()},
                {R.id.page_settings, BG0()}, {R.id.page_about, BG0()},
                {R.id.page_connectors, BG0()}, {R.id.page_library, BG0()},
                {R.id.page_tools, BG0()}, {R.id.page_terminal, BG0()}, {R.id.page_browser, BG0()},
                {R.id.divider_skills, STROKE()}, {R.id.divider_instructions, STROKE()},
                {R.id.divider_settings, STROKE()}, {R.id.divider_about, STROKE()},
                {R.id.divider_connectors, STROKE()}, {R.id.divider_library, STROKE()},
                {R.id.divider_tools, STROKE()}, {R.id.divider_terminal, STROKE()},
                {R.id.divider_browser, STROKE()},
                {R.id.attach_scroll, Color.TRANSPARENT},
                {R.id.drawer, Color.TRANSPARENT}, {R.id.drawer_scrim, 0xE6000000},
        };
        for (int[] pair : colored) {
            View v = findViewById(pair[0]);
            if (v != null) {
                v.setBackgroundColor(pair[1]);
            }
        }
        Glass.apply(findViewById(R.id.top_bar), this, 24, true);
        Glass.apply(findViewById(R.id.drawer), this, 28, true);
        findViewById(R.id.drawer).setElevation(dip(12));
        Glass.hideScrollbars(findViewById(android.R.id.content));
        // the overlay pages' header titles and back arrows take the theme text colour
        for (int pageId : new int[]{R.id.page_skills, R.id.page_instructions, R.id.page_connectors,
                R.id.page_settings, R.id.page_about, R.id.page_tools, R.id.page_library,
                R.id.page_terminal, R.id.page_browser}) {
            View page = findViewById(pageId);
            page.setPadding(dip(Theme.SPACE_L), dip(Theme.SPACE_S),
                    dip(Theme.SPACE_L), dip(Theme.SPACE_S));
            if (page instanceof android.view.ViewGroup && ((android.view.ViewGroup) page).getChildCount() > 0) {
                View header = ((android.view.ViewGroup) page).getChildAt(0);
                if (header instanceof android.view.ViewGroup) {
                    android.view.ViewGroup row = (android.view.ViewGroup) header;
                    Glass.apply(row, this, Theme.RADIUS_PILL, true);
                    for (int i = 0; i < row.getChildCount(); i++) {
                        View child = row.getChildAt(i);
                        if (child instanceof TextView) {
                            ((TextView) child).setTextColor(TEXT_COLOR());
                        }
                    }
                }
            }
        }
        // The page owns the 16dp screen edge; list content must not add another inset.
        for (int id : new int[]{R.id.skill_list, R.id.settings_list, R.id.connector_list,
                R.id.library_list, R.id.tools_list}) {
            View list = findViewById(id);
            if (list != null) {
                list.setPadding(0, list.getPaddingTop(), 0, list.getPaddingBottom());
            }
        }
        View divider = findViewById(R.id.divider_top);
        if (divider != null) {
            divider.setBackgroundColor(STROKE());
        }
        ImageView menu = findViewById(R.id.menu_button);
        if (menu != null) {
            menu.setColorFilter(TEXT_COLOR());
        }
        ImageView more = findViewById(R.id.overflow);
        if (more != null) {
            more.setColorFilter(TEXT_COLOR());
        }
        ImageView newChat = findViewById(R.id.new_chat);
        if (newChat != null) {
            newChat.setColorFilter(OK_COLOR());
        }
        ImageView addConnector = findViewById(R.id.connector_add);
        if (addConnector != null) {
            addConnector.setColorFilter(TEXT_COLOR());
        }
        if (titleBar != null) {
            titleBar.setTextColor(TEXT_COLOR());
        }
        jumpLatest.setBackground(Glass.surface(this, Theme.RADIUS_CARD, true));
        jumpLatest.setClipToOutline(true);
        jumpLatest.setElevation(dip(3));
        jumpLatest.setColorFilter(TEXT_COLOR());
        chipThinking.setBackground(Glass.surface(this, 18));
        chipMode.setBackground(Glass.surface(this, 18));
        chipThinking.setTextColor(WARN_COLOR());
        chipMode.setTextColor("plan".equals(getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PREF_MODE, "build")) ? WARN_COLOR() : OK_COLOR());
        workIndicator.setTextColor(MUTED_COLOR());
        // The floating composer: a translucent pill with a soft edge and elevation fallback.
        GradientDrawable field = Glass.surface(this, 30, true);
        LinearLayout inputPill = findViewById(R.id.input_pill);
        if (inputPill != null) {
            screenEdgeMargins(inputPill);
            inputPill.setBackground(field);
            inputPill.setClipToOutline(true);
            inputPill.setElevation(dip(4));
        }
        pillField = field;
        input.setOnFocusChangeListener((v, has) -> { // the pill lights up purple while typing
            if (pillField != null) {
                pillField.setStroke(dip(1), has ? Theme.ACCENT : STROKE());
                inputPill.invalidate();
            }
        });
        input.setTextColor(TEXT_COLOR());
        input.setHintTextColor(MUTED_COLOR());
        ImageView attach = findViewById(R.id.attach);
        attach.setColorFilter(TEXT_COLOR());
        GradientDrawable attachBg = Glass.well(this, Theme.RADIUS_CARD);
        attachBg.setShape(GradientDrawable.OVAL);
        attach.setBackground(attachBg);
        applySendMode();
        // Pages, drawer rows, empty state.
        TextView[] navRows = {findViewById(R.id.nav_skills), findViewById(R.id.nav_instructions),
                findViewById(R.id.nav_terminal), findViewById(R.id.nav_browser),
                findViewById(R.id.nav_connectors), findViewById(R.id.nav_settings),
                findViewById(R.id.nav_about)};
        for (TextView row : navRows) {
            if (row != null) {
                row.setTextColor(TEXT_COLOR());
            }
        }
        LinearLayout undoBar = findViewById(R.id.history_undo_bar);
        if (undoBar != null) {
            Glass.apply(undoBar, this, 18, true);
            ((TextView) undoBar.findViewById(R.id.history_undo_text)).setTextColor(MUTED_COLOR());
            TextView undo = undoBar.findViewById(R.id.history_undo);
            undo.setTextColor(OK_COLOR());
        }
        skillAddPaint();
        paintPill(findViewById(R.id.drawer_new_chat), true);
        TextView welcome = findViewById(R.id.empty_welcome);
        if (welcome != null) {
            welcome.setTextColor(TEXT_COLOR());
        }
        if (emptyProvider != null) {
            emptyProvider.setTextColor(MUTED_COLOR());
        }
        if (aboutText != null) {
            aboutText.setTextColor(TEXT_COLOR());
        }
        // every back arrow, from the shared style ids
        for (int id : new int[]{R.id.back_skills, R.id.back_instructions, R.id.back_connectors,
                R.id.back_settings, R.id.back_about, R.id.back_tools, R.id.back_library,
                R.id.back_terminal, R.id.back_browser}) {
            ImageView arrow = findViewById(id);
            if (arrow != null) {
                arrow.setColorFilter(TEXT_COLOR());
            }
        }
        for (int id : new int[]{R.id.drawer_search, R.id.input, R.id.instructions,
                R.id.terminal_input, R.id.browser_url}) {
            EditText box = findViewById(id);
            if (box != null) {
                box.setTextColor(TEXT_COLOR());
                box.setHintTextColor(MUTED_COLOR());
            }
        }
        if (drawerSearch != null) {
            drawerSearch.setBackground(searchWell());
            drawerSearch.setPadding(dip(Theme.SPACE_M), 0, dip(Theme.SPACE_M), 0);
        }
        paintTerminalAndBrowser();
        applyFontSize(); // chat blocks repaint with the new tokens
    }

    /** The Terminal and Browser pages' colours, from the same tokens as the rest of the chrome. */
    private void paintTerminalAndBrowser() {
        if (terminalCwd != null) {
            terminalCwd.setTextColor(MUTED_COLOR());
        }
        if (terminalOutput != null) {
            terminalOutput.setTextColor(TEXT_COLOR());
        }
        if (terminalPrompt != null) {
            terminalPrompt.setTextColor(OK_COLOR());
        }
        if (terminalInput != null) {
            terminalInput.setTextColor(TEXT_COLOR());
            terminalInput.setHintTextColor(MUTED_COLOR());
        }
        View terminalBar = findViewById(R.id.terminal_bar);
        if (terminalBar != null) {
            terminalBar.setBackground(inputWell());
            terminalBar.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_XS),
                    dip(Theme.SPACE_XS), dip(Theme.SPACE_XS));
        }
        for (int id : new int[]{R.id.terminal_clear, R.id.terminal_reset, R.id.browser_reload, R.id.browser_home}) {
            ImageView icon = findViewById(id);
            if (icon != null) {
                icon.setColorFilter(TEXT_COLOR());
            }
        }
        paintTerminalSend();
        if (browserUrl != null) {
            browserUrl.setBackground(searchWell());
            browserUrl.setPadding(dip(Theme.SPACE_M), 0, dip(Theme.SPACE_M), 0);
        }
        if (browserEmpty != null) {
            browserEmpty.setTextColor(MUTED_COLOR());
        }
        if (browserProgress != null) {
            browserProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(OK_COLOR()));
            browserProgress.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(SURFACE_WELL()));
        }
        if (browserView != null) {
            browserView.setBackgroundColor(BG0());
        }
        paintBrowserPage();
        paintBrowserReload(); // last: the reload/Go icon follows the painted bar and page
    }

    private void skillAddPaint() {
        paintPill(findViewById(R.id.skill_add), true);
        paintPill(findViewById(R.id.instructions_save), true);
        paintPill(findViewById(R.id.instructions_reset), false);
        Button browse = findViewById(R.id.connector_browse);
        paintPill(browse, true);
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(dip(26));
        fill.setColor(Theme.TEXT);
        browse.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Theme.DIM), fill, null));
        browse.setTextColor(Theme.BG);
        paintPill(findViewById(R.id.connector_custom), false);
        if (instructionsCount != null) {
            instructionsCount.setTextColor(MUTED_COLOR());
        }
        if (instructions != null) {
            instructions.setTextColor(TEXT_COLOR());
            instructions.setHintTextColor(MUTED_COLOR());
            instructions.setBackground(inputWell());
            instructions.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                    dip(Theme.SPACE_M), dip(Theme.SPACE_S));
        }
        TextView note = findViewById(R.id.instructions_note);
        if (note != null) {
            note.setTextColor(MUTED_COLOR());
        }
        if (librarySearch != null) {
            android.graphics.drawable.Drawable lens = getDrawable(R.drawable.ic_search).mutate();
            lens.setTint(MUTED_COLOR());
            lens.setBounds(0, 0, dip(20), dip(20));
            librarySearch.setCompoundDrawablesRelative(lens, null, null, null);
            librarySearch.setCompoundDrawablePadding(dip(8));
            librarySearch.setTextColor(TEXT_COLOR());
            librarySearch.setHintTextColor(MUTED_COLOR());
            librarySearch.setBackground(searchWell()); // the page search matches the dialog wells
            librarySearch.setPadding(dip(Theme.SPACE_M), 0, dip(Theme.SPACE_M), 0);
        }
    }

    /** A flat pill in the theme tokens: accent-tinted for the main action, a bordered well otherwise. */
    private void paintPill(Button button, boolean primary) {
        if (button == null) {
            return;
        }
        android.content.res.ColorStateList ripple =
                android.content.res.ColorStateList.valueOf(Theme.ACCENT_SOFT);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                ripple, pillShape(primary), pillShape(primary)));
        button.setTextColor(TEXT_COLOR());
        button.setAllCaps(false);
        button.setStateListAnimator(null);
        button.setMinimumHeight(dip(48));
    }

    private GradientDrawable pillShape(boolean primary) {
        return primary ? Glass.accent(this, Theme.RADIUS_PILL)
                : Glass.surface(this, Theme.RADIUS_PILL);
    }

    /** The rounded well of a page search box. */
    private android.graphics.drawable.Drawable searchWell() {
        return Glass.well(this, Theme.RADIUS_WELL);
    }

    /** A platform Switch tinted with the theme tokens, so dark navy and light agree. */
    private android.widget.Switch themedSwitch(boolean checked, String description) {
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(checked);
        sw.setContentDescription(description);
        android.content.res.ColorStateList thumb = new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{Theme.ACCENT, MUTED_COLOR()});
        android.content.res.ColorStateList track = new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{Theme.ACCENT_SOFT, STROKE()});
        sw.setThumbTintList(thumb);
        sw.setTrackTintList(track);
        return sw;
    }

    /** The card backdrop with a ripple, for rows that are tapped as a whole. */
    private android.graphics.drawable.Drawable cardClickBackdrop() {
        android.content.res.ColorStateList ripple =
                android.content.res.ColorStateList.valueOf(Theme.ACCENT_SOFT);
        return new android.graphics.drawable.RippleDrawable(ripple, cardBackdrop(), cardBackdrop());
    }

    private void paintInstructionsPage() {
        skillAddPaint();
    }

    /** The Settings screen rows (item 32): font, theme, thinking default, timeouts, history. */
    private boolean receiveShare(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return false;
        setIntent(new Intent(this, MainActivity.class));
        try {
            openDrawer(false);
            showPage(-1);
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text != null && text.length() > 0) insertDraft(text.toString());
            if (intent.getType() != null && intent.getType().startsWith("image/")) {
                android.net.Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (uri == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0)
                    uri = intent.getClipData().getItemAt(0).getUri();
                if (uri == null || !"content".equals(uri.getScheme()) || (getPackageName() + ".files").equals(uri.getAuthority())
                        || (intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0)
                    throw new IllegalArgumentException();
                addImage(uri, queryName(uri));
            }
        } catch (RuntimeException invalid) {
            android.widget.Toast.makeText(this, "Unable to open shared item", android.widget.Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private static String greeting() {
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (hour < 5) return "Up late? A0 Lite is ready.";
        if (hour < 12) return "Good morning. A0 Lite is ready.";
        if (hour < 18) return "Good afternoon. A0 Lite is ready.";
        return "Good evening. A0 Lite is ready.";
    }

    private static final String SHORTCUT_NEW_CHAT = "ai.agentzero.a0lite.NEW_CHAT";
    private static final String SHORTCUT_BROWSER = "ai.agentzero.a0lite.BROWSER";

    /** The entries shown when the app icon is long-pressed. */
    private void publishShortcuts() {
        android.content.pm.ShortcutManager manager = getSystemService(android.content.pm.ShortcutManager.class);
        if (manager == null) return;
        String[][] entries = {{"new_chat", "New chat", SHORTCUT_NEW_CHAT}, {"browser", "Browser", SHORTCUT_BROWSER}};
        java.util.List<android.content.pm.ShortcutInfo> list = new ArrayList<>();
        for (String[] entry : entries) {
            list.add(new android.content.pm.ShortcutInfo.Builder(this, entry[0])
                    .setShortLabel(entry[1])
                    .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.mipmap.ic_launcher))
                    .setIntent(new Intent(this, MainActivity.class).setAction(entry[2]))
                    .build());
        }
        try {
            manager.setDynamicShortcuts(list);
        } catch (RuntimeException ignored) { // some launchers refuse: the app works without them
        }
    }

    private void runShortcut(Intent intent, int attempt) {
        if (intent == null) return;
        String action = intent.getAction();
        if (SHORTCUT_BROWSER.equals(action)) {
            intent.setAction(null);
            showPage(PAGE_BROWSER);
        } else if (SHORTCUT_NEW_CHAT.equals(action)) {
            if (!ready && attempt < 40) { // a cold start: wait for the session
                new Handler(Looper.getMainLooper()).postDelayed(() -> runShortcut(intent, attempt + 1), 500);
                return;
            }
            intent.setAction(null);
            showPage(-1);
            requestNewChat();
        }
    }

    private void savedPrompts() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String key = "saved_prompts";
        java.util.Set<String> saved = new java.util.TreeSet<>(prefs.getStringSet(key, java.util.Collections.emptySet()));
        ArrayList<String> choices = new ArrayList<>(saved);
        choices.add(0, "Save current draft");
        Dialogs.newBuilder(this).setTitle("Saved prompts")
                .setItems(choices.toArray(new String[0]), (dialog, index) -> {
                    if (index == 0) {
                        String draft = input.getText().toString().trim();
                        if (draft.isEmpty()) {
                            android.widget.Toast.makeText(this, "Type a prompt in the composer first", 0).show();
                            return;
                        }
                        saved.add(draft);
                        prefs.edit().putStringSet(key, saved).apply();
                        savedPrompts();
                        return;
                    }
                    String prompt = choices.get(index);
                    Dialogs.newBuilder(this).setTitle("Saved prompt").setMessage(prompt)
                            .setPositiveButton("Insert", (d, w) -> {
                                openDrawer(false);
                                showPage(-1);
                                insertDraft(prompt);
                            }).setNeutralButton("Delete", (d, w) -> {
                                saved.remove(prompt);
                                prefs.edit().putStringSet(key, saved).apply();
                                savedPrompts();
                            }).setNegativeButton("Cancel", null).show();
                }).setNegativeButton("Close", null).show();
    }

    private void insertDraft(String text) {
        if (input.length() > 0) input.append("\n");
        input.append(text);
        input.requestFocus();
        input.setSelection(input.length());
    }

    private void buildSettings() {
        int revision = ++settingsRevision;
        settingsList.removeAllViews();
        settingsGroupStart = false;
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String theme = prefs.getString(Theme.PREF_THEME, "dark");
        settingsSection("Appearance");
        settingsAdd("Theme", "dark".equals(theme) ? "Dark" : "light".equals(theme) ? "Light" : "System",
                v -> cycleFontSize());
        settingsAdd("Font size", "Small, medium (16sp), large", v -> cycleFontSize());
        String fontFamily = prefs.getString(PREF_FONT_FAMILY, "sans-serif");
        settingsAdd("Font family", fontFamilyLabel(fontFamily), v -> fontFamilyDialog());
        boolean motionOn = Motion.enabled(this);
        settingsAdd("Motion", motionOn ? "Full: entrances, pulses, transitions"
                : "Reduced: instant transitions (system or app setting)", v -> {
            prefs.edit().putString(Motion.PREF_MOTION, motionOn ? "reduced" : "full").apply();
            android.widget.Toast.makeText(this, motionOn ? "Motion reduced" : "Motion full",
                    android.widget.Toast.LENGTH_SHORT).show();
            showPage(4);
        });
        String style = prefs.getString(PixelCat.PREF_STYLE, "classic");
        settingsAdd("Thinking animation", PixelCat.lookName(style), v -> {
            int current = Math.max(0, java.util.Arrays.asList(PixelCat.LOOKS).indexOf(style));
            Dialogs.newBuilder(this).setTitle("Thinking animation")
                    .setSingleChoiceItems(PixelCat.LOOK_NAMES, current, (dialog, which) -> {
                        prefs.edit().putString(PixelCat.PREF_STYLE, PixelCat.LOOKS[which]).apply();
                        dialog.dismiss();
                        paintHomeLogo(); // home and chat pets change at once
                        findViewById(R.id.cat_pet).invalidate();
                        buildSettings();
                    })
                    .setNegativeButton("Cancel", null).show();
        });
        boolean soundsOn = prefs.getBoolean(Sounds.PREF_SOUNDS, true);
        settingsAdd("Sounds", soundsOn ? "On: subtle tap, send, success, error" : "Off", v -> {
            prefs.edit().putBoolean(Sounds.PREF_SOUNDS, !soundsOn).apply();
            buildSettings(); // the row re-reads the pref at once: Sounds.play reads it per sound
        });
        settingsSection("Agent");
        boolean alerts = prefs.getBoolean("task_alerts", false);
        settingsAdd("Task notifications", alerts ? "On: approvals and tasks over 30 seconds" : "Off", v -> {
            prefs.edit().putBoolean("task_alerts", !alerts).apply();
            if (!alerts && android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != 0)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 3842);
            buildSettings();
        });
        boolean startHome = prefs.getBoolean(PREF_BROWSER_HOME, false);
        settingsAdd("Start on DuckDuckGo", startHome ? "On: each new message leaves the last site"
                : "Off: the browser stays on the last page", v -> {
            prefs.edit().putBoolean(PREF_BROWSER_HOME, !startHome).apply();
            buildSettings();
        });
        settingsAdd("Default thinking level", labelOf(prefs.getString(PREF_THINKING, "default")),
                v -> thinkingDialog());
        settingsAdd("Connector tool timeout", prefs.getInt(PREF_TOOL_TIMEOUT, 60) + " seconds",
                v -> editToolTimeout());
        settingsAdd("Tools", "Standard agent tools and web search", v -> showPage(5));
        settingsAdd("Terminal spike", "Run the Alpine + proot compatibility report", v -> terminalSpikeDialog());
        settingsAdd("Execution backend", terminalStatusText(), v -> terminalEngineDialog());
        settingsAdd("Provider & model", "Choose without touching the chat", v -> providerSettings());
        settingsAdd("Memory", "Notes the model keeps across chats", v -> memoryDialog());
        buildUpdateSettings();
        runBg(() -> { // the History rows come from Python's settings, off the UI thread
            String options = "{}";
            String used = "{}";
            try {
                options = boot.callAttr("history_options").toString();
            } catch (Exception ignored) {
            }
            try {
                used = boot.callAttr("history_storage").toString();
            } catch (Exception ignored) {
            }
            final String optionsJson = options;
            final String storageJson = used;
            runUi(() -> { if (revision == settingsRevision) buildHistorySettings(optionsJson, storageJson); });
        });
    }

    private void buildUpdateSettings() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean automatic = prefs.getBoolean(PREF_UPDATE_AUTO, true);
        boolean prerelease = prefs.getBoolean(PREF_UPDATE_PRERELEASE, false);
        long checkedAt = prefs.getLong("update_checked_at", 0);
        String status = prefs.getString("update_last_status", "Not checked yet");
        String last = checkedAt <= 0 ? "Never"
                : android.text.format.DateFormat.getMediumDateFormat(this).format(new java.util.Date(checkedAt))
                + " " + android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(checkedAt));
        settingsSection("Updates");
        settingsAdd("Current version", "v" + BuildConfig.VERSION_NAME + " (versionCode " + BuildConfig.VERSION_CODE + ")", null);
        settingsAdd("Check for updates", "Railway update service", v -> checkForUpdates(true, true));
        settingsAdd("Automatically check", automatic ? "On: check when A0 Lite starts" : "Off", v -> {
            prefs.edit().putBoolean(PREF_UPDATE_AUTO, !automatic).apply();
            buildSettings();
        });
        settingsAdd("Include prereleases", prerelease ? "On" : "Off", v -> {
            prefs.edit().putBoolean(PREF_UPDATE_PRERELEASE, !prerelease).apply();
            buildSettings();
        });
        settingsAdd("Last update check", last, null);
        settingsAdd("Download and install status", status, null);
    }

    private void checkForUpdates(boolean manual, boolean showUpToDate) {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!manual && !prefs.getBoolean(PREF_UPDATE_AUTO, true)) {
            return;
        }
        if (updateCheckInFlight) {
            return;
        }
        updateCheckInFlight = true;
        boolean prerelease = prefs.getBoolean(PREF_UPDATE_PRERELEASE, false);
        updateManager.check(this, manual, prerelease, (release, available, fromCache, error) -> {
            updateCheckInFlight = false;
            if (isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed())) {
                return;
            }
            if (error != null) {
                if (manual) {
                    Dialogs.newBuilder(this).setTitle("Update check failed")
                            .setMessage(error + "\n\nCheck your connection and try again.")
                            .setPositiveButton("Close", null).show();
                }
                return;
            }
            if (available && release != null) {
                String laterTag = prefs.getString("update_later_tag", "");
                if (manual || !release.tag.equals(laterTag)) {
                    showUpdateDialog(release, manual);
                }
            } else if (manual && showUpToDate) {
                Dialogs.newBuilder(this).setTitle("A0 Lite is up to date")
                        .setMessage("You are running v" + BuildConfig.VERSION_NAME
                                + " (versionCode " + BuildConfig.VERSION_CODE + "), the newest available version.")
                        .setPositiveButton("Close", null).show();
            }
            if (overlayPages[3] != null && overlayPages[3].getVisibility() == View.VISIBLE) {
                buildSettings();
            }
        });
    }

    private void showUpdateDialog(UpdateManager.Release release, boolean manual) {
        if (updateDialog != null && updateDialog.isShowing()) {
            return;
        }
        String notes = release.releaseNotes.isEmpty() ? "No release notes were provided." : release.releaseNotes;
        String message = "Current: v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                + "Available: v" + release.versionName + " (" + release.versionCode + ")\n\n" + notes;
        updateDialog = Dialogs.newBuilder(this).setTitle("A0 Lite update available")
                .setMessage(message)
                .setPositiveButton("Update now", (d, w) -> downloadUpdate(release))
                .setNegativeButton("Later", (d, w) -> getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putString("update_later_tag", release.tag).apply()).create();
        updateDialog.setOnDismissListener(d -> updateDialog = null);
        updateDialog.show();
    }

    private void downloadUpdate(UpdateManager.Release release) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dip(Theme.SPACE_L);
        content.setPadding(pad, dip(Theme.SPACE_S), pad, 0);
        TextView status = new TextView(this);
        status.setText("Preparing the APK download...");
        status.setTextColor(TEXT_COLOR());
        status.setTextSize(14);
        content.addView(status);
        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dip(28));
        progressParams.topMargin = dip(Theme.SPACE_M);
        content.addView(progress, progressParams);
        downloadDialog = Dialogs.newBuilder(this).setTitle("Downloading A0 Lite")
                .setView(content).setNegativeButton("Cancel", (d, w) -> updateManager.cancelDownload()).create();
        downloadDialog.setCanceledOnTouchOutside(false);
        downloadDialog.setOnDismissListener(d -> {
            updateManager.cancelDownload();
            downloadDialog = null;
        });
        downloadDialog.show();
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("update_last_status", "Downloading v" + release.versionName).apply();
        updateManager.download(this, release, new UpdateManager.DownloadCallback() {
            public void onProgress(long downloaded, long total) {
                if (downloadDialog == null || !downloadDialog.isShowing()) return;
                if (total > 0) {
                    progress.setProgress((int) Math.min(1000, downloaded * 1000L / total));
                    status.setText("Downloaded " + percent(downloaded, total) + " ("
                            + humanBytes(downloaded) + " / " + humanBytes(total) + ")");
                } else {
                    status.setText("Downloaded " + humanBytes(downloaded));
                }
            }

            public void onComplete(File apk) {
                if (downloadDialog != null) downloadDialog.dismiss();
                SharedPreferences updatePrefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                updatePrefs.edit().putString("pending_update_apk", apk.getAbsolutePath())
                        .putString("update_last_status", "APK verified; installer opened").apply();
                try {
                    pendingUpdateInstall = apk;
                    boolean opened = UpdateManager.install(MainActivity.this, apk);
                    if (opened) {
                        pendingUpdateInstall = null;
                        updatePrefs.edit().remove("pending_update_apk").apply();
                    }
                    Toast.makeText(MainActivity.this, opened
                            ? "Android's installer is ready. Canceling keeps your current version."
                            : "Allow A0 Lite to install updates; the installer will resume automatically.", Toast.LENGTH_LONG).show();
                } catch (Exception error) {
                    Toast.makeText(MainActivity.this, "Could not open the APK installer: " + pythonMessage(error), Toast.LENGTH_LONG).show();
                }
            }

            public void onCancelled() {
                if (downloadDialog != null) downloadDialog.dismiss();
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString("update_last_status", "Download cancelled; partial download kept for resume").apply();
            }

            public void onError(String message) {
                if (downloadDialog != null) downloadDialog.dismiss();
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString("update_last_status", "Download failed: " + message).apply();
                Dialogs.newBuilder(MainActivity.this).setTitle("Update download failed")
                        .setMessage(message).setPositiveButton("Close", null).show();
            }
        });
    }

    private static String percent(long current, long total) {
        return Math.min(100, Math.max(0, current * 100 / total)) + "%";
    }

    /** The History block of Settings (item 53): on/off, auto-delete, reasoning, storage, wipe. */
    private void buildHistorySettings(String optionsJson, String storageJson) {
        JSONObject options;
        long usedBytes = 0;
        try {
            options = new JSONObject(optionsJson);
        } catch (Exception e) {
            options = new JSONObject();
        }
        try {
            usedBytes = new JSONObject(storageJson).optLong("bytes", 0);
        } catch (Exception ignored) {
        }
        final boolean enabled = options.optBoolean("enabled", true);
        final int autodel = options.optInt("autodel_days", 0);
        final boolean reasoning = options.optBoolean("reasoning", true);
        settingsSection("History");
        settingsAdd("History", enabled ? "Saved on this device" : "Off: nothing is written",
                v -> historyOptions(!enabled, null, null));
        settingsAdd("Auto-delete after", autodel <= 0 ? "Never" : autodel + " days",
                v -> historyOptions(null, autodel <= 0 ? 30 : autodel == 30 ? 90 : autodel == 365 ? 0 : 365, null));
        settingsAdd("Save reasoning text", reasoning ? "On" : "Off",
                v -> historyOptions(null, null, !reasoning));
        settingsAdd("Storage used", humanBytes(usedBytes), usedBytes > 0 ? v -> Dialogs.confirm(this,
                "Clear history storage", "Delete every saved conversation now?", "Clear",
                () -> runBg(() -> {
                    try {
                        boot.callAttr("history_clear");
                    } catch (Exception ignored) {
                    }
                    runUi(this::buildSettings);
                })) : null);
        settingsAdd("Delete all history", "Removes every saved chat, photos included", v ->
                Dialogs.confirm(this, "Delete all history", "Every saved conversation will be deleted from this phone. Workspace files stay.", "Continue",
                        () -> Dialogs.confirm(this, "Really delete all", "This cannot be undone.", "Delete all",
                                () -> runBg(() -> {
                                    try {
                                        boot.callAttr("history_clear");
                                    } catch (Exception ignored) {
                                    }
                                    runUi(this::buildSettings);
                                }))));
        TextView privacy = new TextView(this);
        privacy.setText("Chats stay on the phone except as normal model context when a chat "
                + "is continued. History is excluded from Android backup.");
        privacy.setTextColor(MUTED_COLOR());
        privacy.setTextSize(Theme.TYPE_META);
        privacy.setLineSpacing(0, 1.15f);
        privacy.setPadding(0, dip(Theme.SPACE_M), 0, dip(Theme.SPACE_XS));
        settingsList.addView(privacy);
    }

    private String humanBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0);
        }
        return String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0);
    }

    /** One History setting; null leaves it as it is (Chaquopy maps null to None). */
    private void historyOptions(Boolean enabled, Integer autodelDays, Boolean saveReasoning) {
        runBg(() -> {
            try {
                boot.callAttr("history_options", enabled, autodelDays, saveReasoning);
            } catch (Exception ignored) {
            }
            runUi(this::buildSettings);
        });
    }

    /** A small accent label that opens a group of settings rows. */
    private void settingsSection(String title) {
        settingsPair = null;
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.setPadding(dip(Theme.SPACE_XS),
                dip(settingsList.getChildCount() == 0 ? Theme.SPACE_XS : Theme.SPACE_M),
                0, dip(Theme.SPACE_S));
        View marker = new View(this);
        GradientDrawable markerShape = new GradientDrawable();
        markerShape.setColor(OK_COLOR());
        markerShape.setCornerRadius(dip(2));
        marker.setBackground(markerShape);
        head.addView(marker, new LinearLayout.LayoutParams(dip(3), dip(14)));
        TextView label = new TextView(this);
        label.setText(title.toUpperCase(java.util.Locale.US));
        label.setTextColor(MUTED_COLOR());
        label.setTextSize(Theme.TYPE_META_SMALL);
        label.setLetterSpacing(0.1f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(dip(Theme.SPACE_S), 0, 0, 0);
        head.addView(label);
        settingsList.addView(head);
        settingsGroupStart = true;
    }

    private void settingsAdd(String label, String value, View.OnClickListener open) {
        settingsGroupStart = false;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        boolean compact = wideLayout.isWide();
        row.setMinimumHeight(dip(compact ? 56 : 72));
        row.setElevation(dip(2));
        int horizontal = dip(Theme.SPACE_M);
        int vertical = dip(compact ? 4 : Theme.SPACE_S);
        row.setPadding(horizontal, vertical, horizontal, vertical);
        GradientDrawable panel = Glass.surface(this, Theme.RADIUS_CARD);
        if (open != null) {
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(android.graphics.Color.WHITE);
            mask.setCornerRadius(dip(Theme.RADIUS_CARD));
            row.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Theme.ACCENT_SOFT), panel, mask));
            row.setClickable(true);
            row.setFocusable(true);
            row.setContentDescription(label + ". " + value);
            row.setOnClickListener(open);
        } else {
            row.setBackground(panel);
        }
        ImageView icon = new ImageView(this);
        icon.setImageResource(settingsIcon(label));
        icon.setColorFilter(Theme.ACCENT);
        GradientDrawable iconWell = Glass.accent(this, Theme.RADIUS_WELL);
        icon.setBackground(iconWell);
        int iconPad = dip(Theme.SPACE_S);
        icon.setPadding(iconPad, iconPad, iconPad, iconPad);
        icon.setContentDescription(null);
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dip(40), dip(40));
        iconSize.rightMargin = dip(Theme.SPACE_M);
        row.addView(icon, iconSize);

        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        copy.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(label);
        title.setTextColor(TEXT_COLOR());
        title.setTextSize(Theme.TYPE_TITLE);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        copy.addView(title);
        TextView dim = new TextView(this);
        dim.setText(value);
        dim.setTextColor(MUTED_COLOR());
        dim.setTextSize(Theme.TYPE_META);
        dim.setMaxLines(2);
        dim.setEllipsize(android.text.TextUtils.TruncateAt.END);
        dim.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
        copy.addView(dim);
        row.addView(copy, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (open != null) {
            ImageView chevron = new ImageView(this);
            chevron.setImageResource(R.drawable.ic_chevron_right);
            chevron.setColorFilter(MUTED_COLOR());
            chevron.setContentDescription(null);
            LinearLayout.LayoutParams arrowSize = new LinearLayout.LayoutParams(dip(20), dip(24));
            arrowSize.leftMargin = dip(Theme.SPACE_S);
            row.addView(chevron, arrowSize);
        }
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.bottomMargin = dip(Theme.SPACE_S);
        if (compact) {
            if (settingsPair == null || settingsPair.getChildCount() == 2) {
                settingsPair = new LinearLayout(this);
                settingsPair.setWeightSum(2);
                settingsList.addView(settingsPair);
            }
            rowParams.width = 0;
            rowParams.weight = 1;
            rowParams.setMarginEnd(dip(4));
            rowParams.setMarginStart(dip(4));
            settingsPair.addView(row, rowParams);
        } else settingsList.addView(row, rowParams);
        if (open != null) {
            int delay = Math.min(60, settingsList.getChildCount() * 6);
            row.postDelayed(() -> {
                if (row.isAttachedToWindow() && settingsList.getVisibility() == View.VISIBLE
                        && overlayPages[3].getVisibility() == View.VISIBLE) {
                    enterView(row, 6, Motion.SMALL);
                } else {
                    row.animate().cancel();
                    row.setAlpha(1f);
                    row.setTranslationY(0f);
                }
            }, delay);
        }
    }

    private int settingsIcon(String label) {
        switch (label) {
            case "Theme": return R.drawable.ic_settings;
            case "Font family": return R.drawable.ic_typeface;
            case "Terminal spike": return R.drawable.ic_terminal;
            case "Execution backend": return R.drawable.ic_backend;
            case "Font size": return R.drawable.ic_font;
            case "Motion":
            case "Thinking animation": return R.drawable.ic_loop;
            case "Sounds": return R.drawable.ic_volume;
            case "Default thinking level":
            case "Save reasoning text": return R.drawable.ic_thinking_bolt;
            case "Connector tool timeout":
            case "Auto-delete after": return R.drawable.ic_clock;
            case "Start on DuckDuckGo": return R.drawable.ic_search;
            case "Tools": return R.drawable.ic_terminal;
            case "Provider & model": return R.drawable.ic_plug;
            case "History":
            case "Storage used": return R.drawable.ic_history;
            case "Delete all history": return R.drawable.ic_trash;
            default: return R.drawable.ic_info;
        }
    }

    private void editToolTimeout() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int current = prefs.getInt(PREF_TOOL_TIMEOUT, 60);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = dip(Theme.SPACE_L);
        box.setPadding(pad, dip(Theme.SPACE_S), pad, 0);
        android.widget.EditText field = new android.widget.EditText(this);
        field.setText(String.valueOf(current));
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        field.setTextColor(TEXT_COLOR());
        field.setBackground(inputWell());
        field.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                dip(Theme.SPACE_M), dip(Theme.SPACE_S));
        box.addView(field);
        Dialogs.newBuilder(this)
                .setTitle("Connector tool timeout (seconds)")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        int seconds = Math.max(5, Math.min(300, Integer.parseInt(
                                field.getText().toString().trim())));
                        prefs.edit().putInt(PREF_TOOL_TIMEOUT, seconds).apply();
                        syncSettingsToPython(); // the timeout reaches the connector calls at once
                        buildSettings();
                    } catch (NumberFormatException ignored) {
                        // nothing saved: the field was not a number
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void buildAbout() {
        String head = "A0 Lite " + BuildConfig.VERSION_NAME + " (versionCode " + BuildConfig.VERSION_CODE + ")";
        String text = head + "\n\nA small, local agent: your keys and your chats stay on the phone.\n\n"
                + "Icons: Material Symbols (Apache License 2.0). The a0lite core keeps its own license.\n\n"
                + "Terminal spike includes proot (GPL-2.0, https://github.com/termux/proot) and "
                + "talloc (LGPL-3.0-or-later, https://github.com/samba-team/samba/tree/master/lib/talloc). "
                + "Corresponding source and license notices are available from those projects.";
        SpannableString body = new SpannableString(text);
        body.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, head.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        body.setSpan(new ForegroundColorSpan(OK_COLOR()), 0, head.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        aboutText.setText(body);
        aboutText.setTextColor(TEXT_COLOR());
        aboutText.setTextSize(14);
        aboutText.setLineSpacing(0, 1.15f);
    }

    private java.io.File customFontFile() {
        return new java.io.File(new java.io.File(getFilesDir(), "fonts"), "custom-font");
    }

    private Typeface loadFontTypeface(String family) {
        if ("custom".equals(family)) {
            java.io.File file = customFontFile();
            if (file.isFile()) {
                try {
                    return Typeface.createFromFile(file);
                } catch (RuntimeException ignored) {
                }
            }
            return Typeface.create("sans-serif", Typeface.NORMAL);
        }
        return Typeface.create(family == null || family.isEmpty() ? "sans-serif" : family,
                Typeface.NORMAL);
    }

    private String fontFamilyLabel(String family) {
        switch (family == null ? "sans-serif" : family) {
            case "serif": return "Serif";
            case "monospace": return "Monospace";
            case "sans-serif-condensed": return "Condensed sans";
            case "casual": return "Casual";
            case "cursive": return "Cursive";
            case "custom": return customFontFile().isFile() ? "Imported font" : "System sans";
            default: return "System sans";
        }
    }

    private void applyFontFamilyTree(View view) {
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            Typeface old = text.getTypeface();
            if (old != Typeface.MONOSPACE && !Typeface.MONOSPACE.equals(old)) {
                int style = old == null ? Typeface.NORMAL : old.getStyle();
                text.setTypeface(Typeface.create(fontTypeface, style));
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                applyFontFamilyTree(group.getChildAt(i));
            }
        }
    }

    private void watchFontFamilyTree(View view) {
        if (!(view instanceof ViewGroup)) {
            return;
        }
        ViewGroup group = (ViewGroup) view;
        group.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                watchFontFamilyTree(child);
                applyFontFamilyTree(child);
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {
            }
        });
        for (int i = 0; i < group.getChildCount(); i++) {
            watchFontFamilyTree(group.getChildAt(i));
        }
    }

    private void applyFontFamily(String family) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(PREF_FONT_FAMILY, family).apply();
        fontTypeface = loadFontTypeface(family);
        applyFontFamilyTree(findViewById(android.R.id.content));
        buildSettings();
    }

    private void fontFamilyDialog() {
        String current = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PREF_FONT_FAMILY, "sans-serif");
        java.util.List<SheetModel.Row> rows = new java.util.ArrayList<>();
        String[][] families = {
                {"sans-serif", "System sans", "Clean and familiar"},
                {"serif", "Serif", "Traditional letterforms"},
                {"monospace", "Monospace", "Fixed-width text"},
                {"sans-serif-condensed", "Condensed sans", "More text on each line"},
                {"casual", "Casual", "Relaxed rounded style"},
                {"cursive", "Cursive", "Handwritten style"},
        };
        for (String[] family : families) {
            rows.add(new SheetModel.Row(family[0], family[1], family[2]));
        }
        if (customFontFile().isFile()) {
            rows.add(new SheetModel.Row("custom", "Imported font", "Use the font file you picked"));
            rows.add(new SheetModel.Row("font_reset", "Remove imported font", "Return to system sans"));
        }
        rows.add(new SheetModel.Row("font_import", "Import font file…", "TTF, OTF or TTC (up to 12 MB)"));
        SheetModel.Model model = new SheetModel.Model("Font family",
                rows.toArray(new SheetModel.Row[0]), "", new String[0]);
        Sheet.show(this, model, current, (dialog, which) -> {
            String id = model.rows[which].id;
            if ("font_import".equals(id)) {
                chooseFontFile();
            } else if ("font_reset".equals(id)) {
                customFontFile().delete();
                applyFontFamily("sans-serif");
            } else {
                applyFontFamily(id);
            }
        });
    }

    private void chooseFontFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "font/ttf", "font/otf", "application/x-font-ttf",
                "application/x-font-opentype", "application/octet-stream"});
        startActivityForResult(intent, PICK_FONT_FILE);
    }

    private void importFont(android.net.Uri uri) {
        String displayName = queryName(uri);
        String lower = displayName == null ? "" : displayName.toLowerCase(java.util.Locale.ROOT);
        if (!(lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc"))) {
            Toast.makeText(this, "Choose a .ttf, .otf or .ttc font file", Toast.LENGTH_LONG).show();
            return;
        }
        runBg(() -> {
            java.io.File destination = customFontFile();
            java.io.File temporary = new java.io.File(destination.getParentFile(), "custom-font.tmp");
            try {
                java.io.File parent = destination.getParentFile();
                if (!parent.exists() && !parent.mkdirs()) {
                    throw new java.io.IOException("could not create the private fonts folder");
                }
                try (java.io.InputStream inputStream = getContentResolver().openInputStream(uri);
                     java.io.FileOutputStream outputStream = new java.io.FileOutputStream(temporary)) {
                    if (inputStream == null) throw new java.io.IOException("could not read that font file");
                    byte[] buffer = new byte[8192];
                    int count;
                    long total = 0;
                    while ((count = inputStream.read(buffer)) > 0) {
                        total += count;
                        if (total > 12L * 1024 * 1024) {
                            throw new java.io.IOException("font files are limited to 12 MB");
                        }
                        outputStream.write(buffer, 0, count);
                    }
                }
                Typeface.createFromFile(temporary); // validate before replacing the current font
                java.nio.file.Files.move(temporary.toPath(), destination.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                runUi(() -> {
                    applyFontFamily("custom");
                    Toast.makeText(this, "Font imported: " + displayName, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception error) {
                temporary.delete();
                runUi(() -> Toast.makeText(this, "Could not import font: " + pythonMessage(error),
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void applyFontSize() {
        for (int i = 0; i < chatList.getChildCount(); i++) {
            applyFontSizeTo(chatList.getChildAt(i));
        }
    }

    private void applyFontSizeTo(View block) {
        if (block instanceof ToolCard) {
            ((ToolCard) block).applyFontSize();
        } else if (block instanceof SubagentCard) {
            ((SubagentCard) block).applyFontSize();
        } else if (block instanceof MdReply) {
            ((MdReply) block).applyFontSize();
        } else if (block instanceof TextView) {
            ((TextView) block).setTextSize(TypedValue.COMPLEX_UNIT_SP, FONT_SIZES[fontIndex]);
        }
    }

    private void cycleFontSize() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String theme = prefs.getString(Theme.PREF_THEME, "dark");
        java.util.List<SheetModel.Row> rows = new java.util.ArrayList<>();
        String[] fontNames = {"Font: small", "Font: medium", "Font: large"};
        for (int i = 0; i < FONT_SIZES.length; i++) {
            rows.add(new SheetModel.Row("font" + i, fontNames[i],
                    i == fontIndex ? "current" : ""));
        }
        rows.add(new SheetModel.Row("theme_dark", "Dark" + ("dark".equals(theme) ? " (current)" : ""),
                "The default look"));
        rows.add(new SheetModel.Row("theme_light", "Light" + ("light".equals(theme) ? " (current)" : ""),
                "Bright rooms"));
        rows.add(new SheetModel.Row("theme_system", "System" + ("system".equals(theme) ? " (current)" : ""),
                "Follows the phone's day/night"));
        SheetModel.Model model = new SheetModel.Model("Font and theme", rows.toArray(new SheetModel.Row[0]),
                "", new String[0]);
        Sheet.show(this, model, model.currentId, (d, which) -> {
            String id = model.rows[which].id;
            if (id.startsWith("font")) {
                fontIndex = Integer.parseInt(id.substring(4));
                prefs.edit().putInt(PREF_FONT, fontIndex).apply();
                applyFontSize();
            } else if (id.startsWith("theme_")) {
                prefs.edit().putString(Theme.PREF_THEME, id.substring(6)).apply();
                recreate();
            }
        });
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
        // The old AlertDialog mixed setMessage with setSingleChoiceItems, which renders
        // only the message on many Android versions: no choices, no way to change level.
        // The bottom sheet keeps rows and note apart and never does that.
        runBg(() -> {
            String supported;
            try {
                supported = boot.callAttr("thinking_supported").toString();
            } catch (Exception e) {
                supported = "unknown";
            }
            final SheetModel.Model model = SheetModel.thinking(thinkingLevel(), supported);
            runUi(() -> Sheet.show(this, model, model.currentId, (d, which) ->
                    applyThinking(model.rows[which].id)));
        });
    }

    private void modeDialog() {
        SheetModel.Model model = SheetModel.mode(planMode() ? "plan" : "build");
        Sheet.show(this, model, model.currentId, (d, which) ->
                setMode("plan".equals(model.rows[which].id), true));
    }

    private void applyThinking(String level) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(PREF_THINKING, level).apply();
        chipThinking.setText(labelOf(level));
        leadingIcon(chipThinking, R.drawable.ic_thinking_bolt, THINK_COLOR(), 12);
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
        chipMode.setTextColor(plan ? WARN_COLOR() : OK_COLOR());
        leadingIcon(chipMode, plan ? R.drawable.ic_plan : R.drawable.ic_build,
                plan ? WARN_COLOR() : OK_COLOR(), 12);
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
                    Dialogs.newBuilder(this)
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

    /** Keep the last message scrollable above the chips, composer, and system navigation bar. */
    private void installChatInsets() {
        if (scroll == null || chatList == null || !(scroll.getParent() instanceof ViewGroup)
                || !(scroll.getParent().getParent() instanceof ViewGroup)) {
            return;
        }
        ViewGroup base = (ViewGroup) scroll.getParent().getParent();
        base.setOnApplyWindowInsetsListener((v, insets) -> {
            final boolean follow = atBottom; // do not yank someone reading older messages
            int bottom = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                    : insets.getSystemWindowInsetBottom();
            base.setPadding(base.getPaddingLeft(), base.getPaddingTop(), base.getPaddingRight(), bottom);
            // adjustResize supplies the IME space; re-follow the latest message after it settles.
            scrollAfter(follow);
            return insets;
        });
    }

    private void clearAndStart() {
        clearAndStart(true);
    }

    private void clearAndStart(boolean startNewChat) {
        readAloud.stop();
        welcomeShown = false; // the fresh chat gets its own welcome line
        synchronized (SEGMENTS) {
            SEGMENTS.clear();
            segmentChars = 0;
        }
        blockOf.clear();
        cards.clear();
        for (PermissionCard card : permissionCards.values()) {
            card.dispose();
        }
        permissionCards.clear();
        subagentCards.clear();
        stopSubagentTicker();
        mdBlock = null;
        openGroup = null; // the old chat's activity grouping dies with its views
        chatList.removeAllViews();
        planOffered = false;
        stopThinking();
        markdown = new Md();
        atBottom = true;
        setJumpVisible(false, false);
        if (input != null) {
            input.setText("");
        }
        CrashReporter.clearLog(); // the old chat's output is not context for a crash of the new one
        clearAttachments(); // no chips carry over, and no staged images either
        turnBefore = null;
        if (startNewChat) {
            runBg(() -> {
                try {
                    boot.callAttr("new_chat");
                } catch (Exception e) {
                    String reason = pythonMessage(e);
                    runUi(() -> chatNote("The new chat could not be started: " + reason));
                }
            });
        }
        showWelcome();
        lastUserText = null;
    }

    private static boolean welcomeShown; // one welcome per chat: a re-ready never repeats it

    private void showWelcome() {
        if (welcomeShown) {
            return;
        }
        welcomeShown = true;
        updateEmptyState();
        updateTitle();
        runBg(() -> { // the small dim provider/model line under the welcome (item 39)
            String line;
            try {
                line = boot.callAttr("model_line").toString();
            } catch (Exception e) {
                line = "";
            }
            final String shown = line;
            runUi(() -> {
                if (emptyProvider != null && !shown.isEmpty()) {
                    emptyProvider.setText(shown);
                }
            });
        });
    }

    private void stopThinking() {
        ((CatPet) findViewById(R.id.cat_pet)).typing(false);
        ticker.removeCallbacks(tick);
        if (pulseAnim != null) {
            pulseAnim.cancel();
            pulseAnim = null;
        }
        if (workIndicator != null) {
            workIndicator.setAlpha(1f);
            workIndicator.setText("");
            workIndicator.setCompoundDrawables(null, null, null, null); // the icon must not linger without its label
        }
    }

    // --- Reading position -------------------------------------------------------------------------

    /** Whether the latest output is on screen; new output scrolls only then. */
    private void updateBottom() {
        updateBottom(!suppressScrollMotion);
    }

    private void updateBottom(boolean animate) {
        if (scroll == null || chatList == null || jumpLatest == null) {
            return;
        }
        if (scrollingToBottom) {
            atBottom = true;
            setJumpVisible(false, animate);
            return;
        }
        int limit = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        boolean bottom = scroll.getScrollY() + limit >= chatList.getHeight() - dip(48);
        atBottom = bottom;
        setJumpVisible(!bottom, animate);
    }

    private void setJumpVisible(boolean show, boolean animate) {
        if (jumpLatest == null) {
            return;
        }
        if (animate && jumpShown == show) {
            return;
        }
        jumpShown = show;
        if (animate && canAnimate()) {
            Motion.fadeVisibility(jumpLatest, show);
        } else {
            Motion.setVisibilityImmediate(jumpLatest, show);
        }
    }

    private int dip(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Shared 16dp horizontal screen edge for floating chrome, resolved at paint time. */
    private void screenEdgeMargins(View view) {
        if (view == null) {
            return;
        }
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
            margins.leftMargin = dip(Theme.SPACE_L);
            margins.rightMargin = dip(Theme.SPACE_L);
            view.setLayoutParams(margins);
        }
    }


    @Override
    public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (wideLayout.update(config)) {
            if (overlayPages[3].getVisibility() == View.VISIBLE) buildSettings();
            boolean follow = atBottom;
            if (connectorPayload != null) renderConnectors(connectorPayload);
            if (overlayPages[6].getVisibility() == View.VISIBLE) {
                renderLibrary();
                if (!libraryDetailId.isEmpty()) focusLibraryItem(libraryDetailId, true, false);
            }
            scrollAfter(follow);
        }
    }

    // --- Tabs ------------------------------------------------------------------------------------

    /** Opens one full-screen page over the chat, or closes them all for -1 (item 32). */
    private void showPage(int which) {
        if (which != PAGE_BROWSER) {
            // REQ B: leaving the browser page ends the cursor task (clears the task flag
            // and the idle safety net too, not just the visual hide).
            if (browserBridge != null) {
                browserBridge.endTask();
            } else if (agentCursor != null) {
                agentCursor.hide();
            }
        }
        boolean fromLibrary = which == 2 && overlayPages[6].isShown();
        View outgoing = fromLibrary ? overlayPages[6]
                : which == -1 && overlayPages[2].isShown() ? overlayPages[2] : null;
        closingConnectorPage = outgoing != null && canAnimate() ? outgoing : null;
        for (int i = 0; i < overlayPages.length; i++) {
            View page = overlayPages[i];
            page.animate().cancel();
            if (page == closingConnectorPage) {
                // Leave the destination stationary while the top page slides off it.
                page.animate().translationX(dip(56)).alpha(0f).setDuration(240)
                        .setInterpolator(new android.view.animation.PathInterpolator(.4f, 0f, .8f, 1f))
                        .withEndAction(() -> {
                            if (closingConnectorPage != page) return;
                            closingConnectorPage = null;
                            hideOverlayPage(page);
                        }).start();
            } else if (i == which) {
                boolean opening = page.getVisibility() != View.VISIBLE;
                page.setVisibility(View.VISIBLE);
                // Never move or fade the live browser or terminal: the agent taps and captures
                // them by position, and reopens the browser while it is already showing.
                if (opening && !fromLibrary && i != PAGE_BROWSER && i != PAGE_TERMINAL && canAnimate()) {
                    page.setTranslationY(0f);
                    page.setTranslationX(dip(56));
                    page.setAlpha(0f);
                    page.animate().translationX(0f).alpha(1f).setDuration(Motion.ENTRANCE)
                            .setInterpolator(Motion.EASE).start();
                } else {
                    page.setTranslationX(0f);
                    page.setTranslationY(0f);
                    page.setAlpha(1f);
                }
            } else {
                hideOverlayPage(page);
            }
        }
        openDrawer(false);
        if (which == 0) {
            refreshSkills();
        } else if (which == 1) {
            if (!instructionsDirty) {
                loadInstructions();
            }
        } else if (which == 2) {
            refreshConnectors();
        } else if (which == 3) {
            buildSettings();
            checkForUpdates(false, false);
        } else if (which == 4) {
            buildAbout();
        } else if (which == 5) {
            refreshTools();
        } else if (which == 6) {
            refreshLibrary();
        } else if (which == PAGE_TERMINAL) {
            onTerminalShown();
        } else if (which == PAGE_BROWSER) {
            onBrowserShown();
        }
    }

    private static void hideOverlayPage(View page) {
        page.setVisibility(View.GONE);
        page.setAlpha(1f);
        page.setTranslationY(0f);
        page.setTranslationX(0f);
    }

    /** The drawer, scrim and rows share one 180ms transition (item 43 timing). */
    private void openDrawer(boolean open) {
        if (drawer == null) {
            return;
        }
        float closedX = -(drawer.getWidth() > 0
                ? drawer.getLeft() + drawer.getWidth() + dip(Theme.SPACE_L)
                : dip(280 + 2 * Theme.SPACE_L));
        if (canAnimate()) {
            drawer.animate().translationX(open ? 0 : closedX).setDuration(Motion.ENTRANCE)
                    .setInterpolator(Motion.EASE).start();
            if (drawerScrim != null) {
                Motion.fadeVisibility(drawerScrim, open);
            }
        } else {
            drawer.animate().cancel();
            drawer.setTranslationX(open ? 0 : closedX);
            if (drawerScrim != null) {
                Motion.setVisibilityImmediate(drawerScrim, open);
            }
        }
        int i = 0;
        for (int c = 0; c < drawer.getChildCount(); c++) {
            View row = drawer.getChildAt(c);
            final long delay = open && canAnimate() ? Math.min(i, 8) * 28L : 0L;
            row.postDelayed(() -> {
                if (open) {
                    enterView(row, 6, Motion.SMALL);
                } else {
                    row.animate().cancel();
                    row.setAlpha(1f);
                    row.setTranslationY(0f);
                }
            }, delay);
            i++;
        }
        if (open) {
            refreshHistory();
        }
    }

    /** Motion off: the system "remove animations" setting or the in-app toggle (item 43). */
    private boolean reducedMotion() {
        return !Motion.enabled(this);
    }

    /** Live UI may animate; transcript replay and the system/app reduced-motion gates may not. */
    private boolean canAnimate() {
        return !replaying && !archiveReplay && Motion.enabled(this);
    }

    private void enterView(View view, float fromDp, long duration) {
        if (view == null) {
            return;
        }
        if (canAnimate()) {
            Motion.enter(view, fromDp, duration);
        } else {
            view.animate().cancel();
            view.setAlpha(1f);
            view.setTranslationY(0f);
            view.setScaleX(1f);
            view.setScaleY(1f);
        }
    }

    /** The overflow menu of the top bar (item 31). */
    private void overflowMenu() {
        PopupMenu menu = new PopupMenu(this, findViewById(R.id.overflow));
        menu.getMenu().add("New chat");
        menu.getMenu().add("Settings");
        menu.getMenu().add("About");
        menu.setOnMenuItemClickListener(item -> {
            String what = item.getTitle().toString();
            if ("New chat".equals(what)) {
                requestNewChat();
            } else if ("Settings".equals(what)) {
                showPage(3);
            } else {
                showPage(4);
            }
            return true;
        });
        menu.show();
    }

    /** The drawer's chat list: grouped by day, filled from the Python archive off the UI thread. */
    private void refreshHistory() {
        if (historyList == null) {
            return;
        }
        String query = drawerSearch.getText().toString().trim();
        runBg(() -> {
            String json;
            try {
                json = boot == null ? "{\"groups\": []}" : boot.callAttr("history_list", query).toString();
            } catch (Exception e) {
                json = "{\"groups\": []}";
            }
            final String payload = json;
            runUi(() -> renderHistory(payload));
        });
    }

    /** Paints the archive index: section headers, rows, the current chat highlighted. */
    private void renderHistory(String json) {
        historyList.removeAllViews();
        Button prompts = new Button(this);
        prompts.setText("Saved prompts");
        prompts.setAllCaps(false);
        // a flat drawer row, not the platform's grey button
        prompts.setBackground(Glass.surface(this, Theme.RADIUS_CARD));
        prompts.setStateListAnimator(null);
        prompts.setTextColor(TEXT_COLOR());
        prompts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        prompts.setOnClickListener(v -> savedPrompts());
        historyList.addView(prompts);
        String query = drawerSearch.getText().toString().trim();
        java.util.List<String[]> rows;
        try {
            JSONObject data = new JSONObject(json);
            JSONArray groups = data.optJSONArray("groups");
            rows = new java.util.ArrayList<>();
            for (int g = 0; groups != null && g < groups.length(); g++) {
                JSONObject group = groups.getJSONObject(g);
                JSONArray list = group.optJSONArray("rows");
                for (int r = 0; list != null && r < list.length(); r++) {
                    JSONObject row = list.getJSONObject(r);
                    rows.add(new String[]{row.optString("id"), row.optString("title", "(untitled)"),
                            row.optString("subtitle"), group.optString("section"),
                            String.valueOf(row.optBoolean("current")),
                            String.valueOf(row.optBoolean("pinned"))});
                }
            }
        } catch (Exception e) {
            rows = new java.util.ArrayList<>();
        }
        String lastSection = null;
        for (String[] row : rows) {
            if (!row[3].equals(lastSection)) {
                TextView head = new TextView(this);
                head.setText(row[3]);
                head.setTextColor(MUTED_COLOR());
                head.setTextSize(Theme.TYPE_META_SMALL);
                head.setPadding(dip(Theme.SPACE_L), dip(Theme.SPACE_M),
                        dip(Theme.SPACE_L), dip(Theme.SPACE_XS));
                head.setAllCaps(true);
                historyList.addView(head);
                lastSection = row[3];
            }
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.VERTICAL);
            line.setMinimumHeight(dip(48));
            line.setGravity(android.view.Gravity.CENTER_VERTICAL);
            line.setPadding(dip(Theme.SPACE_L), dip(Theme.SPACE_XS),
                    dip(Theme.SPACE_L), dip(Theme.SPACE_XS));
            line.setBackground(touchHighlight());
            TextView title = new TextView(this);
            title.setText(row[1]);
            title.setTextColor("true".equals(row[4]) ? OK_COLOR() : TEXT_COLOR());
            title.setTextSize(Theme.TYPE_BODY);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            line.addView(title);
            TextView sub = new TextView(this);
            sub.setText(row[2]);
            sub.setTextColor(MUTED_COLOR());
            sub.setTextSize(Theme.TYPE_META_SMALL);
            sub.setSingleLine(true);
            line.addView(sub);
            line.setOnClickListener(v -> openConversation(row[0], "true".equals(row[4])));
            line.setOnLongClickListener(v -> {
                conversationMenu(row[0], row[1], "true".equals(row[5]));
                return true;
            });
            historyList.addView(line);
        }
        if (rows.isEmpty()) {
            TextView none = new TextView(this);
            none.setText(query.isEmpty() ? "Chats you start appear here"
                    : "No chat matches the search");
            none.setTextColor(MUTED_COLOR());
            none.setTextSize(13);
            none.setPadding(dip(16), dip(16), dip(16), dip(16));
            historyList.addView(none);
        }
    }

    /** Rename, pin, export, delete for one saved conversation (long-press on its row). */
    private void conversationMenu(String id, String title, boolean pinned) {
        PopupMenu menu = new PopupMenu(this, historyList);
        menu.getMenu().add("Rename");
        menu.getMenu().add(pinned ? "Unpin" : "Pin to top");
        menu.getMenu().add("Export as Markdown");
        menu.getMenu().add("Export as JSON");
        menu.getMenu().add("Delete");
        menu.setOnMenuItemClickListener(item -> {
            String what = item.getTitle().toString();
            if ("Rename".equals(what)) {
                renameConversation(id, title);
            } else if ("Pin to top".equals(what) || "Unpin".equals(what)) {
                runBg(() -> {
                    try {
                        boot.callAttr("history_pin", id, "Pin to top".equals(what));
                    } catch (Exception ignored) {
                    }
                    runUi(this::refreshHistory);
                });
            } else if (what.startsWith("Export")) {
                exportConversation(id, what.endsWith("JSON") ? "json" : "md");
            } else if ("Delete".equals(what)) {
                Dialogs.confirm(this, "Delete chat", "Delete this conversation from this device? Its files stay in the workspace.", "Delete",
                        () -> deleteWithUndo(id));
            }
            return true;
        });
        menu.show();
    }

    private void renameConversation(String id, String title) {
        Dialogs.prompt(this, "Rename chat", title, value -> {
            if (value == null || value.trim().isEmpty()) {
                return;
            }
            runBg(() -> {
                try {
                    boot.callAttr("history_rename", id, value.trim());
                } catch (Exception ignored) {
                }
                runUi(this::refreshHistory);
            });
        });
    }

    /** Export through the share sheet; the text passes the Python redaction first (item 52). */
    private void exportConversation(String id, String fmt) {
        runBg(() -> {
            String text = "";
            String name = "chat";
            try {
                JSONObject out = new JSONObject(boot.callAttr("history_export", id, fmt).toString());
                text = out.optString("text", "");
                name = out.optString("title", "chat").replaceAll("[^A-Za-z0-9 _-]", "").trim();
                if (name.isEmpty()) {
                    name = "chat";
                }
            } catch (Exception ignored) {
            }
            final String payload = text;
            final String fileName = name;
            runUi(() -> {
                if (payload.isEmpty()) {
                    chatNote("The chat could not be exported.");
                    return;
                }
                android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND);
                send.setType("md".equals(fmt) ? "text/markdown" : "application/json");
                send.putExtra(android.content.Intent.EXTRA_TEXT, payload);
                send.putExtra(android.content.Intent.EXTRA_TITLE, fileName + ("md".equals(fmt) ? ".md" : ".json"));
                startActivity(android.content.Intent.createChooser(send, "Export chat"));
            });
        });
    }

    /** Delete after 5 seconds unless the user taps Undo (item 51). One at a time: a second
     * delete cancels the first one's timer (its row returns on refresh) and takes the bar. */
    private android.os.Handler undoHandler;
    private Runnable pendingDelete;
    private Runnable pendingHideBar;

    private void deleteWithUndo(String id) {
        if (undoHandler == null) {
            undoHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        }
        if (pendingDelete != null) {
            undoHandler.removeCallbacks(pendingDelete); // its chat is not deleted: undo won
        }
        if (pendingHideBar != null) {
            undoHandler.removeCallbacks(pendingHideBar);
        }
        refreshHistory(); // the row leaves the list at once
        Runnable gone = () -> runBg(() -> {
            try {
                boot.callAttr("history_delete", id);
            } catch (Exception ignored) {
            }
            runUi(this::refreshHistory);
        });
        pendingDelete = gone;
        undoHandler.postDelayed(gone, 5000);
        View bar = findViewById(R.id.history_undo_bar);
        if (bar != null) {
            ((TextView) bar.findViewById(R.id.history_undo_text)).setText("Chat deleted");
            bar.setVisibility(View.VISIBLE);
            View undo = bar.findViewById(R.id.history_undo);
            undo.setOnClickListener(v -> {
                undoHandler.removeCallbacks(pendingDelete);
                pendingDelete = null;
                bar.setVisibility(View.GONE);
                refreshHistory();
            });
            Runnable hide = () -> runUi(() -> bar.setVisibility(View.GONE));
            pendingHideBar = hide;
            undoHandler.postDelayed(hide, 5100);
        }
    }

    /** Opens a saved conversation; long chats ask first whether to summarize (item 47). */
    private void openConversation(String id, boolean isCurrent) {
        if (isCurrent) {
            openDrawer(false);
            return;
        }
        runBg(() -> {
            long tokens = 0;
            try {
                tokens = new JSONObject(boot.callAttr("history_size", id).toString()).optLong("tokens", 0);
            } catch (Exception ignored) {
            }
            final long cost = tokens;
            runUi(() -> {
                if (cost > 20000) {
                    Dialogs.newBuilder(this)
                            .setTitle("Long chat")
                            .setMessage("This chat is long. Summarize the older messages to save tokens?")
                            .setPositiveButton("Yes", (d, w) -> resumeConversation(id, true))
                            .setNegativeButton("Keep all", (d, w) -> resumeConversation(id, false))
                            .show();
                } else {
                    resumeConversation(id, false);
                }
            });
        });
    }

    private void resumeConversation(String id, boolean summarize) {
        openDrawer(false);
        runBg(() -> {
            String result;
            try {
                result = boot.callAttr("history_open", id, summarize).toString();
            } catch (Exception e) {
                result = "{\"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = result;
            runUi(() -> {
                try {
                    if (new JSONObject(payload).optString("error", "").isEmpty()) {
                        applyThinking(thinkingLevel());
                        setMode(planMode(), false);
                        updateEmptyState();
                        updateTitle();
                    } else {
                        chatNote("Couldn't load this chat. It can be deleted from the drawer.");
                    }
                } catch (Exception ignored) {
                }
            });
        });
    }

    /** Save the chosen (or typed) model id, off the UI thread, and say so in the chat. */
    private void applyModel(String modelId) {
        runBg(() -> {
            String said = "{}";
            try {
                said = boot.callAttr("model_set", modelId).toString();
            } catch (Exception e) {
                said = "{\"ok\": false, \"error\": \"" + (e.getClass().getSimpleName() + ": " + e.getMessage())
                        .replace("\\", "\\\\").replace("\"", "'") + "\"}";
            }
            final boolean ok = said.contains("\"ok\": true");
            final String message = ok ? "Model set: " + modelId : "Could not set the model: " + said;
            final String kind = ok ? K_ECHO : K_ERROR;
            runUi(() -> append(message, kind, null, null, null));
        });
    }

    // --- Provider & model as a Settings flow (issue: the chat picker blocked the chat) ------------

    /** A picker row: 15sp body, an optional description dimmed on the second line,
     * the current selection marked with a bullet. */
    private static CharSequence pickerLabel(String[] r, String currentTag) {
        String title = r[0] + (r[0].equals(currentTag) ? "  •" : "");
        if (r[1].isEmpty()) {
            return title;
        }
        android.text.SpannableString span = new android.text.SpannableString(title + "\n" + r[1]);
        span.setSpan(new android.text.style.ForegroundColorSpan(MUTED_COLOR()),
                title.length() + 1, span.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    /** A filterable list dialog: rows of (label, subtitle, tag), the current one marked, a pick.
     *  onTyped (when given) adds a "Use typed value" button that hands over the filter text.
     *  freeTags (when given) adds a "Free models only" switch that keeps rows whose tag is in it. */
    private void filterListDialog(String title, java.util.List<String[]> rows, String currentTag,
                                  java.util.function.Consumer<String> onPick,
                                  java.util.function.Consumer<String> onTyped) {
        filterListDialog(title, rows, currentTag, onPick, onTyped, null);
    }

    private void filterListDialog(String title, java.util.List<String[]> rows, String currentTag,
                                  java.util.function.Consumer<String> onPick,
                                  java.util.function.Consumer<String> onTyped,
                                  java.util.Set<String> freeTags) {
        final boolean hasFree = freeTags != null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_XS), dip(Theme.SPACE_M), 0);
        android.widget.EditText search = new android.widget.EditText(this);
        search.setHint("Filter" + (onTyped != null ? " or type a value" : ""));
        search.setSingleLine(true);
        search.setTextColor(TEXT_COLOR());
        search.setHintTextColor(MUTED_COLOR());
        search.setTextSize(Theme.TYPE_BODY);
        search.setBackground(inputWell());
        search.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                dip(Theme.SPACE_M), dip(Theme.SPACE_S));
        LinearLayout.LayoutParams searchSpan = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        searchSpan.bottomMargin = dip(Theme.SPACE_S);
        box.addView(search, searchSpan);
        final android.widget.CheckBox freeOnly = new android.widget.CheckBox(this);
        final TextView emptyFree = new TextView(this);
        if (hasFree) {
            freeOnly.setText("Free models only");
            freeOnly.setTextColor(TEXT_COLOR());
            freeOnly.setTextSize(14);
            freeOnly.setButtonTintList(new android.content.res.ColorStateList(
                    new int[][]{{-android.R.attr.state_checked}, {android.R.attr.state_checked}},
                    new int[]{MUTED_COLOR(), Theme.ACCENT}));
            freeOnly.setChecked(getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(PREF_FREE_MODELS, false));
            LinearLayout.LayoutParams freeSpan = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            freeSpan.bottomMargin = dip(Theme.SPACE_XS);
            box.addView(freeOnly, freeSpan);
            emptyFree.setText("No free models listed by this provider. Turn Free models only off to see all models.");
            emptyFree.setTextColor(MUTED_COLOR());
            emptyFree.setTextSize(Theme.TYPE_META);
            emptyFree.setPadding(dip(Theme.SPACE_XS), dip(Theme.SPACE_XS),
                    dip(Theme.SPACE_XS), dip(Theme.SPACE_S));
            emptyFree.setVisibility(View.GONE);
            box.addView(emptyFree);
        }
        android.widget.ListView list = new android.widget.ListView(this);
        Glass.hideScrollbars(list);
        list.setDivider(null);
        list.setChoiceMode(android.widget.AbsListView.CHOICE_MODE_SINGLE);
        // a FIXED height: the dialog panel measures wrap-content, so weight-0-and-expand
        // collapses the list to zero rows - a fixed height always scrolls and always shows
        list.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (int) (getResources().getDisplayMetrics().heightPixels * 0.5f)));
        java.util.List<String[]> shown = new java.util.ArrayList<>(rows);
        java.util.List<CharSequence> labels = new java.util.ArrayList<>();
        for (String[] r : shown) {
            labels.add(pickerLabel(r, currentTag));
        }
        android.widget.ArrayAdapter<CharSequence> adapter = new android.widget.ArrayAdapter<>(this,
                android.R.layout.simple_list_item_single_choice, labels) {
            @Override
            public android.view.View getView(int position, android.view.View convertView, android.view.ViewGroup parent) {
                android.view.View v = super.getView(position, convertView, parent);
                ((android.widget.TextView) v).setTextColor(TEXT_COLOR());
                ((android.widget.TextView) v).setTextSize(Theme.TYPE_BODY);
                v.setMinimumHeight(dip(48));
                return v;
            }
        };
        list.setAdapter(adapter);
        box.addView(list);  // the list was never attached to the dialog: it showed only the filter box
        int currentAt = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i)[0].equals(currentTag)) {
                currentAt = i;
            }
        }
        // the SELECTION follows the row's tag, not its index: filtering reshuffles the list,
        // and an index picked before a filter change would silently apply another row
        final String[] pickedTag = {currentAt >= 0 ? rows.get(currentAt)[2] : null};
        if (currentAt >= 0) {
            list.setItemChecked(currentAt, true);
        }
        // a row is SELECTED first; OK confirms it - nothing is applied by merely tapping
        list.setOnItemClickListener((p, v, pos, id) -> {
            pickedTag[0] = pos < shown.size() ? shown.get(pos)[2] : null;
            if (pickedTag[0] != null && pickedTag[0].isEmpty()) {
                pickedTag[0] = null;  // placeholder rows carry no tag
            }
        });
        final Runnable[] apply = new Runnable[1];
        apply[0] = () -> {
            String q = search.getText().toString().toLowerCase();
            boolean onlyFree = hasFree && freeOnly.isChecked();
            shown.clear();
            labels.clear();
            for (String[] r : rows) {
                if (onlyFree && !freeTags.contains(r[2])) {
                    continue;
                }
                if (q.isEmpty() || r[0].toLowerCase().contains(q) || r[1].toLowerCase().contains(q)
                        || r[2].toLowerCase().contains(q)) {
                    shown.add(r);
                    labels.add(pickerLabel(r, currentTag));
                }
            }
            emptyFree.setVisibility(onlyFree && shown.isEmpty() && !rows.isEmpty() ? View.VISIBLE : View.GONE);
            // keep the selection on the same row through the filter, or drop it when filtered away
            int again = -1;
            if (pickedTag[0] != null) {
                for (int i = 0; i < shown.size(); i++) {
                    if (pickedTag[0].equals(shown.get(i)[2])) {
                        again = i;
                        break;
                    }
                }
            }
            if (again >= 0) {
                list.setItemChecked(again, true);
            } else {
                list.clearChoices();
                pickedTag[0] = null;
            }
            adapter.notifyDataSetChanged();
        };
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                apply[0].run();
            }
        });
        if (hasFree) {
            freeOnly.setOnCheckedChangeListener((v, checked) -> {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putBoolean(PREF_FREE_MODELS, checked).apply();
                apply[0].run();
            });
        }
        android.app.AlertDialog.Builder builder = Dialogs.newBuilder(this)
                .setTitle(title)
                .setView(box)
                .setNegativeButton("Cancel", null);
        if (onTyped != null) {
            builder = builder.setNeutralButton("Use typed value", (d, w) -> {
                String typedValue = search.getText().toString().trim();
                if (!typedValue.isEmpty()) {
                    onTyped.accept(typedValue);
                }
            });
        }
        builder.setPositiveButton("OK", (d, w) -> {
            if (pickedTag[0] != null && !pickedTag[0].isEmpty()) {
                onPick.accept(pickedTag[0]);
            } else {
                android.widget.Toast.makeText(this, "Tap a row first, then OK", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        android.app.AlertDialog listDialog = builder.create();
        listDialog.show();
        apply[0].run(); // the saved Free models only setting applies from the first frame
        // bound the window: the weighted ListView then scrolls instead of clipping
        android.view.WindowManager.LayoutParams lp = listDialog.getWindow().getAttributes();
        lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.95f);
        lp.height = (int) (getResources().getDisplayMetrics().heightPixels * 0.75f);
        listDialog.getWindow().setAttributes(lp);
    }

    /** Settings > Provider & model: pick a provider, its fields, then its model. */
    private void providerSettings() {
        // providers_list() needs the Python session's extensions loaded (boot.py imports
        // a0lite.__main__ on the session thread); before that it returns an empty list.
        // ready is set only after extensions.load, and a FAILED boot never sets it but
        // sets sessionEnded - that case falls through so the real error is surfaced.
        if (!ready && !sessionEnded) {
            Dialogs.newBuilder(this)
                    .setTitle("Provider & model")
                    .setMessage("A0 Lite is still starting. The provider list needs the app's Python session, which loads in the first seconds after launch.")
                    .setPositiveButton("Retry", (d, w) -> providerSettings())
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        runBg(() -> {
            String json = "{\"providers\": []}";
            String failed = "";
            try {
                json = boot.callAttr("providers_list").toString();
            } catch (Exception e) {
                failed = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            final String payload = json;
            final String callError = failed;
            runUi(() -> {
                java.util.List<String[]> rows = new java.util.ArrayList<>();
                String current = "";
                String pythonError = "";
                try {
                    JSONObject data = new JSONObject(payload);
                    pythonError = data.optString("error", "");
                    org.json.JSONArray list = data.optJSONArray("providers");
                    for (int i = 0; list != null && i < list.length(); i++) {
                        JSONObject p = list.getJSONObject(i);
                        if (p.optBoolean("current")) {
                            current = p.optString("title");
                        }
                        rows.add(new String[]{p.optString("title"), p.optString("description"), p.optString("name")});
                    }
                } catch (Exception ignored) {
                }
                if (rows.isEmpty()) {
                    // the reason goes IN THE DIALOG, not only the chat: an empty picker
                    // that just closes looks like the feature is gone
                    String why = !callError.isEmpty() ? callError : (!pythonError.isEmpty() ? pythonError : "");
                    Dialogs.newBuilder(this)
                            .setTitle("Provider & model")
                            .setMessage(why.isEmpty()
                                    ? "No providers are known. Is the app's Python session running?\n"
                                      + "(Open this again once the app has fully started.)"
                                    : "Could not list providers:\n" + why)
                            .setPositiveButton("OK", null)
                            .show();
                    return;
                }
                // the fixed "Add gateway..." row at the bottom of the picker (v0.19.0);
                // its tag cannot collide with a provider name, which is always a slug
                rows.add(new String[]{"Add gateway...", "Connect a custom OpenAI- or Anthropic-compatible endpoint",
                        GATEWAY_ROW_TAG});
                filterListDialog("Provider", rows, current, picked -> {
                    if (GATEWAY_ROW_TAG.equals(picked)) {
                        addGatewayDialog();
                        return;
                    }
                    providerFields(picked);
                }, null);
            });
        });
    }

    /** The "Add gateway..." form: a named custom gateway the Python side saves as a
     *  provider of its own (boot.gateway_add). The key is never prefilled or echoed;
     *  it goes to the environment on the Python side, config.json keeps a placeholder. */
    private void addGatewayDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dip(Theme.SPACE_L);
        box.setPadding(pad, pad, pad, 0);

        fieldLabel(box, "Display name");
        EditText nameField = field(box, "My gateway", "");

        fieldLabel(box, "Base URL");
        EditText urlField = field(box, "https://example.com/v1", "");
        urlField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        android.widget.RadioGroup authGroup = gatewayAuthPicker(box, "bearer");

        fieldLabel(box, "Protocol");
        // an EXPLICIT picker, not free text: the values are fixed on both sides
        android.widget.RadioGroup proto = new android.widget.RadioGroup(this);
        android.widget.RadioButton chatChoice = new android.widget.RadioButton(this);
        chatChoice.setText("OpenAI-compatible (chat completions)");
        chatChoice.setTextColor(TEXT_COLOR());
        chatChoice.setTextSize(14);
        android.widget.RadioButton anthropicChoice = new android.widget.RadioButton(this);
        anthropicChoice.setText("Anthropic Messages");
        anthropicChoice.setTextColor(TEXT_COLOR());
        anthropicChoice.setTextSize(14);
        android.widget.RadioButton responsesChoice = new android.widget.RadioButton(this);
        responsesChoice.setText("Responses API (wire_api = responses)");
        responsesChoice.setTextColor(TEXT_COLOR());
        responsesChoice.setTextSize(14);
        proto.addView(chatChoice);
        proto.addView(anthropicChoice);
        proto.addView(responsesChoice);
        chatChoice.setChecked(true);
        box.addView(proto);

        fieldLabel(box, "API key (optional)");
        EditText keyField = field(box, "enter a new value", "");
        keyField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);

        TextView note = new TextView(this);
        note.setText("The API key is stored privately on the phone and is never shown again.");
        note.setTextColor(MUTED_COLOR());
        note.setTextSize(Theme.TYPE_META);
        note.setPadding(0, dip(Theme.SPACE_S), 0, 0);
        box.addView(note);

        android.app.AlertDialog dialog = Dialogs.newBuilder(this)
                .setTitle("Add gateway")
                .setView(scrollableForm(box))
                .setPositiveButton("Save", null) // replaced below: Save only after the fields check out
                .setNegativeButton("Cancel", null)
                .show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String title = nameField.getText().toString().trim();
            String url = urlField.getText().toString().trim();
            String api = anthropicChoice.isChecked() ? "anthropic"
                    : responsesChoice.isChecked() ? "responses" : "chat";
            if (title.isEmpty()) {
                Toast.makeText(this, "A display name is required", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                Toast.makeText(this, "The base URL must start with http:// or https://",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            final String theTitle = title;
            final String theUrl = url;
            final String theApi = api;
            final String theAuth = gatewayAuthValue(authGroup);
            final String theKey = keyField.getText().toString().trim();  // read on the UI thread
            runBg(() -> {
                String said;
                try {
                    said = boot.callAttr("gateway_add", theTitle, theUrl, theApi, theKey,
                            theAuth).toString();
                } catch (Exception e) {
                    said = "{\"ok\": false, \"error\": \""
                            + pythonMessage(e).replace("\"", "'") + "\"}";
                }
                final String payload = said;
                runUi(() -> {
                    try {
                        JSONObject answer = new JSONObject(payload);
                        if (answer.optBoolean("ok", false)) {
                            dialog.dismiss();
                            String slug = answer.optString("name", "");
                            append("Gateway added: " + slug + " - now pick a model.", K_ECHO, null, null, null);
                            providerModels(slug);
                        } else {
                            // the Python validation refused: the reason goes in a dialog,
                            // the form stays open (its fields keep the typed values)
                            Dialogs.newBuilder(this)
                                    .setTitle("Add gateway")
                                    .setMessage("Could not add the gateway:\n"
                                            + answer.optString("error", "unknown error"))
                                    .setPositiveButton("OK", null)
                                    .show();
                        }
                    } catch (Exception ignored) {
                    }
                });
            });
        });
    }

    /** The chosen provider: ask for its fields (url, key), then offer its models. */
    private void providerFields(String name) {
        runBg(() -> {
            String json = "{\"fields\": []}";
            String failed = "";
            try {
                json = boot.callAttr("provider_fields", name).toString();
            } catch (Exception e) {
                failed = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            final String payload = json;
            final String callError = failed;
            runUi(() -> {
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                int pad = dip(Theme.SPACE_L);
                box.setPadding(pad, pad, pad, 0);
                java.util.List<android.widget.EditText> edits = new java.util.ArrayList<>();
                java.util.List<String> names = new java.util.ArrayList<>();
                // a gateway's protocol field: a two-choice picker instead of a text box
                final String[] apiChoice = {null};
                final android.widget.RadioGroup[] authChoice = {null};
                String pythonError = "";
                try {
                    JSONObject data = new JSONObject(payload);
                    pythonError = data.optString("error", "");
                    org.json.JSONArray fields = data.optJSONArray("fields");
                    for (int i = 0; fields != null && i < fields.length(); i++) {
                        JSONObject f = fields.getJSONObject(i);
                        String mark = f.optBoolean("set") ? " (set)" : "";
                        fieldLabel(box, f.optString("label") + mark);
                        if ("auth".equals(f.optString("field"))) {
                            authChoice[0] = gatewayAuthPicker(box, f.optString("value", "bearer"));
                            continue;
                        }
                        if ("api".equals(f.optString("field"))) { // gateway protocol (v0.19.0)
                            android.widget.RadioGroup proto = new android.widget.RadioGroup(this);
                            android.widget.RadioButton chatChoice = new android.widget.RadioButton(this);
                            chatChoice.setText("OpenAI-compatible (chat completions)");
                            chatChoice.setTextColor(TEXT_COLOR());
                            chatChoice.setTextSize(14);
                            android.widget.RadioButton anthropicChoice = new android.widget.RadioButton(this);
                            anthropicChoice.setText("Anthropic Messages");
                            anthropicChoice.setTextColor(TEXT_COLOR());
                            anthropicChoice.setTextSize(14);
                            android.widget.RadioButton responsesChoice = new android.widget.RadioButton(this);
                            responsesChoice.setText("Responses API (wire_api = responses)");
                            responsesChoice.setTextColor(TEXT_COLOR());
                            responsesChoice.setTextSize(14);
                            proto.addView(chatChoice);
                            proto.addView(anthropicChoice);
                            proto.addView(responsesChoice);
                            String currentApi = f.optString("value");
                            if ("anthropic".equals(currentApi)) {
                                anthropicChoice.setChecked(true);
                            } else if ("responses".equals(currentApi)) {
                                responsesChoice.setChecked(true);
                            } else {
                                chatChoice.setChecked(true);
                            }
                            proto.setOnCheckedChangeListener((g, id2) ->
                                    apiChoice[0] = responsesChoice.isChecked() ? "responses"
                                            : anthropicChoice.isChecked() ? "anthropic" : "chat");
                            apiChoice[0] = "responses".equals(currentApi) ? "responses"
                                    : "anthropic".equals(currentApi) ? "anthropic" : "chat";
                            box.addView(proto);
                            continue; // no EditText for this one; apiChoice rides the Save below
                        }
                        android.widget.EditText edit = field(box,
                                f.optBoolean("secret") ? "enter a new value" : "",
                                f.optBoolean("secret") ? "" : f.optString("value"));
                        if (f.optBoolean("secret")) {
                            edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                                    | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
                        } else if ("url".equals(f.optString("field"))) {
                            edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                                    | android.text.InputType.TYPE_TEXT_VARIATION_URI);
                        }
                        edits.add(edit);
                        names.add(f.optString("field"));
                    }
                } catch (Exception ignored) {
                }
                if (edits.isEmpty() && (!callError.isEmpty() || !pythonError.isEmpty())) {
                    String why = !callError.isEmpty() ? callError : pythonError;
                    append("Could not load the settings of " + name + ": " + why, K_ERROR, null, null, null);
                    return;  // an empty fields dialog would only pretend to save
                }
                TextView note = new TextView(this);
                note.setText("The API key is stored privately on the phone and is never shown again.");
                note.setTextColor(MUTED_COLOR());
                note.setTextSize(Theme.TYPE_META);
                note.setPadding(0, dip(Theme.SPACE_S), 0, 0);
                box.addView(note);
                String saveLabel = "freellmapi".equals(name) ? "Save & test" : "Save";
                Dialogs.newBuilder(this)
                        .setTitle(name)
                        .setView(scrollableForm(box))
                        .setPositiveButton(saveLabel, (d, w) -> {
                            JSONObject values = new JSONObject();
                            for (int i = 0; i < edits.size(); i++) {
                                String value = edits.get(i).getText().toString().trim();
                                if (!value.isEmpty()) {
                                    try {
                                        values.put(names.get(i), value);
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                            if (apiChoice[0] != null) { // the gateway's protocol picker
                                try {
                                    values.put("api", apiChoice[0]);
                                } catch (Exception ignored) {
                                }
                            }
                            if (authChoice[0] != null) {
                                try {
                                    values.put("auth", gatewayAuthValue(authChoice[0]));
                                } catch (Exception ignored) {
                                }
                            }
                            final String theName = name;
                            runBg(() -> {
                                String said = "{}";
                                try {
                                    said = boot.callAttr("provider_apply", theName, values.toString()).toString();
                                } catch (Exception ignored) {
                                }
                                final String applySaid = said;
                                runUi(() -> {
                                    if (!applySaid.contains("\"ok\": true")) {
                                        append("Could not save the provider: " + applySaid, K_ERROR, null, null, null);
                                        return;
                                    } else {
                                        append("Provider saved: " + theName + " - now pick a model.", K_ECHO, null, null, null);
                                    }
                                    providerModels(theName);
                                });
                            });
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        });
    }

    /** The provider's models in the same filter list; a typed value is used as the id. */
    private void providerModels(String name) {
        android.app.AlertDialog loading = Dialogs.newBuilder(this)
                .setTitle(name)
                .setMessage("Loading models...")
                .setCancelable(true)
                .show();
        final boolean[] cancelled = {false};
        loading.setOnCancelListener(d -> cancelled[0] = true);
        runBg(() -> {
            String json = "{\"models\": []}";
            String failed = "";
            try {
                json = boot.callAttr("models_list", name).toString();
            } catch (Exception e) {
                failed = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            final String payload = json;
            final String callError = failed;
            runUi(() -> {
                if (cancelled[0] || isFinishing() || isDestroyed()) return;
                try {
                    loading.dismiss();
                } catch (Exception ignored) {
                }
                java.util.List<String[]> rows = new java.util.ArrayList<>();
                java.util.Set<String> free = new java.util.HashSet<>();
                String error = callError;
                String current = "";
                try {
                    JSONObject data = new JSONObject(payload);
                    if (data.optBoolean("auth_error")) {
                        Dialogs.newBuilder(this)
                                .setTitle("Connection rejected")
                                .setMessage(data.optString("error"))
                                .setPositiveButton("Edit settings", (d, w) -> providerFields(name))
                                .setNeutralButton("Retry", (d, w) -> providerModels(name))
                                .setNegativeButton("Cancel", null)
                                .show();
                    }
                    if (error.isEmpty()) {
                        error = data.optString("error", "");
                    }
                    org.json.JSONArray freeList = data.optJSONArray("free");
                    for (int i = 0; freeList != null && i < freeList.length(); i++) {
                        free.add(freeList.getString(i));
                    }
                    org.json.JSONArray models = data.optJSONArray("models");
                    for (int i = 0; models != null && i < models.length(); i++) {
                        rows.add(new String[]{models.getString(i), "", models.getString(i)});
                    }
                } catch (Exception ignored) {
                }
                if (!error.isEmpty()) {
                    append("Could not load models: " + error + " — type the model id instead.", K_ERROR, null, null, null);
                }
                if (rows.isEmpty()) {
                    rows.add(new String[]{error.isEmpty() ? "No models listed — type an id below" : "Type the model id in the filter box", "", ""});
                }
                filterListDialog("Model from " + name, rows, current, picked -> {
                    if (picked == null || picked.isEmpty()) {
                        android.widget.Toast.makeText(this,
                                "Type the model id in the filter box, then tap Use typed value",
                                android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    applyModel(picked);
                }, this::applyModel, rows.get(0)[2].isEmpty() ? null : free);
            });
        });
    }

    // --- Tools (stage K) ----------------------------------------------------------------------------

    /** The Tools page: one row per standard tool, its switch, status, policy and token cost. */
    private void refreshTools() {
        if (toolsList == null) {
            return;
        }
        runBg(() -> {
            String json = "{\"tools\": []}";
            try {
                json = boot.callAttr("tools_overview").toString();
            } catch (Exception ignored) {
            }
            final String payload = json;
            runUi(() -> renderTools(payload));
        });
    }

    private void renderTools(String json) {
        toolsList.removeAllViews();
        JSONArray list = new JSONArray();
        long total = 0;
        boolean keySet = false;
        String deferred = "";
        try {
            JSONObject data = new JSONObject(json);
            list = data.optJSONArray("tools") == null ? new JSONArray() : data.optJSONArray("tools");
            total = data.optLong("total_tokens", 0);
            keySet = data.optBoolean("search_key_set", false);
            JSONArray gone = data.optJSONArray("deferred");
            deferred = gone == null ? "" : gone.toString();
        } catch (Exception ignored) {
        }
        TextView cost = new TextView(this);
        cost.setText(String.format(java.util.Locale.US,
                "Tool schemas cost about %.1fK tokens per message.", total / 1000.0)
                + (deferred.isEmpty() || "[]".equals(deferred)
                        ? "" : " Some tools load on demand via tool_search to save tokens."));
        cost.setTextColor(MUTED_COLOR());
        cost.setTextSize(Theme.TYPE_META);
        cost.setPadding(0, dip(Theme.SPACE_XS), 0, dip(Theme.SPACE_S));
        toolsList.addView(cost);
        for (int i = 0; i < list.length(); i++) {
            if (i > 0) { // a 1dp stroke divider between the tool rows
                View divider = new View(this);
                divider.setBackgroundColor(STROKE());
                toolsList.addView(divider, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dip(1)));
            }
            try {
                toolsList.addView(toolRow(list.getJSONObject(i)));
            } catch (Exception ignored) {
            }
        }
        if (list.length() == 0) {
            toolsList.addView(hintRow("No tools to show yet. They appear once the app has started."));
        }
        TextView note = new TextView(this);
        note.setText("Permissions: Allow runs a tool at once, Ask shows the Allow card first "
                + "(once per chat; code_execution asks every run), Deny refuses its calls. "
                + "code_execution is not a sandbox: model-written code runs with the app's own "
                + "permissions and is confirmed with the full code on every run. computer use and "
                + "image generation are not available on Android. Every tool passes through secret "
                + "redaction; in Plan mode only read-only tools run.");
        note.setTextColor(MUTED_COLOR());
        note.setTextSize(Theme.TYPE_META);
        note.setPadding(0, dip(Theme.SPACE_M), 0, dip(Theme.SPACE_XS));
        toolsList.addView(note);
    }

    private LinearLayout toolRow(JSONObject t) {
        String name = t.optString("name");
        boolean on = t.optBoolean("on", false);
        String status = t.optString("status", "ready");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dip(Theme.SPACE_S), 0, dip(Theme.SPACE_S));
        row.setMinimumHeight(dip(48));
        row.setBackground(touchHighlight());
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(name);
        title.setTextColor("not available".equals(status) ? MUTED_COLOR() : TEXT_COLOR());
        title.setTextSize(Theme.TYPE_TITLE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        if (!"not available".equals(status)) {
            android.widget.Switch onSwitch = themedSwitch(on, "Enable " + name);
            onSwitch.setOnCheckedChangeListener((v, checked) -> runBg(() -> {
                try {
                    boot.callAttr("tools_set_enabled", name, checked);
                } catch (Exception ignored) {
                }
                runUi(this::refreshTools);
            }));
            head.addView(onSwitch);
        }
        row.addView(head);
        String sub = t.optString("description") + " · " + status;
        int tokens = t.optInt("tokens", 0);
        if (tokens > 0) {
            sub = sub + String.format(java.util.Locale.US, " · about %d tokens", tokens);
        }
        TextView line = new TextView(this);
        line.setText(sub);
        line.setTextColor(MUTED_COLOR());
        line.setTextSize(Theme.TYPE_META);
        line.setSingleLine(false);
        row.addView(line);
        if (!"not available".equals(status)) {
            String perm = t.optString("permission", "");
            if (perm.isEmpty()) { // older overview JSON without the field: read the policy text
                String pol = t.optString("policy", "");
                perm = "denied".equals(pol) ? "deny" : pol.startsWith("ask") ? "ask" : "allow";
            }
            final String current = perm;
            LinearLayout permRow = new LinearLayout(this);
            permRow.setOrientation(LinearLayout.HORIZONTAL);
            permRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            permRow.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
            TextView permLabel = new TextView(this);
            permLabel.setText("Permission");
            permLabel.setTextColor(MUTED_COLOR());
            permLabel.setTextSize(Theme.TYPE_META_SMALL);
            LinearLayout.LayoutParams labelSize = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            labelSize.rightMargin = dip(Theme.SPACE_S);
            permRow.addView(permLabel, labelSize);
            String[][] choices = {{"allow", "Allow"}, {"ask", "Ask"}, {"deny", "Deny"}};
            for (String[] choice : choices) {
                final String mode = choice[0];
                boolean selected = mode.equals(current);
                TextView chip = new TextView(this);
                chip.setText(choice[1]);
                chip.setTextSize(Theme.TYPE_META);
                chip.setTextColor(selected ? OK_COLOR() : MUTED_COLOR());
                chip.setPadding(dip(Theme.SPACE_M), 0, dip(Theme.SPACE_M), 0);
                chip.setGravity(android.view.Gravity.CENTER_VERTICAL);
                GradientDrawable pill = selected ? Glass.accent(this, 18) : Glass.surface(this, 18);
                chip.setBackground(pill);
                chip.setContentDescription(choice[1] + " " + name + " tool calls");
                chip.setOnClickListener(v -> {
                    if (mode.equals(current)) {
                        return;
                    }
                    runBg(() -> {
                        try {
                            boot.callAttr("tools_set_permission", name, mode);
                        } catch (Exception ignored) {
                        }
                        runUi(this::refreshTools);
                    });
                });
                LinearLayout.LayoutParams chipSize = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dip(30));
                chipSize.rightMargin = dip(Theme.SPACE_S);
                permRow.addView(chip, chipSize);
            }
            row.addView(permRow);
        }
        if ("web_search".equals(name)) {
            row.setOnClickListener(v -> searchSetup());
        }
        return row;
    }

    /** Web search setup: backend, its URL, and the API key (Keystore only, never shown). */
    private void searchSetup() {
        runBg(() -> {
            String said = "{}";
            try { // the current backend choice comes from the Python config
                said = boot.callAttr("tools_overview").toString();
            } catch (Exception ignored) {
            }
            final String payload = said;
            runUi(() -> {
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                int pad = dip(Theme.SPACE_L);
                box.setPadding(pad, pad, pad, 0);
                TextView label = new TextView(this);
                label.setText("Backend: none, Brave Search (needs a key), or a self-hosted SearXNG URL. "
                        + "The key is stored in the phone's Keystore and is never sent to the model.");
                label.setTextColor(MUTED_COLOR());
                label.setTextSize(12);
                label.setLineSpacing(0, 1.15f);
                box.addView(label);
                android.widget.EditText url = new android.widget.EditText(this);
                url.setHint("SearXNG URL (https, JSON format)");
                url.setSingleLine(true);
                url.setTextColor(TEXT_COLOR());
                url.setHintTextColor(MUTED_COLOR());
                url.setBackground(inputWell());
                url.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                        dip(Theme.SPACE_M), dip(Theme.SPACE_S));
                LinearLayout.LayoutParams urlSpan = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                urlSpan.topMargin = dip(Theme.SPACE_S);
                urlSpan.bottomMargin = dip(Theme.SPACE_S);
                box.addView(url, urlSpan);
                android.widget.EditText key = new android.widget.EditText(this);
                key.setHint("Brave API key (leave empty to keep)");
                key.setSingleLine(true);
                key.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
                key.setTextColor(TEXT_COLOR());
                key.setHintTextColor(MUTED_COLOR());
                key.setBackground(inputWell());
                key.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                        dip(Theme.SPACE_M), dip(Theme.SPACE_S));
                LinearLayout.LayoutParams keySpan = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                keySpan.bottomMargin = dip(Theme.SPACE_S);
                box.addView(key, keySpan);
                android.widget.RadioGroup backend = new android.widget.RadioGroup(this);
                int noneId = android.view.View.generateViewId();
                int braveId = android.view.View.generateViewId();
                int searxId = android.view.View.generateViewId();
                android.content.res.ColorStateList radioTint = new android.content.res.ColorStateList(
                        new int[][]{{-android.R.attr.state_checked}, {android.R.attr.state_checked}},
                        new int[]{MUTED_COLOR(), Theme.ACCENT});
                android.widget.RadioButton none = new android.widget.RadioButton(this);
                none.setText("None");
                none.setId(noneId);
                android.widget.RadioButton brave = new android.widget.RadioButton(this);
                brave.setText("Brave Search API");
                brave.setId(braveId);
                android.widget.RadioButton searx = new android.widget.RadioButton(this);
                searx.setText("SearXNG");
                searx.setId(searxId);
                for (android.widget.RadioButton radio : new android.widget.RadioButton[]{none, brave, searx}) {
                    radio.setTextColor(TEXT_COLOR());
                    radio.setTextSize(14);
                    radio.setButtonTintList(radioTint);
                }
                backend.addView(none);
                backend.addView(brave);
                backend.addView(searx);
                box.addView(backend);
                String current = "";
                try { // what is configured now, to preselect the radio and show the URL
                    JSONObject cfg = new JSONObject(payload);
                    current = cfg.optString("search_backend", "");
                    url.setText(cfg.optString("search_url", ""));
                } catch (Exception ignored) {
                }
                if ("brave".equals(current)) {
                    brave.setChecked(true);
                } else if ("searxng".equals(current)) {
                    searx.setChecked(true);
                } else {
                    none.setChecked(true);
                }
                Dialogs.newBuilder(this)
                        .setTitle("Web search")
                        .setView(box)
                        .setPositiveButton("Save", (d, w) -> {
                            final String chosen = brave.isChecked() ? "brave" : searx.isChecked() ? "searxng" : "";
                            final String theUrl = url.getText().toString().trim();
                            final String theKey = key.getText().toString().trim();
                            runBg(() -> {
                                try {
                                    boot.callAttr("tools_search_config", chosen, theUrl);
                                    if (!theKey.isEmpty()) {
                                        boot.callAttr("tools_search_key", theKey);
                                    }
                                } catch (Exception ignored) {
                                }
                                runUi(this::refreshTools);
                            });
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        });
    }

    /** The Memory screen (item 2.4): the files, their editor, delete, clear. */
    private void memoryDialog() {
        runBg(() -> {
            String json = "{\"files\": []}";
            try {
                json = boot.callAttr("memory_files").toString();
            } catch (Exception ignored) {
            }
            final String payload = json;
            runUi(() -> {
                java.util.List<String> names = new java.util.ArrayList<>();
                java.util.List<String> paths = new java.util.ArrayList<>();
                try {
                    JSONArray files = new JSONObject(payload).optJSONArray("files");
                    for (int i = 0; files != null && i < files.length(); i++) {
                        JSONObject f = files.getJSONObject(i);
                        paths.add(f.optString("path"));
                        names.add(f.optString("path") + "  (" + f.optLong("size", 0) + " B)");
                    }
                } catch (Exception ignored) {
                }
                if (names.isEmpty()) {
                    names.add("(no memory files)");
                    paths.add("");
                }
                final java.util.List<String> thePaths = paths;
                Dialogs.newBuilder(this)
                        .setTitle("Memory")
                        .setItems(names.toArray(new String[0]), (d, w) -> {
                            if (w >= thePaths.size() || thePaths.get(w).isEmpty()) {
                                return;
                            }
                            memoryEditor(thePaths.get(w)); // the real path, not a parsed label
                        })
                        .setNeutralButton("Clear memory", (d, w) -> Dialogs.newBuilder(this)
                                .setMessage("Delete all memory files?")
                                .setPositiveButton("Delete", (d2, w2) -> runBg(() -> {
                                    try {
                                        boot.callAttr("memory_clear");
                                    } catch (Exception ignored) {
                                    }
                                }))
                                .setNegativeButton("Cancel", null)
                                .show())
                        .setNegativeButton("Close", null)
                        .show();
            });
        });
    }

    /** One memory file: view and edit its text, save, or delete it. */
    private void memoryEditor(String rel) {
        runBg(() -> {
            String text = "";
            try {
                text = boot.callAttr("memory_read", rel).toString();
            } catch (Exception ignored) {
            }
            final String body = text;
            runUi(() -> {
                android.widget.LinearLayout box = new android.widget.LinearLayout(this);
                box.setOrientation(android.widget.LinearLayout.VERTICAL);
                int pad = dip(Theme.SPACE_L);
                box.setPadding(pad, dip(Theme.SPACE_S), pad, 0);
                android.widget.EditText edit = new android.widget.EditText(this);
                edit.setText(body);
                edit.setHint("Empty memory file");
                edit.setMinLines(6);
                edit.setTextSize(14);
                edit.setGravity(android.view.Gravity.TOP);
                edit.setTextColor(TEXT_COLOR());
                edit.setHintTextColor(MUTED_COLOR());
                edit.setBackground(inputWell()); // the memory editor matches the dialog wells
                edit.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                        dip(Theme.SPACE_M), dip(Theme.SPACE_S));
                box.addView(edit, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                Dialogs.newBuilder(this)
                        .setTitle(rel)
                        .setView(box)
                        .setPositiveButton("Save", (d, w) -> runBg(() -> {
                            try {
                                boot.callAttr("memory_write", rel, edit.getText().toString());
                            } catch (Exception ignored) {
                            }
                        }))
                        .setNeutralButton("Delete", (d, w) -> Dialogs.newBuilder(this)
                                .setMessage("Delete " + rel + "?")
                                .setPositiveButton("Delete", (d2, w2) -> runBg(() -> {
                                    try {
                                        boot.callAttr("memory_delete", rel);
                                    } catch (Exception ignored) {
                                    }
                                }))
                                .setNegativeButton("Cancel", null)
                                .show())
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        });
    }

    // --- Connectors (MCP servers, section C) ------------------------------------------------------

    /** The Connectors page: fetched again whenever it is opened or something changes. */
    private void refreshConnectors() {
        if (connectorList == null) {
            return;
        }
        runBg(() -> {
            String json;
            try {
                json = boot.callAttr("connectors_list").toString();
            } catch (Exception e) {
                json = "{}";
            }
            final String payload = json;
            runUi(() -> renderConnectors(payload));
        });
    }

    private TextView connectorText(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT_BOLD);
        return text;
    }

    private View connectorMark(JSONObject connector) {
        int icon = ConnectorIcons.forEndpoint(entryUrl(connector));
        if (icon != 0) {
            ImageView logo = new ImageView(this);
            logo.setImageResource(icon);
            logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            logo.setLayoutParams(new LinearLayout.LayoutParams(dip(42), dip(42)));
            return logo;
        }
        String name = connector.optString("name");
        String initial = name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1));
        int[] palette = {Theme.LINK, Theme.WARN, Theme.ERROR, Theme.ACCENT};
        int color = palette[name.hashCode() & 3];
        TextView mark = connectorText(initial.toUpperCase(java.util.Locale.ROOT), 18, color, true);
        mark.setGravity(android.view.Gravity.CENTER);
        mark.setBackground(Glass.tint(this, color, 12));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mark.setLayoutParams(new LinearLayout.LayoutParams(dip(42), dip(42)));
        return mark;
    }

    private void renderConnectors(String json) {
        connectorPayload = json;
        connectorList.removeAllViews();
        LinearLayout content = findViewById(R.id.connector_content);
        JSONObject data;
        try {
            data = new JSONObject(json);
        } catch (Exception ignored) {
            data = new JSONObject();
        }
        JSONArray list = data.optJSONArray("connectors");
        boolean empty = list == null || list.length() == 0;
        boolean wide = wideLayout.isWide();
        content.setGravity(empty ? android.view.Gravity.CENTER_VERTICAL : android.view.Gravity.TOP);
        LinearLayout actions = findViewById(R.id.connector_actions);
        // On wide screens the illustration sits beside the setup copy and its two actions.
        if (actions.getChildCount() > 2) actions.removeViews(0, actions.getChildCount() - 2);
        if (list == null) {
            connectorList.addView(connectorText("Couldn’t load connectors", 18, TEXT_COLOR(), true));
            connectorList.addView(skillButton("Try again", v -> refreshConnectors()));
            return;
        }
        if (empty) {
            connectorList.addView(new ConnectorArt(this), ViewGroup.LayoutParams.MATCH_PARENT, dip(140));
            TextView title = connectorText("Connect your tools", 24, TEXT_COLOR(), true);
            title.setGravity(android.view.Gravity.CENTER);
            title.setPadding(0, dip(24), 0, dip(8));
            LinearLayout intro = wide ? actions : connectorList;
            if (wide) title.setPadding(0, 0, 0, dip(4));
            intro.addView(title, wide ? 0 : -1);
            TextView body = connectorText("Choose which tools A0 Lite can use from remote MCP servers.",
                    15, MUTED_COLOR(), false);
            body.setGravity(android.view.Gravity.CENTER);
            body.setLineSpacing(dip(2), 1f);
            body.setPadding(dip(12), 0, dip(12), dip(12));
            if (wide) body.setPadding(0, 0, 0, 0);
            intro.addView(body, wide ? 1 : -1);
            return;
        }
        int enabled = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item != null && item.optBoolean("enabled", true)) enabled++;
        }
        connectorList.addView(connectorText("Your connectors", 20, TEXT_COLOR(), true));
        int count = data.optInt("total_tools");
        TextView summary = connectorText(enabled + " enabled  ·  " + count + (count == 1 ? " tool" : " tools")
                + "  ·  ~" + java.text.NumberFormat.getIntegerInstance().format(data.optLong("total_tokens"))
                + " tokens per message", 13, MUTED_COLOR(), false);
        summary.setPadding(0, dip(4), 0, dip(16));
        connectorList.addView(summary);
        if (data.optBoolean("truncated")) {
            TextView warning = connectorText("Only the first 64 enabled tools are available.", 14, Theme.WARN, false);
            warning.setPadding(0, 0, 0, dip(12));
            connectorList.addView(warning);
        }
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item != null) connectorList.addView(connectorRow(item));
        }
    }

    private LinearLayout connectorRow(JSONObject c) {
        String id = c.optString("id");
        String name = c.optString("name");
        boolean enabled = c.optBoolean("enabled", true);
        boolean expired = "expired".equals(c.optString("oauth_status")) || "expired".equals(c.optString("status"));
        boolean failed = "error".equals(c.optString("status"));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        int pad = dip(14);
        row.setPadding(pad, pad, pad, pad);
        row.setBackground(cardClickBackdrop());
        LinearLayout.LayoutParams span = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        span.bottomMargin = dip(10);
        row.setLayoutParams(span);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.addView(connectorMark(c));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dip(12), 0, dip(8), 0);
        labels.addView(connectorText(name, 16, TEXT_COLOR(), true));
        TextView host = connectorText(c.optString("host"), 13, MUTED_COLOR(), false);
        host.setSingleLine();
        host.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        labels.addView(host);
        head.addView(labels, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        android.widget.Switch on = themedSwitch(enabled, "Enable " + name);
        on.setMinimumHeight(dip(48));
        on.setMinimumWidth(dip(48));
        on.setOnCheckedChangeListener((v, checked) -> runBg(() -> {
            try {
                boot.callAttr("connectors_set_enabled", id, checked);
            } catch (Exception ignored) {
            }
            runUi(this::refreshConnectors);
        }));
        head.addView(on);
        row.addView(head);
        String state = !enabled ? "Disabled" : expired ? "Authorization expired" : failed ? "Connection error" : "Enabled";
        int count = c.optInt("tool_count");
        TextView sub = connectorText(state + "  ·  " + count + (count == 1 ? " tool" : " tools")
                + "  ·  " + authBadge(c.optString("auth")), 13,
                enabled && (expired || failed) ? ERROR_COLOR() : MUTED_COLOR(), false);
        sub.setPadding(0, dip(10), 0, 0);
        row.addView(sub);
        row.setFocusable(true);
        row.setOnClickListener(v -> connectorDetail(id, name, c));
        return row;
    }

    /** One connector: per-tool switches, refresh, edit, delete (item 18). */
    private void connectorDetail(String id, String name, JSONObject c) {
        runBg(() -> { // refresh first, so the tool list is current
            try {
                boot.callAttr("connectors_refresh", id);
            } catch (Exception ignored) {
            }
            String json;
            try {
                json = boot.callAttr("connectors_list").toString();
            } catch (Exception e) {
                json = "{\"connectors\": []}";
            }
            String catalog = libraryJson; // for the pre-registered OAuth metadata
            if (catalog.isEmpty()) {
                try {
                    catalog = boot.callAttr("connectors_library").toString();
                } catch (Exception ignored) {
                    catalog = "";
                }
            }
            final String payload = json;
            final String catalogPayload = catalog;
            runUi(() -> {
                if (libraryJson.isEmpty() && !catalogPayload.isEmpty()) {
                    libraryJson = catalogPayload;
                }
                JSONObject mine = null;
                try {
                    JSONArray list = new JSONObject(payload).optJSONArray("connectors");
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject one = list.getJSONObject(i);
                        if (id.equals(one.optString("id"))) {
                            mine = one;
                        }
                    }
                } catch (Exception ignored) {
                }
                if (mine != null) {
                    try { // the fresh list may not carry it yet; the tapped entry's value still shows
                        if (mine.optString("oauth_status", "").isEmpty()) {
                            mine.put("oauth_status", c.optString("oauth_status", ""));
                        }
                    } catch (Exception ignored) {
                    }
                    showConnectorDetail(id, name, mine);
                }
            });
        });
    }

    private void showConnectorDetail(String id, String name, JSONObject c) {
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = dip(Theme.SPACE_L);
        box.setPadding(pad, 0, pad, 0);
        LinearLayout server = new LinearLayout(this);
        server.setGravity(android.view.Gravity.CENTER_VERTICAL);
        server.addView(connectorMark(c));
        TextView address = connectorText(c.optString("host"), 14, MUTED_COLOR(), false);
        address.setPadding(dip(12), 0, 0, 0);
        server.addView(address);
        box.addView(server);
        if ("error".equals(c.optString("status", "ok")) && !c.optString("error", "").isEmpty()) {
            TextView errorLine = new TextView(this);
            errorLine.setText(c.optString("error"));
            errorLine.setTextColor(ERROR_COLOR());
            errorLine.setTextSize(12);
            box.addView(errorLine);
        }
        if ("oauth".equals(c.optString("auth"))) {
            JSONObject catalogEntry = catalogEntryFor(name, c.optString("url"));
            if (!isGithubDevice(catalogEntry)) {
            LinearLayout authRow = new LinearLayout(this);
            authRow.setOrientation(LinearLayout.HORIZONTAL);
            authRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView authState = new TextView(this);
            authState.setText("Authorization: " + oauthStatusText(c.optString("oauth_status", "")));
            authState.setTextColor(TEXT_COLOR());
            authState.setTextSize(Theme.TYPE_BODY);
            authState.setSingleLine(true);
            authState.setEllipsize(android.text.TextUtils.TruncateAt.END);
            authState.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            authRow.addView(authState);
            Button reauthorize = skillButton("Reauthorize", v -> {
                setBusy((Button) v, "Opening...");
                oauthStart(id, name);
            });
            reauthorize.setContentDescription("Reauthorize " + name);
            authRow.addView(reauthorize);
            box.addView(authRow);
            }
            if (isGithubDevice(catalogEntry)) {
                addGithubAuth(box, catalogEntry, c,
                        () -> oauthStart(id, name),
                        () -> personalAccessTokenDialog(catalogEntry, c, null),
                        () -> githubDisconnect(id, name));
            } else if (preRegisteredOauth(catalogEntry)) { // other pre-registered providers
                String clientId = c.optString("client_id", "");
                addPreRegisteredAuth(box, catalogEntry, clientId,
                        c.optBoolean("client_secret_set", false),
                        () -> oauthCredentialsDialog(id, name, clientId,
                                c.optBoolean("client_secret_set", false),
                                c.optString("redirect_uri", ""),
                                () -> oauthStart(id, name)),
                        () -> personalAccessTokenDialog(catalogEntry, c, null));
            }
        }
        Button test = skillButtonDim("Test connection", v -> testConnector(name, c.optString("url"),
                c.optString("auth", "none"), c.optString("header_name", ""), id, (Button) v));
        test.setContentDescription("Test the connection to " + name);
        test.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(test);
        JSONArray tools = c.optJSONArray("tools") == null ? new JSONArray() : c.optJSONArray("tools");
        if (tools.length() > 0) {
            TextView toolsHead = new TextView(this);
            toolsHead.setText("TOOLS  ·  " + tools.length());
            toolsHead.setTextColor(OK_COLOR());
            toolsHead.setTextSize(Theme.TYPE_META_SMALL);
            toolsHead.setLetterSpacing(0.08f);
            toolsHead.setTypeface(Typeface.DEFAULT_BOLD);
            toolsHead.setPadding(0, dip(Theme.SPACE_M), 0, dip(Theme.SPACE_XS));
            box.addView(toolsHead);
        }
        for (int i = 0; i < tools.length(); i++) {
            try {
                JSONObject tool = tools.getJSONObject(i);
                String toolName = tool.optString("name");
                android.widget.Switch toggle = themedSwitch(tool.optBoolean("enabled", true),
                        "Enable tool " + toolName + " of " + name);
                toggle.setMinimumHeight(dip(48));
                toggle.setSwitchPadding(dip(12));
                toggle.setText(toolName);
                toggle.setTextSize(Theme.TYPE_BODY);
                toggle.setTextColor(TEXT_COLOR());
                toggle.setOnCheckedChangeListener((v, checked) -> runBg(() -> {
                    try {
                        boot.callAttr("connectors_tool_enabled", id, toolName, checked);
                    } catch (Exception ignored) {
                    }
                }));
                box.addView(toggle);
            } catch (Exception ignored) {
            }
        }
        if (tools.length() == 0) {
            TextView none = new TextView(this);
            none.setText("No tools listed. Refresh, or check the server.");
            none.setTextColor(MUTED_COLOR());
            none.setTextSize(Theme.TYPE_META);
            none.setPadding(0, dip(Theme.SPACE_S), 0, 0);
            box.addView(none);
        }
        android.widget.ScrollView scroll = new android.widget.ScrollView(this); // long forms scroll
        Glass.hideScrollbars(scroll);
        scroll.addView(box);
        Dialogs.newBuilder(this)
                .setTitle(name)
                .setView(scroll)
                .setPositiveButton("Done", null)
                .setNeutralButton("Edit", (d, w) -> connectorForm(id, name, c))
                .setNegativeButton("Delete", (d, w) -> Dialogs.confirm(this, "Delete connector",
                        "Remove " + name + " and its stored token from this phone?", "Delete",
                        () -> runBg(() -> {
                            try {
                                boot.callAttr("connectors_delete", id);
                            } catch (Exception ignored) {
                            }
                            runUi(this::refreshConnectors);
                        })))
                .show();
    }

    /** Add (id == null) or edit a connector: name, URL, auth, test, save (items 18-19, 24). */
    private void connectorForm(String id, String name, JSONObject c) {
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        Glass.hideScrollbars(scroll);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = dip(Theme.SPACE_L); // the screen-margin rhythm the other forms use
        box.setPadding(pad, 0, pad, 0);
        LinearLayout fields = new LinearLayout(this);
        LinearLayout server = new LinearLayout(this);
        LinearLayout credentials = new LinearLayout(this);
        server.setOrientation(LinearLayout.VERTICAL);
        credentials.setOrientation(LinearLayout.VERTICAL);
        fields.addView(server);
        fields.addView(credentials);
        box.addView(fields);
        fieldLabel(server, "Name");
        android.widget.EditText nameField = field(server, "My server", name);
        fieldLabel(server, "Remote MCP server URL");
        android.widget.EditText urlField = field(server, "https://example.com/mcp",
                c == null ? "" : c.optString("url"));
        urlField.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        fieldLabel(credentials, "Authentication");
        LinearLayout headerBox = new LinearLayout(this);
        headerBox.setOrientation(LinearLayout.VERTICAL);
        fieldLabel(headerBox, "Header name");
        android.widget.EditText headerField = field(headerBox, "X-API-Key",
                c == null ? "" : c.optString("header_name", ""));
        LinearLayout secretBox = new LinearLayout(this);
        secretBox.setOrientation(LinearLayout.VERTICAL);
        fieldLabel(secretBox, "Token or header value (encrypted)");
        android.widget.EditText secretField = field(secretBox,
                id == null ? "Enter value" : "Leave blank to keep saved value", "");
        secretField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        String[] auth = new String[]{c == null ? "none" : c.optString("auth", "none")};
        boolean oauthEntry = "oauth".equals(auth[0]);
        android.widget.Button authPick = new android.widget.Button(this);
        paintPill(authPick, false);
        Runnable updateFields = () -> {
            authPick.setText(authLabel(auth[0]));
            headerBox.setVisibility("header".equals(auth[0]) ? View.VISIBLE : View.GONE);
            secretBox.setVisibility("header".equals(auth[0]) || "bearer".equals(auth[0]) ? View.VISIBLE : View.GONE);
        };
        updateFields.run();
        if (oauthEntry) {
            // OAuth cannot be entered by hand here: it is granted through the browser.
            // Tapping explains instead of offering kinds that would drop the grant.
            authPick.setOnClickListener(v -> Dialogs.newBuilder(this)
                    .setTitle("Auth")
                    .setMessage("This connector uses OAuth. Reauthorize it from its detail "
                            + "page; switching auth here would remove the stored authorization.")
                    .setPositiveButton("OK", null)
                    .show());
        } else {
            authPick.setOnClickListener(v -> Dialogs.newBuilder(this)
                    .setTitle("Auth")
                    .setItems(new CharSequence[]{"None", "Bearer token", "Custom header"}, (d2, w2) -> {
                        auth[0] = w2 == 0 ? "none" : w2 == 1 ? "bearer" : "header";
                        updateFields.run();
                    }).show());
        }
        credentials.addView(authPick);
        credentials.addView(headerBox);
        credentials.addView(secretBox);
        TextView problem = connectorText("", 14, ERROR_COLOR(), false);
        problem.setVisibility(View.GONE);
        box.addView(problem);
        TextView notice = new TextView(this);
        notice.setPadding(0, dip(6), 0, dip(4));
        notice.setText("Only add trusted servers. They receive tool inputs and outputs. "
                + "Your model provider receives the results.");
        notice.setTextColor(MUTED_COLOR());
        notice.setTextSize(12);
        box.addView(notice);
        scroll.addView(box);
        android.app.AlertDialog dialog = Dialogs.newBuilder(this)
                .setTitle(id == null ? "Add connector" : "Edit " + name)
                .setView(scroll)
                .setPositiveButton("Save", null) // replaced below: Save only after the fields check out
                .setNegativeButton("Cancel", null)
                .show();
        wideLayout.bindConnectorForm(dialog, fields);
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String what = nameField.getText().toString().trim();
            String url = urlField.getText().toString().trim();
            String secret = secretBox.getVisibility() == View.GONE ? "" : secretField.getText().toString().trim();
            String header = "header".equals(auth[0]) ? headerField.getText().toString().trim() : "";
            if (what.isEmpty() || url.isEmpty() || ("header".equals(auth[0]) && header.isEmpty())
                    || (id == null && secretBox.getVisibility() == View.VISIBLE && secret.isEmpty())) {
                problem.setText("Fill in all visible fields to save this connector.");
                problem.setVisibility(View.VISIBLE);
                return;
            }
            problem.setVisibility(View.GONE);
            v.setEnabled(false);
            String kind = auth[0];
            final String cid = id;
            runBg(() -> {
                String result;
                try {
                    result = (cid == null
                            ? boot.callAttr("connectors_add", what, url, kind,
                                    secret.isEmpty() ? null : secret,
                                    header)
                            : boot.callAttr("connectors_update", cid, what, url, kind,
                                    secret.isEmpty() ? null : secret,
                                    header)
                    ).toString();
                } catch (Exception e) {
                    result = "{\"ok\": false, \"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
                }
                final String payload = result;
                runUi(() -> {
                    v.setEnabled(true);
                    try {
                        if (new JSONObject(payload).optBoolean("ok", false)) {
                            dialog.dismiss();
                            refreshConnectors();
                            refreshLibrary(); // a Configure opened from the library keeps it current
                        } else {
                            problem.setVisibility(View.VISIBLE);
                            problem.setText("Could not save the connector: "
                                    + new JSONObject(payload).optString("error", "unknown error"));
                        }
                    } catch (Exception ignored) {
                        problem.setText("Could not save this connector. Try again.");
                        problem.setVisibility(View.VISIBLE);
                    }
                });
            });
        });
    }

    private String authLabel(String kind) {
        return "bearer".equals(kind) ? "Bearer token"
                : "header".equals(kind) ? "Custom header"
                : "oauth".equals(kind) ? "OAuth" : "None";
    }

    /** The input well every dialog field sits in: the output-well token (docs/ui-style.md)
     * with a 1dp border, so form dialogs match the cards instead of floating bare. */
    private android.graphics.drawable.Drawable inputWell() {
        return Glass.well(this, Theme.RADIUS_WELL);
    }

    /** A muted 12sp label above a dialog input, using the shared form rhythm. */
    private void fieldLabel(android.widget.LinearLayout box, String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(MUTED_COLOR());
        label.setTextSize(Theme.TYPE_META);
        label.setPadding(0, dip(Theme.SPACE_M), 0, dip(Theme.SPACE_XS));
        box.addView(label);
    }

    private android.widget.RadioGroup gatewayAuthPicker(LinearLayout box, String selected) {
        fieldLabel(box, "Authentication method");
        android.widget.RadioGroup group = new android.widget.RadioGroup(this);
        String[] methods = {"bearer", "x-api-key", "api-key"};
        String[] labels = {"Bearer token (default)", "x-api-key header", "api-key header"};
        for (int i = 0; i < methods.length; i++) {
            android.widget.RadioButton button = new android.widget.RadioButton(this);
            button.setId(View.generateViewId());
            button.setTag(methods[i]);
            button.setText(labels[i]);
            button.setTextColor(TEXT_COLOR());
            group.addView(button);
            if (methods[i].equals(selected)) button.setChecked(true);
        }
        box.addView(group);
        return group;
    }

    private String gatewayAuthValue(android.widget.RadioGroup group) {
        View checked = group.findViewById(group.getCheckedRadioButtonId());
        return checked == null ? "bearer" : checked.getTag().toString();
    }

    private ScrollView scrollableForm(View form) {
        ScrollView scroll = new ScrollView(this);
        Glass.hideScrollbars(scroll);
        scroll.addView(form);
        return scroll;
    }

    private android.widget.EditText field(android.widget.LinearLayout box, String hint, String text) {
        android.widget.EditText field = new android.widget.EditText(this);
        field.setHint(hint);
        field.setText(text);
        field.setTextColor(TEXT_COLOR());
        field.setHintTextColor(MUTED_COLOR());
        field.setTextSize(Theme.TYPE_BODY);
        field.setBackground(inputWell());
        field.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                dip(Theme.SPACE_M), dip(Theme.SPACE_S));
        field.setSingleLine(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, 0, dip(Theme.SPACE_XS));
        field.setLayoutParams(params);
        box.addView(field);
        return field;
    }

    // --- Connector library (section C) ------------------------------------------------------------

    /** The Connector Library page: catalog and installed list, fetched off the UI thread. */
    private void refreshLibrary() {
        if (libraryList == null || overlayPages[6] == null
                || overlayPages[6].getVisibility() != View.VISIBLE) {
            return;
        }
        runBg(() -> {
            String catalog = "";
            try {
                catalog = boot.callAttr("connectors_library").toString();
            } catch (Exception ignored) {
            }
            String installed;
            try {
                installed = boot.callAttr("connectors_list").toString();
            } catch (Exception e) {
                installed = "{\"connectors\": []}";
            }
            final String catalogPayload = catalog;
            final String installedPayload = installed;
            runUi(() -> {
                libraryJson = catalogPayload;
                installedJson = installedPayload;
                renderLibraryChips();
                renderLibrary();
                enterView(libraryList, 6, Motion.ENTRANCE);
            });
        });
    }

    /** The category chip row: All plus whatever the catalog returns. */
    private void renderLibraryChips() {
        if (libraryChips == null) {
            return;
        }
        libraryChips.removeAllViews();
        java.util.List<String> categories = new ArrayList<>();
        categories.add("All");
        try {
            JSONObject catalog = libraryJson.isEmpty() ? null : new JSONObject(libraryJson);
            if (catalog != null) {
                JSONArray list = catalog.optJSONArray("categories");
                if (list != null) {
                    for (int i = 0; i < list.length(); i++) {
                        String one = list.optString(i, "");
                        if (!one.isEmpty() && !categories.contains(one)) {
                            categories.add(one);
                        }
                    }
                } else { // the flat catalog carries categories per entry: collect them
                    for (JSONObject entry : catalogEntries(catalog)) {
                        for (String one : categoriesOf(entry)) {
                            if (!categories.contains(one)) {
                                categories.add(one);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (!categories.contains(libraryCategory)) {
            libraryCategory = "All";
        }
        for (final String category : categories) {
            TextView chip = new TextView(this);
            chip.setText(category);
            chip.setTextSize(Theme.TYPE_META);
            boolean selected = category.equals(libraryCategory);
            chip.setTextColor(selected ? OK_COLOR() : MUTED_COLOR());
            chip.setPadding(dip(Theme.SPACE_M), 0, dip(Theme.SPACE_M), 0);
            chip.setGravity(android.view.Gravity.CENTER_VERTICAL);
            GradientDrawable pill = selected ? Glass.accent(this, Theme.RADIUS_PILL)
                    : Glass.surface(this, Theme.RADIUS_PILL);
            if (selected) {
                pill.setColor(Theme.TEXT);
                chip.setTextColor(Theme.BG);
            }
            chip.setSelected(selected);
            chip.setBackground(pill);
            chip.setContentDescription("Show " + category + " connectors");
            chip.setOnClickListener(v -> {
                libraryCategory = category;
                libraryDetailId = "";
                renderLibraryChips();
                renderLibrary();
                ((ScrollView) libraryList.getParent()).scrollTo(0, 0);
                enterView(libraryList, 4, Motion.SMALL);
            });
            LinearLayout.LayoutParams chipSize = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dip(32));
            chipSize.setMargins(0, 0, dip(Theme.SPACE_S), 0);
            libraryChips.addView(chip, chipSize);
        }
    }

    /** The library list: section headers and cards, filtered by the chip and the search box. */
    private void renderLibrary() {
        if (libraryList == null) {
            return;
        }
        libraryList.removeAllViews();
        JSONObject catalog = null;
        try {
            catalog = libraryJson.isEmpty() ? null : new JSONObject(libraryJson);
        } catch (Exception ignored) {
        }
        if (catalog == null) {
            libraryList.addView(hintRow("The library could not be loaded. Open this page again."));
            return;
        }
        // The installed connectors, matched by id and by name, for the badges and actions.
        java.util.HashMap<String, JSONObject> installed = new java.util.HashMap<>();
        try {
            JSONArray list = new JSONObject(installedJson).optJSONArray("connectors");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject one = list.getJSONObject(i);
                    installed.put(one.optString("id"), one);
                    installed.put(one.optString("name"), one);
                }
            }
        } catch (Exception ignored) {
        }
        String query = librarySearch.getText().toString().trim().toLowerCase(java.util.Locale.US);
        // Two catalog shapes: sectioned arrays (featured/popular/recent) or the flat
        // list with featured/popular flags. Both render as headered sections.
        java.util.List<String> headers = new ArrayList<>();
        java.util.List<java.util.List<JSONObject>> buckets = new ArrayList<>();
        JSONArray flat = catalog.optJSONArray("library");
        if (flat != null) {
            java.util.List<JSONObject> featured = new ArrayList<>();
            java.util.List<JSONObject> popular = new ArrayList<>();
            java.util.List<JSONObject> rest = new ArrayList<>();
            for (int i = 0; i < flat.length(); i++) {
                try {
                    JSONObject one = flat.getJSONObject(i);
                    if (one.optBoolean("featured")) {
                        featured.add(one);
                    } else if (one.optBoolean("popular")) {
                        popular.add(one);
                    } else {
                        rest.add(one);
                    }
                } catch (Exception ignored) {
                }
            }
            if (!featured.isEmpty()) {
                headers.add("Featured");
                buckets.add(featured);
            }
            if (!popular.isEmpty()) {
                headers.add("Popular");
                buckets.add(popular);
            }
            if (!rest.isEmpty()) {
                headers.add("All connectors");
                buckets.add(rest);
            }
        } else {
            for (String section : new String[]{"featured", "popular", "recent"}) {
                JSONArray entries = catalog.optJSONArray(section);
                if (entries == null) {
                    continue;
                }
                java.util.List<JSONObject> rows = new ArrayList<>();
                for (int i = 0; i < entries.length(); i++) {
                    try {
                        rows.add(entries.getJSONObject(i));
                    } catch (Exception ignored) {
                    }
                }
                if (!rows.isEmpty()) {
                    headers.add(sectionHeader(section));
                    buckets.add(rows);
                }
            }
        }
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        boolean any = false;
        for (int s = 0; s < headers.size(); s++) {
            java.util.List<View> rows = new ArrayList<>();
            for (JSONObject entry : buckets.get(s)) {
                String id = entry.optString("id");
                if (id.isEmpty() || !seen.add(id)) {
                    continue;
                }
                if (!libraryCategory.equals("All") && !categoriesOf(entry).contains(libraryCategory)) {
                    continue;
                }
                if (!query.isEmpty() && !matchesQuery(entry, query)) {
                    continue;
                }
                rows.add(libraryCell(entry, installed));
            }
            if (!rows.isEmpty()) {
                TextView header = new TextView(this);
                header.setText(headers.get(s));
                header.setTextColor(TEXT_COLOR());
                header.setTextSize(18);
                header.setTypeface(Typeface.DEFAULT_BOLD);
                header.setPadding(0, dip(Theme.SPACE_M), 0, dip(Theme.SPACE_XS));
                libraryList.addView(header);
                addLibraryRows(rows);
                any = true;
            }
        }
        if (!any) {
            libraryList.addView(hintRow(query.isEmpty()
                    ? "The library is empty." : "No connectors match the search."));
        }
    }

    /** Pair cards in landscape. Place a selected card's detail below the entire pair. */
    private void addLibraryRows(java.util.List<View> rows) {
        if (!wideLayout.isWide()) {
            for (View row : rows) libraryList.addView(row);
            return;
        }
        for (int i = 0; i < rows.size(); i += 2) {
            LinearLayout pair = new LinearLayout(this);
            View detail = null;
            for (int n = i; n < i + 2; n++) {
                LinearLayout cell = n < rows.size() ? (LinearLayout) rows.get(n) : new LinearLayout(this);
                if (cell.getChildCount() > 1) {
                    detail = cell.getChildAt(1);
                    cell.removeView(detail);
                }
                LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (cell.getChildCount() > 0) {
                    cell.getChildAt(0).getLayoutParams().height = ViewGroup.LayoutParams.MATCH_PARENT;
                }
                if (n > i) slot.setMarginStart(dip(10));
                pair.addView(cell, slot);
            }
            libraryList.addView(pair);
            if (detail != null) libraryList.addView(detail);
        }
    }

    private static String sectionHeader(String section) {
        if ("featured".equals(section)) {
            return "Featured";
        }
        if ("popular".equals(section)) {
            return "Popular";
        }
        return "Recent";
    }

    private static boolean matchesQuery(JSONObject entry, String query) {
        String hay = (entry.optString("name") + " " + entry.optString("description")
                + " " + entry.optString("publisher")).toLowerCase(java.util.Locale.US);
        return hay.contains(query);
    }

    /** The entry's categories, whether Python sent an array or a single string. */
    private static java.util.List<String> categoriesOf(JSONObject entry) {
        java.util.List<String> out = new ArrayList<>();
        JSONArray array = entry.optJSONArray("categories");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                String one = array.optString(i, "");
                if (!one.isEmpty()) {
                    out.add(one);
                }
            }
        } else {
            String one = entry.optString("categories", "");
            if (!one.isEmpty()) {
                out.add(one);
            }
        }
        return out;
    }

    private static String joinArray(JSONArray values) {
        if (values == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.length(); i++) {
            String one = values.optString(i, "");
            if (!one.isEmpty()) {
                if (out.length() > 0) {
                    out.append(", ");
                }
                out.append(one);
            }
        }
        return out.toString();
    }

    /** The badge text of an auth kind: OAuth, API key (bearer or header) or No auth. */
    private static String authBadge(String auth) {
        if ("oauth".equals(auth)) {
            return "OAuth";
        }
        if ("none".equals(auth) || auth.isEmpty()) {
            return "No auth";
        }
        return "API key";
    }

    /** The endpoint of a catalog entry: "url" when present, else the catalog's "endpoint". */
    private static String entryUrl(JSONObject entry) {
        String url = entry.optString("url");
        return url.isEmpty() ? entry.optString("endpoint") : url;
    }

    private static String hostOf(String url) {
        try {
            String host = android.net.Uri.parse(url).getHost();
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    /** Every catalog entry, whether the payload is sectioned or flat. */
    private static java.util.List<JSONObject> catalogEntries(JSONObject catalog) {
        java.util.List<JSONObject> out = new ArrayList<>();
        JSONArray flat = catalog.optJSONArray("library");
        if (flat != null) {
            for (int i = 0; i < flat.length(); i++) {
                try {
                    out.add(flat.getJSONObject(i));
                } catch (Exception ignored) {
                }
            }
            return out;
        }
        for (String section : new String[]{"featured", "popular", "recent"}) {
            JSONArray entries = catalog.optJSONArray(section);
            if (entries == null) {
                continue;
            }
            for (int i = 0; i < entries.length(); i++) {
                try {
                    out.add(entries.getJSONObject(i));
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    /** A cell: the card, and the expanded detail below it when this entry is open. */
    private View libraryCell(JSONObject entry, java.util.HashMap<String, JSONObject> installed) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setTag(entry.optString("id"));
        cell.addView(libraryCard(entry, installed));
        if (entry.optString("id").equals(libraryDetailId)) {
            View detail = libraryDetail(entry, installedFor(entry, installed));
            detail.setTag("detail/" + libraryDetailId);
            cell.addView(detail);
        }
        return cell;
    }

    private static JSONObject installedFor(JSONObject entry, java.util.HashMap<String, JSONObject> installed) {
        JSONObject mine = installed.get(entry.optString("id"));
        return mine == null ? installed.get(entry.optString("name")) : mine;
    }

    private Button libraryAction(String label, String id) {
        Button button = skillButton(label, v -> toggleLibraryDetail(id));
        button.setGravity(android.view.Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setMinimumWidth(dip(68));
        button.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return button;
    }

    /** One library card: avatar, name, description, publisher, badges, the right-hand action. */
    private View libraryCard(JSONObject entry, java.util.HashMap<String, JSONObject> installed) {
        String id = entry.optString("id");
        String name = entry.optString("name");
        String auth = entry.optString("auth", "none");
        JSONObject mine = installedFor(entry, installed);
        boolean isInstalled = mine != null;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setMinimumHeight(dip(56));
        card.setBackground(cardClickBackdrop());
        int pad = dip(14);
        card.setPadding(pad, pad, pad, pad);
        card.setFocusable(true);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.addView(connectorMark(entry));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setPadding(dip(12), 0, dip(8), 0);
        text.addView(connectorText(name, 16, TEXT_COLOR(), true));
        String meta = authBadge(auth);
        String status = "";
        int statusColor = MUTED_COLOR();
        if (isInstalled) {
            if (!mine.optBoolean("enabled", true)) {
                status = "Disabled";
            } else if ("expired".equals(mine.optString("status", "ok"))
                    || "expired".equals(mine.optString("oauth_status", ""))) {
                status = "Authorization expired";
                statusColor = ERROR_COLOR();
            } else if ("error".equals(mine.optString("status", "ok"))) {
                status = "Error";
                statusColor = ERROR_COLOR();
            } else {
                status = "Connected";
                statusColor = OK_COLOR();
            }
        }
        SpannableString metaLine = new SpannableString(status.isEmpty() ? meta : meta + " · " + status);
        if (!status.isEmpty()) {
            metaLine.setSpan(new ForegroundColorSpan(statusColor), meta.length() + 3,
                    metaLine.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        TextView metaView = new TextView(this);
        metaView.setText(metaLine);
        metaView.setTextColor(MUTED_COLOR());
        metaView.setTextSize(13);
        text.addView(metaView);
        head.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        boolean open = id.equals(libraryDetailId);
        Button action = libraryAction(open ? "Close" : isInstalled ? "Manage" : "Details", id);
        paintPill(action, true);
        action.setTextSize(12);
        action.setContentDescription((open ? "Hide details for " : "Show details for ") + name);
        head.addView(action);
        card.addView(head);
        String description = entry.optString("description");
        if (!description.isEmpty() && (!open || wideLayout.isWide())) {
            TextView body = connectorText(description, 14, MUTED_COLOR(), false);
            body.setPadding(0, dip(10), 0, 0);
            body.setLineSpacing(dip(2), 1f);
            card.addView(body);
        }
        card.setOnClickListener(v -> toggleLibraryDetail(id));
        LinearLayout.LayoutParams cardSpan = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardSpan.setMargins(0, 0, 0, dip(Theme.SPACE_S));
        card.setLayoutParams(cardSpan);
        return card;
    }

    private void focusLibraryItem(String id, boolean open, boolean animate) {
        View target = libraryList.findViewWithTag(open ? "detail/" + id : id);
        if (target != null) {
            if (animate) enterView(target, 5, Motion.ENTRANCE);
            target.post(() -> {
                if (!target.isAttachedToWindow()) return;
                int top = target.getTop();
                if (target.getParent() != libraryList) top += ((View) target.getParent()).getTop();
                ScrollView viewport = (ScrollView) libraryList.getParent();
                int y = Math.max(0, top - dip(!open || wideLayout.isWide() ? 4 : 86));
                if (animate && canAnimate()) viewport.smoothScrollTo(0, y);
                else viewport.scrollTo(0, y);
            });
        }
    }

    private void toggleLibraryDetail(String id) {
        boolean open = !libraryDetailId.equals(id);
        libraryDetailId = open ? id : "";
        if (!open && canAnimate()) {
            View detail = libraryList.findViewWithTag("detail/" + id);
            if (detail != null && detail.isShown()) {
                detail.animate().cancel();
                detail.animate().alpha(0f).translationY(-dip(12)).setDuration(Motion.SMALL)
                        .withEndAction(() -> {
                            if (!detail.isAttachedToWindow() || !libraryDetailId.isEmpty()) return;
                            renderLibrary();
                            focusLibraryItem(id, false, true);
                        }).start();
                return;
            }
        }
        renderLibrary();
        focusLibraryItem(id, open, true);
        if (!open || libraryDocs.containsKey(id)) return;
        // Fill the documentation link without replacing a card while it animates.
        runBg(() -> {
            String said;
            try {
                said = boot.callAttr("connectors_library_detail", id).toString();
            } catch (Exception e) {
                return;
            }
            final String payload = said;
            runUi(() -> {
                try {
                    JSONObject detail = new JSONObject(payload).optJSONObject("entry");
                    if (detail == null) return;
                    String docs = detail.optString("docs", detail.optString("docs_url"));
                    libraryDocs.put(id, docs);
                    TextView link = libraryList.findViewWithTag("docs/" + id);
                    if (link != null && !docs.isEmpty()) showLibraryDocs(link, docs);
                } catch (Exception ignored) {
                }
            });
        });
    }

    /** The expanded card: full details and the actions of one library entry. */
    private View libraryDetail(JSONObject entry, JSONObject installed) {
        String cid = installed == null ? entry.optString("id")
                : installed.optString("id", entry.optString("id"));
        String name = entry.optString("name");
        String url = entryUrl(entry);
        String auth = entry.optString("auth", "none");
        String headerName = entry.optString("header_name", "");
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable well = Glass.well(this, Theme.RADIUS_WELL); // the inset well inside the card
        card.setBackground(well);
        card.setElevation(dip(2));
        int pad = dip(Theme.SPACE_M);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams cardSpan = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardSpan.setMargins(0, dip(Theme.SPACE_XS), 0, dip(Theme.SPACE_S));
        card.setLayoutParams(cardSpan);

        TextView title = new TextView(this);
        title.setText(name);
        title.setTextColor(TEXT_COLOR());
        title.setTextSize(Theme.TYPE_TITLE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(android.view.Gravity.CENTER_VERTICAL);
        heading.addView(connectorMark(entry));
        LinearLayout identity = new LinearLayout(this);
        identity.setOrientation(LinearLayout.VERTICAL);
        identity.setPadding(dip(12), 0, 0, 0);
        identity.addView(title);
        identity.addView(detailLine("Publisher", entry.optString("publisher")));
        heading.addView(identity, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (wideLayout.isWide()) {
            Button close = libraryAction("Close", entry.optString("id"));
            close.setContentDescription("Close details for " + name);
            heading.addView(close);
        }
        card.addView(heading);
        String description = entry.optString("description");
        if (!description.isEmpty()) {
            TextView body = new TextView(this);
            body.setText(description);
            body.setTextColor(TEXT_COLOR());
            body.setTextSize(Theme.TYPE_BODY);
            body.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
            card.addView(body);
        }
        String host = hostOf(url);
        if (!host.isEmpty()) {
            card.addView(detailLine("Endpoint", host));
        }
        String scopes = joinArray(entry.optJSONArray("scopes"));
        card.addView(detailLine("Auth", authBadge(auth)
                + (scopes.isEmpty() ? "" : " · asks for: " + scopes)));
        boolean githubDeviceOAuth = isGithubDevice(entry)
                && (installed == null || "oauth".equals(installed.optString("auth", "")));
        if (githubDeviceOAuth) {
            addGithubAuth(card, entry, installed,
                    () -> {
                        if (installed == null) {
                            installFromLibrary(entry, "", "", null);
                        } else {
                            oauthStart(cid, entry.optString("name"));
                        }
                    },
                    () -> personalAccessTokenDialog(entry, installed, null),
                    () -> githubDisconnect(cid, entry.optString("name")));
        } else if (preRegisteredOauth(entry)) { // other pre-registered providers
            String clientId = installed == null ? "" : installed.optString("client_id", "");
            addPreRegisteredAuth(card, entry, clientId,
                    installed != null && installed.optBoolean("client_secret_set", false),
                    installed == null
                            ? () -> installThenCredentials(entry)
                            : () -> oauthCredentialsDialog(cid,
                                    entry.optString("name"), clientId,
                                    installed.optBoolean("client_secret_set", false),
                                    installed.optString("redirect_uri", ""),
                                    () -> oauthStart(cid, entry.optString("name"))),
                    () -> personalAccessTokenDialog(entry, installed, null));
        }
        String categories = joinArray(entry.optJSONArray("categories"));
        if (!categories.isEmpty()) {
            card.addView(detailLine("Categories", categories));
        }
        String id = entry.optString("id");
        String docs = libraryDocs.getOrDefault(id, entry.optString("docs", entry.optString("docs_url")));
        TextView link = connectorText("View documentation", 14, ECHO_COLOR(), false);
        link.setTag("docs/" + id);
        link.setPadding(0, dip(8), 0, dip(4));
        link.setVisibility(View.GONE);
        link.setContentDescription("Open the documentation of " + name);
        if (!docs.isEmpty()) showLibraryDocs(link, docs);
        card.addView(link);
        String version = entry.optString("version");
        if (!version.isEmpty()) {
            card.addView(detailLine("Version", version));
        }
        card.addView(detailLine("State", installStateOf(installed)));

        if (!githubDeviceOAuth) {
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        if (installed == null) {
            actions.addView(skillButtonPrimary("Connect", v -> connectLibraryEntry(entry, (Button) v)));
        } else {
            actions.addView(skillButton("Disconnect", v -> setConnectorEnabled(cid, false)));
            actions.addView(skillButton("Reconnect", v -> reconnectConnector(cid, name)));
            actions.addView(skillButton("Configure", v -> configureInstalled(entry, installed)));
        }
        for (int i = 0; i < actions.getChildCount(); i++) {
            actions.getChildAt(i).setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        card.addView(actions);
        LinearLayout actions2 = new LinearLayout(this);
        actions2.setOrientation(LinearLayout.VERTICAL);
        actions2.addView(skillButtonDim("Test connection",
                v -> testConnector(name, url, auth, headerName,
                        installed == null ? null : cid, (Button) v)));
        if (installed != null) {
            actions2.addView(skillButtonDim("Remove", v -> Dialogs.confirm(this, "Remove connector",
                    "Remove " + name + " and its stored token from this phone?", "Remove",
                    () -> removeInstalled(cid, name))));
        }
        for (int i = 0; i < actions2.getChildCount(); i++) {
            actions2.getChildAt(i).setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        card.addView(actions2);
        }
        return card;
    }

    private void showLibraryDocs(TextView link, String docs) {
        link.setVisibility(View.VISIBLE);
        link.setOnClickListener(v -> openInAppBrowser(docs));
    }

    private TextView detailLine(String label, String value) {
        TextView line = new TextView(this);
        line.setText(label + ": " + value);
        line.setTextColor(MUTED_COLOR());
        line.setTextSize(Theme.TYPE_META);
        line.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
        return line;
    }

    /** The installation state of a library entry, from its saved connector if any. */
    private static String installStateOf(JSONObject installed) {
        if (installed == null) {
            return "Not installed";
        }
        if (!installed.optBoolean("enabled", true)) {
            return "Installed, disabled";
        }
        if ("expired".equals(installed.optString("status", "ok"))
                || "expired".equals(installed.optString("oauth_status", ""))) {
            return "Installed, authorization expired";
        }
        if ("error".equals(installed.optString("status", "ok"))) {
            String error = installed.optString("error", "");
            return error.isEmpty() ? "Installed, error" : "Installed, error: " + error;
        }
        return "Installed, connected";
    }

    /** Buttons go quiet and say what they are doing while their call runs. */
    private void setBusy(Button button, String label) {
        if (button != null) {
            button.setEnabled(false);
            button.setText(label);
        }
    }

    /** The Connect action of a library entry, per auth kind (item C). */
    private void connectLibraryEntry(JSONObject entry, Button busy) {
        String name = entry.optString("name");
        if (entryUrl(entry).isEmpty()) {
            Dialogs.newBuilder(this)
                    .setTitle("Cannot connect " + name)
                    .setMessage("This entry does not provide a server URL.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        String auth = entry.optString("auth", "none");
        if ("none".equals(auth) || "oauth".equals(auth)) {
            // Install first; an OAuth entry's login starts when install says it must.
            setBusy(busy, "Connecting...");
            installFromLibrary(entry, "", "", busy);
        } else {
            askConnectorSecret(entry, busy);
        }
    }

    /** Asks for the token or key of an api-key entry; the value is never shown again. */
    private void askConnectorSecret(JSONObject entry, Button busy) {
        String name = entry.optString("name");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dip(8);
        box.setPadding(pad, 0, pad, 0);
        android.widget.EditText secretField = field(box, "Token or API key (stored encrypted)", "");
        secretField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        Dialogs.newBuilder(this)
                .setTitle("Connect " + name)
                .setView(box)
                .setPositiveButton("Connect", (d, w) -> {
                    setBusy(busy, "Connecting...");
                    installFromLibrary(entry, secretField.getText().toString().trim(),
                            entry.optString("header_name", ""), busy);
                })
                .setNegativeButton("Cancel", (d, w) -> setBusy(busy, "Connect"))
                .show();
    }

    /** Installs a library entry with an optional secret; never speaks the secret again. */
    private void installFromLibrary(JSONObject entry, String secret, String headerName, Button busy) {
        String cid = entry.optString("id");
        String name = entry.optString("name");
        String url = entryUrl(entry);
        runBg(() -> {
            String said;
            try {
                said = boot.callAttr("connectors_install", cid, name, url,
                        secret.isEmpty() ? null : secret,
                        headerName.isEmpty() ? null : headerName).toString();
            } catch (Exception e) {
                said = "{\"ok\": false, \"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = said;
            runUi(() -> {
                boolean ok = false;
                boolean needsOauth = false;
                String savedId = cid;
                String error = "unknown error";
                try {
                    JSONObject data = new JSONObject(payload);
                    ok = data.optBoolean("ok", false);
                    error = data.optString("error", error);
                    needsOauth = data.optBoolean("needs_oauth", false);
                    if (!data.optString("id", "").isEmpty()) {
                        savedId = data.optString("id"); // the store's id, not the catalog's
                    }
                } catch (Exception ignored) {
                }
                if (ok) {
                    libraryDetailId = "";
                    refreshConnectors();
                    refreshLibrary();
                    if (needsOauth) { // the browser round trip finishes the connect
                        oauthStart(savedId, name);
                    } else {
                        android.widget.Toast.makeText(this, "Installed " + name + ".",
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                } else {
                    connectFailed(name, error, busy);
                }
            });
        });
    }

    private void connectFailed(String name, String error, Button busy) {
        setBusy(busy, "Connect");
        Dialogs.newBuilder(this)
                .setTitle("Could not connect " + name)
                .setMessage(error)
                .setPositiveButton("OK", null)
                .show();
    }

    /** Configure a library entry's saved connector, reusing the add/edit form. */
    private void configureInstalled(JSONObject entry, JSONObject installed) {
        JSONObject form = installed;
        try { // the saved view may not carry the URL: the catalog entry still does
            form = new JSONObject(installed.toString());
            if (form.optString("url").isEmpty()) {
                form.put("url", entryUrl(entry));
            }
            if (form.optString("header_name").isEmpty()) {
                form.put("header_name", entry.optString("header_name"));
            }
        } catch (Exception ignored) {
        }
        connectorForm(installed.optString("id", entry.optString("id")),
                entry.optString("name"), form);
    }

    private void setConnectorEnabled(String cid, boolean on) {
        runBg(() -> {
            try {
                boot.callAttr("connectors_set_enabled", cid, on);
            } catch (Exception ignored) {
            }
            runUi(() -> {
                refreshConnectors();
                refreshLibrary();
            });
        });
    }

    private void reconnectConnector(String cid, String name) {
        runBg(() -> {
            String said;
            try {
                said = boot.callAttr("connectors_refresh", cid).toString();
            } catch (Exception e) {
                said = "{\"ok\": false, \"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = said;
            runUi(() -> {
                String error = "";
                try {
                    JSONObject data = new JSONObject(payload);
                    if (!data.optBoolean("ok", false)) {
                        error = data.optString("error", "");
                    }
                } catch (Exception ignored) {
                }
                if (!error.isEmpty()) {
                    Dialogs.newBuilder(this)
                            .setTitle("Could not reconnect " + name)
                            .setMessage(error)
                            .setPositiveButton("OK", null)
                            .show();
                }
                refreshConnectors();
                refreshLibrary();
            });
        });
    }

    private void removeInstalled(String cid, String name) {
        runBg(() -> {
            try {
                boot.callAttr("connectors_delete", cid);
            } catch (Exception ignored) {
            }
            runUi(() -> {
                if (cid.equals(libraryDetailId)) {
                    libraryDetailId = "";
                }
                android.widget.Toast.makeText(this, "Removed " + name + ".",
                        android.widget.Toast.LENGTH_SHORT).show();
                refreshConnectors();
                refreshLibrary();
            });
        });
    }

    /** initialize + tools/list against a saved connector's URL, without saving anything. */
    /** An installed connector is tested with its stored credentials; a library row anonymously. */
    private void testConnector(String name, String url, String auth, String headerName,
                               String cid, Button busy) {
        setBusy(busy, "Testing...");
        runBg(() -> {
            String said;
            try {
                if (cid != null && !cid.isEmpty()) {
                    said = boot.callAttr("connectors_test_stored", cid).toString();
                } else {
                    said = boot.callAttr("connectors_test", url, auth, null,
                            headerName.isEmpty() ? null : headerName).toString();
                }
            } catch (Exception e) {
                said = "{\"ok\": false, \"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = said;
            runUi(() -> {
                setBusy(busy, "Test connection");
                String message;
                try {
                    JSONObject data = new JSONObject(payload);
                    if (data.optBoolean("ok", false)) {
                        int tools = data.optInt("tools", data.optInt("tool_count", -1));
                        message = "Connection OK" + (tools >= 0 ? " · " + tools + " tools" : "") + ".";
                        Sounds.play(this, Sounds.SUCCESS);
                    } else {
                        message = "The test failed: " + data.optString("error", "unknown error");
                    }
                } catch (Exception e) {
                    message = "The test failed: unknown error";
                }
                Dialogs.newBuilder(this)
                        .setTitle("Test " + name)
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show();
            });
        });
    }

    /** The readable form of an entry's oauth_status (connected, expired, pending or none). */
    private static String oauthStatusText(String raw) {
        if (raw.isEmpty() || "none".equals(raw)) {
            return "not authorized";
        }
        if ("connected".equals(raw) || "authorized".equals(raw) || "ok".equals(raw)) {
            return "Connected";
        }
        if ("pending".equals(raw)) {
            return "Pending";
        }
        if ("expired".equals(raw)) {
            return "Expired";
        }
        return raw;
    }

    /** Opens the consent page; the browser lands back in onNewIntent (a0lite://oauth/callback). */
    private void oauthStart(String cid, String name) {
        runBg(() -> {
            String said;
            try {
                said = boot.callAttr("connectors_oauth_start", cid).toString();
            } catch (Exception e) {
                said = "{\"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = said;
            runUi(() -> {
                try {
                    JSONObject data = new JSONObject(payload);
                    String authorizationUrl = data.optString("authorization_url", "");
                    if (data.optBoolean("device_flow", false)) {
                        showGithubDeviceDialog(data, cid, name);
                    } else if (!authorizationUrl.isEmpty()) {
                        pendingOauthId = cid;
                        try {
                            AuthTabs.open(MainActivity.this, authorizationUrl);
                            chatNote("Opening the browser to authorize " + name + ".");
                        } catch (Exception e) {
                            pendingOauthId = "";
                            chatNote("Nothing on this phone opens web links.");
                        }
                    } else {
                        oauthFailure(name, data.optString("error", "unknown error"));
                    }
                } catch (Exception ignored) {
                }
            });
        });
    }

    /** Show the one-time GitHub code and poll without exposing device or token secrets. */
    private void showGithubDeviceDialog(JSONObject data, String cid, String name) {
        if (githubDeviceFlow != null) {
            githubDeviceFlow.close(false);
        }
        githubDeviceFlow = new GithubDeviceFlow(
                data.optString("state", ""), cid, name,
                data.optString("user_code", ""),
                data.optString("verification_uri", "https://github.com/login/device"),
                Math.max(1, data.optInt("interval", 5)));
        githubDeviceFlow.show();
    }

    private final class GithubDeviceFlow {
        final String state;
        final String cid;
        final String name;
        final String userCode;
        final String verificationUri;
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable poll = new Runnable() {
            @Override public void run() {
                pollOnce();
            }
        };
        AlertDialog dialog;
        TextView status;
        int interval;
        boolean stopped;

        GithubDeviceFlow(String state, String cid, String name, String userCode,
                         String verificationUri, int interval) {
            this.state = state;
            this.cid = cid;
            this.name = name;
            this.userCode = userCode;
            this.verificationUri = verificationUri;
            this.interval = interval;
        }

        void show() {
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            int pad = dip(Theme.SPACE_L);
            box.setPadding(pad, 0, pad, 0);
            TextView intro = new TextView(MainActivity.this);
            intro.setText("Enter this code at github.com/login/device");
            intro.setTextColor(MUTED_COLOR());
            intro.setTextSize(Theme.TYPE_BODY);
            box.addView(intro);
            TextView code = textView(userCode, TEXT_COLOR(), true, false);
            code.setTypeface(Typeface.MONOSPACE);
            code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
            code.setGravity(Gravity.CENTER);
            code.setBackground(Glass.well(MainActivity.this, Theme.RADIUS_WELL));
            code.setPadding(dip(Theme.SPACE_L), dip(Theme.SPACE_M),
                    dip(Theme.SPACE_L), dip(Theme.SPACE_M));
            LinearLayout.LayoutParams codeParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            codeParams.setMargins(0, dip(Theme.SPACE_M), 0, dip(Theme.SPACE_M));
            box.addView(code, codeParams);
            LinearLayout actions = new LinearLayout(MainActivity.this);
            actions.setOrientation(LinearLayout.VERTICAL);
            Button copyCode = skillButton("Copy code", v -> copyText("GitHub code", userCode));
            copyCode.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            actions.addView(copyCode);
            Button openGithub = skillButton("Open github.com/login/device", v -> {
                try {
                    AuthTabs.open(MainActivity.this, verificationUri);
                } catch (Exception e) {
                    chatNote("Nothing on this phone opens web links.");
                }
            });
            openGithub.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            actions.addView(openGithub);
            box.addView(actions);
            status = textView("Waiting for GitHub approval...", MUTED_COLOR(), false, false);
            status.setPadding(0, dip(Theme.SPACE_M), 0, dip(Theme.SPACE_XS));
            box.addView(status);
            dialog = Dialogs.newBuilder(MainActivity.this)
                    .setTitle("Sign in with GitHub - " + name)
                    .setView(box)
                    .setNegativeButton("Cancel", null)
                    .show();
            dialog.setOnDismissListener(d -> {
                if (!stopped) {
                    close(true);
                }
            });
            schedule(interval);
        }

        void schedule(int seconds) {
            if (!stopped) {
                handler.removeCallbacks(poll);
                handler.postDelayed(poll, Math.max(1, seconds) * 1000L);
            }
        }

        void pollOnce() {
            if (stopped) {
                return;
            }
            runBg(() -> {
                String payload;
                try {
                    payload = boot.callAttr("connectors_oauth_poll", state).toString();
                } catch (Exception e) {
                    payload = "{\"status\":\"error\",\"error\":\"" + pythonMessage(e).replace("\"", "'") + "\"}";
                }
                final String result = payload;
                runUi(() -> handle(result));
            });
        }

        void handle(String payload) {
            if (stopped) {
                return;
            }
            try {
                JSONObject data = new JSONObject(payload);
                String stateName = data.optString("status", "error");
                if ("pending".equals(stateName)) {
                    interval = Math.max(1, data.optInt("interval", interval));
                    status.setText("Waiting for GitHub approval...");
                    schedule(interval);
                } else if ("slow_down".equals(stateName)) {
                    interval = Math.max(interval + 5, data.optInt("interval", interval + 5));
                    status.setText("GitHub asked us to slow down; retrying shortly...");
                    schedule(interval);
                } else if ("connected".equals(stateName)) {
                    String username = data.optString("username", "");
                    close(false);
                    refreshConnectors();
                    refreshLibrary();
                    Sounds.play(MainActivity.this, Sounds.SUCCESS);
                    Dialogs.newBuilder(MainActivity.this)
                            .setTitle("Connected")
                            .setMessage("GitHub connected" + (username.isEmpty() ? "" : " as @" + username))
                            .setPositiveButton("OK", null)
                            .show();
                } else {
                    String error = data.optString("error", "GitHub authorization could not be completed");
                    close(false);
                    oauthFailure(name, error);
                }
            } catch (Exception e) {
                close(false);
                oauthFailure(name, "Invalid response from GitHub authorization");
            }
        }

        void close(boolean notifyPython) {
            if (stopped) {
                return;
            }
            stopped = true;
            handler.removeCallbacks(poll);
            if (notifyPython) {
                runBg(() -> {
                    try {
                        boot.callAttr("connectors_oauth_cancel", state);
                    } catch (Exception ignored) {
                    }
                });
            }
            if (dialog != null) {
                dialog.setOnDismissListener(null);
                dialog.dismiss();
            }
            if (githubDeviceFlow == this) {
                githubDeviceFlow = null;
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (receiveShare(intent)) return;
        setIntent(intent);
        runShortcut(intent, 0);
        android.net.Uri data = intent == null ? null : intent.getData();
        dispatchOauthCallback(data);
        dispatchAgentToolIntent(intent);
    }

    /** Model-free tool dispatch exists only in debug builds and still passes tool permissions. */
    private void dispatchAgentToolIntent(Intent intent) {
        if (!BuildConfig.DEBUG || intent == null) {
            return;
        }
        String payload = intent.getStringExtra("a0lite_tool");
        intent.removeExtra("a0lite_tool");
        if (payload == null || payload.trim().isEmpty()) {
            return;
        }
        pendingAgentToolPayload = payload;
        if (boot != null && ready) {
            String next = pendingAgentToolPayload;
            pendingAgentToolPayload = "";
            runAgentTool(next);
        }
    }

    private void flushAgentToolIntent() {
        if (!BuildConfig.DEBUG || pendingAgentToolPayload.isEmpty()) {
            return;
        }
        final String payload = pendingAgentToolPayload;
        pendingAgentToolPayload = "";
        new Handler(Looper.getMainLooper()).postDelayed(() -> runAgentTool(payload), 500);
    }

    private void runAgentTool(String payload) {
        if (!BuildConfig.DEBUG || boot == null || payload == null) {
            return;
        }
        final String name;
        final String arguments;
        try {
            JSONObject request = new JSONObject(payload);
            name = request.optString("tool", request.optString("name", ""));
            JSONObject args = request.optJSONObject("args");
            if (args == null) {
                args = request.optJSONObject("arguments");
            }
            arguments = args == null ? "{}" : args.toString();
            if (name.isEmpty()) {
                throw new IllegalArgumentException("missing tool name");
            }
        } catch (Exception error) {
            Log.e("a0lite-tooltest", "invalid request: " + reasonForLog(error));
            return;
        }
        Log.i("a0lite-tooltest", "dispatch " + name);
        // DEBUG-only canvas test harness (REQ C): never a registered model tool, never in release.
        if ("__canvas_test_page".equals(name) || "__canvas_dump".equals(name)
                || "__canvas_reset".equals(name)) {
            runCanvasDebugTool(name);
            return;
        }
        runBg(() -> {
            String result;
            try {
                result = boot.callAttr("tool_invoke", name, arguments).toString();
            } catch (Exception error) {
                result = "{\"ok\":false,\"error\":\"" + reasonForLog(error) + "\"}";
            }
            agentToolLog("result " + result);
        });
    }

    /**
     * DEBUG canvas test harness: load the asset page into about:blank, or dump/reset its
     * event log. The dump returns window.__dump() (meta + log) as JSON via evaluateJavascript;
     * the reset calls window.__reset(). No model-facing tool and no release exposure.
     */
    private void runCanvasDebugTool(String name) {
        if ("__canvas_test_page".equals(name)) {
            loadCanvasTestPage();
            return;
        }
        final String script = "__canvas_dump".equals(name)
                ? "(window.__dump ? window.__dump() : {ok:false,error:'no canvas page'})"
                : "(window.__reset ? window.__reset() : {ok:false,error:'no canvas page'})";
        runOnUiThread(() -> {
            if (browserView == null) {
                agentToolLog("result {\"ok\":false,\"error\":\"no webview\"}");
                return;
            }
            browserView.evaluateJavascript(script,
                    value -> agentToolLog("result " + (value == null ? "{\"ok\":false}" : value)));
        });
    }

    /** Read the canvas asset, show the browser page on about:blank, then write the page in. */
    private void loadCanvasTestPage() {
        final String html;
        try {
            java.io.InputStream input = getAssets().open("canvas_test.html");
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = input.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }
            input.close();
            html = buffer.toString("UTF-8");
        } catch (Exception error) {
            agentToolLog("result {\"ok\":false,\"error\":\"" + reasonForLog(error) + "\"}");
            return;
        }
        runOnUiThread(() -> {
            if (browserView == null) {
                agentToolLog("result {\"ok\":false,\"error\":\"no webview\"}");
                return;
            }
            browserUrl.setText("about:blank");
            browserUrl.clearFocus();
            hideKeyboard(browserUrl);
            showPage(PAGE_BROWSER);
            if (browserEmpty != null) {
                browserEmpty.setVisibility(View.GONE);
            }
            browserView.loadUrl("about:blank");
            injectCanvasTestPage(html, 0);
        });
    }

    /**
     * Wait for about:blank to commit, then document.open/write/close the asset HTML.
     * The write does not fire onPageStarted, so the generation stays stable for the
     * coordinate tools. A verify pass re-injects if a late commit wiped the page.
     */
    private void injectCanvasTestPage(String html, int attempt) {
        if (browserView == null) {
            return;
        }
        boolean loaded = "about:blank".equals(browserView.getUrl())
                && browserView.getProgress() >= 100;
        if ((!loaded || attempt == 0) && attempt < 60) {
            long delay = attempt == 0 ? 400 : 100;
            new Handler(Looper.getMainLooper())
                    .postDelayed(() -> injectCanvasTestPage(html, attempt + 1), delay);
            return;
        }
        String script = "document.open();document.write(" + JSONObject.quote(html)
                + ");document.close();";
        browserView.evaluateJavascript(script, value -> verifyCanvasTestPage(html, attempt));
    }

    private void verifyCanvasTestPage(String html, int attempt) {
        if (browserView == null) {
            return;
        }
        browserView.evaluateJavascript("window.__ready === true", value -> {
            if ("true".equals(value)) {
                agentToolLog("result {\"ok\":true,\"tool\":\"__canvas_test_page\"}");
            } else if (attempt < 60) {
                new Handler(Looper.getMainLooper())
                        .postDelayed(() -> injectCanvasTestPage(html, attempt + 1), 150);
            } else {
                agentToolLog("result {\"ok\":false,\"tool\":\"__canvas_test_page\","
                        + "\"error\":\"page did not initialise\"}");
            }
        });
    }

    private static String reasonForLog(Throwable error) {
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        return message.replace('"', '\'').replace('\n', ' ');
    }

    private static void agentToolLog(String message) {
        int offset = 0;
        while (offset < message.length()) {
            int end = Math.min(message.length(), offset + 3000);
            Log.i("a0lite-tooltest", message.substring(offset, end));
            offset = end;
        }
    }

    /** The browser landed on the app's a0lite:// redirect: hand the full URI to Python,
     * which validates the state. Also runs from a cold start (v0.20.8): the pending
     * login persists in the encrypted store, so the redirect only has to wait for
     * Python to finish booting (flushOauthCallback runs it from Bridge.ready). */
    private void dispatchOauthCallback(android.net.Uri data) {
        if (data == null || !"a0lite".equals(data.getScheme())) {
            return;
        }
        // the scheme-only filter hears stray a0lite:// links from any app: every
        // real OAuth redirect carries a state, so a URI without one is ignored
        // here silently (the chosen policy) instead of raising a spurious
        // "Authorization failed" dialog; Python still rejects unknown states
        String state = data.getQueryParameter("state");
        if (state == null || state.isEmpty()) {
            return;
        }
        final String uri = data.toString();
        if (boot == null || !ready) { // cold start: Python is still setting up
            pendingOauthCallback = uri;
            return;
        }
        runOauthCallback(uri);
    }

    /** Runs a redirect that arrived before Python was ready (once extensions are loaded). */
    private void flushOauthCallback() {
        final String uri = pendingOauthCallback;
        pendingOauthCallback = "";
        if (!uri.isEmpty()) {
            runOauthCallback(uri);
        }
    }

    private void runOauthCallback(final String uri) {
        // not consumed here: a forged or failed callback must not eat the real flow's
        // landing; the flag is cleared only when Python accepted the exchange
        final String flowId = pendingOauthId; // empty after a cold start: Python checks the state
        runBg(() -> {
            String said;
            try {
                said = boot.callAttr("connectors_oauth_callback", uri).toString();
            } catch (Exception e) {
                said = "{\"ok\": false, \"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = said;
            runUi(() -> {
                boolean ok = false;
                String name = "";
                String error = "unknown error";
                String code = "";
                int tools = -1;
                try {
                    JSONObject data2 = new JSONObject(payload);
                    ok = data2.optBoolean("ok", false);
                    error = data2.optString("error", error);
                    code = data2.optString("code", "");
                    name = data2.optString("name", flowId);
                    tools = data2.optInt("tool_count", data2.optInt("tools", -1));
                } catch (Exception ignored) {
                }
                if (ok) {
                    pendingOauthId = ""; // the flow landed: a new Connect starts a new one
                    Dialogs.newBuilder(this)
                            .setTitle("Connected")
                            .setMessage("Connected " + name
                                    + (tools < 0 ? "" : " - " + tools + " tools"))
                            .setPositiveButton("OK", null)
                            .show();
                } else if (!"unknown_state".equals(code)) {
                    // a forged or replayed a0lite:// link can carry any state: Python's
                    // unknown-state rejection (structured code, human text stays display
                    // only) stays silent — same policy as state-less URIs above; a payload
                    // without a code (older engine) or a real failure (denied, expired,
                    // server errors) surfaces the dialog
                    oauthFailure(name, error);
                }
                refreshConnectors();
                refreshLibrary();
            });
        });
    }

    private void oauthFailure(String name, String error) {
        Sounds.play(this, Sounds.ERROR); // a dialog, not a chat line: the append() hook never sees it
        Dialogs.newBuilder(this)
                .setTitle("Authorization failed")
                .setMessage(name.isEmpty() ? error : "Could not authorize " + name + ": " + error)
                .setPositiveButton("OK", null)
                .show();
    }

    /** GitHub uses the device grant; a private server merely named GitHub does not qualify. */
    private static boolean isGithubDevice(JSONObject entry) {
        if (entry == null) {
            return false;
        }
        if (entry.optBoolean("deviceFlow", false)) {
            return true;
        }
        String host = hostOf(entryUrl(entry));
        return "api.githubcopilot.com".equals(host) || "api.github.com".equals(host)
                || "github.com".equals(host);
    }

    /** A catalog entry whose OAuth server cannot register the app itself (v0.18.1, GitHub). */
    private static boolean preRegisteredOauth(JSONObject entry) {
        return entry != null && "oauth".equals(entry.optString("auth"))
                && "pre-registered".equals(entry.optString("registration"));
    }

    /** The catalog entry matching a saved connector, by URL first; the name
     * fallback only counts when the entry's endpoint lives on the same host,
     * so a private server merely named "GitHub" gets no pre-registered UI. */
    private JSONObject catalogEntryFor(String name, String url) {
        if (libraryJson.isEmpty()) {
            return null;
        }
        try {
            java.util.List<JSONObject> entries = catalogEntries(new JSONObject(libraryJson));
            if (url != null && !url.isEmpty()) {
                for (JSONObject entry : entries) {
                    if (url.equals(entryUrl(entry))) {
                        return entry;
                    }
                }
            }
            String host = hostOf(url);
            if (host.isEmpty()) {
                return null;
            }
            for (JSONObject entry : entries) {
                if (entry.optString("name").equals(name)
                        && host.equals(hostOf(entryUrl(entry)))) {
                    return entry;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** GitHub's simple device sign-in, with PAT kept as a quiet fallback. */
    private void addGithubAuth(LinearLayout card, JSONObject entry, JSONObject installed,
                               Runnable onSignIn, Runnable onPat, Runnable onDisconnect) {
        String name = entry.optString("name", "GitHub");
        TextView header = new TextView(this);
        header.setText("GitHub account");
        header.setTextColor(TEXT_COLOR());
        header.setTextSize(Theme.TYPE_TITLE);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setPadding(0, dip(Theme.SPACE_S), 0, 0);
        card.addView(header);
        TextView body = new TextView(this);
        body.setText("Sign in with a one-time code. No client secret or redirect URI is needed.");
        body.setTextColor(MUTED_COLOR());
        body.setTextSize(Theme.TYPE_META);
        body.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
        card.addView(body);
        String username = installed == null ? "" : installed.optString("username", "");
        if (!username.isEmpty()) {
            TextView account = new TextView(this);
            account.setText("Connected as @" + username);
            account.setTextColor(OK_COLOR());
            account.setTextSize(Theme.TYPE_BODY);
            account.setPadding(0, dip(Theme.SPACE_S), 0, 0);
            card.addView(account);
            Button disconnect = skillButton("Disconnect", v -> onDisconnect.run());
            disconnect.setContentDescription("Disconnect GitHub account " + username);
            card.addView(disconnect);
        } else {
            Button signIn = skillButton("Sign in with GitHub", v -> onSignIn.run());
            signIn.setContentDescription("Sign in with GitHub using a device code");
            signIn.setMinHeight(dip(52));
            signIn.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            paintPill(signIn, true);
            card.addView(signIn);
        }
        Button pat = skillButtonDim("Use a personal access token instead", v -> onPat.run());
        pat.setContentDescription("Use a personal access token for " + name);
        pat.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(pat);
    }

    /** Revoke GitHub authorization without removing the installed connector. */
    private void githubDisconnect(String cid, String name) {
        Dialogs.confirm(this, "Disconnect GitHub",
                "Revoke GitHub authorization for " + name + " on this phone?", "Disconnect",
                () -> runBg(() -> {
                    String payload;
                    try {
                        payload = boot.callAttr("connectors_oauth_disconnect", cid).toString();
                    } catch (Exception e) {
                        payload = "{\"ok\":false,\"error\":\"" + pythonMessage(e).replace("\"", "'") + "\"}";
                    }
                    final String result = payload;
                    runUi(() -> {
                        boolean ok = false;
                        String error = "unknown error";
                        try {
                            JSONObject data = new JSONObject(result);
                            ok = data.optBoolean("ok", false);
                            error = data.optString("error", error);
                        } catch (Exception ignored) {
                        }
                        if (ok) {
                            Toast.makeText(this, "Disconnected " + name, Toast.LENGTH_SHORT).show();
                        } else {
                            Dialogs.newBuilder(this).setTitle("Could not disconnect")
                                    .setMessage(error).setPositiveButton("OK", null).show();
                        }
                        refreshConnectors();
                        refreshLibrary();
                    });
                }));
    }

    /** The Authentication section of a pre-registered OAuth connector: what to set up,
     * the credentials' state (never the secret itself) and the two ways to connect. */
    private void addPreRegisteredAuth(LinearLayout card, JSONObject entry, String clientId,
                                      boolean secretSet, Runnable onCredentials, Runnable onPat) {
        String name = entry.optString("name");
        TextView header = new TextView(this);
        header.setText("Authentication");
        header.setTextColor(TEXT_COLOR());
        header.setTextSize(Theme.TYPE_TITLE);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setPadding(0, dip(Theme.SPACE_S), 0, 0);
        card.addView(header);
        TextView body = new TextView(this);
        body.setText(name + " does not support automatic app registration. Create your own"
                + " OAuth App on the provider, enter its client ID and client secret here,"
                + " and register this callback URL: " + OAUTH_CALLBACK);
        body.setTextColor(MUTED_COLOR());
        body.setTextSize(Theme.TYPE_META);
        body.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
        card.addView(body);
        String note = entry.optString("authAlternativesNote");
        if (!note.isEmpty()) {
            TextView noteLine = new TextView(this);
            noteLine.setText(note);
            noteLine.setTextColor(MUTED_COLOR());
            noteLine.setTextSize(Theme.TYPE_META);
            noteLine.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
            card.addView(noteLine);
        }
        TextView state = new TextView(this);
        state.setText("Client ID: " + (clientId.isEmpty() ? "not set" : clientId)
                + " · Client secret: " + (secretSet ? "configured" : "not set"));
        state.setTextColor(MUTED_COLOR());
        state.setTextSize(Theme.TYPE_META);
        state.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
        card.addView(state);
        String docsUrl = entry.optString("docsUrl");
        if (!docsUrl.isEmpty()) {
            TextView link = new TextView(this);
            link.setText(docsUrl);
            link.setTextColor(ECHO_COLOR());
            link.setTextSize(Theme.TYPE_META);
            link.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
            link.setContentDescription("How to create an OAuth App for " + name);
            link.setOnClickListener(v -> {
                try {
                    openInAppBrowser(docsUrl);
                } catch (Exception e) {
                    chatNote("Nothing on this phone opens web links.");
                }
            });
            card.addView(link);
        }
        Button credentials = skillButton("Enter OAuth credentials", v -> onCredentials.run());
        credentials.setContentDescription("Enter OAuth credentials for " + name);
        card.addView(credentials);
        Button pat = skillButton("Use personal access token instead", v -> onPat.run());
        pat.setContentDescription("Use a personal access token for " + name);
        card.addView(pat);
    }

    /** Asks for the client ID and client secret of a pre-registered OAuth connector;
     * the secret is stored encrypted and never shown again. An empty secret field
     * leaves a configured secret untouched (the bridge passes null through as
     * "unchanged"); clearing happens only via the explicit neutral button. */
    private void oauthCredentialsDialog(String cid, String name, String existingClientId,
                                        boolean secretSet, String currentRedirect,
                                        Runnable onSaved) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dip(Theme.SPACE_L);
        box.setPadding(pad, 0, pad, 0);
        android.widget.EditText idField = field(box, "Client ID", existingClientId);
        android.widget.EditText secretField = field(box, secretSet
                ? "Client secret (stored encrypted; leave empty to keep it)"
                : "Client secret (stored encrypted)", "");
        secretField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        boolean idSet = !existingClientId.isEmpty();
        // one neutral slot: the label names exactly what the tap clears
        String clearLabel = idSet && secretSet ? "Clear saved credentials"
                : idSet ? "Clear client ID" : secretSet ? "Clear secret" : null;
        android.app.AlertDialog.Builder builder = Dialogs.newBuilder(this)
                .setTitle("OAuth credentials - " + name)
                .setView(box)
                .setPositiveButton("Save", null) // replaced below: Save only after the fields check out
                .setNegativeButton("Cancel", null);
        if (clearLabel != null) {
            builder.setNeutralButton(clearLabel, null);
        }
        android.app.AlertDialog dialog = builder.show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String clientId = idField.getText().toString().trim();
            if (clientId.isEmpty()) {
                chatNote("Enter the client ID of your OAuth App first.");
                return; // the dialog stays open with the typed values intact
            }
            String secretText = secretField.getText().toString();
            dialog.dismiss();
            // an empty field must never wipe a configured secret: null rides
            // the bridge as None, i.e. leave unchanged
            saveOauthCredentials(cid, name, clientId,
                    secretText.isEmpty() ? null : secretText, currentRedirect, onSaved);
        });
        if (clearLabel != null) {
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                dialog.dismiss();
                // no OAuth flow from a clear: the exchange would fail without the
                // credentials; null keeps a field the tap does not clear
                saveOauthCredentials(cid, name, idSet ? "" : null, secretSet ? "" : null,
                        currentRedirect, false, onSaved);
            });
        }
    }

    /** Saves the credentials via the update bridge, then runs the OAuth flow.
     * A null clientSecret or clientId rides the bridge as None: leave untouched. */
    private void saveOauthCredentials(String cid, String name, String clientId,
                                      String clientSecret, String currentRedirect,
                                      Runnable onSaved) {
        saveOauthCredentials(cid, name, clientId, clientSecret, currentRedirect, true, onSaved);
    }

    /** With startFlow false (the clear paths), the save only refreshes the views:
     * clearing credentials must not kick off an OAuth flow that would die at the
     * token exchange anyway. The redirect rides along only when the connector has
     * a user-set override; the default never gets pinned into the config. */
    private void saveOauthCredentials(String cid, String name, String clientId,
                                      String clientSecret, String currentRedirect,
                                      boolean startFlow, Runnable onSaved) {
        runBg(() -> {
            String redirect = (currentRedirect == null || currentRedirect.isEmpty()
                    || OAUTH_CALLBACK.equals(currentRedirect)) ? null : currentRedirect;
            String said;
            try {
                said = boot.callAttr("connectors_oauth_credentials", cid, clientId,
                        clientSecret, redirect).toString();
            } catch (Exception e) {
                said = "{\"ok\": false, \"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = said;
            runUi(() -> {
                boolean ok = false;
                String error = "unknown error";
                try {
                    JSONObject data = new JSONObject(payload);
                    ok = data.optBoolean("ok", false);
                    error = data.optString("error", error);
                } catch (Exception ignored) {
                }
                if (ok) {
                    android.widget.Toast.makeText(this, "Saved the OAuth credentials of " + name + ".",
                            android.widget.Toast.LENGTH_SHORT).show();
                    refreshConnectors();
                    refreshLibrary();
                    if (startFlow && onSaved != null) {
                        onSaved.run();
                    }
                } else {
                    Dialogs.newBuilder(this)
                            .setTitle("Could not save the OAuth credentials")
                            .setMessage(error)
                            .setPositiveButton("OK", null)
                            .show();
                }
            });
        });
    }

    /** Asks for a personal access token to use instead of OAuth (v0.18.1);
     * the value is used once here and never displayed again. */
    private void personalAccessTokenDialog(JSONObject entry, JSONObject installed, Button busy) {
        String name = entry.optString("name");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dip(Theme.SPACE_L);
        box.setPadding(pad, 0, pad, 0);
        TextView note = new TextView(this);
        note.setText("Used as bearer auth and stored encrypted. The value is never shown again.");
        note.setTextColor(MUTED_COLOR());
        note.setTextSize(12);
        box.addView(note);
        android.widget.EditText tokenField = field(box, "Personal access token", "");
        tokenField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        Dialogs.newBuilder(this)
                .setTitle("Personal access token - " + name)
                .setView(box)
                .setPositiveButton("Connect", (d, w) -> {
                    String token = tokenField.getText().toString().trim();
                    if (token.isEmpty()) {
                        chatNote("Enter a personal access token first.");
                        return;
                    }
                    setBusy(busy, "Connecting...");
                    if (installed != null) {
                        switchToBearer(installed.optString("id", entry.optString("id")),
                                name, token);
                    } else {
                        installFromLibrary(entry, token, "", busy);
                    }
                })
                .setNegativeButton("Cancel", (d, w) -> setBusy(busy, "Connect"))
                .show();
    }

    /** Switches an installed connector from OAuth to a personal access token, then
     * reconnects so tool discovery runs against the new credentials. */
    private void switchToBearer(String cid, String name, String token) {
        runBg(() -> {
            String said;
            try {
                said = boot.callAttr("connectors_update", cid, "", "", "bearer", token, "").toString();
            } catch (Exception e) {
                said = "{\"ok\": false, \"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = said;
            runUi(() -> {
                boolean ok = false;
                String error = "unknown error";
                try {
                    JSONObject data = new JSONObject(payload);
                    ok = data.optBoolean("ok", false);
                    error = data.optString("error", error);
                } catch (Exception ignored) {
                }
                if (ok) {
                    android.widget.Toast.makeText(this, "Switched " + name + " to a personal access token.",
                            android.widget.Toast.LENGTH_SHORT).show();
                    reconnectConnector(cid, name);
                } else {
                    Dialogs.newBuilder(this)
                            .setTitle("Could not switch " + name)
                            .setMessage(error)
                            .setPositiveButton("OK", null)
                            .show();
                }
            });
        });
    }

    /** Installs a pre-registered OAuth entry, then asks for its credentials before
     * the flow starts: the server cannot register the app, so OAuth cannot run yet. */
    private void installThenCredentials(JSONObject entry) {
        String name = entry.optString("name");
        String url = entryUrl(entry);
        if (url.isEmpty()) {
            Dialogs.newBuilder(this)
                    .setTitle("Cannot connect " + name)
                    .setMessage("This entry does not provide a server URL.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        runBg(() -> {
            String said;
            try {
                said = boot.callAttr("connectors_install", entry.optString("id"), name, url,
                        null, null).toString();
            } catch (Exception e) {
                said = "{\"ok\": false, \"error\": \"" + pythonMessage(e).replace("\"", "'") + "\"}";
            }
            final String payload = said;
            runUi(() -> {
                boolean ok = false;
                String savedId = "";
                String error = "unknown error";
                try {
                    JSONObject data = new JSONObject(payload);
                    ok = data.optBoolean("ok", false);
                    error = data.optString("error", error);
                    savedId = data.optString("id", "");
                } catch (Exception ignored) {
                }
                if (!ok) {
                    Dialogs.newBuilder(this)
                            .setTitle("Could not connect " + name)
                            .setMessage(error)
                            .setPositiveButton("OK", null)
                            .show();
                    return;
                }
                libraryDetailId = "";
                refreshConnectors();
                refreshLibrary();
                final String cid = savedId.isEmpty() ? entry.optString("id") : savedId;
                oauthCredentialsDialog(cid, name, "", false, "", () -> oauthStart(cid, name));
            });
        });
    }

    /** Paint a permission request as a chat card, never inside the collapsible Activity group. */
    private void paintPermission(String[] segment) {
        String requestId = segment[4];
        String mode = "write:", status = "waiting";
        if (segment[3] != null) {
            int colon = segment[3].indexOf(':');
            if (colon > 0) {
                mode = segment[3].substring(0, colon + 1);
                status = segment[3].substring(colon + 1);
            }
        }
        boolean readOnly = "readonly:".equals(mode);
        boolean approvalRequired = "approval:".equals(mode);
        if (approvalRequired) {
            mode = "write:";
        }
        PermissionCard card = permissionCards.get(requestId);
        if (card == null) {
            card = new PermissionCard(requestId, segment[0], segment[2], readOnly, approvalRequired);
            permissionCards.put(requestId, card);
            addBlock(card, segment, false);
        } else {
            blockOf.put(segment, card);
        }
        card.segment = segment;
        card.updateStatus(status);
    }

    /** High-risk GitHub actions need a fresh card even after an Allow for chat. */
    private static boolean githubApprovalRequired(String connector, String tool, String arguments) {
        if (connector == null || !connector.toLowerCase(java.util.Locale.US).contains("github")) {
            return false;
        }
        String action = (tool == null ? "" : tool).toLowerCase(java.util.Locale.US);
        if (action.contains("push") || action.contains("delete") || action.contains("merge")
                || action.contains("create_release") || action.contains("update_release")
                || action.contains("edit_release") || action.contains("upload_release")
                || action.contains("create_or_update_file_contents") || action.contains("visibility")) {
            return true;
        }
        return arguments != null
                && arguments.toLowerCase(java.util.Locale.US).contains("visibility");
    }

    /** The Allow card for a connector or built-in tool call (item 22). */
    /** "browser_action_mouse_move_123" or "browser_screenshot" as words a person can judge. */
    private static String browserCardTitle(String tool) {
        String action = tool.replaceFirst("^browser_(action_)?", "").replaceFirst("_[0-9]+$", "");
        return "Browser: " + action.replace('_', ' ');
    }

    private void showPermissionCard(String requestId, String connector, String tool,
                                    String arguments, boolean readOnly, boolean approvalRequired) {
        CrashReporter.log("Allow " + connector + " / " + tool + "?");
        if (permissionCards.containsKey(requestId)) {
            return;
        }
        taskAlert("Approval needed");
        approvalRequired = approvalRequired || githubApprovalRequired(connector, tool, arguments);
        String title = (tool != null && tool.startsWith("browser_")) ? browserCardTitle(tool)
                : (connector == null || connector.isEmpty() ? "Tool" : connector)
                + " / " + (tool == null ? "" : tool)
                + (approvalRequired ? " - approval required" : "");
        append(title, K_PERMISSION, arguments == null ? "" : arguments,
                (approvalRequired ? "approval:" : readOnly ? "readonly:" : "write:") + "waiting",
                requestId);
        // The card lives in the chat: a browser page on top would hide it and stall the agent.
        if (agentBrowserVisible()) {
            returnToBrowser = true;
            showPage(-1);
        }
    }

    /** Reopens the browser an approval card covered, unless the user has gone somewhere else. */
    private void reopenBrowserAfterApproval(String answeredId) {
        if (!returnToBrowser) {
            return;
        }
        for (PermissionCard other : permissionCards.values()) {
            if (!other.settled && !other.requestId.equals(answeredId)) {
                return; // another approval is still waiting in the chat
            }
        }
        returnToBrowser = false;
        for (View page : overlayPages) {
            if (page.getVisibility() == View.VISIBLE) {
                return;
            }
        }
        showPage(PAGE_BROWSER);
        // No entry animation: the approved tool may take a screenshot straight away.
        overlayPages[PAGE_BROWSER].animate().cancel();
        overlayPages[PAGE_BROWSER].setAlpha(1f);
        overlayPages[PAGE_BROWSER].setTranslationY(0f);
    }

    private void answerPermission(String requestId, String decision) {
        PermissionCard card = permissionCards.get(requestId);
        reopenBrowserAfterApproval(requestId);
        runBg(() -> {
            String payload = "";
            try {
                payload = boot.callAttr("connectors_answer", requestId, decision).toString();
            } catch (Exception ignored) {
            }
            boolean confirmed = false;
            try {
                confirmed = new JSONObject(payload).optBoolean("ok", false);
            } catch (Exception ignored) {
            }
            final boolean confirmedAnswer = confirmed;
            runUi(() -> {
                if (card != null) {
                    card.settle(confirmedAnswer ? decision : "error");
                }
            });
        });
    }

    /** A persistent approval card with the same decisions as the old dialog. */
    private class PermissionCard extends LinearLayout {
        final String requestId;
        final boolean readOnly;
        final boolean approvalRequired;
        final String mode;
        final TextView status;
        final LinearLayout actions;
        final Handler timeout = new Handler(Looper.getMainLooper());
        String[] segment;
        boolean settled;
        final Runnable timeoutTask = () -> settle("timeout");

        PermissionCard(String requestId, String title, String arguments, boolean readOnly,
                       boolean approvalRequired) {
            super(MainActivity.this);
            this.requestId = requestId;
            this.readOnly = readOnly;
            this.approvalRequired = approvalRequired;
            this.mode = readOnly ? "readonly:" : "write:";
            setOrientation(LinearLayout.VERTICAL);
            setBackground(cardBackdrop());
            setElevation(dip(2));
            setPadding(dip(8), dip(6), dip(8), dip(6));

            LinearLayout head = new LinearLayout(MainActivity.this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(tintedIcon(R.drawable.ic_hourglass, WARN_COLOR(), 16));
            status = textView("Waiting for approval", TEXT_COLOR(), false, false);
            status.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            statusParams.setMargins(dip(6), 0, 0, 0);
            head.addView(status, statusParams);
            addView(head);

            TextView details = monoText(11, MUTED_COLOR());
            details.setText(title);
            details.setTextIsSelectable(true);
            addView(details, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (arguments != null && !arguments.isEmpty()) {
                TextView argumentView = monoText(11, MUTED_COLOR());
                argumentView.setText(arguments);
                argumentView.setTextIsSelectable(true);
                addView(argumentView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            actions = new LinearLayout(MainActivity.this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.addView(permissionButton("Allow once", OK_COLOR(),
                    v -> answerPermission(requestId, "once")));
            if (!approvalRequired) {
                actions.addView(permissionButton("Allow for chat", OK_COLOR(),
                        v -> answerPermission(requestId, "chat")));
            }
            actions.addView(permissionButton("Deny", ERROR_COLOR(),
                    v -> answerPermission(requestId, "deny")));
            addView(actions, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            timeout.postDelayed(timeoutTask, 120_000);
        }

        private Button permissionButton(String label, int color, View.OnClickListener listener) {
            Button button = new Button(MainActivity.this);
            button.setText(label);
            button.setAllCaps(false);
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            button.setTextColor(color);
            button.setBackground(cardBackdrop());
            button.setElevation(dip(2));
            button.setPadding(dip(4), dip(4), dip(4), dip(4));
            button.setMinHeight(0);
            button.setOnClickListener(listener);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            params.setMargins(0, dip(4), dip(2), 0);
            button.setLayoutParams(params);
            return button;
        }

        void updateStatus(String value) {
            if (!"waiting".equals(value)) {
                settle(value);
            }
        }

        void settle(String decision) {
            if (settled) {
                return;
            }
            settled = true;
            timeout.removeCallbacks(timeoutTask);
            if ("deny".equals(decision)) {
                status.setText("Denied");
                status.setTextColor(ERROR_COLOR());
            } else if ("timeout".equals(decision)) {
                status.setText("Approval timed out");
                status.setTextColor(WARN_COLOR());
            } else if ("error".equals(decision)) {
                status.setText("Approval could not be confirmed");
                status.setTextColor(ERROR_COLOR());
            } else {
                status.setText("Approved");
                status.setTextColor(OK_COLOR());
            }
            if (canAnimate()) {
                Motion.stateChange(status);
                Motion.fadeVisibility(actions, false);
            } else {
                status.animate().cancel();
                status.setAlpha(1f);
                status.setScaleX(1f);
                status.setScaleY(1f);
                Motion.setVisibilityImmediate(actions, false);
            }
            if (segment != null) {
                segment[3] = mode + decision;
            }
        }

        void dispose() {
            timeout.removeCallbacks(timeoutTask);
        }
    }

    private android.graphics.drawable.Drawable touchHighlight() {
        android.util.TypedValue value = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return getResources().getDrawable(value.resourceId, getTheme());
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
        view.setTextColor(MUTED_COLOR());
        view.setTextSize(13);
        view.setLineSpacing(0, 1.2f);
        view.setPadding(dip(Theme.SPACE_S), dip(Theme.SPACE_L),
                dip(Theme.SPACE_S), dip(Theme.SPACE_L));
        return view;
    }

    private View skillRow(JSONObject skill) {
        String name = skill.optString("name", "?");
        boolean enabled = skill.optBoolean("enabled", true);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        int pad = dip(Theme.SPACE_M);
        row.setPadding(pad, pad, pad, pad);
        row.setBackground(cardBackdrop());
        row.setElevation(dip(2));

        TextView title = new TextView(this);
        title.setText(enabled ? name : name + " (disabled)");
        title.setTextColor(enabled ? TEXT_COLOR() : MUTED_COLOR());
        title.setTextSize(Theme.TYPE_TITLE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(title);

        String description = skill.optString("description", "");
        if (!description.isEmpty()) {
            TextView desc = new TextView(this);
            desc.setText(description);
            desc.setTextColor(MUTED_COLOR());
            desc.setTextSize(Theme.TYPE_META);
            desc.setLineSpacing(0, 1.15f);
            desc.setPadding(0, dip(Theme.SPACE_XS), 0, 0);
            desc.setMaxLines(3);
            row.addView(desc);
        }

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.addView(skillButtonPrimary("View", v -> viewSkill(name)));
        buttons.addView(skillButton(enabled ? "Disable" : "Enable", v -> toggleSkill(name, !enabled)));
        buttons.addView(skillButtonDim("Delete", v -> deleteSkill(name)));
        row.addView(buttons);

        LinearLayout.LayoutParams wrap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wrap.setMargins(0, 0, 0, dip(Theme.SPACE_S));
        row.setLayoutParams(wrap);
        return row;
    }

    /** The rounded card backdrop the design gives cards, chips and pills. */
    private GradientDrawable cardBackdrop() {
        return Glass.surface(this, Theme.RADIUS_CARD);
    }

    private Button skillButton(String label, View.OnClickListener onClick) {
        Button button = new Button(this, null, 0);
        button.setText(label);
        button.setTextSize(12);
        button.setPadding(dip(14), dip(Theme.SPACE_S), dip(14), dip(Theme.SPACE_S));
        paintPill(button, false);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dip(Theme.SPACE_S), dip(Theme.SPACE_S), 0);
        button.setLayoutParams(params);
        button.setOnClickListener(onClick);
        return button;
    }

    /** The leading action of a card: the same pill in the accent tint. */
    private Button skillButtonPrimary(String label, View.OnClickListener onClick) {
        Button button = skillButton(label, onClick);
        paintPill(button, true);
        return button;
    }

    /** A secondary action: the same button with dimmed text, so the primary row leads. */
    private Button skillButtonDim(String label, View.OnClickListener onClick) {
        Button button = skillButton(label, onClick);
        button.setTextColor(MUTED_COLOR());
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
        Glass.hideScrollbars(wrap);
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextIsSelectable(true);
        view.setTextColor(TEXT_COLOR());
        view.setTextSize(12);
        view.setLineSpacing(0, 1.15f);
        view.setTypeface(Typeface.MONOSPACE);
        view.setPadding(dip(Theme.SPACE_L), dip(Theme.SPACE_M),
                dip(Theme.SPACE_L), dip(Theme.SPACE_M));
        wrap.addView(view);
        Dialogs.newBuilder(this)
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton("Close", null)
                .show();
    }

    private void terminalSpikeDialog() {
        final File logFile = spikeLogFile();
        try { if (logFile.exists()) logFile.delete(); } catch (Throwable ignored) {}
        spikeLog("BEGIN terminal spike");
        String deviceAbi = Build.SUPPORTED_ABIS.length == 0 ? "unknown" : Build.SUPPORTED_ABIS[0];
        String mappedAbi = null;
        for (String candidate : Build.SUPPORTED_ABIS) {
            if (candidate.equals("arm64-v8a")) { mappedAbi = "aarch64"; break; }
            if (candidate.equals("x86_64")) { mappedAbi = "x86_64"; break; }
        }
        final String abi = mappedAbi != null ? mappedAbi : deviceAbi;
        final String requestedArchive = "aarch64".equals(mappedAbi) ? "rootfs/aarch64.tar.gz"
                : "x86_64".equals(mappedAbi) ? "rootfs/x86_64.tar.gz" : null;
         runBg(() -> {
         try {
         String archive = requestedArchive;
        spikeLog("reading ABIs: " + java.util.Arrays.toString(Build.SUPPORTED_ABIS));
        StringBuilder report = new StringBuilder();
        report.append("SDK_INT: ").append(Build.VERSION.SDK_INT).append('\n')
                .append("SUPPORTED_ABIS: ").append(java.util.Arrays.toString(Build.SUPPORTED_ABIS)).append('\n')
                .append("targetSdkVersion: ").append(getApplicationInfo().targetSdkVersion).append('\n')
                .append("uname -r: ").append(readKernelRelease()).append('\n')
                .append("nativeLibraryDir: ").append(java.util.Arrays.toString(
                         new File(getApplicationInfo().nativeLibraryDir).list())).append('\n');
        spikeLog("listing nativeLibraryDir");
        String[] expected = {"libproot.so", "libproot-loader.so", "libtalloc.so"};
        if (Build.SUPPORTED_32_BIT_ABIS.length > 0) expected = new String[]{"libproot.so", "libproot-loader.so", "libtalloc.so"};
        for (String name : expected) { File f = new File(getApplicationInfo().nativeLibraryDir, name); spikeLog("checking " + f + " exists=" + f.isFile() + " executable=" + f.canExecute() + " size=" + f.length()); if (!f.isFile() || f.length() <= 0) { spikeLog("END terminal spike"); showSpikeReport("Missing native file: " + f); return; } }
        if (archive == null) report.append("Unsupported ABI: ").append(abi).append('\n');
        else {
             String[] assetNames = getAssets().list("rootfs");
             String archiveName = archive.substring(archive.indexOf('/') + 1);
             if (!assetExists(assetNames, archiveName)) {
                 String tarName = archiveName.endsWith(".tar.gz") ? archiveName.substring(0, archiveName.length() - 3) : archiveName + ".tar";
                 if (assetExists(assetNames, tarName)) archive = "rootfs/" + tarName;
             }
             report.append("Asset path tried: ").append(archive).append("\nAssetManager rootfs list: ").append(java.util.Arrays.toString(assetNames)).append('\n');
             if (!assetExists(assetNames, archive.substring(archive.indexOf('/') + 1))) { spikeLog("END terminal spike"); showSpikeReport("Missing asset: " + archive + "\nAssetManager rootfs list: " + java.util.Arrays.toString(assetNames)); return; }
            report.append("Pinned Alpine 3.25.1 archive: ").append(archive).append('\n');
            File root = new File(getFilesDir(), "terminal/rootfs");
            File marker = new File(root, ".complete");
            long started = System.currentTimeMillis();
            try {
                if (!marker.isFile()) { File temp = new File(getFilesDir(), "terminal/rootfs.tmp"); deleteTree(temp); if (!temp.mkdirs()) throw new IOException("cannot create temp rootfs"); spikeLog("before rootfs extraction"); TarGz.Stats st=TarGz.extract(getAssets().open(archive), temp); report.append("tar entries: files=").append(st.files).append(" dirs=").append(st.dirs).append(" symlinks=").append(st.links).append(" skipped=").append(st.skipped).append(" skipped_types=").append(st.skippedTypes).append(" first_names=").append(st.firstNames).append('\n'); new File(temp, "etc").mkdirs(); new File(temp, "root").mkdirs(); new File(temp, "tmp").mkdirs(); try { Os.chmod(new File(temp,"tmp").getAbsolutePath(),01777); } catch(Throwable ignored) {} java.io.FileOutputStream resolv=new java.io.FileOutputStream(new File(temp, "etc/resolv.conf")); resolv.write("nameserver 1.1.1.1\nnameserver 8.8.8.8\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)); resolv.close(); new File(temp, ".complete").createNewFile(); if(root.exists()) throw new IOException("rootfs exists without completion marker; reset required"); if(!temp.renameTo(root)) throw new IOException("rootfs rename failed"); spikeLog("after rootfs extraction"); }
                report.append("rootfs extraction: exit=0; elapsed_ms=")
                        .append(System.currentTimeMillis() - started).append('\n');
            } catch (Exception e) {
                report.append("rootfs extraction: error=").append(e.getClass().getSimpleName())
                        .append(": ").append(String.valueOf(e.getMessage())).append('\n');
            }
            report.append("rootfs bytes on disk: ").append(directoryBytes(root)).append('\n').append(describeSpikeTree(root)).append('\n');
            String proot = new File(getApplicationInfo().nativeLibraryDir, "libproot.so").getAbsolutePath();
            String loader = new File(getApplicationInfo().nativeLibraryDir, "libproot-loader.so").getAbsolutePath();
            spikeLog("before proot --version"); String version = runSpikeProcess(proot, root, loader, java.util.Arrays.asList("--version"), false); spikeLog("after proot --version");
            report.append(version);
            if (!version.contains("exit=0")) { spikeLog("END terminal spike"); showSpikeReport(report.toString()); return; }
            String first = runSpikeProcess(proot, root, loader,
                    java.util.Arrays.asList("-0", "-r", root.getAbsolutePath(), "--link2symlink", "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root", "/bin/sh", "-c", "uname -a; apk --version"), false);
            boolean fallback = !first.startsWith("proot step:") || !first.matches("(?s).*\\nexit=0\\n.*");
            if (fallback) first = runSpikeProcess(proot, root, loader,
                    java.util.Arrays.asList("-0", "-r", root.getAbsolutePath(), "--link2symlink", "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root", "/bin/sh", "-c", "uname -a; apk --version"), true);
            boolean noSeccompWorked = fallback && first.matches("(?s).*\\nexit=0\\n.*");
            report.append("PROOT_NO_SECCOMP=1 worked: ").append(noSeccompWorked).append('\n').append(first);
             if (!first.matches("(?s).*\\nexit=0\\n.*")) report.append("busybox fallback:\n").append(runSpikeProcess(proot, root, loader, java.util.Arrays.asList("-0", "-r", root.getAbsolutePath(), "--link2symlink", "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root", "/bin/busybox", "sh", "-c", "echo ok; uname -a"), false));
             spikeLog("before apk add"); report.append(runSpikeProcess(proot, root, loader,
                    java.util.Arrays.asList("-0", "-r", root.getAbsolutePath(), "--link2symlink", "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root", "/bin/sh", "-c", "apk add nodejs yarn git; node -v; yarn -v; git --version"), false));
        }
        spikeLog("END terminal spike"); showSpikeReport(report.toString());
        } catch (Throwable error) { spikeLog("fatal step error: " + error); spikeLog("END terminal spike"); showSpikeReport("Spike error: " + error); }
        });
    }

    private void scheduleTerminalVersionCheck() {
        if (terminalVersionCheckStarted || terminalEngine == null
                || !terminalEngine.rootReady() || !terminalEngine.packageCheckRequired()) return;
        terminalVersionCheckStarted = true;
        terminalTicker.postDelayed(() -> terminalEngine.setup(new TerminalEngine.Listener() {
            public void onState(TerminalEngine.State s, String message) {
                if (s == TerminalEngine.State.INSTALLING_PACKAGES && message.startsWith("Installing missing packages:")) {
                    runUi(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
                } else if (s == TerminalEngine.State.READY || s == TerminalEngine.State.ERROR) {
                    runUi(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
                }
            }
            public void onOutput(String text, boolean stderr) { }
            public void onExit(int code, boolean truncated) { }
        }), 500);
    }

    private String terminalStatusText() {
        if (terminalEngine == null || !terminalEngine.backendSelected()) return "Sandbox";
        if (!terminalEngine.supportsAbi()) return "This device isn't supported (needs 64-bit ARM or x86_64)";
        return terminalEngine.isReady() ? "Terminal ready" : "Terminal not set up";
    }

    private void terminalEngineDialog() {
        if (terminalEngine == null) terminalEngine = new TerminalEngine(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dip(16);
        content.setPadding(pad, dip(8), pad, 0);
        TextView status = monoText(13, TEXT_COLOR());
        terminalDialogStatus = status;
        content.addView(status, new LinearLayout.LayoutParams(-1, -2));
        TextView hint = monoText(12, MUTED_COLOR());
        hint.setText("Set up can take a few minutes on a phone.");
        content.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        RadioButton sandbox = new RadioButton(this);
        sandbox.setId(View.generateViewId());
        sandbox.setText("Sandbox");
        RadioButton builtIn = new RadioButton(this);
        builtIn.setId(View.generateViewId());
        builtIn.setText("Built-in Terminal");
        android.widget.RadioGroup choices = new android.widget.RadioGroup(this);
        choices.addView(sandbox);
        choices.addView(builtIn);
        choices.check(terminalEngine.backendSelected() ? builtIn.getId() : sandbox.getId());
        choices.setOnCheckedChangeListener((group, checked) -> {
            terminalEngine.setBackendSelected(checked == builtIn.getId());
            status.setText(terminalStatusText());
        });
        content.addView(choices, new LinearLayout.LayoutParams(-1, -2));
        terminalDialogProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        terminalDialogProgress.setIndeterminate(true);
        terminalDialogProgress.setVisibility(View.GONE);
        content.addView(terminalDialogProgress, new LinearLayout.LayoutParams(-1, dip(4)));
        terminalDialogCancel = new Button(this);
        terminalDialogCancel.setText("Cancel setup");
        terminalDialogCancel.setVisibility(View.GONE);
        terminalDialogCancel.setOnClickListener(v -> cancelTerminalSetup());
        content.addView(terminalDialogCancel, new LinearLayout.LayoutParams(-1, -2));
        TextView storage = monoText(12, MUTED_COLOR());
        storage.setText("Rootfs storage used: " + directoryBytes(terminalEngine.root()) + " bytes");
        content.addView(storage, new LinearLayout.LayoutParams(-1, -2));
        terminalDialogDiagnose = monoText(11, MUTED_COLOR());
        terminalDialogDiagnose.setText("Diagnosing Terminal…");
        terminalDialogDiagnose.setTextIsSelectable(true);
        content.addView(terminalDialogDiagnose, new LinearLayout.LayoutParams(-1, -2));
        Button copyDiagnose = new Button(this);
        copyDiagnose.setText("Copy Diagnose");
        copyDiagnose.setOnClickListener(v -> copyText("Terminal diagnosis", terminalDialogDiagnose.getText().toString()));
        content.addView(copyDiagnose, new LinearLayout.LayoutParams(-1, -2));
        terminalDialog = Dialogs.newBuilder(this).setTitle("Execution backend")
                .setView(content).setPositiveButton("Set up Terminal", null)
                .setNeutralButton("Reset Terminal", null).setNegativeButton("Close", null).create();
        terminalDialog.setOnShowListener(d -> {
            terminalDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> startTerminalSetup());
            terminalDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> confirmTerminalReset());
            status.setText(terminalStatusText());
        });
        terminalDialog.show();
        refreshTerminalDiagnosis();
    }

    private String terminalDiagnosis() {
        File root = terminalEngine.root();
        File busybox = new File(root, "bin/busybox");
        File sh = new File(root, "bin/sh");
        File marker = new File(root, ".complete");
        String shResolved;
        try { shResolved = sh.getCanonicalPath() + " exists=" + sh.isFile(); }
        catch (Exception e) { shResolved = "error=" + e.getClass().getSimpleName() + ": " + e.getMessage(); }
        SharedPreferences prefs = getSharedPreferences("terminal", Context.MODE_PRIVATE);
        return "rootfs=" + root.getAbsolutePath() + " exists=" + root.isDirectory()
                + "\nbusybox=" + busybox.getAbsolutePath() + " exists=" + busybox.isFile() + " executable=" + busybox.canExecute()
                + "\nsh=" + shResolved + "\nmarker=" + marker.getAbsolutePath() + " exists=" + marker.isFile()
                + "\nrootfs_bytes=" + directoryBytes(root)
                + "\nbackend_selected=" + prefs.getBoolean("agent_backend_terminal", false)
                + "\nbackend_store=" + new File(getApplicationInfo().dataDir, "shared_prefs/terminal.xml").getAbsolutePath()
                + " key=agent_backend_terminal\nversionCode=" + BuildConfig.VERSION_CODE
                + "\nengine_state=" + terminalEngine.state() + " reason=" + terminalEngine.readinessReason();
    }

    private void refreshTerminalDiagnosis() {
        runBg(() -> {
            terminalEngine.refreshState();
            String text = terminalDiagnosis();
            runUi(() -> {
                if (terminalDialogDiagnose != null) terminalDialogDiagnose.setText(text);
                if (terminalDialogStatus != null) terminalDialogStatus.setText(terminalStatusText());
            });
        });
    }

    private void startTerminalSetup() {
        if (terminalSetupFuture != null && !terminalSetupFuture.isDone()) return;
        terminalDialogStatus.setText("Setting up Terminal…");
        terminalDialogProgress.setVisibility(View.VISIBLE);
        terminalDialogCancel.setVisibility(View.VISIBLE);
        terminalDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        terminalSetupFuture = terminalEngine.setup(new TerminalEngine.Listener() {
            public void onState(TerminalEngine.State s, String message) {
                runUi(() -> {
                    if (terminalDialogStatus != null) terminalDialogStatus.setText(message);
                    if (s == TerminalEngine.State.READY || s == TerminalEngine.State.ERROR) finishTerminalSetup(s == TerminalEngine.State.READY);
                });
            }
            public void onOutput(String text, boolean stderr) { }
            public void onExit(int code, boolean truncated) { }
        });
    }

    private void finishTerminalSetup(boolean readyNow) {
        if (terminalDialogProgress != null) terminalDialogProgress.setVisibility(View.GONE);
        if (terminalDialogCancel != null) terminalDialogCancel.setVisibility(View.GONE);
        if (terminalDialog != null) terminalDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
        if (readyNow) {
            terminalEngine.setBackendSelected(true);
            buildSettings();
        }
        refreshTerminalDiagnosis();
    }

    private void cancelTerminalSetup() {
        if (terminalEngine != null) terminalEngine.cancel();
        if (terminalSetupFuture != null) terminalSetupFuture.cancel(true);
        if (terminalDialogStatus != null) terminalDialogStatus.setText("Terminal setup cancelled");
        finishTerminalSetup(false);
    }

    private void confirmTerminalReset() {
        if (terminalDialog != null) terminalDialog.dismiss();
        Dialogs.newBuilder(this).setTitle("Reset Terminal")
                .setMessage("Remove the Alpine rootfs and installed packages?")
                .setPositiveButton("Keep package caches", (d, w) -> resetTerminal(true))
                .setNegativeButton("Delete caches", (d, w) -> resetTerminal(false))
                .setNeutralButton("Cancel", null).show();
    }

    private void resetTerminal(boolean keepCaches) {
        runBg(() -> terminalEngine.reset(keepCaches));
        Toast.makeText(this, "Terminal reset", Toast.LENGTH_SHORT).show();
        buildSettings();
    }

    private boolean isSpikeBuild() { return BuildConfig.APPLICATION_ID.endsWith(".spike"); }
    private boolean assetExists(String[] names, String target) { if (names == null) return false; for (String name : names) if (target.equals(name)) return true; return false; }
    private static void deleteTree(File file) { if (file == null || !file.exists()) return; if (file.isDirectory()) { File[] children=file.listFiles(); if(children!=null) for(File child:children) deleteTree(child); } file.delete(); }
    private String readSpikeFile(File file) { try { return SpikeIO.readText(file, java.nio.charset.StandardCharsets.UTF_8); } catch (Throwable e) { return "Unable to read " + file + ": " + e; } }
    private File spikeLogFile() { return new File(getFilesDir(), "spike-log.txt"); }
    private void spikeLog(String line) { if (!isSpikeBuild()) return; try (FileOutputStream out = new FileOutputStream(spikeLogFile(), true)) { out.write((new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", java.util.Locale.US).format(new java.util.Date()) + " " + line + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)); out.flush(); } catch (Throwable ignored) {} }
    private void installSpikeDiagnostics() { if (!isSpikeBuild()) return; Thread.setDefaultUncaughtExceptionHandler((thread, error) -> { try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "spike-crash.txt"))) { StringWriter sw = new StringWriter(); error.printStackTrace(new PrintWriter(sw)); String text = "timestamp=" + System.currentTimeMillis() + "\nSDK_INT=" + Build.VERSION.SDK_INT + "\nSUPPORTED_ABIS=" + java.util.Arrays.toString(Build.SUPPORTED_ABIS) + "\n" + sw; out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)); out.flush(); } catch (Throwable ignored) {} }); }
    private boolean spikeRunUnfinished(File log) { if (log == null || !log.isFile()) return false; String text = readSpikeFile(log); int begin = text.lastIndexOf("BEGIN terminal spike"); if (begin < 0) return false; return text.lastIndexOf("END terminal spike") < begin; }
    private void showSpikeCrashIfPresent() { File crash = new File(getFilesDir(), "spike-crash.txt"); if (!crash.isFile()) return; File log = spikeLogFile(); StringBuilder text = new StringBuilder(); try { text.append("CRASH\n").append(SpikeIO.readText(crash, java.nio.charset.StandardCharsets.UTF_8)); if (log.isFile()) text.append("\nSTEP LOG\n").append(SpikeIO.readText(log, java.nio.charset.StandardCharsets.UTF_8)); } catch (Throwable e) { text.append("Unable to read diagnostics: ").append(e); } showSpikeReport(text.toString()); }

    private void showSpikeReport(String text) {
        runUi(() -> {
        ScrollView wrap = new ScrollView(this);
        Glass.hideScrollbars(wrap);
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(TEXT_COLOR());
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, FONT_SIZES[fontIndex]);
        view.setTypeface(fontTypeface);
        view.setPadding(dip(Theme.SPACE_L), dip(Theme.SPACE_M),
                dip(Theme.SPACE_L), dip(Theme.SPACE_M));
        wrap.addView(view);
        Button copy = new Button(this);
        copy.setText("Copy report");
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("Terminal spike report", text));
            Toast.makeText(this, "Report copied", Toast.LENGTH_SHORT).show();
        });
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(wrap, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(copy);
        if (isSpikeBuild() && (new File(getFilesDir(), "spike-crash.txt").isFile() || new File(getFilesDir(), "spike-log.txt").isFile())) {
            Button clear = new Button(this);
            clear.setText("Clear");
            clear.setOnClickListener(v -> { new File(getFilesDir(), "spike-crash.txt").delete(); new File(getFilesDir(), "spike-log.txt").delete(); Toast.makeText(this, "Diagnostics cleared", Toast.LENGTH_SHORT).show(); });
            content.addView(clear);
        }
        Dialogs.newBuilder(this).setTitle("Terminal spike").setView(content)
                .setPositiveButton("Close", null).show();
        });
    }

    private String readKernelRelease() {
        try {
            Process p = new ProcessBuilder("uname", "-r").redirectErrorStream(true).start();
            if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "timeout";
            }
            try (java.io.InputStream in = p.getInputStream()) {
                return new String(SpikeIO.readAll(in), java.nio.charset.StandardCharsets.UTF_8).trim();
            }
        } catch (Exception e) {
            return "error: " + e.getClass().getSimpleName();
        }
    }

    private static long directoryBytes(File file) {
        if (file == null || !file.exists()) return 0;
        try { if (java.nio.file.Files.isSymbolicLink(file.toPath())) return 0; } catch (Throwable ignored) {}
        if (file.isFile()) return file.length();
        long total = 0;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) total += directoryBytes(child);
        return total;
    }
    private String describeSpikeTree(File root) { StringBuilder s=new StringBuilder("rootfs diagnostics:\n"); describeSpikeTree(root,"",s,40); return s.toString(); }
    private void describeSpikeTree(File f,String rel,StringBuilder s,int left){ if(left<=0||f==null||!f.exists())return; File[] c=f.listFiles(); if(c==null)return; for(File x:c){ if(left--<=0)break; try{String type=java.nio.file.Files.isSymbolicLink(x.toPath())?"symlink":x.isDirectory()?"dir":"file"; String target=type.equals("symlink")?java.nio.file.Files.readSymbolicLink(x.toPath()).toString():""; s.append(rel+x.getName()).append(" ").append(type).append(" size=").append(x.length()).append(" mode=").append(x.canExecute()?"x":"-").append(target.isEmpty()?"":" -> "+target).append('\n');}catch(Throwable ignored){} if(x.isDirectory())describeSpikeTree(x,rel+x.getName()+"/",s,left);}}

    private String runSpikeProcess(String proot, File root, String loader, java.util.List<String> args, boolean noSeccomp) {
        java.util.List<String> command = new ArrayList<>();
        command.add(proot);
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command).directory(root);
        builder.redirectErrorStream(false);
         builder.environment().clear();
         builder.environment().put("PROOT_LOADER", loader);
        if (Build.SUPPORTED_32_BIT_ABIS.length > 0) {
            File loader32 = new File(getApplicationInfo().nativeLibraryDir, "libproot-loader32.so");
            if (loader32.isFile()) builder.environment().put("PROOT_LOADER32", loader32.getAbsolutePath());
        }
        builder.environment().put("LD_LIBRARY_PATH", getApplicationInfo().nativeLibraryDir);
        File tmp = new File(getCacheDir(), "proot-tmp");
        tmp.mkdirs();
        builder.environment().put("PROOT_TMP_DIR", tmp.getAbsolutePath());
        builder.environment().put("HOME", "/root");
        builder.environment().put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        builder.environment().put("TERM", "xterm-256color");
        builder.environment().put("LANG", "C.UTF-8");
        builder.environment().put("TMPDIR", "/tmp");
         if (noSeccomp) builder.environment().put("PROOT_NO_SECCOMP", "1");
         StringBuilder out = new StringBuilder("proot step: ").append(args).append(" env_keys=").append(builder.environment().keySet()).append('\n');
        try {
            Process process = builder.start();
            java.io.ByteArrayOutputStream stdout = new java.io.ByteArrayOutputStream();
            java.io.ByteArrayOutputStream stderr = new java.io.ByteArrayOutputStream();
            Thread outReader = new Thread(() -> { try { SpikeIO.copy(process.getInputStream(), stdout); } catch (Exception ignored) {} });
            Thread errReader = new Thread(() -> { try { SpikeIO.copy(process.getErrorStream(), stderr); } catch (Exception ignored) {} });
            outReader.start(); errReader.start();
            boolean ended = process.waitFor(120, java.util.concurrent.TimeUnit.SECONDS);
            if (!ended) process.destroyForcibly();
            outReader.join(2000); errReader.join(2000);
            out.append("exit=").append(ended ? process.exitValue() : "timeout").append('\n')
                    .append("stdout:\n").append(new String(stdout.toByteArray(), java.nio.charset.StandardCharsets.UTF_8))
                    .append("\nstderr:\n").append(new String(stderr.toByteArray(), java.nio.charset.StandardCharsets.UTF_8)).append('\n');
        } catch (Exception e) { out.append("error=").append(e.getClass().getSimpleName()).append(':').append(e.getMessage()).append('\n'); }
        return out.toString();
    }

    private void toggleSkill(String name, boolean on) {
        skillCall((on ? "Enabled " : "Disabled ") + name, "toggle", new Object[]{name, on});
    }

    private void deleteSkill(String name) {
        Dialogs.newBuilder(this)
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
        box.setPadding(dip(Theme.SPACE_L), dip(Theme.SPACE_M),
                dip(Theme.SPACE_L), 0); // was raw pixels: invisible margins on hi-dpi
        TextView error = new TextView(this);
        error.setTextColor(ERROR_COLOR());
        error.setTextSize(12);
        error.setTypeface(Typeface.MONOSPACE);
        EditText name = new EditText(this);
        name.setHint("Folder name (letters, digits, dots, dashes)");
        name.setTextColor(TEXT_COLOR());
        name.setHintTextColor(MUTED_COLOR());
        name.setBackground(inputWell());
        name.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                dip(Theme.SPACE_M), dip(Theme.SPACE_S));
        name.setSingleLine(true);
        EditText content = new EditText(this);
        content.setHint("SKILL.md: starts with '---', has 'name:' and 'description:'");
        content.setTextColor(TEXT_COLOR());
        content.setHintTextColor(MUTED_COLOR());
        content.setMinLines(4);
        content.setGravity(Gravity.TOP);
        content.setTypeface(Typeface.MONOSPACE);
        content.setBackground(inputWell());
        content.setPadding(dip(Theme.SPACE_M), dip(Theme.SPACE_S),
                dip(Theme.SPACE_M), dip(Theme.SPACE_S));
        Button pick = new Button(this, null, 0);
        pick.setText("Pick a SKILL.md file...");
        pick.setTextSize(12);
        pick.setPadding(dip(14), dip(8), dip(14), dip(8));
        paintPill(pick, false);
        pick.setTextColor(OK_COLOR());
        LinearLayout.LayoutParams pickSpan = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pickSpan.topMargin = dip(8);
        pickSpan.bottomMargin = dip(8);
        pick.setOnClickListener(v -> {
            pendingSkillName = name.getText().toString();
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, PICK_SKILL_FILE);
        });
        box.addView(error);
        LinearLayout.LayoutParams nameSpan = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nameSpan.topMargin = dip(4);
        box.addView(name, nameSpan);
        box.addView(pick, pickSpan);
        box.addView(content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = Dialogs.newBuilder(this)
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
        if (requestCode == REQ_VOICE) {
            if (resultCode == RESULT_OK && data != null) {
                java.util.List<String> words = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
                if (words != null && !words.isEmpty() && words.get(0) != null) insertDraft(words.get(0));
            }
            return;
        }
        if (requestCode == REQ_PHOTO) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                addImage(data.getData(), queryName(data.getData()));
            }
            return;
        }
        if (requestCode == REQ_CAMERA) {
            File shot = cameraTemp;
            cameraTemp = null;
            if (resultCode == RESULT_OK && shot != null && shot.isFile()) {
                addImage(shot, "camera.jpg");
            }
            if (shot != null) {
                shot.delete(); // the original stays only in the downscaled copy
            }
            return;
        }
        if (requestCode == REQ_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                addFileAtt(data.getData());
            }
            return;
        }
        if (requestCode == PICK_FONT_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importFont(data.getData());
            }
            return;
        }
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
                runUi(() -> Dialogs.newBuilder(this)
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
        Dialogs.newBuilder(this)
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

    // --- Stop ---------------------------------------------------------------------------------------

    /** Send becomes STOP while an answer or command runs: the input keeps what was typed. */
    private boolean background;
    private long taskStarted;
    private boolean taskFailed;
    private static final int TASK_ALERT = 3842;

    @Override protected void onStart() {
        super.onStart();
        background = false;
        getSystemService(android.app.NotificationManager.class).cancel(TASK_ALERT);
    }

    @Override protected void onStop() {
        readAloud.stop();
        background = true;
        super.onStop();
    }

    private void taskAlert(String title) {
        if (!background || !getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("task_alerts", false)) return;
        android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        manager.createNotificationChannel(new android.app.NotificationChannel("agent_tasks", "Agent tasks",
                android.app.NotificationManager.IMPORTANCE_DEFAULT));
        android.app.PendingIntent open = android.app.PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), android.app.PendingIntent.FLAG_IMMUTABLE);
        manager.notify(TASK_ALERT, new android.app.Notification.Builder(this, "agent_tasks")
                .setSmallIcon(R.drawable.ic_foreground).setContentTitle(title)
                .setContentIntent(open).setAutoCancel(true).build());
    }

    private void setTurnBusy(boolean on) {
        boolean was = turnBusy;
        turnBusy = on;
        if (on) { // a long task must not be cut off by the screen timing out
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            readAloud.stop();
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        if (on && !was) taskFailed = false;
        if (on && !was) taskStarted = android.os.SystemClock.elapsedRealtime();
        if (was && !on && !stopPressed && android.os.SystemClock.elapsedRealtime() - taskStarted >= 30000)
            taskAlert("Task finished");
        if (on && !was) {
            homeForNewTurn();
        }
        CatPet pet = findViewById(R.id.cat_pet);
        if (pet != null) {
            pet.setBusy(on);
            if (was && !on && !stopPressed && !taskFailed) pet.result(true);
        }
        if (browserBridge != null) {
            // REQ B: a model turn owns the cursor task end (no idle-hide mid-turn);
            // turn end hides the cursor even if Python's turnDone hook is late.
            browserBridge.turnBusy(on);
        }
        applySendMode();
        if (!on) {
            stopThinking(); // whatever the turn's end, no thinking timer may tick on
            if (was && !stopPressed && !taskFailed) {
                Sounds.play(this, Sounds.SUCCESS); // a turn that finished: not one the user stopped
            }
        }
        stopPressed = false; // consumed here and on a new turn: never dings late
    }

    private void applySendMode() {
        if (browserStop != null) {
            browserStop.setVisibility(turnBusy || browserAgentBusy ? View.VISIBLE : View.GONE);
        }
        if (sendButton == null) {
            return;
        }
        int state = turnBusy ? 1 : 0;
        boolean changed = sendModeState != state;
        boolean hadState = sendModeState >= 0;
        sendModeState = state;
        GradientDrawable circle = Glass.button(this, turnBusy);
        if (turnBusy) {
            sendButton.setImageResource(R.drawable.ic_stop);
            sendButton.setContentDescription("Stop the running task");
        } else {
            sendButton.setImageResource(R.drawable.ic_send);
            sendButton.setContentDescription("Send the message");
        }
        sendButton.setBackground(circle);
        sendButton.setElevation(dip(3));
        sendButton.setColorFilter(turnBusy ? ERROR_COLOR() : OK_COLOR());
        if (hadState && changed) {
            if (canAnimate()) {
                Motion.stateChange(sendButton);
            } else {
                sendButton.animate().cancel();
                sendButton.setAlpha(1f);
                sendButton.setScaleX(1f);
                sendButton.setScaleY(1f);
            }
        }
    }

    /** STOP pressed: end the turn, its connection and its commands within about a second.
     * Running cards settle to "stopped" at once, their partial output kept; Python's
     * cancellation records cut-off tool calls as interrupted, so the next message just works. */
    private void requestStop() {
        if (!ready || (!turnBusy && !browserAgentBusy)) {
            return;
        }
        BrowserBridge engine = BrowserBridge.active();
        if (engine != null) {
            engine.cancelAll();
        }
        if (!turnBusy) {
            cardStopRunning();
            return;
        }
        stopPressed = true; // the turn end that follows is a cancel: no success ding
        CrashReporter.log("(stop pressed)");
        cardStopRunning();
        stopThinking(); // the timer freezes now; busy(false) re-asserts the button afterwards
        runBg(() -> {
            try {
                boot.callAttr("stop"); // Python emits the dim "Stopped ..." note itself
            } catch (Exception e) {
                // A failed stop is never a red wall: one short line here, the traceback in
                // the crash log, where it rides with the next report.
                String reason = pythonMessage(e);
                CrashReporter.log("stop failed:\n" + Log.getStackTraceString(e));
                runOnUi(() -> append("Couldn't stop: " + reason, K_ERROR, null, null, null));
            }
        });
    }

    /** Every card that still runs becomes "stopped": closed, partial output kept, one line. */
    private void cardStopRunning() {
        for (ToolCard card : cards.values()) {
            if (card.st.running()) {
                card.st.state = "stopped";
                card.st.expanded = false;
                if (card.segment != null) {
                    card.segment[3] = "stopped"; // the replay sees the stop, whatever happened since
                }
                card.applyAll();
            }
        }
    }

    private void submit() {
        if (turnBusy) { // the button is STOP while a turn runs; what is typed stays in the input
            requestStop();
            return;
        }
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
        if (trimmed.equals("/provider") || trimmed.startsWith("/provider ")
                || trimmed.equals("/model") || trimmed.startsWith("/model ")) {
            // the chat-side picker runs as a blocking question the Stop button cannot cancel;
            // provider and model live in Settings now (asked for in issue #16's aftermath)
            CrashReporter.log("› /provider or /model -> Settings");
            providerSettings();
            return;
        }
        if (!pending.isEmpty()) { // the message carries attachments: markers go to the agent, chips to the chat
            StringBuilder message = new StringBuilder(text == null || text.trim().isEmpty() ? "(see attachments)" : text);
            ArrayList<String> images = new ArrayList<>();
            StringBuilder listed = new StringBuilder();
            for (Att att : pending) {
                if (att.image && att.dataUrl != null) {
                    images.add(att.dataUrl);
                }
                if (att.path != null) {
                    message.append("\n\n[Attached file: ").append(att.path).append("]");
                }
                if (att.inline != null) {
                    message.append("\n").append(att.inline).append("\n[/file]");
                }
                if (listed.length() > 0) {
                    listed.append(", ");
                }
                listed.append(att.name);
            }
            CrashReporter.log("(submit with " + pending.size() + " attachment(s))");
            pendingEcho = "› " + (text == null || text.trim().isEmpty() ? "(attachments)" : text.trim())
                    + "  [+" + pending.size() + " attachment(s): " + listed + "]";
            try {
                boot.callAttr("stage_images", new JSONArray(images).toString());
            } catch (Exception ignored) {
            }
            ArrayList<Att> sent = new ArrayList<>(pending);
            synchronized (sentAttachments) {
                sentAttachments.addAll(sent);
            }
            pending.clear();
            renderAttachChips();
            try {
                boot.callAttr("submit", message.toString());
                Sounds.play(this, Sounds.SEND); // Python took the message: never on the STOP path
            } catch (Exception e) {
                pendingEcho = null; // no echo will consume it: the next message echoes itself
                append("Could not deliver that: " + e.getMessage(), K_ERROR, null, null, null);
                CrashReporter.report("[crash] submit() failed in Python",
                        Log.getStackTraceString(e) + "\nuser input: " + redactInput(text));
            }
            return;
        }
        try {
            lastUserText = text; boot.callAttr("submit", text);
            Sounds.play(this, Sounds.SEND); // Python took the message: never on the STOP path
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
        // reaches the crash log: only that a message of that length was echoed. A message
        // with attachments echoes as the user typed it; its files show as cards under it.
        public void writeEcho(final String text) {
            turnBefore = workspaceSnapshot(); // what the workspace held before this turn
            CrashReporter.log("› (user message, " + text.length() + " chars)");
            ArrayList<Att> sent;
            synchronized (sentAttachments) {
                sent = new ArrayList<>(sentAttachments);
                sentAttachments.clear();
            }
            final String shown = pendingEcho != null ? pendingEcho : "› " + text;
            pendingEcho = null;
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.planOffered = false; // a new turn: its plan may end with a button again
                    me.append(shown, "••••".equals(text) ? K_MASKED : K_ECHO, null, null, null);
                    for (Att att : sent) { // the sent attachments as cards: tap a photo to view it
                        me.appendSentAttachment(att);
                    }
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

        // A saved conversation is replayed into a clean view (section F): empty it first.
        public void clearView() {
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.archiveReplay = true; // suppress entrances until replayDone
                    me.clearAndStart(false); // replay only: never start another chat
                }
            });
        }

        // The archive replay is complete: restore the one reply-actions row after its messages.
        public void replayDone() {
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.appendActionBar();
                    me.archiveReplay = false;
                    me.updateBottom(false);
                }
            });
        }

        // The model wants to call a connector tool: the Allow card decides (item 22).
        public void permissionRequest(final String requestId, final String connector,
                                      final String tool, final String arguments,
                                      final boolean readOnly) {
            permissionRequest(requestId, connector, tool, arguments, readOnly, false);
        }

        public void permissionRequest(final String requestId, final String connector,
                                      final String tool, final String arguments,
                                      final boolean readOnly, final boolean approvalRequired) {
            CrashReporter.log("permission ask: " + connector + " / " + tool);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.showPermissionCard(requestId, connector, tool, arguments, readOnly,
                            approvalRequired);
                }
            });
        }

        // Browser delegates for Java sink callers. Python normally uses BrowserBridge.active();
        // either route blocks only its executor worker and marshals WebView work to the UI thread.
        public String browserOpen(String url) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.open(url);
        }

        public String browserRead(int maxChars) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.read(maxChars);
        }

        public String browserClick(String ref) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.click(ref);
        }

        public String browserType(String ref, String text, boolean clear, boolean submit) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.type(ref, text, clear, submit);
        }

        public String browserScroll(String direction, int amountPx, String ref) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.scroll(direction, amountPx, ref);
        }

        public String browserBack() {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.back();
        }

        public String browserScreenshot() {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.screenshot();
        }

        public String browserTapXY(double x, double y) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.tapXY(x, y);
        }

        public String browserMouseMove(double x, double y) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.mouseMove(x, y);
        }

        public String browserDrag(double x1, double y1, double x2, double y2, long durationMs) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.drag(x1, y1, x2, y2, durationMs);
        }

        public String browserKey(String key, long holdMs) {
            BrowserBridge engine = BrowserBridge.active();
            return engine == null ? BrowserBridge.unavailable() : engine.key(key, holdMs);
        }

        // A status line, such as "Done": quieter than the reply around it. When the turn
        // made or changed files in the workspace, cards for them follow the status line.
        public void writeStatus(final String text) {
            final String after = workspaceSnapshot();
            final String before = turnBefore;
            turnBefore = null;
            CrashReporter.log(text);
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.append(text, K_STATUS, null, null, null);
                    me.showFileChanges(before, after);
                    me.appendActionBar(); // copy/retry/more under the last reply (item 35)
                    // Only a real plan (a numbered list in this turn's reply) offers the button;
                    // a plain answer in Plan mode ends without one.
                    if (text != null && text.startsWith("Done") && me.planMode() && !me.planOffered
                            && me.looksLikePlan()) {
                        me.planOffered = true; // a plan is on the table: offer to run it, once
                        me.append("Switch to Build and run this plan", K_ACTION, null, null, null);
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

        // Whether an answer or a slash command runs in Python: Send is the STOP button
        // while it does, and goes back to Send the moment it ends (also when cancelled).
        public void busy(final boolean on) {
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.setTurnBusy(on);
                }
            });
        }

        // A subagent's card changed: started, updated, finished or a snapshot replayed on
        // chat open. `payload` is the record as JSON (no transcript: that is fetched on tap).
        public void subagentEvent(final String payload) {
            if (payload == null) {
                return;
            }
            final JSONObject event;
            try {
                event = new JSONObject(payload);
            } catch (Exception e) { // a malformed event must never take the app down
                CrashReporter.log("subagent event unreadable: " + e.getMessage());
                return;
            }
            runOnUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.onSubagentEvent(event);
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
                    me.flushOauthCallback(); // a redirect that started this cold launch
                    me.flushAgentToolIntent();
                }
            });
        }

        // Whatever the outcome, the Python session is over: block further submits.
        public void sessionEnded() {
            sessionEnded = true;
            runOnUi(() -> { // a reply that ended inside a code block is kept as text, shown whole
                MainActivity me = current;
                if (me != null) {
                    me.stopPressed = true; // a session that ends under a running turn did not finish it: no success ding
                    me.setTurnBusy(false); // nothing runs anymore: Send comes back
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
            try { // the connector tool timeout lives with the other Settings values
                boot.callAttr("set_tool_timeout",
                        getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(PREF_TOOL_TIMEOUT, 60));
            } catch (Exception ignored) {
            }
        });
    }

    private boolean pixelThinking() {
        return !"classic".equals(getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PixelCat.PREF_STYLE, "classic"));
    }

    /** The mark beside "Thinking…": the classic icon, or the pixel cat (still when motion is off). */
    private void thinkingIcon() {
        if (!pixelThinking()) {
            leadingIcon(workIndicator, R.drawable.ic_thinking, THINK_COLOR(), 13);
            return;
        }
        if (workIndicator.getCompoundDrawables()[0] instanceof PixelCat) {
            return; // the one-second ticker must not restart it
        }
        float density = getResources().getDisplayMetrics().density;
        PixelCat loader = new PixelCat(canAnimate());
        int size = Math.round(1.5f * density) * PixelCat.COLUMNS;
        loader.setBounds(0, 0, size, size);
        workIndicator.setCompoundDrawablePadding(Math.round(8 * density));
        workIndicator.setCompoundDrawables(loader, null, null, null);
    }

    private void startThinking() {
        ((CatPet) findViewById(R.id.cat_pet)).typing(true);
        thinkingSince = System.currentTimeMillis();
        workIndicator.setText("Thinking… 0s");
        thinkingIcon();
        ticker.removeCallbacks(tick);
        ticker.post(tick);
        if (canAnimate() && !pixelThinking()) { // a quiet breathing of the label; the ticker still owns text and icon
            if (pulseAnim != null) {
                pulseAnim.cancel();
            }
            pulseAnim = android.animation.ValueAnimator.ofFloat(1f, 0.55f);
            pulseAnim.setDuration(900);
            pulseAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            pulseAnim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            pulseAnim.addUpdateListener(a -> workIndicator.setAlpha((float) a.getAnimatedValue()));
            pulseAnim.start();
        }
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
                addBlock(textView(extra, TEXT_COLOR(), true, false), null, false);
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
                if (view instanceof ToolCard && ((ToolCard) view).group != null) {
                    ((ToolCard) view).group.evict(dead, (ToolCard) view); // the group row goes
                } else {
                    if (view instanceof SubagentCard) {
                        SubagentCard gone = (SubagentCard) view;
                        if (subagentCards.get(gone.st.id) == gone) {
                            subagentCards.remove(gone.st.id);
                        }
                    }
                    if (view instanceof PermissionCard) {
                        PermissionCard gone = (PermissionCard) view;
                        permissionCards.remove(gone.requestId);
                        gone.dispose();
                    }
                    chatList.removeView(view);
                }
            }
        }
        if (K_ERROR.equals(kind) && !replaying && !archiveReplay) {
            taskFailed = true;
            ((CatPet) findViewById(R.id.cat_pet)).result(false);
            Sounds.play(this, Sounds.ERROR); // live error lines only: replays stay silent
        }
        paint(segment);
        updateEmptyState();
        updateTitle();
    }

    /** The kept chat, replayed into the fresh view after a rotation or a tab switch. */
    private void replaySegments() {
        markdown = new Md();
        mdBlock = null;
        replaying = true; // restored rows join silently: no entrance animation over a whole transcript
        openGroup = null; // the replay rebuilds its own grouping from the kept segments
        try {
            synchronized (SEGMENTS) {
                for (String[] segment : SEGMENTS) {
                    paint(segment);
                }
            }
        } finally {
            replaying = false;
        }
        startSubagentTickerIfRunning();
        CharSequence rest = markdown.flush(); // a reply that ended inside a fence renders whole again
        if (rest.length() > 0) {
            if (mdBlock != null) {
                mdBlock.append(rest);
            } else {
                addBlock(textView(rest.toString(), TEXT_COLOR(), true, false), null, false);
            }
        }
        replayScrollRequested = true;
        scroll.removeCallbacks(bottomScroll);
        scroll.post(bottomScroll);
    }

    private void paint(final String[] segment) {
        final String text = segment[0], kind = segment[1];
        if (!K_MD.equals(kind)) { // a new block kind ends the reply that was being streamed
            mdBlock = null;
            }
        switch (kind) {
            case K_MD -> paintMd(segment, text);
            case K_FILE -> addBlock(fileCardView(text), segment, false);
            case K_TOOL -> paintCard(segment, segment[4], segment[3], segment[2]);
            case K_SUBAGENT -> paintSubagent(segment, text);
            case K_PERMISSION -> paintPermission(segment);
            case K_REPLY_ACTIONS -> addBlock(replyActionBar(text), segment, false);
            case K_THINK -> paintCard(segment, segment[4], "ok", text); // the reasoning rides as the output
            case K_ACTION -> addBlock(planButtonView(), segment, false);
            case K_STATUS -> addBlock(statusLine(text), segment, false);
            case K_NOTE, K_MODE -> addBlock(textView(text, MUTED_COLOR(), false, true), segment, false);
            case K_ERROR -> addBlock(textView(text, ERROR_COLOR(), true, false), segment, false);
            case K_ECHO -> addBlock(echoBubble(text), segment, true);
            case K_MASKED -> addBlock(textView(text, MUTED_COLOR(), true, false), segment, true);
            default -> addBlock(textView(text, TEXT_COLOR(), true, false), segment, false);
        }
        scrollAfter();
    }

    /** A piece of the agent's reply: consecutive md segments stream into one block, so a
     * fenced block that arrives in pieces still renders as one. */
    private void paintMd(final String[] segment, final String text) {
        if (mdBlock == null) {
            mdBlock = new MdReply();
            // Render the first chunk before starting its entrance; otherwise the view
            // animates from an empty height and the streaming layout can jump.
            mdBlock.append(markdown.renderParts(text));
            addBlock(mdBlock, segment, false);
        } else {
            mdBlock.append(markdown.renderParts(text));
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
        view.setLineSpacing(0f, 1.25f); // tighter chat text, still in system-scaled SP units
        view.setTextIsSelectable(selectable);
        if (selectable) {
            // selectable alone installs ArrowKeyMovementMethod, which never dispatches
            // ClickableSpan taps: the Copy buttons inside fenced code blocks would be dead.
            view.setMovementMethod(LinkMovementMethod.getInstance());
        }
        return view;
    }

    /** A streamed markdown reply: prose views and native code views stay in order. */
    private class MdReply extends LinearLayout {
        private TextView prose;
        private boolean afterCode;

        MdReply() {
            super(MainActivity.this);
            setOrientation(LinearLayout.VERTICAL);
        }

        void append(java.util.List<Md.Part> parts) {
            for (Md.Part part : parts) {
                if (part.isRule()) {
                    trimProseEnd();
                    prose = null;
                    View divider = new View(MainActivity.this);
                    divider.setBackgroundColor(STROKE());
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dip(1));
                    params.setMargins(0, dip(6), 0, dip(6));
                    addView(divider, params);
                    afterCode = true;
                    continue;
                }
                if (part.isCode()) {
                    trimProseEnd();
                    prose = null; // the next prose run gets a new TextView after this block
                    if (part.code.trim().isEmpty()) {
                        afterCode = true;
                        continue;
                    }
                    CodeBlockView block = new CodeBlockView(part.code);
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    params.setMargins(0, dip(2), 0, dip(2));
                    addView(block, params);
                    afterCode = true;
                    continue;
                }
                CharSequence text = part.text;
                if (afterCode) {
                    SpannableStringBuilder trimmed = new SpannableStringBuilder();
                    trimmed.append(text);
                    while (trimmed.length() > 0 && trimmed.charAt(0) == '\n') {
                        trimmed.delete(0, 1);
                    }
                    text = trimmed;
                }
                if (text.length() == 0 || (afterCode && text.toString().trim().isEmpty())) {
                    continue;
                }
                if (prose == null) {
                    prose = textView("", TEXT_COLOR(), true, false);
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    params.setMargins(0, afterCode ? dip(1) : 0, 0, 0);
                    addView(prose, params);
                }
                prose.append(text);
                afterCode = false;
            }
        }

        private void trimProseEnd() {
            if (prose == null) {
                return;
            }
            CharSequence current = prose.getText();
            int end = current.length();
            while (end > 0 && current.charAt(end - 1) == '\n') {
                end--;
            }
            if (end == current.length()) {
                return;
            }
            if (end == 0) {
                removeView(prose);
                return;
            }
            SpannableStringBuilder trimmed = new SpannableStringBuilder();
            trimmed.append(current.subSequence(0, end));
            prose.setText(trimmed);
        }

        /** Raw text used only for an unclosed fence at session end or during replay. */
        void append(CharSequence raw) {
            if (raw == null || raw.length() == 0) {
                return;
            }
            if (prose == null) {
                prose = textView("", TEXT_COLOR(), true, false);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                params.setMargins(0, afterCode ? dip(1) : 0, 0, 0);
                addView(prose, params);
            }
            prose.append(raw);
            afterCode = false;
        }

        void applyFontSize() {
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child instanceof CodeBlockView) {
                    ((CodeBlockView) child).applyFontSize();
                } else if (child instanceof TextView) {
                    TextView text = (TextView) child;
                    text.setTextSize(TypedValue.COMPLEX_UNIT_SP, FONT_SIZES[fontIndex]);
                    text.setLineSpacing(0f, 1.25f);
                }
            }
        }
    }

    /** A darker rounded code well with a corner copy action and horizontal overflow. */
    private class CodeBlockView extends LinearLayout {
        final TextView codeView;

        CodeBlockView(String code) {
            super(MainActivity.this);
            setOrientation(LinearLayout.VERTICAL);
            setBackground(Glass.well(MainActivity.this, 16));
            setElevation(dip(2));
            setPadding(dip(8), dip(4), dip(8), dip(6));

            LinearLayout top = new LinearLayout(MainActivity.this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.END);
            top.setMinimumHeight(dip(30));
            ImageView copy = cardHeaderIcon(R.drawable.ic_copy, "Copy code");
            copy.setVisibility(View.VISIBLE);
            copy.setOnClickListener(v -> copyText("Code", code));
            top.addView(copy);
            addView(top, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            HorizontalScrollView scroll = new HorizontalScrollView(MainActivity.this);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setFillViewport(false);
            codeView = monoText(11, TEXT_COLOR());
            codeView.setText(code);
            codeView.setSingleLine(false);
            codeView.setHorizontallyScrolling(true);
            codeView.setMaxLines(Integer.MAX_VALUE);
            codeView.setLineSpacing(0f, 1.2f);
            codeView.setTextIsSelectable(true);
            codeView.setPadding(dip(6), dip(2), dip(6), dip(4));
            scroll.addView(codeView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        void applyFontSize() {
            codeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
        }
    }

    /** The centered welcome replaces itself with the chat (item 39). */
    private void updateEmptyState() {
        if (emptyState == null) {
            return;
        }
        boolean empty = chatList == null || chatList.getChildCount() == 0;
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        paintHomeLogo();
        CatPet pet = findViewById(R.id.cat_pet);
        if (pet != null) {
            pet.setVisibility(empty ? View.GONE : View.VISIBLE);
            pet.setBusy(turnBusy);
        }
        if (empty) { // welcome pieces arrive in a short stagger; the logo floats gently
            if (canAnimate()) {
                startHomeMotion();
            } else {
                stopHomeMotion();
            }
            TextView welcome = findViewById(R.id.empty_welcome);
            welcome.setText(greeting());
            View provider = findViewById(R.id.empty_provider);
            enterView(welcome, 6, Motion.ENTRANCE);
            View logo = findViewById(R.id.empty_logo);
            if (logo != null && canAnimate()) { // the logo pops in with a small spring
                logo.setScaleX(0.4f);
                logo.setScaleY(0.4f);
                logo.animate().scaleX(1f).scaleY(1f).setDuration(520)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(2.2f)).start();
            }
            if (provider != null) {
                provider.postDelayed(() -> enterView(provider, 6, Motion.ENTRANCE), 120);
            }
        } else {
            stopHomeMotion();
        }
    }

    /** The grey pixel cat on the home screen; still when motion is off. */
    private void paintHomeLogo() {
        String chosen = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PixelCat.PREF_STYLE, "classic");
        PixelCat.look = "classic".equals(chosen) ? "pixel" : chosen; // classic keeps the grey cat
        ImageView logo = findViewById(R.id.empty_logo);
        if (logo == null) {
            return;
        }
        logo.invalidate();
        boolean moving = Motion.enabled(this);
        if (!(logo.getDrawable() instanceof PixelCat) || logo.getTag() != (Object) moving) {
            logo.setTag(moving);
            logo.setImageDrawable(new PixelCat(moving));
        }
        logo.setOnClickListener(v -> { // a tap pets the big cat
            ((PixelCat) logo.getDrawable()).pet(900);
            logo.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            if (Motion.enabled(this)) {
                logo.setScaleX(.86f);
                logo.setScaleY(.86f);
                logo.animate().scaleX(1f).scaleY(1f).setDuration(420)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(3f)).start();
            }
        });
    }

    /** The home logo drifts a few dp up and down; only when motion is on. */
    private void startHomeMotion() {
        if (floatAnim != null) {
            return;
        }
        View logo = findViewById(R.id.empty_logo);
        if (logo == null || !canAnimate()) {
            return;
        }
        floatAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        floatAnim.setDuration(Motion.FLOAT);
        floatAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        floatAnim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        floatAnim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        floatAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            logo.setTranslationY((float) Math.sin(t * Math.PI) * dip(6));
        });
        floatAnim.start();
    }

    private void stopHomeMotion() {
        if (floatAnim != null) {
            floatAnim.cancel();
            floatAnim = null;
        }
    }

    /** The top-bar title: the conversation's first words, "A0 Lite" until then (item 31). */
    private void updateTitle() {
        if (titleBar == null) {
            return;
        }
        String title = "A0 Lite";
        for (String[] segment : SEGMENTS) {
            if (K_ECHO.equals(segment[1]) || K_MASKED.equals(segment[1])) {
                String text = segment[0].replaceFirst("^›\s*", "").trim();
                if (!text.isEmpty()) {
                    title = text.length() > 40 ? text.substring(0, 40) + "…" : text;
                }
                break;
            }
        }
        titleBar.setText(title);
    }

    /** The status line under a reply: one dim 11sp line, tap expands it (item 35). */
    private View statusLine(String text) {
        TextView line = new TextView(this);
        line.setText(text);
        line.setTextColor(MUTED_COLOR());
        line.setTextSize(11);
        line.setMaxLines(1);
        line.setEllipsize(android.text.TextUtils.TruncateAt.END);
        line.setLineSpacing(0f, 1.4f);
        line.setPadding(0, dip(2), 0, 0);
        line.setContentDescription("Status: " + text);
        if (text.startsWith("Done")) { // a normal finish stays quiet: see Reply details
            line.setVisibility(View.GONE);
        }
        line.setOnClickListener(v -> {
            boolean open = line.getMaxLines() == 1;
            line.setMaxLines(open ? 12 : 1);
            line.setEllipsize(open ? null : android.text.TextUtils.TruncateAt.END);
        });
        return line;
    }

    /** Keep one reply-actions row, stored as a segment so rotation and archive replay restore it. */
    private void appendActionBar() {
        String reply = lastReplyText();
        removeReplyActionBar();
        if (reply == null || reply.isEmpty()) {
            return;
        }
        append(reply, K_REPLY_ACTIONS, null, null, null);
    }

    /** Remove the old row before replacing it: status lines can arrive several times per turn. */
    private void removeReplyActionBar() {
        java.util.List<String[]> found = new ArrayList<>();
        synchronized (SEGMENTS) {
            java.util.Iterator<String[]> iterator = SEGMENTS.iterator();
            while (iterator.hasNext()) {
                String[] segment = iterator.next();
                if (K_REPLY_ACTIONS.equals(segment[1])) {
                    found.add(segment);
                    iterator.remove();
                    segmentChars -= Math.min(segment[0].length(), 200);
                }
            }
        }
        for (String[] segment : found) {
            View view = blockOf.remove(segment);
            if (view != null) {
                chatList.removeView(view);
            }
        }
    }

    /** Direct Copy and Regenerate actions under the last reply; Share stays in overflow. */
    private LinearLayout replyActionBar(final String reply) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dip(2), 0, 0);
        row.addView(iconAction(R.drawable.ic_copy, "Copy reply", MUTED_COLOR(),
                v -> copyText("reply", reply)));
        row.addView(iconAction(R.drawable.ic_retry, "Regenerate reply", MUTED_COLOR(),
                v -> retryLast()));
        row.addView(iconAction(R.drawable.ic_more, "Reply actions", MUTED_COLOR(), v -> {
            PopupMenu menu = new PopupMenu(this, v);
            menu.getMenu().add("Share");
            menu.getMenu().add(readAloud.speaking() ? "Stop reading" : "Read aloud");
            final String details = lastDoneStatus();
            if (details != null) {
                menu.getMenu().add("Reply details");
            }
            menu.setOnMenuItemClickListener(item -> {
                if ("Read aloud".equals(item.getTitle().toString())) {
                    readAloud.speak(this, reply);
                } else if ("Stop reading".equals(item.getTitle().toString())) {
                    readAloud.stop();
                } else if ("Reply details".equals(item.getTitle().toString())) {
                    Dialogs.newBuilder(this).setTitle("Reply details").setMessage(details)
                            .setPositiveButton("Close", null).show();
                } else if ("Share".equals(item.getTitle().toString())) {
                    android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(android.content.Intent.EXTRA_TEXT, reply);
                    startActivity(android.content.Intent.createChooser(send, "Share the reply"));
                }
                return true;
            });
            menu.show();
        }));
        for (int i = 0; i < row.getChildCount(); i++) { // 18dp glyphs in 40dp targets
            View icon = row.getChildAt(i);
            icon.setPadding(dip(11), dip(11), dip(11), dip(11));
            icon.setLayoutParams(new LinearLayout.LayoutParams(dip(40), dip(40)));
        }
        row.setTranslationX(-dip(11)); // the first glyph lines up with the reply text
        if (canAnimate()) { // the icons pop in one after another
            for (int i = 0; i < row.getChildCount(); i++) {
                final View icon = row.getChildAt(i);
                icon.setAlpha(0f);
                icon.setScaleX(.3f);
                icon.setScaleY(.3f);
                icon.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(90L * i)
                        .setDuration(Motion.ENTRANCE)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(2.4f))
                        .withEndAction(() -> icon.animate().setStartDelay(0)).start();
            }
        }
        return row;
    }

    /** The latest "Done" line: time, model and token counts. */
    private String lastDoneStatus() {
        synchronized (SEGMENTS) {
            java.util.Iterator<String[]> iterator = SEGMENTS.descendingIterator();
            while (iterator.hasNext()) {
                String[] segment = iterator.next();
                if (K_STATUS.equals(segment[1]) && segment[0].startsWith("Done")) {
                    return segment[0];
                }
            }
        }
        return null;
    }

    /** One 24dp icon action with a 48dp touch target and a content description. */
    private View iconAction(int drawable, String description, int tint, View.OnClickListener tap) {
        ImageView icon = new ImageView(this);
        icon.setImageResource(drawable);
        icon.setColorFilter(tint);
        icon.setContentDescription(description);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        icon.setPadding(dip(12), dip(12), dip(12), dip(12));
        icon.setBackground(touchHighlight());
        icon.setOnClickListener(tap);
        return icon;
    }

    /** The text of the last agent reply, for copy/retry/share. */
    private String lastReplyText() {
        synchronized (SEGMENTS) {
            java.util.Iterator<String[]> iterator = SEGMENTS.descendingIterator();
            while (iterator.hasNext()) {
                String[] segment = iterator.next();
                String kind = segment[1];
                if (kind.equals(K_MD) || kind.equals(K_TEXT)) {
                    return segment[0];
                }
            }
        }
        return null;
    }

    /** Sends the last user message again (item 35, regenerate). */
    private void retryLast() {
        if (turnBusy || lastUserText == null || lastUserText.isEmpty()) {
            return;
        }
        append("› " + lastUserText.trim(), K_ECHO, null, null, null);
        runBg(() -> {
            try {
                boot.callAttr("submit", lastUserText);
            } catch (Exception e) {
                String reason = pythonMessage(e);
                runUi(() -> chatNote("The message could not be sent again: " + reason));
            }
        });
    }

    /** The user's own message: a small right-aligned rounded block (item 33). */
    private View echoBubble(String text) {
        TextView message = textView(text, TEXT_COLOR(), true, false);
        message.setBackground(null);
        GradientDrawable bubble = Glass.user(this, 20);
        message.setBackground(bubble);
        message.setElevation(dip(2));
        int pad = dip(12);
        message.setPadding(pad, pad, pad, pad);
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.HORIZONTAL);
        wrapper.setGravity(android.view.Gravity.END);
        LinearLayout.LayoutParams bubbleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wrapper.addView(message, bubbleParams);
        wrapper.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            // max 85% of the row: the bubble never spans the full width
            View child = wrapper.getChildAt(0);
            int max = Math.round((r - l) * 0.85f);
            if (child.getWidth() > max) {
                child.getLayoutParams().width = max;
            }
        });
        return wrapper;
    }

    /** A block joins the list: every block is its own line, a gap opens before a new turn. */
    private void addBlock(View view, String[] segment, boolean turnGap) {
        if (view instanceof ToolCard && segment != null
                && (K_TOOL.equals(segment[1]) || K_THINK.equals(segment[1]))) {
            // thinking and tool activity joins one collapsible card per response (view-level only)
            addToActivityGroup((ToolCard) view, segment);
            return;
        }
        openGroup = null; // a message, status or note closes the current activity group
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dip(turnGap ? 10 : 4), 0, 0); // 4dp between blocks, 10dp between turns
        view.setLayoutParams(params);
        chatList.addView(view);
        if (segment != null) {
            blockOf.put(segment, view);
            // Translation does not affect layout: a new row never moves old messages sideways.
            // Replay and archive restoration deliberately skip this entrance.
            if (!K_REPLY_ACTIONS.equals(segment[1])) {
                enterView(view, 6, Motion.SMALL);
            }
            if (K_ECHO.equals(segment[1]) && canAnimate()) { // the sent message pops from the right
                view.setPivotX(chatList.getWidth() - chatList.getPaddingRight() * 2);
                view.setScaleX(.7f);
                view.setScaleY(.7f);
                view.animate().scaleX(1f).scaleY(1f);
            }
        }
        // Chat content stays still while reading, selecting and streaming.
    }

    /** A thinking or tool card joins the response's activity group: a new one after a break
     * in the activity run, the existing one otherwise. The group itself animates in once. */
    private void addToActivityGroup(ToolCard card, String[] segment) {
        boolean created = false;
        if (openGroup == null || openGroup.getParent() == null) { // null parent: evicted away
            openGroup = new ActivityGroup();
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMargins(0, dip(4), 0, 0);
            openGroup.setLayoutParams(params);
            chatList.addView(openGroup);
            created = true;
        }
        openGroup.add(card, segment);
        blockOf.put(segment, card); // eviction still finds the member through its segment
        if (created) {
            enterView(openGroup, 6, Motion.SMALL);
        }
    }

    /** One assistant response's activity: its thinking and tool cards grouped under a single
     * collapsible header. View-level grouping only: every member is a normal ToolCard with its
     * own id in `cards`, so live updates, Stop, replay and history stay exactly as they were.
     * Collapsed by default; a failed member opens the group (the error must stay visible). */
    private class ActivityGroup extends LinearLayout {
        final LinearLayout rows; // the member cards, hidden while the group is collapsed
        final TextView head;
        final ImageView arrow;
        boolean open; // the group's fold; default collapsed
        boolean rowsExpanded; // last requested fold state, independent of an in-flight animation
        final java.util.ArrayList<String[]> members = new ArrayList<>(); // eviction bookkeeping

        ActivityGroup() {
            super(MainActivity.this);
            setOrientation(LinearLayout.VERTICAL);
            // one quiet line with no box around it: the details are one tap away
            open = false; // failures may opt into opening it
            LinearLayout headRow = new LinearLayout(MainActivity.this);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            headRow.setMinimumHeight(dip(36));
            headRow.setOnClickListener(v -> toggle());
            head = new TextView(MainActivity.this);
            head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            head.setTextColor(MUTED_COLOR());
            head.setSingleLine(true);
            head.setEllipsize(android.text.TextUtils.TruncateAt.END);
            headRow.addView(head, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            arrow = tintedIcon(R.drawable.ic_chevron_right, MUTED_COLOR(), 12);
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dip(12), dip(12));
            ap.setMargins(dip(4), 0, 0, 0);
            headRow.addView(arrow, ap);
            addView(headRow);
            rows = new LinearLayout(MainActivity.this);
            rows.setOrientation(LinearLayout.VERTICAL);
            rowsExpanded = open;
            rows.setVisibility(open ? View.VISIBLE : View.GONE);
            addView(rows);
            applyAll();
        }

        /** Reasoning alone opens in a sheet; a run with tools folds open in place. */
        private boolean thoughtsOnly() {
            for (int i = 0; i < rows.getChildCount(); i++) {
                if (!((ToolCard) rows.getChildAt(i)).st.thinking()) {
                    return false;
                }
            }
            return true;
        }

        void toggle() {
            if (thoughtsOnly()) {
                StringBuilder all = new StringBuilder();
                for (int i = 0; i < rows.getChildCount(); i++) {
                    if (all.length() > 0) {
                        all.append("\n\n");
                    }
                    all.append(((ToolCard) rows.getChildAt(i)).st.thinkingText());
                }
                showThoughts(all.toString());
                return;
            }
            open = !open;
            applyAll();
        }

        void add(ToolCard card, String[] segment) {
            members.add(segment);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(0, dip(rows.getChildCount() == 0 ? 0 : 1), 0, 0);
            card.setLayoutParams(p);
            rows.addView(card);
            card.group = this;
            if ("fail".equals(card.st.state) || card.st.timedOut()) {
                open = true; // a failure opens the group, like a failed tool card stays open
            }
            applyAll();
        }

        /** A member segment was evicted from the kept window: drop its row, drop the group
         * when the last member goes, so the list never shows an empty shell. */
        void evict(String[] dead, ToolCard card) {
            members.remove(dead);
            rows.removeView(card);
            ViewGroup parent = (ViewGroup) getParent();
            if (members.isEmpty()) {
                openGroup = null;
                if (parent != null) {
                    parent.removeView(this);
                }
            } else {
                applyAll();
            }
        }

        /** The one place group views change from state: header counts, chevron, fold. */
        void applyAll() {
            int run = 0, bad = 0, think = 0, tools = 0;
            for (int i = 0; i < rows.getChildCount(); i++) {
                ToolCard c = (ToolCard) rows.getChildAt(i);
                if (c.st.thinking()) {
                    think++;
                    continue;
                }
                tools++;
                if (c.st.running() || "bg".equals(c.st.state)) {
                    run++;
                }
                if ("fail".equals(c.st.state) || c.st.timedOut()) {
                    bad++;
                }
            }
            StringBuilder text;
            if (tools == 0) {
                double took = 0;
                for (int i = 0; i < rows.getChildCount(); i++) {
                    took += ((ToolCard) rows.getChildAt(i)).st.took;
                }
                text = new StringBuilder(took > 0
                        ? "Thought for " + Math.max(1, Math.round(took)) + "s" : "Thought process");
            } else {
                text = new StringBuilder("Used ").append(tools).append(tools == 1 ? " tool" : " tools");
                if (bad > 0) {
                    text.append(" · ").append(bad).append(" failed");
                }
            }
            if (run > 0) {
                text.append(" · ").append(run).append(" running");
            }
            head.setText(text);
            head.setTextColor(run > 0 ? WARN_COLOR() : bad > 0 ? ERROR_COLOR() : MUTED_COLOR());
            boolean open = this.open && tools > 0; // reasoning alone never unfolds
            arrow.setImageResource(open ? R.drawable.ic_chevron_down : R.drawable.ic_chevron_right);
            boolean changed = rowsExpanded != open;
            rowsExpanded = open;
            if (changed && canAnimate()) {
                Motion.fold(rows, open);
            } else if (!canAnimate() || !Motion.isFolding(rows)) {
                // Replay or reduced-motion mode must settle an in-flight fold immediately.
                Motion.setFolded(rows, open);
            }
        }
    }

    /** The model's reasoning in a bottom sheet; back or a tap outside closes it. */
    private void showThoughts(String thoughts) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Glass.surface(this, Theme.RADIUS_CARD, true));
        root.setClipToOutline(true);
        root.setPadding(dip(20), dip(16), dip(20), dip(20));
        TextView title = new TextView(this);
        title.setText("Thought process");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT_COLOR());
        title.setPadding(0, 0, 0, dip(12));
        root.addView(title);
        final int cap = Math.round(getResources().getDisplayMetrics().heightPixels * 0.65f);
        ScrollView scroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int width, int height) {
                super.onMeasure(width, View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        TextView body = new TextView(this);
        body.setText(thoughts);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(13, FONT_SIZES[fontIndex] - 1));
        body.setTextColor(MUTED_COLOR());
        body.setLineSpacing(0f, 1.35f);
        body.setTextIsSelectable(true);
        scroll.addView(body);
        root.addView(scroll);
        android.app.Dialog sheet = new android.app.Dialog(this);
        sheet.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        sheet.setContentView(root);
        sheet.show();
        if (Motion.enabled(this)) { // the panel slides up into place
            root.setTranslationY(dip(240));
            root.setAlpha(0f);
            root.animate().translationY(0f).alpha(1f).setDuration(Motion.ENTRANCE)
                    .setInterpolator(Motion.EASE).start();
        }
        android.view.Window window = sheet.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
        }
    }

    private ActivityGroup openGroup; // the group consecutive tool/think cards currently join

    // --- Tool cards: real views -------------------------------------------------------------------

    /** One call of a tool, or one thinking block, as a card: a stable header view and a stable
     * body view. Folding changes visibility only — it never re-appends text to the chat, which
     * is what doubled the content before. */
    private class ToolCard extends LinearLayout {
        boolean foldWasOpen; // the body's last applied visibility, for fold-transition detection
        final CardState st; // everything shown is decided here, host-tested in CardStateTest
        final ImageView arrow; // a tinted vector: chevron right/down, or the spinner while running
        final ImageView copy; // one copy menu: command and output are not two identical icons
        final TextView title, outcome, outputView, moreView, exitView;
        final HorizontalScrollView outputScroll;
        final LinearLayout body;
        String[] segment; // the segment this card paints, so its end state is replayed
        ActivityGroup group; // the response-activity group this card lives in, if any

        ToolCard(String id, String tool, String command, String output, String state) {
            super(MainActivity.this);
            st = new CardState(id, tool, command, output, state);
            setOrientation(LinearLayout.VERTICAL);
            setBackground(cardBackdrop());
            setElevation(dip(2));
            setPadding(dip(6), dip(2), dip(6), dip(3)); // the tight card: 6dp in, 2-3dp up and down

            LinearLayout head = new LinearLayout(MainActivity.this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setMinimumHeight(dip(24)); // closed card lands at 2+24+3 = 29dp, tight in a full chat
            head.setPadding(0, dip(1), 0, dip(1));
            arrow = tintedIcon(R.drawable.ic_chevron_right, MUTED_COLOR(), 12);
            title = monoText(12, TEXT_COLOR());
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleParams.setMargins(dip(4), 0, dip(4), 0);
            outcome = monoText(11, MUTED_COLOR());
            head.addView(arrow);
            head.addView(title, titleParams);
            head.addView(outcome);
            // One small copy icon opens a labelled menu; empty output is not offered.
            copy = cardHeaderIcon(R.drawable.ic_copy, "Copy command or output");
            copy.setOnClickListener(v -> showCopyMenu(v));
            head.addView(copy);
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
            body.setPadding(0, dip(3), 0, 0);
            View divider = new View(MainActivity.this);
            divider.setBackgroundColor(STROKE());
            body.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dip(1)));
            outputView = monoText(11, TEXT_COLOR());
            outputView.setSingleLine(false);
            outputView.setHorizontallyScrolling(true);
            outputView.setMaxLines(Integer.MAX_VALUE);
            outputView.setLineSpacing(0f, 1.2f);
            outputView.setTextIsSelectable(true);
            outputScroll = new HorizontalScrollView(MainActivity.this);
            outputScroll.setHorizontalScrollBarEnabled(false);
            outputScroll.setVerticalScrollBarEnabled(false);
            outputScroll.setFillViewport(false);
            outputScroll.setBackground(wellBackdrop());
            outputScroll.setPadding(dip(6), dip(4), dip(6), dip(4));
            outputScroll.addView(outputView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            body.addView(outputScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            moreView = monoText(11, TAB_COLOR());
            moreView.setPadding(0, dip(4), 0, 0);
            moreView.setOnClickListener(v -> {
                st.fullOutput = !st.fullOutput;
                applyAll();
            });
            body.addView(moreView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            exitView = monoText(11, MUTED_COLOR());
            exitView.setPadding(0, dip(4), 0, 0);
            body.addView(exitView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addView(body);
            foldWasOpen = st.bodyVisible();
            body.setVisibility(foldWasOpen ? View.VISIBLE : View.GONE);
            applyAll();
        }

        private void showCopyMenu(View anchor) {
            PopupMenu menu = new PopupMenu(MainActivity.this, anchor);
            boolean hasCommand = st.hasCommand();
            boolean hasOutput = st.hasOutput();
            if (hasCommand) {
                menu.getMenu().add("Copy command");
            }
            if (hasOutput) {
                menu.getMenu().add("Copy output");
            }
            if (menu.getMenu().size() == 0) {
                return;
            }
            menu.setOnMenuItemClickListener(item -> {
                String what = item.getTitle().toString();
                if ("Copy command".equals(what)) {
                    copyText("Command", (st.terminal() ? "$ " : "") + nullSafe(st.command));
                } else if ("Copy output".equals(what)) {
                    copyText("Output", nullSafe(st.output));
                }
                return true;
            });
            menu.show();
        }

        /** The one place views change from state: fold by visibility, text by setText. */
        void applyAll() {
            int arrowIcon = st.running() ? R.drawable.ic_hourglass // not ic_thinking: one thinking indicator only
                    : "down".equals(st.headerArrow()) ? R.drawable.ic_chevron_down
                    : R.drawable.ic_chevron_right;
            arrow.setImageResource(arrowIcon);
            int arrowTint = st.thinking() ? THINK_COLOR() : st.running() ? WARN_COLOR() : MUTED_COLOR();
            arrow.setImageTintList(android.content.res.ColorStateList.valueOf(arrowTint));
            title.setText(st.headerTitle());
            String outcomeText = st.headerOutcome();
            outcome.setText(outcomeText);
            boolean bad = outcomeText.contains("failed") || outcomeText.contains("exit ")
                    || outcomeText.contains("timed out");
            boolean wait = outcomeText.contains("running") || outcomeText.contains("background")
                    || outcomeText.contains("stopped");
            outcome.setTextColor(bad ? ERROR_COLOR() : wait ? WARN_COLOR() : OK_COLOR());
            title.setTextColor(st.thinking() ? THINK_COLOR() : TEXT_COLOR());
            boolean open = st.bodyVisible();
            boolean changed = open != foldWasOpen;
            foldWasOpen = open;
            if (changed && canAnimate()) {
                Motion.fold(body, open);
            } else if (!canAnimate() || !Motion.isFolding(body)) {
                // Replay or reduced-motion mode must settle an in-flight fold immediately.
                Motion.setFolded(body, open);
            }
            outputView.setText(st.thinking() ? st.thinkingText() : st.visibleOutput());
            outputView.setTextColor(st.thinking() ? THINK_COLOR() : TEXT_COLOR());
            outputView.setHorizontallyScrolling(!"image_generation".equals(st.tool));
            if ("image_generation".equals(st.tool)) {
                attachGeneratedPreview(outputView, st.output);
            } else {
                outputView.setCompoundDrawables(null, null, null, null);
                outputView.setOnClickListener(null);
            }
            int more = st.moreLines();
            moreView.setText("show " + more + " more lines");
            leadingIcon(moreView, R.drawable.ic_chevron_down, TAB_COLOR(), 11);
            moreView.setVisibility(!st.thinking() && open && more > 0 ? View.VISIBLE : View.GONE);
            String exit = st.exitLine();
            exitView.setText(exit == null ? "" : exit);
            exitView.setVisibility(exit == null ? View.GONE : View.VISIBLE);
            exitView.setTextColor("ok".equals(st.state) ? MUTED_COLOR() : ERROR_COLOR());
            boolean withButtons = !st.thinking() && open && !st.running() && st.canCopy();
            copy.setVisibility(withButtons ? View.VISIBLE : View.GONE); // one copy menu, only when useful
            if (group != null) {
                group.applyAll(); // the header counts follow the member's live state
            }
        }

        void applyFontSize() {
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11, FONT_SIZES[fontIndex] - 3));
            outcome.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
            outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
            moreView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
            exitView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
        }
    }

    /** A well inside a card: where the output or the reasoning sits. */
    private GradientDrawable wellBackdrop() {
        return Glass.well(this, 14);
    }

    private TextView monoText(int sp, int color) {
        TextView view = new TextView(this);
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTypeface(Typeface.MONOSPACE);
        return view;
    }

    /** A small tinted vector icon: the app's only glyphs, drawn not typed. */
    private ImageView tintedIcon(int drawable, int tint, int dp) {
        ImageView view = new ImageView(this);
        view.setImageResource(drawable);
        view.setImageTintList(android.content.res.ColorStateList.valueOf(tint));
        view.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dip(dp), dip(dp));
        view.setLayoutParams(params);
        return view;
    }

    /** A 40dp-tap icon button with a 24dp glyph: copy, open, share, save. Its own target,
     * so a tap on it never folds the card; the rest of the header row still folds. */
    private ImageView headerIcon(int drawable, String description) {
        ImageView view = new ImageView(this);
        view.setImageResource(drawable);
        view.setImageTintList(android.content.res.ColorStateList.valueOf(MUTED_COLOR()));
        view.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_YES);
        view.setContentDescription(description);
        view.setPadding(dip(8), dip(8), dip(8), dip(8)); // 24dp icon inside a 40dp box
        view.setVisibility(View.GONE); // applyAll shows it when the card is open
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dip(40), dip(40));
        view.setLayoutParams(params);
        return view;
    }

    /** A tight 30dp-tap icon button with a 16dp glyph for the tool card header: the cards
     * pack many to a chat, so their copy buttons stay small; the rest of the header folds. */
    private ImageView cardHeaderIcon(int drawable, String description) {
        ImageView view = new ImageView(this);
        view.setImageResource(drawable);
        view.setImageTintList(android.content.res.ColorStateList.valueOf(MUTED_COLOR()));
        view.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_YES);
        view.setContentDescription(description);
        view.setPadding(dip(7), dip(7), dip(7), dip(7)); // 16dp icon inside a 30dp box
        view.setVisibility(View.GONE); // applyAll shows it when the card is open
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dip(30), dip(30));
        view.setLayoutParams(params);
        return view;
    }

    /** A TextView with a small tinted icon before its text (chips, indicators, buttons). */
    private void leadingIcon(TextView view, int drawable, int tint, int dp) {
        android.graphics.drawable.Drawable icon = androidx.core.content.ContextCompat
                .getDrawable(this, drawable);
        if (icon == null) {
            return;
        }
        icon.setBounds(0, 0, dip(dp), dip(dp));
        icon.setTint(tint);
        view.setCompoundDrawables(icon, null, null, null);
        view.setCompoundDrawablePadding(dip(5));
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
        if ("image_generation".equals(card.st.tool) && "ok".equals(card.st.state)) {
            card.st.expanded = true;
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
            // a trace, not the whole output: keep the head, never flood the chat
            if (outputText != null && outputText.length() > 2000) {
                outputText = outputText.substring(0, 2000)
                        + "\n…(output cut, " + (outputText.length() - 2000) + " more chars)…";
            }
            append(outputText, K_TEXT, null, null, null);
            return;
        }
        card.st.output = outputText;
        card.st.took = took;
        if ("stopped".equals(card.st.state) && "fail".equals(state)) {
            // The user stopped this card and the cut-off result arrived afterwards: it stays
            // "stopped" (the dim Stopped note says why), closed, with what output it reached.
            card.st.expanded = false;
        } else {
            card.st.state = state;
            card.st.expanded = "fail".equals(state) || card.st.timedOut();
        }
        if (card.segment != null) {
            card.segment[2] = outputText; // the replay sees the end state, whatever happened since
            card.segment[3] = card.st.state; // the EFFECTIVE state: a stopped card stays stopped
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
        if (!anyClosed) {
            for (SubagentCard card : subagentCards.values()) {
                if (!card.st.expanded) {
                    anyClosed = true;
                    break;
                }
            }
        }
        for (ToolCard card : cards.values()) {
            if (card.st.running()) {
                continue;
            }
            card.st.expanded = anyClosed;
            card.applyAll();
        }
        for (SubagentCard card : subagentCards.values()) {
            card.st.expanded = anyClosed;
            card.applyAll();
            if (anyClosed) {
                loadSubagentTranscript(card);
            }
        }
        Toast.makeText(this, anyClosed ? "Expanded all" : "Collapsed all", Toast.LENGTH_SHORT).show();
    }

    // --- Subagent cards (item 9d) ------------------------------------------------------------------

    private int subagentColor(String status) {
        if ("running".equals(status)) {
            return WARN_COLOR();
        }
        if ("done".equals(status)) {
            return OK_COLOR();
        }
        if ("failed".equals(status)) {
            return ERROR_COLOR();
        }
        if ("interrupted".equals(status)) {
            return THINK_COLOR();
        }
        return MUTED_COLOR(); // stopped, or an unknown status
    }

    private GradientDrawable chipBackdrop(int color) {
        return Glass.tint(this, color, 14);
    }

    /** A subagent event from Python: idempotent per id, so a replayed snapshot never doubles a card. */
    private void onSubagentEvent(JSONObject ev) {
        if (ev == null) {
            return;
        }
        try {
            String type = ev.optString("type", "");
            String id = ev.optString("id", "").trim();
            if (id.isEmpty()) {
                return;
            }
            SubagentCard card = subagentCards.get(id);
            if (card == null) {
                if ("updated".equals(type) || "finished".equals(type)) {
                    resyncSubagents(); // its start was missed: rebuild from the backend's list
                    return;
                }
                append(ev.toString(), K_SUBAGENT, null, ev.optString("status", ""), id);
                return;
            }
            boolean wasRunning = card.st.running();
            applySubagentFields(card.st, ev);
            card.st.cancelling = false;
            if (card.segment != null) {
                card.segment[0] = subagentPayload(card.st); // the replay sees the newest state
                card.segment[3] = card.st.status;
            }
            card.applyAll();
            if (wasRunning && !card.st.running() && card.st.expanded) {
                card.st.transcript = null; // the child ended: fetch its final transcript again
                card.st.transcriptError = "";
                loadSubagentTranscript(card);
            }
            startSubagentTickerIfRunning();
        } catch (Exception e) {
            CrashReporter.log("subagent event failed: " + e.getMessage());
        }
    }

    private static void applySubagentFields(SubagentState st, JSONObject ev) {
        if (st == null || ev == null) {
            return;
        }
        try {
            if (ev.has("task") && !ev.isNull("task")) {
                st.task = SubagentState.clean(ev.optString("task", st.task));
            }
            if (ev.has("status") && !ev.isNull("status")) {
                String status = ev.optString("status", "").trim();
                if (!status.isEmpty()) {
                    st.status = status;
                }
            }
            if (ev.has("summary") && !ev.isNull("summary")) {
                st.summary = SubagentState.clean(ev.optString("summary", st.summary));
            }
            if (ev.has("started") && !ev.isNull("started")) {
                st.started = ev.optDouble("started", st.started);
            }
            if (ev.has("ended") && !ev.isNull("ended")) {
                st.ended = ev.optDouble("ended", st.ended);
            }
            if (ev.has("turns") && !ev.isNull("turns")) {
                st.turns = Math.max(0, ev.optInt("turns", st.turns));
            }
        } catch (Exception ignored) {
        }
    }

    /** The record as the segment keeps it for replay, so a rotation replays the latest state. */
    private static String subagentPayload(SubagentState st) {
        JSONObject out = new JSONObject();
        try {
            out.put("type", "snapshot");
            out.put("id", st.id);
            out.put("task", st.task);
            out.put("status", st.status);
            out.put("summary", st.summary);
            out.put("started", st.started);
            out.put("ended", st.ended);
            out.put("turns", st.turns);
        } catch (Exception ignored) {
        }
        return out.toString();
    }

    /** Paint a subagent card: a new one joins the list; a known one takes the newer state. */
    private void paintSubagent(final String[] segment, final String payload) {
        String id = segment[4];
        SubagentCard card = subagentCards.get(id);
        JSONObject ev = null;
        try {
            ev = new JSONObject(payload == null ? "{}" : payload);
        } catch (Exception ignored) {
        }
        if (card == null) {
            card = new SubagentCard(id);
            subagentCards.put(id, card);
            applySubagentFields(card.st, ev);
            addBlock(card, segment, false);
        } else {
            blockOf.put(segment, card);
            applySubagentFields(card.st, ev);
        }
        card.segment = segment;
        if (id != null && !id.isEmpty()) {
            segment[4] = id;
        }
        segment[0] = subagentPayload(card.st);
        segment[3] = card.st.status;
        card.applyAll();
        startSubagentTickerIfRunning();
    }

    private void startSubagentTickerIfRunning() {
        for (SubagentCard card : subagentCards.values()) {
            if (card.st.running()) {
                ticker.removeCallbacks(subagentTick);
                ticker.postDelayed(subagentTick, 1000);
                return;
            }
        }
    }

    private void stopSubagentTicker() {
        ticker.removeCallbacks(subagentTick);
    }

    /** The stored transcript of one child, fetched off the UI thread when its card is opened. */
    private void loadSubagentTranscript(final SubagentCard card) {
        if (card == null || card.st.loadingTranscript || card.st.transcript != null) {
            return;
        }
        final String id = card.st.id;
        card.st.loadingTranscript = true;
        card.st.transcriptError = "";
        card.applyAll();
        runBg(() -> {
            String text = "";
            String error = "";
            try {
                if (boot == null) {
                    error = "The session is not running.";
                } else {
                    JSONObject said = new JSONObject(String.valueOf(boot.callAttr("subagent_transcript", id)));
                    text = said.optString("transcript", "");
                    error = said.optString("error", "");
                }
            } catch (Exception e) {
                error = pythonMessage(e);
            }
            final String shownText = SubagentState.clean(text);
            final String shownError = SubagentState.clean(error);
            runUi(() -> {
                MainActivity me = current;
                if (me == null) {
                    return;
                }
                SubagentCard live = me.subagentCards.get(id);
                if (live == null) {
                    return;
                }
                live.st.loadingTranscript = false;
                if (!shownError.isEmpty()) {
                    live.st.transcriptError = shownError;
                } else {
                    live.st.transcript = shownText;
                }
                live.applyAll();
            });
        });
    }

    /** The Cancel button on a running card: asks Python to stop the child; its finished event
     * settles the card, so nothing here invents a status. */
    private void cancelSubagent(final SubagentCard card) {
        if (card == null || !card.st.running() || card.st.cancelling) {
            return;
        }
        final String id = card.st.id;
        card.st.cancelling = true;
        card.applyAll();
        runBg(() -> {
            boolean ok = false;
            try {
                if (boot != null) {
                    JSONObject said = new JSONObject(String.valueOf(boot.callAttr("subagent_cancel", id)));
                    ok = said.optBoolean("ok", false);
                }
            } catch (Exception ignored) {
            }
            final boolean sent = ok;
            runUi(() -> {
                MainActivity me = current;
                if (me == null) {
                    return;
                }
                SubagentCard live = me.subagentCards.get(id);
                if (live != null) {
                    live.st.cancelling = false;
                    live.applyAll();
                }
                if (!sent) {
                    me.resyncSubagents(); // it may have ended on its own: take the backend's state
                }
            });
        });
    }

    /** Rebuilds the cards from the backend's current-chat list (start events that were missed). */
    private void resyncSubagents() {
        if (boot == null) {
            return;
        }
        runBg(() -> {
            String json = "";
            try {
                json = String.valueOf(boot.callAttr("subagent_list"));
            } catch (Exception ignored) {
            }
            final String payload = json;
            runUi(() -> {
                MainActivity me = current;
                if (me != null) {
                    me.applySubagentList(payload);
                }
            });
        });
    }

    private void applySubagentList(String json) {
        try {
            JSONArray list = new JSONObject(json == null ? "{}" : json).optJSONArray("subagents");
            if (list == null) {
                return;
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject rec = list.optJSONObject(i);
                if (rec == null || rec.optString("id", "").trim().isEmpty()) {
                    continue;
                }
                JSONObject snapshot = new JSONObject(rec.toString());
                snapshot.put("type", "snapshot");
                onSubagentEvent(snapshot);
            }
        } catch (Exception ignored) {
        }
    }

    /** One subagent as a compact card in the stream, styled like a ToolCard: task first line,
     * status chip, elapsed time and turns, a Cancel button while running, and a foldable body
     * with the summary and the transcript fetched on first open. */
    private class SubagentCard extends LinearLayout {
        final SubagentState st;
        final LinearLayout head;
        final ImageView arrow;
        final TextView title, chip, meta, cancel, summaryView, transcriptView;
        final LinearLayout body;
        String[] segment;

        SubagentCard(String id) {
            super(MainActivity.this);
            st = new SubagentState(id);
            setOrientation(LinearLayout.VERTICAL);
            setBackground(cardBackdrop());
            setElevation(dip(2));
            setPadding(dip(6), dip(2), dip(6), dip(3)); // the tight card: same metrics as a ToolCard

            head = new LinearLayout(MainActivity.this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setMinimumHeight(dip(24)); // closed card lands at 2+24+3 = 29dp, like a tool card
            head.setPadding(0, dip(1), 0, dip(1));
            arrow = tintedIcon(R.drawable.ic_chevron_right, MUTED_COLOR(), 12);
            head.addView(arrow);
            title = monoText(12, TEXT_COLOR());
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleParams.setMargins(dip(4), 0, dip(4), 0);
            head.addView(title, titleParams);
            chip = monoText(10, MUTED_COLOR());
            chip.setSingleLine(true);
            chip.setPadding(dip(4), 0, dip(4), 0);
            head.addView(chip);
            meta = monoText(10, MUTED_COLOR());
            meta.setSingleLine(true);
            LinearLayout.LayoutParams metaParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            metaParams.setMargins(dip(4), 0, 0, 0);
            head.addView(meta, metaParams);
            cancel = monoText(10, ERROR_COLOR());
            cancel.setText("Cancel");
            cancel.setPadding(dip(6), dip(3), dip(4), dip(3));
            cancel.setContentDescription("Cancel subagent");
            cancel.setOnClickListener(v -> cancelSubagent(this));
            head.addView(cancel);
            head.setOnClickListener(v -> {
                st.toggle();
                applyAll();
                if (st.expanded) {
                    loadSubagentTranscript(this);
                }
            });
            head.setOnLongClickListener(v -> { // the long-press that expands or collapses all
                toggleAllCards();
                return true;
            });
            addView(head);

            body = new LinearLayout(MainActivity.this);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(0, dip(3), 0, 0);
            View divider = new View(MainActivity.this);
            divider.setBackgroundColor(STROKE());
            body.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dip(1)));
            summaryView = monoText(11, TEXT_COLOR());
            summaryView.setPadding(0, dip(4), 0, 0);
            summaryView.setTextIsSelectable(true);
            body.addView(summaryView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            transcriptView = monoText(11, TEXT_COLOR());
            transcriptView.setBackground(wellBackdrop());
            transcriptView.setPadding(dip(6), dip(4), dip(6), dip(4));
            transcriptView.setTextIsSelectable(true);
            LinearLayout.LayoutParams transcriptParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            transcriptParams.setMargins(0, dip(4), 0, 0);
            body.addView(transcriptView, transcriptParams);
            addView(body);
            foldWasOpen = st.expanded;
            body.setVisibility(foldWasOpen ? View.VISIBLE : View.GONE);
            applyAll();
        }

        /** The one place the header settles from state: chip, colour, elapsed, turns, Cancel. */
        void applyMeta() {
            int color = subagentColor(st.status);
            String label = st.chipText();
            chip.setText(label);
            chip.setTextColor(color);
            chip.setBackground(chipBackdrop(color));
            arrow.setImageTintList(android.content.res.ColorStateList.valueOf(color));
            meta.setText(st.elapsedLabel(nowSeconds()) + " · " + st.turnsLabel());
            boolean run = st.running();
            cancel.setVisibility(run ? View.VISIBLE : View.GONE);
            cancel.setText(st.cancelling ? "Cancelling…" : "Cancel");
            cancel.setEnabled(!st.cancelling);
            cancel.setAlpha(st.cancelling ? 0.6f : 1f);
        }

        /** The one place views change from state: fold by visibility, text by setText. */
        void applyAll() {
            title.setText(st.taskLine().isEmpty() ? "(no task)" : st.taskLine());
            title.setTextColor(TEXT_COLOR());
            arrow.setImageResource(st.expanded ? R.drawable.ic_chevron_down : R.drawable.ic_chevron_right);
            head.setContentDescription("Subagent, " + st.chipText() + ": " + st.taskLine()
                    + "; tap to expand or collapse");
            applyMeta();
            boolean open = st.expanded;
            boolean changed = open != foldWasOpen;
            foldWasOpen = open;
            if (changed && canAnimate()) {
                Motion.fold(body, open);
            } else if (!canAnimate() || !Motion.isFolding(body)) {
                // Replay or reduced-motion mode must settle an in-flight fold immediately.
                Motion.setFolded(body, open);
            }
            String summary = st.summary == null ? "" : st.summary.trim();
            summaryView.setText(summary);
            summaryView.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
            String shown;
            int transcriptColor = TEXT_COLOR();
            if (!st.transcriptError.isEmpty()) {
                shown = st.transcriptError;
                transcriptColor = ERROR_COLOR();
            } else if (st.transcript != null) {
                shown = st.transcript.isEmpty() ? "(no transcript yet)" : st.transcript;
            } else {
                shown = "Loading transcript…";
                transcriptColor = MUTED_COLOR();
            }
            transcriptView.setText(shown);
            transcriptView.setTextColor(transcriptColor);
        }

        boolean foldWasOpen;

        void applyFontSize() {
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11, FONT_SIZES[fontIndex] - 3));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
            cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
            summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
            transcriptView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(10, FONT_SIZES[fontIndex] - 4));
        }
    }

    /** The button under a plan: switches to Build and runs the plan above. */
    private TextView planButtonView() {
        TextView view = new TextView(this);
        SpannableString span = new SpannableString("Switch to Build and run this plan");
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
                ds.setColor(OK_COLOR());
                ds.setUnderlineText(false);
            }
        }, 0, span.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.setText(span);
        view.setMovementMethod(LinkMovementMethod.getInstance());
        view.setPadding(0, dip(10), 0, dip(10)); // a comfortable tap target
        return view;
    }

    private final Runnable bottomScroll = new Runnable() {
        @Override
        public void run() {
            if (replayScrollRequested || replaying || archiveReplay) {
                replayScrollRequested = false;
                scrollingToBottom = false;
                scroll.removeCallbacks(bottomScrollEnd);
                suppressScrollMotion = true;
                scroll.fullScroll(View.FOCUS_DOWN);
                updateBottom(false);
                suppressScrollMotion = false;
            } else if (followBottom) {
                scrollToBottomNow();
            } else {
                updateBottom();
            }
        }
    };
    private final Runnable bottomScrollEnd = new Runnable() {
        @Override
        public void run() {
            scrollingToBottom = false;
            updateBottom(false);
        }
    };

    private void scrollAfter() {
        scrollAfter(atBottom);
    }

    private void scrollAfter(boolean follow) {
        if (scroll == null) {
            return;
        }
        followBottom = follow;
        if (replaying || archiveReplay) {
            replayScrollRequested = true;
        }
        scroll.removeCallbacks(bottomScroll);
        scroll.post(bottomScroll);
    }

    private void scrollToBottomNow() {
        if (scroll == null || chatList == null) {
            return;
        }
        scroll.removeCallbacks(bottomScrollEnd);
        int target = Math.max(0, chatList.getHeight() - scroll.getHeight() + scroll.getPaddingBottom());
        if (target <= scroll.getScrollY() + dip(2)) {
            scrollingToBottom = false;
            updateBottom(false);
            return;
        }
        scrollingToBottom = true;
        setJumpVisible(false, true);
        if (canAnimate() && !suppressScrollMotion) {
            scroll.smoothScrollTo(0, target);
            scroll.postDelayed(bottomScrollEnd, 320);
        } else {
            scroll.fullScroll(View.FOCUS_DOWN);
            scrollingToBottom = false;
            updateBottom(false);
        }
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
    public void onBackPressed() {
        if (closingConnectorPage != null) return;
        // The browser walks its own history before the back key closes the page.
        if (overlayPages[PAGE_BROWSER] != null
                && overlayPages[PAGE_BROWSER].getVisibility() == View.VISIBLE
                && browserView != null && browserView.canGoBack()) {
            browserView.goBack();
            return;
        }
        for (View page : overlayPages) {
            if (page != null && page.getVisibility() == View.VISIBLE) {
                showPage(page == overlayPages[6] ? 2 : -1);
                return;
            }
        }
        if (drawerScrim != null && drawerScrim.getVisibility() == View.VISIBLE) {
            openDrawer(false);
            return;
        }
        super.onBackPressed();
    }

    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("pendingSkillName", pendingSkillName);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingUpdateInstall == null) {
            String pending = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString("pending_update_apk", "");
            if (!pending.isEmpty()) pendingUpdateInstall = new File(pending);
        }
        if (pendingUpdateInstall != null && pendingUpdateInstall.isFile()
                && (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls())) {
            File apk = pendingUpdateInstall;
            pendingUpdateInstall = null;
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove("pending_update_apk").apply();
            try {
                UpdateManager.install(this, apk);
            } catch (Exception error) {
                Toast.makeText(this, "Could not open the APK installer: " + pythonMessage(error), Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // The conversation is archived when the app goes to the background (item 44); a turn
        // saved mid-flight carries the interrupted flag, which a finished turn clears.
        if (boot != null) {
            final PyObject pyBoot = boot;
            new Thread(() -> {
                try {
                    pyBoot.callAttr("history_autosave");
                } catch (Exception ignored) {
                }
            }, "history-autosave").start();
        }
    }

    @Override
    protected void onDestroy() {
        if (githubDeviceFlow != null) {
            githubDeviceFlow.close(false); // leave the server-side grant retryable after rotation
        }
        readAloud.close();
        stopHomeMotion();
        ticker.removeCallbacks(subagentTick);
        terminalTicker.removeCallbacks(terminalTick);
        terminalEpoch++;
        terminalPolling = false;
        if (pulseAnim != null) {
            pulseAnim.cancel();
            pulseAnim = null;
        }
        for (PermissionCard card : permissionCards.values()) {
            card.dispose();
        }
        if (browserBridge != null) {
            browserBridge.close();
            browserBridge = null;
        }
        if (agentCursor != null) {
            agentCursor.dispose();
            agentCursor = null;
        }
        browserAgentBusy = false;
        if (browserView != null) { // a WebView outliving its window would leak the activity
            try {
                browserView.stopLoading();
                browserView.destroy();
            } catch (Throwable ignored) {
            }
            browserView = null;
        }
        Sounds.release(); // the pool must not outlive the Activity: a recreate builds a fresh one
        super.onDestroy();
        addDialog = null;
        if (isFinishing()) { // a real exit, not a rotation: the session will not clean up after itself
            try {
                markerFile().delete();
            } catch (Throwable ignored) {
            }
        }
    }

    // --- Attachments (photos, camera, files) ----------------------------------------------------
    //
    // Photos are downscaled to 1568px on the long side and re-encoded as JPEG ~85: the
    // re-encode is what strips EXIF, location included. Files are copied into
    // <workspace>/attachments/, small UTF-8 text goes inline in the message, the rest is
    // named to the agent so it can read it with the terminal. Contents of attachments never
    // reach the crash report: only that an attachment of a size was sent.

    private static final int REQ_PHOTO = 7002;
    private static final int REQ_CAMERA = 7003;
    private static final int REQ_FILE = 7004;
    private static final int MAX_ATTACH = 5;
    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 20L * 1024 * 1024;

    /** One pending attachment: a photo (downscaled, EXIF-free) or a file in the workspace. */
    private static class Att {
        String name;
        String path;     // absolute path in the workspace (null when the copy failed)
        String dataUrl;  // photo: data:image/jpeg;base64,...
        String inline;   // small text file: its content, sent inside the message
        boolean image;
        Bitmap thumb;
        long size;
    }

    private HorizontalScrollView attachScroll;
    private LinearLayout attachChips;
    private final ArrayList<Att> pending = new ArrayList<>();
    private static final ArrayList<Att> sentAttachments = new ArrayList<>(); // cards under the echo
    private static String pendingEcho; // what the echo shows when the message carries markers
    private static String turnBefore;  // the workspace listing taken when the turn began
    private File cameraTemp;
    private String workspaceDir; // the session workspace, asked from Python once

    private void attachMenu() {
        if (sessionEnded) {
            chatNote("The session has ended. Close and reopen the app to start a new one.");
            return;
        }
        if (!getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("attach_privacy", false)) {
            Dialogs.newBuilder(this)
                    .setTitle("Attachments")
                    .setMessage("What you attach is sent to the model provider with your message: "
                            + "photos and file contents leave the device. Nothing is reported to the crash log.")
                    .setPositiveButton("Got it", (d, w) -> {
                        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                .putBoolean("attach_privacy", true).apply();
                        attachMenuReal();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        attachMenuReal();
    }

    private void attachMenuReal() {
        PopupMenu menu = new PopupMenu(this, findViewById(R.id.attach));
        menu.getMenu().add("Photo");
        menu.getMenu().add("Camera");
        menu.getMenu().add("File");
        menu.setOnMenuItemClickListener(item -> {
            String what = item.getTitle().toString();
            if (what.equals("Photo")) {
                pickPhoto();
            } else if (what.equals("Camera")) {
                shootPhoto();
            } else {
                pickFile();
            }
            return true;
        });
        menu.show();
    }

    private void pickPhoto() {
        try {
            Intent intent;
            if (Build.VERSION.SDK_INT >= 33) {
                intent = new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES);
                intent.setType("image/*");
            } else {
                intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.setType("image/*");
                intent.addCategory(Intent.CATEGORY_OPENABLE);
            }
            startActivityForResult(intent, REQ_PHOTO);
        } catch (Exception e) {
            chatNote("The photo picker could not open: " + e.getMessage());
        }
    }

    private void shootPhoto() {
        try {
            File out = new File(getCacheDir(), "camera-" + System.currentTimeMillis() + ".jpg");
            android.net.Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", out);
            Intent intent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri);
            cameraTemp = out;
            startActivityForResult(intent, REQ_CAMERA);
        } catch (Exception e) {
            cameraTemp = null;
            chatNote("The camera could not open: " + e.getMessage());
        }
    }

    private void pickFile() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_FILE);
        } catch (Exception e) {
            chatNote("The file picker could not open: " + e.getMessage());
        }
    }

    private InputStream openSource(Object source) throws Exception {
        if (source instanceof File) {
            return new FileInputStream((File) source);
        }
        return getContentResolver().openInputStream((android.net.Uri) source);
    }

    private static void closeStream(InputStream in) {
        try {
            if (in != null) {
                in.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** A photo arrives: downscale to 1568px, honour EXIF rotation, re-encode as JPEG ~85
     * (the re-encode strips EXIF and location), keep a copy in the workspace attachments. */
    private void addImage(Object source, String displayName) {
        if (pending.size() >= MAX_ATTACH) {
            chatNote("At most 5 attachments per message.");
            return;
        }
        InputStream in = null;
        try {
            in = openSource(source);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, bounds);
            closeStream(in);
            if (bounds.outWidth <= 0) {
                chatNote("That could not be read as an image.");
                return;
            }
            int rotation = 0;
            try {
                in = openSource(source);
                rotation = exifRotation(in);
            } catch (Throwable ignored) {
            } finally {
                closeStream(in);
            }
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1568) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            in = openSource(source);
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            if (bmp == null) {
                chatNote("That could not be read as an image.");
                return;
            }
            double scale = Math.min(1.0, 1568.0 / Math.max(bmp.getWidth(), bmp.getHeight()));
            if (scale < 1.0) {
                bmp = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(bmp.getWidth() * (float) scale)),
                        Math.max(1, Math.round(bmp.getHeight() * (float) scale)), true);
            }
            if (rotation != 0) {
                android.graphics.Matrix matrix = new android.graphics.Matrix();
                matrix.postRotate(rotation);
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), matrix, true);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, bytes);
            byte[] data = bytes.toByteArray();
            Att att = new Att();
            att.image = true;
            att.name = displayName == null || displayName.isEmpty() ? "photo.jpg" : displayName;
            att.dataUrl = "data:image/jpeg;base64," + android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP);
            att.size = data.length;
            double chipScale = Math.min(1.0, 96.0 / Math.max(bmp.getWidth(), bmp.getHeight()));
            att.thumb = chipScale < 1.0
                    ? Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(bmp.getWidth() * (float) chipScale)),
                            Math.max(1, Math.round(bmp.getHeight() * (float) chipScale)), true)
                    : bmp; // a small chip bitmap; the full screen view re-decodes the file
            try {
                File out = new File(attachmentsDir(), stamp() + "-" + sanitize(att.name));
                try (FileOutputStream fout = new FileOutputStream(out)) {
                    fout.write(data);
                }
                att.path = out.getAbsolutePath();
            } catch (Exception ignored) { // the image still goes inline when the copy fails
            }
            addAtt(att);
            renderAttachChips();
        } catch (Exception e) {
            chatNote("The image could not be attached: " + e.getMessage());
        } finally {
            closeStream(in);
        }
    }

    private static int exifRotation(InputStream in) throws Exception {
        android.media.ExifInterface exif = new android.media.ExifInterface(in);
        int orientation = exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
        if (orientation == 6) {
            return 90;
        }
        if (orientation == 3) {
            return 180;
        }
        if (orientation == 8) {
            return 270;
        }
        return 0;
    }

    /** A file arrives: copied into <workspace>/attachments/; small UTF-8 text goes inline. */
    private void addFileAtt(android.net.Uri uri) {
        try {
            String name = queryName(uri);
            if (name == null || name.isEmpty()) {
                name = "file";
            }
            long size = querySize(uri);
            if (size > MAX_FILE_BYTES) {
                chatNote("That file is " + human(size) + "; the limit is 10 MB per file.");
                return;
            }
            if (pendingSize() + size > MAX_TOTAL_BYTES) {
                chatNote("Attachments would reach " + human(pendingSize() + size) + "; the limit is 20 MB in total.");
                return;
            }
            if (pending.size() >= MAX_ATTACH) {
                chatNote("At most 5 attachments per message.");
                return;
            }
            File out = new File(attachmentsDir(), stamp() + "-" + sanitize(name));
            try (InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream fout = new FileOutputStream(out)) {
                byte[] buffer = new byte[8192];
                int n;
                while (in != null && (n = in.read(buffer)) > 0) {
                    fout.write(buffer, 0, n);
                }
            }
            Att att = new Att();
            att.name = name;
            att.path = out.getAbsolutePath();
            att.size = out.length();
            if (att.size <= 20 * 1024 && looksText(out)) {
                try {
                    att.inline = new String(java.nio.file.Files.readAllBytes(out.toPath()),
                            java.nio.charset.StandardCharsets.UTF_8);
                } catch (Throwable ignored) {
                }
            }
            addAtt(att);
            renderAttachChips();
        } catch (Exception e) {
            chatNote("The file could not be attached: " + e.getMessage());
        }
    }

    /** The chip goes on; a photo also asks Python whether the model accepts images at all. */
    private void addAtt(Att att) {
        pending.add(att);
        if (att.image) {
            runBg(() -> {
                String verdict;
                try {
                    verdict = boot.callAttr("model_accepts_images").toString();
                } catch (Exception e) {
                    verdict = "unknown: " + pythonMessage(e);
                }
                if (verdict.equals("no")) {
                    runUi(() -> {
                        pending.remove(att);
                        renderAttachChips();
                        chatNote("This model doesn't accept images; pick a vision model with /model.");
                    });
                } else if (verdict.startsWith("unknown")) {
                    final String note = verdict;
                    runUi(() -> chatNote("Image support could not be checked (" + note
                            .replaceFirst("unknown: ?", "") + "); sending it anyway."));
                }
            });
        }
    }

    private long pendingSize() {
        long total = 0;
        for (Att att : pending) {
            total += att.size;
        }
        return total;
    }

    private File attachmentsDir() {
        if (workspaceDir == null) {
            try {
                workspaceDir = boot.callAttr("workspace_path").toString();
            } catch (Exception e) {
                workspaceDir = getFilesDir().getAbsolutePath();
            }
        }
        File dir = new File(workspaceDir, "attachments");
        if (!dir.isDirectory()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static String stamp() {
        return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS", java.util.Locale.US)
                .format(new java.util.Date());
    }

    private static String sanitize(String name) {
        String clean = name.replaceAll("[^A-Za-z0-9._ -]", "_").trim();
        return clean.isEmpty() ? "file" : clean;
    }

    private static String human(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0);
        }
        return (bytes + 1023) / 1024 + " KB";
    }

    private String queryName(android.net.Uri uri) {
        try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null) {
                int column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (column >= 0 && cursor.moveToFirst()) {
                    return cursor.getString(column);
                }
            }
        } catch (Throwable ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? null : last.substring(last.lastIndexOf('/') + 1);
    }

    private long querySize(android.net.Uri uri) {
        try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null) {
                int column = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (column >= 0 && cursor.moveToFirst() && !cursor.isNull(column)) {
                    return cursor.getLong(column);
                }
            }
        } catch (Throwable ignored) {
        }
        return Long.MAX_VALUE; // unknown size counts as too big, until the copy tells the truth
    }

    private static boolean looksText(File file) {
        try (InputStream in = new FileInputStream(file)) {
            byte[] head = new byte[512];
            int n = in.read(head);
            if (n <= 0) {
                return true;
            }
            for (int i = 0; i < n; i++) {
                if (head[i] == 0) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** The chips above the input, rebuilt: thumbnail for photos, name and size for files. */
    private void renderAttachChips() {
        if (attachChips == null) {
            return;
        }
        attachChips.removeAllViews();
        attachScroll.setVisibility(pending.isEmpty() ? View.GONE : View.VISIBLE);
        for (Att att : pending) {
            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dip(8), dip(4), dip(8), dip(4));
            GradientDrawable shape = Glass.surface(this, 16);
            chip.setBackground(shape);
            chip.setElevation(dip(1));
            if (att.image && att.thumb != null) {
                ImageView thumb = new ImageView(this);
                thumb.setImageBitmap(att.thumb);
                thumb.setMaxHeight(dip(40));
                thumb.setAdjustViewBounds(true);
                thumb.setOnClickListener(v -> {
                    Bitmap full = att.path == null ? att.thumb : decodeSampled(new File(att.path), 1568);
                    viewFullScreen(full != null ? full : att.thumb);
                });
                chip.addView(thumb, new LinearLayout.LayoutParams(dip(40), dip(40)));
            } else {
                TextView tag = monoText(10, MUTED_COLOR());
                tag.setText(att.image ? "IMG" : "TXT");
                chip.addView(tag);
            }
            TextView label = monoText(11, TEXT_COLOR());
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            label.setMaxWidth(dip(140));
            label.setText(att.name + " " + human(att.size));
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            labelParams.setMargins(dip(6), 0, dip(6), 0);
            chip.addView(label, labelParams);
            TextView remove = monoText(12, MUTED_COLOR());
            remove.setText("X");
            remove.setPadding(dip(10), dip(4), dip(10), dip(4)); // 48dp-class tap target with the padding
            remove.setOnClickListener(v -> {
                pending.remove(att);
                renderAttachChips();
            });
            chip.addView(remove);
            attachChips.addView(chip, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void clearAttachments() {
        pending.clear();
        synchronized (sentAttachments) {
            sentAttachments.clear();
        }
        pendingEcho = null;
        renderAttachChips();
    }

    /** A message with attachments went out: each becomes a card under its echo. */
    private void appendSentAttachment(Att att) {
        if (att == null) {
            return;
        }
        org.json.JSONObject payload = new org.json.JSONObject();
        try {
            payload.put("p", att.path == null ? att.name : att.path);
            payload.put("s", att.size);
            payload.put("d", false);
        } catch (Exception ignored) {
        }
        append(payload.toString(), K_FILE, null, null, null);
    }

    private void viewFullScreen(Bitmap bmp) {
        try {
            android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            ImageView image = new ImageView(this);
            image.setImageBitmap(bmp);
            image.setAdjustViewBounds(true);
            dialog.setContentView(image);
            image.setOnClickListener(v -> dialog.dismiss());
            dialog.show();
        } catch (Throwable ignored) {
        }
    }

    // --- Files the agent made during a turn ------------------------------------------------------

    /** The workspace listing, taken on the calling thread (a walk of a small tree). */
    private String workspaceSnapshot() {
        try {
            return boot.callAttr("workspace_files").toString();
        } catch (Exception e) {
            return "[]";
        }
    }

    /** What a turn changed: new or changed files become cards under the status line. */
    private void showFileChanges(String before, String after) {
        if (before == null || after == null) {
            return;
        }
        try {
            org.json.JSONObject was = new org.json.JSONObject(); // path -> "size:mtime"
            org.json.JSONArray beforeList = new org.json.JSONArray(before);
            for (int i = 0; i < beforeList.length(); i++) {
                org.json.JSONObject file = beforeList.getJSONObject(i);
                was.put(file.getString("path"), file.getLong("size") + ":" + file.getDouble("mtime"));
            }
            ArrayList<org.json.JSONObject> changed = new ArrayList<>();
            ArrayList<String> deleted = new ArrayList<>();
            org.json.JSONArray afterList = new org.json.JSONArray(after);
            for (int i = 0; i < afterList.length(); i++) {
                org.json.JSONObject file = afterList.getJSONObject(i);
                String path = file.getString("path");
                String mark = file.getLong("size") + ":" + file.getDouble("mtime");
                if (!was.has(path)) {
                    changed.add(file);
                } else if (!was.getString(path).equals(mark)) {
                    changed.add(file);
                    was.remove(path);
                } else {
                    was.remove(path);
                }
            }
            java.util.Iterator<String> keys = was.keys();
            while (keys.hasNext()) {
                deleted.add(keys.next());
            }
            if (changed.isEmpty() && deleted.isEmpty()) {
                return;
            }
            int shown = 0;
            for (org.json.JSONObject file : changed) {
                if (shown >= 10) {
                    append("and " + (changed.size() + deleted.size() - shown) + " more file(s) changed",
                            K_NOTE, null, null, null);
                    return;
                }
                append(filePayload(file, false), K_FILE, null, null, null);
                shown++;
            }
            for (String path : deleted) {
                if (shown >= 10) {
                    append("and more file(s) were removed", K_NOTE, null, null, null);
                    return;
                }
                org.json.JSONObject ghost = new org.json.JSONObject();
                ghost.put("path", path);
                append(filePayload(ghost, true), K_FILE, null, null, null);
                shown++;
            }
        } catch (Exception ignored) { // a diff that cannot be read must never break the chat
        }
    }

    private static String filePayload(org.json.JSONObject file, boolean deleted) {
        org.json.JSONObject payload = new org.json.JSONObject();
        try {
            payload.put("p", file.optString("path"));
            payload.put("s", file.optLong("size"));
            payload.put("d", deleted);
        } catch (Exception ignored) {
        }
        return payload.toString();
    }

    /** One file card: thumbnail or text preview, name and size, Open, Share, Save to Downloads. */
    /** When the agent generated an image, show a thumbnail in its tool card and open it on tap. */
    private void attachGeneratedPreview(TextView target, String output) {
        File generated = null;
        for (String line : (output == null ? "" : output).split("\\n")) {
            if (line.startsWith("Image file: ")) {
                try {
                    File candidate = new File(line.substring("Image file: ".length()).trim()).getCanonicalFile();
                    String path = candidate.getPath();
                    if (path.contains(File.separator + "generated_images" + File.separator)
                            && path.matches("(?i).*\\.(png|jpe?g|webp)$") && candidate.isFile()) {
                        generated = candidate;
                    }
                } catch (Exception ignored) {
                }
                break;
            }
        }
        if (generated == null) {
            target.setCompoundDrawables(null, null, null, null);
            target.setOnClickListener(null);
            return;
        }
        final File imageFile = generated;
        Bitmap thumbnail = decodeSampled(imageFile, dip(240));
        if (thumbnail == null) {
            return;
        }
        android.graphics.drawable.BitmapDrawable drawable =
                new android.graphics.drawable.BitmapDrawable(getResources(), thumbnail);
        float ratio = Math.min(1f, (getResources().getDisplayMetrics().widthPixels - dip(56))
                / (float) Math.max(1, thumbnail.getWidth()));
        drawable.setBounds(0, 0, Math.round(thumbnail.getWidth() * ratio),
                Math.round(thumbnail.getHeight() * ratio));
        target.setCompoundDrawablePadding(dip(8));
        target.setCompoundDrawables(null, drawable, null, null);
        target.setContentDescription("Generated image preview. Tap to open full size.");
        target.setOnClickListener(v -> viewFullScreen(decodeSampled(imageFile, 1568)));
    }

    private LinearLayout fileCardView(String payload) {
        if (workspaceDir == null) { // replayed cards after a rotation, before any attach: ask once
            try {
                workspaceDir = boot.callAttr("workspace_path").toString();
            } catch (Exception ignored) {
            }
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBackdrop());
        card.setElevation(dip(2));
        card.setPadding(dip(8), dip(3), dip(8), dip(4)); // compact, like the tool cards
        try {
            org.json.JSONObject json = new org.json.JSONObject(payload);
            String path = json.optString("p", "");
            boolean deleted = json.optBoolean("d", false);
            long size = json.optLong("s", 0);
            String name = path.isEmpty() ? "file" : path.substring(path.lastIndexOf('/') + 1);
            File file;
            if (path.isEmpty()) {
                file = null;
            } else if (path.startsWith("/")) { // a sent attachment carries its absolute path
                file = new File(path);
            } else {
                file = workspaceDir == null ? null : new File(workspaceDir, path);
            }

            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setMinimumHeight(dip(38));
            TextView tag = monoText(10, OK_COLOR());
            tag.setText(name.matches("(?i).*\\.(png|jpe?g|gif|webp)") ? "IMG" : "FILE");
            TextView title = monoText(12, TEXT_COLOR());
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            title.setText(name + (deleted ? "" : "  " + human(size)));
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleParams.setMargins(dip(8), 0, dip(4), 0);
            head.addView(tag);
            head.addView(title, titleParams);
            card.addView(head);

            if (deleted) {
                TextView gone = monoText(11, MUTED_COLOR());
                gone.setText("file no longer exists");
                card.addView(gone, margins(0, dip(4), 0, 0));
                return card;
            }
            if (file == null || !file.isFile()) {
                TextView gone = monoText(11, MUTED_COLOR());
                gone.setText("not in the workspace anymore");
                card.addView(gone, margins(0, dip(4), 0, 0));
                return card;
            }
            boolean secret = fileLooksSecret(file);
            if (name.matches("(?i).*\\.(png|jpe?g|gif|webp)")) {
                Bitmap thumb = decodeSampled(file, dip(120));
                if (thumb != null) {
                    ImageView image = new ImageView(this);
                    image.setImageBitmap(thumb);
                    image.setAdjustViewBounds(true);
                    image.setMaxHeight(dip(120));
                    image.setOnClickListener(v -> viewFullScreen(decodeSampled(file, 1568)));
                    card.addView(image, margins(0, dip(6), 0, 0));
                }
            } else if (!secret && size <= 8192 && looksText(file)) {
                String preview = previewOf(file);
                if (!preview.isEmpty()) {
                    TextView text = monoText(11, MUTED_COLOR());
                    text.setText(preview);
                    card.addView(text, margins(0, dip(6), 0, 0));
                }
            }
            if (secret) {
                TextView warn = monoText(11, WARN_COLOR());
                warn.setText("May contain a key: preview hidden");
                card.addView(warn, margins(0, dip(4), 0, 0));
            }
            // Open, Share, Save as three small icon buttons in the header row.
            String mime = mimeOf(name);
            android.net.Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", file);
            ImageView open = headerIcon(R.drawable.ic_arrow_out, "Open " + name);
            open.setOnClickListener(v -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(uri, mime);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(intent);
                } catch (Exception e) {
                    chatNote("Nothing on this phone opens " + mime + " files.");
                }
            });
            ImageView share = headerIcon(R.drawable.ic_send, "Share " + name);
            share.setOnClickListener(v -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_SEND);
                    intent.setType(mime);
                    intent.putExtra(Intent.EXTRA_STREAM, uri);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(intent, "Share " + name));
                } catch (Exception e) {
                    chatNote("Sharing failed: " + e.getMessage());
                }
            });
            ImageView save = headerIcon(R.drawable.ic_arrow_down, "Save " + name + " to Downloads");
            save.setOnClickListener(v -> saveToDownloads(file, mime));
            head.addView(open);
            head.addView(share);
            head.addView(save);
            open.setVisibility(View.VISIBLE); // headerIcon starts GONE (tool cards applyAll);
            share.setVisibility(View.VISIBLE); // file cards are static views: show them here
            save.setVisibility(View.VISIBLE);
        } catch (Exception ignored) { // a card that cannot render must never break the chat
        }
        return card;
    }

    private static LinearLayout.LayoutParams margins(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(left, top, right, bottom);
        return params;
    }

    private static String mimeOf(String name) {
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.US);
        String mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        return mime == null ? "application/octet-stream" : mime;
    }

    private static final java.util.regex.Pattern SECRET_PATTERN = java.util.regex.Pattern.compile(
            "(sk-[A-Za-z0-9_-]{8,})|(?i)(api[_-]?key|token|secret|password)\\s*[:=]\\s*[A-Za-z0-9._~+/=-]{8,}");

    private static boolean fileLooksSecret(File file) {
        try (InputStream in = new FileInputStream(file)) {
            byte[] head = new byte[4096];
            int n = in.read(head);
            String text = new String(head, 0, Math.max(0, n), java.nio.charset.StandardCharsets.UTF_8);
            return SECRET_PATTERN.matcher(text).find();
        } catch (Exception e) {
            return false;
        }
    }

    private static String previewOf(File file) {
        try {
            String text = new String(java.nio.file.Files.readAllBytes(file.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            text = text.replace("\t", "    ");
            if (text.length() > 400) {
                text = text.substring(0, 400) + "…";
            }
            return text;
        } catch (Exception e) {
            return "";
        }
    }

    private Bitmap decodeSampled(File file, int targetPixels) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0) {
                return null;
            }
            int sample = 1;
            while (bounds.outWidth * bounds.outHeight / (sample * sample) > targetPixels * targetPixels) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void saveToDownloads(File file, String mime) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues values = new android.content.ContentValues();
                values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.getName());
                values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime);
                android.net.Uri target = getContentResolver().insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                try (InputStream in = new FileInputStream(file);
                     OutputStream out = getContentResolver().openOutputStream(target)) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) > 0) {
                        out.write(buffer, 0, n);
                    }
                }
            } else {
                File downloads = android.os.Environment
                        .getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
                File out = new File(downloads, file.getName());
                try (InputStream in = new FileInputStream(file); FileOutputStream fout = new FileOutputStream(out)) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) > 0) {
                        fout.write(buffer, 0, n);
                    }
                }
            }
            Toast.makeText(this, file.getName() + " saved to Downloads", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            chatNote("Could not save to Downloads: " + e.getMessage());
        }
    }

    // --- Terminal page ----------------------------------------------------------------------------
    //
    // An Alpine shell session beside the chat, using TerminalEngine's proot backend.
    // The transcript and command state live in Python (a0lite_android/term_ui.py); this
    // side polls it while the page is open (or a command runs) and paints the entries.

    private void setupTerminal() {
        terminalCwd = findViewById(R.id.terminal_cwd);
        terminalPrompt = findViewById(R.id.terminal_prompt);
        terminalOutput = findViewById(R.id.terminal_output);
        terminalScroll = findViewById(R.id.terminal_scroll);
        terminalInput = findViewById(R.id.terminal_input);
        terminalSend = findViewById(R.id.terminal_send);
        if (terminalSend != null) {
            terminalSend.setOnClickListener(v -> terminalSubmit());
        }
        if (terminalInput != null) {
            terminalInput.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE
                        || actionId == EditorInfo.IME_ACTION_GO
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN && !event.isShiftPressed())) {
                    terminalSubmit();
                    return true;
                }
                return false;
            });
            terminalInput.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                public void onTextChanged(CharSequence s, int a, int b, int c) {
                    paintTerminalSend();
                }

                public void afterTextChanged(Editable s) {
                }
            });
        }
        View clear = findViewById(R.id.terminal_clear);
        if (clear != null) {
            clear.setOnClickListener(v -> terminalClear());
        }
        View reset = findViewById(R.id.terminal_reset);
        if (reset != null) {
            reset.setOnClickListener(v -> terminalReset());
        }
        paintTerminalSend();
    }

    /** The send button is STOP while a command runs and nothing is typed; SEND otherwise.
     * It is the chat's round send button, so the two command lines look alike. */
    private void paintTerminalSend() {
        if (terminalSend == null) {
            return;
        }
        boolean hasText = terminalInput != null && !terminalInput.getText().toString().trim().isEmpty();
        boolean stop = terminalRunning && !hasText;
        int state = (stop ? 2 : 0) | (hasText ? 1 : 0) | (terminalRunning ? 4 : 0);
        boolean changed = terminalSendState != state;
        boolean hadState = terminalSendState >= 0;
        terminalSendState = state;
        GradientDrawable circle = Glass.button(this, stop);
        terminalSend.setBackground(circle);
        terminalSend.setElevation(dip(3));
        terminalSend.setImageResource(stop ? R.drawable.ic_stop : R.drawable.ic_send);
        terminalSend.setColorFilter(stop ? ERROR_COLOR() : hasText ? OK_COLOR() : MUTED_COLOR());
        terminalSend.setContentDescription(stop ? "Stop the command"
                : terminalRunning ? "Send this line to the command" : "Run the command");
        if (terminalPrompt != null) {
            terminalPrompt.setText(terminalRunning ? ">" : "$");
            terminalPrompt.setTextColor(terminalRunning ? WARN_COLOR() : OK_COLOR());
        }
        if (hadState && changed) {
            if (canAnimate()) {
                Motion.stateChange(terminalSend);
            } else {
                terminalSend.animate().cancel();
                terminalSend.setAlpha(1f);
                terminalSend.setScaleX(1f);
                terminalSend.setScaleY(1f);
            }
        }
    }

    /** Opens the page: the next poll takes a full snapshot, then it follows the cursor. */
    private void onTerminalShown() {
        terminalNeedSync = true;
        ensureTerminalPolling();
    }

    private void ensureTerminalPolling() {
        if (terminalPolling) {
            return;
        }
        terminalPolling = true;
        scheduleTerminalPoll(0);
    }

    private void scheduleTerminalPoll(long delay) {
        terminalTicker.removeCallbacks(terminalTick);
        terminalTicker.postDelayed(terminalTick, delay);
    }

    private void terminalPoll() {
        if (boot == null || isDestroyed()) {
            terminalPolling = false;
            return;
        }
        final boolean rebuild = terminalNeedSync;
        terminalNeedSync = false;
        final int since = rebuild ? 0 : terminalSeq;
        final int epoch = terminalEpoch;
        runBg(() -> {
            JSONObject result = null;
            try {
                result = new JSONObject(String.valueOf(boot.callAttr("term_poll", since)));
            } catch (Exception ignored) {
            }
            final JSONObject payload = result;
            runUi(() -> {
                if (epoch != terminalEpoch || isDestroyed()) {
                    return;
                }
                if (payload != null) {
                    applyTerminalPoll(payload, rebuild);
                }
                boolean visible = overlayPages[PAGE_TERMINAL] != null
                        && overlayPages[PAGE_TERMINAL].getVisibility() == View.VISIBLE;
                if (terminalRunning || visible) {
                    scheduleTerminalPoll(terminalRunning ? 150 : 500);
                } else {
                    terminalPolling = false;
                    terminalNeedSync = true; // reopening the page takes a fresh snapshot
                }
            });
        });
    }

    private void applyTerminalPoll(JSONObject payload, boolean rebuild) {
        if (rebuild) {
            terminalSpans.clear();
            terminalSeq = 0;
        }
        boolean wasBottom = rebuild || terminalAtBottom();
        boolean added = false;
        JSONArray entries = payload.optJSONArray("entries");
        if (entries != null) {
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry == null) {
                    continue;
                }
                if (!rebuild && entry.optInt("i", 0) <= terminalSeq) {
                    continue;
                }
                appendTerminalEntry(entry.optString("k"), entry.optString("t"));
                added = true;
            }
        }
        if (payload.has("seq")) {
            terminalSeq = Math.max(terminalSeq, payload.optInt("seq", terminalSeq));
        }
        terminalRunning = payload.optBoolean("running", terminalRunning);
        setTerminalCwd(payload.optString("cwd", ""));
        paintTerminalSend();
        if (rebuild || added) {
            refreshTerminalOutput(wasBottom);
        }
    }

    /** Appends one transcript entry to the painted buffer in its kind's colour. */
    private void appendTerminalEntry(String kind, String text) {
        int color;
        String lead;
        switch (kind == null ? "" : kind) {
            case "cmd":
                color = OK_COLOR();
                lead = "$ ";
                break;
            case "in":
                color = MUTED_COLOR();
                lead = "> ";
                break;
            case "err":
                color = ERROR_COLOR();
                lead = "";
                break;
            case "note":
                color = MUTED_COLOR();
                lead = "";
                break;
            default:
                color = TEXT_COLOR();
                lead = "";
                break;
        }
        int start = terminalSpans.length();
        terminalSpans.append(lead).append(text == null ? "" : text);
        if (terminalSpans.length() == start || terminalSpans.charAt(terminalSpans.length() - 1) != '\n') {
            terminalSpans.append('\n');
        }
        terminalSpans.setSpan(new ForegroundColorSpan(color), start, terminalSpans.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** Pushes the painted buffer to the view, trimmed to its bound, scrolled if asked. */
    private void refreshTerminalOutput(boolean toBottom) {
        if (terminalOutput == null) {
            return;
        }
        if (terminalSpans.length() > TERMINAL_MAX_CHARS) {
            int cut = terminalSpans.length() - TERMINAL_MAX_CHARS;
            while (cut < terminalSpans.length() && terminalSpans.charAt(cut) != '\n') {
                cut++;
            }
            terminalSpans.delete(0, Math.min(cut + 1, terminalSpans.length()));
        }
        terminalOutput.setText(terminalSpans, TextView.BufferType.SPANNABLE);
        if (toBottom && terminalScroll != null) {
            terminalScroll.post(() -> {
                if (terminalScroll != null) {
                    terminalScroll.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
    }

    private boolean terminalAtBottom() {
        if (terminalScroll == null || terminalOutput == null) {
            return true;
        }
        int limit = terminalScroll.getHeight() - terminalScroll.getPaddingTop() - terminalScroll.getPaddingBottom();
        return limit <= 0 || terminalScroll.getScrollY() + limit >= terminalOutput.getHeight() - dip(32);
    }

    private void setTerminalCwd(String cwd) {
        if (terminalCwd == null) {
            return;
        }
        String shown = cwd == null ? "" : cwd;
        File home = getFilesDir();
        if (home != null && shown.startsWith(home.getAbsolutePath())) {
            shown = "~" + shown.substring(home.getAbsolutePath().length());
        }
        terminalCwd.setText(shown.isEmpty() ? "" : "cwd: " + shown);
        terminalCwd.setContentDescription("Working directory " + shown);
    }

    private void terminalNote(String text) {
        appendTerminalEntry("note", "[" + text + "]");
        refreshTerminalOutput(true);
    }

    /** Run the typed command; while one runs, the same input feeds its stdin. Empty + running stops it. */
    private void terminalSubmit() {
        if (boot == null || terminalInput == null) {
            return;
        }
        String text = terminalInput.getText().toString();
        boolean running = terminalRunning;
        if (text.trim().isEmpty()) {
            if (!text.isEmpty()) {
                terminalInput.setText("");
            }
            if (running) {
                terminalStop();
            }
            return;
        }
        terminalInput.setText("");
        ensureTerminalPolling();
        final int epoch = terminalEpoch;
        if (running) {
            final String line = text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
            runBg(() -> {
                try {
                    boot.callAttr("term_input", line);
                } catch (Exception ignored) {
                }
            });
            scheduleTerminalPoll(150);
            return;
        }
        final String command = text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
        runBg(() -> {
            String error = null;
            try {
                JSONObject result = new JSONObject(String.valueOf(boot.callAttr("term_exec", command)));
                if (!result.optBoolean("ok", true)) {
                    error = result.optString("error", "could not run the command");
                }
            } catch (Exception e) {
                error = pythonMessage(e);
            }
            final String message = error;
            runUi(() -> {
                if (epoch != terminalEpoch || isDestroyed()) {
                    return;
                }
                if (message != null) {
                    terminalNote(message);
                    terminalRunning = false;
                    paintTerminalSend();
                    scheduleTerminalPoll(300);
                    return;
                }
                terminalRunning = true;
                paintTerminalSend();
                scheduleTerminalPoll(80);
            });
        });
        scheduleTerminalPoll(80);
    }

    private void terminalStop() {
        if (boot == null) {
            return;
        }
        ensureTerminalPolling();
        runBg(() -> {
            try {
                boot.callAttr("term_stop");
            } catch (Exception ignored) {
            }
        });
        scheduleTerminalPoll(150);
    }

    private void terminalClear() {
        if (boot == null) {
            return;
        }
        final int epoch = terminalEpoch;
        runBg(() -> {
            int seq = -1;
            try {
                JSONObject result = new JSONObject(String.valueOf(boot.callAttr("term_clear")));
                seq = result.optInt("seq", -1);
            } catch (Exception ignored) {
            }
            final int cleared = seq;
            runUi(() -> {
                if (epoch != terminalEpoch || isDestroyed()) {
                    return;
                }
                terminalSpans.clear();
                if (cleared >= 0) {
                    terminalSeq = Math.max(terminalSeq, cleared);
                }
                refreshTerminalOutput(false);
            });
        });
    }

    private void terminalReset() {
        if (boot == null) {
            return;
        }
        final int epoch = terminalEpoch;
        ensureTerminalPolling();
        runBg(() -> {
            try {
                boot.callAttr("term_reset");
            } catch (Exception ignored) {
            }
            runUi(() -> {
                if (epoch != terminalEpoch || isDestroyed()) {
                    return;
                }
                terminalNeedSync = true; // replay the transcript: it now holds [new session]
                scheduleTerminalPoll(0);
            });
        });
    }

    // --- Browser page -----------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private void setupBrowser() {
        browserUrl = findViewById(R.id.browser_url);
        browserEmpty = findViewById(R.id.browser_empty);
        browserProgress = findViewById(R.id.browser_progress);
        browserView = findViewById(R.id.browser_view);
        agentCursor = findViewById(R.id.agent_cursor);
        browserStop = findViewById(R.id.browser_stop);
        if (browserStop != null) {
            browserStop.setColorFilter(ERROR_COLOR());
            browserStop.setOnClickListener(v -> requestStop());
            browserStop.setVisibility(turnBusy || browserAgentBusy ? View.VISIBLE : View.GONE);
        }
        Glass.hideScrollbars(browserView);
        if (browserUrl != null) {
            browserUrl.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
                        || actionId == EditorInfo.IME_ACTION_SEND
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    browserGo();
                    return true;
                }
                return false;
            });
            browserUrl.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                public void onTextChanged(CharSequence s, int a, int b, int c) {
                    paintBrowserReload(); // the icon turns into Go as soon as the bar differs from the page
                }

                public void afterTextChanged(Editable s) {
                }
            });
        }
        ImageView home = findViewById(R.id.browser_home);
        if (home != null) {
            home.setOnClickListener(v -> browserHome());
        }
        ImageView reload = findViewById(R.id.browser_reload);
        if (reload != null) {
            reload.setOnClickListener(v -> browserReloadOrGo());
        }
        if (browserEmpty != null) {
            browserEmpty.setOnClickListener(v -> focusBrowserBar()); // the empty/error hint is a tap to type
        }
        if (browserView == null) {
            return;
        }
        WebSettings settings = browserView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        // browser_click is a script click, not a finger: without this, videos it opens never start.
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        if (Build.VERSION.SDK_INT >= 33) {
            settings.setAlgorithmicDarkeningAllowed(Theme.isDark(this));
        } else if (Build.VERSION.SDK_INT >= 29) {
            settings.setForceDark(Theme.isDark(this) ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
        }
        browserView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (BrowserUrls.inApp(url)) {
                    return false;
                }
                openExternalUrl(url);
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                BrowserBridge engine = BrowserBridge.active();
                if (engine != null) {
                    engine.pageStarted();
                }
                if (browserEmpty != null) {
                    browserEmpty.setVisibility(View.GONE);
                }
                if (browserProgress != null) {
                    browserProgress.setVisibility(View.VISIBLE);
                    browserProgress.setProgress(0);
                }
                showBrowserUrl(url);
                paintBrowserReload();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (browserProgress != null) {
                    browserProgress.setVisibility(View.INVISIBLE); // invisible, not gone: the bar never jumps
                }
                showBrowserUrl(url);
                BrowserBridge engine = BrowserBridge.active();
                if (engine != null) {
                    engine.pageFinished();
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request == null || !request.isForMainFrame()) {
                    return;
                }
                BrowserBridge engine = BrowserBridge.active();
                if (engine != null) {
                    engine.pageError(String.valueOf(error.getDescription()));
                }
                browserFailed(request.getUrl().toString(), String.valueOf(error.getDescription()));
            }
        });
        browserView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (browserProgress == null) {
                    return;
                }
                if (newProgress >= 100) {
                    browserProgress.setVisibility(View.INVISIBLE);
                } else {
                    browserProgress.setVisibility(View.VISIBLE);
                    browserProgress.setProgress(newProgress);
                }
            }
        });
        // A link to a file the WebView cannot render goes to another app instead of doing nothing.
        browserView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) ->
                openExternalUrl(url));
        browserBridge = new BrowserBridge(this);
    }

    WebView agentWebView() {
        return browserView;
    }

    AgentCursorView agentCursor() {
        return agentCursor;
    }

    boolean agentBrowserVisible() {
        return overlayPages[PAGE_BROWSER] != null
                && overlayPages[PAGE_BROWSER].getVisibility() == View.VISIBLE;
    }

    void agentBrowserBusy(boolean on) {
        browserAgentBusy = on;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applySendMode();
        } else {
            runOnUiThread(this::applySendMode);
        }
    }

    /** BrowserBridge's open op shows the page and waits for onPageFinished. */
    void agentOpenBrowser(String url) {
        if (browserView == null) {
            throw new IllegalStateException("the browser is not available");
        }
        browserUrl.setText(url);
        browserUrl.clearFocus();
        hideKeyboard(browserUrl);
        showPage(PAGE_BROWSER);
        if (browserEmpty != null) {
            browserEmpty.setVisibility(View.GONE);
        }
        browserView.loadUrl(url);
    }

    /** Opens the page; nothing to reset, the WebView keeps whatever it last showed. */
    private void onBrowserShown() {
        if (browserView != null && browserView.getUrl() == null && browserEmpty != null) {
            browserEmpty.setText("Search or type a URL");
            browserEmpty.setVisibility(View.VISIBLE);
        }
        paintBrowserPage();
        paintBrowserReload();
    }

    /**
     * The browser is edge to edge with a flat, opaque bar. Background and controls are painted
     * together on every open, so light controls can never sit on an unpainted white window.
     */
    private void paintBrowserPage() {
        android.view.ViewGroup page = findViewById(R.id.page_browser);
        if (page == null) {
            return;
        }
        page.setPadding(0, 0, 0, 0);
        page.setBackgroundColor(BG0());
        View bar = page.getChildAt(0);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setClipToOutline(false);
        bar.setElevation(0);
        ImageView back = findViewById(R.id.back_browser);
        if (back != null) {
            back.setColorFilter(TEXT_COLOR());
        }
        if (browserUrl != null) {
            browserUrl.setTextColor(TEXT_COLOR());
            browserUrl.setHintTextColor(MUTED_COLOR());
            browserUrl.setBackground(searchWell());
            browserUrl.setPadding(dip(Theme.SPACE_M), 0, dip(Theme.SPACE_M), 0);
        }
    }

    /** Focuses the address bar and raises the keyboard (the empty/error hint was tapped). */
    private void focusBrowserBar() {
        if (browserUrl == null) {
            return;
        }
        browserUrl.requestFocus();
        browserUrl.setSelection(browserUrl.getText().length());
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(browserUrl, InputMethodManager.SHOW_IMPLICIT);
            }
        } catch (Throwable ignored) {
        }
    }

    /** The header icon: a Go chevron in the accent while the bar holds an address the page is
     * not showing, the reload arrow otherwise; dimmed when there is nothing to reload. */
    private void paintBrowserReload() {
        ImageView reload = findViewById(R.id.browser_reload);
        if (reload == null) {
            return;
        }
        String typed = browserUrl == null ? "" : BrowserUrls.resolve(browserUrl.getText().toString());
        String current = browserView == null || browserView.getUrl() == null ? "" : browserView.getUrl();
        boolean go = !typed.isEmpty() && !typed.equals(current);
        reload.setImageResource(go ? R.drawable.ic_chevron_right : R.drawable.ic_refresh);
        reload.setColorFilter(go ? OK_COLOR() : TEXT_COLOR());
        reload.setAlpha(go || !current.isEmpty() ? 1f : 0.35f);
        reload.setContentDescription(go ? "Go to the typed address" : "Reload the page");
    }

    /** General web links use the existing Browser page; other schemes keep their external handoff. */
    private void openInAppBrowser(String url) {
        if (browserView == null || browserUrl == null || !BrowserUrls.inApp(url)) {
            openExternalUrl(url);
            return;
        }
        browserUrl.setText(url);
        showPage(PAGE_BROWSER);
        browserGo();
    }

    /** Loads what the address bar says: a URL when it looks like one, a search otherwise. */
    private void browserGo() {
        if (browserUrl == null || browserView == null) {
            return;
        }
        String url = BrowserUrls.resolve(browserUrl.getText().toString());
        if (url.isEmpty()) {
            return;
        }
        if (!BrowserUrls.inApp(url)) {
            openExternalUrl(url);
            return;
        }
        browserUrl.setText(url);
        browserUrl.clearFocus();
        hideKeyboard(browserUrl);
        if (browserEmpty != null) {
            browserEmpty.setVisibility(View.GONE);
        }
        browserView.loadUrl(url);
    }

    /** Back to the search page, whatever the browser was showing. */
    private void browserHome() {
        if (browserView == null || browserUrl == null) {
            return;
        }
        browserUrl.setText(BROWSER_HOME);
        browserUrl.clearFocus();
        hideKeyboard(browserUrl);
        if (browserEmpty != null) {
            browserEmpty.setVisibility(View.GONE);
        }
        browserView.loadUrl(BROWSER_HOME);
    }

    /** With the setting on, a new message starts from the search page, not the last site. */
    private void homeForNewTurn() {
        if (!getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_BROWSER_HOME, false)
                || browserView == null) {
            return;
        }
        String current = browserView.getUrl();
        if (current != null && !"about:blank".equals(current) && !BROWSER_HOME.equals(current)) {
            browserHome();
        }
    }

    /** The reload button: reloads the current page, or loads a different address typed in the bar. */
    private void browserReloadOrGo() {
        if (browserView == null) {
            return;
        }
        String typed = browserUrl == null ? "" : BrowserUrls.resolve(browserUrl.getText().toString());
        String current = browserView.getUrl() == null ? "" : browserView.getUrl();
        if (!typed.isEmpty() && !typed.equals(current)) {
            browserGo();
            return;
        }
        if (current.isEmpty()) {
            return;
        }
        browserView.reload();
    }

    private void showBrowserUrl(String url) {
        if (browserUrl != null && "about:blank".equals(url) && !browserUrl.hasFocus()) {
            browserUrl.setText(""); // show the hint, not an internal address
            return;
        }
        if (browserUrl == null || url == null || url.isEmpty() || browserUrl.hasFocus()) {
            paintBrowserReload();
            return; // the user is editing: never overwrite the bar under their cursor
        }
        if (!url.equals(browserUrl.getText().toString())) {
            browserUrl.setText(url);
        }
        paintBrowserReload();
    }

    private void browserFailed(String url, String description) {
        if (browserProgress != null) {
            browserProgress.setVisibility(View.INVISIBLE);
        }
        if (browserEmpty == null) {
            return;
        }
        String host = "";
        try {
            host = android.net.Uri.parse(url).getHost();
        } catch (Throwable ignored) {
        }
        if (host == null || host.isEmpty()) {
            host = url;
        }
        String why = description == null || description.isEmpty() || "null".equals(description)
                ? "" : "\n" + description;
        browserEmpty.setText("Could not load " + host + why);
        browserEmpty.setVisibility(View.VISIBLE);
        paintBrowserReload();
    }

    /** Hands a URL the page cannot show to another app; schemes no browser should open are refused. */
    private void openExternalUrl(String url) {
        if (url == null) {
            return;
        }
        String scheme = BrowserUrls.scheme(url);
        if (scheme.isEmpty() || "javascript".equals(scheme) || "file".equals(scheme)
                || "content".equals(scheme) || "data".equals(scheme) || "about".equals(scheme)) {
            return;
        }
        try {
            Intent intent;
            if ("intent".equals(scheme)) {
                intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                intent.setSelector(null);
                intent.setComponent(null);
                intent.setPackage(null);
                // A web page may not lend this app's URI permissions (its FileProvider) to
                // whatever app answers: the launch flags of the URI are kept minus the grants.
                intent.setFlags(intent.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
                intent.addCategory(Intent.CATEGORY_BROWSABLE);
                if (getPackageManager().resolveActivity(intent, 0) == null) {
                    Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show();
                    return;
                }
            } else {
                intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
            }
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show();
        }
    }

    private void hideKeyboard(View view) {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && view != null) {
                imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }
}
