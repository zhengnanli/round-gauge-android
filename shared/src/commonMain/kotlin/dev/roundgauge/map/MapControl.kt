package dev.roundgauge.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.roundgauge.Internet
import dev.roundgauge.Model
import dev.roundgauge.Settings
import dev.roundgauge.assets
import dev.roundgauge.fixed
import dev.roundgauge.flag
import dev.roundgauge.log
import dev.roundgauge.nav.Motion
import dev.roundgauge.nav.Point
import dev.roundgauge.nav.Route
import dev.roundgauge.nav.Track
import dev.roundgauge.nav.Zoom
import dev.roundgauge.search.Place
import dev.roundgauge.set
import dev.roundgauge.ticks
import dev.roundgauge.ui.Marks
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the map shows: the car, the way, the places; and where its camera is. On the main thread. */
class MapControl(private val model: Model, private val scope: CoroutineScope, private val marks: Marks) : MapSurface.Events {
    var follows by mutableStateOf(true); private set // the map goes along with the car
    var northUp by mutableStateOf(Settings.flag("north", false)); private set
    var chosen by mutableStateOf<Place?>(null); private set // on the map or in the search
    var track by mutableStateOf<Track?>(null); private set  // the way in a file of another app
    var missing by mutableStateOf(false); private set       // the phone has no map of a part of the screen
    var online by mutableStateOf(false); private set        // the map there comes from the internet
    var touched by mutableIntStateOf(0); private set        // counts the taps on the map
    var car by mutableStateOf<Car?>(null); private set      // drawn over the map while it follows; null: the map draws it, or there is none

    data class Car(val x: Double, val y: Double, val turn: Double)

    private val navigator = model.navigator
    private var surface: MapSurface? = null
    private var styled = false
    private var wide = false
    private var left = 0.0
    private var right = 0.0

    fun open(s: MapSurface) {
        surface = s
        styled = false
        s.hear(this)
        s.jump(39.5, -98.35, 3.0, 0.0)
        room(wide, left, right)
        wanted = null
        style()
    }

    fun close() { surface = null }

    /** left, right: what the panels cover while the phone lies on its side */
    fun room(wide: Boolean, left: Double, right: Double) {
        this.wide = wide
        this.left = left
        this.right = right
        resized()
    }

    override fun resized() {
        val s = surface ?: return
        s.room(left, s.height * LOW, right)
        changed = true
    }

    // The style

    private data class Look(val theme: Theme, val maps: List<okio.Path>, val online: Boolean)
    private var wanted: Look? = null
    private var mustang: Boolean? = null

    /** After a new theme, new maps, or another rule for the internet */
    fun style() {
        val look = Look(model.theme, model.files.maps, Internet.allowsMap)
        if (look == wanted) return
        wanted = look
        styled = false
        surface?.style(MapStyle.json(look.maps, look.theme, look.online).replace("asset://", assets))
    }

    override fun styled() {
        val s = surface ?: return
        val look = wanted ?: return
        scope.launch {
            for ((name, picture) in marks.signs()) s.picture(name, picture)
            if (look != wanted || s !== surface) return@launch // another style came meanwhile
            s.picture("goal", marks.goal(look.theme))
            styled = true
            mustang = null
            homeShown = null
            goalShown = null
            routeShown = null
            trackShown = null
            offered = null
            marked = null
            looked = null
            online = false
            carInMap = false
            changed = true
            slowAt = 0
            log("Map: theme ${look.theme.name}, ${look.maps.size} map files")
        }
    }

    // What lies on the map

    private var homeShown: Place? = null
    private var homeKnown = false
    private var goalShown: List<Place>? = null
    private var trackShown: Track? = null

    private fun put(source: String, features: List<String>) = surface?.put(source, features.joinToString(",", "{\"type\":\"FeatureCollection\",\"features\":[", "]}"))

    private fun place(lat: Double, lon: Double, properties: String = "") =
        "{\"type\":\"Feature\",\"properties\":{$properties},\"geometry\":{\"type\":\"Point\",\"coordinates\":[${lon.fixed(7)},${lat.fixed(7)}]}}"

    private fun line(points: List<Point>, properties: String = "") = if (points.size < 2) null else
        "{\"type\":\"Feature\",\"properties\":{$properties},\"geometry\":{\"type\":\"LineString\",\"coordinates\":${points.joinToString(",", "[", "]") { "[${it.lon.fixed(7)},${it.lat.fixed(7)}]" }}}}"

    private fun showPlaces() {
        if (mustang != model.mustang) { mustang = model.mustang; surface?.picture("driver", marks.car(model.mustang)) }
        val home = model.home
        if (home != homeShown || !homeKnown) { homeShown = home; homeKnown = true; put(MapStyle.HOME, listOfNotNull(home?.let { place(it.lat, it.lon) })) }
        val goals = navigator.stops + listOfNotNull(navigator.goal, chosen)
        if (goals != goalShown) { goalShown = goals; put(MapStyle.GOAL, goals.map { place(it.lat, it.lon) }) }
        if (track !== trackShown) { trackShown = track; put(MapStyle.TRACK, track?.pieces.orEmpty().mapNotNull { line(it) }) }
    }

    fun choose(p: Place?, zoom: Double = 15.5) {
        chosen = p
        if (p == null) return
        follows = false
        followed = false
        wake()
        surface?.fly(p.lat, p.lon, zoom, 0.0)
    }

    fun show(t: Track?) {
        track = t
        chosen = null
        if (t != null) fit(t.pieces.flatten())
    }

    private fun fit(points: List<Point>) = fit(Squares(points.minOf { it.lat }, points.minOf { it.lon }, points.maxOf { it.lat }, points.maxOf { it.lon }))

    fun fit(area: Squares) {
        val s = surface ?: return
        follows = false
        followed = false
        wake()
        if (wide) s.fit(area, left + 40, 40.0, 90.0, 40.0) else s.fit(area, 50.0, 130.0, 70.0, min(330.0, s.height * 0.42))
    }

    val area get() = surface?.area
    val middle get() = surface?.middle?.let { Point(it.lat, it.lon) }

    // The route

    private var routeShown: Route? = null
    private var doneShown = -1.0
    private var cut = -1.0 // the route is in two pieces, and only the short one near the car changes often
    private var routeAt = 0L
    private var offered: List<Route>? = null
    private var taken: Route? = null
    private var overview = false // all routes are on the screen until "Start"

    private fun showRoute(now: Long) {
        val r = navigator.route
        if (r == null) {
            if (routeShown != null) for (s in listOf(MapStyle.ROUTE, MapStyle.AFTER, MapStyle.DRIVEN)) put(s, emptyList())
            routeShown = null
            return
        }
        if (r !== routeShown) { routeShown = r; doneShown = -1.0; cut = -1.0 }
        // Where the car is on the screen now: the driven part goes at once
        val on = model.fix?.takeIf { it.route === r }
        val done = if (on == null) r.done else (on.done + on.speed * on.pace * min(2.0, (now - on.at) / 1000.0)).coerceIn(0.0, r.length)
        if (abs(done - doneShown) < 1) return
        doneShown = done
        if (done > cut - 300 && cut < r.length || done < cut - 3 * NEAR_M) {
            cut = min(r.length, done + NEAR_M)
            put(MapStyle.DRIVEN, listOfNotNull(line(r.between(0.0, cut)))) // up to the car it shows, the rest is under the route
            put(MapStyle.AFTER, listOfNotNull(line(r.between(cut, r.length))))
        }
        var piece = r.between(done, cut)
        if (on != null && !navigator.preview && piece.isNotEmpty()) Point(motion.lat, motion.lon).let { if (Route.meters(it, piece[0]) < 60) piece = listOf(it) + piece.drop(1) }
        put(MapStyle.ROUTE, listOfNotNull(line(piece)))
    }

    private fun Route.between(from: Double, to: Double): List<Point> =
        if (to - from < 0.5) emptyList() else listOf(drawnAt(from).point) + drawn.filter { it.along > from && it.along < to }.map { Point(it.lat, it.lon) } + drawnAt(to).point

    /** The other routes, and the time on each */
    private fun showOptions() {
        val s = surface ?: return
        val all = navigator.options
        val now = navigator.route
        if (overview && !navigator.preview) { overview = false; if (now != null) follows = true }
        val old = offered
        if (all === old && now === taken) return
        offered = all
        taken = now
        val colors = navigator.colors(model.theme)
        all.forEachIndexed { i, r -> s.picture("time$i", marks.time(Route.time(r.seconds), colors[i], model.theme)) }
        put(MapStyle.OTHERS, all.mapIndexedNotNull { i, r -> if (r === now) null else line(r.drawn.map { Point(it.lat, it.lon) }, "\"route\":$i,\"color\":\"${colors[i]}\"") })
        put(MapStyle.TIMES, all.mapIndexed { i, r -> own(r, all).let { place(it.lat, it.lon, "\"route\":$i,\"image\":\"time$i\"") } })
        if (all.isEmpty() || !navigator.preview || all.firstOrNull() === old?.firstOrNull()) return
        fit(all.flatMap { it.line })
        overview = true
    }

    /** The place on a route that is the farthest from the others, for its time */
    private fun own(r: Route, all: List<Route>): Point {
        val others = all.filter { it !== r }.flatMap { o -> (0..200).map { o.at(o.length * it / 200).point } }
        if (others.isEmpty()) return r.at(r.length / 2).point
        return (1..<40).map { r.at(r.length * it / 40).point }.maxBy { p -> others.minOf { Route.meters(p, it) } }
    }

    // The signs of the wide view: the squares of zoom 12 on the screen. Closer, the map files have them

    private var marked: List<Int>? = null

    private fun showMarks() {
        val s = surface ?: return
        if (s.zoom < MapStyle.WIDE || s.zoom >= 14) return
        val b = s.area
        val x = Squares.column(b.west, 12)..Squares.column(b.east, 12)
        val y = Squares.row(b.north, 12)..Squares.row(b.south, 12)
        val now = listOf(x.first, x.last, y.first, y.last)
        if (now == marked || x.isEmpty() || y.isEmpty() || x.count() * y.count() > 60) return
        marked = now
        scope.launch {
            val all = model.finder.marks(x, y)
            if (now == marked && styled) put(MapStyle.MARKS, all.map { place(it.lat, it.lon, "\"sign\":\"${it.sign}\",\"order\":${-TileEncoder.BLIPS.indexOf(it.sign)}") })
        }
    }

    // Where the phone has no map, the one from the internet. MapLibre keeps what it loaded

    private var looked: List<Int>? = null

    private fun showOnline() {
        val s = surface ?: return
        val b = s.area
        val near = s.zoom >= MapStyle.NET_ZOOM
        val x = listOf(Squares.column(b.west, 14), Squares.column(b.east, 14))
        val y = listOf(Squares.row(b.north, 14), Squares.row(b.south, 14))
        val now = if (near) x + y else emptyList()
        if (now == looked) return
        looked = now
        scope.launch {
            // Nine points of the screen
            val here = !near || (0..<9).all { k -> model.tiles.onPhone(x[0] + (x[1] - x[0]) * (k % 3) / 2, y[0] + (y[1] - y[0]) * (k / 3) / 2) }
            if (now != looked || !styled) return@launch
            missing = !here
            if (wanted?.online != true || online == !here) return@launch
            online = !here
            s.show(MapStyle.NET, !here)
        }
    }

    // The car and the camera

    private val motion = Motion()
    private var zoom = 16.6
    private var frameAt = ticks()
    private var drawnAt = 0L // the last picture
    private var slowAt = 0L
    private var zoomedAt = -10_000L
    private var leftAt = -10_000L
    private var changed = true // draw again although the car stands
    private var followed = false
    private var shown: Shown? = null

    private class Shown(val lat: Double, val lon: Double, val bearing: Double, val zoom: Double)

    /** The next frame comes soon again */
    private fun wake() {
        drawnAt = ticks()
        changed = true
        surface?.still(false)
    }

    override fun frame() {
        val s = surface ?: return
        val now = ticks()
        val dt = min(0.25, (now - frameAt) / 1000.0)
        frameAt = now
        if (follows && !followed && model.fix != null) { resetZoom(); zoom = max(12.8, s.zoom); wake(); followed = true }
        if (!follows) followed = false
        s.fingers(all = !followed)
        if (now - slowAt > 250 && styled) {
            slowAt = now
            showPlaces()
            showOptions()
            showMarks()
            showOnline()
            s.still(now - drawnAt > 1000 && car?.let { followed } != false)
        }
        val fix = model.fix
        if (fix != null) motion.step(fix, now, dt)
        if (styled && now - routeAt > 200) { routeAt = now; showRoute(now) }
        if (fix != null) { if (followed) follow(s, now, dt) else if (styled) showCarInMap(s, now) }
    }

    /** The camera goes with the car. The arrow stands still on the screen, over the map */
    private fun follow(s: MapSurface, now: Long, dt: Double) {
        if (pinching) changed = true
        else zoom += (Zoom.usual(model.fix!!.speed, model.demo) + model.closer - zoom) * (1 - exp(-dt / if (now - zoomedAt < 1500) 0.15 else 1.5))
        // Under half a dp nobody sees it, and each picture costs battery
        if (changed || moved(s) > 0.4) {
            changed = false
            drawnAt = now
            shown = Shown(motion.lat, motion.lon, motion.bearing, zoom)
            s.jump(motion.lat, motion.lon, zoom, if (northUp) 0.0 else motion.bearing)
            val here = Car((left + s.width - right) / 2, s.height * (1 + LOW) / 2, if (northUp) motion.bearing else 0.0)
            if (car?.let { it.x == here.x && it.y == here.y && abs(it.turn - here.turn) < 0.5 } != true) car = here
        }
        if (carInMap) { carInMap = false; put(MapStyle.CAR, emptyList()) }
    }

    /** How far the picture would move at its rim, in dp */
    private fun moved(s: MapSurface): Double {
        val old = shown ?: return Double.MAX_VALUE
        val far = max(s.width, s.height) * 0.7
        val turn = abs((motion.bearing - old.bearing + 540) % 360 - 180)
        return Route.meters(Point(motion.lat, motion.lon), Point(old.lat, old.lon)) / Zoom.metersPerPoint(motion.lat, zoom) +
            turn * PI / 180 * far * (if (northUp) 0.05 else 1.0) + abs(zoom - old.zoom) * 0.7 * far
    }

    private var carInMap = false // the arrow is a part of the map, not a view over it
    private var drawnInMap = Shown(0.0, 0.0, 0.0, 0.0)
    private var placedAt = 0L
    private var pictures = -1L // of the map, when it had its own arrow; -1: not yet

    /** While the driver moves the map: then the arrow moves with it exactly */
    private fun showCarInMap(s: MapSurface, now: Long) {
        val far = Route.meters(Point(motion.lat, motion.lon), Point(drawnInMap.lat, drawnInMap.lon)) / Zoom.metersPerPoint(motion.lat, s.zoom)
        if (!carInMap || far > 0.4 || abs(motion.bearing - drawnInMap.bearing) > 0.5) {
            put(MapStyle.CAR, listOf(place(motion.lat, motion.lon, "\"bearing\":${motion.bearing.fixed(2)}")))
            drawnInMap = Shown(motion.lat, motion.lon, motion.bearing, 0.0)
            drawnAt = now
        }
        if (!carInMap) { carInMap = true; placedAt = now; pictures = -1 }
        if (car == null) return
        // Until the map draws its own arrow, this one goes along
        val at = s.screen(motion.lat, motion.lon)
        if (pictures < 0 && s.hits(at.x, at.y, 1.0, listOf(MapStyle.CAR)).isNotEmpty()) pictures = s.pictures
        val away = at.x !in 0.0..s.width || at.y !in 0.0..s.height
        car = if (away || pictures >= 0 && s.pictures - pictures >= 3 || now - placedAt > 400) null else Car(at.x, at.y, motion.bearing - s.bearing)
    }

    // The fingers and the buttons

    private var pinching = false
    private var zoomBefore = 0.0

    /** The map stays where the finger puts it */
    override fun dragged() {
        if (!follows || pinching) return
        leftAt = ticks()
        follows = false
        followed = false
        overview = false
        wake()
    }

    /** It stays with the car, and the gauge takes the new zoom too */
    override fun pinch(scale: Double) {
        if (!pinching) {
            if (model.fix == null || !follows && ticks() - leftAt > 400) return // the first finger of two may have dragged a little
            pinching = true
            zoomBefore = surface?.zoom ?: return
            follows = true
            followed = true
        }
        zoom = (zoomBefore + log2(scale)).coerceIn(3.0, 19.0)
        wake()
    }

    override fun pinched() {
        if (!pinching) return
        pinching = false
        model.closer(zoom - usual)
        wake()
    }

    private val usual get() = Zoom.usual(model.fix?.speed ?: 0.0, model.demo)

    override fun tappedTwice(fingers: Int) { if (followed) zoomBy(if (fingers == 1) 1.0 else -1.0) }

    fun zoomBy(step: Double) {
        val s = surface ?: return
        if (!followed) { wake(); s.middle.let { s.fly(it.lat, it.lon, s.zoom + step, s.bearing) }; return }
        zoomedAt = ticks()
        model.closer(model.closer + step)
        wake()
    }

    /** After a far view, back to the view for driving */
    private fun resetZoom() {
        if (model.closer >= -Zoom.MOST) return
        zoomedAt = ticks()
        model.closer(0.0)
    }

    /** Back to the car, and along with it */
    fun center() {
        overview = false
        resetZoom()
        follows = true
        wake()
    }

    fun north(up: Boolean) {
        northUp = up
        Settings.set("north", up)
        wake()
        if (!followed && up) surface?.let { s -> s.middle.let { s.fly(it.lat, it.lon, s.zoom, 0.0) } }
    }

    /** Another route, or a place on the map */
    override fun tapped(x: Double, y: Double) {
        touched++
        val s = surface ?: return
        if (!styled) return
        if (navigator.route != null) {
            val i = s.hits(x, y, 16.0, listOf(MapStyle.TIMES, "others-line")).firstOrNull { it.route >= 0 }?.route ?: return
            offered?.getOrNull(i)?.let(navigator::take)
            return
        }
        val layers = model.files.maps.indices.map { MapStyle.PLACES + it } + if (wanted?.online == true) listOf(MapStyle.PLACES + MapStyle.NET) else emptyList()
        val hit = s.hits(x, y, 16.0, layers).firstOrNull()
        val kind = (hit?.kind ?: "place").replace('_', ' ').replaceFirstChar { it.uppercase() }
        chosen = hit?.let { Place(it.name ?: kind, kind, it.lat, it.lon) }
        if (hit != null) dragged() // it stays where it is
    }

    override fun held(x: Double, y: Double) {
        val s = surface ?: return
        if (navigator.route != null) return
        val p = s.place(x, y)
        chosen = Place("Dropped pin", "${p.lat.fixed(5)}, ${p.lon.fixed(5)}", p.lat, p.lon)
    }

    private companion object {
        const val LOW = 0.22 // of the height: the car is so much under the middle, twice
        const val NEAR_M = 1500.0
    }
}
