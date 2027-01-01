package dev.roundgauge.map

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import okio.Buffer
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM
import okio.buffer
import okio.use

/**
 * Reads tiles of zoom 14 from a map file (https://docs.protomaps.com/pmtiles/). main/card.c of the gauge does the same.
 * Several threads may ask at the same time: each question names its place in the file. Throws IOException when the file is not usable.
 */
class PmTiles(private val path: Path) : AutoCloseable {
    private val file = FileSystem.SYSTEM.openReadOnly(path)
    private val size: Long
    private val leaves: Long
    private val tiles: Long
    private val packedTables: Boolean
    private val packedTiles: Boolean
    private val root: ByteArray
    /** The area of the map */
    val bounds: Squares

    init {
        try {
            size = file.size()
            if (size < HEADER) throw notUsable("no map")
            val h = Buffer().write(read(0, HEADER))
            val start = h.readUtf8(7)
            val version = h.readByte().toInt()
            if (start != "PMTiles" || version != 3) throw notUsable("no map")
            val (rootAt, rootSize) = longs(h)
            longs(h) // the description
            val (leavesAt, leavesSize) = longs(h)
            val (tilesAt, tilesSize) = longs(h)
            leaves = leavesAt
            tiles = tilesAt
            if (leavesAt > size - leavesSize || tilesAt > size - tilesSize) throw notUsable("only a part of the file is there")
            h.skip(25)
            val tables = h.readByte().toInt()
            val packing = h.readByte().toInt()
            if (tables !in 0..2 || packing !in 0..2) throw notUsable("its compression is not known")
            packedTables = tables == 2
            packedTiles = packing == 2
            h.skip(3)
            val (west, south, east, north) = List(4) { h.readIntLe() / 1e7 }
            bounds = Squares(south, west, north, east)
            root = load(rootAt, rootSize, packedTables)
        } catch (e: IOException) {
            file.close()
            throw e
        }
    }

    private fun longs(h: Buffer) = h.readLongLe() to h.readLongLe()
    private fun notUsable(why: String) = IOException("${path.name} is not usable: $why")

    private fun read(at: Long, n: Int): ByteArray {
        val source = try { file.source(at) } catch (e: IllegalStateException) { throw IOException("${path.name} is closed", e) }
        return source.buffer().use { it.readByteArray(n.toLong()) }
    }

    private fun load(at: Long, n: Long, packed: Boolean): ByteArray {
        if (n !in 1..MAX_PART || at < 0 || at > size - n) throw notUsable("it is damaged")
        val b = read(at, n.toInt())
        return if (packed) b.unpack() else b
    }

    private class Entry(val id: Long, val run: Long, val size: Long, val offset: Long) // run 0: it leads to another table

    fun has(x: Int, y: Int) = find(x, y) != null

    /** The vector tile, or null: not in this map. */
    fun tile(x: Int, y: Int) = find(x, y)?.let { load(tiles + it.offset, it.size, packedTiles) }

    private fun find(x: Int, y: Int): Entry? {
        val id = id(Squares.HIGH, x, y)
        var table = root
        repeat(4) {
            val e = find(table, id) ?: return null
            if (e.run > 0) return e.takeIf { id < e.id + e.run }
            table = load(leaves + e.offset, e.size, packedTables)
        }
        return null
    }

    /** The last entry that begins at or before the tile */
    private fun find(table: ByteArray, id: Long): Entry? {
        val r = Fields(table)
        val n = r.varint()
        if (n !in 0..table.size) throw notUsable("it is damaged")
        var last = 0L
        val ids = LongArray(n.toInt()) { last += r.varint(); last }
        val found = ids.indexOfLast { it <= id }
        if (found < 0) return null
        val runs = LongArray(ids.size) { r.varint() }
        val sizes = LongArray(ids.size) { r.varint() }
        var offset = 0L
        for (i in 0..found) {
            val v = r.varint()
            offset = if (v > 0) v - 1 else if (i > 0) offset + sizes[i - 1] else 0
        }
        return Entry(ids[found], runs[found], sizes[found], offset)
    }

    override fun close() = file.close()

    companion object {
        private const val HEADER = 127
        private const val MAX_PART = 16L shl 20

        /** The tiles are numbered along a Hilbert curve; the lower zooms come first. */
        fun id(zoom: Int, tileX: Int, tileY: Int): Long {
            val side = 1 shl zoom
            var x = tileX
            var y = tileY
            var d = ((1L shl 2 * zoom) - 1) / 3
            var s = side / 2
            while (s > 0) {
                val rx = if (x and s > 0) 1 else 0
                val ry = if (y and s > 0) 1 else 0
                d += s.toLong() * s * (3 * rx xor ry)
                if (ry == 0) {
                    if (rx == 1) {
                        x = side - 1 - x
                        y = side - 1 - y
                    }
                    x = y.also { y = x }
                }
                s /= 2
            }
            return d
        }
    }

    /** Makes a map file from vector tiles that are packed with gzip. */
    class Writer(folder: Path) : AutoCloseable {
        private class Place(val offset: Long, val size: Int)

        private val part = folder / "tiles"
        private val data = FileSystem.SYSTEM.sink(part).buffer()
        private val entries = HashMap<Long, Place>()
        private var at = 0L
        private var low = 99
        private var high = 0
        // The squares of the closest zoom
        private var west = 0
        private var east = 0
        private var north = 0
        private var south = 0

        fun add(s: Square, packed: ByteArray) {
            data.write(packed)
            entries[id(s.z, s.x, s.y)] = Place(at, packed.size)
            at += packed.size
            if (entries.size == 1 || s.z > high) {
                west = s.x
                east = s.x
                north = s.y
                south = s.y
            }
            low = min(low, s.z)
            high = max(high, s.z)
            if (s.z < high) return
            west = min(west, s.x)
            east = max(east, s.x)
            north = min(north, s.y)
            south = max(south, s.y)
        }

        /** source: who made the data, for the description of the file */
        fun finish(to: Path, source: String) {
            data.close()
            val leaves = Bytes()
            val root = entries.keys.sorted().chunked(LEAF) { ids ->
                val t = table(ids.map { id -> entries.getValue(id).let { Entry(id, 1, it.size.toLong(), it.offset) } })
                Entry(ids[0], 0, t.size.toLong(), leaves.size.toLong()).also { leaves.put(t) }
            }
            val layers = "landcover landuse park water waterway building transportation transportation_name place poi".split(' ').joinToString(",") { "{\"id\":\"$it\",\"fields\":{}}" }
            val first = table(root)
            val about = "{\"attribution\":\"$source\",\"vector_layers\":[$layers]}".encodeToByteArray().pack()
            val meta = HEADER.toLong() + first.size
            val leaf = meta + about.size
            val n = entries.size.toLong()
            FileSystem.SYSTEM.write(to) {
                writeUtf8("PMTiles").writeByte(3)
                for (v in listOf(HEADER.toLong(), first.size.toLong(), meta, about.size.toLong(), leaf, leaves.size.toLong(), leaf + leaves.size, at, n, n, n)) writeLongLe(v)
                for (v in listOf(0, 2, 2, 1, low, high)) writeByte(v)
                val left = Squares.longitude(west.toDouble(), high)
                val right = Squares.longitude(east + 1.0, high)
                val below = Squares.latitude(south + 1.0, high)
                val above = Squares.latitude(north.toDouble(), high)
                for (v in listOf(left, below, right, above)) writeIntLe(e7(v))
                writeByte(12).writeIntLe(e7((left + right) / 2)).writeIntLe(e7((below + above) / 2))
                write(first).write(about).write(leaves.done())
                FileSystem.SYSTEM.source(part).use { writeAll(it) }
            }
        }

        private fun e7(degrees: Double) = (degrees * 1e7).roundToLong().toInt()

        private fun table(all: List<Entry>): ByteArray {
            val out = Bytes()
            out.varint(all.size.toLong())
            var last = 0L
            for (e in all) {
                out.varint(e.id - last)
                last = e.id
            }
            for (e in all) out.varint(e.run)
            for (e in all) out.varint(e.size)
            for (e in all) out.varint(e.offset + 1)
            return out.done().pack()
        }

        /** Takes away the file that it worked with */
        override fun close() {
            data.close()
            FileSystem.SYSTEM.delete(part)
        }

        private companion object { const val LEAF = 1000 }
    }
}
