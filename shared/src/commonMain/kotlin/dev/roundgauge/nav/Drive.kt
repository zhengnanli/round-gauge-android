package dev.roundgauge.nav

import dev.roundgauge.fixed
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Instant

/** A recorded drive: the text of a file of Drives */
class Drive(csv: String) {
    private class Row(val ms: Long, val place: Moment, val rpm: Double?)

    private val rows = csv.lineSequence().mapNotNull { l ->
        val c = l.split(",")
        val ms = c[0].toLongOrNull()
        val place = c.drop(1).take(4).mapNotNull { it.toDoubleOrNull() }
        if (ms == null || place.size < 4 || c.size != Drives.COLUMNS.size) return@mapNotNull null // the head, or a row that was cut
        val (lat, lon, speed, bearing) = place
        Row(ms, Moment(lat, lon, speed, bearing), c[Drives.COLUMNS.indexOf("rpm")].toDoubleOrNull())
    }.toList()

    val points get() = rows.map { it.place }
    val start get() = rows.firstOrNull()?.ms // since 1970
    val seconds get() = if (rows.isEmpty()) 0.0 else (rows.last().ms - rows.first().ms) / 1000.0
    val topSpeed get() = rows.maxOfOrNull { it.place.speed } ?: 0.0 // m/s
    val topRpm get() = rows.mapNotNull { it.rpm }.maxOrNull() // null: without the gauge

    /** The car stands while it moves less than 3 m: the position is not exact */
    val meters: Double by lazy {
        var sum = 0.0
        var last: Point? = null
        for (r in rows) {
            val way = last?.let { Route.meters(it, r.place.point) } ?: 99.0
            if (way < 3) continue
            if (last != null) sum += way
            last = r.place.point
        }
        sum
    }

    /** With the times of the drive, but long stops and gaps are cut short. null: there is nothing to see */
    fun replay(): DemoDrive? {
        if (rows.size < 2) return null
        var stood = 0.0
        val times = mutableListOf(0.0)
        rows.zipWithNext { a, b ->
            val dt = max(0L, b.ms - a.ms) / 1000.0
            stood = if (b.place.speed > 0.5 || Route.meters(a.place.point, b.place.point) > 1) 0.0 else stood + dt
            times += times.last() + if (stood > 5) 0.001 else min(dt, 5.0)
        }
        return DemoDrive(points, times)
    }

    /** GPX 1.1 (https://www.topografix.com/gpx.asp), which other apps read. A gap of more than a minute starts a new piece */
    fun gpx(name: String) = buildString {
        val plain = name.replace("&", "&amp;").replace("<", "&lt;")
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"Round Gauge\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        append("<trk>\n<name>$plain</name>\n<trkseg>\n")
        var last: Long? = null
        for (r in rows) {
            if (last != null && r.ms - last > 60000) append("</trkseg>\n<trkseg>\n")
            last = r.ms
            append("<trkpt lat=\"${r.place.lat.fixed(6)}\" lon=\"${r.place.lon.fixed(6)}\"><time>${Instant.fromEpochSeconds(r.ms / 1000)}</time></trkpt>\n")
        }
        append("</trkseg>\n</trk>\n</gpx>\n")
    }
}
