package dev.roundgauge.search

import dev.roundgauge.nav.Point
import dev.roundgauge.Internet
import dev.roundgauge.Settings
import dev.roundgauge.fixed
import dev.roundgauge.log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.IOException
import okio.Path

/**
 * The search: first on the phone, then on the internet, but only when the driver asks for that. All calls come from the thread of scope,
 * which is that of the screen.
 */
class Finder(private val scope: CoroutineScope, reader: CoroutineDispatcher = Dispatchers.IO) {
    /** state: what to say, when there is something to say. more: asks the internet too; null: it cannot, or may not */
    class Results(val places: List<Place> = emptyList(), val state: String = "", val more: (() -> Unit)? = null)

    private val shown = MutableStateFlow(Results())
    private val chosen = MutableStateFlow(read("recent"))
    private val named = MutableStateFlow(read("saved"))
    val results: StateFlow<Results> = shown.asStateFlow()
    val recent: StateFlow<List<Place>> = chosen.asStateFlow() // chosen or driven to, the newest first. Only on the phone
    val saved: StateFlow<List<Place>> = named.asStateFlow() // under the names that the driver gave them

    private val reader = reader.limitedParallelism(1) // the files are for one thread at a time
    private var files = emptyList<Path>()
    private var places = Places(emptyList())
    private var search: Job? = null

    /** The files places.db that the search reads */
    fun open(files: List<Path>) {
        this.files = files
        scope.launch(reader) {
            places.close()
            places = Places(files)
        }
    }

    /** What the driver has typed. A new text ends the search for the one before */
    fun find(text: String, around: Point) = begin {
        val at = SharedLink.point(text)
        val link = SharedLink.find(text) ?: SharedLink.find("https://" + text.trim())
        when {
            at != null -> show(listOf(Place("${at.lat.fixed(6)}, ${at.lon.fixed(6)}", "Coordinates", at.lat, at.lon)))
            link != null -> follow(link, around, atOnce = false)
            text.trim().length < 2 -> show(emptyList())
            else -> words(text, around)
        }
    }

    /** A text or a link from another app. When the driver allows it always, the server of a short link is asked at once. */
    fun open(text: String, around: Point) = begin {
        val link = SharedLink.find(text)
        if (link == null) show(emptyList(), "There is no link to a place in this text") else follow(link, around, atOnce = Internet.rule == Internet.Rule.ALWAYS)
    }

    private fun begin(work: suspend () -> Unit) {
        search?.cancel()
        search = scope.launch { work() }
    }

    private fun show(places: List<Place>, state: String = "", more: (suspend () -> Unit)? = null) {
        shown.value = Results(places, state, more?.takeIf { Internet.rule != Internet.Rule.NEVER }?.let { { begin(it) } })
    }

    private suspend fun words(text: String, around: Point) {
        val found = withContext(reader) { places.find(text, around) }
        show(found, if (found.isEmpty()) "Nothing found on the phone" else "") {
            show(found, "Searching")
            var all = emptyList<Place>()
            var state = "Nothing found"
            WebSearch.find(text, around).catch {
                if (it !is IOException) throw it
                log("search: ${it.message}")
                state = if (it is Internet.Off) "${it.message}" else "The search on the internet does not answer"
            }.collect {
                all = it
                show(all + found, if (all.isEmpty()) state else "")
            }
            if (all.isEmpty()) show(found, state)
        }
    }

    private suspend fun follow(link: String, around: Point, atOnce: Boolean) {
        val known = SharedLink.read(link)
        val server = link.substringAfter("//").substringBefore('/').substringBefore('?')
        val ask: suspend () -> Unit = {
            show(emptyList(), "Asking $server")
            try {
                SharedLink.open(link)?.let { show(it, around) } ?: show(emptyList(), "$server does not say the place")
            } catch (e: IOException) {
                log("link: ${e.message}")
                show(emptyList(), if (e is Internet.Off) "${e.message}" else "$server does not answer")
            }
        }
        val never = Internet.rule == Internet.Rule.NEVER
        when {
            known?.at != null -> show(known, around)
            !SharedLink.mayFollow(link) -> if (known != null) words(known.name, around) else show(emptyList(), "This link has no place") // geo:0,0?q=coffee
            atOnce -> ask()
            known != null -> if (never) show(known, around) else show(known, around, "Only $server knows the exact place of this link.", ask)
            else -> show(emptyList(), "This is a short link: only $server knows its place." + if (never) " The internet is off in the settings." else "", ask)
        }
    }

    /** The place of a link. When the link has only its name, the place is looked up on the phone. more: asks for the exact place */
    private suspend fun show(link: SharedLink, around: Point, state: String = "", more: (suspend () -> Unit)? = null) {
        if (link.at != null) return show(listOf(Place(link.name.ifEmpty { "Shared place" }, "${link.at.lat.fixed(5)}, ${link.at.lon.fixed(5)}", link.at.lat, link.at.lon)))
        val place = withContext(reader) { places.named(link.name, link.around ?: around, near = link.around != null) }
        if (place == null && more == null) words(link.name.substringBefore(',').trim(), around) else show(listOfNotNull(place), state, more)
    }

    /** The nearest one of a kind on the phone, such as "gas station". Null: none */
    suspend fun nearest(kind: String, to: Point) =
        withContext(reader) { places.find(kind, to) }.minByOrNull { meters(it.lat, it.lon, to.lat, to.lon) }

    /** For the notes on the gauge. It takes seconds, so the search does not wait for it */
    suspend fun areas() = withContext(Dispatchers.IO) { Places(files).use { it.areas() } }

    /** The signs in some map squares of zoom 12, for the wide view */
    suspend fun marks(x: IntRange, y: IntRange) = withContext(reader) { places.marks(x, y) }

    // The lists of the driver. Only on the phone.

    /** Puts a place first, or takes it out */
    fun keep(p: Place, first: Boolean = true) {
        val others = chosen.value.filterNot { it.name == p.name && it.metersTo(p) < 60 }
        write("recent", chosen, (if (first) listOf(p) + others else others).take(20))
    }

    fun forgetRecent() {
        chosen.value = emptyList()
        Settings.set("recent", null)
    }

    /** Under a name, or with null not any more */
    fun save(p: Place, name: String?) {
        val others = named.value.filterNot { it.metersTo(p) < 1 }
        write("saved", named, (others + listOfNotNull(name?.let { p.copy(name = it) })).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }))
    }

    fun isSaved(p: Place) = named.value.any { it.metersTo(p) < 1 }

    private fun write(name: String, list: MutableStateFlow<List<Place>>, all: List<Place>) {
        list.value = all
        Settings.set(name, buildJsonArray { for (p in all) add(buildJsonArray { add(p.name); add(p.detail); add(p.lat); add(p.lon) }) }.toString())
    }

    private fun read(name: String) = try { Json.parseToJsonElement(Settings.text(name, "[]")).jsonArray.map(::place) } catch (e: RuntimeException) { // it is damaged
        log("$name: ${e.message}")
        emptyList()
    }

    private fun place(e: JsonElement): Place {
        // The version in Swift wrote objects
        val (name, detail, lat, lon) = if (e is JsonArray) e else listOf("name", "detail", "latitude", "longitude").map { e.jsonObject.getValue(it) }
        return Place(name.jsonPrimitive.content, detail.jsonPrimitive.content, lat.jsonPrimitive.double, lon.jsonPrimitive.double)
    }
}
