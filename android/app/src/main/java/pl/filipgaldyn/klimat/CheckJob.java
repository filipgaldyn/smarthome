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
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Calendar;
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

    static boolean planned(Context c) { return c.getSystemService(JobScheduler.class).getPendingJob(ID) != null; }

    @Override public boolean onStartJob(JobParameters p) {
        BluetoothAdapter bt = getSystemService(BluetoothManager.class).getAdapter();
        String skip = MainActivity.visible ? "Pominięto: aplikacja była otwarta." : !MainActivity.allowed(this) ? "Pominięto: brak zgody na Bluetooth."
                : bt == null || !bt.isEnabled() ? "Pominięto: Bluetooth wyłączony." : null;
        if (skip != null) { Store.log(this, skip); return false; }
        queue.clear();
        JSONArray a = Store.array(this, "sensors");
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            String mac = o == null ? "" : o.optString("dev");
            if (BluetoothAdapter.checkBluetoothAddress(mac)) { queue.add(mac); }
        }
        if (queue.isEmpty()) { Store.log(this, "Pominięto: brak czujników."); return false; }
        params = p;
        new Thread(() -> { Weather.update(this); main.post(() -> { if (params == p) next(bt); }); }).start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters p) { Store.log(this, "Android przerwał sprawdzanie."); queue.clear(); params = null; main.removeCallbacksAndMessages(null); if (current != null) current.close(); current = null; return false; }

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
        final String[] why = {"nie odpowiada"};
        final java.util.function.Consumer<byte[]> end = data -> {
            if (over[0] || params == null) return;
            over[0] = true;
            main.removeCallbacksAndMessages(null);
            g[0].close();
            current = null;
            if (data != null) save(mac, new Store.Reading(data));
            else if (tries <= 1) { JSONObject s = Store.sensor(this, mac); Store.log(this, (s == null ? mac : s.optString("name")) + ": " + why[0]); }
            // krótka przerwa, bo Android gubi się przy natychmiastowym kolejnym połączeniu
            main.postDelayed(() -> { if (params == null) return; if (data == null && tries > 1) read(bt, mac, tries - 1); else next(bt); }, 1500);
        };
        g[0] = current = new Gatt(this, bt.getRemoteDevice(mac), new Gatt.Events() {
            @Override public void value(UUID ch, byte[] d) { if (ch.equals(Gatt.LIVE) && d.length >= 3) end.accept(d); }
            @Override public void lost() { end.accept(null); }
        });
        main.postDelayed(() -> end.accept(null), LIMIT);
        g[0].connect((ok, v) -> { if (!ok) { why[0] = v; end.accept(null); return; } g[0].notify(Gatt.LIVE, true, (ok2, v2) -> { if (!ok2) { why[0] = v2; end.accept(null); } }); });
    }

    private void save(String mac, Store.Reading r) {
        SharedPreferences prefs = Store.prefs(this);
        long before = prefs.getLong("read:" + mac, 0);
        Store.addReading(this, mac, r);
        Store.setLatest(this, mac, r.temp, r.hum, r.at);
        prefs.edit().putLong("last", r.at).putLong("read:" + mac, r.at).apply();
        Widget.refresh(this);
        JSONObject s = Store.sensor(this, mac);
        if (s == null) return;
        Store.log(this, s.optString("name") + String.format(new Locale("pl"), ": %.1f °C, %d%%", r.temp, r.hum));

        Alerts.Input in = new Alerts.Input();
        in.tl = s.optDouble("tl"); in.th = s.optDouble("th"); in.hl = s.optDouble("hl"); in.hh = s.optDouble("hh");
        in.temp = r.temp; in.hum = r.hum; in.mv = r.mv; in.wall = wall(prefs, mac, s, r);
        JSONObject o = Store.object(this, "options");
        Calendar c = Calendar.getInstance();
        boolean quiet = Alerts.quiet(c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE), o.optInt("q0", 22 * 60), o.optInt("q1", 7 * 60));
        Alerts a = new Alerts(prefs.getString("rules:" + mac, ""), in, r.at, before, o.optInt("hold", 60) * 60_000L, quiet);
        prefs.edit().putString("rules:" + mac, a.state).apply();

        NotificationManager nm = getSystemService(NotificationManager.class);
        if (a.due.isEmpty()) nm.cancel(mac, 1);
        else if (a.notify) notify(nm, mac, s.optString("name", "Czujnik") + ": " + String.join(", ", a.due),
                String.format(new Locale("pl"), "Teraz %.1f °C i %d%%", r.temp, r.hum));
    }

    /** Średnią z 7 dni liczy strona z pełnej historii, a w tle tylko ją przesuwamy. */
    private double wall(SharedPreferences prefs, String mac, JSONObject s, Store.Reading r) {
        double mean = s.optDouble("wall");
        long at = s.optLong("wat");
        if (Double.isNaN(mean)) return mean;
        if (prefs.getLong("wallAt:" + mac, 0) > at) { at = prefs.getLong("wallAt:" + mac, 0); mean = prefs.getFloat("wall:" + mac, (float) mean); }
        mean = Alerts.drift(mean, Alerts.wall(r.temp, r.hum, Weather.drop(this, s, r.temp)), Math.max(0, r.at - at));
        prefs.edit().putFloat("wall:" + mac, (float) mean).putLong("wallAt:" + mac, r.at).apply();
        return mean;
    }

    private void notify(NotificationManager nm, String mac, String title, String text) {
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Alerty klimatu", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        nm.notify(mac, 1, new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.notify).setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build());
    }
}
