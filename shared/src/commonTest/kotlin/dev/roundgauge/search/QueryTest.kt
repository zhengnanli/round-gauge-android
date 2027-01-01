package dev.roundgauge.search

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Checks how a search is understood and which place comes first */
class QueryTest {
    /** The first place must come before the second. A place is: name, kind, meters */
    private fun first(text: String, a: String, kindA: String, metersA: Double, b: String, kindB: String, metersB: Double) {
        val q = Query(text)
        assertTrue(q.score(a, kindA, metersA) < q.score(b, kindB, metersB), "$text: $a before $b")
    }

    @Test fun spellings() {
        assertContains(Query("mcdonalds").matches, "mcdonald*")
        assertContains(Query("McDonald\u2019s").matches, "mcdonald*")
        assertContains(Query("wal-mart").matches, "walmart*", "Walmart in two words")
        assertContains(Query("main st").matches, "main* street", "St is Street")
        assertContains(Query("chick fil a").matches, "chick* fil* a")
        assertContains(Query("hospital near me").matches, "detail:hospital")
        assertTrue(Query(" - ").matches.isEmpty() && Query("").matches.isEmpty(), "no words")
        assertTrue(Query("n s e w st rd ave blvd dr").matches.size <= 14, "too many spellings")
    }

    @Test fun withoutTheState() {
        for (s in listOf("Golden Gate in Springfield, IL", "golden gate springfield il 62704", "golden gate, Springfield, Illinois, USA")) assertEquals("golden gate springfield", Query(s).shorter(), s)
        for (s in listOf("home depot", "california", "me")) assertNull(Query(s).shorter(), "nothing to leave out")
    }

    @Test fun words() {
        assertEquals(listOf("golden", "gate", "noodle", "bbq", "hotpot"), Query("GoldenGateNoodleBBQ & HOTPOT").words, "words without spaces")
        assertEquals(listOf("autozone"), Query("AutoZone").words)
        assertEquals(listOf("mcdonalds"), Query("McDonald's").words)
        assertEquals(listOf("cafe", "munchen", "12a"), Query("Caf\u00e9 M\u00dcNCHEN,12a").words)
        assertEquals(listOf("\u6771\u4eac", "\ud842\udfb7", "tower"), Query("\u6771\u4eac \ud842\udfb7\ud83d\uddfctower").words, "a rare letter, and a picture")
    }

    @Test fun order() {
        first("home depot", "The Home Depot", "Shop", 15000.0, "Bitcoin Depot", "ATM", 4000.0)
        first("airport", "City International", "Airport", 9000.0, "3021 Airport Highway", "Address", 1000.0)
        first("walmart", "Walmart Supercenter", "Supermarket", 6000.0, "Walmart Parking", "Parking", 5900.0)
        first("oakland", "Oakland", "City", 90000.0, "Oakland Grill", "Restaurant", 300.0)
        first("main st", "Main Street", "Street", 9000.0, "Main Stay Suites", "Hotel", 60000.0)
        first("12 main st", "12 Main Street", "Address", 9000.0, "Main Street", "Street", 9000.0)
        first("gas", "Shell", "Gas station", 1000.0, "Gas Light Grill", "Restaurant", 800.0)
    }

    @Test fun faults() {
        for ((typed, word) in listOf("starbcks" to "starbucks", "wafle" to "waffle", "wlamart" to "walmart")) assertEquals(1, Query.faults(typed, word), typed)
        assertEquals(0, Query.faults("starbu", "starbucks"))
        assertEquals(9, Query.faults("gas", "gap"))
        assertEquals(9, Query.faults("hotel", "school"))
    }
}
