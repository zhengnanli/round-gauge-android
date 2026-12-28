package dev.roundgauge.map;

import android.annotation.SuppressLint;
import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.os.*;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Follows the car, finds the way, and sends the position to the gauge, also while the phone is locked. */
public class GaugeService extends Service implements GaugeLink.Listener {
    private static final String TAG = "RoundGauge";
    static final String DEMO = "demo", STOP = "stop", ROUTE = "route"; // ROUTE: a demo drive along the route on the screen
    static volatile GaugeService running;
    static volatile String linkState = "Stopped", mapState = "";
    static volatile String demo; // null: the real position
    // For the screen
    static volatile Motion.Fix fix;
    static volatile Route route;
    static volatile boolean onMap = true; // the phone has the map of this place
    static volatile String goal = "", problem = ""; // the name of the destination; why there is no route

    private static final int POSITION = 1, TILE = 2, ROAD = 5, TURN = 3, ARROW = 4, CLOCK = 7, HOME = 8, LINE = 9, COLORS = 10; // main/map.h of the gauge
    private static final double UNITS = 4096, WORLD = 1 << 26;
    private static final double REACH_M = 900;  // farther than the gauge shows
    private static final int GAUGE_TILES = 6;   // TILES in main/map.c of the gauge

    private HandlerThread thread;
    private Handler handler;
    private ExecutorService loader, finder;
    private PowerManager.WakeLock awake;
    private volatile MapFiles files;
    private final java.util.Map<File, Router> routers = new java.util.HashMap<>(); // only on the finder's thread
    Voice voice;
    private Tiles tiles;
    private GaugeLink link;
    private final Map<Long, TileEncoder> loaded = new HashMap<>();
    private final Set<Long> loading = new HashSet<>(), sent = new HashSet<>(), queued = new HashSet<>();
    private final Map<Long, Boolean> onCard = new HashMap<>(); // null: asked, no answer yet
    private long retryAt;
    private double x, y, metersPerUnit = 0.5;
    private float bearing, speed;
    private boolean havePosition;
    private static volatile long gpsAt; // the last position of the GPS receiver; ms, elapsedRealtime
    private long square = -1; // the tile under the car
    private String road = "";
    private Route lineOf; // the route that the gauge shows a piece of; null: none
    private double lineAt;
    private byte[] turnSent = {};
    private int arrowSent = -1;
    private long demoStart;
    // Navigation; on the handler's thread
    private double goalLat, goalLon, accuracy;
    private int said;
    private volatile int search;   // said: twice the step, and 1 when its early text was said
    private boolean finding;
    private long askAgainAt;
    private long askedServer; // only on the finder's thread

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        NotificationChannel c = new NotificationChannel("run", "Gauge link", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(c);
        startForeground(1, note("Starting"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION | ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        thread = new HandlerThread("gauge");
        thread.start();
        handler = new Handler(thread.getLooper());
        loader = Executors.newSingleThreadExecutor();
        finder = Executors.newSingleThreadExecutor();
        // A foreground service alone may sleep when the phone is locked
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "roundgauge:link");
        awake.acquire();
        files = new MapFiles(this);
        voice = new Voice(this);
        voice.mute = settings(this).getBoolean("mute", false);
        tiles = new Tiles(getCacheDir(), files.maps);
        link = new GaugeLink(this, handler, this);
        handler.post(link::open);
        handler.post(this::startLocation);
        running = this;
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && STOP.equals(i.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String d = i == null ? null : i.getStringExtra(DEMO);
        handler.post(() -> {
            boolean ended = demo != null && d == null;
            demo = d;
            handler.removeCallbacks(demoStep);
            demoStart = SystemClock.elapsedRealtime();
            if (ended) lastPlace(); // at once, not after the next signal
            if (d == null) return;
            if (d.equals(ROUTE) && route == null) { demo = null; return; }
            try { drive = d.equals(ROUTE) ? new DemoDrive(route) : new DemoDrive(getAssets().open(d + ".txt")); } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
            handler.post(demoStep);
        });
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = null;
        demo = null;
        route = null;
        fix = null;
        awake.release();
        voice.close();
        finder.execute(this::closeRouters);
        finder.shutdown();
        getSystemService(LocationManager.class).removeUpdates(gps);
        handler.removeCallbacksAndMessages(null);
        handler.post(() -> { link.close(); thread.quitSafely(); });
        loader.shutdownNow();
        linkState = "Stopped";
        mapState = "";
    }

    static SharedPreferences settings(Context c) { return c.getSharedPreferences("settings", MODE_PRIVATE); }

    private Notification note(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, GaugeService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "run").setSmallIcon(R.drawable.arrow).setContentTitle(route == null ? "Round Gauge" : text).setContentText(route == null ? text : goal)
                .setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null, "Stop", stop).build()).build();
    }

    // Position

    private final LocationListener gps = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            long now = SystemClock.elapsedRealtime(), silent = now - gpsAt;
            boolean sure = LocationManager.GPS_PROVIDER.equals(l.getProvider());
            if (sure) gpsAt = now;
            if (demo != null) return;
            // Cell towers and Wi-Fi can be wrong by a kilometer: they only fill a gap, and a longer one the less exact they are
            if (!sure && havePosition && silent < (l.hasAccuracy() && l.getAccuracy() < 60 ? 10000 : 60000)) return;
            if (!sure && route != null && l.getAccuracy() > 60) return; // it would look like the wrong way, and ask for a new route
            speed = l.hasSpeed() ? l.getSpeed() : 0;
            if (l.hasBearing() && speed > 1.2) bearing = l.getBearing(); // standing still it is noise
            accuracy = l.hasAccuracy() ? l.getAccuracy() : 0;
            moved(l.getLatitude(), l.getLongitude());
        }
        @Override public void onProviderDisabled(String p) { if (p.equals(LocationManager.GPS_PROVIDER)) mapState = "Location is off"; }
    };

    /**
     * Asks the GPS receiver itself. The combined ("fused") position of some phones is not enough in a car: that of Xiaomi
     * turns GPS down to once in 5 minutes when the app leaves the screen, and does not turn it up again.
     */
    @SuppressLint("MissingPermission")
    private void startLocation() {
        LocationManager m = getSystemService(LocationManager.class);
        LocationRequest often = new LocationRequest.Builder(1000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build();
        gpsAt = SystemClock.elapsedRealtime() - 60000; // until the first signal any position is welcome
        for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER})
            if (m.hasProvider(p)) m.requestLocationUpdates(p, p.equals(LocationManager.GPS_PROVIDER) ? often : new LocationRequest.Builder(5000).build(), handler::post, gps);
        lastPlace();
    }

    /** Whether the position comes from the GPS receiver now, or from the demo */
    static boolean sure() { return demo != null || SystemClock.elapsedRealtime() - gpsAt < 10000; }

    @SuppressLint("MissingPermission")
    private void lastPlace() {
        LocationManager m = getSystemService(LocationManager.class);
        Location l = null;
        for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER}) {
            Location o = m.hasProvider(p) ? m.getLastKnownLocation(p) : null;
            // The newest one, but a rough one only when it is much newer
            if (o != null && (l == null || o.getElapsedRealtimeMillis() > l.getElapsedRealtimeMillis() + (o.getAccuracy() > l.getAccuracy() + 50 ? 300000 : 0))) l = o;
        }
        if (demo == null) fix = l == null ? null : new Motion.Fix(l.getLatitude(), l.getLongitude(), 0, 0, null, SystemClock.elapsedRealtime());
    }

    private DemoDrive drive;
    private final Runnable demoStep = new Runnable() {
        @Override public void run() {
            drive.at((SystemClock.elapsedRealtime() - demoStart) / 1000.0);
            speed = (float) drive.speed;
            bearing = (float) drive.bearing;
            accuracy = 0;
            moved(drive.latitude, drive.longitude);
            handler.postDelayed(this, 1000);
        }
    };

    private void place(double latitude, double longitude) {
        x = (longitude + 180) / 360 * WORLD;
        double s = Math.toRadians(latitude);
        y = (1 - Math.log(Math.tan(s) + 1 / Math.cos(s)) / Math.PI) / 2 * WORLD;
        metersPerUnit = Math.cos(s) * 40075016.7 / WORLD;
    }

    private void moved(double latitude, double longitude) {
        place(latitude, longitude);
        havePosition = true;
        final long now = key((int) (x / UNITS), (int) (y / UNITS));
        if (now != square) {
            square = now;
            loader.execute(() -> onMap = tiles.onPhone((int) (now >> 32), (int) now));
        }
        Route r = route;
        boolean on = r != null && r.moved(latitude, longitude, accuracy);
        if (r == null || !r.near) { // beside the route, or without one: on the nearest road, as the gauge does
            double[] road = toRoad();
            latitude -= road[1] * metersPerUnit / 111195;
            longitude += road[0] * metersPerUnit / 111195 / Math.cos(Math.toRadians(latitude));
        }
        fix = new Motion.Fix(latitude, longitude, bearing, speed, r != null && r.near ? r : null, SystemClock.elapsedRealtime());
        if (r != null) guide(r, on);
        handler.removeCallbacks(between);
        if (fix.route != null) { place(fix.lat, fix.lon); bearing = (float) fix.bearing; handler.postDelayed(between, 200); }
        sendPosition();
        sendLine();
        sendTurn();
        wantTiles();
        String name = roadHere();
        if (name != null && !name.equals(road)) { road = name; sendRoad(); }
    }

    /** On a route the phone knows the curve ahead: five positions a second let the gauge follow it. */
    private final Runnable between = new Runnable() {
        @Override public void run() {
            Motion.Fix f = fix;
            long now = SystemClock.elapsedRealtime();
            if (f == null || f.route == null || f.speed < 0.5 || now - f.at > 1900) return;
            double[] p = f.now(now);
            place(p[0], p[1]);
            bearing = (float) p[2];
            sendPosition();
            handler.postDelayed(this, 200);
        }
    };

    /** From the position to the road under the car, in units (to_road() in main/map.c of the gauge). */
    private double[] toRoad() {
        double[] found = {0, 0};
        TileEncoder t = loaded.get(key((int) (x / UNITS), (int) (y / UNITS)));
        if (t == null) return found;
        double px = x % UNITS, py = y % UNITS, near = 18 / metersPerUnit, turned = 14 / metersPerUnit, best = near + turned;
        double east = Math.sin(Math.toRadians(bearing)), south = -Math.cos(Math.toRadians(bearing));
        for (int[] l : t.lines)
            for (int i = 0; i + 3 < l.length; i += 2) {
                double dx = l[i + 2] - l[i], dy = l[i + 3] - l[i + 1], l2 = dx * dx + dy * dy;
                if (l2 == 0) continue;
                double a = Math.max(0, Math.min(1, ((px - l[i]) * dx + (py - l[i + 1]) * dy) / l2));
                double ox = l[i] + a * dx - px, oy = l[i + 1] + a * dy - py, far = Math.hypot(ox, oy);
                double cost = far + turned * Math.abs(east * dy - south * dx) / Math.sqrt(l2);
                if (far < near && cost < best) { best = cost; found = new double[]{ox, oy}; }
            }
        return found;
    }

    // Navigation. The screen calls navigate() and end().

    void navigate(double lat, double lon, String name) {
        handler.post(() -> {
            goalLat = lat;
            goalLon = lon;
            goal = name;
            problem = "";
            find(true);
        });
    }

    /** Whether the screen may load from the internet what the phone does not have */
    static boolean online(Context c) { return settings(c).getBoolean("online", true); }

    /** The maps on the phone changed. */
    void reload() {
        finder.execute(this::closeRouters);
        handler.post(() -> {
            files = new MapFiles(this);
            java.util.List<File> maps = files.maps;
            loader.execute(() -> tiles = new Tiles(getCacheDir(), maps));
            square = -1;
            retryAt = 0;
        });
    }

    private void closeRouters() {
        for (Router r : routers.values()) r.close();
        routers.clear();
    }

    void end() {
        handler.post(() -> {
            Log.i(TAG, "navigation ends");
            search++;
            finding = false;
            route = null;
            sendLine();
            sendTurn();
            goal = problem = "";
            voice.silence();
            if (ROUTE.equals(demo)) { demo = null; handler.removeCallbacks(demoStep); }
            getSystemService(NotificationManager.class).notify(1, note(linkState));
        });
    }

    private void find(boolean first) {
        Motion.Fix from = fix;
        if (from == null) { problem = "Waiting for the position"; handler.postDelayed(() -> { if (!goal.isEmpty() && route == null) find(first); }, 1000); return; }
        final int mine = ++search;
        final long asked = SystemClock.elapsedRealtime();
        final double way = from.speed > 2 ? bearing : Double.NaN, lat = goalLat, lon = goalLon;
        final boolean miles = miles(this), noTolls = noTolls(this);
        finding = true;
        problem = first ? "Finding the way" : "";
        finder.execute(() -> {
            Route found = null;
            String why = "";
            try {
                IOException last = new IOException("There are no roads for navigation on the phone");
                Route part = null; // ends before the goal, where the roads of the phone end
                for (File roads : files.routes) { // each set of maps has its own roads
                    if (!routers.containsKey(roads)) routers.put(roads, new Router(this, roads));
                    try { found = routers.get(roads).route(from.lat, from.lon, way, lat, lon, miles, noTolls); } catch (IOException e) { last = e; continue; }
                    if (Route.meters(found.lat[found.lat.length - 1], found.lon[found.lon.length - 1], lat, lon) < 500
                            && Route.meters(found.lat[0], found.lon[0], from.lat, from.lon) < 500) break;
                    part = found;
                    found = null;
                }
                if (found == null && online(this)) try {
                    // At most one question in 15 s: the server is free, and for all
                    long wait = askedServer + 15000 - SystemClock.elapsedRealtime();
                    if (askedServer > 0 && wait > 0) Thread.sleep(wait);
                    askedServer = SystemClock.elapsedRealtime();
                    if (mine == search) found = new Router(settings(this).getString("routeServer", Router.SERVER)).route(from.lat, from.lon, way, lat, lon, miles, noTolls);
                } catch (InterruptedException e) {
                    return; // the service ends
                } catch (IOException e) {
                    last = e instanceof Router.NoWay ? e : new IOException("The roads on the phone do not reach this place, and the route server does not answer", e);
                }
                if (found == null) found = part;
                if (found == null) throw last;
            } catch (IOException e) {
                Log.w(TAG, "route", e);
                why = e.getMessage();
            }
            final Route r = found;
            final String w = why;
            handler.post(() -> {
                if (mine != search) return; // another one was asked for, or none
                finding = false;
                askAgainAt = SystemClock.elapsedRealtime() + 8000;
                if (r == null) { if (route == null) { problem = w; } return; }
                problem = "";
                route = r;
                sendLine();
                sendTurn();
                said = 0;
                Log.i(TAG, (first ? "route: " : "new route: ") + Math.round(r.length()) + " m, " + r.steps.size() + " steps" + (r.tolls ? ", with tolls" : "") + ", found in " + (SystemClock.elapsedRealtime() - asked) + " ms");
                if (first) voice.say(r.steps.get(0).late);
            });
        });
    }

    private void guide(Route r, boolean on) {
        if (!on) {
            if (!finding && SystemClock.elapsedRealtime() > askAgainAt) find(false);
            return;
        }
        Route.Step next = r.next();
        if (r.arrived) {
            Log.i(TAG, "arrived");
            voice.say(next.late);
            String name = goal;
            end();
            handler.post(() -> problem = "Arrived: " + name);
            return;
        }
        // Early: 25 s before, late: 7 s before the turn
        final boolean late = r.toStep < Math.max(40, speed * 7), early = r.toStep < Math.max(250, speed * 25);
        final int now = 2 * r.step + (late ? 1 : 0);
        if (r.step < r.steps.size() && now > said && early) {
            said = now;
            String text = late ? next.late : "In " + spoken(r.toStep) + ", " + next.early;
            Log.i(TAG, Math.round(r.toStep) + " m before the turn: " + text);
            voice.say(text);
        }
        getSystemService(NotificationManager.class).notify(1, note(Route.distance(r.toStep, miles(this)) + "  " + next.text));
    }

    private String spoken(double m) {
        return Route.distance(m, miles(this)).replace(" ft", " feet").replace("1.0 mi", "1 mile").replace(" mi", " miles").replace(" milesle", " mile")
                .replace(" km", " kilometers").replaceAll(" m$", " meters");
    }

    static boolean miles(Context c) {
        return settings(c).getBoolean("miles", Set.of("US", "GB", "LR").contains(Locale.getDefault().getCountry()));
    }

    static boolean noTolls(Context c) { return settings(c).getBoolean("noTolls", false); }

    /** After a change of the toll setting */
    void again() { handler.post(() -> { if (route != null) find(false); }); }

    // The home of the driver

    /** lat NaN: none */
    static double[] home(Context c) {
        SharedPreferences s = settings(c);
        return new double[]{Double.parseDouble(s.getString("homeLat", "NaN")), Double.parseDouble(s.getString("homeLon", "NaN"))};
    }

    void themeChanged() { handler.post(this::sendColors); }

    private void sendColors() { link.send(COLORS, Theme.named(settings(this).getString("theme", "Vice")).forGauge()); }

    void homeChanged() { handler.post(this::sendHome); }

    private void sendHome() {
        double[] h = home(this);
        if (Double.isNaN(h[0])) { link.send(HOME, new byte[0]); return; }
        double s = Math.toRadians(h[0]);
        link.send(HOME, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt((int) ((h[1] + 180) / 360 * WORLD * 16))
                .putInt((int) ((1 - Math.log(Math.tan(s) + 1 / Math.cos(s)) / Math.PI) / 2 * WORLD * 16)).array());
    }

    // Roads

    private static long key(int tx, int ty) { return (long) tx << 32 | ty; }

    private double distance(long key) {
        return Math.hypot(((int) (key >> 32) + 0.5) * UNITS - x, ((int) key + 0.5) * UNITS - y);
    }

    private void wantTiles() {
        double reach = REACH_M / metersPerUnit;
        List<Long> want = new ArrayList<>();
        for (int tx = (int) ((x - reach) / UNITS); tx <= (int) ((x + reach) / UNITS); tx++)
            for (int ty = (int) ((y - reach) / UNITS); ty <= (int) ((y + reach) / UNITS); ty++) want.add(key(tx, ty));
        want.sort(Comparator.comparingDouble(this::distance));
        loaded.keySet().removeIf(k -> distance(k) > 3 * UNITS);
        long here = key((int) (x / UNITS), (int) (y / UNITS));
        if (!loaded.containsKey(here) && !files.maps.isEmpty()) load(here); // for toRoad()
        for (long k : want) {
            if (!link.ready()) break;
            if (!onCard.containsKey(k)) { onCard.put(k, null); link.ask(k); }
            if (!Boolean.FALSE.equals(onCard.get(k))) continue; // the gauge has it, or has not answered
            TileEncoder t = loaded.get(k);
            if (t == null) load(k);
            else if (!sent.contains(k) && queued.isEmpty()) { // the nearest first, one at a time
                queued.add(k);
                link.sendLarge(TILE, k, t.bytes);
            }
        }
        int have = 0;
        int card = 0;
        for (long k : want) if (sent.contains(k)) have++; else if (Boolean.TRUE.equals(onCard.get(k))) card++;
        if (SystemClock.elapsedRealtime() > retryAt) mapState = !link.ready() ? "" : card == want.size() ? "Map: from the SD card of the gauge"
                : "Map: from the phone, " + (have + card) + " of " + want.size() + " squares on the gauge";
    }

    private void load(long k) {
        if (loading.contains(k) || SystemClock.elapsedRealtime() < retryAt) return;
        loading.add(k);
        loader.execute(() -> {
            TileEncoder t = null;
            String problem = null;
            try { t = tiles.load((int) (k >> 32), (int) k); } catch (Exception e) { problem = String.valueOf(e.getMessage()); }
            final TileEncoder done = t;
            final String why = problem;
            handler.post(() -> {
                loading.remove(k);
                if (done != null) { loaded.put(k, done); if (havePosition) wantTiles(); }
                else { mapState = "No map: " + why; retryAt = SystemClock.elapsedRealtime() + 15000; }
            });
        });
    }

    /** The nearest named road within 25 m, or "". Null when the gauge finds it itself. */
    private String roadHere() {
        long k = key((int) (x / UNITS), (int) (y / UNITS));
        if (!Boolean.FALSE.equals(onCard.get(k))) return null;
        TileEncoder t = loaded.get(k);
        if (t == null) return "";
        double px = x % UNITS, py = y % UNITS, best = 25 / metersPerUnit;
        String name = "";
        for (TileEncoder.Road r : t.roads)
            for (int[] l : r.lines)
                for (int i = 0; i + 3 < l.length; i += 2) {
                    double d = TileEncoder.distance(px, py, l[i], l[i + 1], l[i + 2], l[i + 3]);
                    if (d < best) { best = d; name = r.name; }
                }
        return latin(name);
    }

    /** The gauge has ASCII letters only: drop accents, then the rest. */
    private static String latin(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD).replaceAll("[^\\x20-\\x7E]", " ").replaceAll("\\s{2,}", " ").trim();
    }

    // To the gauge

    private void sendPosition() {
        link.send(POSITION, ByteBuffer.allocate(demo == null ? 14 : 15).order(ByteOrder.LITTLE_ENDIAN).putInt((int) (x * 16)).putInt((int) (y * 16))
                .putShort((short) (bearing * 100)).putShort((short) (Math.min(speed, 600) * 100)).putShort((short) (metersPerUnit * 10000)).put(demo == null ? new byte[0] : new byte[]{1}).array());
    }

    /** The route from 500 m behind the car to 2.5 km ahead, more than the gauge shows. It fits in one Bluetooth packet. */
    private void sendLine() {
        Route r = route;
        if (!link.ready() || r == lineOf && (r == null || Math.abs(r.done - lineAt) < 400)) return;
        lineOf = r;
        lineAt = r == null ? 0 : r.done;
        link.send(LINE, r == null ? new byte[0] : r.piece(r.done - 500, r.done + 2500, 500));
    }

    /** The next turn: its arrow, the distance and the street, and the time and distance to the goal */
    private void sendTurn() {
        if (!link.ready()) return;
        Route r = route;
        byte[] turn = {};
        if (r != null) {
            Route.Step next = r.next();
            long min = Math.round(r.secondsLeft / 60);
            boolean miles = miles(this);
            String street = latin(next.type >= 4 && next.type <= 6 ? goal : next.street.isEmpty() ? next.text : next.street);
            String arrival = (min < 60 ? min + " min" : min / 60 + " h " + min % 60 + " min") + "  " + Route.distance(r.left, miles) + "  "
                    + java.time.LocalTime.now().plusSeconds((long) r.secondsLeft).format(java.time.format.DateTimeFormatter.ofPattern("H:mm", Locale.US));
            byte[] text = (Route.distance(r.toStep, miles) + "\0" + street + "\0" + arrival + "\0").getBytes(StandardCharsets.US_ASCII);
            turn = ByteBuffer.allocate(2 + text.length).order(ByteOrder.LITTLE_ENDIAN).putShort((short) Math.min(65535, Math.round(r.toStep))).put(text).array();
            if (arrowSent != next.type) { arrowSent = next.type; link.send(ARROW, TurnView.forGauge(next.type)); }
        }
        if (!java.util.Arrays.equals(turn, turnSent)) link.send(TURN, turn);
        turnSent = turn;
    }

    private void sendRoad() { link.send(ROAD, road.getBytes(StandardCharsets.US_ASCII)); }

    @Override public void linkChanged(String state, boolean ready) {
        linkState = state;
        if (route == null) getSystemService(NotificationManager.class).notify(1, note(state));
        handler.removeCallbacks(setClock);
        tilesLost();
        onCard.clear();
        road = "";
        lineOf = null; // the gauge forgets the route without the phone
        turnSent = new byte[0];
        arrowSent = -1;
        if (!ready) return;
        handler.post(setClock);
        if (havePosition) { sendPosition(); wantTiles(); }
        sendHome();
        sendColors();
        sendLine();
        sendTurn();
    }

    @Override public void tileSent(long key) {
        queued.remove(key);
        // The gauge keeps the nearest ones; follow what it does.
        if (sent.size() == GAUGE_TILES) sent.remove(Collections.max(sent, Comparator.comparingDouble(this::distance)));
        sent.add(key);
        wantTiles();
    }

    /** The gauge shows the time of the phone, also after a change of the time zone. */
    private final Runnable setClock = new Runnable() {
        @Override public void run() {
            java.time.LocalTime t = java.time.LocalTime.now();
            link.send(CLOCK, new byte[]{(byte) t.getHour(), (byte) t.getMinute(), (byte) t.getSecond()});
            handler.postDelayed(this, 10 * 60 * 1000);
        }
    };

    @Override public void tileOnCard(long key, boolean there) {
        onCard.put(key, there);
        wantTiles();
    }

    @Override public void tilesLost() {
        sent.clear();
        queued.clear();
        lineAt = -1e9; // these may be lost too: once more
        turnSent = null;
        arrowSent = -1;
    }
}
