package dev.roundgauge.map

import okio.Buffer
import okio.GzipSink
import okio.GzipSource
import okio.buffer
import okio.use

internal val ByteArray.isPacked get() = size > 2 && this[0] == 0x1f.toByte() && this[1] == 0x8b.toByte()

internal fun ByteArray.pack(): ByteArray {
    val out = Buffer()
    GzipSink(out).buffer().use { it.write(this) }
    return out.readByteArray()
}

internal fun ByteArray.unpack(): ByteArray = GzipSource(Buffer().write(this)).buffer().use { it.readByteArray() }
