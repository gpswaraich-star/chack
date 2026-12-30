package app.chack;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.IBinder;

/** Keeps the process alive so copies from other devices arrive while the app is closed. */
public final class SyncService extends Service {
    private final BroadcastReceiver unlocked = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { nudge(); }
    };
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { App.get(SyncService.this).main.post(() -> nudge()); }
    };

    private Screenshots shots;
    private long expired;  // when old clips were last cleared out

    static void start(Context c) {
        try { c.startForegroundService(new Intent(c, SyncService.class)); }
        catch (RuntimeException e) { android.util.Log.w("Chack", "service not started", e); }
    }
    static void stop(Context c) { c.stopService(new Intent(c, SyncService.class)); }

    private void nudge() { Nearby n = App.get(this).nearby;
        if (n != null) n.nudge();
        Engine e = App.get(this).engine;
        if (e != null && System.currentTimeMillis() - expired > 3_600_000) { expired = System.currentTimeMillis(); e.expire(); } }

    @Override public void onCreate() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("sync", "Sync running", NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        int f = PendingIntent.FLAG_IMMUTABLE;
        PendingIntent send = PendingIntent.getActivity(this, 1, new Intent(this, SendActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), f);
        Notification n = new Notification.Builder(this, "sync").setSmallIcon(R.drawable.ic_clip)
                .setContentTitle("Chack is on").setContentText("Copies from your other devices arrive here.")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), f))
                .addAction(new Notification.Action.Builder(null, "Send clipboard", send).build())
                .setOngoing(true).build();
        startForeground(1, n);
        IntentFilter filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(unlocked, filter);
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
        shots = new Screenshots(App.get(this));
        shots.start();
        Engine e = App.get(this).engine;
        if (e != null) { Nearby near = App.get(this).nearby = new Nearby(App.get(this), e); near.start(); }
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (App.get(this).engine == null) { stopSelf(); return START_NOT_STICKY; }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        shots.stop();
        Nearby n = App.get(this).nearby;
        if (n != null) n.stop();
        App.get(this).nearby = null;
        unregisterReceiver(unlocked);
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
