package ai.agentzero.a0lite;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;

/**
 * The four subtle UI sounds: tap, send, success, error. The WAVs are synthesized
 * by tools/gen_sounds.py (44.1 kHz, 16-bit, mono, res/raw) and one SoundPool plays
 * them quietly on the sonification stream. They complement the visual touch halo
 * (TouchFeedback), never replace it, and every call site is a confirmed event.
 *
 * Lifecycle: MainActivity.onCreate calls init(), onDestroy calls release(). Every
 * Activity instance (theme change and rotation recreate) therefore gets exactly one
 * pool and no pool outlives its Activity. The pool is static so the hooks stay
 * one-liners, but every method tolerates a null, released or still-loading pool:
 * playing is best effort and can never crash or play after release.
 *
 * The Settings > Sounds switch (prefs "ui"/"sounds", default on) is read at play
 * time, so toggling takes effect at once with no restart.
 */
final class Sounds {

    static final int TAP = 0;
    static final int SEND = 1;
    static final int SUCCESS = 2;
    static final int ERROR = 3;

    static final String PREF_SOUNDS = "sounds"; // boolean in Theme.PREFS, default true

    private static final int COUNT = 4;
    private static final float VOLUME = 0.35f;         // subtle beside the halo
    private static final long TAP_GAP_MS = 60;         // fast taps never stack into a buzz
    private static final long ERROR_HOLDOFF_MS = 1500; // a success right after an error stays quiet
    private static final int[] RAW = {R.raw.tap, R.raw.send, R.raw.success, R.raw.error};

    private static SoundPool pool; // guarded by the class lock; null outside onCreate..onDestroy
    private static final int[] SAMPLES = new int[COUNT];
    private static final boolean[] READY = new boolean[COUNT];
    private static long lastTapAt;
    private static long lastErrorAt;

    private Sounds() {
    }

    /** Build the pool and preload the four sounds: call once from onCreate. */
    static synchronized void init(Context context) {
        releaseLocked(); // defensive: never hold two pools at once
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        SoundPool fresh = new SoundPool.Builder().setMaxStreams(4).setAudioAttributes(attrs).build();
        fresh.setOnLoadCompleteListener((p, sampleId, status) -> {
            synchronized (Sounds.class) {
                if (p != pool) {
                    return; // a late callback from a pool that was released on a recreate: not ours
                }
                for (int i = 0; i < COUNT; i++) {
                    if (SAMPLES[i] == sampleId && sampleId != 0) {
                        READY[i] = status == 0; // a failed load keeps that sound silent
                    }
                }
            }
        });
        pool = fresh;
        Context app = context.getApplicationContext(); // resources only: no Activity held
        for (int i = 0; i < COUNT; i++) {
            SAMPLES[i] = fresh.load(app, RAW[i], 1); // async: READY flips when it lands
        }
    }

    /** Free the pool: call from onDestroy so a recreate never leaks one. */
    static synchronized void release() {
        releaseLocked();
    }

    private static void releaseLocked() {
        SoundPool old = pool;
        pool = null;
        for (int i = 0; i < COUNT; i++) {
            SAMPLES[i] = 0;
            READY[i] = false;
        }
        if (old != null) {
            try {
                old.release();
            } catch (Throwable ignored) {
                // teardown is best effort, like the WebView's
            }
        }
    }

    /**
     * Play one sound if the persisted switch allows it. Never throws: a released or
     * still-loading pool is silence. Taps are throttled, and a success inside the
     * error hold-off is dropped so one bad moment never dings twice.
     */
    static synchronized void play(Context context, int sound) {
        if (context == null || sound < 0 || sound >= COUNT) {
            return;
        }
        if (!context.getSharedPreferences(Theme.PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_SOUNDS, true)) {
            return; // switched off in Settings: read here, so no restart is needed
        }
        long now = SystemClock.uptimeMillis();
        if (sound == TAP && now - lastTapAt < TAP_GAP_MS) {
            return;
        }
        if (sound == SUCCESS && now - lastErrorAt < ERROR_HOLDOFF_MS) {
            return; // the error that just sounded is this moment's real outcome
        }
        if (sound == TAP) {
            lastTapAt = now;
        }
        if (sound == ERROR) {
            lastErrorAt = now;
        }
        SoundPool p = pool;
        if (p == null || !READY[sound]) {
            return;
        }
        p.play(SAMPLES[sound], VOLUME, VOLUME, 1, 0, 1f);
    }
}
