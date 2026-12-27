package dev.roundgauge.map;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.GZIPInputStream;

/** Reads tiles of zoom 14 from a map file, for the gauge (https://docs.protomaps.com/pmtiles/). main/card.c of the gauge does the same. */
final class PmTiles implements Closeable {
    private static final int ZOOM = 14, MAX_PART = 16 << 20;
    private final RandomAccessFile file;
    private final long leaves, tiles;
    private final boolean packedTables, packedTiles;
    private final byte[] root;

    PmTiles(File f) throws IOException {
        file = new RandomAccessFile(f, "r");
        try {
            byte[] h = new byte[127];
            file.readFully(h);
            ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            if (h[0] != 'P' || h[1] != 'M' || h[7] != 3 || h[97] > 2 || h[98] > 2) throw new IOException("Not a map: " + f.getName());
            leaves = b.getLong(40);
            tiles = b.getLong(56);
            packedTables = h[97] == 2;
            packedTiles = h[98] == 2;
            root = load(b.getLong(8), b.getLong(16), packedTables);
        } catch (IOException | RuntimeException e) {
            file.close();
            throw e instanceof IOException ? (IOException) e : new IOException("Broken map: " + f.getName(), e);
        }
    }

    private byte[] load(long at, long size, boolean packed) throws IOException {
        if (size <= 0 || size > MAX_PART) throw new IOException("Broken map");
        byte[] b = new byte[(int) size];
        file.seek(at);
        file.readFully(b);
        if (!packed) return b;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(b))) { return in.readAllBytes(); }
    }

    /** The tiles are numbered along a Hilbert curve; the lower zooms come first. */
    static long id(int zoom, int x, int y) {
        final int side = 1 << zoom;
        long d = ((1L << 2 * zoom) - 1) / 3;
        for (int s = side / 2; s > 0; s /= 2) {
            int rx = (x & s) > 0 ? 1 : 0, ry = (y & s) > 0 ? 1 : 0;
            d += (long) s * s * ((3 * rx) ^ ry);
            if (ry == 0) {
                if (rx == 1) { x = side - 1 - x; y = side - 1 - y; }
                int t = x;
                x = y;
                y = t;
            }
        }
        return d;
    }

    /** The vector tile, or null: not in this map. */
    byte[] tile(int x, int y) throws IOException {
        long id = id(ZOOM, x, y);
        byte[] table = root;
        for (int depth = 0; depth < 4; depth++) {
            long[] e = find(table, id);
            if (e == null) return null;
            if (e[1] > 0) return id < e[0] + e[1] ? load(tiles + e[3], e[2], packedTiles) : null;
            table = load(leaves + e[3], e[2], packedTables);
        }
        return null;
    }

    /** The last entry that begins at or before the tile: id, run, size, offset. */
    private static long[] find(byte[] table, long id) {
        int[] at = {0};
        int n = (int) varint(table, at), found = -1;
        long[] ids = new long[n], runs = new long[n], sizes = new long[n];
        long last = 0;
        for (int i = 0; i < n; i++) { ids[i] = last += varint(table, at); if (last <= id) found = i; }
        for (int i = 0; i < n; i++) runs[i] = varint(table, at);
        for (int i = 0; i < n; i++) sizes[i] = varint(table, at);
        if (found < 0) return null;
        long offset = 0;
        for (int i = 0; i <= found; i++) {
            long v = varint(table, at);
            offset = v == 0 ? offset + sizes[i - 1] : v - 1;
        }
        return new long[]{ids[found], runs[found], sizes[found], offset};
    }

    private static long varint(byte[] b, int[] at) {
        long v = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            byte c = b[at[0]++];
            v |= (long) (c & 127) << shift;
            if (c >= 0) break;
        }
        return v;
    }

    @Override public void close() throws IOException { file.close(); }

    /** Makes a map file from vector tiles that are packed with gzip. */
    static final class Writer implements Closeable {
        private static final int LEAF = 1000;
        private final File part;
        private final OutputStream data;
        private final java.util.TreeMap<Long, long[]> entries = new java.util.TreeMap<>(); // id: offset, size
        private long at;
        private int low = 99, high;
        private double west = 180, south = 90, east = -180, north = -90;

        Writer(File folder) throws IOException {
            part = new File(folder, "tiles");
            data = new BufferedOutputStream(new FileOutputStream(part));
        }

        void add(int z, int x, int y, byte[] packed) throws IOException {
            data.write(packed);
            entries.put(id(z, x, y), new long[]{at, packed.length});
            at += packed.length;
            low = Math.min(low, z);
            high = Math.max(high, z);
            if (z < ZOOM) return;
            west = Math.min(west, lon(x));
            east = Math.max(east, lon(x + 1));
            north = Math.max(north, lat(y));
            south = Math.min(south, lat(y + 1));
        }

        private static double lon(int x) { return x * 360.0 / (1 << ZOOM) - 180; }
        private static double lat(int y) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2.0 * y / (1 << ZOOM))))); }

        void finish(File to) throws IOException {
            data.close();
            java.util.List<long[]> root = new java.util.ArrayList<>(), some = new java.util.ArrayList<>(); // id, run, size, offset
            ByteArrayOutputStream leaves = new ByteArrayOutputStream();
            int left = entries.size();
            for (java.util.Map.Entry<Long, long[]> e : entries.entrySet()) {
                some.add(new long[]{e.getKey(), 1, e.getValue()[1], e.getValue()[0]});
                if (--left > 0 && some.size() < LEAF) continue;
                byte[] t = table(some);
                root.add(new long[]{some.get(0)[0], 0, t.length, leaves.size()});
                leaves.write(t);
                some.clear();
            }
            StringBuilder layers = new StringBuilder();
            for (String l : "landcover landuse park water waterway building transportation transportation_name place poi".split(" "))
                layers.append(layers.length() == 0 ? "" : ",").append("{\"id\":\"").append(l).append("\",\"fields\":{}}");
            byte[] first = table(root), about = pack(("{\"attribution\":\"OpenFreeMap \u00a9 OpenMapTiles Data from OpenStreetMap\",\"vector_layers\":[" + layers + "]}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            ByteBuffer h = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN);
            long meta = 127 + first.length, leaf = meta + about.length, tiles = leaf + leaves.size();
            h.put("PMTiles".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).put((byte) 3).putLong(127).putLong(first.length).putLong(meta).putLong(about.length).putLong(leaf).putLong(leaves.size())
                    .putLong(tiles).putLong(at).putLong(entries.size()).putLong(entries.size()).putLong(entries.size());
            h.put((byte) 0).put((byte) 2).put((byte) 2).put((byte) 1).put((byte) low).put((byte) high).putInt(e7(west)).putInt(e7(south)).putInt(e7(east)).putInt(e7(north))
                    .put((byte) 12).putInt(e7((west + east) / 2)).putInt(e7((south + north) / 2));
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(to)); InputStream in = new FileInputStream(part)) {
                out.write(h.array());
                out.write(first);
                out.write(about);
                leaves.writeTo(out);
                in.transferTo(out);
            }
        }

        private static int e7(double v) { return (int) Math.round(v * 1e7); }

        private static byte[] pack(byte[] b) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (OutputStream z = new java.util.zip.GZIPOutputStream(out)) { z.write(b); }
            return out.toByteArray();
        }

        private static byte[] table(java.util.List<long[]> all) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            put(out, all.size());
            long last = 0;
            for (long[] e : all) { put(out, e[0] - last); last = e[0]; }
            for (long[] e : all) put(out, e[1]);
            for (long[] e : all) put(out, e[2]);
            for (long[] e : all) put(out, e[3] + 1);
            return pack(out.toByteArray());
        }

        private static void put(ByteArrayOutputStream out, long v) {
            for (; (v & ~127L) != 0; v >>>= 7) out.write((int) (v & 127 | 128));
            out.write((int) v);
        }

        @Override public void close() throws IOException { data.close(); part.delete(); }
    }
}
