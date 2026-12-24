package ai.agentzero.a0lite;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Build;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.nio.charset.StandardCharsets;

/** Standalone crash screen: no app theme, Python, or MainActivity dependencies. */
public final class CrashActivity extends Activity {
    public static final String EXTRA_TRACE = "trace";
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        String text = getIntent().getStringExtra(EXTRA_TRACE);
        if (text == null || text.length() > 100_000) text = read(new File(getFilesDir(), "spike-crash.txt"));
        text = appendLogcat(text == null ? "No crash trace available" : text);
        final String report = text;
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(16,16,16,16);
        TextView view = new TextView(this); view.setText(report); view.setTextIsSelectable(true); view.setTypeface(Typeface.MONOSPACE); view.setTextSize(12); view.setTextColor(0xff202020);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(view); root.addView(scroll, new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout buttons = new LinearLayout(this);
        Button copy = new Button(this); copy.setText("Copy report"); copy.setOnClickListener(v -> { ClipboardManager cm=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE); cm.setPrimaryClip(ClipData.newPlainText("Spike crash report", report)); Toast.makeText(this,"Copied",Toast.LENGTH_SHORT).show(); }); buttons.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        Button share = new Button(this); share.setText("Share"); share.setOnClickListener(v -> { Intent send=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report); startActivity(Intent.createChooser(send,"Share crash report")); }); buttons.addView(share,new LinearLayout.LayoutParams(0,-2,1));
        Button close = new Button(this); close.setText("Close"); close.setOnClickListener(v -> finish()); buttons.addView(close,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(buttons); setContentView(root);
    }
    private String read(File file) { try { return SpikeIO.readText(file, StandardCharsets.UTF_8); } catch(Throwable e) { return null; } }
    private String appendLogcat(String base) {
        try { Process p=new ProcessBuilder("logcat","-d","-t","400").redirectErrorStream(true).start(); if(!p.waitFor(3,java.util.concurrent.TimeUnit.SECONDS)){p.destroyForcibly();return base+"\nlogcat: timeout";} String all=new String(SpikeIO.readAll(p.getInputStream()),StandardCharsets.UTF_8); String pid=String.valueOf(android.os.Process.myPid()); StringBuilder own=new StringBuilder(); for(String line:all.split("\\n")){if(line.contains(pid))own.append(line).append('\n');} return base+"\n\nLOGCAT (pid "+pid+")\n"+own; } catch(Throwable e){return base+"\nlogcat: "+e;}
    }
}
