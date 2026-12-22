package pl.filipgaldyn.klimat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Co około 30 minut odczytuje czujniki i powiadamia, gdy wartość wyjdzie poza próg. */
public final class CheckJob extends JobService {
    private static final int ID = 1;
    private static final long PERIOD = 30 * 60_000L, LIMIT = 35_000L;
    private static final String CHANNEL = "alerts";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> queue = new ArrayDeque<>();
    private JobParameters params;
    private Gatt current;

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(ID) != null) return;
        js.schedule(new JobInfo.Builder(ID, new ComponentName(c, CheckJob.class)).setPeriodic(PERIOD).setPersisted(true).build());
    }

    @Override public boolean onStartJob(JobParameters p) {
        BluetoothAdapter bt = getSystemService(BluetoothManager.class).getAdapter();
        if (MainActivity.visible || bt == null || !MainActivity.allowed(this) || !bt.isEnabled()) return false;
        JSONArray a = Store.array(this, "sensors");
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            String mac = o == null ? "" : o.optString("dev");
            if (BluetoothAdapter.checkBluetoothAddress(mac)) { queue.add(mac); }
        }
        params = p;
        next(bt);
        return true;
    }

    @Override public boolean onStopJob(JobParameters p) { queue.clear(); params = null; main.removeCallbacksAndMessages(null); if (current != null) current.close(); current = null; return false; }

    private void next(BluetoothAdapter bt) {
        String mac = queue.poll();
        if (mac == null || MainActivity.visible) {
            if (params != null) jobFinished(params, false);
            params = null;
            return;
        }
        read(bt, mac, 2);
    }

    private void read(BluetoothAdapter bt, String mac, int tries) {
        final boolean[] over = {false};
        final Gatt[] g = {null};
        final java.util.function.Consumer<byte[]> end = data -> {
            if (over[0] || params == null) return;
            over[0] = true;
            main.removeCallbacksAndMessages(null);
            g[0].close();
            current = null;
            if (data != null) save(mac, new Store.Reading(data));
            // krótka przerwa, bo Android gubi się przy natychmiastowym kolejnym połączeniu
            main.postDelayed(() -> { if (params == null) return; if (data == null && tries > 1) read(bt, mac, tries - 1); else next(bt); }, 1500);
        };
        g[0] = current = new Gatt(this, bt.getRemoteDevice(mac), new Gatt.Events() {
            @Override public void value(UUID ch, byte[] d) { if (ch.equals(Gatt.LIVE) && d.length >= 3) end.accept(d); }
            @Override public void lost() { end.accept(null); }
        });
        main.postDelayed(() -> end.accept(null), LIMIT);
        g[0].connect((ok, v) -> { if (!ok) { end.accept(null); return; } g[0].notify(Gatt.LIVE, true, (ok2, v2) -> { if (!ok2) end.accept(null); }); });
    }

    private void save(String mac, Store.Reading r) {
        Store.addReading(this, mac, r);
        Store.prefs(this).edit().putLong("last", r.at).apply();
        JSONObject s = Store.sensor(this, mac);
        if (s == null) return;

        String key = "alert:" + mac, before = Store.prefs(this).getString(key, "");
        List<String> now = new ArrayList<>();
        // aktywny alert gaśnie dopiero z zapasem, żeby nie skakał na granicy progu
        check(now, before, "za zimno", !s.isNull("tl") && s.has("tl"), s.optDouble("tl") - r.temp, 0.3);
        check(now, before, "za ciepło", !s.isNull("th") && s.has("th"), r.temp - s.optDouble("th"), 0.3);
        check(now, before, "za sucho", !s.isNull("hl") && s.has("hl"), s.optDouble("hl") - r.hum, 2);
        check(now, before, "za wilgotno", !s.isNull("hh") && s.has("hh"), r.hum - s.optDouble("hh"), 2);
        check(now, before, "słaba bateria", r.mv > 0, 2250 - r.mv, 100);

        boolean fresh = false;
        for (String a : now) if (!before.contains(a)) fresh = true;
        Store.prefs(this).edit().putString(key, String.join(", ", now)).apply();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (now.isEmpty()) nm.cancel(mac, 1);
        else if (fresh) notify(nm, mac, s.optString("name", "Czujnik") + ": " + String.join(", ", now),
                String.format(new Locale("pl"), "Teraz %.1f °C i %d%%", r.temp, r.hum));
    }

    private static void check(List<String> out, String before, String name, boolean set, double over, double margin) {
        if (set && over > (before.contains(name) ? -margin : 0)) out.add(name);
    }

    private void notify(NotificationManager nm, String mac, String title, String text) {
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Alerty klimatu", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        nm.notify(mac, 1, new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.notify).setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build());
    }
}
