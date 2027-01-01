package dev.roundgauge.map

import android.annotation.SuppressLint
import android.graphics.Paint
import android.location.GnssCapabilities
import android.location.GnssStatus
import android.location.LocationManager
import android.location.OnNmeaMessageListener
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.roundgauge.fixed
import dev.roundgauge.nav.Gnss
import dev.roundgauge.ui.Colors
import dev.roundgauge.ui.Group
import dev.roundgauge.ui.Line
import dev.roundgauge.ui.Words
import dev.roundgauge.ui.colors
import dev.roundgauge.ui.seconds
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** For the page "GPS": the satellites and the receiver, which only Android tells about. listens: the screen can be seen; the receiver tells about 50 signals a second */
@SuppressLint("MissingPermission") // see allowed
@Composable
fun Satellites(miles: Boolean, listens: Boolean, allowed: Boolean, firstFix: Long?) {
    val context = LocalContext.current
    val gps = remember { context.getSystemService(LocationManager::class.java) }
    val nmea = remember { Gnss.Nmea() }
    val bands = remember { mutableStateMapOf<Gnss.System, Set<String>>() } // those that the receiver names, and those that it has heard
    var signals by remember { mutableStateOf(listOf<Gnss.Signal>()) }
    fun band(s: Gnss.System, mhz: Double?) = s.band(mhz).let { if (it.isNotEmpty() && it !in bands[s].orEmpty()) bands[s] = bands[s].orEmpty() + it }

    DisposableEffect(listens && allowed) {
        if (!listens || !allowed || !gps.hasProvider(LocationManager.GPS_PROVIDER)) return@DisposableEffect onDispose {}
        val status = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(s: GnssStatus) {
                signals = List(s.satelliteCount) { i ->
                    Gnss.Signal(
                        Gnss.System.of(s.getConstellationType(i)), s.getSvid(i), s.getCn0DbHz(i).toDouble(), s.getElevationDegrees(i).toDouble(), s.getAzimuthDegrees(i).toDouble(),
                        if (s.hasCarrierFrequencyHz(i)) s.getCarrierFrequencyHz(i) / 1e6 else null, s.hasAlmanacData(i), s.hasEphemerisData(i), s.usedInFix(i),
                    )
                }.sortedWith(compareBy<Gnss.Signal> { it.id }.thenByDescending { it.mhz ?: 0.0 })
                for (g in signals) if (g.strength > 0) band(g.system, g.mhz)
            }
            override fun onStopped() { signals = emptyList() }
        }
        val lines = OnNmeaMessageListener { line, _ -> nmea.read(line) }
        if (Build.VERSION.SDK_INT >= 34) for (t in gps.gnssCapabilities.gnssSignalTypes) band(Gnss.System.of(t.constellationType), t.carrierFrequencyHz / 1e6)
        gps.registerGnssStatusCallback(context.mainExecutor, status)
        gps.addNmeaListener(context.mainExecutor, lines)
        onDispose {
            gps.unregisterGnssStatusCallback(status)
            gps.removeNmeaListener(lines)
        }
    }

    seconds()
    fun names(which: (Gnss.Signal) -> Boolean) = signals.filter(which).distinctBy { it.name }.size
    Words("${names { true }} satellites, ${names { it.strength > 0 }} heard, ${names { it.used }} used", 14, colors.soft, Modifier.padding(14.dp, 12.dp, 14.dp, 0.dp))
    Group(null) {
        Line("Position", if (nmea.quality > 0) nmea.kind else "Searching")
        if (Build.VERSION.SDK_INT < 34) Line("Height above the sea", nmea.seaLevel?.let { Gnss.meters(it, miles) } ?: NONE)
        Line("First position after", firstFix?.let { (it / 1000.0).fixed(1) + " s" } ?: NONE)
        Line("PDOP", nmea.pdop?.toString() ?: NONE)
        Line("HDOP, VDOP", if (nmea.hdop == null) NONE else "${nmea.hdop}, ${nmea.vdop ?: NONE}")
    }
    Group("Satellites", "A: the rough orbit is known (almanac). E: the exact orbit is known (ephemeris). U: used for the position. A satellite that sends on two bands has two lines.") {
        Sky(signals)
        Table(signals)
    }
    Group("Receiver") {
        val can = remember { gps.gnssCapabilities }
        Line("Model", gps.gnssHardwareModelName ?: NONE)
        Line("Year", gps.gnssYearOfHardware.takeIf { it > 0 }?.toString() ?: NONE)
        Line("Bands", Gnss.System.entries.filter { it in bands }.joinToString("\n") { "${it.title} ${bands[it].orEmpty().sorted().joinToString(" ")}" }.ifEmpty { NONE })
        Line("Gives apps", listOfNotNull(
            "raw measurements".takeIf { can.hasMeasurements() },
            "messages of the satellites".takeIf { can.hasNavigationMessages() },
            "data of the antenna".takeIf { can.hasAntennaInfo() },
            "carrier phase".takeIf { Build.VERSION.SDK_INT >= 34 && can.hasAccumulatedDeltaRange() == GnssCapabilities.CAPABILITY_SUPPORTED },
        ).joinToString("\n").ifEmpty { NONE })
    }
}

private const val NONE = "–"
private const val WEAK = 20 // dB-Hz
private const val GOOD = 30

/** The number stands beside the color */
private fun Colors.of(strength: Double) = when {
    strength <= 0 -> soft
    strength < WEAK -> if (theme.light) Color(0xFFC0302C) else Color(0xFFE0605C)
    strength < GOOD -> if (theme.light) Color(0xFFA86400) else Color(0xFFE0982B)
    else -> if (theme.light) Color(0xFF1B7A45) else Color(0xFF2FA866)
}

private fun Density.paint(size: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = (size * min(1.15f, fontScale)).dp.toPx()
    fontFeatureSettings = "tnum"
}

private fun DrawScope.word(text: String, x: Float, y: Float, paint: Paint, color: Color, align: Paint.Align) {
    paint.color = color.toArgb()
    paint.textAlign = align
    drawContext.canvas.nativeCanvas.drawText(text, x, y, paint)
}

/** The sky from below, as on a map: north is up, the horizon is the circle, and the middle is straight above */
@Composable
private fun Sky(signals: List<Gnss.Signal>) {
    val c = colors
    val density = LocalDensity.current
    val words = remember(density) { density.paint(11) }
    Canvas(Modifier.fillMaxWidth().height(300.dp).padding(8.dp).semantics { contentDescription = "The places of the satellites in the sky" }) {
        val r = min(size.width, size.height) / 2 - 20.dp.toPx()
        for (up in 0..<90 step 30) drawCircle(c.soft.copy(alpha = if (up == 0) 0.8f else 0.35f), r * (90 - up) / 90, style = Stroke(1.dp.toPx()))
        drawLine(c.soft.copy(alpha = 0.35f), center - Offset(r, 0f), center + Offset(r, 0f), 1.dp.toPx())
        drawLine(c.soft.copy(alpha = 0.35f), center - Offset(0f, r), center + Offset(0f, r), 1.dp.toPx())
        fun at(degrees: Double, far: Float) = center + Offset((sin(degrees * PI / 180) * far).toFloat(), (-cos(degrees * PI / 180) * far).toFloat())
        listOf("N", "E", "S", "W").forEachIndexed { i, s -> at(i * 90.0, r + 11.dp.toPx()).let { word(s, it.x, it.y + 4.dp.toPx(), words, c.ink, Paint.Align.CENTER) } }
        // One mark for a satellite: its strongest signal. The strong ones on top
        val used = signals.filter { it.used }.map { it.name }.toSet()
        for (s in signals.filter { it.placed }.groupBy { it.name }.map { (_, all) -> all.maxBy { it.strength } }.sortedBy { it.strength }) {
            val p = at(s.azimuth, (r * (90 - max(0.0, s.elevation)) / 90).toFloat())
            if (s.name in used) drawCircle(c.of(s.strength), 6.dp.toPx(), p, style = Fill) else drawCircle(c.of(s.strength), 5.dp.toPx(), p, style = Stroke(2.dp.toPx()))
            word(s.name, p.x, p.y + 17.dp.toPx(), words, if (s.strength > 0) c.ink else c.soft, Paint.Align.CENTER)
        }
    }
}

/** All signals, by system. One picture, because 60 lines of 6 texts would be slow to lay out */
@Composable
private fun Table(signals: List<Gnss.Signal>) {
    val c = colors
    val density = LocalDensity.current
    val words = remember(density) { density.paint(13) }
    val systems = Gnss.System.entries.mapNotNull { s -> signals.filter { it.system == s }.takeIf { it.isNotEmpty() }?.let { s to it } }
    Canvas(Modifier.fillMaxWidth().padding(14.dp, 6.dp).height((STEP * (1 + systems.size + signals.size)).dp)) {
        val step = STEP.dp.toPx()
        var y = 0f
        fun put(text: String, at: Double, color: Color, align: Paint.Align) = word(text, (at * size.width).toFloat(), y + step * 0.7f, words, color, align)
        fun letters(almanac: Boolean, ephemeris: Boolean, used: Boolean, color: Color) {
            if (almanac) put("A", 0.92, color, Paint.Align.CENTER)
            if (ephemeris) put("E", 0.95, color, Paint.Align.CENTER)
            if (used) put("U", 0.98, color, Paint.Align.CENTER)
        }
        put("Band", 0.16, c.half, Paint.Align.LEFT)
        put("Signal, dB-Hz", 0.62, c.half, Paint.Align.RIGHT)
        put("Elev.", 0.745, c.half, Paint.Align.RIGHT)
        put("Azim.", 0.88, c.half, Paint.Align.RIGHT)
        letters(almanac = true, ephemeris = true, used = true, c.half)
        y += step
        for ((system, all) in systems) {
            put(system.title, 0.0, c.ink, Paint.Align.LEFT)
            put("${all.filter { it.used }.distinctBy { it.name }.size} of ${all.distinctBy { it.name }.size} used", 1.0, c.half, Paint.Align.RIGHT)
            y += step
            for (s in all) {
                put(s.name, 0.0, c.ink, Paint.Align.LEFT)
                put(s.band, 0.16, c.half, Paint.Align.LEFT)
                val from = 0.29f * size.width
                val room = 0.21f * size.width
                val thick = 6.dp.toPx()
                drawRect(c.soft.copy(alpha = 0.25f), Offset(from, y + (step - thick) / 2), Size(room, thick))
                if (s.strength > 0) {
                    drawRect(c.of(s.strength), Offset(from, y + (step - thick) / 2), Size(room * min(1.0, s.strength / 50).toFloat(), thick))
                    put(s.strength.fixed(1), 0.62, c.ink, Paint.Align.RIGHT)
                }
                if (s.placed) {
                    put(s.elevation.fixed(0) + "°", 0.745, c.half, Paint.Align.RIGHT)
                    put(s.azimuth.fixed(0) + "°", 0.88, c.half, Paint.Align.RIGHT)
                }
                letters(s.almanac, s.ephemeris, s.used, c.half)
                y += step
            }
        }
    }
}

private const val STEP = 21
