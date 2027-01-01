package dev.roundgauge

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.value
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer
import okio.use
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCBlockSizeAES128
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.Foundation.*
import platform.Security.SecRandomCopyBytes
import platform.Security.kSecRandomDefault
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import platform.posix.CLOCK_MONOTONIC
import platform.posix.clock_gettime_nsec_np
import platform.posix.size_tVar

@OptIn(ExperimentalForeignApi::class)
actual fun ticks() = (clock_gettime_nsec_np(CLOCK_MONOTONIC.toUInt()) / 1_000_000u).toLong() // it goes on during sleep on Apple systems

actual fun now() = (NSDate().timeIntervalSince1970 * 1000).toLong()

actual fun offsetMinutes(at: Long) = (NSTimeZone.localTimeZone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(at / 1000.0)) / 60).toInt()

actual val assets = "asset://compose-resources/composeResources/dev.roundgauge.resources/files/"

actual val usesMiles get() = NSLocale.currentLocale.countryCode in setOf("US", "GB", "LR")

private fun folder(kind: ULong) = (NSSearchPathForDirectoriesInDomains(kind, NSUserDomainMask, true).first() as String).toPath()
actual val privateFiles: Path get() = folder(NSApplicationSupportDirectory)

@OptIn(BetaInteropApi::class)
actual fun log(text: String) {
    NSLog("%@", NSString.create(string = text)) // a String of Kotlin would go there as C characters, and end the app
    LogFile.add(text)
}

/** A text file that the driver can share. It holds no positions */
@OptIn(ExperimentalForeignApi::class)
object LogFile {
    val path = folder(NSDocumentDirectory) / "round-gauge-log.txt"
    private val queue = dispatch_queue_create("log", null)
    private val time = NSDateFormatter().apply {
        locale = NSLocale("en_US_POSIX")
        dateFormat = "yyyy-MM-dd HH:mm:ss"
    }

    init {
        if ((FileSystem.SYSTEM.metadataOrNull(path)?.size ?: 0) > 2_000_000) FileSystem.SYSTEM.delete(path)
        // Can be written while the iPhone is locked
        if (!FileSystem.SYSTEM.exists(path)) NSFileManager.defaultManager.createFileAtPath(path.toString(), null, mapOf(NSFileProtectionKey to NSFileProtectionCompleteUntilFirstUserAuthentication))
    }

    fun add(text: String) {
        val at = NSDate()
        dispatch_async(queue) {
            try { FileSystem.SYSTEM.appendingSink(path).buffer().use { it.writeUtf8("${time.stringFromDate(at)}  $text\n") } } catch (_: IOException) {} // the disk is full
        }
    }
}

actual object Settings {
    private val all get() = NSUserDefaults.standardUserDefaults
    actual fun text(name: String, or: String) = when (val value = all.objectForKey(name)) {
        null -> or
        is NSData -> value.text()
        else -> value.toString()
    }
    actual fun set(name: String, value: String?) = if (value == null) all.removeObjectForKey(name) else all.setObject(value, name)

    // The version in Swift stored lists as JSON in bytes, and the key of the phone as its 16 bytes, which are Base64 on Android
    @OptIn(BetaInteropApi::class)
    private fun NSData.text() = if (length.toInt() == 16) base64EncodedStringWithOptions(0u) else NSString.create(data = this, encoding = NSUTF8StringEncoding)?.toString() ?: ""

    /** Other names in the version in Swift, up to 1.3.0 */
    fun migrate() {
        all.arrayForKey("home")?.let { place ->
            if (place.size == 2) { set("homeLat", "${place[0]}"); set("homeLon", "${place[1]}") }
            set("home", null)
        }
        if (all.objectForKey("parked") != null) {
            val number = { name: String -> Regex("\"$name\":(-?[0-9.]+)").find(text("parked", ""))?.groupValues?.get(1) }
            set("parkLat", number("latitude"))
            set("parkLon", number("longitude"))
            set("parked", null)
        }
        if (all.objectForKey("records") != null) { set("drives", "${flag("records", true)}"); set("records", null) }
        if (flag("gaugeUnpaired", false)) set("gauge", "")
        set("gaugeUnpaired", null)
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun randomBytes(n: Int) = ByteArray(n).also { check(SecRandomCopyBytes(kSecRandomDefault, n.toULong(), it.refTo(0)) == 0) }

@OptIn(ExperimentalForeignApi::class)
actual val driveFolder: Path by lazy {
    (privateFiles / "drives").also {
        NSFileManager.defaultManager.createDirectoryAtPath(it.toString(), withIntermediateDirectories = true, attributes = null, error = null)
        NSURL.fileURLWithPath(it.toString()).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun aes(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray? = memScoped {
    if (data.isEmpty()) return null
    val out = ByteArray(data.size + kCCBlockSizeAES128.toInt())
    val size = alloc<size_tVar>()
    val done = CCCrypt(
        if (encrypt) kCCEncrypt else kCCDecrypt, kCCAlgorithmAES, kCCOptionPKCS7Padding, key.refTo(0), key.size.toULong(), iv.refTo(0),
        data.refTo(0), data.size.toULong(), out.refTo(0), out.size.toULong(), size.ptr,
    )
    if (done == kCCSuccess) out.copyOf(size.value.toInt()) else null
}

actual val cacheFiles: Path get() = folder(NSCachesDirectory)

/** The Files app shows it too */
@OptIn(ExperimentalForeignApi::class)
actual val mapFolder: Path? by lazy {
    val maps = folder(NSDocumentDirectory) / "maps"
    val url = NSURL.fileURLWithPath(maps.toString(), isDirectory = true)
    NSFileManager.defaultManager.createDirectoryAtURL(url, withIntermediateDirectories = true, attributes = null, error = null)
    url.setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null) // they are large, and can be copied again
    maps
}

actual val downloadFolder: Path? get() = privateFiles / "downloads"

@OptIn(ExperimentalForeignApi::class)
actual fun freeSpace(folder: Path): Long {
    val key = NSURLVolumeAvailableCapacityForImportantUsageKey // with what iOS would delete for it
    return (NSURL.fileURLWithPath(folder.toString()).resourceValuesForKeys(listOf(key), error = null)?.get(key) as? NSNumber)?.longLongValue ?: Long.MAX_VALUE
}

@OptIn(BetaInteropApi::class)
actual fun decomposed(text: String, compatible: Boolean) =
    NSString.create(string = text).run { if (compatible) decomposedStringWithCompatibilityMapping else decomposedStringWithCanonicalMapping }

internal actual fun httpClient(config: HttpClientConfig<*>.() -> Unit) = HttpClient(Darwin) {
    config()
    engine { configureSession { setURLCache(null) } } // ktor itself leaves out the cookies
}
