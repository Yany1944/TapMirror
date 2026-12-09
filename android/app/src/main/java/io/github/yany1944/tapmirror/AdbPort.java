package io.github.yany1944.tapmirror;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.util.Log;

import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Finds the port of this phone's own Wireless debugging. Android picks a random port and announces
 * it over mDNS as "_adb-tls-connect._tcp". The PC used to look for that announcement itself, but
 * a firewall or the network can hide it from the PC (limon's Samsung on Android 17), while the
 * phone sees its own announcement. With the port in START the PC connects at once.
 */
final class AdbPort {
    private static final String TYPE = "_adb-tls-connect._tcp";

    private AdbPort() {}

    /** The port, or 0 if Wireless debugging didn't announce itself within {@code timeoutMs}. Blocking. */
    static int find(Context c, Network wifi, long timeoutMs) {
        Set<String> own = ownAddresses(c, wifi);
        if (own.isEmpty()) return 0;
        NsdManager nsd = c.getSystemService(NsdManager.class);
        AtomicInteger port = new AtomicInteger();
        Object lock = new Object();
        // resolveService takes one request at a time: the others wait here
        ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
        boolean[] resolving = {false};

        Runnable[] next = new Runnable[1];
        NsdManager.ResolveListener[] resolver = new NsdManager.ResolveListener[1];
        resolver[0] = new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo info, int error) {
                Log.i(Net.TAG, "adb port: can't resolve " + info.getServiceName() + ": " + error);
                synchronized (lock) { resolving[0] = false; }
                next[0].run();
            }

            @Override
            public void onServiceResolved(NsdServiceInfo info) {
                boolean ours = false;
                for (InetAddress a : hosts(info)) if (own.contains(plain(a))) ours = true;
                Log.i(Net.TAG, "adb port: " + info.getServiceName() + " at " + hosts(info) + ":" + info.getPort()
                        + (ours ? " (this phone)" : ""));
                synchronized (lock) {
                    resolving[0] = false;
                    if (ours && info.getPort() > 0) {
                        port.set(info.getPort());
                        lock.notifyAll();
                    }
                }
                next[0].run();
            }
        };
        next[0] = () -> {
            NsdServiceInfo info;
            synchronized (lock) {
                if (resolving[0] || port.get() != 0 || queue.isEmpty()) return;
                info = queue.poll();
                resolving[0] = true;
            }
            try {
                nsd.resolveService(info, resolver[0]);
            } catch (Exception e) {
                synchronized (lock) { resolving[0] = false; }
            }
        };

        NsdManager.DiscoveryListener discovery = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String type, int error) {
                Log.i(Net.TAG, "adb port: discovery failed: " + error);
                synchronized (lock) { lock.notifyAll(); }
            }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onServiceLost(NsdServiceInfo info) { }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                synchronized (lock) { queue.add(info); }
                next[0].run();
            }
        };

        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (Exception e) {
            Log.i(Net.TAG, "adb port: can't search: " + e);
            return 0;
        }
        long until = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (port.get() == 0) {
                long left = until - System.currentTimeMillis();
                if (left <= 0) break;
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        try {
            nsd.stopServiceDiscovery(discovery);
        } catch (Exception ignored) {
        }
        return port.get();
    }

    @SuppressWarnings("deprecation")
    private static List<InetAddress> hosts(NsdServiceInfo info) {
        if (Build.VERSION.SDK_INT >= 34) return info.getHostAddresses();
        return info.getHost() == null ? List.of() : List.of(info.getHost());
    }

    /** The address without an IPv6 scope ("%wlan0"), which differs between the two sides. */
    private static String plain(InetAddress a) {
        String h = a.getHostAddress();
        int pct = h == null ? -1 : h.indexOf('%');
        return pct < 0 ? h : h.substring(0, pct);
    }

    private static Set<String> ownAddresses(Context c, Network wifi) {
        Set<String> s = new HashSet<>();
        LinkProperties lp = c.getSystemService(ConnectivityManager.class).getLinkProperties(wifi);
        if (lp != null) {
            for (LinkAddress la : lp.getLinkAddresses()) {
                s.add(plain(la.getAddress()));
            }
        }
        return s;
    }
}
