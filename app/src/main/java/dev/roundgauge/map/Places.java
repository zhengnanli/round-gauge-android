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

    /** The nearest places that have all words; the last word may be incomplete. */
    List<Place> find(String text, double lat, double lon) {
        List<Place> found = new ArrayList<>();
        StringBuilder words = new StringBuilder();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) if (!w.isEmpty()) words.append(w).append("* ");
        if (words.length() == 0) return found;
        // A place with just this name first, then by distance
        String far = String.format(Locale.US, "(lat - %1$.6f) * (lat - %1$.6f) + (lon - %2$.6f) * (lon - %2$.6f) * %3$.6f",
                lat, lon, Math.pow(Math.cos(Math.toRadians(lat)), 2));
        for (SQLiteDatabase db : all) try (Cursor c = db.rawQuery("SELECT name, detail, lat, lon FROM place WHERE id IN (SELECT docid FROM words WHERE words MATCH ?) "
                + "ORDER BY kind IN ('City', 'Town') AND name = ? COLLATE NOCASE DESC, " + far + " LIMIT 30", new String[]{words.toString().trim(), text.trim()})) {
            while (c.moveToNext()) found.add(new Place(c.getString(0), c.getString(1), c.getDouble(2), c.getDouble(3)));
        }
        if (all.size() < 2) return found;
        found.sort(java.util.Comparator.comparing((Place p) -> !(p.name.equalsIgnoreCase(text.trim()) && (p.detail.equals("City") || p.detail.equals("Town"))))
                .thenComparingDouble(p -> Route.meters(lat, lon, p.lat, p.lon)));
        List<Place> once = new ArrayList<>(); // two maps may have the same place
        for (Place p : found) {
            boolean twin = false;
            for (Place q : once) twin |= q.name.equals(p.name) && Route.meters(p.lat, p.lon, q.lat, q.lon) < 40;
            if (!twin && once.size() < 30) once.add(p);
        }
        return once;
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
