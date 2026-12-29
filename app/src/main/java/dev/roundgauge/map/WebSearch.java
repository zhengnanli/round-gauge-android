package dev.roundgauge.map;

import android.content.Context;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The search on the internet, for places that are not on the phone, only when the driver asks for it: https://photon.komoot.io, with the data
 * of OpenStreetMap, and for house numbers in the United States https://geocoding.geo.census.gov
 */
final class WebSearch {
    private static final java.util.Map<String, String> TAGS = new java.util.HashMap<>();
    static {
        for (String s : ("Cafe=amenity:cafe;Restaurant=amenity:restaurant;Fast food=amenity:fast_food;Food court=amenity:food_court;Gas station=amenity:fuel;Charging station=amenity:charging_station;"
                + "Supermarket=shop:supermarket;Mall=shop:mall;Convenience store=shop:convenience;Pharmacy=amenity:pharmacy;Hotel=tourism:hotel;Motel=tourism:motel;Bank=amenity:bank;ATM=amenity:atm;"
                + "Hospital=amenity:hospital;Doctor=amenity:doctors;Clinic=amenity:clinic;Car repair=shop:car_repair;Cinema=amenity:cinema;Place of worship=amenity:place_of_worship;Airport=aeroway:aerodrome;"
                + "Police=amenity:police;Parking=amenity:parking;School=amenity:school;Park=leisure:park;Bar=amenity:bar;Museum=tourism:museum;Library=amenity:library;Post office=amenity:post_office;"
                + "Car wash=amenity:car_wash;Fire station=amenity:fire_station").split(";")) TAGS.put(s.split("=")[0], s.split("=")[1]);
    }
    private static final Pattern HOUSE = Pattern.compile("^\\s*(\\d+[A-Za-z]?)\\s+(.*\\p{L}.*)$");

    private WebSearch() { }

    /** Not on the main thread */
    static List<Places.Place> find(Context c, String text, double lat, double lon) throws IOException {
        List<Places.Place> all = photon(c, text, lat, lon, false), houses = new ArrayList<>();
        Matcher m = HOUSE.matcher(text);
        if (!m.matches()) return all;
        // The number of a house: the near streets of that name, then the house on them
        try {
            java.util.Set<String> asks = new java.util.LinkedHashSet<>();
            for (Places.Place s : photon(c, m.group(2), lat, lon, true)) if (asks.size() < 3) asks.add(m.group(1) + " " + s.name + ", " + s.detail);
            if (text.contains(",")) asks.add(text.trim());
            for (String a : asks) for (Places.Place p : census(c, a)) add(houses, p);
        } catch (IOException e) { android.util.Log.w("RoundGauge", "houses", e); } // the rest is good without them
        for (Places.Place p : all) add(houses, p);
        return houses;
    }

    /** The map may have a place twice, as a point and as a building */
    private static void add(List<Places.Place> to, Places.Place p) {
        for (Places.Place o : to) if (o.name.equals(p.name) && Route.meters(o.lat, o.lon, p.lat, p.lon) < 60) return;
        to.add(p);
    }

    /** The server learns the place only to about a kilometer. For "gas station" it lists the nearest ones */
    private static List<Places.Place> photon(Context c, String text, double lat, double lon, boolean streets) throws IOException {
        StringBuilder tags = new StringBuilder();
        if (!streets) for (String k : new Query(text).kinds()) if (TAGS.containsKey(k)) tags.append("&osm_tag=").append(TAGS.get(k));
        String address = String.format(Locale.US, "https://photon.komoot.io/%s?lat=%.2f&lon=%.2f&lang=en&limit=15", tags.length() == 0 ? "api/" : "reverse", lat, lon)
                + (tags.length() == 0 ? "&q=" + URLEncoder.encode(text.trim(), "UTF-8") : "&radius=30" + tags)
                + (streets ? "&layer=street&zoom=11&location_bias_scale=0.1" : ""); // the near ones first
        List<Places.Place> all = new ArrayList<>();
        try {
            JSONArray f = new JSONObject(Internet.text(c, address, "Search")).getJSONArray("features");
            for (int i = 0; i < f.length(); i++) {
                JSONObject p = f.getJSONObject(i).getJSONObject("properties");
                JSONArray at = f.getJSONObject(i).getJSONObject("geometry").getJSONArray("coordinates");
                String door = (p.optString("housenumber") + " " + p.optString("street")).trim(), kind = p.optString("osm_value", "place").replace('_', ' '), name = p.optString("name");
                boolean named = !name.isEmpty();
                if (!named) name = !door.isEmpty() ? door : kind.isEmpty() ? "Place" : kind.substring(0, 1).toUpperCase(Locale.ROOT) + kind.substring(1);
                List<String> detail = new ArrayList<>();
                for (String s : new String[]{named ? door : "", p.optString("city").equals(name) ? "" : p.optString("city"), p.has("state") ? p.optString("state") : p.optString("country")}) if (!s.isEmpty()) detail.add(s);
                add(all, new Places.Place(name, String.join(", ", detail), at.getDouble(1), at.getDouble(0)));
            }
        } catch (JSONException e) { throw new IOException("The search on the internet has an unknown answer", e); }
        return all;
    }

    private static List<Places.Place> census(Context c, String text) throws IOException {
        List<Places.Place> all = new ArrayList<>();
        try {
            JSONArray f = new JSONObject(Internet.text(c, "https://geocoding.geo.census.gov/geocoder/locations/onelineaddress?address=" + URLEncoder.encode(text, "UTF-8")
                    + "&benchmark=Public_AR_Current&format=json", "Search")).getJSONObject("result").getJSONArray("addressMatches");
            for (int i = 0; i < f.length(); i++) {
                String[] p = f.getJSONObject(i).getString("matchedAddress").split(", "); // 710 20TH ST N, BIRMINGHAM, AL, 35203
                if (p.length < 3) continue;
                p[0] = nice(p[0]);
                p[1] = nice(p[1]);
                JSONObject at = f.getJSONObject(i).getJSONObject("coordinates");
                all.add(new Places.Place(p[0], String.join(", ", java.util.Arrays.copyOfRange(p, 1, p.length)), at.getDouble("y"), at.getDouble("x")));
            }
        } catch (JSONException e) { throw new IOException("The search on the internet has an unknown answer", e); }
        return all;
    }

    private static String nice(String s) {
        StringBuilder out = new StringBuilder();
        for (String w : s.split(" ")) if (!w.isEmpty()) out.append(out.length() == 0 ? "" : " ").append(w.charAt(0)).append(w.substring(1).toLowerCase(Locale.ROOT));
        return out.toString();
    }
}
