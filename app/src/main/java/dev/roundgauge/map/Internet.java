package dev.roundgauge.map;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The only way from the app to the internet. It follows the rule of the driver, and writes down all that goes out. The list stays on the phone. */
final class Internet {
    static final String NEVER = "never", ASK = "ask", ALWAYS = "always";
    static final String AGENT = "RoundGaugeMap";
    private static final int MOST = 5000;

    static final class Off extends IOException {
        Off() { super("The internet is off in the settings"); }
    }

    /** The same thing again within 10 minutes only counts up */
    static final class Sent {
        final String to, why, what;
        long at;
        int times = 1;
        Sent(long at, String to, String why, String what) { this.at = at; this.to = to; this.why = why; this.what = what; }
    }

    static volatile boolean map; // the driver has asked for the map. Until the app ends
    static volatile int version; // counts the changes of the list
    private static List<Sent> sent; // the newest first; null: not read yet
    private static final java.util.concurrent.ScheduledExecutorService saver = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private static boolean saves;

    private Internet() { }

    static String rule(Context c) {
        SharedPreferences s = GaugeService.settings(c);
        String r = s.getString("internet", null);
        return r != null ? r : s.getBoolean("online", true) ? ASK : NEVER; // online: the switch of the versions before
    }

    static void setRule(Context c, String rule) { GaugeService.settings(c).edit().putString("internet", rule).apply(); }

    /** agreed: the driver has just asked for this */
    static boolean allows(Context c, boolean agreed) { String r = rule(c); return r.equals(ALWAYS) || r.equals(ASK) && agreed; }
    static boolean allowsMap(Context c) { return allows(c, map); }

    /** Before something goes out. what: null for the words of the address themselves */
    static HttpURLConnection open(Context c, String address, String why, String what, boolean agreed) throws IOException {
        if (!allows(c, agreed)) throw new Off();
        URL url = new URL(address);
        note(c, url.getHost(), why, what != null ? what : words(url));
        HttpURLConnection h = (HttpURLConnection) url.openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(20000);
        h.setRequestProperty("User-Agent", AGENT);
        return h;
    }

    /** The answer as text; a code other than 200 is an error */
    static String text(Context c, String address, String why) throws IOException {
        HttpURLConnection h = open(c, address, why, null, true);
        try {
            if (h.getResponseCode() != 200) throw new IOException(h.getURL().getHost() + " says " + h.getResponseCode());
            try (java.io.InputStream in = h.getInputStream()) { return new String(in.readAllBytes(), StandardCharsets.UTF_8); }
        } finally { h.disconnect(); }
    }

    private static String words(URL url) {
        if (url.getQuery() == null) return url.getPath();
        StringBuilder s = new StringBuilder();
        for (String p : url.getQuery().split("&")) {
            String[] two = p.split("=", 2);
            try { s.append(s.length() == 0 ? "" : "\n").append(two[0]).append(" = ").append(two.length < 2 ? "" : java.net.URLDecoder.decode(two[1], "UTF-8")); } catch (Exception e) { s.append(p); }
        }
        return s.toString();
    }

    /** All that MapLibre wants from the internet goes through here too. It must be called before the first map. */
    static void guardMap(Context any) {
        final Context c = any.getApplicationContext();
        okhttp3.Dispatcher some = new okhttp3.Dispatcher();
        some.setMaxRequestsPerHost(20);
        org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(new okhttp3.OkHttpClient.Builder().dispatcher(some).addInterceptor(chain -> {
            if (!allowsMap(c)) throw new Off();
            okhttp3.HttpUrl url = chain.request().url();
            note(c, url.host(), "Map squares on the screen", place(url.encodedPath()));
            return chain.proceed(chain.request().newBuilder().header("User-Agent", AGENT).build());
        }).build());
    }

    /** Where the driver looks: .../zoom/x/y.pbf */
    static String place(String path) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/(\\d{1,2})/(\\d+)/(\\d+)\\.\\w+$").matcher(path);
        if (!m.find()) return path;
        double all = Math.pow(2, Integer.parseInt(m.group(1))), lon = (Integer.parseInt(m.group(2)) + 0.5) / all * 360 - 180,
                lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (Integer.parseInt(m.group(3)) + 0.5) / all))));
        return String.format(java.util.Locale.US, "Around %.1f, %.1f", lat, lon);
    }

    // The list

    static synchronized void note(Context c, String to, String why, String what) {
        List<Sent> all = list(c);
        long now = System.currentTimeMillis();
        Sent same = null;
        for (Sent s : all.subList(0, Math.min(200, all.size()))) if (same == null && s.to.equals(to) && s.why.equals(why) && s.what.equals(what) && now - s.at < 600000) same = s;
        if (same != null) { same.at = now; same.times++; }
        else all.add(0, new Sent(now, to, why, what));
        if (all.size() > MOST) all.remove(all.size() - 1);
        SharedPreferences p = GaugeService.settings(c);
        p.edit().putInt("requests", p.getInt("requests", 0) + 1).apply();
        version++;
        if (saves) return; // map squares come many at a time
        saves = true;
        final Context app = c.getApplicationContext();
        saver.schedule(() -> save(app), 1, java.util.concurrent.TimeUnit.SECONDS);
    }

    static synchronized List<Sent> sent(Context c) { return new ArrayList<>(list(c)); }

    /** All since the list was deleted, also those that are too old for it */
    static int requests(Context c) { return GaugeService.settings(c).getInt("requests", 0); }

    static synchronized void forget(Context c) {
        list(c).clear();
        GaugeService.settings(c).edit().remove("requests").apply();
        version++;
        save(c);
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "internet.json"); }

    private static List<Sent> list(Context c) {
        if (sent != null) return sent;
        sent = new ArrayList<>();
        if (file(c).exists()) try {
            JSONArray all = new JSONArray(new String(Files.readAllBytes(file(c).toPath()), StandardCharsets.UTF_8));
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.getJSONObject(i);
                Sent s = new Sent(o.getLong("at"), o.getString("to"), o.getString("why"), o.getString("what"));
                s.times = o.getInt("times");
                sent.add(s);
            }
        } catch (IOException | JSONException e) { android.util.Log.w("RoundGauge", "list of the internet", e); }
        return sent;
    }

    private static synchronized void save(Context c) {
        saves = false;
        try {
            JSONArray all = new JSONArray();
            for (Sent s : list(c)) all.put(new JSONObject().put("at", s.at).put("to", s.to).put("why", s.why).put("what", s.what).put("times", s.times));
            File part = new File(c.getFilesDir(), "internet.part");
            Files.write(part.toPath(), all.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(part.toPath(), file(c).toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | JSONException e) { android.util.Log.w("RoundGauge", "list of the internet", e); }
    }
}
