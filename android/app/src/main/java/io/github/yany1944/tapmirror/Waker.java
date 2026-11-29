package io.github.yany1944.tapmirror;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Wakes the PC (Wake-on-LAN). One action for every place (PC tab, tile): the magic packet on the
 * local network, and if a router is set up, also through it over SSH, which works from any network.
 * The MAC is the one the PC reported, unless one is entered in Settings. Based on limon's limcore-wol.
 */
final class Waker {
    private static final String TAG = "TapMirror";

    private Waker() {}

    static final class Result {
        boolean local;      // the packet went out on this network
        boolean pub;        // the packet went to the public address (a forwarded port)
        boolean router;     // the router ran the wake command
        String routerError; // why not, if it was tried
    }

    /** Valid MACs to wake, as AA:BB:CC:DD:EE:FF: the one entered by hand, else those the PC reported. */
    static List<String> macs(Prefs p) {
        List<String> out = new ArrayList<>();
        String manual = normalizeMac(p.sp.getString("wol_mac", ""));
        if (manual != null) {
            out.add(manual);
            return out;
        }
        for (String m : p.sp.getString("pc_macs", "").split(",")) {
            String n = normalizeMac(m);
            if (n != null && !out.contains(n)) out.add(n);
        }
        return out;
    }

    static boolean routerOn(Prefs p) {
        return p.sp.getBoolean("ssh_on", false) && !p.sp.getString("ssh_host", "").trim().isEmpty();
    }

    static boolean canWake(Prefs p) {
        return !macs(p).isEmpty();
    }

    /** Blocking: sends the packets and, if set up, asks the router. */
    static Result wake(Context c) {
        Prefs p = new Prefs(c);
        Result r = new Result();
        List<String> macs = macs(p);
        if (macs.isEmpty()) return r;
        r.local = sendLocal(c, p, macs);
        if (p.pubOn()) r.pub = sendPublic(p, macs);
        if (routerOn(p)) {
            try {
                Ssh.exec(c, p, Ssh.fromPrefs(p), command(p, macs.get(0)));
                r.router = true;
            } catch (Exception e) {
                r.routerError = e.getMessage();
                Log.w(TAG, "wake via router: " + e);
            }
        }
        return r;
    }

    static boolean sent(Result r) {
        return r.local || r.pub || r.router;
    }

    /** What happened, in a sentence for people. */
    static String message(Context c, Result r, String pcName) {
        if (r.router) return c.getString(R.string.wake_sent_router, pcName);
        if (r.pub && r.routerError == null) return c.getString(R.string.wake_sent_public, pcName);
        if (r.routerError != null) {
            return r.local ? c.getString(R.string.wake_router_failed_local, r.routerError)
                    : c.getString(R.string.wake_router_failed, r.routerError);
        }
        return r.local ? c.getString(R.string.wake_sent, pcName) : c.getString(R.string.wake_failed);
    }

    /** The router's command with the MAC added, unless it ends with it already (limon's rule). */
    static String command(Prefs p, String mac) {
        String cmd = p.sp.getString("ssh_cmd", "ether-wake -i br0").trim();
        if (cmd.isEmpty()) cmd = "ether-wake -i br0";
        int sp = cmd.lastIndexOf(' ');
        String last = sp < 0 ? cmd : cmd.substring(sp + 1);
        return mac.equals(normalizeMac(last)) ? cmd : cmd + " " + mac;
    }

    private static boolean sendLocal(Context c, Prefs p, List<String> macs) {
        Set<InetAddress> targets = new LinkedHashSet<>();
        int port = p.sp.getInt("wol_port", 9);
        try {
            String bcast = p.sp.getString("wol_bcast", "").trim();
            if (!bcast.isEmpty()) {
                targets.add(InetAddress.getByName(bcast));
            } else {
                Network wifi = Net.wifi(c);
                if (wifi != null) {
                    LinkProperties lp = c.getSystemService(ConnectivityManager.class).getLinkProperties(wifi);
                    if (lp != null) {
                        for (LinkAddress la : lp.getLinkAddresses()) {
                            if (la.getAddress() instanceof Inet4Address) targets.add(broadcast(la));
                        }
                    }
                }
                targets.add(InetAddress.getByName("255.255.255.255"));
                // straight to the PC too: works where a router drops broadcasts but still knows the PC
                String ip = p.pcIp();
                if (ip != null) targets.add(InetAddress.getByName(ip));
            }
            Network wifi = Net.wifi(c);
            try (DatagramSocket s = wifi != null ? Net.openSocket(wifi) : new DatagramSocket()) {
                s.setBroadcast(true);
                for (String mac : macs) {
                    byte[] pkt = packet(mac);
                    // three rounds: broadcasts get lost on a busy Wi-Fi, and repeats are harmless
                    for (int round = 0; round < 3; round++) {
                        for (InetAddress t : targets) {
                            s.send(new DatagramPacket(pkt, pkt.length, t, port));
                            if (port != 7) s.send(new DatagramPacket(pkt, pkt.length, t, 7));
                        }
                    }
                }
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "wake on this network: " + e);
            return false;
        }
    }

    /**
     * To the router's public address (a white IP or a DDNS name), where a UDP port is forwarded to the
     * PC or to the LAN broadcast. Works from mobile data too, so the socket is not tied to Wi-Fi.
     */
    private static boolean sendPublic(Prefs p, List<String> macs) {
        try {
            InetAddress to = InetAddress.getByName(p.pubHost());
            int port = p.pubWolPort();
            try (DatagramSocket s = new DatagramSocket()) {
                for (String mac : macs) {
                    byte[] pkt = packet(mac);
                    for (int round = 0; round < 3; round++) s.send(new DatagramPacket(pkt, pkt.length, to, port));
                }
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "wake via public address: " + e);
            return false;
        }
    }

    private static byte[] packet(String mac) {
        byte[] m = new byte[6];
        String[] parts = mac.split(":");
        for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(parts[i], 16);
        byte[] pkt = new byte[102];
        for (int i = 0; i < 6; i++) pkt[i] = (byte) 0xff;
        for (int i = 0; i < 16; i++) System.arraycopy(m, 0, pkt, 6 + i * 6, 6);
        return pkt;
    }

    private static InetAddress broadcast(LinkAddress la) throws Exception {
        byte[] a = la.getAddress().getAddress();
        int v = ((a[0] & 0xff) << 24) | ((a[1] & 0xff) << 16) | ((a[2] & 0xff) << 8) | (a[3] & 0xff);
        int prefix = la.getPrefixLength();
        int b = v | ~(prefix == 0 ? 0 : -1 << (32 - prefix));
        return InetAddress.getByAddress(new byte[]{(byte) (b >>> 24), (byte) (b >>> 16), (byte) (b >>> 8), (byte) b});
    }

    /** "aa-bb-cc-dd-ee-ff", "AABBCCDDEEFF", "aa:bb:..." to "AA:BB:CC:DD:EE:FF", or null. */
    static String normalizeMac(String s) {
        if (s == null) return null;
        String h = s.trim().replace(":", "").replace("-", "").replace(".", "");
        if (!h.matches("[0-9a-fA-F]{12}")) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) sb.append(':');
            sb.append(h.substring(i, i + 2).toUpperCase(Locale.ROOT));
        }
        return sb.toString();
    }
}
