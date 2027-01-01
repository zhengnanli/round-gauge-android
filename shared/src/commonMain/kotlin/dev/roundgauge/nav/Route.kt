package dev.roundgauge.nav

import dev.roundgauge.fixed
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.tan
import okio.Buffer

/**
 * A route and where the car is on it.
 * line: two points at least. steps: the last one is the arrival. Only one thread may move the car, all may ask at(), drawnAt() and piece().
 */
class Route(val line: List<Point>, val steps: List<Step>, val tolls: Boolean = false) {
    /** A change of direction. from, to: points of the line until the next one */
    data class Step(
        val type: Int, // https://valhalla.github.io/valhalla/api/turn-by-turn/api-reference/
        val from: Int,
        val to: Int,
        val seconds: Double,
        val text: String,
        val street: String = "",
        val early: String = text, // to say before the turn
        val late: String = text,
        val exit: String = "", // of an exit: its number, "-" without one
        val toward: String = "", // the roads and places on the sign of an exit
        var lanes: List<Int> = emptyList(), // before this step, from the left: the bits of lane_t in main/map.h of the gauge
        var stop: String? = null, // where the driver wants to stop on the way; null: this is no such step
    ) {
        val arrives get() = type in 4..6

        /** What to show */
        val shown get() = stop?.let { "Stop: $it" } ?: text
    }

    /** Meters from the start to each point */
    private val along = DoubleArray(line.size).also { for (i in 1..line.lastIndex) it[i] = it[i - 1] + meters(line[i - 1], line[i]) }
    val length get() = along.last()
    fun metersAt(point: Int) = along[point]

    // Where the car is
    var done = 0.0; private set // meters
    var toStep = 0.0; private set // to the start of the next step
    var left = 0.0; private set
    var secondsLeft = 0.0; private set
    var on = Spot(0.0, 0.0, 0.0); private set // on the line
    var step = 0; private set // the one that comes next; steps.size: none
    var arrived = false; private set
    var near = true; private set // the last position was on the line
    var doubt = 0.0; private set // 0: the car is on a road of the route. From SURE on it is on another one
    var pace = 1.0 // how long the driver needs for what should take one second
    private var leg = 0
    private var off = 0
    private var turned = 0 // positions in a row that go another way
    private var back = 0 // or the opposite one

    // What is drawn. In the data the roads meet in sharp corners, also where a road enters a roundabout; cars drive curves

    /** along: meters from the start on the route itself */
    data class Drawn(val lat: Double, val lon: Double, val along: Double)

    /** The line with round corners: each place is the mean of the route around it, straight parts stay as they are */
    val drawn = curve()
    private val drawnAlong = DoubleArray(drawn.size) { drawn[it].along }

    init { place(0, 0.0) }

    private fun curve(): List<Drawn> {
        val places = buildSet {
            add(0.0)
            add(length)
            for (i in 1..<line.lastIndex) for (k in -8..8) (along[i] + k * SOFT_M / 8).let { if (it > 0 && it < length) add(it) }
        }
        val all = places.sorted().map { m ->
            val reach = min(SOFT_M, min(m, length - m)) // the ends stay
            var lat = 0.0
            var lon = 0.0
            var sum = 0.0
            for (k in -7..7) {
                val p = find(m + reach * k / 8, ::between)
                val weight = 8 - abs(k)
                lat += weight * p.lat
                lon += weight * p.lon
                sum += weight
            }
            Drawn(lat / sum, lon / sum, m)
        }
        // Without the places that lie on the line between their neighbors
        return buildList {
            var i = 0
            while (i < all.size) {
                add(all[i])
                var next = i + 1
                while (next + 1 < all.size && next - i < 40 && flat(all, i, next + 1)) next++
                i = next
            }
        }
    }

    private fun flat(c: List<Drawn>, from: Int, to: Int): Boolean {
        val a = c[from]
        val b = c[to]
        val kx = METERS_PER_DEGREE * cos(a.lat.radians)
        val y = (b.lat - a.lat) * METERS_PER_DEGREE
        val x = (b.lon - a.lon) * kx
        val l = hypot(x, y)
        return (from + 1..<to).all { i ->
            val t = (c[i].along - a.along) / (b.along - a.along)
            val dy = (c[i].lat - a.lat) * METERS_PER_DEGREE
            val dx = (c[i].lon - a.lon) * kx
            (if (l < 0.01) hypot(dx, dy) else abs(dx * y - dy * x) / l) <= FLAT_M && hypot(dx - t * x, dy - t * y) <= 1
        }
    }

    /** Like at(), on the line that is drawn */
    fun drawnAt(meters: Double): Spot {
        val m = meters.coerceIn(0.0, length)
        val i = drawnAlong.leg(m)
        val a = drawn[i]
        val b = drawn[i + 1]
        val t = if (a.along == b.along) 0.0 else (m - a.along) / (b.along - a.along)
        val dLat = b.lat - a.lat
        val dLon = b.lon - a.lon
        val way = atan2(dLon * cos(a.lat.radians), dLat).degrees
        return Spot(a.lat + t * dLat, a.lon + t * dLon, if (dLat == 0.0 && dLon == 0.0) at(m).bearing else (way + 360) % 360)
    }

    /** Latitude, longitude and bearing some meters after the start */
    fun at(meters: Double) = find(meters, ::spot)

    private inline fun <T> find(meters: Double, make: (leg: Int, part: Double) -> T): T {
        var i = along.leg(meters)
        while (i + 2 < along.size && along[i + 1] == along[i]) i++
        val l = along[i + 1] - along[i]
        return make(i, if (l == 0.0) 0.0 else ((meters - along[i]) / l).coerceIn(0.0, 1.0))
    }

    private fun between(i: Int, t: Double) = Point(line[i].lat + t * (line[i + 1].lat - line[i].lat), line[i].lon + t * (line[i + 1].lon - line[i].lon))
    private fun spot(i: Int, t: Double) = between(i, t).let { Spot(it.lat, it.lon, bearing(i)) }
    private fun bearing(i: Int) = bearing(line[i], line[i + 1])

    // The drive

    /**
     * Follows the car. Returns false when it has left the route: then ask for a new one. accuracy: of the position, in meters.
     * bearing: the way the car goes, null while it is slow. With it a wrong turn shows sooner than by the distance.
     */
    fun moved(car: Point, accuracy: Double, bearing: Double? = null): Boolean {
        val still = follow(car, accuracy)
        if (elsewhere) { near = false; return false }
        if (!near || bearing == null) { turned = 0; back = 0; return still }
        val away = angle(bearing, on.bearing)
        // Straight on at a corner: the nearest point is the corner, and only the road after it goes another way
        turned = if (max(away, angle(bearing, at(done + 1).bearing)) > 40 && meters(car, on.point) > 12 + min(accuracy, 40.0) / 2) turned + 1 else 0
        back = if (away > 135) back + 1 else 0
        if (turned < TURNED_FIXES && back < BACK_FIXES) return still
        near = false // the car is not drawn on the line any more
        return false
    }

    /**
     * An exit leaves the highway so slowly that the distance shows a missed one only after 10 seconds or more. The roads of the
     * map show it sooner. road: the place on them that fits the last positions of the car best. Beside a fork both roads fit,
     * so the answers add up: how much better the other road fits than the route. A poor position counts less, and a small
     * difference nothing, because the error of the position hardly changes from one second to the next.
     */
    fun fits(car: Point, accuracy: Double, road: Point) {
        if (nearest(road, 0.0, length).meters <= SAME_ROAD_M) { doubt = 0.0; return }
        val route = nearest(car, 0.0, length).meters
        val other = meters(car, road)
        val error = 4 + max(3.0, accuracy)
        doubt = max(0.0, doubt + min(MOST_AT_ONCE, (route * route - other * other) / (2 * error * error)) - WEAK)
    }

    val elsewhere get() = doubt >= SURE

    private fun follow(car: Point, accuracy: Double): Boolean {
        // Look back a little and ahead 500 m first, so that a route that crosses itself does not jump; then everywhere
        var best = nearest(car, max(0.0, done - 50), done + 500)
        val most = OFF_ROUTE_M + min(accuracy, 40.0)
        if (best.meters > most) nearest(car, 0.0, length).let { if (it.meters < most / 2) best = it }
        near = best.meters <= most
        if (!near) return ++off < OFF_FIXES
        off = 0
        place(best.leg, best.part)
        return true
    }

    private class Near(val meters: Double, val leg: Int, val part: Double)

    private fun nearest(car: Point, from: Double, to: Double): Near {
        var best = Near(1e9, leg, 0.0)
        val kx = METERS_PER_DEGREE * cos(car.lat.radians)
        for (i in 0..<line.lastIndex) {
            if (along[i] > to) break
            if (along[i + 1] < from) continue
            val a = line[i]
            val b = line[i + 1]
            val ax = (a.lon - car.lon) * kx
            val ay = (a.lat - car.lat) * METERS_PER_DEGREE
            val dx = (b.lon - a.lon) * kx
            val dy = (b.lat - a.lat) * METERS_PER_DEGREE
            val l = dx * dx + dy * dy
            val t = if (l == 0.0) 0.0 else (-(ax * dx + ay * dy) / l).coerceIn(0.0, 1.0)
            val d = hypot(ax + t * dx, ay + t * dy)
            if (d < best.meters) best = Near(d, i, t)
        }
        return best
    }

    private fun place(i: Int, t: Double) {
        leg = i
        done = along[i] + t * (along[i + 1] - along[i])
        on = spot(i, t)
        left = length - done
        arrived = left < ARRIVED_M
        step = steps.indexOfFirst { along[it.from] > done }.let { if (it < 0) steps.size else it }
        toStep = if (step < steps.size) along[steps[step].from] - done else 0.0
        secondsLeft = (step..steps.lastIndex).sumOf { steps[it].seconds }
        if (step > 0) {
            val now = steps[step - 1]
            val all = along[now.to] - along[now.from]
            if (all > 0) secondsLeft += now.seconds * max(0.0, along[now.to] - done) / all
        }
    }

    // What to show and say

    /** The last step is the arrival */
    val next get() = steps[min(step, steps.lastIndex)]

    /** The next turn is so far that it says nothing yet: better "Continue on US 101" */
    val far get() = step in 1..<steps.size && toStep > FAR_M

    /** The road that the car is on, for far */
    val road get() = if (step > 0) steps[step - 1].street else ""

    /** What comes next, in words */
    val instruction get() = if (!far) next.shown else if (road.isEmpty()) "Continue" else "Continue on $road"

    /** The type of the step to show as an arrow */
    val arrow get() = if (far) 8 else next.type // 8: straight on

    /** The step after the one that is shown */
    val then get() = steps.getOrNull(if (far) step else step + 1)

    /** Where the next turn leads to, in a few words */
    fun sign(goal: String) = when {
        far -> instruction
        next.arrives -> next.stop ?: goal
        else -> next.toward.ifEmpty { next.street.ifEmpty { next.text } }
    }

    /** The time to the goal. What the last minutes were like holds for the next 20 minutes, and half of it after them */
    val secondsToGo: Double get() {
        val soon = min(secondsLeft, 1200.0)
        return soon * pace + (secondsLeft - soon) * (1 + pace) / 2
    }

    val seconds get() = steps.sumOf { it.seconds }

    /** The street that most of the way goes on, to tell one route from another */
    val via get() = steps.filter { it.street.isNotEmpty() }.groupingBy { it.street }.fold(0.0) { sum, s -> sum + (along[s.to] - along[s.from]) }
        .entries.maxWithOrNull(compareBy<Map.Entry<String, Double>> { it.value }.thenByDescending { it.key })?.key ?: ""

    /** Names the arrivals on the way */
    fun name(stops: List<String>) = steps.dropLast(1).filter { it.arrives }.zip(stops).forEach { (s, name) -> s.stop = name }

    /** How many stops are still to come */
    val stopsLeft get() = steps.drop(step).count { it.stop != null && along[it.from] > done + ARRIVED_M }

    /**
     * The line between two places, in meters from the start, for the gauge (MAP_ROUTE in its main/map.h): x, y of the
     * first point (i32, 1/4096 of a z14 tile), then zigzag varint steps. It ends sooner when it would be longer than most bytes.
     */
    fun piece(from: Double, to: Double, most: Int): ByteArray {
        val start = max(0.0, from)
        val end = min(length, to)
        val first = drawnAt(start)
        val last = drawnAt(end)
        var x = unitX(first.lon)
        var y = unitY(first.lat)
        val out = Buffer().writeIntLe(x).writeIntLe(y)
        val way = drawn.filter { it.along > start && it.along < end }.map { Point(it.lat, it.lon) } + last.point
        for ((i, p) in way.withIndex()) {
            val dx = unitX(p.lon) - x
            val dy = unitY(p.lat) - y
            if (abs(dx) + abs(dy) < 4 && i < way.lastIndex) continue // 2 m
            val step = Buffer().zigzag(dx).zigzag(dy)
            if (out.size + step.size > most) break
            out.writeAll(step)
            x += dx
            y += dy
        }
        return out.readByteArray()
    }

    companion object {
        private const val OFF_ROUTE_M = 40.0
        private const val ARRIVED_M = 25.0
        private const val FAR_M = 3000.0
        private const val OFF_FIXES = 3
        private const val TURNED_FIXES = 2
        private const val BACK_FIXES = 4
        // For fits()
        private const val SAME_ROAD_M = 8.0
        private const val SURE = 6.0
        private const val MOST_AT_ONCE = 4.0
        private const val WEAK = 0.7
        // For curve()
        private const val SOFT_M = 10.0 // around a corner
        private const val FLAT_M = 0.2 // error of the line

        fun meters(a: Point, b: Point) =
            hypot((b.lat - a.lat) * METERS_PER_DEGREE, (b.lon - a.lon) * METERS_PER_DEGREE * cos(((a.lat + b.lat) / 2).radians))

        internal fun bearing(a: Point, b: Point) = (atan2((b.lon - a.lon) * cos(a.lat.radians), b.lat - a.lat).degrees + 360) % 360

        private fun angle(a: Double, b: Double) = abs((a - b + 540) % 360 - 180)

        /** The leg that a place is on: the last index whose place is not after it, but not the end of the line */
        private fun DoubleArray.leg(meters: Double): Int {
            var low = 0
            var high = size - 2
            while (low < high) {
                val mid = (low + high + 1) / 2
                if (this[mid] <= meters) low = mid else high = mid - 1
            }
            return low
        }

        private fun unitX(lon: Double) = ((lon + 180) / 360 * (1 shl 26)).roundToInt()
        private fun unitY(lat: Double) = ((1 - ln(tan(lat.radians) + 1 / cos(lat.radians)) / PI) / 2 * (1 shl 26)).roundToInt()

        private fun Buffer.zigzag(v: Int): Buffer {
            var rest = v shl 1 xor (v shr 31)
            while (rest and 127.inv() != 0) {
                writeByte(rest and 127 or 128)
                rest = rest ushr 7
            }
            return writeByte(rest)
        }

        /** Where a new stop makes the shortest way, as the crow flies: the number of stops before it. from null: not known */
        fun position(p: Point, from: Point?, stops: List<Point>, to: Point): Int {
            val all = listOf(from ?: stops.firstOrNull() ?: to) + stops + to
            return (0..stops.size).minBy { meters(all[it], p) + meters(p, all[it + 1]) - meters(all[it], all[it + 1]) }
        }

        /** Rounded as on road signs */
        fun distance(m: Double, miles: Boolean): String {
            if (miles) {
                val mi = m / 1609.344
                if (mi < 0.19) return "${max(0, (m / 0.3048 / 50).roundToLong() * 50)} ft"
                return mi.fixed(if (mi < 10) 1 else 0) + " mi"
            }
            if (m < 1000) return "${max(0, if (m < 100) (m / 10).roundToLong() * 10 else (m / 50).roundToLong() * 50)} m"
            return (m / 1000).fixed(if (m < 10000) 1 else 0) + " km"
        }

        /** The same, to be said */
        fun spoken(m: Double, miles: Boolean): String {
            val (n, unit) = distance(m, miles).split(" ")
            return when (unit) {
                "ft" -> "$n feet"
                "m" -> "$n meters"
                else -> (if (unit == "mi") "mile" else "kilometer").let { if (n == "1.0") "1 $it" else "$n ${it}s" }
            }
        }

        fun time(seconds: Double): String {
            val min = max(1, (seconds / 60).roundToLong())
            return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
        }

        /** The route of the demo of the gauge, from its file: latitude, longitude, m/s, and at a turn its way and the street that follows */
        fun read(lines: Iterable<String>, goal: String): Route {
            class Turn(val at: Int, val way: String, val street: String)
            val line = mutableListOf<Point>()
            val turns = mutableListOf<Turn>()
            for (l in lines) {
                if (l.isEmpty() || l[0] == '#') continue
                val c = l.split(" ", limit = 5)
                if (c.size == 5) turns += Turn(line.size, c[3], c[4])
                line += Point(c[0].toDouble(), c[1].toDouble())
            }
            val end = line.lastIndex
            val steps = turns.mapIndexed { i, t ->
                val to = turns.getOrNull(i + 1)?.at ?: end
                val seconds = (t.at..<to).sumOf { meters(line[it], line[it + 1]) } / 20
                when (t.way) {
                    "L" -> Step(15, t.at, to, seconds, "Turn left onto ${t.street}", t.street)
                    "R" -> Step(10, t.at, to, seconds, "Turn right onto ${t.street}", t.street)
                    else -> Step(1, t.at, to, seconds, "Drive on ${t.street}", t.street)
                }
            }
            return Route(line, steps + Step(4, end, end, 0.0, "Arrive at $goal", late = "You have arrived at $goal"))
        }

        /** Six decimals, latitude first (the coding of Valhalla). Empty: this is no line */
        fun line(s: String): List<Point> {
            val points = mutableListOf<Point>()
            val v = longArrayOf(0, 0)
            var k = 0
            var bits = 0L
            var shift = 0
            for (letter in s) {
                val c = letter.code - 63
                if (c !in 0..63 || shift >= 60) return emptyList()
                bits = bits or ((c and 31).toLong() shl shift)
                shift += 5
                if (c >= 32) continue
                v[k] += if (bits and 1 == 1L) (bits shr 1).inv() else bits shr 1
                if (k == 1) points += Point(v[0] / 1e6, v[1] / 1e6)
                k = 1 - k
                bits = 0
                shift = 0
            }
            return points
        }
    }
}
