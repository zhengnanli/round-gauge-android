package dev.roundgauge.map

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import dev.roundgauge.Model
import dev.roundgauge.flag
import dev.roundgauge.log
import dev.roundgauge.nav.Track
import dev.roundgauge.set
import dev.roundgauge.ui.App
import dev.roundgauge.ui.Line
import dev.roundgauge.ui.Screen
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.source
import org.maplibre.android.maps.MapView

class MainActivity : ComponentActivity() {
    private var holes by mutableStateOf(emptyList<DpRect>())
    private var shown by mutableStateOf(false)
    private var mayRest by mutableStateOf(false) // Android may stop the app while the phone is locked
    private var hearsNotes by mutableStateOf(false)
    private var surface: MapLibreSurface? = null

    override fun onCreate(state: Bundle?) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            preferredRefreshRate = MapLibreSurface.CALM
        }
        window.setDecorFitsSystemWindows(false)
        window.isNavigationBarContrastEnforced = false
        super.onCreate(state)
        val model = Phone.open().model
        window.decorView.setOnApplyWindowInsetsListener { v, w ->
            val d = resources.displayMetrics.density
            val wide = v.width > v.height
            holes = if (wide) w.displayCutout?.boundingRects.orEmpty().map { DpRect((it.left / d).dp, (it.top / d).dp, (it.right / d).dp, (it.bottom / d).dp) } else emptyList()
            v.onApplyWindowInsets(w)
        }
        setContent {
            val phone = Phone.now
            if (phone != null) App(phone.model, remember(phone) { PhoneScreen(phone) })
            LaunchedEffect(phone) { if (phone == null) finishAndRemoveTask() } // "Stop" in the note
            val light = phone?.model?.theme?.light == true
            LaunchedEffect(light) {
                val dark = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (light) dark else 0, dark)
            }
        }
        if (state == null) take(intent, model)
        run()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        take(i, Phone.open().model)
        run()
    }

    override fun onStart() {
        super.onStart()
        shown = true
        mayRest = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        hearsNotes = getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(this, PhoneNotes::class.java))
        Phone.now?.model?.run { visible(true); lookForFiles() }
    }

    override fun onStop() {
        super.onStop()
        shown = false
        Phone.now?.model?.visible(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && !allowed) Phone.close() // no service holds it
    }

    /** The bars of the system come back for a moment with a swipe from the edge */
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has) window.insetsController?.run {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        surface?.touched()
        return super.dispatchTouchEvent(e)
    }

    // The permissions and the service

    private val allowed get() = NEEDS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private val question = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.isEmpty()) return@registerForActivityResult // the question went away without an answer
        if (allowed) run() else Phone.now?.model?.navigator?.tell("The map needs precise location and Bluetooth")
    }

    private fun run() {
        if (!allowed) return question.launch(NEEDS + Manifest.permission.POST_NOTIFICATIONS)
        startForegroundService(Intent(this, GaugeService::class.java))
        Phone.now?.model?.visible(true) // with the permission it can find the position
        // Some phones stop an app soon after they are locked, also one with a foreground service: ask once
        if (dev.roundgauge.Settings.flag("asked", false) || getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) return
        dev.roundgauge.Settings.set("asked", true)
        askBattery()
    }

    @SuppressLint("BatteryLife") // the gauge needs the position while the phone is locked
    private fun askBattery() = startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, me))
    private val me get() = Uri.parse("package:$packageName")

    // Other apps

    /**
     * A place (geo:), a link of Google Maps, a text with one, or a GPX file. For tests: adb shell am start -n dev.roundgauge.map/.MainActivity
     * --es demo san_francisco (or route, with --ei kmh 400 at this speed, with --ei wrong 4 it leaves the route four times, or "off": the real position), and with a geo: address --ez go true to start the navigation
     */
    private fun take(i: Intent, model: Model) {
        when (val demo = i.getStringExtra("demo")) {
            null -> {}
            "off" -> model.stopShow()
            else -> model.demo(demo == "route", i.getIntExtra("kmh", 0), i.getIntExtra("wrong", 0))
        }
        val u = i.data
        if (u?.scheme == "content") return track(u, model)
        val text = (if (i.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT) else u?.toString()) ?: return
        model.asked = Model.Asked(text, i.getBooleanExtra("go", false))
    }

    private fun track(u: Uri, model: Model) {
        lifecycleScope.launch {
            try {
                model.track = withContext(Dispatchers.IO) { Track.read(contentResolver.openInputStream(u)?.use { it.readBytes() } ?: throw IOException("The file cannot be read")) }
            } catch (e: Exception) {
                if (e !is IOException && e !is SecurityException) throw e
                log("track: $e")
                model.navigator.tell(e.message ?: "The file cannot be read")
            }
        }
    }

    private inner class PhoneScreen(private val phone: Phone) : Screen {
        override val device = "phone"
        override val version get() = packageManager.getPackageInfo(packageName, 0).run { "$versionName ($longVersionCode)" }
        override val holes get() = this@MainActivity.holes
        override val advice get() = if (mayRest) listOf("Allow running while locked" to ::askBattery) else emptyList()

        @Composable override fun Map(control: MapControl, modifier: Modifier) {
            val view = remember { MapView(this@MainActivity).apply { onCreate(null) } }
            DisposableEffect(control) {
                var open = true
                view.getMapAsync { map ->
                    if (!open) return@getMapAsync
                    val s = MapLibreSurface(this@MainActivity, view, map)
                    surface = s
                    control.open(s)
                    if (shown) s.run(true)
                }
                val life = LifecycleEventObserver { _, e ->
                    when (e) {
                        Lifecycle.Event.ON_START -> { view.onStart(); surface?.run(true) }
                        Lifecycle.Event.ON_RESUME -> view.onResume()
                        Lifecycle.Event.ON_PAUSE -> view.onPause()
                        Lifecycle.Event.ON_STOP -> { surface?.run(false); view.onStop() }
                        else -> {}
                    }
                }
                lifecycle.addObserver(life) // it hears of the past ones too
                onDispose {
                    open = false
                    lifecycle.removeObserver(life)
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
                    surface?.run(false)
                    surface = null
                    view.onDestroy()
                }
            }
            AndroidView({ view }, modifier)
        }

        @Composable override fun Back(action: () -> Unit) = BackHandler(onBack = action)

        @Composable override fun Awake(on: Boolean) {
            val view = LocalView.current
            LaunchedEffect(on) { view.keepScreenOn = on }
        }

        @Composable override fun picker(take: (List<Area.Chosen>) -> Unit): () -> Unit {
            val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { all ->
                if (all.isNotEmpty()) take(all.map { u -> Area.Chosen(name(u)) { (contentResolver.openInputStream(u) ?: throw okio.IOException("The file cannot be read")).source() } })
            }
            return { open.launch(arrayOf("*/*")) }
        }

        private fun name(u: Uri) = contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: u.lastPathSegment ?: ""

        @Composable override fun saver(): (String, String) -> Unit {
            var words by remember { mutableStateOf("") }
            val open = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> // of another type Android changes the name
                if (u != null) lifecycleScope.launch {
                    val problem = withContext(Dispatchers.IO) { runCatching { contentResolver.openOutputStream(u)!!.use { it.write(words.encodeToByteArray()) } }.exceptionOrNull() }
                    phone.model.navigator.tell(if (problem == null) "The drive is saved" else "The file was not written")
                }
            }
            return { name, text -> words = text; open.launch(name) }
        }

        @Composable override fun GaugeLines() {
            Line("Music and calls", if (hearsNotes) "On" else "Off", opens = true) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            val watch = phone.watch
            Line("Vela Nav on a CMF watch", if (!watch.on) "Off" else watch.state.ifEmpty { "On" }) { watch.turn(!watch.on) }
        }

        @Composable override fun MapLines() = Line("Open Google Maps links here", opens = true) { startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, me)) }

        @Composable override fun AppLines() = Line("Stop and close") {
            stopService(Intent(this@MainActivity, GaugeService::class.java))
            Phone.close()
        }

        @Composable override fun GpsRows() = Satellites(phone.model.miles, shown, phone.locator.allowed, phone.locator.firstFix)
    }

    private companion object {
        val NEEDS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    }
}
