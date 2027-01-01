package dev.roundgauge

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import java.security.GeneralSecurityException
import java.text.Normalizer
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.Path
import okio.Path.Companion.toOkioPath

/** The app itself. Set in the first line of its start. */
@SuppressLint("StaticFieldLeak") // it lives as long as the process
lateinit var context: Context

actual fun ticks() = SystemClock.elapsedRealtime()

actual fun now() = System.currentTimeMillis()

actual fun offsetMinutes(at: Long) = TimeZone.getDefault().getOffset(at) / 60_000

actual val assets = "asset://composeResources/dev.roundgauge.resources/files/"

actual val usesMiles get() = java.util.Locale.getDefault().country in setOf("US", "GB", "LR")

actual val privateFiles: Path get() = context.filesDir.toOkioPath()

actual fun log(text: String) { Log.i("RoundGauge", text) }

actual object Settings {
    // The same file and the same names as in the versions in Java. They stored other types too, so read them all as text
    private val file by lazy { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }

    actual fun text(name: String, or: String) = file.all[name]?.toString() ?: or
    actual fun set(name: String, value: String?) = file.edit().run { if (value == null) remove(name) else putString(name, value) }.apply()
}

actual fun randomBytes(n: Int) = ByteArray(n).also { java.security.SecureRandom().nextBytes(it) }

actual val driveFolder: Path get() = (context.getExternalFilesDir(null) ?: context.filesDir).toOkioPath() / "drives"

actual fun aes(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray? = try {
    val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
    Cipher.getInstance("AES/CBC/PKCS5Padding").run { init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(data) }
} catch (_: GeneralSecurityException) { null }

actual val cacheFiles: Path get() = context.cacheDir.toOkioPath()

actual val mapFolder: Path? get() = context.getExternalFilesDir("maps")?.toOkioPath() // adb can write there (tools/install_maps.sh)

actual val downloadFolder: Path? get() = context.getExternalFilesDir(null)?.toOkioPath()?.div("download")

actual fun freeSpace(folder: Path) = folder.toFile().usableSpace

actual fun decomposed(text: String, compatible: Boolean): String = Normalizer.normalize(text, if (compatible) Normalizer.Form.NFKD else Normalizer.Form.NFD)

internal actual fun httpClient(config: HttpClientConfig<*>.() -> Unit) = HttpClient(OkHttp, config)
