package dev.roundgauge.link

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.roundgauge.Settings
import dev.roundgauge.flag
import dev.roundgauge.log
import dev.roundgauge.map.Square
import dev.roundgauge.randomBytes
import dev.roundgauge.set
import dev.roundgauge.ticks
import kotlin.io.encoding.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The connection to the gauge, and which gauge is that of this phone. The protocol is in main/phone_link.h of the gauge. On the main thread. */
class GaugeLink(private val radio: Radio, private val scope: CoroutineScope, private val device: String, private val events: Events) : Radio.Events {
    interface Events {
        fun ready(yes: Boolean) // the gauge takes messages now, or it is gone
        fun lost()              // it refused a message: send all again
        fun says(data: ByteArray)
        fun onCard(square: Square, there: Boolean) // the answer to ask()
        fun taken(square: Square)
    }

    /** A gauge that the driver may pair. seen: ticks() */
    data class Near(val id: String, val name: String, val rssi: Int, val seen: Long)

    var state by mutableStateOf("Starting"); private set
    var isReady by mutableStateOf(false); private set
    var isKnown by mutableStateOf(false); private set // the driver can unpair it
    var near by mutableStateOf(listOf<Near>()); private set // the gauges to choose from, while look() is on

    // The gauge of this phone; NOBODY after the driver has unpaired it, or null before the first one: then the app takes the
    // one that it finds, as its first versions did, and the gauge asks the driver
    private var mine: String? = Settings.text("gauge", "?").takeIf { it != "?" }
    private var paired = Settings.flag("gaugePaired", false) // the gauge has said so. An older one never does
    private var asked = false    // connect() was called
    private var there = false    // it is connected
    private var room = 0         // 0: it takes no messages yet
    private var looking = false  // for all gauges, to show them to the driver
    private var resting = false
    private var closed = false
    private var writing: PacketQueue.Packet? = null // it has no answer yet
    private val queue = PacketQueue()
    private var next: Job? = null

    init { isKnown = !mine.isNullOrEmpty() }

    fun open() { radio.open(this); find() }

    fun close() {
        closed = true
        next?.cancel()
        radio.stopScan()
        radio.disconnect()
        radio.close()
        reset()
    }

    fun send(type: Message, data: ByteArray) {
        if (!isReady) return
        if (data.size >= room) radio.hurry()
        queue.add(type, data)
        go()
    }

    fun send(square: Square, data: ByteArray) {
        if (!isReady) return
        radio.hurry()
        queue.add(square.key, data)
        go()
    }

    /** Has the gauge this square on its SD card? */
    fun ask(square: Square) {
        if (!isReady) return
        queue.ask(square.key)
        go()
    }

    /** While the page with the gauges is open */
    fun look(on: Boolean) {
        if (on == looking || on && asked && !mine.isNullOrEmpty()) return // it has one, or tries it now
        looking = on
        near = emptyList()
        if (asked) {
            if (!on || there) return // it goes on with this one
            radio.disconnect() // it did not come
            asked = false
        }
        radio.stopScan()
        find()
    }

    /** The driver chose this one. The gauge asks for a tap too. */
    fun pair(id: String) {
        if (radio.problem != null) return
        looking = false
        near = emptyList()
        radio.stopScan()
        if (asked) radio.disconnect()
        reset()
        mine = id
        paired = false
        connect(id)
    }

    fun unpair() {
        log("The driver unpairs the gauge")
        if (!isReady) return leave(NONE)
        forget()
        queue.clear()
        queue.add(Message.UNPAIR, ByteArray(0)) // its answer ends the connection
        go()
    }

    /** While the car is parked, a slower search is enough */
    fun rest(yes: Boolean) {
        if (yes == resting) return
        resting = yes
        if (!asked && !closed) { radio.stopScan(); find() }
    }

    private fun forget() {
        mine = NOBODY
        paired = false
        keep()
    }

    private fun keep() {
        Settings.set("gauge", mine)
        Settings.set("gaugePaired", paired)
        isKnown = !mine.isNullOrEmpty()
    }

    /** Ends the connection, and does not come back by itself */
    private fun leave(why: String) {
        forget()
        if (asked) radio.disconnect()
        reset()
        state = why
        if (looking) later(2000)
    }

    private fun reset() {
        val was = isReady
        asked = false
        there = false
        room = 0
        writing = null
        queue.clear()
        isReady = false
        if (was) events.ready(false)
    }

    private fun later(ms: Long) {
        next?.cancel()
        next = scope.launch { delay(ms); find() }
    }

    private fun find() {
        next?.cancel()
        if (closed || asked) return
        radio.problem?.let { state = it; return later(5000) }
        val id = mine
        when {
            looking -> radio.scan(Radio.Effort.HIGH) // the page keeps the last problem
            id == NOBODY -> state = NONE
            id != null && radio.waits && connect(id) -> {}
            else -> { state = "Looking for the gauge"; radio.scan(if (resting) Radio.Effort.LOW else Radio.Effort.NORMAL) }
        }
    }

    private fun connect(id: String): Boolean {
        asked = radio.connect(id)
        if (asked) state = if (radio.waits) "Waiting for the gauge" else "Connecting"
        return asked
    }

    private fun drop(why: String) {
        radio.disconnect()
        closed(why)
    }

    // The gauge takes one packet after the other

    private fun go() {
        if (writing != null || room == 0) return
        val packet = queue.next(room) ?: return
        writing = packet
        if (!radio.write(packet.bytes)) drop("Bluetooth write failed")
    }

    override fun power() { if (radio.problem != null) reset(); find() }

    override fun found(id: String, name: String?, rssi: Int) {
        if (asked || closed) return
        if (looking) {
            near = (near.filter { it.id != id } + Near(id, name ?: "Round Gauge", rssi, ticks())).sortedByDescending { it.rssi }
        } else if (mine == null || mine == id) { // else the gauge of another car
            mine = id
            radio.stopScan()
            connect(id)
        }
    }

    override fun connected() {
        reset()
        asked = true
        there = true
        state = "Connecting"
    }

    override fun opened(room: Int) {
        this.room = room
        queue.add(Message.PAIR, Encode.pair(known = paired, key = key(), name = device, room = room))
        go()
    }

    override fun closed(why: String) {
        reset()
        if (closed) return
        state = if (mine == NOBODY) NONE else why
        if (radio.waits) find() else later(2000) // where the phone waits by itself, at once: the app may sleep soon
    }

    override fun wrote(error: Int?) {
        val sent = writing ?: return
        writing = null
        val asks = sent.asks
        when {
            sent.type == Message.UNPAIR -> return leave(NONE)
            sent.type == Message.PAIR -> answered(PairAnswer.of(error ?: 0))
            asks != null -> events.onCard(square(asks), error == null) // an error is the answer "no"
            error != null -> { // the gauge is behind, or lost its place in a large message
                log("The gauge refused message ${sent.type}: $error")
                queue.clear()
                scope.launch { delay(2000); if (isReady) events.lost() }
            }
            else -> sent.ends?.let { events.taken(square(it)) }
        }
        go()
    }

    private fun answered(answer: PairAnswer) = when (answer) {
        PairAnswer.YES -> accept()
        PairAnswer.WAIT -> state = "Tap \"Pair\" on the gauge"
        PairAnswer.CLOSED -> leave("The gauge has another phone. On the gauge, open Settings, Phone. Then pair it here.")
        PairAnswer.NO -> leave(if (paired) "The gauge has unpaired this phone" else "The gauge did not take this phone")
    }

    private fun accept() {
        if (isReady) return
        keep()
        state = "Connected to the gauge"
        isReady = true
        events.ready(true)
    }

    override fun says(data: ByteArray) {
        if (writing?.type == Message.UNPAIR) return
        if (data.size == 2 && data[0].toInt() == 6) {
            if (data[1].toInt() == 0) return leave(if (isReady) "The gauge has unpaired this phone" else "Nobody tapped \"Pair\" on the gauge")
            if (!paired) { paired = true; if (isReady) keep() }
            accept()
        } else if (isReady) events.says(data)
    }

    /** The same for all gauges: they know the phone by it */
    private fun key(): ByteArray {
        val old = runCatching { Base64.decode(Settings.text("phoneKey", "")) }.getOrNull()
        if (old?.size == 16) return old
        return randomBytes(16).also { Settings.set("phoneKey", Base64.encode(it)) }
    }

    private val Square.key get() = x.toLong() shl 32 or y.toLong()
    private fun square(key: Long) = Square((key shr 32).toInt(), key.toInt())

    companion object {
        const val NONE = "No gauge is paired"
        private const val NOBODY = ""
    }
}
