package dev.roundgauge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.roundgauge.map.Theme

/** The colors of the panels */
class Colors(val theme: Theme) {
    val panel = Color(theme.panel)
    val ink = Color(theme.ink)
    val soft = Color(theme.soft)
    val accent = Color(theme.accent)
    val onAccent = Color(theme.onAccent)
    val chip = Color(theme.chip)
    val button = Brush.horizontalGradient(listOf(Color(theme.from), Color(theme.to)))
    val half = Color(Theme.between(theme.soft, theme.ink)) // soft is made for the panel, and too pale on a chip of a light theme
}

val LocalColors = compositionLocalOf { Colors(Theme.ALL[0]) }
val colors @Composable get() = LocalColors.current
val RED = Color(0xFFD32F3A)

fun color(hash: String) = Color(Theme.color(hash))

@Composable
fun Words(text: String, size: Int = 16, color: Color = colors.ink, modifier: Modifier = Modifier, bold: Boolean = false, lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Unspecified) =
    BasicText(text, modifier, TextStyle(color, size.sp, if (bold) FontWeight.Bold else FontWeight.Normal, textAlign = align), overflow = TextOverflow.Ellipsis, maxLines = lines)

/** A finger on it does not move the map under it */
@Composable
fun Panel(modifier: Modifier = Modifier, space: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(colors.panel).pointerInput(Unit) {}.beside(16.dp).padding(16.dp, 12.dp), Arrangement.spacedBy(space), content = content)

private fun Modifier.button(name: String?, on: Boolean?, enabled: Boolean, action: () -> Unit) = this
    .alpha(if (enabled) 1f else 0.5f)
    .clickable(enabled = enabled, role = Role.Button, onClick = action)
    .semantics {
        if (name != null) contentDescription = name
        if (on != null) stateDescription = if (on) "on" else "off"
    }

/** Round, on the map. name: for a screen reader */
@Composable
fun RoundButton(icon: Icon, name: String, size: Dp = 48.dp, on: Boolean = false, action: () -> Unit) =
    Box(Modifier.size(size).clip(CircleShape).background(if (on) colors.accent else colors.panel).button(name, null, true, action), Alignment.Center) {
        Icon(icon, if (on) colors.onAccent else colors.ink)
    }

/** In a panel, without a ground of its own */
@Composable
fun IconButton(icon: Icon, name: String, color: Color = colors.ink, size: Dp = 40.dp, action: () -> Unit) =
    Box(Modifier.size(size).clip(CircleShape).button(name, null, true, action), Alignment.Center) { Icon(icon, color, 20.dp) }

@Composable
fun Chip(text: String, modifier: Modifier = Modifier, on: Boolean? = null, ground: Color = if (on == true) colors.accent else colors.chip, ink: Color = if (on == true) colors.onAccent else colors.ink, name: String? = null, action: () -> Unit) =
    Row(modifier.height(38.dp).clip(RoundedCornerShape(19.dp)).background(ground).button(name, on, true, action).padding(horizontal = 14.dp), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        if (on == true) Icon(Icon.CHECK, ink, 14.dp)
        Words(text, 14, ink, lines = 1)
    }

/** The main one of a panel */
@Composable
fun MainButton(text: String, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, action: () -> Unit) =
    Box(modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(colors.button).button(null, null, enabled, action).padding(horizontal = 12.dp), Alignment.Center) {
        Words(text, 16, Color.White, bold = true, lines = 1)
    }

@Composable
fun PlainButton(text: String, modifier: Modifier = Modifier.fillMaxWidth(), color: Color = colors.ink, action: () -> Unit) =
    Box(modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(colors.chip).button(null, null, true, action).padding(horizontal = 12.dp), Alignment.Center) { Words(text, 16, color, bold = true, lines = 1) }

/** One of a few */
@Composable
fun <T> Choice(all: List<Pair<String, T>>, now: T, take: (T) -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
    for ((name, value) in all) Chip(name, Modifier.weight(1f), on = value == now) { take(value) }
}

/** A field on a ground of its own, in a question */
@Composable
fun Entry(text: String, change: (String) -> Unit, hint: String) =
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.chip).padding(14.dp)) { Field(text, change, hint, Modifier.fillMaxWidth()) }

/** A field for one line of text */
@Suppress("DEPRECATION") // the newer field keeps its text itself, but here the search owns it
@Composable
fun Field(text: String, change: (String) -> Unit, hint: String, modifier: Modifier = Modifier, options: KeyboardOptions = KeyboardOptions.Default, done: () -> Unit = {}) =
    BasicTextField(
        text, change, modifier.semantics { contentDescription = hint }, singleLine = true, textStyle = TextStyle(colors.ink, 17.sp), cursorBrush = SolidColor(colors.accent),
        keyboardOptions = options, keyboardActions = KeyboardActions { done() },
        decorationBox = { field -> Box(contentAlignment = Alignment.CenterStart) { if (text.isEmpty()) Words(hint, 17, colors.soft, lines = 1); field() } },
    )

/** Where a drive is, or anything else from 0 to 1. The finger may take it */
@Composable
fun Slider(at: Float, name: String, change: (Float) -> Unit) {
    val take by rememberUpdatedState(change)
    var dragged by remember { mutableStateOf<Float?>(null) }
    val accent = colors.accent
    val soft = colors.soft
    Box(
        Modifier.fillMaxWidth().height(36.dp)
            .semantics {
                contentDescription = name
                progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f)
                setProgress { take(it); true }
            }
            .pointerInput(Unit) {
                val rim = 10.dp.toPx()
                fun part(x: Float) = ((x - rim) / (size.width - 2 * rim)).coerceIn(0f, 1f)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    dragged = part(down.position.x).also { take(it) }
                    horizontalDrag(down.id) { it.consume(); dragged = part(it.position.x).also { p -> take(p) } }
                    dragged = null
                }
            }
            .drawBehind {
                val rim = 10.dp.toPx()
                val x = rim + (size.width - 2 * rim) * (dragged ?: at)
                drawLine(soft.copy(alpha = 0.4f), Offset(rim, center.y), Offset(size.width - rim, center.y), 4.dp.toPx(), StrokeCap.Round)
                drawLine(accent, Offset(rim, center.y), Offset(x, center.y), 4.dp.toPx(), StrokeCap.Round)
                drawCircle(accent, rim, Offset(x, center.y))
            },
    )
}

// The menu: groups of lines

@Composable
fun Group(name: String?, note: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth()) {
    if (name != null) Words(name, 13, colors.soft, Modifier.padding(start = 14.dp, top = 12.dp, bottom = 4.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.chip), content = content)
    if (note != null) Words(note, 13, colors.soft, Modifier.padding(14.dp, 6.dp, 14.dp, 4.dp))
}

/** opens: another page. Without an action it only tells something */
@Composable
fun Line(name: String, value: String = "", opens: Boolean = false, color: Color = colors.ink, action: (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().heightIn(min = 46.dp).then(if (action != null) Modifier.clickable(role = Role.Button, onClick = action) else Modifier).padding(14.dp, 6.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Words(name, 16, color, if (value.isEmpty()) Modifier.weight(1f) else Modifier)
    if (value.isNotEmpty()) Words(value, 15, colors.half, Modifier.weight(1f), align = TextAlign.End)
    if (opens) Icon(Icon.NEXT, colors.half, 14.dp)
}

@Composable
fun Switch(name: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable(role = Role.Switch) { change(!on) }.semantics { stateDescription = if (on) "on" else "off" }.padding(14.dp, 6.dp),
    Arrangement.SpaceBetween, Alignment.CenterVertically,
) {
    Words(name, 16, colors.ink, Modifier.weight(1f).padding(end = 12.dp))
    val accent = colors.accent
    val dot = if (on) colors.onAccent else colors.panel
    val off = colors.soft
    Box(Modifier.size(46.dp, 28.dp).clip(CircleShape).background(if (on) accent else off.copy(alpha = 0.5f)).drawBehind {
        drawCircle(dot.copy(alpha = 1f), 11.dp.toPx(), Offset(if (on) size.width - 14.dp.toPx() else 14.dp.toPx(), center.y))
    })
}

/** A question before something is lost, or for a word. It lies over all */
@Composable
fun Ask(title: String, text: String = "", yes: String, no: String = "Cancel", red: Boolean = false, close: () -> Unit, content: @Composable () -> Unit = {}, act: () -> Unit) =
    Box(Modifier.fillMaxSize().background(Color(0x99000000)).pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); close() } }.safeDrawingPadding().imePadding().padding(24.dp), Alignment.Center) {
        Column(
            Modifier.widthIn(max = 400.dp).clip(RoundedCornerShape(24.dp)).background(colors.panel.copy(alpha = 1f)).border(1.dp, colors.chip, RoundedCornerShape(24.dp))
                .pointerInput(Unit) { awaitEachGesture { awaitFirstDown() } }.padding(20.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Words(title, 19, bold = true)
            if (text.isNotEmpty()) Words(text, 15, colors.soft)
            content()
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                PlainButton(no, Modifier.weight(1f), action = close)
                if (red) PlainButton(yes, Modifier.weight(1f), RED) { close(); act() } else MainButton(yes, Modifier.weight(1f)) { close(); act() }
            }
        }
    }
