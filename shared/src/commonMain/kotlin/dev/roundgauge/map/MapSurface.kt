package dev.roundgauge.map

/** The view of MapLibre, which draws the map. MapControl says what it shows. On the main thread; lengths on the screen in dp. The iPhone has it in Swift */
interface MapSurface {
    interface Events {
        fun frame()                      // time to move the camera
        fun styled()                     // the style is there: it has no pictures and no data yet
        fun dragged()                    // a finger begins to move the map
        fun pinch(scale: Double)         // two fingers while the map follows the car: 1 at the beginning
        fun pinched()                    // they are gone
        fun tappedTwice(fingers: Int)    // the same
        fun tapped(x: Double, y: Double)
        fun held(x: Double, y: Double)   // a long tap
        fun resized()
    }

    val width: Double
    val height: Double
    val zoom: Double
    val bearing: Double
    val middle: Spot
    val area: Squares
    val pictures: Long // that the map has drawn
    fun open(events: Events)
    fun style(json: String)
    fun picture(name: String, picture: Picture)
    fun put(source: String, json: String) // GeoJSON
    fun show(ending: String, yes: Boolean) // the layers whose names end so
    fun fingers(all: Boolean) // false: one finger only. The others belong to pinch() and tappedTwice()
    fun still(yes: Boolean) // the picture stands: ten calls of frame() a second are enough
    fun room(left: Double, top: Double, right: Double) // the middle of the map is the middle of what they leave
    fun jump(lat: Double, lon: Double, zoom: Double, bearing: Double)
    fun fly(lat: Double, lon: Double, zoom: Double, bearing: Double)
    fun fit(area: Squares, left: Double, top: Double, right: Double, bottom: Double) // north is up
    fun hits(x: Double, y: Double, reach: Double, layers: List<String>): List<Hit>
    fun screen(lat: Double, lon: Double): Dot
    fun place(x: Double, y: Double): Spot

    /** What is drawn there. kind: the subclass of a place. route: its number, -1: something else */
    data class Hit(val name: String?, val kind: String?, val lat: Double, val lon: Double, val route: Int)
    data class Dot(val x: Double, val y: Double)
    data class Spot(val lat: Double, val lon: Double)
}

/** pixels: ARGB. scale: pixels in one dp */
class Picture(val width: Int, val height: Int, val pixels: IntArray, val scale: Float)
