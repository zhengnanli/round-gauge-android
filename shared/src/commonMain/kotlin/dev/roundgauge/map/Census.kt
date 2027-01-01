package dev.roundgauge.map

import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.IOException

/** House numbers in the United States, many of which OpenStreetMap does not have: https://geocoding.geo.census.gov. It needs the street with its town */
object Census {
    data class House(val name: String, val detail: String, val lat: Double, val lon: Double)

    fun address(text: String) = "https://geocoding.geo.census.gov/geocoder/locations/onelineaddress?address=${text.encodeURLParameter()}&benchmark=Public_AR_Current&format=json"

    fun read(answer: String): List<House> = try {
        Json.parseToJsonElement(answer).jsonObject.getValue("result").jsonObject.getValue("addressMatches").jsonArray.mapNotNull {
            val match = it.jsonObject
            val at = match.getValue("coordinates").jsonObject
            val p = match.getValue("matchedAddress").jsonPrimitive.content.split(", ") // 710 20TH ST N, BIRMINGHAM, AL, 35203
            if (p.size < 3) null
            else House(nice(p[0]), (listOf(nice(p[1])) + p.drop(2)).joinToString(", "), at.getValue("y").jsonPrimitive.double, at.getValue("x").jsonPrimitive.double)
        }
    } catch (e: RuntimeException) { throw IOException("The search on the internet has an unknown answer", e) } // no JSON, or a part is missing

    private fun nice(s: String) = s.split(' ').filter { it != "" }.joinToString(" ") { it.take(1) + it.drop(1).lowercase() }

    /** "13 Main St" is the number 13 and the rest. Null: no number at the start */
    fun split(text: String): Pair<String, String>? {
        val (number, street) = Regex("\\s*(\\d+[A-Za-z]?)\\s+(.+)").matchEntire(text)?.destructured ?: return null
        return if (street.any(Char::isLetter)) number to street else null
    }
}
