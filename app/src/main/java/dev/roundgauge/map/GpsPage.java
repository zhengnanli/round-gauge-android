package dev.roundgauge.map;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.location.*;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The page "GPS": the satellites, and the position as the receiver gives it, before the app moves it onto a road.
 * It listens only while it can be seen: the receiver tells about 50 signals a second.
 */
@SuppressLint("ViewConstructor")
final class GpsPage extends LinearLayout {
    private static final int WEAK = 20, GOOD = 30; // dB-Hz
    private final Theme theme;
    private final LocationManager gps;
    private final TextView state, used;
    private final Sky sky;
    private final Table table;
    private final Map<String, TextView> values = new HashMap<>();
    private final Gnss.Nmea nmea = new Gnss.Nmea();
    private List<Gnss.Signal> signals = List.of();
    private Location at;
    private boolean listens;

    GpsPage(Context c, Theme theme) {
        super(c);
        this.theme = theme;
        gps = c.getSystemService(LocationManager.class);
        setOrientation(VERTICAL);
        state = text(this, 18, theme.ink);
        used = text(this, 14, theme.soft);
        addView(sky = new Sky(c), new LayoutParams(-1, -2));
        head("Position");
        for (String s : new String[]{"Latitude", "Longitude", "Accuracy", "Height above the sea", "Height, WGS 84", "Accuracy of the height", "Speed", "Direction", "Time, UTC", "Age", "First position after", "PDOP", "HDOP, VDOP"}) row(s);
        head("Satellites");
        addView(table = new Table(c), new LayoutParams(-1, -2));
        text(this, 12, theme.soft).setText("A: the rough orbit is known (almanac). E: the exact orbit is known (ephemeris). U: used for the position. A satellite that sends on two bands has two lines.");
        head("Receiver");
        for (String s : new String[]{"Model", "Year", "Bands", "Gives apps"}) { row(s); put(s, null); }
        showReceiver();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        removeCallbacks(tick);
        if (visible) tick.run();
        else if (listens) {
            listens = false;
            gps.removeUpdates(position);
            gps.unregisterGnssStatusCallback(satellites);
            gps.removeNmeaListener(lines);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            listen();
            show();
            postDelayed(this, 1000);
        }
    };

    private boolean allowed() { return getContext().checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED; }

    /** Its own request, so that the page also works while the service rests or is stopped */
    @SuppressLint("MissingPermission")
    private void listen() {
        if (listens || !allowed() || !gps.hasProvider(LocationManager.GPS_PROVIDER)) return;
        listens = true;
        gps.registerGnssStatusCallback(getContext().getMainExecutor(), satellites);
        gps.addNmeaListener(getContext().getMainExecutor(), lines);
        gps.requestLocationUpdates(LocationManager.GPS_PROVIDER, new LocationRequest.Builder(1000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(), getContext().getMainExecutor(), position);
    }

    private final LocationListener position = l -> { at = l; show(); };
    private final OnNmeaMessageListener lines = (line, time) -> nmea.read(line);
    private final GnssStatus.Callback satellites = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus s) {
            List<Gnss.Signal> all = new ArrayList<>();
            for (int i = 0; i < s.getSatelliteCount(); i++)
                all.add(new Gnss.Signal(s.getConstellationType(i), s.getSvid(i), s.getCn0DbHz(i), s.getElevationDegrees(i), s.getAzimuthDegrees(i),
                        s.hasCarrierFrequencyHz(i) ? s.getCarrierFrequencyHz(i) / 1e6 : 0, s.hasAlmanacData(i), s.hasEphemerisData(i), s.usedInFix(i)));
            all.sort(java.util.Comparator.comparingInt(Gnss.Signal::id).thenComparing(Gnss.Signal::mhz, java.util.Comparator.reverseOrder()));
            signals = all;
            for (Gnss.Signal g : all) if (g.strength() > 0) band(g.system(), g.mhz());
            sky.invalidate();
            table.change();
        }
        @Override public void onStopped() { signals = List.of(); sky.invalidate(); table.change(); }
    };

    private void show() {
        boolean miles = GaugeService.miles(getContext());
        long age = at == null ? Long.MAX_VALUE : SystemClock.elapsedRealtime() - at.getElapsedRealtimeMillis();
        boolean now = age < 5000;
        if (!now) nmea.clear();
        Set<String> seen = new HashSet<>(), heard = new HashSet<>(), taken = new HashSet<>();
        for (Gnss.Signal s : signals) { seen.add(s.name()); if (s.strength() > 0) heard.add(s.name()); if (s.used()) taken.add(s.name()); }
        set(state, !allowed() ? "The app may not use the precise location" : !gps.hasProvider(LocationManager.GPS_PROVIDER) ? "This phone has no GPS receiver" : !gps.isLocationEnabled() ? "Location is off"
                : now ? "Position: " + nmea.kind() : "Searching for satellites");
        set(used, seen.size() + " satellites, " + heard.size() + " heard, " + taken.size() + " used"
                + (GaugeService.demo == null ? "" : ". The map shows a demo or a replay, this page the real position"));
        Location l = at;
        boolean height = l != null && l.hasAltitude();
        double sea = l != null && Build.VERSION.SDK_INT >= 34 && l.hasMslAltitude() ? l.getMslAltitudeMeters() : nmea.seaLevel;
        put("Latitude", l == null ? null : Gnss.coordinate(l.getLatitude(), "N", "S"));
        put("Longitude", l == null ? null : Gnss.coordinate(l.getLongitude(), "E", "W"));
        put("Accuracy", l == null || !l.hasAccuracy() ? null : "\u00b1 " + Gnss.meters(l.getAccuracy(), miles));
        put("Height above the sea", l == null || Double.isNaN(sea) ? null : Gnss.meters(sea, miles));
        put("Height, WGS 84", !height ? null : Gnss.meters(l.getAltitude(), miles));
        put("Accuracy of the height", !height || !l.hasVerticalAccuracy() ? null : "\u00b1 " + Gnss.meters(l.getVerticalAccuracyMeters(), miles));
        put("Speed", l == null || !l.hasSpeed() ? null : Gnss.speed(l.getSpeed(), miles) + (l.hasSpeedAccuracy() ? "  \u00b1 " + Gnss.speed(l.getSpeedAccuracyMetersPerSecond(), miles) : ""));
        put("Direction", l == null || !l.hasBearing() ? null : Gnss.direction(l.getBearing()) + (l.hasBearingAccuracy() ? "  \u00b1 " + Math.round(l.getBearingAccuracyDegrees()) + "\u00b0" : ""));
        put("Time, UTC", l == null ? null : DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(l.getTime())));
        put("Age", l == null ? null : String.format(Locale.US, "%.1f s", age / 1000.0));
        put("First position after", GaugeService.firstFix < 0 ? null : String.format(Locale.US, "%.1f s", GaugeService.firstFix / 1000.0));
        put("PDOP", Double.isNaN(nmea.pdop) ? null : nmea.pdop + "");
        put("HDOP, VDOP", Double.isNaN(nmea.hdop) || Double.isNaN(nmea.vdop) ? null : nmea.hdop + ", " + nmea.vdop);
    }

    private final Map<Integer, Set<String>> bands = new HashMap<>(); // by system: those that the receiver names, and those that it has heard

    private void band(int system, double mhz) {
        String name = Gnss.band(system, mhz);
        if (name.isEmpty() || !bands.computeIfAbsent(system, k -> new java.util.TreeSet<>()).add(name)) return;
        List<String> all = new ArrayList<>();
        for (int s : Gnss.ORDER) if (bands.containsKey(s)) all.add(Gnss.system(s) + " " + String.join(" ", bands.get(s)));
        put("Bands", String.join("\n", all));
    }

    /** This does not change */
    private void showReceiver() {
        GnssCapabilities can = gps.getGnssCapabilities();
        put("Model", gps.getGnssHardwareModelName());
        put("Year", gps.getGnssYearOfHardware() == 0 ? null : gps.getGnssYearOfHardware() + "");
        List<String> gives = new ArrayList<>();
        if (can.hasMeasurements()) gives.add("raw measurements");
        if (can.hasNavigationMessages()) gives.add("messages of the satellites");
        if (can.hasAntennaInfo()) gives.add("data of the antenna");
        if (Build.VERSION.SDK_INT >= 34) {
            if (can.hasAccumulatedDeltaRange() == GnssCapabilities.CAPABILITY_SUPPORTED) gives.add("carrier phase");
            for (GnssSignalType t : can.getGnssSignalTypes()) band(t.getConstellationType(), t.getCarrierFrequencyHz() / 1e6);
        }
        put("Gives apps", gives.isEmpty() ? null : String.join("\n", gives));
    }

    // Parts

    private int dp(double v) { return (int) Math.round(v * getResources().getDisplayMetrics().density); }
    private static void set(TextView v, String text) { if (!text.contentEquals(v.getText())) v.setText(text); }

    private TextView text(LinearLayout to, int size, int color) {
        TextView t = new TextView(getContext());
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(2), 0, dp(2));
        to.addView(t);
        return t;
    }

    private void head(String name) {
        TextView t = text(this, 18, theme.ink);
        t.setPadding(0, dp(12), 0, dp(2));
        t.setText(name);
    }

    private void row(String name) {
        LinearLayout line = new LinearLayout(getContext());
        text(line, 14, theme.soft).setText(name);
        TextView v = text(line, 15, theme.ink);
        v.setGravity(Gravity.END);
        v.setPadding(dp(10), dp(2), 0, dp(2));
        v.setFontFeatureSettings("tnum");
        v.setLayoutParams(new LayoutParams(0, -2, 1));
        values.put(name, v);
        addView(line);
    }

    /** null: the receiver does not say it */
    private void put(String name, String value) { set(values.get(name), value == null || value.isBlank() ? "\u2013" : value); }

    /** The number stands beside the color */
    private int color(double strength) {
        if (strength <= 0) return theme.soft;
        return strength < WEAK ? theme.light ? 0xFFC0302C : 0xFFE0605C : strength < GOOD ? theme.light ? 0xFFA86400 : 0xFFE0982B : theme.light ? 0xFF1B7A45 : 0xFF2FA866;
    }

    private Paint paint(int size) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(dp(size * Math.min(1.15, getResources().getConfiguration().fontScale)));
        p.setFontFeatureSettings("tnum");
        return p;
    }

    /** The sky from below, as on a map: north is up, the horizon is the circle, and the middle is straight above */
    private final class Sky extends View {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), words = paint(11);

        Sky(Context c) {
            super(c);
            setContentDescription("The places of the satellites in the sky");
            words.setTextAlign(Paint.Align.CENTER);
        }

        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(MeasureSpec.getSize(w), Math.min(MeasureSpec.getSize(w), dp(320))); }

        @Override protected void onDraw(Canvas c) {
            float x = getWidth() / 2f, y = getHeight() / 2f, r = y - dp(20);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(1));
            line.setColor(theme.soft);
            for (int up = 0; up < 90; up += 30) { line.setAlpha(up == 0 ? 200 : 90); c.drawCircle(x, y, r * (90 - up) / 90, line); }
            c.drawLine(x - r, y, x + r, y, line);
            c.drawLine(x, y - r, x, y + r, line);
            words.setColor(theme.ink);
            String[] ends = {"N", "E", "S", "W"};
            for (int i = 0; i < 4; i++) c.drawText(ends[i], x + (float) Math.sin(i * Math.PI / 2) * (r + dp(11)), y - (float) Math.cos(i * Math.PI / 2) * (r + dp(11)) + dp(4), words);
            // One mark for a satellite: its strongest signal
            Map<String, Gnss.Signal> best = new HashMap<>();
            Set<String> taken = new HashSet<>();
            for (Gnss.Signal s : signals) {
                if (!s.placed()) continue;
                best.merge(s.name(), s, (a, b) -> a.strength() >= b.strength() ? a : b);
                if (s.used()) taken.add(s.name());
            }
            List<Gnss.Signal> all = new ArrayList<>(best.values());
            all.sort(java.util.Comparator.comparingDouble(Gnss.Signal::strength)); // the strong ones on top
            line.setStrokeWidth(dp(2));
            for (Gnss.Signal s : all) {
                double way = Math.toRadians(s.azimuth()), far = r * (90 - Math.max(0, s.elevation())) / 90;
                float px = x + (float) (Math.sin(way) * far), py = y - (float) (Math.cos(way) * far);
                line.setColor(color(s.strength()));
                line.setStyle(taken.contains(s.name()) ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
                c.drawCircle(px, py, dp(5), line);
                words.setColor(s.strength() > 0 ? theme.ink : theme.soft);
                c.drawText(s.name(), px, py + dp(17), words);
            }
        }
    }

    /** All signals, by system. One view, because 60 lines of 6 texts would be slow to lay out */
    private final class Table extends View {
        private final Paint words = paint(13), bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int step = dp(21);
        private int lines;

        Table(Context c) { super(c); }

        void change() {
            Set<Integer> systems = new HashSet<>();
            for (Gnss.Signal s : signals) systems.add(s.system());
            int now = signals.size() + systems.size();
            if (now != lines) { lines = now; requestLayout(); }
            invalidate();
        }

        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(MeasureSpec.getSize(w), (lines + 1) * step + dp(6)); }

        private void word(Canvas c, String s, double at, int y, Paint.Align align, int color) {
            words.setTextAlign(align);
            words.setColor(color);
            c.drawText(s, (float) (at * getWidth()), y + step * 0.7f, words);
        }

        private void letters(Canvas c, boolean almanac, boolean ephemeris, boolean used, int y, int color) {
            if (almanac) word(c, "A", 0.927, y, Paint.Align.CENTER, color);
            if (ephemeris) word(c, "E", 0.956, y, Paint.Align.CENTER, color);
            if (used) word(c, "U", 0.985, y, Paint.Align.CENTER, color);
        }

        @Override protected void onDraw(Canvas c) {
            int y = 0, soft = theme.soft, ink = theme.ink, w = getWidth();
            word(c, "Band", 0.16, y, Paint.Align.LEFT, soft);
            word(c, "Signal, dB-Hz", 0.62, y, Paint.Align.RIGHT, soft);
            word(c, "Elev.", 0.745, y, Paint.Align.RIGHT, soft);
            word(c, "Azim.", 0.88, y, Paint.Align.RIGHT, soft);
            letters(c, true, true, true, y, soft);
            y += step;
            for (int system : Gnss.ORDER) {
                Set<String> all = new HashSet<>(), taken = new HashSet<>();
                for (Gnss.Signal s : signals) if (s.system() == system) { all.add(s.name()); if (s.used()) taken.add(s.name()); }
                if (all.isEmpty()) continue;
                words.setTypeface(Typeface.DEFAULT_BOLD);
                word(c, Gnss.system(system), 0, y, Paint.Align.LEFT, ink);
                words.setTypeface(Typeface.DEFAULT);
                word(c, taken.size() + " of " + all.size() + " used", 1, y, Paint.Align.RIGHT, soft);
                y += step;
                for (Gnss.Signal s : signals) {
                    if (s.system() != system) continue;
                    word(c, s.name(), 0, y, Paint.Align.LEFT, ink);
                    word(c, s.band(), 0.16, y, Paint.Align.LEFT, ink);
                    bar.setColor(theme.chip);
                    c.drawRoundRect(0.28f * w, y + step * 0.3f, 0.5f * w, y + step * 0.7f, step * 0.2f, step * 0.2f, bar);
                    bar.setColor(color(s.strength()));
                    if (s.strength() > 0) c.drawRoundRect(0.28f * w, y + step * 0.3f, (0.28f + 0.22f * (float) Math.min(1, s.strength() / 50)) * w, y + step * 0.7f, step * 0.2f, step * 0.2f, bar);
                    word(c, s.strength() > 0 ? String.format(Locale.US, "%.1f", s.strength()) : "\u2013", 0.62, y, Paint.Align.RIGHT, ink);
                    word(c, s.placed() ? Math.round(s.elevation()) + "\u00b0" : "\u2013", 0.745, y, Paint.Align.RIGHT, ink);
                    word(c, s.placed() ? Math.round(s.azimuth()) + "\u00b0" : "\u2013", 0.88, y, Paint.Align.RIGHT, ink);
                    letters(c, s.almanac(), s.ephemeris(), s.used(), y, ink);
                    y += step;
                }
            }
        }
    }
}
