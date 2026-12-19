package ai.agentzero.a0lite;

import android.content.Context;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Checks the Railway update API, downloads a release APK privately, verifies it, and opens
 * Android's native package installer. Network and file work never runs on the main thread. */
public final class UpdateManager {
    private static final String TAG = "A0Update";
    public static final String API_BASE = "https://a0lite-update-server-production.up.railway.app";
    private static final String CHECK_PATH = "/api/v1/update/check";
    private static final String LATEST_PATH = "/api/v1/update/latest";
    private static final long CACHE_MS = 6L * 60L * 60L * 1000L;
    private static final int MAX_METADATA = 512 * 1024;
    private static final int BUFFER = 64 * 1024;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "a0lite-updater");
        thread.setDaemon(true);
        return thread;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    public interface CheckCallback {
        void onResult(Release release, boolean updateAvailable, boolean fromCache, String error);
    }

    public interface DownloadCallback {
        void onProgress(long downloaded, long total);
        void onComplete(File apk);
        void onCancelled();
        void onError(String message);
    }

    public static final class Release {
        public final int versionCode;
        public final String versionName;
        public final String tag;
        public final String releaseNotes;
        public final String releaseUrl;
        public final String apkName;
        public final String apkUrl;
        public final long apkSize;
        public final String sha256;
        public final boolean prerelease;
        public final long publishedAt;

        private Release(int versionCode, String versionName, String tag, String releaseNotes,
                        String releaseUrl, String apkName, String apkUrl, long apkSize,
                        String sha256, boolean prerelease, long publishedAt) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.tag = tag;
            this.releaseNotes = releaseNotes;
            this.releaseUrl = releaseUrl;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.apkSize = apkSize;
            this.sha256 = sha256;
            this.prerelease = prerelease;
            this.publishedAt = publishedAt;
        }

        static Release parse(JSONObject object) throws IOException {
            if (object == null) {
                throw new IOException("The update server returned no release");
            }
            int code = object.optInt("versionCode", 0);
            String name = object.optString("versionName", "").trim();
            String tag = object.optString("tag", "").trim();
            String notes = object.optString("releaseNotes", "").trim();
            String releaseUrl = object.optString("releaseUrl", "").trim();
            JSONObject apk = object.optJSONObject("apk");
            if (code <= 0 || name.isEmpty() || apk == null) {
                throw new IOException("The update server returned incomplete release metadata");
            }
            String apkName = apk.optString("name", "").trim();
            String apkUrl = apk.optString("url", "").trim();
            String checksum = apk.optString("sha256", "").trim().toLowerCase(Locale.US);
            if (apkName.isEmpty() || !apkName.toLowerCase(Locale.US).endsWith(".apk") || apkUrl.isEmpty()) {
                throw new IOException("The update server returned no valid APK asset");
            }
            if (!checksum.isEmpty() && !checksum.matches("[0-9a-f]{64}")) {
                throw new IOException("The update server returned an invalid APK checksum");
            }
            long publishedAt = 0;
            String published = object.optString("publishedAt", "").trim();
            if (!published.isEmpty()) {
                try {
                    publishedAt = Instant.parse(published).toEpochMilli();
                } catch (Exception ignored) {
                    Log.d(TAG, "Could not parse publishedAt: " + published);
                }
            }
            return new Release(code, name, tag, notes, releaseUrl, apkName, apkUrl,
                    apk.optLong("size", -1), checksum, object.optBoolean("prerelease", false),
                    publishedAt);
        }
    }

    public void check(Context context, boolean force, boolean includePrerelease, CheckCallback callback) {
        final android.content.SharedPreferences prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE);
        final long checkedAt = prefs.getLong("update_checked_at", 0);
        final String cached = prefs.getString("update_cached_json", "");
        if (!force && !cached.isEmpty() && System.currentTimeMillis() - checkedAt < CACHE_MS) {
            try {
                Release release = Release.parse(new JSONObject(cached));
                boolean available = release.versionCode > BuildConfig.VERSION_CODE;
                Log.d(TAG, "cache parsed versionCode=" + release.versionCode
                        + " updateAvailable=" + available);
                // Never reuse a cache entry that said the installed build was current.
                // That entry can hide a release published after the cache was written.
                if (available && (includePrerelease || !release.prerelease)) {
                    post(callback, release, true, true, null);
                    return;
                }
                prefs.edit().remove("update_cached_json").apply();
            } catch (Exception ignored) {
                // A malformed cache is discarded by the network refresh below.
                prefs.edit().remove("update_cached_json").apply();
            }
        }
        worker.execute(() -> {
            try {
                int installed = BuildConfig.VERSION_CODE;
                String path = CHECK_PATH + "?versionCode=" + URLEncoder.encode(String.valueOf(installed), "UTF-8");
                Log.d(TAG, "check request url=" + API_BASE + path);
                JSONObject response = requestJson(path);
                boolean available = response.optBoolean("updateAvailable", false);
                JSONObject latest = response.optJSONObject("latest");
                if (latest == null) {
                    latest = requestJson(LATEST_PATH);
                }
                Release release = Release.parse(latest);
                if (!includePrerelease && release.prerelease) {
                    available = false;
                }
                available = available && release.versionCode > installed;
                Log.d(TAG, "parsed versionCode=" + release.versionCode
                        + " updateAvailable=" + available);
                SharedPreferences.Editor cache = prefs.edit()
                        .putLong("update_checked_at", System.currentTimeMillis())
                        .putString("update_last_status", available ? "Update available" : "Up to date");
                if (available) {
                    cache.putString("update_cached_json", latest.toString());
                } else {
                    cache.remove("update_cached_json");
                }
                cache.apply();
                post(callback, release, available, false, null);
            } catch (Exception error) {
                Log.d(TAG, "check exception: " + errorMessage(error));
                prefs.edit().putLong("update_checked_at", System.currentTimeMillis())
                        .putString("update_last_status", errorMessage(error)).apply();
                post(callback, null, false, false, errorMessage(error));
            }
        });
    }

    public void download(Context context, Release release, DownloadCallback callback) {
        cancelled.set(false);
        worker.execute(() -> {
            try {
                File directory = new File(context.getCacheDir(), "updates");
                if (!directory.exists() && !directory.mkdirs()) {
                    throw new IOException("Could not create the private update folder");
                }
                String safe = release.tag.replaceAll("[^A-Za-z0-9._-]", "_");
                File partial = new File(directory, safe + ".apk.part");
                File apk = new File(directory, safe + ".apk");
                if (apk.isFile()) {
                    verifyDownloaded(context, apk, release);
                    postComplete(callback, apk);
                    return;
                }
                long existing = partial.isFile() ? partial.length() : 0;
                HttpURLConnection connection = openDownload(release.apkUrl, existing);
                int response = connection.getResponseCode();
                boolean append = existing > 0 && response == HttpURLConnection.HTTP_PARTIAL;
                if (response != HttpURLConnection.HTTP_OK && response != HttpURLConnection.HTTP_PARTIAL) {
                    throw new IOException("APK download failed with HTTP " + response);
                }
                if (!append) {
                    existing = 0;
                    try (FileOutputStream reset = new FileOutputStream(partial, false)) {
                        reset.flush();
                    }
                }
                long length = connection.getContentLengthLong();
                long total = length > 0 ? existing + length : release.apkSize;
                try (InputStream input = new BufferedInputStream(connection.getInputStream());
                     FileOutputStream output = new FileOutputStream(partial, append)) {
                    byte[] buffer = new byte[BUFFER];
                    long downloaded = existing;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (cancelled.get()) {
                            postCancelled(callback);
                            return;
                        }
                        output.write(buffer, 0, count);
                        downloaded += count;
                        postProgress(callback, downloaded, total);
                    }
                } finally {
                    connection.disconnect();
                }
                if (cancelled.get()) {
                    postCancelled(callback);
                    return;
                }
                if (!partial.renameTo(apk)) {
                    throw new IOException("Could not finalize the downloaded APK");
                }
                verifyDownloaded(context, apk, release);
                postComplete(callback, apk);
            } catch (Exception error) {
                Log.d(TAG, "download exception: " + errorMessage(error));
                postError(callback, errorMessage(error));
            }
        });
    }

    public void cancelDownload() {
        cancelled.set(true);
    }

    public static boolean install(Context context, File apk) {
        if (Build.VERSION.SDK_INT >= 26
                && !context.getPackageManager().canRequestPackageInstalls()) {
            Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.getPackageName()));
            context.startActivity(settings);
            return false;
        }
        Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".files", apk);
        Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.setClipData(ClipData.newRawUri("A0 Lite update", uri));
        context.startActivity(intent);
        return true;
    }

    private JSONObject requestJson(String path) throws IOException {
        if (!path.startsWith("/")) {
            throw new IOException("Invalid update API path");
        }
        HttpURLConnection connection = openUrl(API_BASE + path);
        try {
            int status = connection.getResponseCode();
            Log.d(TAG, "HTTP " + status + " " + API_BASE + path);
            InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            String body = readLimited(stream, MAX_METADATA);
            if (status == 429) {
                throw new IOException("The update server is rate limited. Try again later.");
            }
            if (status < 200 || status >= 300) {
                throw new IOException("Update server returned HTTP " + status);
            }
            try {
                return new JSONObject(body);
            } catch (Exception error) {
                throw new IOException("The update server returned invalid JSON", error);
            }
        } finally {
            connection.disconnect();
        }
    }

    private HttpURLConnection openDownload(String address, long offset) throws IOException {
        String current = address;
        for (int redirect = 0; redirect < 5; redirect++) {
            HttpURLConnection connection = openUrl(current);
            connection.setInstanceFollowRedirects(false);
            if (offset > 0) {
                connection.setRequestProperty("Range", "bytes=" + offset + "-");
            }
            int status = connection.getResponseCode();
            Log.d(TAG, "APK HTTP " + status + " host=" + new URL(current).getHost());
            if (status < 300 || status >= 400) {
                return connection;
            }
            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (location == null || location.isEmpty()) {
                throw new IOException("The APK download redirect had no destination");
            }
            current = new URL(new URL(current), location).toString();
            Log.d(TAG, "APK redirect host=" + new URL(current).getHost());
        }
        throw new IOException("Too many APK download redirects");
    }

    private HttpURLConnection openUrl(String address) throws IOException {
        URL url = new URL(address);
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            Log.d(TAG, "Rejected non-HTTPS update URL host=" + url.getHost());
            throw new IOException("Update URLs must use HTTPS");
        }
        String host = url.getHost().toLowerCase(Locale.US);
        if (!host.equals("a0lite-update-server-production.up.railway.app")
                && !host.equals("github.com")
                && !host.equals("objects.githubusercontent.com")
                && !host.equals("release-assets.githubusercontent.com")) {
            Log.d(TAG, "Rejected update host: " + host);
            throw new IOException("The update URL is not an approved update host: " + host);
        }
        Log.d(TAG, "request url=" + address);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(60_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "A0-Lite-Android/" + BuildConfig.VERSION_NAME);
        connection.setRequestProperty("Accept", "application/json, application/vnd.android.package-archive");
        return connection;
    }

    private void verifyDownloaded(Context context, File apk, Release release) throws Exception {
        if (!apk.isFile() || apk.length() == 0) {
            throw new IOException("The downloaded APK is empty");
        }
        if (!release.sha256.isEmpty()) {
            String actual = sha256(apk);
            if (!release.sha256.equalsIgnoreCase(actual)) {
                apk.delete();
                throw new IOException("APK checksum verification failed");
            }
        }
        PackageManager manager = context.getPackageManager();
        int flags = PackageManager.GET_SIGNATURES;
        if (Build.VERSION.SDK_INT >= 28) {
            flags |= PackageManager.GET_SIGNING_CERTIFICATES;
        }
        PackageInfo installed = manager.getPackageInfo(context.getPackageName(), flags);
        PackageInfo candidate = manager.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (candidate == null || !context.getPackageName().equals(candidate.packageName)) {
            apk.delete();
            throw new IOException("The APK package identity does not match A0 Lite");
        }
        long installedCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
        long candidateCode = Build.VERSION.SDK_INT >= 28 ? candidate.getLongVersionCode() : candidate.versionCode;
        if (candidateCode <= installedCode) {
            apk.delete();
            throw new IOException("The downloaded APK is not newer than the installed version");
        }
        Set<String> installedSigners = signatureDigests(installed);
        Set<String> candidateSigners = signatureDigests(candidate);
        Log.d(TAG, "signature installed=" + installedSigners + " candidate=" + candidateSigners);
        if (installedSigners.isEmpty() || candidateSigners.isEmpty()) {
            apk.delete();
            throw new IOException("Could not read the APK signing certificate");
        }
        if (!installedSigners.equals(candidateSigners)) {
            apk.delete();
            throw new IOException("The APK signing certificate does not match this installation");
        }
    }

    private static Set<String> signatureDigests(PackageInfo info) throws Exception {
        Signature[] signatures;
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            signatures = info.signingInfo.hasMultipleSigners()
                    ? info.signingInfo.getApkContentsSigners()
                    : info.signingInfo.getApkContentsSigners();
            if (signatures == null || signatures.length == 0) {
                signatures = info.signingInfo.getSigningCertificateHistory();
            }
        } else {
            signatures = info.signatures;
        }
        Set<String> result = new HashSet<>();
        if (signatures != null) {
            for (Signature signature : signatures) {
                result.add(hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())));
            }
        }
        return result;
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[BUFFER];
            int count;
            while ((count = input.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        return hex(digest.digest());
    }

    private static String hex(byte[] value) {
        StringBuilder result = new StringBuilder(value.length * 2);
        for (byte one : value) {
            result.append(String.format(Locale.US, "%02x", one & 0xff));
        }
        return result.toString();
    }

    private static String readLimited(InputStream stream, int limit) throws IOException {
        if (stream == null) {
            return "";
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder result = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (result.length() + line.length() + 1 > limit) {
                    throw new IOException("The update response is too large");
                }
                result.append(line).append('\n');
            }
            return result.toString();
        }
    }

    private static String errorMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }

    private void post(CheckCallback callback, Release release, boolean available, boolean cached, String error) {
        main.post(() -> callback.onResult(release, available, cached, error));
    }

    private void postProgress(DownloadCallback callback, long downloaded, long total) {
        main.post(() -> callback.onProgress(downloaded, total));
    }

    private void postComplete(DownloadCallback callback, File apk) {
        main.post(() -> callback.onComplete(apk));
    }

    private void postCancelled(DownloadCallback callback) {
        main.post(callback::onCancelled);
    }

    private void postError(DownloadCallback callback, String message) {
        main.post(() -> callback.onError(message));
    }
}
