package dev.roundgauge

import dev.roundgauge.link.GaugeLink
import dev.roundgauge.link.Message
import dev.roundgauge.link.Radio
import dev.roundgauge.map.Square
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/** A gauge that remembers its phones as main/pairing.h does, and the Bluetooth of the phone. turn() lets both go on until nothing happens */
private class FakeGauge(val id: String = "A", val pairs: Boolean = true) : Radio {
    lateinit var events: Radio.Events
    val phones = mutableSetOf<List<Byte>>()
    val got = mutableListOf<Pair<Message, ByteArray>>()
    private val todo = ArrayDeque<() -> Unit>()
    private var asking: List<Byte>? = null
    var scans = false
    var connected = false
    var refuses: Message? = null
    var wants: Square? = null // not on its card

    override val problem: String? = null
    override val waits = false
    override fun open(events: Radio.Events) { this.events = events }
    override fun close() { }
    override fun scan(effort: Radio.Effort) { scans = true }
    override fun stopScan() { scans = false }
    override fun connect(id: String): Boolean {
        if (id == this.id) todo += { connected = true; events.connected(); events.opened(182) }
        return true
    }
    override fun disconnect() { connected = false; todo.clear() }
    override fun hurry() { }
    override fun write(packet: ByteArray): Boolean {
        val type = Message.entries[(packet[0].toInt() and 63) - 1]
        val data = packet.drop(1)
        got += type to data.toByteArray()
        todo += {
            when (type) {
                Message.PAIR -> {
                    val key = data.subList(1, 17)
                    when {
                        !pairs || key in phones && data[0].toInt() == 0 -> events.wrote(null)
                        data[0].toInt() == 0 -> events.wrote(0x9B) // it does not know this phone any more
                        phones.isNotEmpty() && key !in phones -> events.wrote(0x9C)
                        else -> { asking = key; events.wrote(0x9A) }
                    }
                }
                Message.UNPAIR -> { phones.clear(); events.wrote(null) }
                Message.ASK -> events.wrote(if (wants?.let { listOf<Byte>(it.x.toByte(), (it.x shr 8).toByte(), it.y.toByte(), (it.y shr 8).toByte()) } == data) 0x81 else null)
                refuses -> events.wrote(0x0D)
                else -> events.wrote(null)
            }
        }
        return true
    }

    fun turn() { while (true) (todo.removeFirstOrNull() ?: return)() }
    fun tap(yes: Boolean) { if (yes) phones += asking!!; events.says(byteArrayOf(6, if (yes) 1 else 0)); turn() }
    fun appears() { if (scans) events.found(id, "Round Gauge", -50); turn() }
    fun off() { connected = false; events.closed("The gauge is off") }
}

class GaugeLinkTest {
    private val heard = mutableListOf<String>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private fun link(gauge: FakeGauge) = GaugeLink(gauge, scope, "Phone", object : GaugeLink.Events {
        override fun ready(yes: Boolean) { heard += "ready $yes" }
        override fun lost() { heard += "lost" }
        override fun says(data: ByteArray) { heard += "says ${data.size}" }
        override fun onCard(square: Square, there: Boolean) { heard += "${square.x}/${square.y} $there" }
        override fun taken(square: Square) { heard += "taken ${square.x}/${square.y}" }
    }).apply { open() }

    @BeforeTest fun clean() = listOf("gauge", "gaugePaired", "phoneKey").forEach { Settings.set(it, null) }

    /** The first gauge asks the driver once, and then never again */
    @Test fun pair() {
        val g = FakeGauge()
        val l = link(g)
        g.appears()
        assertEquals("Tap \"Pair\" on the gauge", l.state)
        assertFalse(l.isReady)
        g.tap(true)
        assertTrue(l.isReady && l.isKnown)
        assertEquals(listOf("A", "true"), listOf(Settings.text("gauge", ""), Settings.text("gaugePaired", "")))
        g.off()
        assertEquals(listOf("ready true", "ready false"), heard)
        // The app starts again, with the same key
        l.close()
        val next = link(g)
        assertEquals("Looking for the gauge", next.state)
        g.appears()
        assertTrue(next.isReady)
        assertEquals(2, g.got.count { it.first == Message.PAIR })
        assertEquals(listOf(1, 0), g.got.map { it.second[0].toInt() })
        assertContentEquals(g.got[0].second.copyOfRange(1, 17), g.got[1].second.copyOfRange(1, 17))
    }

    @Test fun nobodyTaps() {
        val g = FakeGauge()
        val l = link(g)
        g.appears()
        g.tap(false)
        assertEquals("Nobody tapped \"Pair\" on the gauge", l.state)
        assertFalse(l.isReady || l.isKnown || g.connected)
    }

    @Test fun unpairHere() {
        val g = FakeGauge()
        val l = link(g)
        g.appears()
        g.tap(true)
        l.unpair()
        g.turn()
        assertTrue(g.phones.isEmpty() && !g.connected)
        assertEquals(GaugeLink.NONE, l.state)
        g.appears()
        assertFalse(l.isReady || l.isKnown, "it must not come back by itself")
        l.close()
        link(g)
        assertFalse(g.scans, "also after a new start")
    }

    @Test fun unpairThere() {
        val g = FakeGauge()
        val l = link(g)
        g.appears()
        g.tap(true)
        g.phones.clear()
        g.events.says(byteArrayOf(6, 0))
        assertEquals("The gauge has unpaired this phone", l.state)
        assertFalse(l.isReady || l.isKnown || g.connected)
    }

    /** The gauge has forgotten the phone while it was away */
    @Test fun forgotten() {
        val g = FakeGauge()
        val l = link(g)
        g.appears()
        g.tap(true)
        g.off()
        g.phones.clear()
        runBlocking { delay(2100) }
        g.appears()
        assertEquals("The gauge has unpaired this phone", l.state)
        assertFalse(l.isReady)
    }

    @Test fun otherPhoneAndOtherGauge() {
        val g = FakeGauge()
        g.phones += List<Byte>(16) { 7 }
        val l = link(g)
        g.appears()
        assertTrue(l.state.startsWith("The gauge has another phone"), l.state)
        assertFalse(l.isReady)
        // A phone with a gauge does not take that of another car
        Settings.set("gauge", "A")
        val other = FakeGauge("B")
        val m = link(other)
        other.appears()
        assertEquals("Looking for the gauge", m.state)
        // until the driver chooses it
        m.look(true)
        other.appears()
        assertEquals(listOf("B"), m.near.map { it.id })
        m.pair("B")
        other.turn()
        other.tap(true)
        assertTrue(m.isReady)
        assertEquals("B", Settings.text("gauge", ""))
    }

    /** Version 1.1.0 and older: it takes all phones and never speaks of pairing */
    @Test fun oldGauge() {
        val g = FakeGauge(pairs = false)
        val l = link(g)
        g.appears()
        assertTrue(l.isReady)
        assertEquals(listOf("A", "false"), listOf(Settings.text("gauge", ""), Settings.text("gaugePaired", "")))
    }

    @Test fun squares() {
        val g = FakeGauge(pairs = false)
        val l = link(g)
        g.appears()
        val here = Square(2620, 6332)
        val there = Square(2621, 6332)
        g.wants = there
        l.ask(here)
        l.ask(there)
        g.turn()
        l.send(there, ByteArray(1000) { it.toByte() })
        g.turn()
        assertEquals(listOf("ready true", "2620/6332 true", "2621/6332 false", "taken 2621/6332"), heard)
        val parts = g.got.filter { it.first == Message.TILE }
        assertEquals(6, parts.size) // 1004 bytes in parts of 181
        assertContentEquals(ByteArray(1000) { it.toByte() }, parts.flatMap { it.second.toList() }.drop(4).toByteArray())
    }

    /** After a refused message the app sends all again */
    @Test fun refused() {
        val g = FakeGauge(pairs = false)
        val l = link(g)
        g.appears()
        g.refuses = Message.ROUTE
        l.send(Message.ROUTE, ByteArray(400))
        g.turn()
        runBlocking { delay(2100) }
        assertEquals(listOf("ready true", "lost"), heard)
        assertTrue(l.isReady)
    }
}
