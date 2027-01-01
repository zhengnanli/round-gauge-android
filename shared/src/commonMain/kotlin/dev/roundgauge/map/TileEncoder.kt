package dev.roundgauge.map

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns an OpenMapTiles vector tile (z14, 4096 units wide) into the short form that the gauge draws.
 * main/mvt.c of the gauge does the same for the SD card.
 *
 * Output: x, y (u16 little endian), then features sorted by kind: kind (u8), parts (varint), and for
 * each part the point count (varint) and the points (zigzag varint steps; the pen starts at 0, 0). A place has one point.
 */
class TileEncoder(tileX: Int, tileY: Int, mvt: ByteArray) {
    /** A named road, for the street name under the map. The lines are x, y, x, y ... */
    class Road(val name: String, val lines: List<IntArray>)

    /** A place or a town with a name, for the search. sign: null for none */
    class Named(val name: String, val kind: String, val sign: String?, val town: Boolean, val x: Int, val y: Int)

    val named: List<Named> field = mutableListOf()
    val roads: List<Road> field = mutableListOf()
    /** All roads for cars */
    val lines: List<IntArray> field = mutableListOf()
    val bytes: ByteArray

    init {
        val byKind = List(KINDS) { mutableListOf<ByteArray>() }
        val r = Fields(mvt)
        while (r.more) {
            val key = r.key()
            if (key == 26) layer(r.sub(), byKind) else r.skip(key)
        }
        val out = Bytes()
        for (v in intArrayOf(tileX, tileX shr 8, tileY, tileY shr 8)) out.byte(v)
        // Buildings fill what the roads leave, the large ones first
        byKind[BUILDING].sortByDescending { it.size }
        var size = 4 + byKind.sumOf { all -> all.sumOf { it.size } } - byKind[BUILDING].sumOf { it.size }
        for ((kind, all) in byKind.withIndex()) for (f in all) {
            if (kind == BUILDING) {
                size += f.size
                if (size > MAX_BYTES) break
            }
            if (out.size + f.size <= MAX_BYTES) out.put(f)
        }
        bytes = out.done()
    }

    private fun layer(r: Fields, byKind: List<MutableList<ByteArray>>) {
        var name = ""
        val keys = mutableListOf<String>()
        val values = mutableListOf<Any?>()
        val features = mutableListOf<Fields>()
        while (r.more) when (val key = r.key()) {
            10 -> name = r.string()
            18 -> features += r.sub()
            26 -> keys += r.string()
            34 -> values += value(r.sub())
            else -> r.skip(key)
        }
        if (name !in LAYERS) return
        val towns = name == "place"
        val points = towns || name == "poi"
        for (f in features) {
            val tags = HashMap<String, Any?>()
            var type = 0
            var geometry: Fields? = null
            while (f.more) when (val key = f.key()) {
                18 -> {
                    val t = f.sub()
                    while (t.more) {
                        val k = t.varint().toInt()
                        val v = t.varint().toInt()
                        if (k in keys.indices && v in values.indices) tags[keys[k]] = values[v]
                    }
                }
                24 -> type = f.varint().toInt()
                34 -> geometry = f.sub()
                else -> f.skip(key)
            }
            if (geometry == null || type < 2 != points) continue
            val parts = geometry(geometry)
            if (name == "transportation_name") {
                (tags["name"] ?: tags["ref"])?.let { roads += Road(it.toString(), parts) }
            } else if (points) {
                if (parts.isNotEmpty()) place(parts[0][0], parts[0][1], tags, towns, byKind)
            } else {
                val kind = kind(name, tags) ?: continue
                if (kind >= SERVICE && type == 2) lines += parts
                if (kind <= BUILDING == (type == 3)) encode(kind, parts)?.let { byKind[kind] += it }
            }
        }
    }

    private fun place(x: Int, y: Int, tags: Map<String, Any?>, town: Boolean, byKind: List<MutableList<ByteArray>>) {
        if (x !in 0..4095 || y !in 0..4095) return // the tile beside has it
        val c = tags["class"].toString()
        val name = tags["name"]?.toString()
        val sub = tags["subclass"]?.toString()
        val sign = if (sub == "charging_station") if (name != null && "Tesla" in name) "tesla" else "charge" // its class is fuel
            else if (town) null else CLASSES[c]
        if (name != null && (!town || c == "city" || c == "town" || c == "village")) named += Named(name, if (town) c else sub ?: c, sign, town, x, y)
        if (sign == null || sign == "parking" && name == null) return // too many lots
        val kind = PLACES + BLIPS.indexOf(sign)
        val out = Bytes()
        for (v in intArrayOf(kind, 1, 1, 2 * x, 2 * y)) out.varint(v.toLong())
        byKind[kind] += out.done()
    }

    /** The nearest road with a name, or "". The place and the distance are in units, from the corner of this tile */
    fun road(x: Double, y: Double, within: Double): String {
        var best = within
        var name = ""
        for (r in roads) for (l in r.lines) for (i in 0..l.size - 4 step 2) {
            val d = distance(x, y, l[i].toDouble(), l[i + 1].toDouble(), l[i + 2].toDouble(), l[i + 3].toDouble())
            if (d < best) {
                best = d
                name = r.name
            }
        }
        return name
    }

    /** From the car to the road under it, x and y in units (to_road() in main/map.c of the gauge). A road in another direction counts as farther away */
    fun toRoad(x: Double, y: Double, bearing: Double, metersPerUnit: Double): Pair<Double, Double> {
        val near = 18 / metersPerUnit
        val turned = 14 / metersPerUnit
        val east = sin(bearing * PI / 180)
        val south = -cos(bearing * PI / 180)
        var best = near + turned
        var found = 0.0 to 0.0
        for (l in lines) for (i in 0..l.size - 4 step 2) {
            val dx = l[i + 2].toDouble() - l[i]
            val dy = l[i + 3].toDouble() - l[i + 1]
            val l2 = dx * dx + dy * dy
            if (l2 == 0.0) continue
            val a = (((x - l[i]) * dx + (y - l[i + 1]) * dy) / l2).coerceIn(0.0, 1.0)
            val ox = l[i] + a * dx - x
            val oy = l[i + 1] + a * dy - y
            val far = hypot(ox, oy)
            val cost = far + turned * abs(east * dy - south * dx) / sqrt(l2)
            if (far < near && cost < best) {
                best = cost
                found = ox to oy
            }
        }
        return found
    }

    companion object {
        const val GREEN = 0
        const val WATER = 1
        const val BUILDING = 2
        const val STREAM = 3
        const val RAIL = 4
        const val SERVICE = 5
        const val MINOR = 6
        const val TERTIARY = 7
        const val SECONDARY = 8
        const val PRIMARY = 9
        const val LINK = 10
        const val TRUNK = 11
        const val MOTORWAY = 12
        const val PLACES = 13

        /** The markers in the order of main/blips.h of the gauge: the later ones are more important. */
        val BLIPS = listOf("parking", "school", "shop", "sight", "bar", "cafe", "food", "lodging", "car", "grocery",
            "pharmacy", "fire", "fuel", "charge", "tesla", "police", "hospital", "bank")
        private val KINDS = PLACES + BLIPS.size

        /** The marker for each class of place in the map. */
        val CLASSES = ("bank=bank atm=bank hospital=hospital police=police fuel=fuel fire_station=fire pharmacy=pharmacy " +
            "grocery=grocery car=car lodging=lodging restaurant=food fast_food=food cafe=cafe ice_cream=cafe bakery=cafe bar=bar beer=bar " +
            "stadium=sight museum=sight theatre=sight cinema=sight attraction=sight castle=sight zoo=sight shop=shop clothing_store=shop " +
            "alcohol_shop=shop school=school college=school university=school parking=parking").split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
        const val MAX_BYTES = 48 * 1024 // about 5 s over Bluetooth; main/map.h of the gauge has the same limit
        private val LAYERS = setOf("landcover", "water", "waterway", "building", "transportation", "transportation_name", "poi", "place")

        private fun kind(layer: String, tags: Map<String, Any?>): Int? {
            val c = tags["class"]
            val ramp = tags["ramp"] == 1L
            return when (layer) {
                "landcover" -> if (c == "wood" || c == "grass") GREEN else null
                "water" -> WATER
                "building" -> BUILDING
                "waterway" -> STREAM
                else -> when (c) {
                    "motorway" -> if (ramp) LINK else MOTORWAY
                    "trunk" -> if (ramp) LINK else TRUNK
                    "primary" -> if (ramp) LINK else PRIMARY
                    "secondary" -> SECONDARY
                    "tertiary" -> TERTIARY
                    "minor" -> MINOR
                    "service" -> SERVICE
                    "rail" -> if (tags["brunnel"] == "tunnel") null else RAIL
                    else -> null
                }
            }
        }

        private fun encode(kind: Int, parts: List<IntArray>): ByteArray? {
            val area = kind <= BUILDING
            val keep = parts.filter { !area || abs(size(it)) >= if (kind == BUILDING) 700 else 600 } // square units of 0.5 m
                .map { simplify(it, if (kind == BUILDING) 3.0 else 2.0) }.filter { it.size >= if (area) 6 else 4 }
            if (keep.isEmpty()) return null
            val out = Bytes()
            out.byte(kind)
            out.varint(keep.size.toLong())
            var x = 0
            var y = 0
            for (p in keep) {
                out.varint(p.size / 2L)
                for (i in p.indices step 2) {
                    out.varint(zigzag(p[i] - x).toLong())
                    out.varint(zigzag(p[i + 1] - y).toLong())
                    x = p[i]
                    y = p[i + 1]
                }
            }
            return out.done()
        }

        /** Of an area; below 0 when it goes around the other way */
        private fun size(p: IntArray): Double {
            var sum = 0.0
            var j = p.size - 2
            for (i in p.indices step 2) {
                sum += p[j].toDouble() * p[i + 1] - p[i].toDouble() * p[j + 1]
                j = i
            }
            return sum / 2
        }

        /** Douglas and Peucker, without recursion. */
        fun simplify(p: IntArray, tolerance: Double): IntArray {
            val n = p.size / 2
            if (n < 3) return p
            val keep = BooleanArray(n)
            keep[0] = true
            keep[n - 1] = true
            val todo = ArrayDeque(listOf(intArrayOf(0, n - 1)))
            while (todo.isNotEmpty()) {
                val (a, b) = todo.removeLast()
                var worst = tolerance
                var at = -1
                for (i in a + 1 until b) {
                    val d = distance(p[2 * i].toDouble(), p[2 * i + 1].toDouble(), p[2 * a].toDouble(), p[2 * a + 1].toDouble(), p[2 * b].toDouble(), p[2 * b + 1].toDouble())
                    if (d > worst) {
                        worst = d
                        at = i
                    }
                }
                if (at < 0) continue
                keep[at] = true
                todo += intArrayOf(a, at)
                todo += intArrayOf(at, b)
            }
            val out = IntArray(p.size)
            var m = 0
            for (i in 0 until n) if (keep[i]) {
                out[m++] = p[2 * i]
                out[m++] = p[2 * i + 1]
            }
            return out.copyOf(m)
        }

        /** From a point to a line segment. */
        fun distance(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = bx - ax
            val dy = by - ay
            val l = dx * dx + dy * dy
            val t = if (l == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l).coerceIn(0.0, 1.0)
            return hypot(x - ax - t * dx, y - ay - t * dy)
        }

        private fun geometry(r: Fields): List<IntArray> {
            val parts = mutableListOf<IntArray>()
            var now = IntArray(64)
            var n = 0
            var x = 0
            var y = 0
            while (r.more) {
                val v = r.varint().toInt()
                val command = v and 7
                if (command == 7) continue // close
                if (command == 1 && n > 0) {
                    parts += now.copyOf(n)
                    n = 0
                }
                var left = v ushr 3
                while (left-- > 0 && r.more) {
                    x += unzigzag(r.varint().toInt())
                    y += unzigzag(r.varint().toInt())
                    if (n + 2 > now.size) now = now.copyOf(2 * n)
                    now[n++] = x.coerceIn(-8192, 12288)
                    now[n++] = y.coerceIn(-8192, 12288)
                }
            }
            if (n > 0) parts += now.copyOf(n)
            return parts
        }

        /** A String or a Long. Null: others, which are not needed */
        private fun value(r: Fields): Any? {
            var v: Any? = null
            while (r.more) when (val key = r.key()) {
                10 -> v = r.string()
                32, 40, 56 -> v = r.varint()
                48 -> v = unzigzag(r.varint())
                else -> r.skip(key)
            }
            return v
        }
    }
}
