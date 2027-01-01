package dev.roundgauge.nav

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** Where the car is in a drive, and how it goes on. speed: m/s */
data class Moment(val lat: Double, val lon: Double, val speed: Double, val bearing: Double) {
    val point get() = Point(lat, lon)
}

/**
 * Plays a drive, to see the map without driving: a file, the route on the screen, or a recorded drive.
 * times: the seconds at which the car is at the points. again: start over at the end.
 */
class DemoDrive(private val points: List<Moment>, private val times: List<Double>, private val again: Boolean = false) {
    /** Of the whole drive */
    val seconds get() = times.last()

    /** Where the car is after some seconds */
    fun at(seconds: Double): Moment {
        if (this.seconds <= 0) return points.last()
        val now = if (again) seconds % this.seconds else seconds.coerceIn(0.0, this.seconds)
        val i = times.binarySearch(now).let { if (it < 0) -it - 2 else it }.coerceIn(0, points.size - 2)
        val a = points[i]
        val b = points[i + 1]
        val t = if (times[i + 1] > times[i]) (now - times[i]) / (times[i + 1] - times[i]) else 1.0
        return a.copy(lat = a.lat + t * (b.lat - a.lat), lon = a.lon + t * (b.lon - a.lon))
    }

    companion object {
        /** The demo from its file, again and again: latitude, longitude, m/s, and more that does not matter here */
        fun read(lines: Iterable<String>) = timed(
            lines.filter { it.isNotEmpty() && it[0] != '#' }.map { l -> l.split(" ").let { Point(it[0].toDouble(), it[1].toDouble()) to it[2].toDouble() } },
            again = true,
        )

        /** speed: m/s, 0: as fast as a car drives there */
        fun along(route: Route, speed: Double): DemoDrive {
            val points = route.steps.flatMap { s ->
                val v = if (speed > 0) speed else ((route.metersAt(s.to) - route.metersAt(s.from)) / max(1.0, s.seconds)).coerceIn(5.0, 30.0)
                (s.from..<s.to).filter { route.metersAt(it + 1) > route.metersAt(it) }.map { route.line[it] to v }
            }
            return timed(points + (route.line.last() to 5.0))
        }

        /** points: with the speed from there on */
        internal fun timed(points: List<Pair<Point, Double>>, again: Boolean = false): DemoDrive {
            var bearing = 0.0
            val times = mutableListOf(0.0)
            val moments = points.zipWithNext { (a, speed), (b, _) ->
                times += times.last() + hypot((b.lon - a.lon) * cos(a.lat.radians), b.lat - a.lat) * 111320 / speed
                bearing = Route.bearing(a, b)
                Moment(a.lat, a.lon, speed, bearing)
            }
            val (end, speed) = points.last()
            return DemoDrive(moments + Moment(end.lat, end.lon, speed, bearing), times, again)
        }
    }
}
