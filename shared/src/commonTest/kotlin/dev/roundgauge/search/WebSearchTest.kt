package dev.roundgauge.search

import dev.roundgauge.nav.Point
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.IOException

/** Checks the questions to the servers of the search, and how their answers are read */
class WebSearchTest {
    private val here = Point(37.77493, -122.41942)

    @Test fun questions() {
        assertEquals("https://photon.komoot.io/reverse?lat=37.77&lon=-122.42&lang=en&limit=15&radius=30&osm_tag=amenity:fuel", WebSearch.photonAddress("gas station", here))
        assertContains(WebSearch.photonAddress("AT&T store", here), "api/?lat=37.77&lon=-122.42&lang=en&limit=15&q=AT%26T%20store")
        assertTrue(WebSearch.photonAddress("Main St", here, streets = true).endsWith("&q=Main%20St&layer=street&zoom=11&location_bias_scale=0.1"))
    }

    @Test fun photon() {
        fun answer(properties: String, at: String = "-122.4,37.7") = "{\"type\":\"x\",\"features\":[{\"geometry\":{\"coordinates\":[$at],\"type\":\"Point\"},\"properties\":{$properties}}]}"
        fun read(properties: String) = WebSearch.readPhoton(answer(properties)).single().let { it.name to it.detail }
        assertEquals(
            listOf(Place("Arco", "14th Street, San Francisco, California", 37.7, -122.4)),
            WebSearch.readPhoton(answer("\"name\":\"Arco\",\"street\":\"14th Street\",\"city\":\"San Francisco\",\"state\":\"California\",\"osm_id\":7"))
        )
        assertEquals("12 Main St" to "Canada", read("\"housenumber\":\"12\",\"street\":\"Main St\",\"country\":\"Canada\""))
        assertEquals("Fast food" to "", read("\"osm_value\":\"fast_food\""))
        assertEquals("Place" to "", read("\"osm_value\":\"\""))
        assertEquals("Oakland" to "California", read("\"name\":\"Oakland\",\"city\":\"Oakland\",\"state\":\"California\""))
        assertEquals(emptyList(), WebSearch.readPhoton(answer("\"name\":\"X\"", at = "1")))
        for (bad in listOf("", "{}", "[]", "<html>", "{\"features\":[{}]}", answer("\"name\":\"X\"", at = "\"a\",\"b\""))) assertFailsWith<IOException>(bad) { WebSearch.readPhoton(bad) }
    }

    @Test fun houseNumbers() {
        assertEquals("20th Ave", WebSearch.house("710 20th Ave")?.component2())
        assertEquals("12b", WebSearch.house(" 12b Main St")?.component1())
        for (no in listOf("coffee", "12", "12 34")) assertNull(WebSearch.house(no), no)
        val answer = "{\"result\":{\"addressMatches\":[{\"coordinates\":{\"x\":-122.48,\"y\":37.77},\"matchedAddress\":\"710 20TH AVE, SAN FRANCISCO, CA, 94121\"},{\"coordinates\":{\"x\":1,\"y\":2},\"matchedAddress\":\"X, Y\"}]}}"
        assertEquals(listOf(Place("710 20th Ave", "San Francisco, CA, 94121", 37.77, -122.48)), WebSearch.readCensus(answer))
        for (bad in listOf("", "{}", "{\"result\":{\"addressMatches\":[{}]}}")) assertFailsWith<IOException>(bad) { WebSearch.readCensus(bad) }
    }
}
