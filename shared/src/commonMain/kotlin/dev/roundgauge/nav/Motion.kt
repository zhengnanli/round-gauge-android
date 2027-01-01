package dev.roundgauge.nav

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** The last known position. It never changes, so that all threads may read it */
data class Fix(
    val lat: Double,
    val lon: Double,
    val bearing: Double, // degrees
    val speed: Double, // m/s
    val at: Long, // ticks()
    val pace: Int = 1, // of a replay: how many times faster than the clock, 0: paused
    val route: Route? = null, // null: none, or the car is not on it
    val done: Double = 0.0, // meters on the route
) {
    val point get() = Point(lat, lon)

    /** At the place on the line of a route where the car is */
    fun on(r: Route) = copy(lat = r.on.lat, lon = r.on.lon, bearing = r.on.bearing, route = r, done = r.done)

    /** Where the car is now, if it drives on: along the route, or straight ahead */
    fun now(time: Long): Spot {
        val way = speed * pace * min(2.0, max(0.0, (time - at) / 1000.0))
        if (route != null) return route.drawnAt(done + way)
        val b = bearing.radians
        return Spot(lat + way * cos(b) / METERS_PER_DEGREE, lon + way * sin(b) / METERS_PER_DEGREE / cos(lat.radians), bearing)
    }
}

/**
 * Moves the car between the positions, which come once a second: along the route, or straight on. A damped spring closes
 * the gaps, so that neither the car nor the map jumps. main/map.c of the gauge does the same for the gauge.
 */
class Motion {
    var lat = 0.0; private set
    var lon = 0.0; private set
    var bearing = 0.0; private set
    private var north = 0.0 // m/s
    private var east = 0.0
    private var turning = 0.0 // degrees/s
    private var started = false

    /** Moves on by dt seconds. Returns false if the picture would not change */
    fun step(fix: Fix, time: Long, dt: Double): Boolean {
        val to = fix.now(time)
        val kx = METERS_PER_DEGREE * cos(to.lat.radians)
        val y = (lat - to.lat) * METERS_PER_DEGREE
        val x = (lon - to.lon) * kx
        if (!started || hypot(x, y) > 150) {
            started = true
            lat = to.lat
            lon = to.lon
            bearing = to.bearing
            north = 0.0
            east = 0.0
            turning = 0.0
            return true
        }
        val v = fix.speed * fix.pace
        val vy = v * cos(to.bearing.radians)
        val vx = v * sin(to.bearing.radians)
        // The goal has moved on already; look at the distance before that
        val s = spring(y + vy * dt, north - vy, MOVE, dt)
        val e = spring(x + vx * dt, east - vx, MOVE, dt)
        val t = spring(((bearing - to.bearing) % 360 + 540) % 360 - 180, turning, TURN, dt)
        north = s.rate + vy
        east = e.rate + vx
        turning = t.rate
        val oldLat = lat
        val oldLon = lon
        val oldBearing = bearing
        lat = to.lat + s.off / METERS_PER_DEGREE
        lon = to.lon + e.off / kx
        bearing = (to.bearing + t.off + 360) % 360
        return abs(lat - oldLat) * METERS_PER_DEGREE + abs(lon - oldLon) * kx > 0.01 || abs(bearing - oldBearing) > 0.02
    }

    private class Spring(val off: Double, val rate: Double)

    private fun spring(off: Double, rate: Double, k: Double, dt: Double): Spring {
        val fade = exp(-k * dt)
        val pull = (rate + k * off) * dt
        return Spring((off + pull) * fade, (rate - k * pull) * fade)
    }

    private companion object {
        const val TURN = 3.0 // stiffness, 1/s
        const val MOVE = 4.0
    }
}

/** The zoom of the map while it follows the car */
object Zoom {
    const val MOST = 2.0 // levels that the driver can go closer than usual, and that the gauge can go farther
    const val FARTHEST = 12.0 // on the phone: down to the whole continent
    private const val GLASS = 466 // pixels of the gauge from left to right

    /** Nearer in town, farther on the highway. demo: that of the gauge */
    fun usual(speed: Double, demo: Boolean = false) = (if (demo) 17.4 else 16.6) - min(1.8, speed / 18)

    /** Of the phone: a point of an iPhone, a dp of Android */
    fun metersPerPoint(lat: Double, zoom: Double) = 78271.517 * cos(lat.radians) / 2.0.pow(zoom)

    /** Millimeters per pixel of the gauge, so that it shows as much ground from left to right as the phone does. width: of the phone, in points */
    fun forGauge(f: Fix, closer: Double, width: Double, demo: Boolean = false): Int {
        val ground = metersPerPoint(f.lat, usual(f.speed, demo) + max(-MOST, closer)) * width
        return (1000 * ground / GLASS).coerceIn(100.0, 60000.0).roundToInt()
    }
}
