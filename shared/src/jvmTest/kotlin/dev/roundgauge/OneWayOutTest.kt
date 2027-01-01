package dev.roundgauge

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Only Internet.kt opens connections, with the client that Platform.kt makes. Three parts of the phones cannot use it, and ask Internet.allows() and note() themselves:
 * the map of Android (RoundGauge.kt), the map of the iPhone (MapGate.swift), and its downloads in the background (Downloads.ios.kt)
 */
class OneWayOutTest {
    private val ways = listOf(
        "HttpClient(", "httpClient(", "ktor.client.engine", "Internet.client", "openConnection", "HttpURLConnection", "okhttp3", "Socket(", "WebView", "Geocoder",
        "NSURLSession", "URLSession(", "NWConnection", "CFStream", "dataWithContentsOfURL", "stringWithContentsOfURL", "MKLocalSearch",
    )

    @Test fun oneWayOut() {
        val files = listOf("shared/src", "androidApp/src", "iosApp/App").flatMap { File(System.getProperty("root"), it).walk() }.filter { it.extension in listOf("kt", "swift") && "Test/" !in it.path }
        assertTrue(files.size > 10)
        for (f in files) for (way in ways) if (way in f.readText()) assertTrue(f.name in listOf("Internet.kt", "RoundGauge.kt", "MapGate.swift", "Downloads.ios.kt") || f.name.startsWith("Platform."), "${f.name} uses $way")
    }
}
