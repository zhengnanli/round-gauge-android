package dev.roundgauge.nav

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okio.IOException

/** A line as Valhalla writes it */
internal fun coded(line: List<Point>) = buildString {
    var last = Point(0.0, 0.0)
    for (p in line) {
        for (v in listOf((p.lat * 1e6).roundToInt() - (last.lat * 1e6).roundToInt(), (p.lon * 1e6).roundToInt() - (last.lon * 1e6).roundToInt())) {
            var u = if (v < 0) (v shl 1).inv() else v shl 1
            while (u > 31) {
                append(((u and 31 or 32) + 63).toChar())
                u = u ushr 5
            }
            append((u + 63).toChar())
        }
        last = p
    }
}

/** The questions to Valhalla and its answers */
class DirectionsTest {
    private val ask = Directions(Point(37.7, -122.4), Point(37.8, -122.5), miles = true, bearing = 359.7, noTolls = true, more = true)

    private fun leg(line: List<Point>, street: String): String {
        val end = line.lastIndex
        return """{"shape":"${coded(line).replace("\\", "\\\\")}","maneuvers":[{"type":1,"begin_shape_index":0,"end_shape_index":$end,"time":60,"instruction":"Go","street_names":["$street"]},
            {"type":4,"begin_shape_index":$end,"end_shape_index":$end,"time":0,"instruction":"You have arrived at your destination."}]}"""
    }

    @Test fun question() {
        assertContains(ask.question(), "\"exclude_tolls\":true")
        assertContains(ask.question(), "\"heading\":0")
        assertFalse("exclude_tolls" in ask.question(tolls = true))
        assertContains(ask.question(), "alternates")
        assertContains(ask.question(lanes = true), "\"format\":\"osrm\"")
        val stops = Directions(Point(1.0, 2.0), Point(5.0, 6.0), miles = false, stops = listOf(Point(3.0, 4.0)), more = true)
        val expected = """{"costing":"auto","locations":[{"lat":1.0,"lon":2.0},{"lat":3.0,"lon":4.0},{"lat":5.0,"lon":6.0}],
            "directions_options":{"units":"kilometers","language":"en-US"},"costing_options":{"auto":{}}}"""
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(stops.question()))
        assertEquals(Route.meters(Point(1.0, 2.0), Point(3.0, 4.0)) + Route.meters(Point(3.0, 4.0), Point(5.0, 6.0)), stops.meters, 1e-6)
    }

    /** Two ways from stop to stop */
    @Test fun stops() {
        val first = listOf(Point(37.0, -122.0), Point(37.01, -122.0), Point(37.02, -122.0))
        val second = listOf(Point(37.02, -122.0), Point(37.02, -121.99))
        val r = Directions.routes("""{"trip":{"legs":[${leg(first, "First")},${leg(second, "Second")}],"summary":{}}}""").single()
        r.name(listOf("Shop"))
        assertEquals(4, r.line.size)
        assertEquals(listOf(0, 2, 2, 3), r.steps.map { it.from })
        assertEquals(120.0, r.seconds)
        assertEquals("Shop", r.sign("Home"))
        assertTrue(r.moved(Point(37.01, -122.0), 5.0) && r.stopsLeft == 1)
        assertEquals("Stop: Shop", r.instruction)
        assertTrue(r.moved(Point(37.0199, -122.0), 5.0) && r.stopsLeft == 0 && !r.arrived)
        r.moved(Point(37.02, -121.995), 5.0)
        assertEquals("Home", r.sign("Home"))
        assertTrue(r.moved(Point(37.02, -121.99), 5.0) && r.arrived)
    }

    /** A stop where the car is already does not end the trip */
    @Test fun shortLegs() {
        val here = Point(37.0, -122.0)
        val way = listOf(here, Point(37.01, -122.0))
        assertEquals(3, Directions.routes("""{"trip":{"legs":[${leg(listOf(here, here), "A")},${leg(way, "B")}]}}""").single().line.size)
        assertEquals(2, Directions.routes("""{"trip":{"legs":[${leg(listOf(here), "A")},${leg(way, "B")}]}}""").single().line.size)
        for (none in listOf(listOf(here), listOf(here, here))) {
            assertEquals("You are there already", assertFailsWith<IOException> { Directions.routes("""{"trip":{"legs":[${leg(none, "A")}]}}""") }.message)
        }
    }

    @Test fun signs() {
        val shape = coded(listOf(Point(37.0, -122.0), Point(37.01, -122.0), Point(37.02, -122.0)))
        fun maneuver(type: Int, sign: String) = """{"type":$type,"begin_shape_index":0,"end_shape_index":2,"time":1.5,"instruction":"I","verbal_transition_alert_instruction":"E","verbal_pre_transition_instruction":"L","sign":{$sign}}"""
        val full = """"exit_number_elements":[{"text":"7A"},{"text":"7B"}],"exit_branch_elements":[{"text":"US 101"},{"text":"CA 1"}],"exit_toward_elements":[{"text":"A"},{"text":"B"},{"text":"C"}]"""
        val (exit, ramp, bare, turn) = Directions.routes(
            """{"trip":{"legs":[{"shape":"$shape","maneuvers":[${maneuver(20, full)},${maneuver(18, "")},${maneuver(21, "")},${maneuver(10, full)}]}],"summary":{"has_toll":true}},
                "alternates":[{"trip":{"legs":[{"shape":"$shape","maneuvers":[${maneuver(1, "")}]}]}}]}""",
        ).also { assertEquals(listOf(true, false), it.map { r -> r.tolls }) }[0].steps
        assertEquals(listOf("7A", "", "-", ""), listOf(exit, ramp, bare, turn).map { it.exit })
        assertEquals(listOf("US 101, A, B", "", "", ""), listOf(exit, ramp, bare, turn).map { it.toward })
        assertEquals(listOf("I", "E", "L", ""), listOf(exit.text, exit.early, exit.late, exit.street))
    }

    @Test fun badAnswers() {
        val some = """{"trip":{"legs":[{"shape":"????","maneuvers":[{"type":1,"begin_shape_index":0,"end_shape_index":9,"instruction":""}]}]}}"""
        for (bad in listOf("", "{}", "[]", "{", "null", "{\"trip\":{\"legs\":[]}}", "{\"trip\":{\"legs\":[{\"shape\":\"??\",\"maneuvers\":[{}]}]}}", "{\"trip\":3}", "{\"trip\":{\"legs\":[{\"shape\":7}]}}", some))
            assertEquals("Unreadable route", assertFailsWith<IOException>(bad) { Directions.routes(bad) }.message)
        // Any part of an answer that is cut gives an exception, too, and no other one
        val whole = """{"trip":{"legs":[${leg(listOf(Point(37.0, -122.0), Point(37.01, -122.0)), "A")}]}}"""
        for (n in 0..<whole.length) assertTrue(assertFails { Directions.routes(whole.take(n)) } is IOException, "$n")
    }

    @Test fun lanes() {
        val line = listOf(Point(37.0, -122.0), Point(37.01, -122.0), Point(37.02, -122.0), Point(37.03, -122.0))
        val r = Route(line, List(4) { Route.Step(if (it == 3) 4 else 10, it, minOf(it + 1, 3), 1.0, "") })
        fun lane(good: Boolean, vararg ways: String) = """{"type":"lane","active":$good,"directions":[${ways.joinToString { "\"$it\"" }}]}"""
        fun step(at: Point, vararg lanes: String) =
            """{"maneuver":{"location":[${at.lon},${at.lat}]},"bannerInstructions":[{"primary":{}},{"sub":{"components":[{"type":"text"},${lanes.joinToString(",")}]}}]}"""
        val answer = """{"routes":[{"legs":[{"steps":[
            ${step(line[0], lane(true, "left", "straight"), lane(false, "sharp right"))},
            ${step(line[1], lane(true, "uturn"))},
            ${step(line[2], lane(false, "left"), lane(false, "slight right"))},
            {"maneuver":{"location":[-122.0,37.03]}}]}]}]}"""
        Directions.addLanes(listOf(r), answer)
        assertEquals(listOf(emptyList(), listOf(128 or 1 or 4, 16), emptyList(), emptyList()), r.steps.map { it.lanes }) // one lane, or none that is good, says nothing
        Directions.addLanes(listOf(r), """{"routes":[{"legs":[{"steps":[{},{},3]}]}]}""")
    }

    @Test fun limit() {
        assertEquals(89, Directions.limit("""{"edges":[{"speed_limit":40},{"speed_limit":89}]}"""))
        for (none in listOf("""{"edges":[]}""", """{"edges":[{}]}""", """{"edges":[{"speed_limit":255}]}""", """{"edges":[{"speed_limit":"unlimited"}]}""", "", "{")) assertEquals(0, Directions.limit(none))
        assertEquals(listOf(25, 35, 45, 55, 65, 70), listOf(40, 56, 72, 89, 105, 113).map { Directions.shown(it, miles = true) })
        assertEquals(50, Directions.shown(50, miles = false))
        assertContains(Directions.limitQuestion(listOf(Point(1.0, 2.0), Point(3.0, 4.0))), "map_snap")
    }

    @Test fun road() {
        val expected = """{"costing":"auto","filters":{"action":"include","attributes":["matched.point","matched.type"]},"shape":[{"lat":37.25,"lon":-122.5},{"lat":37.5,"lon":-122.5}],
            "shape_match":"map_snap","trace_options":{"gps_accuracy":3.0}}"""
        val ask = Json.parseToJsonElement(Directions.roadQuestion(listOf(Point(37.25, -122.5), Point(37.5, -122.5)), 1.0))
        assertEquals<JsonObject>(Json.parseToJsonElement(expected).jsonObject, ask.jsonObject)
        assertEquals(Point(37.5, -122.25), Directions.road("""{"matched_points":[{"lat":1,"lon":2,"type":"matched"},{"lat":37.5,"lon":-122.25,"type":"matched"}]}"""))
        for (none in listOf("""{"matched_points":[{"lat":37.5,"lon":-122.25,"type":"unmatched"}]}""", """{"matched_points":[]}""", "", "{")) assertNull(Directions.road(none))
    }
}

/** A way that is too long for the route server */
class LongWayTest {
    /** 3000 km to the east in pieces of about 9 km, one of them longer */
    @Test fun parts() {
        val line = List(331) { Point(40.0, -110 + it * 0.1 + if (it > 148) 0.05 else 0.0) }
        val parts = LongWay.parts(Directions(line[0], line.last(), miles = true, more = true, noTolls = true), line)
        assertEquals(3, parts.size)
        assertEquals(parts[0].to, parts[1].from)
        assertEquals((line[148].lon + line[149].lon) / 2, parts[0].to.lon, 1e-9)
        assertEquals(90.0, parts[0].arriving!!, 0.1)
        assertEquals(parts[0].arriving, parts[1].bearing)
        assertNull(parts[2].arriving)
        assertEquals(line.last(), parts[2].to)
        assertTrue(parts.all { it.meters < LongWay.MOST && it.noTolls && !it.more })
    }

    /** The case of the iPhone app: 2000 km to the north */
    @Test fun twoParts() {
        val line = List(401) { Point(30 + it * 0.045, -90.0) }
        val parts = LongWay.parts(Directions(line[0], line[400], miles = true), line)
        assertEquals(2, parts.size)
        assertEquals(0.0, parts[0].arriving!!, 0.1)
        assertTrue(parts.all { it.meters < LongWay.MOST } && parts[0].to == parts[1].from && parts[1].to == line[400])
        assertEquals(1, LongWay.parts(Directions(line[0], line[100], miles = true), line).size)
        assertEquals(1, LongWay.parts(Directions(line[0], line[400], miles = true), emptyList()).size) // no line
    }

    @Test fun joined() {
        val k = 1 / 111195.0
        val one = Route(
            listOf(Point(37.0, -122.0), Point(37 + 1000 * k, -122.0), Point(37 + 1000 * k, -121.99)),
            listOf(Route.Step(1, 0, 1, 60.0, "Drive north."), Route.Step(10, 1, 2, 60.0, "Turn right.", exit = "7"), Route.Step(4, 2, 2, 0.0, "You have arrived.")), tolls = true,
        )
        val two = Route(listOf(one.line[2], Point(37 + 1000 * k, -121.98)), listOf(Route.Step(1, 0, 1, 9.0, "Drive east."), Route.Step(4, 1, 1, 0.0, "There.")))
        val all = LongWay.joined(listOf(one, two))
        assertEquals(listOf("Drive north.", "Turn right.", "There."), all.steps.map { it.text })
        assertEquals(listOf(0, 1, 3), all.steps.map { it.from })
        assertEquals(listOf(1, 3, 3), all.steps.map { it.to })
        assertEquals(129.0, all.seconds, 0.1)
        assertEquals("7", all.steps[1].exit)
        assertEquals(one.length + two.length, all.length, 0.1)
        assertTrue(all.tolls)
        // From the start of the first way it goes straight on: one step less
        val straight = LongWay.joined(listOf(Route(one.line, listOf(one.steps[0].copy(to = 2), one.steps[2])), two))
        assertEquals(listOf(3, 3), straight.steps.map { it.to })
    }

    @Test fun wholeLine() {
        assertEquals(
            "https://routing.openstreetmap.de/routed-car/route/v1/driving/-122.419400,37.774900;-77.036500,38.897700?overview=full&geometries=polyline6",
            LongWay.address(Point(37.7749, -122.4194), Point(38.8977, -77.0365)),
        )
        assertEquals(listOf(Point(0.0, 0.0), Point(0.0, 0.0)), LongWay.line("""{"routes":[{"geometry":"????"}]}"""))
        for (bad in listOf("", "{}", """{"routes":[]}""")) assertFailsWith<IOException> { LongWay.line(bad) }
    }
}
