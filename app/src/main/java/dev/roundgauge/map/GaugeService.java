package dev.roundgauge.map;

import android.annotation.SuppressLint;
import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.TriggerEvent;
import android.hardware.TriggerEventListener;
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
    static final String REPLAY = "drive:"; // and the name of a file of Drives
    static final String DEMO = "demo", KMH = "kmh", WRONG = "wrong", STOP = "stop", ROUTE = "route", GAUGE = "gauge"; // GAUGE: the drive that the demo of the gauge shows. ROUTE: a demo drive along the route on the screen
    static volatile GaugeService running;
    static volatile String linkState = "Stopped", mapState = "";
    static volatile List<GaugeLink.Near> near = List.of(); // the gauges to choose from, while look() is on
    static volatile String demo; // null: the real position
    // For the screen
    static volatile Motion.Fix fix;
    static volatile Route route;
    static volatile boolean preview; // the routes are shown, and wait for Start
    static volatile List<Route> options = List.of(); // the routes to choose from, at the start of the way
    private static final double CHOICE_M = 2000;     // as long as they are offered
    static volatile boolean onMap = true; // the phone has the map of this place
    static volatile List<Places.Place> stops = List.of(); // on the way to the goal, that are still ahead
    static volatile boolean offer; // the roads on the phone do not reach the goal, and the driver may ask the server
    private List<Places.Place> stopsOf; // those that the route goes to: a new stop waits for its route
    private volatile boolean agreed; // to ask the server, for this trip
    static volatile String goal = "", problem = ""; // the name of the destination; why there is no route

    private static final int POSITION = 1, TILE = 2, ROAD = 5, TURN = 3, ARROW = 4, CLOCK = 7, HOME = 8, LINE = 9, COLORS = 10, DATE = 11, LIMIT = 12, LANES = 13, NOTE = 14, ZOOM = 15, MEASURES = 16, SHOW = 17, CAR = 18; // main/map.h of the gauge
    static final int ARRIVED = 1, AREA = 2, MUSIC = 3, CALL = 4; // note_t in main/gauge.h of the gauge
    static volatile int limit; // km/h; 0: not known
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
    private WatchLink cmf;
    private final Map<Long, TileEncoder> loaded = new HashMap<>();
    private final Set<Long> loading = new HashSet<>(), sent = new HashSet<>(), queued = new HashSet<>();
    private final Map<Long, Boolean> onCard = new HashMap<>(); // null: asked, no answer yet
    private long retryAt;
    private double x, y, metersPerUnit = 0.5;
    private int pace = 1; // of the replay, 0: paused
    private float bearing, speed;
    private boolean havePosition;
    private static volatile long gpsAt; // the last position of the GPS receiver; ms, elapsedRealtime
    private static volatile float exact = -1; // m, of that position; -1: the receiver does not say it
    static volatile long firstFix = -1; // ms that the receiver needed for its first position after it was turned on; -1: none yet
    private boolean gpsOn;
    private long gpsOnAt = -1; // -1: the receiver is off, or has given its first position
    private long square = -1; // the tile under the car
    private String road = "";
    private Route lineOf; // the route that the gauge shows a piece of; null: none
    private double lineAt;
    private byte[] turnSent = {}, lanesSent = {};
    private int limitSent = -1, scaleSent = -1;
    private static final int GLASS = 466; // pixels of the gauge
    private final List<double[]> way = new ArrayList<>(); // the last positions, for the speed limit
    private boolean limitAsked, wasReady;
    private Drives drives;
    private float[] car; // the data of the car; null: none
    private long carAt;
    private volatile Places names;               // only on the loader's thread, but for closing
    private volatile List<Places.Place> areas = List.of();
    private String area = null;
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
        awake.setReferenceCounted(false);
        awake.acquire();
        sensors = getSystemService(SensorManager.class);
        motion = sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION);
        files = new MapFiles(this);
        voice = new Voice(this);
        voice.mute = settings(this).getBoolean("mute", false);
        tiles = new Tiles(this, files.maps);
        drives = new Drives(this);
        link = new GaugeLink(this, handler, this);
        cmf = new WatchLink(this, handler);
        loader.execute(this::openPlaces);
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
            if (GAUGE.equals(d)) return; // the gauge leads it
            if (GAUGE.equals(demo)) endShow(true); // the driver wants something else
            boolean ended = demo != null && d == null;
            demo = d;
            handler.removeCallbacks(demoStep);
            demoStart = SystemClock.elapsedRealtime();
            demoSpeed = i == null ? 0 : i.getIntExtra(KMH, 0) / 3.6;
            wrongWays = i == null ? 0 : i.getIntExtra(WRONG, 0);
            astray = false;
            wrongAfter = 500;
            replay = null;
            pace = 1;
            if (ended) lastPlace(); // at once, not after the next signal
            if (d == null) return;
            if (d.equals(ROUTE) && route == null) { demo = null; return; }
            if (d.equals(ROUTE)) preview = false;
            try { drive = d.equals(ROUTE) ? new DemoDrive(route, demoSpeed) : d.startsWith(REPLAY) ? new DemoDrive(Drives.read(new File(Drives.folder(this), d.substring(REPLAY.length()))).points) : new DemoDrive(getAssets().open(d + ".txt")); } catch (IOException e) { problem = String.valueOf(e.getMessage()); demo = null; return; }
            if (d.startsWith(REPLAY)) replay = new Playback(drive.seconds(), demoStart);
            way.clear();
            handler.post(demoStep);
        });
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = null;
        demo = null;
        replay = null;
        showTheme = null;
        route = null;
        stops = List.of();
        offer = false;
        goal = "";
        preview = false;
        options = List.of();
        fix = null;
        if (motion != null) sensors.cancelTriggerSensor(moves, motion);
        if (awake.isHeld()) awake.release();
        voice.close();
        finder.execute(this::closeRouters);
        finder.shutdown();
        getSystemService(LocationManager.class).removeUpdates(gps);
        getSystemService(LocationManager.class).removeUpdates(rough);
        handler.removeCallbacksAndMessages(null);
        handler.post(() -> { link.close(); cmf.close(); endDrive(); thread.quitSafely(); });
        limit = 0;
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
            if (sure) { gpsAt = now; exact = l.hasAccuracy() ? l.getAccuracy() : -1; }
            if (sure && gpsOnAt >= 0) { firstFix = now - gpsOnAt; gpsOnAt = -1; }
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
        askLocation();
        handler.post(watch);
        lastPlace();
    }

    @SuppressLint("MissingPermission")
    private void askLocation() {
        LocationManager m = getSystemService(LocationManager.class);
        gpsAt = SystemClock.elapsedRealtime() - 60000; // until the first signal any position is welcome
        if (every == 0 || !gpsOn) gpsOnAt = every == 0 ? -1 : SystemClock.elapsedRealtime();
        gpsOn = every != 0;
        if (every == 0) m.removeUpdates(gps);
        else if (m.hasProvider(LocationManager.GPS_PROVIDER)) m.requestLocationUpdates(LocationManager.GPS_PROVIDER,
                new LocationRequest.Builder(every).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(), handler::post, gps);
        if (roughAsked) { m.removeUpdates(rough); roughAsked = false; } // it had another interval
        askRough();
    }

    private final LocationListener rough = l -> gps.onLocationChanged(l);
    private boolean roughAsked;

    /** Cell towers and Wi-Fi only while the GPS receiver is silent: each of these positions may cost a scan */
    @SuppressLint("MissingPermission")
    private void askRough() {
        boolean want = every == SLOW || every == FAST && SystemClock.elapsedRealtime() - gpsAt >= 10000;
        LocationManager m = getSystemService(LocationManager.class);
        if (want == roughAsked || !m.hasProvider(LocationManager.NETWORK_PROVIDER)) return;
        roughAsked = want;
        if (want) m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, new LocationRequest.Builder(every == SLOW ? SLOW : 5000).build(), handler::post, rough);
        else m.removeUpdates(rough);
    }

    /** Whether the position comes from the GPS receiver now, or from the demo */
    static boolean sure() { return demo != null || SystemClock.elapsedRealtime() - gpsAt < 10000; }
    /** For the map. Empty: it does not show the real position */
    static String accuracy(boolean miles) { return running == null || demo != null ? "" : Gnss.shortly(exact, SystemClock.elapsedRealtime() - gpsAt, miles); }

    @SuppressLint("MissingPermission")
    private void lastPlace() {
        LocationManager m = getSystemService(LocationManager.class);
        Location l = null;
        for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER}) {
            Location o = m.hasProvider(p) ? m.getLastKnownLocation(p) : null;
            // The newest one, but a rough one only when it is much newer
            if (o != null && (l == null || o.getElapsedRealtimeMillis() > l.getElapsedRealtimeMillis() + (o.getAccuracy() > l.getAccuracy() + 50 ? 300000 : 0))) l = o;
        }
        if (demo == null) fix = l == null ? null : new Motion.Fix(l.getLatitude(), l.getLongitude(), 0, 0, 1, null, SystemClock.elapsedRealtime());
    }

    private DemoDrive drive;
    static volatile Playback replay; // null: no drive is replayed
    private final Runnable demoStep = new Runnable() {
        @Override public void run() {
            handler.removeCallbacks(this); // only one at a time
            if (demo == null) return;
            final Playback p = replay;
            final long now = SystemClock.elapsedRealtime();
            drive.at(p != null ? p.at(now) : (now - demoStart) / 1000.0);
            pace = p == null ? 1 : p.runs(now) ? p.pace() : 0;
            speed = (float) drive.speed;
            bearing = (float) drive.bearing;
            accuracy = 0;
            moved(drive.latitude, drive.longitude);
            handler.postDelayed(this, p == null ? 1000 : p.untilNext(now));
            Route r = route;
            if (wrongWays > 0 && !astray && !finding && r != null && r.near && r.done > wrongAfter) goAstray(r);
        }
    };

    /** The driver moved the replay, or changed its speed */
    void replayChanged() { handler.post(demoStep); }

    // A demo drive can leave its route, to test that a new one is found: --ei wrong 4
    private double demoSpeed;
    private int wrongWays;       // that are still to come: in turns a missed turn, and an exit too early
    private boolean astray;
    private double wrongAfter;   // meters on this route

    private void goAstray(Route r) {
        final boolean miss = wrongWays % 2 == 0;
        if (miss ? r.toStep > 200 + demoSpeed : r.toStep < 3000) return;
        final double[] p = r.at(r.done);
        wrongAfter = r.done + (miss ? 0 : 400); // the next try, if there is no other road here
        finder.execute(() -> {
            Route other = null;
            for (double far : new double[]{800, 1500, 2500})
                for (double turn : miss ? new double[]{0, 25, -25, 50, -50} : new double[]{40, 60, -40, -60}) {
                    if (other != null) break;
                    double way = Math.toRadians(p[2] + turn);
                    for (Router q : routers.values()) try {
                        Route t = q.routes(p[0], p[1], p[2], p[0] + Math.cos(way) * far / 111195, p[1] + Math.sin(way) * far / 111195 / Math.cos(Math.toRadians(p[0])), false, false, false, false).get(0);
                        if (t.length() > 500 && t.length() < 3 * far && leaves(t, r)) { other = t; break; }
                    } catch (IOException e) { Log.i(TAG, "no wrong way here"); }
                }
            final Route w = other;
            handler.post(() -> {
                if (w == null || route != r || !ROUTE.equals(demo)) return;
                Log.i(TAG, "demo: " + (miss ? "misses: " : "takes a wrong exit before: ") + r.next().text);
                astray = true;
                drive = new DemoDrive(w, demoSpeed);
                demoStart = SystemClock.elapsedRealtime();
            });
        });
    }

    private static boolean leaves(Route t, Route r) {
        double[] end = t.at(t.length());
        for (double d = r.done; d < Math.min(r.length(), r.done + 6000); d += 25) { double[] q = r.at(d); if (Route.meters(end[0], end[1], q[0], q[1]) < 150) return false; }
        return true;
    }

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
        Route r = preview ? null : route;
        boolean on = r != null && r.moved(latitude, longitude, accuracy, speed > 4 && !GAUGE.equals(demo) ? bearing : Double.NaN);
        askRoad(r, latitude, longitude, bearing);
        keepPace(r);
        rest();
        if (r == null || !r.near) { // beside the route, or without one: on the nearest road, as the gauge does
            double[] road = toRoad();
            latitude -= road[1] * metersPerUnit / 111195;
            longitude += road[0] * metersPerUnit / 111195 / Math.cos(Math.toRadians(latitude));
        }
        fix = new Motion.Fix(latitude, longitude, bearing, speed, pace, r != null && r.near ? r : null, SystemClock.elapsedRealtime());
        if (r != null) guide(r, on);
        handler.removeCallbacks(between);
        if (fix.route != null) { place(fix.lat, fix.lon); bearing = (float) fix.bearing; handler.postDelayed(between, 200); }
        sendPosition();
        sendLine();
        sendTurn();
        wantTiles();
        lookUp();
        record();
        String name = roadHere();
        if (name != null && !name.equals(road)) { road = name; sendRoad(); }
    }

    // Which road the car is on, from its last positions as they come: a missed exit shows sooner by the road than by the distance
    private final List<double[]> trail = new ArrayList<>(); // latitude and longitude, some meters apart
    private boolean roadAsked;
    private double[] otherRoad; // latitude, longitude and bearing: the car is there, and not on the route. null: on the route, or not known
    private long otherRoadAt;

    private void askRoad(Route r, double latitude, double longitude, double way) {
        if (r == null || GAUGE.equals(demo)) { trail.clear(); return; }
        double[] last = trail.isEmpty() ? null : trail.get(trail.size() - 1);
        double moved = last == null ? 0 : Route.meters(last[0], last[1], latitude, longitude);
        if (last != null && moved < 12) return;
        if (moved > 300) trail.clear(); // a jump
        trail.add(new double[]{latitude, longitude});
        if (trail.size() > 8) trail.remove(0);
        if (roadAsked || finding || trail.size() < 2 || files.routes.isEmpty()) return;
        roadAsked = true;
        final List<double[]> ask = new ArrayList<>(trail);
        final double exact = accuracy;
        finder.execute(() -> {
            double[] found = null;
            for (File roads : files.routes) if ((found = router(roads).road(ask, exact)) != null) break;
            final double[] at = found;
            handler.post(() -> {
                roadAsked = false;
                if (at == null || route != r) return;
                r.fits(latitude, longitude, exact, at[0], at[1]);
                otherRoad = r.doubt > 0 ? new double[]{at[0], at[1], way} : null;
                otherRoadAt = SystemClock.elapsedRealtime();
                if (r.elsewhere()) guide(r, false);
            });
        });
    }

    // The times of the map are for a free road. The last minutes show how this drive differs, for example in traffic
    private Route paceOf;
    private double paceLeft, needed = 60, planned = 60;
    private long paceAt, wentAt;

    // Parked, with the gauge off and the screen on something else: no position until the phone moves, and it may sleep.
    // Then a look each 10 s for a minute, whether this is a drive. A phone without the sensor for that: a position each 20 s
    static volatile boolean visible;
    static volatile long usedAt; // the last time with a drive, a route or the gauge: the screen stays on for these
    private static final int FAST = 1000, LOOK = 10000, SLOW = 20000; // ms between two positions
    private static final long REST_AFTER = 180000, DRIVE_ENDS = 330000; // after Drives.REST_MS: a shorter stop does not cut a drive in two
    private int every = FAST; // 0: none
    private long busyAt = SystemClock.elapsedRealtime(), lookUntil;
    private SensorManager sensors;
    private Sensor motion; // null: the phone has none
    private final TriggerEventListener moves = new TriggerEventListener() {
        @Override public void onTrigger(TriggerEvent e) { // on the main thread, and only once for each request
            awake.acquire(5000); // until the handler has it
            handler.post(() -> { lookUntil = SystemClock.elapsedRealtime() + 60000; rest(); });
        }
    };

    private void rest() {
        long now = SystemClock.elapsedRealtime();
        // Without a signal the last speed says nothing
        if (link.ready() || route != null || demo != null || speed > 2 && now - gpsAt < 15000) busyAt = usedAt = now;
        if (visible) busyAt = now;
        int want = now - busyAt <= REST_AFTER ? FAST : now < lookUntil || now - busyAt <= DRIVE_ENDS ? LOOK : motion == null ? SLOW : 0;
        if (want == every) return;
        Log.i(TAG, want == 0 ? "rests until the phone moves" : "a position each " + want / 1000 + " s");
        every = want;
        handler.removeCallbacks(watch);
        if (want == FAST || want == LOOK) { awake.acquire(); handler.postDelayed(watch, 5000); }
        askLocation();
        link.rest(want != FAST);
        if (motion != null) sensors.cancelTriggerSensor(moves, motion);
        if (want == 0) {
            endDrive(); // no position comes that would end it
            if (!sensors.requestTriggerSensor(moves, motion)) { motion = null; rest(); return; }
        }
        if (want == 0 || want == SLOW) awake.release();
    }

    /** Also without any signal, for example in a garage */
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            handler.postDelayed(this, 5000);
            rest();
            askRough();
        }
    };

    /** The screen shows the app, or the gauge is there */
    void wake() { handler.post(() -> { busyAt = usedAt = SystemClock.elapsedRealtime(); rest(); }); }

    private void keepPace(Route r) {
        long now = SystemClock.elapsedRealtime();
        if (speed > 1) wentAt = now;
        if (r == null) { paceOf = null; needed = planned = 60; return; }
        double dt = (now - paceAt) / 1000.0, plan = paceLeft - r.secondsLeft;
        if (r == paceOf && r.near && dt < 5 && plan >= 0 && plan < 60 && now - wentAt < 120000) { // a longer stop is a break
            double fade = Math.exp(-dt / 300);
            needed = needed * fade + dt + 60 * (1 - fade);
            planned = planned * fade + plan + 60 * (1 - fade);
        }
        paceOf = r;
        paceLeft = r.secondsLeft;
        paceAt = now;
        r.pace = Math.max(0.2, Math.min(3, needed / planned));
    }

    /** On a route the phone knows the curve ahead: five positions a second let the gauge follow it. */
    private final Runnable between = new Runnable() {
        @Override public void run() {
            Motion.Fix f = fix;
            long now = SystemClock.elapsedRealtime();
            if (!link.ready() || f == null || f.route == null || f.speed < 0.5 || now - f.at > 1900) return;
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

    // What the phone knows about this place

    private void openPlaces() {
        Places old = names;
        if (old != null) old.close();
        names = files.places.isEmpty() ? null : new Places(files.places);
        long start = SystemClock.elapsedRealtime();
        try { areas = names == null ? List.of() : names.areas(); } catch (android.database.sqlite.SQLiteException e) { Log.w(TAG, "areas", e); }
        Log.i(TAG, areas.size() + " areas, read in " + (SystemClock.elapsedRealtime() - start) + " ms");
    }

    /** The speed limit and the name of the area */
    private void lookUp() {
        Motion.Fix f = fix;
        double[] last = way.isEmpty() ? null : way.get(way.size() - 1);
        double moved = last == null ? 1e9 : Route.meters(last[0], last[1], f.lat, f.lon);
        if (moved < 15) return;
        if (moved > 300) { way.clear(); limit = 0; } // a jump
        way.add(new double[]{f.lat, f.lon});
        if (way.size() > 4) way.remove(0);
        if (!GAUGE.equals(demo) && !limitAsked && !finding && way.size() > 1 && !files.routes.isEmpty()) {
            limitAsked = true;
            final List<double[]> ask = new ArrayList<>(way);
            finder.execute(() -> {
                int found = 0;
                for (File roads : files.routes) if ((found = router(roads).limit(ask)) > 0) break;
                final int now = found;
                handler.post(() -> { limitAsked = false; limit = now; sendLimit(); });
            });
        }
        Places.Place here = Places.areaAt(areas, f.lat, f.lon);
        String name = here == null ? "" : here.name;
        if (areas.isEmpty() || name.equals(area)) return;
        boolean first = area == null;
        area = name;
        if (!first && !name.isEmpty()) note(AREA, name, here.detail.equals("Neighbourhood") ? "Neighborhood" : here.detail);
    }

    private void record() {
        if (demo != null || !sure()) return;
        if (!settings(this).getBoolean("drives", true)) { endDrive(); return; }
        Motion.Fix f = fix;
        try { drives.add(System.currentTimeMillis(), f.lat, f.lon, speed, bearing, limit, SystemClock.elapsedRealtime() - carAt < 3000 ? car : null); }
        catch (IOException e) { Log.w(TAG, "drive", e); }
    }

    private void endDrive() { try { drives.close(); } catch (IOException e) { Log.w(TAG, "drive", e); } }

    private static volatile long showAt; // when the gauge last said that it shows its demo

    static volatile int showIn; // seconds until its drive starts
    private long showNotBefore;

    /** The gauge says where the car of its demo is. The phone shows the same drive, unless it does something else. */
    private void show(double part, double metersPerSecond, int in) {
        long now = SystemClock.elapsedRealtime();
        if (!GAUGE.equals(demo)) {
            if (demo != null || route != null || finding || now < showNotBefore) return;
            demo = GAUGE;
            way.clear();
            limit = 0;
        }
        showIn = in;
        if (route == null && part < 0.9) { // the first drive, or the next one
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(getAssets().open("san_francisco.txt"), StandardCharsets.UTF_8))) {
                showRoute = Route.read(r.lines().collect(java.util.stream.Collectors.toList()), goal = "The Marina");
            } catch (IOException e) { Log.w(TAG, "demo", e); return; }
            preview = false;
            options = List.of();
            problem = "";
            said = 0;
            route = showRoute;
        }
        if (showRoute == null) return;
        double[] p = showRoute.at(part * showRoute.length());
        speed = (float) metersPerSecond;
        bearing = (float) p[2];
        accuracy = 0;
        moved(p[0], p[1]);
        sendZoom();
    }

    private Route showRoute;
    private static volatile Theme showTheme; // of the demo; null: that of the driver

    /** tell: the gauge does not know it yet */
    private void endShow(boolean tell) {
        showAt = 0;
        if (tell) { link.send(SHOW, new byte[]{0}); showNotBefore = SystemClock.elapsedRealtime() + 3000; }
        if (!GAUGE.equals(demo)) return;
        demo = null;
        showTheme = null;
        route = showRoute = null;
        goal = problem = "";
        speed = 0;
        voice.silence();
        lastPlace();
        if (fix != null) place(fix.lat, fix.lon);
        getSystemService(NotificationManager.class).notify(1, note(linkState));
    }

    /** The demo of the gauge: all its faces, with a simulated car */
    static boolean gaugeShows() { return showAt != 0 && SystemClock.elapsedRealtime() - showAt < 3000; }

    void showOnGauge(boolean on) { handler.post(() -> link.send(SHOW, new byte[]{(byte) (on ? 1 : 0)})); }

    boolean gaugeReady() { return link.ready(); }
    void look(boolean on) { handler.post(() -> link.look(on)); }
    void pair(String address) { handler.post(() -> link.pair(address)); }
    void unpair() { handler.post(link::unpair); }
    @Override public void gaugesNear(List<GaugeLink.Near> all) { near = all; }

    @Override public void carSays(byte[] d) {
        if (d.length >= 7 && d[0] == 5) {
            String name = new String(d, 7, d.length - 7, StandardCharsets.US_ASCII);
            showAt = SystemClock.elapsedRealtime();
            show(((d[2] & 255) | (d[3] & 255) << 8) / 65535.0, ((d[4] & 255) | (d[5] & 255) << 8) / 100.0, d[6]);
            if (GAUGE.equals(demo)) showTheme = Theme.named(name).name.equals(name) ? Theme.named(name) : null;
            return;
        }
        if (d.length == 2 && d[0] == 5) {
            endShow(false);
            sendColors();
            sendDrive(); // the gauge has forgotten it
            return;
        }
        if (d.length == 1 && d[0] == 2) { findGas(); return; }
        if (d.length > 1 && d[0] == 4) { // a tap on the map of the gauge; the next one may come soon
            gaugeTheme = new String(d, 1, d.length - 1, StandardCharsets.US_ASCII);
            handler.removeCallbacks(takeTheme);
            if (Theme.named(gaugeTheme).name.equals(gaugeTheme)) handler.postDelayed(takeTheme, 600);
            return;
        }
        if (d.length == 2 && d[0] == 3) { // chosen on the gauge
            if (miles(this) != (d[1] != 0)) settings(this).edit().putBoolean("miles", d[1] != 0).apply();
            return;
        }
        if (d.length != 2 + 2 * Drives.CAR.length || d[0] != 1) return;
        ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
        b.position(2);
        float[] all = new float[Drives.CAR.length];
        for (int i = 0; i < all.length; i++) {
            short v = b.getShort();
            all[i] = v == Short.MIN_VALUE ? Float.NaN : v / (i >= 16 ? 1000f : i == Drives.RPM ? 1f : i == Drives.VOLTS ? 100f : 10f);
        }
        car = all;
        carAt = SystemClock.elapsedRealtime();
    }

    private String gaugeTheme = "";
    private final Runnable takeTheme = () -> settings(this).edit().putString("theme", gaugeTheme).putBoolean("autoTheme", false).apply(); // the screen looks for it

    /** The driver tapped the note "Low fuel" on the gauge. */
    private void findGas() {
        Motion.Fix f = fix;
        if (f == null) return;
        loader.execute(() -> {
            List<Places.Place> all = names == null ? List.of() : names.find("gas station", f.lat, f.lon);
            Places.Place near = null;
            for (Places.Place p : all)
                if (near == null || Route.meters(f.lat, f.lon, p.lat, p.lon) < Route.meters(f.lat, f.lon, near.lat, near.lon)) near = p;
            if (near != null) navigate(near.lat, near.lon, near.name, true);
            else note(AREA, "No gas station found", "");
        });
    }

    /** Shows a note on the gauge. An empty title ends it. */
    void note(int kind, String title, String detail) {
        String t = latin(title), d = latin(detail);
        if (t.isEmpty() && !title.isEmpty()) return; // letters that the gauge does not have
        byte[] text = (t.substring(0, Math.min(60, t.length())) + "\0" + d.substring(0, Math.min(80, d.length())) + "\0").getBytes(StandardCharsets.US_ASCII);
        handler.post(() -> link.send(NOTE, ByteBuffer.allocate(1 + text.length).put((byte) kind).put(text).array()));
    }

    static double usualZoom(double speed) { return (GAUGE.equals(demo) ? 17.4 : 16.6) - Math.min(1.8, speed / 18); } // nearer in town, farther on the highway

    /** On the map of the phone, for a zoom level */
    static double metersPerDp(double lat, double zoom) { return 78271.517 * Math.cos(Math.toRadians(lat)) / Math.pow(2, zoom); }

    /** The gauge shows as much ground from left to right as the phone does while it follows the car */
    void sendZoom() {
        handler.post(() -> {
            Motion.Fix f = fix;
            if (!link.ready() || f == null) return;
            android.util.DisplayMetrics d = getResources().getDisplayMetrics();
            double width = metersPerDp(f.lat, usualZoom(f.speed) + closer(this)) * Math.min(d.widthPixels, d.heightPixels) / d.density;
            int scale = (int) Math.round(Math.max(100, Math.min(60000, 1000 * width / GLASS)));
            if (Math.abs(scale - scaleSent) < 0.02 * scale) return;
            scaleSent = scale;
            link.send(ZOOM, new byte[]{(byte) scale, (byte) (scale >> 8)});
        });
    }

    private void sendLimit() {
        if (!link.ready() || limitSent == limit) return;
        limitSent = limit;
        link.send(LIMIT, new byte[]{(byte) limit});
    }

    /** The lanes for the next turn, from 30 s before it; empty: none */
    byte[] lanes(Route r) { return r == null || r.toStep > Math.max(400, speed * 30) ? new byte[0] : r.next().lanes; }

    /** Where the car stands: the gauge lost its power. Latitude, longitude, time; null: not known */
    static double[] parked(Context c) {
        SharedPreferences s = settings(c);
        return s.contains("parkLat") ? new double[]{Double.parseDouble(s.getString("parkLat", "0")), Double.parseDouble(s.getString("parkLon", "0")), s.getLong("parkAt", 0)} : null;
    }

    private void park() {
        Motion.Fix f = fix;
        if (demo != null || f == null || f.speed > 3 || !sure()) return; // the link was lost during the drive
        settings(this).edit().putString("parkLat", "" + f.lat).putString("parkLon", "" + f.lon).putLong("parkAt", System.currentTimeMillis()).apply();
    }

    /** The theme that was chosen; with the automatic change a light one by day and a dark one by night */
    static Theme theme(Context c) {
        Theme now = showTheme;
        if (now != null) return now;
        SharedPreferences s = settings(c);
        Theme t = Theme.named(s.getString("theme", "Vice"));
        if (!s.getBoolean("autoTheme", false)) return t;
        Motion.Fix f = fix;
        int hour = java.time.LocalTime.now().getHour();
        boolean day = f == null ? hour >= 7 && hour < 18 : Sun.isUp(System.currentTimeMillis(), f.lat, f.lon);
        return t.at(day);
    }

    // Navigation. The screen calls navigate() and end().

    /** Finds the routes to a place. go: starts at once, else begin() does */
    void navigate(double lat, double lon, String name, boolean go) {
        handler.post(() -> {
            preview = !go;
            route = null;
            options = List.of();
            sendLine();
            sendTurn();
            voice.silence();
            goalLat = lat;
            goalLon = lon;
            goal = name;
            problem = "";
            stops = List.of();
            offer = agreed = false;
            find(true);
        });
    }

    /** The driver allows the route server for this trip */
    void askServer() { handler.post(() -> { agreed = true; offer = false; find(true); }); }

    /** The way as far as the roads on the phone go is enough */
    void noServer() { handler.post(() -> { if (route == null) end(); else { offer = false; stops = stopsOf; } }); }

    // Stops on the way

    /** Where it makes the shortest way */
    void addStop(Places.Place p) {
        handler.post(() -> {
            if (goal.isEmpty() || stops.stream().anyMatch(o -> o.lat == p.lat && o.lon == p.lon)) return;
            Motion.Fix f = fix;
            List<double[]> all = new ArrayList<>();
            for (Places.Place o : stops) all.add(new double[]{o.lat, o.lon});
            List<Places.Place> now = new ArrayList<>(stops);
            now.add(Route.position(new double[]{p.lat, p.lon}, f == null ? null : new double[]{f.lat, f.lon}, all, new double[]{goalLat, goalLon}), p);
            changeStops(now);
        });
    }

    void removeStop(Places.Place p) { handler.post(() -> { List<Places.Place> now = new ArrayList<>(stops); if (now.remove(p)) changeStops(now); }); }

    /** One place sooner */
    void raiseStop(Places.Place p) {
        handler.post(() -> {
            List<Places.Place> now = new ArrayList<>(stops);
            int i = now.indexOf(p);
            if (i < 1) return;
            Collections.swap(now, i, i - 1);
            changeStops(now);
        });
    }

    private void changeStops(List<Places.Place> now) {
        stops = List.copyOf(now);
        find(true);
    }

    /** The maps on the phone changed. */
    void reload() {
        finder.execute(this::closeRouters);
        handler.post(() -> {
            files = new MapFiles(this);
            java.util.List<File> maps = files.maps;
            loader.execute(() -> { tiles = new Tiles(this, maps); openPlaces(); });
            square = -1;
            retryAt = 0;
        });
    }

    /** Only for the thread of finder */
    private Router router(File roads) {
        if (!routers.containsKey(roads)) routers.put(roads, new Router(this, roads));
        return routers.get(roads);
    }

    private void closeRouters() {
        for (Router r : routers.values()) r.close();
        routers.clear();
    }

    /** The button Start */
    void begin() {
        handler.post(() -> {
            Route r = route;
            if (!preview || r == null) return;
            Log.i(TAG, "navigation starts");
            preview = false;
            said = 0;
            Motion.Fix f = fix;
            if (f != null) {
                r.moved(f.lat, f.lon, accuracy);
                if (!r.near) find(false); // the car has gone on since the routes were found
            }
            sendLine();
            sendTurn();
            voice.say(r.next().stop != null ? "Your stop, " + r.next().stop : r.next().late);
        });
    }

    void end() {
        handler.post(() -> {
            if (GAUGE.equals(demo) && route != null && !route.arrived) { endShow(true); return; }
            Log.i(TAG, "navigation ends");
            search++;
            finding = false;
            route = null;
            preview = false;
            options = List.of();
            sendLine();
            sendTurn();
            goal = problem = "";
            stops = List.of();
            offer = agreed = false;
            voice.silence();
            if (ROUTE.equals(demo)) { demo = null; handler.removeCallbacks(demoStep); }
            getSystemService(NotificationManager.class).notify(1, note(linkState));
        });
    }

    /** Another one of the options */
    void take(Route r) {
        handler.post(() -> {
            if (!options.contains(r) || r == route) return;
            search++; // an answer that is still to come would replace it
            finding = false;
            route = r;
            said = 0;
            Motion.Fix f = fix;
            if (f != null) r.moved(f.lat, f.lon, accuracy);
            sendLine();
            sendTurn();
            voice.silence();
            if (!preview) voice.say(r.next().early);
        });
    }

    private void find(boolean first) {
        Motion.Fix from = fix;
        if (from == null) { problem = "Waiting for the position"; handler.postDelayed(() -> { if (!goal.isEmpty() && route == null) find(first); }, 1000); return; }
        final int mine = ++search;
        final long asked = SystemClock.elapsedRealtime();
        // The new route begins on the road that the car is on. The nearest road may still be that of the old route
        final double[] start = !first && otherRoad != null && asked - otherRoadAt < 3000 ? otherRoad : new double[]{from.lat, from.lon, bearing};
        final double way = from.speed > 2 ? start[2] : Double.NaN, lat = goalLat, lon = goalLon;
        final boolean miles = miles(this), noTolls = noTolls(this), noHighways = noHighways(this);
        final List<Places.Place> via = stops;
        final List<String> names = new ArrayList<>();
        final double[][] between = new double[via.size()][];
        for (int i = 0; i < between.length; i++) { between[i] = new double[]{via.get(i).lat, via.get(i).lon}; names.add(via.get(i).name); }
        finding = true;
        problem = first ? "Finding the way" : "";
        finder.execute(() -> {
            Route found = null;
            List<Route> all = List.of();
            String why = "";
            boolean mayAsk = false, server = false;
            try {
                IOException last = new IOException("There are no roads for navigation on the phone");
                Route part = null; // ends before the goal, where the roads of the phone end
                for (File roads : files.routes) { // each set of maps has its own roads
                    try { all = router(roads).routes(start[0], start[1], way, lat, lon, miles, noTolls, noHighways, first, between); found = all.get(0); } catch (IOException e) { last = e; continue; }
                    if (Route.meters(found.lat[found.lat.length - 1], found.lon[found.lon.length - 1], lat, lon) < 500
                            && Route.meters(found.lat[0], found.lon[0], start[0], start[1]) < 500) break;
                    part = found;
                    found = null;
                    all = List.of();
                }
                mayAsk = found == null && Internet.rule(this).equals(Internet.ASK) && !agreed;
                if (found == null && Internet.allows(this, agreed)) try {
                    // At most one question in 15 s: the server is free, and for all
                    long wait = askedServer + 15000 - SystemClock.elapsedRealtime();
                    for (; askedServer > 0 && wait > 0 && mine == search; wait -= 200) Thread.sleep(Math.min(200, wait));
                    if (mine != search) return;
                    server = true;
                    askedServer = SystemClock.elapsedRealtime();
                    all = new Router(this, settings(this).getString("routeServer", Router.SERVER)).routes(start[0], start[1], way, lat, lon, miles, noTolls, noHighways, first, between);
                    found = all.get(0);
                    askedServer = SystemClock.elapsedRealtime();
                } catch (InterruptedException e) {
                    return; // the service ends
                } catch (IOException e) {
                    last = e instanceof Router.NoWay || String.valueOf(e.getMessage()).startsWith("With stops") ? e : new IOException("The roads on the phone do not reach this place, and the route server does not answer", e);
                }
                if (found == null) found = part;
                if (found == null) throw last;
            } catch (IOException e) {
                Log.w(TAG, "route", e);
                why = e.getMessage();
            }
            final Route r = found;
            final String w = why;
            final List<Route> choice = all;
            final boolean asks = mayAsk;
            final long pause = server ? 8000 : 3000; // the driver may miss the next turn, too
            for (Route o : all) o.name(names);
            if (found != null && all.isEmpty()) found.name(names);
            handler.post(() -> {
                if (mine != search) return; // another one was asked for, or none
                finding = false;
                askAgainAt = SystemClock.elapsedRealtime() + pause;
                offer = asks;
                if (r == null) { if (route == null || first) problem = w; if (route != null && first && !asks) stops = stopsOf; return; }
                problem = "";
                if (astray && !first) { // the demo car follows the new route
                    astray = false;
                    wrongWays--;
                    wrongAfter = 1500;
                    drive = new DemoDrive(r, demoSpeed);
                    demoStart = SystemClock.elapsedRealtime();
                }
                options = choice.size() > 1 ? choice : preview ? List.of(r) : List.of();
                route = r;
                stopsOf = via;
                sendLine();
                sendTurn();
                said = 0;
                Log.i(TAG, (first ? "route: " : "new route: ") + Math.round(r.length()) + " m, " + r.steps.size() + " steps" + (r.tolls ? ", with tolls" : "") + ", found in " + (SystemClock.elapsedRealtime() - asked) + " ms");
                if (first && !preview) voice.say(r.steps.get(0).late);
            });
        });
    }

    private void guide(Route r, boolean on) {
        if (!on) {
            // A parked car may stand beside the road: the route waits for it
            if (!finding && speed > 2 && SystemClock.elapsedRealtime() > askAgainAt) { Log.i(TAG, "off the route" + (r.elsewhere() ? ", on another road" : "")); find(false); }
            return;
        }
        if (!options.isEmpty() && r.done > CHOICE_M) options = List.of();
        while (stopsOf == stops && r.near && stops.size() > r.stopsLeft()) {
            Log.i(TAG, "a stop is reached");
            problem = "Stop: " + stops.get(0).name;
            stopsOf = stops = List.copyOf(stops.subList(1, stops.size()));
        }
        Route.Step next = r.next();
        if (r.arrived) {
            Log.i(TAG, "arrived");
            voice.say(next.late);
            String name = goal;
            end();
            if (!GAUGE.equals(demo)) note(ARRIVED, "MISSION PASSED", name); // else the gauge does it by itself
            handler.post(() -> problem = "Arrived: " + name);
            return;
        }
        // Early: 25 s before, late: 7 s before the turn
        final boolean late = r.toStep < Math.max(40, speed * 7), early = r.toStep < Math.max(250, speed * 25);
        final int now = 2 * r.step + (late ? 1 : 0);
        if (r.step < r.steps.size() && now > said && early) {
            said = now;
            String text = next.stop != null ? (late ? "Here is your stop, " : "In " + spoken(r.toStep) + ", your stop, ") + next.stop : late ? next.late : "In " + spoken(r.toStep) + ", " + next.early;
            Log.i(TAG, Math.round(r.toStep) + " m before the turn: " + text);
            voice.say(text);
        }
        noteTurn(Route.distance(r.toStep, miles(this)) + "  " + (r.far() ? "Continue" + (r.road().isEmpty() ? "" : " on " + r.road()) : next.shown()));
    }

    private String noted = "";
    private void noteTurn(String text) {
        if (text.equals(noted)) return; // each notification wakes other processes
        noted = text;
        getSystemService(NotificationManager.class).notify(1, note(text));
    }

    private String spoken(double m) {
        return Route.distance(m, miles(this)).replace(" ft", " feet").replace("1.0 mi", "1 mile").replace(" mi", " miles").replace(" milesle", " mile")
                .replace(" km", " kilometers").replaceAll(" m$", " meters");
    }

    static boolean miles(Context c) {
        return settings(c).getBoolean("miles", Set.of("US", "GB", "LR").contains(Locale.getDefault().getCountry()));
    }

    /** Zoom levels that the driver wants to be closer than usual, on the phone and on the gauge */
    static float closer(Context c) { return settings(c).getFloat("closer", 0); }

    static boolean noTolls(Context c) { return settings(c).getBoolean("noTolls", false); }

    static boolean noHighways(Context c) { return settings(c).getBoolean("noHighways", false); }

    /** After a change of these two */
    void again() { handler.post(() -> { if (route != null) find(true); }); }

    // The home of the driver

    /** lat NaN: none */
    static double[] home(Context c) {
        SharedPreferences s = settings(c);
        return new double[]{Double.parseDouble(s.getString("homeLat", "NaN")), Double.parseDouble(s.getString("homeLon", "NaN"))};
    }

    void themeChanged() { handler.post(this::sendColors); }

    private void sendColors() { handler.removeCallbacks(takeTheme); link.send(COLORS, theme(this).forGauge()); }

    static boolean mustang(Context c) { return c.getSharedPreferences("settings", MODE_PRIVATE).getBoolean("mustang", false); }
    void sendCar() { link.send(CAR, new byte[]{(byte) (mustang(this) ? 1 : 0)}); }
    /** The driver turned the watch on or off */
    void watchChanged() { handler.post(() -> cmf.drive(preview ? null : route)); }

    void sendUnits() { link.send(MEASURES, new byte[]{(byte) (miles(this) ? 1 : 0)}); }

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
        if (SystemClock.elapsedRealtime() > retryAt) mapState = !link.ready() ? "" : card == want.size() ? "From the SD card of the gauge"
                : "From the phone, " + (have + card) + " of " + want.size() + " squares on the gauge";
    }

    /** For the watch: the squares within reach (meters) of the next part of the route. Null: they are not all loaded yet */
    List<TileEncoder> squares(Route r, double ahead, double reach) {
        java.util.Set<Long> want = new java.util.LinkedHashSet<>();
        double u = reach / metersPerUnit, end = Math.min(r.length(), r.done + ahead);
        for (double m = r.done; ; m += 500) {
            double[] p = r.at(Math.min(m, end));
            double s = Math.toRadians(p[0]), px = (p[1] + 180) / 360 * WORLD, py = (1 - Math.log(Math.tan(s) + 1 / Math.cos(s)) / Math.PI) / 2 * WORLD;
            for (int tx = (int) ((px - u) / UNITS); tx <= (int) ((px + u) / UNITS); tx++)
                for (int ty = (int) ((py - u) / UNITS); ty <= (int) ((py + u) / UNITS); ty++) want.add(key(tx, ty));
            if (m >= end) break;
        }
        boolean wait = false;
        // Without a map on the phone, only the squares that the gauge needs come from the internet
        if (!files.maps.isEmpty()) for (long k : want) if (!loaded.containsKey(k)) { load(k); wait |= loading.contains(k); }
        if (wait) return null;
        want.retainAll(loaded.keySet());
        return want.stream().map(loaded::get).collect(java.util.stream.Collectors.toList());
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
                else { mapState = "None: " + why; retryAt = SystemClock.elapsedRealtime() + 15000; }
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
                .putShort((short) (bearing * 100)).putShort((short) (Math.min(speed, 600) * 100)).putShort((short) (metersPerUnit * 10000)).put(demo == null ? new byte[0] : new byte[]{(byte) pace}).array());
    }

    /** The route from 500 m behind the car to 2.5 km ahead, more than the gauge shows. It fits in one Bluetooth packet. */
    private void sendLine() {
        Route r = preview ? null : route;
        if (!link.ready() || r == lineOf && (r == null || Math.abs(r.done - lineAt) < 400)) return;
        lineOf = r;
        lineAt = r == null ? 0 : r.done;
        link.send(LINE, r == null ? new byte[0] : r.piece(r.done - 500, r.done + 2500, 500));
    }

    /** The next turn: its arrow, the distance and the street, and the time and distance to the goal */
    private void sendTurn() {
        Route r = preview ? null : route;
        cmf.drive(r);
        if (!link.ready()) return;
        byte[] turn = {};
        if (r != null) {
            Route.Step next = r.next();
            final boolean far = r.far();
            final int type = far ? 8 : next.type; // 8: straight on
            long min = Math.round(r.secondsToGo() / 60);
            boolean miles = miles(this);
            String street = latin(far ? "Continue" + (r.road().isEmpty() ? "" : " on " + r.road()) : next.stop != null ? next.stop : next.arrives() ? goal : !next.toward.isEmpty() ? next.toward : next.street.isEmpty() ? next.text : next.street);
            String arrival = (min < 60 ? min + " min" : min / 60 + " h " + min % 60 + " min") + "  " + Route.distance(r.left, miles) + "  "
                    + java.time.LocalTime.now().plusSeconds((long) r.secondsToGo()).format(java.time.format.DateTimeFormatter.ofPattern("H:mm", Locale.US));
            byte[] text = (Route.distance(r.toStep, miles) + "\0" + street + "\0" + arrival + "\0" + (far ? "" : latin(next.exit)) + "\0").getBytes(StandardCharsets.US_ASCII);
            turn = ByteBuffer.allocate(2 + text.length).order(ByteOrder.LITTLE_ENDIAN).putShort((short) Math.min(65535, Math.round(r.toStep))).put(text).array();
            if (arrowSent != type) { arrowSent = type; link.send(ARROW, TurnView.forGauge(type)); }
        }
        if (!java.util.Arrays.equals(turn, turnSent)) link.send(TURN, turn);
        turnSent = turn;
        byte[] lanes = lanes(r);
        if (!java.util.Arrays.equals(lanes, lanesSent)) link.send(LANES, lanes);
        lanesSent = lanes;
    }

    private void sendRoad() { link.send(ROAD, road.getBytes(StandardCharsets.US_ASCII)); }

    @Override public void linkChanged(String state, boolean ready) {
        boolean news = !state.equals(linkState);
        linkState = state;
        if (route == null && news) getSystemService(NotificationManager.class).notify(1, note(state));
        handler.removeCallbacks(setClock);
        if (wasReady && !ready) park();
        wasReady = ready;
        tilesLost();
        onCard.clear();
        if (!ready) endShow(false);
        forgetDrive();
        if (!ready) return;
        wake();
        handler.post(setClock);
        if (havePosition) wantTiles();
        sendUnits();
        sendCar();
        sendHome();
        sendColors();
        sendDrive();
    }

    /** Without the phone, and after its demo, the gauge does not know the drive any more */
    private void forgetDrive() {
        road = "";
        lineOf = null;
        turnSent = lanesSent = null;
        limitSent = arrowSent = -1;
    }

    private void sendDrive() {
        forgetDrive();
        if (havePosition) sendPosition();
        sendLine();
        sendTurn();
        sendLimit();
        scaleSent = -1;
        sendZoom();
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
            java.time.LocalDate d = java.time.LocalDate.now();
            link.send(DATE, new byte[]{(byte) (d.getYear() - 2000), (byte) d.getMonthValue(), (byte) d.getDayOfMonth()});
            sendColors(); // by day and by night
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
        turnSent = lanesSent = null;
        limitSent = scaleSent = -1;
        arrowSent = -1;
    }
}
