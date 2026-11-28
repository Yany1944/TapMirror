package io.github.yany1944.tapmirror;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * A touchpad with the gestures of a Windows laptop (Precision Touchpad defaults):
 * <ul>
 * <li>one finger moves the pointer; tap clicks; tap, then touch again and move to drag;</li>
 * <li>two fingers scroll (and keep gliding after a flick); pinch zooms; a two-finger tap right-clicks;
 * a sideways swipe goes Back or Forward (the mouse's side buttons), as in browsers on a laptop;</li>
 * <li>three fingers: swipe left or right to switch apps (the switcher stays open while the fingers are down),
 * up for Task View, down for the desktop, a tap opens Search;</li>
 * <li>four fingers: swipe left or right to switch virtual desktops, up and down as with three, a tap opens
 * the notification center.</li>
 * </ul>
 * Scrolling follows the touchpad speed setting.
 */
public class TouchpadView extends View {
    /** Over the screen picture: a pinch zooms the picture on the phone instead of the PC. */
    interface Pinch {
        void pinch(float factor, float focusX, float focusY);
    }

    interface Sink {
        void move(int dx, int dy);
        void scroll(int dy, int dx);
        void zoom(int delta);
        void button(String b, String state);
        void key(String key, String mods);
        void hold(String key, boolean down);
    }

    private static final long TAP_MS = 250;
    // after a tap the click waits this long: a touch in that time turns the tap into a held button
    private static final long DRAG_GAP_MS = 300;

    private static final int NONE = 0, SCROLL = 1, ZOOM = 2, SWITCHER = 3, DONE = 4, NAV = 5;

    private Sink sink;
    private float speed = 1f;
    private boolean natural = true;
    private boolean haptics = true;
    private boolean navSwipe = true;

    // two fingers sideways: Back / Forward, with an arrow that fills in once far enough
    private float navDx;
    private boolean navReached;
    private final android.graphics.Paint navPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Paint arrowPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

    private final float density, slop;
    private final Handler h = new Handler(Looper.getMainLooper());

    // the whole touch, from the first finger down to the last finger up
    private long downAt, lastTapAt, lastMoveAt;
    private int maxPointers;
    private boolean moved, dragging, clickPending;
    private final Runnable pendingClick = () -> {
        clickPending = false;
        if (sink != null) sink.button("l", "click");
    };
    private float downX, downY, lastX, lastY;
    private float restX, restY;

    // several fingers
    private int mode;
    private float startCx, startCy, lastCx, lastCy, startSpan, lastSpan;
    private float restSx, restSy, restZoom;
    private int switcherSteps;
    private VelocityTracker vt;

    // gliding after a two-finger flick (dp per ms)
    private float flingVx, flingVy;
    private long flingAt;
    private final Runnable fling = new Runnable() {
        @Override
        public void run() {
            long now = android.os.SystemClock.uptimeMillis();
            long dt = Math.max(1, now - flingAt);
            flingAt = now;
            // the same friction feel as a laptop: fast at first, then a soft stop
            float decay = (float) Math.pow(0.996, dt);
            flingVx *= decay;
            flingVy *= decay;
            scrollBy(flingVx * dt * density, flingVy * dt * density);
            if (Math.abs(flingVx) + Math.abs(flingVy) > 0.05f) h.postDelayed(this, 16);
        }
    };

    public TouchpadView(Context c, AttributeSet a) {
        super(c, a);
        density = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setHapticFeedbackEnabled(true);
        arrowPaint.setStyle(android.graphics.Paint.Style.STROKE);
        arrowPaint.setStrokeWidth(3 * density);
        arrowPaint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        arrowPaint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
    }

    @Override
    protected void onDraw(android.graphics.Canvas c) {
        super.onDraw(c);
        if (mode != NAV) return;
        float progress = Math.min(1f, Math.abs(navDx) / navThreshold());
        boolean back = navDx > 0; // fingers to the right: back, as in browsers
        float r = 26 * density;
        float cyy = getHeight() / 2f;
        float x = back ? -r + progress * (r + 28 * density) : getWidth() + r - progress * (r + 28 * density);
        int accent = getContext().getColor(R.color.accent);
        navPaint.setColor(navReached ? accent : getContext().getColor(R.color.fill_pressed));
        c.drawCircle(x, cyy, r, navPaint);
        arrowPaint.setColor(navReached ? getContext().getColor(R.color.on_accent) : accent);
        float a = 8 * density, d = back ? 1 : -1;
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(x + d * a * 0.4f, cyy - a);
        path.lineTo(x - d * a * 0.6f, cyy);
        path.lineTo(x + d * a * 0.4f, cyy + a);
        c.drawPath(path, arrowPaint);
    }

    void setSink(Sink s) { sink = s; }
    void setSpeed(float s) { speed = s; }
    void setNatural(boolean n) { natural = n; }
    void setHaptics(boolean on) { haptics = on; }
    void setNavSwipe(boolean on) { navSwipe = on; }
    void setPinch(Pinch p) { pinch = p; }
    /** Cursor only: touching moves the pointer but never clicks; clicks come from buttons. */
    void setMoveOnly(boolean on) { moveOnly = on; }

    private boolean moveOnly;

    private Pinch pinch;

    private float navThreshold() { return 110 * density; }

    private void tick() {
        if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private float cx(MotionEvent e) {
        float s = 0;
        int n = e.getPointerCount();
        for (int i = 0; i < n; i++) s += e.getX(i);
        return s / n;
    }

    private float cy(MotionEvent e) {
        float s = 0;
        int n = e.getPointerCount();
        for (int i = 0; i < n; i++) s += e.getY(i);
        return s / n;
    }

    private float span(MotionEvent e) {
        if (e.getPointerCount() < 2) return 0;
        return (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
    }

    /** Finger travel in pixels to wheel units: 1 dp is about a quarter notch at normal speed. */
    private void scrollBy(float dxPx, float dyPx) {
        float k = 120f / (4f * density) * speed * (natural ? 1 : -1);
        restSy += dyPx * k;
        restSx += -dxPx * k;
        int sy = (int) restSy, sx = (int) restSx;
        if (sy != 0 || sx != 0) {
            restSy -= sy;
            restSx -= sx;
            sink.scroll(sy, sx);
        }
    }

    private void startMulti(MotionEvent e) {
        startCx = lastCx = cx(e);
        startCy = lastCy = cy(e);
        startSpan = lastSpan = span(e);
        restSx = restSy = restZoom = 0;
        if (vt != null) vt.clear();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (sink == null) return false;
        getParent().requestDisallowInterceptTouchEvent(true); // the page would scroll otherwise
        int n = e.getPointerCount();
        if (vt == null) vt = VelocityTracker.obtain();

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                h.removeCallbacks(fling); // a touch stops the glide, like on a laptop
                downAt = lastMoveAt = e.getEventTime();
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                maxPointers = 1;
                moved = false;
                mode = NONE;
                restX = restY = 0;
                vt.clear();
                if (!moveOnly && clickPending && downAt - lastTapAt < DRAG_GAP_MS) {
                    // tap, then touch again: the tap's click becomes a held button (drag, select, hold),
                    // like a laptop touchpad. No click goes out first, so Windows doesn't see a double click.
                    h.removeCallbacks(pendingClick);
                    clickPending = false;
                    dragging = true;
                    sink.button("l", "down");
                    tick();
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (dragging) { // a second finger ends a drag
                    dragging = false;
                    sink.button("l", "up");
                }
                if (n > maxPointers) {
                    maxPointers = n;
                    mode = NONE;
                    startMulti(e);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (maxPointers >= 2) {
                    if (n == maxPointers) multiMove(e, n);
                    break;
                }
                onePointerMove(e);
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                // fewer fingers: the gesture of the most fingers stays until all are up
                if (mode == NAV) {
                    finishNav();
                } else if (mode == SCROLL && n - 1 < 2) {
                    startFling();
                    mode = DONE; // the glide has started; the last finger up must not start another
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                finish(e);
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    sink.button("l", "up");
                }
                if (mode == SWITCHER) sink.hold("alt", false);
                mode = NONE;
                invalidate();
                break;
        }
        return true;
    }

    private void onePointerMove(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        float dx = x - lastX, dy = y - lastY;
        lastX = x;
        lastY = y;
        if (!moved && Math.hypot(x - downX, y - downY) > slop) moved = true;
        if (!moved) return;
        // faster fingers go further, like a real touchpad
        long dt = Math.max(4, e.getEventTime() - lastMoveAt);
        lastMoveAt = e.getEventTime();
        float v = (float) Math.hypot(dx, dy) / density / dt; // dp per ms
        float accel = 1f + Math.min(2.2f, v * 0.9f);
        float f = speed * 2.4f * accel / density;
        restX += dx * f;
        restY += dy * f;
        int sx = (int) restX, sy = (int) restY;
        if (sx != 0 || sy != 0) {
            restX -= sx;
            restY -= sy;
            sink.move(sx, sy);
        }
    }

    private void multiMove(MotionEvent e, int n) {
        float x = cx(e), y = cy(e);
        float dx = x - lastCx, dy = y - lastCy;
        lastCx = x;
        lastCy = y;
        float tx = x - startCx, ty = y - startCy;
        float travel = (float) Math.hypot(tx, ty);
        if (travel > slop) moved = true;

        if (n == 2) {
            float sp = span(e);
            if (mode == NONE) {
                // pinch if the fingers move apart or together more than the pair moves
                if (Math.abs(sp - startSpan) > 28 * density && Math.abs(sp - startSpan) > travel) {
                    mode = ZOOM;
                    moved = true;
                } else if (travel > slop) {
                    // clearly sideways: Back / Forward like a laptop in a browser; otherwise scroll
                    mode = navSwipe && Math.abs(tx) > 2.2f * Math.abs(ty) ? NAV : SCROLL;
                    navReached = false;
                }
            }
            if (mode == NAV) {
                navDx = x - startCx;
                boolean reached = Math.abs(navDx) >= navThreshold();
                if (reached && !navReached) tick(); // a tick when it would go back, like the arrow filling in
                navReached = reached;
                invalidate();
            } else if (mode == SCROLL) {
                vt.addMovement(e);
                scrollBy(dx, dy);
            } else if (mode == ZOOM && sp > 0 && lastSpan > 0 && pinch != null) {
                pinch.pinch(sp / lastSpan, x, y);
            } else if (mode == ZOOM && sp > 0 && lastSpan > 0) {
                restZoom += (float) Math.log(sp / lastSpan) * 700f;
                int z = (int) restZoom;
                if (Math.abs(z) >= 40) {
                    restZoom -= z;
                    sink.zoom(z);
                }
            }
            lastSpan = sp;
            return;
        }

        // three or four fingers: a swipe, decided once the fingers have travelled far enough
        float far = 40 * density;
        if (mode == NONE && travel > far) {
            boolean horizontal = Math.abs(tx) > Math.abs(ty);
            if (horizontal && n == 3) {
                // Alt stays down: the switcher stays open while the fingers move
                mode = SWITCHER;
                switcherSteps = 0;
                sink.hold("alt", true);
                sink.key("tab", tx > 0 ? "" : "shift");
                startCx = x;
                tick();
            } else {
                mode = DONE;
                if (horizontal) sink.key(tx > 0 ? "right" : "left", "ctrl,win"); // next / previous desktop
                else if (ty < 0) sink.key("tab", "win"); // Task View
                else sink.key("d", "win"); // desktop
                tick();
            }
        } else if (mode == SWITCHER) {
            // every 70 dp moves the selection one app further
            int steps = (int) ((x - startCx) / (70 * density));
            while (switcherSteps < steps) { sink.key("tab", ""); switcherSteps++; }
            while (switcherSteps > steps) { sink.key("tab", "shift"); switcherSteps--; }
            sink.hold("alt", true); // news for the PC's safety timer
        }
    }

    /** Back (mouse button 4) or Forward (button 5): browsers, Explorer and many apps use them for history. */
    private void finishNav() {
        if (navReached) sink.button(navDx > 0 ? "x1" : "x2", "click");
        navReached = false;
        navDx = 0;
        mode = DONE;
        invalidate();
    }

    private void startFling() {
        h.removeCallbacks(fling);
        vt.computeCurrentVelocity(1); // px per ms
        float vx = vt.getXVelocity() / density, vy = vt.getYVelocity() / density;
        if (Math.hypot(vx, vy) < 0.3f) return;
        flingVx = vx;
        flingVy = vy;
        flingAt = android.os.SystemClock.uptimeMillis();
        h.postDelayed(fling, 16);
    }

    private void finish(MotionEvent e) {
        long held = e.getEventTime() - downAt;
        boolean tap = !moved && held < TAP_MS * 2;
        if (dragging) {
            dragging = false;
            sink.button("l", "up");
            // a quick second tap without moving: that was a double tap, so a double click
            if (tap && held < TAP_MS) sink.button("l", "click");
            lastTapAt = 0;
        } else if (mode == SWITCHER) {
            sink.hold("alt", false); // picks the selected app
        } else if (mode == NAV) {
            finishNav();
        } else if (mode == SCROLL) {
            startFling();
        } else if (tap && !moveOnly) {
            switch (maxPointers) {
                case 1:
                    clickPending = true;
                    h.postDelayed(pendingClick, DRAG_GAP_MS);
                    lastTapAt = e.getEventTime();
                    tick();
                    break;
                case 2:
                    sink.button("r", "click");
                    tick();
                    break;
                case 3:
                    sink.key("s", "win"); // Search
                    tick();
                    break;
                case 4:
                    sink.key("a", "win"); // notification center / quick settings
                    tick();
                    break;
            }
        }
        if (maxPointers > 1) lastTapAt = 0;
        mode = NONE;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        h.removeCallbacks(fling);
        if (vt != null) {
            vt.recycle();
            vt = null;
        }
    }

    /** Stops a glide in progress, e.g. when the tab closes. */
    void stop() {
        h.removeCallbacks(fling);
        // a click waiting for a possible drag still belongs to the user
        if (clickPending) {
            h.removeCallbacks(pendingClick);
            pendingClick.run();
        }
    }
}
