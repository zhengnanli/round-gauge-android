package dev.roundgauge.map

import dev.roundgauge.map.MapFiles.Companion.kind
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.SYSTEM
import okio.source

private val files = FileSystem.SYSTEM
private const val PLANET = """{"tilejson":"3.0.0","tiles":["https://tiles.example.org/{z}/{x}/{y}.pbf"]}"""
private fun square(address: String) = Regex("/(\\d+)/(\\d+)/(\\d+)\\.pbf$").find(address)!!.groupValues.drop(1).map { it.toInt() }.let { (z, x, y) -> Square(x, y, z) }

/** The downloads, with servers that are functions, and the squares for the gauge */
class AreaTest {
    private val work = Files.createTempDirectory("area").toOkioPath()
    private val maps = work / "maps"
    private val load = work / "download"
    private val map = PmTiles(sanFrancisco)
    @AfterTest fun clean() { map.close(); files.deleteRecursively(work) }

    private fun server(address: String): ByteArray? = when {
        address.endsWith("/planet") -> PLANET.encodeToByteArray()
        else -> square(address).let { if (it.z == 14) map.tile(it.x, it.y) else null }
    }

    /** What an address has. Each connection gives at most some bytes; from: what it was asked for */
    private class Host(val data: ByteArray, var version: String? = "Mon", var some: Int = Int.MAX_VALUE, val code: Int? = null) {
        val from = mutableListOf<Long>()
        val open: Open = { _, start, use ->
            from += start
            var at = start.toInt()
            val end = minOf(data.size.toLong(), start + some).toInt()
            use(Answer(code ?: if (start > data.size) 416 else if (start > 0) 206 else 200, data.size - start, version) { b ->
                val n = minOf(b.size, end - at)
                data.copyInto(b, 0, at, at + n)
                at += n
                n
            })
        }
    }

    private fun area(get: Get = ::server, open: Open = { _, _, _ -> throw Hopeless("nothing here") }) = Area(CoroutineScope(Dispatchers.Default), get, open, words, maps, load)
    private suspend fun Area.end(): String = withTimeout(60_000) { busy.first { !it }; state.value }
    private fun names(folder: Path) = files.listOrNull(folder).orEmpty().map { it.name }.sorted()
    private val small = Squares(37.77, -122.43, 37.78, -122.41)

    @Test fun anArea() = runBlocking {
        val a = area()
        val area = Squares(37.76, -122.45, 37.80, -122.39)
        a.download(area)
        assertTrue(a.busy.value)
        assertEquals("Around San Francisco is on the phone (2 MB)", a.end())
        val pack = MapFiles(maps).packs.single()
        assertEquals("Around San Francisco", pack.name)
        assertEquals(listOf("map.pmtiles", "name.txt", "places.db"), names(pack.folder!!))
        PmTiles(pack.maps.single()).use { m -> for (s in area.all.filter { it.z == 14 }) assertContentEquals(map.tile(s.x, s.y), m.tile(s.x, s.y)) }
        a.forget()
        assertEquals("", a.state.value)
        a.download(small) // the squares around have the name of the city
        assertEquals("Area at 37.78, -122.42 is on the phone (1 MB)", a.end())
    }

    @Test fun areasThatFail() = runBlocking {
        suspend fun end(get: Get, s: Squares = small): String = area(get).run { download(s); end() }
        assertEquals("The download failed: The area is too large", end(::server, Squares(30.0, -90.0, 35.0, -80.0)))
        assertEquals("The download failed: There is no map here", end({ if (it.endsWith("/planet")) server(it) else null }))
        assertEquals("The download failed: No tile address", end({ "{}".encodeToByteArray() }))
        assertEquals("The download failed: The internet is off", end({ throw Hopeless("The internet is off") }))
        assertEquals("The download failed: Broken tile", end({ if (it.endsWith("/planet")) server(it) else byteArrayOf(26, 100) }))
        assertTrue(names(maps).isEmpty(), "nothing is left")
        // One fault is no reason to stop, and a server may answer with packed squares
        val faults = AtomicInteger()
        assertTrue("is on the phone" in end({ if (faults.incrementAndGet() == 3) throw IOException("lost") else server(it)?.pack() }))
    }

    @Test fun stop() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val a = area({ if (it.endsWith("/planet")) server(it) else { asked.complete(Unit); awaitCancellation() } })
        a.download(small)
        a.download(small) // one at a time
        asked.await()
        a.stop()
        assertEquals("Stopped", a.end())
        assertTrue(names(maps).isEmpty())
    }

    private val capital = Area.State("Washington", "https://example.org/washington-shortbread-1.0.mbtiles")
    private val washington = read(resources / "washington.mbtiles")

    @Test fun aState() = runBlocking {
        // The same map from before: from this app, and from the app in Swift. Others stay
        for (n in listOf("Washington.pmtiles", "Oregon.pmtiles", "state-1/map.pmtiles", "files-1/map.pmtiles")) { files.createDirectories((maps / n).parent!!); files.copy(sanFrancisco, maps / n) }
        for (n in listOf("state-1", "files-1")) files.write(maps / n / "name.txt") { writeUtf8("Washington") }
        files.copy(resources / "san-francisco.db", maps / "Washington.db")
        // The connection breaks after each 300 KB, and goes on
        val host = Host(washington, some = 300_000)
        val a = area(open = host.open)
        a.download(capital)
        assertEquals("Washington is on the phone", a.end())
        assertEquals(listOf(0L, 300_000, 600_000, 900_000), host.from)
        val now = MapFiles(maps)
        assertEquals(listOf("Oregon", "Washington", "Washington"), now.packs.map { it.name }.sorted())
        assertTrue(names(maps).none { it == "state-1" || it.startsWith("Washington") })
        assertTrue(now.packs.last().folder!!.name.startsWith("state-"))
        assertTrue(names(load).isEmpty(), "the large file is gone")
    }

    private fun partSize() = files.listOrNull(load).orEmpty().firstOrNull { it.kind == "part" }?.let { files.metadataOrNull(it)?.size } ?: 0

    @Test fun aDownloadGoesOn() = runBlocking {
        val host = Host(washington, some = 400_000)
        val stopped = area(open = { address, from, use -> if (from > 0) awaitCancellation() else host.open(address, from, use) })
        stopped.download(capital)
        withTimeout(20_000) { while (partSize() < 400_000) delay(20) }
        stopped.stop()
        assertEquals("Stopped. The next start goes on from here", stopped.end())
        // The next start of the app, with the same file on the server
        host.some = Int.MAX_VALUE
        area(open = host.open).run { download(capital); assertEquals("Washington is on the phone", end()) }
        assertEquals(listOf(0L, 400_000), host.from)
    }

    /** The rest of a new file must not come after the start of an old one */
    @Test fun aNewFileOnTheServer() = runBlocking {
        val old = Host(ByteArray(washington.size) { 7 }, some = 400_000)
        val first = area(open = { address, from, use -> if (from > 0) awaitCancellation() else old.open(address, from, use) })
        first.download(capital)
        withTimeout(20_000) { while (partSize() < 400_000) delay(20) }
        first.stop()
        first.end()
        val new = Host(washington, version = "Tue")
        area(open = new.open).run { download(capital); assertEquals("Washington is on the phone", end()) }
        assertEquals(listOf(400_000L, 0), new.from)
    }

    @Test fun statesThatFail() = runBlocking {
        suspend fun end(host: Host, s: Area.State = capital): String = area(open = host.open).run { download(s); end() }
        assertEquals("The download failed: The server does not have this file", end(Host(washington, code = 404)))
        assertEquals("The download failed: This is not a map", end(Host(read(resources / "san-francisco.db"))))
        assertEquals("The download failed: The file is damaged, or no map file", end(Host(washington), Area.at("https://example.org/a.pmtiles")!!))
        assertTrue(names(maps).isEmpty())
        // Other kinds need no conversion
        assertEquals("San francisco is on the phone", end(Host(read(sanFrancisco)), Area.at("https://example.org/san-francisco.pmtiles")!!))
        assertEquals("Places is on the phone", end(Host(read(resources / "san-francisco.db")), Area.at("https://example.org/places.db")!!))
        assertEquals(1 to 1, MapFiles(maps).run { this.maps.size to places.size })
    }

    @Test fun filesFromThePhone() = runBlocking {
        fun chosen(file: Path, name: String = file.name) = Area.Chosen(name) { files.source(file) }
        suspend fun added(vararg c: Area.Chosen): String = area().run { add(c.toList()); end() }
        assertEquals("The files are on the phone", added(chosen(sanFrancisco), chosen(resources / "san-francisco.db")))
        val pack = MapFiles(maps).packs.single()
        assertEquals("San francisco", pack.name)
        assertEquals(listOf("name.txt", "places.db", "san-francisco.pmtiles"), names(pack.folder!!))
        MapFiles.delete(pack)
        assertEquals("The files are on the phone", added(chosen(resources / "washington.mbtiles", "washington-shortbread-1.0.mbtiles")))
        val made = MapFiles(maps).packs.single()
        assertEquals("Washington", made.name)
        assertEquals(listOf("map.pmtiles", "name.txt", "places.db"), names(made.folder!!))
        MapFiles.delete(made)
        assertEquals("The files were not added: notes.txt is not a map file (.pmtiles, .mbtiles, .db, .tar)", added(chosen(sanFrancisco, "notes.txt")))
        assertEquals("The files were not added: Choose a file .mbtiles alone", added(chosen(resources / "washington.mbtiles"), chosen(sanFrancisco)))
        assertEquals("The files were not added: a.pmtiles is damaged, or no map file", added(chosen(resources / "washington.mvt", "a.pmtiles")))
        assertTrue(names(maps).isEmpty())
    }

    @Test fun leftovers() {
        files.createDirectories(maps / "area-1.part")
        files.createDirectories(maps / "area-2")
        area().clean()
        assertEquals(listOf("area-2"), names(maps))
    }

    // The squares for the gauge

    @Test fun squaresFromTheServer() = runBlocking {
        val asked = mutableListOf<String>()
        var fails = false
        val cache = work / "cache"
        fun tiles(maps: List<Path>) = Tiles(maps, { asked += it; if (fails) throw IOException("lost") else server(it) }, cache)
        val none = tiles(emptyList())
        assertTrue(none.isEmpty && !none.onPhone(2620, 6332))
        val right = TileEncoder(2620, 6332, map.tile(2620, 6332)!!).bytes
        assertContentEquals(right, none.load(2620, 6332).bytes)
        assertContentEquals(right, none.load(2620, 6332).bytes)
        assertEquals(2, asked.size, "the address, and the square once")
        assertEquals(4, none.load(1, 1).bytes.size, "open sea")
        // An old one is better than none
        fails = true
        val file = (cache / "2620-6332.pbf").toFile()
        file.setLastModified(System.currentTimeMillis() - 40L * 24 * 3600 * 1000)
        assertContentEquals(right, none.load(2620, 6332).bytes)
        assertEquals(4, asked.size)
        assertFailsWith<IOException> { none.load(2, 2) }
        // A broken one is not kept
        write(cache / "3-3.pbf", byteArrayOf(26, 100))
        assertFailsWith<IOException> { none.load(3, 3) }
        assertTrue("3-3.pbf" !in names(cache))
        // The map on the phone comes first, and a file that is none does no harm
        asked.clear()
        tiles(listOf(sanFrancisco, resources / "washington.mvt")).use {
            assertTrue(it.onPhone(2620, 6332) && !it.onPhone(1, 1) && !it.isEmpty)
            assertContentEquals(right, it.load(2620, 6332).bytes)
            assertTrue(asked.isEmpty())
        }
    }

    @Test fun keepsNotTooMany() = runBlocking {
        val cache = work / "cache"
        files.createDirectories(cache)
        for (i in 0 until 620) { write(cache / "9-$i.pbf", ByteArray(0)); (cache / "9-$i.pbf").toFile().setLastModified(1_000_000_000_000 + i * 1000L) }
        Tiles(emptyList(), ::server, cache).load(2620, 6332)
        assertEquals(600, names(cache).size)
        assertTrue("9-619.pbf" in names(cache) && "2620-6332.pbf" in names(cache) && "9-20.pbf" !in names(cache))
    }

    /** A gauge that has some squares on its card, and takes the others one after the other */
    @Test fun squaresForTheGauge() {
        val one = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        one.use {
            runBlocking(one) {
                val asked = mutableListOf<Square>()
                val sent = mutableListOf<Square>()
                val roads = mutableListOf<String>()
                val g = GaugeMap(CoroutineScope(one), { asked += it }, { s, b -> sent += s; assertContentEquals(TileEncoder(s.x, s.y, map.tile(s.x, s.y)!!).bytes, b) }, { roads += it })
                suspend fun until(what: String, ok: () -> Boolean) = withTimeout(20_000) { while (!ok()) delay(10) }.also { assertTrue(ok(), what) }
                g.open(Tiles(listOf(sanFrancisco), { throw IOException("lost") }, work / "cache"))
                g.moved(37.7749, -122.4194)
                assertEquals("" to 0, g.state to asked.size)
                g.start(true)
                assertTrue(asked.size in 2..9 && asked.first() == Square(2620, 6332), "$asked") // the nearest first
                assertEquals("From the phone, 0 of ${asked.size} squares on the gauge", g.state)
                assertTrue(sent.isEmpty(), "the gauge has not answered")
                val card = asked[1]
                g.answer(card, true)
                for (s in asked - card) g.answer(s, false)
                val want = asked.toList()
                for (i in 0 until want.size - 1) {
                    until("one more") { sent.size == i + 1 }
                    assertEquals(i + 1, sent.size, "one at a time")
                    g.taken(sent.last())
                }
                assertEquals((want - card).toSet(), sent.toSet())
                assertEquals("From the phone, ${want.size} of ${want.size} squares on the gauge", g.state)
                assertEquals(want, asked, "each one is asked for once")
                // The name of the road, and the way to the road under the car
                g.moved(37.7749, -122.4194)
                assertTrue(roads.size <= 1 && roads.all { it != "" })
                val name = roads.lastOrNull()
                for (i in 0..200) g.moved(37.7749 + i * 0.00002, -122.4194)
                assertTrue(roads.size > 1 && roads.zipWithNext().all { (a, b) -> a != b }, "$name $roads")
                val (east, south) = g.toRoad(0.0)
                assertTrue(abs(east) * g.metersPerUnit <= 18 && abs(south) * g.metersPerUnit <= 18)
                // For the watch
                assertEquals(listOf(true), listOf(g.squares(listOf(37.7749 to -122.4194), 100.0)!!.isNotEmpty()))
                // It forgets the squares, but not what is on its card
                sent.clear()
                g.lost()
                g.moved(37.7749, -122.4194)
                until("again") { sent.size == 1 }
                g.start(false)
                assertEquals("", g.state)
            }
        }
    }

    @Test fun noSquaresHere() {
        val one = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        one.use {
            runBlocking(one) {
                val asked = mutableListOf<Square>()
                val loads = AtomicInteger()
                val g = GaugeMap(CoroutineScope(one), { asked += it }, { _, _ -> throw AssertionError() }, {})
                g.open(Tiles(emptyList(), { loads.incrementAndGet(); throw IOException("The internet is off") }, work / "cache"))
                g.start(true)
                g.moved(37.7749, -122.4194)
                assertEquals(0, loads.get())
                for (s in asked.toList()) g.answer(s, false)
                withTimeout(20_000) { while (g.state != "None: The internet is off") delay(10) }
                delay(100)
                val before = loads.get()
                repeat(20) { g.moved(37.7749, -122.4194) }
                delay(100)
                assertEquals(before, loads.get(), "it waits before it asks again")
                for (s in asked.toList()) g.answer(s, true)
                assertNull(g.squares(emptyList(), 100.0)?.firstOrNull())
            }
        }
    }
}
