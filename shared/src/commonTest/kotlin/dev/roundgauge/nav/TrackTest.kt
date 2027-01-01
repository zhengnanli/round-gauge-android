package dev.roundgauge.nav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import okio.IOException

/** How the GPX files of other apps are read */
class TrackTest {
    private val head = """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1">"""

    private fun read(s: String) = Track.read(s.encodeToByteArray())

    /** Marks first, then one piece with heights and times. One hundredth of a degree of latitude is 1112 m */
    private val file = head + """<wpt lat="37.5" lon="-122"><name>Hard braking</name></wpt><trk><name>A &amp; B</name><trkseg>""" +
        """<trkpt lat="37.00" lon="-122.0"><ele>12.5</ele><time>2026-01-01T12:00:00.500Z</time></trkpt><trkpt lat="37.01" lon="-122.0"><time>2026-01-01T12:01:00Z</time></trkpt>""" +
        """<trkpt lat="37.02" lon="-122.0"><time>not a time</time></trkpt></trkseg></trk></gpx>"""

    @Test fun track() {
        val t = read(file)
        assertEquals("A & B", t.name)
        assertEquals(listOf(listOf(Point(37.0, -122.0), Point(37.01, -122.0), Point(37.02, -122.0))), t.pieces)
        assertEquals(2224.0, t.meters, 5.0)
        assertEquals(59.5, t.seconds, 1e-6)
    }

    /** The gap between two pieces is no way. A piece with one point is nothing to draw */
    @Test fun pieces() {
        val t = read(
            head + """<trk><trkseg><trkpt lat="1" lon="2"/><trkpt lat="1.01" lon="2"/></trkseg><trkseg><trkpt lat="5" lon="2"/></trkseg>""" +
                """<trkseg><trkpt lat="3" lon="2"/><trkpt lat="3.01" lon="2"/></trkseg></trk></gpx>""",
        )
        assertEquals(2, t.pieces.size)
        assertEquals(2224.0, t.meters, 5.0)
        assertEquals(0.0, t.seconds)
        assertEquals("", t.name)
    }

    /** A route instead of a track, with the prefix of a namespace */
    @Test fun route() {
        val t = read("""<g:gpx xmlns:g="http://www.topografix.com/GPX/1/1"><g:rte><g:name>Way</g:name><g:rtept lat="1" lon="2"><g:name>Start</g:name></g:rtept><g:rtept lat="1.01" lon="2"/></g:rte></g:gpx>""")
        assertEquals("Way", t.name)
        assertEquals(1, t.pieces.size)
    }

    @Test fun refuses() {
        for (no in listOf(
            "", "hello", head, "$head</gpx>", """$head<trk><trkseg><trkpt lat="x" lon="2"/></trkseg></trk></gpx>""", """$head<trk><trkseg><trkpt lat="1"/></trkseg></trk></gpx>""",
            """$head<wpt lat="1" lon="2"/></gpx>""", """$head<trk><trkseg><trkpt lat="NaN" lon="2"/><trkpt lat="1" lon="2"/></trkseg></trk></gpx>""",
            """$head<trk><trkseg><trkpt lat="91" lon="2"/><trkpt lat="1" lon="2"/></trkseg></trk></gpx>""", """$head<trkpt lat="1" lon="2"/></gpx>""",
        )) assertFailsWith<IOException>(no) { read(no) }
        // A file that was cut
        for (n in 0..<file.length) assertFailsWith<IOException>("$n") { read(file.take(n)) }
    }

    /** What the rules of XML allow */
    @Test fun otherWriting() {
        val t = read(
            "\uFEFF<?xml version='1.0'?><!DOCTYPE gpx [ <!ENTITY a \"b\"> ]><!-- <trk> --><gpx><trk><name><![CDATA[1 < 2]]> &#233;&#x1F697;&other;</name><trkseg >\n" +
                "<trkpt\n lon = '2' lat='1' note='a > b &lt; c' ></trkpt ><trkpt lat=\"1.01\" lon=\"2\" /></trkseg></trk></gpx>\n",
        )
        assertEquals("1 < 2 \u00e9\uD83D\uDE97&other;", t.name)
        assertEquals(listOf(Point(1.0, 2.0), Point(1.01, 2.0)), t.pieces.single())
    }

    @Test fun otherLetters() {
        val text = """<?xml version="1.0" encoding="ISO-8859-1"?><gpx><trk><name>Café</name><trkseg><trkpt lat="1" lon="2"/><trkpt lat="1.01" lon="2"/></trkseg></trk></gpx>"""
        assertEquals("Café", Track.read(ByteArray(text.length) { text[it].code.toByte() }).name)
        val little = byteArrayOf(-1, -2) + text.flatMap { listOf(it.code.toByte(), (it.code shr 8).toByte()) }
        val big = byteArrayOf(-2, -1) + text.flatMap { listOf((it.code shr 8).toByte(), it.code.toByte()) }
        assertEquals(listOf("Café", "Café"), listOf(little, big).map { Track.read(it).name })
        assertTrue(Track.read(text.replace("ISO-8859-1", "UTF-8").encodeToByteArray()).name == "Café")
    }
}
