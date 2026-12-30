package app.chack;

import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Base64;

/** An image ready to sync. */
final class Pictures {
    private static final int MAX_READ = 60_000_000, MAX_SIDE = 4096;
    byte[] data;
    String mime, label, thumb;

    /** Keeps PNG and JPEG as they are when small enough to sync; converts anything else to JPEG. */
    static Pictures read(InputStream in) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) {
            all.write(buf, 0, n);
            if (all.size() > MAX_READ) throw new IOException("image too large");
        }
        Pictures p = new Pictures();
        p.data = all.toByteArray();
        String[] mime = {null};
        int[] size = new int[2];
        Bitmap small = decode(p.data, 240, mime, size);
        p.mime = mime[0];
        p.label = "Image " + size[0] + " × " + size[1];
        p.thumb = Base64.getEncoder().encodeToString(jpeg(small, 60));
        boolean keep = "image/png".equals(p.mime) || "image/jpeg".equals(p.mime);
        if (!keep || p.data.length > Vault.MAX_IMAGE) {
            Bitmap full = decode(p.data, MAX_SIDE, mime, size);
            p.mime = "image/jpeg";
            int quality = 90;
            do { p.data = jpeg(full, quality); quality -= 25; } while (p.data.length > Vault.MAX_IMAGE && quality > 0);
            if (p.data.length > Vault.MAX_IMAGE) throw new IOException("image too large");
        }
        return p;
    }

    private static Bitmap decode(byte[] data, int maxSide, String[] mime, int[] size) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data)), (d, info, src) -> {
            mime[0] = info.getMimeType();
            size[0] = info.getSize().getWidth();
            size[1] = info.getSize().getHeight();
            d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            float scale = Math.min(1f, (float) maxSide / Math.max(size[0], size[1]));
            if (scale < 1) d.setTargetSize(Math.max(1, Math.round(size[0] * scale)), Math.max(1, Math.round(size[1] * scale)));
        });
    }

    private static byte[] jpeg(Bitmap b, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, quality, out);
        return out.toByteArray();
    }
}
