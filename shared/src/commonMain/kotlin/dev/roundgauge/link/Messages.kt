package dev.roundgauge.link

import dev.roundgauge.decomposed
import dev.roundgauge.fixed
import dev.roundgauge.now
import dev.roundgauge.offsetMinutes
import dev.roundgauge.nav.Point
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToLong
import kotlin.math.tan
import kotlin.time.Instant
import okio.Buffer

/** The messages to the gauge: map_message_t in its main/map.h. Numbers are little endian. */
enum class Message {
    POSITION, TILE, TURN, ARROW, ROAD, ASK, CLOCK, HOME, ROUTE, COLORS, DATE, LIMIT, LANES, NOTE, ZOOM, UNITS, DEMO, CAR, PAIR, UNPAIR;

    val type = ordinal + 1
}

/** The answer of the gauge to Message.PAIR: pair_answer_t in its main/pairing.h. An older gauge says yes to all. */
enum class PairAnswer {
    YES,
    WAIT, // the gauge asks the driver
    CLOSED, // it has another phone, and its page "Phones" is not open
    NO;

    companion object {
        /** code: the attribute error of the write, 0: there was none */
        fun of(code: Int) = when (code) { 0 -> YES; 0x9A -> WAIT; 0x9C -> CLOSED; else -> NO }
    }
}

/** A text over the face of the gauge: note_t in its main/gauge.h */
enum class Note { ARRIVED, AREA, MUSIC, CALL }

/** The data of the messages. Those of TILE, ROUTE, COLORS and LANES come from the map and the route. */
object Encode {
    private const val WORLD = (1 shl 26).toDouble() // units around the earth: 4096 in a square of zoom 14
    private const val MOST_NAME = 23 // letters in the name of a phone

    private fun Buffer.place(lat: Double, lon: Double): Buffer {
        val s = lat * PI / 180
        writeIntLe(((lon + 180) / 360 * WORLD * 16).toInt())
        return writeIntLe(((1 - ln(tan(s) + 1 / cos(s)) / PI) / 2 * WORLD * 16).toInt())
    }

    private fun Buffer.text(s: String) = writeUtf8(s).writeByte(0)
    private fun hundredths(v: Double) = (v.toFloat() * 100).toInt() // a Float: 27.05 of a phone is 27.0499992 in a Double
    private fun one(yes: Boolean) = byteArrayOf(if (yes) 1 else 0)

    /** speed: m/s. pace: of a demo or a replay, how many times faster than the clock it runs, 0: paused. The gauge does not remember such a place */
    fun position(lat: Double, lon: Double, bearing: Double, speed: Double, pace: Int? = null): ByteArray {
        val metersPerUnit = cos(lat * PI / 180) * 40075016.7 / WORLD
        val all = Buffer().place(lat, lon).writeShortLe(hundredths(bearing)).writeShortLe(hundredths(speed.coerceIn(0.0, 600.0))).writeShortLe((metersPerUnit * 10000).toInt())
        if (pace != null) all.writeByte(pace)
        return all.readByteArray()
    }

    /** null: no home */
    fun home(at: Point?): ByteArray = if (at == null) ByteArray(0) else Buffer().place(at.lat, at.lon).readByteArray()

    /** Of the clock on the phone, like 2027-01-15T08:00:01Z. at: milliseconds since 1970 */
    private fun local(at: Long) = Instant.fromEpochSeconds(at.floorDiv(1000L) + offsetMinutes(at) * 60L).toString()

    fun clock(at: Long = now()) = local(at).let { byteArrayOf(it.substring(11, 13).toByte(), it.substring(14, 16).toByte(), it.substring(17, 19).toByte()) }
    fun date(at: Long = now()) = local(at).let { byteArrayOf((it.substring(0, 4).toInt() - 2000).toByte(), it.substring(5, 7).toByte(), it.substring(8, 10).toByte()) }
    fun units(miles: Boolean) = one(miles)
    fun car(mustang: Boolean) = one(mustang) // map_car_t
    fun demo(on: Boolean) = one(on)

    /** km/h, 0: not known */
    fun limit(kmh: Int) = byteArrayOf(kmh.coerceIn(0, 255).toByte())

    /** Millimeters per pixel */
    fun zoom(scale: Int): ByteArray = Buffer().writeShortLe(scale).readByteArray()

    /** An empty title ends the note. Null: the gauge does not have the letters of this title */
    fun note(kind: Note, title: String, detail: String): ByteArray? {
        val plain = ascii(title)
        if (plain.isEmpty() && title.isNotEmpty()) return null
        return Buffer().writeByte(kind.ordinal + 1).text(plain.take(60)).text(ascii(detail).take(80)).readByteArray()
    }

    /** The name of the road under the car */
    fun road(name: String) = ascii(name).encodeToByteArray()

    /** The gauge has no other letters: \u00e9 becomes e, and the rest a space */
    fun ascii(s: String) = decomposed(s, compatible = true).filter { it !in '\u0300'..'\u036F' }.map { if (it in ' '..'~') it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * The next turn, and the time and distance to the goal. Without a route the message is empty.
     * meters, distance: to the turn. time, left: to the goal. arrival: milliseconds since 1970. exit: its number, "-" for an exit without one, "" for none.
     */
    fun turn(meters: Double, distance: String, street: String, time: String, left: String, arrival: Long, exit: String): ByteArray =
        Buffer().writeShortLe(meters.roundToLong().coerceIn(0, 65535).toInt()).text(distance).text(ascii(street))
            .text("$time  $left  " + local(arrival).substring(11, 16).removePrefix("0")).text(ascii(exit)).readByteArray()

    /** 64 x 64 values of 4 bits, the left one of two in the low bits. argb: the pixels of a white arrow on nothing */
    fun arrow(argb: IntArray): ByteArray {
        val out = ByteArray(argb.size / 2)
        argb.forEachIndexed { i, p ->
            val white = (p ushr 24) * (p shr 16 and 255) / 255 shr 4
            out[i / 2] = (out[i / 2].toInt() or (white shl 4 * (i % 2))).toByte()
        }
        return out
    }

    /** known: the gauge has paired this phone before. Else it asks the driver. key: 16 bytes. The gauge takes this message only in one packet, of room bytes. */
    fun pair(known: Boolean, key: ByteArray, name: String, room: Int): ByteArray =
        Buffer().writeByte(if (known) 0 else 1).write(key).text(ascii(name).take((room - 19).coerceIn(0, MOST_NAME))).readByteArray()
}

/** What the gauge says: phone_link_send() in its main/phone_link.h */
sealed interface FromGauge {
    data class Car(val car: CarData) : FromGauge
    data object WantsGas : FromGauge
    data class Units(val miles: Boolean) : FromGauge
    data class Theme(val name: String) : FromGauge
    /** part: of its route, 0 to 1. speed: m/s. startsIn: seconds */
    data class Demo(val part: Double, val speed: Double, val startsIn: Int, val theme: String) : FromGauge
    data object DemoEnded : FromGauge
    /** false: not any more, or the driver said no */
    data class Paired(val yes: Boolean) : FromGauge

    companion object {
        /** Null: something that this app does not know */
        fun read(d: ByteArray): FromGauge? {
            fun two(i: Int) = d[i].toInt() and 255 or (d[i + 1].toInt() and 255 shl 8)
            return when (d.firstOrNull()?.toInt()) {
                1 -> if (d.size == 2 + 2 * CarData.COUNT) Car(CarData.read(List(CarData.COUNT) { two(2 + 2 * it).toShort() })) else null
                2 -> if (d.size == 1) WantsGas else null
                3 -> if (d.size == 2) Units(d[1].toInt() != 0) else null
                4 -> if (d.size > 1) Theme(d.decodeToString(1)) else null
                5 -> if (d.size == 2) DemoEnded else if (d.size >= 7) Demo(two(2) / 65535.0, two(4) / 100.0, d[6].toInt() and 255, d.decodeToString(7)) else null
                6 -> if (d.size == 2) Paired(d[1].toInt() != 0) else null
                else -> null
            }
        }
    }
}

/** The readings of the car: channel_t in main/gauge.h of the gauge, then the G forces. null: missing */
data class CarData(val values: List<Double?>) {
    val isEmpty get() = values.take(FORCES).all { it == null }

    data class Row(val name: String, val value: String)

    /** For the screen; readings that are missing are left out */
    fun rows(miles: Boolean): List<Row> {
        fun row(name: String, i: Int, text: (Double) -> String) = values[i]?.let { Row(name, text(it)) }
        fun heat(name: String, i: Int) = row(name, i) { if (miles) (it * 1.8 + 32).fixed(0) + " \u00b0F" else it.fixed(0) + " \u00b0C" }
        fun pressure(name: String, i: Int) = row(name, i) { if (miles) (it * 0.1450377).fixed(1) + " psi" else it.fixed(0) + " kPa" }
        return listOfNotNull(
            row("Speed", 0) { if (miles) (it / 1.609344).fixed(0) + " mph" else it.fixed(0) + " km/h" },
            row("Engine speed", 1) { it.fixed(0) + " rpm" },
            pressure("Boost", 2),
            heat("Coolant", 3),
            heat("Transmission", 11),
            row("Battery", 4) { it.fixed(1) + " V" },
            row("Fuel", 6) { it.fixed(0) + " %" },
            pressure("Tire, front left", 12), pressure("Tire, front right", 13), pressure("Tire, rear left", 14), pressure("Tire, rear right", 15),
        )
    }

    companion object {
        const val COUNT = 18
        private const val FORCES = 16 // the first one

        internal fun read(all: List<Short>) = CarData(all.mapIndexed { i, v ->
            if (v == Short.MIN_VALUE) null else v / when (i) { 1 -> 1.0; 4 -> 100.0; in 0..<FORCES -> 10.0; else -> 1000.0 }
        })
    }
}
