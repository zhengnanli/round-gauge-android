package dev.roundgauge.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.roundgauge.map.Picture
import dev.roundgauge.map.Theme
import dev.roundgauge.map.TileEncoder
import dev.roundgauge.resources.Res
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.ceil
import org.jetbrains.compose.resources.decodeToImageBitmap

/** The pictures on the map. Only while the app has a screen: Compose draws them */
class Marks(private val screen: Density, private val words: TextMeasurer) {
    private var signs: Map<String, Picture>? = null
    private lateinit var mustang: ImageBitmap

    suspend fun signs(): Map<String, Picture> = signs ?: run {
        mustang = Res.readBytes("files/mustang.png").decodeToImageBitmap()
        (TileEncoder.BLIPS + "home").associateWith { name -> picture(72f, 72f) { image(Res.readBytes("files/blips/$name.png").decodeToImageBitmap()) } }.also { signs = it } // the real size is in the style
    }

    /** The arrow of the gauge, or the car that the driver chose */
    fun car(mustang: Boolean) = if (mustang) picture(MUSTANG, MUSTANG) { image(this@Marks.mustang) } else picture(ARROW, ARROW) { arrow() }

    fun goal(theme: Theme) = picture(48f, 48f) {
        scale(size.width / 64, Offset.Zero) {
            val down = (acos(18.0 / 36) * 180 / PI).toFloat()
            // One line: around the circle, then along its two tangents to the tip
            val p = Path().apply {
                arcTo(Rect(14f, 6f, 50f, 42f), 90 + down, 360 - 2 * down, true)
                lineTo(32f, 60f)
                close()
            }
            val rim = if (theme.light) Color.White else Color(0xFF12052A) // the route is dark on a light map
            drawPath(p, rim, style = Stroke(5f, join = StrokeJoin.Round))
            drawPath(p, color(theme.route))
            drawCircle(rim, 7f, Offset(32f, 24f))
        }
    }

    /** A sign with a point below */
    fun time(text: String, back: String, theme: Theme): Picture {
        val t = words.measure(text, TextStyle(Color(Theme.on(Theme.color(back))), 15.sp, FontWeight.Bold), density = screen)
        val w = t.size.width / screen.density + 20
        return picture(w + 4, 41f) {
            val dp = screen.density
            val x = size.width / 2
            val box = Path().apply { addRoundRect(RoundRect(Rect(2 * dp, 2 * dp, size.width - 2 * dp, 32 * dp), CornerRadius(10 * dp))) }
            val tip = Path().apply {
                moveTo(x - 7 * dp, 31 * dp)
                lineTo(x, 39 * dp)
                lineTo(x + 7 * dp, 31 * dp)
                close()
            }
            val all = Path.combine(PathOperation.Union, box, tip)
            drawPath(all, color(theme.halo), style = Stroke(4 * dp, join = StrokeJoin.Round))
            drawPath(all, color(back))
            drawText(t, topLeft = Offset(x - t.size.width / 2f, 17 * dp - t.size.height / 2f))
        }
    }

    private fun DrawScope.image(b: ImageBitmap) = drawImage(b, dstSize = IntSize(size.width.toInt(), size.height.toInt()))

    private inline fun picture(width: Float, height: Float, draw: DrawScope.() -> Unit): Picture {
        val w = ceil(width * screen.density).toInt()
        val h = ceil(height * screen.density).toInt()
        val b = ImageBitmap(w, h)
        CanvasDrawScope().draw(screen, LayoutDirection.Ltr, Canvas(b), Size(w.toFloat(), h.toFloat())) { draw() }
        return Picture(w, h, IntArray(w * h).also { b.readPixels(it) }, screen.density)
    }

    companion object {
        const val ARROW = 42f // dp
        const val MUSTANG = 60f

        fun DrawScope.arrow() = scale(size.width / 64, Offset.Zero) {
            val p = Path().apply {
                moveTo(32f, 6f)
                for ((x, y) in listOf(52f to 54f, 32f to 43f, 12f to 54f)) lineTo(x, y)
                close()
            }
            drawPath(p, Color(0xFFFF7A3D), style = Stroke(9f, join = StrokeJoin.Round))
            drawPath(p, Color(0xFFFFF4C8))
        }
    }
}
