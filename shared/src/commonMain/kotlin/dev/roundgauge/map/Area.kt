package dev.roundgauge.map

import dev.roundgauge.downloadFolder
import dev.roundgauge.fixed
import dev.roundgauge.freeSpace
import dev.roundgauge.log
import dev.roundgauge.map.MapFiles.Companion.kind
import dev.roundgauge.mapFolder
import dev.roundgauge.now
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okio.Buffer
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.Source
import okio.buffer
import okio.use

/** A second try would not help: the server does not have the file, the phone is full, or the driver has turned the internet off */
class Hopeless(message: String) : IOException(message)

/**
 * What a server answers to the question for a file. length: the bytes that come now, null: it does not say it.
 * version: "Last-Modified", else "ETag": a mirror may have its own ETag for the same file. read: the next bytes, like a stream; below 1 at the end
 */
class Answer(val code: Int, val length: Long?, val version: String?, val read: suspend (ByteArray) -> Int)

/** Opens the file at an address from a byte on (Range), gives the answer to use, and closes the connection. A new one for each call:
 * some servers of Geofabrik refuse a file that the others have. Throws IOException, and Hopeless when the internet is off */
typealias Open = suspend (address: String, from: Long, use: suspend (Answer) -> Unit) -> Unit

/** The bytes at an address, or null: the server has none (204, 404). Throws IOException, and Hopeless when the internet is off */
typealias Get = suspend (address: String) -> ByteArray?

/**
 * Adds maps on the phone: an area from OpenFreeMap or a whole state from Geofabrik (the map and the search, no roads for navigation), or files. One at a time.
 * OpenFreeMap allows 3000 tiles and 50 MB for each download that a person starts, with 4 requests at a time (openfreemap.org/tos).
 * split: the words of a name, as the search splits them. load: for a download that is not complete
 */
class Area(
    private val scope: CoroutineScope, private val get: Get, private val open: Open, private val split: (String) -> List<String>,
    private val folder: Path? = mapFolder, private val load: Path? = downloadFolder,
) {
    val busy: StateFlow<Boolean> field = MutableStateFlow(false)
    /** What it does, or how it ended, for the driver */
    val state: StateFlow<String> field = MutableStateFlow("")
    private var work: Job? = null

    fun stop() { work?.cancel() }

    /** The driver has read how it ended */
    fun forget() { if (!busy.value) state.value = "" }

    /** What an app that was closed in the middle left behind */
    fun clean() {
        if (!busy.value && folder != null) files.listOrNull(folder).orEmpty().filter { it.name.endsWith(".part") }.forEach { files.deleteRecursively(it) }
    }

    /** make fills a new folder, and says how it ended */
    private fun begin(kind: String, first: String, stopped: String = "Stopped", failed: String = "The download failed", make: suspend (Path) -> String) {
        if (!busy.compareAndSet(expect = false, update = true)) return
        state.value = first
        work = scope.launch(Dispatchers.Default) {
            try {
                val to = (folder ?: throw IOException(NO_STORAGE)) / "$kind-${now()}"
                val part = "$to.part".toPath()
                try {
                    files.createDirectories(part)
                    val end = make(part)
                    files.atomicMove(part, to)
                    MapFiles.changed()
                    state.value = end
                } finally { files.deleteRecursively(part) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log("$kind: $e")
                state.value = "$failed: ${e.message}"
            }
        }.apply {
            invokeOnCompletion {
                if (it is CancellationException) state.value = stopped
                busy.value = false
            }
        }
    }

    /** A map file at some address. megabytes: 0 when it is not known */
    data class State(val name: String, val address: String, val megabytes: Int = 0) {
        val kind get() = address.substringAfterLast('.').lowercase()
    }

    /** Downloads a map file and makes a map of it. A download that stopped goes on where it was */
    fun download(s: State) = begin("state", "Asking ${host(s.address)}", "Stopped. The next start goes on from here") { part ->
        val load = load ?: throw IOException(NO_STORAGE)
        val file = load / "${s.address.hashCode().toUInt().toString(16)}.${s.kind}"
        files.createDirectories(load)
        for (f in files.list(load)) if (!f.name.startsWith(file.name)) files.delete(f) // of another map
        fetch(s.address, file)
        make(s, file, part).also { files.deleteRecursively(load) }
    }

    /** Makes a map of a file that the phone has downloaded in its own way, and takes the file away */
    fun keep(s: State, file: Path) = begin("state", MAKING) { part -> make(s, file, part).also { files.delete(file) } }

    private suspend fun make(s: State, file: Path, part: Path): String {
        if (s.kind == "mbtiles") {
            convert(file, part)
            // The one before. The app in Swift had its files in the folder itself
            val old = listOf("pmtiles", "db").map { part.parent!! / "${s.name}.$it" }
            if (old.all(files::exists)) old.forEach { files.delete(it) }
            for (p in MapFiles(folder).packs) if (p.name == s.name && p.folder?.name?.startsWith("state-") == true) files.deleteRecursively(p.folder)
        } else {
            if (!MapFiles.isGood(file)) throw IOException("The file is damaged, or no map file")
            files.atomicMove(file, part / (PLAIN[s.kind] ?: "map.pmtiles"))
        }
        files.write(part / NAME) { writeUtf8(s.name) }
        return "${s.name} is on the phone"
    }

    private suspend fun convert(file: Path, part: Path) {
        state.value = MAKING
        MbTiles.convert(file, part, split) { state.value = "$MAKING: ${(100 * it).toInt()}%" }
    }

    private suspend fun fetch(address: String, file: Path) {
        val part = "$file.part".toPath() // complete only when it has its name
        val version = "$file.version".toPath() // of that part: the rest must not come from a newer file
        var tries = 0
        while (!files.exists(file)) try {
            var have = files.metadataOrNull(part)?.size ?: 0
            open(address, have) { a ->
                if (a.code == 404) throw Hopeless("The server does not have this file")
                if (a.code == 416 || a.code == 206 && a.version != null && files.exists(version) && files.read(version) { readUtf8() } != a.version) {
                    files.delete(part)
                    throw IOException("The file has changed")
                }
                if (a.code != 200 && a.code != 206) throw IOException("The server says ${a.code}")
                if (a.code == 200) {
                    have = 0
                    files.write(version) { writeUtf8(a.version ?: "") }
                }
                val all = a.length?.let { have + it }
                if (all != null && freeSpace(file.parent!!) < 2 * all) throw Hopeless("The phone needs ${2 * all / 1_000_000_000} GB of free space")
                (if (a.code == 206) files.appendingSink(part) else files.sink(part)).buffer().use { out ->
                    val b = ByteArray(1 shl 17)
                    var shown = 0L
                    while (true) {
                        val n = a.read(b)
                        currentCoroutineContext().ensureActive()
                        if (n < 1) break
                        out.write(b, 0, n)
                        have += n
                        tries = 0
                        if (have - shown > 500_000) {
                            shown = have
                            state.value = "Downloading: ${have / 1_000_000}${if (all == null) "" else " of ${all / 1_000_000}"} MB"
                        }
                    }
                }
                if (all != null && have < all) throw IOException("The connection was lost")
            }
            files.atomicMove(part, file)
        } catch (e: Hopeless) { throw e } catch (e: IOException) {
            if (++tries > 8) throw e
            log("download, try $tries: $e")
            state.value = "${host(address)} does not answer. Trying again"
            delay(1500L * tries)
        }
    }

    private fun host(address: String) = address.substringAfter("://").substringBefore('/')

    /** The squares of an area from OpenFreeMap */
    fun download(area: Squares) = begin("area", "Asking OpenFreeMap") { part ->
        if (!area.fits) throw IOException("The area is too large")
        val want = area.all
        val address = openFreeMap(get)
        val names = Names(split)
        var bytes = 0L
        var done = 0
        var cut = false
        PmTiles.Writer(part).use { out ->
            for (group in want.chunked(REQUESTS)) {
                val all = coroutineScope { group.map { async { patient(address(it)) } }.awaitAll() }
                for ((s, data) in group.zip(all)) {
                    done++
                    if (data == null || data.isEmpty()) continue // open sea
                    val packed = if (data.isPacked) data else data.pack()
                    bytes += packed.size
                    out.add(s, packed)
                    if (s.z == Squares.HIGH) names.add(s.x, s.y, TileEncoder(s.x, s.y, if (data.isPacked) data.unpack() else data))
                }
                state.value = "Downloading: $done of ${want.size} squares, ${(bytes / 1e6).fixed(1)} MB"
                cut = bytes > MOST_BYTES - 2_000_000 && done < want.size
                if (cut) break
            }
            if (bytes == 0L) throw IOException("There is no map here")
            state.value = "Saving"
            out.finish(part / "map.pmtiles", "OpenFreeMap © OpenMapTiles Data from OpenStreetMap")
        }
        names.save(part / "places.db")
        val lat = (area.south + area.north) / 2
        val lon = (area.west + area.east) / 2
        val town = names.town(lat, lon)
        val name = if (town == "") "Area at ${lat.fixed(2)}, ${lon.fixed(2)}" else "Around $town"
        files.write(part / NAME) { writeUtf8(name) }
        "$name is on the phone (${max(1.0, bytes / 1e6).fixed(0)} MB)" + if (cut) ". The outer part was left out: one download may have 50 MB. Zoom in and add the rest" else ""
    }

    private suspend fun patient(address: String): ByteArray? {
        for (i in 0..2) try { return get(address) } catch (e: Hopeless) { throw e } catch (_: IOException) { delay(1000L shl i) }
        return get(address)
    }

    /** A file that the driver chose. open: its bytes */
    class Chosen(val name: String, val open: () -> Source)

    /** Copies map files that were chosen on the phone. They become one map */
    fun add(chosen: List<Chosen>) = begin("files", "Copying", failed = "The files were not added") { part ->
        val titles = mutableListOf<String>()
        for (c in chosen) {
            val name = c.name.substringAfterLast('/')
            val to = part / (PLAIN[name.toPath().kind] ?: name)
            if (to.kind !in KINDS) throw IOException("$name is not a map file (.pmtiles, .mbtiles, .db, .tar)")
            if (to.kind == "mbtiles" && chosen.size > 1) throw IOException("Choose a file .mbtiles alone")
            copy(c, name, to)
            if (to.kind == "mbtiles") {
                convert(to, part)
                files.delete(to)
            } else if (!MapFiles.isGood(to)) throw IOException("$name is damaged, or no map file")
            if (to.name !in PLAIN.values) titles += MapFiles.title(name.replace(SCHEMA, ""))
        }
        files.write(part / NAME) { writeUtf8(titles.joinToString(", ").ifEmpty { "Files" }) }
        "The files are on the phone"
    }

    private suspend fun copy(from: Chosen, name: String, to: Path) = from.open().use { source ->
        files.write(to) {
            val b = Buffer()
            var sum = 0L
            while (true) {
                val n = source.read(b, 1L shl 20)
                currentCoroutineContext().ensureActive()
                if (n < 0) break
                write(b, n)
                sum += n
                state.value = "Copying $name: ${sum / 1_000_000} MB"
            }
        }
    }

    companion object {
        private val files = FileSystem.SYSTEM
        private const val REQUESTS = 4
        private const val MOST_BYTES = 50_000_000
        private const val NAME = "name.txt"
        private const val MAKING = "Making the map and the search"
        private const val NO_STORAGE = "The storage of the phone is not there"
        private const val SCHEMA = "-shortbread-1.0"
        val KINDS = MapFiles.KINDS + "mbtiles"
        private val PLAIN = mapOf("db" to "places.db", "tar" to "routes.tar") // of a folder only one can be used

        const val WEBSITE = "https://download.geofabrik.de/north-america/us.html"

        /** The files of Geofabrik (https://download.geofabrik.de), with their sizes in MB in December 2026. That of Alaska has 30 GB: too much. */
        val STATES = ("Alabama 277, Arizona 263, Arkansas 142, California 855, Colorado 298, Connecticut 114, Delaware 34, District of Columbia 20, " +
            "Florida 670, Georgia 409, Hawaii 176, Idaho 218, Illinois 366, Indiana 250, Iowa 194, Kansas 149, Kentucky 246, Louisiana 172, " +
            "Maine 155, Maryland 281, Massachusetts 308, Michigan 675, Minnesota 445, Mississippi 136, Missouri 332, Montana 190, Nebraska 133, " +
            "Nevada 208, New Hampshire 104, New Jersey 234, New Mexico 158, New York 849, North Carolina 527, North Dakota 119, Ohio 383, " +
            "Oklahoma 193, Oregon 273, Pennsylvania 362, Puerto Rico 41, Rhode Island 46, South Carolina 223, South Dakota 84, Tennessee 218, " +
            "Texas 863, Utah 147, Vermont 78, Virgin Islands=us-virgin-islands 4, Virginia 570, Washington 354, West Virginia 321, " +
            "Wisconsin 360, Wyoming 126").split(", ").map { s ->
            val names = s.substringBeforeLast(' ')
            val path = names.substringAfter('=').lowercase().replace(' ', '-')
            State(names.substringBefore('='), "https://download.geofabrik.de/north-america/us/$path/$path$SCHEMA.mbtiles", s.substringAfterLast(' ').toInt())
        }

        /** A map file at any address: .mbtiles, .pmtiles, places.db or routes.tar. Null: the address is none */
        fun at(address: String): State? {
            val m = Regex("https://[^/]+/(?:.*/)?([^/?]+)\\.(?:mbtiles|pmtiles|db|tar)", RegexOption.IGNORE_CASE).matchEntire(address.trim()) ?: return null
            return State(MapFiles.title(m.groupValues[1].replace(SCHEMA, "") + "."), m.value)
        }
    }
}
