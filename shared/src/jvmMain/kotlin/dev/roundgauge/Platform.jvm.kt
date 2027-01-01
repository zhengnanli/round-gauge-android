package dev.roundgauge

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.text.Normalizer
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.Path
import okio.Path.Companion.toOkioPath

// For the tests: nothing stays
actual fun ticks() = System.nanoTime() / 1_000_000

actual fun now() = System.currentTimeMillis()

actual fun offsetMinutes(at: Long) = TimeZone.getDefault().getOffset(at) / 60_000

actual val assets = "asset://"

actual val usesMiles get() = java.util.Locale.getDefault().country in setOf("US", "GB", "LR")

actual val privateFiles: Path by lazy { Files.createTempDirectory("round-gauge").toOkioPath() }

actual fun log(text: String) = println(text)

actual object Settings {
    private val all = java.util.concurrent.ConcurrentHashMap<String, String>()
    actual fun text(name: String, or: String) = all[name] ?: or
    actual fun set(name: String, value: String?) { if (value == null) all.remove(name) else all[name] = value }
}

actual fun randomBytes(n: Int) = ByteArray(n).also { java.security.SecureRandom().nextBytes(it) }

actual val driveFolder: Path get() = privateFiles / "drives"

actual fun aes(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray? = try {
    val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
    Cipher.getInstance("AES/CBC/PKCS5Padding").run { init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(data) }
} catch (_: GeneralSecurityException) { null }

actual val cacheFiles: Path get() = privateFiles / "cache"

actual val mapFolder: Path? get() = privateFiles / "maps"

actual val downloadFolder: Path? get() = privateFiles / "download"

actual fun freeSpace(folder: Path) = folder.toFile().usableSpace

actual fun decomposed(text: String, compatible: Boolean): String = Normalizer.normalize(text, if (compatible) Normalizer.Form.NFKD else Normalizer.Form.NFD)

internal actual fun httpClient(config: HttpClientConfig<*>.() -> Unit) = HttpClient(OkHttp, config)
