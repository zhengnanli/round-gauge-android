package dev.roundgauge.nav

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.roundgauge.Internet
import dev.roundgauge.Settings
import dev.roundgauge.Voice
import dev.roundgauge.flag
import dev.roundgauge.link.Encode
import dev.roundgauge.link.Message
import dev.roundgauge.link.Note
import dev.roundgauge.log
import dev.roundgauge.now
import dev.roundgauge.map.Theme
import dev.roundgauge.search.Place
import dev.roundgauge.set
import dev.roundgauge.ticks
import dev.roundgauge.ui.arrowForGauge
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The way to a goal: finds routes, follows the car on them, says the turns and shows them on the gauge. On the main thread. */
class Navigator(private val scope: CoroutineScope, private val router: Router, private val voice: Voice, private val world: World) {
    /** What the navigator needs from the rest of the app */
    interface World {
        val fix: Fix?       // null: the position is not known, or an old one
        val miles: Boolean
        fun send(type: Message, data: ByteArray) // to the gauge
        fun changed(route: Route?, goal: String) // for the cards and notes of the phone, and for a watch
        val demo: Boolean   // the gauge leads this drive, and shows its end by itself
    }

    var route by mutableStateOf<Route?>(null); private set
    var options by mutableStateOf(listOf<Route>()); private set // to choose from
    var preview by mutableStateOf(false); private set           // the driver has not started yet
    var finding by mutableStateOf(false); private set
    var problem by mutableStateOf(""); private set
    var goal by mutableStateOf<Place?>(null); private set
    var stops by mutableStateOf(listOf<Place>()); private set   // on the way to the goal, that are still ahead
    var offer by mutableStateOf<String?>(null); private set     // the phone knows no way: may it ask the internet?
    var limit by mutableIntStateOf(0); private set              // km/h, of the road under the car; 0: not known
    var lanes by mutableStateOf(emptyList<Int>()); private set  // before the next turn, from the left
    var noTolls by mutableStateOf(Settings.flag("noTolls", false)); private set
    var noHighways by mutableStateOf(Settings.flag("noHighways", false)); private set
    var mute by mutableStateOf(Settings.flag("mute", false)); private set

    /** The place on the route changes inside of it: who reads this is drawn again with each position */
    var beat by mutableIntStateOf(0); private set

    var roads = listOf<String>()
        set(value) { field = value; scope.launch { router.close() } }

    private var routed = listOf<Place>() // the stops that the route goes to: a new one waits for its route
    private var search: Job? = null
    private var said = 0                 // twice the step, and 1 when its early text was said
    private var askAgainAt = 0L
    private var agreed = false           // to ask the internet, for this trip
    private var part = listOf<Route>()   // to where the roads of the phone end

    // What the gauge has. It forgets it when the connection ends
    private var lineOf: Route? = null
    private var lineAt = 0.0
    private var lineKnown = false
    private var turnSent: ByteArray? = null
    private var lanesSent: ByteArray? = null
    private var arrowSent = -1
    private var limitSent = -1

    init { voice.mute = mute }

    val drives get() = route != null && !preview

    /** Of the options: the line, the time and the button of a route have one color */
    fun colors(t: Theme): List<String> {
        val others = t.others.iterator()
        return options.map { if (it === route) t.route else if (others.hasNext()) others.next() else t.others.last() }
    }

    // What the driver does

    /** start: at once, else begin() does */
    fun go(to: Place, start: Boolean = false) {
        clear()
        goal = to
        preview = !start
        find(first = true)
        sendAll()
    }

    /** A drive that is already known, for the demo of the gauge */
    fun show(r: Route, to: Place) {
        clear()
        goal = to
        route = r
        sendAll()
    }

    /** A stop on the way, where it makes the shortest way */
    fun add(stop: Place) {
        val to = goal ?: return
        if (stop in stops || stop == to) return
        val at = Route.position(stop.point, world.fix?.point, stops.map { it.point }, to.point)
        change(stops.take(at) + stop + stops.drop(at))
    }

    fun remove(stop: Place) = change(stops - stop)

    /** One place sooner */
    fun raise(stop: Place) {
        val i = stops.indexOf(stop)
        if (i > 0) change(stops.toMutableList().apply { add(i - 1, removeAt(i)) })
    }

    private fun change(now: List<Place>) {
        stops = now
        said = 0
        find(first = true)
    }

    fun begin() {
        val r = route ?: return
        if (!preview) return
        log("The navigation starts")
        preview = false
        said = 0
        world.fix?.let {
            r.moved(it.point, 10.0)
            if (!r.near) find(first = false) // the car has gone on since the routes were found
        }
        sendAll()
        voice.say(r.next.stop?.let { "Your stop, $it" } ?: r.next.late)
    }

    fun end() {
        if (route != null) log("The navigation ends")
        clear()
        sendAll()
    }

    private fun clear() {
        search?.cancel()
        route = null; options = emptyList(); goal = null; preview = false; finding = false; problem = ""; lanes = emptyList()
        offer = null; agreed = false; part = emptyList(); stops = emptyList(); routed = emptyList()
        said = 0
        voice.silence()
    }

    /** The answer to the offer */
    fun askInternet(yes: Boolean) {
        if (offer == null) return
        offer = null
        agreed = yes
        when {
            yes -> find(first = true)
            part.isNotEmpty() -> show(part, first = true)
            route != null -> stops = routed
            else -> end()
        }
    }

    /** Another one of the options */
    fun take(r: Route) {
        if (r === route || options.none { it === r }) return
        search?.cancel() // an answer that is still to come would replace it
        finding = false
        route = r
        said = 0
        world.fix?.let { r.moved(it.point, 10.0) }
        sendAll()
        voice.silence()
        if (!preview) voice.say(r.next.early)
    }

    fun avoid(tolls: Boolean = noTolls, highways: Boolean = noHighways) {
        noTolls = tolls
        noHighways = highways
        Settings.set("noTolls", tolls)
        Settings.set("noHighways", highways)
        if (goal != null && !world.demo) find(first = true)
    }

    fun mute(yes: Boolean) {
        mute = yes
        voice.mute = yes
        Settings.set("mute", yes)
    }

    /** Tells the driver something for ten seconds */
    fun tell(text: String) {
        problem = text
        scope.launch { delay(10_000); if (problem == text) problem = "" }
    }

    // Routes

    private fun find(first: Boolean) {
        val to = goal ?: return
        search?.cancel()
        search = scope.launch {
            while (world.fix == null) { problem = "Waiting for the position"; delay(1000) }
            val from = world.fix ?: return@launch
            problem = ""
            offer = null
            finding = true
            val online = Internet.allows(agreed)
            val asked = ticks()
            // The new route begins on the road that the car is on. The nearest place may still be on the old route
            val other = otherRoad?.takeIf { !first && asked - it.time < 3000 }
            val ask = Directions(
                from = other?.at ?: from.point, bearing = (other?.bearing ?: from.bearing).takeIf { from.speed > 2 }, to = to.point,
                stops = stops.map { it.point }, miles = world.miles, noTolls = noTolls, noHighways = noHighways, more = first,
            )
            val going = stops
            val result = runCatching { router.routes(ask, roads, online).also { all -> all.forEach { it.name(going.map { s -> s.name }) } } }
            finding = false
            askAgainAt = ticks() + if (router.askedAt >= asked) 8000 else 3000 // the driver may miss the next turn, too
            val found = result.getOrDefault(emptyList())
            if (!online && Internet.rule == Internet.Rule.ASK && (route == null || first) && (found.isEmpty() || Route.meters(found[0].line.last(), to.point) > Router.NEAR_M)) {
                part = found
                offer = when {
                    roads.isEmpty() -> "There are no roads for routes on the phone."
                    found.isEmpty() -> "The phone knows no way to ${to.name}."
                    else -> "The roads on the phone end before ${to.name}."
                }
                return@launch
            }
            if (found.isNotEmpty()) {
                log("${if (first) "Route" else "New route"}: ${(found[0].length / 1000).roundToInt()} km, ${found[0].steps.size} steps, found in ${ticks() - asked} ms")
                show(found, first)
                return@launch
            }
            val why = result.exceptionOrNull()?.message ?: "No route found"
            if (route != null) { // the old one is better than none
                if (first) { stops = routed; tell(why) }
            } else {
                if (preview) end()
                tell(why)
            }
        }
    }

    private fun show(all: List<Route>, first: Boolean) {
        options = if (all.size > 1 || preview) all else emptyList()
        route = all[0]
        routed = stops
        said = 0
        sendAll()
        if (first && !preview) voice.say(all[0].steps[0].late)
    }

    // The drive

    /** The position on the route when the car is on it, else as it is */
    fun moved(f: Fix, accuracy: Double): Fix {
        beat++
        val r = route.takeIf { drives }
        if (r == null) {
            trail = emptyList()
            keepPace(null, f)
            lookUp(f)
            return f
        }
        val on = r.moved(f.point, accuracy, f.bearing.takeIf { f.speed > 4 && !world.demo })
        askRoad(r, f, accuracy)
        keepPace(r, f)
        val now = if (r.near) f.on(r) else f
        guide(r, on, now)
        if (route != null) sendAll()
        lookUp(now)
        return now
    }

    private var way = listOf<Point>() // the last positions, for the speed limit
    private var limitAsked = false

    /** The speed limit of the road under the car */
    private fun lookUp(f: Fix) {
        val far = way.lastOrNull()?.let { Route.meters(it, f.point) } ?: Double.MAX_VALUE
        if (far < 15) return
        if (far > 300) { way = emptyList(); limit = 0 } // a jump
        way = way.takeLast(3) + f.point
        if (!limitAsked && !finding && way.size > 1 && roads.isNotEmpty() && !world.demo) {
            limitAsked = true
            val ask = way
            scope.launch {
                limit = router.limit(ask, roads)
                limitAsked = false
                sendLimit()
            }
        }
        sendLimit()
    }

    private fun sendLimit() {
        if (limit == limitSent) return
        limitSent = limit
        world.send(Message.LIMIT, Encode.limit(limit))
    }

    private class OtherRoad(val at: Point, val bearing: Double, val time: Long)
    private var trail = listOf<Point>() // the last positions as they come, for the road that the car is on
    private var roadAsked = false
    private var otherRoad: OtherRoad? = null // the car is there, and not on the route

    /** Which road the car is on, from its last positions: a missed exit shows sooner by the road than by the distance */
    private fun askRoad(r: Route, f: Fix, accuracy: Double) {
        if (world.demo) return
        val far = trail.lastOrNull()?.let { Route.meters(it, f.point) } ?: Double.MAX_VALUE
        if (far < 12) return
        if (far > 300) trail = emptyList() // a jump
        trail = trail.takeLast(7) + f.point
        if (roadAsked || finding || trail.size < 2 || roads.isEmpty()) return
        roadAsked = true
        val ask = trail
        scope.launch {
            val found = router.road(ask, accuracy, roads)
            roadAsked = false
            if (found == null || route !== r || !drives) return@launch
            r.fits(f.point, accuracy, found)
            otherRoad = if (r.doubt > 0) OtherRoad(found, f.bearing, ticks()) else null
            if (r.elsewhere) guide(r, false, f)
        }
    }

    private fun guide(r: Route, on: Boolean, f: Fix) {
        if (!on) {
            // A parked car may stand beside the road: the route waits for it
            if (!finding && f.speed > 2 && ticks() > askAgainAt) {
                log("Off the route" + if (r.elsewhere) ", on another road" else "")
                find(first = false)
            }
            return
        }
        if (options.isNotEmpty() && r.done > CHOICE) options = emptyList()
        while (r.near && stops == routed && stops.size > r.stopsLeft) {
            log("A stop is reached")
            tell("Stop: ${stops[0].name}")
            stops = stops.drop(1)
            routed = stops
        }
        val next = r.next
        if (r.arrived) {
            val name = goal?.name ?: ""
            log("Arrived")
            end()
            voice.say(next.late)
            if (!world.demo) world.send(Message.NOTE, Encode.note(Note.ARRIVED, "MISSION PASSED", name)!!)
            tell("Arrived: $name")
            return
        }
        // Early: 25 s before, late: 7 s before the turn
        val late = r.toStep < max(40.0, f.speed * 7)
        val early = r.toStep < max(250.0, f.speed * 25)
        val now = 2 * r.step + if (late) 1 else 0
        if (r.step < r.steps.size && now > said && early) {
            said = now
            val stop = next.stop?.let { "your stop, $it" }
            voice.say(if (late) stop?.let { "Here is $it" } ?: next.late else "In ${Route.spoken(r.toStep, world.miles)}, ${stop ?: next.early}")
        }
        val these = if (r.toStep > max(400.0, f.speed * 30)) emptyList() else next.lanes // from 30 s before the turn
        if (these != lanes) lanes = these
    }

    // The times of the map are for a free road. The last minutes show how this drive differs, for example in traffic

    private var paceOf: Route? = null
    private var paceLeft = 0.0
    private var paceAt = 0L
    private var wentAt = 0L
    private var needed = 60.0
    private var planned = 60.0

    private fun keepPace(r: Route?, f: Fix) {
        if (f.speed > 1) wentAt = f.at
        if (r == null) { paceOf = null; needed = 60.0; planned = 60.0; return }
        val dt = (f.at - paceAt) / 1000.0
        val plan = paceLeft - r.secondsLeft
        if (r === paceOf && r.near && dt < 5 && plan >= 0 && plan < 60 && f.at - wentAt < 120_000) { // a longer stop is a break
            val fade = exp(-dt / 300)
            needed = needed * fade + dt + 60 * (1 - fade)
            planned = planned * fade + plan + 60 * (1 - fade)
        }
        paceOf = r
        paceLeft = r.secondsLeft
        paceAt = f.at
        r.pace = (needed / planned).coerceIn(0.2, 3.0)
    }

    // The gauge

    /** What has changed. again: all, the gauge has forgotten it */
    fun sendAll(again: Boolean = false) {
        if (again) { lineKnown = false; turnSent = null; lanesSent = null; arrowSent = -1; limitSent = -1; sendLimit() }
        val r = route.takeIf { drives }
        world.changed(r, goal?.name ?: "")
        // From 500 m behind the car to 2.5 km ahead, more than the gauge shows. It fits in one Bluetooth packet
        if (!lineKnown || r !== lineOf || r != null && abs(r.done - lineAt) >= 400) {
            lineKnown = true
            lineOf = r
            lineAt = r?.done ?: 0.0
            world.send(Message.ROUTE, r?.piece(lineAt - 500, lineAt + 2500, 500) ?: ByteArray(0))
        }
        if (r != null && r.arrow != arrowSent) {
            arrowSent = r.arrow
            world.send(Message.ARROW, arrowForGauge(r.arrow))
        }
        val turn = r?.let { turn(it) } ?: ByteArray(0)
        if (!turn.contentEquals(turnSent)) { turnSent = turn; world.send(Message.TURN, turn) }
        val now = if (r == null) ByteArray(0) else ByteArray(lanes.size) { lanes[it].toByte() }
        if (!now.contentEquals(lanesSent)) { lanesSent = now; world.send(Message.LANES, now) }
    }

    private fun turn(r: Route) = Encode.turn(
        r.toStep, Route.distance(r.toStep, world.miles), r.sign(goal?.name ?: ""), Route.time(r.secondsToGo), Route.distance(r.left, world.miles),
        now() + (r.secondsToGo * 1000).toLong(), if (r.far) "" else r.next.exit,
    )

    private companion object { const val CHOICE = 2000.0 } // meters: as long the other routes are offered
}
