package dev.roundgauge.search

import dev.roundgauge.Settings
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** The lists of the driver. What the search sends is checked in InternetTest. */
class FinderTest {
    private val pier = Place("Pier 39", "Sight", 37.8087, -122.4098)
    private val hall = Place("SF City Hall", "Sight, San Francisco", 37.7793, -122.4193)
    private fun finder() = Finder(CoroutineScope(Dispatchers.Default))

    @AfterTest fun clean() = listOf("recent", "saved").forEach { Settings.set(it, null) }

    @Test fun recent() {
        val f = finder()
        f.keep(pier)
        f.keep(hall)
        f.keep(pier.copy(lat = 37.8088)) // the same one, 11 m away
        assertEquals(listOf(pier.copy(lat = 37.8088), hall), f.recent.value)
        assertEquals("[[\"Pier 39\",\"Sight\",37.8088,-122.4098],[\"SF City Hall\",\"Sight, San Francisco\",37.7793,-122.4193]]", Settings.text("recent", ""), "as the old Android app wrote it")
        f.keep(pier, first = false)
        assertEquals(listOf(hall), finder().recent.value)
        repeat(30) { f.keep(Place("$it", "", 37.0, -122.0)) }
        assertEquals((29 downTo 10).map { "$it" }, finder().recent.value.map { it.name })
        f.forgetRecent()
        assertEquals(emptyList(), finder().recent.value)
    }

    @Test fun saved() {
        val f = finder()
        f.save(pier, "work")
        f.save(hall, "Aunt")
        assertEquals(listOf("Aunt", "work"), f.saved.value.map { it.name })
        assertTrue(f.isSaved(pier))
        f.save(pier, "Zoo")
        assertEquals(listOf(hall.copy(name = "Aunt"), pier.copy(name = "Zoo")), finder().saved.value)
        f.save(pier, null)
        assertFalse(finder().isSaved(pier))
    }

    @Test fun oldAndDamagedLists() {
        Settings.set("saved", "[{\"name\":\"Pier 39\",\"detail\":\"Sight\",\"latitude\":37.8087,\"longitude\":-122.4098}]") // of the iPhone
        assertEquals(listOf(pier), finder().saved.value)
        for (bad in listOf("", "{}", "[1]", "[[]]", "[[\"a\",\"b\",\"c\",1]]", "[{}]")) {
            Settings.set("recent", bad)
            assertEquals(emptyList(), finder().recent.value, bad)
        }
    }
}
