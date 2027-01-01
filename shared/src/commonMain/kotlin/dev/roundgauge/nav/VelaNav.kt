package dev.roundgauge.nav

import dev.roundgauge.aes
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sinh
import okio.Buffer
import okio.ByteString.Companion.decodeHex

/**
 * What Vela Nav on a CMF watch understands, and the frames that carry it. Written from the descriptions of the formats:
 * apps/vela-nav/src/proto.rs in https://github.com/fmctools/apps, and docs/abi-1.1.md and docs/abi-1.4.md in
 * https://github.com/fmctools/cmf-watch-sdk.
 */
object VelaNav {
    // Frames

    const val MESSAGE = 0x90A5
    const val PING = 0x90A7
    const val ANSWER = 0x2000 // an answer has the number of its question + ANSWER
    const val FROM_APP = 0xB0A6

    // The answers to MESSAGE
    const val OK = 0
    const val NO_APP = 7
    const val FULL = 8
    const val PAUSED = 9

    private const val BEGIN = 0xF5
    private val START = "ffff00010001".decodeHex() // after the length: a system frame in one part
    private const val HEAD = 11
    private const val LONGEST = 1024
    private val IV = "5051525354555657606162636465665a".decodeHex().toByteArray()
    private val SECRET = Regex("GETSECRET:([0-9A-Fa-f]{32}),OK")

    /** The key of the watch, from its answer to AT GETSECRET; null: the answer is not complete yet */
    fun key(answer: String) = SECRET.find(answer)?.let { it.groupValues[1].decodeHex().toByteArray() }

    /** The CRC-32 of zip files */
    private fun sum(data: ByteArray): Int {
        var sum = -1
        for (b in data) {
            sum = sum xor (b.toInt() and 255)
            repeat(8) { sum = sum ushr 1 xor (0xEDB88320.toInt() and -(sum and 1)) }
        }
        return sum.inv()
    }

    fun frame(key: ByteArray, what: Int, data: ByteArray): ByteArray {
        val all = checkNotNull(aes(true, key, IV, Buffer().write(data).writeIntLe(sum(data)).readByteArray()))
        return Buffer().writeByte(BEGIN).writeShort(all.size).write(START).writeShort(what).write(all).readByteArray()
    }

    class Frame(val what: Int, val data: ByteArray)

    /** Puts the frames of the watch together. Those of Nothing X come here too: they do not open with this key. */
    class Reader {
        private var rest = ByteArray(0)

        fun read(key: ByteArray, part: ByteArray): List<Frame> {
            // Some frames of Nothing X are shorter than they say. A new one of ours ends the wait for the rest
            rest = if (part.size >= HEAD && begins(part, 0)) part else rest + part
            val found = mutableListOf<Frame>()
            var at = 0
            while (at + HEAD <= rest.size) {
                val n = short(at + 1)
                if (!begins(rest, at) || n > LONGEST) { at++; continue }
                if (at + HEAD + n > rest.size) break
                open(key, rest.copyOfRange(at + HEAD, at + HEAD + n))?.let { found += Frame(short(at + 9), it) }
                at += HEAD + n
            }
            rest = rest.copyOfRange(at, rest.size)
            return found
        }

        private fun short(at: Int) = rest[at].toInt() and 255 shl 8 or (rest[at + 1].toInt() and 255)

        private fun begins(b: ByteArray, at: Int) = b[at] == BEGIN.toByte() && b[at + 3] == START[0] && b[at + 4] == START[1] // the watch puts zeros in the rest of START

        /** null: not for us */
        private fun open(key: ByteArray, data: ByteArray): ByteArray? {
            val all = aes(false, key, IV, data) ?: return null
            if (all.size < 4) return null
            val inside = all.copyOf(all.size - 4)
            return inside.takeIf { Buffer().write(all, all.size - 4, 4).readIntLe() == sum(it) }
        }
    }

    // Messages. A body begins with the letter of its kind

    val ASKS = "n1Q".encodeToByteArray() // the watch wants all that there is
    private const val DRIVING = 1
    private const val ARRIVED = 2
    private const val MILES = 8
    private const val POSITION = 16
    private const val HOURS_24 = 32
    private const val COMPLETE = 64
    private const val TEXT = 100
    private const val POINTS = 512
    private const val AT_ONCE = 30

    /** number: counts all messages to the watch, so that it sees when one is missing */
    fun message(number: Int, body: ByteArray) = byteArrayOf('n'.code.toByte(), '1'.code.toByte(), body[0], number.toByte()) + body.copyOfRange(1, body.size)

    /** The arrow of the watch for a type of Valhalla */
    fun arrow(type: Int) = when (type) {
        4, 5, 6 -> 13 // the goal, or a stop
        16, 19, 21, 38 -> 2 // slightly left, also exits and ramps
        15 -> 3
        14 -> 4
        9, 18, 20, 37 -> 5 // slightly right
        10 -> 6
        11 -> 7
        24 -> 8 // keep left at a fork
        23 -> 9
        12, 13 -> 10 // back
        26, 27 -> 11 // roundabout
        else -> 1 // straight on
    }

    private const val LOST = 12 // the arrow beside the route

    /** Where the driver goes next. Everybody near can read it: so it does not name the goal and the stops */
    fun text(r: Route): ByteArray {
        val next = r.next
        val all = ("T" + when {
            r.far -> r.road
            next.stop != null -> "Stop"
            next.arrives -> "Destination"
            else -> next.toward.ifEmpty { next.street.ifEmpty { next.text } }
        }).encodeToByteArray()
        var n = min(all.size, TEXT + 1)
        while (n < all.size && all[n].toInt() and 0xC0 == 0x80) n-- // not in the middle of a letter
        return all.copyOf(n)
    }

    /**
     * What the watch does not know: how the drive is now. at: the car. sure: the position is good. lost: the car is not on the route.
     * limit: as on the signs, 0: not known. complete: the watch has got all that it asked for
     */
    fun state(line: Line, at: Spot, sure: Boolean, lost: Boolean, limit: Int, miles: Boolean, hours24: Boolean, complete: Boolean): ByteArray {
        val r = line.route
        val next = r.next
        val then = if (r.far) null else r.then
        val flags = DRIVING or (if (r.arrived) ARRIVED else 0) or (if (miles) MILES else 0) or (if (sure) POSITION else 0) or
            (if (hours24) HOURS_24 else 0) or if (complete) COMPLETE else 0
        return body('S').writeByte(flags).writeByte(if (lost) LOST else arrow(r.arrow)).most(r.toStep)
            .writeByte(if (then == null) 0 else arrow(then.type)).most(if (then == null) 0.0 else r.metersAt(then.from) - r.metersAt(next.from))
            .most(r.left / 10).most(r.secondsToGo)
            .writeByte(min(255, limit)).writeIntLe(line.x(at.lon).roundToInt()).writeIntLe(line.y(at.lat).roundToInt())
            .writeShortLe((at.bearing / 360 * 65536).roundToInt()).writeShortLe(line.ahead(r.done)).readByteArray()
    }

    /** No drive any more */
    fun end() = body('S').write(ByteArray(24)).readByteArray()

    private fun body(kind: Char) = Buffer().writeByte(kind.code)
    private fun Buffer.most(v: Double) = writeShortLe(v.roundToLong().coerceIn(0, 65535).toInt())

    /**
     * The route as the watch gets it: meters to the east and to the north of its start, never a latitude or a longitude. The watch
     * has room for 512 points. A longer route keeps its shape near the car, and gets coarser with the distance from it.
     */
    class Line(val route: Route) {
        val from = route.done // meters: where the car was
        val coarse: Boolean
        private val points: List<Int> // of the route
        private val start = route.line[0]
        private val shrink = cos(start.lat.radians)

        init {
            val worth = worth(route.line.size, ERROR_M, { x(route.line[it].lon) }, { y(route.line[it].lat) })
            val all = worth.indices.filter { worth[it] > ERROR_M }
            for (i in all) worth[i] /= min(COARSEST, 1 + max(0.0, abs(route.metersAt(i) - from) - FINE_M) / 500)
            coarse = all.size > POINTS
            points = all.sortedByDescending { worth[it] }.take(POINTS).sorted()
        }

        internal fun x(lon: Double) = (lon - start.lon) * METERS_PER_DEGREE * shrink
        internal fun y(lat: Double) = (lat - start.lat) * METERS_PER_DEGREE

        /** The first point that is still ahead of the car */
        internal fun ahead(done: Double) = points.indexOfFirst { route.metersAt(it) > done }.let { if (it < 0) points.lastIndex else it }

        /** Begin, the points, and the end. id: another one for each line. frame: another one for each route: the watch keeps the streets while it is the same */
        fun bodies(id: Int, frame: Int): List<ByteArray> {
            val places = points.map { x(route.line[it].lon) to y(route.line[it].lat) }
            val most = places.maxOf { (x, y) -> max(abs(x), abs(y)) }
            val unit = min(255.0, 1 + most / 32767).toInt() // meters
            val parts = places.chunked(AT_ONCE).mapIndexed { i, part ->
                val b = body('R').writeByte(id).writeShortLe(i * AT_ONCE).writeByte(part.size)
                for ((x, y) in part) b.writeShortLe((x / unit).roundToInt()).writeShortLe((y / unit).roundToInt())
                b.readByteArray()
            }
            return listOf(body('B').writeByte(id).writeShortLe(places.size).writeByte(unit).writeShortLe(frame).readByteArray()) + parts +
                body('E').writeByte(id).writeShortLe(places.size).readByteArray()
        }

        private companion object {
            const val FINE_M = 5000.0 // fine this far
            const val ERROR_M = 1.0 // a point that changes the line less is not needed
            const val COARSEST = 20.0 // times the error near the car. Without a limit, the far parts lose their shape
        }
    }

    /**
     * How much a line is wrong without each of its n points, after Douglas and Peucker. Both ends stay.
     * least: when no point of a part changes the line by more, these points have 0
     */
    private inline fun worth(n: Int, least: Double, x: (Int) -> Double, y: (Int) -> Double): DoubleArray {
        val worth = DoubleArray(n)
        worth[0] = Double.MAX_VALUE
        worth[n - 1] = Double.MAX_VALUE
        val parts = mutableListOf(0 to n - 1)
        while (parts.isNotEmpty()) {
            val (a, b) = parts.removeAt(parts.lastIndex)
            val ax = x(a)
            val ay = y(a)
            val bx = x(b)
            val by = y(b)
            var best = -1
            var far = -1.0
            for (i in a + 1..<b) {
                val d = distance(x(i), y(i), ax, ay, bx, by)
                if (d > far) { far = d; best = i }
            }
            if (far <= least) continue // nor do the points between them matter
            worth[best] = min(far, min(worth[a], worth[b])) // not more than the points that it hangs on
            parts += a to best
            parts += best to b
        }
        return worth
    }

    /** From a point to the line between a and b */
    private fun distance(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val l = dx * dx + dy * dy
        val t = if (l == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l).coerceIn(0.0, 1.0)
        return hypot(x - ax - t * dx, y - ay - t * dy)
    }

    // Streets

    const val AHEAD_M = 1500.0 // of the route
    const val REACH_M = 700.0 // beside it: the watch lets the streets fade away from the route

    // The most that the watch takes
    private const val STREET_POINTS = 1200
    private const val STREETS = 240
    private const val STREET = 30
    private const val BODY = 125

    // The kinds of features in a square of the map, see TileEncoder
    private const val SERVICE = 5
    private const val SECONDARY = 8
    private const val LINK = 10
    private const val PLACES = 13

    /** Points in meters from the first point of the set. far: meters from the car or the route ahead */
    private class Street(val far: Double, val kind: Int, val points: List<Pair<Int, Int>>)

    /**
     * The streets near the car and the next part of the route: the nearest ones, as many as the watch has room for.
     * squares: of the map, in the form for the gauge (the bytes of TileEncoder)
     */
    fun streets(line: Line, squares: List<ByteArray>, id: Int): List<ByteArray> {
        val r = line.route
        val end = min(r.length, r.done + AHEAD_M)
        val ahead = (listOf(r.done) + generateSequence(r.done + 60) { it + 60 }.takeWhile { it < end }).map { m -> r.at(m).let { line.x(it.lon) to line.y(it.lat) } }
        val x0 = ahead[0].first.roundToInt()
        val y0 = ahead[0].second.roundToInt()
        val way = ahead.map { (x, y) -> x - x0 to y - y0 }
        // Driveways and the lanes of parking lots only if there is room
        val all = squares.flatMap { read(line, it, x0, y0, way) }.sortedWith(compareBy<Street> { it.kind == SERVICE }.thenBy { it.far })
        val bodies = mutableListOf(body('G').writeByte(id).writeIntLe(x0).writeIntLe(y0).readByteArray())
        var b = body('H').writeByte(id)
        var points = 0
        var streets = 0
        for (s in all) {
            val n = s.points.size
            if (streets == STREETS || points + n > STREET_POINTS) break
            if (b.size + 2 + 4 * n > BODY) {
                bodies += b.readByteArray()
                b = body('H').writeByte(id)
            }
            b.writeByte(n).writeByte(if (s.kind >= SECONDARY && s.kind != LINK) 1 else 0)
            for ((x, y) in s.points) b.writeShortLe(x).writeShortLe(y)
            points += n
            streets++
        }
        if (streets > 0) bodies += b.readByteArray()
        return bodies + body('J').writeByte(id).writeShortLe(streets).writeShortLe(points).readByteArray()
    }

    /** Takes the streets out of a square, and cuts off what is farther than REACH_M */
    private fun read(line: Line, square: ByteArray, x0: Int, y0: Int, way: List<Pair<Double, Double>>): List<Street> {
        val b = Buffer().write(square)
        val tx = b.readShortLe().toInt() and 0xFFFF
        val ty = b.readShortLe().toInt() and 0xFFFF
        val n = (1 shl 14).toDouble()
        fun lat(y: Int) = atan(sinh(PI * (1 - 2 * y / n))).degrees
        val west = line.x(tx / n * 360 - 180) - x0
        val east = line.x((tx + 1) / n * 360 - 180) - x0
        val north = line.y(lat(ty)) - y0
        val south = line.y(lat(ty + 1)) - y0
        val all = mutableListOf<Street>()
        while (!b.exhausted()) {
            val kind = b.readByte().toInt()
            var x = 0
            var y = 0
            repeat(b.varint()) {
                val points = List(b.varint()) {
                    x += b.zigzag()
                    y += b.zigzag()
                    (west + (east - west) * x / 4096).roundToInt() to (north + (south - north) * y / 4096).roundToInt()
                }
                if (kind in SERVICE..<PLACES && points.size > 1) {
                    val worth = worth(points.size, 2.0, { points[it].first.toDouble() }, { points[it].second.toDouble() })
                    all += cut(kind, points.filterIndexed { i, _ -> worth[i] > 2 }, way)
                }
            }
        }
        return all
    }

    /** The pieces of a street that are near the way */
    private fun cut(kind: Int, p: List<Pair<Int, Int>>, way: List<Pair<Double, Double>>): List<Street> {
        val all = mutableListOf<Street>()
        var from = 0 // the first point of the piece
        var near = REACH_M
        for (i in 0..<p.lastIndex) {
            val (ax, ay) = p[i]
            val (bx, by) = p[i + 1]
            val far = way.minOf { (x, y) -> distance(x, y, ax.toDouble(), ay.toDouble(), bx.toDouble(), by.toDouble()) }
            val keep = far < REACH_M
            if (keep) near = min(near, far)
            val end = if (keep) i + 2 else i + 1 // of the piece
            if (!keep || end == p.size || end - from == STREET) {
                if (end - from >= 2) all += Street(near, kind, p.subList(from, end))
                from = i + 1
                near = REACH_M
            }
        }
        return all
    }

    private fun Buffer.varint(): Int {
        var v = 0
        var shift = 0
        while (true) {
            val b = readByte().toInt()
            v = v or (b and 127 shl shift)
            if (b >= 0) return v
            shift += 7
        }
    }

    private fun Buffer.zigzag() = varint().let { it ushr 1 xor -(it and 1) }
}
