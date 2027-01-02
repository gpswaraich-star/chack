package app.chack;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.util.Log;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Keeps a connection to a Mac or PC: over the same Wi-Fi if possible, otherwise (Mac only) over Bluetooth. */
final class Nearby {
    private static final String TYPE = "_chack._tcp";
    private final App app;
    private final Engine engine;
    private final NsdManager nsd;
    private final ConnectivityManager net;
    private final Object lock = new Object();
    private Network wifi;  // guarded by lock, like found and nudged
    private final java.util.Set<String> found = new java.util.LinkedHashSet<>();  // one is enough: computers pass clips on
    volatile boolean other;  // a computer with a different email or password is on this network
    private boolean nudged;
    private volatile boolean stopped;
    private volatile Lan live;
    private NsdManager.DiscoveryListener discovery;

    private final ConnectivityManager.NetworkCallback wifiWatch = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { synchronized (lock) { wifi = n; }
            Lan l = live;
            if (l != null && l.bluetooth) l.close();  // try the faster way now
            app.main.post(() -> { discover(); nudge(); }); }
        @Override public void onLost(Network n) { synchronized (lock) { if (n.equals(wifi)) wifi = null; } Lan l = live; if (l != null && !l.bluetooth) l.close(); }
    };

    Nearby(App app, Engine engine) {
        this.app = app;
        this.engine = engine;
        nsd = app.getSystemService(NsdManager.class);
        net = app.getSystemService(ConnectivityManager.class);
    }

    void start() {
        // No internet capability asked for: a router without internet still counts.
        net.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiWatch);
        discover();
        new Thread(this::loop, "chack-nearby").start();
    }

    void stop() {
        stopped = true;
        net.unregisterNetworkCallback(wifiWatch);
        endDiscovery();
        Lan l = live;
        if (l != null) new Thread(l::close).start();
        nudge();
    }

    void nudge() { synchronized (lock) { nudged = true; lock.notifyAll(); } }

    private void endDiscovery() {
        if (discovery == null) return;
        try { nsd.stopServiceDiscovery(discovery); } catch (RuntimeException ignored) { }  // it never started
        discovery = null;
    }

    /** Main thread. Restarted on every Wi-Fi change, because Android's discovery doesn't always survive one. */
    private void discover() {
        if (stopped) return;
        endDiscovery();
        other = false;
        synchronized (lock) { found.clear(); }
        StringBuilder tag = new StringBuilder();
        for (byte b : engine.tag()) tag.append(String.format(java.util.Locale.ROOT, "%02x", b));
        String prefix = "chack-" + tag;
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onServiceFound(NsdServiceInfo s) {
                if (s.getServiceName().startsWith("chack-") && !s.getServiceName().startsWith(prefix)) { other = true; app.changed(); }
                if (s.getServiceName().startsWith(prefix)) {
                    synchronized (lock) { found.add(s.getServiceName()); }
                    Lan l = live;
                    if (l != null && l.bluetooth) l.close();
                    nudge();
                }
            }
            @Override public void onServiceLost(NsdServiceInfo s) { synchronized (lock) { found.remove(s.getServiceName()); } }
            @Override public void onStartDiscoveryFailed(String t, int code) { Log.w("Chack", "discovery failed " + code); }
            @Override public void onStopDiscoveryFailed(String t, int code) { }
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
        };
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery); }
        catch (RuntimeException e) { Log.w("Chack", "discovery refused", e); discovery = null; }
    }

    private void loop() {
        long delay = 1000;
        while (!stopped) {
            List<String> names;
            Network via;
            synchronized (lock) { nudged = false; names = new java.util.ArrayList<>(found); via = wifi; }
            long began = System.currentTimeMillis();
            try { connect(names, via); } catch (Exception e) { Log.i("Chack", "link ended: " + e); }
            live = null;
            if (System.currentTimeMillis() - began > 30_000) delay = 1000;
            synchronized (lock) {
                if (!nudged && !stopped) try { lock.wait(delay); } catch (InterruptedException e) { return; }
            }
            delay = Math.min(delay * 2, 60_000);
        }
    }

    private void connect(List<String> names, Network via) throws Exception {
        Socket s = null;
        for (String name : names) {
            NsdServiceInfo at = s == null ? resolve(name) : null;
            if (at != null) for (InetAddress a : addresses(at)) if (s == null) s = open(a, at.getPort(), via);
        }
        // Not announced here: try where the computer was last time.
        if (via != null) for (String ip : app.macAddresses()) if (s == null && !ip.isEmpty()) s = open(InetAddress.getByName(ip), app.macPort(), via);
        if (s == null) { connectBluetooth(); return; }
        Lan l = engine.newLan(false);
        live = l;
        if (stopped) { s.close(); return; }
        l.run(s);
    }

    private static Socket open(InetAddress a, int port, Network via) {
        Socket s = null;
        try {
            s = via == null ? new Socket() : via.getSocketFactory().createSocket();  // Wi-Fi even if it has no internet
            s.connect(new InetSocketAddress(a, port), 3000);
            return s;
        } catch (java.io.IOException e) {
            try { if (s != null) s.close(); } catch (java.io.IOException ignored) { }
            return null;
        }
    }

    private void connectBluetooth() throws Exception {
        Radio r = new Radio();
        try {
            if (stopped || !r.connect(app, engine.tag())) {
                if (r.otherAccount) { other = true; app.changed(); }
                return;
            }
            synchronized (lock) { if (nudged && !found.isEmpty()) return; }  // Wi-Fi turned up meanwhile
            Lan l = engine.newLan(true);
            l.onBulk = r::hurry;
            live = l;
            if (stopped) return;
            l.run(r.socket.getInputStream(), r.socket.getOutputStream(), r.socket);
        } finally { r.close(); }
    }

    @SuppressWarnings("deprecation")
    private static List<InetAddress> addresses(NsdServiceInfo s) {
        return Build.VERSION.SDK_INT >= 34 ? s.getHostAddresses() : Collections.singletonList(s.getHost());
    }

    @SuppressWarnings("deprecation")
    private NsdServiceInfo resolve(String name) throws InterruptedException {
        NsdServiceInfo ask = new NsdServiceInfo();
        ask.setServiceName(name);
        ask.setServiceType(TYPE);
        NsdServiceInfo[] got = {null};
        CountDownLatch done = new CountDownLatch(1);
        nsd.resolveService(ask, new NsdManager.ResolveListener() {
            @Override public void onServiceResolved(NsdServiceInfo s) { got[0] = s; done.countDown(); }
            @Override public void onResolveFailed(NsdServiceInfo s, int code) { done.countDown(); }
        });
        return done.await(5, TimeUnit.SECONDS) ? got[0] : null;
    }
}
