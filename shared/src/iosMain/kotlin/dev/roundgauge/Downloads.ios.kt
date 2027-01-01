package dev.roundgauge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.roundgauge.map.Area
import dev.roundgauge.ui.Downloads
import kotlin.math.roundToInt
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.Foundation.*
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** Downloads whole map files, one after the other. iOS goes on with it while the app is closed. On the main thread */
class AppleDownloads : Downloads {
    private var queue by mutableStateOf(read())
    private var state by mutableStateOf("Waiting") // of the first one
    private var part by mutableStateOf<Float?>(null)
    private var converts by mutableStateOf(false)
    private var refused by mutableStateOf(false) // iOS does not want it in the background
    override var problem by mutableStateOf<String?>(null); private set
    override val all get() = queue.mapIndexed { i, s -> Downloads.Load(s, if (i == 0) state else "Waiting", if (i == 0) part else null, stops = i > 0 || !converts) }
    override val needsScreen get() = converts || refused && queue.isNotEmpty()

    /** iOS wants to know when all is done in the background */
    var finished: (() -> Unit)? = null

    private lateinit var area: Area
    private lateinit var scope: CoroutineScope
    private val files = FileSystem.SYSTEM
    private val folder = downloadFolder!!
    private var tries = 0
    private var again: NSData? = null
    private var shownAt = 0L

    private val session by lazy { NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier("dev.roundgauge.ios.maps").named(), ears, NSOperationQueue.mainQueue) }

    /** While the app is on the screen: when iOS refuses a download in the background, or for another server. A new one makes a new connection */
    private var plain: NSURLSession? = null
    private fun renewPlain(): NSURLSession {
        plain?.finishTasksAndInvalidate()
        return NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.ephemeralSessionConfiguration.named(), ears, NSOperationQueue.mainQueue).also { plain = it }
    }

    private fun NSURLSessionConfiguration.named() = apply { HTTPAdditionalHeaders = mapOf<Any?, Any?>("User-Agent" to Internet.AGENT) }

    private fun read(): List<Area.State> = try {
        Json.parseToJsonElement(Settings.text("downloads", "[]")).jsonArray.map { e -> e.jsonObject.let { Area.State(it.getValue("name").jsonPrimitive.content, it.getValue("url").jsonPrimitive.content) } }
    } catch (e: RuntimeException) { // it is damaged
        log("downloads: ${e.message}")
        emptyList()
    }

    private fun set(all: List<Area.State>) {
        queue = all
        Settings.set("downloads", if (all.isEmpty()) null else buildJsonArray { for (s in all) addJsonObject { put("name", s.name); put("url", s.address) } }.toString())
    }

    /** At the start of the app */
    fun open(area: Area, scope: CoroutineScope) {
        this.area = area
        this.scope = scope
        try {
            files.createDirectories(folder)
            if (queue.isEmpty()) files.list(folder).forEach { files.deleteRecursively(it) }
        } catch (e: IOException) { log("downloads: ${e.message}") }
        val first = queue.firstOrNull() ?: return
        session.getAllTasksWithCompletionHandler { tasks ->
            dispatch_async(dispatch_get_main_queue()) {
                val runs = tasks.orEmpty().any { it is NSURLSessionTask && it.taskDescription == first.name && it.state == NSURLSessionTaskStateRunning }
                if (queue.firstOrNull() == first && !converts && !runs) start()
            }
        }
    }

    /** The app comes on the screen. Only there it has the time to convert a file */
    fun seen() { queue.firstOrNull()?.let { if (it.isThere && !converts) take(it) } }

    override fun add(map: Area.State) {
        problem = null
        if (queue.any { it.name == map.name }) return
        set(queue + map)
        if (queue.size == 1) start()
    }

    /** Not while it is converted */
    override fun stop(map: Area.State) {
        val i = queue.indexOfFirst { it.name == map.name }
        if (i < 0 || i == 0 && converts) return
        if (i > 0) return set(queue - queue[i])
        next()
        for (s in listOfNotNull(session, plain)) s.getAllTasksWithCompletionHandler { tasks -> tasks.orEmpty().forEach { if (it is NSURLSessionTask && it.taskDescription == map.name) it.cancel() } }
    }

    /** The driver does not want the internet any more. A file that is converted has come already */
    override fun stopAll() = queue.reversed().forEach(::stop)

    private val Area.State.file: Path get() = folder / "file.$kind"
    private val Area.State.isThere get() = Settings.text("downloaded", "") == name && files.exists(file)

    private fun start() {
        val s = queue.firstOrNull() ?: return
        if (s.isThere) return take(s)
        if (!Internet.allows(agreed = true)) return stopAll()
        val url = NSURL.URLWithString(s.address) ?: return fail(s, "this is no address")
        Internet.note(url.host ?: "", "Download of a map file", url.path ?: "")
        state = "Waiting"
        part = null
        val by = if (refused) renewPlain() else session
        val task = again?.let { by.downloadTaskWithResumeData(it) } ?: by.downloadTaskWithURL(url)
        again = null
        task.taskDescription = s.name
        task.resume()
    }

    private fun next() {
        queue.firstOrNull()?.let { try { files.delete(it.file) } catch (e: IOException) { log("downloads: ${e.message}") } }
        Settings.set("downloaded", null)
        Settings.set("converting", null)
        tries = 0
        again = null
        refused = false
        state = "Waiting"
        part = null
        set(queue.drop(1))
        start()
    }

    private fun fail(s: Area.State, why: String) {
        problem = "${s.name}: $why"
        log("The download of a map failed: $why")
        next()
    }

    private fun take(s: Area.State) {
        if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground) { state = "Open the app to finish it"; return }
        // If iOS has stopped the app at this two times, the file is too large for this iPhone
        val before = Settings.number("converting", 0.0).toInt()
        if (before >= 2) return fail(s, "this map is too large for this iPhone")
        converts = true
        state = "Making the map and the search"
        scope.launch {
            area.busy.first { !it } // another map
            Settings.set("converting", "${before + 1}")
            area.keep(s, s.file)
            area.busy.first { !it }
            converts = false
            if (files.exists(s.file)) fail(s, area.state.value) else { log("A map was downloaded"); next() }
        }
    }

    /** What the session tells, on the main thread */
    private val ears = object : NSObject(), NSURLSessionDownloadDelegateProtocol {
        override fun URLSession(session: NSURLSession, downloadTask: NSURLSessionDownloadTask, didWriteData: Long, totalBytesWritten: Long, totalBytesExpectedToWrite: Long) {
            if (downloadTask.taskDescription != queue.firstOrNull()?.name || downloadTask.code !in 0..299 || ticks() - shownAt < 300) return
            shownAt = ticks()
            val all = totalBytesExpectedToWrite
            part = if (all > 0) totalBytesWritten.toFloat() / all else null
            state = if (all > 0) "${(totalBytesWritten / 1e6).roundToInt()} of ${(all / 1e6).roundToInt()} MB" else "${(totalBytesWritten / 1e6).roundToInt()} MB"
        }

        @OptIn(ExperimentalForeignApi::class)
        override fun URLSession(session: NSURLSession, downloadTask: NSURLSessionDownloadTask, didFinishDownloadingToURL: NSURL) {
            val s = queue.firstOrNull() ?: return
            if (downloadTask.taskDescription != s.name || downloadTask.code != 200 && downloadTask.code != 206) return
            try { // the file goes away after this function
                files.delete(s.file)
                files.atomicMove(didFinishDownloadingToURL.path!!.toPath(), s.file)
                Settings.set("downloaded", s.name)
            } catch (e: IOException) { log("A downloaded file cannot be kept: ${e.message}") }
        }

        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            val s = queue.firstOrNull() ?: return
            if (task.taskDescription != s.name) return // stopped by the driver
            if (s.isThere) return take(s)
            val e = didCompleteWithError
            val code = task.code
            log("A download stopped: ${if (e != null) "${e.domain} ${e.code}" else "the server says $code"}")
            if (!refused && e?.domain == NSURLErrorDomain && e?.code in NOT_BEHIND) {
                refused = true
                return start()
            }
            again = e?.userInfo?.get(NSURLSessionDownloadTaskResumeData) as? NSData
            tries = if (again == null) tries + 1 else 1 // it has got further
            // Some of the servers of Geofabrik refuse a file that the others have. The same connection leads to the same one
            if (code == 403) refused = true
            if (tries >= MOST_TRIES || code == 404) return fail(s, e?.localizedDescription ?: "the server says $code")
            state = "Trying again"
            scope.launch { delay(2000L * tries); if (queue.firstOrNull() == s && !converts) start() }
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            finished?.invoke()
            finished = null
        }
    }

    private val NSURLSessionTask.code get() = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 200

    private companion object {
        const val MOST_TRIES = 8
        val NOT_BEHIND = listOf(NSURLErrorUnknown, NSURLErrorBackgroundSessionRequiresSharedContainer, NSURLErrorBackgroundSessionInUseByAnotherProcess, NSURLErrorBackgroundSessionWasDisconnected)
    }
}
