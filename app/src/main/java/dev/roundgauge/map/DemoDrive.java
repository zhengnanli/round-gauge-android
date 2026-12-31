package dev.roundgauge.map;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Drives a route from the assets, or the one on the screen, to see the map without driving. tools/demo_drive.py does the first. */
final class DemoDrive {
    private final List<double[]> at = new ArrayList<>(); // latitude, longitude, m/s
    private final boolean again; // start over at the end
    double latitude, longitude, bearing, speed;

    DemoDrive(InputStream route) throws IOException {
        again = true;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(route, StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                if (l.isEmpty() || l.charAt(0) == '#') continue;
                String[] c = l.split(" ", 4);
                at.add(new double[]{Double.parseDouble(c[0]), Double.parseDouble(c[1]), Double.parseDouble(c[2])});
            }
        }
    }

    /** speed: m/s, 0: as fast as a car drives there */
    DemoDrive(Route route, double speed) {
        again = false;
        for (Route.Step s : route.steps) {
            double v = speed > 0 ? speed : Math.max(5, Math.min(30, (route.metersAt(s.to) - route.metersAt(s.from)) / Math.max(1, s.seconds)));
            for (int i = s.from; i < s.to; i++) if (route.metersAt(i + 1) > route.metersAt(i)) at.add(new double[]{route.lat[i], route.lon[i], v});
        }
        at.add(new double[]{route.lat[route.lat.length - 1], route.lon[route.lon.length - 1], 5});
    }

    /** A drive that was recorded: latitude, longitude, m/s */
    DemoDrive(List<double[]> points) throws IOException {
        if (points.size() < 2) throw new IOException("This drive is too short");
        again = false;
        at.addAll(points);
    }

    private double[] flat(int i) {
        double[] a = at.get(i), b = at.get(i + 1);
        return new double[]{(b[1] - a[1]) * Math.cos(Math.toRadians(a[0])) * 111320, (b[0] - a[0]) * 111320};
    }

    /** Of the whole drive */
    double seconds() {
        double total = 0;
        for (int i = 0; i + 1 < at.size(); i++) total += length(i) / at.get(i)[2];
        return total;
    }

    private double length(int i) { return Math.hypot(flat(i)[0], flat(i)[1]); }

    /** Where the car is after some seconds. */
    void at(double seconds) {
        final int legs = at.size() - 1;
        final double total = seconds();
        seconds = again ? seconds % total : Math.min(seconds, total);
        int leg = 0;
        for (double s; leg + 1 < legs && seconds > (s = length(leg) / at.get(leg)[2]); leg++) seconds -= s;
        double[] from = at.get(leg), to = at.get(leg + 1), way = flat(leg);
        speed = from[2];
        double t = Math.min(1, seconds * speed / length(leg));
        latitude = from[0] + t * (to[0] - from[0]);
        longitude = from[1] + t * (to[1] - from[1]);
        bearing = (Math.toDegrees(Math.atan2(way[0], way[1])) + 360) % 360;
    }
}
