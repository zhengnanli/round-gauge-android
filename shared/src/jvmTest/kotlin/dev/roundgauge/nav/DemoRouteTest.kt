package dev.roundgauge.nav

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The demo of the gauge: the same places as in its main/demo.c, and all turns */
class DemoRouteTest {
    private val lines = File(System.getProperty("root"), "shared/src/jvmTest/resources/san_francisco.txt").readLines()

    @Test fun route() {
        val demo = Route.read(lines, "The Marina")
        assertEquals(3405.0, demo.length, 10.0)
        assertEquals(6, demo.steps.size)
        val told = mutableListOf<String>()
        for (part in 0..65535 step 300) {
            val p = demo.at(part / 65535.0 * demo.length)
            assertTrue(demo.moved(p.point, 0.0), "demo at $part")
            assertEquals(part / 65535.0 * demo.length, demo.done, 1.0)
            if (!demo.arrived && told.lastOrNull() != demo.next.text) told += demo.next.text
        }
        assertTrue(demo.arrived)
        val turns = listOf("Turn right onto Divisadero Street", "Turn right onto Marina Boulevard", "Turn right onto Laguna Street", "Turn right onto US 101 North", "Arrive at The Marina")
        assertEquals(turns, told)
        assertEquals("You have arrived at The Marina", demo.next.late)
    }

    @Test fun drive() {
        val d = DemoDrive.read(lines)
        assertTrue(d.seconds in 200.0..300.0, "${d.seconds} s")
        assertEquals(d.at(1.0).lat, d.at(1.0 + d.seconds).lat, 1e-9) // again and again
    }
}
