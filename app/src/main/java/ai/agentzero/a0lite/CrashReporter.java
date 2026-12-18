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
    private static java.io.File logFile = null;    // the log mirrored to disk, for crashes that kill the process
    private static java.io.File markerFile = null; // the launch marker, cleared once a report truly left

    private CrashReporter() {
    }

    public static synchronized void configure(String repo, String token) {
        CrashReporter.repo = repo == null ? "" : repo;
        CrashReporter.token = token == null ? "" : token;
    }

    /** Where the agent-output log is mirrored, so a crash that kills the process leaves evidence. */
    public static synchronized void setLogFile(java.io.File file) {
        CrashReporter.logFile = file;
    }

    /** The launch marker of this process: deleted once a report has actually been delivered. */
    public static synchronized void setMarkerFile(java.io.File file) {
        CrashReporter.markerFile = file;
    }

    /** A new chat began: the old chat's output is not context for a crash of the new one. */
    public static synchronized void clearLog() {
        logLines.clear();
        if (logFile != null) {
            try (java.io.FileWriter fw = new java.io.FileWriter(logFile, false)) {
                fw.write("");
            } catch (Throwable ignored) {
            }
        }
    }

    /** Keep the tail of what the agent showed, as context for a crash; mirrored to disk when set. */
    public static synchronized void log(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        StringBuilder fresh = new StringBuilder();
        for (String line : redact(text).split("\n", -1)) {
            String kept = line.length() > 200 ? line.substring(0, 200) + "..." : line;
            logLines.addLast(kept);
            while (logLines.size() > 80) {
                logLines.removeFirst();
            }
            fresh.append(kept).append('\n');
        }
        if (logFile == null || fresh.length() == 0) {
            return;
        }
        try (java.io.FileWriter fw = new java.io.FileWriter(logFile, true)) {
            fw.write(fresh.toString());
        } catch (Throwable ignored) {
        }
        if (logFile.length() > 65536) { // keep it small: rewrite with just what memory holds
            try (java.io.FileWriter fw = new java.io.FileWriter(logFile, false)) {
                for (String line : logLines) {
                    fw.write(line);
                    fw.write('\n');
                }
            } catch (Throwable ignored) {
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
            sb.append('\n').append(redact(note.trim())).append('\n');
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
        post(title, redact(body) + "\n\n" + deviceBlock(), false);
    }

    // What a secret looks like: provider API keys, Authorization headers, and any
    // key/token/secret/password/authorization assignment. Each is replaced whole.
    private static final java.util.regex.Pattern[] SECRETS = {
            java.util.regex.Pattern.compile("sk-[A-Za-z0-9_-]{8,}"),
            java.util.regex.Pattern.compile("(?i)bearer[\\s:]+[A-Za-z0-9._~+/=-]{8,}"),
            java.util.regex.Pattern.compile("(?i)(api[\\s_-]?key|key|token|secret|password|authorization|credential)s?[\\s:=]+['\\\"]?[A-Za-z0-9._~+/=-]{8,}"),
    };

    /**
     * Keys, tokens and secrets out of a report: skills, instructions and typed answers pass
     * near crash reports as log context, so anything key-shaped is replaced before sending.
     */
    static String redact(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        String out = body;
        for (java.util.regex.Pattern secret : SECRETS) {
            out = secret.matcher(out).replaceAll("\u2022\u2022\u2022\u2022");
        }
        return out;
    }

    /**
     * The previous process died without ending its session: a native crash, an ANR/OOM or
     * system kill, or a force stop - none of which reach the uncaught-exception handler, and
     * any of which can also swallow a report that was being sent. Reported at the next launch
     * from what they left on disk: the launch marker, a native faulthandler dump, and the log
     * tail. An ordinary background eviction looks the same from files alone, so the timestamp
     * and the tail decide whether it was a crash.
     */
    public static void reportUncleanExit(String marker, String faultDump) {
        StringBuilder sb = new StringBuilder(
                "The previous process did not end its session. That is a native crash, an ANR/OOM\n"
                + "or system kill, or a force stop - or an ordinary background eviction, which looks\n"
                + "the same from the files alone. No uncaught-exception report left the device at the\n"
                + "time. The `at=` timestamp and the log tail below tell which it was.\n\n```\n")
                .append(marker == null ? "" : marker.trim()).append("\n```\n");
        if (faultDump != null && !faultDump.isBlank()) {
            sb.append("\n<details><summary>Native faulthandler dump</summary>\n\n```\n")
              .append(redact(faultDump.trim())).append("\n```\n</details>\n");
        }
        String tail = fileLogTail();
        if (!tail.isEmpty()) {
            sb.append("\n<details><summary>Last lines the agent showed</summary>\n\n```\n")
              .append(redact(tail)).append("\n```\n</details>\n");
        }
        post("[crash] previous session died without a clean exit", sb.toString(), false);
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

    private static synchronized String fileLogTail() {
        if (logFile == null || !logFile.exists()) {
            return "";
        }
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(logFile, "r")) {
            long start = Math.max(0, raf.length() - LOG_TAIL);
            raf.seek(start);
            byte[] data = new byte[(int) (raf.length() - start)];
            raf.readFully(data);
            return new String(data, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        }
    }

    private static void post(final String title, final String body, final boolean blocking) {
        if (repo.isEmpty() || token.isEmpty()) {
            return; // reporting not configured (token file absent at build time)
        }
        final String trimmed = body.length() > MAX_BODY ? body.substring(0, MAX_BODY) + "\n... (truncated)" : body;
        synchronized (CrashReporter.class) {
            // A real crash must never be dropped for pacing; the interval only paces the
            // asynchronous reports of a living process. The per-session budget still holds.
            if (reports >= MAX_REPORTS
                    || (!blocking && android.os.SystemClock.elapsedRealtime() - lastSent < MIN_INTERVAL_MS)) {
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
        boolean delivered = false;
        // One retry: a transient network blip at the moment of a crash should not lose the
        // report. A dying (blocking) thread keeps the SHORT timeouts on both attempts so the
        // worst case stays near the old one (~13 s) instead of tripling; a background thread
        // can afford normal timeouts twice.
        for (int attempt = 0; attempt < 2 && !delivered; attempt++) {
            delivered = sendOnce(title, body, blocking);
            if (!delivered && blocking) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (delivered && blocking) {
            // A delivered report from a DYING thread means the marker no longer has to speak
            // for this process, on whichever attempt delivered. Living-process reports (thread
            // deaths, unclean exits) must not clear it: the process stays up and may still
            // need the marker after a later death.
            java.io.File marker = markerFile;
            if (marker != null) {
                try {
                    marker.delete();
                } catch (Throwable ignored) {
                }
            }
        }
        if (!delivered) {
            synchronized (CrashReporter.class) {
                lastSignature = ""; // the send failed: let the same crash report again
            }
        }
    }

    /** One attempt to POST the report. True when GitHub accepted it. */
    private static boolean sendOnce(String title, String body, boolean quick) {
        boolean delivered = false;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://api.github.com/repos/" + repo + "/issues")
                    .openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setConnectTimeout(quick ? 6_000 : 10_000);
            conn.setReadTimeout(quick ? 6_000 : 15_000);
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
            delivered = true;
        } catch (Throwable e) {
            android.util.Log.w("CrashReporter", "crash report not delivered", e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return delivered;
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
