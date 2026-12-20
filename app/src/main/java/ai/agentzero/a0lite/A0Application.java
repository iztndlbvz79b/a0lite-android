package ai.agentzero.a0lite;

import android.app.Application;
import android.content.Intent;
import android.os.Build;
import android.os.Process;
import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Minimal process-safe startup and crash capture for the spike variant. */
public final class A0Application extends Application {
    @Override public void onCreate() {
        super.onCreate();
        if (!BuildConfig.APPLICATION_ID.endsWith(".spike")) return;
        writeMarker("Application.onCreate");
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            StringWriter trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            String text = "timestamp=" + System.currentTimeMillis() + "\n"
                    + "SDK_INT=" + Build.VERSION.SDK_INT + "\n"
                    + "SUPPORTED_ABIS=" + Arrays.toString(Build.SUPPORTED_ABIS) + "\n"
                    + "version=" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n\n"
                    + trace;
            writeCrash(text);
            try {
                Intent intent = new Intent(this, CrashActivity.class)
                        .putExtra(CrashActivity.EXTRA_TRACE, text.length() > 100_000 ? text.substring(0, 100_000) : text)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(intent);
            } catch (Throwable ignored) { }
            Process.killProcess(Process.myPid());
            System.exit(10);
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    private void writeMarker(String value) { append(new File(getFilesDir(), "spike-log.txt"), value); }
    private void writeCrash(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        write(new File(getFilesDir(), "spike-crash.txt"), bytes);
        File external = getExternalFilesDir(null);
        if (external != null) write(new File(external, "spike-crash.txt"), bytes);
    }
    private static void write(File file, byte[] bytes) { try { File parent=file.getParentFile(); if(parent!=null)parent.mkdirs(); try(FileOutputStream out=new FileOutputStream(file,false)){out.write(bytes);out.flush();}} catch(Throwable ignored){} }
    private static void append(File file, String line) { try { File parent=file.getParentFile(); if(parent!=null)parent.mkdirs(); try(FileOutputStream out=new FileOutputStream(file,true)){out.write((System.currentTimeMillis()+" "+line+"\n").getBytes(StandardCharsets.UTF_8));out.flush();}} catch(Throwable ignored){} }
}
