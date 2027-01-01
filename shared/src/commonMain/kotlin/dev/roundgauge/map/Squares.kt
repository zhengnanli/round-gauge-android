package dev.roundgauge.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sinh
import kotlin.math.tan

/** A square of the map. Zoom 0 is the whole world, and each zoom cuts the squares of the one before into four. */
data class Square(val x: Int, val y: Int, val z: Int = Squares.HIGH)

/** An area, and its squares on all zooms of a map file */
data class Squares(val south: Double, val west: Double, val north: Double, val east: Double) {
    private fun columns(z: Int) = column(west, z).let { it..max(it, column(east, z)) }
    private fun rows(z: Int) = row(north, z).let { it..max(it, row(south, z)) }
    private fun size(r: IntRange) = r.last - r.first + 1L

    val count get() = (LOW..HIGH).sumOf { size(columns(it)) * size(rows(it)) }
    /** Small enough for one download */
    val fits get() = count <= MOST

    /** The closest view last, from the middle outward: the limit may cut the rim */
    val all get() = (LOW..HIGH).flatMap { z ->
        val columns = columns(z)
        val rows = rows(z)
        val some = columns.flatMap { x -> rows.map { y -> Square(x, y, z) } }
        val mx = (columns.first + columns.last) / 2.0
        val my = (rows.first + rows.last) / 2.0
        if (z < HIGH) some else some.sortedBy { hypot(it.x - mx, it.y - my) }
    }

    companion object {
        const val LOW = 8
        const val HIGH = 14
        const val MOST = 3000 // OpenFreeMap allows so many for one download (openfreemap.org/tos)

        // From degrees to squares and back
        fun column(longitude: Double, z: Int) = floor((longitude + 180) / 360 * (1 shl z)).toInt().coerceIn(0, (1 shl z) - 1)
        fun row(latitude: Double, z: Int) = floor(down(latitude.coerceIn(-85.0, 85.0)) * (1 shl z)).toInt().coerceIn(0, (1 shl z) - 1)
        fun longitude(x: Double, z: Int) = x / (1 shl z) * 360 - 180
        fun latitude(y: Double, z: Int) = atan(sinh(PI * (1 - 2 * y / (1 shl z)))) * (180 / PI)

        /** From the north of the map, 0, to its south, 1 */
        fun down(latitude: Double): Double {
            val s = latitude * PI / 180
            return (1 - ln(tan(s) + 1 / cos(s)) / PI) / 2
        }
    }
}
