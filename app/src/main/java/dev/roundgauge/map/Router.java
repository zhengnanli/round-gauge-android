package dev.roundgauge.map;

import android.content.Context;
import com.valhalla.valhalla.Valhalla;
import com.valhalla.valhalla.config.ValhallaConfigFactory;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Finds routes with Valhalla: on the roads of the phone, or at a server. Only one thread may call it. */
final class Router implements AutoCloseable {
    /** The public server of FOSSGIS. For the whole app it allows 10 questions a minute (fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen). */
    static final String SERVER = "https://valhalla1.openstreetmap.de/route";
    private final Valhalla engine; // null: a server
    private final String server;
    private final Context context;

    Router(Context c, File roads) {
        context = c;
        engine = new Valhalla(c, ValhallaConfigFactory.INSTANCE.usingTileExtract(roads.getPath(), null));
        server = null;
    }

    /** The driver, or the settings, must have allowed it */
    Router(Context c, String server) {
        context = c;
        engine = null;
        this.server = server;
    }

    private JSONObject trips(JSONObject ask) throws Exception {
        return new JSONObject(engine != null ? engine.routeRaw(ask.toString()) : post(ask.toString()));
    }

    private String post(String ask) throws IOException {
        HttpURLConnection c = Internet.open(context, server, "Route", ask, true);
        try {
            c.setRequestProperty("Content-Type", "application/json");
            c.setDoOutput(true);
            try (OutputStream out = c.getOutputStream()) { out.write(ask.getBytes(StandardCharsets.UTF_8)); }
            int code = c.getResponseCode();
            if (code == 400) throw new NoWay();
            if (code != 200) throw new IOException("The route server says " + code);
            try (InputStream in = c.getInputStream()) { return new String(in.readAllBytes(), StandardCharsets.UTF_8); }
        } finally { c.disconnect(); }
    }

    /** The server knows the places, but no way between them. */
    static final class NoWay extends IOException {
        NoWay() { super("No route found"); }
    }

    /** The best route first. bearing: of the car, or NaN while it stands. more: up to two other ones too, where they are good. stops: on the way, each a latitude and a longitude */
    List<Route> routes(double fromLat, double fromLon, double bearing, double toLat, double toLon, boolean miles, boolean noTolls, boolean noHighways, boolean more, double[]... stops) throws IOException {
        double far = 0, a = fromLat, o = fromLon;
        for (int i = 0; i <= stops.length; i++) {
            double[] p = i < stops.length ? stops[i] : new double[]{toLat, toLon};
            far += Route.meters(a, o, p[0], p[1]);
            a = p[0];
            o = p[1];
        }
        if (engine != null || far <= LongWay.MOST) return ask(new LongWay.Part(fromLat, fromLon, bearing, toLat, toLon, Double.NaN), miles, noTolls, noHighways, more, stops);
        if (stops.length > 0) throw new IOException("With stops, the route server takes trips of up to 1400 km");
        List<Route> parts = new ArrayList<>();
        try {
            String line = new JSONObject(Internet.text(context, LongWay.address(fromLat, fromLon, toLat, toLon), "Route")).getJSONArray("routes").getJSONObject(0).getString("geometry");
            List<LongWay.Part> all = LongWay.parts(fromLat, fromLon, bearing, toLat, toLon, Route.line(line));
            if (all.size() > 6) throw new IOException("This place is too far away");
            for (LongWay.Part p : all) {
                if (!parts.isEmpty()) Thread.sleep(15000); // the server is free, and for all
                parts.add(ask(p, miles, noTolls, noHighways, false).get(0));
            }
        } catch (JSONException e) {
            throw new IOException("Unreadable route", e);
        } catch (InterruptedException e) { throw new IOException("Stopped", e); }
        return List.of(LongWay.joined(parts, true));
    }

    private static JSONObject place(double lat, double lon, double way) throws JSONException {
        JSONObject p = new JSONObject().put("lat", lat).put("lon", lon);
        return Double.isNaN(way) ? p : p.put("heading", Math.round(way) % 360).put("heading_tolerance", 60);
    }

    private List<Route> ask(LongWay.Part way, boolean miles, boolean noTolls, boolean noHighways, boolean more, double[]... stops) throws IOException {
        try {
            JSONArray places = new JSONArray().put(place(way.fromLat, way.fromLon, way.bearing));
            for (double[] s : stops) places.put(place(s[0], s[1], Double.NaN));
            places.put(place(way.toLat, way.toLon, way.arriving));
            JSONObject ask = new JSONObject().put("costing", "auto").put("locations", places)
                    .put("directions_options", new JSONObject().put("units", miles ? "miles" : "kilometers").put("language", "en-US"));
            if (more && stops.length == 0) ask.put("alternates", 2);
            JSONObject answer;
            try {
                JSONObject auto = new JSONObject();
                if (noTolls) auto.put("exclude_tolls", true).put("use_tolls", 0);
                if (noHighways) auto.put("use_highways", 0);
                ask.put("costing_options", new JSONObject().put("auto", auto));
                answer = trips(ask);
            } catch (Exception e) {
                if (!noTolls || engine == null && !(e instanceof NoWay)) throw e;
                // There is no way without a toll: as few as possible
                ask.getJSONObject("costing_options").getJSONObject("auto").remove("exclude_tolls");
                answer = trips(ask);
            }
            List<Route> all = new ArrayList<>();
            all.add(read(answer.getJSONObject("trip")));
            JSONArray others = answer.optJSONArray("alternates");
            for (int i = 0; others != null && i < others.length(); i++) all.add(read(others.getJSONObject(i).getJSONObject("trip")));
            if (engine != null) try { lanes(all, ask); } catch (Exception e) { android.util.Log.w("RoundGauge", "lanes", e); } // the route is good without them
            return all;
        } catch (JSONException e) {
            throw new IOException("Unreadable route", e);
        } catch (RuntimeException e) {
            throw new IOException("No route: " + e.getMessage(), e);
        } catch (Exception e) { // Kotlin does not declare its exceptions
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("No route found on the roads of the phone", e);
        }
    }

    private static Route read(JSONObject trip) throws JSONException, IOException {
        JSONArray legs = trip.getJSONArray("legs"); // from one stop to the next
        List<Route> parts = new ArrayList<>();
        for (int i = 0; i < legs.length(); i++) parts.add(leg(legs.getJSONObject(i)));
        Route r = LongWay.joined(parts, false);
        r.tolls = trip.getJSONObject("summary").optBoolean("has_toll");
        return r;
    }

    private static Route leg(JSONObject leg) throws JSONException, IOException {
        double[][] line = Route.line(leg.getString("shape"));
        if (line[0].length < 2) throw new IOException("You are there already");
        JSONArray all = leg.getJSONArray("maneuvers");
        List<Route.Step> steps = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject m = all.getJSONObject(i);
            JSONArray names = m.optJSONArray("street_names");
            String text = m.getString("instruction");
            Route.Step step = new Route.Step(m.getInt("type"), m.getInt("begin_shape_index"), m.getInt("end_shape_index"), m.getDouble("time"), text,
                    names == null ? "" : names.getString(0), m.optString("verbal_transition_alert_instruction", text),
                    m.optString("verbal_pre_transition_instruction", text));
            if (step.type >= 18 && step.type <= 21) { // ramps and exits
                JSONObject sign = m.optJSONObject("sign");
                String number = sign == null ? "" : words(sign, "exit_number_elements", 1), road = sign == null ? "" : words(sign, "exit_branch_elements", 1), place = sign == null ? "" : words(sign, "exit_toward_elements", 2);
                if (step.type >= 20 || !number.isEmpty()) step.exit = number.isEmpty() ? "-" : number;
                step.toward = road + (road.isEmpty() || place.isEmpty() ? "" : ", ") + place;
            }
            steps.add(step);
        }
        return new Route(line[0], line[1], steps);
    }

    private static String words(JSONObject sign, String what, int most) throws JSONException {
        JSONArray all = sign.optJSONArray(what);
        StringBuilder s = new StringBuilder();
        for (int i = 0; all != null && i < Math.min(most, all.length()); i++) s.append(i == 0 ? "" : ", ").append(all.getJSONObject(i).getString("text"));
        return s.toString();
    }

    /** The same routes in the form of OSRM, which has the lanes. */
    private void lanes(List<Route> routes, JSONObject ask) throws Exception {
        JSONObject all = new JSONObject(engine.routeRaw(new JSONObject(ask.toString()).put("format", "osrm").put("banner_instructions", true).toString()));
        JSONArray same = all.getJSONArray("routes");
        for (int i = 0; i < Math.min(same.length(), routes.size()); i++) lanes(routes.get(i), same.getJSONObject(i));
    }

    private static void lanes(Route r, JSONObject route) throws JSONException {
        JSONArray steps = new JSONArray(), legs = route.getJSONArray("legs");
        for (int i = 0; i < legs.length(); i++) {
            JSONArray some = legs.getJSONObject(i).getJSONArray("steps");
            for (int k = 0; k < some.length(); k++) steps.put(some.get(k));
        }
        int next = 0;
        for (int i = 0; i + 1 < steps.length(); i++) {
            JSONArray banners = steps.getJSONObject(i).optJSONArray("bannerInstructions"), at = steps.getJSONObject(i + 1).getJSONObject("maneuver").getJSONArray("location");
            JSONObject sub = null;
            for (int k = 0; banners != null && k < banners.length(); k++) if (banners.getJSONObject(k).has("sub")) sub = banners.getJSONObject(k).getJSONObject("sub");
            if (sub == null) continue;
            java.io.ByteArrayOutputStream lanes = new java.io.ByteArrayOutputStream();
            JSONArray parts = sub.getJSONArray("components");
            boolean good = false;
            for (int k = 0; k < parts.length(); k++) {
                JSONObject c = parts.getJSONObject(k);
                if (!"lane".equals(c.optString("type"))) continue;
                int bits = c.optBoolean("active") ? LaneView.GOOD : 0;
                good |= bits != 0;
                JSONArray ways = c.getJSONArray("directions");
                for (int w = 0; w < ways.length(); w++) bits |= way(ways.getString(w));
                lanes.write(bits);
            }
            if (!good || lanes.size() < 2 || lanes.size() > 8) continue; // one lane says nothing
            for (int k = next; k < r.steps.size(); k++) {
                Route.Step s = r.steps.get(k);
                if (Route.meters(r.lat[s.from], r.lon[s.from], at.getDouble(1), at.getDouble(0)) > 40) continue;
                s.lanes = lanes.toByteArray();
                next = k + 1;
                break;
            }
        }
    }

    private static int way(String name) {
        switch (name) {
            case "left": case "sharp left": return 1;
            case "slight left": return 2;
            case "straight": return 4;
            case "slight right": return 8;
            case "right": case "sharp right": return 16;
            case "uturn": return 32;
            default: return 0;
        }
    }

    /** The speed limit of the road under the last of some positions, in km/h; 0: not known. For the roads of the phone only. */
    int limit(List<double[]> way) {
        try {
            JSONArray shape = new JSONArray();
            for (double[] p : way) shape.put(new JSONObject().put("lat", p[0]).put("lon", p[1]));
            JSONObject ask = new JSONObject().put("shape", shape).put("costing", "auto").put("shape_match", "map_snap")
                    .put("filters", new JSONObject().put("action", "include").put("attributes", new JSONArray().put("edge.speed_limit")));
            JSONArray edges = new JSONObject(engine.traceAttributesRaw(ask.toString())).getJSONArray("edges");
            int v = edges.getJSONObject(edges.length() - 1).optInt("speed_limit");
            return v > 0 && v < 200 ? v : 0;
        } catch (Exception e) { return 0; } // beside all roads
    }

    /** Where on the roads the car is, from its last positions: latitude and longitude. null: beside all roads. For the roads of the phone only. */
    double[] road(List<double[]> way, double accuracy) {
        try {
            JSONArray shape = new JSONArray();
            for (double[] p : way) shape.put(new JSONObject().put("lat", p[0]).put("lon", p[1]));
            JSONObject ask = new JSONObject().put("shape", shape).put("costing", "auto").put("shape_match", "map_snap")
                    .put("trace_options", new JSONObject().put("gps_accuracy", Math.max(3, Math.min(50, accuracy))))
                    .put("filters", new JSONObject().put("action", "include").put("attributes", new JSONArray().put("matched.point").put("matched.type")));
            JSONArray all = new JSONObject(engine.traceAttributesRaw(ask.toString())).getJSONArray("matched_points");
            JSONObject last = all.getJSONObject(all.length() - 1);
            return last.optString("type").equals("unmatched") ? null : new double[]{last.getDouble("lat"), last.getDouble("lon")};
        } catch (Exception e) { return null; }
    }

    @Override public void close() { if (engine != null) engine.close(); }
}
