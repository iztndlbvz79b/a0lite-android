package ai.agentzero.a0lite;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import android.widget.Toast;

/** Speaks a reply with the phone's own voice engine. Call from the main thread. */
final class ReadAloud {
    private TextToSpeech engine;
    private boolean ready;
    private String waiting;

    boolean speaking() {
        return waiting != null || (ready && engine.isSpeaking());
    }

    void speak(Context context, String markdown) {
        waiting = plain(markdown);
        if (engine == null) {
            Context app = context.getApplicationContext();
            engine = new TextToSpeech(app, status -> {
                ready = status == TextToSpeech.SUCCESS;
                if (ready) {
                    flush();
                } else {
                    Toast.makeText(app, "No text-to-speech voice on this phone", Toast.LENGTH_SHORT).show();
                    close();
                }
            });
        } else if (ready) {
            flush();
        }
    }

    private void flush() {
        if (waiting == null) {
            return;
        }
        engine.stop();
        int max = TextToSpeech.getMaxSpeechInputLength() - 1;
        for (int at = 0; at < waiting.length(); at += max) { // long replies go in pieces
            engine.speak(waiting.substring(at, Math.min(waiting.length(), at + max)),
                    TextToSpeech.QUEUE_ADD, null, "reply" + at);
        }
        waiting = null;
    }

    /** Markdown marks and code blocks are noise when spoken. */
    static String plain(String markdown) {
        return markdown.replaceAll("(?s)```.*?```", " code block. ")
                .replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1")
                .replaceAll("https?://\\S+", " link ")
                .replaceAll("[*_`#>|]+", " ")
                .trim();
    }

    void stop() {
        waiting = null;
        if (engine != null) {
            engine.stop();
        }
    }

    void close() {
        stop();
        if (engine != null) {
            engine.shutdown();
            engine = null;
            ready = false;
        }
    }
}
