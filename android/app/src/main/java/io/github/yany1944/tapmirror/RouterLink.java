package io.github.yany1944.tapmirror;

import android.content.Context;
import android.util.Log;

import com.jcraft.jsch.ChannelDirectTCPIP;
import com.jcraft.jsch.Session;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * The remote control away from home: the home router (the one set up for waking the PC) opens a TCP
 * connection to the PC's TapMirror port over SSH (direct-tcpip, like {@code ssh -L}), and the usual
 * sealed messages go through it, each with 2 bytes of length in front. The PC hands them to its own
 * UDP port, so they work exactly as on the local network. Nothing has to be forwarded on the router.
 * The connection stays open for a minute after the last message, so commands in a row are quick.
 */
final class RouterLink {
    private static final String TAG = "TapMirror";
    private static final int OPEN_MS = 7000;
    private static final long IDLE_MS = 60_000;

    private final Context app;
    private final Prefs p;
    private final Consumer<Net.Msg> sink;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    // not synchronized: input must be able to give up at once while another thread is connecting
    private final ReentrantLock lock = new ReentrantLock();
    private Session session;
    private ChannelDirectTCPIP ch;
    private OutputStream out;
    private String target; // the PC address the channel goes to
    private long lastUsed;

    /** Why the last try failed, for people; null after a success. */
    volatile String error;

    RouterLink(Context c, Prefs p, Consumer<Net.Msg> sink) {
        this.app = c;
        this.p = p;
        this.sink = sink;
        timer.scheduleWithFixedDelay(this::closeIfIdle, 20, 20, TimeUnit.SECONDS);
    }

    /** The router is set up and we know the PC's address on the home network. */
    boolean ready() {
        return Waker.routerOn(p) && isIpv4(p.pcIp());
    }

    /** Sends one message to the PC through the router, connecting first if needed. Blocking. */
    void send(byte[] d) throws Exception {
        lock.lock();
        try {
            open();
            write(d);
        } finally {
            lock.unlock();
        }
    }

    /** Sends only if the connection is open and free right now; false otherwise. Never waits. */
    boolean sendIfOpen(byte[] d) {
        if (!lock.tryLock()) return false;
        try {
            if (!isOpen()) return false;
            write(d);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            lock.unlock();
        }
    }

    private boolean isOpen() {
        return ch != null && ch.isConnected() && session != null && session.isConnected() && target != null && target.equals(p.pcIp());
    }

    private void write(byte[] d) throws Exception {
        if (d.length > 65535) throw new IllegalArgumentException("too long");
        byte[] frame = new byte[d.length + 2];
        frame[0] = (byte) (d.length >>> 8);
        frame[1] = (byte) d.length;
        System.arraycopy(d, 0, frame, 2, d.length);
        try {
            out.write(frame);
            out.flush();
        } catch (Exception e) {
            close();
            throw e;
        }
        lastUsed = System.currentTimeMillis();
    }

    private void open() throws Exception {
        String ip = p.pcIp();
        if (isOpen()) return;
        closeChannel();
        if (session == null || !session.isConnected()) {
            if (session != null) session.disconnect();
            session = null;
            Session s = Ssh.open(app, p, Ssh.fromPrefs(p));
            s.setServerAliveInterval(15_000); // keeps a mobile network's NAT from dropping it
            session = s;
        }
        ChannelDirectTCPIP c = (ChannelDirectTCPIP) session.openChannel("direct-tcpip");
        c.setHost(ip);
        c.setPort(Net.PC_PORT);
        InputStream in = c.getInputStream();
        OutputStream o = c.getOutputStream();
        try {
            c.connect(OPEN_MS);
        } catch (Exception e) {
            c.disconnect();
            Log.w(TAG, "router: no way to " + ip + ": " + e);
            throw new Exception(whyNot(ip), e);
        }
        o.write('R'); // the PC: "messages, not the screen"
        o.flush();
        ch = c;
        out = o;
        target = ip;
        Thread rx = new Thread(() -> receive(c, in), "router-rx");
        rx.setDaemon(true);
        rx.start();
        Log.i(TAG, "router: connected to " + ip);
    }

    /**
     * The router couldn't reach TapMirror on the PC. Its own ping tells whether the PC is on: then
     * TapMirror there is too old, not running, or the firewall blocks it; else the PC is off or asleep.
     */
    private String whyNot(String ip) {
        try {
            Ssh.run(app, session, "ping -c 1 -W 2 " + ip);
            return app.getString(R.string.router_pc_no_app);
        } catch (Exception e) {
            return app.getString(R.string.router_pc_off);
        }
    }

    private void receive(ChannelDirectTCPIP c, InputStream in) {
        byte[] head = new byte[2];
        try {
            while (true) {
                if (!readFull(in, head, 2)) break;
                int len = ((head[0] & 0xff) << 8) | (head[1] & 0xff);
                if (len == 0) continue;
                byte[] d = new byte[len];
                if (!readFull(in, d, len)) break;
                Net.Msg m = Net.Msg.parse(d, 0, len);
                // only sealed answers: this way is for the remote control of a paired PC, nothing else
                if (m != null && "SEC".equals(m.type)) sink.accept(m);
            }
        } catch (Exception e) {
            Log.i(TAG, "router: " + e);
        }
        lock.lock();
        try {
            if (ch == c) closeChannel();
        } finally {
            lock.unlock();
        }
    }

    private static boolean readFull(InputStream in, byte[] b, int len) throws Exception {
        int got = 0;
        while (got < len) {
            int n = in.read(b, got, len - got);
            if (n < 0) return false;
            got += n;
        }
        return true;
    }

    private void closeIfIdle() {
        lock.lock();
        try {
            if (session != null && System.currentTimeMillis() - lastUsed > IDLE_MS) close();
        } finally {
            lock.unlock();
        }
    }

    private void closeChannel() {
        if (ch != null) ch.disconnect();
        ch = null;
        out = null;
        target = null;
    }

    /** Drops the connection; the next message connects again. */
    void close() {
        lock.lock();
        try {
            closeChannel();
            if (session != null) session.disconnect();
            session = null;
        } finally {
            lock.unlock();
        }
    }

    static boolean isIpv4(String s) {
        if (s == null || !s.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
        for (String part : s.split("\\.")) if (Integer.parseInt(part) > 255) return false;
        return true;
    }
}
