package dev.roundgauge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Small pictures, as SVG paths in a square of 24. line: drawn with a pen, else filled */
enum class Icon(val path: String, val line: Boolean = true) {
    MENU("M4 7H20 M4 12H20 M4 17H20"),
    CLOSE("M6 6L18 18 M18 6L6 18"),
    BACK("M15 5L8 12L15 19"),
    NEXT("M9 5L16 12L9 19"),
    UP("M12 19V5 M6 11L12 5L18 11"),
    MORE("M6 15L12 9L18 15"),
    LESS("M6 9L12 15L18 9"),
    PLUS("M12 5V19 M5 12H19"),
    MINUS("M5 12H19"),
    CHECK("M5 13L10 18L19 7"),
    SEARCH("M10.5 4A6.5 6.5 0 1 0 10.5 17A6.5 6.5 0 1 0 10.5 4 M15.5 15.5L20 20"),
    CENTER("M12 5A7 7 0 1 0 12 19A7 7 0 1 0 12 5 M12 1.5V5 M12 19V22.5 M1.5 12H5 M19 12H22.5 M12 11A1 1 0 1 0 12 13A1 1 0 1 0 12 11"),
    NORTH("M7 20V4L17 20V4"),
    STAR("M12 3.5L14.7 9.2L20.8 10L16.3 14.3L17.5 20.5L12 17.5L6.5 20.5L7.7 14.3L3.2 10L9.3 9.2Z"),
    SAVED("M12 3.5L14.7 9.2L20.8 10L16.3 14.3L17.5 20.5L12 17.5L6.5 20.5L7.7 14.3L3.2 10L9.3 9.2Z", line = false),
    HOME("M4 11L12 4L20 11 M6 9.5V20H18V9.5"),
    CAR("M4 16V12L6 7H18L20 12V16Z M4 12H20 M6 16V18.5 M18 16V18.5"),
    CLOCK("M12 4A8 8 0 1 0 12 20A8 8 0 1 0 12 4 M12 8V12L15 14"),
    PIN("M12 21C8 15.5 5.5 12.5 5.5 9.5A6.5 6.5 0 1 1 18.5 9.5C18.5 12.5 16 15.5 12 21Z M12 7.5A2 2 0 1 0 12 11.5A2 2 0 1 0 12 7.5"),
    WORLD("M12 4A8 8 0 1 0 12 20A8 8 0 1 0 12 4 M4 12H20 M12 4C8.5 8 8.5 16 12 20C15.5 16 15.5 8 12 4"),
    PASTE("M8 5H6V20H18V5H16 M9 3.5H15V7H9Z"),
    PLAY("M8 5L19 12L8 19Z", line = false),
    PAUSE("M7 5H10.5V19H7Z M13.5 5H17V19H13.5Z", line = false),
}

/** What it says to a screen reader belongs to the button around it */
@Composable
fun Icon(icon: Icon, color: Color, size: Dp = 24.dp, modifier: Modifier = Modifier) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier.size(size)) {
        val k = this.size.width / 24
        withTransform({ scale(k, k, Offset.Zero) }) { drawPath(path, color, style = if (icon.line) Stroke(2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round) else Fill) }
    }
}
