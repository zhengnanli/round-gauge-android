package dev.roundgauge

import com.sun.net.httpserver.HttpServer
import dev.roundgauge.search.Finder
import dev.roundgauge.search.Place
import dev.roundgauge.nav.Point
import dev.roundgauge.search.SharedLink
import dev.roundgauge.search.WebSearch
import dev.roundgauge.search.sanFrancisco
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.IOException
import okio.SYSTEM

/** Nothing leaves the phone without permission, and what leaves is in the list */
class InternetTest {
    private val here = Point(37.7749, -122.4194)
    private val short = "https://maps.app.goo.gl/AbCdEf"
    private val asked = mutableListOf<HttpRequestData>()
    private val names = listOf("internet", "online", "requests", "recent", "saved")

    private fun answers(answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) {
        asked.clear()
        Internet.client = lazyOf(HttpClient(MockEngine {
            synchronized(asked) { asked += it }
            answer(it)
        }, Internet.config))
    }

    @BeforeTest fun start() {
        names.forEach { Settings.set(it, null) }
        Internet.map.value = false
        Internet.forget()
        answers { throw AssertionError("${it.url} left the phone") }
    }

    @AfterTest fun end() {
        names.forEach { Settings.set(it, null) }
        Internet.forget()
    }

    private val urls get() = asked.map { it.url.toString() }

    private fun finder(work: suspend CoroutineScope.(Finder) -> Unit) = runBlocking {
        withTimeout(20_000) {
            val finder = Finder(this)
            finder.open(listOf(sanFrancisco))
            work(finder)
            finder.open(emptyList())
        }
    }

    private suspend fun Finder.shows(what: (Finder.Results) -> Boolean) = results.first { what(it) }

    @Test fun rules() {
        assertEquals(Internet.Rule.ASK, Internet.rule, "without a setting the app asks first")
        assertTrue(Internet.allows(agreed = true) && !Internet.allows(agreed = false))
        Settings.set("online", false) // the switch of old versions
        assertEquals(Internet.Rule.NEVER, Internet.rule)
        Internet.map.value = true
        for (r in Internet.Rule.entries) {
            Internet.rule = r
            assertEquals(r, Internet.rule)
            assertEquals(r == Internet.Rule.ALWAYS, Internet.allowsMap, "a new rule forgets the permission for the map")
        }
        assertEquals("always", Settings.text("internet", ""), "as the old apps wrote it")
        assertTrue(Internet.allows(agreed = false))
        Settings.set("internet", "never")
        assertFalse(Internet.allows(agreed = true))
        Settings.set("internet", "x")
        assertEquals(Internet.Rule.ASK, Internet.rule)
    }

    /** With the client that fails when it is called */
    @Test fun never() {
        for (old in listOf(false, true)) {
            if (old) { Settings.set("internet", null); Settings.set("online", false) } else Internet.rule = Internet.Rule.NEVER
            Internet.map.value = true
            assertFalse(Internet.allowsMap)
            runBlocking {
                for (agreed in listOf(true, false)) for (follows in listOf(true, false))
                    assertFailsWith<Internet.Off> { Internet.open("https://tiles.openfreemap.org/planet?a=1", "Test", agreed = agreed, follows = follows) { } }
                assertFailsWith<Internet.Off> { Internet.text("https://tiles.openfreemap.org/planet", "Test") }
                assertFailsWith<Internet.Off> { SharedLink.open(short) }
                for (text in listOf("coffee", "12 Main St", "12 Main St, Oakland")) assertFailsWith<Internet.Off> { WebSearch.find(text, here).toList() }
            }
            finder { f ->
                f.find("coffee", here)
                assertNull(f.shows { it.places.isNotEmpty() }.more)
                f.find("qqqqqq", here)
                assertNull(f.shows { it.state == "Nothing found on the phone" }.more)
                f.find("99999 market st", here)
                assertNull(f.shows { it.places.isNotEmpty() }.more)
                for (open in listOf(false, true)) {
                    if (open) f.open(short, here) else f.find(short, here)
                    assertNull(f.shows { it.state == "This is a short link: only maps.app.goo.gl knows its place. The internet is off in the settings." }.more)
                    f.find("", here)
                    f.shows { it.state == "" }
                    val name = "https://maps.google.com/?q=SF+City+Hall&ftid=0x80858098babc8d63:0x4c"
                    if (open) f.open(name, here) else f.find(name, here)
                    assertNull(f.shows { it.places.isNotEmpty() }.more)
                    f.find("", here)
                    f.shows { it.places.isEmpty() }
                }
                assertNotNull(f.nearest("gas station", here))
                assertNull(f.nearest("qqqqqq", here))
            }
        }
        assertEquals(0, asked.size)
        assertEquals(0, Internet.requests.value)
        assertEquals(emptyList(), Internet.sent.value)
    }

    /** Without a tap of the driver nothing goes out, also not for a search or a link that he only typed */
    @Test fun beforeTheDriverAgrees() {
        for (rule in listOf(Internet.Rule.ASK, Internet.Rule.ALWAYS)) {
            Internet.rule = rule
            if (rule == Internet.Rule.ASK) {
                assertFalse(Internet.allowsMap)
                runBlocking { for (follows in listOf(true, false)) assertFailsWith<Internet.Off> { Internet.open("https://tiles.openfreemap.org/planet", "Test", agreed = false, follows = follows) { } } }
            }
            finder { f ->
                for (text in listOf("coffee", "qqqqqq", "99999 market st", "gas station")) {
                    f.find(text, here)
                    assertNotNull(f.shows { it.more != null && it.state != "Searching" })
                    f.find("", here)
                    f.shows { it.more == null }
                }
                f.find("see $short", here)
                assertNotNull(f.shows { it.state.startsWith("This is a short link") }.more)
                f.find("37.81, -122.47", here)
                assertEquals(Place("37.810000, -122.470000", "Coordinates", 37.81, -122.47), f.shows { it.places.isNotEmpty() }.places.single())
                assertNull(f.nearest("qqqqqq", here))
                f.open("https://maps.google.com/?q=37.81,-122.47", here) // the link says it
                assertEquals("Shared place", f.shows { it.places.singleOrNull()?.lat == 37.81 && it.places.single().name[0] == 'S' }.places.single().name)
                if (rule == Internet.Rule.ALWAYS) return@finder
                f.open(short, here)
                assertNotNull(f.shows { it.state.startsWith("This is a short link") }.more)
                f.open("https://maps.google.com/?q=SF+City+Hall", here)
                val hall = f.shows { it.places.singleOrNull()?.name == "SF City Hall" }
                assertEquals("Only maps.google.com knows the exact place of this link.", hall.state)
                assertNotNull(hall.more)
                f.open("geo:0,0?q=coffee", here)
                assertEquals(30, f.shows { it.places.size > 1 }.places.size)
            }
        }
        assertEquals(0, asked.size)
        assertEquals(0, Internet.requests.value)
    }

    /** What the servers see: the words, and the place to about a kilometer. Nothing about the phone or the driver */
    @Test fun afterATap() {
        answers {
            when {
                "layer=street" in it.url.toString() -> respond("{\"features\":[{\"geometry\":{\"coordinates\":[-122.4,37.7]},\"properties\":{\"name\":\"Quux Street\",\"city\":\"Oakland\",\"state\":\"California\"}}]}")
                it.url.host == "photon.komoot.io" -> respond("{\"features\":[]}")
                else -> respond("{\"result\":{\"addressMatches\":[{\"coordinates\":{\"x\":-122.41,\"y\":37.71},\"matchedAddress\":\"12 QUUX ST, OAKLAND, CA, 94601\"}]}}")
            }
        }
        finder { f ->
            f.find("12 Quux St", here)
            f.shows { it.more != null }.more!!()
            assertEquals(listOf(Place("12 Quux St", "Oakland, CA, 94601", 37.71, -122.41)), f.shows { it.places.isNotEmpty() }.places)
        }
        assertEquals(
            listOf(
                "https://photon.komoot.io/api/?lat=37.77&lon=-122.42&lang=en&limit=15&q=12%20Quux%20St",
                "https://photon.komoot.io/api/?lat=37.77&lon=-122.42&lang=en&limit=15&q=Quux%20St&layer=street&zoom=11&location_bias_scale=0.1",
                "https://geocoding.geo.census.gov/geocoder/locations/onelineaddress?address=12%20Quux%20Street%2C%20Oakland%2C%20California&benchmark=Public_AR_Current&format=json",
            ), urls
        )
        for (r in asked) {
            assertEquals("RoundGaugeMap", r.headers["User-Agent"])
            assertEquals(setOf("User-Agent", "Accept"), r.headers.names())
            val limits = r.getCapabilityOrNull(HttpTimeoutCapability)
            assertEquals(10_000L to 20_000L, limits?.connectTimeoutMillis to limits?.socketTimeoutMillis)
        }
        assertEquals(3, Internet.requests.value)
        assertEquals(listOf("geocoding.geo.census.gov", "photon.komoot.io", "photon.komoot.io"), Internet.sent.value.map { it.to })
        assertEquals("lat = 37.77\nlon = -122.42\nlang = en\nlimit = 15\nq = 12 Quux St", Internet.sent.value.last().what)
    }

    /** Without the house, its street; and what is good stays when a server fails */
    @Test fun halfAnswers() = runBlocking {
        val street = "{\"features\":[{\"geometry\":{\"coordinates\":[-122.4,37.7]},\"properties\":{\"name\":\"Quux Street\",\"city\":\"Oakland\"}}]}"
        answers { if ("layer=street" in it.url.toString()) respond(street) else respond("", HttpStatusCode.InternalServerError) }
        assertEquals(listOf(listOf(Place("Quux Street", "Oakland  \u00b7  number 12 is not known", 37.7, -122.4))), WebSearch.find("12 Quux St", here).toList())
        answers { if (it.url.host == "photon.komoot.io") respond(street) else throw IOException("no network") }
        assertEquals(List(2) { listOf(Place("Quux Street", "Oakland", 37.7, -122.4)) }, WebSearch.find("12 Quux St", here).toList())
        answers { respond("{\"features\":[]}") }
        assertEquals(listOf(emptyList()), WebSearch.find("12 Quux St", here).toList())
        for (bad in listOf<suspend MockRequestHandleScope.() -> HttpResponseData>({ respond("<html>") }, { respond("", HttpStatusCode.TooManyRequests) }, { throw IOException("no network") })) {
            answers { bad() }
            assertFailsWith<IOException> { WebSearch.find("quux", here).toList() }
            assertFailsWith<IOException> { WebSearch.find("12 quux", here).toList() }
        }
        answers { respond("", HttpStatusCode.NotFound) }
        assertEquals("tiles.openfreemap.org says 404", assertFailsWith<IOException> { Internet.text("https://tiles.openfreemap.org/planet", "Test") }.message)
        assertFailsWith<IOException> { Internet.text("no address", "Test") }
        Unit
    }

    /** A short link goes from server to server, but only to those of the maps */
    @Test fun links() {
        val way = mutableMapOf(
            short to "https://consent.google.com/m?continue=https%3A%2F%2Fmaps.google.com%2Fx",
            "https://consent.google.com/m?continue=https%3A%2F%2Fmaps.google.com%2Fx" to "http://maps.google.com/x",
            "https://maps.google.com/x" to "/maps/place/Bridge/data=!3d37.81!4d-122.47",
        )
        answers { r -> way[r.url.toString()]?.let { respond("", HttpStatusCode.Found, headersOf("Location", it)) } ?: respond("<html>") }
        runBlocking {
            assertEquals(SharedLink("Bridge", Point(37.81, -122.47)), SharedLink.open(short))
            assertEquals(way.keys.toList(), urls, "each one asked once, and always with https")
            asked.clear()
            way[short] = "https://example.org/?to=https://maps.app.goo.gl/x"
            assertNull(SharedLink.open(short))
            assertEquals(listOf(short), urls, "nobody else is asked")
            asked.clear()
            way[short] = short
            assertNull(SharedLink.open(short))
            assertEquals(6, asked.size, "it ends")
            answers { throw IOException("no network") }
            assertFailsWith<IOException> { SharedLink.open(short) }
            assertEquals("Bridge", SharedLink.open("https://maps.google.com/?q=Bridge")?.name, "the name is known without the server")
        }
        assertEquals("Short link", Internet.sent.value.first().why)
        Internet.rule = Internet.Rule.ALWAYS
        answers { respond("", HttpStatusCode.Found, headersOf("Location", "https://maps.google.com/?q=37.81,-122.47")) }
        finder { f ->
            f.open("Look: $short", here) // the driver allows it always
            assertEquals(37.81, f.shows { it.places.isNotEmpty() }.places.single().lat)
            f.open("no link", here)
            f.shows { it.state == "There is no link to a place in this text" }
        }
    }

    @Test fun list() {
        val file = privateFiles / "internet.json"
        answers { respond("") }
        runBlocking {
            repeat(3) { Internet.open("https://tiles.openfreemap.org/planet?a=1&b=x%20y+z&c", "Test", agreed = true) { } }
            Internet.open("https://tiles.openfreemap.org/planet", "Test", agreed = true) { }
            Internet.open("https://tiles.openfreemap.org/planet", "Test", "words", agreed = true) { }
        }
        assertEquals(5, Internet.requests.value)
        assertEquals(listOf("words" to 1, "/planet" to 1, "a = 1\nb = x y z\nc = " to 3), Internet.sent.value.map { it.what to it.times })
        runBlocking { withTimeout(5000) { while (!FileSystem.SYSTEM.exists(file) || Internet.load().size != 3) delay(50) } }
        assertEquals(Internet.sent.value, Internet.load())
        assertEquals("5", Settings.text("requests", ""))
        // As the version in Swift wrote it: the time in seconds since 2001
        FileSystem.SYSTEM.write(file) { writeUtf8("[{\"id\":\"0D0E\",\"at\":820402265.5,\"to\":\"a\",\"why\":\"b\",\"what\":\"c\",\"times\":2}]") }
        assertEquals(listOf(Internet.Sent(1_798_709_465_500, "a", "b", "c", 2)), Internet.load())
        FileSystem.SYSTEM.write(file) { writeUtf8("[{\"at\":1798709465500,\"to\":\"a\",\"why\":\"b\",\"what\":\"c\",\"times\":2}]") }
        assertEquals(listOf(Internet.Sent(1_798_709_465_500, "a", "b", "c", 2)), Internet.load())
        for (bad in listOf("", "{}", "[1]", "[{\"at\":\"x\"}]")) {
            FileSystem.SYSTEM.write(file) { writeUtf8(bad) }
            assertEquals(emptyList(), Internet.load(), bad)
        }
        Internet.forget()
        assertEquals(0, Internet.requests.value)
        assertEquals("Around 37.8, -122.4", Internet.place("/planet/14/2620/6332.pbf"))
        assertEquals("/planet", Internet.place("/planet"))
    }

    /** Who does not wait any more gets no error */
    @Test fun cancelled() = runBlocking {
        var problem: Throwable? = null
        answers { delay(60_000); respond("") }
        val job = async { try { Internet.text("https://tiles.openfreemap.org/planet", "Test") } catch (e: IOException) { problem = e } }
        while (asked.isEmpty()) delay(10)
        job.cancelAndJoin()
        assertNull(problem)
    }

    /** The client of the phone, with a server on this computer: no cookies, and it unpacks */
    @Test fun client() {
        val seen = mutableListOf<Map<String, List<String>>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { c ->
            seen += c.requestHeaders.toMap()
            c.responseHeaders.add("Set-Cookie", "who=me")
            if (c.requestURI.path == "/from") {
                c.responseHeaders.add("Location", "/to")
                c.sendResponseHeaders(302, -1)
            } else {
                val packed = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write("answer".encodeToByteArray()) } }.toByteArray()
                c.responseHeaders.add("Content-Encoding", "gzip")
                c.sendResponseHeaders(200, packed.size.toLong())
                c.responseBody.write(packed)
            }
            c.close()
        }
        server.start()
        try {
            val here = "http://127.0.0.1:${server.address.port}"
            Internet.client = lazy { httpClient(Internet.config) }
            runBlocking {
                assertEquals("answer", Internet.text("$here/from", "Test"))
                assertEquals("/to", Internet.open("$here/from", "Test", agreed = true, follows = false) { it.headers["Location"] })
                assertEquals("answer", Internet.text("$here/to", "Test"), "the client still works after a link")
            }
        } finally { server.stop(0) }
        assertEquals(4, seen.size)
        for (h in seen) {
            assertEquals(listOf("RoundGaugeMap"), h["User-agent"])
            assertEquals(emptySet(), h.keys - setOf("User-agent", "Accept", "Accept-charset", "Accept-encoding", "Connection", "Host"))
        }
    }
}
