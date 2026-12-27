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

    private JSONObject trip(JSONObject ask) throws Exception {
        return new JSONObject(engine != null ? engine.routeRaw(ask.toString()) : post(ask.toString())).getJSONObject("trip");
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

    /** bearing: of the car, or NaN while it stands. */
    Route route(double fromLat, double fromLon, double bearing, double toLat, double toLon, boolean miles, boolean noTolls) throws IOException {
        try {
            JSONObject from = new JSONObject().put("lat", fromLat).put("lon", fromLon);
            if (!Double.isNaN(bearing)) from.put("heading", Math.round(bearing) % 360).put("heading_tolerance", 60);
            JSONObject ask = new JSONObject().put("costing", "auto")
                    .put("locations", new JSONArray().put(from).put(new JSONObject().put("lat", toLat).put("lon", toLon)))
                    .put("directions_options", new JSONObject().put("units", miles ? "miles" : "kilometers").put("language", "en-US"));
            JSONObject trip;
            try {
                if (noTolls) ask.put("costing_options", new JSONObject().put("auto", new JSONObject().put("exclude_tolls", true).put("use_tolls", 0)));
                trip = trip(ask);
            } catch (Exception e) {
                if (!noTolls || engine == null && !(e instanceof NoWay)) throw e;
                // There is no way without a toll: as few as possible
                ask.put("costing_options", new JSONObject().put("auto", new JSONObject().put("use_tolls", 0)));
                trip = trip(ask);
            }
            JSONObject leg = trip.getJSONArray("legs").getJSONObject(0);
            double[][] line = Route.line(leg.getString("shape"));
            if (line[0].length < 2) throw new IOException("You are there already");
            JSONArray all = leg.getJSONArray("maneuvers");
            List<Route.Step> steps = new ArrayList<>();
            for (int i = 0; i < all.length(); i++) {
                JSONObject m = all.getJSONObject(i);
                JSONArray names = m.optJSONArray("street_names");
                String text = m.getString("instruction");
                steps.add(new Route.Step(m.getInt("type"), m.getInt("begin_shape_index"), m.getInt("end_shape_index"), m.getDouble("time"), text,
                        names == null ? "" : names.getString(0), m.optString("verbal_transition_alert_instruction", text),
                        m.optString("verbal_pre_transition_instruction", text)));
            }
            Route r = new Route(line[0], line[1], steps);
            r.tolls = trip.getJSONObject("summary").optBoolean("has_toll");
            return r;
        } catch (JSONException e) {
            throw new IOException("Unreadable route", e);
        } catch (RuntimeException e) {
            throw new IOException("No route: " + e.getMessage(), e);
        } catch (Exception e) { // Kotlin does not declare its exceptions
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("No route found on the roads of the phone", e);
        }
    }

    @Override public void close() { if (engine != null) engine.close(); }
}
