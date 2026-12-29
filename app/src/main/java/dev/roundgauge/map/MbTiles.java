package dev.roundgauge.map;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Map files of the kind .mbtiles (https://github.com/mapbox/mbtiles-spec), with the layers of OpenMapTiles or Shortbread */
final class MbTiles {
    private static final int LOW = 5, HIGH = 14, GROUP = 32;

    private MbTiles() { }

    private static final class Made {
        int z, x, y;
        byte[] packed;    // empty: nothing of use
        TileEncoder tile; // with the names, for the closest zoom
    }

    /** Makes map.pmtiles, and places.db with the names for the search, in a folder. Area.stop ends it */
    static void convert(File file, File folder) throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(2, Runtime.getRuntime().availableProcessors() - 2));
        Area.state = "Making the map and the search";
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS); PmTiles.Writer out = new PmTiles.Writer(folder)) {
            final boolean shortbread = shortbread(db);
            long all = number(db, "SELECT count(*) FROM tiles WHERE zoom_level BETWEEN " + LOW + " AND " + HIGH), done = 0;
            Area.Names names = new Area.Names();
            boolean any = false;
            List<Future<Made>> some = new ArrayList<>();
            for (int z = LOW; z <= HIGH; z++) {
                // By column and row: a long answer of SQLite is read again from its start for each window of 2 MB
                for (long column = number(db, "SELECT min(tile_column) FROM tiles WHERE zoom_level = " + z); column >= 0; column = number(db, "SELECT min(tile_column) FROM tiles WHERE zoom_level = " + z + " AND tile_column > " + column))
                    for (long row = -1; ; ) {
                        int n = 0;
                        try (Cursor c = db.rawQuery("SELECT tile_row, tile_data FROM tiles WHERE zoom_level = " + z + " AND tile_column = " + column + " AND tile_row > " + row + " ORDER BY tile_row LIMIT " + GROUP, null)) {
                            for (; c.moveToNext(); n++) {
                                Made m = new Made();
                                m.z = z;
                                m.x = (int) column;
                                row = c.getLong(0);
                                m.y = (1 << z) - 1 - (int) row; // the rows count from the south
                                byte[] data = c.getBlob(1);
                                some.add(pool.submit(() -> make(m, data, shortbread)));
                            }
                        }
                        boolean last = n < GROUP;
                        while (some.size() > (last ? 4 * GROUP : 2 * GROUP)) { any |= take(some.remove(0).get(), out, names); done++; }
                        if (Area.stop) throw new IOException("Stopped");
                        Area.state = String.format(Locale.US, "Making the map and the search: %d%%", 95 * done / Math.max(1, all));
                        if (last) break;
                    }
            }
            for (Future<Made> f : some) any |= take(f.get(), out, names);
            if (!any) throw new IOException("This map has no streets: it needs the zoom 14");
            Area.state = "Saving";
            out.finish(new File(folder, "map.pmtiles"));
            names.save(new File(folder, "places.db"), 0, 0);
        } catch (SQLiteException e) {
            throw new IOException("This is not a map", e);
        } catch (InterruptedException e) {
            throw new IOException("Stopped", e);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException ? (IOException) e.getCause() : new IOException("Broken map", e.getCause());
        } finally { pool.shutdownNow(); }
    }

    private static boolean take(Made m, PmTiles.Writer out, Area.Names names) throws IOException {
        if (m.packed.length == 0) return false;
        out.add(m.z, m.x, m.y, m.packed);
        if (m.tile != null) names.add(m.x, m.y, m.tile);
        return m.z == HIGH;
    }

    private static Made make(Made m, byte[] d, boolean shortbread) throws IOException {
        if (d.length > 2 && d[0] == 0x1f && (d[1] & 255) == 0x8b) d = Area.unpack(d);
        if (shortbread) d = Shortbread.openMapTiles(d);
        if (d.length == 0) { m.packed = d; return m; }
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (java.io.OutputStream z = new java.util.zip.GZIPOutputStream(packed)) { z.write(d); }
        m.packed = packed.toByteArray();
        if (m.z == HIGH) m.tile = new TileEncoder(m.x, m.y, d);
        return m;
    }

    /** -1: nothing */
    private static long number(SQLiteDatabase db, String ask) {
        try (Cursor c = db.rawQuery(ask, null)) { return c.moveToFirst() && !c.isNull(0) ? c.getLong(0) : -1; }
    }

    private static boolean shortbread(SQLiteDatabase db) throws IOException {
        Boolean is = null;
        try (Cursor c = db.rawQuery("SELECT value FROM metadata WHERE name = 'json'", null)) {
            if (c.moveToFirst()) {
                Set<String> ids = new HashSet<>();
                JSONArray layers = new JSONObject(c.getString(0)).getJSONArray("vector_layers");
                for (int i = 0; i < layers.length(); i++) ids.add(layers.getJSONObject(i).getString("id"));
                is = Shortbread.is(ids);
            }
        } catch (JSONException e) { throw new IOException("The description of this map cannot be read", e); }
        if (is == null) throw new IOException("This map has neither the layers of OpenMapTiles nor those of Shortbread");
        return is;
    }
}
