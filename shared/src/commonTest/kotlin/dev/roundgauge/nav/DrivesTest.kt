package dev.roundgauge.nav

import dev.roundgauge.privateFiles
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.FileSystem
import okio.SYSTEM

/** Recording a drive, and reading it again */
class DrivesTest {
    private val folder = privateFiles / "test-drives"
    private val files = FileSystem.SYSTEM
    private val drives = Drives(folder)
    private val start = 1_800_000_000_000 // 2027-01-15 08:00:00 UTC
    private val car = List(18) { if (it == 0) 0.0 else if (it == Drives.RPM) 2000.0 else if (it == 16) -0.125 else null }

    @AfterTest fun clean() = files.deleteRecursively(folder)

    private fun place(i: Int, speed: Double) = Moment(37 + i * 1e-4, -122.0, speed, 0.0)

    /** 9 s, a long stop, 10 s */
    private fun record(from: Long = start) {
        var t = from
        fun add(i: Int, speed: Double) {
            t += 1000
            drives.add(t, place(i, speed), limit = if (i > 5) 50 else 0, car = if (i > 5) car else null)
        }
        for (i in 0..<10) add(i, 11.0)
        repeat(100) { add(9, 0.0) }
        for (i in 10..<20) add(i, 11.0)
    }

    private fun text(n: Int = 0) = files.read(drives.all()[n]) { readUtf8() }

    @Test fun reads() {
        record()
        drives.add(start + 121_000, place(60, 11.0), 0, null) // 445 m more, so that the drive is long enough
        drives.close()
        val csv = text()
        assertEquals("time_ms,latitude,longitude,gps_m_s,bearing,limit_kmh," + Drives.CAR.joinToString(",") + "\n", csv.lineSequence().first() + "\n")
        assertContains(csv, "\n1800000001000,37.000000,-122.000000,11.0,0,,,,,,,,,,,,,,,,,,,\n")
        assertContains(csv, ",11.0,0,50,0.0,2000,,,,,,,,,,,,,,,-0.13,\n")
        val whole = csv.lines().take(121).joinToString("\n") + "\n" // without the last row
        val d = Drive(whole + "17,broken\n" + whole.lines()[5].replace("37.", "x") + "\n" + "9".repeat(30) + whole.lines()[5].drop(13))
        assertEquals(120, d.points.size)
        assertEquals(19 * 11.12, d.meters, 1.0)
        assertEquals(119.0, d.seconds, 0.01)
        assertEquals(11.0, d.topSpeed)
        assertEquals(2000.0, d.topRpm)
        assertEquals(start + 1000, d.start)
        val replay = d.replay()!!
        assertTrue(replay.seconds < 30, "the stop is cut short")
        assertEquals(37.00045, replay.at(4.5).lat, 1e-6)
        assertEquals(d.points.last().lat, replay.at(500.0).lat, 1e-9)
        val gpx = d.gpx("A & B <1>")
        assertEquals(121, gpx.split("<trkpt ").size)
        assertContains(gpx, "<trkpt lat=\"37.000000\" lon=\"-122.000000\"><time>2027-01-15T08:00:01Z</time></trkpt>")
        val again = Track.read(gpx.encodeToByteArray())
        assertEquals("A & B <1>", again.name)
        assertEquals(119.0, again.seconds)
        assertEquals(1, again.pieces.size)
    }

    @Test fun nothing() {
        val none = Drive("")
        assertNull(none.replay())
        assertNull(none.start)
        assertNull(none.topRpm)
        assertEquals(listOf(0.0, 0.0, 0.0), listOf(none.meters, none.seconds, none.topSpeed))
        assertEquals(emptyList(), Drives(folder / "missing").all())
        drives.close()
    }

    @Test fun gaps() {
        fun row(ms: Long, lat: Double) = "$ms,$lat,-122.0,10.0,0,," + ",".repeat(17) + "\n"
        val d = Drive(row(1000, 37.0) + row(2000, 37.0001) + row(100_000, 37.01) + row(99_000, 37.0101))
        assertEquals(6.0, d.replay()!!.seconds, 1e-9) // a gap is cut to 5 s, and the clock was set back
        assertEquals(2, d.gpx("").split("<trkseg>").size - 1)
        assertEquals(37.0101, d.replay()!!.at(6.0).lat, 1e-9)
    }

    /** It begins above 3 m/s, ends after 5 minutes of rest, and the short ones go */
    @Test fun beginsAndEnds() {
        drives.add(start, place(0, 3.0), 0, null)
        assertEquals(emptyList(), drives.all())
        drives.add(start + 1000, place(0, 5.0), 0, null)
        assertEquals(1, drives.all().size)
        drives.add(start + 2000, place(100, 5.0), 0, null) // 1112 m
        drives.add(start + 302_000, place(100, 0.0), 0, null)
        assertEquals(4, text().trim().lines().size)
        drives.add(start + 302_001, place(100, 0.0), 0, null) // the end
        drives.add(start + 303_000, place(100, 0.0), 0, null)
        assertEquals(4, text().trim().lines().size)
        drives.add(start + 400_000, place(100, 5.0), 0, null)
        assertEquals(2, drives.all().size)
        drives.add(start + 401_000, place(110, 5.0), 0, null) // 111 m
        drives.close()
        assertEquals(1, drives.all().size)
    }

    @Test fun keepsTheNewest() {
        files.createDirectories(folder)
        for (i in 0..<205) files.write(folder / "2026-01-01_00-${(i / 60).toString().padStart(2, '0')}-${(i % 60).toString().padStart(2, '0')}.csv") { writeUtf8("") }
        files.write(folder / "notes.csv") { writeUtf8("not ours") }
        drives.add(start, place(0, 5.0), 0, null)
        drives.add(start + 1000, place(100, 5.0), 0, null)
        val now = drives.all().first()
        assertTrue(Regex("2027-01-1[456]_.*").matches(now.name), now.name)
        drives.close()
        assertEquals(200, drives.all().size)
        assertEquals(now, drives.all().first())
        assertTrue(files.exists(folder / "notes.csv"))
        drives.delete(now)
        assertFalse(files.exists(now))
        drives.add(start + 2000, place(100, 5.0), 0, null)
        drives.deleteAll() // also the one that is recorded
        assertEquals(emptyList(), drives.all())
        drives.close()
        drives.add(start + 4000, place(100, 5.0), 0, null) // a new one
        assertEquals(1, drives.all().size)
    }
}
