package dev.roundgauge.map;

import java.util.List;
import java.util.Locale;

/** A route and where the car is on it. Plain Java, so that it can be tested on the desktop (test/RouteTest.java). */
public final class Route {
    /** A change of direction. from, to: points of the line until the next one. */
    public static final class Step {
        public final int type, from, to; // type: https://valhalla.github.io/valhalla/api/turn-by-turn/api-reference/
        public final double seconds;
        public final String text, street, early, late; // early, late: to say before the turn
        public byte[] lanes = {}; // before this step, from the left (LaneView)
        public String exit = "", toward = ""; // of an exit: its number, "-" without one; the roads and places on its sign
        public Step(int type, int from, int to, double seconds, String text, String street, String early, String late) {
            this.type = type; this.from = from; this.to = to; this.seconds = seconds;
            this.text = text; this.street = street; this.early = early; this.late = late;
        }

        public String stop; // where the driver wants to stop on the way; null: this is no such step

        public boolean arrives() { return type >= 4 && type <= 6; }

        /** The same on another part of a line */
        Step moved(int from, int to, double seconds) {
            Step s = new Step(type, from, to, seconds, text, street, early, late);
            s.lanes = lanes; s.exit = exit; s.toward = toward; s.stop = stop;
            return s;
        }

        /** What to show */
        public String shown() { return stop == null ? text : "Stop: " + stop; }
    }

    static final double OFF_ROUTE_M = 40, ARRIVED_M = 25;
    private static final int OFF_FIXES = 3, TURNED_FIXES = 2, BACK_FIXES = 4;
    private static final double SAME_ROAD_M = 8, SURE = 6, MOST_AT_ONCE = 4, WEAK = 0.7; // for fits()

    public final double[] lat, lon;
    public final List<Step> steps;
    public boolean tolls;
    private final double[] along; // meters from the start to each point

    // Where the car is
    public double done, toStep, left, secondsLeft; // meters; toStep: to the start of the next step
    public double onLat, onLon, onBearing;         // on the line
    public int step;                               // the one that comes next; steps.size(): none
    public boolean arrived, near = true;           // near: the last position was on the line
    private int leg, off, turned, back; // turned, back: positions in a row that go another way, or the opposite one
    public double doubt;                // 0: the car is on a road of the route. From SURE on it is on another one

    public Route(double[] lat, double[] lon, List<Step> steps) {
        this.lat = lat;
        this.lon = lon;
        this.steps = steps;
        along = new double[lat.length];
        for (int i = 1; i < lat.length; i++) along[i] = along[i - 1] + meters(lat[i - 1], lon[i - 1], lat[i], lon[i]);
        curve = curve();
        place(0, 0);
    }

    // What is drawn. In the data the roads meet in sharp corners, also where a road enters a roundabout; cars drive curves
    private static final double SOFT_M = 10, FLAT_M = 0.2; // around a corner; error of the line
    private final double[][] curve; // latitudes, longitudes, and meters from the start on the route itself

    /** The line with round corners: each place is the mean of the route around it, straight parts stay as they are */
    private double[][] curve() {
        java.util.TreeSet<Double> places = new java.util.TreeSet<>(java.util.List.of(0.0, length()));
        for (int i = 1; i + 1 < lat.length; i++) for (double d = -SOFT_M; d <= SOFT_M; d += 1.25) if (along[i] + d > 0 && along[i] + d < length()) places.add(along[i] + d);
        double[][] all = new double[3][places.size()];
        int n = 0;
        for (double m : places) {
            double reach = Math.min(SOFT_M, Math.min(m, length() - m)), sumLat = 0, sumLon = 0, sum = 0; // the ends stay
            for (int k = -7; k <= 7; k++) {
                double[] p = at(m + reach * k / 8);
                int weight = 8 - Math.abs(k);
                sumLat += weight * p[0]; sumLon += weight * p[1]; sum += weight;
            }
            all[0][n] = sumLat / sum; all[1][n] = sumLon / sum; all[2][n++] = m;
        }
        // Without the places that lie on the line between their neighbors
        int kept = 0;
        for (int i = 0; i < n; ) {
            for (double[] a : all) a[kept] = a[i];
            kept++;
            int next = i + 1;
            while (next + 1 < n && next - i < 40 && flat(all, i, next + 1)) next++;
            i = next;
        }
        for (int k = 0; k < 3; k++) all[k] = java.util.Arrays.copyOf(all[k], kept);
        return all;
    }

    private static boolean flat(double[][] c, int from, int to) {
        double ky = 111195, kx = ky * Math.cos(Math.toRadians(c[0][from])), y = (c[0][to] - c[0][from]) * ky, x = (c[1][to] - c[1][from]) * kx, l = Math.hypot(x, y);
        for (int i = from + 1; i < to; i++) {
            double t = (c[2][i] - c[2][from]) / (c[2][to] - c[2][from]);
            double dy = (c[0][i] - c[0][from]) * ky, dx = (c[1][i] - c[1][from]) * kx;
            if ((l < 0.01 ? Math.hypot(dx, dy) : Math.abs(dx * y - dy * x) / l) > FLAT_M || Math.hypot(dx - t * x, dy - t * y) > 1) return false;
        }
        return true;
    }

    double[][] drawn() { return curve; }

    /** Like at(), on the line that is drawn */
    public double[] drawnAt(double meters) {
        double[] m = curve[2];
        meters = Math.max(0, Math.min(length(), meters));
        int i = java.util.Arrays.binarySearch(m, meters);
        i = Math.max(0, Math.min(m.length - 2, i < 0 ? -i - 2 : i));
        double t = m[i + 1] == m[i] ? 0 : (meters - m[i]) / (m[i + 1] - m[i]), a = curve[0][i], b = curve[1][i], dLat = curve[0][i + 1] - a, dLon = curve[1][i + 1] - b;
        double way = Math.toDegrees(Math.atan2(dLon * Math.cos(Math.toRadians(a)), dLat));
        return new double[]{a + t * dLat, b + t * dLon, dLat == 0 && dLon == 0 ? at(meters)[2] : (way + 360) % 360};
    }

    public double length() { return along[along.length - 1]; }
    public double metersAt(int point) { return along[point]; }

    static double meters(double lat1, double lon1, double lat2, double lon2) {
        return Math.hypot((lat2 - lat1) * 111195, (lon2 - lon1) * 111195 * Math.cos(Math.toRadians((lat1 + lat2) / 2)));
    }

    /**
     * Follows the car. Returns false when it has left the route: then ask for a new one. accuracy: of the position, in meters.
     * bearing: the way the car goes, NaN while it is slow. With it a wrong turn shows sooner than by the distance.
     */
    public boolean moved(double carLat, double carLon, double accuracy, double bearing) {
        boolean on = moved(carLat, carLon, accuracy);
        if (elsewhere()) { near = false; return false; }
        if (!near || Double.isNaN(bearing)) { turned = back = 0; return on; }
        double away = angle(bearing, onBearing);
        // Straight on at a corner: the nearest point is the corner, and only the road after it goes another way
        turned = Math.max(away, angle(bearing, at(done + 1)[2])) > 40 && meters(carLat, carLon, onLat, onLon) > 12 + Math.min(accuracy, 40) / 2 ? turned + 1 : 0;
        back = away > 135 ? back + 1 : 0;
        if (turned < TURNED_FIXES && back < BACK_FIXES) return on;
        near = false; // the car is not drawn on the line any more
        return false;
    }

    /**
     * An exit leaves the highway so slowly that the distance shows a missed one only after 10 seconds or more. The roads of the
     * map show it sooner. road: the place on them that fits the last positions of the car best. Beside a fork both roads fit,
     * so the answers add up: how much better the other road fits than the route. A poor position counts less, and a small
     * difference nothing, because the error of the position hardly changes from one second to the next.
     */
    public void fits(double carLat, double carLon, double accuracy, double roadLat, double roadLon) {
        if (nearest(roadLat, roadLon, 0, length())[0] <= SAME_ROAD_M) { doubt = 0; return; }
        double route = nearest(carLat, carLon, 0, length())[0], road = meters(carLat, carLon, roadLat, roadLon), error = 4 + Math.max(3, accuracy);
        doubt = Math.max(0, doubt + Math.min(MOST_AT_ONCE, (route * route - road * road) / (2 * error * error)) - WEAK);
    }

    public boolean elsewhere() { return doubt >= SURE; }

    private static double angle(double a, double b) { return Math.abs((a - b + 540) % 360 - 180); }

    static final double FAR_M = 3000;

    /** The next turn is so far that it says nothing yet: better "Continue on US 101" */
    public boolean far() { return step > 0 && step < steps.size() && toStep > FAR_M; }

    /** The road that the car is on, for far() */
    public String road() { return step > 0 ? steps.get(step - 1).street : ""; }

    public double pace = 1; // how long the driver needs for what should take one second

    /** The time to the goal. What the last minutes were like holds for the next 20 minutes, and half of it after them. */
    public double secondsToGo() {
        double soon = Math.min(secondsLeft, 1200);
        return soon * pace + (secondsLeft - soon) * (1 + pace) / 2;
    }

    /** The street that most of the way goes on, to tell one route from another */
    public String via() {
        java.util.Map<String, Double> all = new java.util.HashMap<>();
        for (Step s : steps) if (!s.street.isEmpty()) all.merge(s.street, along[s.to] - along[s.from], Double::sum);
        return all.isEmpty() ? "" : java.util.Collections.max(all.entrySet(), java.util.Map.Entry.comparingByValue()).getKey();
    }

    public double seconds() { double all = 0; for (Step s : steps) all += s.seconds; return all; }

    public boolean moved(double carLat, double carLon, double accuracy) {
        // Look back a little and ahead 500 m first, so that a route that crosses itself does not jump; then everywhere.
        double[] best = nearest(carLat, carLon, Math.max(0, done - 50), done + 500);
        final double most = OFF_ROUTE_M + Math.min(accuracy, 40);
        if (best[0] > most) {
            double[] all = nearest(carLat, carLon, 0, length());
            if (all[0] < most / 2) best = all;
        }
        near = best[0] <= most;
        if (!near) return ++off < OFF_FIXES;
        off = 0;
        place((int) best[1], best[2]);
        return true;
    }

    /** Distance, leg, and part of the leg. */
    private double[] nearest(double carLat, double carLon, double from, double to) {
        double[] best = {1e9, leg, 0};
        final double kx = 111195 * Math.cos(Math.toRadians(carLat)), ky = 111195;
        for (int i = 0; i + 1 < lat.length && along[i] <= to; i++) {
            if (along[i + 1] < from) continue;
            double ax = (lon[i] - carLon) * kx, ay = (lat[i] - carLat) * ky, dx = (lon[i + 1] - lon[i]) * kx, dy = (lat[i + 1] - lat[i]) * ky;
            double l = dx * dx + dy * dy, t = l == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / l));
            double d = Math.hypot(ax + t * dx, ay + t * dy);
            if (d < best[0]) best = new double[]{d, i, t};
        }
        return best;
    }

    private void place(int i, double t) {
        leg = i;
        done = along[i] + t * (along[i + 1] - along[i]);
        onLat = lat[i] + t * (lat[i + 1] - lat[i]);
        onLon = lon[i] + t * (lon[i + 1] - lon[i]);
        onBearing = bearing(i);
        left = length() - done;
        arrived = left < ARRIVED_M;
        step = 0;
        while (step < steps.size() && along[steps.get(step).from] <= done) step++;
        toStep = step < steps.size() ? along[steps.get(step).from] - done : 0;
        secondsLeft = 0;
        for (int k = step; k < steps.size(); k++) secondsLeft += steps.get(k).seconds;
        if (step > 0) {
            Step now = steps.get(step - 1);
            double all = along[now.to] - along[now.from];
            if (all > 0) secondsLeft += now.seconds * Math.max(0, along[now.to] - done) / all;
        }
    }

    /** Latitude, longitude and bearing some meters after the start. */
    public double[] at(double meters) {
        int i = java.util.Arrays.binarySearch(along, Math.max(0, Math.min(length(), meters)));
        i = Math.max(0, Math.min(along.length - 2, i < 0 ? -i - 2 : i));
        while (i + 2 < along.length && along[i + 1] == along[i]) i++;
        double l = along[i + 1] - along[i], t = l == 0 ? 0 : Math.max(0, Math.min(1, (meters - along[i]) / l));
        return new double[]{lat[i] + t * (lat[i + 1] - lat[i]), lon[i] + t * (lon[i + 1] - lon[i]), bearing(i)};
    }

    /**
     * The line between two places, in meters from the start, for the gauge (MAP_ROUTE in its main/map.h): x, y of the
     * first point (i32, 1/4096 of a z14 tile), then zigzag varint steps. It ends sooner when it would be longer than most bytes.
     */
    public byte[] piece(double from, double to, int most) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        from = Math.max(0, from);
        to = Math.min(length(), to);
        double[] first = drawnAt(from), last = drawnAt(to), lat = curve[0], lon = curve[1], along = curve[2];
        int x = unitX(first[1]), y = unitY(first[0]);
        for (int v : new int[]{x, y}) for (int i = 0; i < 4; i++) out.write(v >> 8 * i);
        for (int i = 0; i <= lat.length; i++) {
            boolean end = i == lat.length || along[i] >= to;
            if (!end && along[i] <= from) continue;
            int nx = unitX(end ? last[1] : lon[i]), ny = unitY(end ? last[0] : lat[i]);
            if (Math.abs(nx - x) + Math.abs(ny - y) >= 4 || end) { // 2 m
                byte[] step = new byte[10];
                int n = varint(step, varint(step, 0, nx - x), ny - y);
                if (out.size() + n > most) break;
                out.write(step, 0, n);
                x = nx;
                y = ny;
            }
            if (end) break;
        }
        return out.toByteArray();
    }

    private static int varint(byte[] to, int at, int v) {
        for (v = v << 1 ^ v >> 31; (v & ~127) != 0; v >>>= 7) to[at++] = (byte) (v & 127 | 128);
        to[at++] = (byte) v;
        return at;
    }

    private static int unitX(double lon) { return (int) Math.round((lon + 180) / 360 * (1 << 26)); }
    private static int unitY(double lat) {
        double s = Math.toRadians(lat);
        return (int) Math.round((1 - Math.log(Math.tan(s) + 1 / Math.cos(s)) / Math.PI) / 2 * (1 << 26));
    }

    private double bearing(int i) {
        return (Math.toDegrees(Math.atan2((lon[i + 1] - lon[i]) * Math.cos(Math.toRadians(lat[i])), lat[i + 1] - lat[i])) + 360) % 360;
    }

    /** Names the arrivals on the way */
    public void name(List<String> stops) {
        int k = 0;
        for (Step s : steps.subList(0, steps.size() - 1)) if (s.arrives() && k < stops.size()) s.stop = stops.get(k++);
    }

    /** How many stops are still to come */
    public int stopsLeft() {
        int n = 0;
        for (int i = step; i < steps.size(); i++) if (steps.get(i).stop != null && metersAt(steps.get(i).from) > done + ARRIVED_M) n++;
        return n;
    }

    /** Where a new stop makes the shortest way, as the crow flies: the number of stops before it. Each place is a latitude and a longitude; from null: not known */
    public static int position(double[] p, double[] from, List<double[]> stops, double[] to) {
        List<double[]> all = new java.util.ArrayList<>(stops);
        all.add(0, from != null ? from : stops.isEmpty() ? to : stops.get(0));
        all.add(to);
        int best = 0;
        double least = Double.MAX_VALUE;
        for (int i = 0; i + 1 < all.size(); i++) {
            double[] a = all.get(i), b = all.get(i + 1);
            double more = meters(a[0], a[1], p[0], p[1]) + meters(p[0], p[1], b[0], b[1]) - meters(a[0], a[1], b[0], b[1]);
            if (more < least) { least = more; best = i; }
        }
        return best;
    }

    /** What to show and say next. The last step is the arrival. */
    public Step next() { return step < steps.size() ? steps.get(step) : steps.get(steps.size() - 1); }

    /** Rounded as on road signs. */
    public static String distance(double m, boolean miles) {
        if (miles) {
            double mi = m / 1609.344;
            if (mi < 0.19) return Math.max(0, Math.round(m / 0.3048 / 50) * 50) + " ft";
            return String.format(Locale.US, mi < 10 ? "%.1f mi" : "%.0f mi", mi);
        }
        if (m < 1000) return Math.max(0, m < 100 ? Math.round(m / 10) * 10 : Math.round(m / 50) * 50) + " m";
        return String.format(Locale.US, m < 10000 ? "%.1f km" : "%.0f km", m / 1000);
    }

    /** The route of the demo of the gauge, from its file: latitude, longitude, m/s, and at a turn its way and the street that follows */
    public static Route read(Iterable<String> lines, String goal) {
        java.util.List<double[]> at = new java.util.ArrayList<>();
        java.util.List<String[]> turns = new java.util.ArrayList<>(); // point, way, street
        for (String l : lines) {
            if (l.isEmpty() || l.charAt(0) == '#') continue;
            String[] c = l.split(" ", 5);
            if (c.length == 5) turns.add(new String[]{"" + at.size(), c[3], c[4]});
            at.add(new double[]{Double.parseDouble(c[0]), Double.parseDouble(c[1])});
        }
        double[] lat = at.stream().mapToDouble(p -> p[0]).toArray(), lon = at.stream().mapToDouble(p -> p[1]).toArray();
        turns.add(new String[]{"" + (at.size() - 1), "", goal});
        java.util.List<Step> steps = new java.util.ArrayList<>();
        for (int i = 0; i < turns.size(); i++) {
            String way = turns.get(i)[1], street = turns.get(i)[2];
            int from = Integer.parseInt(turns.get(i)[0]), to = i + 1 < turns.size() ? Integer.parseInt(turns.get(i + 1)[0]) : from;
            double meters = 0;
            for (int k = from; k < to; k++) meters += meters(lat[k], lon[k], lat[k + 1], lon[k + 1]);
            boolean end = way.isEmpty();
            String text = end ? "Arrive at " + street : (way.equals("L") ? "Turn left onto " : way.equals("R") ? "Turn right onto " : "Drive on ") + street;
            steps.add(new Step(end ? 4 : way.equals("L") ? 15 : way.equals("R") ? 10 : 1, from, to, meters / 20, text, end ? "" : street, text, end ? "You have arrived at " + street : text));
        }
        return new Route(lat, lon, steps);
    }

    /** Six decimals, latitude first (the coding of Valhalla). */
    static double[][] line(String s) {
        double[] lat = new double[s.length() / 2 + 1], lon = new double[s.length() / 2 + 1];
        int n = 0;
        long[] v = new long[2];
        for (int i = 0; i < s.length(); n++) {
            for (int k = 0; k < 2; k++) {
                long bits = 0;
                int shift = 0, c;
                do { c = s.charAt(i++) - 63; bits |= (long) (c & 31) << shift; shift += 5; } while (c >= 32);
                v[k] += (bits & 1) == 1 ? ~(bits >> 1) : bits >> 1;
            }
            lat[n] = v[0] / 1e6;
            lon[n] = v[1] / 1e6;
        }
        return new double[][]{java.util.Arrays.copyOf(lat, n), java.util.Arrays.copyOf(lon, n)};
    }
}
