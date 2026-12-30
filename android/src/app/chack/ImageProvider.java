package app.chack;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/** Lets the app you paste into read the image on the clipboard. Android grants access per paste. */
public final class ImageProvider extends ContentProvider {
    static final String AUTHORITY = "app.chack.images";

    static Uri uri(File f) { return new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(f.getName()).build(); }

    private File file(Uri u) throws FileNotFoundException {
        String name = u.getLastPathSegment();
        if (name == null || !name.matches("[0-9a-f]{40}\\.(png|jpg)")) throw new FileNotFoundException();
        return new File(App.imageDir(getContext()), name);
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri u) { return String.valueOf(u.getLastPathSegment()).endsWith(".png") ? "image/png" : "image/jpeg"; }

    @Override public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri u, String[] cols, String s, String[] a, String o) {
        if (cols == null) cols = new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(cols, 1);
        try {
            File f = file(u);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (cols[i].equals(OpenableColumns.DISPLAY_NAME)) row[i] = f.getName();
                else if (cols[i].equals(OpenableColumns.SIZE)) row[i] = f.length();
                else if (cols[i].equals("mime_type")) row[i] = getType(u);
            }
            c.addRow(row);
        } catch (FileNotFoundException ignored) { }
        return c;
    }

    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
