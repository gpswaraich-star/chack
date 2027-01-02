package app.chack;

import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Writes the program icon for the installers: a PNG, and the same picture wrapped as a Windows .ico. */
class Icons {
    public static void main(String[] a) throws Exception {
        byte[] png = Picture.png(Window.icon(256));
        Files.write(Path.of(a[0], "Chack.png"), png);
        try (DataOutputStream o = new DataOutputStream(Files.newOutputStream(Path.of(a[0], "Chack.ico")))) {
            for (int s : new int[] {0, 1, 1}) o.writeShort(Short.reverseBytes((short) s));  // an icon file with one picture
            o.writeInt(0);  // 256 × 256, no palette
            o.writeShort(Short.reverseBytes((short) 1)); o.writeShort(Short.reverseBytes((short) 32));
            o.writeInt(Integer.reverseBytes(png.length)); o.writeInt(Integer.reverseBytes(22));
            o.write(png);
        }
    }
}
