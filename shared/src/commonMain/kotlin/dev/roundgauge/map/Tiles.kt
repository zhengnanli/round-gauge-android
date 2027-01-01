package dev.roundgauge.map

import dev.roundgauge.cacheFiles
import dev.roundgauge.log
import dev.roundgauge.now
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM

/** The addresses of the squares on the server of OpenFreeMap */
internal suspend fun openFreeMap(get: Get): (Square) -> String {
    val about = get("https://tiles.openfreemap.org/planet")?.let { if (it.isPacked) it.unpack() else it }?.decodeToString() ?: ""
    val address = Regex("\"tiles\"\\s*:\\s*\\[\\s*\"([^\"]+)\"").find(about)?.groupValues?.get(1) ?: throw IOException("No tile address")
    return { address.replace("{z}", "${it.z}").replace("{x}", "${it.x}").replace("{y}", "${it.y}") }
}

/** Map tiles for the gauge: from the maps on the phone, else from OpenFreeMap if the driver allows it, one at a time, and kept. */
class Tiles(maps: List<Path>, private val get: Get, private val folder: Path = cacheFiles / "tiles") : AutoCloseable {
    private val maps = maps.mapNotNull { try { PmTiles(it) } catch (e: IOException) { log("map: ${e.message}"); null } }
    private val one = Mutex()
    private var address: ((Square) -> String)? = null

    /** No map on the phone */
    val isEmpty get() = maps.isEmpty()

    /** A map with a fault must not hide the others */
    private fun <T : Any> look(ask: (PmTiles) -> T?) = maps.mapNotNull { try { ask(it) } catch (e: IOException) { log("map: ${e.message}"); null } }

    fun onPhone(x: Int, y: Int) = look { it.has(x, y) }.any { it }

    /** Throws IOException when there is none */
    suspend fun load(x: Int, y: Int): TileEncoder {
        val here = look { it.tile(x, y) }
        // Two vector tiles in a row are a vector tile: at the border of two states both files have a part
        return if (here.isNotEmpty()) TileEncoder(x, y, here.reduce(ByteArray::plus)) else one.withLock { fromServer(x, y) }
    }

    private suspend fun fromServer(x: Int, y: Int): TileEncoder {
        val file = folder / "$x-$y.pbf"
        val made = files.metadataOrNull(file)?.lastModifiedAtMillis
        fun kept() = files.read(file) { readByteArray() }
        val data = if (made != null && now() - made < KEEP_MS) kept() else {
            val new = try {
                val to = address ?: openFreeMap(get).also { address = it }
                get(to(Square(x, y)))?.let { if (it.isPacked) it.unpack() else it } ?: ByteArray(0) // open sea
            } catch (e: IOException) {
                if (made == null) throw e
                kept() // old roads are better than none
            }
            files.createDirectories(folder)
            val part = folder / "part"
            files.write(part) { write(new) }
            files.atomicMove(part, file)
            trim()
            new
        }
        return try { TileEncoder(x, y, data) } catch (e: IOException) {
            files.delete(file)
            throw e
        }
    }

    private fun trim() {
        val all = files.list(folder)
        if (all.size > MAX_FILES) all.sortedBy { files.metadata(it).lastModifiedAtMillis }.take(all.size - MAX_FILES).forEach { files.delete(it) }
    }

    override fun close() = maps.forEach { it.close() }

    private companion object {
        val files = FileSystem.SYSTEM
        const val MAX_FILES = 600
        const val KEEP_MS = 30L * 24 * 3600 * 1000
    }
}
