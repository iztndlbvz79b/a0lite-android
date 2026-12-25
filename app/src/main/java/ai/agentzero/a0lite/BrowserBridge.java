package ai.agentzero.a0lite;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.webkit.WebView;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.FileOutputStream;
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
    private static final long TIMEOUT_MS = 25_000;
    private static final long OPEN_TIMEOUT_MS = 40_000;

    private final MainActivity activity;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy = new AtomicBoolean();
    private final AtomicReference<Op> current = new AtomicReference<>();
    private volatile boolean closed;
    private volatile int generation;
    private volatile long cancelEpoch; // bumped by cancelAll(): an op registering meanwhile ends itself
    private volatile Op pendingOpen;

    BrowserBridge(MainActivity activity) {
        this.activity = activity;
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

    private static final class Op {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean done = new AtomicBoolean();
        volatile Object payload;

        void finish(Object value) {
            if (done.compareAndSet(false, true)) {
                payload = value;
                latch.countDown();
            }
        }

        void fail(String message) {
            finish(error(message));
        }
    }

    private interface UiTask {
        void run(Op op) throws Exception;
    }

    private interface Mapper {
        String map(Object payload) throws Exception;
    }

    /** A captured frame with the page it came from; the mapper runs on the worker thread. */
    private static final class Shot {
        final Bitmap bitmap;
        final String url;
        final String title;

        Shot(Bitmap bitmap, String url, String title) {
            this.bitmap = bitmap;
            this.url = url;
            this.title = title;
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
                    AgentCursorView cursor = activity.agentCursor();
                    if (cursor != null) {
                        cursor.hide();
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
        Op op = current.get();
        if (op != null) {
            op.fail("browser operation cancelled");
            stopUi(op);
        } else {
            runUi(() -> {
                AgentCursorView cursor = activity.agentCursor();
                if (cursor != null) {
                    cursor.hideImmediate();
                }
                activity.agentBrowserBusy(false);
            });
        }
    }

    public void turnDone() {
        runUi(() -> {
            AgentCursorView cursor = activity.agentCursor();
            if (cursor != null) {
                cursor.hide();
            }
        });
    }

    void close() {
        if (closed) {
            return;
        }
        closed = true;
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
            cursor.hideImmediate();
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
            evaluate(op, locateScript(parts[0], parts[1]), data -> {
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
            });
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
            evaluate(op, locateScript(parts[0], parts[1]), data -> {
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
            });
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
            evaluate(op, scrollScript(direction, px, gen, at), data -> {
                if (generation != gen) {
                    op.fail("stale element ref (page changed); call browser_read again");
                    return;
                }
                op.finish(data.toString());
            });
        }, BrowserBridge::textResult);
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

    private void pixelCopy(final Op op, final Bitmap bitmap, final String url, final String title) {
        try {
            WebView view = webView();
            AgentCursorView cursor = activity.agentCursor();
            if (cursor != null) {
                cursor.hideImmediate();
            }
            int[] location = new int[2];
            view.getLocationInWindow(location);
            Rect rect = new Rect(location[0], location[1],
                    location[0] + view.getWidth(), location[1] + view.getHeight());
            PixelCopy.request(activity.getWindow(), rect, bitmap, result -> {
                if (result == PixelCopy.SUCCESS) {
                    op.finish(new Shot(bitmap, url, title));
                } else {
                    op.fail("screenshot capture failed: PixelCopy " + result);
                }
            }, ui);
        } catch (Throwable error) {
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
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("path", file.getAbsolutePath());
            result.put("bytes", bytes.length);
            result.put("width", scaled.getWidth());
            result.put("height", scaled.getHeight());
            result.put("generation", generation);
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
            if (blank(bitmap)) {
                pixelCopy(op, bitmap, url, title);
            } else {
                op.finish(new Shot(bitmap, url, title));
            }
        }, this::saveScreenshot);
    }
}
