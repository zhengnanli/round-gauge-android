package dev.roundgauge.search

import dev.roundgauge.nav.Point
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM

internal val sanFrancisco: Path = (System.getProperty("root") + "/shared/src/jvmTest/resources/san-francisco.db").toPath()

/** Searches in the places of San Francisco */
class PlacesTest {
    private val here = Point(37.7749, -122.4194)
    private val places = Places(listOf(sanFrancisco))

    @AfterTest fun close() = places.close()

    @Test fun find() {
        assertEquals("SF City Hall", places.find("sf city hall", here).first().name)
        assertContains(places.find("mosconne center", here).first().name, "Moscone Center", message = "a typing fault")
        assertEquals("San Francisco", places.find("san francisco", Point(37.0, -121.0)).first().name)
        assertEquals("SF City Hall", places.find("sf city hall, San Francisco, CA 94102", here).first().name, "with a state")
        val cafes = places.find("coffee near me", here)
        assertEquals(30, cafes.size)
        assertTrue(cafes.zipWithNext().none { (a, b) -> a.name == b.name && a.metersTo(b) < 60 }, "each one once")
        for (none in listOf("", " - ", ",", ",,", "qqqqqqqqq", "\" *", "' ; -- qqqqq", "\ud83d\uddfc")) assertEquals(emptyList(), places.find(none, here), none)
    }

    @Test fun houses() {
        val house = places.find("1010 market st", here).first()
        assertEquals("1010 Market Street" to "San Francisco", house.name to house.detail)
        assertTrue(meters(house.lat, house.lon, 37.78204, -122.41088) < 1)
        val none = places.find("99999 market street", here).first()
        assertEquals("Market Street" to "San Francisco  \u00b7  number 99999 is not known", none.name to none.detail)
    }

    @Test fun withAddress() {
        val p = assertNotNull(places.named("SF City Hall, 1010 Market St, San Francisco", here, near = false))
        assertEquals("SF City Hall" to "1010 Market Street, San Francisco", p.name to p.detail, "farther than 400 m from the house: the name goes to the house")
        assertEquals("1010 Market Street", places.named("1010 Market St, San Francisco, CA", here, near = false)?.name)
        assertEquals("SF City Hall", places.named("SF City Hall", here, near = true)?.name)
        assertNull(places.named("SF City Hall", Point(38.0, -122.4194), near = true), "it is not near")
        assertNull(places.named(",", here, near = false))
    }

    @Test fun marks() {
        val marks = places.marks(654..655, 1582..1583)
        assertTrue(marks.size > 50)
        assertTrue(marks.all { meters(it.lat, it.lon, here.lat, here.lon) < 20000 })
        assertEquals(emptyList(), places.marks(0..1, 0..1))
    }

    @Test fun areas() {
        val areas = places.areas()
        assertEquals("Hayes Valley", Places.areaAt(areas, Point(37.7767, -122.4229))?.name)
        assertEquals("San Francisco", Places.areaAt(areas, Point(37.8060, -122.4230))?.name, "too far from all quarters")
        assertNull(Places.areaAt(areas, Point(38.5, -122.4)))
    }

    /** A file that is missing, damaged or old must not stop the others */
    @Test fun damaged() {
        val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "places-${System.nanoTime()}"
        FileSystem.SYSTEM.createDirectories(folder)
        try {
            val bad = folder / "bad.db"
            FileSystem.SYSTEM.write(bad) { writeUtf8("no database ".repeat(1000)) }
            val cut = folder / "cut.db"
            FileSystem.SYSTEM.write(cut) { write(FileSystem.SYSTEM.read(sanFrancisco) { readByteArray(1_000_000) }) }
            val empty = folder / "empty.db"
            FileSystem.SYSTEM.write(empty) { }
            val before = FileSystem.SYSTEM.list(folder)
            Places(listOf(folder / "missing.db", bad, empty, cut, sanFrancisco)).use {
                assertEquals("SF City Hall", it.find("sf city hall", here).first().name)
                assertContains(it.find("mosconne center", here).first().name, "Moscone Center")
                it.find("1010 market st", here)
                it.areas()
                it.marks(654..655, 1582..1583)
            }
            assertEquals(before, FileSystem.SYSTEM.list(folder), "nothing is written")
        } finally { FileSystem.SYSTEM.deleteRecursively(folder) }
    }
}
