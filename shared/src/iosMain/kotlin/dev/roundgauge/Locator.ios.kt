package dev.roundgauge

import dev.roundgauge.nav.GpsReading
import dev.roundgauge.nav.Point
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreLocation.*
import platform.Foundation.NSError
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeIntervalSinceNow
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.darwin.NSObject

/** iOS starts the app when the gauge appears. So the position is off without the gauge, and nothing has to listen for a drive. */
@OptIn(ExperimentalForeignApi::class)
class AppleLocator : Locator {
    private val manager = CLLocationManager()
    private lateinit var events: Locator.Events
    private val status get() = manager.authorizationStatus
    private val allowed get() = status == kCLAuthorizationStatusAuthorizedAlways || status == kCLAuthorizationStatusAuthorizedWhenInUse
    private var pace = Locator.Pace.OFF

    override val restsParked = false
    override val problem get() = if (allowed) null else "The location is not allowed"
    override val hint get() = when {
        status == kCLAuthorizationStatusDenied || status == kCLAuthorizationStatusRestricted -> "Allow the location, so that the gauge can show its map."
        status == kCLAuthorizationStatusAuthorizedWhenInUse -> "Set the location to \"Always\". Then the app starts by itself when the gauge turns on."
        manager.accuracyAuthorization != CLAccuracyAuthorization.CLAccuracyAuthorizationFullAccuracy -> "Turn on \"Precise Location\"."
        else -> null
    }

    override fun open(events: Locator.Events) {
        this.events = events
        manager.delegate = delegate // tells the permission at once
        manager.desiredAccuracy = kCLLocationAccuracyBestForNavigation
        manager.activityType = CLActivityTypeAutomotiveNavigation
        manager.pausesLocationUpdatesAutomatically = false
        manager.allowsBackgroundLocationUpdates = true
    }

    override fun set(pace: Locator.Pace) {
        this.pace = pace
        ask()
        if (pace != Locator.Pace.OFF && allowed) manager.startUpdatingLocation() else manager.stopUpdatingLocation()
    }

    override fun last() = manager.location?.reading()

    private fun ask() {
        if (UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateActive) return
        when (status) {
            kCLAuthorizationStatusNotDetermined -> manager.requestWhenInUseAuthorization()
            kCLAuthorizationStatusAuthorizedWhenInUse -> manager.requestAlwaysAuthorization() // iOS shows this question once only
            else -> {}
        }
    }

    /** iOS keeps only a weak reference to it */
    private val delegate = object : NSObject(), CLLocationManagerDelegateProtocol {
        override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
            set(pace)
            events.changed()
        }

        override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
            val l = didUpdateLocations.lastOrNull() as? CLLocation ?: return
            if (l.horizontalAccuracy >= 0 && -l.timestamp.timeIntervalSinceNow < 10) events.moved(l.reading())
        }

        override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) = log("No position: ${didFailWithError.localizedDescription}")
    }

    private fun CLLocation.reading(): Reading {
        fun known(v: Double, sure: Double = v) = v.takeIf { sure >= 0 }
        val from = sourceInformation
        return Reading(
            GpsReading(
                coordinate.useContents { Point(latitude, longitude) }, known(horizontalAccuracy), known(altitude, verticalAccuracy), known(ellipsoidalAltitude, verticalAccuracy), known(verticalAccuracy),
                known(speed), known(speedAccuracy), known(course), known(courseAccuracy), (timestamp.timeIntervalSince1970 * 1000).toLong(), floor?.level?.toInt(),
                if (from?.isSimulatedBySoftware() == true) "A simulation" else if (from?.isProducedByAccessory() == true) "An accessory" else null,
            ),
            ticks() + (timestamp.timeIntervalSinceNow * 1000).toLong(),
        )
    }
}
