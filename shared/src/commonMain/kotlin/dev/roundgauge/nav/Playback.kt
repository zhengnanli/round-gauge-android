package dev.roundgauge.nav

import kotlin.math.max
import kotlin.math.min

/**
 * The clock of a replay, as in a video player: it can run faster, stop, and jump. ms: any clock that only goes forward.
 * It never changes: each command returns the clock that goes on from there.
 */
data class Playback(
    val seconds: Double, // of the whole drive
    private val since: Long, // ms
    private val from: Double = 0.0, // seconds in the drive at the time "since"
    val pace: Int = 1,
    private val paused: Boolean = false,
) {
    /** Seconds in the drive. At its end it stays there */
    fun at(ms: Long) = if (paused) from else min(seconds, from + (ms - since) / 1000.0 * pace)

    fun runs(ms: Long) = !paused && at(ms) < seconds

    /** On the map: how many times faster than the clock */
    fun speed(ms: Long) = if (runs(ms)) pace else 0

    fun seek(to: Double, ms: Long) = copy(from = max(0.0, min(seconds, to)), since = ms)

    /** Pause, or go on. After the end it starts again */
    fun toggle(ms: Long): Playback {
        val runs = runs(ms)
        val now = at(ms)
        return seek(if (!runs && now >= seconds) 0.0 else now, ms).copy(paused = runs)
    }

    /** The next speed, and after the last one the first */
    fun faster(ms: Long) = seek(at(ms), ms).copy(pace = PACES[(PACES.indexOf(pace) + 1) % PACES.size])

    /** ms until the next position: one for each second of the drive, but not more than five a second */
    fun untilNext(ms: Long) = if (runs(ms)) max(200L, 1000L / pace) else 1000L

    companion object {
        val PACES = listOf(1, 2, 4, 8)

        /** Like 3:07 or 1:02:09 */
        fun clock(seconds: Double): String {
            fun two(n: Int) = n.toString().padStart(2, '0')
            val s = seconds.toInt()
            return if (s < 3600) "${s / 60}:${two(s % 60)}" else "${s / 3600}:${two(s / 60 % 60)}:${two(s % 60)}"
        }
    }
}
