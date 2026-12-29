package dev.roundgauge.map;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The route server takes at most 1500 km from start to goal, as the crow flies. A longer way goes in parts: OSRM, a second server
 * of FOSSGIS, gives the line of the whole way, and the parts meet on it, away from the junctions. Plain Java, for test/RouteTest.java
 */
public final class LongWay {
    static final double MOST = 1_400_000, PART = 1_300_000; // meters

    /** bearing, arriving: the way ahead at the start and at the end; NaN: any */
    public static final class Part {
        public final double fromLat, fromLon, bearing, toLat, toLon, arriving;
        Part(double fromLat, double fromLon, double bearing, double toLat, double toLon, double arriving) {
            this.fromLat = fromLat; this.fromLon = fromLon; this.bearing = bearing; this.toLat = toLat; this.toLon = toLon; this.arriving = arriving;
        }
    }

    private LongWay() { }

    static String address(double fromLat, double fromLon, double toLat, double toLon) {
        return String.format(Locale.US, "https://routing.openstreetmap.de/routed-car/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=polyline6", fromLon, fromLat, toLon, toLat);
    }

    /** line: latitudes and longitudes of the whole way */
    public static List<Part> parts(double fromLat, double fromLon, double bearing, double toLat, double toLon, double[][] line) {
        List<Part> all = new ArrayList<>();
        double[] lat = line[0], lon = line[1];
        double a = fromLat, o = fromLon, way = bearing;
        int i = 0;
        while (Route.meters(a, o, toLat, toLon) > MOST) {
            int far = i;
            while (far < lat.length && Route.meters(a, o, lat[far], lon[far]) <= PART) far++;
            if (far == lat.length) break;
            // The longest straight piece of the last 50 km: no ramp is near its middle
            int k = -1;
            double most = -1;
            for (int n = i; n < far; n++) {
                double l = Route.meters(lat[n], lon[n], lat[n + 1], lon[n + 1]);
                if (Route.meters(a, o, lat[n], lon[n]) > PART - 50_000 && l > most) { most = l; k = n; }
            }
            if (k < 0) break;
            double ahead = (Math.toDegrees(Math.atan2((lon[k + 1] - lon[k]) * Math.cos(Math.toRadians(lat[k])), lat[k + 1] - lat[k])) + 360) % 360;
            double midLat = (lat[k] + lat[k + 1]) / 2, midLon = (lon[k] + lon[k + 1]) / 2;
            all.add(new Part(a, o, way, midLat, midLon, ahead)); // on the right side of the highway
            a = midLat;
            o = midLon;
            way = ahead;
            i = k + 1;
        }
        all.add(new Part(a, o, way, toLat, toLon, Double.NaN));
        return all;
    }

    /** One route. ends: the parts meet in the middle of a road, so the arrivals between them go, and the last step before goes on. Else they are the ways from stop to stop. */
    public static Route joined(List<Route> parts, boolean ends) {
        int n = 1;
        for (Route r : parts) n += r.lat.length - 1;
        double[] lat = new double[n], lon = new double[n];
        List<Route.Step> steps = new ArrayList<>();
        int base = 0;
        boolean tolls = false;
        for (Route r : parts) {
            System.arraycopy(r.lat, 0, lat, base, r.lat.length);
            System.arraycopy(r.lon, 0, lon, base, r.lon.length);
            tolls |= r.tolls;
            int first = 0;
            if (ends && base > 0) {
                if (steps.size() > 1) steps.remove(steps.size() - 1);
                Route.Step last = steps.remove(steps.size() - 1), next = r.steps.get(0);
                steps.add(last.moved(last.from, base + next.to, last.seconds + next.seconds));
                first = 1;
            }
            for (Route.Step s : r.steps.subList(first, r.steps.size())) steps.add(s.moved(base + s.from, base + s.to, s.seconds));
            base += r.lat.length - 1;
        }
        Route all = new Route(lat, lon, steps);
        all.tolls = tolls;
        return all;
    }
}
