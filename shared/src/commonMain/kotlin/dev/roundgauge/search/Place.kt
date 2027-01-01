package dev.roundgauge.search

import dev.roundgauge.nav.Point
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

data class Place(val name: String, val detail: String, val lat: Double, val lon: Double) {
    val point get() = Point(lat, lon)
}

/** The same as Route.meters() */
internal fun meters(lat1: Double, lon1: Double, lat2: Double, lon2: Double) =
    hypot((lat2 - lat1) * 111195, (lon2 - lon1) * 111195 * cos((lat1 + lat2) / 2 * PI / 180))

internal fun Place.metersTo(p: Place) = meters(lat, lon, p.lat, p.lon)

/** The map may have a place twice, as a point and as a building */
internal fun Iterable<Place>.once(most: Int = Int.MAX_VALUE): List<Place> {
    val all = mutableListOf<Place>()
    for (p in this) if (all.size < most && all.none { it.name == p.name && it.metersTo(p) < 60 }) all += p
    return all
}
