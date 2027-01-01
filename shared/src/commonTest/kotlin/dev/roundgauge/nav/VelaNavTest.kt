package dev.roundgauge.nav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer
import okio.ByteString.Companion.decodeHex

/** The messages to Vela Nav on a CMF watch */
class VelaNavTest {
    private fun hex(s: String) = s.decodeHex().toByteArray()
    private fun buffer(b: ByteArray) = Buffer().write(b)
    private fun step(type: Int, from: Int, to: Int, street: String) = Route.Step(type, from, to, 60.0, "Turn", street)

    private val lat = 37.8
    private val lon = -122.4
    private val k = 1 / 111195.0
    private val kx = k / cos(lat.radians)

    /** Puts a line together as the watch does; null: the watch would refuse it */
    private fun line(bodies: List<ByteArray>): List<Pair<Double, Double>>? {
        val b = buffer(bodies.first())
        val e = buffer(bodies.last())
        if (b.readByte() != 'B'.code.toByte() || e.readByte() != 'E'.code.toByte()) return null
        val id = b.readByte()
        val n = b.readShortLe().toInt()
        val unit = b.readByte().toInt() and 255
        if (n > 512 || unit == 0 || e.readByte() != id || e.readShortLe().toInt() != n) return null
        val all = mutableListOf<Pair<Double, Double>>()
        for (part in bodies.drop(1).dropLast(1)) {
            val r = buffer(part)
            if (part.size + 3 > 128 || r.readByte() != 'R'.code.toByte() || r.readByte() != id || r.readShortLe().toInt() != all.size) return null
            repeat(r.readByte().toInt()) { all += r.readShortLe().toDouble() * unit to r.readShortLe().toDouble() * unit }
        }
        return all.takeIf { it.size == n }
    }

    private class Street(val main: Boolean, val points: List<Pair<Int, Int>>)

    /** Reads a set of streets as the watch does, in meters like the line. null: the watch would refuse it */
    private fun streets(bodies: List<ByteArray>): List<Street>? {
        val g = buffer(bodies.first())
        val e = buffer(bodies.last())
        if (g.readByte() != 'G'.code.toByte() || e.readByte() != 'J'.code.toByte()) return null
        val id = g.readByte()
        val x = g.readIntLe()
        val y = g.readIntLe()
        val all = mutableListOf<Street>()
        for (part in bodies.drop(1).dropLast(1)) {
            val h = buffer(part)
            if (part.size + 3 > 128 || h.readByte() != 'H'.code.toByte() || h.readByte() != id) return null
            while (!h.exhausted()) {
                val n = h.readByte().toInt()
                val main = h.readByte().toInt() == 1
                if (n !in 2..30) return null
                all += Street(main, List(n) { x + h.readShortLe() to y + h.readShortLe() })
            }
        }
        val points = all.sumOf { it.points.size }
        return all.takeIf { e.readByte() == id && e.readShortLe().toInt() == all.size && e.readShortLe().toInt() == points && all.size <= 240 && points <= 1200 }
    }

    /** A square of the map in the form of TileEncoder with these features: kind, then x, y ... in 1/4096 of its side */
    private fun square(tx: Int, ty: Int, vararg roads: Pair<Int, List<Int>>): ByteArray {
        val b = Buffer().writeShortLe(tx).writeShortLe(ty)
        fun varint(v: Int) {
            var rest = v
            while (rest and 127.inv() != 0) {
                b.writeByte(rest and 127 or 128)
                rest = rest ushr 7
            }
            b.writeByte(rest)
        }
        for ((kind, p) in roads.sortedBy { it.first }) {
            b.writeByte(kind)
            varint(1)
            varint(p.size / 2)
            for (i in p.indices) (p[i] - if (i < 2) 0 else p[i - 2]).let { varint(it shl 1 xor (it shr 31)) }
        }
        return b.readByteArray()
    }

    /** The two frames were made with another program (PyCryptodome) */
    @Test fun frames() {
        val key = hex("000102030405060708090a0b0c0d0e0f")
        val ping = hex("f50010ffff0001000190a7d7a03ccf08ff2d1d1569f9684f3d6223")
        val text = hex("f50020ffff0001000190a5aedf4efb29b2343e7fd77e9aaeaa3d4a18acb514df26f08337aa5b410b69fadd")
        assertContentEquals(ping, VelaNav.frame(key, VelaNav.PING, ByteArray(1)))
        assertContentEquals(text, VelaNav.frame(key, VelaNav.MESSAGE, "\u0003n1T\u0007Main Street".encodeToByteArray()))
        assertNull(VelaNav.key("GETSECRET:000102030405060708090A0B0C0D"), "half of a key")
        assertContentEquals(key, VelaNav.key("x\r\nGETSECRET:000102030405060708090A0B0C0D0E0F,OK\r\n"))

        val r = VelaNav.Reader()
        val got = text.toList().chunked(20).flatMap { r.read(key, it.toByteArray()) }.single()
        assertEquals(VelaNav.MESSAGE, got.what)
        assertEquals(16, got.data.size, "a frame in parts")
        assertEquals(2, r.read(key, ping + text).size, "two frames at once")
        assertTrue(r.read(ByteArray(16), text).isEmpty(), "a frame with another key")
        assertTrue(r.read(key, text.copyOf(30)).isEmpty() && r.read(key, ping).size == 1, "a frame after one that never ends")
        assertTrue(r.read(key, hex("f50008ffff00010001004801020304")).isEmpty() && r.read(key, ping).size == 1, "a short frame of Nothing X")
        assertTrue(r.read(key, hex("f50000ffff000100010048") + ping).size == 1, "an empty one")

        // From the watch: zeros where the phone has 00 01 00 01. Also made with PyCryptodome
        val answer = r.read(key, hex("f50010ffff00000000b0a7c6f98f34ce73ae5f296e3654a11b0d43")).single()
        assertEquals(VelaNav.PING + VelaNav.ANSWER, answer.what)
        assertContentEquals(byteArrayOf(0, 3, 1), answer.data)
        val asks = r.read(key, hex("f50010ffff00000000b0a688bab4c652de70da11d6604ea5b6d9cd")).single()
        assertEquals(VelaNav.FROM_APP, asks.what)
        assertContentEquals(VelaNav.ASKS, asks.data.copyOfRange(2, 5))
    }

    /** 1 km to the north, a turn to the right, 100 m, a turn to the left, 400 m */
    @Test fun shortRoute() {
        fun place(north: Int, east: Int) = Point(lat + north * k, lon + east * kx)
        val s = Route(listOf(place(0, 0), place(500, 0), place(1000, 0), place(1000, 100), place(1400, 100)),
            listOf(step(1, 0, 2, "First Street"), step(10, 2, 3, "Second Street"), step(15, 3, 4, "Third Street"), step(4, 4, 4, "")))
        val l = VelaNav.Line(s)
        val points = assertNotNull(line(l.bodies(7, 1)))
        assertEquals(4, points.size, "without the point that is not needed")
        assertFalse(l.coarse)
        assertTrue(abs(points[3].first - 100) <= 1 && abs(points[3].second - 1400) <= 1, "its end")

        fun state(at: Point, bearing: Double, lost: Boolean = false, limit: Int = 0, miles: Boolean = true, hours24: Boolean = false, complete: Boolean = false) =
            VelaNav.state(l, Spot(at.lat, at.lon, bearing), sure = true, lost, limit, miles, hours24, complete)
        s.moved(place(800, 0), 5.0)
        val state = state(place(800, 0), 90.0, limit = 50, miles = false, hours24 = true, complete = true)
        assertEquals(25, state.size)
        val b = buffer(state)
        assertEquals(listOf('S'.code, 1 or 16 or 32 or 64), List(2) { b.readByte().toInt() }, "the flags")
        assertEquals(listOf(6, 200, 3, 100), List(4) { if (it % 2 == 0) b.readByte().toInt() else b.readShortLe().toInt() }, "the next two turns")
        assertEquals(listOf(70, s.secondsToGo.roundToInt(), 50), listOf(b.readShortLe().toInt(), b.readShortLe().toInt(), b.readByte().toInt()), "what is left, and the limit")
        assertEquals(0, b.readIntLe())
        assertTrue(abs(b.readIntLe() - 800) <= 1)
        assertEquals(listOf(16384, 1), List(2) { b.readShortLe().toInt() }, "where the car is")
        assertEquals("TSecond Street", VelaNav.text(s).decodeToString())
        assertEquals(12, state(place(0, 0), 0.0, lost = true)[2], "beside the route")
        s.moved(place(1395, 100), 5.0)
        val end = state(place(1395, 100), 0.0)
        assertTrue(s.arrived)
        assertEquals(listOf(1 or 2 or 8 or 16, 13, 0), listOf(end[1], end[2], end[5]).map { it.toInt() }, "the arrival")
        assertEquals("TDestination", VelaNav.text(s).decodeToString(), "the goal has no name")
        assertContentEquals(ByteArray(25).also { it[0] = 'S'.code.toByte() }, VelaNav.end())
    }

    /** 100 bytes of text, and only whole letters */
    @Test fun longName() {
        val r = Route(listOf(Point(lat, lon), Point(lat + k, lon), Point(lat + 900 * k, lon)), listOf(step(1, 0, 1, ""), step(10, 1, 2, "a" + "ü".repeat(80)), step(4, 2, 2, "")))
        val cut = VelaNav.text(r)
        assertEquals(100, cut.size)
        assertFalse('\uFFFD' in cut.decodeToString())
        val m = VelaNav.message(256 + 9, cut)
        assertEquals("n1T\t", m.decodeToString(0, 4), "a message has its number")
        assertTrue(m.size <= 128)
    }

    /** The route goes north through the middle of a square of the map, 1/4096 of its side is 0.47 m here */
    @Test fun streetsNearRoute() {
        val tx = 2620
        val ty = 6332
        val mid = (tx + 0.5) * 360 / (1 shl 14) - 180
        fun edge(y: Int) = atan(sinh(PI * (1 - y / 8192.0))).degrees
        val r = Route(listOf(Point(edge(ty + 1), mid), Point(edge(ty), mid)), listOf(step(1, 0, 1, "First Street"), step(4, 1, 1, "")))
        val l = VelaNav.Line(r)
        val (rail, service, minor, primary) = listOf(4, 5, 6, 9)
        val roads = square(tx, ty, primary to listOf(0, 2048, 4096, 2048), minor to listOf(2148, 4096, 2148, 3000), service to listOf(2060, 4000, 2090, 4000),
            rail to listOf(0, 3000, 4096, 3000), minor to listOf(3900, 4096, 3900, 3000))
        val got = assertNotNull(streets(VelaNav.streets(l, listOf(roads), 5)))
        assertEquals(3, got.size, "without the railway and the street 870 m away")
        val (main, street, drive) = got
        assertTrue(main.main && abs(main.points[0].second - r.length / 2) < 3 && main.points[0].first < -900 && main.points[1].first > 900, "the main road crosses the route in the middle")
        assertTrue(!street.main && abs(street.points[0].first - 47) <= 2 && abs(street.points[0].second) <= 2, "a street 47 m beside the route")
        assertTrue(abs(drive.points[0].first - 6) <= 1, "driveways come last")
        val grid = Array(400) { i -> minor to (i % 20 * 200).let { x -> (i / 20 * 200).let { y -> listOf(x, y, x + 60, y + 90, x + 150, y) } } }
        assertEquals(240, streets(VelaNav.streets(l, listOf(square(tx, ty, *grid)), 6))?.size, "no more streets than the watch has room for")
        assertEquals(0, streets(VelaNav.streets(l, emptyList(), 7))?.size, "no map")
    }

    /** How far the farthest of the points from a to b is from the line, in meters */
    private fun error(line: List<Pair<Double, Double>>, l: VelaNav.Line, a: Double, b: Double): Double {
        var most = 0.0
        var m = a
        while (m <= b) {
            val p = l.route.at(m)
            val x = l.x(p.lon)
            val y = l.y(p.lat)
            most = max(most, line.zipWithNext { (ax, ay), (bx, by) ->
                val dx = bx - ax
                val dy = by - ay
                val s = dx * dx + dy * dy
                val t = if (s == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / s).coerceIn(0.0, 1.0)
                hypot(x - ax - t * dx, y - ay - t * dy)
            }.min())
            m += 20
        }
        return most
    }

    /** 200 km with a bend each 50 m: too many points for the watch */
    @Test fun longRoute() {
        val n = 4000
        val way = List(n) { Point(lat + it * 50 * k, lon + 60 * sin(it / 3.0) * kx + 4000 * sin(it / 400.0) * kx) }
        val r = Route(way, listOf(step(1, 0, n - 1, "Long Road"), step(4, n - 1, n - 1, "")))
        for (at in listOf(0, 2000, 3990)) {
            r.moved(way[at], 5.0)
            val l = VelaNav.Line(r)
            val points = assertNotNull(line(l.bodies(300, 1)))
            assertTrue(points.size == 512 && l.coarse)
            // The watch gets whole units of 7 m here
            assertTrue(error(points, l, r.done, minOf(r.length, r.done + 5000)) < 8, "a long line is exact near the car, at $at")
            assertTrue(error(points, l, 0.0, r.length) < 150, "a long line keeps its shape, at $at")
            assertTrue(l.ahead(r.done) > 0 && l.ahead(r.length) == 511, "the points ahead")
        }
    }
}
