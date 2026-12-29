package dev.roundgauge.map;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Records the drives on the phone: one row a second with the position, and with the data of the car when the gauge sends them. */
final class Drives {
    /** The channels of the gauge (channel_t in its main/gauge.h), then the G forces */
    static final String[] CAR = {"speed_kmh", "rpm", "boost_kpa", "coolant_c", "volts", "gear", "fuel_pct", "intake_c", "timing_deg", "throttle_pct",
            "airflow_gs", "trans_c", "tire_fl_kpa", "tire_fr_kpa", "tire_rl_kpa", "tire_rr_kpa", "g_right", "g_forward"};
    static final int SPEED = 0, RPM = 1, VOLTS = 4, FUEL = 6;
    private static final int KEEP = 200, REST_MS = 300000;
    private static final double LEAST_M = 300;

    private final File folder;
    private Writer out;
    private File file;
    private long movedAt, savedAt;
    private double lat, lon, meters;

    Drives(Context c) { folder = folder(c); }

    static File folder(Context c) { return new File(c.getExternalFilesDir(null), "drives"); }

    /** Called with each real position. car: null without the gauge */
    void add(long ms, double newLat, double newLon, double speed, double bearing, int limit, float[] car) throws IOException {
        if (speed > 3) movedAt = ms;
        if (out == null) {
            if (speed <= 3) return;
            folder.mkdirs();
            file = new File(folder, LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.US)) + ".csv");
            out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8));
            out.write("time_ms,latitude,longitude,gps_m_s,bearing,limit_kmh," + String.join(",", CAR) + "\n");
            meters = 0;
            lat = newLat;
            lon = newLon;
        } else if (ms - movedAt > REST_MS) { close(); return; }
        meters += Route.meters(lat, lon, newLat, newLon);
        lat = newLat;
        lon = newLon;
        StringBuilder s = new StringBuilder(String.format(Locale.US, "%d,%.6f,%.6f,%.1f,%.0f,%s", ms, lat, lon, speed, bearing, limit > 0 ? "" + limit : ""));
        for (int i = 0; i < CAR.length; i++) {
            s.append(',');
            if (car != null && !Float.isNaN(car[i])) s.append(String.format(Locale.US, i >= 16 || i == VOLTS ? "%.2f" : i == RPM ? "%.0f" : "%.1f", car[i]));
        }
        out.write(s.append('\n').toString());
        if (ms - savedAt > 10000) { out.flush(); savedAt = ms; }
    }

    void close() throws IOException {
        if (out == null) return;
        try { out.close(); } finally { out = null; }
        if (meters < LEAST_M) file.delete();
        List<File> all = all(folder);
        for (int i = KEEP; i < all.size(); i++) all.get(i).delete();
    }

    /** The newest first */
    static List<File> all(File folder) {
        File[] f = folder.listFiles((d, n) -> n.matches("\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d\\.csv"));
        List<File> all = new ArrayList<>(f == null ? List.of() : List.of(f));
        all.sort(Comparator.comparing(File::getName).reversed());
        return all;
    }

    /** GPX 1.1 (https://www.topografix.com/gpx.asp), which other apps read. A gap of more than a minute starts a new piece */
    static String gpx(File f) throws IOException {
        StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"Round Gauge\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n<trk>\n<name>")
                .append(f.getName().replaceFirst("\\.csv$", "")).append("</name>\n<trkseg>\n");
        long last = 0;
        for (String l : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
            String[] c = l.split(",", -1);
            if (c.length != 6 + CAR.length || !c[0].matches("\\d+")) continue; // the head, or a row that was cut
            long ms = Long.parseLong(c[0]);
            if (last > 0 && ms - last > 60000) out.append("</trkseg>\n<trkseg>\n");
            last = ms;
            out.append("<trkpt lat=\"").append(c[1]).append("\" lon=\"").append(c[2]).append("\"><time>").append(java.time.Instant.ofEpochSecond(ms / 1000)).append("</time></trkpt>\n");
        }
        return out.append("</trkseg>\n</trk>\n</gpx>\n").toString();
    }

    static final class Summary {
        double meters, seconds, topSpeed, topRpm;             // topSpeed: m/s
        final List<double[]> points = new ArrayList<>();      // latitude, longitude, m/s, without the stops
    }

    static Summary read(File f) throws IOException {
        Summary s = new Summary();
        double[] last = null;
        long first = -1;
        for (String l : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
            String[] c = l.split(",", -1);
            if (c.length != 6 + CAR.length || !c[0].matches("\\d+")) continue; // the head, or a row that was cut
            double[] p = {Double.parseDouble(c[1]), Double.parseDouble(c[2]), Double.parseDouble(c[3])};
            long ms = Long.parseLong(c[0]);
            if (first < 0) first = ms;
            s.seconds = (ms - first) / 1000.0;
            s.topSpeed = Math.max(s.topSpeed, p[2]);
            if (!c[6 + RPM].isEmpty()) s.topRpm = Math.max(s.topRpm, Double.parseDouble(c[6 + RPM]));
            double way = last == null ? 99 : Route.meters(last[0], last[1], p[0], p[1]);
            if (way < 3) continue;
            if (last != null) s.meters += way;
            p[2] = Math.max(2, p[2]);
            s.points.add(last = p);
        }
        return s;
    }
}
