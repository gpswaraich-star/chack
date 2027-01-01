package app.chack;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/** An image ready to sync. */
final class Picture {
    static { ImageIO.setUseCache(false); }
    final byte[] data;
    final String mime, label, thumb;

    private Picture(byte[] data, String mime, String label, String thumb) { this.data = data; this.mime = mime; this.label = label; this.thumb = thumb; }

    static BufferedImage decode(byte[] b) throws IOException {
        BufferedImage i = ImageIO.read(new ByteArrayInputStream(b));
        if (i == null) throw new IOException("not a picture this computer can read");
        return i;
    }

    static boolean isPng(byte[] b) { return b.length > 8 && (b[0] & 255) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'; }

    /** PNG and JPEG stay as they are when small enough to sync. */
    static Picture of(byte[] raw) throws IOException {
        boolean jpeg = raw.length > 3 && (raw[0] & 255) == 0xff && (raw[1] & 255) == 0xd8;
        return of(decode(raw), isPng(raw) || jpeg ? raw : null, jpeg ? "image/jpeg" : "image/png");
    }

    static Picture of(BufferedImage full) throws IOException { return of(full, null, "image/png"); }

    private static Picture of(BufferedImage full, byte[] data, String mime) throws IOException {
        if (data == null) data = png(full);
        if (data.length > Vault.MAX_IMAGE) {
            BufferedImage fit = fit(full, 4096);
            mime = "image/jpeg";
            for (float q : new float[] {0.9f, 0.6f, 0.3f}) if (data.length > Vault.MAX_IMAGE) data = jpeg(fit, q);
            if (data.length > Vault.MAX_IMAGE) throw new IOException("picture too large");
        }
        return new Picture(data, mime, "Image " + full.getWidth() + " × " + full.getHeight(), Base64.getEncoder().encodeToString(jpeg(fit(full, 240), 0.6f)));
    }

    static byte[] png(BufferedImage i) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(i, "png", out)) throw new IOException("can't write PNG");
        return out.toByteArray();
    }

    /** On white, without transparency, and no larger than this on its longest side. */
    static BufferedImage fit(BufferedImage i, int side) {
        double scale = Math.min(1, (double) side / Math.max(i.getWidth(), i.getHeight()));
        // Halving first keeps small thumbnails from looking jagged.
        while (scale < 0.5) { i = draw(i, Math.max(1, i.getWidth() / 2), Math.max(1, i.getHeight() / 2)); scale = Math.min(1, (double) side / Math.max(i.getWidth(), i.getHeight())); }
        return draw(i, Math.max(1, (int) Math.round(i.getWidth() * scale)), Math.max(1, (int) Math.round(i.getHeight() * scale)));
    }

    private static BufferedImage draw(BufferedImage i, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(i, 0, 0, w, h, java.awt.Color.WHITE, null);
        g.dispose();
        return out;
    }

    private static byte[] jpeg(BufferedImage i, float quality) throws IOException {
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream to = ImageIO.createImageOutputStream(out)) {
            w.setOutput(to);
            ImageWriteParam p = w.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(quality);
            w.write(null, new IIOImage(i, null, null), p);
        } finally { w.dispose(); }
        return out.toByteArray();
    }
}
