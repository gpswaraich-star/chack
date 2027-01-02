package app.chack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Fits Chack into the desktop: opening at login, the shortcut on Linux, and dark mode. */
final class Setup {
    private static final String RUN = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    private static final String KEYS = "org.gnome.settings-daemon.plugins.media-keys";
    private static final String OURS = "/org/gnome/settings-daemon/plugins/media-keys/custom-keybindings/chack/";

    /** The installed program, or null when run from a build folder. */
    static String program() { return System.getProperty("jpackage.app-path"); }

    /** What it printed, or null if it failed. */
    static String run(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            p.getOutputStream().close();
            if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            return p.exitValue() == 0 ? out : null;
        } catch (IOException | InterruptedException e) { return null; }
    }

    private static Path autostart() {
        String config = System.getenv("XDG_CONFIG_HOME");
        return (config == null || config.isEmpty() ? Path.of(System.getProperty("user.home"), ".config") : Path.of(config)).resolve("autostart/chack.desktop");
    }

    static boolean opensAtLogin() {
        return Native.WINDOWS ? run("reg", "query", RUN, "/v", "Chack") != null : Files.exists(autostart());
    }

    static void openAtLogin(boolean on) {
        String program = program();
        if (program == null) return;
        try {
            if (Native.WINDOWS) {
                // ProcessBuilder needs inner quotes escaped for reg.exe
                if (on) run("reg", "add", RUN, "/v", "Chack", "/t", "REG_SZ", "/d", "\\\"" + program + "\\\" --hidden", "/f");
                else run("reg", "delete", RUN, "/v", "Chack", "/f");
            } else if (on) {
                Files.createDirectories(autostart().getParent());
                Files.writeString(autostart(), "[Desktop Entry]\nType=Application\nName=Chack\nComment=Shared clipboard\nTryExec=" + program
                        + "\nExec=" + program + " --hidden\nIcon=/opt/chack/lib/Chack.png\nTerminal=false\n");
            } else Files.deleteIfExists(autostart());
        } catch (IOException e) { Core.log("open at login", e); }
    }

    /** Adds Ctrl+Alt+V to the desktop's own shortcuts. False on desktops other than GNOME (Ubuntu's). */
    static boolean shortcut() {
        String program = program();
        if (!Native.LINUX || program == null) return false;
        String now = run("gsettings", "get", KEYS, "custom-keybindings");
        if (now == null) return false;
        if (now.contains(OURS)) return true;
        List<String> all = new ArrayList<>();
        for (String s : now.replaceFirst("^@as ", "").replaceAll("[\\[\\]' ]", "").split(",")) if (!s.isEmpty()) all.add("'" + s + "'");
        all.add("'" + OURS + "'");
        String at = KEYS + ".custom-keybinding:" + OURS;
        return run("gsettings", "set", at, "name", "Chack") != null && run("gsettings", "set", at, "command", program) != null
                && run("gsettings", "set", at, "binding", "<Control><Alt>v") != null
                && run("gsettings", "set", KEYS, "custom-keybindings", "[" + String.join(", ", all) + "]") != null;
    }

    static boolean dark() {
        String s = Native.WINDOWS ? run("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme")
                : run("gsettings", "get", "org.gnome.desktop.interface", "color-scheme");
        return s != null && (Native.WINDOWS ? s.endsWith("0x0") : s.contains("prefer-dark"));
    }

    static Path home() {
        String own = System.getenv("CHACK_HOME");
        if (own != null && !own.isEmpty()) return Path.of(own);
        // Not "Chack": that's where the Windows installer puts the program.
        if (Native.WINDOWS) return Path.of(System.getenv("LOCALAPPDATA"), "ChackData");
        String data = System.getenv("XDG_DATA_HOME");
        return (data == null || data.isEmpty() ? Path.of(System.getProperty("user.home"), ".local/share") : Path.of(data)).resolve("chack");
    }

    static String computerName() {
        String n = Native.WINDOWS ? System.getenv("COMPUTERNAME") : run("hostname");
        return n == null || n.isBlank() ? "PC" : Arrays.stream(n.split("\\.")).findFirst().orElse("PC");
    }
}
