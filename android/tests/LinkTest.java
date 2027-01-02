package app.chack;

import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;

/** The Android code talking to the real Mac code, with nothing else in between. Run by test.sh on a desktop JVM. */
public class LinkTest {
    static int failures, port;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok    " : "  FAIL  ") + what); if (!ok) failures++; }
    static void await(String what, BooleanSupplier c) throws Exception {
        for (int i = 0; i < 500 && !c.getAsBoolean(); i++) Thread.sleep(10);
        check(c.getAsBoolean(), what);
    }

    static final class Phone implements Engine.Listener {
        final List<String> got = Collections.synchronizedList(new ArrayList<>());
        final Map<String, byte[]> images = new ConcurrentHashMap<>();
        volatile String saved;
        volatile JSONArray addresses;
        Engine e;
        Lan lan;
        Phone(String id, String password, String saved) throws Exception { use(id, Vault.derive("lan@example.com", password), saved); }
        void use(String id, Vault v, String saved) { e = new Engine(v, id, id, saved, this); }
        public void changed() { }
        public void remoteCopy(Clip c) { got.add(c.text); }
        public void save(String j) { saved = j; }
        public void saveImage(String id, String mime, byte[] b) { images.put(id, b); }
        public byte[] loadImage(String id, String mime) { return images.get(id); }
        public void reachable(String peer, JSONArray a, int p) { addresses = a; if (p != port) got.add("bad port " + p); }

        Thread link() {
            lan = e.newLan(false);
            Thread t = new Thread(() -> { try { lan.run(new Socket("127.0.0.1", port)); } catch (Exception ignored) { } });
            t.start();
            return t;
        }
        /** Like Bluetooth: the Mac's stream code, and only about bytesPerSecond from this side. */
        void linkSlowly(int bytesPerSecond) throws Exception {
            Socket s = new Socket("127.0.0.1", port + 1);
            java.io.OutputStream slow = new java.io.FilterOutputStream(s.getOutputStream()) {
                @Override public void write(byte[] b, int at, int n) throws java.io.IOException {
                    out.write(b, at, n);
                    try { Thread.sleep(n * 1000L / bytesPerSecond); } catch (InterruptedException e) { throw new java.io.IOException(e); }
                }
            };
            lan = e.newLan(true);
            new Thread(() -> { try { lan.run(s.getInputStream(), slow, s); } catch (Exception ignored) { } }).start();
        }
        void unlink() throws Exception { lan.close(); for (int i = 0; i < 200 && e.connected(); i++) Thread.sleep(10); }
        Clip find(String text) { for (Clip c : e.clips()) if (c.text.equals(text)) return c; return null; }
        boolean pinned(String text) { Clip c = find(text); return c != null && c.pinned; }
        boolean putImage(byte[] b, String label) throws Exception {
            String id = e.imageId(b);
            images.put(id, b);
            return e.addImage(id, label, "image/png", "AAAA");
        }
    }

    public static void main(String[] a) throws Exception {
        port = Integer.parseInt(a[0]);
        Engine.keepRecent = 50; Engine.keepImages = 20;  // small enough to reach in a test
        java.util.function.Function<String, String> link = t -> new Clip("", t, "", "", 0, false, null, null).link();
        check("https://a.com/x?y=1".equals(link.apply(" https://a.com/x?y=1\n")) && "https://www.a.com".equals(link.apply("www.a.com"))
                && "http://a.com".equals(link.apply("HTTP://a.com")) && link.apply("see https://a.com") == null && link.apply("javascript:x") == null
                && link.apply("https://") == null, "links are recognised, other text isn't");
        Phone bad = new Phone("bad", "wrong password", null);
        Thread t = bad.link();
        t.join(5000);
        check(!t.isAlive() && !bad.e.connected() && bad.e.clips().isEmpty(), "wrong password gets nothing");

        Phone one = new Phone("one", "same password", null);
        one.link();
        await("Mac's latest copy lands on a newly linked phone", () -> one.got.equals(List.of("mac before")));
        check(one.addresses != null, "phone learns where to reach the Mac later");
        long began = System.nanoTime();
        one.e.add("hi");
        await("text there and back", () -> one.got.contains("mac got: hi"));
        System.out.println("        " + (System.nanoTime() - began) / 1_000_000 + " ms");
        byte[] img = new byte[Vault.MAX_IMAGE];
        new java.util.Random(2).nextBytes(img);
        began = System.nanoTime();
        one.putImage(img, "Shot");
        await("largest image there and back, identical", () -> one.images.values().stream()
                .anyMatch(b -> b.length == img.length && b[0] == (byte) (img[0] ^ 1) && Arrays.equals(b, 1, b.length, img, 1, img.length)));
        System.out.println("        " + (System.nanoTime() - began) / 1_000_000 + " ms for 12 MB in total");

        Phone two = new Phone("two", "same password", null);
        two.link();
        await("second phone gets the whole history with images", () -> two.find("hi") != null && two.find("Shot") != null && two.images.size() == 2);
        check(two.got.equals(List.of("back")), "only the latest copy touches its clipboard");
        one.e.add("for everyone");
        await("a copy reaches every linked device", () -> two.got.contains("for everyone"));
        one.e.add("do pin hi");
        await("pin on the Mac reaches both phones", () -> one.pinned("hi") && two.pinned("hi"));

        // Apart: both sides change things, then meet.
        one.unlink();
        one.e.add("made while apart");
        one.e.delete(one.find("Shot"));
        two.e.add("newest of all");
        await("Mac has the other phone's copy", () -> two.e.clips().get(0).text.equals("newest of all"));
        Thread.sleep(200);
        String before = one.saved;
        Phone restarted = new Phone("one", "same password", before);
        restarted.images.putAll(one.images);
        check(restarted.find("made while apart") != null && restarted.pinned("hi"), "phone history survives a restart");
        restarted.link();
        await("after a gap, the missed latest copy arrives", () -> restarted.got.equals(List.of("newest of all")));
        await("the copy made while apart joins the history", () -> two.find("made while apart") != null);
        await("the delete made while apart reaches everyone", () -> two.find("Shot") == null);
        check(!two.got.contains("made while apart"), "an older copy doesn't replace a newer one");

        for (int i = 0; i < 60; i++) restarted.e.add("n" + i);
        await("newest of a burst wins", () -> two.got.get(two.got.size() - 1).equals("n59"));
        await("all devices keep the same 50 plus pinned", () -> two.e.clips().size() == 51 && restarted.e.clips().size() == 51 && two.pinned("hi")
                && two.find("n10") != null && two.find("n9") == null);
        restarted.e.add("do list");
        await("Mac has the same list", () -> restarted.got.stream().anyMatch(s -> s.startsWith("list: n59,n58,") && s.endsWith(",hi")));
        for (int i = 0; i < 25; i++) restarted.putImage(new byte[] {1, (byte) i}, "img" + i);
        await("no more than 20 images are kept", () -> two.find("img24") != null && two.e.clips().stream().filter(Clip::isImage).count() == 20 && two.find("img4") == null);
        restarted.e.clearRecent();
        await("clear keeps pinned everywhere", () -> two.e.clips().size() == 1 && two.pinned("hi"));

        System.out.println("Bluetooth path, slowed to 300 KB/s");
        restarted.unlink();
        restarted.e.add("copied before Bluetooth");
        restarted.linkSlowly(300_000);
        await("connects and catches up", () -> restarted.e.viaBluetooth() && two.got.contains("copied before Bluetooth"));
        byte[] shot = Arrays.copyOf(img, 900_000);
        shot[0] = 77;
        String shotId = restarted.e.imageId(shot);
        restarted.putImage(shot, "slow shot");
        Thread.sleep(300);
        began = System.nanoTime();
        restarted.e.add("hi");
        await("text overtakes a picture that is still sending", () -> restarted.got.contains("mac got: hi") && !two.images.containsKey(shotId));
        System.out.println("        " + (System.nanoTime() - began) / 1_000_000 + " ms");
        await("the picture arrives whole", () -> Arrays.equals(two.images.get(shotId), shot));
        check(two.got.get(two.got.size() - 1).equals("mac got: hi"), "the late picture doesn't replace the newer text");
        restarted.unlink();
        two.putImage(Arrays.copyOf(img, 2_000_000), "from two");
        restarted.linkSlowly(300_000);
        await("Mac sends a picture back over the Bluetooth path", () -> restarted.find("from two") != null
                && Arrays.equals(restarted.images.get(restarted.find("from two").id), Arrays.copyOf(img, 2_000_000)));
        restarted.link();
        await("switches to Wi-Fi", () -> restarted.e.connected() && !restarted.e.viaBluetooth());
        restarted.e.add("on Wi-Fi again");
        await("and keeps working", () -> two.got.contains("on Wi-Fi again"));

        System.out.println("Changing the password");
        two.unlink();
        two.e.add("only on two");  // the Mac hasn't seen this one
        int count = restarted.e.clips().size();
        restarted.e.add("do password another password");
        await("Mac cuts off the old password", () -> !restarted.e.connected());
        Thread t2 = restarted.link();
        t2.join(5000);
        check(!t2.isAlive() && !restarted.e.connected(), "and the old password no longer connects");
        Vault next = Vault.derive("lan@example.com", "another password");
        for (Phone p : List.of(restarted, two)) {
            p.e.stop();
            String json = p.e.rekey(next);
            p.use(p.e.deviceId, next, json);
            p.link();
        }
        await("phones reconnect with the new password", () -> restarted.e.connected() && two.e.connected());
        await("history merges without duplicates", () -> restarted.find("only on two") != null
                && restarted.e.clips().size() == count + 2 && two.e.clips().size() == count + 2 && two.pinned("hi"));
        byte[] back = two.images.get(two.find("from two").id);
        check(Arrays.equals(back, Arrays.copyOf(img, 2_000_000)), "pictures survive too");
        two.unlink();
        long start = System.currentTimeMillis(), day = 86_400_000;
        two.e.add("old");
        two.e.clock = () -> start + 29 * day;
        two.e.expire();
        check(two.find("old") != null, "29 days later a clip is still there");
        two.e.clock = () -> start + 31 * day;
        two.e.expire();
        check(two.find("old") == null && two.pinned("hi"), "after 30 days it's gone and pinned clips stay");
        System.out.println(failures == 0 ? "All passed" : failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }
}
