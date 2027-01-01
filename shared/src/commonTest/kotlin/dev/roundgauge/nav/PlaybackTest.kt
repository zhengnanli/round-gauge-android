package dev.roundgauge.nav

import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The clock of a replay, and where the car is then */
class PlaybackTest {
    @Test fun clock() {
        var p = Playback(100.0, 5000)
        assertEquals(0.0, p.at(5000))
        assertEquals(10.0, p.at(15000))
        assertEquals(1000, p.untilNext(15000), "one position a second")
        assertEquals(1, p.pace)
        p = p.faster(15000) // 2x
        assertEquals(10.0, p.at(15000), "a new speed does not jump")
        assertEquals(20.0, p.at(20000))
        assertEquals(2, p.speed(20000))
        p = p.toggle(20000)
        assertFalse(p.runs(20000))
        assertEquals(0, p.speed(20000))
        assertEquals(20.0, p.at(90000), "paused")
        p = p.seek(50.0, 90000)
        assertEquals(50.0, p.at(95000), "moved while paused")
        p = p.toggle(95000)
        assertEquals(60.0, p.at(100000), "goes on at 2x")
        p = p.faster(100000).faster(100000) // 8x
        assertEquals(8, p.pace)
        assertEquals(200, p.untilNext(100000), "five positions a second")
        assertEquals(68.0, p.at(101000))
        assertEquals(100.0, p.at(200000), "stays at the end")
        assertFalse(p.runs(200000))
        p = p.toggle(200000)
        assertEquals(0.0, p.at(200000), "starts again")
        assertTrue(p.runs(200000))
        p = p.faster(201000)
        assertEquals(1, p.pace, "after 8x comes 1x")
        assertEquals(8.0, p.at(201000), "keeps the place")
        assertEquals(0.0, p.seek(-3.0, 201000).at(201000), "not before the start")
        assertEquals(100.0, p.seek(1e9, 201000).at(201000), "not after the end")
        assertEquals(listOf("3:07", "1:02:09", "0:00"), listOf(187.9, 3729.0, 0.0).map(Playback::clock))
    }

    /** 100 m to the north at 10 m/s, then 100 m at 20 m/s */
    @Test fun demoDrive() {
        val d = DemoDrive.timed(List(3) { Point(37 + it * 100 / 111320.0, -122.0) to if (it == 0) 10.0 else 20.0 })
        fun meters(seconds: Double) = (d.at(seconds).lat - 37) * 111320
        assertEquals(15.0, d.seconds, 1e-6)
        assertEquals(50.0, meters(5.0), 1e-6)
        assertEquals(10.0, d.at(5.0).speed)
        assertEquals(0.0, d.at(5.0).bearing)
        assertEquals(150.0, meters(12.5), 1e-6)
        assertEquals(20.0, d.at(12.5).speed)
        assertEquals(200.0, meters(99.0), 1e-6, "the end")
        val again = DemoDrive.read(listOf("# Demo", "", "37.0 -122.0 10 S US 101 North", "37.001 -122.0 10", "37.002 -122.0 14 R Main Street"))
        assertEquals(37.0005, again.at(again.seconds * 3.25).lat, 1e-9)
        assertEquals(Moment(37.0, -122.0, 5.0, 0.0), DemoDrive.timed(listOf(Point(37.0, -122.0) to 5.0)).at(3.0)) // nowhere to go
    }

    @Test fun demoOfRoute() {
        val k = 1 / 111195.0
        val r = Route(listOf(Point(37.0, -122.0), Point(37 + 600 * k, -122.0), Point(37 + 600 * k, -122.0), Point(37 + 700 * k, -122.0)),
            listOf(Route.Step(1, 0, 2, 60.0, ""), Route.Step(10, 2, 3, 1.0, ""), Route.Step(4, 3, 3, 0.0, "")))
        val d = DemoDrive.along(r, 0.0) // 10 m/s, then not faster than 30
        assertEquals(60 + 100 / 30.0, d.seconds, 0.1)
        assertEquals(30.0, d.at(61.0).speed)
        assertEquals(700 / 20.0, DemoDrive.along(r, 20.0).seconds, 0.1)
    }

    /** On the map the car goes as far as the clock of the replay says, and the number stays that of the drive */
    @Test fun onTheMap() {
        val f = Fix(37.0, -122.0, bearing = 0.0, speed = 10.0, at = 0, pace = 4)
        assertEquals(20.0, (f.now(500).lat - 37) * 111195, 1e-6)
        assertEquals(10.0, f.speed)
        assertEquals(37.0, f.copy(pace = 0).now(900).lat)
    }

    /** 20 m/s to the north, a position each second: after the start the car goes on without jumps */
    @Test fun motion() {
        val m = Motion()
        var before = 0.0
        for (frame in 0..<600) {
            val f = Fix(37 + frame / 60 * 20 / 111195.0, -122.0, bearing = 0.0, speed = 20.0, at = frame / 60 * 1000L)
            assertTrue(m.step(f, frame * 1000L / 60, 1 / 60.0))
            if (frame > 120) assertEquals(20 / 60.0, (m.lat - before) * 111195, 0.05)
            before = m.lat
        }
        val stands = Fix(m.lat, m.lon, 0.0, 0.0, at = 10000)
        repeat(600) { m.step(stands, 10000, 1 / 60.0) }
        assertFalse(m.step(stands, 10000, 1 / 60.0), "a car that stands needs no new picture")
    }

    @Test fun motionOnRoute() {
        val k = 1 / 111195.0
        val r = Route(listOf(Point(37.0, -122.0), Point(37 + 1000 * k, -122.0)), listOf(Route.Step(4, 1, 1, 0.0, "")))
        r.moved(Point(37 + 500 * k, -122 + 9 * k), 5.0)
        val f = Fix(37 + 500 * k, -122 + 9 * k, bearing = 40.0, speed = 10.0, at = 0).on(r)
        assertEquals(-122.0, f.lon, 1e-9)
        assertEquals(500.0, f.done, 0.1)
        assertEquals(37 + 510 * k, f.now(1000).lat, 1e-8)
        assertEquals(0.0, f.now(1000).bearing, 1e-9)
    }

    @Test fun zoomOfGauge() {
        val f = Fix(37.7749, -122.4194, bearing = 0.0, speed = 0.0, at = 0)
        assertEquals((78271.517 * cos(37.7749.radians) / 2.0.pow(16.6) * 402 / 466 * 1000).roundToInt(), Zoom.forGauge(f, 0.0, 402.0))
        assertEquals(Zoom.forGauge(f, -2.0, 402.0), Zoom.forGauge(f, -9.0, 402.0)) // the phone can go farther
        assertEquals(14.8, Zoom.usual(50.0), 1e-9)
        assertEquals(17.4, Zoom.usual(0.0, demo = true))
    }
}
