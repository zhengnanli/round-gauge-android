package dev.roundgauge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MinuteTest {
    @Test fun line() {
        var now = 0L
        val m = Minute { now }
        for (s in 1..59) {
            now = s * 1000L
            if (s in 20..24) continue // the phone slept
            m.came(if (s == 30) 12.0 else 5.0)
            if (s > 40) m.sent()
        }
        m.square()
        assertNull(m.line(true))
        now = 60_000
        assertEquals("60 s, in the background: 54 positions (longest gap 6.0 s, worst accuracy 12 m), 19 to the gauge (longest gap 1.0 s), 1 map squares", m.line(false))
        now = 130_000
        m.came(5.0)
        assertEquals("70 s, on the screen: 1 positions (longest gap 71.0 s, worst accuracy 5 m), 0 to the gauge (longest gap 0.0 s), 0 map squares", m.line(true))
    }
}
