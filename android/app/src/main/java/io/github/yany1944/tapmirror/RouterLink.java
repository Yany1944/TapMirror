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

    // a router that refused: not asked again at once, routers block who keeps trying to log in
    private String settings = "";
    private volatile long notBefore; // also from the main thread, which must not wait for the lock
    private long pause;
    private Exception refused;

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
        // only a router whose key is known: the first login is the user's own (Check connection, or waking
        // the PC), never one the app makes by itself on whatever network the phone happens to be
        return Waker.routerOn(p) && isIpv4(p.pcIp()) && Ssh.known(p);
    }

    /** The user asked to try again: no need to wait. */
    void retryNow() {
        notBefore = 0;
    }

    /**
     * Sends one message to the PC through the router, connecting first if needed. Blocking.
     * Returns false without sending if that took until after {@code deadline} (elapsedRealtime).
     */
    boolean send(byte[] d, long deadline) throws Exception {
        lock.lock();
        try {
            if (late(deadline)) return false;
            open();
            if (late(deadline)) return false;
            write(d);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** Sends only if the connection is open and free right now; false otherwise. Never waits to connect. */
    boolean sendIfOpen(byte[] d) throws Exception {
        if (!lock.tryLock()) return false;
        try {
            if (!isOpen()) return false;
            write(d);
            return true;
        } finally {
            lock.unlock();
        }
    }

    private boolean isOpen() {
        return ch != null && ch.isConnected() && session != null && session.isConnected()
                && target != null && target.equals(p.pcIp()) && Ssh.settings(p).equals(settings);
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

    private static boolean late(long deadline) {
        return android.os.SystemClock.elapsedRealtime() > deadline;
    }

    private void open() throws Exception {
        String ip = p.pcIp();
        if (!isIpv4(ip)) throw new Exception(app.getString(R.string.ctl_no_pc));
        String now = Ssh.settings(p);
        if (!now.equals(settings)) {
            close(); // another router or login
            settings = now;
            notBefore = 0;
        }
        if (isOpen()) return;
        closeChannel();
        if (session == null || !session.isConnected()) {
            if (session != null) session.disconnect();
            session = null;
            if (android.os.SystemClock.elapsedRealtime() < notBefore && refused != null) throw refused;
            try {
                Session s = Ssh.open(app, p, Ssh.fromPrefs(p));
                s.setServerAliveInterval(15_000); // keeps a mobile network's NAT from dropping it
                session = s;
                pause = 0;
            } catch (Exception e) {
                // 30 s, 1 min, 2 min, then every 5 min; after a wrong password or key at once 5 min
                pause = Ssh.isLoginError(e) ? 300_000 : Math.min(300_000, Math.max(30_000, pause * 2));
                notBefore = android.os.SystemClock.elapsedRealtime() + pause;
                refused = e;
                throw e;
            }
        }
        lastUsed = System.currentTimeMillis();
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
            // the ping ran and failed, or we lost the router itself
            return Ssh.isCommandError(e) ? app.getString(R.string.router_pc_off) : e.getMessage();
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
                // only what belongs to the remote control of a paired PC
                if (m != null && (m.type.equals("SEC") || m.type.equals("UNPAIRED"))) sink.accept(m);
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
        if (!lock.tryLock()) return; // in use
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
