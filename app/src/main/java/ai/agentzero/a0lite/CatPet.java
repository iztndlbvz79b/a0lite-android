package ai.agentzero.a0lite;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.Random;

/**
 * The pixel cat that lives along the bottom of the chat. It strolls (briskly while a reply is
 * being written, now and then otherwise), hops when tapped, purrs when held, and can be dragged
 * and dropped. It sits still when motion is off.
 */
public final class CatPet extends View {

    private static final String[] TEAR = {".#.", ".#.", "###", ".#."};
    private static final String[] HEART = {".#.#.", "#####", "#####", ".###.", "..#.."};
    private static final long HOP_MS = 420;
    private static final long PURR_MS = 2200;
    private static final long NAP_AFTER_MS = 25000;
    private static final long SQUASH_MS = 160;
    private static final String[] ZED = {"####", "..#.", ".#..", "####"};

    private final PixelCat cat = new PixelCat(true);
    private final Paint heart = new Paint();
    private final Random random = new Random();
    private final float dp;
    private final int slop;

    private boolean busy;
    private boolean typing;
    private long sadUntil;
    private final Paint mood = new Paint();

    void typing(boolean active) {
        typing = active;
        invalidate();
    }

    void result(boolean success) {
        long now = SystemClock.uptimeMillis();
        sadUntil = success ? 0 : now + PURR_MS;
        purrUntil = success ? now + PURR_MS : 0;
        if (success) cat.pet(PURR_MS);
        invalidate();
        postInvalidateDelayed(PURR_MS);
    }

    private boolean placed;
    private boolean dragging;
    private boolean longPressed;
    private float x = -1;      // left edge inside the parent
    private float lift;        // height above the floor, px
    private float fall;        // falling speed, px per second
    private float goal = -1;   // where the stroll ends, or -1 when sitting
    private boolean facingLeft;
    private long nextStroll;
    private long hopStart;
    private long purrUntil;
    private long awakeSince = SystemClock.uptimeMillis(); // a long quiet spell ends in a nap
    private long nextCheer;
    private final Paint zed = new Paint();
    private long last;
    private float downX, downY, startX, startLift;

    private final Runnable purr = () -> {
        longPressed = true;
        goal = -1;
        purrUntil = SystemClock.uptimeMillis() + PURR_MS;
        cat.pet(PURR_MS);
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        invalidate();
    };

    public CatPet(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = context.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        heart.setColor(0xFFE59AA6);
        zed.setColor(0xFF9C9CA3);
        setClickable(true);
    }

    /** A reply started or finished: a little hop, and a livelier walk while it runs. */
    void setBusy(boolean on) {
        if (busy == on) {
            return;
        }
        busy = on;
        awakeSince = SystemClock.uptimeMillis();
        nextCheer = awakeSince + 2500;
        nextStroll = SystemClock.uptimeMillis() + 300;
        if (Motion.enabled(getContext()) && !dragging) {
            hopStart = SystemClock.uptimeMillis();
        }
        invalidate();
    }

    private float room() {
        View parent = (View) getParent();
        return Math.max(0, parent.getWidth() - getWidth() - 16 * dp);
    }

    private void step(long now) {
        float seconds = last == 0 ? 0 : Math.min(0.05f, (now - last) / 1000f);
        last = now;
        float max = 8 * dp + room();
        if (!placed) {
            placed = true;
            x = max; // starts at the right, out of the way of the text
            nextStroll = now + 1500;
        }
        x = Math.max(8 * dp, Math.min(max, x));
        if (dragging) {
            return;
        }
        if (lift > 0) {
            fall += 1800 * dp * seconds;
            lift -= fall * seconds;
            if (lift <= 0) {
                lift = 0;
                fall = 0;
                hopStart = now; // a small bounce on landing
            }
            return;
        }
        if (!Motion.enabled(getContext()) || now < purrUntil) {
            goal = -1;
            return;
        }
        if (asleep(now)) {
            goal = -1;
            return;
        }
        if (busy && now >= nextCheer) { // an excited hop now and then while the reply comes
            hopStart = now;
            nextCheer = now + 2000 + random.nextInt(2500);
        }
        if (goal < 0 && now >= nextStroll) {
            goal = 8 * dp + random.nextFloat() * room();
            facingLeft = goal < x;
            if (random.nextInt(3) == 0) {
                hopStart = now; // sets off with a pounce
            }
        }
        if (goal >= 0) {
            float move = (busy ? 70 : 30) * dp * seconds;
            if (Math.abs(goal - x) <= move) {
                x = goal;
                goal = -1;
                nextStroll = now + (busy ? 400 + random.nextInt(900) : 5000 + random.nextInt(7000));
            } else {
                x += goal < x ? -move : move;
            }
        }
    }

    private boolean asleep(long now) {
        return !busy && !dragging && now - awakeSince > NAP_AFTER_MS;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        step(now);
        setTranslationX(x);
        setTranslationY(-lift);

        boolean moving = Motion.enabled(getContext());
        int size = Math.round(32 * dp);
        int left = (getWidth() - size) / 2;
        float hop = 0;
        long since = now - hopStart;
        if (moving && since < HOP_MS) {
            hop = (float) Math.sin(Math.PI * since / HOP_MS) * 12 * dp;
        }
        boolean walking = goal >= 0 && !dragging;
        float bob = walking ? Math.abs((float) Math.sin(now / 95.0)) * 3 * dp : 0;
        int top = Math.round(getHeight() - size - hop - bob);

        boolean napping = moving && asleep(now);
        if (napping) {
            cat.pet(400); // eyes stay shut
        }

        canvas.save();
        float cx = left + size / 2f;
        float floor = top + size;
        if (walking) {
            canvas.rotate((float) Math.sin(now / 95.0) * 6, cx, floor);
        } else if (dragging) {
            canvas.rotate((float) Math.sin(now / 120.0) * 10, cx, top);
        }
        if (facingLeft) {
            canvas.scale(-1, 1, cx, floor); // the tail trails behind
        }
        if (napping) { // slow breathing
            float breath = (float) Math.sin(now / 600.0) * 0.04f;
            canvas.scale(1 - breath, 1 + breath - 0.08f, cx, floor);
        } else if (moving && since >= HOP_MS && since < HOP_MS + SQUASH_MS) {
            float squash = (float) Math.sin(Math.PI * (since - HOP_MS) / SQUASH_MS) * 0.18f;
            canvas.scale(1 + squash, 1 - squash, cx, floor); // lands softly
        }
        cat.setBounds(left, top, left + size, top + size);
        cat.draw(canvas);
        if (now < sadUntil) {
            mood.setColor(0xFF65B9FF);
            drawPixels(canvas, TEAR, left + 7 * dp, top + 12 * dp, dp, mood);
            drawPixels(canvas, TEAR, left + 17 * dp, top + 12 * dp, dp, mood);
        } else if (typing) {
            mood.setColor(0xFF444450);
            canvas.drawRect(left, floor - 7 * dp, left + 24 * dp, floor, mood);
            mood.setColor(0xFFE6E7ED);
            for (int i = 0; i < 5; i++) {
                float key = left + (2 + 4 * i) * dp;
                float y = floor - (moving && (now / 200) % 5 == i ? 3 : 5) * dp;
                canvas.drawRect(key, y, key + 2 * dp, y + 2 * dp, mood);
            }
        }
        canvas.restore();

        if (napping) {
            for (int i = 0; i < 2; i++) {
                float p = ((now % 2400) / 2400f + i / 2f) % 1f;
                zed.setAlpha(Math.round(255 * (1 - p)));
                drawPixels(canvas, ZED, cx + (8 + p * 8) * dp, top - p * 18 * dp, (1.2f + p) * dp, zed);
            }
        }

        if (now < purrUntil) {
            float t = 1f - (purrUntil - now) / (float) PURR_MS;
            for (int i = 0; i < 3; i++) {
                float p = (t * 2 + i / 3f) % 1f;
                heart.setAlpha(moving ? Math.round(255 * (1 - p)) : 255);
                drawPixels(canvas, HEART, cx + (i - 1) * 13 * dp,
                        top - (moving ? p * 16 * dp : 6 * dp), 1.6f * dp, heart);
            }
        }

        if (moving && (walking || dragging || lift > 0 || since < HOP_MS + SQUASH_MS || now < purrUntil)) {
            postInvalidateOnAnimation();
        } else if (moving) {
            last = 0;
            postInvalidateDelayed(napping ? 60 : 200); // sitting or napping
        } else if (now < purrUntil) {
            postInvalidateDelayed(purrUntil - now);
        }
    }

    private void drawPixels(Canvas canvas, String[] art, float cx, float top, float cell,
            Paint paint) {
        for (int y = 0; y < art.length; y++) {
            for (int i = 0; i < art[y].length(); i++) {
                if (art[y].charAt(i) == '#') {
                    float l = cx + (i - art[y].length() / 2f) * cell;
                    canvas.drawRect(l, top + y * cell, l + cell, top + (y + 1) * cell, paint);
                }
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (event.getY() < getHeight() - 40 * dp) {
                    return false; // the headroom above the cat belongs to the chat
                }
                getParent().requestDisallowInterceptTouchEvent(true);
                awakeSince = SystemClock.uptimeMillis();
                downX = event.getRawX();
                downY = event.getRawY();
                startX = x;
                startLift = lift;
                longPressed = false;
                postDelayed(purr, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getRawX() - downX;
                float dy = event.getRawY() - downY;
                if (!dragging && Math.hypot(dx, dy) > slop) {
                    dragging = true;
                    goal = -1;
                    removeCallbacks(purr);
                }
                if (dragging) {
                    facingLeft = startX + dx < x;
                    x = startX + dx;
                    float ceiling = Math.max(0, ((View) getParent()).getHeight() - getHeight());
                    lift = Math.max(0, Math.min(ceiling, startLift - dy));
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(purr);
                if (!dragging && !longPressed) {
                    performClick();
                }
                release();
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(purr);
                release();
                return true;
            default:
                return true;
        }
    }

    private void release() {
        dragging = false;
        awakeSince = SystemClock.uptimeMillis();
        fall = 0;
        last = 0;
        nextStroll = SystemClock.uptimeMillis() + 2000;
        if (!Motion.enabled(getContext())) {
            lift = 0;
        }
        invalidate();
    }

    @Override
    public boolean performClick() {
        super.performClick();
        long now = SystemClock.uptimeMillis();
        goal = -1;
        hopStart = now;
        purrUntil = now + PURR_MS / 2;
        cat.pet(PURR_MS / 2);
        nextStroll = now + 2000;
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        invalidate();
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(purr);
        super.onDetachedFromWindow();
    }
}
