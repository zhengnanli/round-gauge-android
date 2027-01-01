package dev.roundgauge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.ComposeUIViewController
import dev.roundgauge.link.AppleRadio
import dev.roundgauge.map.Area
import dev.roundgauge.map.MapControl
import dev.roundgauge.map.MapSurface
import dev.roundgauge.map.Picture
import dev.roundgauge.nav.Roads
import dev.roundgauge.nav.Route
import dev.roundgauge.ui.App
import dev.roundgauge.ui.Line
import dev.roundgauge.ui.Screen
import dev.roundgauge.ui.Words
import dev.roundgauge.ui.colors
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.MainScope
import okio.FileSystem
import okio.ForwardingSource
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeData
import platform.darwin.NSObject

/** What is in Swift, because Kotlin cannot see its libraries */
interface SwiftParts {
    val roads: Roads

    /** hole: where the camera is in the screen, while the iPhone lies on its side; else null */
    fun map(hole: (Hole?) -> Unit): MapOfPhone

    /** The button of iOS that may read the clipboard without a question */
    fun paste(take: (String) -> Unit): UIView

    /** The card on the lock screen. null: no drive */
    fun card(turn: Turn?)
}

interface MapOfPhone : MapSurface { val view: UIView }

class Hole(val left: Double, val top: Double, val right: Double, val bottom: Double)

/** colors: #rrggbb */
class Turn(val goal: String, val arrow: Int, val distance: String, val street: String, val exit: String, val time: String, val arrival: String, val panel: String, val ink: String, val soft: String)

/** Made when the app starts, also in the background, where there is no screen */
class Phone(internal val swift: SwiftParts) : Model.Phone {
    init { Settings.migrate() }

    private val scope = MainScope()
    override val name = UIDevice.currentDevice.name.takeIf { n -> n.any { it in '!'..'~' } } ?: UIDevice.currentDevice.model // the gauge has ASCII letters only
    @OptIn(ExperimentalForeignApi::class)
    override val width = UIScreen.mainScreen.bounds.useContents { minOf(size.width, size.height) }
    override val radio = AppleRadio()
    override val locator = AppleLocator()
    override val voice = AppleVoice()
    override val roads get() = swift.roads
    override val downloads = AppleDownloads()
    internal val model = Model(this, scope)

    init {
        model.open()
        downloads.open(model.area, scope)
        on(UIApplicationDidBecomeActiveNotification) {
            model.visible(true)
            model.lookForFiles()
            downloads.seen()
        }
        on(UIApplicationDidEnterBackgroundNotification) { model.visible(false) }
    }

    private fun on(what: String?, act: () -> Unit) { NSNotificationCenter.defaultCenter.addObserverForName(what, null, NSOperationQueue.mainQueue) { act() } }

    override fun turn(route: Route?, goal: String, model: Model) {
        val r = route.takeIf { !model.navigator.preview } ?: return swift.card(null)
        val t = model.theme
        swift.card(Turn(
            goal, r.arrow, Route.distance(r.toStep, model.miles), r.sign(goal), if (r.far) "" else r.next.exit.takeIf { it != "-" } ?: "",
            Route.time(r.secondsToGo), LocalTime.at(now() + (r.secondsToGo * 1000).toLong()).clock(model.miles), hash(t.panel), hash(t.ink), hash(t.soft),
        ))
    }

    private fun hash(color: Int) = "#" + (color and 0xFFFFFF).toString(16).padStart(6, '0')

    /** From another app: a place, a link or an address */
    fun ask(text: String) { model.asked = Model.Asked(text) }

    /** The answer to handleEventsForBackgroundURLSession */
    fun finished(done: () -> Unit) { downloads.finished = done }

    /** For the tests on a simulator: a drive without GPS */
    fun demo() = model.demo()

    fun screens(): UIViewController = ComposeUIViewController { App(model, remember { PhoneScreen(this) }) }
}

@OptIn(ExperimentalForeignApi::class)
fun image(p: Picture): UIImage? {
    val dots = IntArray(p.pixels.size) { i -> // iOS wants the colors multiplied with the alpha
        val c = p.pixels[i]
        val a = c ushr 24
        fun part(shift: Int) = ((c ushr shift and 255) * a + 127) / 255 shl shift
        a shl 24 or part(16) or part(8) or part(0)
    }
    return dots.usePinned { pinned ->
        val space = CGColorSpaceCreateDeviceRGB()
        val c = CGBitmapContextCreate(pinned.addressOf(0), p.width.toULong(), p.height.toULong(), 8u, p.width.toULong() * 4u, space, CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or kCGBitmapByteOrder32Little)
        val image = CGBitmapContextCreateImage(c)
        val out = image?.let { UIImage.imageWithCGImage(it, p.scale.toDouble(), UIImageOrientation.UIImageOrientationUp) }
        CGImageRelease(image)
        CGContextRelease(c)
        CGColorSpaceRelease(space)
        out
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalForeignApi::class)
private class PhoneScreen(private val phone: Phone) : Screen {
    private var hole by mutableStateOf<Hole?>(null)
    override val device = "iPhone"
    override val version = listOf("CFBundleShortVersionString", "CFBundleVersion").map { NSBundle.mainBundle.objectForInfoDictionaryKey(it) }.let { (name, build) -> "$name ($build)" }
    override val holes get() = listOfNotNull(hole?.let { DpRect(it.left.dp, it.top.dp, it.right.dp, it.bottom.dp) })
    override val advice get() = listOfNotNull(phone.locator.hint?.let { it to { open(UIApplicationOpenSettingsURLString) } })

    private fun open(address: String) { NSURL.URLWithString(address)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) } }

    @Composable override fun Map(control: MapControl, modifier: Modifier) {
        val map = remember { phone.swift.map { hole = it } }
        DisposableEffect(control) { control.open(map); onDispose {} }
        UIKitView({ map.view }, modifier, properties = UIKitInteropProperties(UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = false))
        val light = phone.model.theme.light
        LaunchedEffect(light) { // the clock and the battery above the map
            top()?.view?.window?.overrideUserInterfaceStyle = if (light) UIUserInterfaceStyle.UIUserInterfaceStyleLight else UIUserInterfaceStyle.UIUserInterfaceStyleDark
        }
    }

    @Composable override fun Awake(on: Boolean) = LaunchedEffect(on) { UIApplication.sharedApplication.idleTimerDisabled = on }

    @Composable override fun Paste(take: (String) -> Unit) = Column(Modifier.padding(14.dp, 6.dp)) {
        UIKitView({ phone.swift.paste(take) }, Modifier.width(110.dp).height(36.dp), properties = UIKitInteropProperties(UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = true))
        Words("A link of Google Maps or Apple Maps, or an address", 13, colors.soft, Modifier.fillMaxWidth().padding(top = 4.dp))
    }

    // Files

    private var ears: NSObject? = null // iOS holds the listeners of its pages weakly

    @Composable override fun picker(take: (List<Area.Chosen>) -> Unit): () -> Unit = {
        val page = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeData))
        page.allowsMultipleSelection = true
        val hears = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) = take(didPickDocumentsAtURLs.filterIsInstance<NSURL>().map { u ->
                Area.Chosen(u.lastPathComponent ?: "") {
                    u.startAccessingSecurityScopedResource()
                    object : ForwardingSource(FileSystem.SYSTEM.source(u.path!!.toPath())) {
                        override fun close() { super.close(); u.stopAccessingSecurityScopedResource() }
                    }
                }
            })
        }
        ears = hears
        page.delegate = hears
        show(page)
    }

    @Composable override fun saver(): (String, String) -> Unit = { name, text ->
        val file = NSTemporaryDirectory().toPath() / name
        FileSystem.SYSTEM.write(file) { writeUtf8(text) }
        share(file.toString())
    }

    private fun share(file: String) = show(UIActivityViewController(listOf(NSURL.fileURLWithPath(file)), null))

    private fun top(): UIViewController? {
        val scene = UIApplication.sharedApplication.connectedScenes.firstNotNullOfOrNull { it as? UIWindowScene }
        var page = scene?.windows?.firstNotNullOfOrNull { w -> (w as? UIWindow)?.takeIf { it.keyWindow }?.rootViewController }
        while (page?.presentedViewController != null) page = page.presentedViewController
        return page
    }

    private fun show(page: UIViewController) { top()?.presentViewController(page, true, null) }

    @Composable override fun AppLines() {
        Line("Share the log", opens = true) { share(LogFile.path.toString()) }
    }
}
