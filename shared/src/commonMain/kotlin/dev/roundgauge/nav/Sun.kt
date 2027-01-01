package dev.roundgauge.nav

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Whether the sun is up */
object Sun {
    /** The height of the sun in degrees, exact to about half a degree. ms: since 1970 */
    fun height(ms: Long, lat: Double, lon: Double): Double {
        val days = ms / 86400000.0 - 10957.5 // since noon of January 1, 2000
        val mean = (357.529 + 0.98560028 * days).radians
        val way = (280.459 + 0.98564736 * days + 1.915 * sin(mean) + 0.02 * sin(2 * mean)).radians
        val tilt = 23.439.radians
        val up = asin(sin(tilt) * sin(way))
        val right = atan2(cos(tilt) * sin(way), cos(way))
        val turn = ((280.46062 + 360.98564737 * days + lon) % 360).radians - right
        return asin(sin(lat.radians) * sin(up) + cos(lat.radians) * cos(up) * cos(turn)).degrees
    }

    fun isUp(ms: Long, lat: Double, lon: Double) = height(ms, lat, lon) > -0.8
}
