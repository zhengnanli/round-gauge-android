package dev.roundgauge.map

import kotlin.math.max
import kotlin.math.round
import kotlinx.serialization.json.JsonPrimitive
import okio.Path

/** How the map looks: the colors of a theme, in the style language of MapLibre. */
class MapStyle private constructor(private val maps: Int, private val t: Theme, private val online: Boolean) {
    private val layers = mutableListOf<String>()

    private fun draw() {
        layers += "{'id':'ground','type':'background','paint':{'background-color':'${t.ground}'}}"
        // Beyond the map files: coasts, borders, highways and cities (tools/make_world.py)
        world("water", "fill", 0, 8, "", "'fill-color':'${t.water}'")
        world("state", "line", 3, 24, "", "'line-color':'${t.state}','line-width':1,'line-dasharray':[3,2]")
        world("country", "line", 0, 24, "", "'line-color':'${t.country}','line-width':['interpolate',['linear'],['zoom'],2,0.8,8,2.2]")
        world("road", "line", 4, 9, "'line-join':'round'", "'line-color':'${t.roads[5]}','line-width':['interpolate',['linear'],['zoom'],4,0.5,8,2]")
        map("green", "landcover", "fill", 0, "['in',['get','class'],['literal',['wood','grass','farmland']]]", "",
            "'fill-color':['match',['get','class'],'farmland','${t.farm}','${t.wood}'],'fill-opacity':0.8")
        map("town", "landuse", "fill", 0, "['in',['get','class'],['literal',['residential','commercial','retail','industrial']]]", "", "'fill-color':'${t.town}'")
        map("campus", "landuse", "fill", 0, "['in',['get','class'],['literal',['school','university','college','hospital','stadium']]]", "", "'fill-color':'${t.campus}'")
        map("park", "park", "fill", 0, null, "", "'fill-color':'${t.park}','fill-opacity':0.7")
        map("water", "water", "fill", 0, null, "", "'fill-color':'${t.water}'")
        map("stream", "waterway", "line", 0, null, "", "'line-color':'${t.water}','line-width':${width(1.5)}")
        map("rail", "transportation", "line", 12, "['==',['get','class'],'rail']", "", "'line-color':'${t.rail}','line-dasharray':[3,2],'line-width':${width(1.5)}")
        roads()
        map("houses", "building", "fill-extrusion", 14, null, "",
            "'fill-extrusion-color':['interpolate',['linear'],['coalesce',['get','render_height'],5],0,'${t.houses[0]}',40,'${t.houses[1]}',150,'${t.houses[2]}']," +
                "'fill-extrusion-height':['coalesce',['get','render_height'],5],'fill-extrusion-base':['coalesce',['get','render_min_height'],0],'fill-extrusion-opacity':0.75")
        lines()
        map("road-names", "transportation_name", "symbol", 12, "['!=',['get','class'],'path']",
            "'symbol-placement':'line','text-field':$NAME,'text-font':['medium'],'text-size':13,'symbol-spacing':350", halo(t.street))
        places()
        world("city", "symbol", 2, 12, "'text-field':['get','name'],'text-font':['medium'],'text-size':['interpolate',['linear'],['get','rank'],0,16,7,12],'symbol-sort-key':['get','rank']",
            halo(t.city), ",['<=',['get','rank'],['step',['zoom'],1,3,2,4,3,5,4,6,6,7,8]]")
        for ((name, zoom, size) in listOf(Triple("suburb", 12, 13), Triple("village", 10, 13), Triple("town", 8, 15), Triple("city", 5, 19)))
            map("$name-name", "place", "symbol", zoom, "['==',['get','class'],'$name']",
                "'text-field':$NAME,'text-font':['medium'],'text-size':$size,'symbol-sort-key':['coalesce',['get','rank'],99]", halo(t.city))
        val always = "'icon-allow-overlap':true,'icon-ignore-placement':true,"
        own(HOME, HOME, "symbol", "$always'icon-image':'home','icon-size':0.42", "")
        own(GOAL, GOAL, "symbol", "$always'icon-image':'goal','icon-anchor':'bottom'", "")
        own(TIMES, TIMES, "symbol", "$always'icon-image':['get','image'],'icon-anchor':'bottom'", "")
        own(CAR, CAR, "symbol", "$always'icon-image':'driver','icon-rotate':['get','bearing'],'icon-rotation-alignment':'map','icon-pitch-alignment':'map'", "")
    }

    private class Road(val name: String, val width: Double, val zoom: Int) // the width at zoom 16 in dp, the first zoom

    private fun roads() {
        val roads = listOf(Road("service", 4.0, 14), Road("minor", 8.0, 12), Road("tertiary", 10.0, 11), Road("secondary", 12.0, 9),
            Road("primary", 14.0, 8), Road("trunk", 16.0, 6), Road("motorway", 18.0, 5))
        // The rims of all roads first, so that crossings look joined
        for (rim in listOf(1, 0)) for ((r, color) in roads.zip(t.roads)) {
            val size = "['interpolate',['exponential',1.6],['zoom'],${r.zoom},${thin(0.6 + rim)},16,${thin(r.width + 3 * rim)},19,${thin(r.width * 4 + 4 * rim)}]"
            map(r.name + (if (rim == 1) "-rim" else ""), "transportation", "line", r.zoom, "['==',['get','class'],'${r.name}']", ROUND,
                "'line-color':'${if (rim == 1) t.rim else color}','line-width':$size")
        }
    }

    /** The drives and the routes: under the names */
    private fun lines() {
        fun line(id: String, source: String, color: String, a: Int, b: Int, c: Int, more: String = "") =
            own(id, source, "line", ROUND, "'line-color':$color,$more'line-width':['interpolate',['exponential',1.5],['zoom'],8,$a,16,$b,19,$c]")
        fun rim(name: String, source: String) = line("$name-rim", source, "'${t.halo}'", 6, 12, 26)
        fun middle(name: String, source: String, color: String = t.route) = line("$name-line", source, "'$color'", 4, 9, 21)
        fun glow(name: String, source: String) = line("$name-glow", source, "'${t.route}'", 9, 24, 44, "'line-opacity':0.4,'line-blur':10,")
        rim("track", TRACK)
        middle("track", TRACK)
        line("others-rim", OTHERS, "'${t.halo}'", 5, 10, 21)
        line("others-line", OTHERS, "['to-color',['get','color']]", 3, 7, 16)
        rim("driven", DRIVEN)
        middle("driven", DRIVEN, if (t.light) "#a3a5aa" else "#686b72")
        glow("after", AFTER)
        glow("route", ROUTE)
        rim("after", AFTER)
        rim("route", ROUTE)
        middle("after", AFTER)
        middle("route", ROUTE)
    }

    private fun places() {
        val classes = TileEncoder.CLASSES
        val known = classes.keys.joinToString(",") { "'$it'" }
        val signs = classes.entries.joinToString(",") { (c, sign) -> "'$c','$sign'" }
        val order = classes.entries.joinToString(",") { (c, sign) -> "'$c',${-TileEncoder.BLIPS.indexOf(sign)}" }
        layers += "{'id':'marks','type':'symbol','source':'marks','minzoom':$WIDE,'maxzoom':14,'layout':{'icon-image':['get','sign']," +
            "'symbol-sort-key':['get','order'],'icon-size':['interpolate',['linear'],['zoom'],11,0.17,14,0.24],'icon-padding':3}}"
        map(PLACES, "poi", "symbol", 14, "['all',['in',['get','class'],['literal',[$known]]],['any',['!=',['get','class'],'parking'],['has','name']]]",
            "'icon-image':['case',['==',['get','subclass'],'charging_station'],['case',['in','Tesla',['coalesce',['get','name'],'']],'tesla','charge'],['match',['get','class'],$signs,'shop']]," +
                "'symbol-sort-key':['match',['get','class'],$order,0],'icon-size':['interpolate',['linear'],['zoom'],14,0.24,17,0.36],'icon-padding':1," +
                "'text-field':['step',['zoom'],'',16,$NAME],'text-font':['medium'],'text-size':12,'text-anchor':'top','text-offset':[0,1.2],'text-optional':true,'text-max-width':8",
            halo(t.place))
    }

    private fun thin(v: Double) = (round(v * 10) / 10).toString()
    private fun width(w: Double) = "['interpolate',['exponential',1.6],['zoom'],10,${thin(w / 2)},16,${thin(w * 2)}]"
    private fun halo(color: String) = "'text-color':'$color','text-halo-color':'${t.halo}','text-halo-width':1.6"

    /** One layer for each map file, and one for the internet. */
    private fun map(id: String, source: String, type: String, zoom: Int, filter: String?, layout: String, paint: String) {
        val only = if (filter == null) "" else ",'filter':$filter"
        if (online) layers += "{'id':'$id$NET','type':'$type','source':'m$NET','source-layer':'$source','minzoom':${max(NET_ZOOM, zoom)}$only," +
            "'layout':{'visibility':'none'${if (layout == "") "" else ","}$layout},'paint':{$paint}}"
        for (i in 0 until maps) layers += "{'id':'$id$i','type':'$type','source':'m$i','source-layer':'$source','minzoom':$zoom$only,'layout':{$layout},'paint':{$paint}}"
    }

    private fun world(kind: String, type: String, from: Int, to: Int, layout: String, paint: String, more: String = "") {
        layers += "{'id':'world-$kind','type':'$type','source':'world','minzoom':$from,'maxzoom':$to,'filter':['all',['==',['get','kind'],'$kind']$more],'layout':{$layout},'paint':{$paint}}"
    }

    private fun own(id: String, source: String, type: String, layout: String, paint: String) {
        layers += "{'id':'$id','type':'$type','source':'$source','layout':{$layout},'paint':{$paint}}"
    }

    companion object {
        const val CAR = "car"
        const val ROUTE = "route"
        const val AFTER = "route-after"
        const val DRIVEN = "route-driven"
        const val OTHERS = "others"
        const val TIMES = "times"
        const val TRACK = "track"
        const val GOAL = "goal"
        const val HOME = "home"
        const val PLACES = "places-"
        const val MARKS = "marks"
        const val NET = "net" // the end of the names of the layers from the internet
        const val NET_ZOOM = 7
        const val WIDE = 11 // from this zoom to 14 the markers come from places.db
        private const val NAME = "['coalesce',['get','name_en'],['get','name:latin'],['get','name']]"
        private const val ROUND = "'line-cap':'round','line-join':'round'"

        /** online: with the map of the internet. MapLibre asks its server as soon as the style names it, also when no layer shows it */
        fun json(maps: List<Path>, t: Theme, online: Boolean): String {
            val sources = mutableListOf("'world':{'type':'geojson','data':'asset://world.json','maxzoom':8,'attribution':'Natural Earth'}")
            maps.indices.mapTo(sources) { "'m$it':{'type':'vector','url':<$it>,'attribution':'© OpenMapTiles © OpenStreetMap contributors'}" }
            // For places without a map file: hidden until such a place is on the screen
            if (online) sources += "'m$NET':{'type':'vector','url':'https://tiles.openfreemap.org/planet'}"
            listOf(TRACK, ROUTE, AFTER, DRIVEN, OTHERS, TIMES, GOAL, HOME, CAR, MARKS)
                .mapTo(sources) { "'$it':{'type':'geojson','data':{'type':'FeatureCollection','features':[]}}" }
            val style = MapStyle(maps.size, t, online)
            style.draw()
            val all = "{'version':8,'glyphs':'asset://fonts/{fontstack}/{range}.pbf','light':{'color':'#ffffff','intensity':0.25},'sources':{" +
                sources.joinToString(",") + "},'layers':[" + style.layers.joinToString(",") + "]}"
            // The names of the files come last: they may have a ' in them
            return maps.foldIndexed(all.replace('\'', '"')) { i, s, file -> s.replaceFirst("<$i>", JsonPrimitive("pmtiles://file://$file").toString()) }
        }
    }
}
