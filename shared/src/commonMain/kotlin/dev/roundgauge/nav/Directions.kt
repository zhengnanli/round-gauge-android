package dev.roundgauge.nav

import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.IOException

/** The questions to Valhalla and its answers, the same for the roads on the phone and for a server */
data class Directions(
    val from: Point,
    val to: Point,
    val miles: Boolean,
    val bearing: Double? = null, // of the car, null while it stands
    val arriving: Double? = null, // the way ahead at the goal, where only one side of a road is right
    val stops: List<Point> = emptyList(), // on the way, in this order
    val noTolls: Boolean = false,
    val noHighways: Boolean = false,
    val more: Boolean = false, // up to two other routes too, where they are good
) {
    /** The length of the way, as the crow flies. The server takes up to LongWay.MOST */
    val meters get() = (listOf(from) + stops + to).zipWithNext { a, b -> Route.meters(a, b) }.sum()

    /** tolls: allowed after all, as few as possible. lanes: the form of OSRM, which has them */
    fun question(tolls: Boolean = false, lanes: Boolean = false) = buildJsonObject {
        put("costing", "auto")
        putJsonArray("locations") {
            add(place(from, bearing))
            for (s in stops) add(place(s))
            add(place(to, arriving))
        }
        putJsonObject("directions_options") {
            put("units", if (miles) "miles" else "kilometers")
            put("language", "en-US")
        }
        putJsonObject("costing_options") {
            putJsonObject("auto") {
                if (noTolls) put("use_tolls", 0)
                if (noTolls && !tolls) put("exclude_tolls", true)
                if (noHighways) put("use_highways", 0)
            }
        }
        if (more && stops.isEmpty()) put("alternates", 2)
        if (lanes) {
            put("format", "osrm")
            put("banner_instructions", true)
        }
    }.toString()

    companion object {
        const val GOOD_LANE = 128 // the route uses it

        private fun place(p: Point, way: Double? = null) = buildJsonObject {
            put("lat", p.lat)
            put("lon", p.lon)
            if (way != null) {
                put("heading", way.roundToLong() % 360)
                put("heading_tolerance", 60)
            }
        }

        /** The best route first. Throws an IOException with words for the driver */
        fun routes(answer: String): List<Route> {
            val all = json(answer)
            return listOf(route(all["trip"])) + all["alternates"].list.map { route(it["trip"]) }
        }

        private fun route(trip: JsonElement?): Route {
            val line = mutableListOf<Point>()
            val steps = mutableListOf<Route.Step>()
            for (leg in trip["legs"].list) { // from one stop to the next
                val points = Route.line(leg["shape"].text ?: throw unreadable())
                val base = maxOf(0, line.lastIndex)
                line += if (line.isEmpty()) points else points.drop(1) // a leg begins where the one before ends
                steps += leg["maneuvers"].list.map { step(it, points.size).moved(base) }
            }
            if (steps.isEmpty()) throw unreadable()
            if (line.all { it == line[0] }) throw IOException("You are there already")
            return Route(line, steps, tolls = (trip["summary"]["has_toll"] as? JsonPrimitive)?.booleanOrNull == true)
        }

        private fun step(m: JsonElement, points: Int): Route.Step {
            val type = m["type"].number?.toInt() ?: throw unreadable()
            val from = m["begin_shape_index"].number?.toInt() ?: throw unreadable()
            val to = m["end_shape_index"].number?.toInt() ?: throw unreadable()
            if (from !in 0..to || to >= points) throw unreadable()
            val text = m["instruction"].text ?: throw unreadable()
            val sign = if (type in 18..21) m["sign"] else null // ramps and exits
            val number = words(sign, "exit_number_elements", 1)
            return Route.Step(
                type, from, to, m["time"].number ?: 0.0, text,
                street = m["street_names"].list.firstOrNull().text ?: "",
                early = m["verbal_transition_alert_instruction"].text ?: text,
                late = m["verbal_pre_transition_instruction"].text ?: text,
                exit = number.ifEmpty { if (type in 20..21) "-" else "" },
                toward = listOf(words(sign, "exit_branch_elements", 1), words(sign, "exit_toward_elements", 2)).filter { it.isNotEmpty() }.joinToString(),
            )
        }

        private fun words(sign: JsonElement?, what: String, most: Int) = sign[what].list.take(most).mapNotNull { it["text"].text }.joinToString()

        /** The lanes before the turns, from the same routes in the form of OSRM */
        fun addLanes(routes: List<Route>, answer: String) {
            for ((r, same) in routes.zip(json(answer)["routes"].list)) {
                var next = 0
                same["legs"].list.flatMap { it["steps"].list }.zipWithNext { step, after ->
                    val sub = step["bannerInstructions"].list.mapNotNull { it["sub"] }.lastOrNull()
                    val lanes = sub["components"].list.filter { it["type"].text == "lane" }.map { c ->
                        val good = if ((c["active"] as? JsonPrimitive)?.booleanOrNull == true) GOOD_LANE else 0
                        c["directions"].list.fold(good) { bits, way -> bits or way(way.text) }
                    }
                    val at = after["maneuver"]["location"].list.mapNotNull { it.number }
                    if (lanes.size !in 2..8 || lanes.none { it and GOOD_LANE != 0 } || at.size != 2) return@zipWithNext // one lane says nothing
                    val k = (next..r.steps.lastIndex).firstOrNull { Route.meters(r.line[r.steps[it].from], Point(at[1], at[0])) <= 40 } ?: return@zipWithNext
                    r.steps[k].lanes = lanes
                    next = k + 1
                }
            }
        }

        private fun way(name: String?) = when (name) {
            "left", "sharp left" -> 1
            "slight left" -> 2
            "straight" -> 4
            "slight right" -> 8
            "right", "sharp right" -> 16
            "uturn" -> 32
            else -> 0
        }

        private fun trace(way: List<Point>, wanted: List<String>, accuracy: Double? = null) = buildJsonObject {
            putJsonArray("shape") { for (p in way) add(place(p)) }
            put("costing", "auto")
            put("shape_match", "map_snap")
            if (accuracy != null) putJsonObject("trace_options") { put("gps_accuracy", accuracy.coerceIn(3.0, 50.0)) }
            putJsonObject("filters") {
                put("action", "include")
                putJsonArray("attributes") { for (w in wanted) add(w) }
            }
        }.toString()

        /** Asks for the speed limit under the last of some positions */
        fun limitQuestion(way: List<Point>) = trace(way, listOf("edge.speed_limit"))

        /** km/h; 0: not known */
        fun limit(answer: String): Int {
            val v = tried { json(answer)["edges"].list.lastOrNull()["speed_limit"].number }?.toInt() ?: 0
            return if (v in 1..<200) v else 0
        }

        /** Asks which road the last positions fit. accuracy: of the positions, in meters */
        fun roadQuestion(way: List<Point>, accuracy: Double) = trace(way, listOf("matched.point", "matched.type"), accuracy)

        /** The place on that road; null: beside all roads */
        fun road(answer: String): Point? {
            val last = tried { json(answer)["matched_points"].list.lastOrNull() }
            if (last["type"].text == "unmatched") return null
            return Point(last["lat"].number ?: return null, last["lon"].number ?: return null)
        }

        private fun <T> tried(read: () -> T?) = try { read() } catch (_: IOException) { null }

        /** The limit as on the signs of the road */
        fun shown(limit: Int, miles: Boolean) = if (miles) (limit / 1.609344 / 5).roundToInt() * 5 else limit
    }
}

/** The same step in a line that has more points before it */
internal fun Route.Step.moved(by: Int) = copy(from = from + by, to = to + by)

// What is missing in an answer, or is something else, is null or an empty list

internal fun unreadable() = IOException("Unreadable route")
internal fun json(answer: String) = try { Json.parseToJsonElement(answer) } catch (_: SerializationException) { throw unreadable() }
internal operator fun JsonElement?.get(name: String) = (this as? JsonObject)?.get(name)
internal val JsonElement?.list: List<JsonElement> get() = this as? JsonArray ?: emptyList()
internal val JsonElement?.text get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
internal val JsonElement?.number get() = (this as? JsonPrimitive)?.doubleOrNull
