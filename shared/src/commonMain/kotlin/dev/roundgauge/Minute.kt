package dev.roundgauge

import kotlin.math.max

/** A line a minute for the log: does the phone let the app go on while it is locked? It holds no places */
class Minute(private val clock: () -> Long = ::ticks) {
    private class Count {
        var n = 0
        var gap = 0L // the longest
        var last: Long? = null
        override fun toString() = "$n"
    }

    private var began = clock()
    private var came = Count()
    private var sent = Count()
    private var worst = 0.0
    private var squares = 0

    private fun Count.add() {
        val now = clock()
        n++
        last?.let { gap = max(gap, now - it) }
        last = now
    }

    fun came(accuracy: Double) { came.add(); worst = max(worst, accuracy) }
    fun sent() = sent.add()
    fun square() { squares++ }

    /** null: the minute is not over */
    fun line(visible: Boolean): String? {
        val ms = clock() - began
        if (ms < 60_000) return null
        fun gap(c: Count) = "longest gap ${(c.gap / 1000.0).fixed(1)} s"
        val text = "${ms / 1000} s, ${if (visible) "on the screen" else "in the background"}: $came positions (${gap(came)}, worst accuracy ${worst.fixed(0)} m), $sent to the gauge (${gap(sent)}), $squares map squares"
        began = clock()
        came = Count().also { it.last = came.last }
        sent = Count().also { it.last = sent.last }
        worst = 0.0
        squares = 0
        return text
    }
}
