package dev.roundgauge.nav

import dev.roundgauge.fixed
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The signals of the satellites, what the receiver writes about its position, and the texts of the page "GPS" */
object Gnss {
    /** In the order of the page. number: as in GnssStatus of Android. letter: as in the RINEX files. bands: MHz and name */
    enum class System(val number: Int, val letter: Char, val title: String, private vararg val bands: Pair<Double, String>) {
        GPS(1, 'G', "GPS", 1575.42 to "L1", 1227.6 to "L2", 1176.45 to "L5"),
        GALILEO(6, 'E', "Galileo", 1575.42 to "E1", 1176.45 to "E5a", 1207.14 to "E5b", 1191.795 to "E5", 1278.75 to "E6"),
        GLONASS(3, 'R', "GLONASS", 1202.025 to "L3"),
        BEIDOU(5, 'C', "BeiDou", 1561.098 to "B1I", 1575.42 to "B1C", 1176.45 to "B2a", 1207.14 to "B2b", 1268.52 to "B3I"),
        QZSS(4, 'J', "QZSS", 1575.42 to "L1", 1227.6 to "L2", 1176.45 to "L5", 1278.75 to "L6"),
        NAVIC(7, 'I', "NavIC", 1575.42 to "L1", 1176.45 to "L5", 2492.028 to "S"),
        SBAS(2, 'S', "SBAS", 1575.42 to "L1", 1227.6 to "L2", 1176.45 to "L5"),
        OTHER(0, '?', "Others");

        /** The name of a frequency in this system. A frequency without a name: its MHz. null: not known */
        fun band(mhz: Double?) = when {
            mhz == null -> ""
            // Each GLONASS satellite has a frequency of its own in these two bands
            this == GLONASS && mhz > 1597.5 && mhz < 1606 -> "L1"
            this == GLONASS && mhz > 1242 && mhz < 1249.5 -> "L2"
            else -> bands.find { abs(it.first - mhz) < 1 }?.second ?: mhz.roundToLong().toString()
        }

        companion object {
            fun of(number: Int) = entries.find { it.number == number } ?: OTHER
        }
    }

    /** A satellite that sends on two bands has two of them. strength: dB-Hz, 0: none is heard. mhz null: not known */
    data class Signal(
        val system: System, val id: Int, val strength: Double, val elevation: Double, val azimuth: Double, val mhz: Double?,
        val almanac: Boolean, val ephemeris: Boolean, val used: Boolean,
    ) {
        val name get() = "${system.letter}$id"
        val band get() = system.band(mhz)

        /** Without the orbit both angles are 0 */
        val placed get() = elevation != 0.0 || azimuth != 0.0
    }

    /** What the receiver writes as text (NMEA 0183), and Android does not give in another way. null and 0: not known */
    class Nmea {
        var pdop: Double? = null; private set // how much the places of the satellites spread the error
        var hdop: Double? = null; private set
        var vdop: Double? = null; private set
        var seaLevel: Double? = null; private set // the height above the sea, m
        var dimensions = 0; private set
        var quality = 0; private set

        /** Without a position all of it is old */
        fun clear() {
            pdop = null
            hdop = null
            vdop = null
            seaLevel = null
            dimensions = 0
            quality = 0
        }

        fun read(line: String) {
            val end = line.indexOf('*')
            if (end < 7 || line.length < end + 3 || line[0] != '$') return
            val sum = line.substring(1, end).fold(0) { sum, c -> sum xor c.code }
            if (!sum.toString(16).padStart(2, '0').equals(line.substring(end + 1, end + 3), ignoreCase = true)) return
            val f = line.substring(0, end).split(",")
            fun number(i: Int) = f[i].toDoubleOrNull()
            if (f[0].endsWith("GSA") && f.size > 17) {
                val p = number(15) ?: return
                if (!(p < 50)) return // no position: 99.99
                pdop = p
                hdop = number(16)
                vdop = number(17)
                dimensions = number(2)?.toInt() ?: 0
            } else if (f[0].endsWith("GGA") && f.size > 9) {
                quality = number(6)?.toInt() ?: 0
                seaLevel = if (quality > 0) number(9) else null
            }
        }

        val kind: String get() {
            val d = if (dimensions == 2) "2D" else "3D"
            return when (quality) {
                2 -> "$d, with corrections"
                4, 5 -> "$d, RTK"
                6 -> "Estimated"
                else -> d
            }
        }
    }

    // The texts

    fun meters(m: Double, miles: Boolean) = if (miles) (m / 0.3048).fixed(0, group = true) + " ft" else m.fixed(1, group = true) + " m"

    /** The accuracy on the map, for a short look. Without a new position for 10 seconds (age, in ms) the old one says nothing */
    fun shortly(accuracy: Double, age: Long, miles: Boolean) =
        if (accuracy < 0 || age >= 10000) "No GPS" else if (miles) "GPS ± ${(accuracy / 0.3048).fixed(0)} ft" else "GPS ± ${accuracy.fixed(0)} m"

    fun speed(v: Double, miles: Boolean) = if (miles) (v * 2.236936).fixed(1) + " mph" else (v * 3.6).fixed(1) + " km/h"

    fun direction(bearing: Double): String {
        val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return "${bearing.roundToLong() % 360}° ${names[((bearing % 360 + 360) % 360 / 45).roundToInt() % 8]}"
    }

    fun coordinate(v: Double, plus: String, minus: String) = abs(v).fixed(6) + "° " + if (v < 0) minus else plus
}
