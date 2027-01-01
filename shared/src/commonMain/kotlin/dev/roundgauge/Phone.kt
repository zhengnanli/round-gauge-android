package dev.roundgauge

import dev.roundgauge.nav.GpsReading

/** A position of the phone. at: ticks(). exact: from the GPS receiver, not from cell towers and Wi-Fi */
class Reading(val gps: GpsReading, val at: Long, val exact: Boolean = true) {
    val place get() = gps.place!!
}

/** The position of the phone. On the main thread */
interface Locator {
    enum class Pace { OFF, SLOW, LOOK, FAST } // SLOW: each 20 s, LOOK: each 10 s, FAST: each second

    /** The phone can wake the app when it starts to move, and lets it follow a drive without the gauge. So the position rests while the car is parked */
    val restsParked: Boolean

    /** Why there is no position; null: it is allowed and on */
    val problem: String?

    /** An advice for the settings of the phone; null: all is well */
    val hint: String?

    fun open(events: Events)

    /** Also asks the driver for the permission, if the app is on the screen */
    fun set(pace: Pace)

    /** The last known place, also an old one */
    fun last(): Reading?

    interface Events {
        fun moved(r: Reading)
        fun changed()  // the permission
        fun stirred()  // the phone moves again, after Pace.OFF
    }
}

/** Says the turns, also while the phone is locked. Music gets quieter meanwhile */
interface Voice {
    var mute: Boolean
    fun say(text: String)
    fun silence()
}
