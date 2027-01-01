package dev.roundgauge.map

import okio.IOException

/** Reads the fields of a protocol buffer (https://protobuf.dev/programming-guides/encoding), of which vector tiles are made */
internal class Fields(private val b: ByteArray, private var at: Int = 0, private val end: Int = b.size) {
    val more get() = at < end

    fun varint(): Long {
        var v = 0L
        var shift = 0
        while (at < end && shift < 64) {
            val c = b[at++].toInt()
            v = v or ((c and 127).toLong() shl shift)
            if (c >= 0) break
            shift += 7
        }
        return v
    }

    /** The number and the type of the next field */
    fun key() = varint().toInt()

    fun sub(): Fields {
        val n = varint()
        if (n < 0 || n > end - at) throw IOException("Broken tile")
        at += n.toInt()
        return Fields(b, at - n.toInt(), at)
    }

    fun string() = sub().let { b.decodeToString(it.at, it.end) }

    fun fixed(bytes: Int): Long {
        var v = 0L
        for (i in 0 until bytes) if (at < end) v = v or ((b[at++].toLong() and 255) shl 8 * i)
        return v
    }

    fun skip(key: Int) {
        when (key and 7) {
            0 -> varint()
            1 -> fixed(8)
            2 -> sub()
            5 -> fixed(4)
            else -> throw IOException("Broken tile")
        }
    }

    fun copyTo(out: Bytes) = out.put(b, at, end)
    val size get() = end - at
}

/** Bytes that grow. A Buffer of okio takes 8 KB at least, and a tile has thousands of small parts */
internal class Bytes {
    private var b = ByteArray(64)
    var size = 0
        private set

    fun byte(v: Int) {
        room(1)
        b[size++] = v.toByte()
    }

    fun varint(v: Long) {
        var rest = v
        while (rest and 127L.inv() != 0L) {
            byte((rest and 127 or 128).toInt())
            rest = rest ushr 7
        }
        byte(rest.toInt())
    }

    fun put(from: ByteArray, start: Int = 0, end: Int = from.size) {
        room(end - start)
        from.copyInto(b, size, start, end)
        size += end - start
    }

    /** A field with these bytes in it */
    fun field(key: Int, value: Bytes) {
        byte(key)
        varint(value.size.toLong())
        put(value.b, 0, value.size)
    }

    fun field(key: Int, text: String) = field(key, Bytes().apply { put(text.encodeToByteArray()) })

    fun done() = b.copyOf(size)

    private fun room(n: Int) {
        if (size + n > b.size) b = b.copyOf(maxOf(2 * b.size, size + n))
    }
}

internal fun zigzag(v: Int) = v shl 1 xor (v shr 31)
internal fun unzigzag(v: Int) = v ushr 1 xor -(v and 1)
internal fun unzigzag(v: Long) = v ushr 1 xor -(v and 1)
