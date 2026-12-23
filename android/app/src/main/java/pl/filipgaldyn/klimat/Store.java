package pl.filipgaldyn.klimat;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Lista czujników z progami oraz odczyty zebrane w tle, czekające na otwarcie aplikacji. */
final class Store {
    private static final int MAX = 5000;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("klimat", Context.MODE_PRIVATE); }

    static JSONArray array(Context c, String key) {
        try { return new JSONArray(prefs(c).getString(key, "[]")); } catch (JSONException e) { return new JSONArray(); }
    }

    static JSONObject sensor(Context c, String mac) {
        JSONArray a = array(c, "sensors");
        for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o != null && mac.equals(o.optString("dev"))) return o; }
        return null;
    }

    static JSONObject object(Context c, String key) {
        try { return new JSONObject(prefs(c).getString(key, "{}")); } catch (JSONException e) { return new JSONObject(); }
    }

    static JSONObject latest(Context c, String mac) { JSONObject o = object(c, "latest:" + mac); return o.has("at") ? o : null; }

    static void setLatest(Context c, String mac, double t, int h, long at) {
        JSONObject was = latest(c, mac);
        if (was != null && was.optLong("at") > at) return;
        try { prefs(c).edit().putString("latest:" + mac, new JSONObject().put("t", t).put("h", h).put("at", at).toString()).apply(); } catch (JSONException ignored) { }
    }

    static synchronized void addReading(Context c, String mac, Reading r) {
        try {
            JSONArray old = array(c, "readings"), out = new JSONArray();
            for (int i = Math.max(0, old.length() - MAX + 1); i < old.length(); i++) out.put(old.get(i));
            out.put(new JSONObject().put("dev", mac).put("at", r.at).put("t", r.temp).put("h", r.hum).put("mv", r.mv));
            prefs(c).edit().putString("readings", out.toString()).apply();
        } catch (JSONException ignored) { }
    }

    static synchronized void clearReadings(Context c, long upTo) {
        JSONArray old = array(c, "readings"), out = new JSONArray();
        for (int i = 0; i < old.length(); i++) { JSONObject o = old.optJSONObject(i); if (o != null && o.optLong("at") > upTo) out.put(o); }
        prefs(c).edit().putString("readings", out.toString()).apply();
    }

    /** Dziennik pracy w tle: ostatnie 60 wpisów. */
    static synchronized void log(Context c, String text) {
        try {
            JSONArray old = array(c, "log"), out = new JSONArray();
            for (int i = Math.max(0, old.length() - 59); i < old.length(); i++) out.put(old.get(i));
            prefs(c).edit().putString("log", out.put(new JSONObject().put("at", System.currentTimeMillis()).put("m", text)).toString()).apply();
        } catch (JSONException ignored) { }
    }

    static final class Reading {
        final long at = System.currentTimeMillis();
        final double temp; final int hum, mv;
        Reading(byte[] b) {
            temp = (short) ((b[0] & 255) | (b[1] << 8)) / 100.0;
            hum = b[2] & 255;
            mv = b.length >= 5 ? (b[3] & 255) | ((b[4] & 255) << 8) : 0;
        }
    }

    private Store() { }
}
