package dev.roundgauge.nav

import dev.roundgauge.fixed

/**
 * The route server takes at most 1500 km from start to goal, as the crow flies. A longer way goes in parts: OSRM, a second server
 * of FOSSGIS, gives the line of the whole way, and the parts meet on it, away from the junctions.
 */
object LongWay {
    const val MOST = 1_400_000.0 // meters
    private const val PART = 1_300_000.0

    fun address(from: Point, to: Point) = "https://routing.openstreetmap.de/routed-car/route/v1/driving/" +
        "${from.lon.fixed(6)},${from.lat.fixed(6)};${to.lon.fixed(6)},${to.lat.fixed(6)}?overview=full&geometries=polyline6"

    /** The line in the answer of that server */
    fun line(answer: String) = Route.line(json(answer)["routes"].list.firstOrNull()["geometry"].text ?: throw unreadable())

    /** The questions for the parts. line: the whole way */
    fun parts(ask: Directions, line: List<Point>): List<Directions> {
        val all = mutableListOf<Directions>()
        var rest = ask.copy(more = false)
        var i = 0
        while (Route.meters(rest.from, ask.to) > MOST) {
            val far = (i..line.lastIndex).firstOrNull { Route.meters(rest.from, line[it]) > PART } ?: break
            // The longest straight piece of the last 50 km: no ramp is near its middle
            val k = (i..<far).filter { Route.meters(rest.from, line[it]) > PART - 50_000 }.maxByOrNull { Route.meters(line[it], line[it + 1]) } ?: break
            val ahead = Route.bearing(line[k], line[k + 1])
            val middle = Point((line[k].lat + line[k + 1].lat) / 2, (line[k].lon + line[k + 1].lon) / 2)
            all += rest.copy(to = middle, arriving = ahead) // on the right side of the highway
            rest = rest.copy(from = middle, bearing = ahead)
            i = k + 1
        }
        return all + rest
    }

    /** One route. The parts meet in the middle of a road, so the arrivals between them go, and the last step before goes on */
    fun joined(parts: List<Route>): Route {
        var line = parts[0].line
        var steps = parts[0].steps
        for (r in parts.drop(1)) {
            val base = line.size - 1
            line = line.dropLast(1) + r.line
            if (steps.size > 1) steps = steps.dropLast(1)
            val last = steps.last()
            val first = r.steps[0]
            steps = steps.dropLast(1) + last.copy(to = base + first.to, seconds = last.seconds + first.seconds) + r.steps.drop(1).map { it.moved(base) }
        }
        return Route(line, steps, parts.any { it.tolls })
    }
}
