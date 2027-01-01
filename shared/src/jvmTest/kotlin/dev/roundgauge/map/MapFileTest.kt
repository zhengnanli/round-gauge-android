package dev.roundgauge.map

import dev.roundgauge.Database
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import okio.SYSTEM

private val files = FileSystem.SYSTEM
internal val resources = System.getProperty("root").toPath() / "shared/src/jvmTest/resources"
internal val sanFrancisco = resources / "san-francisco.pmtiles" // nine squares around 2620, 6332
internal fun read(file: Path) = files.read(file) { readByteArray() }
internal fun write(file: Path, b: ByteArray) = files.write(file) { write(b) }
/** Enough for these tests: the real one belongs to the search */
internal val words = { s: String -> s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it != "" } }

/** The parts of the map that read and write files */
class MapFileTest {
    private val work = Files.createTempDirectory("maps").toOkioPath()
    @AfterTest fun clean() = files.deleteRecursively(work)

    private val washington = Shortbread.openMapTiles(read(resources / "washington.mvt"))

    /** The rows of a question, their columns with | between them */
    private fun ask(db: Path, sql: String): List<String> = Database(db).use { d ->
        buildList { d.each(sql) { r -> add((0 until r.getColumnCount()).joinToString("|") { r.getText(it) }) } }
    }

    @Test fun squareForGauge() {
        val t = TileEncoder(4684, 6266, washington)
        assertContentEquals(byteArrayOf(0x4C, 0x12, 0x7A, 0x18), t.bytes.copyOf(4))
        assertTrue(t.bytes.size in 5000..TileEncoder.MAX_BYTES)
        assertEquals("", t.road(-5000.0, 0.0, 100.0))
        assertTrue(t.road(2048.0, 2048.0, 2000.0) != "")
    }

    /** The checksums of what the app in Java made of the same squares */
    @Test fun sameBytesAsBefore() {
        assertEquals("16ecd3d208f4d1c24858c0c9de9c63aa30f26086a4ab8a1e72eed5c9291ab6f2", washington.toByteString().sha256().hex())
        assertEquals("41e29a905005c9b200d2e942bb146aaccf8ce46ba212c26ee3a42de959758b19", TileEncoder(4684, 6266, washington).bytes.toByteString().sha256().hex())
        val all = Buffer()
        PmTiles(sanFrancisco).use { map -> for (x in 2619..2621) for (y in 6331..6333) all.write(TileEncoder(x, y, map.tile(x, y)!!).bytes) }
        assertEquals("53827867bdebc353c723daf928492237a9d27be8d118bbd538b42f2f304ead99", all.sha256().hex())
    }

    /** Georgetown in Washington, from the file of Geofabrik. The numbers come from another reader, in Python */
    @Test fun shortbread() {
        val count = HashMap<String, Int>()
        val r = Fields(washington)
        while (r.more) {
            assertEquals(26, r.key())
            val l = r.sub()
            var name = ""
            var n = 0
            while (l.more) when (val key = l.key()) {
                10 -> name = l.string()
                18 -> { n++; l.skip(key) }
                else -> l.skip(key)
            }
            count[name] = n
        }
        assertEquals(4629, count["building"])
        assertEquals(459 + 17 + 53 + 202 + 19 + 34, count["transportation"], "no footways")
        val t = TileEncoder(4684, 6266, washington)
        assertEquals("hospital", t.named.first { it.name == "MedStar Georgetown University Hospital" }.sign)
        assertEquals("bank", t.named.first { it.name == "Capital One" }.kind)
        assertTrue(t.roads.any { it.name.startsWith("Wisconsin Avenue") })
        assertFailsWith<IOException> { Shortbread.openMapTiles(read(resources / "washington.mvt").copyOf(1000)) }
    }

    @Test fun mapFile() {
        PmTiles(sanFrancisco).use { m ->
            for (x in 2617..2623) for (y in 6329..6335) assertEquals(x in 2619..2621 && y in 6331..6333, m.has(x, y), "$x $y")
            assertNull(m.tile(0, 0))
            assertEquals(Square(2620, 6332), Square(Squares.column(-122.4194, 14), Squares.row(37.7749, 14)))
            assertTrue(m.bounds.south < 37.7749 && m.bounds.north > 37.7749 && m.bounds.west < -122.4194 && m.bounds.east > -122.4194, "${m.bounds}")
        }
    }

    @Test fun writtenMap() {
        // More than one table of 1000, in any order, and one square twice: the last one counts
        val squares = (0..49).flatMap { x -> (0..49).map { Square(2600 + x, 6300 + it) } }.shuffled(Random(1))
        PmTiles.Writer(work).use { out ->
            out.add(Square(1300, 3150, 13), "low".encodeToByteArray().pack())
            out.add(squares[0], "old".encodeToByteArray().pack())
            for (s in squares) out.add(s, "${s.x} ${s.y}".encodeToByteArray().pack())
            out.finish(work / "a.pmtiles", "Test")
        }
        assertEquals(listOf(work / "a.pmtiles"), files.list(work))
        PmTiles(work / "a.pmtiles").use { m ->
            for (s in squares) assertEquals("${s.x} ${s.y}", m.tile(s.x, s.y)!!.decodeToString())
            assertFalse(m.has(2650, 6300) || m.has(2599, 6300) || m.has(0, 0) || m.has(16383, 16383))
            assertEquals(Squares.longitude(2600.0, 14), m.bounds.west, 1e-7)
            assertEquals(Squares.latitude(6350.0, 14), m.bounds.south, 1e-7)
        }
    }

    @Test fun manyThreads() {
        val right = PmTiles(sanFrancisco).use { m -> (0..8).map { m.tile(2619 + it % 3, 6331 + it / 3)!! } }
        PmTiles(sanFrancisco).use { m ->
            val wrong = java.util.concurrent.atomic.AtomicInteger()
            List(8) { n -> thread { repeat(60) { val i = (it * 5 + n) % 9; if (!right[i].contentEquals(m.tile(2619 + i % 3, 6331 + i / 3))) wrong.incrementAndGet() } } }.forEach { it.join() }
            assertEquals(0, wrong.get())
        }
        val closed = PmTiles(sanFrancisco).also { it.close() }
        assertFailsWith<IOException> { closed.tile(2620, 6332) }
    }

    /** Files that are damaged, copied in part or something else: a clear answer, and no other exception */
    @Test fun unusableFiles() {
        val whole = read(sanFrancisco)
        fun usable(b: ByteArray, name: String = "a.pmtiles"): Boolean {
            write(work / name, b)
            return MapFiles.isGood(work / name)
        }
        assertTrue(usable(whole))
        for (n in listOf(0, 1, 126, 127, 200, 5000, whole.size / 2, whole.size - 1)) assertFalse(usable(whole.copyOf(n)), "$n bytes")
        val said = assertFailsWith<IOException> { PmTiles(work / "a.pmtiles") }.message!!
        assertTrue("a.pmtiles is not usable" in said, said)
        assertFalse(usable(read(resources / "washington.mvt")))
        assertFalse(usable(whole.copyOf().also { it[7] = 2 }), "another version")
        assertFalse(usable(whole.copyOf().also { it[97] = 4 }), "another compression")
        for (name in listOf("a.db", "a.tar")) assertFalse(usable(whole, name) || usable(ByteArray(0), name), name)
        val db = read(resources / "san-francisco.db")
        assertTrue(usable(db, "a.db"))
        for (n in listOf(10, 100, 4096, db.size / 2, db.size - 4096)) assertFalse(usable(db.copyOf(n), "a.db"), "$n bytes")
        assertFalse(MapFiles.isGood(resources / "washington.mbtiles"))
        write(work / "b.db", read(resources / "washington.mbtiles"))
        assertFalse(MapFiles.isGood(work / "b.db"), "SQLite, but no search")
        assertFalse(MapFiles.isGood(work / "not-there.pmtiles") || MapFiles.isGood(work / "not-there.db"))

        // Damage anywhere: right, or an IOException
        val r = Random(5)
        var failed = 0
        repeat(100) {
            val b = whole.copyOf()
            val until = if (it % 2 == 0) 700 else b.size // half of them in the header and the tables
            repeat(3) { b[r.nextInt(until)] = r.nextInt().toByte() }
            write(work / "c.pmtiles", b)
            try { PmTiles(work / "c.pmtiles").use { m -> for (x in 2618..2622) m.tile(x, 6332) } } catch (_: IOException) { failed++ }
        }
        assertTrue(failed > 30, "$failed")
    }

    @Test fun gzip() {
        val d = ByteArray(100_000) { (it.toLong() * it / 7).toByte() }
        val packed = d.pack()
        assertTrue(packed.isPacked)
        assertContentEquals(d, packed.unpack())
        assertEquals("45bc3f21a0860100".decodeHex(), packed.toByteString().substring(packed.size - 8)) // the checksum, from zlib, and the size
        for (bad in listOf(ByteArray(0), byteArrayOf(1, 2, 3), packed.copyOf(packed.size / 2), packed.copyOf().also { it[packed.size - 6] = 1 })) assertFailsWith<IOException> { bad.unpack() }
    }

    /** All of the file: the name of the city is in one of its squares only */
    @Test fun namesForTheSearch() {
        val names = Names(words)
        PmTiles(sanFrancisco).use { m -> for (x in 2619..2621) for (y in 6331..6333) names.add(x, y, TileEncoder(x, y, m.tile(x, y)!!)) }
        val db = work / "places.db"
        names.save(db)
        assertEquals("San Francisco", names.town(37.7749, -122.4194))
        assertTrue(ask(db, "SELECT name FROM place WHERE id IN (SELECT docid FROM words WHERE words MATCH 'coffee')").size > 5)
        assertEquals(listOf("City"), ask(db, "SELECT kind FROM place WHERE name = 'San Francisco' AND kind = 'City'"))
        assertTrue(ask(db, "SELECT detail FROM place WHERE kind = 'Street'").all { it == "San Francisco" })
        assertEquals(listOf("0"), ask(db, "SELECT count(*) FROM mark WHERE sign IN ('parking', 'school')"))
        assertTrue(ask(db, "SELECT n FROM term WHERE word = 'street'").single().toInt() > 100)
        assertTrue(MapFiles.isGood(db))
        // 654, 1582 is a square of zoom 12, as in the search file of tools/make_places.py
        assertTrue(ask(db, "SELECT sign FROM mark WHERE square BETWEEN ${654 * 4096 + 1582} AND ${655 * 4096 + 1583}").size > 50)
    }

    /** Two towns of the same name in a state are both there, and one that lies in several squares only once */
    @Test fun towns() {
        fun town(name: String) = TileEncoder(1, 1, Bytes().apply {
            field(26, Bytes().apply {
                field(10, "place")
                for (key in listOf("name", "class")) field(26, key)
                for (value in listOf(name, "town")) field(34, Bytes().apply { field(10, value) })
                field(18, Bytes().apply {
                    field(18, Bytes().apply { for (i in listOf(0, 0, 1, 1)) byte(i) })
                    byte(24)
                    byte(1)
                    field(34, Bytes().apply { byte(9); byte(20); byte(20) })
                })
            })
        }.done())
        val names = Names(words)
        for (x in listOf(3200, 3201, 3300)) names.add(x, 6400, town("Springfield"))
        names.save(work / "places.db")
        assertEquals(listOf("Springfield|Town|Town", "Springfield|Town|Town"), ask(work / "places.db", "SELECT name, detail, kind FROM place"))
    }

    @Test fun stateFile() = runBlocking {
        val steps = mutableListOf<Double>()
        MbTiles.convert(resources / "washington.mbtiles", work, words) { steps += it }
        assertEquals(1.0, steps.last())
        assertEquals(listOf("map.pmtiles", "places.db"), files.list(work).map { it.name }.sorted())
        PmTiles(work / "map.pmtiles").use { assertContentEquals(washington, assertNotNull(it.tile(4684, 6266))) }
        assertTrue("MedStar Georgetown University Hospital" in ask(work / "places.db", "SELECT name FROM place WHERE id IN (SELECT docid FROM words WHERE words MATCH 'georgetown university hospital')"))
        Unit
    }

    @Test fun noStateFile() = runBlocking {
        suspend fun why(file: Path) = assertFailsWith<IOException> { MbTiles.convert(file, work, words) {} }.message
        assertEquals("This is not a map", why(resources / "san-francisco.db"))
        for (n in listOf(5, 4096, 300_000)) {
            write(work / "part.mbtiles", read(resources / "washington.mbtiles").copyOf(n))
            assertNotNull(why(work / "part.mbtiles"))
        }
        fun made(name: String, json: String, z: Int, data: ByteArray) = (work / name).also { file ->
            Database(file, create = true).use { db ->
                db.each("CREATE TABLE metadata(name TEXT, value TEXT)")
                db.insert("INSERT INTO metadata VALUES('json', ?)", sequenceOf(listOf(json)))
                db.each("CREATE TABLE tiles(zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
                db.insert("INSERT INTO tiles VALUES($z, 4, 5, ?)", sequenceOf(listOf(data)))
            }
        }
        val good = """{"vector_layers":[{"id":"transportation"}]}"""
        assertEquals("This map has neither the layers of OpenMapTiles nor those of Shortbread", why(made("a", "{}", 14, washington)))
        assertEquals("This map has no streets: it needs the zoom 14", why(made("b", good, 12, washington)))
        assertEquals("Broken tile", why(made("c", good, 14, washington.copyOf(5000))))
        assertNotNull(why(made("d", good, 14, washington.pack().copyOf(5000))))
        MbTiles.convert(made("e", good, 14, washington), work, words) {} // not packed
    }

    private fun name(folder: Path, name: String) = files.write(folder / "name.txt") { writeUtf8("$name\n") }
    private val db = resources / "san-francisco.db"
    private val tar = ByteArray(1024).also { "ustar".encodeToByteArray().copyInto(it, 257) }

    /** As tools/install_maps.sh and the app in Java left them on Android */
    @Test fun foldersOfAndroid() {
        val area = work / "area-1"
        val part = work / "state-2.part"
        for (f in listOf(area, part, work / "empty")) files.createDirectories(f)
        for (f in listOf(work / "north-side.pmtiles", work / "south.pmtiles", area / "map.pmtiles", part / "map.pmtiles")) files.copy(sanFrancisco, f)
        for (f in listOf(work / "places.db", area / "places.db")) files.copy(db, f)
        write(work / "routes.tar", tar)
        name(area, "Around San Francisco")
        val m = MapFiles(work)
        assertEquals(listOf("North side, South", "Around San Francisco"), m.packs.map { it.name })
        assertEquals(listOf(work / "north-side.pmtiles", work / "south.pmtiles", area / "map.pmtiles"), m.maps)
        assertEquals(listOf(work / "places.db", area / "places.db"), m.places)
        assertEquals(listOf(work / "routes.tar"), m.routes)
        assertEquals(files.metadata(area / "map.pmtiles").size!! + files.metadata(db).size!!, m.packs[1].bytes)
        assertEquals(m.packs, MapFiles(work).packs)
        val before = MapFiles.version.value
        MapFiles.delete(m.packs[1])
        assertEquals(before + 1, MapFiles.version.value)
        assertFalse(files.exists(area))
        assertEquals(1, MapFiles(work).packs.size)
    }

    /** As the app in Swift, the Files app or a computer left them on the iPhone: files with the same name belong together */
    @Test fun filesOfTheIphone() {
        for (n in listOf("Vermont", "Around Berkeley", "alone")) files.copy(sanFrancisco, work / "$n.pmtiles")
        for (n in listOf("Vermont", "Around Berkeley")) files.copy(db, work / "$n.db")
        write(work / "Vermont.tar", tar)
        write(work / "half.pmtiles", read(sanFrancisco).copyOf(100_000))
        write(work / "notes.txt", tar)
        val m = MapFiles(work)
        assertEquals(setOf("Around Berkeley", "Vermont", "Alone"), m.packs.map { it.name }.toSet())
        assertEquals(listOf(work / "half.pmtiles"), m.unusable)
        val vermont = m.packs.first { it.name == "Vermont" }
        assertEquals(listOf(1, 1, 1), listOf(vermont.maps.size, vermont.places.size, vermont.routes.size))
        MapFiles.delete(vermont)
        assertEquals(setOf("Around Berkeley.pmtiles", "Around Berkeley.db", "alone.pmtiles", "half.pmtiles", "notes.txt"), files.list(work).map { it.name }.toSet())
    }

    @Test fun noFolder() {
        assertTrue(MapFiles(null).packs.isEmpty() && MapFiles(work / "none").packs.isEmpty())
    }
}
