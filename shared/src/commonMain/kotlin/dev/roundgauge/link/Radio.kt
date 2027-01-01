package dev.roundgauge.link

/** Bluetooth LE of the phone, as far as the gauge needs it. All calls and all events are on the main thread. */
interface Radio {
    /** Why Bluetooth cannot be used now; null: it can */
    val problem: String?

    /** connect() waits until the gauge is there, also while the app sleeps. Else the app has to look for it first. */
    val waits: Boolean

    fun open(events: Events)
    fun close()
    fun scan(effort: Effort)
    fun stopScan()

    /** Ends in Events.opened or Events.closed. False: the phone does not know this gauge */
    fun connect(id: String): Boolean
    fun disconnect()

    /** One packet; Events.wrote is the answer. False: it did not go out */
    fun write(packet: ByteArray): Boolean

    /** Much data comes now. A quick connection costs both sides battery */
    fun hurry()

    enum class Effort { LOW, NORMAL, HIGH }

    interface Events {
        fun power()
        fun found(id: String, name: String?, rssi: Int)
        fun connected()
        fun opened(room: Int) // the most bytes in a packet
        fun closed(why: String)
        fun wrote(error: Int?) // the answer of the gauge, null: good
        fun says(data: ByteArray)
    }

    companion object { // main/phone_link.h of the gauge
        const val SERVICE = "7d9a0001-52b1-4c5e-9a43-6f1b0c2e8d10"
        const val STREAM = "7d9a0002-52b1-4c5e-9a43-6f1b0c2e8d10" // to the gauge
        const val CAR = "7d9a0003-52b1-4c5e-9a43-6f1b0c2e8d10"    // from it; an older gauge does not have it
        const val NO_SERVICE = "The gauge has no map service"
    }
}
