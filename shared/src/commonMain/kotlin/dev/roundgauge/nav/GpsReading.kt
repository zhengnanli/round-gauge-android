package dev.roundgauge.nav

import dev.roundgauge.fixed
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * The page "GPS": the position as the phone gives it, before the app moves it onto a road. null: not known.
 * iOS writes numbers below 0 for what it does not know. It tells apps nothing about the satellites; Android does, see Gnss.
 */
data class GpsReading(
    val place: Point? = null,
    val accuracy: Double? = null, // meters
    val seaHeight: Double? = null, // meters above the sea
    val height: Double? = null, // above the ellipsoid of WGS 84
    val heightAccuracy: Double? = null,
    val speed: Double? = null, // m/s
    val speedAccuracy: Double? = null,
    val course: Double? = null, // degrees
    val courseAccuracy: Double? = null,
    val at: Long? = null, // ms since 1970
    val floor: Int? = null, // only iOS, and only in few buildings
    val source: String? = null, // only iOS
) {
    /** Names and values. age: of the position, in ms */
    fun rows(miles: Boolean, age: Long?): List<Pair<String, String>> {
        fun within(v: Double?, text: (Double) -> String) = if (v == null) "" else "± " + text(v)
        fun meters(v: Double) = Gnss.meters(v, miles)
        fun speed(v: Double) = Gnss.speed(v, miles)
        return listOfNotNull(
            "Latitude" to place?.let { Gnss.coordinate(it.lat, "N", "S") },
            "Longitude" to place?.let { Gnss.coordinate(it.lon, "E", "W") },
            "Accuracy" to within(accuracy, ::meters),
            "Height above the sea" to seaHeight?.let(::meters),
            "Height, WGS 84" to height?.let(::meters),
            "Accuracy of the height" to within(heightAccuracy, ::meters),
            "Speed" to speed?.let { "${speed(it)}  ${within(speedAccuracy, ::speed)}" },
            "Direction" to course?.let { c -> "${Gnss.direction(c)}  ${within(courseAccuracy) { "${it.roundToInt()}°" }}" },
            floor?.let { "Floor" to "$it" },
            "Time, UTC" to at?.let { Instant.fromEpochSeconds(it / 1000).toString().replace('T', ' ').removeSuffix("Z") },
            "Age" to age?.let { "${(max(0, it) / 1000.0).fixed(1)} s" },
            source?.let { "Comes from" to it },
        ).map { (name, value) -> name to (value?.trim()?.ifEmpty { null } ?: "–") }
    }
}
