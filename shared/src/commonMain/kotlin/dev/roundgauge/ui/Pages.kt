package dev.roundgauge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.roundgauge.COMMIT
import dev.roundgauge.Internet
import dev.roundgauge.LocalTime
import dev.roundgauge.link.GaugeLink
import dev.roundgauge.log
import dev.roundgauge.map.Area
import dev.roundgauge.map.MapFiles
import dev.roundgauge.map.PmTiles
import dev.roundgauge.map.Squares
import dev.roundgauge.map.Theme
import dev.roundgauge.nav.Drive
import dev.roundgauge.nav.Drives
import dev.roundgauge.nav.Point
import dev.roundgauge.nav.Route
import dev.roundgauge.now
import dev.roundgauge.ticks
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Path

/** The menu, or one of its pages, over the map */
@Composable
fun Ui.Pages(page: Page, modifier: Modifier) = Column(modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(colors.panel).beside(14.dp)) {
    if (page.up != null) Row(Modifier.padding(4.dp, 6.dp, 14.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(Icon.BACK, "Back", size = 44.dp) { this@Pages.page = page.up }
        Words(page.title, 20, bold = true)
    }
    key(page) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp, 4.dp, 14.dp, 14.dp), Arrangement.spacedBy(6.dp)) {
            when (page) {
                Page.MENU -> Menu()
                Page.PAIR -> Pair()
                Page.THEME -> Themes()
                Page.MAPS -> Maps()
                Page.STATES -> States()
                Page.INTERNET -> Privacy()
                Page.DRIVES -> DriveList()
                Page.GPS -> Gps()
                Page.CAR -> CarRows()
                Page.ABOUT -> About()
                Page.APP -> AboutApp()
            }
        }
    }
}

@Composable
private fun Say(text: String, size: Int = 13, ink: Color = colors.soft) = Words(text, size, ink, Modifier.padding(horizontal = 4.dp, vertical = 2.dp))

@Composable
private fun Ui.Menu() {
    val link = model.link
    val requests by Internet.requests.collectAsState()
    seconds()
    Group("Gauge") {
        Line("Connection", link.state)
        if (link.isReady && model.gaugeMap.state.isNotEmpty()) Line("Map", model.gaugeMap.state)
        if (link.isReady) {
            val runs = model.gaugeShowsDemo
            Line("Demo on the gauge", if (runs) "Stop" else "Start") { model.showOnGauge(!runs); page = null }
        }
        if (model.car != null) Line("Readings of the car", opens = true) { page = Page.CAR }
        if (link.isKnown) Line("Unpair the gauge", color = RED) {
            asks = Ui.Question(
                "Unpair the gauge?",
                if (link.isReady) "The gauge forgets this ${screen.device} too." else "The gauge is not connected and does not hear of it. To remove this ${screen.device} there too, open Settings, Phone on the gauge.",
                "Unpair",
            ) { link.unpair() }
        } else Line("Pair a gauge", opens = true) { page = Page.PAIR }
        screen.GaugeLines()
        for ((text, act) in screen.advice) Line(text, opens = true, action = act)
    }
    Group("On the map and the gauge") {
        Line("Theme", model.theme.name, opens = true) { page = Page.THEME }
        Line("Your car", if (model.mustang) "Mustang" else "Arrow") { model.mustang(!model.mustang) }
        Line("Units", if (model.miles) "Miles" else "Kilometers") { model.miles(!model.miles) }
        val home = model.home
        Line("My home", if (home == null) "Not set" else "Change", opens = true) { findHome() }
        if (home != null) Line("Forget my home", color = RED) { asks = Ui.Question("Forget your home?", "The ${screen.device} and the gauge do not show it any more.", "Forget it") { model.home(null) } }
    }
    Group("Maps and internet") {
        Line("Offline maps", if (model.files.packs.isEmpty()) "None" else "${model.files.packs.size}", opens = true) { model.area.forget(); page = Page.MAPS }
        Line("Internet and privacy", RULES.first { it.second == rule }.first + if (requests > 0) ", $requests requests" else "", opens = true) { page = Page.INTERNET }
        screen.MapLines()
    }
    Group("Drives and GPS") {
        Line("Drives", opens = true) { page = Page.DRIVES }
        Line("GPS", opens = true) { page = Page.GPS }
        if (!model.demo) {
            val on = navigator.route != null
            Line("Demo drive", if (model.shows) "Stop" else if (on) "On this route" else "San Francisco") { page = null; if (model.shows) model.stopShow() else { model.demo(on); map.center() } }
        }
    }
    Group("App") {
        Line("About the map", "© OpenStreetMap", opens = true) { page = Page.ABOUT }
        Line("About the app", opens = true) { page = Page.APP }
        screen.AppLines()
    }
}

/** The gauges that are near. The radio looks for them only while the page is open */
@Composable
private fun Ui.Pair() {
    val link = model.link
    DisposableEffect(Unit) { link.look(true); onDispose { link.look(false) } }
    LaunchedEffect(link.isReady) { if (link.isReady) { page = null; navigator.tell("The gauge is connected") } }
    Say("Turn the gauge on, tap it here, and then tap \"Pair\" on the gauge. If it has another phone, first open Settings, Phone on the gauge.", 14)
    val now = seconds()
    val near = link.near.filter { now - it.seen < 10_000 }
    Say(if (near.isEmpty() && link.state == GaugeLink.NONE) "Looking for gauges" else link.state, 16, colors.ink)
    for (g in near) key(g.id) { MainButton("${g.name}, ${if (g.rssi > -60) "very near" else if (g.rssi > -80) "near" else "farther away"}") { link.pair(g.id) } }
}

/** Each theme on its own colors: the ground, the water and two roads */
@Composable
private fun Ui.Themes() {
    Group(null) { Switch("Light by day, dark by night", model.autoTheme) { model.autoTheme(it) } }
    val shape = RoundedCornerShape(24.dp)
    for (t in Theme.ALL) {
        val chosen = t == model.theme
        Row(
            Modifier.fillMaxWidth().height(48.dp).clip(shape).background(Brush.horizontalGradient(listOf(t.ground, t.ground, t.water, t.roads[4], t.roads[6]).map(::color)))
                .border(2.dp, if (chosen) colors.accent else colors.chip, shape).clickable { model.theme(t.name) }.semantics { selected = chosen }.padding(horizontal = 20.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Words(t.name, 16, color(t.place), bold = true)
            if (chosen) Icon(Icon.CHECK, color(t.place), 18.dp)
        }
    }
}

private fun size(bytes: Long) = if (bytes >= 995_000_000) "${(bytes / 100_000_000.0).roundToInt() / 10.0} GB" else "${max(1, bytes / 1_000_000)} MB"

/** False: the driver has turned the internet off */
private fun Ui.mayLoad(): Boolean {
    if (rule != Internet.Rule.NEVER) return true
    asks = Ui.Question("The internet is off", "You can change it on the page \"Internet and privacy\".", "Open it", red = false) { page = Page.INTERNET }
    return false
}

private fun Ui.load(s: Area.State) { model.downloads?.add(s) ?: model.area.download(s) }

@Composable
private fun Ui.Maps() {
    val area = model.area
    val busy by area.busy.collectAsState()
    val state by area.state.collectAsState()
    val packs = model.files.packs
    if (packs.isNotEmpty()) Group(null, "Tap a map to see it. ${size(packs.sumOf { it.bytes })} in all.") {
        for (p in packs) key(p.name, p.folder) {
            Row(Modifier.fillMaxWidth().clickable { bounds(p)?.let { page = null; map.choose(null); map.fit(it) } }.padding(14.dp, 6.dp, 4.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Words(p.name, 16)
                    Words(dotted(size(p.bytes), if (p.routes.isNotEmpty()) "with navigation" else "map and search"), 13, colors.half)
                }
                IconButton(Icon.CLOSE, "Delete ${p.name}", colors.half) { asks = Ui.Question("Delete the map \"${p.name}\" from the ${screen.device}?", "", "Delete") { area.forget(); MapFiles.delete(p) } }
            }
        }
    }
    for (l in model.downloads?.all.orEmpty()) Group(null) {
        Line(l.map.name, l.state)
        if (l.stops) Line("Stop the download", color = RED) { model.downloads?.stop(l.map) }
    }
    model.downloads?.problem?.let { Say(it, 14, RED) }
    val screenArea = map.area
    val fits = screenArea?.fits == true
    Say(if (busy || state.isNotEmpty() || screenArea == null) state else "On the screen: ${extent(screenArea)}", 14, colors.ink)
    MainButton(if (busy) "Stop" else if (fits) "Download the area on the screen" else "Zoom in to download an area", enabled = busy || fits) {
        if (busy) area.stop() else if (mayLoad() && screenArea != null) area.download(screenArea)
    }
    Say("Move the map to the area first. It comes from OpenFreeMap: the map and the search. Routes there need the internet. Save a larger region in several parts, or take a state.")
    MainButton("Download a state") { page = Page.STATES }
    Say("From Geofabrik: the map and the search for places and streets. House numbers, heights of buildings and the roads for routes are missing.")
    var typed by remember { mutableStateOf<String?>(null) }
    typed?.let { text ->
        val s = Area.at(text)
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.chip).padding(14.dp)) { Field(text, { typed = it }, "https://", Modifier.fillMaxWidth(), KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)) }
        MainButton("Download the file", enabled = s != null && !busy) { if (s != null && mayLoad()) { typed = null; load(s) } }
    } ?: MainButton("Download from an address") { typed = "" }
    Say("A file .mbtiles, .pmtiles, .db or .tar at any https address, for example of another source or of your own computer.")
    val pick = screen.picker { area.add(it) }
    MainButton("Add map files", enabled = !busy, action = pick)
    Say("A file .mbtiles, or files of tools/make_map.sh, made on a computer: choose the .pmtiles, places.db and routes.tar of one folder together. They have the roads for routes without the internet.")
    val open = LocalUriHandler.current
    Tap("The website with map files", 15) { open.openUri(Area.WEBSITE) }
}

private fun Ui.extent(s: Squares): String {
    fun far(a: Point, b: Point) = Route.distance(Route.meters(a, b), model.miles)
    return "${far(Point(s.south, s.west), Point(s.south, s.east))} x ${far(Point(s.south, s.west), Point(s.north, s.west))}"
}

private fun bounds(p: MapFiles.Pack): Squares? = p.maps.firstOrNull()?.let { f ->
    try { PmTiles(f).let { m -> m.bounds.also { m.close() } } } catch (e: IOException) { log("map: ${e.message}"); null }
}

@Composable
private fun Ui.States() {
    val busy by model.area.busy.collectAsState()
    Say(
        if (model.downloads == null) "The phone converts the file, and needs twice its size for the moment. Keep the app open. Source: download.geofabrik.de"
        else "You can choose more than one. The download goes on while the ${screen.device} is locked. Then the app converts the file: open it for that. Source: download.geofabrik.de",
    )
    var words by remember { mutableStateOf("") }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.chip).padding(14.dp)) { Field(words, { words = it }, "Find a state", Modifier.fillMaxWidth(), KeyboardOptions(autoCorrectEnabled = false)) }
    Group(null, "Alaska is not here: its file has 30 GB. A state that is there already is replaced.") {
        for (s in Area.STATES) if (s.name.contains(words.trim(), ignoreCase = true)) {
            val waits = model.downloads?.all?.any { it.map == s } == true
            val there = model.files.packs.any { it.name == s.name }
            Line(s.name, dotted(if (waits) "waits" else if (there) "on the ${screen.device}" else "", "${s.megabytes} MB")) {
                if (!waits && !(busy && model.downloads == null) && mayLoad()) { load(s); page = Page.MAPS }
            }
        }
    }
}

private val RULES = listOf("Never" to Internet.Rule.NEVER, "Ask me" to Internet.Rule.ASK, "Allowed" to Internet.Rule.ALWAYS)

/** What may go to the internet, and all that went there */
@Composable
private fun Ui.Privacy() {
    val sent by Internet.sent.collectAsState()
    val requests by Internet.requests.collectAsState()
    Choice(RULES, rule) { rule(it) }
    Say(
        when (rule) {
            Internet.Rule.NEVER -> "The app sends nothing to the internet. Maps, search and routes come from the files on the ${screen.device} only. The gauge is on Bluetooth."
            Internet.Rule.ASK -> "The app sends something only after a tap: to load the map, to ask the route server, to search, to open a short link, or to download."
            Internet.Rule.ALWAYS -> "Missing maps and routes come from the internet without a question: maps from OpenFreeMap, routes from FOSSGIS. A search goes there only after a tap: to Photon and, for a house number, to the US Census Bureau."
        }, 14,
    )
    Words("What was sent", 18, modifier = Modifier.padding(4.dp, 10.dp, 4.dp, 0.dp), bold = true)
    Say(if (sent.isEmpty()) "Nothing was sent." else "$requests requests. The list stays on the ${screen.device}. The servers also see the address of your internet connection.")
    if (sent.isNotEmpty()) PlainButton("Delete the list") { asks = Ui.Question("Delete the list of what was sent?", "", "Delete") { Internet.forget() } }
    for (s in sent.take(100)) Column(Modifier.padding(4.dp, 4.dp)) {
        Words(dotted(s.why, if (s.times > 1) "${s.times} times" else ""), 15)
        SelectionContainer { Words("${LocalTime.at(s.at).long(model.miles)}  ·  ${s.to}\n${s.what}", 12, colors.soft) }
    }
}

private class Listed(val file: Path, val drive: Drive)

@Composable
private fun Ui.DriveList() {
    var version by remember { mutableStateOf(0) }
    var open by remember { mutableStateOf<Path?>(null) }
    val all by produceState<List<Listed>?>(null, version) {
        val found = mutableListOf<Listed>()
        val files = withContext(Dispatchers.IO) { model.drives.all() }
        if (files.isEmpty()) value = emptyList()
        for (f in files) {
            val d = withContext(Dispatchers.IO) { try { model.drives.read(f) } catch (e: IOException) { log("drive: ${e.message}"); null } } ?: continue
            if (d.points.size > 1) found += Listed(f, d)
            value = found.toList()
        }
    }
    val miles = model.miles
    val save = screen.saver()
    Group(null, "The drives stay on the ${screen.device}, also not in its backup, until you export or delete them. The newest 200 are kept.") { Switch("Record my drives", model.records) { model.records(it) } }
    val list = all
    if (list == null) Say("Reading the drives", 15) else if (list.isEmpty()) Say(if (model.records) "There are no drives yet. The ${screen.device} records each one from now on." else "No drives", 15)
    else Group(null) {
        for (l in list) key(l.file) {
            val d = l.drive
            val name = LocalTime.at(d.start ?: 0).long(miles)
            Column(Modifier.clickable { open = if (open == l.file) null else l.file }.padding(14.dp, 8.dp).fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                Words(name, 16)
                Words(dotted(Route.distance(d.meters, miles), Route.time(d.seconds), "top ${(d.topSpeed * if (miles) 2.236936 else 3.6).roundToInt()} ${if (miles) "mph" else "km/h"}", d.topRpm?.let { "${it.roundToInt()} rpm" }), 13, colors.half)
                if (open == l.file) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val ground = colors.panel
                    Chip("Replay", ground = ground) { if (model.play(d)) { page = null; map.show(null); map.choose(null); map.center() } }
                    val file = l.file.name.substringBeforeLast('.')
                    Chip("GPX", ground = ground) { save("$file.gpx", d.gpx("Drive $name")) }
                    Chip("CSV", ground = ground) { save("$file.csv", model.drives.text(l.file)) }
                    Chip("Delete", ground = ground, ink = RED) { asks = Ui.Question("Delete the drive of $name?", "", "Delete") { model.drives.delete(l.file); version++ } }
                }
            }
        }
    }
    if (!list.isNullOrEmpty()) PlainButton("Delete all drives", color = RED) { asks = Ui.Question("Delete all ${list.size} drives?", "They cannot be brought back.", "Delete") { model.drives.deleteAll(); version++ } }
}

/** All that the phone says about the position */
@Composable
private fun Ui.Gps() {
    val now = seconds()
    val r = model.reading
    val problem = model.permission
    if (model.shows) Say("The map shows a demo or a replay, this page the real position.", 14)
    if (r == null) Say(problem ?: "Waiting for the position", 16, colors.ink)
    else SelectionContainer { Group(null) { for ((name, value) in r.gps.rows(model.miles, now - r.at)) Line(name, value) } }
    screen.GpsRows()
}

@Composable
private fun Ui.CarRows() {
    val car = model.car
    if (car == null) Say("The gauge sends no readings of the car now.", 15) else Group(null) { for (r in car.rows(model.miles)) Line(r.name, r.value) }
}

/** Whose data the map shows */
@Composable
private fun Ui.About() {
    val open = LocalUriHandler.current
    @Composable fun Link(name: String, address: String) = Line(name, opens = true) { open.openUri(address) }
    Group("Map") {
        Link("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright")
        Link("© OpenMapTiles", "https://openmaptiles.org")
        Link("OpenFreeMap", "https://openfreemap.org")
        Link("Geofabrik", "https://download.geofabrik.de")
        Link("Natural Earth", "https://www.naturalearthdata.com")
    }
    Group("Places") { Link("© Overture Maps Foundation", "https://docs.overturemaps.org/attribution/") }
    Group("Drawn by") { Link("MapLibre", "https://maplibre.org") }
    Group(null, "Your position goes to the gauge. What goes to the internet, and when, is on the page \"Internet and privacy\".") { Link("Report a fault in the map", "https://www.openstreetmap.org/fixthemap") }
}

@Composable
private fun Ui.AboutApp() {
    val open = LocalUriHandler.current
    Group("Round Gauge") {
        Line("Version", screen.version)
        if (COMMIT.isNotEmpty()) Line("Commit", COMMIT)
        Line("Source code on GitHub", opens = true) { open.openUri("https://github.com/zhengnanli/round-gauge-companion") }
    }
}
