package dev.roundgauge.map;

import java.io.*;
import java.net.HttpURLConnection;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** Map tiles for the gauge: from the maps on the phone, else from OpenFreeMap if the driver allows it, one at a time, and kept. */
final class Tiles {
    private static final int MAX_FILES = 600;
    private static final long KEEP_MS = 30L * 24 * 3600 * 1000;
    private final File folder;
    private final java.util.List<PmTiles> maps = new java.util.ArrayList<>();
    private String template;
    private final android.content.Context context;

    Tiles(android.content.Context c, java.util.List<File> files) {
        context = c;
        for (File f : files) try { maps.add(new PmTiles(f)); } catch (IOException e) { android.util.Log.w("RoundGauge", "map", e); }
        folder = new File(c.getCacheDir(), "tiles");
        folder.mkdirs();
    }

    boolean onPhone(int x, int y) {
        for (PmTiles m : maps) try { if (m.tile(x, y) != null) return true; } catch (IOException e) { android.util.Log.w("RoundGauge", "map", e); }
        return false;
    }

    TileEncoder load(int x, int y) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream(); // two vector tiles in a row are a vector tile
        for (PmTiles m : maps) {
            byte[] t = m.tile(x, y);
            if (t != null) all.write(t);
        }
        if (all.size() > 0) return new TileEncoder(x, y, all.toByteArray());
        File f = new File(folder, x + "-" + y + ".pbf");
        byte[] data;
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < KEEP_MS) data = Files.readAllBytes(f.toPath());
        else {
            try {
                if (template == null) {
                    Matcher m = Pattern.compile("\"tiles\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").matcher(new String(get("https://tiles.openfreemap.org/planet", null)));
                    if (!m.find()) throw new IOException("No tile address");
                    template = m.group(1);
                }
                data = get(template.replace("{z}", "14").replace("{x}", "" + x).replace("{y}", "" + y), Internet.place("/14/" + x + "/" + y + ".pbf"));
            } catch (IOException e) {
                if (!f.exists()) throw e;
                data = Files.readAllBytes(f.toPath()); // old roads are better than none
            }
            File part = new File(folder, "part");
            Files.write(part.toPath(), data);
            if (!part.renameTo(f)) part.delete();
            trim();
        }
        try {
            return new TileEncoder(x, y, data);
        } catch (RuntimeException e) {
            f.delete();
            throw new IOException("Broken tile", e);
        }
    }

    private void trim() {
        File[] all = folder.listFiles();
        if (all == null || all.length <= MAX_FILES) return;
        java.util.Arrays.sort(all, java.util.Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < all.length - MAX_FILES; i++) all[i].delete();
    }

    private byte[] get(String address, String what) throws IOException {
        HttpURLConnection c = Internet.open(context, address, "Map squares for the gauge", what, Internet.map);
        try {
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (c.getResponseCode() == 204 || c.getResponseCode() == 404) return new byte[0]; // open sea
            if (c.getResponseCode() != 200) throw new IOException("Map server says " + c.getResponseCode());
            InputStream in = c.getInputStream();
            if ("gzip".equals(c.getContentEncoding())) in = new GZIPInputStream(in);
            return in.readAllBytes();
        } finally {
            c.disconnect();
        }
    }
}
