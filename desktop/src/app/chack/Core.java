package app.chack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;

/** The desktop app without its window or clipboard: who is signed in, what is stored, and the links to other devices. */
final class Core implements Engine.Listener {
    volatile Runnable onChange = () -> { };
    volatile Consumer<Clip> onRemote = c -> { };
    volatile Engine engine;  // null until linked
    volatile Hub hub;
    private final Path home, images;
    private final String name;
    private final int port;
    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "chack-io"); t.setDaemon(true); return t;
    });
    private final JSONObject settings;  // guarded by itself
    private Engine dirty;  // has unsaved changes; guarded by this
    private Set<String> pictures = new HashSet<>();  // stored now; guarded by this

    Core(Path home, String name, int port) throws IOException {
        this.home = home; this.name = name; this.port = port;
        images = home.resolve("images");
        Files.createDirectories(images);
        if (!Native.WINDOWS) Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwx------"));
        JSONObject s = new JSONObject();
        try { s = new JSONObject(Files.readString(home.resolve("settings.json"))); } catch (IOException | RuntimeException ignored) { }
        settings = s;
        if (setting("device").isEmpty()) set("device", "pc-" + UUID.randomUUID());  // Hub relies on "pc-"
        io.scheduleWithFixedDelay(() -> { Engine e = engine; if (e != null) e.expire(); }, 1, 1, TimeUnit.HOURS);
    }

    String setting(String key) { synchronized (settings) { return settings.optString(key, ""); } }

    void set(String key, String value) {
        synchronized (settings) {
            if (settings.optString(key, "").equals(value)) return;
            settings.put(key, value);
            try { write(home.resolve("settings.json"), settings.toString().getBytes(StandardCharsets.UTF_8)); } catch (IOException e) { log("settings not saved", e); }
        }
    }

    String email() { return setting("email"); }

    // --- Signing in

    /** False when nobody has signed in here yet. */
    boolean resume() {
        try {
            byte[] keys = Native.unprotect(Files.readAllBytes(home.resolve("session")));
            if (keys.length != 64) return false;
            begin(new Vault(java.util.Arrays.copyOf(keys, 32), java.util.Arrays.copyOfRange(keys, 32, 64)));
            return true;
        } catch (IOException | RuntimeException e) { return false; }
    }

    void link(String email, Vault v) throws IOException {
        saveSession(v);
        set("email", Vault.normalizeEmail(email));
        begin(v);
        onChange.run();
    }

    private void saveSession(Vault v) throws IOException {
        byte[] keys = java.util.Arrays.copyOf(v.enc, 64);
        System.arraycopy(v.id, 0, keys, 32, 32);
        write(home.resolve("session"), Native.protect(keys));
    }

    private void begin(Vault v) {
        String saved = null;
        try { saved = Files.readString(history(v)); } catch (IOException ignored) { }
        Engine e = new Engine(v, setting("device"), name, saved, this);
        synchronized (this) { pictures = new HashSet<>(); for (Clip c : e.clips()) if (c.isImage()) pictures.add(c.id); }
        engine = e;
        e.expire();
        hub = new Hub(e, this, port);
        hub.start();
        io.execute(this::sweep);
    }

    private void end() {
        Hub h = hub;
        if (h != null) h.stop();
        if (engine != null) engine.stop();
        flush();
        engine = null;
        hub = null;
    }

    /** Also erases this device's history. Other devices keep theirs. */
    void unlink() {
        Engine e = engine;
        if (e == null) return;
        end();
        try {
            Files.deleteIfExists(home.resolve("session"));
            Files.deleteIfExists(history(e.vault));
        } catch (IOException x) { log("not everything was erased", x); }
        synchronized (this) { pictures = new HashSet<>(); }
        io.execute(this::sweep);
        set("email", ""); set("known", "");
        onChange.run();
    }

    /** Re-encrypts everything here. Other devices need the new password before they connect again. */
    void changePassword(Vault next) throws Exception {
        Engine old = engine;
        end();
        leaving = old.vault; moving = next;
        try {
            write(history(next), old.rekey(next).getBytes(StandardCharsets.UTF_8));
            saveSession(next);
        } catch (Exception e) { moving = leaving = null; begin(old.vault); throw e; }
        moving = leaving = null;
        Files.deleteIfExists(history(old.vault));
        begin(next);
        onChange.run();
    }

    void quit() { Hub h = hub; if (h != null) h.stop(); flush(); }

    // --- Storage. History and pictures are encrypted; only the "session" file holds the key.

    /** Named after the password's tag, so a password change switches over in one step: when the new session is saved. */
    private Path history(Vault v) { return home.resolve("history-" + Hub.hex(Lan.tag(v)) + ".json"); }

    static void write(Path p, byte[] b) throws IOException {
        Path tmp = Files.createTempFile(p.getParent(), ".new", null);  // readable only by this user
        try {
            Files.write(tmp, b);
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(tmp); }
    }

    /** Called for every clip during a big catch-up, so the writing is done a moment later, once. */
    @Override public void save(String json) {
        Engine e = engine;
        if (e == null) return;
        synchronized (this) {
            if (dirty == e) return;
            dirty = e;
        }
        io.schedule(this::flush, 300, TimeUnit.MILLISECONDS);
    }

    void flush() {
        synchronized (home) {  // so signing out waits for a save that has begun
            Engine e;
            synchronized (this) { e = dirty; dirty = null; }
            if (e != null) try { write(history(e.vault), e.saved().getBytes(StandardCharsets.UTF_8)); } catch (IOException x) { log("history not saved", x); }
        }
    }

    @Override public void changed() {
        Engine e = engine;
        if (e != null) {
            Set<String> gone;
            synchronized (this) {
                Set<String> now = new HashSet<>();
                for (Clip c : e.clips()) if (c.isImage()) now.add(c.id);
                gone = pictures;
                gone.removeAll(now);
                pictures = now;
            }
            for (String id : gone) try { Files.deleteIfExists(images.resolve(id)); } catch (IOException x) { log("picture not deleted", x); }
        }
        onChange.run();
    }

    /** Pictures nothing refers to, for example after a crash or a password change. */
    private void sweep() {
        long recent = System.currentTimeMillis() - 60_000;  // may still be on its way into the history
        boolean all = engine == null;
        try (Stream<Path> files = Files.list(images)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                FileTime t = Files.getLastModifiedTime(p);
                synchronized (this) { if (!all && (pictures.contains(p.getFileName().toString()) || t.toMillis() > recent)) continue; }
                Files.deleteIfExists(p);
            }
        } catch (IOException x) { log("pictures not checked", x); }
    }

    private volatile Vault moving, leaving;  // set while the password is being changed

    @Override public void saveImage(String id, String mime, byte[] image) throws IOException {
        Engine e = engine;
        Vault v = moving != null ? moving : e == null ? null : e.vault;
        if (v == null) throw new IOException("signed out");
        saveImage(v, id, image);
    }

    private void saveImage(Vault v, String id, byte[] image) throws IOException {
        try { write(images.resolve(id), v.sealBlob(image, id)); } catch (GeneralSecurityException x) { throw new IOException(x); }
    }

    @Override public byte[] loadImage(String id, String mime) {
        Engine e = engine;
        Vault v = leaving != null ? leaving : e == null ? null : e.vault;
        if (v == null) return null;
        try { return v.openBlob(Files.readAllBytes(images.resolve(id)), id); } catch (IOException | GeneralSecurityException | RuntimeException x) { return null; }
    }

    boolean add(Picture p) {
        Engine e = engine;
        if (e == null) return false;
        try {
            String id = e.imageId(p.data);
            saveImage(id, p.mime, p.data);
            return e.addImage(id, p.label, p.mime, p.thumb);
        } catch (IOException | GeneralSecurityException x) { log("picture not added", x); return false; }
    }

    // --- From the links

    @Override public void remoteCopy(Clip c) { onRemote.accept(c); }

    @Override public void reachable(String peer, JSONArray addresses, int port) {
        if (!peer.matches("[\\w-]{4,80}") || port < 1 || port > 65535) return;
        JSONArray good = new JSONArray();
        for (int i = 0; i < addresses.length() && good.length() < 8; i++) if (addresses.optString(i).matches("[0-9.]{7,15}")) good.put(addresses.optString(i));
        JSONObject known = known();
        set("known", known.put(Hub.shortId(peer), new JSONObject().put("a", good).put("port", port)).toString());
    }

    /** Computers linked before, by short id, for when they can't be found by name. */
    JSONObject known() { try { return new JSONObject(setting("known")); } catch (RuntimeException e) { return new JSONObject(); } }

    static void log(String what, Throwable e) { System.err.println("Chack: " + what + (e == null ? "" : ": " + e)); }
}
