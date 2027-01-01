package dev.roundgauge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.roundgauge.Internet
import dev.roundgauge.LocalTime
import dev.roundgauge.map.Theme
import dev.roundgauge.nav.Directions
import dev.roundgauge.nav.Gnss
import dev.roundgauge.nav.Playback
import dev.roundgauge.nav.Route
import dev.roundgauge.now
import dev.roundgauge.ticks
import kotlin.math.roundToInt

/** Words with a dot between them */
fun dotted(vararg all: String?) = all.filter { !it.isNullOrEmpty() }.joinToString("  ·  ")

/** The next turn */
@Composable
fun Ui.TurnPanel(wide: Boolean) {
    val r = navigator.route ?: return
    navigator.beat // the route is the same one after each step
    val next = r.next
    val on = Color.White
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(colors.button).beside(16.dp).padding(16.dp, if (wide) 8.dp else 14.dp), Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TurnArrow(r.arrow, if (wide) 48.dp else 64.dp, on)
            Column(Modifier.padding(start = 14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(Route.distance(r.toStep, model.miles), if (wide) 26 else 32, on, bold = true, lines = 1)
                    if (!r.far && next.exit.isNotEmpty() && next.exit != "-")
                        Words("EXIT ${next.exit}", 18, Color.Black, Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFFFFC72C)).padding(10.dp, 4.dp), bold = true, lines = 1)
                }
                Words(r.instruction, if (wide) 16 else 18, on, lines = if (wide) 2 else 3)
            }
        }
        val lanes = navigator.lanes
        if (lanes.isNotEmpty()) Lanes(ByteArray(lanes.size) { lanes[it].toByte() }, 40.dp, on, Modifier.semanticsName("Lanes"))
        r.then?.let { Words("Then: ${it.shown}", 15, on, lines = 1) }
    }
}

private fun Modifier.semanticsName(name: String) = clearAndSetSemantics { contentDescription = name }

// Beside the panels

@Composable
fun Ui.Buttons(space: androidx.compose.ui.unit.Dp) = Column(verticalArrangement = Arrangement.spacedBy(space), horizontalAlignment = Alignment.CenterHorizontally) {
    if (navigator.goal != null) RoundButton(Icon.MENU, "Menu") { page = Page.MENU } // the search with its own one is away
    RoundButton(Icon.PLUS, "Closer") { map.zoomBy(0.5) }
    RoundButton(Icon.MINUS, "Farther") { map.zoomBy(-0.5) }
    RoundButton(Icon.NORTH, if (map.northUp) "North is up" else "The way ahead is up", on = map.northUp) { map.north(!map.northUp) }
    RoundButton(Icon.CENTER, "My location", on = map.follows) { map.center() }
}

/** Back to the car: large, for a short look */
@Composable
fun Ui.Center() {
    if (map.follows || navigator.preview || model.fix == null) return
    Row(
        Modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(colors.accent).clickable { map.center() }.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(Icon.CENTER, colors.onAccent)
        Words("Center", 17, colors.onAccent, bold = true)
    }
}

@Composable
private fun Sign(above: String, below: String, smallAbove: Boolean, back: Color, ink: Color, rim: Color, name: String) = Column(
    Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)).background(back).border(2.dp, rim, RoundedCornerShape(14.dp)).semanticsName(name), Arrangement.Center, Alignment.CenterHorizontally,
) {
    Words(above, if (smallAbove) 12 else 24, ink, bold = true, lines = 1)
    Words(below, if (smallAbove) 24 else 12, ink, bold = true, lines = 1)
}

/** The speed on black, and the limit of the road on white, as on its sign. The gauge has the same two signs in this order */
@Composable
fun Ui.Signs() {
    val f = model.fix ?: return
    val limit = navigator.limit
    if (!navigator.drives && f.speed <= 1 && limit == 0) return
    val miles = model.miles
    val fast = limit > 0 && f.speed * 3.6 > limit + 3
    val speed = (f.speed * if (miles) 2.236936 else 3.6).roundToInt()
    val unit = if (miles) "mph" else "km/h"
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Sign("$speed", unit, false, if (fast) RED else Color(0xFF10141C), Color.White, Color(0xFF9AA3B5), "$speed $unit")
        val shown = Directions.shown(limit, miles)
        if (limit > 0) Sign("LIMIT", "$shown", true, Color.White, Color.Black, Color.Black, "Speed limit $shown")
    }
}

/** How exact the position is */
@Composable
fun Ui.Exact() {
    if (model.shows) return
    val r = model.reading
    val text = Gnss.shortly(r?.gps?.accuracy ?: 0.0, seconds() - (r?.at ?: -1_000_000), model.miles)
    if (text.isEmpty()) return
    Box(Modifier.height(26.dp).clip(RoundedCornerShape(13.dp)).background(colors.panel).padding(horizontal = 10.dp), Alignment.Center) { Words(text, 13, bold = true, lines = 1) }
}

// At the bottom: one thing at a time

@Composable
fun Ui.Bottom(modifier: Modifier) = Column(modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
    val online by Internet.map.collectAsState()
    if (map.missing && !online && rule == Internet.Rule.ASK && navigator.offer == null && map.chosen == null && navigator.goal == null)
        MainButton("Load the map from the internet") { Internet.map.value = true }
    val note = note()
    if (note.isNotEmpty()) Words(note, 16, colors.ink, Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.panel).beside(18.dp).padding(18.dp, 10.dp))
    val offer = navigator.offer
    val route = navigator.route
    val goal = navigator.goal
    val chosen = map.chosen
    val track = map.track
    when {
        offer != null -> Panel {
            Words(offer, 17, bold = true)
            Words("The route server of FOSSGIS can find the way. It learns the start and the goal, also after a wrong turn.", 15, colors.soft)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MainButton("Ask it for this trip", Modifier.weight(1f)) { navigator.askInternet(true) }
                PlainButton("No", Modifier.width(80.dp)) { navigator.askInternet(false) }
            }
        }
        route != null -> Trip(route)
        goal != null -> Panel {
            Words("Finding the way to ${goal.name}", 17, lines = 2)
            PlainButton("Cancel") { navigator.end() }
        }
        chosen != null -> Panel {
            val far = model.fix?.let { Route.distance(Route.meters(it.point, chosen.point), model.miles) }
            Row {
                Column(Modifier.weight(1f)) {
                    Words(chosen.name, 21, bold = true, lines = 2)
                    Words(dotted(far, chosen.detail), 15, colors.soft)
                }
                val saved by model.finder.saved.collectAsState()
                if (!homing) {
                    if (saved.isNotEmpty() && model.finder.isSaved(chosen)) IconButton(Icon.SAVED, "Remove from the saved places", colors.accent) { model.finder.save(chosen, null) }
                    else IconButton(Icon.STAR, "Save this place") { naming = chosen }
                    IconButton(Icon.HOME, if (model.home == null) "Set as home" else "Move my home here") {
                        if (model.home == null) setHome(chosen) else asks = Ui.Question("Move your home here?", chosen.name, "Move it", red = false) { setHome(chosen) }
                    }
                }
                IconButton(Icon.CLOSE, "Close") { map.choose(null); homing = false }
            }
            if (homing) MainButton("Set as home") { setHome(chosen) } else MainButton("Directions") { go(chosen) }
        }
        model.replay != null -> Replay(model.replay!!)
        track != null -> Panel {
            Row {
                Column(Modifier.weight(1f)) {
                    Words(track.name.ifEmpty { "Shared route" }, 21, bold = true, lines = 2)
                    Words(dotted(Route.distance(track.meters, model.miles), if (track.seconds > 0) Route.time(track.seconds) else ""), 15, colors.soft)
                }
                IconButton(Icon.CLOSE, "Close") { map.show(null) }
            }
        }
    }
}

/** What the driver should know now, or "" */
@Composable
private fun Ui.note(): String {
    seconds()
    val startsIn = model.show?.startsIn ?: 0
    return when {
        model.demo && startsIn > 0 -> "The demo starts in $startsIn"
        navigator.problem.isNotEmpty() -> navigator.problem
        model.permission != null -> model.permission!!
        model.fix == null -> "Waiting for the position"
        navigator.route != null && !model.sure -> "Waiting for GPS: the position is not exact"
        navigator.route != null || map.online -> ""
        model.files.maps.isEmpty() -> "There is no map on the ${screen.device} yet: see Offline maps in the menu"
        map.missing && map.follows -> "The ${screen.device} has no map of this area"
        !model.sure -> "Waiting for GPS: the position is not exact"
        else -> ""
    }
}

@Composable
private fun Ui.Trip(r: Route) = Panel {
    navigator.beat
    val miles = model.miles
    val preview = navigator.preview
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Words(dotted(Route.time(r.secondsToGo), Route.distance(r.left, miles)), 20, bold = true, lines = 1)
            Words(dotted("Arrival ${LocalTime.at(now() + (r.secondsToGo * 1000).toLong()).clock(miles)}", if (r.tolls) "Tolls" else ""), 15, colors.soft, lines = 1)
        }
        if (navigator.finding) Words("New route", 13, colors.soft)
        if (!preview) Chip(if (more) "Less" else "More", name = "Other routes and options") { more = !more }
        if (preview) Chip("Cancel") { navigator.end() } else Chip("End", ground = RED, ink = Color.White) { if (model.show != null) model.stopShow(); navigator.end() }
    }
    if (preview || more) Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        val options = navigator.options
        if (options.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            val ways = navigator.colors(model.theme)
            options.forEachIndexed { i, o -> Option(o, o === r, ways[i]) }
        }
        navigator.stops.forEachIndexed { i, s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icon.PIN, colors.soft, 20.dp)
                Words(s.name, 16, colors.ink, Modifier.weight(1f).padding(start = 8.dp), lines = 1)
                if (i > 0) IconButton(Icon.UP, "Sooner") { navigator.raise(s) }
                IconButton(Icon.CLOSE, "Remove the stop ${s.name}") { navigator.remove(s) }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            Chip("Add a stop") { adding = true; words = ""; focus.requestFocus() }
            Chip("Voice", on = !navigator.mute) { navigator.mute(!navigator.mute) }
            Chip("No tolls", on = navigator.noTolls) { navigator.avoid(tolls = !navigator.noTolls) }
            Chip("No highways", on = navigator.noHighways) { navigator.avoid(highways = !navigator.noHighways) }
        }
    }
    if (preview) MainButton("Start") { navigator.begin(); map.center() }
}

@Composable
private fun Ui.Option(r: Route, now: Boolean, way: String) {
    val back = color(way)
    val ink = if (now) Color(Theme.on(Theme.color(way))) else colors.ink
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.clip(shape).background(if (now) back else colors.chip).border(3.dp, back, shape).clickable { navigator.take(r) }.padding(14.dp, 8.dp)) {
        Words(dotted(Route.time(r.seconds), Route.distance(r.length, model.miles), if (r.tolls) "Tolls" else ""), 15, ink, bold = true, lines = 1)
        Words(if (r.via.isEmpty()) " " else "via ${r.via}", 13, ink, lines = 1)
    }
}

/** The replay of a drive, with the controls of a video player */
@Composable
private fun Ui.Replay(p: Playback) = Panel {
    model.fix // a new place, a new time
    val now = ticks()
    val at = p.at(now)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Words("Replay  ·  ${Playback.clock(at)} of ${Playback.clock(p.seconds)}", 15, colors.ink, Modifier.weight(1f), lines = 1)
        IconButton(if (p.runs(now)) Icon.PAUSE else Icon.PLAY, if (p.runs(now)) "Pause" else "Play") { model.control { toggle(it) } }
        Chip("${p.pace}x", name = "Speed of the replay, ${p.pace} times") { model.control { faster(it) } }
        IconButton(Icon.CLOSE, "Stop") { model.stopShow() }
    }
    Slider((at / maxOf(1.0, p.seconds)).toFloat(), "Place in the drive") { to -> map.center(); model.control { seek(to * seconds, it) } }
}
