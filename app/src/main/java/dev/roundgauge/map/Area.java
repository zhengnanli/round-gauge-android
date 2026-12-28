package dev.roundgauge.map;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.util.Log;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Adds maps on the phone: an area from OpenFreeMap (the map and the search, no roads for navigation), or files.
 * OpenFreeMap allows 3000 tiles and 50 MB for each download that a person starts, with 4 requests at a time (openfreemap.org/tos).
 */
final class Area {
    private static final int LOW = 8, HIGH = 14, MOST_TILES = 3000, REQUESTS = 4;
    private static final long MOST_BYTES = 50_000_000;
    private static final String AGENT = "RoundGaugeMap/0.3 (offline area)";
    static volatile boolean busy, stop;
    static volatile String state = "";

    private Area() { }

    /** How many tiles the area needs */
    static int count(double south, double west, double north, double east) {
        long n = 0;
        for (int z = LOW; z <= HIGH; z++) { int[] b = box(z, south, west, north, east); n += (long) (b[2] - b[0] + 1) * (b[3] - b[1] + 1); }
        return (int) Math.min(n, Integer.MAX_VALUE);
    }

    static boolean fits(int tiles) { return tiles <= MOST_TILES; }

    private static int[] box(int z, double south, double west, double north, double east) {
        return new int[]{column(west, z), row(north, z), column(east, z), row(south, z)};
    }
    private static int column(double lon, int z) { return Math.max(0, Math.min((1 << z) - 1, (int) Math.floor((lon + 180) / 360 * (1 << z)))); }
    private static int row(double lat, int z) {
        double s = Math.toRadians(Math.max(-85, Math.min(85, lat)));
        return Math.max(0, Math.min((1 << z) - 1, (int) Math.floor((1 - Math.log(Math.tan(s) + 1 / Math.cos(s)) / Math.PI) / 2 * (1 << z))));
    }

    private static void begin(Runnable work, String what) {
        if (busy) return;
        busy = true;
        stop = false;
        state = what;
        new Thread(() -> { try { work.run(); } finally { busy = false; } }, "maps").start();
    }

    static void download(Context c, double south, double west, double north, double east) {
        begin(() -> {
            File part = new File(MapFiles.folder(c), "area-" + System.currentTimeMillis() + ".part");
            try {
                part.mkdirs();
                String done = load(part, south, west, north, east);
                finish(part);
                state = done;
            } catch (Exception e) {
                Log.w("RoundGauge", "area", e);
                MapFiles.delete(part);
                state = stop ? "Stopped" : "The download failed: " + e.getMessage();
            }
        }, "Asking OpenFreeMap");
    }

    private static void finish(File part) throws IOException {
        if (!part.renameTo(new File(part.getPath().replaceFirst("\\.part$", "")))) throw new IOException("The folder cannot be renamed");
        MapFiles.version++;
    }

    private static final class Tile {
        final int z, x, y;
        Tile(int z, int x, int y) { this.z = z; this.x = x; this.y = y; }
    }

    private static String load(File folder, double south, double west, double north, double east) throws Exception {
        List<Tile> want = new ArrayList<>();
        for (int z = LOW; z <= HIGH; z++) {
            int[] b = box(z, south, west, north, east);
            int from = want.size();
            for (int x = b[0]; x <= b[2]; x++) for (int y = b[1]; y <= b[3]; y++) want.add(new Tile(z, x, y));
            // The closest view from the middle outward: the limit may cut the rim
            double mx = (b[0] + b[2]) / 2.0, my = (b[1] + b[3]) / 2.0;
            if (z == HIGH) want.subList(from, want.size()).sort(java.util.Comparator.comparingDouble(t -> Math.hypot(t.x - mx, t.y - my)));
        }
        if (!fits(want.size())) throw new IOException("The area is too large");
        Matcher m = Pattern.compile("\"tiles\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").matcher(new String(unpack(get("https://tiles.openfreemap.org/planet"))));
        if (!m.find()) throw new IOException("No tile address");
        String address = m.group(1);

        Names names = new Names();
        long bytes = 0;
        int done = 0;
        boolean cut = false;
        ExecutorService pool = Executors.newFixedThreadPool(REQUESTS);
        try (PmTiles.Writer out = new PmTiles.Writer(folder)) {
            for (int i = 0; i < want.size() && !cut; i += REQUESTS) {
                List<Future<byte[]>> some = new ArrayList<>();
                List<Tile> group = want.subList(i, Math.min(want.size(), i + REQUESTS));
                for (Tile t : group) some.add(pool.submit(() -> patient(address.replace("{z}", "" + t.z).replace("{x}", "" + t.x).replace("{y}", "" + t.y))));
                for (int k = 0; k < some.size(); k++) {
                    if (stop) throw new IOException("Stopped");
                    byte[] data;
                    try { data = some.get(k).get(); } catch (java.util.concurrent.ExecutionException e) { throw e.getCause() instanceof IOException ? (IOException) e.getCause() : e; }
                    Tile t = group.get(k);
                    done++;
                    if (data.length == 0) continue; // open sea
                    bytes += data.length;
                    out.add(t.z, t.x, t.y, data);
                    if (t.z == HIGH) names.add(t.x, t.y, unpack(data));
                }
                cut = bytes > MOST_BYTES - 2_000_000 && i + REQUESTS < want.size();
                state = String.format(java.util.Locale.US, "Downloading: %d of %d squares, %.1f MB", done, want.size(), bytes / 1e6);
            }
            if (bytes == 0) throw new IOException("There is no map here");
            state = "Saving";
            out.finish(new File(folder, "map.pmtiles"));
        } finally { pool.shutdownNow(); }
        String name = names.save(new File(folder, "places.db"), (south + north) / 2, (west + east) / 2);
        Files.write(new File(folder, "name.txt").toPath(), name.getBytes("UTF-8"));
        return name + String.format(java.util.Locale.US, " is on the phone (%.0f MB)", bytes / 1e6) + (cut ? ". The outer part was left out: one download may have 50 MB. Zoom in and add the rest" : "");
    }

    private static byte[] patient(String address) throws IOException, InterruptedException {
        for (int i = 0; ; i++)
            try { return get(address); } catch (IOException e) {
                if (i == 3 || stop) throw e;
                Thread.sleep(1000L << i);
            }
    }

    /** Packed with gzip, as the map file needs it; empty: no such tile */
    private static byte[] get(String address) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", AGENT);
        c.setRequestProperty("Accept-Encoding", "gzip");
        int code = c.getResponseCode();
        if (code == 204 || code == 404) return new byte[0];
        if (code != 200) { c.disconnect(); throw new IOException("The map server says " + code); }
        byte[] b;
        try (InputStream in = c.getInputStream()) { b = in.readAllBytes(); } // read to the end: the connection is used again
        if (b.length == 0 || "gzip".equals(c.getContentEncoding())) return b;
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(packed)) { z.write(b); }
        return packed.toByteArray();
    }

    private static byte[] unpack(byte[] b) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(b))) { return in.readAllBytes(); }
    }

    /** The names in the tiles, for the search. tools/make_places.py makes the same tables. */
    private static final class Names {
        private static final class Name {
            final String name, kind, sign;
            final double lat, lon;
            Name(String name, String kind, String sign, double lat, double lon) { this.name = name; this.kind = kind; this.sign = sign; this.lat = lat; this.lon = lon; }
        }
        private final List<Name> places = new ArrayList<>(), streets = new ArrayList<>(), towns = new ArrayList<>();
        private final Set<String> seen = new HashSet<>();

        void add(int x, int y, byte[] mvt) {
            TileEncoder t = new TileEncoder(x, y, mvt);
            for (TileEncoder.Named n : t.named) {
                Name p = at(x, y, n.x, n.y, n.name, kind(n.kind), n.sign);
                if (n.town) towns.add(p);
                if (!n.town || seen.add("town " + n.name)) places.add(p);
            }
            for (TileEncoder.Road r : t.roads)
                if (!r.lines.isEmpty() && seen.add(r.name + " " + x / 4 + " " + y / 4)) { int[] l = r.lines.get(0); int i = l.length / 4 * 2; streets.add(at(x, y, l[i], l[i + 1], r.name, "Street", null)); }
        }

        private static Name at(int tx, int ty, int x, int y, String name, String kind, String sign) {
            double wx = (tx + x / 4096.0) / (1 << HIGH), wy = (ty + y / 4096.0) / (1 << HIGH);
            return new Name(name, kind, sign, Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * wy)))), wx * 360 - 180);
        }

        private static String kind(String s) {
            if (s.equals("fuel")) return "Gas station";
            if (s.equals("convenience")) return "Convenience store";
            s = s.replace('_', ' ');
            return s.isEmpty() ? "Place" : s.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + s.substring(1);
        }

        private String town(double lat, double lon) {
            String name = "";
            double best = 1e9, k = Math.cos(Math.toRadians(lat));
            for (Name t : towns) {
                double d = Math.hypot(t.lat - lat, (t.lon - lon) * k) / (t.kind.equals("City") ? 3 : t.kind.equals("Town") ? 1.5 : 1);
                if (d < best) { best = d; name = t.name; }
            }
            return name;
        }

        String save(File f, double lat, double lon) {
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(f, null)) {
                db.rawQuery("PRAGMA journal_mode=OFF", null).close();
                db.beginTransaction();
                db.execSQL("CREATE TABLE place(id INTEGER PRIMARY KEY, name TEXT, detail TEXT, kind TEXT, lat REAL, lon REAL)");
                db.execSQL("CREATE VIRTUAL TABLE words USING fts4(content=\"place\", name, detail, tokenize=unicode61)");
                db.execSQL("CREATE TABLE mark(square INTEGER, sign TEXT, lat REAL, lon REAL)");
                SQLiteStatement place = db.compileStatement("INSERT INTO place(name, detail, kind, lat, lon) VALUES(?, ?, ?, ?, ?)"), mark = db.compileStatement("INSERT INTO mark VALUES(?, ?, ?, ?)");
                List<Name> all = new ArrayList<>(places);
                all.addAll(streets);
                for (Name n : all) {
                    String town = town(n.lat, n.lon);
                    boolean itself = towns.contains(n);
                    place.bindString(1, n.name);
                    place.bindString(2, n.kind.equals("Street") ? town : itself || town.isEmpty() ? n.kind : n.kind + ", " + town);
                    place.bindString(3, n.kind);
                    place.bindDouble(4, n.lat);
                    place.bindDouble(5, n.lon);
                    place.executeInsert();
                    if (n.sign == null || n.sign.equals("parking") || n.sign.equals("school")) continue;
                    mark.bindLong(1, column(n.lon, 12) * 4096L + row(n.lat, 12));
                    mark.bindString(2, n.sign);
                    mark.bindDouble(3, n.lat);
                    mark.bindDouble(4, n.lon);
                    mark.executeInsert();
                }
                db.execSQL("INSERT INTO words(docid, name, detail) SELECT id, name, detail FROM place");
                java.util.Map<String, Integer> often = new java.util.HashMap<>();
                for (Name n : all) for (String w : new HashSet<>(Query.split(n.name))) if (w.length() > 3 && w.matches("\\p{L}+")) often.merge(w, 1, Integer::sum);
                db.execSQL("CREATE TABLE term(word TEXT PRIMARY KEY, n INTEGER) WITHOUT ROWID");
                SQLiteStatement term = db.compileStatement("INSERT INTO term VALUES(?, ?)");
                for (java.util.Map.Entry<String, Integer> e : often.entrySet()) { term.bindString(1, e.getKey()); term.bindLong(2, e.getValue()); term.executeInsert(); }
                db.execSQL("CREATE INDEX mark_square ON mark(square)");
                db.setTransactionSuccessful();
                db.endTransaction();
            }
            new File(f.getPath() + "-journal").delete();
            String t = town(lat, lon);
            return t.isEmpty() ? String.format(java.util.Locale.US, "Area at %.2f, %.2f", lat, lon) : "Around " + t;
        }
    }

    /** Copies files of tools/make_map.sh that were chosen on the phone. */
    static void add(Context c, List<Uri> files) {
        begin(() -> {
            File part = new File(MapFiles.folder(c), "files-" + System.currentTimeMillis() + ".part");
            try {
                part.mkdirs();
                List<String> titles = new ArrayList<>();
                for (Uri u : files) {
                    String name = "";
                    try (android.database.Cursor q = c.getContentResolver().query(u, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                        if (q != null && q.moveToFirst()) name = new File(String.valueOf(q.getString(0))).getName();
                    }
                    boolean map = name.endsWith(".pmtiles");
                    if (!map && !name.equals("routes.tar") && !name.equals("places.db")) throw new IOException(name + " is not a map file (.pmtiles, routes.tar, places.db)");
                    File to = new File(part, name);
                    try (InputStream in = c.getContentResolver().openInputStream(u); OutputStream out = Files.newOutputStream(to.toPath())) {
                        if (in == null) throw new IOException("Cannot read " + name);
                        byte[] b = new byte[1 << 20];
                        long sum = 0;
                        for (int n; (n = in.read(b)) > 0; ) {
                            if (stop) throw new IOException("Stopped");
                            out.write(b, 0, n);
                            state = "Copying " + name + ": " + (sum += n) / 1_000_000 + " MB";
                        }
                    }
                    if (map) { new PmTiles(to).close(); titles.add(MapFiles.title(name)); }
                }
                Files.write(new File(part, "name.txt").toPath(), (titles.isEmpty() ? "Files" : String.join(", ", titles)).getBytes("UTF-8"));
                finish(part);
                state = "The files are on the phone";
            } catch (Exception e) {
                Log.w("RoundGauge", "files", e);
                MapFiles.delete(part);
                state = stop ? "Stopped" : "The files were not added: " + e.getMessage();
            }
        }, "Copying");
    }

    /** What an app that was closed in the middle left behind */
    static void clean(Context c) {
        File folder = MapFiles.folder(c);
        File[] old = busy || folder == null ? null : folder.listFiles(f -> f.isDirectory() && f.getName().endsWith(".part"));
        if (old != null) for (File f : old) MapFiles.delete(f);
    }
}
