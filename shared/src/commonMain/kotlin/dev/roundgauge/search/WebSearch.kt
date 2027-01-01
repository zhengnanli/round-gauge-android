package dev.roundgauge.search

import dev.roundgauge.nav.Point
import dev.roundgauge.Internet
import dev.roundgauge.fixed
import dev.roundgauge.log
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import okio.IOException

/**
 * The search on the internet, for places that are not on the phone, only when the driver asks for it: https://photon.komoot.io, with the data
 * of OpenStreetMap, and for house numbers in the United States https://geocoding.geo.census.gov
 */
object WebSearch {
    private val TAGS = (
        "Cafe=amenity:cafe;Restaurant=amenity:restaurant;Fast food=amenity:fast_food;Food court=amenity:food_court;Gas station=amenity:fuel;Charging station=amenity:charging_station;" +
            "Supermarket=shop:supermarket;Mall=shop:mall;Convenience store=shop:convenience;Pharmacy=amenity:pharmacy;Hotel=tourism:hotel;Motel=tourism:motel;Bank=amenity:bank;ATM=amenity:atm;" +
            "Hospital=amenity:hospital;Doctor=amenity:doctors;Clinic=amenity:clinic;Car repair=shop:car_repair;Cinema=amenity:cinema;Place of worship=amenity:place_of_worship;Airport=aeroway:aerodrome;" +
            "Police=amenity:police;Parking=amenity:parking;School=amenity:school;Park=leisure:park;Bar=amenity:bar;Museum=tourism:museum;Library=amenity:library;Post office=amenity:post_office;" +
            "Car wash=amenity:car_wash;Fire station=amenity:fire_station"
        ).split(";").associate { it.substringBefore("=") to it.substringAfter("=") }
    private val HOUSE = Regex("^\\s*([0-9]+[A-Za-z]?)\\s+(.*\\S.*)$")
    private val json = Json { ignoreUnknownKeys = true }

    /** First what fits the words, then also the house, which needs two servers. Throws IOException when there is no answer. */
    fun find(text: String, around: Point): Flow<List<Place>> = flow {
        val (number, street) = house(text) ?: return@flow emit(photon(text, around))
        var problem: IOException? = null
        val all = try { photon(text, around) } catch (e: IOException) {
            problem = e
            emptyList()
        }
        if (all.isNotEmpty()) emit(all)
        // The near streets of that name, then the house on them. The rest is good without them
        val streets = quiet { photon(street, around, streets = true) }.distinctBy { it.name to it.detail }.take(3) // one street has many pieces
        val asks = streets.map { "$number ${it.name}, ${it.detail}" } + listOfNotNull(text.trim().takeIf { "," in it })
        val houses = coroutineScope { asks.map { async { quiet { census(it) } } }.awaitAll() }.flatten()
        val found = (houses + all).once().ifEmpty { streets.map { it.without(number) } }
        if (found.isEmpty()) problem?.let { throw it }
        emit(found)
    }

    /** "13 Main St" is the number 13 and the rest; null: no number at the start */
    internal fun house(text: String) = HOUSE.matchEntire(text)?.destructured?.let { (number, street) -> if (street.any(Char::isLetter)) number to street else null }

    private inline fun quiet(work: () -> List<Place>) = try { work() } catch (e: IOException) {
        log("houses: ${e.message}")
        emptyList()
    }

    /** The server learns the place only to about a kilometer. For "gas station" it lists the nearest ones */
    internal fun photonAddress(text: String, around: Point, streets: Boolean = false): String {
        val tags = if (streets) emptyList() else Query(text).kinds.mapNotNull { TAGS[it] }
        return "https://photon.komoot.io/" + (if (tags.isEmpty()) "api/" else "reverse") + "?lat=${around.lat.fixed(2)}&lon=${around.lon.fixed(2)}&lang=en&limit=15" +
            (if (tags.isEmpty()) "&q=" + text.trim().encodeURLParameter() else "&radius=30" + tags.joinToString("") { "&osm_tag=$it" }) +
            if (streets) "&layer=street&zoom=11&location_bias_scale=0.1" else "" // the near ones first
    }

    private suspend fun photon(text: String, around: Point, streets: Boolean = false) = readPhoton(Internet.text(photonAddress(text, around, streets), "Search"))

    @Serializable
    private class Photon(val features: List<Feature>) {
        @Serializable class Feature(val geometry: Geometry, val properties: Properties)
        @Serializable class Geometry(val coordinates: List<Double>)
        @Serializable class Properties(
            val name: String? = null, val housenumber: String? = null, val street: String? = null, val city: String? = null, val state: String? = null, val country: String? = null,
            @SerialName("osm_value") val kind: String? = null,
        )
    }

    internal fun readPhoton(answer: String) = read<Photon>(answer).features.filter { it.geometry.coordinates.size >= 2 }.map {
        val p = it.properties
        val (lon, lat) = it.geometry.coordinates
        val door = listOfNotNull(p.housenumber, p.street).joinToString(" ")
        val kind = (p.kind ?: "place").replace('_', ' ').replaceFirstChar(Char::uppercase).ifEmpty { "Place" }
        val name = if (p.name.isNullOrEmpty()) door.ifEmpty { kind } else p.name
        val detail = listOf(if (name == p.name) door else "", if (p.city == name) "" else p.city, p.state ?: p.country)
        Place(name, detail.filterNot { it.isNullOrEmpty() }.joinToString(", "), lat, lon)
    }.once()

    internal fun censusAddress(text: String) =
        "https://geocoding.geo.census.gov/geocoder/locations/onelineaddress?address=${text.encodeURLParameter()}&benchmark=Public_AR_Current&format=json"

    private suspend fun census(text: String) = readCensus(Internet.text(censusAddress(text), "Search"))

    @Serializable
    private class Census(val result: Result) {
        @Serializable class Result(val addressMatches: List<Match>)
        @Serializable class Match(val matchedAddress: String, val coordinates: At)
        @Serializable class At(val x: Double, val y: Double)
    }

    internal fun readCensus(answer: String) = read<Census>(answer).result.addressMatches.mapNotNull {
        val p = it.matchedAddress.split(", ") // 710 20TH ST N, BIRMINGHAM, AL, 35203
        if (p.size < 3) null else Place(nice(p[0]), (listOf(nice(p[1])) + p.drop(2)).joinToString(", "), it.coordinates.y, it.coordinates.x)
    }

    private inline fun <reified T> read(answer: String): T =
        try { json.decodeFromString<T>(answer) } catch (e: IllegalArgumentException) { throw IOException("The search on the internet has an unknown answer", e) }

    private fun nice(s: String) = s.split(" ").filter { it.isNotEmpty() }.joinToString(" ") { it.take(1) + it.drop(1).lowercase() }
}
