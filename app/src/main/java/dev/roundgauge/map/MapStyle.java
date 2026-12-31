package dev.roundgauge.map;

import java.io.File;
import java.util.List;
import java.util.Map;

/** How the map looks: the colors of a theme, in the style language of MapLibre. */
final class MapStyle {
    static final String CAR = "car", ROUTE = "route", AFTER = "route-after", DRIVEN = "route-driven", OTHERS = "others", TIMES = "times", TRACK = "track", GOAL = "goal", HOME = "home", PLACES = "places-", MARKS = "marks", NET = "net";
    static final int NET_ZOOM = 7;
    private static final String NAME = "['coalesce',['get','name_en'],['get','name:latin'],['get','name']]";
    static final int WIDE = 11; // from this zoom to 14 the markers come from places.db
    private final StringBuilder layers = new StringBuilder();
    private final List<File> maps;

    private final Theme t;
    private final boolean online;

    private MapStyle(List<File> maps, Theme t, boolean online) { this.maps = maps; this.t = t; this.online = online; }

    /** online: with the map of the internet. MapLibre asks its server as soon as the style names it, also when no layer shows it */
    static String json(List<File> maps, Theme t, boolean online) {
        StringBuilder sources = new StringBuilder("'world':{'type':'geojson','data':'asset://world.json','maxzoom':8,'attribution':'Natural Earth'},");
        for (int i = 0; i < maps.size(); i++)
            sources.append("'m").append(i).append("':{'type':'vector','url':'pmtiles://file://").append(maps.get(i).getPath())
                    .append("','attribution':'© OpenMapTiles © OpenStreetMap contributors'},");
        // For places without a map file: hidden until such a place is on the screen (showOnline() in MainActivity)
        if (online) sources.append("'mnet':{'type':'vector','url':'https://tiles.openfreemap.org/planet'},");
        for (String s : new String[]{TRACK, ROUTE, AFTER, DRIVEN, OTHERS, TIMES, GOAL, HOME, CAR, MARKS})
            sources.append("'").append(s).append("':{'type':'geojson','data':{'type':'FeatureCollection','features':[]}},");
        sources.setLength(sources.length() - 1);
        MapStyle s = new MapStyle(maps, t, online);
        s.draw();
        s.layers.setLength(s.layers.length() - 1);
        return ("{'version':8,'glyphs':'asset://fonts/{fontstack}/{range}.pbf','light':{'color':'#ffffff','intensity':0.25},'sources':{" + sources
                + "},'layers':[" + s.layers + "]}").replace('\'', '"');
    }

    private void draw() {
        layers.append("{'id':'ground','type':'background','paint':{'background-color':'" + t.ground + "'}},");
        // Beyond the map files: coasts, borders, highways and cities (tools/make_world.py)
        world("water", "fill", 0, 8, "", "'fill-color':'" + t.water + "'");
        world("state", "line", 3, 24, "", "'line-color':'" + t.state + "','line-width':1,'line-dasharray':[3,2]");
        world("country", "line", 0, 24, "", "'line-color':'" + t.country + "','line-width':['interpolate',['linear'],['zoom'],2,0.8,8,2.2]");
        world("road", "line", 4, 9, "'line-join':'round'", "'line-color':'" + t.roads[5] + "','line-width':['interpolate',['linear'],['zoom'],4,0.5,8,2]");
        map("green", "landcover", "fill", 0, "['in',['get','class'],['literal',['wood','grass','farmland']]]", "", "'fill-color':['match',['get','class'],'farmland','" + t.farm + "','" + t.wood + "'],'fill-opacity':0.8");
        map("town", "landuse", "fill", 0, "['in',['get','class'],['literal',['residential','commercial','retail','industrial']]]", "", "'fill-color':'" + t.town + "'");
        map("campus", "landuse", "fill", 0, "['in',['get','class'],['literal',['school','university','college','hospital','stadium']]]", "", "'fill-color':'" + t.campus + "'");
        map("park", "park", "fill", 0, null, "", "'fill-color':'" + t.park + "','fill-opacity':0.7");
        map("water", "water", "fill", 0, null, "", "'fill-color':'" + t.water + "'");
        map("stream", "waterway", "line", 0, null, "", "'line-color':'" + t.water + "','line-width':" + width(1.5));
        map("rail", "transportation", "line", 12, "['==',['get','class'],'rail']", "", "'line-color':'" + t.rail + "','line-dasharray':[3,2],'line-width':" + width(1.5));
        // The rims of all roads first, so that crossings look joined
        Object[][] roads = { // class, color, width at zoom 16 in dp, first zoom
                {"service", t.roads[0], 4.0, 14}, {"minor", t.roads[1], 8.0, 12}, {"tertiary", t.roads[2], 10.0, 11}, {"secondary", t.roads[3], 12.0, 9},
                {"primary", t.roads[4], 14.0, 8}, {"trunk", t.roads[5], 16.0, 6}, {"motorway", t.roads[6], 18.0, 5}};
        for (int rim = 1; rim >= 0; rim--)
            for (Object[] r : roads) {
                double w = (double) r[2];
                String size = "['interpolate',['exponential',1.6],['zoom']," + r[3] + "," + (0.6 + rim) + ",16," + thin(w + 3 * rim) + ",19," + thin(w * 4 + 4 * rim) + "]";
                map(r[0] + (rim == 1 ? "-rim" : ""), "transportation", "line", (int) r[3], "['==',['get','class'],'" + r[0] + "']", "'line-cap':'round','line-join':'round'",
                        "'line-color':'" + (rim == 1 ? t.rim : r[1]) + "','line-width':" + size);
            }
        map("houses", "building", "fill-extrusion", 14, null, "", "'fill-extrusion-color':['interpolate',['linear'],['coalesce',['get','render_height'],5],0,'" + t.houses[0] + "',40,'" + t.houses[1] + "',150,'" + t.houses[2] + "'],"
                + "'fill-extrusion-height':['coalesce',['get','render_height'],5],'fill-extrusion-base':['coalesce',['get','render_min_height'],0],'fill-extrusion-opacity':0.75");
        String route = "['interpolate',['exponential',1.5],['zoom'],8,%s,16,%s,19,%s]", round = "'line-cap':'round','line-join':'round'";
        own("track-rim", TRACK, "line", round, "'line-color':'" + t.halo() + "','line-width':" + String.format(route, 6, 12, 26));
        own("track-line", TRACK, "line", round, "'line-color':'" + t.others[0] + "','line-width':" + String.format(route, 4, 9, 21));
        own("others-rim", OTHERS, "line", round, "'line-color':'" + t.halo() + "','line-width':" + String.format(route, 5, 10, 21));
        own("others-line", OTHERS, "line", round, "'line-color':['to-color',['get','color']],'line-width':" + String.format(route, 3, 7, 16));
        own("driven-rim", DRIVEN, "line", round, "'line-color':'" + t.halo() + "','line-width':" + String.format(route, 6, 12, 26));
        own("driven-line", DRIVEN, "line", round, "'line-color':'" + (t.light ? "#a3a5aa" : "#686b72") + "','line-width':" + String.format(route, 4, 9, 21));
        own("after-glow", AFTER, "line", round, "'line-color':'" + t.route + "','line-opacity':0.4,'line-blur':10,'line-width':" + String.format(route, 9, 24, 44));
        own("route-glow", ROUTE, "line", round, "'line-color':'" + t.route + "','line-opacity':0.4,'line-blur':10,'line-width':" + String.format(route, 9, 24, 44));
        own("after-rim", AFTER, "line", round, "'line-color':'" + t.halo() + "','line-width':" + String.format(route, 6, 12, 26));
        own("route-rim", ROUTE, "line", round, "'line-color':'" + t.halo() + "','line-width':" + String.format(route, 6, 12, 26));
        own("after-line", AFTER, "line", round, "'line-color':'" + t.route + "','line-width':" + String.format(route, 4, 9, 21));
        own("route-line", ROUTE, "line", round, "'line-color':'" + t.route + "','line-width':" + String.format(route, 4, 9, 21));
        map("road-names", "transportation_name", "symbol", 12, "['!=',['get','class'],'path']",
                "'symbol-placement':'line','text-field':" + NAME + ",'text-font':['medium'],'text-size':13,'symbol-spacing':350", halo(t.street));
        StringBuilder signs = new StringBuilder("['match',['get','class'],"), order = new StringBuilder("['match',['get','class'],");
        StringBuilder classes = new StringBuilder("['literal',[");
        for (Map.Entry<String, String> e : TileEncoder.CLASSES.entrySet()) {
            signs.append("'").append(e.getKey()).append("','").append(e.getValue()).append("',");
            order.append("'").append(e.getKey()).append("',").append(-TileEncoder.BLIPS.indexOf(e.getValue())).append(",");
            classes.append("'").append(e.getKey()).append("',");
        }
        classes.setLength(classes.length() - 1);
        layers.append("{'id':'marks','type':'symbol','source':'marks','minzoom':").append(WIDE).append(",'maxzoom':14,'layout':{'icon-image':['get','sign'],"
                + "'symbol-sort-key':['get','order'],'icon-size':['interpolate',['linear'],['zoom'],11,0.17,14,0.24],'icon-padding':3}},");
        map(PLACES, "poi", "symbol", 14, "['all',['in',['get','class']," + classes + "]]],['any',['!=',['get','class'],'parking'],['has','name']]]",
                "'icon-image':['case',['==',['get','subclass'],'charging_station'],['case',['in','Tesla',['coalesce',['get','name'],'']],'tesla','charge']," + signs + "'shop']],'symbol-sort-key':" + order + "0],'icon-size':['interpolate',['linear'],['zoom'],14,0.24,17,0.36],'icon-padding':1,"
                        + "'text-field':['step',['zoom'],'',16," + NAME + "],'text-font':['medium'],'text-size':12,'text-anchor':'top','text-offset':[0,1.2],'text-optional':true,'text-max-width':8",
                halo(t.place));
        world("city", "symbol", 2, 12, "'text-field':['get','name'],'text-font':['medium'],'text-size':['interpolate',['linear'],['get','rank'],0,16,7,12],'symbol-sort-key':['get','rank']",
                halo(t.city), "['<=',['get','rank'],['step',['zoom'],1,3,2,4,3,5,4,6,6,7,8]]");
        Object[][] towns = {{"suburb", 12, 13}, {"village", 10, 13}, {"town", 8, 15}, {"city", 5, 19}};
        for (Object[] o : towns)
            map(o[0] + "-name", "place", "symbol", (int) o[1], "['==',['get','class'],'" + o[0] + "']",
                    "'text-field':" + NAME + ",'text-font':['medium'],'text-size':" + o[2] + ",'symbol-sort-key':['coalesce',['get','rank'],99]", halo(t.city));
        String always = "'icon-allow-overlap':true,'icon-ignore-placement':true,";
        own(HOME, HOME, "symbol", always + "'icon-image':'home','icon-size':0.42", "");
        own(GOAL, GOAL, "symbol", always + "'icon-image':'goal','icon-anchor':'bottom'", "");
        own(TIMES, TIMES, "symbol", always + "'icon-image':['get','image'],'icon-anchor':'bottom'", "");
        own(CAR, CAR, "symbol", always + "'icon-image':'driver','icon-rotate':['get','bearing'],'icon-rotation-alignment':'map','icon-pitch-alignment':'map'", "");
    }

    private static String thin(double v) { return String.valueOf(Math.round(v * 10) / 10.0); }
    private static String width(double w) { return "['interpolate',['exponential',1.6],['zoom'],10," + thin(w / 2) + ",16," + thin(w * 2) + "]"; }
    private String halo(String color) { return "'text-color':'" + color + "','text-halo-color':'" + t.halo() + "','text-halo-width':1.6"; }

    /** One layer for each map file, and one for the internet. */
    private void map(String id, String source, String type, int zoom, String filter, String layout, String paint) {
        for (int i = online ? -1 : 0; i < maps.size(); i++) {
            String from = i < 0 ? NET : "" + i;
            layers.append("{'id':'").append(id).append(from).append("','type':'").append(type).append("','source':'m").append(from).append("','source-layer':'").append(source)
                    .append("','minzoom':").append(i < 0 ? Math.max(NET_ZOOM, zoom) : zoom).append(filter == null ? "" : ",'filter':" + filter)
                    .append(",'layout':{").append(i < 0 ? "'visibility':'none'" + (layout.isEmpty() ? "" : ",") : "").append(layout).append("},'paint':{").append(paint).append("}},");
        }
    }

    private void world(String kind, String type, int from, int to, String layout, String paint, String... more) {
        layers.append("{'id':'world-").append(kind).append("','type':'").append(type).append("','source':'world','minzoom':").append(from).append(",'maxzoom':").append(to)
                .append(",'filter':['all',['==',['get','kind'],'").append(kind).append("']").append(more.length > 0 ? "," + more[0] : "")
                .append("],'layout':{").append(layout).append("},'paint':{").append(paint).append("}},");
    }

    private void own(String id, String source, String type, String layout, String paint) {
        layers.append("{'id':'").append(id).append("','type':'").append(type).append("','source':'").append(source)
                .append("','layout':{").append(layout).append("},'paint':{").append(paint).append("}},");
    }
}
