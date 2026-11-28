package io.github.yany1944.tapmirror;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * The PC screen picture. It only shows: control goes through a touchpad laid over it, which moves
 * the cursor from where it is, like a laptop touchpad. A pinch zooms the picture here on the phone,
 * and a zoomed picture follows the cursor so it stays in view.
 */
public class ScreenView extends View {
    private Bitmap frame;
    private int screenW = 16, screenH = 9;

    // zoom 1 = the whole screen fits; up to 5
    private float zoom = 1f, panX, panY;
    private float cursorX = -1, cursorY = -1; // 0..1 across the picture, -1 = hidden
    private final Matrix m = new Matrix();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    public ScreenView(Context c, AttributeSet a) {
        super(c, a);
    }

    /** A new frame and where the cursor is on it (0..10000, 65535 = hidden). */
    void setFrame(Bitmap b, int sw, int sh, int cx, int cy) {
        frame = b;
        screenW = sw;
        screenH = sh;
        if (cx <= 10000 && cy <= 10000) {
            cursorX = cx / 10000f;
            cursorY = cy / 10000f;
            follow();
        }
        invalidate();
    }

    void clear() {
        frame = null;
        invalidate();
    }

    /** Height for a given width, keeping the PC screen's shape. */
    int heightFor(int width) {
        return (int) ((long) width * screenH / Math.max(1, screenW));
    }

    /** Pinch: zoom by {@code factor} around a point of the view. */
    void zoomBy(float factor, float fx, float fy) {
        if (frame == null) return;
        float old = zoom;
        zoom = Math.max(1f, Math.min(5f, zoom * factor));
        float k = zoom / old;
        panX = fx - (fx - panX) * k;
        panY = fy - (fy - panY) * k;
        clampPan();
        invalidate();
    }

    private float baseScale() {
        if (frame == null) return 1;
        return Math.min(getWidth() / (float) frame.getWidth(), getHeight() / (float) frame.getHeight());
    }

    private void clampPan() {
        if (frame == null) return;
        float s = baseScale() * zoom;
        float w = frame.getWidth() * s, h = frame.getHeight() * s;
        panX = w <= getWidth() ? (getWidth() - w) / 2 : Math.max(getWidth() - w, Math.min(0, panX));
        panY = h <= getHeight() ? (getHeight() - h) / 2 : Math.max(getHeight() - h, Math.min(0, panY));
    }

    /** When zoomed, moves the picture so the cursor stays away from the edges. */
    private void follow() {
        if (frame == null || zoom <= 1f || cursorX < 0) return;
        float s = baseScale() * zoom;
        float x = panX + cursorX * frame.getWidth() * s, y = panY + cursorY * frame.getHeight() * s;
        float mx = getWidth() * 0.2f, my = getHeight() * 0.2f;
        if (x < mx) panX += mx - x;
        else if (x > getWidth() - mx) panX -= x - (getWidth() - mx);
        if (y < my) panY += my - y;
        else if (y > getHeight() - my) panY -= y - (getHeight() - my);
        clampPan();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        zoom = 1;
        clampPan();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (frame == null) return;
        if (zoom == 1) clampPan();
        float s = baseScale() * zoom;
        m.setScale(s, s);
        m.postTranslate(panX, panY);
        c.drawBitmap(frame, m, paint);
    }
}
