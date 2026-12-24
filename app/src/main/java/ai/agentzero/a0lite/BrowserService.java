package ai.agentzero.a0lite;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/** Keeps the process alive while the service-owned browser controller has a WebView. */
public final class BrowserService extends Service {
    private static final String CHANNEL = "browser-control";
    private static final int NOTIFICATION_ID = 72;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable pendingStop;
    private static long keepAliveGeneration;
    private long instanceGeneration = -1;

    public static void keepAlive(Context context) {
        Context app = context.getApplicationContext();
        synchronized (BrowserService.class) {
            keepAliveGeneration++;
            if (pendingStop != null) {
                MAIN.removeCallbacks(pendingStop);
                pendingStop = null;
            }
        }
        Intent intent = new Intent(app, BrowserService.class);
        if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent);
        else app.startService(intent);
    }

    public static void stopWhenIdle(Context context) {
        Context app = context.getApplicationContext();
        synchronized (BrowserService.class) {
            if (pendingStop != null) MAIN.removeCallbacks(pendingStop);
            final long generation = keepAliveGeneration;
            pendingStop = () -> {
                synchronized (BrowserService.class) {
                    pendingStop = null;
                    if (generation != keepAliveGeneration) return;
                    BrowserController controller = BrowserController.active();
                    // A close can schedule this runnable just after a new open. Never stop
                    // a service whose page is present or still being created.
                    if (controller != null && (controller.hasPage() || controller.isOpening())) return;
                    app.stopService(new Intent(app, BrowserService.class));
                }
            };
            MAIN.postDelayed(pendingStop, 750);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        synchronized (BrowserService.class) {
            // If a newer keepAlive arrives before this instance is destroyed, its onDestroy
            // must not close the new page belonging to that newer request.
            instanceGeneration = keepAliveGeneration;
        }
        BrowserController.initialize(getApplicationContext());
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL, "Browser control", NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) manager.createNotificationChannel(channel);
        }
        startForeground(NOTIFICATION_ID, buildNotification());
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        synchronized (BrowserService.class) {
            instanceGeneration = keepAliveGeneration;
        }
        startForeground(NOTIFICATION_ID, buildNotification());
        return START_NOT_STICKY;
    }

    private Notification buildNotification() {
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Browser control")
                .setContentText("A browser page is open")
                .setOngoing(true)
                .build();
    }

    @Override public void onDestroy() {
        boolean current;
        synchronized (BrowserService.class) {
            current = instanceGeneration == keepAliveGeneration;
        }
        if (current) BrowserController.serviceStopped();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
