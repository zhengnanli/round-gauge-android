package dev.roundgauge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.roundgauge.Internet
import dev.roundgauge.Model
import dev.roundgauge.map.Area
import dev.roundgauge.map.MapControl
import dev.roundgauge.nav.Point
import dev.roundgauge.resources.Res
import dev.roundgauge.search.Place
import dev.roundgauge.search.SharedLink
import dev.roundgauge.ticks
import dev.roundgauge.ui.Marks.Companion.arrow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import okio.Path
import org.jetbrains.compose.resources.decodeToImageBitmap

/** What each phone has in its own way on the screen */
interface Screen {
    val device: String // what the driver calls it
    val version: String // of the app
    val holes: List<DpRect> get() = emptyList() // the cameras in the screen, while the phone lies on its side
    val advice: List<Pair<String, () -> Unit>> get() = emptyList() // what the driver should change in the settings of the phone

    @Composable fun Map(control: MapControl, modifier: Modifier) // the view of MapLibre
    @Composable fun Back(action: () -> Unit) {} // instead of leaving the app
    @Composable fun Awake(on: Boolean) // the phone does not switch the screen off
    @Composable fun Paste(take: (String) -> Unit) {}
    @Composable fun picker(take: (List<Area.Chosen>) -> Unit): () -> Unit // map files
    @Composable fun saver(): (name: String, text: String) -> Unit // of a drive
    @Composable fun GaugeLines() {} // of the menu
    @Composable fun MapLines() {}
    @Composable fun AppLines() {}
    @Composable fun GpsRows() {}
}

enum class Page(val title: String, val up: Page? = null) {
    MENU("Menu"), PAIR("Pair a gauge", MENU), THEME("Theme", MENU), MAPS("Offline maps", MENU), STATES("Download a state", MAPS), INTERNET("Internet and privacy", MENU),
    DRIVES("Drives", MENU), GPS("GPS", MENU), CAR("Readings of the car", MENU), ABOUT("About the map", MENU), APP("About the app", MENU)
}

/** What the driver does on the screen now */
class Ui(val model: Model, val screen: Screen, val map: MapControl, val focus: FocusRequester) {
    val navigator = model.navigator
    var page by mutableStateOf<Page?>(null) // over the map: the menu, or one of its pages
    var words by mutableStateOf("")
    var listing by mutableStateOf(false) // the saved and the last places. They stay when a finger moves the list, which closes the keyboard
    var adding by mutableStateOf(false) // the next place is a stop on the way
    var homing by mutableStateOf(false) // the next place is to be the home
    var more by mutableStateOf(false)   // in the panel of the trip
    var naming by mutableStateOf<Place?>(null) // to save it
    var asks by mutableStateOf<Question?>(null)
    var rule by mutableStateOf(Internet.rule); private set
    var typing by mutableStateOf(false)
    var release: () -> Unit = {} // closes the keyboard
    private var shared = false // the words come from another app: a single place goes on the map at once
    private var zoom = ZOOM
    private var go = false

    class Question(val title: String, val text: String, val yes: String, val red: Boolean = true, val act: () -> Unit)

    val searching get() = adding || (navigator.goal == null) && (listing || words.isNotEmpty())
    val hint get() = if (adding) "Search for a stop" else if (homing) "Where is your home?" else "Where to?"

    fun rule(r: Internet.Rule) {
        rule = r
        Internet.rule = r
        if (r == Internet.Rule.NEVER) { model.area.stop(); model.downloads?.stopAll() }
        map.style()
    }

    fun type(text: String) { words = text; shared = false }

    fun stopTyping() {
        words = ""
        listing = false
        adding = false
        shared = false
        go = false
        release()
    }

    /** Around the car, or around the part of the map that the driver looks at */
    fun find() {
        val car = model.fix?.point
        val around = car.takeIf { map.follows } ?: map.middle ?: car ?: Point(39.5, -98.35)
        if (shared && SharedLink.find(words) != null) model.finder.open(words, around) else model.finder.find(words, around)
    }

    /** What another app has sent */
    fun take(a: Model.Asked) {
        page = null
        stopTyping()
        adding = navigator.goal != null
        shared = true
        go = a.go
        zoom = Regex("[?&]z=(\\d{1,2})").find(a.text)?.groupValues?.get(1)?.toDouble()?.coerceAtMost(19.0) ?: ZOOM
        words = a.text
    }

    fun found(all: List<Place>) { if (shared && all.size == 1) choose(all[0]) }

    fun choose(p: Place) {
        val stop = adding
        val start = go
        stopTyping()
        if (p.name != "Home" && p != model.parked) model.finder.keep(p)
        if (stop) navigator.add(p) else if (start) go(p) else { map.show(null); map.choose(p, zoom) }
        zoom = ZOOM
    }

    fun go(p: Place) {
        if (p.name != "Home") model.finder.keep(p)
        map.choose(null)
        map.show(null)
        navigator.go(p)
        map.center()
    }

    fun findHome() {
        page = null
        map.choose(null)
        homing = true
        words = ""
        focus.requestFocus()
    }

    fun setHome(p: Place) {
        model.home(p)
        homing = false
        map.choose(null)
    }

    private companion object { const val ZOOM = 15.5 }
}

val LocalHoles = compositionLocalOf { emptyList<DpRect>() }

/** A panel beside a camera in the screen keeps its place, and what is in it moves aside. inner: from the edge of the panel to its contents */
@Composable
fun Modifier.beside(inner: Dp = 0.dp): Modifier {
    val holes = LocalHoles.current
    if (holes.isEmpty()) return this
    val density = LocalDensity.current
    var aside by remember { mutableStateOf(0.dp to 0.dp) }
    var half by remember { mutableStateOf(Dp.Infinity) }
    return onGloballyPositioned { c ->
        val b = c.boundsInRoot()
        with(density) {
            var root = c
            while (true) root = root.parentLayoutCoordinates ?: break
            half = (root.size.width / 2).toDp()
            val beside = holes.filter { it.bottom + GAP > b.top.toDp() && it.top - GAP < b.bottom.toDp() }
            val left = beside.filter { it.left < half }.maxOfOrNull { it.right + GAP - b.left.toDp() - inner }
            val right = beside.filter { it.left >= half }.maxOfOrNull { b.right.toDp() - inner - it.left + GAP }
            aside = maxOf(left ?: 0.dp, 0.dp) to maxOf(right ?: 0.dp, 0.dp)
        }
    }.padding(start = aside.first, end = aside.second)
}

private val GAP = 6.dp

/** ticks(), each second new: for texts that get old */
@Composable
fun seconds() = produceState(ticks()) { while (true) { delay(1000); value = ticks() } }.value

@Composable
fun App(model: Model, screen: Screen) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val ui = remember(model, screen) { Ui(model, screen, MapControl(model, scope, Marks(density, measurer)), FocusRequester()) }
    ui.release = { focus.clearFocus() }
    val online by Internet.map.collectAsState()
    val busy by model.area.busy.collectAsState()
    LaunchedEffect(model.theme, model.files, online) { ui.map.style() }
    LaunchedEffect(ui.words) { ui.find() }
    LaunchedEffect(Unit) { model.finder.results.collect { ui.found(it.places) } }
    LaunchedEffect(ui.map.touched) { ui.release(); if (ui.words.isEmpty()) ui.listing = false; ui.page = null }
    LaunchedEffect(ui.navigator.drives) { ui.more = false }
    LaunchedEffect(ui.navigator.goal) { if (ui.navigator.goal == null && ui.adding) ui.stopTyping() }
    LaunchedEffect(model.shows) { if (model.shows) { ui.page = null; ui.map.center() } }
    LaunchedEffect(Unit) { snapshotFlow { model.asked }.collect { a -> if (a != null) { model.asked = null; ui.take(a) } } }
    LaunchedEffect(Unit) { snapshotFlow { model.track }.collect { t -> if (t != null) { model.track = null; ui.page = null; ui.stopTyping(); ui.map.show(t) } } }
    DisposableEffect(Unit) { onDispose { ui.map.close() } }
    screen.Awake(model.staysOn || busy || model.downloads?.needsScreen == true)
    CompositionLocalProvider(LocalColors provides remember(model.theme) { Colors(model.theme) }, LocalHoles provides screen.holes) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            screen.Map(ui.map, Modifier.fillMaxSize())
            Car(ui)
            if (maxWidth > maxHeight) ui.OnItsSide(minOf(360.dp, maxWidth * 0.42f)) else ui.Upright()
            ui.Dialogs()
        }
        if (ui.page != null || ui.searching || ui.homing) screen.Back {
            if (ui.searching) ui.stopTyping() else if (ui.homing) { ui.homing = false; ui.map.choose(null) } else ui.page = ui.page?.up
        }
    }
}

/** The arrow or the Mustang. While the map follows the car, it stands still on the screen, over the map */
@Composable
private fun Car(ui: Ui) {
    val mustang by produceState<ImageBitmap?>(null) { value = Res.readBytes("files/mustang.png").decodeToImageBitmap() }
    val size = if (ui.model.mustang) Marks.MUSTANG.dp else Marks.ARROW.dp
    if (ui.map.car == null) return
    Canvas(Modifier.size(size).graphicsLayer {
        val at = ui.map.car ?: return@graphicsLayer
        translationX = at.x.dp.toPx() - this.size.width / 2
        translationY = at.y.dp.toPx() - this.size.height / 2
        rotationZ = at.turn.toFloat()
    }) {
        if (!ui.model.mustang) arrow()
        else mustang?.let { drawImage(it, dstSize = IntSize(this.size.width.roundToInt(), this.size.height.roundToInt())) }
    }
}

private val EDGE = 12.dp

/** Panels above and below */
@Composable
private fun Ui.Upright() {
    LaunchedEffect(Unit) { map.room(false, 0.0, 0.0) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(EDGE, 8.dp)) {
        Top(wide = false)
        if (searching) return@Column
        page?.let { Pages(it, Modifier.weight(1f, fill = false)); return@Column }
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Exact(); Signs() }
            Box(Modifier.weight(1f).height(56.dp), Alignment.Center) { Center() }
            Buttons(10.dp)
        }
        Bottom(Modifier)
    }
}

/** The panels are in a column on the left. At the right edge are the speed and the limit above, and the round buttons below. All use the screen up to its edges */
@Composable
private fun Ui.OnItsSide(width: Dp) {
    LaunchedEffect(width) { map.room(true, (EDGE + width).value.toDouble(), 0.0) }
    Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.systemBars.only(WindowInsetsSides.Vertical))).padding(EDGE)) {
        Column(Modifier.width(width).fillMaxHeight()) {
            Top(wide = true)
            if (searching) return@Column
            page?.let { Pages(it, Modifier.weight(1f, fill = false)); return@Column }
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.BottomStart) { Bottom(Modifier) }
        }
        if (searching) return@Row // above the keyboard the buttons have no room
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.align(Alignment.TopEnd).beside(), Arrangement.spacedBy(8.dp)) { Exact(); Signs() }
            Box(Modifier.align(Alignment.BottomCenter).height(56.dp), Alignment.Center) { Center() }
            Box(Modifier.align(Alignment.BottomEnd).beside()) { Buttons(6.dp) }
        }
    }
}

@Composable
private fun Ui.Top(wide: Boolean) {
    if (!adding && navigator.drives) TurnPanel(wide)
    else if (adding || navigator.goal == null) {
        SearchBar()
        if (searching) Results() else if (page == null && !(wide && map.chosen != null)) Shortcuts()
    }
    if (page != null && !searching) Spacer(Modifier.height(8.dp))
}

@Composable
private fun Ui.Dialogs() {
    naming?.let { p ->
        var name by remember(p) { mutableStateOf(p.name) }
        Ask("Save this place", yes = "Save", close = { naming = null }, content = { Entry(name, { name = it }, "Name") }) { model.finder.save(p, name.trim().ifEmpty { p.name }) }
    }
    asks?.let { q -> Ask(q.title, q.text, q.yes, red = q.red, close = { asks = null }, act = q.act) }
}

/** Files that the phone downloads in its own way, also while the app sleeps. Android does without it: Area does all */
interface Downloads {
    data class Load(val map: Area.State, val state: String, val part: Float?, val stops: Boolean = true) // part: null, it waits

    val all: List<Load> // states
    val problem: String?
    val needsScreen: Boolean
    fun add(map: Area.State)
    fun stop(map: Area.State)
    fun stopAll()
}
