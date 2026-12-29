package ai.agentzero.a0lite;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;

/** The pixel pet (a cat in four colours, or a dog): home mark, chat pet and thinking mark. */
final class PixelCat extends Drawable implements Runnable {
    static final String PREF_STYLE = "thinking_style"; // "classic" (default) | one of LOOKS
    static final String[] LOOKS = {"classic", "pixel", "ginger", "black", "white", "dog"};
    static final String[] LOOK_NAMES = {"Classic: soft pulse", "Pixel: grey cat",
        "Pixel: ginger cat", "Pixel: black cat", "Pixel: white cat", "Pixel: dog"};
    static String look = "pixel"; // every pet drawn in the app uses it

    static String lookName(String style) {
        for (int i = 0; i < LOOKS.length; i++) {
            if (LOOKS[i].equals(style)) {
                return LOOK_NAMES[i];
            }
        }
        return LOOK_NAMES[0];
    }

    // outline, body, light, eye
    private static int[] colours() {
        switch (look) {
            case "ginger": return new int[] {0xFF8A4F22, 0xFFE08A3C, 0xFFF6D3A8, 0xFF18181A};
            case "black": return new int[] {0xFF6A6A72, 0xFF2C2C31, 0xFF4A4A52, 0xFFE8C547};
            case "white": return new int[] {0xFF8A8A92, 0xFFE8E8EC, 0xFFFFFFFF, 0xFF18181A};
            case "dog": return new int[] {0xFF6B4A32, 0xFFC08A5A, 0xFFEBD3B5, 0xFF18181A};
            default: return new int[] {0xFF55555C, 0xFF9C9CA3, 0xFFD6D6DA, 0xFF18181A};
        }
    }

    // floppy ears and a muzzle; the body below row 8 is shared with the cat
    private static final String[] DOG_HEAD = {
        "............",
        "..oooooooo..",
        ".oggggggggo.",
        "ooggggggggoo",
        "ooogeggegooo",
        "ooogeggegooo",
        "oooglooglooo",
        "..ogllppgo..",
    };
    static final int COLUMNS = 16;

    // o outline, g grey, l light grey, e eye, p pink
    private static final String[] BODY = {
        ".oo......oo.",
        ".ogo....ogo.",
        ".opgoooogpo.",
        ".oggggggggo.",
        ".ogeggggego.",
        ".ogeggggego.",
        ".ogglpplggo.",
        "..ogllllgo..",
        "...oooooo...",
        "..oggllggo..",
        ".ogggllgggo.",
        ".ogggllgggo.",
        ".oglggggglo.",
        ".oglooooglo.",
        "..oooooooo..",
    };
    private static final int TAIL_ROW = 8;
    private static final String[] TAIL_UP =
        {"..oo.", ".oggo", "..ogo", "..ogo", ".oggo", "oggo.", "ooo.."};
    private static final String[] TAIL_DOWN =
        {".....", ".....", "..oo.", ".oggo", ".ogo.", "oggo.", "ooo.."};
    private static final long FRAME_MS = 200;

    private final Paint paint = new Paint(); // no anti-alias: the edges stay crisp
    private final boolean animate;

    private long happyUntil;

    /** Closes the eyes happily for a moment: the cat is being petted. */
    void pet(long ms) {
        happyUntil = SystemClock.uptimeMillis() + ms;
        invalidateSelf();
    }

    PixelCat(boolean animate) {
        this.animate = animate;
    }

    @Override
    public void draw(Canvas canvas) {
        long frame = animate ? SystemClock.uptimeMillis() / FRAME_MS : 0;
        boolean blink = SystemClock.uptimeMillis() < happyUntil || (animate && frame % 18 == 17);
        String[] tail = animate && (frame / 3) % 2 == 1 ? TAIL_DOWN : TAIL_UP;
        int cell = Math.max(1, Math.min(getBounds().width(), getBounds().height()) / COLUMNS);
        int left = getBounds().centerX() - cell * COLUMNS / 2;
        int top = getBounds().centerY() - cell * BODY.length / 2;
        for (int y = 0; y < BODY.length; y++) {
            String row = "dog".equals(look) && y < DOG_HEAD.length ? DOG_HEAD[y] : BODY[y];
            paintRow(canvas, row, left, top + y * cell, cell, y, blink);
            int t = y - TAIL_ROW;
            if (t >= 0 && t < tail.length) {
                paintRow(canvas, tail[t], left + 11 * cell, top + y * cell, cell, y, false);
            }
        }
        if (animate) {
            unscheduleSelf(this);
            scheduleSelf(this, (frame + 1) * FRAME_MS);
        }
    }

    private void paintRow(Canvas canvas, String row, int left, int top, int cell, int y,
            boolean blink) {
        for (int x = 0; x < row.length(); x++) {
            char c = row.charAt(x);
            if (c == '.' || c == ' ') {
                continue;
            }
            if (blink && c == 'e') {
                c = y == 5 ? 'o' : 'g'; // lids down: a single dark line
            }
            int[] tint = colours();
            paint.setColor(c == 'o' ? tint[0] : c == 'l' ? tint[2]
                    : c == 'e' ? tint[3] : c == 'p' ? 0xFFE59AA6 : tint[1]);
            canvas.drawRect(left + x * cell, top, left + (x + 1) * cell, top + cell, paint);
        }
    }

    @Override
    public void run() {
        invalidateSelf(); // draw() books the next frame, so a hidden view stops by itself
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
