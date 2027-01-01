package dev.roundgauge.map

import dev.roundgauge.Database
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import okio.FileSystem
import okio.Path
import okio.SYSTEM

/** The names in the tiles, for the search. tools/make_places.py makes the same tables. split: the words of a text, as the search splits them */
class Names(private val split: (String) -> List<String>) {
    private class Name(val name: String, val kind: String, val sign: String?, val town: Boolean, val lat: Double, val lon: Double)

    private val places = mutableListOf<Name>()
    private val streets = mutableListOf<Name>()
    private val towns = mutableListOf<Name>()
    private val seen = HashSet<String>()

    /** Those in one square of zoom 14 */
    fun add(x: Int, y: Int, t: TileEncoder) {
        fun at(px: Int, py: Int, name: String, kind: String, sign: String? = null, town: Boolean = false) =
            Name(name, kind, sign, town, Squares.latitude(y + py / 4096.0, Squares.HIGH), Squares.longitude(x + px / 4096.0, Squares.HIGH))
        for (n in t.named) {
            val place = at(n.x, n.y, n.name, kind(n.kind), n.sign, n.town)
            if (n.town) towns += place
            // Two towns of the same name in a state are far apart
            if (!n.town || seen.add("town ${n.name} ${x / 32} ${y / 32}")) places += place
        }
        // A long street once in about 8 km
        for (r in t.roads) r.lines.firstOrNull()?.let { l ->
            val middle = l.size / 4 * 2
            if (seen.add("${r.name} ${x / 4} ${y / 4}")) streets += at(l[middle], l[middle + 1], r.name, "Street")
        }
    }

    private fun kind(s: String) = when (s) {
        "" -> "Place"
        "fuel" -> "Gas station"
        "convenience" -> "Convenience store"
        else -> s.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    // A state has thousands of towns, and hundreds of thousands of places: look only at the towns of the cells around
    private val near = HashMap<Pair<Int, Int>, List<Name>>()

    private fun townsAround(lat: Double, lon: Double): List<Name> {
        if (towns.size < 300) return towns
        val row = floor(lat / CELL)
        val column = floor(lon / CELL)
        return near.getOrPut(row.toInt() to column.toInt()) {
            towns.filter { it.lat > (row - 1) * CELL && it.lat < (row + 2) * CELL && it.lon > (column - 1) * CELL && it.lon < (column + 2) * CELL }.ifEmpty { towns }
        }
    }

    /** The nearest one, or "". A city reaches farther than a village */
    fun town(lat: Double, lon: Double): String {
        val k = cos(lat * PI / 180)
        return townsAround(lat, lon).minByOrNull {
            hypot(it.lat - lat, (it.lon - lon) * k) / when (it.kind) { "City" -> 3.0; "Town" -> 1.5; else -> 1.0 }
        }?.name ?: ""
    }

    /** Makes places.db */
    fun save(file: Path) {
        FileSystem.SYSTEM.delete(file)
        Database(file, create = true).use { db ->
            db.each("PRAGMA journal_mode=OFF")
            db.each("BEGIN")
            db.each("CREATE TABLE place(id INTEGER PRIMARY KEY, name TEXT, detail TEXT, kind TEXT, lat REAL, lon REAL)")
            db.each("CREATE VIRTUAL TABLE words USING fts4(content=\"place\", name, detail, tokenize=unicode61)")
            db.each("CREATE TABLE mark(square INTEGER, sign TEXT, lat REAL, lon REAL)")
            db.each("CREATE TABLE term(word TEXT PRIMARY KEY, n INTEGER) WITHOUT ROWID")
            val all = places.asSequence() + streets
            db.insert("INSERT INTO place(name, detail, kind, lat, lon) VALUES(?, ?, ?, ?, ?)", all.map {
                val town = town(it.lat, it.lon)
                listOf(it.name, if (it.kind == "Street") town else if (it.town || town == "") it.kind else "${it.kind}, $town", it.kind, it.lat, it.lon)
            })
            db.insert("INSERT INTO mark VALUES(?, ?, ?, ?)", places.asSequence().filter { it.sign != null && it.sign != "parking" && it.sign != "school" }.map {
                listOf(Squares.column(it.lon, 12) * 4096L + Squares.row(it.lat, 12), it.sign, it.lat, it.lon)
            })
            db.each("INSERT INTO words(docid, name, detail) SELECT id, name, detail FROM place")
            val often = HashMap<String, Int>()
            for (n in all) for (w in split(n.name).toSet()) if (w.length > 3 && w.all(Char::isLetter)) often[w] = (often[w] ?: 0) + 1
            db.insert("INSERT INTO term VALUES(?, ?)", often.asSequence().map { listOf(it.key, it.value) })
            db.each("CREATE INDEX mark_square ON mark(square)")
            db.each("COMMIT")
        }
    }

    private companion object { const val CELL = 0.5 } // degrees
}
