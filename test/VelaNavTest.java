package dev.roundgauge.map;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Checks the messages to Vela Nav on a CMF watch. tools/test.sh runs it. */
public class VelaNavTest {
    private static void check(boolean ok, String what) {
        if (ok) return;
        System.out.println("failed: " + what);
        System.exit(1);
    }

    private static byte[] hex(String s) { return HexFormat.of().parseHex(s); }
    private static ByteBuffer in(byte[] b) { return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); }

    private static Route.Step step(int type, int from, int to, String street) { return new Route.Step(type, from, to, 60, "Turn", street, "", ""); }

    /** Puts a line together as the watch does; null: the watch would refuse it */
    private static double[][] line(List<byte[]> bodies) {
        ByteBuffer b = in(bodies.get(0)), e = in(bodies.get(bodies.size() - 1));
        if (b.get() != 'B' || e.get() != 'E') return null;
        int id = b.get(), n = b.getShort(), unit = b.get() & 255, got = 0;
        if (n > 512 || unit == 0 || e.get() != id || e.getShort() != n) return null;
        double[][] all = new double[n][];
        for (byte[] part : bodies.subList(1, bodies.size() - 1)) {
            ByteBuffer r = in(part);
            if (part.length + 3 > 128 || r.get() != 'R' || r.get() != id || r.getShort() != got) return null;
            for (int k = r.get(); k > 0; k--) all[got++] = new double[]{r.getShort() * unit, r.getShort() * unit};
        }
        return got == n ? all : null;
    }

    /** Reads a set of streets as the watch does: for each street 1 if it is a main road, then x, y in meters like the line. Null: the watch would refuse it */
    private static List<int[]> streets(List<byte[]> bodies) {
        ByteBuffer g = in(bodies.get(0)), e = in(bodies.get(bodies.size() - 1));
        if (g.get() != 'G' || e.get() != 'J') return null;
        int id = g.get(), x = g.getInt(), y = g.getInt(), points = 0;
        List<int[]> all = new ArrayList<>();
        for (byte[] part : bodies.subList(1, bodies.size() - 1)) {
            ByteBuffer h = in(part);
            if (part.length + 3 > 128 || h.get() != 'H' || h.get() != id) return null;
            while (h.hasRemaining()) {
                int n = h.get();
                int[] s = new int[1 + 2 * n];
                s[0] = h.get();
                for (int i = 1; i < s.length; i += 2) { s[i] = x + h.getShort(); s[i + 1] = y + h.getShort(); }
                if (n < 2 || n > 30) return null;
                all.add(s);
                points += n;
            }
        }
        return e.get() == id && e.getShort() == all.size() && e.getShort() == points && all.size() <= 240 && points <= 1200 ? all : null;
    }

    private static void field(java.io.ByteArrayOutputStream out, int number, byte[] data) { number(out, number << 3 | 2); number(out, data.length); out.writeBytes(data); }
    private static void number(java.io.ByteArrayOutputStream out, int v) { for (; v > 127; v >>>= 7) out.write(v & 127 | 128); out.write(v); }

    /** A square of the map with these roads: class, then x, y ... in 1/4096 of its side */
    private static TileEncoder square(int tx, int ty, Object[]... roads) {
        java.io.ByteArrayOutputStream layer = new java.io.ByteArrayOutputStream(), file = new java.io.ByteArrayOutputStream();
        field(layer, 1, "transportation".getBytes(StandardCharsets.UTF_8));
        field(layer, 3, "class".getBytes(StandardCharsets.UTF_8));
        for (int k = 0; k < roads.length; k++) {
            java.io.ByteArrayOutputStream value = new java.io.ByteArrayOutputStream(), lines = new java.io.ByteArrayOutputStream(), feature = new java.io.ByteArrayOutputStream();
            field(value, 1, roads[k][0].toString().getBytes(StandardCharsets.UTF_8));
            field(layer, 4, value.toByteArray());
            int[] p = (int[]) roads[k][1];
            for (int i = 0, x = 0, y = 0; i < p.length; x = p[i], y = p[i + 1], i += 2) {
                if (i == 0) number(lines, 1 << 3 | 1); else if (i == 2) number(lines, p.length / 2 - 1 << 3 | 2);
                for (int d : new int[]{p[i] - x, p[i + 1] - y}) number(lines, d << 1 ^ d >> 31);
            }
            field(feature, 2, new byte[]{0, (byte) k});
            number(feature, 3 << 3);
            number(feature, 2);
            field(feature, 4, lines.toByteArray());
            field(layer, 2, feature.toByteArray());
        }
        field(file, 3, layer.toByteArray());
        return new TileEncoder(tx, ty, file.toByteArray());
    }

    /** How far the farthest of the points from a to b is from the line, in meters */
    private static double error(double[][] line, VelaNav.Line l, double a, double b) {
        double most = 0;
        for (double m = a; m <= b; m += 20) {
            double[] p = l.route.at(m);
            double x = l.x(p[1]), y = l.y(p[0]), least = 1e9;
            for (int i = 0; i + 1 < line.length; i++) {
                double dx = line[i + 1][0] - line[i][0], dy = line[i + 1][1] - line[i][1], s = dx * dx + dy * dy, t = s == 0 ? 0 : Math.max(0, Math.min(1, ((x - line[i][0]) * dx + (y - line[i][1]) * dy) / s));
                least = Math.min(least, Math.hypot(x - line[i][0] - t * dx, y - line[i][1] - t * dy));
            }
            most = Math.max(most, least);
        }
        return most;
    }

    public static void main(String[] args) {
        // Frames. The two were made with another program (PyCryptodome)
        byte[] key = hex("000102030405060708090a0b0c0d0e0f");
        byte[] ping = hex("f50010ffff0001000190a7d7a03ccf08ff2d1d1569f9684f3d6223"), text = hex("f50020ffff0001000190a5aedf4efb29b2343e7fd77e9aaeaa3d4a18acb514df26f08337aa5b410b69fadd");
        check(Arrays.equals(VelaNav.frame(key, VelaNav.PING, new byte[1]), ping), "a ping");
        check(Arrays.equals(VelaNav.frame(key, VelaNav.MESSAGE, "\u0003n1T\u0007Main Street".getBytes(StandardCharsets.UTF_8)), text), "a message");
        check(VelaNav.key("GETSECRET:000102030405060708090A0B0C0D") == null, "half of a key");
        check(Arrays.equals(VelaNav.key("x\r\nGETSECRET:000102030405060708090A0B0C0D0E0F,OK\r\n"), key), "a key");

        VelaNav.Reader r = new VelaNav.Reader();
        List<VelaNav.Frame> got = new ArrayList<>();
        for (int i = 0; i < text.length; i += 20) got.addAll(r.read(key, Arrays.copyOfRange(text, i, Math.min(text.length, i + 20))));
        check(got.size() == 1 && got.get(0).what() == VelaNav.MESSAGE && got.get(0).data().length == 16, "a frame in parts");
        byte[] both = Arrays.copyOf(ping, ping.length + text.length);
        System.arraycopy(text, 0, both, ping.length, text.length);
        check(r.read(key, both).size() == 2, "two frames at once");
        check(r.read(new byte[16], text).isEmpty(), "a frame with another key");
        check(r.read(key, Arrays.copyOf(text, 30)).isEmpty() && r.read(key, ping).size() == 1, "a frame after one that never ends");
        check(r.read(key, hex("f50008ffff00010001004801020304")).isEmpty() && r.read(key, ping).size() == 1, "a short frame of Nothing X");

        // From the watch: zeros where the phone has 00 01 00 01. Also made with PyCryptodome
        got = r.read(key, hex("f50010ffff00000000b0a7c6f98f34ce73ae5f296e3654a11b0d43"));
        check(got.size() == 1 && got.get(0).what() == VelaNav.PING + VelaNav.ANSWER && Arrays.equals(got.get(0).data(), new byte[]{0, 3, 1}), "the answer to a ping");
        got = r.read(key, hex("f50010ffff00000000b0a688bab4c652de70da11d6604ea5b6d9cd"));
        check(got.size() == 1 && got.get(0).what() == VelaNav.FROM_APP && Arrays.equals(got.get(0).data(), 2, 5, VelaNav.ASKS, 0, 3), "Vela Nav asks");

        // A short route: 1 km to the north, a turn to the right, 100 m, a turn to the left, 400 m
        double lat = 37.8, lon = -122.4, k = 1 / 111195.0, kx = k / Math.cos(Math.toRadians(lat));
        Route s = new Route(new double[]{lat, lat + 500 * k, lat + 1000 * k, lat + 1000 * k, lat + 1400 * k}, new double[]{lon, lon, lon, lon + 100 * kx, lon + 100 * kx},
                List.of(step(1, 0, 2, "First Street"), step(10, 2, 3, "Second Street"), step(15, 3, 4, "Third Street"), step(4, 4, 4, "")));
        VelaNav.Line l = new VelaNav.Line(s);
        double[][] points = line(l.bodies(7, 1));
        check(points != null && points.length == 4 && !l.coarse, "a short line without the point that is not needed");
        check(Math.abs(points[3][0] - 100) <= 1 && Math.abs(points[3][1] - 1400) <= 1, "its end");
        s.moved(lat + 800 * k, lon, 5);
        ByteBuffer b = in(VelaNav.state(l, lat + 800 * k, lon, 90, true, false, 50, false, true, true));
        check(b.capacity() == 25 && b.get() == 'S' && b.get() == (1 | 16 | 32 | 64), "the flags");
        check(b.get() == 6 && b.getShort() == 200 && b.get() == 3 && b.getShort() == 100, "the next two turns");
        check(b.getShort() == 70 && b.getShort() == Math.round(s.secondsToGo()) && b.get() == 50, "what is left, and the limit");
        check(b.getInt() == 0 && Math.abs(b.getInt() - 800) <= 1 && b.getShort() == 16384 && b.getShort() == 1, "where the car is");
        check(new String(VelaNav.text(s), StandardCharsets.UTF_8).equals("TSecond Street"), "the next street");
        check(VelaNav.state(l, lat, lon, 0, true, true, 0, true, false, false)[2] == 12, "beside the route");
        s.moved(lat + 1395 * k, lon + 100 * kx, 5);
        b = in(VelaNav.state(l, lat + 1395 * k, lon + 100 * kx, 0, true, false, 0, true, false, false));
        check(s.arrived && b.get(1) == (1 | 2 | 8 | 16) && b.get(2) == 13 && b.get(5) == 0, "the arrival");
        check(new String(VelaNav.text(s), StandardCharsets.UTF_8).equals("TDestination"), "the goal has no name");
        check(VelaNav.end().length == 25 && VelaNav.end()[1] == 0, "the end");

        // 100 bytes of text, and only whole letters
        Route o = new Route(new double[]{lat, lat + k, lat + 900 * k}, new double[]{lon, lon, lon}, List.of(step(1, 0, 1, ""), step(10, 1, 2, "a" + "ü".repeat(80)), step(4, 2, 2, "")));
        byte[] cut = VelaNav.text(o);
        check(cut.length == 100 && !new String(cut, StandardCharsets.UTF_8).contains("\uFFFD"), "a long name");
        byte[] m = VelaNav.message(256 + 9, cut);
        check(m[0] == 'n' && m[1] == '1' && m[2] == 'T' && m[3] == 9 && m.length <= 128, "a message has its number");

        // Streets. The route goes north through the middle of a square of the map, 1/4096 of its side is 0.47 m here
        int tx = 2620, ty = 6332;
        double side = 360.0 / (1 << 14), west = tx * side - 180, mid = west + side / 2, top = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - ty / 8192.0)))), bottom = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - (ty + 1) / 8192.0))));
        Route n1 = new Route(new double[]{bottom, top}, new double[]{mid, mid}, List.of(step(1, 0, 1, "First Street"), step(4, 1, 1, "")));
        l = new VelaNav.Line(n1);
        TileEncoder roads = square(tx, ty, new Object[]{"primary", new int[]{0, 2048, 4096, 2048}}, new Object[]{"minor", new int[]{2148, 4096, 2148, 3000}},
                new Object[]{"service", new int[]{2060, 4000, 2090, 4000}}, new Object[]{"rail", new int[]{0, 3000, 4096, 3000}}, new Object[]{"minor", new int[]{3900, 4096, 3900, 3000}});
        List<int[]> got2 = streets(VelaNav.streets(l, List.of(roads), 5));
        check(got2 != null && got2.size() == 3, "the streets near the route, without the railway and the street 870 m away");
        double length = n1.length();
        check(got2.get(0)[0] == 1 && Math.abs(got2.get(0)[2] - length / 2) < 3 && got2.get(0)[1] < -900 && got2.get(0)[3] > 900, "the main road crosses the route in the middle");
        check(got2.get(1)[0] == 0 && Math.abs(got2.get(1)[1] - 47) <= 2 && Math.abs(got2.get(1)[2]) <= 2, "a street 47 m beside the route");
        check(Math.abs(got2.get(2)[1] - 6) <= 1, "driveways come last");
        List<Object[]> grid = new ArrayList<>();
        for (int i = 0; i < 400; i++) grid.add(new Object[]{"minor", new int[]{i % 20 * 200, i / 20 * 200, i % 20 * 200 + 60, i / 20 * 200 + 90, i % 20 * 200 + 150, i / 20 * 200}});
        got2 = streets(VelaNav.streets(l, List.of(square(tx, ty, grid.toArray(new Object[0][]))), 6));
        check(got2 != null && got2.size() == 240, "no more streets than the watch has room for");
        check(streets(VelaNav.streets(l, List.of(), 7)).isEmpty(), "no map");

        // 200 km with a bend each 50 m: too many points for the watch
        int n = 4000;
        double[] la = new double[n], lo = new double[n];
        for (int i = 0; i < n; i++) { la[i] = lat + i * 50 * k; lo[i] = lon + 60 * Math.sin(i / 3.0) * kx + 4000 * Math.sin(i / 400.0) * kx; }
        Route w = new Route(la, lo, List.of(step(1, 0, n - 1, "Long Road"), step(4, n - 1, n - 1, "")));
        for (int at : new int[]{0, 2000, 3990}) {
            w.moved(la[at], lo[at], 5);
            l = new VelaNav.Line(w);
            points = line(l.bodies(300, 1));
            check(points != null && points.length == 512 && l.coarse, "a long line has 512 points");
            // The watch gets whole units of 7 m here
            check(error(points, l, w.done, Math.min(w.length(), w.done + 5000)) < 8, "a long line is exact near the car, at " + at);
            check(error(points, l, 0, w.length()) < 150, "a long line keeps its shape, at " + at);
            check(l.ahead(w.done) > 0 && l.ahead(w.length()) == 511, "the points ahead");
        }
        System.out.println("watch: all checks passed");
    }
}
