package dev.roundgauge.nav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** Checks the sun against the published times of San Francisco and Sydney */
class SunTest {
    private fun check(time: String, lat: Double, lon: Double, up: Boolean) = assertEquals(up, Sun.isUp(Instant.parse(time).toEpochMilliseconds(), lat, lon), time)

    @Test fun times() {
        // San Francisco on June 21, 2026: 5:48 to 20:35 (UTC-7); December 21: 7:21 to 16:54 (UTC-8)
        for ((time, up) in listOf(
            "2026-06-21T12:40:00Z" to false, "2026-06-21T12:56:00Z" to true, "2026-06-22T03:27:00Z" to true, "2026-06-22T03:43:00Z" to false,
            "2026-12-21T15:13:00Z" to false, "2026-12-21T15:29:00Z" to true, "2026-12-22T00:46:00Z" to true, "2026-12-22T01:02:00Z" to false,
        )) check(time, 37.7749, -122.4194, up)
        // Sydney, noon and midnight
        check("2026-03-20T02:00:00Z", -33.87, 151.21, true)
        check("2026-03-20T14:00:00Z", -33.87, 151.21, false)
    }
}
