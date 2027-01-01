package dev.roundgauge.nav

import dev.roundgauge.Internet
import dev.roundgauge.log
import dev.roundgauge.ticks
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.IOException

/** Finds routes with Valhalla: on the roads of the phone, or at a server. files: a routes.tar each */
class Router(private val engine: Roads, private val post: suspend (String) -> String = ::toServer, private val load: suspend (String) -> String = { Internet.text(it, "Route: the start and the goal") }) {
    /** The server knows the places, but no way between them */
    class NoWay : IOException("No route found")

    /** With words for the driver */
    class Problem(message: String) : IOException(message)

    private val thread = Dispatchers.Default.limitedParallelism(1) // Valhalla takes one question at a time
    private val one = Mutex() // of the questions to the server

    /** The last question to the server, ticks() */
    var askedAt = -PAUSE; private set

    suspend fun close() = withContext(thread) { engine.close() }

    /** The speed limit under the last of some positions, in km/h; 0: not known. Only the roads of the phone have it */
    suspend fun limit(way: List<Point>, files: List<String>) = withContext(thread) {
        files.firstNotNullOfOrNull { f -> engine.trace(f, Directions.limitQuestion(way))?.let(Directions::limit)?.takeIf { it > 0 } } ?: 0
    }

    /** The place on the roads that fits the last positions best; null: beside all roads. Only the roads of the phone know it */
    suspend fun road(way: List<Point>, accuracy: Double, files: List<String>) = withContext(thread) {
        files.firstNotNullOfOrNull { f -> engine.trace(f, Directions.roadQuestion(way, accuracy))?.let(Directions::road) }
    }

    /** The best route first. online: the driver, or the settings, allow the server. Throws a Problem */
    suspend fun routes(ask: Directions, files: List<String>, online: Boolean): List<Route> {
        var part: List<Route>? = null // ends before the goal, where the roads of the phone end
        for (f in files) {
            val all = withContext(thread) { local(ask, f) } ?: continue
            val line = all[0].line
            if (Route.meters(line.last(), ask.to) < NEAR_M && Route.meters(line[0], ask.from) < NEAR_M) return all
            part = part ?: all
        }
        val why = if (!online) if (files.isEmpty()) "Routes need the internet, or a file with roads" else "The roads on the phone do not reach this place"
        else try {
            return server(ask)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoWay) {
            "No route found"
        } catch (e: Problem) {
            e.message!!
        } catch (e: IOException) {
            log("Route server: ${e.message}")
            "The route server does not answer"
        }
        return part ?: throw Problem(why)
    }

    private fun local(ask: Directions, file: String): List<Route>? {
        // Without a way free of tolls: one with as few as possible
        for (tolls in if (ask.noTolls) listOf(false, true) else listOf(false)) {
            val all = try { engine.route(file, ask.question(tolls))?.let(Directions::routes) } catch (e: IOException) { log("The roads of the phone: ${e.message}"); null } ?: continue
            try { engine.route(file, ask.question(tolls, lanes = true))?.let { Directions.addLanes(all, it) } } catch (_: IOException) {} // the route is good without them
            return all
        }
        return null
    }

    /** At most one question in 15 s: the server is free, and for all */
    private suspend fun server(ask: Directions): List<Route> = one.withLock {
        val far = ask.meters > LongWay.MOST
        if (far && ask.stops.isNotEmpty()) throw Problem("With stops, the route server takes trips of up to 1400 km")
        val parts = if (far) LongWay.parts(ask, LongWay.line(load(LongWay.address(ask.from, ask.to)))) else listOf(ask)
        if (parts.size > 6) throw Problem("This place is too far away")
        val all = parts.map { p ->
            delay(askedAt + PAUSE - ticks())
            askedAt = ticks()
            try { Directions.routes(post(p.question())) } catch (e: NoWay) {
                if (!p.noTolls) throw e
                Directions.routes(post(p.question(tolls = true)))
            }
        }
        if (far) listOf(LongWay.joined(all.map { it[0] })) else all[0]
    }

    companion object {
        /** The public server of FOSSGIS. For the whole app it allows 10 questions a minute (fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen) */
        private const val SERVER = "https://valhalla1.openstreetmap.de/route"
        private const val PAUSE = 15_000L
        const val NEAR_M = 500.0

        private suspend fun toServer(question: String) = Internet.open(SERVER, "Route: the start and the goal", question, agreed = true, ask = { // routes() was told so
            method = HttpMethod.Post
            contentType(ContentType.Application.Json)
            setBody(question)
        }) { a: HttpResponse ->
            when (a.status.value) {
                200 -> a.readRawBytes().decodeToString()
                400 -> throw NoWay()
                else -> throw IOException("it says ${a.status.value}")
            }
        }
    }
}
