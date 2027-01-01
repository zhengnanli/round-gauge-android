package dev.roundgauge.search

import dev.roundgauge.nav.Point
import dev.roundgauge.Internet
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLQueryComponent
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import okio.IOException

/** The place that a link of Google Maps, Apple Maps or "geo:" points to. A short link needs the internet: its server says where it leads. */
data class SharedLink(
    val name: String, // "" when the link has none
    val at: Point?, // null: only the name is known
    val around: Point? = at, // a few kilometers wrong at most; null: not known
) {
    companion object {
        private const val LAND = "\\.(?:com?\\.)?[a-z]{2,3}" // .com, .de, .co.uk
        private const val NUMBER = "(-?[0-9]{1,3}\\.[0-9]+)"
        private const val ROUND = "(-?[0-9]{1,3}(?:\\.[0-9]+)?)"
        private val LINK = Regex(
            "https?://(?:maps\\.app\\.goo\\.gl/|goo\\.gl/maps/|maps\\.google$LAND[/?]|(?:www\\.)?google$LAND/maps\\b|maps\\.apple(?:\\.com)?/)\\S*|\\bgeo:-?[0-9]\\S*"
        )
        private val PIN = Regex("!3d$NUMBER!4d$NUMBER")
        private val STOP = Regex("!1d$NUMBER!2d$NUMBER")
        private val ASKED = Regex("[?&](?:q|query|destination|daddr|ll|center|coordinate)=(?:loc:)?$NUMBER(?:,|%2C)\\s*$NUMBER")
        private val VIEW = Regex("/@$NUMBER,$NUMBER")
        private val NAME = Regex("/maps/(?:place|search)/([^/@?]+)")
        private val WORDS = Regex("[?&](?:q|query|destination|daddr|address)=([^&#]+)")
        private val APPLE = Regex("maps\\.apple.*[?&]name=([^&#]+)")
        private val BARE = Regex("^\\s*$NUMBER,\\s*$NUMBER\\s*$")
        private val GEO = Regex("^geo:$ROUND,$ROUND")
        private val PLACE = Regex("^$ROUND,\\s*$ROUND(?:\\((.*)\\))?$") // geo:0,0?q=1.5,2.5(Name)
        private val CONSENT = Regex("[?&]continue=([^&]*)")
        private val ID = Regex("[?&]ftid=0x([0-9a-f]{1,16}):")
        private val DEGREES = Regex("^[\\s(]*$NUMBER\\s*\u00b0?\\s*([NS]?)[,\\s]\\s*$NUMBER\\s*\u00b0?\\s*([EW]?)[\\s)]*$")
        private val MINUTES = Regex(
            "^\\s*([0-9]{1,2})\u00b0\\s*([0-9]{1,2})['\u2032\u2019]\\s*([0-9.]+)[\"\u2033\u201d]\\s*([NS])[,\\s]+([0-9]{1,3})\u00b0\\s*([0-9]{1,2})['\u2032\u2019]\\s*([0-9.]+)[\"\u2033\u201d]\\s*([EW])\\s*$"
        )

        /** The first link in a text, or null */
        fun find(text: String) = LINK.find(text)?.value

        /** Other links of the same servers show the way to the place, and nobody else is asked */
        fun mayFollow(link: String) = find(link) == link && !link.startsWith("geo:") || link.startsWith("https://consent.google.")

        /** What the address itself says; null when it has no place */
        fun read(address: String): SharedLink? {
            val link = CONSENT.find(address)?.takeIf { "consent.google." in address }?.let { decode(it.groupValues[1]) } ?: address
            var name = (NAME.find(link) ?: WORDS.find(link))?.let { decode(it.groupValues[1]) } ?: ""
            var at: Point?
            if (link.startsWith("geo:")) {
                at = GEO.find(link)?.point()
                PLACE.find(name)?.let {
                    at = it.point()
                    name = it.groupValues[3]
                }
                if (at == Point(0.0, 0.0)) at = null
            } else {
                at = BARE.find(name)?.point()
                if (at != null) name = ""
                at = PIN.find(link)?.point()
                    ?: STOP.findAll(link).lastOrNull()?.point()?.let { Point(it.lon, it.lat) } // the last stop; longitude first
                    ?: at ?: ASKED.find(link)?.point()
                    ?: if (name.isEmpty()) VIEW.find(link)?.point() else null
                APPLE.find(link)?.let { name = decode(it.groupValues[1]) }
            }
            at = at?.valid()
            if (at == null && name.isEmpty()) return null
            return SharedLink(name, at, at ?: ID.find(link)?.let { cell(it.groupValues[1].toULong(16).toLong()) })
        }

        /** Latitude and longitude, as Google Maps copies or shows them: 37.81, -122.47 or 37\u00b048'36.0"N 122\u00b028'12.0"W. Null: the text is something else */
        fun point(text: String): Point? {
            DEGREES.find(text)?.destructured?.let { (lat, south, lon, west) ->
                return Point(if (south == "S") -lat.toDouble() else lat.toDouble(), if (west == "W") -lon.toDouble() else lon.toDouble()).valid()
            }
            val part = MINUTES.find(text)?.groupValues ?: return null
            fun angle(first: Int, minus: String): Double? {
                val all = part[first].toInt() + part[first + 1].toInt() / 60.0 + (part[first + 2].toDoubleOrNull() ?: return null) / 3600
                return if (part[first + 3] == minus) -all else all
            }
            return Point(angle(1, "S") ?: return null, angle(5, "W") ?: return null).valid()
        }

        /** Asks the servers where a link leads */
        suspend fun open(link: String): SharedLink? {
            var found: SharedLink? = null
            var at = secure(link)
            repeat(6) {
                found = read(at) ?: found
                if (found?.at != null || !mayFollow(at)) return found
                // The page itself does not help: the position in it may be that of the reader
                val next = try {
                    Internet.open(at, "Short link", link, agreed = true, follows = false) { if (it.status.value / 100 == 3) it.headers["Location"] else null }
                } catch (e: IOException) { return found ?: throw e }
                at = secure(from(at, next ?: return found))
            }
            return found
        }

        private fun secure(link: String) = if (link.startsWith("http:")) "https:" + link.drop(5) else link

        /** The address that a server names, which may leave out its own */
        private fun from(address: String, next: String): String {
            val here = address.substringBefore('?').substringBefore('#')
            return when {
                Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(next) -> next
                next.startsWith("//") -> "https:$next"
                next.startsWith("/") -> here.split("/").take(3).joinToString("/") + next
                else -> here.split("/").let { if (it.size > 3) it.dropLast(1) else it }.joinToString("/") + "/" + next
            }
        }

        private fun MatchResult.point() = Point(groupValues[1].toDouble(), groupValues[2].toDouble())
        private fun Point.valid() = takeIf { abs(lat) <= 85 && abs(lon) <= 180 }
        private fun decode(s: String) = try { s.decodeURLQueryComponent(plusIsSpace = true).trim() } catch (_: URLDecodeException) { s }

        private val ORDER = arrayOf(intArrayOf(0, 1, 3, 2), intArrayOf(0, 2, 3, 1), intArrayOf(3, 2, 0, 1), intArrayOf(3, 1, 0, 2))
        private val TURN = intArrayOf(1, 0, 0, 3)

        /** The middle of a cell of the S2 geometry (s2geometry.io): the first half of Google's number for a place is one near the place. */
        private fun cell(id: Long): Point? {
            val face = (id ushr 61).toInt()
            var way = face and 1
            var x = 0.0
            var y = 0.0
            var size = 1.0
            for (k in 0..<30 - id.countTrailingZeroBits() / 2) {
                val at = (id ushr 59 - 2 * k).toInt() and 3
                val part = ORDER[way][at]
                size /= 2
                x += (part shr 1) * size
                y += (part and 1) * size
                way = way xor TURN[at]
            }
            val u = flat(x + size / 2)
            val v = flat(y + size / 2)
            val (a, b, c) = when (face) {
                0 -> Triple(1.0, u, v)
                1 -> Triple(-u, 1.0, v)
                2 -> Triple(-u, -v, 1.0)
                3 -> Triple(-1.0, -v, -u)
                4 -> Triple(v, -1.0, -u)
                5 -> Triple(v, u, -1.0)
                else -> return null
            }
            return Point(atan2(c, hypot(a, b)) * 180 / PI, atan2(b, a) * 180 / PI)
        }

        private fun flat(s: Double) = if (s >= 0.5) (4 * s * s - 1) / 3 else (1 - 4 * (1 - s) * (1 - s)) / 3
    }
}
