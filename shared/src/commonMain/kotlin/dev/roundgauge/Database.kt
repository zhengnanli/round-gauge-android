package dev.roundgauge

import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import okio.IOException
import okio.Path

/** A file of SQLite, to read or, with create, to make. All problems are an IOException */
internal class Database(private val file: Path, create: Boolean = false) : AutoCloseable {
    private val db = usable { BundledSQLiteDriver().open(file.toString(), SQLITE_OPEN_FULLMUTEX or if (create) SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE else SQLITE_OPEN_READONLY) }

    inline fun <T> usable(work: () -> T): T = try { work() } catch (e: SQLiteException) { throw IOException("${file.name} is not usable: ${e.message}", e) }

    /** For each row of the answer. values: for ?1, ?2 and so on. The columns count from 0 */
    inline fun each(sql: String, values: List<Any?> = emptyList(), row: (SQLiteStatement) -> Unit = {}) = usable {
        db.prepare(sql).use { s ->
            s.bind(values)
            while (s.step()) row(s)
        }
    }

    /** One statement for many rows of values */
    fun insert(sql: String, rows: Sequence<List<Any?>>) = usable {
        db.prepare(sql).use { s ->
            for (values in rows) {
                s.bind(values)
                s.step()
                s.reset()
            }
        }
    }

    /** String, Double, ByteArray, whole numbers or null */
    private fun SQLiteStatement.bind(values: List<Any?>) = values.forEachIndexed { i, v ->
        when (v) {
            is String -> bindText(i + 1, v)
            is Double -> bindDouble(i + 1, v)
            is ByteArray -> bindBlob(i + 1, v)
            is Number -> bindLong(i + 1, v.toLong())
            else -> bindNull(i + 1)
        }
    }

    override fun close() = db.close()
}

/** A column of text; "" for none */
internal fun SQLiteStatement.text(i: Int) = if (isNull(i)) "" else getText(i)
