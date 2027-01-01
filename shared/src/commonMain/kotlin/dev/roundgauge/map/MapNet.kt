package dev.roundgauge.map

import dev.roundgauge.Internet
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import okio.IOException

/** Asks servers for maps, by the rule of the driver */
object MapNet {
    /** For the map of the gauge, when the phone has none of the place */
    suspend fun square(address: String) = load(address, "Map squares for the gauge", Internet.map.value)

    /** For the download of an area, which the driver has tapped */
    suspend fun part(address: String) = load(address, "Download of a map", agreed = true)

    private suspend fun load(address: String, why: String, agreed: Boolean) = hopeless {
        Internet.open(address, why, Internet.place(Url(address).encodedPath), agreed) { a: HttpResponse ->
            when (a.status.value) {
                200 -> a.readRawBytes()
                204, 404 -> null // open sea
                else -> throw IOException("The server says ${a.status.value}")
            }
        }
    }

    /** A whole file, from a byte on */
    suspend fun file(address: String, from: Long, use: suspend (Answer) -> Unit) = hopeless {
        Internet.open(address, "Download of a map", address, agreed = true, ask = { if (from > 0) header(HttpHeaders.Range, "bytes=$from-") }) { a: HttpResponse ->
            val body = a.bodyAsChannel()
            use(Answer(a.status.value, a.contentLength(), a.headers[HttpHeaders.LastModified] ?: a.headers[HttpHeaders.ETag]) { body.readAvailable(it, 0, it.size) })
        }
    }

    private suspend fun <T> hopeless(ask: suspend () -> T) = try { ask() } catch (e: Internet.Off) { throw Hopeless(e.message!!) }
}
