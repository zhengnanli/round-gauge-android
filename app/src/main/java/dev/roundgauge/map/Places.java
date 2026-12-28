package dev.roundgauge.map;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Finds places, streets and addresses on the phone (tools/make_places.py makes the file). */
final class Places implements AutoCloseable {
    static final class Place {
        final String name, detail;
        final double lat, lon;
        Place(String name, String detail, double lat, double lon) { this.name = name; this.detail = detail; this.lat = lat; this.lon = lon; }
    }

    private final List<SQLiteDatabase> all = new ArrayList<>();

    Places(List<File> files) {
        for (File f : files)
            try { all.add(SQLiteDatabase.openDatabase(f.getPath(), null, SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)); }
            catch (android.database.sqlite.SQLiteException e) { android.util.Log.w("RoundGauge", "places", e); }
    }

    /** The places that fit best. Fixes a word with a typing fault when nothing fits. */
    List<Place> find(String text, double lat, double lon) {
        List<Place> found = look(new Query(text), lat, lon);
        String less = found.isEmpty() ? new Query(text).shorter() : null;
        if (less != null) found = look(new Query(text = less), lat, lon);
        if (!found.isEmpty()) return found;
        if (text.contains(",")) { // Name, 12 Main St, Town, State
            Place p = named(text, lat, lon, false);
            if (p != null) return List.of(p);
        }
        String other = spelled(new Query(text));
        return other == null ? found : look(new Query(other), lat, lon);
    }

    /** The house on each street that fits the rest of the search. Without such a house, the streets. */
    private void houses(Query q, double lat, double lon, List<Place> found, java.util.Map<Place, Double> score) {
        String number = q.words.get(0);
        Query rest = new Query(String.join(" ", q.words.subList(1, q.words.size())));
        if (rest.matches.isEmpty()) return;
        List<String> values = new ArrayList<>(rest.matches);
        StringBuilder some = new StringBuilder();
        for (int i = 0; i < values.size(); i++) some.append(i == 0 ? "" : " UNION ").append("SELECT docid FROM words WHERE words MATCH ?");
        String near = String.format(Locale.US, " ORDER BY (p.lat - %1$.6f) * (p.lat - %1$.6f) + (p.lon - %2$.6f) * (p.lon - %2$.6f) * %3$.6f LIMIT 100", lat, lon, Math.pow(Math.cos(Math.toRadians(lat)), 2));
        String streets = " WHERE p.kind = 'Street' AND p.id IN (" + some + ")" + near;
        for (SQLiteDatabase db : all) try {
            boolean there = false;
            try (Cursor c = db.rawQuery("SELECT p.name, p.detail, d.lat / 1e5, d.lon / 1e5 FROM place p JOIN door d ON d.street = p.id AND d.number = '" + number + "'" + streets, values.toArray(new String[0]))) {
                while (c.moveToNext()) { there = true; add(new Place(number + " " + c.getString(0), c.getString(1), c.getDouble(2), c.getDouble(3)), "Address", q, lat, lon, found, score); }
            }
            if (!there && found.isEmpty()) try (Cursor c = db.rawQuery("SELECT p.name, p.detail, p.lat, p.lon FROM place p" + streets, values.toArray(new String[0]))) {
                while (c.moveToNext()) add(new Place(c.getString(0), c.getString(1) + "  \u00b7  number " + number + " is not known", c.getDouble(2), c.getDouble(3)), "Street", rest, lat, lon, found, score);
            }
        } catch (android.database.sqlite.SQLiteException e) { // a file without the houses by street
            android.util.Log.w("RoundGauge", "houses", e);
        }
    }

    private static void add(Place p, String kind, Query q, double lat, double lon, List<Place> found, java.util.Map<Place, Double> score) {
        found.add(p);
        score.put(p, q.score(p.name, kind, Route.meters(lat, lon, p.lat, p.lon)));
    }

    /** The place of a name with its address, as Google Maps writes them. near: the point is close to it. Null: not on the phone */
    Place named(String text, double lat, double lon, boolean near) {
        String[] parts = text.split("\\s*,\\s*");
        Place door = null;
        String title = parts[0];
        for (int i = 0; i < parts.length && door == null; i++) {
            if (!parts[i].matches("\\d+\\w? .*")) continue;
            if (i == 0) title = "";
            List<Place> doors = look(new Query(parts[i] + (i + 1 < parts.length ? " " + parts[i + 1] : "")), lat, lon);
            if (doors.isEmpty() && near) doors = look(new Query(parts[i]), lat, lon);
            if (!doors.isEmpty() && (!near || Route.meters(lat, lon, doors.get(0).lat, doors.get(0).lon) < 10000)) door = doors.get(0);
        }
        if (title.isEmpty()) return door;
        if (door != null) { lat = door.lat; lon = door.lon; }
        for (Place p : look(new Query(title), lat, lon))
            if (door == null && !near || Route.meters(lat, lon, p.lat, p.lon) < (door != null ? 400 : 10000)) return p;
        return door == null ? null : new Place(title, door.name + ", " + door.detail, door.lat, door.lon);
    }

    private List<Place> look(Query q, double lat, double lon) {
        List<Place> found = new ArrayList<>();
        if (q.matches.isEmpty()) return found;
        StringBuilder some = new StringBuilder();
        for (int i = 0; i < q.matches.size(); i++) some.append(i == 0 ? "" : " UNION ").append("SELECT docid FROM words WHERE words MATCH ?");
        // The nearest ones, addresses last: a street of 500 houses must not hide the rest. The best of them are chosen below.
        String sql = String.format(Locale.US, "SELECT name, detail, kind, lat, lon FROM place WHERE name IS NOT NULL AND id IN (%4$s) ORDER BY kind = 'City' DESC, "
                + "((lat - %1$.6f) * (lat - %1$.6f) + (lon - %2$.6f) * (lon - %2$.6f) * %3$.6f) * CASE kind WHEN 'Address' THEN 400 WHEN 'Street' THEN 9 ELSE 1 END LIMIT 300",
                lat, lon, Math.pow(Math.cos(Math.toRadians(lat)), 2), some);
        java.util.Map<Place, Double> score = new java.util.HashMap<>();
        for (SQLiteDatabase db : all) try (Cursor c = db.rawQuery(sql, q.matches.toArray(new String[0]))) {
            while (c.moveToNext()) {
                add(new Place(c.getString(0), c.getString(1), c.getDouble(3), c.getDouble(4)), c.getString(2), q, lat, lon, found, score);
            }
        }
        if (q.number && q.words.size() > 1) houses(q, lat, lon, found, score);
        found.sort(java.util.Comparator.comparingDouble(score::get));
        List<Place> once = new ArrayList<>(); // the map may have a place twice, as a point and as a building
        for (Place p : found) {
            boolean twin = false;
            for (Place o : once) twin |= o.name.equals(p.name) && Route.meters(p.lat, p.lon, o.lat, o.lon) < 60;
            if (!twin && once.size() < 30) once.add(p);
        }
        return once;
    }

    /** The search with the word that has a typing fault put right; null: no idea */
    private String spelled(Query q) {
        for (int i = 0; i < q.words.size(); i++) {
            String typed = q.words.get(i), best = null;
            if (typed.length() < 4 || !typed.matches("\\p{L}+")) continue;
            int least = 9, often = 0;
            boolean known = false;
            for (SQLiteDatabase db : all) try (Cursor c = db.rawQuery("SELECT word, n FROM term WHERE word >= ? AND word < ?", new String[]{typed.substring(0, 1), typed.substring(0, 1) + "\uffff"})) {
                while (c.moveToNext()) {
                    String w = c.getString(0);
                    int f = Query.faults(typed, w), n = c.getInt(1);
                    if (f == 0) known = true;
                    if (f < least || f == least && f < 9 && n > often) { least = f; often = n; best = w; }
                }
            } catch (android.database.sqlite.SQLiteException e) { // a file from before the words
                android.util.Log.w("RoundGauge", "words", e);
            }
            if (!known && best != null) return q.with(i, best);
        }
        return null;
    }

    /** The towns and quarters, for areaAt(). It reads the whole file: a few seconds. */
    List<Place> areas() {
        List<Place> found = new ArrayList<>();
        for (SQLiteDatabase db : all) try (Cursor c = db.rawQuery("SELECT name, kind, lat, lon FROM place WHERE kind IN ('City', 'Town', 'Village', 'Suburb', 'Neighbourhood') AND name IS NOT NULL", null)) {
            while (c.moveToNext()) found.add(new Place(c.getString(0), c.getString(1), c.getDouble(2), c.getDouble(3)));
        }
        return found;
    }

    /** The town or the quarter that this place belongs to: the nearest middle, for its size. Null: none */
    static Place areaAt(List<Place> areas, double lat, double lon) {
        Place best = null;
        double least = 1;
        for (Place p : areas) {
            if (Math.abs(p.lat - lat) > 0.12) continue;
            double size = p.detail.equals("City") ? 10000 : p.detail.equals("Town") ? 5000 : p.detail.equals("Suburb") ? 2500 : p.detail.equals("Village") ? 2000 : 1000;
            double d = Route.meters(p.lat, p.lon, lat, lon) / size;
            if (d < 1 && (size < 1500 ? d * 0.5 : d) < least) { least = size < 1500 ? d * 0.5 : d; best = p; } // a quarter goes before its city
        }
        return best;
    }

    /** The markers in some map squares of zoom 12, as GeoJSON */
    String marks(int west, int north, int east, int south) {
        StringBuilder text = new StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[");
        for (SQLiteDatabase db : all)
            for (int x = west; x <= east; x++) try (Cursor c = db.rawQuery("SELECT sign, lat, lon FROM mark WHERE square BETWEEN " + (x * 4096 + north) + " AND " + (x * 4096 + south), null)) {
                while (c.moveToNext())
                    text.append(text.charAt(text.length() - 1) == '[' ? "" : ",").append("{\"type\":\"Feature\",\"properties\":{\"sign\":\"").append(c.getString(0))
                            .append("\",\"order\":").append(-TileEncoder.BLIPS.indexOf(c.getString(0))).append("},\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
                            .append(c.getDouble(2)).append(',').append(c.getDouble(1)).append("]}}");
            } catch (android.database.sqlite.SQLiteException e) { // a file from before the markers
                android.util.Log.w("RoundGauge", "marks", e);
                break;
            }
        return text.append("]}").toString();
    }

    @Override public void close() { for (SQLiteDatabase db : all) db.close(); }
}
