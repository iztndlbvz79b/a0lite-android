package ai.agentzero.a0lite;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Owns the browser-control WebView independently of any Activity window.
 *
 * Python reaches this singleton through Chaquopy, like TerminalEngine. All WebView work is
 * posted to the main looper; callers wait with one 30-second deadline for the whole action.
 * The WebView uses the application context, is detached rather than destroyed on rotation,
 * and is destroyed on chat change, close, cancellation, or real app exit.
 */
public final class BrowserController {
    private static final long ACTION_TIMEOUT_MS = 30_000;
    private static final long CHAT_TIMEOUT_MS = 2_000;
    private static final int SNAPSHOT_CAP = 8000;
    private static final int SCREENSHOT_MAX_DIMENSION = 2048;
    private static volatile BrowserController active;

    public interface VisibilityListener {
        void onVisibilityChanged(boolean visible);
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile WebView webView;
    private ViewGroup container;
    private VisibilityListener visibilityListener;
    private volatile boolean visible;
    private volatile String chatId = "";
    private volatile String domains = "[]";
    private volatile String snapshotSource;
    private volatile CompletableFuture<String> pageReady;
    private volatile String navigationError;
    private volatile String browserCapability;
    private volatile boolean opening;
    private volatile long chatGeneration;
    private volatile long pageGeneration;
    private final Map<String, Long> pageGenerations = new HashMap<>();

    private BrowserController(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Called by MainActivity and BrowserService; rotation keeps the existing singleton. */
    public static synchronized void initialize(Context context) {
        if (context != null && active == null) active = new BrowserController(context);
    }

    public static BrowserController active() {
        return active;
    }

    /** Real exit/chat teardown: destroy the owned WebView and forget the singleton. */
    public static void destroyActive() {
        BrowserController controller = active;
        active = null;
        if (controller != null) controller.destroy();
    }

    /** A service stop destroys only its page; the singleton can reopen on the next action. */
    public static void serviceStopped() {
        BrowserController controller = active;
        if (controller != null) controller.closeAfterServiceStop();
    }

    /** Attach the current Activity's container without transferring WebView ownership. */
    public void attach(ViewGroup target) {
        try {
            callMain(() -> {
                container = target;
                if (webView != null && visible && target != null) attachToContainer();
                if (target != null) target.setVisibility(visible ? View.VISIBLE : View.GONE);
                return null;
            }, deadline());
        } catch (Throwable ignored) {
        }
    }

    /** Detach on rotation; the WebView and its page remain alive for the same chat. */
    public void detach() {
        try {
            callMain(() -> {
                detachFromContainer();
                container = null;
                return null;
            }, deadline());
        } catch (Throwable ignored) {
        }
    }

    public void setVisibilityListener(VisibilityListener listener) {
        visibilityListener = listener;
        if (listener != null) listener.onVisibilityChanged(visible);
    }

    public void clearVisibilityListener() {
        visibilityListener = null;
    }

    public boolean isVisible() {
        return visible;
    }

    public boolean hasPage() {
        return webView != null;
    }

    public boolean isOpening() {
        return opening;
    }

    /** Select the chat that owns the one WebView; a different chat destroys the old page. */
    public String setChat(String id, String domainsJson) {
        // Chat selection is a small UI operation; keep it within the Python transport
        // grace period instead of giving it a second independent 30-second deadline.
        final long request = nextChatGeneration();
        long deadline = deadline(CHAT_TIMEOUT_MS);
        String next = id == null || id.trim().isEmpty() ? "default" : id.trim();
        if (!next.equals(chatId)) {
            nextPageGeneration();
            browserCapability = null;
        }
        try {
            String result = callMain(() -> {
                if (request != chatGeneration) return "Error: browser operation superseded";
                if (!next.equals(chatId)) {
                    destroyWebView();
                    navigationError = null;
                    chatId = next;
                    BrowserService.stopWhenIdle(context);
                }
                if (request != chatGeneration) return "Error: browser operation superseded";
                domains = domainsJson == null || domainsJson.trim().isEmpty() ? "[]" : domainsJson;
                return "ok";
            }, deadline);
            return result;
        } catch (Throwable error) {
            if (chatGeneration == request) nextChatGeneration();
            return error(error);
        }
    }

    /** Show or hide the controller view without destroying the page. */
    public void setVisible(boolean show) {
        try {
            callMain(() -> {
                visible = show;
                if (webView != null) {
                    if (show && container != null) attachToContainer();
                    else detachFromContainer();
                }
                if (container != null) container.setVisibility(show ? View.VISIBLE : View.GONE);
                if (visibilityListener != null) visibilityListener.onVisibilityChanged(show);
                return null;
            }, deadline());
        } catch (Throwable ignored) {
        }
    }

    /** Open an HTTP(S) URL and wait for the main frame to finish, within 30 seconds. */
    public String open(String url, String domainsJson) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return "Error: browser open must be called off the UI thread";
        }
        long deadline = deadline();
        try {
            String target = url == null ? "" : url.trim();
            if (!allowed(target, domainsJson)) return "Error: URL is not allowed";
            navigationError = null;
            browserCapability = null;
            final long chatRequest = nextChatGeneration();
            CompletableFuture<String> ready = new CompletableFuture<>();
            final long generation = nextPageGeneration();
            callMain(() -> {
                if (chatRequest != chatGeneration || generation != pageGeneration) {
                    ready.complete("Error: browser page changed");
                    return null;
                }
                domains = domainsJson == null || domainsJson.trim().isEmpty() ? "[]" : domainsJson;
                WebView view = webView();
                if (generation != pageGeneration || view != webView) {
                    ready.complete("Error: browser page changed");
                    return null;
                }
                CompletableFuture<String> previous = pageReady;
                if (previous != null && previous != ready) previous.complete("Error: browser page changed");
                browserCapability = null;
                pageReady = ready;
                pageGenerations.clear();
                visible = true;
                if (container != null) {
                    attachToContainer();
                    container.setVisibility(View.VISIBLE);
                }
                if (visibilityListener != null) visibilityListener.onVisibilityChanged(true);
                if (chatRequest != chatGeneration || generation != pageGeneration || view != webView) {
                    ready.complete("Error: browser page changed");
                    return null;
                }
                view.loadUrl(target);
                return null;
            }, deadline);
            try {
                return await(ready, deadline);
            } finally {
                if (pageReady == ready) pageReady = null;
            }
        } catch (TimeoutException error) {
            invalidateAfterTimeout();
            return "Error: browser action timed out";
        } catch (Throwable error) {
            nextChatGeneration();
            return error(error);
        }
    }

    /** Return the injected-JS text outline, capped again here as a defensive limit. */
    public String snapshot(String domainsJson) {
        long deadline = deadline();
        try {
            configure(domainsJson, deadline);
            String blocked = navigationFailure();
            if (blocked != null) return blocked;
            if (webView == null) return "Error: no browser page is open";
            final long generation = pageGeneration;
            String raw = evaluate(callScript("snapshot", null, null, false), deadline, generation);
            blocked = navigationFailure();
            if (blocked != null) return blocked;
            JSONObject result = object(raw);
            if (result.has("error")) return "Error: " + shortText(result.optString("error", "snapshot failed"));
            String text = result.optString("text", "");
            if (text.length() > SNAPSHOT_CAP) {
                String note = "\n[truncated: snapshot capped at 8000 characters]";
                text = text.substring(0, SNAPSHOT_CAP - note.length()) + note;
            }
            return text;
        } catch (TimeoutException error) {
            invalidateAfterTimeout();
            return "Error: browser action timed out";
        } catch (Throwable error) {
            return error(error);
        }
    }

    /** Return risk metadata for Python's approval gate; this does not click anything. */
    public String risk(String ref, String domainsJson) {
        long deadline = deadline();
        try {
            configure(domainsJson, deadline);
            String blocked = navigationFailure();
            if (blocked != null) return blocked;
            if (webView == null) return "Error: no browser page is open";
            final long generation = pageGeneration;
            String raw = evaluate(callScript("risk", ref(ref), null, false), deadline, generation);
            blocked = navigationFailure();
            if (blocked != null) return blocked;
            return object(raw).toString();
        } catch (TimeoutException error) {
            invalidateAfterTimeout();
            return "Error: browser action timed out";
        } catch (Throwable error) {
            return error(error);
        }
    }

    public String click(String ref, String domainsJson) {
        return action("click", ref(ref), null, false, domainsJson);
    }

    public String type(String ref, String text, boolean submit, String domainsJson) {
        return action("type", ref(ref), text == null ? "" : text, submit, domainsJson);
    }

    private String action(String actionName, String ref, String text, boolean submit, String domainsJson) {
        long deadline = deadline();
        try {
            configure(domainsJson, deadline);
            String blocked = navigationFailure();
            if (blocked != null) return blocked;
            if (webView == null) return "Error: no browser page is open";
            final long generation = pageGeneration;
            String raw = evaluate(callScript(actionName, ref, text, submit), deadline, generation);
            blocked = navigationFailure();
            if (blocked != null) return blocked;
            JSONObject result = object(raw);
            if (!result.optBoolean("ok", false)) {
                return "Error: " + shortText(result.optString("error", "browser action failed"));
            }
            return "ok";
        } catch (TimeoutException error) {
            invalidateAfterTimeout();
            return "Error: browser action timed out";
        } catch (Throwable error) {
            return error(error);
        }
    }

    /** Capture the current page into app-private storage; no storage permission is needed. */
    public String screenshot(String domainsJson) {
        long deadline = deadline();
        try {
            configure(domainsJson, deadline);
            String blocked = navigationFailure();
            if (blocked != null) return blocked;
            if (webView == null) return "Error: no browser page is open";
            final WebView view = webView;
            final long generation = pageGeneration;
            return callMain(() -> capture(view, generation), deadline);
        } catch (TimeoutException error) {
            invalidateAfterTimeout();
            return "Error: browser action timed out";
        } catch (Throwable error) {
            return error(error);
        }
    }

    /** Close and destroy the current chat's WebView. */
    public String close() {
        return closeInternal(true);
    }

    /** Service onDestroy is already stopping; do not schedule a second stop. */
    String closeAfterServiceStop() {
        return closeInternal(false);
    }

    private String closeInternal(boolean stopService) {
        final long request = nextChatGeneration();
        nextPageGeneration();
        browserCapability = null;
        long deadline = deadline();
        try {
            String result = callMain(() -> {
                if (request != chatGeneration) return "Error: browser operation superseded";
                destroyWebView();
                navigationError = null;
                visible = false;
                if (container != null) container.setVisibility(View.GONE);
                if (visibilityListener != null) visibilityListener.onVisibilityChanged(false);
                return "ok";
            }, deadline);
            if (result.startsWith("Error:")) return result;
            if (stopService && request == chatGeneration) BrowserService.stopWhenIdle(context);
            return "ok";
        } catch (TimeoutException error) {
            invalidateAfterTimeout();
            return "Error: browser action timed out";
        } catch (Throwable error) {
            if (chatGeneration == request) nextChatGeneration();
            return error(error);
        }
    }

    public void destroy() {
        close();
    }

    public boolean canGoBack() {
        try {
            return callMain(() -> webView != null && webView.canGoBack(), deadline());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public void goBack() {
        try {
            callMain(() -> {
                navigationError = null;
                if (webView != null && webView.canGoBack()) {
                    nextPageGeneration();
                    browserCapability = null;
                    pageGenerations.clear();
                    webView.goBack();
                }
                return null;
            }, deadline());
        } catch (Throwable ignored) {
        }
    }

    private String capture(WebView view, long generation) throws Exception {
        if (view != webView || generation != pageGeneration) throw new IllegalStateException("browser page changed");
        // Draw only the laid-out viewport. capturePicture() records a potentially enormous
        // full page before any output scaling and can itself exhaust memory.
        int width = view.getWidth();
        int height = view.getHeight();
        if (width <= 0 || height <= 0) throw new IllegalStateException("page is not laid out");
        float scale = Math.min(1.0f, (float) SCREENSHOT_MAX_DIMENSION / Math.max(width, height));
        int outputWidth = Math.max(1, Math.round(width * scale));
        int outputHeight = Math.max(1, Math.round(height * scale));
        Bitmap bitmap = null;
        File output = null;
        boolean saved = false;
        try {
            bitmap = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.scale(scale, scale);
            view.draw(canvas);
            if (view != webView || generation != pageGeneration) {
                throw new IllegalStateException("browser page changed");
            }
            File directory = new File(context.getFilesDir(), "browser-screenshots");
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("cannot create screenshot folder");
            String owner = chatId.replaceAll("[^A-Za-z0-9_-]", "_");
            output = new File(directory, "chat-" + owner + "-" + System.currentTimeMillis() + ".png");
            if (view != webView || generation != pageGeneration) {
                throw new IllegalStateException("browser page changed");
            }
            try (FileOutputStream stream = new FileOutputStream(output)) {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 90, stream)) throw new IllegalStateException("capture failed");
            }
            saved = true;
            return output.getAbsolutePath();
        } catch (OutOfMemoryError error) {
            throw new IllegalStateException("screenshot memory limit");
        } finally {
            if (!saved && output != null) output.delete();
            if (bitmap != null) bitmap.recycle();
        }
    }

    /** Read the trusted asset once; it is injected into each finished page, never per action. */
    private String snapshotJs() throws Exception {
        if (snapshotSource != null) return snapshotSource;
        synchronized (this) {
            if (snapshotSource != null) return snapshotSource;
            try (InputStream input = context.getAssets().open("browser_snapshot.js");
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
                snapshotSource = new String(output.toByteArray(), StandardCharsets.UTF_8);
                return snapshotSource;
            }
        }
    }

    private WebView webView() throws Exception {
        if (webView != null) {
            BrowserService.keepAlive(context);
            return webView;
        }
        opening = true;
        try {
            BrowserService.keepAlive(context);
            WebView view = new WebView(context);
            WebSettings settings = view.getSettings();
            settings.setJavaScriptEnabled(true); // required for the injected snapshot/action helpers
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setAllowFileAccessFromFileURLs(false);
            settings.setAllowUniversalAccessFromFileURLs(false);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            settings.setSupportMultipleWindows(false);
            settings.setMediaPlaybackRequiresUserGesture(true);
            // No JavascriptInterface is installed: page content cannot call back into Java.
            view.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    return shouldOverride(view, request == null || request.getUrl() == null ? "" : request.getUrl().toString());
                }

                @Override @SuppressWarnings("deprecation")
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    return shouldOverride(view, url);
                }

                private boolean shouldOverride(WebView view, String url) {
                    if (view != webView) return true; // destroyed/old view: never alter current state
                    if (allowed(url, domains)) return false;
                    blockNavigation(view, "domain not allowed");
                    return true; // never hand an untrusted page an external intent
                }

                @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                    if (view != webView) return;
                    long generation = nextPageGeneration();
                    if (url != null) pageGenerations.put(url, generation);
                    browserCapability = null; // old-document refs and capabilities are invalid now
                    if (!allowed(url, domains)) {
                        blockNavigation(view, "domain not allowed");
                    } else {
                        navigationError = null;
                    }
                }

                @Override public void onPageFinished(WebView view, String url) {
                    if (view != webView || url == null) return;
                    Long generation = pageGenerations.get(url);
                    String current = view.getUrl();
                    if (generation == null) {
                        // A redirect can finish with a URL for which no onPageStarted callback
                        // arrived. Accept it only if WebView says it is the current URL.
                        if (current == null || !url.equals(current)) return;
                        generation = pageGeneration;
                    }
                    if (generation != pageGeneration || (current != null && !url.equals(current))) return;
                    if (!allowed(url, domains)) {
                        blockNavigation(view, "domain not allowed");
                        return;
                    }
                    navigationError = null;
                    // Inject once per finished document. Actions only call the capability-
                    // gated dispatcher; they never prepend the asset or reset the closure.
                    installHelpers(view, pageReady, generation);
                }

                @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    if (view != webView || request == null || !request.isForMainFrame()) return;
                    String url = request.getUrl() == null ? null : request.getUrl().toString();
                    Long generation = url == null ? null : pageGenerations.get(url);
                    String current = view.getUrl();
                    if (generation != null && generation != pageGeneration) return;
                    if (url != null && current != null && !url.equals(current)) return; // stale error
                    navigationError = "page load failed";
                    if (pageReady != null) pageReady.complete("Error: page load failed");
                }
            });
            view.setDownloadListener((url, userAgent, disposition, mimetype, length) -> { });
            webView = view;
            if (container != null && visible) attachToContainer();
            return view;
        } finally {
            opening = false;
        }
    }

    private void installHelpers(WebView view, CompletableFuture<String> ready, long generation) {
        if (view != webView || generation != pageGeneration) return;
        final String capability = UUID.randomUUID().toString();
        try {
            final String source = snapshotJs();
            // The asset is a factory. The secret is an argument to that factory, not a
            // global or a literal in the exposed dispatcher's function source.
            view.evaluateJavascript(source + "(window, " + JSONObject.quote(capability) + ")", value -> {
                // A redirect or destruction invalidates this callback. The new document's
                // own onPageFinished callback is responsible for completing pageReady.
                if (view != webView || generation != pageGeneration) return;
                try {
                    JSONObject result = object(value);
                    if (!result.optBoolean("ok", false)) throw new JSONException("helpers not installed");
                    browserCapability = capability;
                    if (ready != null && ready == pageReady) ready.complete("ok");
                } catch (Throwable error) {
                    browserCapability = null;
                    navigationError = "browser initialization failed";
                    if (ready != null && ready == pageReady) {
                        ready.complete("Error: browser initialization failed");
                    }
                }
            });
        } catch (Throwable error) {
            if (view == webView && generation == pageGeneration) {
                browserCapability = null;
                navigationError = "browser initialization failed";
                if (ready != null && ready == pageReady) {
                    ready.complete("Error: browser initialization failed");
                }
            }
        }
    }

    private void blockNavigation(WebView view, String message) {
        navigationError = message;
        browserCapability = null;
        nextPageGeneration();
        if (pageReady != null) pageReady.complete("Error: " + message);
        try { view.stopLoading(); } catch (Throwable ignored) { }
    }

    private String navigationFailure() {
        String message = navigationError;
        return message == null || message.trim().isEmpty() ? null : "Error: " + shortText(message);
    }

    private void attachToContainer() {
        if (webView == null || container == null) return;
        if (webView.getParent() instanceof ViewGroup) ((ViewGroup) webView.getParent()).removeView(webView);
        container.addView(webView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void detachFromContainer() {
        if (webView != null && webView.getParent() instanceof ViewGroup) {
            ((ViewGroup) webView.getParent()).removeView(webView);
        }
    }

    private void destroyWebView() {
        nextPageGeneration();
        browserCapability = null;
        pageGenerations.clear();
        if (pageReady != null) {
            pageReady.complete("Error: browser closed");
            pageReady = null;
        }
        if (webView != null) {
            WebView old = webView;
            webView = null; // callbacks from old now fail the identity checks
            if (old.getParent() instanceof ViewGroup) ((ViewGroup) old.getParent()).removeView(old);
            try { old.stopLoading(); } catch (Throwable ignored) { }
            try { old.destroy(); } catch (Throwable ignored) { }
        }
        pageReady = null;
    }

    /** Invalidate the page before reporting a timeout, so a late callback cannot reuse it. */
    private void invalidateAfterTimeout() {
        invalidate("browser action timed out");
    }

    /** Nonblocking cancellation for Python STOP/timeout paths; safe to call off the UI thread. */
    public void cancel() {
        invalidate("browser action cancelled");
    }

    private void invalidate(String message) {
        navigationError = message;
        browserCapability = null;
        nextChatGeneration();
        final long generation = nextPageGeneration();
        CompletableFuture<String> ready = pageReady;
        if (ready != null) ready.complete("Error: " + message);
        try {
            // WebView destruction stays on the main thread, but only if no newer operation
            // has already advanced the generation while this runnable was queued.
            main.post(() -> {
                if (pageGeneration == generation) destroyWebView();
            });
        } catch (Throwable ignored) {
        }
        BrowserService.stopWhenIdle(context);
    }

    private void configure(String domainsJson, long deadline) throws Exception {
        callMain(() -> {
            // Every action reasserts keep-alive, even when reusing an existing WebView.
            // This covers an unexpected service destroy without reusing an unprotected page.
            BrowserService.keepAlive(context);
            domains = domainsJson == null || domainsJson.trim().isEmpty() ? "[]" : domainsJson;
            String current = webView == null ? null : webView.getUrl();
            // A settings/allowlist change must not leave an already-open page usable on
            // a host that is no longer permitted.
            if (current != null && !allowed(current, domains)) navigationError = "domain not allowed";
            return null;
        }, deadline);
    }

    private String evaluate(String script, long deadline, long generation) throws Exception {
        if (webView == null) throw new IllegalStateException("no page");
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("UI thread call");
        CompletableFuture<String> result = new CompletableFuture<>();
        WebView view = webView;
        if (!main.post(() -> {
            if (view != webView || generation != pageGeneration) {
                result.complete("{\"error\":\"browser page changed\"}");
                return;
            }
            try {
                view.evaluateJavascript(script, value -> {
                    if (view != webView || generation != pageGeneration) {
                        result.complete("{\"error\":\"browser page changed\"}");
                    } else {
                        result.complete(value);
                    }
                });
            } catch (Throwable error) {
                result.complete("{\"error\":\"browser action failed\"}");
            }
        })) {
            throw new IllegalStateException("main looper unavailable");
        }
        return await(result, deadline);
    }

    private static JSONObject object(String raw) throws JSONException {
        if (raw == null) throw new JSONException("empty JavaScript result");
        Object value = new JSONTokener(raw).nextValue();
        if (value instanceof String) value = new JSONTokener((String) value).nextValue();
        if (!(value instanceof JSONObject)) throw new JSONException("invalid JavaScript result");
        return (JSONObject) value;
    }

    private String callScript(String action, String ref, String text, boolean submit) {
        String capability = browserCapability;
        if (capability == null) throw new IllegalStateException("browser page is not ready");
        return "window.__a0BrowserCall(" + JSONObject.quote(action) + ", "
                + (ref == null ? "null" : JSONObject.quote(ref)) + ", "
                + (text == null ? "null" : JSONObject.quote(text)) + ", "
                + (submit ? "true" : "false") + ", " + JSONObject.quote(capability) + ")";
    }

    private static String ref(String ref) {
        if (ref == null || !ref.trim().matches("[1-9][0-9]{0,5}")) throw new IllegalArgumentException("invalid ref");
        return ref.trim();
    }

    private boolean allowed(String url, String domainsJson) {
        try {
            Uri uri = Uri.parse(url == null ? "" : url);
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) return false;
            if (uri.getUserInfo() != null) return false;
            String host = normalizeHost(uri.getHost(), false);
            if (host.isEmpty()) return false;
            JSONArray allowed = new JSONArray(domainsJson == null || domainsJson.trim().isEmpty() ? "[]" : domainsJson);
            if (allowed.length() == 0) return true;
            for (int i = 0; i < allowed.length(); i++) {
                String domain = allowed.optString(i, "").trim().toLowerCase(Locale.ROOT);
                if (domain.startsWith("*.")) domain = domain.substring(2);
                // Settings entries are host-only. Never strip a port and accidentally
                // turn one entry into permission for every port on that host.
                if (domain.isEmpty() || domain.contains(":") || domain.contains("://")
                        || domain.contains("/") || domain.contains("\\") || domain.contains("@")
                        || domain.contains("?") || domain.contains("#")) return false;
                domain = normalizeHost(domain, true);
                if (domain.isEmpty()) return false;
                if (host.equals(domain) || host.endsWith("." + domain)) return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String normalizeHost(String value, boolean idn) {
        if (value == null) return "";
        String host = value.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.isEmpty() || host.contains("://") || host.contains("/") || host.contains("@")) return "";
        // IPv6 literals are accepted only for an empty allowlist; settings entries reject
        // colons above, so they cannot accidentally become port or IPv6 rules.
        if (host.indexOf(':') >= 0) return idn ? "" : host;
        try {
            return IDN.toASCII(host).toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private <T> T callMain(Callable<T> action, long deadline) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return action.call();
        FutureTask<T> task = new FutureTask<>(action);
        if (!main.post(task)) throw new IllegalStateException("main looper unavailable");
        return await(task, deadline);
    }

    private static <T> T await(java.util.concurrent.Future<T> future, long deadline) throws Exception {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new TimeoutException("browser action timed out");
        return future.get(remaining, TimeUnit.NANOSECONDS);
    }

    private synchronized long nextChatGeneration() {
        return ++chatGeneration;
    }

    private synchronized long nextPageGeneration() {
        return ++pageGeneration;
    }

    private static long deadline() {
        return deadline(ACTION_TIMEOUT_MS);
    }

    private static long deadline(long timeoutMs) {
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
    }

    private static String error(Throwable error) {
        if (error instanceof TimeoutException) return "Error: browser action timed out";
        return "Error: " + shortText(error.getClass().getSimpleName());
    }

    private static String shortText(String text) {
        String clean = text == null ? "browser error" : text.replaceAll("[\\r\\n\\t]", " ").trim();
        if (clean.isEmpty()) clean = "browser error";
        return clean.length() > 160 ? clean.substring(0, 160) : clean;
    }
}
