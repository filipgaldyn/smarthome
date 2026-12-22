package pl.filipgaldyn.klimat;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.UUID;

/** Jedno połączenie z czujnikiem. Wszystko dzieje się na głównym wątku, jedna operacja naraz. */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")
final class Gatt extends BluetoothGattCallback {
    static final UUID SERVICE = UUID.fromString("ebe0ccb0-7a0a-4b0c-8a1a-6ff2997da3a6");
    static final UUID LIVE = UUID.fromString("ebe0ccc1-7a0a-4b0c-8a1a-6ff2997da3a6");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    interface Done { void result(boolean ok, String value); }
    interface Events { void value(UUID ch, byte[] data); void lost(); }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context ctx;
    private final BluetoothDevice device;
    private final Events events;
    private BluetoothGatt gatt;
    private boolean ready;
    private Done pending;

    Gatt(Context ctx, BluetoothDevice device, Events events) { this.ctx = ctx.getApplicationContext(); this.device = device; this.events = events; }

    void connect(Done done) {
        close();
        pending = done;
        gatt = device.connectGatt(ctx, false, this, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) finish(false, "Bluetooth jest wyłączony.");
    }

    void close() {
        BluetoothGatt g = gatt;
        gatt = null; ready = false;
        if (g != null) { g.disconnect(); g.close(); }
        finish(false, "połączenie przerwane.");
    }

    void read(UUID id, Done done) { BluetoothGattCharacteristic c = begin(id, done); if (c != null && !gatt.readCharacteristic(c)) finish(false, "błąd odczytu."); }

    void write(UUID id, byte[] data, Done done) {
        BluetoothGattCharacteristic c = begin(id, done);
        if (c == null) return;
        c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        c.setValue(data);
        if (!gatt.writeCharacteristic(c)) finish(false, "błąd zapisu.");
    }

    void notify(UUID id, boolean on, Done done) {
        BluetoothGattCharacteristic c = begin(id, done);
        if (c == null) return;
        BluetoothGattDescriptor d = c.getDescriptor(CCCD);
        if (d == null || !gatt.setCharacteristicNotification(c, on)) { finish(false, "czujnik nie wysyła pomiarów."); return; }
        d.setValue(on ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE);
        if (!gatt.writeDescriptor(d)) finish(false, "błąd zapisu.");
    }

    private BluetoothGattCharacteristic begin(UUID id, Done done) {
        finish(false, "operacja przerwana.");
        pending = done;
        if (gatt == null || !ready) { finish(false, "brak połączenia."); return null; }
        BluetoothGattService s = gatt.getService(SERVICE);
        BluetoothGattCharacteristic c = s == null ? null : s.getCharacteristic(id);
        if (c == null) finish(false, "to nie jest obsługiwany czujnik.");
        return c;
    }

    private void finish(boolean ok, String v) { Done d = pending; pending = null; if (d != null) d.result(ok, v); }

    /** Odpowiedzi ze starych, zamkniętych połączeń są pomijane. */
    private void on(BluetoothGatt g, Runnable r) { main.post(() -> { if (g == gatt) r.run(); }); }

    @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
        on(g, () -> {
            if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                main.postDelayed(() -> { if (g == gatt && !g.discoverServices()) { close(); } }, 300);
            } else if (state == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                boolean was = ready;
                close();
                if (was) events.lost();
            }
        });
    }

    @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
        on(g, () -> { if (status == BluetoothGatt.GATT_SUCCESS) { ready = true; finish(true, ""); } else close(); });
    }

    @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
        byte[] v = c.getValue(); String s = v == null ? "" : hex(v);
        on(g, () -> finish(status == BluetoothGatt.GATT_SUCCESS, status == BluetoothGatt.GATT_SUCCESS ? s : "błąd odczytu."));
    }

    @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) { written(g, status); }
    @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) { written(g, status); }
    private void written(BluetoothGatt g, int status) { on(g, () -> finish(status == BluetoothGatt.GATT_SUCCESS, status == BluetoothGatt.GATT_SUCCESS ? "" : "błąd zapisu.")); }

    @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
        byte[] v = c.getValue().clone(); UUID id = c.getUuid();
        on(g, () -> events.value(id, v));
    }

    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
    static byte[] unhex(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }
}
