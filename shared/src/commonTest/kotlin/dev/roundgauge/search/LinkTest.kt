package dev.roundgauge.search

import dev.roundgauge.nav.Point
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Checks how the links of Google Maps, Apple Maps and "geo:" are read */
class LinkTest {
    private val maps = "https://www.google.com/maps"

    private fun assertNear(lat: Double, lon: Double, at: Point?, by: Double, text: String) =
        assertTrue(at != null && abs(at.lat - lat) < by && abs(at.lon - lon) < by, "$text: $at")

    /** at null: only the name */
    private fun check(link: String, name: String, at: Point?) {
        val l = assertNotNull(SharedLink.read(link), link)
        assertEquals(name, l.name, link)
        if (at == null) assertNull(l.at, link) else assertNear(at.lat, at.lon, l.at, 1e-6, link)
        if ("consent" !in link) assertEquals(link, SharedLink.find("See $link"))
    }

    @Test fun google() {
        check("$maps/place/Golden+Gate+Bridge+%26+Park/@37.1,-120.2,7z/data=!4m7!3m6!1s0x80:0x4c!8m2!3d37.8199286!4d-122.4782551!16s", "Golden Gate Bridge & Park", Point(37.8199286, -122.4782551))
        check("$maps/@37.8199286,-122.4782551,15z", "", Point(37.8199286, -122.4782551))
        check("$maps/search/?api=1&query=37.81%2C-122.47", "", Point(37.81, -122.47))
        check("https://maps.google.com/?q=37.81,-122.47", "", Point(37.81, -122.47))
        check("https://maps.google.com/?q=Pier+39,+39+Pier+St,+San+Francisco&ftid=0x80:0x4c", "Pier 39, 39 Pier St, San Francisco", null)
        check("$maps/dir/A/B/@37.7,-122.4,12z/data=!4m14!4m13!1m5!1m1!1s0x1!2m2!1d-122.41!2d37.77!1m5!1m1!1s0x2!2m2!1d-122.47!2d37.81!3e0", "", Point(37.81, -122.47))
        check("$maps/place/Somewhere/@37.7,-122.4,12z", "Somewhere", null)
        check("https://consent.google.com/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FX%2Fdata%3D!3d37.81!4d-122.47&gl=DE", "X", Point(37.81, -122.47))
        assertNull(SharedLink.read("https://maps.app.goo.gl/AbCdEf"))
        assertNull(SharedLink.read("$maps/@99.5,-122.4,15z"), "not on the earth")
        check("$maps/place/100%/@37.7,-122.4,12z", "100%", null) // not a code
    }

    @Test fun appleAndGeo() {
        check("https://maps.apple.com/?ll=37.81,-122.47&q=Bridge", "Bridge", Point(37.81, -122.47))
        check("https://maps.apple.com/place?address=1%20Main%20St&coordinate=37.81,-122.47&name=Bridge%20View", "Bridge View", Point(37.81, -122.47))
        check("geo:37.81,-122.47", "", Point(37.81, -122.47))
        check("geo:37,-122?z=12", "", Point(37.0, -122.0))
        check("geo:0,0?q=37.81,-122.47(Pier%2039)", "Pier 39", Point(37.81, -122.47))
        check("geo:0,0?q=1+Main+St", "1 Main St", null)
        assertNull(SharedLink.read("geo:0,0"))
    }

    /** The first half of the number of a place is near it */
    @Test fun around() {
        val id = assertNotNull(SharedLink.read("https://maps.google.com/?q=Tokyo+Tower&ftid=0x60188bbd9009ec09:0x481a93f0d2a409dd"))
        assertNull(id.at)
        assertNear(35.6586, 139.7454, id.around, 0.001, "Tokyo Tower")
        for (odd in listOf("0", "ffffffffffffffff", "8000000000000000", "1", "e000000000000001")) SharedLink.read("https://maps.google.com/?q=X&ftid=0x$odd:0x1")
    }

    @Test fun coordinates() {
        fun point(text: String, lat: Double, lon: Double) = assertNear(lat, lon, SharedLink.point(text), 1e-5, text)
        point("37.8199286, -122.4782551", 37.8199286, -122.4782551)
        point("(37.8199286,-122.4782551)", 37.8199286, -122.4782551)
        point("37.8199286\u00b0 N, 122.4782551\u00b0 W", 37.8199286, -122.4782551)
        point("37\u00b048'36.0\"N 122\u00b028'12.0\"W", 37.81, -122.47)
        point("33\u00b051'24.0\"S 151\u00b012'54.0\"E", -33.856667, 151.215)
        for (no in listOf("12 34", "1200 Main St, Springfield", "gas", "99.5, 10.0", "3.5 stars", "37\u00b048'3.6.0\"N 122\u00b028'12.0\"W")) assertNull(SharedLink.point(no), no)
    }

    @Test fun inText() {
        assertEquals("https://maps.app.goo.gl/AbCdEf?g_st=ac", SharedLink.find("Pier 39\nhttps://maps.app.goo.gl/AbCdEf?g_st=ac"))
        for (no in listOf("https://google.evil.example/maps/x", "https://www.google.com.evil.example/maps/x", "https://www.google.com/search?q=maps", "1200 Main St", "geography")) assertNull(SharedLink.find(no), no)
        assertNotNull(SharedLink.find("https://www.google.co.uk/maps/x"))
        assertFalse(SharedLink.mayFollow("https://example.org/maps/x"))
        assertFalse(SharedLink.mayFollow("https://example.org/?to=https://maps.app.goo.gl/AbCdEf"), "another server")
        assertTrue(SharedLink.mayFollow("https://maps.app.goo.gl/AbCdEf"))
    }
}
