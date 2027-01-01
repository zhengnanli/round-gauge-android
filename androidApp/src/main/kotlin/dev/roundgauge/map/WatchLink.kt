package dev.roundgauge.map

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.roundgauge.Model
import dev.roundgauge.Settings
import dev.roundgauge.flag
import dev.roundgauge.log
import dev.roundgauge.nav.Route
import dev.roundgauge.nav.Spot
import dev.roundgauge.nav.VelaNav
import dev.roundgauge.set
import dev.roundgauge.ticks
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shows the navigation in Vela Nav on a CMF watch with the patched firmware, only during a route and only when the driver has
 * turned it on. It uses the connection that Nothing X has. All of it runs on the main thread.
 */
@SuppressLint("MissingPermission") // MainActivity asks for it
class WatchLink(private val context: Context, private val model: Model) {
    var state by mutableStateOf(""); private set // for the menu; empty: no route
    var on by mutableStateOf(Settings.flag("watch", false)); private set

    private val handler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var write: BluetoothGattCharacteristic? = null
    private var key: ByteArray? = null // of the watch. It is not kept: whoever has it can write to the watch
    private var shell = ""
    private var reader = VelaNav.Reader()
    private var writing = false   // Android has not finished the last write: another one would fail. The answer may come before that
    private var busy = false      // a frame waits for its answer
    private var asked = 0         // what it was
    private var last = ByteArray(0) // the frame, to send it again
    private var silent = 0
    private var number = 0
    private var id = 0
    private var slot: Byte? = null // of Vela Nav on the watch, when it is open
    private var askedAt = 0L
    private var pingAt = 0L
    private var goalUntil = 0L
    private var route: Route? = null
    private var hopeless: Route? = null // the watch does not answer during this one
    private var line: VelaNav.Line? = null
    private val parts = ArrayDeque<ByteArray>() // of the line, still to send
    private val streets = ArrayDeque<ByteArray>()
    private var streetsFrom: Double? = null // meters: where the car was for the last streets
    private var streetsAt = 0L
    private var frame = 0         // counts the routes
    private var text: ByteArray? = null
    private var news = false      // a second has gone by
    private var complete = false  // the watch waits for all
    private var bye = false       // the last message is on its way

    fun turn(on: Boolean) {
        this.on = on
        Settings.set("watch", on)
        drive(model.navigator.route.takeIf { !model.navigator.preview })
    }

    /** The route that the car drives; null: none */
    fun drive(now: Route?) {
        val r = now.takeIf { on }
        if (on && r == null && route?.arrived == true) { // the watch shows the arrival for a moment
            if (goalUntil == 0L) goalUntil = ticks() + GOAL
            return
        }
        if (r === route || r != null && r === hopeless) return
        val begins = route == null
        route = r
        goalUntil = 0
        if (r == null) return end()
        frame++
        noStreets()
        if (slot != null) sendLine()
        if (!begins) return
        handler.removeCallbacks(tick)
        handler.post(tick)
        if (gatt == null) open()
    }

    private val tick = object : Runnable {
        override fun run() {
            val r = route ?: return
            if (goalUntil > 0 && ticks() > goalUntil) { route = null; goalUntil = 0; return end() }
            handler.postDelayed(this, SECOND)
            news = true
            val l = line
            if (slot != null && l != null && parts.isEmpty()) {
                if (l.coarse && r.done - l.from > NEXT_LINE_M) sendLine()
                if (parts.isEmpty() && streets.isEmpty() && streetsFrom.let { it == null || abs(r.done - it) >= NEXT_STREETS_M }) sendStreets()
            }
            next()
        }
    }

    private fun noStreets() {
        streets.clear()
        streetsFrom = null
    }

    private fun sendStreets() {
        val r = route ?: return
        val end = min(r.length, r.done + VelaNav.AHEAD_M)
        val way = generateSequence(r.done) { it + 500 }.takeWhile { it < end }.toList() + end
        val squares = model.gaugeMap.squares(way.map { m -> r.at(m).let { it.lat to it.lon } }, VelaNav.REACH_M) ?: return
        streetsFrom = r.done
        streetsAt = ticks()
        streets += VelaNav.streets(line ?: return, squares.map { it.bytes }, nextId())
    }

    private fun nextId() = (++id) and 255

    private fun sendLine() {
        val l = VelaNav.Line(route ?: return)
        line = l
        parts.clear()
        parts += l.bodies(nextId(), frame)
        news = true
        next()
    }

    private fun end() {
        handler.removeCallbacks(tick)
        if (slot == null) return close()
        parts.clear()
        noStreets()
        handler.postDelayed({ if (route == null) close() }, SILENT)
        next()
    }

    // Bluetooth

    private fun open() {
        if (gatt != null || route == null) return
        val a = context.getSystemService(BluetoothManager::class.java).adapter?.takeIf { it.isEnabled }
        val watch = a?.bondedDevices?.lastOrNull { it.name?.startsWith("CMF Watch") == true }
        if (watch == null) {
            state = if (a == null) "Bluetooth is off" else "No CMF watch"
            handler.postDelayed(::open, AGAIN)
            return
        }
        state = "Connecting"
        // With "auto" it does not hold up the connection to the gauge when the watch is away
        gatt = watch.connectGatt(context, true, events, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
    }

    fun close() {
        handler.removeCallbacks(tick)
        route = null
        forget()
        state = ""
    }

    private fun forget() {
        handler.removeCallbacks(noAnswer)
        handler.removeCallbacks(repeat)
        // Nothing X hears the watch over the same connection: do not turn its notifications off
        gatt?.run { disconnect(); close() }
        gatt = null
        write = null
        key = null
        text = null
        shell = ""
        writing = false
        busy = false
        complete = false
        bye = false
        slot = null
        silent = 0
        asked = 0
        parts.clear()
        noStreets()
    }

    private fun drop(why: String) {
        log("watch: $why")
        forget()
        if (route == null) { state = ""; return }
        state = why
        handler.postDelayed(::open, AGAIN)
    }

    private fun hear(g: BluetoothGatt, what: UUID): Boolean {
        val c = find(g, what) ?: return false
        val d = c.getDescriptor(LISTEN) ?: return false
        return g.setCharacteristicNotification(c, true) && g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
    }

    private fun find(g: BluetoothGatt, what: UUID) = g.services.firstNotNullOfOrNull { it.getCharacteristic(what) }

    private fun put(c: BluetoothGattCharacteristic?, data: ByteArray): Boolean {
        writing = c != null && gatt?.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        return writing
    }

    private val events = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, now: Int) {
            if (g != gatt) return
            if (now != BluetoothProfile.STATE_CONNECTED) return drop("Watch disconnected")
            handler.postDelayed(noAnswer, 3 * SILENT) // until it has told its key
            g.requestMtu(517)
        }

        override fun onMtuChanged(g: BluetoothGatt, size: Int, status: Int) { if (g == gatt && write == null) g.discoverServices() }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g != gatt) return
            write = find(g, SERVICE_WRITE)
            if (write == null || !hear(g, SERVICE_HEAR)) drop("Not a watch for Vela Nav")
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (g != gatt) return
            val first = d.characteristic.uuid == SERVICE_HEAR
            if (status != BluetoothGatt.GATT_SUCCESS || !(if (first) hear(g, SHELL_HEAR) else put(find(g, SHELL_WRITE), "AT GETSECRET\r\n".encodeToByteArray()))) drop("Bluetooth write failed")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (g != gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) return drop("Bluetooth write failed")
            writing = false
            next()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (g != gatt) return
            val k = key
            if (k != null) {
                if (c.uuid == SERVICE_HEAR) for (f in reader.read(k, value)) if (gatt != null) heard(f.what, f.data)
            } else if (c.uuid == SHELL_HEAR) {
                shell += value.decodeToString()
                key = VelaNav.key(shell) ?: return
                shell = ""
                reader = VelaNav.Reader()
                pingAt = 0
                next()
            }
        }
    }

    // Messages, one at a time: the watch answers each

    private fun next() {
        if (busy || writing || key == null) return
        val now = ticks()
        val to = slot
        if (to == null) { // from the first one on the watch tells when Vela Nav opens
            if (now < pingAt) return
            pingAt = now + AGAIN
            return ask(VelaNav.PING, ByteArray(1))
        }
        val r = route
        val body = if (r == null) { bye = true; VelaNav.end() } else if (parts.isNotEmpty()) parts.removeFirst() else {
            val t = VelaNav.text(r)
            if (!t.contentEquals(text)) { text = t; t } else if (news) { news = false; drive(r, line ?: return) } else if (streets.isNotEmpty()) { // last: the car must not wait for them
                streets.removeFirst().also { if (streets.isEmpty()) log("watch: streets sent in ${now - streetsAt} ms") }
            } else return
        }
        ask(VelaNav.MESSAGE, byteArrayOf(to) + VelaNav.message(number++, body))
    }

    private fun drive(r: Route, l: VelaNav.Line): ByteArray {
        val f = model.fix
        val all = complete
        complete = false
        val limit = model.navigator.limit.let { if (model.miles) (it / 1.609344 / 5).roundToInt() * 5 else it }
        // A parked car may stand beside the road: it is not lost
        return VelaNav.state(l, if (f == null) r.on else Spot(f.lat, f.lon, f.bearing), f != null && model.sure, !r.near && f != null && f.speed > 2, limit, model.miles, DateFormat.is24HourFormat(context), all)
    }

    private fun ask(what: Int, data: ByteArray) {
        asked = what
        last = VelaNav.frame(key ?: return, what, data)
        repeat.run()
    }

    private val repeat = Runnable {
        busy = true
        handler.removeCallbacks(noAnswer)
        handler.postDelayed(noAnswer, SILENT)
        if (!put(write, last)) drop("Bluetooth write failed")
    }

    private val noAnswer: Runnable = Runnable {
        busy = false
        if (asked == VelaNav.PING && ++silent >= TRIES) { // no patched firmware: do not try again before there is another route
            log("watch: no answer to a ping")
            hopeless = route
            close()
            state = "Needs the patched firmware"
        } else if (asked != VelaNav.PING) drop("The watch does not answer")
    }

    private fun heard(what: Int, data: ByteArray) {
        if (what == VelaNav.FROM_APP) {
            if (data.size == 2 + VelaNav.ASKS.size && data.copyOfRange(2, data.size).contentEquals(VelaNav.ASKS)) wanted(data[1])
            return
        }
        if (!busy || what != asked + VelaNav.ANSWER || data.isEmpty()) return
        handler.removeCallbacks(noAnswer)
        silent = 0
        val answer = data[0].toInt()
        if (asked == VelaNav.PING) { if (slot == null) state = OPEN }
        else if (bye) return close()
        else if (answer == VelaNav.FULL || answer == VelaNav.PAUSED) { handler.postDelayed(repeat, if (answer == VelaNav.FULL) 200 else SECOND); return }
        else if (answer == VelaNav.NO_APP) { slot = null; parts.clear(); noStreets(); state = OPEN }
        else if (answer != VelaNav.OK) log("watch: refused a message, $answer")
        busy = false
        next()
    }

    /** Vela Nav has opened, or missed something. It asks again each 3 s until it has all: do not begin again for that */
    private fun wanted(from: Byte) {
        val now = ticks()
        val waits = from == slot && complete && now - askedAt > 2500
        askedAt = now
        if (waits || route == null) return
        if (slot != from) log("watch: Vela Nav asks, slot $from")
        slot = from
        state = "Shown"
        text = null
        complete = true
        noStreets()
        sendLine()
    }

    private companion object {
        val SERVICE_WRITE: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val SERVICE_HEAR: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val SHELL_WRITE: UUID = UUID.fromString("77d4ff01-2fe2-2334-0d35-9ccd078f529c")
        val SHELL_HEAR: UUID = UUID.fromString("77d4ff02-2fe2-2334-0d35-9ccd078f529c")
        val LISTEN: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val OPEN = "Open Vela Nav"
        const val TRIES = 3
        const val SECOND = 1000L // ms
        const val SILENT = 4000L
        const val AGAIN = 5000L
        const val GOAL = 20_000L
        const val NEXT_LINE_M = 3000.0
        const val NEXT_STREETS_M = 300.0
    }
}
