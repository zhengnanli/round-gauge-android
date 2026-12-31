import dev.roundgauge.map.LongWay;
import dev.roundgauge.map.Route;
import java.util.List;

/** Checks how a route is followed. tools/test.sh runs it. */
public class RouteTest {
    private static void check(boolean ok, String what) {
        if (ok) return;
        System.out.println("failed: " + what);
        System.exit(1);
    }
    private static boolean near(double a, double b, double by) { return Math.abs(a - b) <= by; }

    /** Reads a piece as the gauge does: the number of points, or -1 when an end is more than 1 m off */
    private static int piece(byte[] b, double lat0, double lon0, double lat1, double lon1) {
        java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int x = in.getInt(), y = in.getInt(), n = 1;
        boolean ok = beside(x, y, lat0, lon0);
        for (; in.hasRemaining(); n++) { x += step(in); y += step(in); }
        return ok && beside(x, y, lat1, lon1) ? n : -1;
    }
    private static int step(java.nio.ByteBuffer in) {
        int v = 0, c, shift = 0;
        do { c = in.get(); v |= (c & 127) << shift; shift += 7; } while (c < 0);
        return v >>> 1 ^ -(v & 1);
    }
    private static boolean beside(int x, int y, double lat, double lon) {
        double w = 1 << 26, la = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y / w)))), lo = x / w * 360 - 180;
        return near(la, lat, 1 / 111195.0) && near(lo, lon, 1.2 / 111195.0);
    }

    public static void main(String[] args) throws Exception {
        // The demo of the gauge: the same places as in its main/demo.c, and all turns
        Route demo = Route.read(java.nio.file.Files.readAllLines(java.nio.file.Path.of("app/src/main/assets/san_francisco.txt")), "The Marina");
        check(near(demo.length(), 3405, 10) && demo.steps.size() == 6, "demo route");
        java.util.List<String> told = new java.util.ArrayList<>();
        for (int part = 0; part <= 65535; part += 300) {
            double[] p = demo.at(part / 65535.0 * demo.length());
            check(demo.moved(p[0], p[1], 0, Double.NaN) && near(demo.done, part / 65535.0 * demo.length(), 1), "demo at " + part);
            if (!demo.arrived && (told.isEmpty() || !told.get(told.size() - 1).equals(demo.next().text))) told.add(demo.next().text);
        }
        check(demo.arrived && told.equals(List.of("Turn right onto Divisadero Street", "Turn right onto Marina Boulevard", "Turn right onto Laguna Street", "Turn right onto US 101 North", "Arrive at The Marina")), "demo turns " + told);

        // 1 km north, then 1 km east, then back west on the same street for 500 m
        final double k = 1 / 111195.0, e = k / Math.cos(Math.toRadians(33));
        double[] lat = {33, 33 + 1000 * k, 33 + 1000 * k, 33 + 1000 * k}, lon = {-87, -87, -87 + 1000 * e, -87 + 500 * e};
        Route r = new Route(lat, lon, List.of(new Route.Step(1, 0, 1, 100, "Drive north.", "A", "", ""), new Route.Step(10, 1, 2, 60, "Turn right.", "B", "", ""),
                new Route.Step(13, 2, 3, 30, "Make a U-turn.", "B", "", ""), new Route.Step(4, 3, 3, 0, "You have arrived.", "", "", "")));
        check(near(r.length(), 2500, 3) && r.next().type == 10 && near(r.toStep, 1000, 2) && near(r.secondsLeft, 190, 1), "start");
        check(r.moved(33 + 400 * k, -87 + 8 * e, 5) && near(r.done, 400, 2) && near(r.toStep, 600, 2) && near(r.secondsLeft, 150, 1), "beside the road");
        check(near(r.onLon, -87, 1e-7) && near(r.onBearing, 0, 0.1), "on the line");
        double[] p = r.at(1300);
        check(near(p[1], -87 + 300 * e, 1e-5) && near(p[2], 90, 0.1), "a point ahead");
        check(r.moved(33 + 900 * k, -87, 5) && r.moved(33 + 1000 * k, -87 + 450 * e, 5) && near(r.done, 1450, 3) && r.next().type == 13, "first time on the street");
        check(r.moved(33 + 1000 * k, -87 + 990 * e, 5) && r.moved(33 + 1000 * k, -87 + 900 * e, 5), "the U-turn");
        check(r.moved(33 + 700 * k, -87 + 600 * e, 5) && !r.near && r.moved(33 + 690 * k, -87 + 600 * e, 5) && !r.moved(33 + 680 * k, -87 + 600 * e, 5), "off the route after three positions");
        check(new Route(lat, lon, r.steps).moved(33 + 60 * k, -87 - 50 * e, 30), "a poor position is not off the route");
        Route f = new Route(lat, lon, r.steps);
        for (int d = 0; d <= 2000; d += 20) check(f.moved(d < 1000 ? 33 + d * k : lat[1], d < 1000 ? -87 : -87 + (d - 1000) * e, 5) && !f.arrived, "drive " + d);
        for (int d = 20; d <= 490; d += 20) check(f.moved(lat[1], lon[2] - d * e, 5), "back " + d);
        check(f.arrived && f.left < 25, "arrival");
        int points = piece(r.piece(500, 1300, 500), 33 + 500 * k, -87, 33 + 1000 * k, -87 + 300 * e); // the corner is round
        check(points > 4 && points < 14, "a piece of the line: " + points + " points");
        check(piece(r.piece(100, 900, 500), 33 + 100 * k, -87, 33 + 900 * k, -87) == 2, "a straight piece");
        check(piece(r.piece(-500, 9000, 500), 33, -87, 33 + 1000 * k, -87 + 500 * e) > 4, "all of the line");
        double[] many = new double[3000], same = new double[3000];
        for (int i = 0; i < 3000; i++) { many[i] = 33 + 30 * i * k; same[i] = -87 + (i % 2) * 20 * e; } // a zigzag: each corner counts
        int bytes = new Route(many, same, List.of()).piece(0, 9000, 500).length;
        check(bytes > 490 && bytes <= 500, "a long piece has " + bytes + " bytes");
        // A wrong turn: straight on at the corner, 10 m a second. The way of the car tells it sooner than the distance
        Route wrong = new Route(lat, lon, r.steps);
        for (int d = 0; d <= 1000; d += 10) check(wrong.moved(33 + d * k, -87 + 3 * e, 5, 0), "straight road " + d);
        int noticed = 0;
        for (int d = 1010; noticed == 0; d += 10) if (!wrong.moved(33 + d * k, -87, 5, 0)) noticed = d - 1000;
        check(noticed >= 20 && noticed <= 40 && !wrong.near, "noticed after " + noticed + " m");
        // The right turn, on a wide curve
        Route good = new Route(lat, lon, r.steps);
        double[][] curve = {{980, 0, 5}, {990, 3, 25}, {995, 10, 60}, {997, 20, 80}, {999, 30, 90}, {1000, 45, 90}};
        good.moved(33 + 900 * k, -87, 5, 0);
        for (double[] c : curve) check(good.moved(33 + c[0] * k, -87 + c[1] * e, 5, c[2]) && good.near, "the curve");
        // The opposite way on the same road
        Route back = new Route(lat, lon, r.steps);
        back.moved(33 + 600 * k, -87, 5, 0);
        int fixes = 0;
        for (int d = 590; d > 400 && back.moved(33 + d * k, -87, 5, 180); d -= 10) fixes++;
        check(fixes == 3, "the opposite way: " + fixes);
        // A missed exit: the route leaves the highway to the right, 1 m on 10 m. The car goes straight on, 30 m a second
        double[] exitLat = {33, 33 + 1000 * k, 33 + 3000 * k}, exitLon = {-87, -87, -87 + 200 * e};
        int[] seconds = new int[3];
        for (int way = 0; way < 3; way++) { // by the distance, by the roads, by the roads with a poor position
            Route exit = new Route(exitLat, exitLon, r.steps);
            double accuracy = way == 2 ? 15 : 4;
            for (int d = 100; seconds[way] == 0; d += 30) {
                boolean on = exit.moved(33 + d * k, -87 - 3 * e, accuracy, 0);
                if (way > 0) exit.fits(33 + d * k, -87 - 3 * e, accuracy, 33 + d * k, -87);
                if (d <= 1000) check(on && exit.doubt == 0, "before the exit " + d);
                else if (!on || exit.elsewhere()) seconds[way] = (d - 1000) / 30;
            }
        }
        check(seconds[0] >= 14 && seconds[1] <= 7 && seconds[2] > seconds[1] && seconds[2] <= seconds[0], "a missed exit: " + java.util.Arrays.toString(seconds) + " s");
        // Another road 12 m beside the route, which fits a little better at times, says nothing. Later the car is clearly on it, then back
        Route beside = new Route(lat, lon, r.steps);
        for (int d = 0; d < 600; d += 20) { beside.moved(33 + d * k, -87 + 7 * e, 5, 0); beside.fits(33 + d * k, -87 + 7 * e, 5, 33 + d * k, -87 + 12 * e); }
        check(!beside.elsewhere() && beside.near, "a road beside the route");
        for (int i = 0; i < 3; i++) beside.fits(33 + 600 * k, -87 + 30 * e, 5, 33 + 600 * k, -87 + 31 * e);
        check(beside.elsewhere() && !beside.moved(33 + 610 * k, -87 + 30 * e, 5, 0) && !beside.near, "on the other road");
        beside.fits(33 + 620 * k, -87 + 2 * e, 5, 33 + 620 * k, -87);
        check(!beside.elsewhere() && beside.moved(33 + 620 * k, -87 + 2 * e, 5, 0) && beside.near, "back on the route");
        check(r.via().equals("B") && near(r.seconds(), 190, 1), "the main street");
        // The time to the goal follows the pace of the driver, less so for what is far
        Route slow = new Route(lat, lon, r.steps);
        double free = slow.secondsToGo();
        check(near(free, slow.secondsLeft, 0.01), "free road");
        slow.pace = 2;
        check(near(slow.secondsToGo(), 2 * free, 0.01), "slow road");
        slow.secondsLeft = 3600;
        check(near(slow.secondsToGo(), 2400 + 3600, 0.01), "a long way");
        String[][] texts = {{"30", "100 ft"}, {"290", "950 ft"}, {"805", "0.5 mi"}, {"32187", "20 mi"}};
        for (String[] t : texts) check(Route.distance(Double.parseDouble(t[0]), true).equals(t[1]), t[0] + " m is " + Route.distance(Double.parseDouble(t[0]), true));
        check(Route.distance(44, false).equals("40 m") && Route.distance(420, false).equals("400 m") && Route.distance(1540, false).equals("1.5 km"), "kilometers");
        // The drawn line: a roundabout of 12 m that a road enters and leaves at a right angle
        double[][] ring = new double[13][];
        ring[0] = new double[]{-200, 0};
        for (int i = 0; i <= 10; i++) ring[i + 1] = new double[]{-12 * Math.cos(Math.PI * i / 10), 12 * Math.sin(Math.PI * i / 10)};
        ring[12] = new double[]{200, 0};
        double[] a = new double[13], o = new double[13];
        for (int i = 0; i < 13; i++) { a[i] = 33 + ring[i][0] * k; o[i] = -87 + ring[i][1] * e; }
        Route round = new Route(a, o, r.steps);
        double most = 0, bend = 0, sharp = 0;
        for (double d = 0; d < round.length(); d++) {
            double[] c = round.drawnAt(d), q = round.at(d), z = round.drawnAt(d + 2), w = round.at(d + 2);
            most = Math.max(most, apart(c, q));
            bend = Math.max(bend, Math.abs((z[2] - c[2] + 540) % 360 - 180));
            sharp = Math.max(sharp, Math.abs((w[2] - q[2] + 540) % 360 - 180));
        }
        double[] start = round.drawnAt(0), goal = round.drawnAt(1e9);
        check(most < 3.5 && bend < 35 && sharp > 70, "round corners: " + most + " m beside the road, " + bend + " degrees in 2 m, before " + sharp);
        check(apart(start, new double[]{a[0], o[0]}) < 0.01 && apart(goal, new double[]{a[12], o[12]}) < 0.01, "the ends stay");
        check(round.piece(0, 1e9, 500).length < 100, "few points: " + round.piece(0, 1e9, 500).length + " bytes");
        // Two ways from stop to stop
        Route one = new Route(new double[]{37, 37.01, 37.02}, new double[]{-122, -122, -122}, List.of(new Route.Step(1, 0, 2, 60, "Go", "First", "", ""), new Route.Step(4, 2, 2, 0, "You have arrived.", "", "", ""))),
                two = new Route(new double[]{37.02, 37.02}, new double[]{-122, -121.99}, List.of(new Route.Step(1, 0, 1, 60, "Go", "Second", "", ""), new Route.Step(4, 1, 1, 0, "You have arrived.", "", "", "")));
        Route trip = LongWay.joined(List.of(one, two), false);
        trip.name(List.of("Shop"));
        check(trip.lat.length == 4 && trip.steps.size() == 4 && trip.steps.get(2).from == 2 && trip.steps.get(3).from == 3 && near(trip.seconds(), 120, 0.1) && trip.stopsLeft() == 1, "a trip with a stop");
        check(trip.moved(37.01, -122, 5) && trip.stopsLeft() == 1 && trip.next().shown().equals("Stop: Shop"), "before the stop");
        check(trip.moved(37.0199, -122, 5) && trip.stopsLeft() == 0 && !trip.arrived, "at the stop");
        check(trip.moved(37.02, -121.99, 5) && trip.arrived, "the goal after it");
        List<double[]> stops = List.of(new double[]{0, 1}, new double[]{0, 5});
        int[] at = java.util.stream.DoubleStream.of(0.5, 3, 7).mapToInt(v -> Route.position(new double[]{0.01, v}, new double[]{0, 0}, stops, new double[]{0, 10})).toArray();
        check(java.util.Arrays.equals(at, new int[]{0, 1, 2}) && Route.position(new double[]{0, 3}, null, List.of(), new double[]{0, 10}) == 0, "where a stop goes " + java.util.Arrays.toString(at));
        Route whole = LongWay.joined(List.of(one, two), true); // parts of a long way
        check(whole.steps.size() == 2 && whole.steps.get(0).to == 3 && near(whole.seconds(), 120, 0.1), "a way of two parts");

        // 3000 km to the east in pieces of about 9 km, one of them longer
        double[][] far = new double[2][331];
        for (int i = 0; i < 331; i++) { far[0][i] = 40; far[1][i] = -110 + i * 0.1 + (i > 148 ? 0.05 : 0); }
        List<LongWay.Part> parts = LongWay.parts(40, -110, Double.NaN, 40, far[1][330], far);
        check(parts.size() == 3 && parts.get(0).toLon == parts.get(1).fromLon && near(parts.get(0).toLon, (far[1][148] + far[1][149]) / 2, 1e-9) && near(parts.get(0).arriving, 90, 0.1) && Double.isNaN(parts.get(2).arriving), "parts of a long way: " + parts.size());

        System.out.println("route: all checks passed");
    }

    private static double apart(double[] a, double[] b) { return Math.hypot(a[0] - b[0], (a[1] - b[1]) * Math.cos(Math.toRadians(a[0]))) * 111195; }
}
