package dev.roundgauge

import kotlin.math.abs
import kotlin.math.roundToLong

/** Like "%.1f" of Java, but never "-0": half of the last digit goes up. group: with commas between the thousands */
fun Double.fixed(digits: Int, group: Boolean = false): String {
    if (!isFinite()) return toString()
    var unit = 1L
    repeat(digits) { unit *= 10 }
    val n = (abs(this) * unit).roundToLong()
    var whole = (n / unit).toString()
    if (group) whole = whole.reversed().chunked(3).joinToString(",").reversed()
    return (if (this < 0 && n > 0) "-" else "") + whole + if (digits == 0) "" else "." + (n % unit).toString().padStart(digits, '0')
}
