package dev.roundgauge.search

import dev.roundgauge.text
import dev.roundgauge.Database
import dev.roundgauge.nav.Point
import dev.roundgauge.log
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import okio.IOException
import okio.Path

/** Finds places, streets and addresses on the phone (tools/make_places.py makes the file, or a download). Only one thread at a time may use it. */
class Places(files: List<Path>) : AutoCloseable {
    private val all = files.mapNotNull { f -> quiet { Database(f) } }

    val isEmpty get() = all.isEmpty()

    /** The places that fit best. Fixes a word with a typing fault when nothing fits. */
    fun find(text: String, around: Point): List<Place> {
        look(Query(text), around).ifEmpty { null }?.let { return it }
        val less = Query(text).shorter()
        if (less != null) look(Query(less), around).ifEmpty { null }?.let { return it }
        val rest = less ?: text
        if ("," in rest) named(rest, around, near = false)?.let { return listOf(it) } // Name, 12 Main St, Town, State
        return spelled(Query(rest))?.let { look(Query(it), around) } ?: emptyList()
    }

    /** The place of a name with its address, as Google Maps writes them. near: the point is close to it. Null: not on the phone */
    fun named(text: String, around: Point, near: Boolean): Place? {
        val parts = text.split(Regex("\\s*,\\s*")).dropLastWhile { it.isEmpty() }
        val doors = parts.indices.filter { parts[it].matches(DOOR) }
        val title = parts.firstOrNull()?.takeIf { 0 !in doors } ?: ""
        val door = doors.firstNotNullOfOrNull { i ->
            var some = look(Query((parts[i] + " " + parts.getOrElse(i + 1) { "" }).trim()), around)
            if (some.isEmpty() && near) some = look(Query(parts[i]), around)
            some.firstOrNull()?.takeIf { !near || it.metersTo(around) < 10000 }
        }
        if (title.isEmpty()) return door
        val from = door?.let { Point(it.lat, it.lon) } ?: around
        val reach = if (door != null) 400.0 else if (near) 10000.0 else Double.MAX_VALUE
        return look(Query(title), from).find { it.metersTo(from) < reach } ?: door?.copy(name = title, detail = door.name + ", " + door.detail)
    }

    private class Found(val place: Place, val score: Double)

    private fun look(q: Query, around: Point): List<Place> {
        if (q.matches.isEmpty()) return emptyList()
        val found = mutableListOf<Found>()
        // The nearest ones, addresses last: a street of 500 houses must not hide the rest. The best of them are chosen below.
        val sql = "SELECT name, detail, kind, lat, lon FROM place WHERE name IS NOT NULL AND id IN (${fits(q, 4)}) ORDER BY kind = 'City' DESC, " +
            "((lat - ?1) * (lat - ?1) + (lon - ?2) * (lon - ?2) * ?3) * CASE kind WHEN 'Address' THEN 400 WHEN 'Street' THEN 9 ELSE 1 END LIMIT 300"
        for (db in all) quiet {
            db.each(sql, listOf(around.lat, around.lon, squeeze(around)) + q.matches) {
                val p = Place(it.text(0), it.text(1), it.getDouble(3), it.getDouble(4))
                found += Found(p, q.score(p.name, it.text(2), p.metersTo(around)))
            }
        }
        if (q.number && q.words.size > 1) houses(q, around, found)
        return found.sortedBy { it.score }.map { it.place }.once(most = 30)
    }

    /** The house on each street that fits the rest of the search. Without such a house, the streets. */
    private fun houses(q: Query, around: Point, found: MutableList<Found>) {
        val number = q.words[0]
        val rest = Query(q.words.drop(1).joinToString(" "))
        if (rest.matches.isEmpty()) return
        val values = listOf(around.lat, around.lon, squeeze(around), number) + rest.matches
        // ?4 = ?4: each statement uses all values
        val streets = " WHERE p.kind = 'Street' AND p.id IN (${fits(rest, 5)}) AND ?4 = ?4 ORDER BY (p.lat - ?1) * (p.lat - ?1) + (p.lon - ?2) * (p.lon - ?2) * ?3 LIMIT 100"
        for (db in all) {
            var there = false
            quiet { // a file from a download does not have the houses by street
                db.each("SELECT p.name, p.detail, d.lat / 1e5, d.lon / 1e5 FROM place p JOIN door d ON d.street = p.id AND d.number = ?4$streets", values) {
                    there = true
                    val p = Place(number + " " + it.text(0), it.text(1), it.getDouble(2), it.getDouble(3))
                    found += Found(p, q.score(p.name, "Address", p.metersTo(around)))
                }
            }
            if (there || found.isNotEmpty()) continue
            quiet {
                db.each("SELECT p.name, p.detail, p.lat, p.lon FROM place p$streets", values) {
                    val p = Place(it.text(0), it.text(1), it.getDouble(2), it.getDouble(3)).without(number)
                    found += Found(p, rest.score(p.name, "Street", p.metersTo(around)))
                }
            }
        }
    }

    private fun fits(q: Query, first: Int) = q.matches.indices.joinToString(" UNION ") { "SELECT docid FROM words WHERE words MATCH ?${first + it}" }
    private fun squeeze(around: Point) = cos(around.lat * PI / 180).let { it * it }
    private fun Place.metersTo(p: Point) = meters(lat, lon, p.lat, p.lon)

    /** The search with the word that has a typing fault put right; null: no idea */
    private fun spelled(q: Query): String? {
        q.words.forEachIndexed { i, typed ->
            if (typed.length < 4 || !typed.all(Char::isLetter)) return@forEachIndexed
            var best: String? = null
            var least = 9
            var often = 0L
            for (db in all) quiet {
                db.each("SELECT word, n FROM term WHERE word >= ? AND word < ?", listOf(typed.take(1), typed.take(1) + "\uffff")) {
                    val word = it.text(0)
                    val faults = Query.faults(typed, word)
                    val n = it.getLong(1)
                    if (faults < least || faults == least && faults < 9 && n > often) {
                        least = faults
                        often = n
                        best = word
                    }
                }
            }
            if (least > 0) best?.let { return q.with(i, it) }
        }
        return null
    }

    /** The towns and quarters, for areaAt(). It reads the whole file: a few seconds. The search needs its own Places meanwhile. */
    fun areas(): List<Place> = buildList {
        for (db in all) quiet {
            db.each("SELECT name, kind, lat, lon FROM place WHERE kind IN ('City', 'Town', 'Village', 'Suburb', 'Neighbourhood') AND name IS NOT NULL") {
                add(Place(it.text(0), it.text(1), it.getDouble(2), it.getDouble(3)))
            }
        }
    }

    data class Mark(val sign: String, val lat: Double, val lon: Double)

    /** The signs in some map squares of zoom 12, for the wide view */
    fun marks(x: IntRange, y: IntRange): List<Mark> = buildList {
        for (db in all) quiet { // a file from before the signs has none
            for (column in x) db.each("SELECT sign, lat, lon FROM mark WHERE square BETWEEN ? AND ?", listOf(column * 4096 + y.first, column * 4096 + y.last)) {
                add(Mark(it.text(0), it.getDouble(1), it.getDouble(2)))
            }
        }
    }

    override fun close() = all.forEach { it.close() }

    companion object {
        private val DOOR = Regex("[0-9]+\\w? .*")

        /** A file that is damaged or old must not stop the others */
        private inline fun <T> quiet(work: () -> T): T? = try { work() } catch (e: IOException) {
            log("places: ${e.message}")
            null
        }

        /** The town or the quarter that this place belongs to: the nearest middle, for its size. Null: none */
        fun areaAt(areas: List<Place>, at: Point): Place? {
            var best: Place? = null
            var least = 1.0
            for (p in areas) {
                if (abs(p.lat - at.lat) > 0.12) continue
                val size = when (p.detail) { "City" -> 10000; "Town" -> 5000; "Suburb" -> 2500; "Village" -> 2000; else -> 1000 }
                val d = meters(p.lat, p.lon, at.lat, at.lon) / size
                val far = if (size < 1500) d * 0.5 else d // a quarter goes before its city
                if (d < 1 && far < least) {
                    least = far
                    best = p
                }
            }
            return best
        }
    }
}

/** The street, but not the house */
internal fun Place.without(number: String) = copy(detail = "$detail  \u00b7  number $number is not known")
