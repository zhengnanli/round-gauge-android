package dev.roundgauge.map;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns an OpenMapTiles vector tile (z14, 4096 units wide) into the short form that the gauge draws.
 * main/mvt.c of the gauge does the same for the SD card. Plain Java, so that the desktop tools can run it too.
 *
 * Output: x, y (u16 little endian), then features sorted by kind: kind (u8), parts (varint), and for
 * each part the point count (varint) and the points (zigzag varint steps; the pen starts at 0, 0). A place has one point.
 */
public final class TileEncoder {
    static final int GREEN = 0, WATER = 1, BUILDING = 2, STREAM = 3, RAIL = 4, SERVICE = 5, MINOR = 6, TERTIARY = 7,
            SECONDARY = 8, PRIMARY = 9, LINK = 10, TRUNK = 11, MOTORWAY = 12, PLACES = 13;
    /** The markers in the order of main/blips.h of the gauge: the later ones are more important. */
    static final List<String> BLIPS = List.of("parking", "school", "shop", "sight", "bar", "cafe", "food", "lodging", "car", "grocery",
            "pharmacy", "fire", "fuel", "charge", "tesla", "police", "hospital", "bank");
    static final int KINDS = PLACES + BLIPS.size();
    /** The marker for each class of place in the map. */
    static final Map<String, String> CLASSES = new java.util.LinkedHashMap<>();
    static {
        for (String s : ("bank=bank atm=bank hospital=hospital police=police fuel=fuel fire_station=fire pharmacy=pharmacy "
                + "grocery=grocery car=car lodging=lodging restaurant=food fast_food=food cafe=cafe ice_cream=cafe bakery=cafe bar=bar beer=bar "
                + "stadium=sight museum=sight theatre=sight cinema=sight attraction=sight castle=sight zoo=sight shop=shop clothing_store=shop "
                + "alcohol_shop=shop school=school college=school university=school parking=parking").split(" "))
            CLASSES.put(s.substring(0, s.indexOf('=')), s.substring(s.indexOf('=') + 1));
    }
    static final int MAX_BYTES = 48 * 1024;     // about 5 s over Bluetooth; main/map.h of the gauge has the same limit

    /** A named road, for the street name under the map. */
    public static final class Road {
        public final String name;
        public final List<int[]> lines = new ArrayList<>();
        Road(String name) { this.name = name; }
    }

    /** A place or a town with a name, for the search */
    static final class Named {
        final String name, kind, sign; // sign: null for none
        final boolean town;
        final int x, y;
        Named(String name, String kind, String sign, boolean town, int x, int y) { this.name = name; this.kind = kind; this.sign = sign; this.town = town; this.x = x; this.y = y; }
    }

    final List<Named> named = new ArrayList<>();
    public final byte[] bytes;
    public final List<Road> roads = new ArrayList<>();
    /** All roads for cars, x, y ... */
    final List<int[]> lines = new ArrayList<>();

    public TileEncoder(int tileX, int tileY, byte[] mvt) {
        List<List<byte[]>> byKind = new ArrayList<>();
        for (int i = 0; i < KINDS; i++) byKind.add(new ArrayList<>());
        Reader r = new Reader(mvt, 0, mvt.length);
        while (r.more()) {
            int key = (int) r.varint();
            if (key == (3 << 3 | 2)) layer(r.sub(), byKind);
            else r.skip(key);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tileX); out.write(tileX >> 8); out.write(tileY); out.write(tileY >> 8);
        // Buildings fill what the roads leave, the large ones first.
        byKind.get(BUILDING).sort((a, b) -> b.length - a.length);
        int size = 4;
        for (int k = 0; k < KINDS; k++) if (k != BUILDING) for (byte[] f : byKind.get(k)) size += f.length;
        for (int k = 0; k < KINDS; k++)
            for (byte[] f : byKind.get(k)) {
                if (k == BUILDING && (size += f.length) > MAX_BYTES) break;
                if (out.size() + f.length <= MAX_BYTES) out.write(f, 0, f.length);
            }
        bytes = out.toByteArray();
    }

    private void layer(Reader r, List<List<byte[]>> byKind) {
        String name = "";
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        List<Reader> features = new ArrayList<>();
        while (r.more()) {
            int key = (int) r.varint();
            if (key == (1 << 3 | 2)) name = r.string();
            else if (key == (2 << 3 | 2)) features.add(r.sub());
            else if (key == (3 << 3 | 2)) keys.add(r.string());
            else if (key == (4 << 3 | 2)) values.add(value(r.sub()));
            else r.skip(key);
        }
        boolean names = name.equals("transportation_name");
        if (!names && !List.of("landcover", "water", "waterway", "building", "transportation", "poi", "place").contains(name)) return;
        boolean towns = name.equals("place"), points = towns || name.equals("poi");
        for (Reader f : features) {
            Map<String, Object> tags = new HashMap<>();
            int type = 0;
            Reader geometry = null;
            while (f.more()) {
                int key = (int) f.varint();
                if (key == (2 << 3 | 2)) {
                    Reader t = f.sub();
                    while (t.more()) {
                        int k = (int) t.varint(), v = (int) t.varint();
                        if (k < keys.size() && v < values.size()) tags.put(keys.get(k), values.get(v));
                    }
                } else if (key == (3 << 3)) type = (int) f.varint();
                else if (key == (4 << 3 | 2)) geometry = f.sub();
                else f.skip(key);
            }
            if (geometry == null || type < 2 != points) continue;
            List<int[]> parts = geometry(geometry);
            if (names) {
                Object text = tags.containsKey("name") ? tags.get("name") : tags.get("ref");
                if (text == null) continue;
                Road road = new Road(text.toString());
                road.lines.addAll(parts);
                roads.add(road);
                continue;
            }
            if (points) {
                if (parts.isEmpty()) continue;
                int x = parts.get(0)[0], y = parts.get(0)[1];
                if (x < 0 || y < 0 || x > 4095 || y > 4095) continue; // the tile beside has it
                String c = String.valueOf(tags.get("class")), blip = towns ? null : CLASSES.get(c);
                if ("charging_station".equals(tags.get("subclass"))) blip = String.valueOf(tags.get("name")).contains("Tesla") ? "tesla" : "charge"; // its class is fuel
                if (tags.containsKey("name") && (!towns || List.of("city", "town", "village").contains(c)))
                    named.add(new Named(tags.get("name").toString(), towns || !tags.containsKey("subclass") ? c : tags.get("subclass").toString(), blip, towns, x, y));
                if (blip == null || (blip.equals("parking") && !tags.containsKey("name"))) continue; // too many lots
                ByteArrayOutputStream place = new ByteArrayOutputStream();
                for (int v : new int[]{PLACES + BLIPS.indexOf(blip), 1, 1, 2 * x, 2 * y}) varint(place, v);
                byKind.get(PLACES + BLIPS.indexOf(blip)).add(place.toByteArray());
                continue;
            }
            int kind = kind(name, tags);
            if (kind < 0) continue;
            if (kind >= SERVICE && type == 2) lines.addAll(parts);
            boolean area = kind <= BUILDING;
            if (area != (type == 3)) continue;
            byte[] coded = encode(kind, parts, area);
            if (coded != null) byKind.get(kind).add(coded);
        }
    }

    private static int kind(String layer, Map<String, Object> tags) {
        String c = String.valueOf(tags.get("class"));
        switch (layer) {
            case "landcover": return c.equals("wood") || c.equals("grass") ? GREEN : -1;
            case "water": return WATER;
            case "building": return BUILDING;
            case "waterway": return STREAM;
            default: break;
        }
        if ("tunnel".equals(tags.get("brunnel")) && c.equals("rail")) return -1;
        boolean ramp = Long.valueOf(1).equals(tags.get("ramp"));
        switch (c) {
            case "motorway": return ramp ? LINK : MOTORWAY;
            case "trunk": return ramp ? LINK : TRUNK;
            case "primary": return ramp ? LINK : PRIMARY;
            case "secondary": return SECONDARY;
            case "tertiary": return TERTIARY;
            case "minor": return MINOR;
            case "service": return SERVICE;
            case "rail": return RAIL;
            default: return -1;
        }
    }

    private static byte[] encode(int kind, List<int[]> parts, boolean area) {
        List<int[]> keep = new ArrayList<>();
        for (int[] p : parts) {
            if (area && Math.abs(area(p)) < (kind == BUILDING ? 700 : 600)) continue; // square units of 0.5 m
            int[] s = simplify(p, kind == BUILDING ? 3 : 2);
            if (s.length >= (area ? 6 : 4)) keep.add(s);
        }
        if (keep.isEmpty()) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(kind);
        varint(out, keep.size());
        int x = 0, y = 0;
        for (int[] p : keep) {
            varint(out, p.length / 2);
            for (int i = 0; i < p.length; i += 2) {
                varint(out, zigzag(p[i] - x));
                varint(out, zigzag(p[i + 1] - y));
                x = p[i];
                y = p[i + 1];
            }
        }
        return out.toByteArray();
    }

    private static double area(int[] p) {
        double sum = 0;
        for (int i = 0, j = p.length - 2; i < p.length; j = i, i += 2) sum += (double) p[j] * p[i + 1] - (double) p[i] * p[j + 1];
        return sum / 2;
    }

    /** Douglas and Peucker, without recursion. */
    static int[] simplify(int[] p, double tolerance) {
        int n = p.length / 2;
        if (n < 3) return p;
        boolean[] keep = new boolean[n];
        keep[0] = keep[n - 1] = true;
        List<int[]> todo = new ArrayList<>();
        todo.add(new int[]{0, n - 1});
        while (!todo.isEmpty()) {
            int[] s = todo.remove(todo.size() - 1);
            double worst = tolerance;
            int at = -1;
            for (int i = s[0] + 1; i < s[1]; i++) {
                double d = distance(p[2 * i], p[2 * i + 1], p[2 * s[0]], p[2 * s[0] + 1], p[2 * s[1]], p[2 * s[1] + 1]);
                if (d > worst) { worst = d; at = i; }
            }
            if (at < 0) continue;
            keep[at] = true;
            todo.add(new int[]{s[0], at});
            todo.add(new int[]{at, s[1]});
        }
        int m = 0;
        int[] out = new int[p.length];
        for (int i = 0; i < n; i++) if (keep[i]) { out[m++] = p[2 * i]; out[m++] = p[2 * i + 1]; }
        return java.util.Arrays.copyOf(out, m);
    }

    /** From a point to a line segment. */
    public static double distance(double x, double y, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay, l = dx * dx + dy * dy;
        double t = l == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / l));
        return Math.hypot(x - ax - t * dx, y - ay - t * dy);
    }

    private static List<int[]> geometry(Reader r) {
        List<int[]> parts = new ArrayList<>();
        int[] now = new int[64];
        int n = 0, x = 0, y = 0;
        while (r.more()) {
            int command = (int) r.varint(), count = command >>> 3;
            command &= 7;
            if (command == 7) continue; // close
            if (command == 1 && n > 0) { parts.add(java.util.Arrays.copyOf(now, n)); n = 0; }
            for (int i = 0; i < count && r.more(); i++) {
                x += unzigzag((int) r.varint());
                y += unzigzag((int) r.varint());
                if (n + 2 > now.length) now = java.util.Arrays.copyOf(now, 2 * n);
                now[n++] = Math.max(-8192, Math.min(12288, x));
                now[n++] = Math.max(-8192, Math.min(12288, y));
            }
        }
        if (n > 0) parts.add(java.util.Arrays.copyOf(now, n));
        return parts;
    }

    private static Object value(Reader r) {
        Object v = null;
        while (r.more()) {
            int key = (int) r.varint();
            if (key == (1 << 3 | 2)) v = r.string();
            else if (key == (4 << 3) || key == (5 << 3) || key == (7 << 3)) v = r.varint();
            else if (key == (6 << 3)) { long z = r.varint(); v = z >>> 1 ^ -(z & 1); }
            else r.skip(key);
        }
        return v;
    }

    private static int zigzag(int v) { return v << 1 ^ v >> 31; }
    private static int unzigzag(int v) { return v >>> 1 ^ -(v & 1); }

    private static void varint(ByteArrayOutputStream out, int v) {
        for (; (v & ~127) != 0; v >>>= 7) out.write(v & 127 | 128);
        out.write(v);
    }

    /** Protocol buffer fields. */
    private static final class Reader {
        private final byte[] b;
        private int at;
        private final int end;
        Reader(byte[] b, int at, int end) { this.b = b; this.at = at; this.end = end; }
        boolean more() { return at < end; }
        long varint() {
            long v = 0;
            for (int shift = 0; at < end && shift < 64; shift += 7) {
                byte c = b[at++];
                v |= (long) (c & 127) << shift;
                if (c >= 0) break;
            }
            return v;
        }
        Reader sub() {
            int n = (int) varint(), from = at;
            if (n < 0 || n > end - at) throw new IllegalArgumentException("Broken tile");
            at += n;
            return new Reader(b, from, at);
        }
        String string() { Reader r = sub(); return new String(b, r.at, r.end - r.at, StandardCharsets.UTF_8); }
        void skip(int key) {
            switch (key & 7) {
                case 0: varint(); break;
                case 1: at += 8; break;
                case 2: sub(); break;
                case 5: at += 4; break;
                default: throw new IllegalArgumentException("Broken tile");
            }
        }
    }
}
