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

/** Keeps TerminalEngine work alive while Android allows the app in the background. */
public final class TerminalService extends Service {
    private static final String CHANNEL = "terminal-work";
    private static final int NOTIFICATION_ID = 71;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable pendingStop;

    public static void keepAlive(Context context) {
        synchronized (TerminalService.class) {
            if (pendingStop != null) {
                MAIN.removeCallbacks(pendingStop);
                pendingStop = null;
            }
        }
        Intent intent = new Intent(context, TerminalService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    public static void stopWhenIdle(Context context) {
        Context app = context.getApplicationContext();
        synchronized (TerminalService.class) {
            if (pendingStop != null) MAIN.removeCallbacks(pendingStop);
            pendingStop = () -> {
                synchronized (TerminalService.class) { pendingStop = null; }
                app.stopService(new Intent(app, TerminalService.class));
            };
            MAIN.postDelayed(pendingStop, 750);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL, "Terminal work", NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) manager.createNotificationChannel(channel);
        }
        startForeground(NOTIFICATION_ID, buildNotification());
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, buildNotification());
        return START_NOT_STICKY;
    }

    private Notification buildNotification() {
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Built-in Terminal")
                .setContentText("Terminal work is running")
                .setOngoing(true)
                .build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
