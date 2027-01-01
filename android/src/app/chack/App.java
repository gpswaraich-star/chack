package app.chack;

import android.app.Application;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;

/** Owns the engine for the whole process. Fields are used on the main thread. */
public final class App extends Application implements Engine.Listener {
    static App get(Context c) { return (App) c.getApplicationContext(); }

    final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService io = Executors.newSingleThreadExecutor();
    volatile Nearby nearby;  // while SyncService runs
    volatile Engine engine;  // null when not linked
    Runnable onChange;
    private SharedPreferences prefs;

    @Override public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("session", MODE_PRIVATE);
        if (!prefs.contains("enc")) return;
        Base64.Decoder d = Base64.getDecoder();
        Vault v = new Vault(d.decode(prefs.getString("enc", "")), d.decode(prefs.getString("id", "")));
        String saved = null;
        try { saved = new String(Files.readAllBytes(historyFile(v)), StandardCharsets.UTF_8); } catch (IOException ignored) { }
        begin(v, saved);
    }

    /** Named after the password, so a password change switches over in one step: when the new keys are saved. */
    private java.nio.file.Path historyFile(Vault v) {
        StringBuilder s = new StringBuilder("history-");
        for (byte b : Lan.tag(v)) s.append(String.format(java.util.Locale.ROOT, "%02x", b));
        return getFilesDir().toPath().resolve(s + ".json");
    }
    String email() { return prefs.getString("email", ""); }

    List<String> macAddresses() { return Arrays.asList(prefs.getString("mac", "").split(" ")); }
    int macPort() { return prefs.getInt("port", 47821); }

    void link(String email, Vault v) {
        Base64.Encoder e = Base64.getEncoder();
        prefs.edit().putString("email", Vault.normalizeEmail(email)).putString("enc", e.encodeToString(v.enc)).putString("id", e.encodeToString(v.id)).apply();
        begin(v, null);
        SyncService.start(this);
        changed();
    }

    /** Keeps the history. Reports whether it worked, on the main thread. */
    void changePassword(String password, Consumer<Boolean> done) {
        Engine old = engine;
        io.execute(() -> {
            try {
                Vault next = Vault.derive(email(), password);
                if (old == null || java.util.Arrays.equals(Lan.tag(next), old.tag())) { main.post(() -> done.accept(old != null)); return; }
                old.stop();
                String json = old.rekey(next);
                Files.write(historyFile(next).toFile().toPath(), json.getBytes(StandardCharsets.UTF_8));
                Base64.Encoder e = Base64.getEncoder();
                if (!prefs.edit().putString("enc", e.encodeToString(next.enc)).putString("id", e.encodeToString(next.id)).commit()) throw new IOException("not saved");
                Files.deleteIfExists(historyFile(old.vault));
                main.post(() -> { restart(next, json); done.accept(true); });
            } catch (Exception | OutOfMemoryError x) {
                android.util.Log.w("Chack", "password not changed", x);
                main.post(() -> { if (old != null) restart(old.vault, old.saved()); done.accept(false); });
            }
        });
    }

    private void restart(Vault v, String saved) {
        if (nearby != null) nearby.stop();
        begin(v, saved);
        if (nearby != null) { nearby = new Nearby(this, engine); nearby.start(); }
        changed();
    }

    private void begin(Vault v, String saved) {
        String device = prefs.getString("device", null);
        if (device == null) prefs.edit().putString("device", device = UUID.randomUUID().toString()).apply();
        String name = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
        engine = new Engine(v, device, name == null || name.isEmpty() ? Build.MODEL : name, saved, this);
        offerShortcut(true);
    }

    /** Also erases this phone's history. Other devices keep theirs. */
    void unlink() {
        Engine old = engine;
        engine = null;
        prefs.edit().remove("email").remove("enc").remove("id").remove("last").remove("mac").remove("port").apply();
        offerShortcut(false);
        SyncService.stop(this);
        if (old != null) old.stop();
        io.execute(() -> {
            File[] files = getFilesDir().listFiles((dir, name) -> name.startsWith("history"));
            if (files != null) for (File f : files) f.delete();
            File[] all = imageDir(this).listFiles();
            if (all != null) for (File f : all) f.delete();
        });
        changed();
    }

    /**
     * Sends the clipboard if it holds something new, then reports whether it did, on the main thread.
     * Android only allows this while one of our windows has focus, so keep the window open until then.
     */
    void sendClipboard(boolean force, Consumer<Boolean> done) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        ClipDescription desc = cm.getPrimaryClipDescription();
        boolean secret = desc != null && desc.getExtras() != null && desc.getExtras().getBoolean("android.content.extra.IS_SENSITIVE");
        ClipData clip = engine == null || desc == null || secret ? null : cm.getPrimaryClip();
        ClipData.Item item = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0);
        CharSequence text = item == null ? null : item.getText();
        Uri uri = item == null ? null : item.getUri();
        // Galleries label copied pictures differently, so ask what the item really is.
        boolean picture = uri != null && (desc.hasMimeType("image/*") || isPicture(uri));
        if (picture) text = null;
        String key = text != null ? text.toString() : String.valueOf(uri);
        if (item == null || (!force && key.hashCode() == prefs.getInt("last", 0))) { done.accept(false); return; }
        if (text != null) {
            boolean sent = engine.add(key);
            if (sent) remember(key);
            done.accept(sent);
        } else if (picture && !ImageProvider.AUTHORITY.equals(uri.getAuthority())) {
            remember(key);
            sendImage(uri, done);
        } else done.accept(false);
    }

    private boolean isPicture(Uri uri) {
        try { return String.valueOf(getContentResolver().getType(uri)).startsWith("image/"); } catch (RuntimeException e) { return false; }
    }

    void sendImage(Uri uri, Consumer<Boolean> done) { sendImages(java.util.Collections.singletonList(uri), sent -> done.accept(sent > 0)); }

    /** Reports how many were sent. The last one ends up on the other clipboards. */
    void sendImages(List<Uri> uris, Consumer<Integer> done) {
        io.execute(() -> {
            int sent = 0;
            for (Uri u : uris) if (addImage(u)) sent++;
            int n = sent;
            main.post(() -> done.accept(n));
        });
    }

    /** Puts "My computer" among the suggestions at the top of the share menu. */
    private void offerShortcut(boolean on) {
        android.content.pm.ShortcutManager m = getSystemService(android.content.pm.ShortcutManager.class);
        try {
            if (!on) { m.removeAllDynamicShortcuts(); return; }
            m.setDynamicShortcuts(java.util.Collections.singletonList(new android.content.pm.ShortcutInfo.Builder(this, "mac")
                    .setShortLabel("My computer").setIcon(android.graphics.drawable.Icon.createWithResource(this, R.mipmap.ic_launcher))
                    .setCategories(java.util.Collections.singleton("app.chack.SEND")).setLongLived(true)
                    .setIntent(new android.content.Intent(android.content.Intent.ACTION_MAIN).setClass(this, MainActivity.class)).build()));
        } catch (RuntimeException e) { android.util.Log.w("Chack", "no share shortcut", e); }
    }

    /** Blocks. */
    boolean addImage(Uri uri) {
        Engine e = engine;
        if (e == null) return false;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            Pictures p = Pictures.read(in);
            String id = e.imageId(p.data);
            File f = imageFile(id, p.mime);
            Files.write(f.toPath(), p.data);
            return e.addImage(id, p.label, p.mime, p.thumb);
        } catch (Exception | OutOfMemoryError x) { android.util.Log.w("Chack", "image not sent", x); return false; }
    }

    static File imageDir(Context c) { File d = new File(c.getFilesDir(), "images"); d.mkdirs(); return d; }
    private File imageFile(String id, String mime) { return new File(imageDir(this), id + ("image/png".equals(mime) ? ".png" : ".jpg")); }

    private void prune(Engine e) {
        Set<String> keep = new HashSet<>();
        for (Clip c : e.clips()) keep.add(c.id);
        long recent = System.currentTimeMillis() - 60_000;  // its clip may not be in the list yet
        File[] all = imageDir(this).listFiles();
        if (all != null) for (File f : all) if (!keep.contains(f.getName().split("\\.")[0]) && f.lastModified() < recent) f.delete();
    }

    private void remember(String text) { prefs.edit().putInt("last", text.hashCode()).apply(); }

    /** Puts a clip on this phone's clipboard. */
    boolean copy(Clip clip) {
        if (!clip.isImage()) { remember(clip.text); return put(ClipData.newPlainText("Chack", clip.text)); }
        File f = imageFile(clip.id, clip.mime);
        return f.exists() && put(ClipData.newUri(getContentResolver(), "Chack", ImageProvider.uri(f)));
    }

    private boolean put(ClipData data) {
        try { getSystemService(ClipboardManager.class).setPrimaryClip(data); return true; }
        catch (RuntimeException e) { android.util.Log.w("Chack", "clipboard refused", e); return false; }
    }

    // Engine callbacks, from any thread.
    @Override public void changed() { main.post(() -> { if (onChange != null) onChange.run(); }); }
    @Override public void remoteCopy(Clip clip) { main.post(() -> copy(clip)); }
    @Override public void saveImage(String id, String mime, byte[] image) throws IOException { Files.write(imageFile(id, mime).toPath(), image); }
    @Override public byte[] loadImage(String id, String mime) {
        try { return Files.readAllBytes(imageFile(id, mime).toPath()); } catch (IOException e) { return null; }
    }
    @Override public void reachable(String peer, JSONArray list, int port) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < list.length(); i++) if (list.optString(i).matches("[0-9.]{7,15}")) s.append(s.length() == 0 ? "" : " ").append(list.optString(i));
        prefs.edit().putString("mac", s.toString()).putInt("port", port).apply();
    }
    @Override public void save(String json) {
        Engine e = engine;
        io.execute(() -> {
            if (e == null || e != engine) return;
            java.nio.file.Path tmp = getFilesDir().toPath().resolve("history.tmp");
            try {
                Files.write(tmp, json.getBytes(StandardCharsets.UTF_8));
                Files.move(tmp, historyFile(e.vault), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException x) { android.util.Log.w("Chack", "history not saved", x); }
            prune(e);
        });
    }
}
