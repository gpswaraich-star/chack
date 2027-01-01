package app.chack;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import java.awt.AWTException;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Starts Chack on Windows and Linux. Starting it again shows the window of the one that is running. */
public final class Desktop {
    public static void main(String[] args) throws Exception {
        Path home = Setup.home();
        Files.createDirectories(home);
        boolean hidden = Arrays.asList(args).contains("--hidden");
        UnixDomainSocketAddress door = UnixDomainSocketAddress.of(home.resolve("door"));
        try (SocketChannel other = SocketChannel.open(door)) { return; }  // it's running: connecting is the request
        catch (IOException nobody) { Files.deleteIfExists(door.getPath()); }
        ServerSocketChannel listen = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(door);
        if (GraphicsEnvironment.isHeadless()) { System.err.println("Chack needs a desktop."); System.exit(1); }

        Core core = new Core(home, Setup.computerName(), Hub.PORT);
        if (Setup.dark()) FlatDarkLaf.setup(); else FlatLightLaf.setup();
        Window[] window = {null};
        Board board = new Board(new Board.Copied() {
            @Override public void text(String s) { Engine e = core.engine; if (e != null && !paused()) e.add(s); }
            @Override public void picture(Picture p) { if (!paused()) core.add(p); }
            private boolean paused() { return core.setting("paused").equals("yes"); }
        });
        core.onRemote = c -> { if (!core.setting("paused").equals("yes")) copy(core, board, c); };
        EventQueue.invokeAndWait(() -> window[0] = new Window(core, c -> copy(core, board, c)));
        core.onChange = () -> EventQueue.invokeLater(window[0]::refresh);
        if (!board.start()) window[0].problem = "Chack can't see what you copy on this desktop";
        boolean linked = core.resume();
        if (linked) settle(core);
        window[0].onLinked = () -> settle(core);
        Runnable show = () -> EventQueue.invokeLater(window[0]::open);
        Native.hotKey(show);
        tray(show);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { core.quit(); try { Files.deleteIfExists(door.getPath()); } catch (IOException ignored) { } }));
        if (!hidden || !linked) show.run();
        else core.onChange.run();
        while (true) { listen.accept().close(); show.run(); }
    }

    private static boolean copy(Core core, Board board, Clip c) {
        if (!c.isImage()) return board.write(c.text);
        byte[] b = core.loadImage(c.id, c.mime);
        return b != null && board.write(b);
    }

    /** Once, so switching either off later sticks. */
    private static void settle(Core core) {
        if (Setup.program() == null || core.setting("settled").equals("yes")) return;
        Setup.openAtLogin(true);
        if (Native.WINDOWS || Setup.shortcut()) core.set("shortcut", "yes");
        core.set("settled", "yes");
    }

    /** Ubuntu's desktop has no place for these; there the dock icon or the shortcut opens the window. */
    private static void tray(Runnable show) {
        if (!SystemTray.isSupported()) return;
        PopupMenu menu = new PopupMenu();
        MenuItem open = new MenuItem("Open Chack"), quit = new MenuItem("Quit");
        open.addActionListener(e -> show.run());
        quit.addActionListener(e -> System.exit(0));
        menu.add(open);
        menu.add(quit);
        TrayIcon icon = new TrayIcon(Window.icon(64), "Chack", menu);
        icon.setImageAutoSize(true);
        icon.addActionListener(e -> show.run());
        icon.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { if (e.getButton() == 1) show.run(); }
        });
        try { SystemTray.getSystemTray().add(icon); } catch (AWTException e) { Core.log("no tray icon", e); }
    }
}
