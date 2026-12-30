package app.chack;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import java.util.ArrayList;
import java.util.List;

/** Sends each new screenshot while SyncService runs. Off until the person turns it on. */
final class Screenshots {
    private static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    static final String PERMISSION = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES : Manifest.permission.READ_EXTERNAL_STORAGE;
    private final App app;
    private final ContentObserver observer;
    private final Runnable check;

    Screenshots(App app) {
        this.app = app;
        check = () -> app.io.execute(this::sendNew);
        observer = new ContentObserver(app.main) {
            @Override public void onChange(boolean self) {
                app.main.removeCallbacks(check);
                app.main.postDelayed(check, 500);  // one screenshot fires several changes
            }
        };
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("screenshots", Context.MODE_PRIVATE); }
    static boolean allowed(Context c) { return c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED; }
    static boolean on(Context c) { return prefs(c).getBoolean("on", false) && allowed(c); }

    /** Turning it on starts from now: older screenshots are never sent. */
    static void set(Context c, boolean on) {
        prefs(c).edit().putBoolean("on", on).putLong("since", System.currentTimeMillis() / 1000).putLong("last", 0).apply();
    }

    void start() { app.getContentResolver().registerContentObserver(IMAGES, true, observer); observer.onChange(false); }
    void stop() { app.getContentResolver().unregisterContentObserver(observer); app.main.removeCallbacks(check); }

    private void sendNew() {
        if (!on(app) || app.engine == null) return;
        SharedPreferences p = prefs(app);
        // After a gap (phone restarted, app stopped) only the last ten minutes still matter.
        long since = Math.max(p.getLong("since", 0), System.currentTimeMillis() / 1000 - 600);
        List<Long> ids = new ArrayList<>();
        String where = "_id > ? AND date_added >= ? AND is_pending = 0 AND relative_path LIKE '%screenshots%'";  // LIKE ignores case
        try (Cursor c = app.getContentResolver().query(IMAGES, new String[] {"_id"}, where,
                new String[] {String.valueOf(p.getLong("last", 0)), String.valueOf(since)}, "_id")) {
            while (c != null && c.moveToNext()) ids.add(c.getLong(0));
        } catch (RuntimeException e) { android.util.Log.w("Chack", "screenshots not readable", e); }
        for (long id : ids) {
            p.edit().putLong("last", id).apply();
            app.addImage(ContentUris.withAppendedId(IMAGES, id));
        }
    }
}
