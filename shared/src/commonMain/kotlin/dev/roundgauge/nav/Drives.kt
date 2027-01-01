package dev.roundgauge.nav

import dev.roundgauge.driveFolder
import dev.roundgauge.fixed
import dev.roundgauge.offsetMinutes
import kotlin.time.Instant
import okio.BufferedSink
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import okio.buffer

/**
 * Records the drives on the phone: one row a second with the position, and with the data of the car when the gauge sends them.
 * The files are the same as those of the old apps for Android and the iPhone. Only one thread at a time may use it, but for all() and read().
 */
class Drives(private val folder: Path = driveFolder) {
    private class Recording(val file: Path, val out: BufferedSink, var last: Point) {
        var meters = 0.0
        var savedAt = 0L
    }

    private var now: Recording? = null
    private var movedAt = 0L

    /** Called with each real position. ms: since 1970. limit: km/h, 0: not known. car: the values for CAR, null: missing; null without the gauge */
    fun add(ms: Long, p: Moment, limit: Int, car: List<Double?>?) {
        if (p.speed > 3) movedAt = ms
        val r = now ?: if (p.speed > 3) begin(ms, p) else return
        if (ms - movedAt > REST_MS) return close()
        r.meters += Route.meters(r.last, p.point)
        r.last = p.point
        val row = listOf(ms.toString(), p.lat.fixed(6), p.lon.fixed(6), p.speed.fixed(1), p.bearing.fixed(0), if (limit > 0) "$limit" else "") +
            CAR.indices.map { i -> car?.getOrNull(i)?.fixed(if (i == RPM) 0 else if (i == VOLTS || i >= G_RIGHT) 2 else 1) ?: "" }
        r.out.writeUtf8(row.joinToString(",", postfix = "\n"))
        if (ms - r.savedAt > 10000) {
            r.out.flush()
            r.savedAt = ms
        }
    }

    private fun begin(ms: Long, p: Moment): Recording {
        files.createDirectories(folder)
        val local = Instant.fromEpochMilliseconds(ms + offsetMinutes(ms) * 60_000L).toString() // 2027-01-15T08:00:01.234Z
        val file = folder / (local.take(19).replace('T', '_').replace(':', '-') + ".csv")
        return Recording(file, files.sink(file).buffer(), p.point).also {
            now = it
            it.out.writeUtf8(COLUMNS.joinToString(",", postfix = "\n"))
        }
    }

    /** The end of a drive */
    fun close() {
        val r = now ?: return
        now = null
        r.out.close()
        if (r.meters < LEAST_M) files.delete(r.file)
        for (old in all().drop(KEEP)) files.delete(old)
    }

    /** The newest first. The names are the local times at the start, like 2027-01-15_08-00-01.csv */
    fun all() = files.listOrNull(folder).orEmpty().filter { NAME.matches(it.name) }.sortedByDescending { it.name }

    fun text(file: Path) = files.read(file) { readUtf8() }
    fun read(file: Path) = Drive(text(file))

    fun delete(file: Path) {
        now?.let { if (it.file == file) { now = null; it.out.close() } }
        files.delete(file)
    }

    fun deleteAll() = all().forEach(::delete)

    companion object {
        /** The channels of the gauge (channel_t in its main/gauge.h), then the G forces */
        val CAR = listOf(
            "speed_kmh", "rpm", "boost_kpa", "coolant_c", "volts", "gear", "fuel_pct", "intake_c", "timing_deg", "throttle_pct",
            "airflow_gs", "trans_c", "tire_fl_kpa", "tire_fr_kpa", "tire_rl_kpa", "tire_rr_kpa", "g_right", "g_forward",
        )
        const val SPEED = 0
        const val RPM = 1
        const val VOLTS = 4
        const val FUEL = 6
        const val G_RIGHT = 16
        internal val COLUMNS = listOf("time_ms", "latitude", "longitude", "gps_m_s", "bearing", "limit_kmh") + CAR
        private const val KEEP = 200
        private const val REST_MS = 300000
        private const val LEAST_M = 300.0
        private val NAME = Regex("""\d{4}-\d\d-\d\d_\d\d-\d\d-\d\d\.csv""")
        private val files = FileSystem.SYSTEM
    }
}
