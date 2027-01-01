package app.chack;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.jmdns.JmDNS;
import javax.jmdns.ServiceEvent;
import javax.jmdns.ServiceInfo;
import javax.jmdns.ServiceListener;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Links this computer to the others. Phones and computers can connect to it, and it connects to any Mac or PC it finds
 * with the same email and password, so it works with or without a Mac. Announced the same way the Mac app does it.
 */
final class Hub {
    static final int PORT = 47821;
    private static final String TYPE = "_chack._tcp.local.";
    private final Engine engine;
    private final Core core;
    private final int wanted;
    private final String prefix, self;
    private final Map<String, Set<InetSocketAddress>> found = new ConcurrentHashMap<>();  // by short id
    private final Map<String, Long> since = new HashMap<>();  // when each was first missing a link; only used by dial()
    private final Set<String> dialing = ConcurrentHashMap.newKeySet();
    private final Map<String, JmDNS> names = new HashMap<>();  // by own address; guarded by itself
    private final AtomicInteger callers = new AtomicInteger();
    private volatile ServerSocket server;
    private volatile boolean stopped;
    volatile boolean other;  // a computer with a different email or password is on this network

    Hub(Engine engine, Core core, int port) {
        this.engine = engine; this.core = core; wanted = port;
        prefix = "chack-" + hex(Lan.tag(engine.vault)) + "-";
        self = shortId(engine.deviceId);
    }

    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x)); return s.toString(); }
    /** The part of a device id that is in its announced name. */
    static String shortId(String id) { return id.substring(0, Math.min(8, id.length())); }
    int port() { ServerSocket s = server; return s == null ? wanted : s.getLocalPort(); }

    void start() {
        try { server = new ServerSocket(wanted); }
        catch (IOException e) {
            try { server = new ServerSocket(0); } catch (IOException x) { Core.log("can't accept connections", x); }  // the usual port is taken
        }
        engine.me = () -> new JSONObject().put("a", new JSONArray(addresses())).put("port", port());
        if (server != null) thread("chack-accept", this::accept);
        // Apart, because announcing can hang on a network that blocks it, and known devices should still be reached.
        thread("chack-announce", () -> every(5000, this::announce));
        thread("chack-look", () -> every(1000, this::dial));
    }

    void stop() {
        stopped = true;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        synchronized (names) { names.values().forEach(Hub::quietly); names.clear(); names.notifyAll(); }
    }

    private static void thread(String name, Runnable r) { Thread t = new Thread(r, name); t.setDaemon(true); t.start(); }
    private static void quietly(JmDNS j) { thread("chack-bye", () -> { try { j.close(); } catch (IOException ignored) { } }); }

    private void accept() {
        while (!stopped) {
            try {
                Socket s = server.accept();
                if (callers.incrementAndGet() > 16) { callers.decrementAndGet(); s.close(); continue; }
                thread("chack-link", () -> { try { run(engine.answer(), s); } finally { callers.decrementAndGet(); } });
            } catch (IOException e) { if (!stopped) Core.log("accept", e); pause(200); }
        }
    }

    private void run(Lan l, Socket s) {
        try (s) { if (!stopped) l.run(s); } catch (Exception e) { if (!(e instanceof IOException || e instanceof java.security.GeneralSecurityException)) Core.log("link ended", e); }
    }

    // --- Finding others

    private void every(long ms, Runnable r) {
        while (!stopped) {
            try { r.run(); } catch (RuntimeException e) { Core.log("looking for devices", e); }
            pause(ms);
        }
    }

    private static void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }

    static List<String> addresses() {
        Set<String> out = new TreeSet<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) if (a instanceof Inet4Address && !a.isLinkLocalAddress()) out.add(a.getHostAddress());
            }
        } catch (IOException ignored) { }
        return new ArrayList<>(out);
    }

    /** Keeps the announcement in step with the networks this computer is on. */
    private void announce() {
        List<String> now = addresses();
        Set<String> before;
        synchronized (names) {
            before = new HashSet<>(names.keySet());
            for (String gone : before) if (!now.contains(gone)) quietly(names.remove(gone));
        }
        for (String a : now) if (!before.contains(a) && !stopped) {
            try {
                JmDNS j = JmDNS.create(InetAddress.getByName(a), "chack-" + self + "-" + a.replace('.', '-'));
                synchronized (names) { if (stopped) { quietly(j); return; } names.put(a, j); }
                j.addServiceListener(TYPE, watch);
                if (server != null) j.registerService(ServiceInfo.create(TYPE, prefix + self, port(), ""));
            } catch (IOException | RuntimeException e) { Core.log("can't announce on " + a, e); }
        }
    }

    private final ServiceListener watch = new ServiceListener() {
        @Override public void serviceAdded(ServiceEvent e) {
            if (e.getName().startsWith("chack-") && !e.getName().startsWith(prefix)) { other = true; core.onChange.run(); }
            if (id(e) != null) e.getDNS().requestServiceInfo(TYPE, e.getName());
        }
        @Override public void serviceResolved(ServiceEvent e) {
            String id = id(e);
            if (id == null) return;
            Set<InetSocketAddress> at = ConcurrentHashMap.newKeySet();
            for (Inet4Address a : e.getInfo().getInet4Addresses()) at.add(new InetSocketAddress(a, e.getInfo().getPort()));
            if (!at.isEmpty()) found.put(id, at);
        }
        @Override public void serviceRemoved(ServiceEvent e) { String id = id(e); if (id != null) found.remove(id); }

        private String id(ServiceEvent e) {
            String n = e.getName();
            if (!n.startsWith(prefix) || n.length() < prefix.length() + 8) return null;
            String id = n.substring(prefix.length(), prefix.length() + 8);  // without the " (2)" of a renamed one
            return id.equals(self) ? null : id;
        }
    };

    /** Keeps a link open to every computer that can be reached. */
    private void dial() {
        Map<String, Set<InetSocketAddress>> all = new HashMap<>();
        JSONObject known = core.known();
        for (String id : known.keySet()) {
            JSONObject k = known.optJSONObject(id);
            if (k == null || k.optJSONArray("a") == null || id.equals(self)) continue;
            Set<InetSocketAddress> at = new java.util.LinkedHashSet<>();
            for (Object a : k.getJSONArray("a")) at.add(new InetSocketAddress(a.toString(), k.optInt("port")));
            all.put(id, at);
        }
        for (String id : found.keySet()) {  // what was just announced goes first
            Set<InetSocketAddress> at = new java.util.LinkedHashSet<>(found.getOrDefault(id, Set.of()));
            at.addAll(all.getOrDefault(id, Set.of()));
            all.put(id, at);
        }
        Set<String> linked = new HashSet<>();
        for (String p : engine.peers()) linked.add(shortId(p));
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Set<InetSocketAddress>> e : all.entrySet()) {
            String id = e.getKey();
            if (linked.contains(id)) { since.remove(id); continue; }
            long waiting = now - since.computeIfAbsent(id, x -> now);
            // Two PCs would both connect at once, so one of them waits. It still tries later, in case of a firewall on one side.
            if (id.startsWith("pc-") && self.compareTo(id) > 0 && waiting < 10_000) continue;
            if (!dialing.add(id)) continue;
            boolean announced = found.containsKey(id);
            thread("chack-dial", () -> {
                try {
                    for (InetSocketAddress a : e.getValue()) {
                        Socket s = new Socket();
                        try { s.connect(a, 3000); } catch (IOException | RuntimeException x) { try { s.close(); } catch (IOException ignored) { } continue; }
                        run(engine.newLan(false), s);
                        break;
                    }
                    pause(announced ? 2000 + (long) (Math.random() * 1000) : 20_000);
                } finally { dialing.remove(id); }
            });
        }
    }
}
