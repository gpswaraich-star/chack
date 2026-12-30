package app.chack;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.ParcelUuid;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** Reaches the Mac over Bluetooth, without pairing. The Mac's side is Bluetooth in mac/Sources/Link.swift. */
@SuppressLint("MissingPermission")
final class Radio {
    static final String[] PERMISSIONS = {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
    private static final UUID SERVICE = UUID.fromString("8E1C6B52-3F0A-4E6B-9C0D-2A7C4B1D9F10");
    private static final UUID INFO = UUID.fromString("8E1C6B52-3F0A-4E6B-9C0D-2A7C4B1D9F11");

    BluetoothSocket socket;
    private BluetoothGatt gatt;
    boolean otherAccount;

    /** Before Android 12, looking for Bluetooth devices needs location access, which isn't worth asking for. */
    static boolean supported(Context c) {
        return Build.VERSION.SDK_INT >= 31 && c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE);
    }

    static boolean allowed(Context c) {
        for (String p : PERMISSIONS) if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    /** Blocks for up to about half a minute. True when socket is open. */
    boolean connect(Context c, byte[] tag) throws InterruptedException {
        if (!supported(c) || !allowed(c)) return false;
        BluetoothAdapter adapter = c.getSystemService(BluetoothManager.class).getAdapter();
        if (adapter == null || !adapter.isEnabled()) return false;
        BluetoothDevice mac = scan(adapter);
        if (mac == null) return false;
        byte[] info = readInfo(c, mac);
        if (info == null || info.length != 10) { close(); return false; }
        if (!Arrays.equals(Arrays.copyOfRange(info, 2, 10), tag)) { otherAccount = true; close(); return false; }
        try {
            socket = mac.createInsecureL2capChannel((info[0] & 255) << 8 | info[1] & 255);  // Chack encrypts everything itself
            Thread giveUp = new Thread(() -> {
                try { Thread.sleep(12_000); socket.close(); } catch (InterruptedException | IOException ignored) { }
            });
            giveUp.start();
            socket.connect();
            giveUp.interrupt();
            return true;
        } catch (IOException e) {
            android.util.Log.i("Chack", "Bluetooth channel: " + e);
            close();
            return false;
        }
    }

    private static BluetoothDevice scan(BluetoothAdapter adapter) throws InterruptedException {
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return null;
        BlockingQueue<BluetoothDevice> found = new ArrayBlockingQueue<>(1);
        ScanCallback cb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) { found.offer(r.getDevice()); }
            @Override public void onScanFailed(int code) { android.util.Log.w("Chack", "Bluetooth scan failed " + code); }
        };
        // The filter is also what lets Android keep scanning with the screen off.
        scanner.startScan(Collections.singletonList(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build()),
                new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), cb);
        try { return found.poll(10, TimeUnit.SECONDS); }
        finally { if (adapter.isEnabled()) scanner.stopScan(cb); }
    }

    private byte[] readInfo(Context c, BluetoothDevice mac) throws InterruptedException {
        BlockingQueue<byte[]> answer = new ArrayBlockingQueue<>(1);
        byte[] failed = {};
        gatt = mac.connectGatt(c, false, new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
                if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices();
                else if (state == BluetoothProfile.STATE_DISCONNECTED) answer.offer(failed);
            }
            @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
                BluetoothGattService s = g.getService(SERVICE);
                BluetoothGattCharacteristic i = s == null ? null : s.getCharacteristic(INFO);
                if (i == null || !g.readCharacteristic(i)) answer.offer(failed);
            }
            @SuppressWarnings("deprecation")
            @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic i, int status) {  // newer Android calls this too
                byte[] v = i.getValue();
                answer.offer(status == BluetoothGatt.GATT_SUCCESS && v != null ? v : failed);
            }
            @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic i, byte[] v, int status) {
                answer.offer(status == BluetoothGatt.GATT_SUCCESS ? v : failed);
            }
        }, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) return null;
        byte[] v = answer.poll(12, TimeUnit.SECONDS);
        if (v != null && v.length > 0) gatt.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED);
        return v;
    }

    /** Faster, but uses more battery. */
    void hurry(boolean on) {
        BluetoothGatt g = gatt;
        if (g != null) g.requestConnectionPriority(on ? BluetoothGatt.CONNECTION_PRIORITY_HIGH : BluetoothGatt.CONNECTION_PRIORITY_BALANCED);
    }

    void close() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) g.close();
    }
}
