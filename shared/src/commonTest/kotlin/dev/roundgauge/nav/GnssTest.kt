package dev.roundgauge.nav

import dev.roundgauge.fixed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The page "GPS", without a phone */
class GnssTest {
    /** With its check sum */
    private fun line(s: String) = "$" + s + "*" + s.fold(0) { sum, c -> sum xor c.code }.toString(16).uppercase().padStart(2, '0') + "\r\n"

    @Test fun bands() {
        for ((system, mhz, name) in listOf(
            Triple(1, 1575.42, "L1"), Triple(1, 1176.45, "L5"), Triple(6, 1575.42, "E1"), Triple(6, 1176.45, "E5a"), Triple(6, 1207.14, "E5b"), Triple(5, 1561.098, "B1I"), Triple(5, 1575.42, "B1C"),
            Triple(5, 1176.45, "B2a"), Triple(3, 1598.0625, "L1"), Triple(3, 1605.375, "L1"), Triple(3, 1242.9375, "L2"), Triple(3, 1248.625, "L2"), Triple(7, 2492.028, "S"), Triple(2, 1575.42, "L1"), Triple(1, 1300.4, "1300"),
        )) assertEquals(name, Gnss.System.of(system).band((mhz * 1e6).toFloat() / 1e6), "$system $mhz") // Android gives the frequency as a float
        assertEquals("", Gnss.System.GPS.band(null))
        assertEquals("?7 G7 S7 R7 J7 C7 E7 I7 ?7", (0..8).joinToString(" ") { Gnss.Signal(Gnss.System.of(it), 7, 30.0, 1.0, 1.0, null, true, true, true).name })
        assertEquals("GPS Galileo GLONASS BeiDou QZSS NavIC SBAS Others", Gnss.System.entries.joinToString(" ") { it.title })
    }

    @Test fun nmea() {
        val n = Gnss.Nmea()
        n.read("\$GPGSA,A,3,04,05,,09,12,,,24,,,,,2.5,1.3,2.1*39\r\n") // the example in the descriptions of NMEA
        assertEquals(listOf(2.5, 1.3, 2.1), listOf(n.pdop, n.hdop, n.vdop))
        assertEquals(3, n.dimensions)
        n.read("\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47")
        assertEquals(545.4, n.seaLevel)
        assertEquals(1, n.quality)
        assertEquals("3D", n.kind)
        n.read("\$GPGSA,A,3,04,05,,09,12,,,24,,,,,9.5,1.3,2.1*39\r\n")
        assertEquals(2.5, n.pdop, "a damaged line")
        n.read(line("GNGSA,A,1,,,,,,,,,,,,,99.99,99.99,99.99,1"))
        n.read(line("GNGSA,A,1,,,,,,,,,,,,,,,,4"))
        assertEquals(2.5, n.pdop, "a system without a position")
        n.read(line("GNGSA,A,2,03,14,,,,,,,,,,,3.6,1.8,3.1,1"))
        n.read(line("GNGGA,172814.00,2803.208136,N,08225.981423,W,2,08,1.1,-19.7,M,-24.8,M,,"))
        assertEquals(3.1, n.vdop)
        assertEquals(-19.7, n.seaLevel)
        assertEquals("2D, with corrections", n.kind)
        for (s in listOf("", "$", "$*", "*", "\$GPGSA*", "\$GPGSA,A,3*", "GPGSA,1*00", line("GPGSA"), line("GPGGA,,,,,,,,,"), line("GPTXT,01,01"))) n.read(s)
        assertNull(n.seaLevel, "no position")
        n.clear()
        assertNull(n.pdop)
        assertEquals(0, n.dimensions)
    }

    @Test fun texts() {
        assertEquals("328 ft, 1,234.6 m", Gnss.meters(100.0, true) + ", " + Gnss.meters(1234.56, false))
        assertEquals("22.4 mph, 36.0 km/h", Gnss.speed(10.0, true) + ", " + Gnss.speed(10.0, false))
        assertEquals("122.419400° W, 37.774900° N", Gnss.coordinate(-122.4194, "E", "W") + ", " + Gnss.coordinate(37.7749, "N", "S"))
        assertEquals("0° N, 0° N, 337° NW, 338° N, 135° SE", listOf(0.0, 359.7, 337.0, 338.0, 135.0).joinToString { Gnss.direction(it) })
        assertEquals("GPS ± 5 m, GPS ± 15 ft, No GPS, No GPS", listOf(Gnss.shortly(4.7, 1000, false), Gnss.shortly(4.7, 1000, true), Gnss.shortly(4.7, 10000, true), Gnss.shortly(-1.0, 0, true)).joinToString())
    }

    @Test fun reading() {
        fun GpsReading.value(name: String, miles: Boolean = false) = rows(miles, 1250).firstOrNull { it.first == name }?.second
        val g = GpsReading(Point(37.7749, -122.4194), 4.7, 16.0, -16.0, 3.0, 10.0, 0.5, 337.6, 2.4, at = 1_700_000_000_000)
        assertEquals("37.774900° N", g.value("Latitude"))
        assertEquals("122.419400° W", g.value("Longitude"))
        assertEquals("± 4.7 m", g.value("Accuracy"))
        assertEquals("± 15 ft", g.value("Accuracy", miles = true))
        assertEquals("52 ft", g.value("Height above the sea", miles = true))
        assertEquals("-16.0 m", g.value("Height, WGS 84"))
        assertEquals("± 3.0 m", g.value("Accuracy of the height"))
        assertEquals("36.0 km/h  ± 1.8 km/h", g.value("Speed"))
        assertEquals("22.4 mph  ± 1.1 mph", g.value("Speed", miles = true))
        assertEquals("36.0 km/h", g.copy(speedAccuracy = null).value("Speed"))
        assertEquals("338° N  ± 2°", g.value("Direction"))
        assertEquals("2023-11-14 22:13:20", g.value("Time, UTC"))
        assertEquals("1.3 s", g.value("Age"))
        assertNull(g.value("Floor")) // only in few buildings
        assertNull(g.value("Comes from"))
        val stands = g.copy(accuracy = null, heightAccuracy = null, seaHeight = null, speed = null, course = null, floor = 2, source = "A simulation")
        assertEquals(listOf("–", "–", "–", "–", "–", "2", "A simulation"), listOf("Accuracy", "Accuracy of the height", "Speed", "Direction", "Height above the sea", "Floor", "Comes from").map { stands.value(it) })
        assertEquals(List(9) { "–" } + "1.3 s", GpsReading().rows(true, 1250).map { it.second })
    }

    @Test fun numbers() {
        assertEquals(listOf("2.3", "-2.3", "0.10", "1.01", "12", "NaN", "0.000001"), listOf(2.25.fixed(1), (-2.25).fixed(1), 0.1.fixed(2), 1.006.fixed(2), 12.4.fixed(0), Double.NaN.fixed(1), 1e-6.fixed(6)))
        assertEquals(listOf("1,234,568", "999", "-1,000.5"), listOf(1234567.8.fixed(0, true), 999.0.fixed(0, true), (-1000.5).fixed(1, true)))
    }
}
