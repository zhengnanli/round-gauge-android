package dev.roundgauge.map

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.PowerManager
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import dev.roundgauge.ticks
import kotlin.math.roundToInt
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.gestures.MoveGestureDetector
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/** The map on the screen. MapControl says what it shows; here are the clock of its pictures and the fingers */
class MapLibreSurface(private val activity: Activity, private val view: MapView, private val map: MapLibreMap) : MapSurface {
    private val density = activity.resources.displayMetrics.density.toDouble()
    private lateinit var events: MapSurface.Events
    private var style: Style? = null
    private var room = DoubleArray(4) // pixels: left, top, right, bottom

    override val width get() = view.width / density
    override val height get() = view.height / density
    override val zoom get() = map.cameraPosition.zoom
    override val bearing get() = map.cameraPosition.bearing
    override val middle get() = map.cameraPosition.target.let { MapSurface.Spot(it?.latitude ?: 0.0, it?.longitude ?: 0.0) }
    override val area get() = map.projection.visibleRegion.latLngBounds.let { Squares(it.latitudeSouth, it.longitudeWest, it.latitudeNorth, it.longitudeEast) }
    override var pictures = 0L; private set

    @SuppressLint("ClickableViewAccessibility") // the taps go on to the map
    override fun open(events: MapSurface.Events) {
        this.events = events
        map.uiSettings.run {
            isCompassEnabled = false
            isLogoEnabled = false
            isAttributionEnabled = false // it is in the menu
            isTiltGesturesEnabled = false
        }
        map.setMaxZoomPreference(19.0)
        map.addOnMoveListener(object : MapLibreMap.OnMoveListener {
            override fun onMoveBegin(d: MoveGestureDetector) = events.dragged()
            override fun onMove(d: MoveGestureDetector) {}
            override fun onMoveEnd(d: MoveGestureDetector) {}
        })
        map.addOnMapClickListener { p -> map.projection.toScreenLocation(p).let { events.tapped(it.x / density, it.y / density) }; true }
        map.addOnMapLongClickListener { p -> map.projection.toScreenLocation(p).let { events.held(it.x / density, it.y / density) }; true }
        view.addOnDidFinishRenderingFrameListener { _, _, _ -> pictures++ }
        view.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB -> if (r - l != oldR - oldL || b - t != oldB - oldT) events.resized() }
        view.setOnTouchListener(Fingers())
    }

    // What it draws

    override fun style(json: String) {
        style = null
        map.setStyle(Style.Builder().fromJson(json)) {
            style = it
            events.styled()
        }
    }

    override fun picture(name: String, picture: Picture) {
        style?.addImage(name, Bitmap.createBitmap(picture.pixels, picture.width, picture.height, Bitmap.Config.ARGB_8888).apply { density = (160 * picture.scale).roundToInt() })
    }

    override fun put(source: String, json: String) { style?.getSourceAs<GeoJsonSource>(source)?.setGeoJson(json) }

    override fun show(ending: String, yes: Boolean) {
        for (l in style?.layers.orEmpty()) if (l.id.endsWith(ending)) l.setProperties(PropertyFactory.visibility(if (yes) Property.VISIBLE else Property.NONE))
    }

    override fun hits(x: Double, y: Double, reach: Double, layers: List<String>): List<MapSurface.Hit> {
        fun px(v: Double) = (v * density).toFloat()
        return map.queryRenderedFeatures(RectF(px(x - reach), px(y - reach), px(x + reach), px(y + reach)), *layers.toTypedArray()).map { f ->
            fun text(name: String) = if (f.hasNonNullValueForProperty(name)) f.getStringProperty(name) else null
            val at = (f.geometry() as? Point)?.let { MapSurface.Spot(it.latitude(), it.longitude()) } ?: place(x, y)
            MapSurface.Hit(text("name"), text("subclass"), at.lat, at.lon, if (f.hasNonNullValueForProperty("route")) f.getNumberProperty("route").toInt() else -1)
        }
    }

    override fun screen(lat: Double, lon: Double) = map.projection.toScreenLocation(LatLng(lat, lon)).let { MapSurface.Dot(it.x / density, it.y / density) }
    override fun place(x: Double, y: Double) = map.projection.fromScreenLocation(android.graphics.PointF((x * density).toFloat(), (y * density).toFloat())).let { MapSurface.Spot(it.latitude, it.longitude) }

    // The camera

    override fun room(left: Double, top: Double, right: Double) { room = doubleArrayOf(left * density, top * density, right * density, 0.0) }

    private fun camera(lat: Double, lon: Double, zoom: Double, bearing: Double) =
        CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(lat, lon)).zoom(zoom).bearing(bearing).tilt(0.0).padding(room).build())

    override fun jump(lat: Double, lon: Double, zoom: Double, bearing: Double) = map.moveCamera(camera(lat, lon, zoom, bearing))
    override fun fly(lat: Double, lon: Double, zoom: Double, bearing: Double) = map.animateCamera(camera(lat, lon, zoom, bearing), 400)

    override fun fit(area: Squares, left: Double, top: Double, right: Double, bottom: Double) {
        fun px(v: Double) = (v * density).roundToInt()
        map.animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(area.north, area.east, area.south, area.west), 0.0, 0.0, px(left), px(top), px(right), px(bottom)), 700)
    }

    // The fingers

    private var all = true

    override fun fingers(all: Boolean) {
        if (all == this.all) return
        this.all = all
        map.uiSettings.run {
            isZoomGesturesEnabled = all
            isRotateGesturesEnabled = all
            isDoubleTapGesturesEnabled = all
            isQuickZoomGesturesEnabled = all
        }
    }

    /** Hears the fingers too. The map gets all of it */
    private inner class Fingers : GestureDetector.SimpleOnGestureListener(), View.OnTouchListener, ScaleGestureDetector.OnScaleGestureListener {
        private val scales = ScaleGestureDetector(activity, this).apply { isQuickScaleEnabled = false }
        private val taps = GestureDetector(activity, this).apply { setIsLongpressEnabled(false) }
        private var scale = 1.0
        private var twoAt = 0L // 0: not a tap with two fingers

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            scales.onTouchEvent(e)
            taps.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> twoAt = 0
                MotionEvent.ACTION_POINTER_DOWN -> {
                    twoAt = if (e.pointerCount == 2) e.eventTime else 0
                    map.uiSettings.isScrollGesturesEnabled = all
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (e.eventTime - twoAt < TAP_MS && !scales.isInProgress) events.tappedTwice(2)
                    twoAt = 0
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> map.uiSettings.isScrollGesturesEnabled = true
            }
            return false
        }

        override fun onDoubleTap(e: MotionEvent): Boolean { events.tappedTwice(1); return false }

        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { scale = 1.0; events.pinch(scale); return true }
        override fun onScale(d: ScaleGestureDetector): Boolean { scale *= d.scaleFactor; events.pinch(scale); return true }
        override fun onScaleEnd(d: ScaleGestureDetector) = events.pinched()
    }

    // The clock

    private var runs = false
    private var calm = false
    private var quick = false
    private var saves = false // the phone saves its battery
    private var touchedAt = 0L
    private var lookedAt = 0L
    private var last = 0L

    fun run(yes: Boolean) {
        runs = yes
        Choreographer.getInstance().removeFrameCallback(frame)
        if (yes) Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun still(yes: Boolean) {
        if (yes == calm) return
        calm = yes
        if (!yes && runs) run(true) // now, not after the pause
    }

    /** 60 a second also on a screen with 120: that halves the work. All that the screen can show for a moment after a touch. 30 while the phone saves its battery */
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            val now = ticks()
            Choreographer.getInstance().postFrameCallbackDelayed(this, if (calm) 100 else 0)
            if (now - lookedAt > 1000) { lookedAt = now; saves = activity.getSystemService(PowerManager::class.java).isPowerSaveMode }
            if (quick && (saves || now - touchedAt > 3000)) rate(false)
            if (nanos - last < (if (saves) 30_000_000 else if (quick && !all) 0 else 14_000_000)) return
            last = nanos
            events.frame()
        }
    }

    fun touched() {
        touchedAt = ticks()
        if (!saves) rate(true)
    }

    private fun rate(fast: Boolean) {
        if (fast == quick) return
        quick = fast
        activity.window.attributes = activity.window.attributes.apply { preferredRefreshRate = if (fast) maxOf(CALM, activity.display.supportedModes.maxOf { it.refreshRate }) else CALM }
    }

    companion object {
        const val CALM = 60f
        private const val TAP_MS = 300
    }
}
