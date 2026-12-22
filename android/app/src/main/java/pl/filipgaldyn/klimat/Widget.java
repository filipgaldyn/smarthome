package pl.filipgaldyn.klimat;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Widżet na ekran główny: ostatni odczyt z każdego czujnika. */
public final class Widget extends AppWidgetProvider {
    private static final int[] BG = {R.drawable.cell0, R.drawable.cell1, R.drawable.cell2};
    private static final Locale PL = new Locale("pl");

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { m.updateAppWidget(ids, build(c)); }

    static void refresh(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return;
        ComponentName me = new ComponentName(c, Widget.class);
        if (m.getAppWidgetIds(me).length > 0) m.updateAppWidget(me, build(c));
    }

    private static RemoteViews build(Context c) {
        RemoteViews root = new RemoteViews(c.getPackageName(), R.layout.widget);
        root.removeAllViews(R.id.cells);
        JSONArray a = Store.array(c, "sensors");
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.optJSONObject(i);
            if (s == null) continue;
            JSONObject r = Store.latest(c, s.optString("dev"));
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_cell);
            v.setInt(R.id.cell, "setBackgroundResource", BG[Math.floorMod(s.optInt("c"), 3)]);
            v.setTextViewText(R.id.name, s.optString("name"));
            v.setTextViewText(R.id.temp, r == null ? "–" : String.format(PL, "%.1f°", r.optDouble("t")));
            v.setTextViewText(R.id.hum, r == null ? "" : r.optInt("h") + "%");
            // Widżet sam nie odświeża napisów, więc podajemy dzień i godzinę, a nie „5 min temu”.
            v.setTextViewText(R.id.time, r == null ? "brak odczytu" : new SimpleDateFormat("EEE HH:mm", PL).format(new Date(r.optLong("at"))));
            root.addView(R.id.cells, v);
        }
        root.setViewVisibility(R.id.empty, a.length() == 0 ? View.VISIBLE : View.GONE);
        root.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        return root;
    }
}
