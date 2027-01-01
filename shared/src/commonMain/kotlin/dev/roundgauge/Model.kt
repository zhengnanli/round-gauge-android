package dev.roundgauge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.roundgauge.link.CarData
import dev.roundgauge.link.Encode
import dev.roundgauge.link.FromGauge
import dev.roundgauge.link.GaugeLink
import dev.roundgauge.link.Message
import dev.roundgauge.link.Note
import dev.roundgauge.link.Radio
import dev.roundgauge.map.Area
import dev.roundgauge.map.GaugeMap
import dev.roundgauge.map.MapFiles
import dev.roundgauge.map.MapNet
import dev.roundgauge.map.Square
import dev.roundgauge.map.Theme
import dev.roundgauge.map.Tiles
import dev.roundgauge.nav.DemoDrive
import dev.roundgauge.nav.Drive
import dev.roundgauge.nav.Drives
import dev.roundgauge.nav.Fix
import dev.roundgauge.nav.METERS_PER_DEGREE
import dev.roundgauge.nav.Moment
import dev.roundgauge.nav.Navigator
import dev.roundgauge.nav.Playback
import dev.roundgauge.nav.Point
import dev.roundgauge.nav.Roads
import dev.roundgauge.nav.Route
import dev.roundgauge.nav.Router
import dev.roundgauge.nav.Sun
import dev.roundgauge.nav.Track
import dev.roundgauge.nav.Zoom
import dev.roundgauge.nav.radians
import dev.roundgauge.resources.Res
import dev.roundgauge.search.Finder
import dev.roundgauge.search.Place
import dev.roundgauge.search.Places
import dev.roundgauge.search.Query
import dev.roundgauge.ui.Downloads
import kotlin.math.abs
import kotlin.math.cos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.IOException

/** Follows the car, finds the way, and sends the position to the gauge, also while the phone is locked. All of it on the main thread. */
class Model(val phone: Phone, private val scope: CoroutineScope) : GaugeLink.Events, Locator.Events, Navigator.World {
    /** What each phone does in its own way */
    interface Phone {
        val name: String
        val width: Double // the shorter side of the screen, in dp
        val radio: Radio
        val locator: Locator
        val voice: Voice
        val roads: Roads
        val downloads: Downloads? get() = null
        fun turn(route: Route?, goal: String, model: Model) // the next turn, for the card or the note of the phone, and for a watch. null: no route
    }

    private val locator = phone.locator
    val downloads = phone.downloads
    val link = GaugeLink(phone.radio, scope, phone.name, this)
    val finder = Finder(scope)
    val drives = Drives()
    val navigator = Navigator(scope, Router(phone.roads), phone.voice, this)
    val area = Area(scope, MapNet::part, MapNet::file, Query.Companion::split)
    var files by mutableStateOf(MapFiles()); private set
    var tiles = tiles(); private set
    val gaugeMap = GaugeMap(scope, link::ask, link::send) { link.send(Message.ROAD, Encode.road(it)) }

    override var fix by mutableStateOf<Fix?>(null); private set
    var reading by mutableStateOf<Reading?>(null); private set // the last one of the GPS receiver, for the page "GPS" and the sign on the map
    var permission by mutableStateOf(locator.problem); private set
    var car by mutableStateOf<CarData?>(null); private set
    override var miles by mutableStateOf(Settings.flag("miles", usesMiles)); private set
    var chosenTheme by mutableStateOf(Settings.text("theme", "Vice")); private set
    var autoTheme by mutableStateOf(Settings.flag("autoTheme", false)); private set
    var theme by mutableStateOf(Theme.named(chosenTheme)); private set
    var closer by mutableStateOf(Settings.number("closer", 0.0).coerceAtLeast(-Zoom.MOST)); private set // zoom levels closer than usual, on the phone and on the gauge
    var mustang by mutableStateOf(Settings.flag("mustang", false)); private set
    var records by mutableStateOf(Settings.flag("drives", true)); private set
    var home by mutableStateOf(place("Home", "", "home")); private set
    var parked by mutableStateOf(place("My car", "Parked" + (Settings.text("parkAt", "").toLongOrNull()?.let { " " + LocalTime.at(it).short(miles) } ?: ""), "park")); private set // the car, since the gauge lost its power
    var staysOn by mutableStateOf(false); private set // the screen
    var asked by mutableStateOf<Asked?>(null) // by another app: something to search for
    var track by mutableStateOf<Track?>(null) // from another app

    /** go: start at once */
    data class Asked(val text: String, val go: Boolean = false)

    // Who moves the car: the locator, or one of these
    var replay by mutableStateOf<Playback?>(null); private set
    var show by mutableStateOf<Show?>(null); private set
    val shows get() = replay != null || show != null
    override val demo get() = show?.fromGauge == true

    /** A demo. startsIn: seconds until the drive of the gauge begins */
    data class Show(val fromGauge: Boolean, val startsIn: Int = 0)

    private var visible = false
    private var pace: Locator.Pace? = null
    private var busyAt = ticks()
    private var usedAt = ticks() // the last time with a drive, a route or the gauge: the screen stays on for these
    private var lookUntil = 0L
    private var goodAt = NEVER
    private var carAt = NEVER
    private var clockAt = 0L
    private var scaleSent = 0
    private var between: Job? = null
    private var sanFrancisco = emptyList<String>()
    private val minute = Minute()
    private val writer = CoroutineScope(Dispatchers.Default.limitedParallelism(1)) // for the files of the drives. It ends with the process

    fun open() {
        locator.open(this)
        link.open()
        area.clean()
        openFiles()
        fix = last()
        scope.launch { sanFrancisco = Res.readBytes("files/san_francisco.txt").decodeToString().lines() }
        scope.launch { MapFiles.version.collect { if (it > 0) { files = MapFiles(); tiles = tiles(); openFiles() } } }
        scope.launch { while (isActive) { look(); delay(5000) } }
        rest()
    }

    fun close() {
        player?.cancel()
        phone.voice.silence()
        link.close()
        writer.launch { drives.close() }
    }

    /** After the user may have copied files */
    fun lookForFiles() { scope.launch { val now = MapFiles(); if (now.packs != files.packs) { files = now; tiles = tiles(); openFiles() } } }

    private fun tiles() = Tiles(files.maps, MapNet::square)

    private fun openFiles() {
        finder.open(files.places)
        navigator.roads = files.routes.map { it.toString() }
        gaugeMap.open(tiles)
        areaName = null
        scope.launch { areas = finder.areas() }
    }

    fun visible(yes: Boolean) {
        visible = yes
        if (yes) { usedAt = ticks(); locator.set(pace ?: return) } else link.look(false) // set() asks for the permission
        rest()
    }

    // Position

    override fun changed() {
        permission = locator.problem
        rest()
    }

    override fun stirred() {
        lookUntil = ticks() + 60_000
        rest()
    }

    private fun last() = locator.last()?.let { Fix(it.place.lat, it.place.lon, 0.0, 0.0, ticks()) }

    override fun moved(r: Reading) {
        val now = ticks()
        if (r.exact) reading = r
        if (shows) return
        val accuracy = r.gps.accuracy ?: 0.0
        minute.came(accuracy)
        // Cell towers and Wi-Fi can be wrong by a kilometer: they only fill a gap, and a longer one the less exact they are
        val sure = r.exact && accuracy <= 60
        if (!sure && now - goodAt < if (accuracy < 60) 10_000 else 60_000) return
        if (!sure && accuracy > 60 && navigator.drives) return // it would look like the wrong way, and ask for a new route
        if (sure) goodAt = now
        val speed = r.gps.speed ?: 0.0
        val bearing = r.gps.course?.takeIf { speed > 1.2 } ?: fix?.bearing ?: 0.0 // standing still it is noise
        take(Fix(r.place.lat, r.place.lon, bearing, speed, now), accuracy)
        if (!sure || !records) return
        val f = fix ?: return
        val limit = navigator.limit
        val car = car?.takeIf { now - carAt < 3000 }?.values
        writer.launch { try { drives.add(now(), Moment(f.lat, f.lon, speed, f.bearing), limit, car) } catch (e: IOException) { log("The drive: ${e.message}") } }
    }

    private fun take(raw: Fix, accuracy: Double) {
        var f = navigator.moved(raw, accuracy)
        gaugeMap.place(f.lat, f.lon)
        if (f.route == null) { // on the nearest road, as the gauge does
            val (east, south) = gaugeMap.toRoad(f.bearing)
            val m = gaugeMap.metersPerUnit / METERS_PER_DEGREE
            f = f.copy(lat = f.lat - south * m, lon = f.lon + east * m / cos(f.lat.radians))
        }
        fix = f
        between?.cancel()
        // On a route the phone knows the curve ahead: five positions a second let the gauge follow it
        if (link.isReady && f.route != null && f.speed > 0.5) between = scope.launch {
            while (true) {
                delay(200)
                val now = ticks()
                if (now - f.at > 1900) break
                val p = f.now(now)
                link.send(Message.POSITION, position(f.copy(lat = p.lat, lon = p.lon, bearing = p.bearing)))
            }
        }
        link.send(Message.POSITION, position(f))
        if (link.isReady) minute.sent()
        gaugeMap.moved(f.lat, f.lon)
        area(f)
        sendZoom()
        rest()
    }

    private var areas = emptyList<Place>()
    private var areaName: String? = null

    /** The name of the area, as a note on the gauge when the car comes into another one */
    private fun area(f: Fix) {
        if (areas.isEmpty()) return
        val now = Places.areaAt(areas, f.point)
        val first = areaName == null
        if (now?.name.orEmpty() == areaName) return
        areaName = now?.name.orEmpty()
        if (!first && now != null) note(Note.AREA, now.name, if (now.detail == "Neighbourhood") "Neighborhood" else now.detail)
    }

    /** Parked, with the gauge off and the screen on something else, the position rests. Where the phone can wake the app when it moves, it is off until then. */
    private fun rest() {
        val now = ticks()
        val f = fix
        val driving = locator.restsParked && f != null && f.speed > 2 && now - goodAt < 15_000 // without a signal the last speed says nothing
        if (link.isReady || navigator.route != null || shows || driving) { busyAt = now; usedAt = now }
        if (visible) busyAt = now
        val idle = now - busyAt
        val want = when {
            idle <= REST_AFTER -> Locator.Pace.FAST
            locator.restsParked && (now < lookUntil || idle <= DRIVE_ENDS) -> Locator.Pace.LOOK
            else -> Locator.Pace.OFF
        }
        staysOn = now - usedAt < REST_AFTER
        if (want == pace) return
        log("The position: $want")
        pace = want
        locator.set(want)
        link.rest(want != Locator.Pace.FAST)
        if (want == Locator.Pace.OFF) writer.launch { drives.close() } // no position comes that would end it
    }

    private fun look() {
        val now = ticks()
        if (car != null && now - carAt > 5000) car = null
        if (link.isReady && now - clockAt > 600_000) sendClock() // also after a change of the time zone
        permission = locator.problem
        minute.line(visible)?.let { if (pace != Locator.Pace.OFF) log(it) }
        lightOrDark()
        rest()
    }

    /** The last position was an exact one, or none is needed */
    val sure get() = shows || ticks() - goodAt < 10_000

    // The gauge

    override fun send(type: Message, data: ByteArray) = link.send(type, data)

    override fun ready(yes: Boolean) {
        gaugeMap.start(yes)
        if (yes) { sendAll(); rest(); return }
        car = null
        park()
        if (demo) endShow(tell = false)
    }

    override fun lost() {
        gaugeMap.start(true)
        sendAll()
    }

    override fun onCard(square: Square, there: Boolean) = gaugeMap.answer(square, there)
    override fun taken(square: Square) { gaugeMap.taken(square); minute.square() }

    private fun sendAll() {
        sendClock()
        link.send(Message.UNITS, Encode.units(miles))
        link.send(Message.CAR, Encode.car(mustang))
        sendHome()
        sendColors()
        sendDrive()
    }

    private fun position(f: Fix) = Encode.position(f.lat, f.lon, f.bearing, f.speed, f.pace.takeIf { shows })

    private fun sendDrive() {
        scaleSent = 0
        sendZoom()
        navigator.sendAll(again = true)
        val f = fix ?: return
        if (ticks() - f.at > 10_000) return
        link.send(Message.POSITION, position(f))
        gaugeMap.moved(f.lat, f.lon)
    }

    private fun sendClock() {
        clockAt = ticks()
        link.send(Message.CLOCK, Encode.clock())
        link.send(Message.DATE, Encode.date())
    }

    private fun sendColors() = link.send(Message.COLORS, Theme.named(chosenTheme).let { if (autoTheme) theme else it }.forGauge())
    private fun sendHome() = link.send(Message.HOME, Encode.home(home?.let { Point(it.lat, it.lon) }))

    /** The gauge shows as much ground as the phone does while its map follows the car */
    private fun sendZoom() {
        val f = fix ?: return
        if (!link.isReady) return
        val scale = Zoom.forGauge(f, closer, phone.width, demo)
        if (abs(scale - scaleSent) < 0.02 * scale) return
        scaleSent = scale
        link.send(Message.ZOOM, Encode.zoom(scale))
    }

    /** Over the face of the gauge. An empty title ends it */
    fun note(kind: Note, title: String, detail: String) { link.send(Message.NOTE, Encode.note(kind, title, detail) ?: return) }

    override fun says(data: ByteArray) {
        when (val what = FromGauge.read(data)) {
            is FromGauge.Car -> { car = what.car.takeIf { !it.isEmpty }; carAt = ticks() }
            is FromGauge.Units -> { miles = what.miles; Settings.set("miles", miles) }
            is FromGauge.Theme -> takeTheme(what.name)
            is FromGauge.Demo -> gaugeShows(what)
            FromGauge.DemoEnded -> { endShow(tell = false); sendColors(); sendDrive() } // the gauge has forgotten the drive
            FromGauge.WantsGas -> findGas()
            is FromGauge.Paired, null -> {}
        }
    }

    /** The car stands here: the gauge has lost its power */
    private fun park() {
        val f = fix ?: return
        if (shows || f.speed > 3 || ticks() - f.at > 60_000 || !sure) return // the link was lost during the drive
        val at = now()
        parked = Place("My car", "Parked " + LocalTime.at(at).short(miles), f.lat, f.lon)
        Settings.set("parkLat", f.lat.toString())
        Settings.set("parkLon", f.lon.toString())
        Settings.set("parkAt", at.toString())
    }

    /** The driver tapped the note "Low fuel" on the gauge */
    private fun findGas() {
        val f = fix ?: return
        scope.launch {
            val near = finder.nearest("gas station", f.point)
            if (near != null) navigator.go(near, start = true) else note(Note.AREA, "No gas station found", "")
        }
    }

    // The choices of the driver

    fun miles(yes: Boolean) {
        miles = yes
        Settings.set("miles", yes)
        link.send(Message.UNITS, Encode.units(yes))
    }

    /** The arrow or the Mustang, also on the gauge */
    fun mustang(yes: Boolean) {
        mustang = yes
        Settings.set("mustang", yes)
        link.send(Message.CAR, Encode.car(yes))
    }

    fun records(yes: Boolean) {
        records = yes
        Settings.set("drives", yes)
        if (!yes) writer.launch { drives.close() }
    }

    fun theme(name: String) {
        chosenTheme = name
        Settings.set("theme", name)
        autoTheme(false)
    }

    /** A light theme by day and a dark one by night */
    fun autoTheme(yes: Boolean) {
        autoTheme = yes
        Settings.set("autoTheme", yes)
        lightOrDark()
    }

    private var themeOfShow: Theme? = null

    private fun lightOrDark() {
        val chosen = Theme.named(chosenTheme)
        val f = fix
        val now = themeOfShow ?: if (!autoTheme) chosen else chosen.at(day = if (f == null) LocalTime.now().hour in 7..17 else Sun.isUp(now(), f.lat, f.lon))
        if (now == theme) return
        theme = now
        if (!demo) sendColors()
    }

    private var themeTapped: Job? = null

    /** A tap on the map of the gauge; the next one may come soon */
    private fun takeTheme(name: String) {
        themeTapped?.cancel()
        if (Theme.named(name).name == name) themeTapped = scope.launch { delay(600); theme(name) }
    }

    fun closer(by: Double) {
        closer = by.coerceIn(-Zoom.FARTHEST, Zoom.MOST)
        Settings.set("closer", closer)
        sendZoom()
    }

    fun home(p: Place?) {
        home = p?.let { Place("Home", "", it.lat, it.lon) }
        Settings.set("homeLat", p?.lat?.toString())
        Settings.set("homeLon", p?.lon?.toString())
        sendHome()
    }

    private fun place(name: String, detail: String, key: String): Place? =
        Place(name, detail, Settings.text(key + "Lat", "").toDoubleOrNull() ?: return null, Settings.text(key + "Lon", "").toDoubleOrNull() ?: return null)

    // The replay of a drive, and the demos

    private var player: Job? = null
    private var way: DemoDrive? = null

    /** False: there is nothing to see */
    fun play(d: Drive): Boolean {
        val way = d.replay() ?: return false
        stopShow()
        navigator.end()
        writer.launch { drives.close() }
        this.way = way
        replay = Playback(way.seconds, ticks())
        goOn()
        return true
    }

    /** The driver moves the replay, stops it, or changes its speed */
    fun control(change: Playback.(ms: Long) -> Playback) {
        replay = replay?.change(ticks()) ?: return
        goOn()
    }

    private fun goOn() {
        player?.cancel()
        player = scope.launch {
            while (true) {
                val now = ticks()
                val p = replay ?: break
                val m = way?.at(p.at(now)) ?: break
                take(Fix(m.lat, m.lon, m.bearing, m.speed, now, pace = p.speed(now)), 0.0)
                delay(p.untilNext(now))
            }
        }
    }

    /** The demo of the app: through San Francisco, or along the route on the screen. kmh: 0: of a car. wrong: how often it leaves the route, for tests */
    fun demo(route: Boolean = navigator.route != null, kmh: Int = 0, wrong: Int = 0) {
        if (sanFrancisco.isEmpty()) { scope.launch { delay(100); demo(route, kmh, wrong) }; return } // the app has just started
        val r = navigator.route.takeIf { route }
        stopShow()
        if (r != null) navigator.begin()
        val way = if (r != null) DemoDrive.along(r, kmh / 3.6) else DemoDrive.read(sanFrancisco)
        show = Show(fromGauge = false)
        val began = ticks()
        var left = wrong
        player = scope.launch {
            while (true) {
                val now = ticks()
                val m = way.at((now - began) / 1000.0)
                val to = navigator.route
                // Straight on at the turn, until a new route is there
                if (left > 0 && to != null && to.step in 1..<to.steps.size && to.toStep < 5) {
                    left--
                    return@launch wrongWay(to, m.speed)
                }
                take(Fix(m.lat, m.lon, m.bearing, m.speed, now), 0.0)
                delay(1000)
            }
        }
    }

    private suspend fun wrongWay(old: Route, speed: Double) {
        val from = old.on
        val began = ticks()
        while (navigator.route === old) {
            val now = ticks()
            take(Fix(from.lat, from.lon, from.bearing, speed, began).now(minOf(now, began + 60_000)).let { Fix(it.lat, it.lon, it.bearing, speed, now) }, 0.0)
            delay(1000)
        }
    }

    fun stopShow() {
        if (demo) return endShow(tell = true)
        val was = shows
        player?.cancel()
        way = null
        replay = null
        show = null
        if (was) back()
    }

    /** At once, not after the next signal */
    private fun back() {
        fix = last()
        fix?.let { gaugeMap.moved(it.lat, it.lon) }
        lightOrDark()
    }

    private var showNotBefore = 0L
    private var showRoute: Route? = null

    /** The gauge says where the car of its demo is. The phone shows the same drive, unless it does something else. */
    private fun gaugeShows(d: FromGauge.Demo) {
        gaugeShowedAt = ticks()
        if (!demo && (shows || navigator.goal != null || ticks() < showNotBefore) || sanFrancisco.isEmpty()) return
        show = Show(fromGauge = true, startsIn = d.startsIn)
        if (navigator.route == null && d.part < 0.9) // the first drive, or the next one
            showRoute = Route.read(sanFrancisco, GOAL).also { r -> navigator.show(r, r.line.last().let { Place(GOAL, "", it.lat, it.lon) }) }
        themeOfShow = Theme.named(d.theme).takeIf { it.name == d.theme }
        lightOrDark()
        val r = showRoute ?: return
        val p = r.at(d.part * r.length)
        take(Fix(p.lat, p.lon, p.bearing, d.speed, ticks()), 0.0)
    }

    private var gaugeShowedAt = NEVER

    /** The demo of the gauge: all its faces, with a simulated car */
    val gaugeShowsDemo get() = ticks() - gaugeShowedAt < 3000

    fun showOnGauge(on: Boolean) { if (on) link.send(Message.DEMO, Encode.demo(true)) else endShow(tell = true) }

    /** tell: the gauge does not know it yet */
    private fun endShow(tell: Boolean) {
        gaugeShowedAt = NEVER
        if (tell) { link.send(Message.DEMO, Encode.demo(false)); showNotBefore = ticks() + 3000 }
        if (!demo) return
        show = null
        showRoute = null
        themeOfShow = null
        navigator.end()
        back()
    }

    override fun changed(route: Route?, goal: String) = phone.turn(route, goal, this)

    private companion object {
        const val NEVER = -1_000_000L
        const val REST_AFTER = 180_000L // the position goes on so long after the gauge has gone: it may come back during a drive
        const val DRIVE_ENDS = 330_000L // after the rest that ends a drive: a shorter stop does not cut it in two
        const val GOAL = "The Marina"
    }
}
