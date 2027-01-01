package dev.roundgauge

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.readRawBytes
import io.ktor.client.statement.request
import io.ktor.http.URLDecodeException
import io.ktor.http.Url
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.userAgent
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.pow
import kotlin.math.sinh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okio.FileSystem
import okio.IOException
import okio.SYSTEM

/** The only way from the app to the internet. It follows the rule of the driver, and writes down all that goes out. The list stays on the phone. */
object Internet {
    enum class Rule { NEVER, ASK, ALWAYS }

    class Off : IOException("The internet is off in the settings")

    /** The same thing again within 10 minutes only counts up. at: milliseconds since 1970 */
    @Serializable
    data class Sent(val at: Long, val to: String, val why: String, val what: String, val times: Int)

    const val AGENT = "RoundGaugeMap"
    private const val MOST = 5000
    private const val APPLE = 978_307_200.0 // seconds from 1970 to 2001

    val map = MutableStateFlow(false) // the driver has asked for the map. Until the app ends

    /** After a change the map asks again */
    var rule: Rule
        get() {
            val text = Settings.text("internet", "")
            return Rule.entries.find { it.name.lowercase() == text }
                ?: if (text.isEmpty() && !Settings.flag("online", true)) Rule.NEVER else Rule.ASK // online: the switch of old versions
        }
        set(value) {
            Settings.set("internet", value.name.lowercase())
            map.value = false
        }

    /** agreed: the driver has just asked for this */
    fun allows(agreed: Boolean) = rule.let { it == Rule.ALWAYS || it == Rule.ASK && agreed }
    val allowsMap get() = allows(map.value)

    internal val config: HttpClientConfig<*>.() -> Unit = {
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 20_000
        }
    }
    internal var client = lazy { httpClient(config) } // the tests put their own here

    /**
     * Asks a server, and gives its answer to read. All problems are an IOException.
     * what: null for the words of the address themselves. follows: goes on to where the server sends it.
     */
    suspend fun <T> open(
        address: String, why: String, what: String? = null, agreed: Boolean, follows: Boolean = true,
        ask: HttpRequestBuilder.() -> Unit = {}, read: suspend (HttpResponse) -> T,
    ): T {
        if (!allows(agreed)) throw Off()
        try {
            val url = Url(address)
            note(url.host, why, what ?: words(url))
            suspend fun HttpClient.load() = prepareRequest {
                ask()
                url(url)
                userAgent(AGENT)
            }.execute { read(it) }
            return if (follows) client.value.load() else client.value.config { followRedirects = false }.use { it.load() }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // nobody waits for it any more
            throw e as? IOException ?: IOException(e.message ?: "No answer", e)
        }
    }

    /** The answer as text; a code other than 200 is an error */
    suspend fun text(address: String, why: String) = open(address, why, agreed = true) {
        if (it.status.value != 200) throw IOException("${it.request.url.host} says ${it.status.value}")
        it.readRawBytes().decodeToString()
    }

    private fun words(url: Url) = if (url.encodedQuery.isEmpty()) url.encodedPath else url.encodedQuery.split("&").joinToString("\n") { p ->
        val value = p.substringAfter("=", "")
        p.substringBefore("=") + " = " + try { value.decodeURLQueryComponent(plusIsSpace = true) } catch (_: URLDecodeException) { value }
    }

    /** Where the driver looks: .../zoom/x/y.pbf */
    fun place(path: String): String {
        val (zoom, x, y) = Regex("/([0-9]{1,2})/([0-9]+)/([0-9]+)\\.\\w+$").find(path)?.destructured ?: return path
        val all = 2.0.pow(zoom.toInt())
        val lat = atan(sinh(PI * (1 - 2 * (y.toDouble() + 0.5) / all))) * 180 / PI
        return "Around ${lat.fixed(1)}, ${((x.toDouble() + 0.5) / all * 360 - 180).fixed(1)}"
    }

    // The list

    private val file get() = privateFiles / "internet.json"
    private val scope = CoroutineScope(Dispatchers.IO)
    private val saves = MutableStateFlow(false)
    private val writing = Mutex()
    private val list = MutableStateFlow(load())
    private val count = MutableStateFlow(Settings.number("requests", 0.0).toInt())

    val sent: StateFlow<List<Sent>> = list.asStateFlow() // the newest first
    val requests: StateFlow<Int> = count.asStateFlow() // all since the list was deleted, also those that are too old for it

    /** Before something goes out */
    fun note(to: String, why: String, what: String) {
        val now = now()
        list.update { all ->
            val same = all.take(200).indexOfFirst { it.to == to && it.why == why && it.what == what && now - it.at < 600_000 }
            if (same < 0) (listOf(Sent(now, to, why, what, 1)) + all).take(MOST)
            else all.toMutableList().also { it[same] = it[same].copy(at = now, times = it[same].times + 1) }
        }
        count.update { it + 1 }
        if (!saves.compareAndSet(expect = false, update = true)) return // map squares come many at a time
        scope.launch {
            delay(1000)
            saves.value = false
            save()
        }
    }

    fun forget() {
        list.value = emptyList()
        count.value = 0
        scope.launch { save() }
    }

    private suspend fun save() = writing.withLock {
        try {
            Settings.set("requests", count.value.takeIf { it > 0 }?.toString())
            FileSystem.SYSTEM.createDirectories(privateFiles)
            val part = privateFiles / "internet.part"
            FileSystem.SYSTEM.write(part) { writeUtf8(Json.encodeToString(list.value)) }
            FileSystem.SYSTEM.atomicMove(part, file)
        } catch (e: IOException) { log("list of the internet: $e") }
    }

    internal fun load() = try {
        if (!FileSystem.SYSTEM.exists(file)) emptyList()
        else Json.parseToJsonElement(FileSystem.SYSTEM.read(file) { readUtf8() }).jsonArray.map {
            val s = it.jsonObject
            fun text(name: String) = s.getValue(name).jsonPrimitive
            // The version in Swift wrote an id, and the time in seconds since 2001
            val at = if ("id" in s) ((text("at").double + APPLE) * 1000).toLong() else text("at").long
            Sent(at, text("to").content, text("why").content, text("what").content, text("times").int)
        }
    } catch (e: Exception) { // it is damaged
        log("list of the internet: $e")
        emptyList()
    }
}
