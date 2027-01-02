package app.chack;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/** "link" tests the desktop app with phones, other PCs and (given its port) the real Mac code. "clipboard" tests this computer's clipboard,
 * and "installed" the installed program as a whole. Both take over the clipboard, and "installed" changes this account's start-up settings. */
public class DesktopTest {
    static void check(boolean ok, String what) { LinkTest.check(ok, what); }
    static void await(String what, java.util.function.BooleanSupplier c) throws Exception {
        for (int i = 0; i < 2000 && !c.getAsBoolean(); i++) Thread.sleep(10);
        check(c.getAsBoolean(), what);
    }

    static final class Pc {
        final Path home;
        final List<String> got = Collections.synchronizedList(new ArrayList<>());
        final Core core;
        Pc(Path home, int port) throws Exception {
            this.home = home;
            core = new Core(home, home.getFileName().toString(), port);
            core.onRemote = c -> got.add(c.text);
        }
        Clip find(String t) { for (Clip c : core.engine.clips()) if (c.text.equals(t)) return c; return null; }
    }

    static BufferedImage drawing(int w, int h) {
        BufferedImage i = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) i.setRGB(x, y, new Color(x * 255 / w, y * 255 / h, (x * 7 + y * 13) % 256).getRGB());
        return i;
    }

    public static void main(String[] a) throws Exception {
        if (a[0].equals("clipboard")) clipboard(); else if (a[0].equals("installed")) installed(a[1], Path.of(a[2])); else link(Path.of(a[1]), a.length > 2 ? Integer.parseInt(a[2]) : 0);
        System.out.println(LinkTest.failures == 0 ? "All passed" : LinkTest.failures + " failed");
        System.exit(LinkTest.failures == 0 ? 0 : 1);
    }

    static void link(Path dir, int macPort) throws Exception {
        Vault v = Vault.derive("lan@example.com", "same password");
        Pc pc = new Pc(dir.resolve("pc"), 47911);
        check(!pc.core.resume(), "nobody is signed in at first");
        pc.core.link(" LAN@example.com", v);
        await("listens", () -> pc.core.hub.port() == 47911);
        LinkTest.port = 47911;

        System.out.println("A PC with phones, no Mac");
        pc.core.engine.add("from before");
        LinkTest.Phone bad = new LinkTest.Phone("bad-phone", "wrong password", null), one = new LinkTest.Phone("one-phone", "same password", null), two = new LinkTest.Phone("two-phone", "same password", null);
        Thread t = bad.link();
        t.join(5000);
        check(!t.isAlive() && bad.e.clips().isEmpty(), "wrong password gets nothing");
        try (java.net.Socket s = new java.net.Socket("127.0.0.1", 47911)) {
            s.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            s.setSoTimeout(5000);
            boolean closed;
            try { closed = s.getInputStream().read() < 0; } catch (java.net.SocketTimeoutException e) { closed = false; } catch (java.io.IOException e) { closed = true; }
            check(closed, "strangers are cut off");
        }
        one.link(); two.link();
        await("the latest copy lands on both phones", () -> one.got.equals(List.of("from before")) && two.got.equals(List.of("from before")));
        check(one.addresses != null, "phones learn where to find the PC later");
        one.e.add("phone text");
        await("phone to PC", () -> pc.got.contains("phone text"));
        await("and on to the other phone", () -> two.got.contains("phone text"));
        pc.core.engine.add("PC text");
        await("PC to phones", () -> one.got.contains("PC text") && two.got.contains("PC text"));
        Picture p = Picture.of(drawing(900, 500));
        check(p.mime.equals("image/png") && p.label.equals("Image 900 × 500") && Picture.decode(java.util.Base64.getDecoder().decode(p.thumb)).getWidth() == 240, "a picture gets a label and a preview");
        check(pc.core.add(p), "a picture is added");
        await("PC picture to phones, identical", () -> one.images.values().stream().anyMatch(b -> Arrays.equals(b, p.data)) && two.images.values().stream().anyMatch(b -> Arrays.equals(b, p.data)));
        byte[] large = new byte[Vault.MAX_IMAGE];
        new java.util.Random(5).nextBytes(large);
        one.putImage(large, "large");
        await("the largest picture reaches PC and phone", () -> pc.find("large") != null && two.find("large") != null
                && Arrays.equals(pc.core.loadImage(pc.find("large").id, "image/png"), large) && Arrays.equals(two.images.get(two.find("large").id), large));
        two.e.setPinned(two.find("phone text"), true);
        await("a pin reaches everyone", () -> one.pinned("phone text") && pc.find("phone text").pinned);
        one.e.delete(one.find("large"));
        await("a delete reaches everyone", () -> pc.find("large") == null && two.find("large") == null);
        try (Stream<Path> f = Files.list(pc.home.resolve("images"))) { check(f.count() == 1, "its file is gone too"); }
        pc.core.flush();
        boolean leak = false;
        try (Stream<Path> all = Files.walk(pc.home)) {
            for (Path f : (Iterable<Path>) all.filter(Files::isRegularFile)::iterator) {
                byte[] b = Files.readAllBytes(f);
                leak |= Picture.isPng(b) || new String(b, StandardCharsets.ISO_8859_1).contains("phone text");
            }
        }
        check(!leak, "nothing readable is on disk");
        one.unlink(); two.unlink();
        await("the PC notices they left", () -> pc.core.engine.peers().isEmpty());

        System.out.println("Two PCs that find each other");
        Pc second = new Pc(dir.resolve("second"), 47911);  // same port on purpose: it has to pick another
        second.core.link("lan@example.com", v);
        if (System.getenv("CHACK_TEST_NO_DISCOVERY") != null) {
            System.out.println("  skip  finding each other by name (told to)");
            second.core.reachable(pc.core.engine.deviceId, new org.json.JSONArray().put("127.0.0.1"), 47911);
        }
        long began = System.nanoTime();
        await("they link by themselves", () -> second.core.engine.connected() && second.find("phone text") != null);
        System.out.println("        " + (System.nanoTime() - began) / 1_000_000 + " ms");
        check(second.core.hub.port() != 47911, "on another port when the usual one is taken");
        second.core.engine.add("from the second");
        await("a copy crosses", () -> pc.got.contains("from the second"));
        Thread.sleep(3000);
        check(new java.util.HashSet<>(pc.core.engine.peers()).size() == 1 && pc.core.engine.peers().size() == 1, "one link, and it stays");
        one.link();
        await("a phone on one reaches the other", () -> one.e.add("through the PC") && second.got.contains("through the PC"));
        one.unlink();

        if (macPort > 0) {
            System.out.println("PC, phone and Mac together");
            // The test Mac isn't announced under this name, so point at it the way a remembered Mac is.
            pc.core.reachable("mac-test", new org.json.JSONArray().put("127.0.0.1"), macPort);
            await("PC joins the Mac", () -> pc.core.engine.peers().stream().anyMatch(s -> !s.startsWith("pc-")));
            one.link();
            await("phone is back", () -> one.e.connected());
            one.e.add("hi");
            await("phone to PC to Mac and all the way back", () -> one.got.contains("mac got: hi"));
            await("the second PC has it too", () -> second.got.contains("mac got: hi"));
            one.unlink();
        }

        System.out.println("Restart, password and sign-out");
        int count = pc.core.engine.clips().size();
        pc.core.quit(); pc.core.engine.stop();
        Pc again = new Pc(pc.home, 47912);
        check(again.core.resume() && again.core.engine.clips().size() == count && again.core.email().equals("lan@example.com"), "history and sign-in survive a restart");
        check(Arrays.equals(again.core.loadImage(again.find(p.label).id, p.mime), p.data), "pictures too");
        Vault next = Vault.derive("lan@example.com", "another password");
        again.core.changePassword(next);
        check(again.core.engine.clips().size() == count && again.find("phone text").pinned
                && Arrays.equals(again.core.loadImage(again.find(p.label).id, p.mime), p.data), "a new password keeps clips, pins and pictures");
        LinkTest.Phone three = new LinkTest.Phone("three-phone", "another password", null);
        await("listens again", () -> again.core.hub.port() > 0);
        LinkTest.port = again.core.hub.port();
        three.link();
        await("and phones link with it", () -> three.find("phone text") != null);
        again.core.unlink();
        Thread.sleep(500);
        try (Stream<Path> all = Files.walk(again.home)) {
            List<String> left = all.filter(Files::isRegularFile).map(f -> f.getFileName().toString()).toList();
            check(left.equals(List.of("settings.json")), "signing out erases everything " + left);
        }
    }

    // --- The real clipboard, with the system's own tools standing in for other apps

    static String tool(byte[] in, String... c) throws Exception {
        Process p = new ProcessBuilder(c).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (in != null) p.getOutputStream().write(in);
        p.getOutputStream().close();
        byte[] out = new byte[0];
        if (in == null) try (InputStream i = p.getInputStream()) { out = i.readAllBytes(); }
        p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS);
        return new String(out, StandardCharsets.UTF_8);
    }

    /** The output goes nowhere, because xclip and wl-copy stay behind to hold the clipboard. */
    static void pipe(File from, String... c) throws Exception {
        new ProcessBuilder(c).redirectInput(from).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT).start().waitFor(20, java.util.concurrent.TimeUnit.SECONDS);
    }

    static final boolean wayland = "wayland".equals(System.getenv("CHACK_TEST_DESKTOP"));

    static void copyElsewhere(File f) throws Exception {
        if (Native.WINDOWS) tool(null, "powershell", "-sta", "-noprofile", "-c", "Set-Clipboard -Value ([IO.File]::ReadAllText('" + f + "'))");
        else if (wayland) pipe(f, "wl-copy", "--type", "text/plain;charset=utf-8");
        else pipe(f, "xclip", "-selection", "clipboard");
    }

    static String pasteElsewhere() throws Exception {
        return Native.WINDOWS ? tool(null, "powershell", "-sta", "-noprofile", "-c", "[Console]::OutputEncoding=[Text.Encoding]::UTF8; Get-Clipboard -Raw")
                : wayland ? tool(null, "wl-paste", "-n") : tool(null, "xclip", "-selection", "clipboard", "-o");
    }

    /** Signs in, starts the real program, and uses it the way a phone and another app would. */
    static void installed(String program, Path home) throws Exception {
        Core c = new Core(home, "test", 47950);
        c.link("lan@example.com", Vault.derive("lan@example.com", "same password"));
        c.quit(); c.engine.stop();
        ProcessBuilder b = new ProcessBuilder(program, "--hidden").inheritIO();
        b.environment().put("CHACK_HOME", home.toString());
        Process p = b.start();
        LinkTest.port = Hub.PORT;
        LinkTest.Phone phone = new LinkTest.Phone("test-phone", "same password", null);
        for (int i = 0; i < 60 && !phone.e.connected(); i++) { phone.link(); Thread.sleep(1000); }
        check(phone.e.connected(), "the installed program starts and a phone can link");
        phone.e.add("from the phone ✓");
        String read = "";
        for (int i = 0; i < 20 && !read.strip().equals("from the phone ✓"); i++) { Thread.sleep(300); read = pasteElsewhere(); }
        check(read.strip().equals("from the phone ✓"), "what the phone copied can be pasted in another app");
        File f = File.createTempFile("chack", ".txt");
        Files.writeString(f.toPath(), "from another app");
        copyElsewhere(f);
        await("what another app copied reaches the phone", () -> phone.got.contains("from another app"));
        ProcessBuilder again = new ProcessBuilder(program).inheritIO();
        again.environment().put("CHACK_HOME", home.toString());
        Process second = again.start();
        check(second.waitFor(20, java.util.concurrent.TimeUnit.SECONDS) && p.isAlive(), "starting it again just shows the running one");
        Thread.sleep(2000);
        check(p.isAlive() && phone.e.connected(), "its window opens without trouble");
        check(Setup.opensAtLogin(), "it opens at login");
        if (Native.WINDOWS) System.out.println("        " + Setup.run("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run", "/v", "Chack"));
        String keys = Native.LINUX ? Setup.run("gsettings", "get", "org.gnome.settings-daemon.plugins.media-keys", "custom-keybindings") : null;
        if (keys != null) check(keys.contains("/chack/"), "Ctrl+Alt+V is set up");
        else if (Native.LINUX) System.out.println("  skip  Ctrl+Alt+V (no GNOME here)");
        if (System.getenv("CHACK_TEST_SHOT") != null) javax.imageio.ImageIO.write(new java.awt.Robot().createScreenCapture(new java.awt.Rectangle(java.awt.Toolkit.getDefaultToolkit().getScreenSize())), "png", new File(System.getenv("CHACK_TEST_SHOT")));
        p.descendants().forEach(ProcessHandle::destroy);
        p.destroy();
    }

    static void clipboard() throws Exception {
        List<String> texts = Collections.synchronizedList(new ArrayList<>());
        List<Picture> pictures = Collections.synchronizedList(new ArrayList<>());
        Board b = new Board(new Board.Copied() {
            @Override public void text(String s) { texts.add(s); }
            @Override public void picture(Picture p) { pictures.add(p); }
        });
        check(b.start(), "can watch the clipboard");
        File f = File.createTempFile("chack", ".txt"), png = File.createTempFile("chack", ".png"), out = File.createTempFile("chack", ".out");
        String words = "Sat Sri Akal ਸਤ ਸ੍ਰੀ ਅਕਾਲ\nline two";
        Files.writeString(f.toPath(), words);
        Files.write(png.toPath(), Picture.png(drawing(320, 200)));
        String ps = "powershell", load = "Add-Type -AssemblyName System.Windows.Forms,System.Drawing; ";
        copyElsewhere(f);
        await("sees text copied in another app", () -> texts.contains(words));
        if (Native.WINDOWS) tool(null, ps, "-sta", "-noprofile", "-c", load + "[Windows.Forms.Clipboard]::SetImage([Drawing.Image]::FromFile('" + png + "'))");
        else if (wayland) pipe(png, "wl-copy", "--type", "image/png");
        else pipe(png, "xclip", "-selection", "clipboard", "-t", "image/png");
        await("sees a picture copied in another app", () -> !pictures.isEmpty());
        if (!pictures.isEmpty()) {
            BufferedImage i = Picture.decode(pictures.get(0).data);
            check(i.getWidth() == 320 && i.getHeight() == 200 && (i.getRGB(100, 50) & 0xffffff) == (drawing(320, 200).getRGB(100, 50) & 0xffffff), "with the right contents");
        }
        int before = texts.size() + pictures.size();
        check(b.write("from the phone ✓\nsecond"), "writes text");
        String read = pasteElsewhere();
        check(read.replace("\r", "").strip().equals("from the phone ✓\nsecond"), "another app can paste it: " + read.strip().replace("\r", "\\r").replace("\n", "\\n"));
        check(b.write(Files.readAllBytes(png.toPath())), "writes a picture");
        if (Native.WINDOWS) tool(null, ps, "-sta", "-noprofile", "-c", load + "$i=[Windows.Forms.Clipboard]::GetImage(); if ($i) { $i.Save('" + out + "') }");
        else new ProcessBuilder(wayland ? new String[] {"wl-paste", "--type", "image/png"} : new String[] {"xclip", "-selection", "clipboard", "-t", "image/png", "-o"})
                .redirectOutput(out).start().waitFor(20, java.util.concurrent.TimeUnit.SECONDS);
        BufferedImage back = out.length() == 0 ? null : Picture.decode(Files.readAllBytes(out.toPath()));
        check(back != null && back.getWidth() == 320 && (back.getRGB(100, 50) & 0xffffff) == (drawing(320, 200).getRGB(100, 50) & 0xffffff), "another app can paste the picture");
        Thread.sleep(1000);
        check(texts.size() + pictures.size() == before, "its own writes aren't taken for new copies");
        for (int i = 0; i < 5; i++) {
            String s = "after ours " + i;
            b.write("ours " + i);
            Files.writeString(f.toPath(), s);
            copyElsewhere(f);
            for (int w = 0; w < 500 && !texts.contains(s); w++) Thread.sleep(10);
        }
        check(texts.size() + pictures.size() == before + 5 && texts.contains("after ours 4"), "copies in other apps right after its own are all seen, once " + texts.subList(Math.min(1, texts.size()), texts.size()));
    }
}
