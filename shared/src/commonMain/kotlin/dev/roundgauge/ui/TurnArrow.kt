package dev.roundgauge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** A part of an arrow, in a square of 64. The screen draws it with Compose. The arrow for the gauge needs plain numbers: Compose draws nothing before the
 * app has a screen, and iOS starts the app without one when the gauge appears */
private sealed interface Part { val alpha: Float }
private class Line(val points: List<Offset>, val width: Float, override val alpha: Float = 1f) : Part // round corners, straight ends
private class Solid(val points: List<Offset>, override val alpha: Float = 1f) : Part
private class Hole(val middle: Offset, val radius: Float) : Part { override val alpha = 0f }

private fun points(vararg xy: Float) = List(xy.size / 2) { Offset(xy[2 * it], xy[2 * it + 1]) }

private fun arc(x: Float, y: Float, radius: Float, from: Double, turn: Double) = List(33) {
    val a = (from + turn * it / 32) * PI / 180
    Offset(x + radius * cos(a).toFloat(), y + radius * sin(a).toFloat())
}

private fun head(x: Float, y: Float, degrees: Int): Solid {
    val r = degrees * PI / 180
    val c = cos(r).toFloat()
    val s = sin(r).toFloat()
    return Solid(points(-15f, 2f, 0f, -16f, 15f, 2f).map { Offset(x + it.x * c - it.y * s, y + it.x * s + it.y * c) })
}

private fun mirrored(parts: List<Part>) = parts.map { p ->
    fun flip(all: List<Offset>) = all.map { Offset(64 - it.x, it.y) }
    when (p) {
        is Line -> Line(flip(p.points), p.width, p.alpha)
        is Solid -> Solid(flip(p.points), p.alpha)
        is Hole -> Hole(Offset(64 - p.middle.x, p.middle.y), p.radius)
    }
}

/** Degrees to the right */
private fun angle(type: Int) = when (type) {
    9, 18, 20, 23, 37 -> 45
    16, 19, 21, 24, 38 -> -45
    10 -> 90
    15 -> -90
    11 -> 135
    14 -> -135
    12 -> 180
    13 -> -180
    else -> 0
}

private fun parts(type: Int): List<Part> {
    val turn = angle(type)
    return when {
        type in 4..6 -> listOf(Solid(arc(32f, 24f, 17f, 0.0, 360.0)), Solid(points(17f, 32f, 32f, 60f, 47f, 32f)), Hole(Offset(32f, 24f), 7f)) // the destination: a pin
        type == 26 || type == 27 -> listOf(Line(arc(32f, 28f, 16f, 90.0, -270.0), 9f), Line(points(32f, 44f, 32f, 62f), 9f), head(20f, 28f, -90)) // roundabout
        type in 18..21 -> { // an exit: the road goes on, thin, and the way out is thick
            val bend = List(9) { val t = it / 8f; Offset(15 * (1 - t) * (1 - t) + 32 * t * (1 - t) + 24 * t * t, 50 * (1 - t) * (1 - t) + 80 * t * (1 - t) + 33 * t * t) }
            val right = listOf(Line(points(15f, 62f, 15f, 3f), 8f, 0.44f), Line(points(15f, 62f) + bend + points(42f, 18f), 12f), Solid(points(61f, 3f, 54f, 34f, 31f, 7f)))
            if (turn < 0) mirrored(right) else right
        }
        abs(turn) == 180 -> {
            val left = listOf(Line(points(46f, 60f) + arc(32f, 24f, 14f, 0.0, -180.0) + points(18f, 40f), 9f), head(18f, 40f, 180))
            if (turn > 0) mirrored(left) else left
        }
        else -> {
            val r = turn * PI / 180
            val x = 32 - sin(r).toFloat() * 10
            val y = if (turn == 0) 34f else 32f
            val endX = x + sin(r).toFloat() * 20
            val endY = y - cos(r).toFloat() * 20
            listOf(Line(points(x, 60f, x, y, endX, endY), 9f), head(endX, endY, turn))
        }
    }
}

/** The arrow of the next turn. type: that of Valhalla, https://valhalla.github.io/valhalla/api/turn-by-turn/api-reference/ */
@Composable
fun TurnArrow(type: Int, size: Dp, color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(size)) {
    val k = this.size.width / 64
    withTransform({ scale(k, k, Offset.Zero) }) {
        drawIntoCanvas { it.saveLayer(Rect(0f, 0f, 64f, 64f), Paint()) } // for the hole
        for (p in parts(type)) when (p) {
            is Line -> drawPath(path(p.points), color.copy(alpha = p.alpha), style = Stroke(p.width, join = StrokeJoin.Round))
            is Solid -> drawPath(path(p.points).apply { close() }, color)
            is Hole -> drawCircle(color, p.radius, p.middle, blendMode = BlendMode.Clear)
        }
        drawIntoCanvas { it.restore() }
    }
}

private fun path(points: List<Offset>) = Path().apply {
    moveTo(points[0].x, points[0].y)
    points.drop(1).forEach { lineTo(it.x, it.y) }
}

private fun Line.covers(p: Offset): Boolean {
    for (i in 0 until points.size - 1) {
        val a = points[i]
        val d = points[i + 1] - a
        val t = ((p - a).x * d.x + (p - a).y * d.y) / d.getDistanceSquared()
        if (t < 0 && i == 0 || t > 1 && i == points.size - 2) continue // the ends are straight
        if ((p - a - d * t.coerceIn(0f, 1f)).getDistance() <= width / 2) return true
    }
    return false
}

private fun Solid.covers(p: Offset): Boolean {
    var inside = false
    var b = points.last()
    for (a in points) {
        if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
        b = a
    }
    return inside
}

/** The arrow for the gauge: 64 x 64 values of 4 bits, the left one of two in the low bits (MAP_ARROW in its main/map.h) */
fun arrowForGauge(type: Int): ByteArray {
    val parts = parts(type)
    val fine = 4 // looks per pixel, in both directions
    fun value(i: Int): Int {
        var sum = 0f
        for (k in 0 until fine * fine) {
            val p = Offset(i % 64 + (k % fine + 0.5f) / fine, i / 64 + (k / fine + 0.5f) / fine)
            var a = 0f
            for (part in parts) when (part) {
                is Line -> if (part.covers(p)) a = maxOf(a, part.alpha)
                is Solid -> if (part.covers(p)) a = 1f
                is Hole -> if ((p - part.middle).getDistance() <= part.radius) a = 0f
            }
            sum += a
        }
        return (sum * 15 / (fine * fine)).roundToInt()
    }
    return ByteArray(64 * 64 / 2) { (value(2 * it) or (value(2 * it + 1) shl 4)).toByte() }
}

private val WAYS = listOf(-1f to 0f, -0.71f to -0.71f, 0f to -1f, 0.71f to -0.71f, 1f to 0f)

/** The lanes before a turn, from the left. Those of the route are bright. The same arrows as draw_lanes() in main/face_map.c of the gauge */
@Composable
fun Lanes(lanes: ByteArray, height: Dp, color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(((lanes.size * 38 + 2) * height.value / 40).dp, height)) {
    val k = size.height / 40
    withTransform({ scale(k, k, Offset.Zero) }) {
        lanes.forEachIndexed { i, lane ->
            val dim = Paint().apply { alpha = if (lane.toInt() and 128 != 0) 1f else 0.4f }
            drawIntoCanvas { it.saveLayer(Rect(0f, 0f, lanes.size * 38f + 2, 40f), dim) } // the parts of a dim arrow overlap
            lane(i, lane.toInt() and 127, color)
            drawIntoCanvas { it.restore() }
        }
    }
}

private fun DrawScope.lane(i: Int, all: Int, color: Color) {
    fun line(x: Float, y: Float, toX: Float, toY: Float) = drawLine(color, Offset(x, y), Offset(toX, toY), 5f, StrokeCap.Round)
    fun head(x: Float, y: Float, dx: Float, dy: Float) =
        drawPath(path(points(x, y, x - dx * 10 - dy * 7, y - dy * 10 + dx * 7, x - dx * 10 + dy * 7, y - dy * 10 - dx * 7)).apply { close() }, color)

    val left = all and 3 != 0
    val right = all and 24 != 0
    val x = 20f + i * 38 + if (left == right) 0 else if (left) 4 else -4
    val y = 20f
    if (all == 32) {
        line(x + 6, y + 15, x + 6, y - 9)
        line(x + 6, y - 9, x - 6, y - 9)
        line(x - 6, y - 9, x - 6, y + 2)
        return head(x - 6, y + 11, 0f, 1f)
    }
    val ahead = all and 4 != 0
    val half = all and 10 != 0
    val bend = if (ahead && half) y + 10 else if (ahead || half || left && right) y + 4 else y - 4
    line(x, y + 15, x, if (ahead) y - 7 else bend)
    if (ahead) head(x, y - 16, 0f, -1f)
    WAYS.forEachIndexed { k, (dx, dy) ->
        if (k == 2 || all shr k and 1 == 0) return@forEachIndexed
        line(x, bend, x + dx * 8, bend + dy * 8)
        head(x + dx * 17, bend + dy * 17, dx, dy)
    }
}
