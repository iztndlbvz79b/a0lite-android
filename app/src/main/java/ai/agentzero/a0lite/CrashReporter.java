package ai.agentzero.a0lite;

import android.os.Build;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

/**
 * Sends crashes and fatal errors as GitHub issues on the app's own repository,
 * so the developer can read and fix them. Fire-and-forget: never blocks, never
 * throws, and stays quiet once its small per-session budget is used up.
 */
public final class CrashReporter {

    private static final int MAX_REPORTS = 5;          // per app session
    private static final long MIN_INTERVAL_MS = 60_000; // between reports
    private static final int LOG_TAIL = 8_000;          // recent agent output kept for context
    private static final int MAX_BODY = 60_000;         // GitHub issue body cap (safely under 64k)

    private static String repo = "";   // "owner/name"
    private static String token = "";
    private static boolean installed = false;
    private static final Deque<String> logLines = new ArrayDeque<>();
    private static int reports = 0;
    private static long lastSent = 0;
    private static String lastSignature = "";

    private CrashReporter() {
    }

    public static synchronized void configure(String repo, String token) {
        CrashReporter.repo = repo == null ? "" : repo;
        CrashReporter.token = token == null ? "" : token;
    }

    /** Keep the tail of what the agent showed, as context for a crash. */
    public static synchronized void log(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        for (String line : text.split("\n", -1)) {
            logLines.addLast(line.length() > 200 ? line.substring(0, 200) + "..." : line);
            while (logLines.size() > 80) {
                logLines.removeFirst();
            }
        }
    }

    /** Install the uncaught-exception hook once per process; no-op without a token. */
    public static void install() {
        if (installed) {
            return; // onCreate runs again on every Activity recreation: keep the chain single
        }
        installed = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                // Synchronous, on the dying thread: the default handler below kills the
                // process as soon as we return, so a background thread would not finish.
                crash("Uncaught exception on " + thread.getName(), throwable, null);
            } catch (Throwable ignored) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
    }

    /** A crash worth reporting: exception plus optional note; body is built here. */
    public static void crash(String kind, Throwable throwable, String note) {
        StringBuilder sb = new StringBuilder();
        sb.append(kind).append('\n');
        if (note != null && !note.isEmpty()) {
            sb.append('\n').append(note.trim()).append('\n');
        }
        if (throwable != null) {
            sb.append("\n```\n").append(android.util.Log.getStackTraceString(throwable)).append("\n```\n");
        }
        sb.append("\n").append(deviceBlock());
        String recent = recentLog();
        if (!recent.isEmpty()) {
            sb.append("\n<details><summary>Recent agent output</summary>\n\n```\n")
              .append(recent).append("\n```\n</details>\n");
        }
        Throwable cause = throwable != null ? throwable : new Exception(kind);
        String title = "[crash] " + kind
                + (throwable != null ? ": " + throwable.getClass().getSimpleName() : "");
        post(title, sb.toString(), true);
    }

    /** Send a plain-text report (used for fatal Python errors); async: the process stays alive. */
    public static void report(String title, String body) {
        post(title, body + "\n\n" + deviceBlock(), false);
    }

    private static String deviceBlock() {
        return "<details><summary>Device</summary>\n\n```\n"
                + "app: " + BuildConfig.APPLICATION_ID + " " + BuildConfig.VERSION_NAME
                + " (" + BuildConfig.VERSION_CODE + ")\n"
                + "android: " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")\n"
                + "device: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "abi: " + (Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown") + "\n"
                + "```\n</details>";
    }

    private static synchronized String recentLog() {
        if (logLines.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String line : logLines) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static void post(final String title, final String body, final boolean blocking) {
        if (repo.isEmpty() || token.isEmpty()) {
            return; // reporting not configured (token file absent at build time)
        }
        final String trimmed = body.length() > MAX_BODY ? body.substring(0, MAX_BODY) + "\n... (truncated)" : body;
        synchronized (CrashReporter.class) {
            if (reports >= MAX_REPORTS || android.os.SystemClock.elapsedRealtime() - lastSent < MIN_INTERVAL_MS) {
                return;
            }
            String signature = title;
            if (signature.equals(lastSignature)) {
                return; // same crash twice this session: one report is enough
            }
            lastSignature = signature;
            reports++;
            lastSent = android.os.SystemClock.elapsedRealtime();
        }
        if (blocking) {
            // Main-thread crashes would throw NetworkOnMainThreadException; a dying thread
            // has nothing left to protect, so relax its policy for this one send.
            android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.LAX);
            send(title, trimmed, true); // inline: the caller may be an uncaught handler on a dying thread
        } else {
            new Thread(() -> send(title, trimmed, false), "crash-report").start();
        }
    }

    private static void send(String title, String body, boolean blocking) {
        if (title.length() > 256) {
            title = title.substring(0, 253) + "..."; // GitHub rejects longer titles
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://api.github.com/repos/" + repo + "/issues")
                    .openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setConnectTimeout(blocking ? 6_000 : 10_000);
            conn.setReadTimeout(blocking ? 6_000 : 15_000);
            conn.setDoOutput(true);
            String json = "{\"title\":" + jstr(title) + ",\"body\":" + jstr(body)
                    + ",\"labels\":[\"crash\"]}";
            byte[] out = json.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(out.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(out);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new java.io.IOException("GitHub Issues answered HTTP " + code);
            }
        } catch (Throwable e) {
            android.util.Log.w("CrashReporter", "crash report not delivered", e);
            synchronized (CrashReporter.class) {
                lastSignature = ""; // the send failed: let the same crash report again
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String jstr(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
