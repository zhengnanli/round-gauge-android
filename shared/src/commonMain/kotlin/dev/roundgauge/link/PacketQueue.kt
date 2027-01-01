package dev.roundgauge.link

import okio.Buffer

/**
 * Cuts messages into Bluetooth packets; the format is in main/phone_link.h of the gauge.
 * Of the messages that wait, only the newest of each type matters. Map squares wait in line. A square is x shl 32 or y, of zoom 14.
 */
class PacketQueue {
    /** asks: the gauge answers with an error when its SD card does not have this square. ends: the last packet of this one */
    class Packet internal constructor(type: Message, flags: Int, data: ByteArray, val asks: Long? = null, val ends: Long? = null) {
        val bytes = byteArrayOf((type.type or flags).toByte()) + data
        val type = type
    }

    private class Large(val type: Message, message: ByteArray, val square: Long? = null) {
        val data: ByteArray = Buffer().writeIntLe(message.size).write(message).readByteArray()
        var at = 0
    }

    private val waiting = LinkedHashMap<Message, ByteArray>()
    private val questions = ArrayDeque<Long>()
    private val squares = ArrayDeque<Pair<Long, ByteArray>>()
    private var large: Large? = null // on its way, in parts

    fun add(type: Message, data: ByteArray) { waiting[type] = data }
    fun add(square: Long, data: ByteArray) { squares += square to data }
    fun ask(square: Long) { questions += square }

    fun clear() {
        waiting.clear()
        questions.clear()
        squares.clear()
        large = null
    }

    /** The next packet, of at most room bytes. null: nothing waits */
    fun next(room: Int): Packet? {
        // Small messages may come between the parts of a large one
        waiting.entries.find { it.value.size < room }?.let { (type, data) ->
            waiting.remove(type)
            return Packet(type, FIRST or LAST, data)
        }
        questions.removeFirstOrNull()?.let {
            return Packet(Message.ASK, FIRST or LAST, Buffer().writeShortLe((it shr 32).toInt()).writeShortLe(it.toInt()).readByteArray(), asks = it)
        }
        val l = large ?: waiting.keys.firstOrNull()?.let { Large(it, waiting.remove(it)!!) } ?: squares.removeFirstOrNull()?.let { (square, data) -> Large(Message.TILE, data, square) } ?: return null
        val from = l.at
        l.at = minOf(from + room - 1, l.data.size)
        val done = l.at == l.data.size
        large = if (done) null else l
        return Packet(l.type, (if (from == 0) FIRST else 0) or (if (done) LAST else 0), l.data.copyOfRange(from, l.at), ends = if (done) l.square else null)
    }

    private companion object {
        const val FIRST = 0x40
        const val LAST = 0x80
    }
}
