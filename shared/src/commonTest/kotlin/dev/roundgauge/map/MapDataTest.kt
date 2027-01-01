package dev.roundgauge.map

import dev.roundgauge.fixed
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.IOException

/** The parts of the map that need no file */
class MapDataTest {
    @Test fun area() {
        val s = Squares(37.76, -122.45, 37.80, -122.39)
        assertEquals(s.count, s.all.size.toLong())
        assertEquals(s.all.size, s.all.toSet().size)
        assertTrue(s.count < 40 && s.fits)
        assertEquals(Square(2619, 6331), s.all.last().copy(x = 2619, y = 6331)) // the closest zoom comes last
        assertTrue(Squares(30.0, -90.0, 35.0, -80.0).count > Squares.MOST)
        assertTrue(!Squares(-90.0, -180.0, 90.0, 180.0).fits)
        assertTrue(Squares(-20.0, 179.0, -19.9, -179.0).count > 0) // over the date line
    }

    @Test fun squares() {
        assertEquals(Square(2620, 6332), Square(Squares.column(-122.4194, 14), Squares.row(37.7749, 14)))
        assertEquals(26 to 16357, Squares.row(90.0, 14) to Squares.row(-90.0, 14)) // the map ends at 85 degrees
        assertEquals(0 to 16383, Squares.column(-181.0, 14) to Squares.column(180.0, 14))
        for (n in listOf(26, 6332, 16357)) assertEquals(Square(n, n), Square(Squares.column(Squares.longitude(n + 0.5, 14), 14), Squares.row(Squares.latitude(n + 0.5, 14), 14)))
        // The first numbers of the curve, from the specification of PMTiles
        assertEquals(listOf(0L, 1, 2, 3, 4, 5), listOf(PmTiles.id(0, 0, 0), PmTiles.id(1, 0, 0), PmTiles.id(1, 0, 1), PmTiles.id(1, 1, 1), PmTiles.id(1, 1, 0), PmTiles.id(2, 0, 0)))
        assertEquals(256, (0..255).map { PmTiles.id(4, it % 16, it / 16) }.toSet().size)
    }

    @Test fun simplify() {
        assertEquals(3, TileEncoder.simplify(intArrayOf(0, 0, 10, 1, 20, 0, 20, 20), 2.0).size / 2)
        assertContentEquals(intArrayOf(0, 0, 20, 0), TileEncoder.simplify(intArrayOf(0, 0, 10, 1, 20, 0), 2.0))
        assertContentEquals(intArrayOf(5, 5), TileEncoder.simplify(intArrayOf(5, 5), 2.0))
        assertEquals(5.0, TileEncoder.distance(3.0, 4.0, 0.0, 0.0, 0.0, 0.0))
        assertEquals(1.0, TileEncoder.distance(5.0, 1.0, 0.0, 0.0, 10.0, 0.0))
    }

    /** A tile with one road and one area */
    private fun tile(kind: String, points: IntArray, name: String? = null): ByteArray {
        fun geometry() = Bytes().apply {
            varint(9)
            varint(zigzag(points[0]).toLong())
            varint(zigzag(points[1]).toLong())
            varint((points.size / 2 - 1).toLong() shl 3 or 2)
            for (i in 2 until points.size) varint(zigzag(points[i] - points[i - 2]).toLong())
        }
        val feature = Bytes().apply {
            field(18, Bytes().apply { byte(0); byte(0) })
            byte(24)
            byte(2)
            field(34, geometry())
        }
        val layer = Bytes().apply {
            field(10, if (name == null) "transportation" else "transportation_name")
            field(26, if (name == null) "class" else "name")
            field(34, Bytes().apply { field(10, name ?: kind) })
            field(18, feature)
        }
        return Bytes().apply { field(26, layer) }.done()
    }

    @Test fun encoder() {
        val t = TileEncoder(4684, 6266, tile("primary", intArrayOf(100, 200, 300, 200)))
        // The square, then the kind, one part, two points, and the steps in zigzag
        assertContentEquals(byteArrayOf(0x4C, 0x12, 0x7A, 0x18, 9, 1, 2, 0xC8.toByte(), 1, 0x90.toByte(), 3, 0x90.toByte(), 3, 0), t.bytes)
        assertEquals(1, t.lines.size)
        assertContentEquals(byteArrayOf(1, 0, 2, 0), TileEncoder(1, 2, ByteArray(0)).bytes)
        assertContentEquals(byteArrayOf(1, 0, 2, 0), TileEncoder(1, 2, tile("path", intArrayOf(0, 0, 100, 0))).bytes)
    }

    @Test fun roads() {
        val t = TileEncoder(1, 1, tile("primary", intArrayOf(0, 1000, 4096, 1000)) + tile("", intArrayOf(0, 1000, 4096, 1000), "Main Street"))
        assertEquals("Main Street", t.road(500.0, 1010.0, 50.0))
        assertEquals("", t.road(500.0, 1100.0, 50.0))
        assertEquals(0.0 to -10.0, t.toRoad(500.0, 1010.0, 90.0, 1.0)) // it goes east, 10 m to the north
        assertEquals(0.0 to 0.0, t.toRoad(500.0, 1019.0, 90.0, 1.0)) // too far away
        assertEquals(0.0 to 0.0, t.toRoad(500.0, 3000.0, 90.0, 1.0))
    }

    /** Two maps of one place: both tiles in a row */
    @Test fun twoTiles() {
        val a = tile("primary", intArrayOf(0, 0, 100, 0))
        val b = tile("minor", intArrayOf(0, 50, 100, 50))
        assertEquals(2, TileEncoder(1, 1, a + b).lines.size)
    }

    @Test fun brokenTiles() {
        val whole = tile("primary", intArrayOf(100, 200, 300, 200))
        for (n in 2 until whole.size) assertFailsWith<IOException>("$n") { TileEncoder(1, 1, whole.copyOf(n)) }
        for (bad in listOf(byteArrayOf(0x1f), byteArrayOf(26, -1, -1, -1, -1, 127), "<html>".encodeToByteArray())) {
            assertFailsWith<IOException> { TileEncoder(1, 1, bad) }
            assertFailsWith<IOException> { Shortbread.openMapTiles(bad) }
        }
    }

    @Test fun layers() {
        assertEquals(Shortbread.Layers.SHORTBREAD, Shortbread.layers("""{"vector_layers":[{"id":"streets"},{"id":"street_labels"}]}"""))
        assertEquals(Shortbread.Layers.OPEN_MAP_TILES, Shortbread.layers("""{"vector_layers":[{"id":"transportation"}]}"""))
        for (other in listOf("""{"vector_layers":[{"id":"roads"}]}""", """{"vector_layers":[]}""", """{"vector_layers":7}""", "{}", "[]", "", "no JSON", """{"vector_layers":[7]}""")) assertNull(Shortbread.layers(other), other)
        assertTrue(Shortbread.openMapTiles(ByteArray(0)).isEmpty())
    }

    @Test fun houseNumbers() {
        assertEquals("710" to "20th Ave", Census.split("710 20th Ave"))
        assertEquals("13b" to "Main St", Census.split(" 13b  Main St"))
        for (none in listOf("coffee", "", "710", "710 11", "20th St")) assertNull(Census.split(none), none)
        val answer = """{"result":{"addressMatches":[{"coordinates":{"x":-122.48,"y":37.77},"matchedAddress":"710 20TH AVE, SAN FRANCISCO, CA, 94121"},{"coordinates":{"x":1,"y":2},"matchedAddress":"SHORT, CA"}]}}"""
        assertEquals(listOf(Census.House("710 20th Ave", "San Francisco, CA, 94121", 37.77, -122.48)), Census.read(answer))
        for (bad in listOf("", "{}", "[]", """{"result":{}}""", """{"result":{"addressMatches":[{"coordinates":{},"matchedAddress":"A, B, C"}]}}""")) assertFailsWith<IOException>(bad) { Census.read(bad) }
        assertEquals("https://geocoding.geo.census.gov/geocoder/locations/onelineaddress?address=710%2020th%20Ave%2C%20San%20Francisco%20%26%20more&benchmark=Public_AR_Current&format=json", Census.address("710 20th Ave, San Francisco & more"))
    }

    @Test fun addresses() {
        assertEquals(52, Area.STATES.size) // and Washington DC, Puerto Rico and the Virgin Islands, but not Alaska
        fun address(name: String) = Area.STATES.first { it.name == name }.address
        assertEquals("https://download.geofabrik.de/north-america/us/new-hampshire/new-hampshire-shortbread-1.0.mbtiles", address("New Hampshire"))
        assertEquals("https://download.geofabrik.de/north-america/us/us-virgin-islands/us-virgin-islands-shortbread-1.0.mbtiles", address("Virgin Islands"))
        assertEquals(Area.State("Monaco", "https://example.org/maps/monaco-shortbread-1.0.mbtiles"), Area.at(" https://example.org/maps/monaco-shortbread-1.0.mbtiles "))
        assertEquals("pmtiles", Area.at("https://example.org/A.PMTILES")?.kind)
        for (bad in listOf("", "http://example.org/a.pmtiles", "https://example.org/a.zip", "https:///a.pmtiles", "a.pmtiles")) assertNull(Area.at(bad), bad)
    }

    @Test fun texts() {
        assertEquals(listOf("3.1", "-122.42", "0.00", "7", "1.50", "10.00"), listOf(3.14.fixed(1), (-122.4194).fixed(2), (-0.001).fixed(2), 7.4.fixed(0), 1.5.fixed(2), 9.999.fixed(2)))
        assertEquals("New york", MapFiles.title("new-york.pmtiles"))
    }
}
