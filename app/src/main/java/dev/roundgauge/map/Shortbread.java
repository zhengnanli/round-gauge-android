package dev.roundgauge.map;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Turns a vector tile with the layers of Shortbread (https://shortbread-tiles.org/schema/1.0/) into one with those of OpenMapTiles
 * (https://openmaptiles.org/schema/), which the map, the search and the gauge read. Shortbread has no heights of buildings. Plain Java
 */
public final class Shortbread {
    private Shortbread() { }

    /** From the ids of the layers of a map file. True: Shortbread, false: OpenMapTiles, null: others */
    static Boolean is(Collection<String> layers) {
        return layers.contains("transportation") ? Boolean.FALSE : layers.contains("streets") && layers.contains("street_labels") ? Boolean.TRUE : null;
    }

    private static final class In {
        final byte[] b;
        int at;
        final int end;
        In(byte[] b, int at, int end) { this.b = b; this.at = at; this.end = end; }
        boolean more() { return at < end; }
        long varint() throws IOException {
            long v = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                if (at >= end) throw new IOException("Broken tile");
                byte c = b[at++];
                v |= (long) (c & 127) << shift;
                if (c >= 0) return v;
            }
            throw new IOException("Broken tile");
        }
        int key() throws IOException { return (int) varint(); }
        In sub() throws IOException {
            long n = varint();
            if (n < 0 || n > end - at) throw new IOException("Broken tile");
            In s = new In(b, at, at + (int) n);
            at += (int) n;
            return s;
        }
        String string() throws IOException { In s = sub(); return new String(b, s.at, s.end - s.at, StandardCharsets.UTF_8); }
        long fixed(int n) throws IOException {
            if (n > end - at) throw new IOException("Broken tile");
            long v = 0;
            for (int i = 0; i < n; i++) v |= (b[at++] & 255L) << 8 * i;
            return v;
        }
        void skip(int key) throws IOException {
            switch (key & 7) {
                case 0: varint(); break;
                case 1: fixed(8); break;
                case 2: sub(); break;
                case 5: fixed(4); break;
                default: throw new IOException("Broken tile");
            }
        }
    }

    /** What a layer becomes. keys: the only ones that are read. Tags: name, value, name, value; the first is the layer. Null: nothing */
    private interface Rule { List<Object> make(Object[] v); }
    private static final class Kind {
        final String[] keys;
        final Rule rule;
        Kind(String keys, Rule rule) { this.keys = keys.isEmpty() ? new String[0] : keys.split(" "); this.rule = rule; }
    }

    /** Empty: nothing of it is of use */
    public static byte[] openMapTiles(byte[] d) throws IOException {
        In r = new In(d, 0, d.length);
        Map<String, Out> out = new LinkedHashMap<>();
        while (r.more()) {
            int top = r.key();
            if (top != 26) { r.skip(top); continue; }
            In l = r.sub();
            String name = "";
            long extent = 4096;
            List<String> keys = new ArrayList<>();
            List<Object> values = new ArrayList<>();
            List<In> features = new ArrayList<>();
            while (l.more()) {
                int k = l.key();
                switch (k) {
                    case 10: name = l.string(); break;
                    case 18: features.add(l.sub()); break;
                    case 26: keys.add(l.string()); break;
                    case 34: values.add(value(l.sub())); break;
                    case 40: extent = l.varint(); break;
                    default: l.skip(k);
                }
            }
            Kind kind = KINDS.get(name);
            if (kind == null) continue;
            int[] slots = new int[keys.size()];
            for (int i = 0; i < slots.length; i++) slots[i] = Arrays.asList(kind.keys).indexOf(keys.get(i));
            for (In f : features) {
                Object[] found = new Object[kind.keys.length];
                long type = 0;
                In geometry = null;
                while (f.more()) {
                    int k = f.key();
                    switch (k) {
                        case 18:
                            In t = f.sub();
                            while (t.more()) {
                                long a = t.varint(), b = t.varint();
                                if (a >= 0 && a < slots.length && b >= 0 && b < values.size() && slots[(int) a] >= 0) found[slots[(int) a]] = values.get((int) b);
                            }
                            break;
                        case 24: type = f.varint(); break;
                        case 34: geometry = f.sub(); break;
                        default: f.skip(k);
                    }
                }
                List<Object> made = geometry == null ? null : kind.rule.make(found);
                if (made == null) continue;
                final long size = extent;
                Out o = out.computeIfAbsent((String) made.get(0), x -> new Out(size));
                if (o.extent == extent) o.add(made, type, geometry);
            }
        }
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (Map.Entry<String, Out> e : out.entrySet()) e.getValue().write(e.getKey(), all);
        return all.toByteArray();
    }

    /** A String, a Boolean or a Double */
    private static Object value(In r) throws IOException {
        Object v = "";
        while (r.more()) {
            int k = r.key();
            switch (k) {
                case 10: v = r.string(); break;
                case 21: v = (double) Float.intBitsToFloat((int) r.fixed(4)); break;
                case 25: v = Double.longBitsToDouble(r.fixed(8)); break;
                case 32: case 40: v = (double) r.varint(); break;
                case 48: long n = r.varint(); v = (double) (n >>> 1 ^ -(n & 1)); break;
                case 56: v = r.varint() == 1; break;
                default: r.skip(k);
            }
        }
        return v;
    }

    // What becomes what

    private static String text(Object v) { return v instanceof String && !((String) v).isEmpty() ? (String) v : null; }
    private static boolean yes(Object v) { return Boolean.TRUE.equals(v); }
    private static String name(Object[] v) { return text(v[0]) != null ? text(v[0]) : text(v[1]); }

    private static Map<String, String> table(String lines) {
        Map<String, String> t = new HashMap<>();
        for (String part : lines.split(";")) {
            String[] two = part.split(":");
            for (String k : two[1].trim().split(" ")) t.put(k, two[0].trim());
        }
        return t;
    }

    private static final Map<String, String> STREETS = table("motorway: motorway; trunk: trunk; primary: primary; secondary: secondary; tertiary: tertiary; "
            + "minor: unclassified residential living_street road; service: service; rail: rail narrow_gauge"),
        COVER = table("wood: forest; farmland: farmland farmyard orchard vineyard allotments plant_nursery greenhouse_horticulture; "
            + "grass: grass grassland meadow wet_meadow park garden golf_course village_green recreation_ground heath scrub playground cemetery grave_yard"),
        USE = table("residential: residential; commercial: commercial; retail: retail; industrial: industrial"),
        SITES = table("school: school; university: university; college: college; hospital: hospital; stadium: stadium sports_center sports_centre"),
        TOWNS = table("city: city capital state_capital; town: town; village: village; hamlet: hamlet; suburb: suburb; neighbourhood: neighbourhood quarter"),
        // The classes of the places: those of the kinds that are not named here are the kinds themselves
        SHOPS = table("grocery: supermarket deli delicatessen department_store greengrocer marketplace; clothing_store: bag clothes; "
            + "alcohol_shop: alcohol beverages wine; bakery: bakery; car: car car_repair car_parts tyres motorcycle; ice_cream: ice_cream"),
        PLACES = table("bank: bank bureau_de_change; atm: atm; hospital: hospital clinic nursing_home; police: police; fuel: fuel charging_station; fire_station: fire_station; "
            + "pharmacy: pharmacy; grocery: marketplace; lodging: hotel motel bed_and_breakfast guest_house hostel chalet alpine_hut camp_site caravan_site; restaurant: restaurant; "
            + "fast_food: fast_food food_court; cafe: cafe; ice_cream: ice_cream; bar: bar nightclub; beer: pub biergarten; stadium: stadium; museum: museum gallery; theatre: theatre arts_centre; "
            + "cinema: cinema; attraction: attraction viewpoint theme_park aquarium; castle: castle; zoo: zoo; school: school kindergarten; college: college university; parking: parking"),
        STOPS = Map.of("aerodrome", "airport", "station", "station", "ferry_terminal", "ferry_terminal", "bus_station", "bus_station");
    /** Too many and of no use to a driver */
    private static final Set<String> SMALL = Set.of(("bench waste_basket waste_disposal recycling bicycle_parking bicycle_rental vending_machine hunting_stand telephone post_box drinking_water toilets shelter grit_bin "
            + "fountain clock artwork information picnic_site swimming_pool pitch playground garden memorial wayside_cross wayside_shrine surveillance tower water_well emergency_phone fire_hydrant").split(" "));

    private static List<Object> made(String layer, String name, Object... tags) {
        List<Object> all = new ArrayList<>();
        all.add(layer);
        all.addAll(Arrays.asList(tags));
        if (name != null) { all.add("name"); all.add(name); }
        return all;
    }

    private static final Map<String, Kind> KINDS = new HashMap<>();
    static {
        Kind water = new Kind("kind", v -> {
            String kind = text(v[0]) == null ? "ocean" : text(v[0]);
            return kind.equals("glacier") ? null : made("water", null, "class", kind.equals("water") ? "lake" : kind);
        });
        KINDS.put("ocean", water);
        KINDS.put("water_polygons", water);
        KINDS.put("water_lines", new Kind("kind tunnel", v -> yes(v[1]) || text(v[0]) == null ? null : made("waterway", null, "class", text(v[0]))));
        KINDS.put("land", new Kind("kind", v -> {
            String kind = text(v[0]);
            return kind == null ? null : COVER.containsKey(kind) ? made("landcover", null, "class", COVER.get(kind), "subclass", kind) : USE.containsKey(kind) ? made("landuse", null, "class", USE.get(kind)) : null;
        }));
        KINDS.put("sites", new Kind("kind", v -> text(v[0]) == null || !SITES.containsKey(text(v[0])) ? null : made("landuse", null, "class", SITES.get(text(v[0])))));
        KINDS.put("buildings", new Kind("", v -> made("building", null)));
        KINDS.put("streets", new Kind("kind link tunnel bridge oneway service", v -> {
            String c = text(v[0]) == null ? null : STREETS.get(text(v[0]));
            if (c == null) return null;
            List<Object> t = made("transportation", null, "class", c);
            if (yes(v[1])) t.addAll(List.of("ramp", 1.0));
            if (yes(v[2]) || yes(v[3])) t.addAll(List.of("brunnel", yes(v[2]) ? "tunnel" : "bridge"));
            if (yes(v[4])) t.addAll(List.of("oneway", 1.0));
            if (c.equals("service") && text(v[5]) != null) t.addAll(List.of("service", text(v[5])));
            return t;
        }));
        KINDS.put("street_labels", new Kind("name_en name ref kind", v -> {
            String kind = text(v[3]), c = kind == null ? null : STREETS.get(kind.replaceFirst("_link$", ""));
            if (c == null || c.equals("rail")) return null;
            List<Object> t = made("transportation_name", name(v), "class", c);
            String ref = text(v[2]) == null ? "" : text(v[2]).replaceFirst("^\n+", "").split("\n", 2)[0];
            if (!ref.isEmpty()) t.addAll(List.of("ref", ref));
            return t.size() > 3 ? t : null;
        }));
        KINDS.put("pois", new Kind("name_en name amenity shop tourism leisure historic", v -> {
            String name = name(v), shop = text(v[3]);
            if (shop != null) return made("poi", name, "class", SHOPS.getOrDefault(shop, "shop"), "subclass", shop);
            for (int i : new int[]{2, 4, 5, 6}) {
                String kind = text(v[i]);
                if (kind == null || SMALL.contains(kind)) continue;
                if (PLACES.containsKey(kind)) return made("poi", name, "class", PLACES.get(kind), "subclass", kind);
                if (name != null) return made("poi", name, "class", kind, "subclass", kind);
            }
            return null;
        }));
        KINDS.put("public_transport", new Kind("name_en name kind", v -> {
            String kind = text(v[2]), sub = kind == null ? null : STOPS.get(kind);
            return sub == null || name(v) == null ? null : made("poi", name(v), "class", kind.equals("aerodrome") ? "airport" : kind.equals("station") ? "railway" : kind, "subclass", sub);
        }));
        KINDS.put("place_labels", new Kind("name_en name kind population", v -> {
            String c = text(v[2]) == null ? null : TOWNS.get(text(v[2]));
            if (c == null || name(v) == null) return null;
            double people = v[3] instanceof Double && !((Double) v[3]).isInfinite() && !((Double) v[3]).isNaN() ? (Double) v[3] : 0;
            // 2: more than a million people, 14: nobody knows how many
            return made("place", name(v), "class", c, "rank", Math.max(1, 14 - 2 * Math.floor(Math.log10(Math.max(1, people)))));
        }));
    }

    // Writing

    private static final class Out {
        final long extent;
        private final Map<String, Integer> keys = new HashMap<>();
        private final Map<Object, Integer> values = new HashMap<>();
        private final ByteArrayOutputStream start = new ByteArrayOutputStream(), body = new ByteArrayOutputStream();
        Out(long extent) { this.extent = extent; }

        /** tags: the layer first */
        void add(List<Object> tags, long type, In geometry) {
            ByteArrayOutputStream t = new ByteArrayOutputStream(), f = new ByteArrayOutputStream();
            for (int i = 1; i < tags.size(); i += 2) {
                String name = (String) tags.get(i);
                Object value = tags.get(i + 1);
                if (!keys.containsKey(name)) { keys.put(name, keys.size()); byte[] b = name.getBytes(StandardCharsets.UTF_8); put(26, b, 0, b.length, start); }
                if (!values.containsKey(value)) {
                    values.put(value, values.size());
                    ByteArrayOutputStream packed = new ByteArrayOutputStream();
                    if (value instanceof String) { byte[] b = ((String) value).getBytes(StandardCharsets.UTF_8); put(10, b, 0, b.length, packed); }
                    else { packed.write(40); varint((long) (double) (Double) value, packed); }
                    put(34, packed.toByteArray(), 0, packed.size(), start);
                }
                varint(keys.get(name), t);
                varint(values.get(value), t);
            }
            if (t.size() > 0) put(18, t.toByteArray(), 0, t.size(), f);
            f.write(24);
            varint(type, f);
            put(34, geometry.b, geometry.at, geometry.end - geometry.at, f);
            put(18, f.toByteArray(), 0, f.size(), body);
        }

        void write(String name, ByteArrayOutputStream to) {
            ByteArrayOutputStream l = new ByteArrayOutputStream();
            l.write(120);
            l.write(2);
            byte[] b = name.getBytes(StandardCharsets.UTF_8);
            put(10, b, 0, b.length, l);
            l.writeBytes(start.toByteArray());
            l.writeBytes(body.toByteArray());
            l.write(40);
            varint(extent, l);
            put(26, l.toByteArray(), 0, l.size(), to);
        }

        private static void varint(long v, ByteArrayOutputStream to) {
            for (; (v & ~127L) != 0; v >>>= 7) to.write((int) (v & 127 | 128));
            to.write((int) v);
        }

        private static void put(int key, byte[] b, int from, int n, ByteArrayOutputStream to) {
            to.write(key);
            varint(n, to);
            to.write(b, from, n);
        }
    }
}
