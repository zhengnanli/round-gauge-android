package dev.roundgauge.link

import dev.roundgauge.offsetMinutes
import dev.roundgauge.nav.Point
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalStdlibApi::class)
class MessagesTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test fun types() {
        // map_message_t in main/map.h of the gauge
        assertEquals(
            listOf("POSITION", "TILE", "TURN", "ARROW", "ROAD", "ASK", "CLOCK", "HOME", "ROUTE", "COLORS", "DATE", "LIMIT", "LANES", "NOTE", "ZOOM", "UNITS", "DEMO", "CAR", "PAIR", "UNPAIR"),
            (1..20).map { type -> Message.entries.single { it.type == type }.name }
        )
    }

    @Test fun position() {
        // San Francisco. The bytes come from the formulas of the old Android app
        assertEquals("9d8e3c0a4fc2bc189f8c4e0c7012", Encode.position(37.7749, -122.4194, 359.99, 31.5).toHexString())
        val replay = Encode.position(37.0, -122.0, 0.0, 10.0, pace = 4)
        assertEquals(15, replay.size)
        assertEquals(4, replay.last())
        assertContentEquals(Encode.position(37.0, -122.0, 0.0, 10.0), replay.copyOf(14))
        assertContentEquals(Encode.position(37.0, -122.0, 0.0, 600.0), Encode.position(37.0, -122.0, 0.0, 9999.0), "a wrong speed")
        assertContentEquals(Encode.position(37.0, -122.0, 0.0, 0.0), Encode.position(37.0, -122.0, Double.NaN, -1.0))
    }

    @Test fun small() {
        assertContentEquals(bytes(), Encode.home(null))
        assertContentEquals(Encode.position(37.7749, -122.4194, 0.0, 0.0).copyOf(8), Encode.home(Point(37.7749, -122.4194)))
        assertContentEquals(bytes(1), Encode.units(miles = true))
        assertContentEquals(bytes(1), Encode.car(mustang = true))
        assertContentEquals(bytes(0), Encode.demo(on = false))
        assertContentEquals(bytes(0x34, 0x12), Encode.zoom(0x1234))
        assertContentEquals(bytes(0x60, 0xEA), Encode.zoom(60000))
        assertContentEquals(bytes(130), Encode.limit(130))
        assertContentEquals(bytes(255), Encode.limit(300))
    }

    @Test fun clock() {
        val at = 1_798_709_465_000 // 2026-12-31 09:31:05 UTC
        val local = at - offsetMinutes(at) * 60_000L
        assertContentEquals(bytes(9, 31, 5), Encode.clock(local))
        assertContentEquals(bytes(26, 12, 31), Encode.date(local))
    }

    @Test fun turn() {
        val arrival = 1_798_709_465_000.let { it - offsetMinutes(it) * 60_000L }
        val d = Encode.turn(1000.0, "0.6 mi", "Turn right.", "3 min", "1.2 mi", arrival, "")
        assertContentEquals(bytes(0xE8, 3), d.copyOf(2))
        assertEquals("0.6 mi\u0000Turn right.\u00003 min  1.2 mi  9:31\u0000\u0000", d.decodeToString(2))
        assertContentEquals(bytes(0xFF, 0xFF), Encode.turn(1e6, "", "", "", "", arrival, "-").copyOf(2))
    }

    @Test fun letters() {
        assertEquals("Pena Cafe", Encode.ascii("Pe\u00f1a  Caf\u00e9"))
        assertEquals("Strasse", Encode.ascii(" Strasse \u6771\u4eac "))
        assertEquals("fi 12", Encode.ascii("\ufb01\u00a012\t"))
        assertContentEquals(byteArrayOf(3) + "Cafe\u0000X\u0000".encodeToByteArray(), Encode.note(Note.MUSIC, "Caf\u00e9", "X"))
        assertContentEquals(bytes(4, 0, 0), Encode.note(Note.CALL, "", ""), "the end of a note")
        assertNull(Encode.note(Note.MUSIC, "\u6771\u4eac", "X"), "no letters that the gauge has")
        assertEquals(1 + 60 + 1 + 80 + 1, Encode.note(Note.AREA, "x".repeat(99), "y".repeat(99))?.size)
        assertEquals("Main St", Encode.road("Main St").decodeToString())
    }

    @Test fun arrow() {
        val argb = IntArray(64 * 64)
        argb[0] = -1 // white
        argb[1] = 0x7FFFFFFF
        argb[3] = 0xFF7F7F7F.toInt()
        val d = Encode.arrow(argb)
        assertEquals(2048, d.size)
        assertContentEquals(bytes(0x7F, 0x70, 0), d.copyOf(3))
    }

    @Test fun pair() {
        val key = ByteArray(16) { (it + 1).toByte() }
        assertContentEquals(byteArrayOf(1) + key + "Zoe's iPhone\u0000".encodeToByteArray(), Encode.pair(known = false, key, "Zo\u00eb's iPhone", room = 182))
        assertEquals(1 + 16 + 23 + 1, Encode.pair(known = true, key, "x".repeat(40), room = 182).size)
        // The gauge does not take it in parts
        for (room in 20..60) {
            val q = PacketQueue()
            q.add(Message.PAIR, Encode.pair(known = true, key, "x".repeat(40), room))
            assertEquals(0xC0 or 19, q.next(room)!!.bytes[0].toInt() and 255, "$room bytes")
        }
        assertEquals(listOf(PairAnswer.YES, PairAnswer.WAIT, PairAnswer.NO, PairAnswer.CLOSED, PairAnswer.NO), listOf(0, 0x9A, 0x9B, 0x9C, 14).map(PairAnswer::of))
    }

    @Test fun fromGauge() {
        assertEquals(FromGauge.WantsGas, FromGauge.read(bytes(2)))
        assertEquals(FromGauge.Units(miles = true), FromGauge.read(bytes(3, 1)))
        assertEquals(FromGauge.Theme("Tokyo Night"), FromGauge.read(bytes(4) + "Tokyo Night".encodeToByteArray()))
        assertEquals(FromGauge.DemoEnded, FromGauge.read(bytes(5, 0)))
        assertEquals(FromGauge.Demo(part = 1.0, speed = 5.13, startsIn = 3, theme = "Vice"), FromGauge.read(bytes(5, 1, 255, 255, 1, 2, 3) + "Vice".encodeToByteArray()))
        assertEquals(FromGauge.Paired(true), FromGauge.read(bytes(6, 1)))
        assertEquals(FromGauge.Paired(false), FromGauge.read(bytes(6, 0)))
        for (odd in listOf(bytes(), bytes(1, 2), bytes(2, 2), bytes(4), bytes(5), bytes(5, 1, 2), bytes(6), bytes(99))) assertNull(FromGauge.read(odd))
    }

    @Test fun carData() {
        val values = ShortArray(18) { Short.MIN_VALUE }
        assertEquals(true, CarData.read(values.toList()).isEmpty)
        values[0] = 1000 // 100 km/h
        values[1] = 2150
        values[3] = -55 // -5.5 degrees
        values[4] = 1420 // 14.2 V
        values[16] = -500
        val car = assertIs<FromGauge.Car>(FromGauge.read(bytes(1, 4) + values.flatMap { listOf(it.toByte(), (it.toInt() shr 8).toByte()) })).car
        assertEquals(listOf("100 km/h", "2150 rpm", "-6 \u00b0C", "14.2 V"), car.rows(miles = false).map { it.value })
        assertEquals(listOf("62 mph", "2150 rpm", "22 \u00b0F", "14.2 V"), car.rows(miles = true).map { it.value })
        assertEquals(-0.5, car.values[16])
        assertNull(car.values[17])
        assertEquals(false, car.isEmpty)
    }
}
