package dev.roundgauge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import dev.roundgauge.nav.GpsReading
import dev.roundgauge.nav.Point

/**
 * Asks the GPS receiver itself. The combined ("fused") position of some phones is not enough in a car: that of Xiaomi
 * turns GPS down to once in 5 minutes when the app leaves the screen, and does not turn it up again.
 */
@SuppressLint("MissingPermission") // it asks for nothing without the permission
class AndroidLocator(private val context: Context) : Locator {
    private val main = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(LocationManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private var motion = sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) // null: the phone has none

    // A foreground service alone may sleep when the phone is locked
    private val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "roundgauge:link").apply { setReferenceCounted(false) }
    private lateinit var events: Locator.Events
    private var pace = Locator.Pace.OFF
    private var exactAt = 0L
    private var roughAsked = false

    /** Milliseconds that the receiver needed for its first position after it was turned on; null: none yet */
    var firstFix: Long? = null; private set
    private var onAt: Long? = null

    val allowed get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    override val restsParked = true
    override val problem get() = if (!allowed) "The location is not allowed" else if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) "Location is off" else null
    override val hint: String? = null // the app asks by itself
    override fun open(events: Locator.Events) { this.events = events }

    override fun set(pace: Locator.Pace) {
        val real = if (pace == Locator.Pace.OFF && motion == null && this::events.isInitialized) Locator.Pace.SLOW else pace // it cannot hear when the phone moves
        val was = this.pace
        this.pace = real
        main.removeCallbacks(watch)
        motion?.let { sensors.cancelTriggerSensor(moves, it) }
        if (!allowed) return
        if (real == Locator.Pace.OFF && !stopped && !sensors.requestTriggerSensor(moves, motion)) { motion = null; return set(pace) }
        val exactly = LocationManager.GPS_PROVIDER
        exactAt = ticks() - 60_000 // until the first signal any position is welcome
        if (real == Locator.Pace.OFF) { manager.removeUpdates(gps); onAt = null }
        else {
            if (was == Locator.Pace.OFF) { onAt = ticks(); firstFix = null }
            if (manager.hasProvider(exactly)) manager.requestLocationUpdates(exactly, LocationRequest.Builder(ms).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(), main::post, gps)
        }
        if (roughAsked) { manager.removeUpdates(rough); roughAsked = false } // it had another interval
        askRough()
        if (real == Locator.Pace.FAST || real == Locator.Pace.LOOK) { awake.acquire(); main.postDelayed(watch, 5000) } else if (awake.isHeld) awake.release()
    }

    private val ms get() = when (pace) { Locator.Pace.FAST -> 1000L; Locator.Pace.LOOK -> 10_000L; else -> 20_000L }

    /** The app ends: the phone need not wake it any more */
    fun stop() {
        stopped = true
        set(Locator.Pace.OFF)
    }

    private var stopped = false

    /** Cell towers and Wi-Fi only while the GPS receiver is silent: each of these positions may cost a scan */
    private fun askRough() {
        val want = pace == Locator.Pace.SLOW || pace == Locator.Pace.FAST && ticks() - exactAt >= 10_000
        if (want == roughAsked || !manager.hasProvider(LocationManager.NETWORK_PROVIDER)) return
        roughAsked = want
        if (want) manager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, LocationRequest.Builder(if (pace == Locator.Pace.SLOW) ms else 5000).build(), main::post, rough)
        else manager.removeUpdates(rough)
    }

    /** Also without any signal, for example in a garage */
    private val watch: Runnable = object : Runnable {
        override fun run() {
            main.postDelayed(this, 5000)
            askRough()
        }
    }

    private val gps = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            exactAt = ticks()
            onAt?.let { firstFix = exactAt - it }
            onAt = null
            events.moved(l.reading())
        }
        override fun onProviderDisabled(provider: String) = events.changed()
        override fun onProviderEnabled(provider: String) = events.changed()
    }

    private val rough = LocationListener { events.moved(it.reading()) }

    private val moves = object : TriggerEventListener() {
        override fun onTrigger(e: TriggerEvent) { // only once for each request
            awake.acquire(5000)
            main.post { events.stirred() }
        }
    }

    override fun last(): Reading? {
        if (!allowed) return null
        var best: Location? = null
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)) {
            val l = (if (manager.hasProvider(p)) manager.getLastKnownLocation(p) else null) ?: continue
            val b = best
            // The newest one, but a rough one only when it is much newer
            if (b == null || l.elapsedRealtimeMillis > b.elapsedRealtimeMillis + if (l.accuracy > b.accuracy + 50) 300_000 else 0) best = l
        }
        return best?.reading()
    }
}

private fun Location.reading() = Reading(
    GpsReading(
        Point(latitude, longitude), if (hasAccuracy()) accuracy.toDouble() else null, if (Build.VERSION.SDK_INT >= 34 && hasMslAltitude()) mslAltitudeMeters else null, if (hasAltitude()) altitude else null,
        if (hasVerticalAccuracy()) verticalAccuracyMeters.toDouble() else null, if (hasSpeed()) speed.toDouble() else null, if (hasSpeedAccuracy()) speedAccuracyMetersPerSecond.toDouble() else null,
        if (hasBearing()) bearing.toDouble() else null, if (hasBearingAccuracy()) bearingAccuracyDegrees.toDouble() else null, time,
    ),
    elapsedRealtimeMillis, exact = provider == LocationManager.GPS_PROVIDER,
)
