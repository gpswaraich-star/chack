package app.chack;

import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.SystemFlavorMap;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** This computer's clipboard. */
final class Board {
    interface Copied { void text(String s); void picture(Picture p); }

    private static final DataFlavor PNG = raw("image/x-chack-png"), SECRET = raw("application/x-chack-secret"), HISTORY = raw("application/x-chack-history"), OURS = raw("application/x-chack-ours");
    private final Clipboard board = Toolkit.getDefaultToolkit().getSystemClipboard();
    private final Copied copied;

    private static DataFlavor raw(String mime) { return new DataFlavor(mime + ";class=java.io.InputStream", mime); }

    Board(Copied copied) {
        this.copied = copied;
        SystemFlavorMap map = (SystemFlavorMap) SystemFlavorMap.getDefaultFlavorMap();
        String png = Native.WINDOWS ? "PNG" : "image/png";
        map.addFlavorForUnencodedNative(png, PNG);
        if (Native.WINDOWS) map.addUnencodedNativeForFlavor(PNG, png);
        // Password managers mark secrets with these.
        for (String s : new String[] {"ExcludeClipboardContentFromMonitorProcessing", "Clipboard Viewer Ignore", "x-kde-passwordManagerHint"}) map.addFlavorForUnencodedNative(s, SECRET);
        map.addFlavorForUnencodedNative("CanIncludeInClipboardHistory", HISTORY);
    }

    boolean start() { return Native.watchClipboard(this::check); }

    private void check(java.util.function.BooleanSupplier newer) {
        for (int i = 0; i < 8 && !(i > 0 && newer.getAsBoolean()); i++) {
            try {
                // Java may hear a little later than we do that another app took over, and until then it returns our own.
                if (read() || i == 5) return;
                Thread.sleep(60);
            } catch (InterruptedException e) { return; }
            catch (IllegalStateException | IOException | UnsupportedFlavorException e) {  // another app is using it right now
                try { Thread.sleep(60L * (i + 1)); } catch (InterruptedException x) { return; }
            } catch (RuntimeException | OutOfMemoryError e) { Core.log("clipboard not read", e); return; }
        }
    }

    /** False when it holds what Chack put there. */
    private boolean read() throws IOException, UnsupportedFlavorException {
        Transferable t = board.getContents(null);
        if (t == null) return true;
        if (t.isDataFlavorSupported(OURS)) return false;
        if (t.isDataFlavorSupported(SECRET)) return true;
        // Copied files also carry their name as text; that's not what the person copied.
        if (t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return true;
        if (t.isDataFlavorSupported(HISTORY)) {
            boolean allowed = false;
            for (byte b : bytes(t, HISTORY)) allowed |= b != 0;
            if (!allowed) return true;
        }
        // Text first: spreadsheets and documents also attach a picture of what was copied.
        if (t.isDataFlavorSupported(DataFlavor.stringFlavor)) { copied.text((String) t.getTransferData(DataFlavor.stringFlavor)); return true; }
        if (t.isDataFlavorSupported(PNG)) {
            byte[] b = bytes(t, PNG);
            if (Picture.isPng(b)) { copied.picture(Picture.of(b)); return true; }
        }
        if (t.isDataFlavorSupported(DataFlavor.imageFlavor)) copied.picture(Picture.of(buffered((Image) t.getTransferData(DataFlavor.imageFlavor))));
        return true;
    }

    private static byte[] bytes(Transferable t, DataFlavor f) throws IOException, UnsupportedFlavorException {
        try (InputStream in = (InputStream) t.getTransferData(f)) { return in.readAllBytes(); }
    }

    private static BufferedImage buffered(Image i) {
        if (i instanceof BufferedImage b) return b;
        BufferedImage b = new BufferedImage(i.getWidth(null), i.getHeight(null), BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics g = b.createGraphics();
        g.drawImage(i, 0, 0, null);
        g.dispose();
        return b;
    }

    boolean write(String text) { return put(new Ours(text, null, null)); }

    boolean write(byte[] picture) {
        try { return put(new Ours(null, Picture.decode(picture), Picture.isPng(picture) ? picture : null)); }
        catch (IOException e) { Core.log("picture not copied", e); return false; }
    }

    private boolean put(Ours t) {
        for (int i = 0; i < 10; i++) {
            try { board.setContents(t, null); return true; }
            catch (IllegalStateException e) { try { Thread.sleep(50); } catch (InterruptedException x) { return false; } }
        }
        return false;
    }

    /** Recognised when it comes back (Java wraps it, so by what it answers), so it isn't taken for a new copy. */
    private static final class Ours implements Transferable {
        private final String text;
        private final BufferedImage image;
        private final byte[] png;
        private final List<DataFlavor> flavors = new ArrayList<>();

        Ours(String text, BufferedImage image, byte[] png) {
            this.text = text; this.image = image; this.png = png;
            if (text != null) flavors.add(DataFlavor.stringFlavor);
            if (png != null && Native.WINDOWS) flavors.add(PNG);
            if (image != null) flavors.add(DataFlavor.imageFlavor);
        }
        @Override public DataFlavor[] getTransferDataFlavors() { return flavors.toArray(new DataFlavor[0]); }
        @Override public boolean isDataFlavorSupported(DataFlavor f) { return f.equals(OURS) || flavors.contains(f); }
        @Override public Object getTransferData(DataFlavor f) throws UnsupportedFlavorException {
            if (!flavors.contains(f)) throw new UnsupportedFlavorException(f);
            return f.equals(DataFlavor.stringFlavor) ? text : f.equals(PNG) ? new ByteArrayInputStream(png) : image;
        }
    }
}
