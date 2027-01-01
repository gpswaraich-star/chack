package app.chack;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One direct connection, over Wi-Fi or Bluetooth. The format is described in mac/Sources/Lan.swift.
 * Phones only connect. The desktop app also answers, which is the Mac's part in that description.
 */
final class Lan {
    interface Handler {
        void ready(Lan lan, JSONObject hello);
        /** What the answering side says about itself. */
        default JSONObject hello() throws JSONException { return new JSONObject().put("k", "hello"); }
        void message(Lan lan, JSONObject m) throws JSONException;
        void closed(Lan lan);
    }
    /** Built when it's about to leave. May return null to send nothing. */
    interface Message { JSONObject make() throws Exception; }

    private static final int MAX_FRAME = 1_000_000, MAX_MESSAGE = 9_000_000;
    private final Vault vault;
    private final String deviceId;
    private final Handler handler;
    final boolean bluetooth, answering;
    volatile String peer = "";  // the other device's id, once ready
    /** Told when a big message starts (true) and ends, so Bluetooth can speed up just for that. */
    volatile java.util.function.Consumer<Boolean> onBulk = b -> { };
    private final ArrayDeque<Message> urgent = new ArrayDeque<>(), bulk = new ArrayDeque<>();  // guarded by urgent
    private boolean closed;  // guarded by urgent
    private Closeable pipe;  // guarded by urgent
    private volatile long active;  // when bytes last moved
    private volatile boolean ready;
    private InputStream in;
    private OutputStream out;
    private byte[] inKey, outKey;
    private long inCount, outCount;

    Lan(Vault vault, String deviceId, boolean bluetooth, boolean answering, Handler handler) {
        this.vault = vault; this.deviceId = deviceId; this.bluetooth = bluetooth; this.answering = answering; this.handler = handler;
    }

    static byte[] tag(Vault v) {
        try { return Arrays.copyOf(hmac(v.id, "lan-tag".getBytes(StandardCharsets.UTF_8)), 8); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    void run(Socket s) throws IOException, GeneralSecurityException, JSONException {
        s.setTcpNoDelay(true);
        run(s.getInputStream(), s.getOutputStream(), s);
    }

    /** Runs on an open connection until it ends. */
    void run(InputStream from, OutputStream to, Closeable pipe) throws IOException, GeneralSecurityException, JSONException {
        synchronized (urgent) { this.pipe = pipe; if (closed) { pipe.close(); return; } }
        in = from;
        out = to;
        active = System.currentTimeMillis();
        thread("chack-watch", this::watch);
        try {
            byte[] ours = new byte[16];
            new SecureRandom().nextBytes(ours);
            byte[] magic = "CHK1".getBytes(StandardCharsets.UTF_8), root = hmac(vault.enc, "lan".getBytes(StandardCharsets.UTF_8));
            if (answering) {
                if (!Arrays.equals(read(4), magic)) throw new IOException("not Chack");
                byte[] theirs = read(16);
                write(ours);
                inKey = hmac(root, new byte[] {'c'}, theirs, ours);
                outKey = hmac(root, new byte[] {'s'}, theirs, ours);
            } else {
                write(ByteBuffer.allocate(20).put(magic).put(ours).array());
                byte[] theirs = read(16);
                outKey = hmac(root, new byte[] {'c'}, ours, theirs);
                inKey = hmac(root, new byte[] {'s'}, ours, theirs);
                send(() -> new JSONObject().put("k", "hello").put("i", deviceId));
            }
            thread("chack-send", this::sendLoop);
            java.io.ByteArrayOutputStream parts = new java.io.ByteArrayOutputStream();
            while (true) {
                int n = ByteBuffer.wrap(read(4)).getInt();
                if (n < 29 || n > (answering && !ready ? 4096 : MAX_FRAME)) throw new IOException("bad frame");
                byte[] box = read(n);
                byte[] plain = cipher(Cipher.DECRYPT_MODE, inKey, Arrays.copyOf(box, 12), inCount++).doFinal(box, 12, n - 12);
                String text;
                if (plain[0] == 0) text = new String(plain, 1, plain.length - 1, StandardCharsets.UTF_8);
                else {
                    parts.write(plain, 1, plain.length - 1);
                    if (parts.size() > MAX_MESSAGE) throw new IOException("message too big");
                    if (plain[0] == 1) continue;
                    text = new String(parts.toByteArray(), StandardCharsets.UTF_8);
                    parts.reset();
                }
                JSONObject m = new JSONObject(text);
                if (!ready && m.optString("k").equals("hello")) {
                    ready = true;  // it decrypted, so the other side has the same email and password
                    peer = m.optString("i");
                    if (answering) send(() -> handler.hello().put("i", deviceId));
                    handler.ready(this, m);
                } else if (ready && answering && m.optString("k").equals("ping")) send(() -> new JSONObject().put("k", "pong"));
                else if (ready) handler.message(this, m);
            }
        } finally {
            close();
            if (ready) handler.closed(this);
        }
    }

    private static void thread(String name, Runnable r) { Thread t = new Thread(r, name); t.setDaemon(true); t.start(); }

    void close() {
        Closeable p;
        synchronized (urgent) { closed = true; p = pipe; urgent.notifyAll(); }
        try { if (p != null) p.close(); } catch (IOException ignored) { }
    }

    void send(Message m) { send(m, false); }

    /** Queued, so it's safe on the main thread. Bulk messages (pictures) wait for everything else. */
    void send(Message m, boolean isBulk) {
        synchronized (urgent) { if (!closed) (isBulk ? bulk : urgent).add(m); urgent.notifyAll(); }
    }

    private void sendLoop() {
        byte[] current = null;  // the big message being sent
        int at = 0;
        try {
            while (true) {
                Message m = null;
                boolean big = false;
                synchronized (urgent) {
                    while (!closed && urgent.isEmpty() && current == null && bulk.isEmpty()) urgent.wait();
                    if (closed) return;
                    if (!urgent.isEmpty()) m = urgent.poll();
                    else if (current == null) { m = bulk.poll(); big = true; }
                }
                if (m == null) {
                    int n = Math.min(current.length - at, bluetooth ? 8_000 : 256_000);
                    boolean last = at + n == current.length;
                    frame(last ? 2 : 1, current, at, n);
                    at += n;
                    if (last) { current = null; onBulk.accept(false); }
                    continue;
                }
                byte[] json;
                try { JSONObject o = m.make(); json = o == null ? null : o.toString().getBytes(StandardCharsets.UTF_8); }
                catch (Exception | OutOfMemoryError e) { continue; }  // for example the picture was deleted meanwhile
                if (json == null) continue;
                if (big) { current = json; at = 0; onBulk.accept(true); } else frame(0, json, 0, json.length);
            }
        } catch (Exception e) { close(); }  // the next connection catches up
    }

    /** A dead Bluetooth link gives no error, so close when nothing has moved for a while. */
    private void watch() {
        long pinged = 0;
        while (true) {
            synchronized (urgent) {
                if (!closed) try { urgent.wait(1000); } catch (InterruptedException e) { return; }
                if (closed) return;
            }
            long now = System.currentTimeMillis();
            if (now - active > (ready ? 60_000 : 15_000)) { close(); return; }
            if (ready && !answering && now - pinged > 20_000) { pinged = now; send(() -> new JSONObject().put("k", "ping")); }
        }
    }

    private byte[] read(int n) throws IOException {
        byte[] b = new byte[n];
        for (int at = 0; at < n; ) {
            int got = in.read(b, at, n - at);
            if (got < 0) throw new EOFException();
            at += got;
            active = System.currentTimeMillis();
        }
        return b;
    }

    private void write(byte[] b) throws IOException {
        for (int at = 0; at < b.length; at += 4096) {
            out.write(b, at, Math.min(4096, b.length - at));
            active = System.currentTimeMillis();
        }
        out.flush();
    }

    private void frame(int kind, byte[] data, int at, int n) throws IOException, GeneralSecurityException {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        Cipher c = cipher(Cipher.ENCRYPT_MODE, outKey, nonce, outCount++);
        ByteBuffer b = ByteBuffer.allocate(4 + 12 + 1 + n + 16).putInt(12 + 1 + n + 16).put(nonce);
        byte[] plain = new byte[1 + n];
        plain[0] = (byte) kind;
        System.arraycopy(data, at, plain, 1, n);
        write(b.put(c.doFinal(plain)).array());
    }

    private static Cipher cipher(int mode, byte[] key, byte[] nonce, long count) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(ByteBuffer.allocate(8).putLong(count).array());
        return c;
    }
}
