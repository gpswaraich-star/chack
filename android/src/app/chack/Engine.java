package app.chack;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** History and exchange. Same rules as mac/Sources/Engine.swift. No Android UI types: the desktop app uses it too. */
final class Engine {
    static final long KEEP_FOR = 30L * 86_400_000;  // unpinned clips, and the memory of deleted ones
    static int keepRecent = 2000, keepImages = 200;  // only a safety net for storage
    java.util.function.LongSupplier clock = System::currentTimeMillis;  // replaced in tests

    interface Listener {
        void changed();
        void remoteCopy(Clip clip);
        void save(String json);
        void saveImage(String id, String mime, byte[] image) throws java.io.IOException;
        /** Null when this device doesn't have it. */
        byte[] loadImage(String id, String mime);
        /** Where a computer can be reached, for when it can't be found on the network. */
        void reachable(String peer, JSONArray addresses, int port);
    }

    /** Each field pair merges by "latest time wins". See Record in Engine.swift. */
    private static final class Record {
        String c;        // encrypted payload; null once deleted
        long t, pt, d;   // copied, pin changed, deleted
        boolean p;
        boolean alive() { return c != null && t > d; }
        long stamp() { return Math.max(t, Math.max(pt, d)); }

        static Record of(JSONObject o) {
            Record r = new Record();
            r.c = o.optString("c", null); r.t = o.optLong("t"); r.pt = o.optLong("pt"); r.d = o.optLong("d"); r.p = o.optBoolean("p");
            return r;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("c", c).put("t", t).put("p", p).put("pt", pt).put("d", d);  // a null c is left out
        }

        boolean merge(Record o) {
            boolean had = alive();
            boolean change = o.t > t || o.pt > pt || o.d > d;
            if (o.t > t) { t = o.t; c = o.c; }
            if (o.pt > pt) { pt = o.pt; p = o.p; }
            d = Math.max(d, o.d);
            if (t <= d) c = null;
            return change || had != alive();
        }
    }

    final Vault vault;
    final String deviceId, deviceName;
    private final Listener listener;
    private final Map<String, Record> records = new HashMap<>();
    private final Map<String, JSONObject> plain = new HashMap<>();
    private List<Clip> clips = new ArrayList<>();
    private long lastCopy;  // time of the newest copy the clipboard has already had its chance at
    private final List<Lan> links = new java.util.concurrent.CopyOnWriteArrayList<>();  // one on a phone, several on a computer
    volatile java.util.function.Supplier<JSONObject> me = JSONObject::new;  // a computer's addresses and port, for its phones
    private volatile boolean stopped;

    Engine(Vault vault, String deviceId, String deviceName, String saved, Listener listener) {
        this.vault = vault; this.deviceId = deviceId; this.deviceName = deviceName; this.listener = listener;
        if (saved != null) try {
            JSONObject all = new JSONObject(saved);
            for (Iterator<String> i = all.keys(); i.hasNext(); ) { String id = i.next(); records.put(id, Record.of(all.getJSONObject(id))); }
        } catch (JSONException e) { records.clear(); }
        rebuild();
        if (!clips.isEmpty()) lastCopy = (long) clips.get(0).time;
    }

    synchronized List<Clip> clips() { return clips; }
    byte[] tag() { return Lan.tag(vault); }
    boolean connected() { return !links.isEmpty(); }
    List<String> peers() { List<String> out = new ArrayList<>(); for (Lan l : links) out.add(l.peer); return out; }
    boolean viaBluetooth() { for (Lan l : links) if (!l.bluetooth) return false; return connected(); }
    void stop() { stopped = true; for (Lan l : links) new Thread(l::close).start(); }

    /** Clears out clips older than 30 days. */
    void expire() {
        int before = clips().size();
        synchronized (this) { tidy(); }
        if (clips().size() != before) listener.changed();
    }

    // --- Changes made here

    /** Never behind anything seen so far, so a slow clock can't make a new copy look old. */
    private long now() {
        long n = clock.getAsLong();
        for (Record r : records.values()) n = Math.max(n, r.stamp() + 1);
        return n;
    }

    boolean add(String text) {
        if (text == null || text.trim().isEmpty() || text.getBytes(StandardCharsets.UTF_8).length > Vault.MAX_BYTES) return false;
        try { return add(vault.clipId(text), new JSONObject().put("x", text)); } catch (Exception e) { return false; }
    }

    /** Save the image under imageId first. */
    boolean addImage(String id, String label, String mime, String thumb) {
        try { return add(id, new JSONObject().put("x", label).put("m", mime).put("h", thumb)); } catch (Exception e) { return false; }
    }

    String imageId(byte[] image) throws java.security.GeneralSecurityException { return vault.imageId(image); }

    private boolean add(String id, JSONObject payload) throws Exception {
        if (stopped) return false;
        Record r = new Record();
        r.c = vault.seal(payload.put("n", deviceName).put("i", deviceId), id);
        synchronized (this) {
            r.t = lastCopy = now();
            merge(id, r);
            tidy();
        }
        listener.changed();
        send(id);
        return true;
    }

    void setPinned(Clip c, boolean on) {
        synchronized (this) {
            Record r = new Record();
            r.p = on; r.pt = now();
            merge(c.id, r);
        }
        send(c.id);
        synchronized (this) { tidy(); }
        listener.changed();
    }

    void delete(Clip c) { delete(Collections.singletonList(c)); }

    void clearRecent() {
        List<Clip> gone = new ArrayList<>();
        for (Clip c : clips()) if (!c.pinned) gone.add(c);
        delete(gone);
    }

    private void delete(List<Clip> gone) {
        synchronized (this) {
            Record r = new Record();
            r.d = now();
            for (Clip c : gone) merge(c.id, r);
            tidy();
        }
        for (Clip c : gone) send(c.id);
        listener.changed();
    }

    private boolean merge(String id, Record r) {
        Record mine = records.get(id);
        if (mine == null) records.put(id, mine = new Record());
        return mine.merge(r);
    }

    /** The whole history re-encrypted for a new password, ready for a new Engine. Call stop() first. */
    synchronized String rekey(Vault next) throws Exception {
        JSONObject all = new JSONObject();
        for (Clip c : clips) {  // deleted clips are left behind: their new ids can't be known
            JSONObject p = new JSONObject(plain.get(c.id).toString());
            p.remove("sealed");
            String id;
            if (c.isImage()) {
                byte[] b = listener.loadImage(c.id, c.mime);
                if (b == null) continue;
                id = next.imageId(b);
                listener.saveImage(id, c.mime, b);
            } else id = next.clipId(c.text);
            all.put(id, records.get(c.id).json().put("c", next.seal(p, id)));
        }
        return all.toString();
    }

    // --- Exchange

    /** For one connection attempt. It becomes a link once the other side has proved it has the same email and password. */
    Lan newLan(boolean bluetooth) { return newLan(bluetooth, false); }

    /** For a connection that someone else made to this computer. */
    Lan answer() { return newLan(false, true); }

    private Lan newLan(boolean bluetooth, boolean answering) {
        return new Lan(vault, deviceId, bluetooth, answering, new Lan.Handler() {
            @Override public JSONObject hello() throws JSONException { return me.get().put("k", "hello"); }
            @Override public void ready(Lan l, JSONObject hello) {
                for (Lan o : links) if (o.peer.equals(l.peer)) o.close();  // its old connection
                links.add(l);
                if (stopped) { l.close(); return; }
                if (hello.optJSONArray("a") != null) listener.reachable(l.peer, hello.optJSONArray("a"), hello.optInt("port"));
                l.send(() -> new JSONObject().put("k", "index").put("r", index()));
                listener.changed();
            }
            @Override public void message(Lan l, JSONObject m) throws JSONException {
                switch (m.optString("k")) {
                    case "index": sendNewer(l, m.getJSONObject("r")); break;
                    case "rec": if (received(m)) forward(() -> m, m.has("b"), l); break;  // phones reach each other through a computer
                    case "synced": offerNewest(); forward(() -> new JSONObject().put("k", "synced"), true, l); break;  // they got its records too
                    default: break;
                }
            }
            @Override public void closed(Lan l) { links.remove(l); listener.changed(); }
        });
    }

    private synchronized JSONObject index() throws JSONException {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, Record> e : records.entrySet()) {
            Record r = e.getValue();
            o.put(e.getKey(), new JSONArray().put(r.t).put(r.pt).put(r.d));
        }
        return o;
    }

    private void sendNewer(Lan l, JSONObject theirs) {
        List<String> ids = new ArrayList<>();
        Map<String, Boolean> needsImage = new HashMap<>();
        synchronized (this) {
            for (Map.Entry<String, Record> e : records.entrySet()) {
                JSONArray o = theirs.optJSONArray(e.getKey());
                Record r = e.getValue();
                if (o != null && r.t <= o.optLong(0) && r.pt <= o.optLong(1) && r.d <= o.optLong(2)) continue;
                ids.add(e.getKey());
                needsImage.put(e.getKey(), o == null || o.optLong(0) <= o.optLong(2));  // it has no live copy
            }
            ids.sort((a, b) -> Long.compare(records.get(a).t, records.get(b).t));
        }
        for (String id : ids) l.send(() -> message(id, true, needsImage.get(id)), needsImage.get(id));
        l.send(() -> new JSONObject().put("k", "synced"), true);  // after the pictures
    }

    private void send(String id) {
        if (!connected()) return;
        boolean image = false;
        for (Clip c : clips()) if (c.id.equals(id)) image = c.isImage();
        forward(() -> message(id, false, true), image, null);
    }

    private void forward(Lan.Message m, boolean bulk, Lan except) { for (Lan l : links) if (l != except) l.send(m, bulk); }

    /** Built when it's about to leave, so waiting images don't fill memory. Null when the clip is gone. */
    private JSONObject message(String id, boolean old, boolean image) throws JSONException {
        JSONObject m;
        String mime = null;
        synchronized (this) {
            Record r = records.get(id);
            if (r == null) return null;
            m = r.json().put("k", "rec").put("id", id);
            if (r.alive() && plain.containsKey(id)) mime = plain.get(id).optString("m", null);
        }
        if (old) m.put("old", true);
        if (image && mime != null) {
            byte[] b = listener.loadImage(id, mime);
            if (b != null) m.put("b", Base64.getEncoder().encodeToString(b));
        }
        return m;
    }

    /** True when it changed something here. */
    private boolean received(JSONObject m) {
        String id = m.optString("id");
        if (stopped || !id.matches("[0-9a-f]{40}")) return false;
        Record r = Record.of(m);
        try {
            if (r.c != null) {
                JSONObject p = vault.open(r.c, id);
                if (p == null) return false;
                String mime = p.optString("m", null);
                if (mime != null && r.alive() && m.has("b")) listener.saveImage(id, mime, Base64.getDecoder().decode(m.getString("b")));
                else if (mime != null && r.alive() && listener.loadImage(id, mime) == null) return false;
            }
        } catch (Exception | OutOfMemoryError e) { return false; }
        synchronized (this) {
            if (!merge(id, r)) return false;
            tidy();
        }
        if (!m.optBoolean("old")) offerNewest();
        listener.changed();
        return true;
    }

    private void offerNewest() {
        Clip n;
        synchronized (this) {
            if (clips.isEmpty() || clips.get(0).time <= lastCopy) return;
            n = clips.get(0);
            lastCopy = (long) n.time;
        }
        if (!n.deviceId.equals(deviceId)) listener.remoteCopy(n);
    }

    // --- Storage

    /** Every device trims by the same rule, so they agree without telling each other. */
    private void tidy() {
        rebuild();
        int recent = 0, images = 0;
        long old = clock.getAsLong() - KEEP_FOR;
        boolean dropped = false;
        for (Clip c : clips) {
            if (c.pinned) continue;
            Record r = records.get(c.id);
            // Counted from the last copy or unpinning, so an old clip doesn't vanish the moment it's unpinned.
            if (Math.max(r.t, r.pt) <= old) { records.remove(c.id); dropped = true; }
            else if (recent < keepRecent && (!c.isImage() || images < keepImages)) { recent++; if (c.isImage()) images++; }
            else { records.remove(c.id); dropped = true; }
        }
        records.values().removeIf(r -> !r.alive() && r.stamp() <= old);
        if (dropped) rebuild();
        listener.save(saved());
    }

    synchronized String saved() {
        JSONObject all = new JSONObject();
        try { for (Map.Entry<String, Record> e : records.entrySet()) all.put(e.getKey(), e.getValue().json()); }
        catch (JSONException e) { throw new IllegalStateException(e); }
        return all.toString();
    }

    private synchronized void rebuild() {
        List<Clip> out = new ArrayList<>();
        Map<String, JSONObject> next = new HashMap<>();
        for (Map.Entry<String, Record> e : records.entrySet()) {
            Record r = e.getValue();
            if (!r.alive()) continue;
            String id = e.getKey();
            JSONObject p = plain.get(id);
            if (p == null || !r.c.equals(p.opt("sealed"))) {
                p = vault.open(r.c, id);
                if (p == null) continue;
                try { p.put("sealed", r.c); } catch (JSONException x) { continue; }
            }
            next.put(id, p);
            out.add(new Clip(id, p.optString("x"), p.optString("n"), p.optString("i"), r.t, r.p && r.pt > r.d, p.optString("m", null), p.optString("h", null)));
        }
        plain.clear();
        plain.putAll(next);
        out.sort((a, b) -> Double.compare(b.time, a.time));
        clips = out;
    }
}
