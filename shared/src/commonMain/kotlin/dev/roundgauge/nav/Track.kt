package dev.roundgauge.nav

import kotlin.math.max
import kotlin.time.Instant
import okio.Buffer
import okio.IOException

/** The way in a GPX file (https://www.topografix.com/gpx.asp) of another app. seconds: 0 when the file has no times */
class Track private constructor(val name: String, val pieces: List<List<Point>>, val seconds: Double) {
    val meters = pieces.sumOf { p -> p.zipWithNext { a, b -> Route.meters(a, b) }.sum() }

    companion object {
        /** Throws an IOException with words for the driver */
        fun read(file: ByteArray): Track {
            var name = ""
            val pieces = mutableListOf<MutableList<Point>>()
            var first: Instant? = null
            var seconds = 0.0
            Xml(decoded(file)).read(
                begin = { e, values ->
                    if (e == "trkseg" || e == "rte") pieces += mutableListOf<Point>()
                    if (e == "trkpt" || e == "rtept") {
                        val lat = values["lat"]?.trim()?.toDoubleOrNull()
                        val lon = values["lon"]?.trim()?.toDoubleOrNull()
                        if (pieces.isEmpty() || lat == null || lon == null || lat !in -90.0..90.0 || lon !in -360.0..360.0) throw Xml.wrong()
                        pieces.last() += Point(lat, lon)
                    }
                },
                end = { e, around, text ->
                    if (e == "name" && name.isEmpty() && around in listOf("trk", "rte", "metadata")) name = text.trim()
                    if (e == "time" && around == "trkpt") Instant.parseOrNull(text.trim())?.let { now -> // the way counts, not the time
                        val start = first ?: now.also { first = it }
                        seconds = max(seconds, (now.toEpochMilliseconds() - start.toEpochMilliseconds()) / 1000.0)
                    }
                },
            )
            val ways = pieces.filter { it.size > 1 }
            if (ways.isEmpty()) throw IOException("This file has no way")
            return Track(name, ways, seconds)
        }

        /** UTF-8 as nearly all files, else what the first bytes or the head say */
        private fun decoded(b: ByteArray): String {
            fun byte(i: Int) = b[i].toInt() and 255
            fun wide(high: Int, low: Int) = CharArray(b.size / 2 - 1) { (byte(2 * it + high) shl 8 or byte(2 * it + low)).toChar() }.concatToString()
            val mark = b.take(2)
            if (mark == listOf<Byte>(-2, -1)) return wide(2, 3)
            if (mark == listOf<Byte>(-1, -2)) return wide(3, 2)
            val latin = Regex("""<\?xml[^>]*encoding=["']iso-8859-1["']""", RegexOption.IGNORE_CASE).containsMatchIn(b.decodeToString(0, minOf(b.size, 200)))
            return if (latin) CharArray(b.size) { byte(it).toChar() }.concatToString() else b.decodeToString()
        }
    }
}

/** Reads the elements of an XML file. Their names come without the prefix of a namespace. It opens nothing else, and does not look into a DTD */
private class Xml(private val s: String) {
    private var at = 0

    /** around: the element around the one that ends. text: since the last element that began */
    fun read(begin: (name: String, values: Map<String, String>) -> Unit, end: (name: String, around: String, text: String) -> Unit) {
        val open = mutableListOf<String>()
        val text = StringBuilder()
        var empty = true
        fun close(name: String) {
            if (open.removeLastOrNull() != name) throw wrong()
            end(plain(name), plain(open.lastOrNull() ?: ""), text.toString())
        }
        while (true) {
            val next = s.indexOf('<', at)
            if (next < 0) break
            text.append(letters(s.substring(at, next)))
            at = next
            when {
                skip("<!--") -> until("-->")
                skip("<![CDATA[") -> text.append(until("]]>"))
                skip("<?") -> until("?>")
                skip("<!") -> { // DOCTYPE, maybe with declarations in [ ]
                    val inside = s.indexOf('[', at)
                    if (inside >= 0 && inside < s.indexOf('>', at)) until("]")
                    until(">")
                }
                skip("</") -> close(until(">").trim())
                else -> {
                    at++
                    val name = word()
                    val values = values()
                    empty = false
                    open += name
                    text.clear()
                    begin(plain(name), values)
                    if (skip("/")) close(name)
                    if (!skip(">")) throw wrong()
                }
            }
        }
        if (empty || open.isNotEmpty()) throw wrong()
    }

    private fun skip(what: String) = s.startsWith(what, at).also { if (it) at += what.length }

    private fun until(what: String): String {
        val end = s.indexOf(what, at)
        if (end < 0) throw wrong()
        return s.substring(at, end).also { at = end + what.length }
    }

    private fun space() { while (at < s.length && s[at].isWhitespace()) at++ }

    private fun word(): String {
        val from = at
        while (at < s.length && !s[at].isWhitespace() && s[at] !in "=/><\"'") at++
        if (at == from) throw wrong()
        return s.substring(from, at)
    }

    private fun values(): Map<String, String> {
        val all = mutableMapOf<String, String>()
        while (true) {
            space()
            if (at >= s.length) throw wrong()
            if (s[at] == '/' || s[at] == '>') return all
            val name = word()
            space()
            if (!skip("=")) throw wrong()
            space()
            val quote = if (skip("\"")) "\"" else if (skip("'")) "'" else throw wrong()
            all[plain(name)] = letters(until(quote))
        }
    }

    private fun plain(name: String) = name.substringAfter(':')

    private fun letters(s: String) = if ('&' !in s) s else LETTER.replace(s) {
        when (val name = it.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
                if (name[0] == '#' && code in 1..0x10FFFF) Buffer().writeUtf8CodePoint(code!!).readUtf8() else it.value
            }
        }
    }

    companion object {
        private val LETTER = Regex("""&(#?\w+);""")
        fun wrong() = IOException("This is no GPX file")
    }
}
