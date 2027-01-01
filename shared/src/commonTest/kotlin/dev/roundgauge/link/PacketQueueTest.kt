package dev.roundgauge.link

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PacketQueueTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test fun newestMessageWins() {
        val q = PacketQueue()
        q.add(Message.UNITS, bytes(0))
        q.add(Message.CLOCK, bytes(1, 2, 3))
        q.add(Message.UNITS, bytes(1))
        assertContentEquals(bytes(0xD0, 1), q.next(20)?.bytes)
        assertContentEquals(bytes(0xC7, 1, 2, 3), q.next(20)?.bytes)
        assertNull(q.next(20))
    }

    /** Puts the packets together again as take() in main/phone_link.c of the gauge does, with small messages between them */
    @Test fun largeMessageInParts() {
        val message = ByteArray(61) { it.toByte() }
        for (room in listOf(20, 21, 62, 182, 512)) {
            val q = PacketQueue()
            var got = byteArrayOf()
            var size = -1
            var done = false
            var small = 0
            q.add(Message.COLORS, message)
            while (true) {
                val p = q.next(room)?.bytes ?: break
                assertTrue(p.size <= room)
                val flags = p[0].toInt() and 255
                var body = p.drop(1).toByteArray()
                if (flags and 63 == Message.UNITS.type) {
                    small++
                    continue
                }
                assertEquals(Message.COLORS.type, flags and 63)
                assertFalse(done)
                if (flags and 0xC0 == 0xC0) size = body.size
                else if (flags and 0x40 != 0) {
                    size = (3 downTo 0).fold(0) { n, i -> n shl 8 or (body[i].toInt() and 255) }
                    body = body.drop(4).toByteArray()
                    q.add(Message.UNITS, bytes(1))
                }
                got += body
                done = flags and 0x80 != 0
            }
            assertTrue(done)
            assertEquals(61, size)
            assertContentEquals(message, got)
            assertEquals(if (room < 62) 1 else 0, small)
        }
    }

    @Test fun squaresWaitInLine() {
        val a = 2620L shl 32 or 6332
        val b = 2621L shl 32 or 6332
        val q = PacketQueue()
        q.add(a, ByteArray(30))
        q.add(b, ByteArray(5))
        q.next(20) // the first one has begun
        q.ask(b)
        q.add(Message.ROUTE, ByteArray(25))
        q.add(Message.UNITS, bytes(1))
        val order = generateSequence { q.next(20) }.map { p ->
            "${p.type.type}" + (if (p.asks == b) "?" else "") + when (p.ends) { a -> "a"; b -> "b"; else -> "" }
        }.toList()
        assertEquals(listOf("16", "6?", "2a", "9", "9", "2b"), order)
        q.ask(a)
        assertContentEquals(bytes(0xC6, 0x3C, 0x0A, 0xBC, 0x18), q.next(20)?.bytes)
        q.add(a, ByteArray(30))
        q.next(20)
        q.ask(b)
        q.add(Message.UNITS, bytes(1))
        q.clear()
        assertNull(q.next(20))
    }
}
