package pl.filipgaldyn.klimat;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Okno z index.html oraz most między stroną a natywnym Bluetooth. */
@SuppressLint({"MissingPermission", "SetJavaScriptEnabled"})
public final class MainActivity extends Activity {
    private static final String HOST = "klimat.local";
    static volatile boolean visible;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Gatt> links = new HashMap<>();
    private WebView web;
    private int pickId, locateId;
    private String fileText = "";
    private ValueCallback<Uri[]> chooser;
    private AlertDialog picker;

    static boolean allowed(Context c) { for (String p : bluetooth()) if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false; return true; }

    private static String[] bluetooth() {
        return Build.VERSION.SDK_INT >= 31 ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT} : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.bg));
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setTextZoom(100);
        web.setOverScrollMode(android.view.View.OVER_SCROLL_NEVER);
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (chooser != null) chooser.onReceiveValue(null);
                chooser = cb;
                try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 5); return true; }
                catch (RuntimeException e) { chooser = null; return false; }
            }
        });
        web.addJavascriptInterface(new Bridge(), "KlimatNative");
        setContentView(web);
        web.loadUrl("https://" + HOST + "/index.html");
        askPermissions();
        CheckJob.schedule(this);
    }

    private void askPermissions() {
        List<String> need = new ArrayList<>();
        for (String p : bluetooth()) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code == 4) { if (coarse()) locate(); else endLocate(false, "Brak zgody na lokalizację."); return; }
        if (code != 2) return;
        if (allowed(this)) scan(); else endPick(false, "brak zgody na Bluetooth. Włącz ją w ustawieniach telefonu dla tej aplikacji.");
    }

    @Override protected void onStart() { super.onStart(); visible = true; web.onResume(); web.resumeTimers(); js("window.klimatIngest&&klimatIngest()"); }

    @Override protected void onStop() {
        visible = false;
        for (Map.Entry<String, Gatt> e : links.entrySet()) { e.getValue().close(); js("__n.lost(" + JSONObject.quote(e.getKey()) + ")"); }
        links.clear();
        // chwila, żeby strona zdążyła zapisać dane, potem ją usypiamy
        main.postDelayed(() -> { if (!visible && !isDestroyed()) { web.onPause(); web.pauseTimers(); } }, 1500);
        super.onStop();
    }

    @Override protected void onDestroy() { if (picker != null) picker.dismiss(); web.resumeTimers(); web.destroy(); super.onDestroy(); }

    @SuppressWarnings("deprecation") @Override public void onBackPressed() {
        web.evaluateJavascript("window.klimatBack ? klimatBack() : false", v -> { if (!"true".equals(v)) moveTaskToBack(true); });
    }

    private void js(String code) { if (!isDestroyed()) web.evaluateJavascript(code, null); }
    private void reply(int id, boolean ok, String v) { if (id != 0) js("__n.res(" + id + "," + ok + "," + JSONObject.quote(v) + ")"); }

    /* ---------- wybór czujnika ---------- */

    private void pick(int id) {
        if (pickId != 0) endPick(false, "cancel");
        pickId = id;
        if (!allowed(this)) requestPermissions(bluetooth(), 2); else scan();
    }

    private void endPick(boolean ok, String v) { int id = pickId; pickId = 0; reply(id, ok, v); }

    private void scan() {
        BluetoothAdapter bt = getSystemService(BluetoothManager.class).getAdapter();
        BluetoothLeScanner sc = bt == null || !bt.isEnabled() ? null : bt.getBluetoothLeScanner();
        if (sc == null) { startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); endPick(false, "włącz Bluetooth i spróbuj ponownie."); return; }
        List<String> macs = new ArrayList<>();
        ArrayAdapter<String> list = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        ScanCallback cb = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                String n = r.getScanRecord() == null ? null : r.getScanRecord().getDeviceName(), mac = r.getDevice().getAddress();
                JSONObject known = Store.sensor(MainActivity.this, mac);
                if (macs.contains(mac) || (known == null && (n == null || !n.startsWith("LYWSD03")))) return;
                macs.add(mac);
                list.add((known != null ? known.optString("name") : "Nowy czujnik") + "\n" + mac + (r.getRssi() > -65 ? " · blisko" : ""));
            }
            @Override public void onScanFailed(int e) { Toast.makeText(MainActivity.this, "Skanowanie nie ruszyło (" + e + "). Odczekaj pół minuty.", Toast.LENGTH_LONG).show(); }
        };
        picker = new AlertDialog.Builder(this).setTitle("Szukam czujników…")
                .setAdapter(list, (d, i) -> endPick(true, macs.get(i)))
                .setNegativeButton("Anuluj", null)
                .setOnDismissListener(d -> { try { sc.stopScan(cb); } catch (RuntimeException ignored) { } main.post(() -> { if (pickId != 0) endPick(false, "cancel"); }); })
                .show();
        sc.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb);
    }

    /* ---------- jednorazowe, przybliżone położenie dla pogody ---------- */

    private boolean coarse() { return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED; }
    private void endLocate(boolean ok, String v) { int id = locateId; locateId = 0; reply(id, ok, v); }
    private void located(Location l) { endLocate(true, l.getLatitude() + "," + l.getLongitude()); }

    @SuppressWarnings("deprecation")
    private void locate() {
        int id = locateId;
        LocationManager lm = getSystemService(LocationManager.class);
        Location best = null;
        String live = null;
        for (String p : lm.getProviders(true)) {
            try {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && System.currentTimeMillis() - l.getTime() < 3600_000L && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (SecurityException ignored) { continue; } // sam GPS wymaga dokładnej lokalizacji
            if (p.equals("fused") || (live == null && p.equals(LocationManager.NETWORK_PROVIDER))) live = p;
        }
        if (best != null) { located(best); return; }
        if (live == null) { endLocate(false, "Włącz lokalizację w telefonie."); return; }
        LocationListener ll = new LocationListener() {
            @Override public void onLocationChanged(Location l) { if (locateId == id && id != 0) located(l); }
            @Override public void onStatusChanged(String p, int s, Bundle b) { }
            @Override public void onProviderEnabled(String p) { }
            @Override public void onProviderDisabled(String p) { }
        };
        try { lm.requestSingleUpdate(live, ll, Looper.getMainLooper()); } catch (RuntimeException e) { endLocate(false, "Nie udało się ustalić położenia."); return; }
        main.postDelayed(() -> { lm.removeUpdates(ll); if (locateId == id && id != 0) endLocate(false, "Nie udało się ustalić położenia."); }, 20_000);
    }

    /* ---------- polecenia ze strony ---------- */

    private void run(int id, String m, JSONArray a) throws JSONException {
        if (m.equals("pick")) { pick(id); return; }
        if (m.equals("locate")) {
            endLocate(false, "Przerwano.");
            locateId = id;
            if (coarse()) locate(); else requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION}, 4);
            return;
        }
        String mac = a.getString(0);
        Gatt g = links.get(mac);
        if (m.equals("disconnect")) { if (g != null) g.close(); links.remove(mac); return; }
        if (m.equals("connect")) {
            BluetoothAdapter bt = getSystemService(BluetoothManager.class).getAdapter();
            if (!visible) { reply(id, false, "aplikacja jest w tle."); return; }
            if (!allowed(this)) { reply(id, false, "brak zgody na Bluetooth."); return; }
            if (bt == null || !bt.isEnabled()) { reply(id, false, "Bluetooth jest wyłączony."); return; }
            if (!BluetoothAdapter.checkBluetoothAddress(mac)) { reply(id, false, "nieznany czujnik."); return; }
            if (g == null) {
                g = new Gatt(this, bt.getRemoteDevice(mac), new Gatt.Events() {
                    @Override public void value(UUID ch, byte[] d) { js("__n.value(" + JSONObject.quote(mac) + ",'" + ch + "','" + Gatt.hex(d) + "')"); }
                    @Override public void lost() { js("__n.lost(" + JSONObject.quote(mac) + ")"); }
                });
                links.put(mac, g);
            }
            g.connect((ok, v) -> reply(id, ok, v));
            return;
        }
        if (g == null) { reply(id, false, "brak połączenia."); return; }
        UUID ch = UUID.fromString(a.getString(1));
        Gatt.Done done = (ok, v) -> reply(id, ok, v);
        switch (m) {
            case "read": g.read(ch, done); break;
            case "write": g.write(ch, Gatt.unhex(a.getString(2)), done); break;
            case "notify": g.notify(ch, a.getBoolean(2), done); break;
            default: reply(id, false, "nieznane polecenie.");
        }
    }

    private final class Bridge {
        @JavascriptInterface public void call(int id, String m, String args) { main.post(() -> { try { run(id, m, new JSONArray(args)); } catch (JSONException | RuntimeException e) { reply(id, false, String.valueOf(e.getMessage())); } }); }
        @JavascriptInterface public void setSensors(String json) { Store.prefs(MainActivity.this).edit().putString("sensors", json).apply(); Widget.refresh(MainActivity.this); }
        @JavascriptInterface public void setOptions(String json) { Store.prefs(MainActivity.this).edit().putString("options", json).apply(); }
        @JavascriptInterface public void setWeather(String json) {
            android.content.SharedPreferences p = Store.prefs(MainActivity.this);
            if (!json.equals(p.getString("weather", ""))) p.edit().putString("weather", json).remove("out").remove("outAt").apply();
        }
        @JavascriptInterface public void latest(String mac, double t, int h, double at) { Store.setLatest(MainActivity.this, mac, t, h, (long) at); Widget.refresh(MainActivity.this); }
        @JavascriptInterface public void addWidget() { main.post(() -> {
            AppWidgetManager m = AppWidgetManager.getInstance(MainActivity.this);
            if (m == null || !m.isRequestPinAppWidgetSupported() || !m.requestPinAppWidget(new ComponentName(MainActivity.this, Widget.class), null, null))
                Toast.makeText(MainActivity.this, "Przytrzymaj palec na ekranie głównym i wybierz Widżety", Toast.LENGTH_LONG).show();
        }); }
        @JavascriptInterface public String readings() { return Store.array(MainActivity.this, "readings").toString(); }
        @JavascriptInterface public void clearReadings(double upTo) { Store.clearReadings(MainActivity.this, (long) upTo); }
        @JavascriptInterface public double lastCheck() { return Store.prefs(MainActivity.this).getLong("last", 0); }
        @JavascriptInterface public String version() { try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return ""; } }
        @JavascriptInterface public void screen(boolean on) { main.post(() -> { if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); }); }
        @JavascriptInterface public void battery() { main.post(() -> { try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))); } catch (RuntimeException ignored) { } }); }
        @JavascriptInterface public void saveFile(String name, String mime, String text) { main.post(() -> { fileText = text; try { startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name), 3); } catch (RuntimeException e) { Toast.makeText(MainActivity.this, "Brak aplikacji do zapisu plików", Toast.LENGTH_LONG).show(); } }); }
        @JavascriptInterface public String log() { return Store.array(MainActivity.this, "log").toString(); }
        @JavascriptInterface public String jobInfo() { return "{\"planned\":" + CheckJob.planned(MainActivity.this) + ",\"free\":" + getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()) + "}"; }
    }

    @Override protected void onActivityResult(int code, int result, Intent d) {
        if (code == 5) { ValueCallback<Uri[]> cb = chooser; chooser = null; if (cb != null) cb.onReceiveValue(result == RESULT_OK && d != null && d.getData() != null ? new Uri[]{d.getData()} : null); return; }
        if (code != 3 || result != RESULT_OK || d == null || d.getData() == null) return;
        try (OutputStream o = getContentResolver().openOutputStream(d.getData())) { o.write(fileText.getBytes(StandardCharsets.UTF_8)); Toast.makeText(this, "Zapisano", Toast.LENGTH_SHORT).show(); }
        catch (IOException | RuntimeException e) { Toast.makeText(this, "Nie udało się zapisać pliku", Toast.LENGTH_LONG).show(); }
    }

    private static byte[] all(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }

    /** Pliki strony pochodzą z APK. Z internetu strona pobiera tylko pogodę. */
    private final class Client extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            if (HOST.equals(r.getUrl().getHost())) return false;
            if ("https".equals(r.getUrl().getScheme())) try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); } catch (RuntimeException ignored) { }
            return true;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            if (!HOST.equals(r.getUrl().getHost())) return null;
            String path = String.valueOf(r.getUrl().getPath());
            try {
                if (path.equals("/shim.js")) return new WebResourceResponse("text/javascript", "utf-8", getAssets().open("shim.js"));
                InputStream in = getAssets().open("web" + path);
                if (path.equals("/index.html")) {
                    String html = new String(all(in), StandardCharsets.UTF_8).replaceFirst("<meta charset=\"utf-8\">", "$0<script src=\"shim.js\"></script>");
                    return new WebResourceResponse("text/html", "utf-8", new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
                }
                return new WebResourceResponse(path.endsWith(".css") ? "text/css" : path.endsWith(".woff2") ? "font/woff2" : "application/octet-stream", null, in);
            } catch (IOException e) {
                return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, new ByteArrayInputStream(new byte[0]));
            }
        }
    }
}
