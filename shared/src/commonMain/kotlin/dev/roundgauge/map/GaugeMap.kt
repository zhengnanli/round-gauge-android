package dev.roundgauge.map

import dev.roundgauge.ticks
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The map squares that the gauge gets from the phone because its SD card does not have them, and the name of the road there.
 * All of it belongs to the one thread of the scope; only the files are read on others.
 * ask: is this square on the SD card? The answer comes to answer(). send: a square in the form of TileEncoder; taken() says that it arrived
 */
class GaugeMap(private val scope: CoroutineScope, private val ask: (Square) -> Unit, private val send: (Square, ByteArray) -> Unit, private val sendRoad: (String) -> Unit) {
    private var tiles: Tiles? = null
    private val loaded = HashMap<Square, TileEncoder>()
    private val loading = HashSet<Square>()
    private val sent = HashSet<Square>()
    private var queued: Square? = null
    private val onCard = HashMap<Square, Boolean?>() // null: asked, no answer yet
    private var want = emptyList<Square>()
    private var ready = false
    private var road = ""
    private var problem = ""
    private var retryAt = 0L

    /** The place of the car: 0, 0 is in the north and west, and a square of zoom 14 has 4096 units */
    var x = 0.0
        private set
    var y = 0.0
        private set
    var metersPerUnit = 0.5
        private set

    /** For the settings */
    val state get(): String {
        val there = want.count { it in sent || onCard[it] == true }
        return when {
            problem != "" && ticks() < retryAt -> "None: $problem"
            !ready || want.isEmpty() -> ""
            want.all { onCard[it] == true } -> "From the SD card of the gauge"
            else -> "From the phone, $there of ${want.size} squares on the gauge"
        }
    }

    /** The maps on the phone, also after a change. The ones before are closed */
    fun open(new: Tiles) {
        tiles?.close()
        tiles = new
        loaded.clear()
        loading.clear()
        retryAt = 0
        look()
    }

    /** The gauge is there and knows nothing yet, or it is gone */
    fun start(ready: Boolean) {
        this.ready = ready
        onCard.clear()
        road = ""
        lost()
        look()
    }

    /** The gauge has forgotten the squares from the phone */
    fun lost() {
        sent.clear()
        queued = null
    }

    fun place(latitude: Double, longitude: Double) {
        x = (longitude + 180) / 360 * WORLD
        y = Squares.down(latitude) * WORLD
        metersPerUnit = cos(latitude * PI / 180) * 40075016.7 / WORLD
    }

    fun moved(latitude: Double, longitude: Double) {
        place(latitude, longitude)
        look()
        if (!ready || onCard[here] != false) return // the gauge finds the name itself
        val name = loaded[here]?.road(x % UNITS, y % UNITS, 25 / metersPerUnit) ?: ""
        if (name != road) {
            road = name
            sendRoad(name)
        }
    }

    /** From the car to the road under it, in units. 0, 0: none is near */
    fun toRoad(bearing: Double) = loaded[here]?.toRoad(x % UNITS, y % UNITS, bearing, metersPerUnit) ?: (0.0 to 0.0)

    fun answer(s: Square, there: Boolean) {
        onCard[s] = there
        look()
    }

    fun taken(s: Square) {
        if (queued == s) queued = null
        // The gauge keeps the nearest ones; follow what it does
        if (sent.size == GAUGE_TILES) sent -= sent.maxBy(::distance)
        sent += s
        look()
    }

    /** The squares within reach (meters) of some points, latitude and longitude, for example of the next part of the route. Null: they are not all loaded yet */
    fun squares(points: List<Pair<Double, Double>>, reach: Double): List<TileEncoder>? {
        val need = points.flatMapTo(LinkedHashSet()) { (lat, lon) -> around((lon + 180) / 360 * WORLD, Squares.down(lat) * WORLD, reach) }
        // Without a map on the phone, only the squares that the gauge needs come from the internet
        val missing = if (tiles?.isEmpty == false) need.filter { it !in loaded } else emptyList()
        missing.forEach(::load)
        return if (missing.any { it in loading }) null else need.mapNotNull { loaded[it] }
    }

    private val here get() = Square((x / UNITS).toInt(), (y / UNITS).toInt())
    private fun distance(s: Square) = hypot((s.x + 0.5) * UNITS - x, (s.y + 0.5) * UNITS - y)

    private fun around(x: Double, y: Double, meters: Double): List<Square> {
        val r = meters / metersPerUnit
        fun range(v: Double) = ((v - r) / UNITS).toInt().coerceAtLeast(0)..((v + r) / UNITS).toInt().coerceAtMost(LAST)
        return range(x).flatMap { column -> range(y).map { Square(column, it) } }
    }

    private fun look() {
        if (x == 0.0) return // no position yet
        want = around(x, y, REACH_M).sortedBy(::distance)
        loaded.keys.removeAll { distance(it) > 3 * UNITS }
        if (here !in loaded && tiles?.isEmpty == false) load(here) // for toRoad()
        if (!ready) return
        for (s in want) {
            if (s !in onCard) {
                onCard[s] = null
                ask(s)
            }
            if (onCard[s] != false) continue // the gauge has it, or has not answered
            val t = loaded[s]
            if (t == null) load(s) else if (s !in sent && queued == null) { // the nearest first, one at a time
                queued = s
                send(s, t.bytes)
            }
        }
    }

    private fun load(s: Square) {
        val from = tiles ?: return
        if (ticks() < retryAt || !loading.add(s)) return
        scope.launch {
            val found = try { Result.success(withContext(Dispatchers.Default) { from.load(s.x, s.y) }) } catch (e: Exception) {
                if (e is CancellationException) throw e
                Result.failure(e)
            }
            if (from !== tiles) return@launch // the maps have changed
            loading -= s
            found.onSuccess {
                loaded[s] = it
                look()
            }.onFailure {
                problem = it.message ?: "$it"
                retryAt = ticks() + 15_000
            }
        }
    }

    private companion object {
        const val UNITS = 4096
        const val WORLD = 16384.0 * UNITS
        const val LAST = 16383
        const val REACH_M = 900.0 // farther than the gauge shows
        const val GAUGE_TILES = 6 // TILES in main/map.c of the gauge
    }
}
