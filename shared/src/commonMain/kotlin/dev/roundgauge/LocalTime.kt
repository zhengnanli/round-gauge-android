package dev.roundgauge

import kotlin.time.Instant

/** The time of the clock on the wall */
class LocalTime private constructor(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int, val second: Int) {
    /** Like 3:07 PM, or 15:07 */
    fun clock(miles: Boolean): String {
        val m = minute.toString().padStart(2, '0')
        return if (miles) "${(hour + 11) % 12 + 1}:$m ${if (hour < 12) "AM" else "PM"}" else "${hour.toString().padStart(2, '0')}:$m"
    }

    /** Like Jan 15, 3:07 PM */
    fun short(miles: Boolean) = "${MONTHS[month - 1]} $day, ${clock(miles)}"

    /** With the year */
    fun long(miles: Boolean) = "${MONTHS[month - 1]} $day, $year, ${clock(miles)}"

    companion object {
        private val MONTHS = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" ")

        /** ms: since 1970 */
        fun at(ms: Long): LocalTime {
            val n = Instant.fromEpochMilliseconds(ms + offsetMinutes(ms) * 60_000L).toString().split('-', 'T', ':', '.', 'Z') // 2027-01-15T08:00:01.234Z
            return LocalTime(n[0].toInt(), n[1].toInt(), n[2].toInt(), n[3].toInt(), n[4].toInt(), n[5].toInt())
        }

        fun now() = at(dev.roundgauge.now())
    }
}
