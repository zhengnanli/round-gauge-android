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

    public static void main(String[] args) {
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
        String[][] texts = {{"30", "100 ft"}, {"290", "950 ft"}, {"805", "0.5 mi"}, {"32187", "20 mi"}};
        for (String[] t : texts) check(Route.distance(Double.parseDouble(t[0]), true).equals(t[1]), t[0] + " m is " + Route.distance(Double.parseDouble(t[0]), true));
        check(Route.distance(44, false).equals("40 m") && Route.distance(420, false).equals("400 m") && Route.distance(1540, false).equals("1.5 km"), "kilometers");
        System.out.println("route: all checks passed");
    }
}
