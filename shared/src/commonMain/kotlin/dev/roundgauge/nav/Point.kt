package dev.roundgauge.nav

import kotlin.math.PI

/** A place, in degrees */
data class Point(val lat: Double, val lon: Double)

/** A place on a way, and where the way goes from there. bearing: degrees from the north */
data class Spot(val lat: Double, val lon: Double, val bearing: Double) {
    val point get() = Point(lat, lon)
}

internal const val METERS_PER_DEGREE = 111195.0

internal val Double.radians get() = this * (PI / 180)
internal val Double.degrees get() = this * (180 / PI)
