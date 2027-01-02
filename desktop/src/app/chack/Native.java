package app.chack;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** The few things Java can't do itself: notice clipboard changes, a shortcut that works everywhere, and Windows' own encryption. */
final class Native {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows"), LINUX = System.getProperty("os.name").equals("Linux");

    private static MethodHandle find(String library, String name, MemoryLayout result, MemoryLayout... args) {
        MemorySegment at = SymbolLookup.libraryLookup(library, Arena.global()).find(name).orElseThrow();
        return Linker.nativeLinker().downcallHandle(at, result == null ? FunctionDescriptor.ofVoid(args) : FunctionDescriptor.of(result, args));
    }

    private static void thread(String name, Runnable r) { Thread t = new Thread(r, name); t.setDaemon(true); t.start(); }

    // --- Clipboard

    interface Changed { void now(java.util.function.BooleanSupplier newer); }

    /** Calls back after every change, including our own; "newer" tells whether another call is due already. False when this system isn't supported. */
    static boolean watchClipboard(Changed changed) {
        try {
            if (WINDOWS) watchWindows(changed); else if (LINUX) watchX11(changed); else return false;
            return true;
        } catch (Throwable t) { Core.log("can't watch the clipboard", t); return false; }
    }

    private static void watchWindows(Changed changed) {
        MethodHandle number = find("user32", "GetClipboardSequenceNumber", JAVA_INT);
        thread("chack-clipboard", () -> {
            try {
                for (int last = (int) number.invokeExact(); ; Thread.sleep(250)) {
                    int n = (int) number.invokeExact();
                    if (n == last) continue;
                    last = n;
                    changed.now(() -> { try { return (int) number.invokeExact() != n; } catch (Throwable t) { return false; } });
                }
            } catch (Throwable t) { Core.log("clipboard watch ended", t); }
        });
    }

    /** Java windows are X11 windows, also on Wayland, where the desktop keeps the X11 clipboard in step with its own. */
    private static void watchX11(Changed changed) throws Throwable {
        String x = "libX11.so.6", fixes = "libXfixes.so.3";
        Arena a = Arena.global();
        MemorySegment display = (MemorySegment) find(x, "XOpenDisplay", ADDRESS, ADDRESS).invokeExact(MemorySegment.NULL);
        if (display.address() == 0) throw new IOException("no display");
        long root = (long) find(x, "XDefaultRootWindow", JAVA_LONG, ADDRESS).invokeExact(display);
        long clipboard = (long) find(x, "XInternAtom", JAVA_LONG, ADDRESS, ADDRESS, JAVA_INT).invokeExact(display, a.allocateFrom("CLIPBOARD"), 0);
        if ((int) find(fixes, "XFixesQueryExtension", JAVA_INT, ADDRESS, ADDRESS, ADDRESS).invokeExact(display, a.allocate(JAVA_INT), a.allocate(JAVA_INT)) == 0) throw new IOException("no XFixes");
        find(fixes, "XFixesSelectSelectionInput", null, ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_LONG).invokeExact(display, root, clipboard, 1L);
        MethodHandle next = find(x, "XNextEvent", JAVA_INT, ADDRESS, ADDRESS), pending = find(x, "XPending", JAVA_INT, ADDRESS);
        MemorySegment event = a.allocate(192, 8);
        thread("chack-clipboard", () -> {
            try { while (true) { int ignored = (int) next.invokeExact(display, event); changed.now(() -> { try { return (int) pending.invokeExact(display) > 0; } catch (Throwable t) { return false; } }); } }
            catch (Throwable t) { Core.log("clipboard watch ended", t); }
        });
    }

    // --- Ctrl+Alt+V on Windows. On Linux the desktop does it, see Setup.

    static void hotKey(Runnable pressed) {
        if (WINDOWS) thread("chack-hotkey", () -> {
            try {
                int ok = (int) find("user32", "RegisterHotKey", JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT).invokeExact(MemorySegment.NULL, 1, 0x4000 | 2 | 1, (int) 'V');
                if (ok == 0) { Core.log("Ctrl+Alt+V is used by another app", null); return; }
                MethodHandle next = find("user32", "GetMessageW", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT);
                MemorySegment message = Arena.global().allocate(64, 8);
                while ((int) next.invokeExact(message, MemorySegment.NULL, 0, 0) > 0) if (message.get(JAVA_INT, 8) == 0x0312) pressed.run();
            } catch (Throwable t) { Core.log("no shortcut", t); }
        });
    }

    // --- Keeping the key. Windows encrypts it for this user. Elsewhere the file is only readable by this user.

    static byte[] protect(byte[] b) throws IOException { return WINDOWS ? crypt("CryptProtectData", b) : b; }
    static byte[] unprotect(byte[] b) throws IOException { return WINDOWS ? crypt("CryptUnprotectData", b) : b; }

    private static byte[] crypt(String function, byte[] b) throws IOException {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment in = a.allocate(16, 8), out = a.allocate(16, 8), data = a.allocateFrom(ValueLayout.JAVA_BYTE, b);  // { int length; byte* data }
            in.set(JAVA_INT, 0, b.length);
            in.set(ADDRESS, 8, data);
            int ok = (int) find("crypt32", function, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS)
                    .invokeExact(in, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL, 1, out);  // 1: never ask anything
            if (ok == 0) throw new IOException(function + " failed");
            MemorySegment at = out.get(ADDRESS, 8);
            byte[] result = at.reinterpret(out.get(JAVA_INT, 0)).toArray(ValueLayout.JAVA_BYTE);
            MemorySegment ignored = (MemorySegment) find("kernel32", "LocalFree", ADDRESS, ADDRESS).invokeExact(at);
            return result;
        } catch (IOException e) { throw e; } catch (Throwable t) { throw new IOException(t); }
    }
}
