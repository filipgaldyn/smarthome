package pl.filipgaldyn.klimat;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Średnia temperatura na dworze z ostatniej doby. Wysyła tylko zaokrąglone położenie miejscowości. */
final class Weather {
    private static final long HOUR = 3600_000L;

    /** Wywoływać poza głównym wątkiem. Błędy są pomijane: zostaje ostatnia znana wartość. */
    static void update(Context c) {
        SharedPreferences prefs = Store.prefs(c);
        JSONObject w = Store.object(c, "weather");
        long now = System.currentTimeMillis();
        if (!w.has("lat") || !w.has("lon") || now - prefs.getLong("outAt", 0) < 3 * HOUR) return;
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL("https://api.open-meteo.com/v1/forecast?latitude=" + w.getDouble("lat") + "&longitude=" + w.getDouble("lon")
                    + "&hourly=temperature_2m&past_days=2&forecast_days=1&timeformat=unixtime").openConnection();
            h.setConnectTimeout(6000);
            h.setReadTimeout(6000);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            try (InputStream in = h.getInputStream()) { byte[] b = new byte[8192]; for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n); }
            JSONObject d = new JSONObject(new String(o.toByteArray(), StandardCharsets.UTF_8)).getJSONObject("hourly");
            JSONArray t = d.getJSONArray("time"), v = d.getJSONArray("temperature_2m");
            double sum = 0;
            int n = 0;
            for (int i = 0; i < t.length(); i++) {
                long at = t.getLong(i) * 1000;
                if (at > now - 24 * HOUR && at <= now && !v.isNull(i)) { sum += v.getDouble(i); n++; }
            }
            // w międzyczasie użytkownik mógł zmienić miejscowość
            if (n >= 12 && w.toString().equals(Store.object(c, "weather").toString())) prefs.edit().putFloat("out", (float) (sum / n)).putLong("outAt", now).apply();
        } catch (Exception ignored) {
        } finally { if (h != null) h.disconnect(); }
    }

    /** O ile zimny narożnik jest chłodniejszy od powietrza w pokoju. */
    static double drop(Context c, JSONObject s, double temp) {
        SharedPreferences prefs = Store.prefs(c);
        if (!s.has("k") || System.currentTimeMillis() - prefs.getLong("outAt", 0) > 24 * HOUR) return s.optDouble("drop", 4);
        return Math.max(0, s.optDouble("k") * (temp - prefs.getFloat("out", 0)));
    }

    private Weather() { }
}
