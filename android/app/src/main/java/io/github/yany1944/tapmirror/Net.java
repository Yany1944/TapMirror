package io.github.yany1944.tapmirror;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The phone side of the UDP protocol (see docs/protocol.md).
 * Every message is one datagram: "TAPMIRROR/1 TYPE key=value key=value", values URL-encoded.
 */
final class Net {
    static final String TAG = "TapMirror";
    static final int PC_PORT = 27199;
    private static final String MAGIC = "TAPMIRROR/1";

    private Net() {}

    static final class Msg {
        final String type;
        final Map<String, String> kv;
        InetSocketAddress from;

        Msg(String type, Map<String, String> kv) {
            this.type = type;
            this.kv = kv;
        }

        String get(String k) {
            String v = kv.get(k);
            return v == null ? "" : v;
        }

        static byte[] build(String type, String... pairs) {
            StringBuilder sb = new StringBuilder(MAGIC).append(' ').append(type);
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                sb.append(' ').append(pairs[i]).append('=')
                        .append(encode(pairs[i + 1]));
            }
            return sb.toString().getBytes(StandardCharsets.UTF_8);
        }

        // The Charset overloads exist only from Android 13; these work on 11 and 12 too.
        private static String encode(String v) {
            try {
                return URLEncoder.encode(v, "UTF-8");
            } catch (java.io.UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }

        private static String decode(String v) {
            try {
                return URLDecoder.decode(v, "UTF-8");
            } catch (java.io.UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }

        static Msg parse(DatagramPacket p) {
            Msg m = parse(p.getData(), p.getOffset(), p.getLength());
            if (m != null) m.from = (InetSocketAddress) p.getSocketAddress();
            return m;
        }

        static Msg parse(byte[] data, int off, int len) {
            String s = new String(data, off, len, StandardCharsets.UTF_8);
            String[] parts = s.trim().split(" ");
            if (parts.length < 2 || !MAGIC.equals(parts[0])) return null;
            Map<String, String> kv = new LinkedHashMap<>();
            for (int i = 2; i < parts.length; i++) {
                int eq = parts[i].indexOf('=');
                if (eq <= 0) continue;
                try {
                    kv.put(parts[i].substring(0, eq), decode(parts[i].substring(eq + 1)));
                } catch (IllegalArgumentException ignored) {
                }
            }
            return new Msg(parts[1], kv);
        }
    }

    static final class Pc {
        final String id;
        final String name;
        final InetSocketAddress addr;
        /** Remote control: supported (TapMirror 0.2+), the PC's start id, its MACs for Wake-on-LAN. */
        boolean ctl;
        /** Can mirror over the cable (TapMirror 0.7+). */
        boolean usb;
        String boot = "", macs = "";

        Pc(String id, String name, InetSocketAddress addr) {
            this.id = id;
            this.name = name;
            this.addr = addr;
        }
    }

    private static volatile boolean bindRefused;

    /** The current Wi-Fi network (not a VPN on top of it), or null. */
    static Network wifi(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            // a VPN reports the transport of the network under it, so it looks like Wi-Fi too
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return n;
        }
        return null;
    }

    /**
     * A UDP socket on the Wi-Fi network. A VPN that apps may bypass would otherwise take the
     * traffic; one that apps may not bypass refuses the binding, and then the socket goes through
     * the VPN (which usually passes local traffic on, but can't return answers to broadcasts).
     */
    static DatagramSocket openSocket(Network wifi) throws Exception {
        DatagramSocket s = new DatagramSocket();
        try {
            wifi.bindSocket(s);
            bindRefused = false;
        } catch (Exception e) {
            // once, not for each of the hundreds of sockets of a search
            if (!bindRefused) Log.i(TAG, "can't bind to Wi-Fi (a VPN that can't be bypassed?), using the default route: " + e);
            bindRefused = true;
        }
        s.setBroadcast(true);
        return s;
    }

    static void send(DatagramSocket s, InetSocketAddress to, byte[] data) {
        try {
            s.send(new DatagramPacket(data, data.length, to));
        } catch (Exception e) {
            Log.w(TAG, "send to " + to + " failed: " + e);
        }
    }

    /** Opens a socket for {@link #search}. */
    interface Opener {
        DatagramSocket open() throws Exception;
    }

    /**
     * Finds PCs running TapMirror. Asks the last known PC and the broadcast addresses first;
     * if nobody answers in half a second, asks every address of the local /24 one by one
     * (answers to broadcasts don't come back through some VPNs, answers to unicast do).
     * Talk to the PC through a new socket afterwards, see {@link #search}.
     */
    static List<Pc> discover(Context c, Network wifi, String phoneId, String lastIp) throws Exception {
        List<InetSocketAddress> first = new ArrayList<>();
        List<InetSocketAddress> sweep = new ArrayList<>();
        if (lastIp != null) first.add(new InetSocketAddress(InetAddress.getByName(lastIp), PC_PORT));
        LinkProperties lp = c.getSystemService(ConnectivityManager.class).getLinkProperties(wifi);
        if (lp != null) {
            for (LinkAddress la : lp.getLinkAddresses()) {
                if (!(la.getAddress() instanceof Inet4Address)) continue;
                first.add(new InetSocketAddress(broadcast(la), PC_PORT));
                sweep.addAll(neighbours(la));
            }
        }
        first.add(new InetSocketAddress(InetAddress.getByName("255.255.255.255"), PC_PORT));
        byte[] hello = Msg.build("HELLO", "id", phoneId, "name", Build.MODEL, "v", Updater.currentVersion(c));
        return search(() -> openSocket(wifi), first, sweep, hello);
    }

    /**
     * Every address gets a socket of its own: some VPN apps send everything from one socket to the
     * address it was first used for, and drop answers from any other.
     */
    static List<Pc> search(Opener opener, List<InetSocketAddress> first, List<InetSocketAddress> sweep,
                           byte[] hello) throws Exception {
        Map<String, Pc> found = new LinkedHashMap<>();
        List<DatagramSocket> asked = new ArrayList<>();
        List<DatagramSocket> swept = new ArrayList<>();
        try {
            for (InetSocketAddress a : first) ask(opener, a, hello, asked);
            long begun = System.currentTimeMillis();
            boolean resent = false;
            long end = begun + 500;
            // a PC usually answers within a few ms; give others a short moment too
            while (System.currentTimeMillis() < end) {
                if (hear(asked, found, 10)) end = Math.min(end, System.currentTimeMillis() + 400);
            }
            if (!found.isEmpty()) return new ArrayList<>(found.values());

            Log.i(TAG, "no answer to broadcast, asking " + sweep.size() + " addresses");
            // paced: a VPN app opens a flow per address and drops most of a sudden burst
            for (int i = 0; i < sweep.size(); i++) {
                ask(opener, sweep.get(i), hello, swept);
                if (i % 8 == 7) Thread.sleep(10);
            }
            end = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < end) {
                boolean heard = hear(asked, found, 10);
                heard |= hear(swept, found, 1);
                if (heard) end = Math.min(end, System.currentTimeMillis() + 400);
                if (found.isEmpty() && !resent && System.currentTimeMillis() - begun > 1200) {
                    for (int i = 0; i < asked.size(); i++) send(asked.get(i), first.get(i), hello);
                    resent = true;
                }
            }
            return new ArrayList<>(found.values());
        } finally {
            for (DatagramSocket s : asked) s.close();
            for (DatagramSocket s : swept) s.close();
        }
    }

    private static void ask(Opener opener, InetSocketAddress to, byte[] hello, List<DatagramSocket> sockets) throws Exception {
        DatagramSocket s = opener.open();
        sockets.add(s);
        send(s, to, hello);
    }

    /** Takes one waiting answer from each socket, waiting up to {@code ms} for it. True if a PC answered. */
    private static boolean hear(List<DatagramSocket> sockets, Map<String, Pc> found, int ms) throws Exception {
        boolean heard = false;
        byte[] buf = new byte[1500];
        for (DatagramSocket s : sockets) {
            s.setSoTimeout(ms);
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                s.receive(p);
            } catch (IOException ignored) {
                continue; // nothing yet, or nobody at that address
            }
            Msg m = Msg.parse(p);
            if (m == null || !"HI".equals(m.type) || m.get("pc").isEmpty()) continue;
            Log.i(TAG, "PC " + m.get("name") + " at " + m.from);
            Pc pc = new Pc(m.get("pc"), m.get("name"), m.from);
            pc.ctl = "1".equals(m.get("ctl"));
            pc.usb = "1".equals(m.get("usb"));
            pc.boot = m.get("boot");
            pc.macs = m.get("mac");
            found.put(m.get("pc"), pc);
            heard = true;
        }
        return heard;
    }

    private static int toInt(InetAddress a) {
        byte[] b = a.getAddress();
        return ((b[0] & 0xff) << 24) | ((b[1] & 0xff) << 16) | ((b[2] & 0xff) << 8) | (b[3] & 0xff);
    }

    private static InetAddress fromInt(int v) throws Exception {
        return InetAddress.getByAddress(new byte[]{(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v});
    }

    private static InetAddress broadcast(LinkAddress la) throws Exception {
        int prefix = la.getPrefixLength();
        int mask = prefix == 0 ? 0 : -1 << (32 - prefix);
        return fromInt(toInt(la.getAddress()) | ~mask);
    }

    /** Every other host address of our subnet, limited to the /24 around us. */
    private static List<InetSocketAddress> neighbours(LinkAddress la) throws Exception {
        int prefix = Math.max(la.getPrefixLength(), 24);
        int self = toInt(la.getAddress());
        int net = self & (-1 << (32 - prefix));
        int count = (1 << (32 - prefix)) - 2;
        List<InetSocketAddress> out = new ArrayList<>();
        for (int h = 1; h <= count; h++) {
            if (net + h != self) out.add(new InetSocketAddress(fromInt(net + h), PC_PORT));
        }
        return out;
    }
}
