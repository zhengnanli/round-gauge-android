package dev.roundgauge.nav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import okio.Buffer

/** How a route is followed */
class RouteTest {
    private val k = 1 / 111195.0 // a meter to the north, in degrees
    private val e = k / cos(33.0.radians) // and to the east
    private fun place(north: Double, east: Double) = Point(33 + north * k, -87 + east * e)
    private fun place(north: Int, east: Int) = place(north.toDouble(), east.toDouble())

    // 1 km north, then 1 km east, then back west on the same street for 500 m
    private val line = listOf(place(0, 0), place(1000, 0), place(1000, 1000), place(1000, 500))
    private val steps = listOf(
        Route.Step(1, 0, 1, 100.0, "Drive north.", "A"), Route.Step(10, 1, 2, 60.0, "Turn right.", "B"),
        Route.Step(13, 2, 3, 30.0, "Make a U-turn.", "B"), Route.Step(4, 3, 3, 0.0, "You have arrived."),
    )
    private fun route() = Route(line, steps)

    @Test fun start() {
        val r = route()
        assertEquals(2500.0, r.length, 3.0)
        assertEquals(10, r.next.type)
        assertEquals(1000.0, r.toStep, 2.0)
        assertEquals(190.0, r.secondsLeft, 1.0)
        assertEquals("B", r.via)
        assertEquals(190.0, r.seconds, 1.0)
    }

    @Test fun follows() {
        val r = route()
        assertTrue(r.moved(place(400, 8), 5.0))
        assertEquals(400.0, r.done, 2.0)
        assertEquals(600.0, r.toStep, 2.0)
        assertEquals(150.0, r.secondsLeft, 1.0)
        assertEquals(-87.0, r.on.lon, 1e-7)
        assertEquals(0.0, r.on.bearing, 0.1)
        val p = r.at(1300.0)
        assertEquals(-87 + 300 * e, p.lon, 1e-5)
        assertEquals(90.0, p.bearing, 0.1)
        assertTrue(r.moved(place(900, 0), 5.0) && r.moved(place(1000, 450), 5.0))
        assertEquals(1450.0, r.done, 3.0) // the first time on the street
        assertEquals(13, r.next.type)
        assertTrue(r.moved(place(1000, 990), 5.0) && r.moved(place(1000, 900), 5.0), "the U-turn")
        assertTrue(r.moved(place(700, 600), 5.0) && !r.near && r.moved(place(690, 600), 5.0) && !r.moved(place(680, 600), 5.0), "off the route after three positions")
        assertTrue(route().moved(place(60, -50), 30.0), "a poor position is not off the route")
    }

    @Test fun arrives() {
        val r = route()
        for (d in 0..2000 step 20) assertTrue(r.moved(if (d < 1000) place(d, 0) else place(1000, d - 1000), 5.0) && !r.arrived, "drive $d")
        for (d in 20..490 step 20) assertTrue(r.moved(place(1000, 1000 - d), 5.0), "back $d")
        assertTrue(r.arrived && r.left < 25)
    }

    /** On the line itself, with the way of the car: the test of the iPhone app */
    @Test fun followsWithBearing() {
        val r = Route(line.take(3), listOf(steps[0], steps[1], Route.Step(4, 2, 2, 0.0, "You have arrived.")))
        for (m in 0..1980 step 20) {
            val p = r.at(m.toDouble())
            assertTrue(r.moved(p.point, 5.0, p.bearing))
            assertEquals(m.toDouble(), r.done, 1.0)
            assertEquals(if (m < 1000) 10 else 4, r.next.type)
        }
        assertTrue(r.arrived)
        val wrong = Route(r.line, r.steps)
        assertEquals(52, (0..60).map { wrong.moved(place(it * 20, 0), 5.0, 0.0) }.indexOf(false)) // straight on at the corner: 40 m after it
        assertFalse(wrong.near)
    }

    /** Reads a piece as the gauge does: the number of points. The ends may be 1 m off */
    private fun points(piece: ByteArray, first: Point, last: Point): Int {
        val b = Buffer().write(piece)
        fun step(): Int {
            var v = 0
            var shift = 0
            do {
                val c = b.readByte().toInt()
                v = v or (c and 127 shl shift)
                shift += 7
            } while (c < 0)
            return v ushr 1 xor -(v and 1)
        }
        fun beside(x: Int, y: Int, p: Point) {
            val w = (1 shl 26).toDouble()
            assertEquals(p.lat, atan(sinh(PI * (1 - 2 * y / w))).degrees, k)
            assertEquals(p.lon, x / w * 360 - 180, 1.2 * k)
        }
        var x = b.readIntLe()
        var y = b.readIntLe()
        var n = 1
        beside(x, y, first)
        while (!b.exhausted()) {
            x += step()
            y += step()
            n++
        }
        beside(x, y, last)
        return n
    }

    @Test fun pieces() {
        val r = route()
        assertTrue(points(r.piece(500.0, 1300.0, 500), place(500, 0), place(1000, 300)) in 5..13, "the corner is round")
        assertEquals(2, points(r.piece(100.0, 900.0, 500), place(100, 0), place(900, 0)), "a straight piece")
        assertTrue(points(r.piece(-500.0, 9000.0, 500), place(0, 0), place(1000, 500)) > 4, "all of the line")
        val zigzag = Route(List(3000) { place(30 * it, it % 2 * 20) }, emptyList()) // each corner counts
        assertTrue(zigzag.piece(0.0, 9000.0, 500).size in 491..500, "a long piece")
        assertTrue(r.piece(-500.0, 2500.0, 40).size <= 40)
    }

    /** Straight on at the corner, 10 m a second. The way of the car tells it sooner than the distance */
    @Test fun wrongTurn() {
        val wrong = route()
        for (d in 0..1000 step 10) assertTrue(wrong.moved(place(d, 3), 5.0, 0.0), "straight road $d")
        val noticed = (1010..2000 step 10).first { !wrong.moved(place(it, 0), 5.0, 0.0) } - 1000
        assertTrue(noticed in 20..40 && !wrong.near, "noticed after $noticed m")
    }

    @Test fun wideCurve() {
        val good = route()
        good.moved(place(900, 0), 5.0, 0.0)
        for ((north, east, way) in listOf(listOf(980, 0, 5), listOf(990, 3, 25), listOf(995, 10, 60), listOf(997, 20, 80), listOf(999, 30, 90), listOf(1000, 45, 90)))
            assertTrue(good.moved(place(north, east), 5.0, way.toDouble()) && good.near)
    }

    @Test fun oppositeWay() {
        val back = route()
        back.moved(place(600, 0), 5.0, 0.0)
        assertEquals(3, (590 downTo 410 step 10).takeWhile { back.moved(place(it, 0), 5.0, 180.0) }.size)
    }

    /** The route leaves the highway to the right, 1 m on 10 m. The car goes straight on, 30 m a second */
    @Test fun missedExit() {
        fun seconds(roads: Boolean, accuracy: Double): Int {
            val exit = Route(listOf(place(0, 0), place(1000, 0), place(3000, 200)), listOf(steps[0], Route.Step(20, 1, 2, 60.0, ""), Route.Step(4, 2, 2, 0.0, "")))
            for (d in 100..4000 step 30) {
                val on = exit.moved(place(d, -3), accuracy, 0.0)
                if (roads) exit.fits(place(d, -3), accuracy, place(d, 0))
                if (d <= 1000) assertTrue(on && exit.doubt == 0.0, "before the exit $d") else if (!on || exit.elsewhere) return (d - 1000) / 30
            }
            return 100
        }
        val distance = seconds(roads = false, 4.0)
        val road = seconds(roads = true, 4.0)
        val poor = seconds(roads = true, 15.0)
        assertTrue(distance >= 14 && road <= 7 && poor > road && poor <= distance, "$distance, $road, $poor s")
    }

    /** Another road 12 m beside the route, which fits a little better at times, says nothing. Later the car is clearly on it, then back */
    @Test fun roadBeside() {
        val r = route()
        for (d in 0..<600 step 20) {
            r.moved(place(d, 7), 5.0, 0.0)
            r.fits(place(d, 7), 5.0, place(d, 12))
        }
        assertTrue(!r.elsewhere && r.near)
        repeat(3) { r.fits(place(600, 30), 5.0, place(600, 31)) }
        assertTrue(r.elsewhere && !r.moved(place(610, 30), 5.0, 0.0) && !r.near, "on the other road")
        r.fits(place(620, 2), 5.0, place(620, 0))
        assertTrue(!r.elsewhere && r.moved(place(620, 2), 5.0, 0.0) && r.near, "back on the route")
    }

    /** The time to the goal follows the pace of the driver, less so for what is far */
    @Test fun pace() {
        val r = route()
        val free = r.secondsToGo
        assertEquals(r.secondsLeft, free, 0.01)
        r.pace = 2.0
        assertEquals(2 * free, r.secondsToGo, 0.01)
        val long = Route(line, listOf(Route.Step(1, 0, 3, 3600.0, ""), Route.Step(4, 3, 3, 0.0, "")))
        long.pace = 2.0
        assertEquals(2400.0 + 3600, long.secondsToGo, 0.01)
    }

    @Test fun words() {
        for ((m, text) in listOf(30.0 to "100 ft", 290.0 to "950 ft", 805.0 to "0.5 mi", 32187.0 to "20 mi", -9.0 to "0 ft")) assertEquals(text, Route.distance(m, true))
        for ((m, text) in listOf(44.0 to "40 m", 420.0 to "400 m", 1540.0 to "1.5 km", 12345.0 to "12 km")) assertEquals(text, Route.distance(m, false))
        for ((m, text) in listOf(30.0 to "100 feet", 805.0 to "0.5 miles", 1609.0 to "1 mile", 32187.0 to "20 miles")) assertEquals(text, Route.spoken(m, true))
        for ((m, text) in listOf(44.0 to "40 meters", 1000.0 to "1 kilometer", 1540.0 to "1.5 kilometers")) assertEquals(text, Route.spoken(m, false))
        assertEquals(listOf("1 min", "59 min", "1 h 0 min", "2 h 5 min"), listOf(3.0, 3540.0, 3590.0, 7500.0).map(Route::time))
        val r = route()
        assertEquals("Turn right.", r.instruction)
        assertEquals(10, r.arrow)
        assertEquals(13, r.then?.type)
        assertEquals("B", r.sign("Home"))
        // 5 km to the next turn: it says nothing yet
        val far = Route(listOf(place(0, 0), place(5000, 0), place(5000, 100)), listOf(steps[0], Route.Step(10, 1, 2, 9.0, "Turn right.", "B"), Route.Step(4, 2, 2, 0.0, "There.")))
        assertTrue(far.far)
        assertEquals("Continue on A", far.instruction)
        assertEquals("Continue on A", far.sign("Home"))
        assertEquals(8, far.arrow)
        assertEquals(10, far.then?.type)
        far.moved(place(5000, 60), 5.0)
        assertEquals("Home", far.sign("Home"))
        assertEquals("There.", far.instruction)
        assertEquals(null, far.then)
    }

    private fun apart(a: Spot, b: Spot) = Route.meters(a.point, b.point)

    /** The drawn line: a roundabout of 12 m that a road enters and leaves at a right angle */
    @Test fun roundCorners() {
        val ring = listOf(place(-200, 0)) + (0..10).map { place(-12 * cos(PI * it / 10), 12 * sin(PI * it / 10)) } + place(200, 0)
        val r = Route(ring, steps)
        fun turn(a: Spot, b: Spot) = abs((b.bearing - a.bearing + 540) % 360 - 180)
        var beside = 0.0
        var bend = 0.0
        var sharp = 0.0
        for (d in 0..<r.length.toInt()) {
            val m = d.toDouble()
            beside = max(beside, apart(r.drawnAt(m), r.at(m)))
            bend = max(bend, turn(r.drawnAt(m), r.drawnAt(m + 2)))
            sharp = max(sharp, turn(r.at(m), r.at(m + 2)))
        }
        assertTrue(beside < 3.5 && bend < 35 && sharp > 70, "$beside m beside the road, $bend degrees in 2 m, before $sharp")
        assertTrue(Route.meters(r.drawnAt(0.0).point, ring.first()) < 0.01 && Route.meters(r.drawnAt(1e9).point, ring.last()) < 0.01, "the ends stay")
        assertTrue(r.piece(0.0, 1e9, 500).size < 100, "few points")
    }

    @Test fun placeOfStop() {
        val stops = listOf(Point(0.0, 1.0), Point(0.0, 5.0))
        assertEquals(listOf(0, 1, 2), listOf(0.5, 3.0, 7.0).map { Route.position(Point(0.01, it), Point(0.0, 0.0), stops, Point(0.0, 10.0)) })
        assertEquals(0, Route.position(Point(0.0, 3.0), null, emptyList(), Point(0.0, 10.0)))
    }

    @Test fun codedLines() {
        val line = listOf(Point(38.5, -120.2), Point(40.7, -120.95), Point(-0.000001, 179.999999))
        assertEquals(line, Route.line(coded(line)))
        assertEquals(listOf(Point(0.0, 0.0)), Route.line("??"))
        for (bad in listOf("", "a b", "~~~~~~~~~~~~~~~~~~~~", "\u00e9?")) assertEquals(emptyList(), Route.line(bad), bad)
    }
}
