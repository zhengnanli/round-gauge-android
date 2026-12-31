package dev.roundgauge.map;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * What Vela Nav on a CMF watch understands, and the frames that carry it. Written from the descriptions of the formats:
 * apps/vela-nav/src/proto.rs in https://github.com/fmctools/apps, and docs/abi-1.1.md and docs/abi-1.4.md in
 * https://github.com/fmctools/cmf-watch-sdk. Plain Java, so that it can be tested on the desktop (test/VelaNavTest.java).
 */
final class VelaNav {
    // Frames

    static final int MESSAGE = 0x90A5, PING = 0x90A7, ANSWER = 0x2000, FROM_APP = 0xB0A6; // an answer has the number of its question + ANSWER
    static final int OK = 0, NO_APP = 7, FULL = 8, PAUSED = 9; // the answers to MESSAGE
    private static final byte[] START = {(byte) 0xFF, (byte) 0xFF, 0, 1, 0, 1}; // after the length: a system frame in one part
    private static final int HEAD = 11, LONGEST = 1024;
    private static final byte[] IV = hex("5051525354555657606162636465665a");
    private static final Pattern SECRET = Pattern.compile("GETSECRET:(\\p{XDigit}{32}),OK");

    /** The key of the watch, from its answer to AT GETSECRET; null: the answer is not complete yet */
    static byte[] key(String answer) {
        Matcher m = SECRET.matcher(answer);
        return m.find() ? hex(m.group(1)) : null;
    }

    private static byte[] hex(String s) { // HexFormat needs Android 14
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    private static byte[] crypt(int mode, byte[] key, byte[] data, int from, int n) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(mode, new SecretKeySpec(key, "AES"), new IvParameterSpec(IV));
        return c.doFinal(data, from, n);
    }

    private static int sum(byte[] data, int n) {
        CRC32 c = new CRC32();
        c.update(data, 0, n);
        return (int) c.getValue();
    }

    static byte[] frame(byte[] key, int what, byte[] data) {
        byte[] all = ByteBuffer.allocate(data.length + 4).order(ByteOrder.LITTLE_ENDIAN).put(data).putInt(sum(data, data.length)).array();
        try { all = crypt(Cipher.ENCRYPT_MODE, key, all, 0, all.length); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
        return ByteBuffer.allocate(HEAD + all.length).put((byte) 0xF5).putShort((short) all.length).put(START).putShort((short) what).put(all).array();
    }

    record Frame(int what, byte[] data) { }

    /** Puts the frames of the watch together. Those of Nothing X come here too: they do not open with this key. */
    static final class Reader {
        private byte[] rest = {};

        List<Frame> read(byte[] key, byte[] part) {
            // Some frames of Nothing X are shorter than they say. A new one of ours ends the wait for the rest
            if (part.length >= HEAD && begins(part, 0)) rest = part;
            else {
                byte[] all = Arrays.copyOf(rest, rest.length + part.length);
                System.arraycopy(part, 0, all, rest.length, part.length);
                rest = all;
            }
            List<Frame> found = new ArrayList<>();
            int at = 0;
            while (at + HEAD <= rest.length) {
                int n = (rest[at + 1] & 255) << 8 | rest[at + 2] & 255;
                if (!begins(rest, at) || n > LONGEST) { at++; continue; }
                if (at + HEAD + n > rest.length) break;
                try {
                    byte[] d = crypt(Cipher.DECRYPT_MODE, key, rest, at + HEAD, n);
                    if (d.length >= 4 && ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).getInt(d.length - 4) == sum(d, d.length - 4))
                        found.add(new Frame((rest[at + 9] & 255) << 8 | rest[at + 10] & 255, Arrays.copyOf(d, d.length - 4)));
                } catch (GeneralSecurityException e) { /* not for us */ }
                at += HEAD + n;
            }
            rest = Arrays.copyOfRange(rest, at, rest.length);
            return found;
        }

        private static boolean begins(byte[] b, int at) {
            return b[at] == (byte) 0xF5 && b[at + 3] == START[0] && b[at + 4] == START[1]; // the watch puts zeros in the rest of START
        }
    }

    // Messages. A body begins with the letter of its kind

    static final byte[] ASKS = {'n', '1', 'Q'}; // the watch wants all that there is
    private static final int DRIVING = 1, ARRIVED = 2, MILES = 8, POSITION = 16, HOURS_24 = 32, COMPLETE = 64;
    private static final int TEXT = 100, POINTS = 512, AT_ONCE = 30;

    /** number: counts all messages to the watch, so that it sees when one is missing */
    static byte[] message(int number, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('n');
        out.write('1');
        out.write(body[0]);
        out.write(number);
        out.write(body, 1, body.length - 1);
        return out.toByteArray();
    }

    /** The arrow of the watch for a type of Valhalla */
    static int arrow(int type) {
        return switch (type) {
            case 4, 5, 6 -> 13;           // the goal, or a stop
            case 16, 19, 21, 38 -> 2;     // slightly left, also exits and ramps
            case 15 -> 3;
            case 14 -> 4;
            case 9, 18, 20, 37 -> 5;      // slightly right
            case 10 -> 6;
            case 11 -> 7;
            case 24 -> 8;                 // keep left at a fork
            case 23 -> 9;
            case 12, 13 -> 10;            // back
            case 26, 27 -> 11;            // roundabout
            default -> 1;                 // straight on
        };
    }

    private static final int LOST = 12; // the arrow beside the route

    /** Where the driver goes next. Everybody near can read it: so it does not name the goal and the stops */
    static byte[] text(Route r) {
        Route.Step next = r.next();
        String s = r.far() ? r.road() : next.stop != null ? "Stop" : next.arrives() ? "Destination" : !next.toward.isEmpty() ? next.toward : !next.street.isEmpty() ? next.street : next.text;
        byte[] all = ("T" + s).getBytes(StandardCharsets.UTF_8);
        int n = Math.min(all.length, TEXT + 1);
        while (n < all.length && (all[n] & 0xC0) == 0x80) n--; // not in the middle of a letter
        return Arrays.copyOf(all, n);
    }

    /** What the watch does not know: how the drive is now. limit: as on the signs, 0: not known. complete: the watch has got all that it asked for */
    static byte[] state(Line line, double lat, double lon, double bearing, boolean sure, boolean lost, int limit, boolean miles, boolean hours24, boolean complete) {
        Route r = line.route;
        boolean then = !r.far() && r.step + 1 < r.steps.size();
        double after = then ? r.metersAt(r.steps.get(r.step + 1).from) - r.metersAt(r.next().from) : 0;
        int flags = DRIVING | (r.arrived ? ARRIVED : 0) | (miles ? MILES : 0) | (sure ? POSITION : 0) | (hours24 ? HOURS_24 : 0) | (complete ? COMPLETE : 0);
        return body('S', 24).put((byte) flags).put((byte) (lost ? LOST : r.far() ? arrow(8) : arrow(r.next().type))).putShort(most(r.toStep))
                .put((byte) (then ? arrow(r.steps.get(r.step + 1).type) : 0)).putShort(most(after)).putShort(most(r.left / 10)).putShort(most(r.secondsToGo()))
                .put((byte) Math.min(255, limit)).putInt((int) Math.round(line.x(lon))).putInt((int) Math.round(line.y(lat)))
                .putShort((short) Math.round(bearing / 360 * 65536)).putShort((short) line.ahead(r.done)).array();
    }

    /** No drive any more */
    static byte[] end() { return body('S', 24).array(); }

    private static ByteBuffer body(char kind, int n) { return ByteBuffer.allocate(n + 1).order(ByteOrder.LITTLE_ENDIAN).put((byte) kind); }
    private static short most(double v) { return (short) Math.max(0, Math.min(65535, Math.round(v))); }

    /**
     * The route as the watch gets it: meters to the east and to the north of its start, never a latitude or a longitude. The watch
     * has room for 512 points. A longer route keeps its shape near the car, and gets coarser with the distance from it.
     */
    static final class Line {
        final Route route;
        final double from; // meters: where the car was
        final boolean coarse;
        private final int[] points; // of the route
        private static final double FINE_M = 5000, ERROR_M = 1; // fine this far; a point that changes the line less is not needed
        private static final double COARSEST = 20; // times the error near the car. Without a limit, the far parts lose their shape

        Line(Route r) {
            route = r;
            from = r.done;
            double[] worth = worth();
            List<Integer> all = new ArrayList<>();
            for (int i = 0; i < worth.length; i++) if (worth[i] > ERROR_M) {
                worth[i] /= Math.min(COARSEST, 1 + Math.max(0, Math.abs(r.metersAt(i) - from) - FINE_M) / 500);
                all.add(i);
            }
            all.sort(Comparator.comparingDouble(i -> -worth[i]));
            coarse = all.size() > POINTS;
            points = all.stream().limit(POINTS).mapToInt(i -> i).sorted().toArray();
        }

        double x(double lon) { return (lon - route.lon[0]) * 111195 * Math.cos(Math.toRadians(route.lat[0])); }
        double y(double lat) { return (lat - route.lat[0]) * 111195; }

        /** How many meters the line is wrong without each point, after Douglas and Peucker. Both ends stay */
        private double[] worth() {
            int n = route.lat.length;
            double[] worth = new double[n];
            worth[0] = worth[n - 1] = Double.MAX_VALUE;
            ArrayDeque<int[]> parts = new ArrayDeque<>(List.of(new int[]{0, n - 1}));
            while (!parts.isEmpty()) {
                int a = parts.peek()[0], b = parts.pop()[1], best = -1;
                double ax = x(route.lon[a]), ay = y(route.lat[a]), dx = x(route.lon[b]) - ax, dy = y(route.lat[b]) - ay, l = dx * dx + dy * dy, far = -1;
                for (int i = a + 1; i < b; i++) {
                    double px = x(route.lon[i]) - ax, py = y(route.lat[i]) - ay, t = l == 0 ? 0 : Math.max(0, Math.min(1, (px * dx + py * dy) / l)), d = Math.hypot(px - t * dx, py - t * dy);
                    if (d > far) { far = d; best = i; }
                }
                if (far <= ERROR_M) continue; // nor do the points between them matter
                worth[best] = Math.min(far, Math.min(worth[a], worth[b])); // not more than the points that it hangs on
                parts.push(new int[]{a, best});
                parts.push(new int[]{best, b});
            }
            return worth;
        }

        /** The first point that is still ahead of the car */
        int ahead(double done) {
            int k = 0;
            while (k + 1 < points.length && route.metersAt(points[k]) <= done) k++;
            return k;
        }

        /** Begin, the points, and the end. id: another one for each line. frame: another one for each route: the watch keeps the streets while it is the same */
        List<byte[]> bodies(int id, int frame) {
            double most = 0;
            for (int i : points) most = Math.max(most, Math.max(Math.abs(x(route.lon[i])), Math.abs(y(route.lat[i]))));
            int unit = (int) Math.min(255, 1 + most / 32767); // meters
            List<byte[]> all = new ArrayList<>();
            all.add(body('B', 6).put((byte) id).putShort((short) points.length).put((byte) unit).putShort((short) frame).array());
            for (int at = 0; at < points.length; at += AT_ONCE) {
                int n = Math.min(AT_ONCE, points.length - at);
                ByteBuffer b = body('R', 4 + 4 * n).put((byte) id).putShort((short) at).put((byte) n);
                for (int i = at; i < at + n; i++) b.putShort((short) Math.round(x(route.lon[points[i]]) / unit)).putShort((short) Math.round(y(route.lat[points[i]]) / unit));
                all.add(b.array());
            }
            all.add(body('E', 3).put((byte) id).putShort((short) points.length).array());
            return all;
        }
    }

    // Streets

    static final double AHEAD_M = 1500, REACH_M = 700; // of the route, and beside it: the watch lets the streets fade away from the route
    private static final int STREET_POINTS = 1200, STREETS = 240, STREET = 30, BODY = 125; // the most that the watch takes

    /** Points x, y in meters from the first point of the set. far: meters from the car or the route ahead */
    private record Street(double far, int kind, int[] points) { }

    /** The streets near the car and the next part of the route, from squares of the map: the nearest ones, as many as the watch has room for */
    static List<byte[]> streets(Line line, List<TileEncoder> squares, int id) {
        Route r = line.route;
        List<double[]> way = new ArrayList<>();
        double m = r.done;
        do {
            double[] p = r.at(m);
            way.add(new double[]{line.x(p[1]), line.y(p[0])});
        } while ((m += 60) < Math.min(r.length(), r.done + AHEAD_M));
        int x0 = (int) Math.round(way.get(0)[0]), y0 = (int) Math.round(way.get(0)[1]);
        for (double[] p : way) { p[0] -= x0; p[1] -= y0; }
        List<Street> all = new ArrayList<>();
        for (TileEncoder t : squares) read(line, t.bytes, x0, y0, way, all);
        // Driveways and the lanes of parking lots only if there is room
        all.sort(Comparator.comparing((Street s) -> s.kind == TileEncoder.SERVICE).thenComparingDouble(s -> s.far));
        List<byte[]> bodies = new ArrayList<>();
        bodies.add(body('G', 9).put((byte) id).putInt(x0).putInt(y0).array());
        ByteBuffer b = null;
        int points = 0, streets = 0;
        for (Street s : all) {
            int n = s.points.length / 2;
            if (streets == STREETS || points + n > STREET_POINTS) break;
            if (b == null || b.remaining() < 2 + 4 * n) {
                if (b != null) bodies.add(Arrays.copyOf(b.array(), b.position()));
                b = body('H', BODY - 1).put((byte) id);
            }
            b.put((byte) n).put((byte) (s.kind >= TileEncoder.SECONDARY && s.kind != TileEncoder.LINK ? 1 : 0));
            for (int v : s.points) b.putShort((short) v);
            points += n;
            streets++;
        }
        if (b != null) bodies.add(Arrays.copyOf(b.array(), b.position()));
        bodies.add(body('J', 5).put((byte) id).putShort((short) streets).putShort((short) points).array());
        return bodies;
    }

    /** Takes the streets out of a square in the form of TileEncoder, and cuts off what is farther than REACH_M */
    private static void read(Line line, byte[] b, int x0, int y0, List<double[]> way, List<Street> all) {
        double tx = b[0] & 255 | (b[1] & 255) << 8, ty = b[2] & 255 | (b[3] & 255) << 8, n = 1 << 14;
        double west = line.x(tx / n * 360 - 180) - x0, east = line.x((tx + 1) / n * 360 - 180) - x0;
        double north = line.y(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * ty / n))))) - y0, south = line.y(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (ty + 1) / n))))) - y0;
        int[] at = {4};
        while (at[0] < b.length) {
            int kind = b[at[0]++], x = 0, y = 0;
            for (int parts = varint(b, at); parts > 0; parts--) {
                int[] p = new int[2 * varint(b, at)];
                for (int i = 0; i < p.length; i += 2) {
                    int dx = varint(b, at), dy = varint(b, at);
                    x += dx >>> 1 ^ -(dx & 1);
                    y += dy >>> 1 ^ -(dy & 1);
                    p[i] = (int) Math.round(west + (east - west) * x / 4096);
                    p[i + 1] = (int) Math.round(north + (south - north) * y / 4096);
                }
                if (kind >= TileEncoder.SERVICE && kind < TileEncoder.PLACES) cut(kind, TileEncoder.simplify(p, 2), way, all);
            }
        }
    }

    private static void cut(int kind, int[] p, List<double[]> way, List<Street> all) {
        int from = 0; // the first point of the piece
        double near = REACH_M;
        for (int i = 0; i + 2 < p.length; i += 2) {
            double far = Double.MAX_VALUE;
            for (double[] w : way) far = Math.min(far, TileEncoder.distance(w[0], w[1], p[i], p[i + 1], p[i + 2], p[i + 3]));
            boolean keep = far < REACH_M;
            if (keep) near = Math.min(near, far);
            int end = keep ? i + 4 : i + 2; // of the piece
            if (!keep || end == p.length || end - from == 2 * STREET) {
                if (end - from >= 4) all.add(new Street(near, kind, Arrays.copyOfRange(p, from, end)));
                from = i + 2;
                near = REACH_M;
            }
        }
    }

    private static int varint(byte[] b, int[] at) {
        int v = 0;
        for (int shift = 0; ; shift += 7) {
            byte c = b[at[0]++];
            v |= (c & 127) << shift;
            if (c >= 0) return v;
        }
    }
}
