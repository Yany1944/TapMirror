package io.github.yany1944.tapmirror;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Remote control of the paired PC: sealed commands over the same UDP port as mirroring
 * (see docs/protocol.md). No connection is kept: each command goes on its own, and the
 * PC answers it. Away from home (or when the PC doesn't answer here) the same messages go through
 * the home router, if one is set up for waking the PC ({@link RouterLink}).
 * Call {@link #call} off the main thread.
 */
final class Remote {
    private static final String TAG = "TapMirror";
    private static Remote instance;

    interface PairListener {
        void code(String code);
        void done(boolean ok, String error);
    }

    private final Context app;
    private final Prefs p;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    // realtime input in order, never waiting for answers
    private final ExecutorService input = Executors.newSingleThreadExecutor();
    private final Map<Long, LinkedBlockingQueue<Net.Msg>> waiting = new ConcurrentHashMap<>();
    private final AtomicLong seq;

    private DatagramSocket sock;
    private Network boundTo;
    private long checkedNetAt;
    private Thread receiver;

    private volatile String boot;
    private volatile Crypto.Keys keys;
    private volatile String keysFor;

    // pairing in progress
    private volatile KeyPair pairKey;
    private volatile String pairCommit;
    private volatile Crypto.Keys pairKeys;
    private volatile PairListener pairListener;
    private volatile boolean pairDone;

    /** Set when the PC said it doesn't know this phone (removed in its tray menu). */
    volatile boolean unpaired;

    private final RouterLink router;
    /** The PC answered through the router last time (not on this network): try that way first. */
    private volatile boolean viaRouter;

    static synchronized Remote get(Context c) {
        if (instance == null) instance = new Remote(c.getApplicationContext());
        return instance;
    }

    private Remote(Context c) {
        app = c;
        p = new Prefs(c);
        // monotonic over app restarts too: the PC refuses numbers it has seen
        seq = new AtomicLong(Math.max(System.currentTimeMillis() * 1000, p.sp.getLong("ctl_seq", 0)));
        boot = p.pcBoot();
        router = new RouterLink(c, p, this::onMessage);
    }

    /** The PC answers through the home router, not on this network. */
    boolean viaRouter() {
        return viaRouter;
    }

    /** Why the router couldn't reach the PC on the last try, for people; null if it could or wasn't asked. */
    String routerError() {
        return router.ready() ? router.error : null;
    }

    boolean paired() {
        return keyFor(p.pcId()) != null;
    }

    private Crypto.Keys keyFor(String pcId) {
        if (pcId == null) return null;
        if (pcId.equals(keysFor) && keys != null) return keys;
        String s = p.sp.getString("key_" + pcId, null);
        if (s == null) return null;
        try {
            keys = new Crypto.Keys(Crypto.unb64(s));
            keysFor = pcId;
            return keys;
        } catch (Exception e) {
            return null;
        }
    }

    /** The key of the chosen PC, for the screen stream; null if not paired. */
    Crypto.Keys keys() {
        return keyFor(p.pcId());
    }

    void forget() {
        String id = p.pcId();
        if (id != null) p.sp.edit().remove("key_" + id).apply();
        keys = null;
        keysFor = null;
    }

    // ---------- socket ----------

    private synchronized DatagramSocket socket() throws Exception {
        long now = System.currentTimeMillis();
        if (sock != null && now - checkedNetAt < 3000) return sock;
        checkedNetAt = now;
        Network wifi = Net.wifi(app);
        if (wifi == null) throw new IllegalStateException(app.getString(R.string.err_no_wifi));
        if (sock != null && wifi.equals(boundTo)) return sock;
        if (sock != null) sock.close();
        sock = Net.openSocket(wifi);
        boundTo = wifi;
        DatagramSocket s = sock;
        receiver = new Thread(() -> receive(s), "remote-rx");
        receiver.setDaemon(true);
        receiver.start();
        return sock;
    }

    private InetSocketAddress pcAddr() throws Exception {
        String ip = p.pcIp();
        if (ip == null) throw new IllegalStateException(app.getString(R.string.ctl_no_pc));
        return new InetSocketAddress(InetAddress.getByName(ip), Net.PC_PORT);
    }

    private void receive(DatagramSocket s) {
        byte[] buf = new byte[65536];
        while (!s.isClosed()) {
            try {
                DatagramPacket pk = new DatagramPacket(buf, buf.length);
                s.receive(pk);
                Net.Msg m = Net.Msg.parse(pk);
                if (m != null) onMessage(m);
            } catch (Exception e) {
                if (s.isClosed()) return;
            }
        }
    }

    private void onMessage(Net.Msg m) {
        switch (m.type) {
            case "SEC": {
                String pc = m.get("pc");
                Crypto.Keys k = pairKeys != null && !pairDone ? pairKeys : keyFor(pc);
                if (k == null) return;
                byte[] plain = Crypto.open(k, Crypto.unb64(m.get("d")));
                if (plain == null) return;
                Net.Msg in = Net.Msg.parse(plain, 0, plain.length);
                if (in == null) return;
                if ("PAIROK".equals(in.type)) {
                    onPairOk(pc, in);
                    return;
                }
                long re;
                try {
                    re = Long.parseLong(in.get("re"));
                } catch (NumberFormatException e) {
                    return;
                }
                LinkedBlockingQueue<Net.Msg> q = waiting.get(re);
                if (q != null) q.offer(in);
                else if ("ERR".equals(in.type)) fixFrom(in); // an answer to a command nobody waits for
                break;
            }
            case "UNPAIRED":
                if (m.get("pc").equals(p.pcId()) || (m.from != null && m.from.getAddress().getHostAddress().equals(p.pcIp()))) {
                    Log.i(TAG, "PC doesn't know this phone any more");
                    unpaired = true;
                    forget();
                }
                break;
            case "PAIRKEY":
                onPairKey(m);
                break;
            case "PAIRNO": {
                PairListener l = pairListener;
                // "c": which attempt it answers; a No to a cancelled one doesn't end this one
                if (!m.get("c").isEmpty() && !m.get("c").equals(pairCommit)) break;
                if (l != null && !pairDone) {
                    pairDone = true;
                    boolean many = "many".equals(m.get("why"));
                    main.post(() -> l.done(false, app.getString(many ? R.string.pair_many : R.string.pair_refused)));
                }
                break;
            }
        }
    }

    /** ERR boot: the PC restarted. ERR seq: our number is behind. Both are fixed for the next command. */
    private boolean fixFrom(Net.Msg in) {
        String err = in.get("err");
        if ("boot".equals(err) && !in.get("boot").isEmpty()) {
            boot = in.get("boot");
            p.sp.edit().putString("pc_boot", boot).apply();
            return true;
        }
        if ("seq".equals(err)) {
            try {
                long last = Long.parseLong(in.get("last"));
                seq.accumulateAndGet(last + 1, Math::max);
            } catch (NumberFormatException ignored) {
            }
            return true;
        }
        return false;
    }

    private byte[] sealed(long n, String type, String... kv) throws Exception {
        Crypto.Keys k = keyFor(p.pcId());
        if (k == null) throw new IllegalStateException(app.getString(R.string.ctl_not_paired));
        String[] all = new String[kv.length + 4];
        System.arraycopy(kv, 0, all, 0, kv.length);
        all[kv.length] = "boot";
        all[kv.length + 1] = boot == null ? "" : boot;
        all[kv.length + 2] = "seq";
        all[kv.length + 3] = Long.toString(n);
        byte[] inner = Net.Msg.build(type, all);
        return Net.Msg.build("SEC", "id", p.phoneId(), "d", Crypto.b64(Crypto.seal(k, inner)));
    }

    private long nextSeq() {
        long n = seq.incrementAndGet();
        if (n % 64 == 0) p.sp.edit().putLong("ctl_seq", n + 64).apply();
        return n;
    }

    /** Input older than this when its turn comes is dropped: a click a second late lands on the wrong thing. */
    private static final long STALE_MS = 700;

    /**
     * Realtime input (mouse, scroll): sent in order, no answer, no retry. Through the router only if
     * the connection is open already: input never waits for connecting (it would arrive seconds late).
     */
    void fire(String type, String... kv) {
        long at = System.currentTimeMillis();
        input.execute(() -> {
            try {
                if (System.currentTimeMillis() - at > STALE_MS && !isRelease(type, kv)) return;
                byte[] d = sealed(nextSeq(), type, kv);
                if (viaRouter && router.ready()) {
                    if (!router.sendIfOpen(d)) Log.i(TAG, "fire " + type + ": the router link isn't open, dropped");
                } else {
                    Net.send(socket(), pcAddr(), d);
                }
            } catch (Exception e) {
                Log.w(TAG, "fire " + type + ": " + e);
            }
        });
    }

    /** A button or key let go: always sent, even late, or it would stay held on the PC. */
    private static boolean isRelease(String type, String... kv) {
        if (!"BTN".equals(type) && !"KEYS".equals(type)) return false;
        for (int i = 0; i + 1 < kv.length; i += 2) if ("s".equals(kv[i]) && "up".equals(kv[i + 1])) return true;
        return false;
    }

    /** A command that must keep its order with input (typing, keys): on the input thread, with retries. */
    void ordered(String type, String... kv) {
        input.execute(() -> {
            try {
                call(type, kv);
            } catch (Exception e) {
                Log.w(TAG, type + ": " + e);
            }
        });
    }

    /** The Wi-Fi network (or none) we were on when the PC answered only through the router. */
    private volatile Network routerNet;

    /** One way to the PC: how to send, and how long to wait for the answer after each try. */
    private static final class Route {
        final boolean router;
        final Sender out;
        final int[] waits;

        Route(boolean router, Sender out, int[] waits) {
            this.router = router;
            this.out = out;
            this.waits = waits;
        }
    }

    private interface Sender {
        void send(byte[] d) throws Exception;
    }

    /**
     * Sends a command and waits for the answer. Blocking. Returns the answer, or null if the PC
     * didn't answer (asleep, off, other network). Throws if not paired, or no Wi-Fi and no router.
     * <p>
     * Here and through the router it is the same sealed message with the same number, so a command
     * that reached the PC one way and is sent again the other way is not run twice: the PC answers
     * a repeated number with its saved answer.
     */
    Net.Msg call(String type, String... kv) throws Exception {
        if (!router.ready()) return callOn(new Route[]{local()}, type, kv);
        if (!paired()) throw new IllegalStateException(app.getString(R.string.ctl_not_paired));
        Network wifi = Net.wifi(app);
        // another network than when the router took over (home again?): here first
        if (viaRouter && !java.util.Objects.equals(wifi, routerNet)) viaRouter = false;
        Route viaR = new Route(true, router::send, new int[]{6000});
        Route[] order = wifi == null ? new Route[]{viaR}
                : viaRouter ? new Route[]{viaR, local()} : new Route[]{local(), viaR};
        return callOn(order, type, kv);
    }

    private Route local() throws Exception {
        DatagramSocket s = socket();
        InetSocketAddress to = pcAddr();
        // UDP gets lost: three tries, soon one after another
        return new Route(false, d -> Net.send(s, to, d), new int[]{500, 800, 800});
    }

    /** Next time, try this network before the router (the PC tab checks the link this way). */
    void preferLocal() {
        viaRouter = false;
    }

    private Net.Msg callOn(Route[] routes, String type, String... kv) throws Exception {
        for (int round = 0; round < 3; round++) {
            long n = nextSeq();
            byte[] d = sealed(n, type, kv);
            LinkedBlockingQueue<Net.Msg> q = new LinkedBlockingQueue<>();
            waiting.put(n, q);
            try {
                Net.Msg r = null;
                Route answered = null;
                int sent = 0;
                for (Route route : routes) {
                    if (route.router) router.error = null;
                    try {
                        // same number on a repeat: the PC runs it once and sends the saved answer again
                        for (int attempt = 0; attempt < route.waits.length && r == null; attempt++) {
                            route.out.send(d);
                            sent++;
                            r = q.poll(route.waits[attempt], TimeUnit.MILLISECONDS);
                        }
                    } catch (Exception e) {
                        if (routes.length == 1 && !route.router) throw e;
                        Log.w(TAG, (route.router ? "via router: " : "here: ") + e);
                        if (route.router) router.error = e.getMessage() != null ? e.getMessage() : e.toString();
                    }
                    if (r != null) {
                        answered = route;
                        break;
                    }
                    if (route.router && sent > 0 && router.error == null) {
                        router.close(); // may be half dead: a new one next time
                        router.error = app.getString(R.string.router_no_answer);
                    }
                }
                if (r == null) return null;
                if (answered.router) {
                    viaRouter = true;
                    routerNet = Net.wifi(app);
                    router.error = null;
                } else if (routes.length > 1) {
                    viaRouter = false;
                }
                // ERR boot/seq: fixed, so send again with a new number. Only when this message can't
                // have run already: once it went out more than once, a new number could run it twice.
                if ("ERR".equals(r.type) && fixFrom(r) && (sent == 1 || "boot".equals(r.get("err")))) continue;
                unpaired = false;
                return r;
            } finally {
                waiting.remove(n);
            }
        }
        return null;
    }

    interface Done {
        void done(Net.Msg reply, String error);
    }

    /** {@link #call} on a background thread; the result comes on the main thread. */
    void async(Done cb, String type, String... kv) {
        pool.execute(() -> {
            Net.Msg r = null;
            String err = null;
            try {
                r = call(type, kv);
                String re = routerError();
                if (r == null) err = re != null ? re : app.getString(R.string.ctl_no_answer, name());
                else if ("ERR".equals(r.type)) err = r.get("msg").isEmpty() ? app.getString(R.string.ctl_failed) : r.get("msg");
            } catch (Exception e) {
                err = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            Net.Msg fr = r;
            String fe = err;
            if (cb != null) main.post(() -> cb.done(fr, fe));
        });
    }

    String name() {
        String n = p.pcName();
        return n == null ? "PC" : n;
    }

    /**
     * Checks that the PC answers. If not, looks for it on the network (its address may have changed)
     * and asks again. Blocking.
     */
    Net.Msg connect() throws Exception {
        if (Net.wifi(app) != null) preferLocal(); // maybe home again: here before the router
        Net.Msg r = call("PING");
        if (r != null) {
            saveMacs(r.get("mac"));
            return r;
        }
        Network wifi = Net.wifi(app);
        if (wifi == null) return null;
        try (DatagramSocket ds = Net.openSocket(wifi)) {
            Net.Pc pc = p.ourPc(Net.discover(app, ds, wifi, p.phoneId(), p.pcIp()));
            if (pc != null) {
                p.setPc(pc);
                boot = pc.boot;
                r = call("PING");
                if (r != null) saveMacs(r.get("mac"));
                return r;
            }
        }
        return null;
    }

    private void saveMacs(String macs) {
        if (macs != null && !macs.isEmpty()) p.put("pc_macs", macs);
    }

    void setBoot(String b) {
        if (b != null && !b.isEmpty()) boot = b;
    }

    // ---------- pairing ----------

    /** Pairs with the chosen PC. The listener hears on the main thread: first the code, then the result. */
    void pair(PairListener l) {
        pairKey = null; // the last attempt's key may be known by now: it must not answer for this one
        pairCommit = null;
        pairListener = l;
        pairDone = false;
        pairKeys = null;
        pairOk = null;
        pairConfirmed = false;
        pendingSecret = null;
        pool.execute(() -> {
            try {
                KeyPair kp = Crypto.newPair();
                byte[] mine = Crypto.raw(kp.getPublic());
                byte[] nonce = new byte[32];
                new java.security.SecureRandom().nextBytes(nonce);
                // first only a commitment; our key goes out once the PC has shown its own, so nobody
                // in between can look for a key that gives the same code
                String commit = Crypto.commit(mine, nonce);
                byte[] req = Net.Msg.build("PAIR", "id", p.phoneId(), "name", android.os.Build.MODEL, "v", "2",
                        "c", commit);
                byte[] reveal = Net.Msg.build("PAIRPUB", "id", p.phoneId(), "pub", Crypto.b64(mine), "n", Crypto.b64(nonce));
                DatagramSocket s = socket();
                InetSocketAddress to = pcAddr();
                pairTo = to.getAddress();
                pairPcId = null;
                if (pairListener != l) return; // cancelled, or a newer attempt
                pairCommit = commit;
                pairKey = kp;
                long end = System.currentTimeMillis() + 120_000, revealed = 0;
                while (!pairDone && pairListener == l && System.currentTimeMillis() < end) {
                    // repeat until the PC has our key; after that only its answer is missing
                    if (pairKeys == null) Net.send(s, to, req);
                    else if (pairOk == null && System.currentTimeMillis() - revealed > 1200) {
                        revealed = System.currentTimeMillis();
                        Net.send(s, to, reveal);
                    }
                    for (int i = 0; i < 12 && !pairDone && pairListener == l && pairKeys == null; i++) Thread.sleep(100);
                    if (pairKeys != null) Thread.sleep(100);
                }
                if (!pairDone && pairListener == l) {
                    pairDone = true;
                    main.post(() -> l.done(false, app.getString(R.string.pair_timeout)));
                }
            } catch (Exception e) {
                if (pairListener != l) return;
                pairDone = true;
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                main.post(() -> l.done(false, msg));
            }
        });
    }

    void cancelPair() {
        pairDone = true;
        pairListener = null;
    }

    private void onPairKey(Net.Msg m) {
        PairListener l = pairListener;
        if (l == null || pairDone || pairKeys != null || pairKey == null) return;
        // the PC we asked: by id, or by address if it has a new id (its settings were reset).
        // Safe either way: the user compares the code on both screens.
        if (!m.get("c").equals(pairCommit)) return; // an answer to another attempt
        String pcId = m.get("pc");
        boolean fromIt = m.from != null && m.from.getAddress().equals(pairTo);
        if (pcId.isEmpty() || (!pcId.equals(p.pcId()) && !fromIt)) return;
        pairPcId = pcId;
        try {
            byte[] pcRaw = Crypto.unb64(m.get("pub"));
            byte[] secret = Crypto.secret(pairKey, pcRaw);
            pendingSecret = Crypto.b64(secret);
            pairKeys = new Crypto.Keys(secret);
            String code = Crypto.code(Crypto.raw(pairKey.getPublic()), pcRaw);
            main.post(() -> l.code(code.substring(0, 3) + " " + code.substring(3)));
        } catch (Exception e) {
            Log.w(TAG, "bad pairing key: " + e);
        }
    }

    private volatile String pendingSecret;
    private volatile InetAddress pairTo;
    private volatile String pairPcId; // the id in the PC's answer

    private volatile Net.Msg pairOk;         // the PC said yes
    private volatile boolean pairConfirmed;  // the user said here that the codes are the same

    /** The user compared the codes. Without it a fake PC could say "paired" to the phone alone. */
    void confirmPair() {
        pairConfirmed = true;
        finishPair();
    }

    private void onPairOk(String pcId, Net.Msg in) {
        if (pairDone || pendingSecret == null || !pcId.equals(pairPcId)) return;
        pairOk = in;
        finishPair();
    }

    private synchronized void finishPair() {
        PairListener l = pairListener;
        Net.Msg in = pairOk;
        if (l == null || pairDone || in == null || !pairConfirmed) return;
        String pcId = pairPcId;
        pairDone = true;
        p.adoptPcId(pcId);
        p.sp.edit().putString("key_" + pcId, pendingSecret).apply();
        keys = null;
        keysFor = null;
        unpaired = false;
        setBoot(in.get("boot"));
        saveMacs(in.get("mac"));
        main.post(() -> l.done(true, null));
    }
}
