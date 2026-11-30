package io.github.yany1944.tapmirror;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Receives the PC screen: asks for a token with SCREEN, connects over TCP, and shows one frame
 * at a time. The next frame is asked for only after this one is on screen (from 60 frames a second:
 * after it has arrived), so the picture never lags behind; on a slow network it just updates less often. Runs only between start and stop.
 */
final class ScreenClient {
    interface Listener {
        /** On the main thread. {@code screenW/H}: the PC screen in pixels. */
        void frame(Bitmap b, int screenW, int screenH, int cursorX, int cursorY);

        /** On the main thread: null when connected, else why it stopped. */
        void state(String error);

        /** On the main thread: the PC's monitors (sizes, "main" marked) and which one is shown. */
        default void monitors(String[] labels, boolean[] main, int shown) {
        }
    }

    private static final String TAG = "TapMirror";
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Thread thread;
    private volatile Socket socket;

    ScreenClient(Context c) {
        app = c.getApplicationContext();
    }

    /**
     * Asks the phone's screen to refresh at least {@code fps} times a second, with the slowest mode that
     * does (whole multiples first, so frames are spaced evenly); 0 gives the choice back to Android.
     */
    static void matchRefresh(android.app.Activity a, int fps) {
        android.view.WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        int id = 0;
        android.view.Display d = a.getDisplay();
        if (fps > 0 && d != null) {
            android.view.Display.Mode now = d.getMode();
            float best = Float.MAX_VALUE;
            for (android.view.Display.Mode m : d.getSupportedModes()) {
                if (m.getPhysicalWidth() != now.getPhysicalWidth() || m.getPhysicalHeight() != now.getPhysicalHeight()) continue;
                int hz = Math.round(m.getRefreshRate());
                // not even, or slower than asked: only if there is nothing better
                float cost = hz < fps ? 2000 - hz : hz < 60 ? 1500 - hz : hz % fps == 0 ? hz : 1000 + hz;
                if (cost < best) {
                    best = cost;
                    id = m.getModeId();
                }
            }
        }
        if (lp.preferredDisplayModeId == id) return;
        lp.preferredDisplayModeId = id;
        a.getWindow().setAttributes(lp);
    }

    boolean running() {
        return thread != null;
    }

    /** {@code monitor}: left to right from 0, or -1 for the main one. */
    void start(int width, int fps, int monitor, Listener l) {
        if (thread != null) return;
        Thread t = new Thread(() -> run(width, fps, monitor, l), "screen");
        thread = t;
        t.start();
    }

    void stop() {
        Thread t = thread;
        thread = null;
        Socket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
        if (t != null) t.interrupt();
    }

    private void run(int width, int fps, int monitor, Listener l) {
        Thread me = Thread.currentThread();
        Remote r = Remote.get(app);
        String error = null;
        Socket mine = null;
        try {
            // the picture needs the local network; it would be too slow through the router anyway
            if (r.viaRouter() && !r.tryHere()) throw new Exception(app.getString(R.string.scr_router));
            Net.Msg m = r.call("SCREEN", "w", Integer.toString(width), "f", Integer.toString(fps), "m", Integer.toString(monitor));
            if (m == null) throw new Exception(app.getString(R.string.ctl_no_answer, r.name()));
            if (!"SCREEN".equals(m.type)) throw new Exception(app.getString(R.string.scr_failed));
            int sw = Integer.parseInt(m.get("sw")), sh = Integer.parseInt(m.get("sh"));
            int mn = 0, shownMon = 0;
            try {
                mn = Integer.parseInt(m.get("mn"));
                shownMon = Integer.parseInt(m.get("m"));
            } catch (NumberFormatException ignored) {
            }
            String[] labels = new String[Math.max(0, Math.min(mn, 16))];
            boolean[] isMain = new boolean[labels.length];
            for (int i = 0; i < labels.length; i++) {
                labels[i] = m.get("m" + i);
                isMain[i] = "1".equals(m.get("m" + i + "p"));
            }
            int fShown = shownMon;
            main.post(() -> l.monitors(labels, isMain, fShown));
            Socket s = new Socket();
            mine = s;
            Network wifi = Net.wifi(app);
            if (wifi != null) {
                try {
                    wifi.bindSocket(s);
                } catch (Exception ignored) {
                    // a VPN that can't be bypassed: go through it
                }
            }
            socket = s;
            if (thread != me) return;
            s.setTcpNoDelay(true);
            s.setReceiveBufferSize(1024 * 1024);
            s.connect(new InetSocketAddress(new Prefs(app).pcIp(), Integer.parseInt(m.get("port"))), 4000);
            s.setSoTimeout(8000);
            OutputStream out = s.getOutputStream();
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 256 * 1024));
            out.write((m.get("token") + "\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            Crypto.Keys keys = r.keys();
            main.post(() -> l.state(null));

            // two bitmaps take turns: one on screen, one being filled, so no new memory per frame
            Bitmap shown = null, spare = null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inMutable = true;
            while (thread == me) {
                int len = in.readInt();
                if (len <= 0 || len > 8 * 1024 * 1024) throw new Exception("bad frame");
                byte[] f = new byte[len];
                in.readFully(f);
                byte[] jpg = Crypto.open(keys, f);
                if (jpg == null || jpg.length < 8) throw new Exception("bad frame");
                // at a high rate the next frame travels while this one is decoded; one waits at most
                boolean early = fps >= 60;
                if (early) out.write(1);
                // the cursor position comes first (0..10000, 65535 = hidden), then the JPEG
                int cx = ((jpg[0] & 0xff) << 8) | (jpg[1] & 0xff), cy = ((jpg[2] & 0xff) << 8) | (jpg[3] & 0xff);
                o.inBitmap = spare;
                Bitmap b;
                try {
                    b = BitmapFactory.decodeByteArray(jpg, 4, jpg.length - 4, o);
                } catch (IllegalArgumentException e) {
                    o.inBitmap = null; // the size changed
                    b = BitmapFactory.decodeByteArray(jpg, 4, jpg.length - 4, o);
                }
                if (b == null) throw new Exception("bad frame");
                CountDownLatch onScreen = new CountDownLatch(1);
                Bitmap fb = b;
                main.post(() -> {
                    if (thread == me) l.frame(fb, sw, sh, cx, cy);
                    onScreen.countDown();
                });
                onScreen.await(2, TimeUnit.SECONDS);
                spare = shown;
                shown = b;
                if (!early) out.write(1); // shown: send the next one
            }
        } catch (Exception e) {
            if (thread == me) {
                Log.w(TAG, "screen: " + e);
                error = e.getMessage() != null && !(e instanceof java.io.IOException) ? e.getMessage()
                        : app.getString(R.string.scr_lost);
            }
        } finally {
            if (mine != null) {
                try {
                    mine.close();
                } catch (Exception ignored) {
                }
            }
            if (thread == me) {
                thread = null;
                String err = error;
                main.post(() -> l.state(err == null ? app.getString(R.string.scr_lost) : err));
            }
        }
    }
}
