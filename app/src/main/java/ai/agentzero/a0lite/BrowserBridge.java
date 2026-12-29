package ai.agentzero.a0lite;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.webkit.WebView;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single-flight, fail-closed bridge between Python workers and the browser WebView.
 * Public methods block their calling worker, never the session loop or Android UI thread.
 */
public final class BrowserBridge {
    private static volatile BrowserBridge active;
    private static final int MAX_ELEMENTS = 200;
    private static final long FRAME_SETTLE_MS = 100L;
    private static final long TIMEOUT_MS = 25_000;
    private static final long OPEN_TIMEOUT_MS = 40_000;
    private static final long TAP_HOLD_MS = 70;
    private static final long SETTLE_MS = 500;
    private static final long KEY_SETTLE_MS = 300;
    private static final long DRAG_MIN_MS = 50;
    private static final long DRAG_MAX_MS = 5_000;
    private static final long HOLD_MAX_MS = 5_000;
    private static final long IDLE_HIDE_MS = 30_000;
    private static final float ASPECT_TOLERANCE = 0.01f;

    /** Named keys the model may press; anything else must be one printable character. */
    private static final Map<String, Integer> KEY_CODES = new HashMap<>();

    static {
        KEY_CODES.put("enter", KeyEvent.KEYCODE_ENTER);
        KEY_CODES.put("tab", KeyEvent.KEYCODE_TAB);
        KEY_CODES.put("escape", KeyEvent.KEYCODE_ESCAPE);
        KEY_CODES.put("backspace", KeyEvent.KEYCODE_DEL);
        KEY_CODES.put("delete", KeyEvent.KEYCODE_FORWARD_DEL);
        KEY_CODES.put("space", KeyEvent.KEYCODE_SPACE);
        KEY_CODES.put("arrowup", KeyEvent.KEYCODE_DPAD_UP);
        KEY_CODES.put("arrowdown", KeyEvent.KEYCODE_DPAD_DOWN);
        KEY_CODES.put("arrowleft", KeyEvent.KEYCODE_DPAD_LEFT);
        KEY_CODES.put("arrowright", KeyEvent.KEYCODE_DPAD_RIGHT);
        KEY_CODES.put("home", KeyEvent.KEYCODE_MOVE_HOME);
        KEY_CODES.put("end", KeyEvent.KEYCODE_MOVE_END);
        KEY_CODES.put("pageup", KeyEvent.KEYCODE_PAGE_UP);
        KEY_CODES.put("pagedown", KeyEvent.KEYCODE_PAGE_DOWN);
        KEY_CODES.put("shift", KeyEvent.KEYCODE_SHIFT_LEFT);
        KEY_CODES.put("control", KeyEvent.KEYCODE_CTRL_LEFT);
        KEY_CODES.put("alt", KeyEvent.KEYCODE_ALT_LEFT);
        KEY_CODES.put("meta", KeyEvent.KEYCODE_META_LEFT);
        for (int i = 1; i <= 12; i++) {
            KEY_CODES.put("f" + i, KeyEvent.KEYCODE_F1 + (i - 1));
        }
    }

    private final MainActivity activity;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy = new AtomicBoolean();
    private final AtomicReference<Op> current = new AtomicReference<>();
    private volatile boolean closed;
    private volatile int generation;
    private volatile long cancelEpoch; // bumped by cancelAll(): an op registering meanwhile ends itself
    private volatile Op pendingOpen;
    private volatile ShotMeta lastShot; // the last successful screenshot, for coordinate actions
    // REQ B task lifecycle: a task runs from the first browser op until turn end, Stop,
    // leaving the browser page, or close. The cursor stays visible for the whole task.
    private volatile boolean taskActive;
    private volatile boolean turnRunning; // a model turn owns the task end: no idle-hide mid-turn

    /**
     * Idle safety net for DETACHED tasks (DEBUG tool_invoke runs no model turn, so
     * turnDone never fires there; also covers a crashed turn). Armed after each op
     * completes when no turn is running; any new op cancels it. Never hides mid-turn
     * or while an op is in flight.
     */
    private final Runnable idleHide;

    BrowserBridge(MainActivity activity) {
        this.activity = activity;
        this.idleHide = () -> {
            if (closed || !taskActive || turnRunning || current.get() != null) {
                return;
            }
            taskActive = false;
            AgentCursorView cursor = activity.agentCursor();
            if (cursor != null) {
                cursor.hide();
            }
        };
        active = this;
    }

    public static BrowserBridge active() {
        return active;
    }

    public static String unavailable() {
        return error("the browser is not ready");
    }

    private static String error(String message) {
        try {
            return new JSONObject().put("ok", false)
                    .put("error", message == null || message.isEmpty() ? "browser operation failed" : message)
                    .toString();
        } catch (Exception ignored) {
            return "{\"ok\":false,\"error\":\"browser operation failed\"}";
        }
    }

    private static String reason(Throwable error) {
        String message = error == null ? "" : error.getMessage();
        if (message == null || message.isEmpty()) {
            message = error == null ? "browser operation failed" : error.getClass().getSimpleName();
        }
        return message.length() > 300 ? message.substring(0, 300) : message;
    }

    private final class Op {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean done = new AtomicBoolean();
        volatile Object payload;
        volatile Runnable onCancel; // gesture cleanup: runs on the UI thread when the op fails early

        void finish(Object value) {
            if (done.compareAndSet(false, true)) {
                payload = value;
                latch.countDown();
            }
        }

        void fail(String message) {
            if (done.compareAndSet(false, true)) {
                payload = error(message);
                Runnable hook = onCancel;
                if (hook != null) {
                    runUi(hook); // release a held pointer/key before the worker returns
                }
                latch.countDown();
            }
        }
    }

    private interface UiTask {
        void run(Op op) throws Exception;
    }

    private interface Mapper {
        String map(Object payload) throws Exception;
    }

    /** A captured frame with the page and view size it came from; the mapper runs on the worker. */
    private static final class Shot {
        final Bitmap bitmap;
        final String url;
        final String title;
        final int viewW;
        final int viewH;
        final int generation;

        Shot(Bitmap bitmap, String url, String title, int viewW, int viewH, int generation) {
            this.bitmap = bitmap;
            this.url = url;
            this.title = title;
            this.viewW = viewW;
            this.viewH = viewH;
            this.generation = generation;
        }
    }

    /** The last screenshot's final scaled dims plus the view size and page at capture time. */
    private static final class ShotMeta {
        final int shotW;
        final int shotH;
        final int viewW;
        final int viewH;
        final int generation;
        final String url;

        ShotMeta(int shotW, int shotH, int viewW, int viewH, int generation, String url) {
            this.shotW = shotW;
            this.shotH = shotH;
            this.viewW = viewW;
            this.viewH = viewH;
            this.generation = generation;
            this.url = url;
        }
    }

    private interface JsonTask {
        void run(JSONObject data) throws Exception;
    }

    private void runUi(Runnable task) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            activity.runOnUiThread(task);
        }
    }

    private WebView webView() {
        WebView view = activity.agentWebView();
        if (closed || view == null || activity.isDestroyed()) {
            throw new IllegalStateException("the browser is not available");
        }
        return view;
    }

    private String operation(long timeoutMs, UiTask task, Mapper mapper) {
        if (closed) {
            return unavailable();
        }
        final long epoch = cancelEpoch;
        final Op op = new Op();
        if (!busy.compareAndSet(false, true)) {
            return error("browser busy");
        }
        current.set(op);
        try {
            if (cancelEpoch != epoch) { // Stop landed between the epoch read and the registration
                return error("browser operation cancelled");
            }
            runUi(() -> {
                if (op.done.get()) {
                    return;
                }
                taskActive = true; // the first browser action of a task starts it; later ones keep it
                ui.removeCallbacks(idleHide); // a new action cancels the idle safety net
                activity.agentBrowserBusy(true);
                try {
                    task.run(op);
                } catch (Throwable error) {
                    op.fail(reason(error));
                }
            });
            if (!op.latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                op.fail("browser operation timed out");
                stopUi(op);
            }
            Object payload = op.payload;
            if (payload == null) {
                return error("browser operation was cancelled");
            }
            return mapper.map(payload);
        } catch (InterruptedException interrupted) {
            op.fail("browser operation was interrupted");
            stopUi(op);
            Thread.currentThread().interrupt();
            return error("browser operation was interrupted");
        } catch (Throwable error) {
            return error(reason(error));
        } finally {
            current.compareAndSet(op, null);
            if (pendingOpen == op) {
                pendingOpen = null;
            }
            busy.set(false);
            runUi(() -> {
                if (current.get() == null) {
                    activity.agentBrowserBusy(false);
                    // REQ B: no hide-after-each-action. The cursor persists for the whole
                    // task; only a detached task (no model turn) arms the idle safety net.
                    if (taskActive && !turnRunning && !closed) {
                        ui.removeCallbacks(idleHide);
                        ui.postDelayed(idleHide, IDLE_HIDE_MS);
                    }
                }
            });
        }
    }

    private static String textResult(Object payload) {
        return String.valueOf(payload);
    }

    private void stopUi(Op op) {
        runUi(() -> {
            Op live = current.get();
            if (live != null && live != op) {
                return;
            }
            taskActive = false; // a stopped/timed-out op ends the task; the next op restarts it
            ui.removeCallbacks(idleHide);
            try {
                WebView view = activity.agentWebView();
                if (view != null) {
                    view.stopLoading();
                }
            } catch (Throwable ignored) {
            }
            AgentCursorView cursor = activity.agentCursor();
            if (cursor != null) {
                cursor.hideImmediate();
            }
            activity.agentBrowserBusy(false);
        });
    }

    /** Stop and turn-end entry point; safe from any thread. */
    public void cancelAll() {
        cancelEpoch++;
        taskActive = false;
        ui.removeCallbacks(idleHide);
        Op op = current.get();
        if (op != null) {
            op.fail("browser operation cancelled");
            stopUi(op);
        } else {
            runUi(() -> {
                finishTask(true);
                activity.agentBrowserBusy(false);
            });
        }
    }

    public void turnDone() {
        runUi(() -> finishTask(false));
    }

    /** Task end from the UI: leaving the browser page hides the cursor and forgets the task. */
    public void endTask() {
        runUi(() -> finishTask(false));
    }

    /**
     * MainActivity's turn-busy hook. A running model turn owns the task end (the idle
     * safety net must not hide the cursor during a slow model round); turn end hides.
     */
    void turnBusy(boolean on) {
        turnRunning = on;
        if (on) {
            ui.removeCallbacks(idleHide);
        } else {
            turnDone();
        }
    }

    /** Shared task end: clear the task, cancel the idle net, hide (fade or immediate). UI thread. */
    private void finishTask(boolean immediate) {
        taskActive = false;
        ui.removeCallbacks(idleHide);
        AgentCursorView cursor = activity.agentCursor();
        if (cursor != null) {
            if (immediate) {
                cursor.hideImmediate();
            } else {
                cursor.hide();
            }
        }
    }

    void close() {
        if (closed) {
            return;
        }
        closed = true;
        taskActive = false;
        ui.removeCallbacks(idleHide);
        cancelAll();
        if (active == this) {
            active = null;
        }
    }

    /** Main-frame navigation invalidates every ref from the previous document. */
    void pageStarted() {
        generation++;
        AgentCursorView cursor = activity.agentCursor();
        if (cursor != null) {
            // REQ B: navigation keeps the cursor at its last position for the whole task;
            // only the stale action label is cleared. The next action glides from here.
            cursor.setLabel("");
        }
    }

    void pageFinished() {
        final Op op = pendingOpen;
        if (op == null || op.done.get()) {
            return;
        }
        pendingOpen = null;
        basicMetadata(op, null);
    }

    void pageError(String message) {
        Op op = pendingOpen;
        if (op != null) {
            pendingOpen = null;
            op.fail(message);
        }
    }

    private static String unwrap(String raw) throws Exception {
        if (raw == null || "null".equals(raw)) {
            throw new IllegalStateException("page returned no result");
        }
        Object value = new JSONTokener(raw).nextValue();
        return value instanceof String ? (String) value : raw;
    }

    private void evaluate(final Op op, String script, final JsonTask callback) {
        try {
            webView().evaluateJavascript(script, raw -> {
                if (op.done.get()) {
                    return;
                }
                try {
                    JSONObject data = new JSONObject(unwrap(raw));
                    if (!data.optBoolean("ok", false)) {
                        op.fail(data.optString("error", "page operation failed"));
                        return;
                    }
                    callback.run(data);
                } catch (Throwable error) {
                    op.fail(reason(error));
                }
            });
        } catch (Throwable error) {
            op.fail(reason(error));
        }
    }

    private void basicMetadata(final Op op, final JsonTask after) {
        String script = "(function(){try{return JSON.stringify({ok:true,url:location.href,"
                + "title:document.title||'',generation:" + generation + "});}"
                + "catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
        evaluate(op, script, data -> {
            if (after != null) {
                after.run(data);
            } else {
                op.finish(data.toString());
            }
        });
    }

    public String open(String rawUrl) {
        final String url = BrowserUrls.resolve(rawUrl);
        String scheme = BrowserUrls.scheme(url);
        if (!("http".equals(scheme) || "https".equals(scheme))) {
            return error("only http:// and https:// pages may be opened by browser_open");
        }
        return operation(OPEN_TIMEOUT_MS, op -> {
            generation++;
            pendingOpen = op;
            activity.agentOpenBrowser(url);
        }, BrowserBridge::textResult);
    }

    private static String elementHelpers() {
        // Browsers drop ASCII tab/newline anywhere in a URL and C0 controls or space at its
        // ends before reading the scheme, so "java\tscript:" is a javascript: URL. Resolve
        // anchors through the parsed .href property and clean every other attribute the
        // same way before the javascript: test; Python repeats the check on its side.
        return "function a0Href(el){var raw=el.getAttribute('href')||'';"
                + "var href=raw.replace(/[\\t\\n\\r]/g,'').replace(/^[\\x00-\\x20]+|[\\x00-\\x20]+$/g,'');"
                + "if(el.tagName.toLowerCase()==='a'&&el.href){href=el.href;}return href;}"
                + "function a0Text(el){var aria=el.getAttribute('aria-label')||'';"
                + "var linked=el.labels&&el.labels.length?el.labels[0].innerText:'';"
                + "var own=el.innerText||el.textContent||'';"
                + "return (aria||linked||own||el.getAttribute('placeholder')||"
                + "el.getAttribute('title')||el.getAttribute('name')||'').replace(/\\s+/g,' ')"
                + ".replace(/^\\s+|\\s+$/g,'').slice(0,120);}"
                + "function a0Rect(el){var r=el.getBoundingClientRect();var v=window.visualViewport;"
                + "return {rect:{left:r.left,top:r.top,width:r.width,height:r.height,"
                + "cx:r.left+r.width/2,cy:r.top+r.height/2},viewport:{offsetLeft:v?v.offsetLeft:0,"
                + "offsetTop:v?v.offsetTop:0,scale:v?v.scale:1}};}"
                + "function a0Meta(el,ref){var tag=el.tagName.toLowerCase();"
                + "var type=(el.getAttribute('type')||(tag==='button'?'submit':tag==='input'?'text':'')).toLowerCase();"
                + "var role=el.getAttribute('role')||'';var href=a0Href(el);"
                + "var text=a0Text(el);var p=a0Rect(el);"
                + "return {ref:ref,tag:tag,type:type,role:role,text:text,label:text,href:href,"
                + "sensitive:type==='password'||type==='submit'||type==='image'||/^javascript:/i.test(href),"
                + "rect:p.rect,viewport:p.viewport};}";
    }

    private static String readScript(int expected, int cap) {
        return "(function(){try{" + elementHelpers()
                + "var refs=window.__a0Refs=[null];var out=[];var truncated=false;"
                + "var nodes=document.querySelectorAll('a[href],button,input,select,textarea,"
                + "[role=button],[role=link],[role=checkbox],[role=tab],[onclick],[contenteditable]');"
                + "for(var n=0;n<nodes.length;n++){var el=nodes[n];var r=el.getBoundingClientRect();"
                + "var s=getComputedStyle(el);var type=(el.getAttribute('type')||'').toLowerCase();"
                + "if(type==='hidden'||el.disabled||el.getAttribute('aria-disabled')==='true'||"
                + "s.display==='none'||s.visibility==='hidden'||s.visibility==='collapse'||"
                + "r.width<=0||r.height<=0){continue;}"
                + "if(out.length>=" + MAX_ELEMENTS + "){truncated=true;break;}"
                + "refs.push(el);var index=refs.length-1;var ref='g" + expected + ":e'+index;"
                + "out.push(a0Meta(el,ref));}"
                + "var whole=document.body&&document.body.innerText?document.body.innerText:'';"
                + "var textTruncated=whole.length>" + cap + ";var text=whole.slice(0," + cap + ");"
                + "return JSON.stringify({ok:true,url:location.href,title:document.title||'',"
                + "generation:" + expected + ",text:text,text_truncated:textTruncated,elements:out,"
                + "elements_truncated:truncated});}catch(e){"
                + "return JSON.stringify({ok:false,error:String(e)});}})()";
    }

    public String read(int maxChars) {
        final int cap = Math.max(200, Math.min(maxChars, 20_000));
        return operation(TIMEOUT_MS, op -> {
            final int expected = generation;
            evaluate(op, readScript(expected, cap), data -> {
                if (generation != expected) {
                    op.fail("stale element ref (page changed); call browser_read again");
                    return;
                }
                op.finish(data.toString());
            });
        }, BrowserBridge::textResult);
    }

    private static int[] refParts(String ref) {
        if (ref == null || !ref.matches("g[1-9][0-9]*:e[1-9][0-9]*")) {
            throw new IllegalArgumentException("invalid element ref; call browser_read again");
        }
        String[] parts = ref.substring(1).split(":e");
        return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    private static String locateScript(int expected, int index) {
        return "(function(){try{" + elementHelpers()
                + "var refs=window.__a0Refs;var el=refs&&refs[" + index + "];"
                + "if(!el||!el.isConnected){return JSON.stringify({ok:false,"
                + "error:'stale element ref (page changed); call browser_read again'});}"
                + "el.scrollIntoView({block:'center',inline:'center',behavior:'instant'});"
                + "var meta=a0Meta(el,'g" + expected + ":e" + index + "');meta.ok=true;"
                + "meta.url=location.href;meta.title=document.title||'';meta.generation=" + expected + ";"
                + "return JSON.stringify(meta);}catch(e){"
                + "return JSON.stringify({ok:false,error:String(e)});}})()";
    }

    private static String clickScript(int index) {
        return "(function(){try{var refs=window.__a0Refs;var el=refs&&refs[" + index + "];"
                + "if(!el||!el.isConnected){return JSON.stringify({ok:false,"
                + "error:'stale element ref (page changed); call browser_read again'});}"
                + "el.click();return JSON.stringify({ok:true,url:location.href,"
                + "title:document.title||''});}catch(e){"
                + "return JSON.stringify({ok:false,error:String(e)});}})()";
    }

    private float[] point(WebView view, JSONObject data) throws Exception {
        JSONObject rect = data.getJSONObject("rect");
        JSONObject viewport = data.optJSONObject("viewport");
        return BrowserCoords.viewPoint(
                (float) rect.getDouble("cx"), (float) rect.getDouble("cy"),
                viewport == null ? 0f : (float) viewport.optDouble("offsetLeft"),
                viewport == null ? 0f : (float) viewport.optDouble("offsetTop"),
                view.getScale(), view.getLeft(), view.getTop());
    }

    public String click(String ref) {
        final int[] parts;
        try {
            parts = refParts(ref);
        } catch (Exception error) {
            return error(reason(error));
        }
        return operation(TIMEOUT_MS, op -> {
            final WebView view = webView();
            reveal(op, parts[1], () -> evaluate(op, locateScript(parts[0], parts[1]), data -> {
                if (generation != parts[0]) {
                    op.fail("stale element ref (page changed); call browser_read again");
                    return;
                }
                float[] point = point(view, data);
                AgentCursorView cursor = activity.agentBrowserVisible() ? activity.agentCursor() : null;
                long delay = 0;
                if (cursor != null) {
                    cursor.showAt(point[0], point[1], "Clicking");
                    delay = cursor.transitionDuration();
                }
                ui.postDelayed(() -> {
                    if (op.done.get()) {
                        return;
                    }
                    if (cursor != null) {
                        cursor.ripple();
                    }
                    evaluate(op, clickScript(parts[1]), result -> {
                        // A DOM click returns before navigation. Settle briefly, then read the
                        // current location so the tool result names the new page when one opened.
                        ui.postDelayed(() -> basicMetadata(op, metadata ->
                                op.finish(metadata.toString())), 700);
                    });
                }, delay);
            }));
        }, BrowserBridge::textResult);
    }

    private static String typeScript(int index, String text, boolean clear, boolean submit) {
        return "(function(){try{var refs=window.__a0Refs;var el=refs&&refs[" + index + "];"
                + "if(!el||!el.isConnected){return JSON.stringify({ok:false,"
                + "error:'stale element ref (page changed); call browser_read again'});}"
                + "var tag=el.tagName.toLowerCase();var type=(el.getAttribute('type')||'text').toLowerCase();"
                + "var editable=el.isContentEditable||tag==='textarea'||tag==='input';"
                + "if(!editable){return JSON.stringify({ok:false,error:'element is not editable'});}"
                + "if(" + submit + "&&!el.form){return JSON.stringify({ok:false,error:'element has no form to submit'});}"
                + "el.focus();var valueText=" + JSONObject.quote(text) + ";"
                + "if(el.isContentEditable){if(" + clear + "){el.textContent='';}"
                + "document.execCommand('insertText',false,valueText);}else{"
                + "var proto=tag==='textarea'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
                + "var desc=Object.getOwnPropertyDescriptor(proto,'value');"
                + "if(!desc||!desc.set){throw new Error('native input setter unavailable');}"
                + "if(type==='password'){if(" + clear + "){desc.set.call(el,'');desc.set.call(el,valueText);}"
                + "else{document.execCommand('insertText',false,valueText);}}"
                + "else{desc.set.call(el,(" + clear + "?'':el.value)+valueText);}}"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                + "if(" + submit + "){if(el.form.requestSubmit){el.form.requestSubmit();}else{el.form.submit();}}"
                + "return JSON.stringify({ok:true,url:location.href,title:document.title||''});}"
                + "catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
    }

    public String type(String ref, String text, boolean clear, boolean submit) {
        final int[] parts;
        try {
            parts = refParts(ref);
        } catch (Exception error) {
            return error(reason(error));
        }
        final String safeText = text == null ? "" : text;
        return operation(TIMEOUT_MS, op -> {
            final WebView view = webView();
            reveal(op, parts[1], () -> evaluate(op, locateScript(parts[0], parts[1]), data -> {
                if (generation != parts[0]) {
                    op.fail("stale element ref (page changed); call browser_read again");
                    return;
                }
                float[] point = point(view, data);
                AgentCursorView cursor = activity.agentBrowserVisible() ? activity.agentCursor() : null;
                long delay = 0;
                if (cursor != null) {
                    cursor.showAt(point[0], point[1], "Typing");
                    delay = cursor.transitionDuration();
                }
                ui.postDelayed(() -> {
                    if (op.done.get()) {
                        return;
                    }
                    evaluate(op, typeScript(parts[1], safeText, clear, submit), result -> {
                        result.put("generation", generation);
                        op.finish(result.toString());
                    });
                }, delay);
            }));
        }, BrowserBridge::textResult);
    }

    private static String scrollScript(String direction, int amount, int expected, int index) {
        String target = index > 0
                ? "var refs=window.__a0Refs;var el=refs&&refs[" + index + "];"
                  + "if(!el||!el.isConnected){return JSON.stringify({ok:false,"
                  + "error:'stale element ref (page changed); call browser_read again'});}"
                  + "el.scrollIntoView({block:'center',inline:'center',behavior:'instant'});"
                : "";
        String motion = switch (direction) {
            case "up" -> "window.scrollBy(0,-" + amount + ");";
            case "down" -> "window.scrollBy(0," + amount + ");";
            case "top" -> "window.scrollTo(0,0);";
            default -> "window.scrollTo(0,document.documentElement.scrollHeight);";
        };
        return "(function(){try{" + target + (index > 0 ? "" : motion)
                + "return JSON.stringify({ok:true,url:location.href,title:document.title||'',"
                + "generation:" + expected + ",scroll_x:window.scrollX,scroll_y:window.scrollY});}"
                + "catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
    }

    public String scroll(String direction, int amount, String ref) {
        if (!("up".equals(direction) || "down".equals(direction)
                || "top".equals(direction) || "bottom".equals(direction))) {
            return error("invalid scroll direction");
        }
        int index = 0;
        int expected = generation;
        if (ref != null && !ref.isEmpty()) {
            try {
                int[] parts = refParts(ref);
                expected = parts[0];
                index = parts[1];
            } catch (Exception error) {
                return error(reason(error));
            }
        }
        final int at = index;
        final int gen = expected;
        final int px = Math.max(1, Math.min(amount, 10_000));
        return operation(TIMEOUT_MS, op -> {
            AgentCursorView cursor = activity.agentBrowserVisible() ? activity.agentCursor() : null;
            if (cursor != null && at == 0 && Motion.enabled(activity)) {
                glideScroll(op, cursor, direction, px, gen);
                return;
            }
            evaluate(op, scrollScript(direction, px, gen, at), data -> {
                if (generation != gen) {
                    op.fail("stale element ref (page changed); call browser_read again");
                    return;
                }
                op.finish(data.toString());
            });
        }, BrowserBridge::textResult);
    }

    /** An off-screen element scrolls into view smoothly while the user watches. */
    private void reveal(final Op op, int index, final Runnable then) throws Exception {
        if (!activity.agentBrowserVisible() || !Motion.enabled(activity)) {
            then.run();
            return;
        }
        String script = "(function(){try{var el=window.__a0Refs&&window.__a0Refs[" + index + "];"
                + "if(!el||!el.isConnected){return JSON.stringify({ok:true,moved:false});}"
                + "var r=el.getBoundingClientRect();"
                + "var off=r.top<0||r.bottom>window.innerHeight||r.left<0||r.right>window.innerWidth;"
                + "if(off){el.scrollIntoView({block:'center',inline:'center',behavior:'smooth'});}"
                + "return JSON.stringify({ok:true,moved:off});}"
                + "catch(e){return JSON.stringify({ok:true,moved:false});}})()";
        evaluate(op, script, data -> ui.postDelayed(() -> {
            if (!op.done.get()) {
                then.run();
            }
        }, data.optBoolean("moved") ? 700 : 0));
    }

    /** The cursor swipes like a finger while the page eases to its new position. */
    private void glideScroll(final Op op, final AgentCursorView cursor, final String direction,
            int px, final int gen) throws Exception {
        final WebView view = webView();
        final boolean forward = "down".equals(direction) || "bottom".equals(direction);
        final float x = view.getLeft() + view.getWidth() * 0.62f;
        final float from = view.getTop() + view.getHeight() * (forward ? 0.68f : 0.36f);
        final float to = view.getTop() + view.getHeight() * (forward ? 0.36f : 0.68f);
        final int duration = Math.max(450, Math.min(1100, 400 + px / 2));
        cursor.showAt(x, from, "Scrolling");
        ui.postDelayed(() -> {
            if (op.done.get()) {
                return;
            }
            android.animation.ValueAnimator swipe = android.animation.ValueAnimator.ofFloat(from, to);
            swipe.setDuration(duration);
            swipe.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            swipe.addUpdateListener(a -> {
                if (!op.done.get()) {
                    cursor.trackTo(x, (Float) a.getAnimatedValue());
                }
            });
            op.onCancel = swipe::cancel;
            swipe.start();
            String target = switch (direction) {
                case "up" -> "s-" + px;
                case "down" -> "s+" + px;
                case "top" -> "0";
                default -> "max";
            };
            String script = "(function(){try{var s=window.scrollY;"
                    + "var max=Math.max(0,document.documentElement.scrollHeight-window.innerHeight);"
                    + "var t=Math.max(0,Math.min(max," + target + "));var start=null;"
                    + "function step(now){if(start===null){start=now;}"
                    + "var p=Math.min(1,(now-start)/" + duration + ");"
                    + "var e=p<0.5?4*p*p*p:1-Math.pow(2-2*p,3)/2;"
                    + "window.scrollTo({top:s+(t-s)*e,behavior:'instant'});"
                    + "if(p<1){requestAnimationFrame(step);}}"
                    + "requestAnimationFrame(step);return JSON.stringify({ok:true});}"
                    + "catch(err){return JSON.stringify({ok:false,error:String(err)});}})()";
            try {
                evaluate(op, script, started -> ui.postDelayed(() -> {
                    if (op.done.get()) {
                        return;
                    }
                    String after = "(function(){return JSON.stringify({ok:true,url:location.href,"
                            + "title:document.title||'',generation:" + gen + ","
                            + "scroll_x:window.scrollX,scroll_y:window.scrollY});})()";
                    evaluate(op, after, data -> {
                        if (generation != gen) {
                            op.fail("stale element ref (page changed); call browser_read again");
                            return;
                        }
                        op.finish(data.toString());
                    });
                }, duration + 200));
            } catch (Exception error) {
                op.fail(reason(error));
            }
        }, cursor.transitionDuration());
    }

    public String back() {
        return operation(TIMEOUT_MS, op -> {
            final WebView view = webView();
            if (!view.canGoBack()) {
                op.fail("browser has no back history");
                return;
            }
            view.goBack();
            ui.postDelayed(() -> basicMetadata(op, data -> {
                data.put("can_go_back", view.canGoBack());
                op.finish(data.toString());
            }), 700);
        }, BrowserBridge::textResult);
    }

    private static boolean blank(Bitmap bitmap) {
        int[] xs = {0, bitmap.getWidth() / 4, bitmap.getWidth() / 2,
                bitmap.getWidth() * 3 / 4, Math.max(0, bitmap.getWidth() - 1)};
        int[] ys = {0, bitmap.getHeight() / 4, bitmap.getHeight() / 2,
                bitmap.getHeight() * 3 / 4, Math.max(0, bitmap.getHeight() - 1)};
        int first = bitmap.getPixel(0, 0);
        for (int x : xs) {
            for (int y : ys) {
                if (bitmap.getPixel(x, y) != first) {
                    return false;
                }
            }
        }
        return true;
    }

    private void pixelCopy(final Op op, final Shot shot) {
        AgentCursorView cursor = activity.agentCursor();
        try {
            WebView view = webView();
            if (cursor != null) {
                cursor.hideImmediate(); // the window copy would include the overlay: hide for capture
            }
            int[] location = new int[2];
            view.getLocationInWindow(location);
            Rect rect = new Rect(location[0], location[1],
                    location[0] + view.getWidth(), location[1] + view.getHeight());
            // Wait for a cursor-free frame: an immediate copy still holds the previous one.
            ui.postDelayed(() -> {
            try {
            if (op.done.get() || closed) {
                if (cursor != null && taskActive && !closed) {
                    cursor.resumeAfterShot();
                }
                return;
            }
            PixelCopy.request(activity.getWindow(), rect, shot.bitmap, result -> {
                // REQ B: restore the cursor after capture (success OR failure) while the
                // task is still active; the old code hid it forever and broke persistence.
                if (cursor != null && taskActive && !closed) {
                    cursor.resumeAfterShot();
                }
                if (result == PixelCopy.SUCCESS) {
                    op.finish(shot);
                } else if (!blank(shot.bitmap)) {
                    op.finish(shot); // keep the view.draw() frame (e.g. app in background)
                } else {
                    op.fail("screenshot capture failed: PixelCopy " + result);
                }
            }, ui);
            } catch (Throwable error) {
                if (cursor != null && taskActive && !closed) {
                    cursor.resumeAfterShot();
                }
                op.fail(reason(error));
            }
            }, FRAME_SETTLE_MS);
        } catch (Throwable error) {
            if (cursor != null && taskActive && !closed) {
                cursor.resumeAfterShot(); // the request itself failed: still restore
            }
            op.fail(reason(error));
        }
    }

    private String saveScreenshot(Object payload) {
        if (!(payload instanceof Shot)) {
            return textResult(payload);
        }
        Shot shot = (Shot) payload;
        Bitmap source = shot.bitmap;
        Bitmap scaled = null;
        FileOutputStream output = null;
        try {
            int width = source.getWidth();
            int height = source.getHeight();
            float factor = Math.min(1f, 1280f / Math.max(width, height));
            scaled = factor < 1f
                    ? Bitmap.createScaledBitmap(source, Math.max(1, Math.round(width * factor)),
                    Math.max(1, Math.round(height * factor)), true) : source;
            File root = new File(activity.getFilesDir(), "workspace");
            File folder = new File(root, "browser_screenshots");
            if (!folder.isDirectory() && !folder.mkdirs()) {
                throw new IllegalStateException("cannot create screenshot folder");
            }
            String name = "shot-" + System.currentTimeMillis() + "-"
                    + UUID.randomUUID().toString().substring(0, 8) + ".png";
            File file = new File(folder, name);
            byte[] bytes;
            while (true) {
                java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, buffer)) {
                    throw new IllegalStateException("PNG encoding failed");
                }
                bytes = buffer.toByteArray();
                if (bytes.length <= 1_500_000 || Math.max(scaled.getWidth(), scaled.getHeight()) <= 320) {
                    break;
                }
                Bitmap next = Bitmap.createScaledBitmap(scaled,
                        Math.max(1, scaled.getWidth() * 4 / 5),
                        Math.max(1, scaled.getHeight() * 4 / 5), true);
                if (scaled != source) {
                    scaled.recycle();
                }
                scaled = next;
            }
            output = new FileOutputStream(file);
            output.write(bytes);
            output.getFD().sync();
            lastShot = new ShotMeta(scaled.getWidth(), scaled.getHeight(),
                    shot.viewW, shot.viewH, shot.generation, shot.url);
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("path", file.getAbsolutePath());
            result.put("bytes", bytes.length);
            result.put("width", scaled.getWidth());
            result.put("height", scaled.getHeight());
            result.put("view_width", shot.viewW);
            result.put("view_height", shot.viewH);
            result.put("generation", shot.generation);
            result.put("url", shot.url == null ? "" : shot.url);
            result.put("title", shot.title == null ? "" : shot.title);
            return result.toString();
        } catch (Throwable error) {
            return error(reason(error));
        } finally {
            if (output != null) {
                try {
                    output.close();
                } catch (Exception ignored) {
                }
            }
            if (scaled != source) {
                scaled.recycle();
            }
            source.recycle();
        }
    }

    public String screenshot() {
        return operation(TIMEOUT_MS, op -> {
            WebView view = webView();
            if (view.getWidth() <= 0 || view.getHeight() <= 0) {
                op.fail("browser has no drawable size");
                return;
            }
            final String url = view.getUrl();
            final String title = view.getTitle();
            Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(),
                    Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(bitmap));
            Shot shot = new Shot(bitmap, url, title, view.getWidth(), view.getHeight(), generation);
            // view.draw() can omit GPU-rendered canvas/WebGL while still drawing the DOM
            // around it, so copy the real window whenever the browser is on screen.
            if (blank(bitmap) || (activity.agentBrowserVisible() && view.isShown())) {
                pixelCopy(op, shot);
            } else {
                op.finish(shot);
            }
        }, this::saveScreenshot);
    }

    // --- Coordinate controls: native input in browser_screenshot pixel space -------------------

    /**
     * Page state for the coordinate-action approval policy. Returns types only:
     * whether a password input exists anywhere, and the focused element's tag/type.
     * No input value is ever read.
     */
    public String controlProbe() {
        return operation(TIMEOUT_MS, op -> {
            webView();
            String script = "(function(){try{"
                    + "var pw=!!document.querySelector('input[type=password]');"
                    + "var a=document.activeElement;"
                    + "var tag=a&&a.tagName?a.tagName.toLowerCase():'';"
                    + "var type=a&&a.getAttribute?(a.getAttribute('type')||'').toLowerCase():'';"
                    + "return JSON.stringify({ok:true,url:location.href,title:document.title||'',"
                    + "generation:" + generation + ",password_present:pw,"
                    + "focused_tag:tag,focused_type:type});}"
                    + "catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
            evaluate(op, script, data -> op.finish(data.toString()));
        }, BrowserBridge::textResult);
    }

    /**
     * Fail-closed screenshot-pixel -> view-local mapping. Rejects a missing shot, a
     * stale generation or URL, out-of-bounds coordinates (never clamped), and a view
     * whose aspect drifted more than 1% since capture (keyboard/rotation resize).
     */
    private float[] shotPoint(WebView view, double sx, double sy) {
        ShotMeta meta = lastShot;
        if (meta == null) {
            throw new IllegalStateException(
                    "take browser_screenshot first; coordinates are screenshot pixels");
        }
        if (generation != meta.generation) {
            throw new IllegalStateException(
                    "screenshot is from a previous page; take a new browser_screenshot");
        }
        String url = view.getUrl() == null ? "" : view.getUrl();
        String shotUrl = meta.url == null ? "" : meta.url;
        if (!url.equals(shotUrl)) {
            throw new IllegalStateException(
                    "screenshot is from a different URL; take a new browser_screenshot");
        }
        int viewW = view.getWidth();
        int viewH = view.getHeight();
        if (viewW <= 0 || viewH <= 0) {
            throw new IllegalStateException(
                    "browser has no drawable size; take a new browser_screenshot");
        }
        if (!BrowserCoords.inShotBounds((float) sx, (float) sy, meta.shotW, meta.shotH)) {
            throw new IllegalArgumentException(
                    "coordinates are outside the screenshot; use pixels within "
                            + meta.shotW + " x " + meta.shotH + " from browser_screenshot");
        }
        if (BrowserCoords.aspectDrift(meta.shotW, meta.shotH, viewW, viewH) > ASPECT_TOLERANCE) {
            throw new IllegalStateException(
                    "view resized since the screenshot; take a new browser_screenshot");
        }
        return BrowserCoords.shotToView((float) sx, (float) sy, meta.shotW, meta.shotH, viewW, viewH);
    }

    /** One-pointer event with an explicit tool type; the caller recycles after dispatch. */
    private static MotionEvent motion(long downTime, long eventTime, int action, float x, float y,
                                      int toolType, int source, float pressure) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[1];
        properties[0] = new MotionEvent.PointerProperties();
        properties[0].id = 0;
        properties[0].toolType = toolType;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = pressure;
        coords[0].size = 1f;
        return MotionEvent.obtain(downTime, eventTime, action, 1, properties, coords,
                0, 0, 1f, 1f, 0, 0, source, 0);
    }

    /**
     * A touch gesture on one op: DOWN/UP bookkeeping plus posted steps that all check
     * op.done first. If the op ends early (timeout, Stop, rotation) exactly ONE
     * ACTION_CANCEL is dispatched when DOWN was sent and UP was not: no stuck pointer.
     */
    private final class Gesture {
        final Op op;
        final WebView view;
        final Object token = new Object();
        final long downTime = SystemClock.uptimeMillis();
        final AtomicBoolean aborted = new AtomicBoolean();
        boolean downSent;
        boolean upSent;
        float lastX;
        float lastY;

        Gesture(Op op, WebView view) {
            this.op = op;
            this.view = view;
            op.onCancel = this::abort;
        }

        void post(Runnable step, long delayMs) {
            ui.postAtTime(() -> {
                if (op.done.get()) {
                    abort();
                    return;
                }
                try {
                    step.run();
                } catch (Throwable error) {
                    abort();
                    op.fail(reason(error));
                }
            }, token, SystemClock.uptimeMillis() + Math.max(0L, delayMs));
        }

        void send(int action, float x, float y) {
            lastX = x;
            lastY = y;
            float pressure = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    ? 0f : 1f;
            MotionEvent event = motion(downTime, SystemClock.uptimeMillis(), action, x, y,
                    MotionEvent.TOOL_TYPE_FINGER, InputDevice.SOURCE_TOUCHSCREEN, pressure);
            try {
                view.dispatchTouchEvent(event);
            } finally {
                event.recycle();
            }
            if (action == MotionEvent.ACTION_DOWN) {
                downSent = true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                upSent = true;
            }
        }

        void abort() {
            if (!aborted.compareAndSet(false, true)) {
                return;
            }
            ui.removeCallbacksAndMessages(token);
            if (downSent && !upSent) {
                try {
                    if (!closed && !activity.isDestroyed()) {
                        send(MotionEvent.ACTION_CANCEL, lastX, lastY);
                    }
                } catch (Throwable ignored) {
                    // the WebView is already gone; nothing can receive the cancel
                }
            }
        }
    }

    /** Tap at browser_screenshot pixels: native finger DOWN/UP ~70 ms apart, then settle. */
    public String tapXY(double x, double y) {
        return operation(TIMEOUT_MS, op -> {
            final WebView view = webView();
            float[] point = shotPoint(view, x, y);
            AgentCursorView cursor = activity.agentBrowserVisible() ? activity.agentCursor() : null;
            if (cursor != null) {
                float[] overlay = BrowserCoords.overlayPoint(point[0], point[1],
                        view.getLeft(), view.getTop());
                cursor.showAt(overlay[0], overlay[1], "Clicking");
            }
            final Gesture gesture = new Gesture(op, view);
            gesture.send(MotionEvent.ACTION_DOWN, point[0], point[1]);
            gesture.post(() -> {
                gesture.send(MotionEvent.ACTION_UP, point[0], point[1]);
                if (cursor != null) {
                    cursor.ripple();
                }
                gesture.post(() -> basicMetadata(op, data -> {
                    data.put("x", x);
                    data.put("y", y);
                    op.finish(data.toString());
                }), SETTLE_MS);
            }, TAP_HOLD_MS);
        }, BrowserBridge::textResult);
    }

    /**
     * Hover/move at browser_screenshot pixels: ACTION_HOVER_MOVE + TOOL_TYPE_MOUSE via
     * dispatchGenericMotionEvent (hover is a generic motion event, not a touch action).
     * Documented fallback: if this Chromium build does not handle the hover, dispatch
     * ACTION_MOVE + TOOL_TYPE_MOUSE via dispatchTouchEvent instead.
     */
    public String mouseMove(double x, double y) {
        return operation(TIMEOUT_MS, op -> {
            final WebView view = webView();
            float[] point = shotPoint(view, x, y);
            AgentCursorView cursor = activity.agentBrowserVisible() ? activity.agentCursor() : null;
            if (cursor != null) {
                float[] overlay = BrowserCoords.overlayPoint(point[0], point[1],
                        view.getLeft(), view.getTop());
                cursor.showAt(overlay[0], overlay[1], "Hover");
            }
            long now = SystemClock.uptimeMillis();
            MotionEvent hover = motion(now, now, MotionEvent.ACTION_HOVER_MOVE, point[0], point[1],
                    MotionEvent.TOOL_TYPE_MOUSE, InputDevice.SOURCE_MOUSE, 0f);
            boolean handled;
            try {
                handled = view.dispatchGenericMotionEvent(hover);
            } finally {
                hover.recycle();
            }
            if (!handled) {
                MotionEvent move = motion(now, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE,
                        point[0], point[1], MotionEvent.TOOL_TYPE_MOUSE,
                        InputDevice.SOURCE_TOUCHSCREEN, 0f);
                try {
                    view.dispatchTouchEvent(move);
                } finally {
                    move.recycle();
                }
            }
            ui.postDelayed(() -> {
                if (op.done.get()) {
                    return;
                }
                basicMetadata(op, data -> {
                    data.put("x", x);
                    data.put("y", y);
                    data.put("hover_fallback", !handled);
                    op.finish(data.toString());
                });
            }, KEY_SETTLE_MS);
        }, BrowserBridge::textResult);
    }

    /** Drag between two screenshot-pixel points: DOWN, interpolated MOVE chain, UP. */
    public String drag(double x1, double y1, double x2, double y2, long durationMs) {
        final long duration = Math.max(DRAG_MIN_MS, Math.min(durationMs, DRAG_MAX_MS));
        return operation(TIMEOUT_MS + duration, op -> {
            final WebView view = webView();
            float[] from = shotPoint(view, x1, y1);
            float[] to = shotPoint(view, x2, y2);
            AgentCursorView cursor = activity.agentBrowserVisible() ? activity.agentCursor() : null;
            if (cursor != null) {
                float[] overlay = BrowserCoords.overlayPoint(from[0], from[1],
                        view.getLeft(), view.getTop());
                cursor.showAt(overlay[0], overlay[1], "Dragging");
            }
            final Gesture gesture = new Gesture(op, view);
            gesture.send(MotionEvent.ACTION_DOWN, from[0], from[1]);
            int steps = Math.max(2, Math.min(120, Math.round(duration / 16f)));
            long stepDelay = Math.max(1L, duration / steps);
            for (int i = 1; i <= steps; i++) {
                final float fraction = i / (float) steps;
                final float mx = from[0] + (to[0] - from[0]) * fraction;
                final float my = from[1] + (to[1] - from[1]) * fraction;
                final boolean last = i == steps;
                gesture.post(() -> {
                    gesture.send(last ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE, mx, my);
                    if (cursor != null) {
                        // REQ B: follow the pointer on EVERY move with a direct position set;
                        // re-running showAt here restarted the 300 ms glide and lagged the path.
                        float[] overlay = BrowserCoords.overlayPoint(mx, my,
                                view.getLeft(), view.getTop());
                        cursor.trackTo(overlay[0], overlay[1]);
                    }
                    if (last) {
                        if (cursor != null) {
                            cursor.ripple();
                        }
                        gesture.post(() -> basicMetadata(op, data -> {
                            data.put("x1", x1);
                            data.put("y1", y1);
                            data.put("x2", x2);
                            data.put("y2", y2);
                            data.put("duration_ms", duration);
                            op.finish(data.toString());
                        }), SETTLE_MS);
                    }
                }, stepDelay * i);
            }
        }, BrowserBridge::textResult);
    }

    private static KeyEvent physicalKey(long downTime, long now, int action, KeyEvent key) {
        return new KeyEvent(downTime, now, action, key.getKeyCode(), 0, key.getMetaState(),
                KeyCharacterMap.VIRTUAL_KEYBOARD, scanCode(key.getKeyCode()), 0,
                InputDevice.SOURCE_KEYBOARD);
    }

    /** Linux evdev scan code (US layout) for an Android key code; 0 when unknown. */
    private static int scanCode(int code) {
        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
            int[] letters = {30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50,
                    49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44};
            return letters[code - KeyEvent.KEYCODE_A];
        }
        if (code >= KeyEvent.KEYCODE_1 && code <= KeyEvent.KEYCODE_9) {
            return 2 + code - KeyEvent.KEYCODE_1;
        }
        if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F10) {
            return 59 + code - KeyEvent.KEYCODE_F1;
        }
        switch (code) {
            case KeyEvent.KEYCODE_0: return 11;
            case KeyEvent.KEYCODE_F11: return 87;
            case KeyEvent.KEYCODE_F12: return 88;
            case KeyEvent.KEYCODE_ENTER: return 28;
            case KeyEvent.KEYCODE_TAB: return 15;
            case KeyEvent.KEYCODE_ESCAPE: return 1;
            case KeyEvent.KEYCODE_DEL: return 14;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 111;
            case KeyEvent.KEYCODE_SPACE: return 57;
            case KeyEvent.KEYCODE_DPAD_UP: return 103;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 108;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 105;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 106;
            case KeyEvent.KEYCODE_MOVE_HOME: return 102;
            case KeyEvent.KEYCODE_MOVE_END: return 107;
            case KeyEvent.KEYCODE_PAGE_UP: return 104;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 109;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 42;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 29;
            case KeyEvent.KEYCODE_ALT_LEFT: return 56;
            case KeyEvent.KEYCODE_META_LEFT: return 125;
            case KeyEvent.KEYCODE_MINUS: return 12;
            case KeyEvent.KEYCODE_EQUALS: return 13;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return 26;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return 27;
            case KeyEvent.KEYCODE_SEMICOLON: return 39;
            case KeyEvent.KEYCODE_APOSTROPHE: return 40;
            case KeyEvent.KEYCODE_GRAVE: return 41;
            case KeyEvent.KEYCODE_BACKSLASH: return 43;
            case KeyEvent.KEYCODE_COMMA: return 51;
            case KeyEvent.KEYCODE_PERIOD: return 52;
            case KeyEvent.KEYCODE_SLASH: return 53;
            default: return 0;
        }
    }

    /** Named key or one printable character -> DOWN/UP KeyEvents (shift meta included). */
    private static KeyEvent[] keyEvents(String name) {
        String raw = name == null ? "" : name;
        Integer code = KEY_CODES.get(raw.trim().toLowerCase(Locale.ROOT));
        if (code != null) {
            return new KeyEvent[]{new KeyEvent(KeyEvent.ACTION_DOWN, code),
                    new KeyEvent(KeyEvent.ACTION_UP, code)};
        }
        if (raw.length() == 1) {
            char c = raw.charAt(0);
            if (c >= 0x20 && c != 0x7f) {
                KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
                        .getEvents(new char[]{c});
                if (events != null && events.length > 0) {
                    return events;
                }
            }
        }
        throw new IllegalArgumentException(
                "unknown key; use a named key (enter, tab, escape, backspace, delete, space, "
                        + "arrowup, arrowdown, arrowleft, arrowright, home, end, pageup, pagedown, "
                        + "shift, control, alt, meta, f1-f12) or one printable character");
    }

    /**
     * Press a key with real hold timing: ACTION_DOWN now, ACTION_UP after hold_ms via
     * postDelayed (no auto-repeat). The result echoes only the model-supplied key name
     * and hold time; no field value is ever read or returned.
     */
    public String key(String name, long holdMs) {
        final long hold = Math.max(0L, Math.min(holdMs, HOLD_MAX_MS));
        final KeyEvent[] events;
        try {
            events = keyEvents(name);
        } catch (Exception error) {
            return error(reason(error));
        }
        final String echo = name == null ? "" : name;
        return operation(TIMEOUT_MS + hold, op -> {
            final WebView view = webView();
            AgentCursorView cursor = activity.agentBrowserVisible() ? activity.agentCursor() : null;
            if (cursor != null) {
                // REQ B: the key action labels the cursor at its last position; with no
                // position yet it appears at the viewport centre. No field value is read.
                if (cursor.hasPosition()) {
                    cursor.setLabel("Typing");
                    cursor.resume(); // an idle hide may have left it gone: a new action re-shows
                } else {
                    cursor.showAt(view.getLeft() + view.getWidth() / 2f,
                            view.getTop() + view.getHeight() / 2f, "Typing");
                }
            }
            final long downTime = SystemClock.uptimeMillis();
            final Object token = new Object();
            final List<KeyEvent> downs = new ArrayList<>();
            final List<KeyEvent> ups = new ArrayList<>();
            for (KeyEvent event : events) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    downs.add(event);
                } else {
                    ups.add(event);
                }
            }
            final boolean[] pressed = {false};
            final boolean[] released = {false};
            Runnable release = () -> {
                if (released[0]) {
                    return;
                }
                released[0] = true;
                ui.removeCallbacksAndMessages(token);
                if (!pressed[0]) {
                    return;
                }
                try {
                    if (closed || activity.isDestroyed()) {
                        return;
                    }
                    long now = SystemClock.uptimeMillis();
                    for (int i = ups.size() - 1; i >= 0; i--) {
                        KeyEvent up = ups.get(i);
                        view.dispatchKeyEvent(physicalKey(downTime, now, KeyEvent.ACTION_UP, up));
                    }
                } catch (Throwable ignored) {
                    // the WebView is already gone; nothing can receive the release
                }
            };
            op.onCancel = release;
            for (KeyEvent down : downs) {
                view.dispatchKeyEvent(physicalKey(downTime, downTime, KeyEvent.ACTION_DOWN, down));
            }
            pressed[0] = true;
            ui.postAtTime(() -> {
                release.run(); // delivers the UPs; also the cleanup when the op ended early
                if (op.done.get()) {
                    return;
                }
                ui.postAtTime(() -> {
                    if (op.done.get()) {
                        return;
                    }
                    basicMetadata(op, data -> {
                        data.put("key", echo);
                        data.put("hold_ms", hold);
                        op.finish(data.toString());
                    });
                }, token, SystemClock.uptimeMillis() + KEY_SETTLE_MS);
            }, token, SystemClock.uptimeMillis() + hold);
        }, BrowserBridge::textResult);
    }
}
