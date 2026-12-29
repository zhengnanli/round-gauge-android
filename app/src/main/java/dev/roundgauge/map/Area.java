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
 * Adds maps on the phone: an area from OpenFreeMap or a whole state from Geofabrik (the map and the search, no roads for navigation), or files.
 * OpenFreeMap allows 3000 tiles and 50 MB for each download that a person starts, with 4 requests at a time (openfreemap.org/tos).
 */
final class Area {
    private static final int LOW = 8, HIGH = 14, MOST_TILES = 3000, REQUESTS = 4;
    private static final long MOST_BYTES = 50_000_000;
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

    static final class State {
        final String name, address;
        final int megabytes;
        State(String name, String address, int megabytes) { this.name = name; this.address = address; this.megabytes = megabytes; }
    }

    /** The files of Geofabrik (https://download.geofabrik.de), with their sizes in MB in December 2026. That of Alaska has 30 GB: too much. */
    static final List<State> STATES = new ArrayList<>();
    static {
        for (String s : ("Alabama 277, Arizona 263, Arkansas 142, California 855, Colorado 298, Connecticut 114, Delaware 34, District of Columbia 20, "
                + "Florida 670, Georgia 409, Hawaii 176, Idaho 218, Illinois 366, Indiana 250, Iowa 194, Kansas 149, Kentucky 246, Louisiana 172, "
                + "Maine 155, Maryland 281, Massachusetts 308, Michigan 675, Minnesota 445, Mississippi 136, Missouri 332, Montana 190, Nebraska 133, "
                + "Nevada 208, New Hampshire 104, New Jersey 234, New Mexico 158, New York 849, North Carolina 527, North Dakota 119, Ohio 383, "
                + "Oklahoma 193, Oregon 273, Pennsylvania 362, Puerto Rico 41, Rhode Island 46, South Carolina 223, South Dakota 84, Tennessee 218, "
                + "Texas 863, Utah 147, Vermont 78, Virgin Islands=us-virgin-islands 4, Virginia 570, Washington 354, West Virginia 321, "
                + "Wisconsin 360, Wyoming 126").split(", ")) {
            int cut = s.lastIndexOf(' ');
            String[] names = s.substring(0, cut).split("=");
            String path = names[names.length - 1].toLowerCase(java.util.Locale.ROOT).replace(' ', '-');
            STATES.add(new State(names[0], "https://download.geofabrik.de/north-america/us/" + path + "/" + path + "-shortbread-1.0.mbtiles", Integer.parseInt(s.substring(cut + 1))));
        }
    }

    /** A map file at any address: .mbtiles, .pmtiles, places.db or routes.tar. Null: the address is none */
    static State at(String address) {
        Matcher m = Pattern.compile("^https://[^/]+/(?:.*/)?([^/?]+)\\.(mbtiles|pmtiles|db|tar)$").matcher(address.trim());
        return m.find() ? new State(MapFiles.title(m.group(1).replace("-shortbread-1.0", "") + ".pmtiles"), address.trim(), 0) : null;
    }

    /** Downloads a map file and makes a map of it. A download that stopped goes on where it was */
    static void download(Context c, State s) {
        begin(() -> {
            File part = new File(MapFiles.folder(c), "state-" + System.currentTimeMillis() + ".part"), load = new File(c.getExternalFilesDir(null), "download");
            try {
                String kind = s.address.substring(s.address.lastIndexOf('.') + 1);
                File file = new File(load, Integer.toHexString(s.address.hashCode()) + "." + kind);
                load.mkdirs();
                File[] old = load.listFiles(f -> !f.equals(file)); // of another map
                if (old != null) for (File f : old) f.delete();
                fetch(c, s, file);
                part.mkdirs();
                if (kind.equals("mbtiles")) MbTiles.convert(file, part);
                else {
                    File to = new File(part, kind.equals("pmtiles") ? "map.pmtiles" : kind.equals("db") ? "places.db" : "routes.tar");
                    if (kind.equals("pmtiles")) new PmTiles(file).close();
                    if (!file.renameTo(to)) throw new IOException("The file cannot be moved");
                }
                Files.write(new File(part, "name.txt").toPath(), s.name.getBytes("UTF-8"));
                MapFiles.delete(load);
                for (MapFiles.Pack p : new MapFiles(c).packs) if (p.own && p.name().equals(s.name) && p.folder.getName().startsWith("state-") && kind.equals("mbtiles")) MapFiles.delete(p.folder); // the one before
                finish(part);
                state = s.name + " is on the phone";
            } catch (Exception e) {
                Log.w("RoundGauge", "state", e);
                MapFiles.delete(part);
                state = stop ? "Stopped. The next start goes on from here" : "The download failed: " + e.getMessage();
            }
        }, "Asking " + Uri.parse(s.address).getHost());
    }

    private static void fetch(Context c, State s, File file) throws IOException, InterruptedException {
        File part = new File(file.getPath() + ".part"); // complete only when it has its name
        for (int tries = 0; !file.exists(); ) {
            long have = part.length(), all;
            HttpURLConnection h = Internet.open(c, s.address, "Download of a map file", null, true);
            try {
                h.setReadTimeout(30000);
                h.setRequestProperty("Accept-Encoding", "identity");
                h.setRequestProperty("Connection", "close"); // some servers of Geofabrik refuse a file that the others have: each try finds another one
                if (have > 0) h.setRequestProperty("Range", "bytes=" + have + "-");
                int code = h.getResponseCode();
                if (code == 404) throw new java.io.FileNotFoundException("The server does not have this file");
                if (code == 416) { part.delete(); throw new IOException("The file has changed"); }
                if (code != 200 && code != 206) throw new IOException("The server says " + code);
                if (code == 200) have = 0;
                all = h.getContentLengthLong() < 0 ? 0 : have + h.getContentLengthLong();
                if (all > 0 && part.getParentFile().getUsableSpace() < 2 * all) throw new java.io.FileNotFoundException("The phone needs " + 2 * all / 1_000_000_000 + " GB of free space");
                try (InputStream in = h.getInputStream(); OutputStream out = new java.io.FileOutputStream(part, code == 206)) {
                    byte[] b = new byte[1 << 17];
                    long shown = 0;
                    for (int n; (n = in.read(b)) > 0; ) {
                        if (stop) throw new IOException("Stopped");
                        out.write(b, 0, n);
                        have += n;
                        tries = 0;
                        if (have - shown > 500_000) { shown = have; state = "Downloading: " + have / 1_000_000 + (all > 0 ? " of " + all / 1_000_000 : "") + " MB"; }
                    }
                }
                if (have < all) throw new IOException("The connection was lost");
                if (!part.renameTo(file)) throw new java.io.FileNotFoundException("The file cannot be renamed");
            } catch (java.io.FileNotFoundException | Internet.Off e) {
                throw e;
            } catch (IOException e) {
                if (stop || ++tries > 8) throw e;
                Log.w("RoundGauge", "download, try " + tries, e);
                state = h.getURL().getHost() + " does not answer. Trying again";
                Thread.sleep(1500L * tries);
            } finally { h.disconnect(); }
        }
    }

    static void download(Context c, double south, double west, double north, double east) {
        begin(() -> {
            File part = new File(MapFiles.folder(c), "area-" + System.currentTimeMillis() + ".part");
            try {
                part.mkdirs();
                String done = load(c, part, south, west, north, east);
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

    private static String load(Context c, File folder, double south, double west, double north, double east) throws Exception {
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
        Matcher m = Pattern.compile("\"tiles\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").matcher(new String(unpack(get(c, "https://tiles.openfreemap.org/planet"))));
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
                for (Tile t : group) some.add(pool.submit(() -> patient(c, address.replace("{z}", "" + t.z).replace("{x}", "" + t.x).replace("{y}", "" + t.y))));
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

    private static byte[] patient(Context c, String address) throws IOException, InterruptedException {
        for (int i = 0; ; i++)
            try { return get(c, address); } catch (IOException e) {
                if (i == 3 || stop) throw e;
                Thread.sleep(1000L << i);
            }
    }

    /** Packed with gzip, as the map file needs it; empty: no such tile */
    private static byte[] get(Context any, String address) throws IOException {
        HttpURLConnection c = Internet.open(any, address, "Download of an area", Internet.place(java.net.URI.create(address).getPath()), true);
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

    static byte[] unpack(byte[] b) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(b))) { return in.readAllBytes(); }
    }

    /** The names in the tiles, for the search. tools/make_places.py makes the same tables. */
    static final class Names {
        static final class Name {
            final String name, kind, sign;
            final double lat, lon;
            Name(String name, String kind, String sign, double lat, double lon) { this.name = name; this.kind = kind; this.sign = sign; this.lat = lat; this.lon = lon; }
        }
        private final List<Name> places = new ArrayList<>(), streets = new ArrayList<>(), towns = new ArrayList<>();
        private final Set<String> seen = new HashSet<>();

        void add(int x, int y, byte[] mvt) { add(x, y, new TileEncoder(x, y, mvt)); }

        void add(int x, int y, TileEncoder t) {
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

        // A state has thousands of towns, and hundreds of thousands of places
        private static final double CELL = 0.5; // degrees
        private final java.util.Map<Long, List<Name>> near = new java.util.HashMap<>();
        private static long cell(double lat, double lon) { return (long) Math.floor(lat / CELL) * 100000 + (long) Math.floor(lon / CELL); }

        private List<Name> townsAround(double lat, double lon) {
            if (towns.size() < 300) return towns;
            return near.computeIfAbsent(cell(lat, lon), c -> {
                List<Name> some = new ArrayList<>();
                double south = Math.floor(lat / CELL) * CELL, west = Math.floor(lon / CELL) * CELL;
                for (Name t : towns) if (t.lat > south - CELL && t.lat < south + 2 * CELL && t.lon > west - CELL && t.lon < west + 2 * CELL) some.add(t);
                return some.isEmpty() ? towns : some;
            });
        }

        private String town(double lat, double lon) {
            String name = "";
            double best = 1e9, k = Math.cos(Math.toRadians(lat));
            for (Name t : townsAround(lat, lon)) {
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
                Set<Name> own = new HashSet<>(towns);
                all.addAll(streets);
                for (Name n : all) {
                    String town = town(n.lat, n.lon);
                    boolean itself = own.contains(n);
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

    /** Copies map files that were chosen on the phone. */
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
                    boolean map = name.endsWith(".pmtiles"), raw = name.endsWith(".mbtiles");
                    if (!map && !raw && !name.endsWith(".tar") && !name.endsWith(".db")) throw new IOException(name + " is not a map file (.pmtiles, .mbtiles, .db, .tar)");
                    if (raw && files.size() > 1) throw new IOException("Choose a file .mbtiles alone");
                    File to = new File(part, map || raw ? name : name.endsWith(".tar") ? "routes.tar" : "places.db");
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
                    if (raw) { MbTiles.convert(to, part); to.delete(); titles.add(MapFiles.title(name.replace("-shortbread-1.0", "").replace(".mbtiles", ".pmtiles"))); }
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
