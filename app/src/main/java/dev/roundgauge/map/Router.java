package dev.roundgauge.map;

import android.content.Context;
import com.valhalla.valhalla.Valhalla;
import com.valhalla.valhalla.config.ValhallaConfigFactory;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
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

    Router(Context c, File roads) {
        engine = new Valhalla(c, ValhallaConfigFactory.INSTANCE.usingTileExtract(roads.getPath(), null));
        server = null;
    }

    Router(String server) {
        engine = null;
        this.server = server;
    }

    private JSONObject trips(JSONObject ask) throws Exception {
        return new JSONObject(engine != null ? engine.routeRaw(ask.toString()) : post(ask.toString()));
    }

    private String post(String ask) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(server).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "RoundGaugeMap/0.3");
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

    /** The best route first. bearing: of the car, or NaN while it stands. more: up to two other ones too, where they are good */
    List<Route> routes(double fromLat, double fromLon, double bearing, double toLat, double toLon, boolean miles, boolean noTolls, boolean noHighways, boolean more) throws IOException {
        try {
            JSONObject from = new JSONObject().put("lat", fromLat).put("lon", fromLon);
            if (!Double.isNaN(bearing)) from.put("heading", Math.round(bearing) % 360).put("heading_tolerance", 60);
            JSONObject ask = new JSONObject().put("costing", "auto")
                    .put("locations", new JSONArray().put(from).put(new JSONObject().put("lat", toLat).put("lon", toLon)))
                    .put("directions_options", new JSONObject().put("units", miles ? "miles" : "kilometers").put("language", "en-US"));
            if (more) ask.put("alternates", 2);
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
        JSONObject leg = trip.getJSONArray("legs").getJSONObject(0);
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
        Route r = new Route(line[0], line[1], steps);
        r.tolls = trip.getJSONObject("summary").optBoolean("has_toll");
        return r;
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
        JSONArray steps = route.getJSONArray("legs").getJSONObject(0).getJSONArray("steps");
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

    @Override public void close() { if (engine != null) engine.close(); }
}
