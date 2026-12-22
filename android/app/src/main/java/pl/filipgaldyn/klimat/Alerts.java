package pl.filipgaldyn.klimat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reguły powiadomień. Czysta Java, bez Androida, żeby dało się je testować. */
final class Alerts {
    static final String MOULD = "ryzyko pleśni", BATTERY = "słaba bateria";
    private static final long GAP = 90 * 60_000L;

    /** Progi; NaN oznacza wyłączony. wall to średnia tygodniowa wilgotność przy zimnej ścianie. */
    static final class Input { double tl = Double.NaN, th = Double.NaN, hl = Double.NaN, hh = Double.NaN, temp, wall = Double.NaN; int hum, mv; }

    final List<String> due = new ArrayList<>();  // utrzymują się wystarczająco długo
    boolean notify;                              // pojawiło się coś, o czym jeszcze nie było powiadomienia
    String state = "";                           // nazwa=od,wysłano;…

    private final Map<String, long[]> old = new LinkedHashMap<>(), next = new LinkedHashMap<>();
    private final long now, hold;
    private final boolean quiet;

    Alerts(String before, Input in, long now, long lastRead, long hold, boolean quiet) {
        this.now = now; this.hold = hold; this.quiet = quiet;
        for (String p : before.split(";")) {
            int e = p.indexOf('='), c = p.indexOf(',');
            if (e > 0 && c > e) try { old.put(p.substring(0, e), new long[]{Long.parseLong(p.substring(e + 1, c)), Long.parseLong(p.substring(c + 1))}); } catch (NumberFormatException ignored) { }
        }
        // Po długiej przerwie w odczytach nie wiemy, co działo się po drodze, więc liczymy czas od nowa.
        if (now - lastRead > Math.max(GAP, hold)) for (long[] v : old.values()) if (v[1] == 0) v[0] = now;
        rule("za zimno", in.tl - in.temp, 0.3, true);
        rule("za ciepło", in.temp - in.th, 0.3, true);
        rule("za sucho", in.hl - in.hum, 2, true);
        rule("za wilgotno", in.hum - in.hh, 2, true);
        rule(MOULD, in.wall - 80, 3, false);
        rule(BATTERY, in.mv > 0 ? 2250 - in.mv : Double.NaN, 100, false);
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, long[]> e : next.entrySet()) s.append(e.getKey()).append('=').append(e.getValue()[0]).append(',').append(e.getValue()[1]).append(';');
        state = s.toString();
    }

    private void rule(String name, double over, double margin, boolean wait) {
        long[] was = old.get(name);
        boolean sent = was != null && was[1] != 0;
        // Zgłoszony alert gaśnie dopiero z zapasem, żeby nie skakał na granicy progu.
        if (Double.isNaN(over) || over <= (sent ? -margin : 0)) return;
        long[] v = was != null ? was : new long[]{now, 0};
        next.put(name, v);
        if (!sent && wait && now - v[0] < hold) return;
        if (!sent) { if (quiet) return; v[1] = now; notify = true; }
        due.add(name);
    }

    /** Cisza nocna w minutach od północy; może przechodzić przez północ. */
    static boolean quiet(int minute, int from, int to) {
        if (from < 0 || to < 0 || from == to) return false;
        return from < to ? minute >= from && minute < to : minute >= from || minute < to;
    }

    static double svp(double t) { return 6.112 * Math.exp(17.62 * t / (243.12 + t)); }

    /** Szacowana wilgotność przy powierzchni chłodniejszej od powietrza o drop stopni. */
    static double wall(double t, double h, double drop) { return Math.min(100, h * svp(t) / svp(t - drop)); }

    /** Przesuwa średnią tygodniową o nowy odczyt. */
    static double drift(double mean, double value, long dt) { return mean + (value - mean) * (1 - Math.exp(-Math.min(dt, 6 * 3600_000L) / (3.5 * 24 * 3600_000))); }
}
