package dev.roundgauge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import dev.roundgauge.Internet
import dev.roundgauge.Locator
import dev.roundgauge.Model
import dev.roundgauge.Reading
import dev.roundgauge.Settings
import dev.roundgauge.Voice
import dev.roundgauge.link.Radio
import dev.roundgauge.map.Area
import dev.roundgauge.map.MapControl
import dev.roundgauge.map.MapSurface
import dev.roundgauge.map.Picture
import dev.roundgauge.map.Squares
import dev.roundgauge.map.Theme
import dev.roundgauge.nav.Drive
import dev.roundgauge.nav.Drives
import dev.roundgauge.nav.GpsReading
import dev.roundgauge.nav.Point
import dev.roundgauge.nav.Roads
import dev.roundgauge.nav.Route
import dev.roundgauge.now
import dev.roundgauge.search.Place
import dev.roundgauge.ticks
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** A phone in San Francisco, without a map and without a gauge. The pictures are in shared/build/screens */
class FakePhone : Model.Phone, Locator, Voice {
    override val name = "Test phone"
    override val width = 400.0
    override val radio = object : Radio {
        override val problem: String? = null
        override val waits = false
        override fun open(events: Radio.Events) { }
        override fun close() { }
        override fun scan(effort: Radio.Effort) { }
        override fun stopScan() { }
        override fun connect(id: String) = false
        override fun disconnect() { }
        override fun write(packet: ByteArray) = false
        override fun hurry() { }
    }
    override val locator get() = this
    override val voice get() = this
    override val roads = object : Roads {
        override fun route(file: String, question: String): String? = null
        override fun trace(file: String, question: String): String? = null
        override fun close() { }
    }
    val said = mutableListOf<String>()
    override fun turn(route: Route?, goal: String, model: Model) { }

    override val restsParked = true
    override val problem: String? = null
    override val hint: String? = null
    lateinit var events: Locator.Events
    override fun open(events: Locator.Events) { this.events = events }
    override fun set(pace: Locator.Pace) { }
    override fun last(): Reading? = null
    fun drive(speed: Double) = events.moved(Reading(GpsReading(HERE, 4.8, 12.0, -20.0, 7.0, speed, 0.4, 90.0, 5.0, now()), ticks()))

    override var mute = false
    override fun say(text: String) { said += text }
    override fun silence() { }

    companion object { val HERE = Point(37.8004, -122.4322) }
}

class FakeSurface(override val width: Double, override val height: Double) : MapSurface {
    lateinit var events: MapSurface.Events
    val put = mutableMapOf<String, String>()
    var style = ""
    var jumps = 0
    override var zoom = 3.0
    override var bearing = 0.0
    override var middle = MapSurface.Spot(39.5, -98.35)
    override val area get() = Squares(middle.lat - 0.02, middle.lon - 0.02, middle.lat + 0.02, middle.lon + 0.02)
    override val pictures = 0L
    override fun hear(events: MapSurface.Events) { this.events = events }
    override fun style(json: String) { style = json; events.styled() }
    override fun picture(name: String, picture: Picture) { }
    override fun put(source: String, json: String) { put[source] = json }
    override fun show(ending: String, yes: Boolean) { }
    override fun fingers(all: Boolean) { }
    override fun still(yes: Boolean) { }
    override fun room(left: Double, top: Double, right: Double) { }
    override fun jump(lat: Double, lon: Double, zoom: Double, bearing: Double) { jumps++; middle = MapSurface.Spot(lat, lon); this.zoom = zoom; this.bearing = bearing }
    override fun fly(lat: Double, lon: Double, zoom: Double, bearing: Double) = jump(lat, lon, zoom, bearing)
    override fun fit(area: Squares, left: Double, top: Double, right: Double, bottom: Double) { middle = MapSurface.Spot((area.south + area.north) / 2, (area.west + area.east) / 2) }
    override fun hits(x: Double, y: Double, reach: Double, layers: List<String>) = emptyList<MapSurface.Hit>()
    override fun screen(lat: Double, lon: Double) = MapSurface.Dot(width / 2, height / 2)
    override fun place(x: Double, y: Double) = middle
}

class FakeScreen(val surface: FakeSurface, override val holes: List<DpRect> = emptyList()) : Screen {
    override val device = "phone"
    override val version = "1.4.0 (16)"
    lateinit var control: MapControl
    var saved: Pair<String, String>? = null
    @Composable override fun Map(control: MapControl, modifier: Modifier) {
        this.control = control
        androidx.compose.runtime.LaunchedEffect(Unit) { control.open(surface) }
        Box(modifier.background(color("#8fae9a")))
    }
    @Composable override fun Awake(on: Boolean) { }
    @Composable override fun picker(take: (List<Area.Chosen>) -> Unit): () -> Unit = { }
    @Composable override fun saver(): (String, String) -> Unit = { name, text -> saved = name to text }
}

@OptIn(ExperimentalTestApi::class)
class ScreensTest {
    private val scale = 2f
    private val phone = FakePhone()
    private val main = CoroutineScope(Dispatchers.Main)

    @BeforeTest fun clean() {
        for (s in listOf("theme", "autoTheme", "recent", "saved", "homeLat", "homeLon", "parkLat", "parkLon", "parkAt", "closer", "gauge", "internet", "mute", "noTolls", "noHighways")) Settings.set(s, null)
        Settings.set("miles", "true")
        Internet.map.value = false
    }

    private fun screen(wide: Boolean = false, holes: List<DpRect> = emptyList(), test: suspend SkikoComposeUiTest.(Model, FakeScreen) -> Unit) {
        val (w, h) = if (wide) 860f to 400f else 400f to 860f
        val screen = FakeScreen(FakeSurface(w.toDouble(), h.toDouble()), holes)
        val model = runBlocking(Dispatchers.Main) { Model(phone, main).apply { open() } }
        runSkikoComposeUiTest(Size(w * scale, h * scale), Density(scale)) {
            setContent { App(model, screen) }
            test(model, screen)
        }
        main.cancel()
    }

    private suspend fun SkikoComposeUiTest.act(work: () -> Unit) { withContext(Dispatchers.Main) { work() }; waitForIdle() }

    private fun SkikoComposeUiTest.picture(name: String) {
        mainClock.advanceTimeBy(100)
        val file = File(System.getProperty("root"), "shared/build/screens/$name.png").apply { parentFile.mkdirs() }
        ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", file)
    }

    private fun SkikoComposeUiTest.there(text: String) = onAllNodes(hasText(text, substring = true) or hasContentDescription(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun SkikoComposeUiTest.wait(text: String) = waitUntil("\"$text\"", 5000) { mainClock.advanceTimeBy(100); there(text) }

    @Test fun map() = screen { model, s ->
        act { phone.drive(11.0) }
        wait("mph")
        assertTrue(there("25")) // 11 m/s
        assertTrue(there("GPS"))
        assertTrue(there("There is no map on the phone yet"))
        repeat(3) { act { s.surface.events.frame() } }
        assertTrue(s.surface.jumps > 0 && s.control.car != null)
        picture("map")
        act { s.surface.events.dragged() }
        onNodeWithText("Center").assertExists()
        picture("map_moved")
        onNodeWithText("Center").performClick()
        assertTrue(s.control.follows)
    }

    @Test fun menu() = screen { model, s ->
        act { phone.drive(0.0) }
        onNodeWithContentDescription("Menu").performClick()
        wait("On the map and the gauge")
        picture("menu")
        onNodeWithText("Units").performClick()
        assertEquals("false", Settings.text("miles", ""))
        // A tap on the search closes the menu, else it would cover what the search finds
        onNodeWithContentDescription("Where to?").performClick()
        waitForIdle()
        assertTrue(!there("On the map and the gauge"))
        onNodeWithContentDescription("Close the search").performClick()
        for ((line, file, word) in listOf(
            Triple("Theme", "themes", "Catppuccin Mocha"), Triple("Offline maps", "maps", "Download a state"), Triple("Internet and privacy", "internet", "What was sent"),
            Triple("Drives", "drives", "Record my drives"), Triple("GPS", "gps", "Height above the sea"), Triple("About the map", "about", "MapLibre"), Triple("About the app", "app", "1.4.0 (16)"), Triple("Pair a gauge", "pair", "Turn the gauge on"),
        )) {
            onNodeWithContentDescription("Menu").performClick()
            onNodeWithText(line).performScrollTo().performClick()
            wait(word)
            picture(file)
            onNodeWithContentDescription("Back").performClick()
            wait("On the map and the gauge")
            onNodeWithContentDescription("Menu").performClick()
            waitForIdle()
            assertTrue(!there("On the map and the gauge"), "the menu stays open after $line")
        }
    }

    @Test fun themes() = screen { model, _ ->
        act { phone.drive(0.0) }
        onNodeWithContentDescription("Menu").performClick()
        onNodeWithText("Theme").performClick()
        onNodeWithText("Paper").performScrollTo().performClick()
        wait("Paper")
        assertEquals("Paper", model.theme.name)
        picture("themes_paper")
        onNodeWithContentDescription("Back").performClick()
        wait("On the map and the gauge")
        picture("menu_paper")
        assertEquals(Theme.named("Paper"), model.theme)
    }

    @Test fun privacy() = screen { model, _ ->
        onNodeWithContentDescription("Menu").performClick()
        onNodeWithText("Internet and privacy").performScrollTo().performClick()
        onNodeWithText("Never").performClick()
        wait("The app sends nothing to the internet")
        assertEquals(Internet.Rule.NEVER, Internet.rule)
        assertTrue(!Internet.allows(agreed = true))
        // No download then
        onNodeWithContentDescription("Back").performClick()
        onNodeWithText("Offline maps").performScrollTo().performClick()
        onNodeWithText("Download a state").performScrollTo().performClick()
        onNodeWithText("Alabama").performClick()
        wait("The internet is off")
        assertTrue(!model.area.busy.value)
        picture("internet_off")
    }

    @Test fun search() = screen { model, s ->
        act {
            phone.drive(0.0)
            model.home(Place("", "", 37.79, -122.41))
            model.finder.keep(Place("Ferry Building", "Market", 37.7955, -122.3937))
            model.finder.save(Place("Twin Peaks", "Viewpoint", 37.7544, -122.4477), "The view")
        }
        onNodeWithContentDescription("Where to?").performClick()
        wait("Ferry Building")
        assertTrue(there("The view") && there("Clear the history"))
        picture("search_empty")
        onNodeWithContentDescription("Where to?").performTextInput("37.8024, -122.4058")
        wait("Coordinates")
        picture("search")
        onNodeWithText("Coordinates", substring = true).performClick()
        wait("Directions")
        assertTrue(!s.control.follows)
        assertNotNull(s.control.chosen)
        picture("place")
        onNodeWithContentDescription("Save this place").performClick()
        wait("Name")
        picture("save")
        onNodeWithText("Save").performClick()
        waitUntil { model.finder.saved.value.size == 2 }
    }

    /** What another app sends goes on the map at once */
    @Test fun shared() = screen { model, s ->
        act { phone.drive(0.0) }
        onNodeWithContentDescription("Menu").performClick()
        act { model.asked = Model.Asked("geo:37.8024,-122.4058?z=14") }
        wait("Directions")
        assertTrue(!there("On the map and the gauge"))
        assertEquals(14.0, s.surface.zoom)
        assertEquals(37.8024, s.control.chosen!!.lat, 1e-6)
    }

    /** The app asks for the home when it does not know it */
    @Test fun home() = screen { model, _ ->
        act { phone.drive(0.0) }
        onNodeWithText("Home").performClick()
        onNodeWithContentDescription("Where is your home?").performTextInput("37.8024, -122.4058")
        wait("Coordinates")
        onNodeWithText("Coordinates", substring = true).performClick()
        wait("Set as home")
        picture("home")
        onNodeWithText("Set as home").performClick()
        assertEquals(37.8024, model.home!!.lat, 1e-6)
        assertEquals("37.8024", Settings.text("homeLat", ""))
    }

    private val lines = File(System.getProperty("root"), "shared/src/commonMain/composeResources/files/san_francisco.txt").readLines()

    private fun trip(wide: Boolean, holes: List<DpRect> = emptyList(), name: String) = screen(wide, holes) { model, s ->
        val r = Route.read(lines, "The Marina")
        act {
            phone.drive(12.0)
            model.navigator.show(r, r.line.last().let { Place("The Marina", "", it.lat, it.lon) })
        }
        for (k in 1..6) act { r.line[k * 6].let { phone.events.moved(Reading(GpsReading(it, 3.0, null, null, null, 14.0, null, r.at(r.metersAt(k * 6)).bearing, null, now()), ticks())) } }
        wait("Arrival")
        assertTrue(there("Then: "))
        picture(name)
        onNodeWithText("More").performClick()
        wait("No tolls")
        picture(name + "_more")
        onNodeWithText("No highways").performClick()
        assertTrue(model.navigator.noHighways)
        wait("The route server of FOSSGIS") // there are no roads on this phone
        picture(name + "_offer")
        onNodeWithText("No").performClick()
        wait("Arrival")
        onNodeWithText("End").performClick()
        waitForIdle()
        assertNull(model.navigator.route)
        assertTrue(there("Where to?"))
    }

    @Test fun trip() = trip(false, name = "trip")
    @Test fun tripOnItsSide() = trip(true, listOf(DpRect(0.dp, 180.dp, 34.dp, 220.dp)), "trip_wide")

    @Test fun onItsSide() = screen(true, listOf(DpRect(826.dp, 180.dp, 860.dp, 220.dp))) { _, s ->
        act { phone.drive(12.0) }
        wait("mph")
        repeat(3) { act { s.surface.events.frame() } }
        picture("wide")
        onNodeWithContentDescription("Menu").performClick()
        wait("On the map and the gauge")
        picture("wide_menu")
    }

    @Test fun replay() = screen { model, _ ->
        val rows = lines.filter { !it.startsWith("#") }.take(200).mapIndexed { i, l -> l.split(" ").let { listOf("${1_800_000_000_000 + i * 1000}", it[0], it[1], "13.0", "0", "40") + Drives.CAR.map { "" } }.joinToString(",") }
        val drive = Drive(rows.joinToString("\n"))
        act { assertTrue(model.play(drive)) }
        wait("Replay")
        picture("replay")
        onNodeWithText("1x").performClick()
        assertEquals(2, model.replay!!.pace)
        onNodeWithContentDescription("Pause").performClick()
        assertTrue(!model.replay!!.runs(ticks()))
        onNodeWithContentDescription("Place in the drive").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(0.5, model.replay!!.let { it.at(ticks()) / it.seconds }, 0.02)
        onNodeWithContentDescription("Stop").performClick()
        waitForIdle()
        assertNull(model.replay)
    }
}
