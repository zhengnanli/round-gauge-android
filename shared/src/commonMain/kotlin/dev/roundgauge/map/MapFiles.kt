package dev.roundgauge.map

import dev.roundgauge.Database
import dev.roundgauge.mapFolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM
import okio.buffer
import okio.use

/**
 * The maps on the phone: files in the folder itself, and one folder more for each set that was added later (tools/install_maps.sh, or a download).
 * This is how they were when it was made: make a new one after a change, or when files may have come over USB or from the Files app of the iPhone.
 */
class MapFiles(folder: Path? = mapFolder) {
    /** Files that belong together: .pmtiles for the map, .db for the search, .tar with the roads for routes. folder: only for these files. made: ms since 1970 */
    data class Pack(val name: String, val files: List<Path>, val folder: Path?, val bytes: Long, val made: Long) {
        val maps get() = files.filter { it.kind == "pmtiles" }
        val places get() = files.filter { it.kind == "db" }
        val routes get() = files.filter { it.kind == "tar" }
    }

    /** Files with the right name that are damaged, copied only in part, or something else. The app does not use them */
    val unusable: List<Path> field = mutableListOf()
    val packs: List<Pack>
    val maps get() = packs.flatMap { it.maps }
    val places get() = packs.flatMap { it.places }
    val routes get() = packs.flatMap { it.routes }

    init {
        val folders = folder?.let { files.listOrNull(it) }.orEmpty().filter { it.isFolder && !it.name.endsWith(".part") }
        packs = if (folder == null) emptyList() else inside(folder).toPacks() + folders.sorted().mapNotNull { f ->
            val name = try { files.read(f / "name.txt") { readUtf8() }.trim() } catch (_: IOException) { f.name }
            inside(f).ifEmpty { null }?.let { pack(name, it, f) }
        }
    }

    private fun inside(folder: Path) = files.listOrNull(folder).orEmpty().filter { f ->
        if (f.isFolder || f.kind !in KINDS) return@filter false
        isGood(f).also { if (!it) unusable += f }
    }.sorted()

    /** In the folder itself, those with the same name belong together. places.db and routes.tar of tools/make_map.sh belong to the maps that have none of their own */
    private fun List<Path>.toPacks(): List<Pack> {
        val sets = groupBy { it.name.substringBeforeLast('.') }
        val (shared, own) = sets.entries.partition { (name, all) -> name == "places" || name == "routes" || all.all { it.kind == "pmtiles" } }
        val tools = if (shared.any { it.key == "places" || it.key == "routes" }) listOf(shared.flatMap { it.value }) else shared.map { it.value }
        return (tools + own.map { it.value }).filter { it.isNotEmpty() }.map { all ->
            pack(all.filter { it.kind == "pmtiles" }.ifEmpty { all }.joinToString(", ") { title(it.name) }, all, null)
        }
    }

    private fun pack(name: String, all: List<Path>, folder: Path?): Pack {
        val about = all.mapNotNull { files.metadataOrNull(it) }
        return Pack(name, all, folder, about.sumOf { it.size ?: 0 }, about.maxOf { it.lastModifiedAtMillis ?: 0 })
    }

    companion object {
        private val files = FileSystem.SYSTEM
        val KINDS = listOf("pmtiles", "db", "tar")
        private val counter = MutableStateFlow(0)
        /** Counts the changes that the app makes */
        val version: StateFlow<Int> = counter.asStateFlow()
        internal fun changed() = counter.update { it + 1 }

        internal val Path.kind get() = name.substringAfterLast('.', "")
        private val Path.isFolder get() = files.metadataOrNull(this)?.isDirectory == true

        /** The name of a map from that of its file */
        fun title(file: String) = file.substringBeforeLast('.').replace('-', ' ').replaceFirstChar { it.uppercase() }

        /** Is this a file that the app can use? Quick: it looks at the start of the file and at its size */
        fun isGood(file: Path) = try {
            when (file.kind) {
                "pmtiles" -> PmTiles(file).close()
                "db" -> Database(file).use { db -> db.each("SELECT id FROM place LIMIT 1") } // SQLite compares the size in the file with that of the file
                "tar" -> files.source(file).buffer().use { s ->
                    s.skip(257)
                    if (s.readUtf8(5) != "ustar") throw IOException("no tar")
                }
                else -> throw IOException("no map file")
            }
            true
        } catch (_: IOException) { false }

        fun delete(pack: Pack) {
            if (pack.folder != null) delete(pack.folder) else pack.files.forEach { files.delete(it) }
            changed()
        }

        internal fun delete(folder: Path) = files.deleteRecursively(folder)
    }
}
