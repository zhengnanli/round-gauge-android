package dev.roundgauge.map

import dev.roundgauge.Database
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Path

/** Map files of the kind .mbtiles (https://github.com/mapbox/mbtiles-spec), with the layers of OpenMapTiles or Shortbread */
object MbTiles {
    private const val LOW = 5
    private const val GROUP = 128
    private val workers = Dispatchers.Default.limitedParallelism(6) // most phones have 8: the rest is for the map and the gauge

    /** packed: empty when nothing in it is of use. tile: with the names, for the closest zoom */
    private class Made(val at: Square, val packed: ByteArray, val tile: TileEncoder?)

    /** Makes map.pmtiles, and places.db with the names for the search, in a folder. progress: from 0 to 1 */
    suspend fun convert(file: Path, folder: Path, split: (String) -> List<String>, progress: (Double) -> Unit): Unit = withContext(workers) {
        Database(file).use { db ->
            val shortbread = layers(db) == Shortbread.Layers.SHORTBREAD
            val zooms = "FROM tiles WHERE zoom_level BETWEEN $LOW AND ${Squares.HIGH}"
            var all = 0L
            db.each("SELECT count(*) $zooms") { all = it.getLong(0) }
            PmTiles.Writer(folder).use { out ->
                val names = Names(split)
                var done = 0
                var any = false
                val some = mutableListOf<Pair<Square, ByteArray>>()
                suspend fun work() {
                    val made = coroutineScope { some.map { (at, data) -> async { make(at, data, shortbread) } }.awaitAll() }
                    for (m in made) if (m.packed.isNotEmpty()) {
                        out.add(m.at, m.packed)
                        m.tile?.let { names.add(m.at.x, m.at.y, it) }
                        any = any || m.at.z == Squares.HIGH
                    }
                    done += some.size
                    some.clear()
                    progress(0.95 * done / all)
                }
                // No ORDER BY: without an index, SQLite would copy the whole file to sort it. The writer sorts what must be sorted
                db.each("SELECT zoom_level, tile_column, tile_row, tile_data $zooms") { r ->
                    val z = r.getLong(0).toInt()
                    val x = r.getLong(1)
                    val y = (1L shl z) - 1 - r.getLong(2) // the rows count from the south
                    if (x shr z == 0L && y shr z == 0L && !r.isNull(3)) some += Square(x.toInt(), y.toInt(), z) to r.getBlob(3)
                    if (some.size == GROUP) work()
                }
                if (some.isNotEmpty()) work()
                if (!any) throw IOException("This map has no streets: it needs the zoom 14")
                out.finish(folder / "map.pmtiles", "© OpenStreetMap contributors")
                names.save(folder / "places.db")
            }
        }
        progress(1.0)
    }

    private fun make(at: Square, data: ByteArray, shortbread: Boolean): Made {
        val raw = if (data.isPacked) data.unpack() else data
        val d = if (shortbread) Shortbread.openMapTiles(raw) else raw
        return if (d.isEmpty()) Made(at, d, null) else Made(at, d.pack(), if (at.z == Squares.HIGH) TileEncoder(at.x, at.y, d) else null)
    }

    private fun layers(db: Database): Shortbread.Layers {
        var json = ""
        try { db.each("SELECT value FROM metadata WHERE name = 'json'") { json = it.getText(0) } } catch (e: IOException) { throw IOException("This is not a map", e) }
        return Shortbread.layers(json) ?: throw IOException("This map has neither the layers of OpenMapTiles nor those of Shortbread")
    }
}
