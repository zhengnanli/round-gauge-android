package dev.roundgauge

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import okio.Path

// What each phone does in its own way. All else is in commonMain.

/** Milliseconds of a clock that only goes forward, also while the phone sleeps */
expect fun ticks(): Long

/** Milliseconds since 1970 */
expect fun now(): Long

/** Minutes to add to UTC for the local time at this moment (milliseconds since 1970) */
expect fun offsetMinutes(at: Long): Int

/** The country of the phone uses miles */
expect val usesMiles: Boolean

/** Where the app keeps its own files. The user does not see them. */
expect val privateFiles: Path

expect fun log(text: String)

/** Where MapLibre finds the files of the app */
expect val assets: String

/** For keys: nobody can guess them */
expect fun randomBytes(n: Int): ByteArray

/** Small settings that stay. A name that was never set gives the value of "or". */
expect object Settings {
    fun text(name: String, or: String): String
    fun set(name: String, value: String?) // null: forget it
}

fun Settings.flag(name: String, or: Boolean) = text(name, or.toString()) in setOf("true", "1") // 1: from the first versions on the iPhone

fun Settings.set(name: String, value: Boolean) = set(name, value.toString())

fun Settings.number(name: String, or: Double) = text(name, "").toDoubleOrNull() ?: or

fun Settings.set(name: String, value: Double) = set(name, value.toString())

/** Where the recorded drives are, the same folder as in the old apps. They do not go into a backup */
expect val driveFolder: Path

/** AES with 128 bits, CBC, and the padding of PKCS 7. null: the data do not open with this key */
expect fun aes(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray?

/** The phone may delete what is here */
expect val cacheFiles: Path

/** Where the maps are. The versions before had them there too. Null: the storage of the phone is not there */
expect val mapFolder: Path?

/** For a map file that is not complete yet. It is large */
expect val downloadFolder: Path?

/** Bytes that are free for files in this folder. The folder must be there */
expect fun freeSpace(folder: Path): Long

/** The letters apart from their accents (Unicode NFD). compatible: also the parts of signs such as ½ or ﬁ (NFKD) */
expect fun decomposed(text: String, compatible: Boolean = false): String

/** For Internet.kt only: all requests go through there. The client keeps nothing: no cookies, and no answers. */
internal expect fun httpClient(config: HttpClientConfig<*>.() -> Unit): HttpClient
