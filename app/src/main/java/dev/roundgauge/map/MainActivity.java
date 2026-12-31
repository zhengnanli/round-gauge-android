package dev.roundgauge.map;

import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.view.ViewGroup;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.widget.ImageButton;
import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.File;
import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.gestures.StandardScaleGestureDetector;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;

/** The map with the search, the route and the next turn. GaugeService follows the car. */
public class MainActivity extends Activity {
    private static final String[] NEEDS = {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS};
    private static final String DEMO_ROUTE = "san_francisco"; // in the assets
    private static final int ON = 0xFFFFFFFF; // on the colored buttons
    private static final int PICK = 2, EXPORT = 3;
    private int INK, SOFT, PANEL, ACCENT, CHIP, ROUTE; // of the theme

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService finder = Executors.newSingleThreadExecutor();
    private MapFiles files;
    private Theme theme;
    private int mapsSeen;
    private boolean restored; // the camera is where it was before
    // Over a new start of the screen, for a new theme or new maps
    private static CameraPosition kept;
    private static boolean keptFollow;
    private static Places.Place keptPlace;
    private static Track keptTrack;
    private static boolean keptMaps; // the page "Offline maps" was open
    private Places places;
    private MapView view;
    private MapLibreMap map;
    private Style style;
    private boolean follow = true, showing, northUp;
    private double zoom = 16.6;
    private final Motion car = new Motion();
    private long lastFrame, lastUpdate;
    private Route drawn;
    private double drawnDone = -1;
    private Places.Place chosen;
    private Track track; // the way in a file of another app
    private int demoWrong; // how often it leaves the route
    private int demoKmh; // the speed of a demo drive on the route, 0: of a car
    private String wantDemo;

    private FrameLayout page;
    private EditText search;
    private LinearLayout results, turnBar, tripBar, card, trackCard, replayBar, menu;
    private android.widget.SeekBar replaySlide;
    private Button replayRuns, replayPace;
    private TextView replayTime;
    private ScrollView resultsScroll;
    private TurnView arrow;
    private TextView distance, instruction, then, trip, speed, cardName, cardDetail, trackName, trackDetail, note;
    private TextView limitSign, exact, exit;
    private LaneView lanes;
    private Button carButton;
    private LinearLayout choice;
    private List<Route> offered = List.of();
    private boolean overview; // all routes are on the screen until Start
    private Button begin, end;
    private boolean showsDemo; // the drive of the gauge
    private Button homeButton, mute, north;
    private Line link, mapFrom, pairing, watch, battery, gaugeDemo, music, themeName, carKind, units, homeState, maps, internet, demo; // of the menu
    private LinearLayout gauges; // on the page "Pair a gauge"; null: another page
    private TextView gaugesState;
    private List<GaugeLink.Near> gaugesShown = List.of();
    private boolean looks; // the service has been asked to
    private ImageButton here;

    @Override protected void onCreate(Bundle b) {
        WindowManager.LayoutParams rate = getWindow().getAttributes();
        rate.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        rate.preferredRefreshRate = 60; // see quick()
        getWindow().setAttributes(rate);
        super.onCreate(b);
        MapLibre.getInstance(this);
        Internet.guardMap(this);
        theme = GaugeService.theme(this);
        INK = theme.ink; SOFT = theme.soft; PANEL = theme.panel; ACCENT = theme.accent; CHIP = theme.chip;
        closer = GaugeService.closer(this);
        ROUTE = theme.color(theme.route);
        Area.clean(this);
        mapsSeen = MapFiles.version;
        files = new MapFiles(this);
        northUp = settings().getBoolean("north", false);
        finder.execute(() -> { for (File f : files.maps) try { tiles.add(new PmTiles(f)); } catch (IOException e) { android.util.Log.w("RoundGauge", "map", e); } });
        if (!files.places.isEmpty()) places = new Places(files.places);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarContrastEnforced(false);
        getWindow().setDecorFitsSystemWindows(false);
        org.maplibre.android.offline.OfflineManager.getInstance(this).setMaximumAmbientCacheSize(500L << 20, null); // what was seen once stays
        page = new FrameLayout(this);
        view = new MapView(this);
        view.onCreate(b);
        // While the map follows the car, the car stays at its place on the screen: a view above the map, which costs nothing.
        // As a part of the map it would make a second picture each time.
        FrameLayout ground = new FrameLayout(this);
        ground.addView(view, new FrameLayout.LayoutParams(-1, -1));
        carView = new android.widget.ImageView(this);
        carView.setImageBitmap(carMark());
        carView.setVisibility(View.GONE);
        ground.addView(carView, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL));
        page.addView(ground, new FrameLayout.LayoutParams(-1, -1));
        buildPanels();
        setContentView(page);
        fullScreen();
        int dark = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(theme.light ? dark : 0, dark);
        page.setOnApplyWindowInsetsListener((v, w) -> {
            // On its side the whole width is used: a panel at the height of the camera makes room for it alone, see clearHoles().
            // The bars of the system are hidden. After a swipe from the edge they lie over the panels for a moment
            Insets bars = w.getInsets(WindowInsets.Type.systemBars() | (wide() ? 0 : WindowInsets.Type.displayCutout()));
            holes = !wide() || w.getDisplayCutout() == null ? List.of() : w.getDisplayCutout().getBoundingRects();
            leftInset = bars.left;
            keyboard = w.getInsets(WindowInsets.Type.ime()).bottom;
            if (resultsScroll != null) resultsScroll.requestLayout();
            turned = true;
            for (int i = 1; i < page.getChildCount(); i++) {
                FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) page.getChildAt(i).getLayoutParams();
                int[] m = (int[]) page.getChildAt(i).getTag();
                p.setMargins(dp(m[0]) + bars.left, dp(m[1]) + bars.top, dp(m[2]) + bars.right, dp(m[3]) + bars.bottom);
                page.getChildAt(i).setLayoutParams(p);
            }
            return w;
        });
        page.getViewTreeObserver().addOnGlobalLayoutListener(this::clearHoles);
        view.addOnDidFinishRenderingFrameListener((whole, stats) -> pictures++);
        view.getMapAsync(this::mapReady);
        if (b == null) onNewIntent(getIntent());
        else {
            chosen = keptPlace;
            keptPlace = null;
            track = keptTrack;
            keptTrack = null;
            describe();
            if (keptMaps) showMaps();
            keptMaps = false;
        }
    }

    private long touchedAt = -10000; // ms, elapsedRealtime
    private boolean quick;

    /** All pictures that the screen can show while a finger moves the map, and until the map has come to rest. Else 60 a second, which saves the battery. */
    private void quick(boolean yes) {
        if (yes == quick) return;
        quick = yes;
        float most = 60;
        if (yes) for (android.view.Display.Mode m : getDisplay().getSupportedModes()) most = Math.max(most, m.getRefreshRate());
        WindowManager.LayoutParams rate = getWindow().getAttributes();
        rate.preferredRefreshRate = most;
        getWindow().setAttributes(rate);
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        touchedAt = SystemClock.elapsedRealtime();
        if (!saving) quick(true);
        return super.dispatchTouchEvent(e);
    }

    // The map

    private void mapReady(MapLibreMap m) {
        map = m;
        Motion.Fix f = GaugeService.fix;
        LatLng at = f == null ? new LatLng(39.5, -98.35) : new LatLng(f.lat, f.lon);
        map.moveCamera(CameraUpdateFactory.newCameraPosition(new CameraPosition.Builder().target(at).zoom(f == null ? 3 : zoom).tilt(0).build()));
        if (kept != null) {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(kept));
            setFollow(keptFollow);
            kept = null;
            restored = true;
        }
        map.getUiSettings().setCompassEnabled(false);
        map.getUiSettings().setLogoEnabled(false);
        map.getUiSettings().setAttributionEnabled(false); // it is in the menu
        map.setMaxZoomPreference(19);
        map.setStyle(new Style.Builder().fromJson(MapStyle.json(files.maps, theme, styleOnline = Internet.allowsMap(this))), s -> {
            for (String n : TileEncoder.BLIPS) s.addImage(n, asset(n));
            s.addImage("home", asset("home"));
            s.addImage("driver", carMark());
            s.addImage("goal", goalMark());
            style = s;
            marked = "";
            onlineShown = false;
            lookedAt = -1;
            onScreen = false;
            carView.setVisibility(View.GONE);
            turned = true;
            drawn = null;
            offered = null;
            drawnDone = -1;
            showHome();
            showGoal();
            if (chosen != null && !restored) choose(chosen); // from a link
            if (track != null) showTrack(!restored);
            linkZoom = 15.5;
        });
        map.addOnCameraMoveStartedListener(why -> { if (why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) { if (follow) followedAt = SystemClock.elapsedRealtime(); setFollow(false); } });
        // While the map follows the car, the camera moves in each frame, and the listener above does not hear of the finger
        map.addOnMoveListener(new MapLibreMap.OnMoveListener() {
            @Override public void onMoveBegin(org.maplibre.android.gestures.MoveGestureDetector d) { if (follow) { followedAt = SystemClock.elapsedRealtime(); setFollow(false); } }
            @Override public void onMove(org.maplibre.android.gestures.MoveGestureDetector d) {}
            @Override public void onMoveEnd(org.maplibre.android.gestures.MoveGestureDetector d) {}
        });
        // Two fingers while the map follows the car: it goes on, with the new zoom, and the gauge takes it too
        map.addOnScaleListener(new MapLibreMap.OnScaleListener() {
            @Override public void onScaleBegin(StandardScaleGestureDetector d) { pinched = follow || SystemClock.elapsedRealtime() - followedAt < 400; }
            @Override public void onScale(StandardScaleGestureDetector d) {
                long now = SystemClock.elapsedRealtime();
                if (pinched && now - scaledAt > 150) { scaledAt = now; setCloser(map.getCameraPosition().zoom - speedZoom()); }
            }
            @Override public void onScaleEnd(StandardScaleGestureDetector d) {
                if (!pinched) return;
                setCloser(map.getCameraPosition().zoom - speedZoom());
                setFollow(true);
            }
        });
        map.addOnMapClickListener(p -> {
            hideKeyboard();
            closeMenu();
            if (style == null) return false;
            PointF s = map.getProjection().toScreenLocation(p);
            float r = dp(16);
            if (GaugeService.route != null) { // another route
                List<Route> all = GaugeService.options;
                List<Feature> on = map.queryRenderedFeatures(new RectF(s.x - r, s.y - r, s.x + r, s.y + r), MapStyle.TIMES, "others-line");
                int i = on.isEmpty() ? -1 : on.get(0).getNumberProperty("route").intValue();
                if (i >= 0 && i < all.size() && GaugeService.running != null) GaugeService.running.take(all.get(i));
                return i >= 0;
            }
            String[] layers = new String[files.maps.size() + (styleOnline ? 1 : 0)];
            for (int i = 0; i < files.maps.size(); i++) layers[i] = MapStyle.PLACES + i;
            if (styleOnline) layers[files.maps.size()] = MapStyle.PLACES + MapStyle.NET;
            List<Feature> hits = map.queryRenderedFeatures(new RectF(s.x - r, s.y - r, s.x + r, s.y + r), layers);
            if (hits.isEmpty()) { choose(null); return true; }
            Feature hit = hits.get(0);
            String kind = hit.getStringProperty("subclass").replace('_', ' ');
            kind = kind.substring(0, 1).toUpperCase(Locale.ROOT) + kind.substring(1);
            org.maplibre.geojson.Point at2 = (org.maplibre.geojson.Point) hit.geometry();
            choose(new Places.Place(hit.hasProperty("name") ? hit.getStringProperty("name") : kind, kind, at2.latitude(), at2.longitude()));
            return true;
        });
        map.addOnMapLongClickListener(p -> {
            choose(new Places.Place("Dropped pin", String.format(Locale.US, "%.5f, %.5f", p.getLatitude(), p.getLongitude()), p.getLatitude(), p.getLongitude()));
            return true;
        });
    }

    private Bitmap asset(String name) {
        try (java.io.InputStream in = getAssets().open("blips/" + name + ".png")) {
            Bitmap b = BitmapFactory.decodeStream(in);
            b.setDensity(getResources().getDisplayMetrics().densityDpi); // the size is in the style
            return Bitmap.createScaledBitmap(b, dp(72), dp(72), true);
        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    /** A ring with a dot: colored while the map follows the car */
    private BitmapDrawable target(int color) {
        int s = dp(28);
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(s / 28f, s / 28f);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setColor(color);
        c.drawCircle(14, 14, 4, q);
        q.setStyle(Paint.Style.STROKE);
        q.setStrokeWidth(2.4f);
        c.drawCircle(14, 14, 8.5f, q);
        for (int i = 0; i < 4; i++) { c.drawLine(14, 1.5f, 14, 5.5f, q); c.rotate(90, 14, 14); }
        return new BitmapDrawable(getResources(), b);
    }

    /** The arrow of the gauge, or the car that the driver chose */
    private Bitmap carMark() {
        if (mustang()) try (java.io.InputStream in = getAssets().open("mustang.png")) {
            return Bitmap.createScaledBitmap(android.graphics.BitmapFactory.decodeStream(in), dp(58), dp(58), true);
        } catch (java.io.IOException e) { throw new RuntimeException(e); }
        int s = dp(39);
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(s / 64f, s / 64f);
        Path p = new Path();
        p.moveTo(32, 6);
        p.lineTo(52, 54);
        p.lineTo(32, 43);
        p.lineTo(12, 54);
        p.close();
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setStrokeJoin(Paint.Join.ROUND);
        q.setStyle(Paint.Style.STROKE);
        q.setStrokeWidth(9);
        q.setColor(0xFFFF7A3D);
        c.drawPath(p, q);
        q.setStyle(Paint.Style.FILL);
        q.setColor(0xFFFFF4C8);
        c.drawPath(p, q);
        return b;
    }

    private Bitmap goalMark() {
        int s = dp(48);
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(s / 64f, s / 64f);
        Path p = new Path();
        // One line: around the circle, then along its two tangents to the tip
        float down = (float) Math.toDegrees(Math.acos(18.0 / 36));
        p.arcTo(14, 6, 50, 42, 90 + down, 360 - 2 * down, true);
        p.lineTo(32, 60);
        p.close();
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setStyle(Paint.Style.STROKE);
        q.setStrokeJoin(Paint.Join.ROUND);
        q.setStrokeWidth(5);
        final int rim = theme.light ? 0xFFFFFFFF : 0xFF12052A; // the route is dark on a light map
        q.setColor(rim);
        c.drawPath(p, q);
        q.setStyle(Paint.Style.FILL);
        q.setColor(ROUTE);
        c.drawPath(p, q);
        q.setColor(rim);
        c.drawCircle(32, 24, 7, q);
        return b;
    }

    private void put(String source, String geometry, String properties) {
        GeoJsonSource s = style.getSourceAs(source);
        if (s == null) return;
        s.setGeoJson(geometry == null ? "{\"type\":\"FeatureCollection\",\"features\":[]}"
                : "{\"type\":\"Feature\",\"properties\":{" + properties + "},\"geometry\":" + geometry + "}");
    }

    private static String point(double lat, double lon) {
        return String.format(Locale.US, "{\"type\":\"Point\",\"coordinates\":[%.7f,%.7f]}", lon, lat);
    }

    private void showHome() {
        double[] h = GaugeService.home(this);
        set(homeState.value, Double.isNaN(h[0]) ? "Not set" : "Set");
        homeButton.setVisibility(Double.isNaN(h[0]) ? View.GONE : View.VISIBLE);
        if (style != null) put(MapStyle.HOME, Double.isNaN(h[0]) ? null : point(h[0], h[1]), "");
    }

    private void showGoal() {
        if (style == null) return;
        Route r = GaugeService.route;
        List<String> all = new ArrayList<>();
        if (r != null) all.add(point(r.lat[r.lat.length - 1], r.lon[r.lon.length - 1])); else if (chosen != null) all.add(point(chosen.lat, chosen.lon));
        for (Places.Place p : GaugeService.stops) all.add(point(p.lat, p.lon));
        StringBuilder s = new StringBuilder();
        for (String p : all) s.append(s.length() == 0 ? "" : ",").append("{\"type\":\"Feature\",\"properties\":{},\"geometry\":").append(p).append('}');
        putAll(MapStyle.GOAL, s);
    }

    /** The part of the route that is left. */
    private String marked = ""; // the squares whose markers are on the map

    /** The markers of the wide view: the squares of zoom 12 on the screen. Closer, the map files have them. */
    private void showMarks() {
        double z = map.getCameraPosition().zoom;
        if (places == null || z < MapStyle.WIDE || z >= 14) return;
        LatLngBounds b = map.getProjection().getVisibleRegion().latLngBounds;
        int west = square(b.getLonWest(), 12), east = square(b.getLonEast(), 12), north = row(b.getLatNorth(), 12), south = row(b.getLatSouth(), 12);
        String now = west + " " + north + " " + east + " " + south;
        if (now.equals(marked) || (east - west + 1) * (south - north + 1) > 60) return;
        marked = now;
        finder.execute(() -> {
            String all = places.marks(west, north, east, south);
            handler.post(() -> {
                GeoJsonSource s = now.equals(marked) && style != null ? style.getSourceAs(MapStyle.MARKS) : null;
                if (s != null) s.setGeoJson(all);
            });
        });
    }

    private static int square(double lon, int zoom) { return (int) Math.floor((lon + 180) / 360 * (1 << zoom)); }

    private static int row(double lat, int zoom) {
        double s = Math.toRadians(lat);
        return (int) Math.floor((1 - Math.log(Math.tan(s) + 1 / Math.cos(s)) / Math.PI) / 2 * (1 << zoom));
    }

    private void putAll(String source, CharSequence features) {
        GeoJsonSource s = style.getSourceAs(source);
        if (s != null) s.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[" + features + "]}");
    }

    /** The place on a route that is the farthest from the others, for its time */
    private static double[] own(Route r, List<Route> all) {
        double[] best = r.at(r.length() / 2);
        double most = 0;
        for (int i = 1; i < 40; i++) {
            double[] p = r.at(r.length() * i / 40);
            double near = 1e9;
            for (Route o : all) for (int k = 0; o != r && k <= 200; k++) { double[] q = o.at(o.length() * k / 200); near = Math.min(near, Route.meters(p[0], p[1], q[0], q[1])); }
            if (near < 1e9 && near > most) { most = near; best = p; }
        }
        return best;
    }

    /** For words on this color */
    private static int on(int back) { return Color.luminance(back) > 0.3 ? 0xFF000000 : 0xFFFFFFFF; }

    /** A sign with a point below */
    private Bitmap timeMark(String text, int back) {
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setTextSize(dp(15));
        q.setTypeface(Typeface.DEFAULT_BOLD);
        float w = q.measureText(text) + dp(20), h = dp(30), tip = dp(7), rim = dp(2);
        Bitmap b = Bitmap.createBitmap((int) (w + 2 * rim), (int) (h + tip + 2 * rim), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Path box = new Path(), end = new Path();
        box.addRoundRect(rim, rim, rim + w, rim + h, dp(10), dp(10), Path.Direction.CW);
        end.moveTo(b.getWidth() / 2f - tip, rim + h - 1);
        end.lineTo(b.getWidth() / 2f, rim + h + tip);
        end.lineTo(b.getWidth() / 2f + tip, rim + h - 1);
        end.close();
        box.op(end, Path.Op.UNION);
        q.setColor(back);
        c.drawPath(box, q);
        q.setStyle(Paint.Style.STROKE);
        q.setStrokeWidth(rim);
        q.setColor(theme.color(theme.halo()));
        c.drawPath(box, q);
        q.setStyle(Paint.Style.FILL);
        q.setColor(on(back));
        c.drawText(text, rim + dp(10), rim + h / 2 - (q.ascent() + q.descent()) / 2, q);
        return b;
    }

    /** The other routes, the time on each, and a button for each */
    private void showOptions() {
        List<Route> all = GaugeService.options;
        Route now = GaugeService.route;
        if (overview && !GaugeService.preview) { overview = false; setFollow(true); }
        if (all == offered && now == drawn) return;
        boolean fresh = all != offered && offered != null;
        offered = all;
        choice.removeAllViews();
        StringBuilder lines = new StringBuilder(), times = new StringBuilder();
        boolean miles = GaugeService.miles(this);
        double west = 180, east = -180, south = 90, north = -90;
        int other = 0;
        for (Route r : all) {
            String color = r == now ? theme.route : theme.others[other++ % theme.others.length]; // of its line, its time and its button
            for (int i = 0; i < r.lat.length; i++) { west = Math.min(west, r.lon[i]); east = Math.max(east, r.lon[i]); south = Math.min(south, r.lat[i]); north = Math.max(north, r.lat[i]); }
            long min = Math.max(1, Math.round(r.seconds() / 60));
            String via = r.via();
            Button b = chip((min >= 60 ? min / 60 + " h " + min % 60 : "" + min) + " min  \u00b7  " + Route.distance(r.length(), miles) + (r.tolls ? "  \u00b7  Tolls" : "") + (via.isEmpty() ? "" : "\nvia " + via),
                    v -> { if (GaugeService.running != null) GaugeService.running.take(r); });
            b.setMaxLines(2);
            GradientDrawable box = shape(r == now ? ROUTE : CHIP, 18);
            box.setStroke(dp(3), theme.color(color));
            b.setBackground(box);
            b.setTextColor(r == now ? on(ROUTE) : INK);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(52));
            p.setMargins(0, dp(8), dp(8), 0);
            choice.addView(b, p);
            int number = all.indexOf(r);
            style.addImage("time" + number, timeMark(min >= 60 ? min / 60 + " h " + min % 60 + " min" : min + " min", theme.color(color)));
            double[] at = own(r, all);
            times.append(times.length() == 0 ? "" : ",").append("{\"type\":\"Feature\",\"properties\":{\"route\":").append(number).append(",\"image\":\"time").append(number)
                    .append("\"},\"geometry\":").append(point(at[0], at[1])).append('}');
            if (r == now) continue;
            lines.append(lines.length() == 0 ? "" : ",").append("{\"type\":\"Feature\",\"properties\":{\"route\":").append(number).append(",\"color\":\"").append(color).append("\"},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[");
            double[][] c = r.drawn();
            for (int i = 0; i < c[0].length; i++) lines.append(i == 0 ? "[" : ",[").append(c[1][i]).append(',').append(c[0][i]).append(']');
            lines.append("]}}");
        }
        putAll(MapStyle.OTHERS, lines);
        putAll(MapStyle.TIMES, times);
        if (!fresh || all.isEmpty() || !GaugeService.preview) return;
        setFollow(false);
        overview = true;
        map.animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(north, east, south, west), wide() ? leftInset + dp(panelWidth() + 40) : dp(40), wide() ? dp(40) : dp(130), wide() ? dp(90) : dp(40), wide() ? dp(40) : dp(330)), 700);
    }

    private static final double NEAR_M = 1500;
    private long routeAt;
    private double cut; // the route is in two pieces: only the short one near the car changes often

    private void showRoute() {
        Route r = GaugeService.route;
        if (r != drawn) { drawn = r; drawnDone = -1; cut = -1; showGoal(); }
        else if (r == null) return;
        if (r == null) { put(MapStyle.ROUTE, null, ""); put(MapStyle.AFTER, null, ""); put(MapStyle.DRIVEN, null, ""); return; }
        // Where the car is on the screen now: the driven part goes at once
        Motion.Fix f = GaugeService.fix;
        double done = r.done;
        boolean on = f != null && f.route == r;
        if (on) done = Math.min(r.length(), Math.max(0, f.done + f.speed * f.pace * Math.min(2, (SystemClock.elapsedRealtime() - f.at) / 1000.0)));
        if (Math.abs(done - drawnDone) < 1) return;
        drawnDone = done;
        if (done > cut - 300 && cut < r.length() || done < cut - 3 * NEAR_M) {
            cut = Math.min(r.length(), done + NEAR_M);
            put(MapStyle.DRIVEN, line(r, r.drawnAt(0), 0, cut), ""); // up to the car it shows, the rest is under the route
            put(MapStyle.AFTER, cut < r.length() ? line(r, r.drawnAt(cut), cut, r.length()) : null, "");
        }
        double[] from = r.drawnAt(done);
        if (on && !GaugeService.preview && Route.meters(car.lat, car.lon, from[0], from[1]) < 60) { from[0] = car.lat; from[1] = car.lon; }
        put(MapStyle.ROUTE, line(r, from, done, cut), "");
    }

    /** A piece of the route, null if it is too short */
    private static String line(Route r, double[] from, double start, double end) {
        StringBuilder s = new StringBuilder("{\"type\":\"LineString\",\"coordinates\":[[").append(from[1]).append(',').append(from[0]).append(']');
        double[] lat = r.drawn()[0], lon = r.drawn()[1], along = r.drawn()[2];
        int first = java.util.Arrays.binarySearch(along, start), n = 0;
        for (int i = first < 0 ? -first - 1 : first + 1; i < lat.length && along[i] < end; i++, n++) s.append(",[").append(lon[i]).append(',').append(lat[i]).append(']');
        if (end - start < 0.5 && n == 0) return null;
        double[] to = r.drawnAt(end);
        return s.append(",[").append(to[1]).append(',').append(to[0]).append("]]}").toString();
    }

    private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
        @Override public void doFrame(long nanos) {
            if (!showing) return;
            long now = SystemClock.elapsedRealtime();
            // While the picture stands, for example at a red light, ten looks a second are enough
            Choreographer.getInstance().postFrameCallbackDelayed(this, now - drawnAt > 1000 && !leaving ? 100 : 0);
            if (quick && (saving || now - touchedAt > 3000)) quick(false);
            if (leaving) leave();
            // 60 a second also on a screen with 120: that halves the work. 30 while the phone saves its battery.
            // All of them after a touch while the map follows. On a free map only the car moves here
            if (nanos - lastFrame < (saving ? 30_000_000 : quick && follow ? 0 : 14_000_000)) return;
            double dt = Math.min(0.25, (nanos - lastFrame) / 1e9);
            lastFrame = nanos;
            Motion.Fix f = GaugeService.fix;
            if (f != null && map != null && style != null) {
                car.step(f, now, dt);
                if (follow) zoom += (GaugeService.usualZoom(f.speed) + closer - zoom) * (1 - Math.exp(-dt / (now - zoomedAt < 1500 ? 0.15 : 1.5)));
                if (turned || moved() > 0.4) {
                    turned = false;
                    drawnAt = now;
                    shownLat = car.lat; shownLon = car.lon; shownBearing = car.bearing; shownZoom = zoom;
                    if (drawn != null && now - routeAt > 200) { routeAt = now; showRoute(); }
                    double[] room = room();
                    if (follow) {
                        // Only when it can be seen: each change draws the panels again
                        float at = (float) (page.getHeight() + room[1]) / 2 - carView.getHeight() / 2f, side = (float) room[0] / 2, way = northUp ? (float) car.bearing : 0;
                        if (carView.getTranslationY() != at) carView.setTranslationY(at);
                        if (carView.getTranslationX() != side) carView.setTranslationX(side);
                        if (Math.abs(carView.getRotation() - way) > 0.5) carView.setRotation(way);
                        if (!onScreen) put(MapStyle.CAR, null, "");
                    } else put(MapStyle.CAR, point(car.lat, car.lon), String.format(Locale.US, "\"bearing\":%.2f", car.bearing));
                    if (onScreen != follow) {
                        onScreen = follow;
                        leaving = !follow;
                        placed = -1;
                        if (follow) carView.setVisibility(View.VISIBLE);
                    }
                    if (follow) map.moveCamera(CameraUpdateFactory.newCameraPosition(new CameraPosition.Builder().target(new LatLng(car.lat, car.lon))
                            .bearing(northUp ? 0 : car.bearing).tilt(0).zoom(zoom).padding(room).build())); // the car is low on the screen
                }
            }
            if (now - lastUpdate > 250) { lastUpdate = now; saveBattery(); refresh(); }
        }
    };

    private boolean leaving;
    private long pictures, placed; // of the map; the one with its own arrow, -1: not yet

    /** The map does not follow any more and needs a moment to draw its own arrow. Until then the view goes along with the map. */
    private void leave() {
        PointF p = map.getProjection().toScreenLocation(new LatLng(car.lat, car.lon));
        boolean away = !new RectF(0, 0, page.getWidth(), page.getHeight()).contains(p.x, p.y);
        if (placed < 0 && !map.queryRenderedFeatures(p, MapStyle.CAR).isEmpty()) placed = pictures;
        if (placed >= 0) map.triggerRepaint();
        if (away || placed >= 0 && pictures - placed >= 3) { // the map has its arrow some pictures before the screen shows it
            leaving = false;
            carView.setVisibility(View.GONE);
            return;
        }
        carView.setTranslationX(p.x - page.getWidth() / 2f);
        carView.setTranslationY(p.y - carView.getHeight() / 2f);
        carView.setRotation((float) (car.bearing - map.getCameraPosition().bearing));
    }

    private float closer;    // see GaugeService.closer()
    private long followedAt; // before the last gesture
    private boolean pinched, onScreen; // onScreen: the arrow is a view, not a part of the map
    private android.widget.ImageView carView;
    private long scaledAt, zoomedAt;
    private double shownLat, shownLon, shownBearing, shownZoom; // in the last picture

    private static double speedZoom() { Motion.Fix f = GaugeService.fix; return GaugeService.usualZoom(f == null ? 0 : f.speed); }

    private void setCloser(double by) {
        closer = (float) Math.max(-2, Math.min(2, by));
        settings().edit().putFloat("closer", closer).apply();
        if (GaugeService.running != null) GaugeService.running.sendZoom();
    }

    /** Back to the car, and along with it */
    private void center() {
        overview = false;
        if (GaugeService.running == null || GaugeService.demo != null && GaugeService.route == null) start(null); // the real position, not the demo
        setFollow(true);
        zoom = speedZoom() + closer;
    }

    /** The buttons + and - */
    private void zoomBy(double step) {
        if (map == null) return;
        if (!follow) { map.animateCamera(CameraUpdateFactory.zoomBy(step), 250); return; }
        zoomedAt = SystemClock.elapsedRealtime();
        setCloser(closer + step);
    }

    private Button zoomButton(String text, String name, double step) {
        Button b = plain(text, v -> zoomBy(step));
        b.setTextSize(24);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(shape(PANEL, 24));
        b.setContentDescription(name);
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(dp(48), dp(48));
        at.bottomMargin = dp(8);
        b.setLayoutParams(at);
        return b;
    }

    /** How far the picture has moved at its rim since the last one, in pixels. Under half a pixel nobody sees it, and each picture costs battery. */
    private double moved() {
        double pixel = GaugeService.metersPerDp(car.lat, zoom) / getResources().getDisplayMetrics().density, far = Math.max(page.getHeight(), page.getWidth()) * 0.7;
        double turn = Math.abs((car.bearing - shownBearing + 540) % 360 - 180);
        return Route.meters(car.lat, car.lon, shownLat, shownLon) / pixel + Math.toRadians(turn) * far * (follow && northUp ? 0.05 : 1) + Math.abs(zoom - shownZoom) * 0.7 * far;
    }
    private boolean turned; // draw again although the car stands
    private long drawnAt;   // the last picture; ms, elapsedRealtime
    private boolean saving, staysOn; // the phone saves its battery; the screen does not go off by itself

    /** The screen stays on for a drive, a route and the gauge, and 3 minutes longer. After that the time of the phone counts. */
    private void saveBattery() {
        saving = getSystemService(PowerManager.class).isPowerSaveMode();
        boolean stay = SystemClock.elapsedRealtime() - GaugeService.usedAt < 180000;
        if (stay == staysOn) return;
        staysOn = stay;
        if (stay) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** Colored: north is up. Else the way of the car is. */
    private void showNorth() {
        turned = true;
        north.setBackground(shape(northUp ? ACCENT : PANEL, 24));
        north.setTextColor(northUp ? theme.onAccent : INK);
        north.setContentDescription(northUp ? "North is up" : "The way ahead is up");
    }

    private void setFollow(boolean yes) {
        turned = true;
        follow = yes;
        here.setImageDrawable(target(yes ? ROUTE : INK));
        if (yes && map != null) zoom = Math.max(12.8, map.getCameraPosition().zoom);
    }

    // The panels

    private void buildPanels() {
        // Search
        LinearLayout top = column();
        LinearLayout bar = row();
        search = new EditText(this);
        search.setHint("Where to?");
        search.setContentDescription("Search for a place or an address");
        search.setHintTextColor(SOFT & 0xFFFFFF | 0xA0000000); // fainter than typed text
        search.setTextColor(INK);
        search.setTextSize(17);
        search.setSingleLine();
        search.setBackground(null);
        search.setPadding(dp(18), dp(12), dp(8), dp(12));
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI | android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN);
        bar.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(closeSearch = round("\u2715", v -> { search.setText(""); hideKeyboard(); seekHome(false); adding = false; refresh(); }), new LinearLayout.LayoutParams(dp(44), dp(48)));
        closeSearch.setVisibility(View.GONE);
        bar.addView(round("\u2630", v -> { hideKeyboard(); if (opened()) closeMenu(); else openMenu(); }), new LinearLayout.LayoutParams(dp(48), dp(48)));
        bar.setBackground(shape(PANEL, 26));
        top.addView(bar);
        LinearLayout quick = row();
        homeButton = chip("Home", v -> { double[] h = GaugeService.home(this); choose(new Places.Place("Home", "", h[0], h[1])); });
        quick.addView(homeButton);
        carButton = chip("My car", v -> {
            double[] p = GaugeService.parked(this);
            if (p != null) choose(new Places.Place("My car", "Parked " + android.text.format.DateUtils.getRelativeTimeSpanString((long) p[2]), p[0], p[1]));
        });
        quick.addView(carButton);
        for (String[] q : new String[][]{{"Banks", "bank"}, {"Gas", "gas station"}, {"Food", "restaurant"}, {"Stores", "supermarket"}})
            quick.addView(chip(q[0], v -> { search.setText(q[1]); hideKeyboard(); }));
        HorizontalScrollView slide = quickRow = new HorizontalScrollView(this);
        slide.setHorizontalScrollBarEnabled(false);
        slide.addView(quick);
        top.addView(slide);
        results = column();
        resultsScroll = new ScrollView(this) {
            @Override protected void onMeasure(int w, int h) {
                int free = page.getHeight() - searchBar.getTop() - getTop() - keyboard - dp(8); // above the keyboard
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(Math.max(dp(90), Math.min(dp(330), free)), View.MeasureSpec.AT_MOST));
            }
            /** A finger that moves the list closes the keyboard, for more room. The list stays */
            @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
                boolean moves = super.onInterceptTouchEvent(e);
                if (moves) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(), 0);
                return moves;
            }
        };
        resultsScroll.addView(results);
        resultsScroll.setBackground(shape(PANEL, 22));
        resultsScroll.setVisibility(View.GONE);
        top.addView(resultsScroll);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                String link = c > 8 ? linkIn(s.toString()) : null; // pasted
                if (link != null) handler.post(() -> { hideKeyboard(); search.setText(""); openGoogle(link); });
            }
            @Override public void afterTextChanged(Editable e) { find(e.toString()); showClose(); }
        });
        search.setOnFocusChangeListener((v, on) -> { if (on) closeMenu(); if (search.length() == 0) find(""); refresh(); }); // the menu would cover what it finds
        add(top, Gravity.TOP, 12, 8, 12, 0);
        searchBar = top;

        // The next turn
        turnBar = column();
        turnBar.setPadding(dp(16), dp(14), dp(16), dp(14));
        turnBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{theme.from, theme.to}));
        ((GradientDrawable) turnBar.getBackground()).setCornerRadius(dp(24));
        LinearLayout now = row();
        now.setGravity(Gravity.CENTER_VERTICAL);
        arrow = new TurnView(this);
        now.addView(arrow, new LinearLayout.LayoutParams(dp(64), dp(64)));
        LinearLayout words = column();
        words.setPadding(dp(14), 0, 0, 0);
        LinearLayout far = row();
        far.setGravity(Gravity.CENTER_VERTICAL);
        distance = text(far, 32, ON);
        distance.setTypeface(Typeface.DEFAULT_BOLD);
        exit = text(far, 18, 0xFF000000);
        exit.setTypeface(Typeface.DEFAULT_BOLD);
        exit.setPadding(dp(10), dp(4), dp(10), dp(4));
        exit.setBackground(shape(0xFFFFC72C, 8));
        LinearLayout.LayoutParams tab = new LinearLayout.LayoutParams(-2, -2);
        tab.leftMargin = dp(14);
        exit.setLayoutParams(tab);
        words.addView(far);
        instruction = text(words, 18, ON);
        instruction.setMaxLines(3);
        now.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        turnBar.addView(now);
        lanes = new LaneView(this);
        turnBar.addView(lanes, new LinearLayout.LayoutParams(-1, dp(40)));
        then = text(turnBar, 15, ON);
        then.setSingleLine();
        then.setEllipsize(TextUtils.TruncateAt.END);
        turnBar.setVisibility(View.GONE);
        add(turnBar, Gravity.TOP, 12, 8, 12, 0);

        // At the bottom, one above the other
        LinearLayout bottom = column();
        LinearLayout corners = new LinearLayout(this);
        corners.setGravity(Gravity.BOTTOM);
        speed = new TextView(this);
        speed.setTextColor(0xFFFFFFFF); // on black. The limit is white, as on the road. The gauge has the same two signs in this order
        speed.setGravity(Gravity.CENTER);
        speed.setTextSize(24);
        speed.setTypeface(Typeface.DEFAULT_BOLD);
        speed.setBackground(sign(SPEED, 0xFF9AA3B5));
        fastShown = endShown = 0;
        signs = row();
        signs.setBaselineAligned(false); // two sizes of text, but one line of boxes
        marks = row();
        marks.setBaselineAligned(false);
        exact = text(marks, 13, INK);
        exact.setTypeface(Typeface.DEFAULT_BOLD);
        exact.setGravity(Gravity.CENTER);
        exact.setPadding(dp(10), 0, dp(10), 0);
        exact.setBackground(shape(PANEL, 13));
        marks.addView(signs);
        limitSign = new TextView(this);
        limitSign.setTextColor(0xFF000000);
        limitSign.setGravity(Gravity.CENTER);
        limitSign.setTextSize(24);
        limitSign.setTypeface(Typeface.DEFAULT_BOLD);
        limitSign.setContentDescription("Speed limit");
        limitSign.setBackground(sign(0xFFFFFFFF, 0xFF000000));
        FrameLayout middle = new FrameLayout(this);
        center = plain("Center", v -> center());
        center.setTextSize(17);
        center.setTypeface(Typeface.DEFAULT_BOLD);
        center.setTextColor(theme.onAccent);
        center.setBackground(shape(ACCENT, 24));
        center.setCompoundDrawablesRelativeWithIntrinsicBounds(target(theme.onAccent), null, null, null);
        center.setPadding(dp(8), 0, dp(16), 0);
        center.setVisibility(View.GONE);
        middle.addView(center, new FrameLayout.LayoutParams(-2, dp(48), Gravity.CENTER));
        corners.addView(middle, new LinearLayout.LayoutParams(0, dp(68), 1));
        buttons = column();
        buttons.setGravity(Gravity.CENTER_HORIZONTAL);
        buttons.addView(zoomButton("+", "Closer", 0.5));
        buttons.addView(zoomButton("\u2212", "Farther", -0.5));
        north = plain("N", v -> {
            northUp = !northUp;
            settings().edit().putBoolean("north", northUp).apply();
            showNorth();
            if (!follow && northUp && map != null) map.animateCamera(CameraUpdateFactory.bearingTo(0), 300);
        });
        north.setTextSize(20);
        north.setTypeface(Typeface.DEFAULT_BOLD);
        north.setPadding(0, 0, 0, 0);
        showNorth();
        LinearLayout.LayoutParams beside = new LinearLayout.LayoutParams(dp(48), dp(48));
        beside.bottomMargin = dp(8);
        buttons.addView(north, beside);
        here = new ImageButton(this);
        here.setBackground(shape(PANEL, 28));
        here.setContentDescription("My location");
        here.setImageDrawable(target(ROUTE));
        here.setOnClickListener(v -> center());
        buttons.addView(here, new LinearLayout.LayoutParams(dp(56), dp(56)));
        cornerRow = corners;
        bottom.addView(corners);
        bottomPanels = bottom;
        loadMap = main("Load the map from the internet", v -> { Internet.map = true; again(); });
        loadMap.setVisibility(View.GONE);
        LinearLayout.LayoutParams middleOf = new LinearLayout.LayoutParams(-1, dp(48));
        middleOf.topMargin = dp(8);
        bottom.addView(loadMap, middleOf);
        offerBox = column();
        offerBox.setPadding(dp(18), dp(12), dp(18), dp(12));
        offerBox.setBackground(shape(PANEL, 26));
        text(offerBox, 16, INK).setText("The roads on the phone do not reach this place. The route server of FOSSGIS can find the way. It learns the start and the goal.");
        LinearLayout answers = row();
        answers.setGravity(Gravity.CENTER_VERTICAL);
        answers.addView(main("Ask it for this trip", v -> { if (GaugeService.running != null) GaugeService.running.askServer(); }), new LinearLayout.LayoutParams(0, dp(48), 1));
        answers.addView(chip("No", v -> { if (GaugeService.running != null) GaugeService.running.noServer(); }));
        offerBox.addView(answers);
        offerBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams under = new LinearLayout.LayoutParams(-1, -2);
        under.topMargin = dp(8);
        bottom.addView(offerBox, under);
        note = new TextView(this);
        note.setTextColor(INK);
        note.setTextSize(16);
        note.setPadding(dp(18), dp(10), dp(18), dp(10));
        note.setBackground(shape(PANEL, 20));
        note.setVisibility(View.GONE);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = dp(8);
        bottom.addView(note, gap);
        add(bottom, Gravity.BOTTOM, 12, 0, 12, 26);

        // The rest of the trip
        tripBar = column();
        tripBar.setPadding(dp(18), dp(7), dp(14), dp(7));
        tripBar.setBackground(shape(PANEL, 26));
        trip = new TextView(this);
        trip.setTextColor(INK);
        trip.setTextSize(17);
        LinearLayout tripTop = row();
        tripTop.setGravity(Gravity.CENTER_VERTICAL);
        tripTop.addView(trip, new LinearLayout.LayoutParams(0, -2, 1));
        tripTop.addView(more = chip("\u22ef", v -> { moreShown = !moreShown; refresh(); }));
        more.setTextSize(20);
        more.setContentDescription("Other routes and options");
        tripTop.addView(end = chip("End", v -> { if (GaugeService.running != null) GaugeService.running.end(); }));
        tripBar.addView(tripTop);
        choice = row();
        choices = new HorizontalScrollView(this);
        choices.setHorizontalScrollBarEnabled(false);
        choices.addView(choice);
        tripBar.addView(choices);
        stopList = column();
        tripBar.addView(stopList);
        LinearLayout tripButtons = row();
        tripSlide = new HorizontalScrollView(this);
        tripSlide.setHorizontalScrollBarEnabled(false);
        tripSlide.addView(tripButtons);
        tripBar.addView(tripSlide);
        mute = chip("", v -> {
            GaugeService s = GaugeService.running;
            if (s == null) return;
            s.voice.mute = !s.voice.mute;
            if (s.voice.mute) s.voice.silence();
            settings().edit().putBoolean("mute", s.voice.mute).apply();
            refresh();
        });
        tripButtons.addView(chip("Add a stop", v -> {
            adding = true;
            refresh();
            search.setText("");
            search.requestFocus();
            getSystemService(InputMethodManager.class).showSoftInput(search, 0);
        }));
        tripButtons.addView(mute);
        avoidButtons(tripButtons);
        begin = main("Start", v -> { if (GaugeService.running != null) GaugeService.running.begin(); });
        begin.setTextSize(19);
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(-1, dp(54));
        wide.setMargins(0, dp(4), dp(4), dp(10));
        tripBar.addView(begin, wide);
        tripBar.setVisibility(View.GONE);
        bottom.addView(tripBar, new LinearLayout.LayoutParams(gap));

        // A place that was chosen
        card = column();
        card.setPadding(dp(18), dp(12), dp(18), dp(12));
        card.setBackground(shape(PANEL, 26));
        cardName = text(card, 21, INK);
        cardName.setTypeface(Typeface.DEFAULT_BOLD);
        cardDetail = text(card, 15, SOFT);
        LinearLayout act = row();
        act.addView(directions = main("Directions", v -> { if (chosen != null) go(chosen); }), new LinearLayout.LayoutParams(0, dp(48), 1));
        act.addView(asHome = main("Set as home", v -> { Places.Place p = chosen; choose(null); setHome(p); }), new LinearLayout.LayoutParams(0, dp(48), 1));
        act.addView(star = chip("", v -> { if (chosen != null) star(chosen); }));
        act.addView(chip("\u2715", v -> { choose(null); seekHome(false); }));
        asHome.setVisibility(View.GONE);
        act.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(act);
        showAvoid();
        card.setVisibility(View.GONE);
        bottom.addView(card, new LinearLayout.LayoutParams(gap));

        // The way in a file of another app
        trackCard = row();
        trackCard.setPadding(dp(18), dp(12), dp(18), dp(12));
        trackCard.setBackground(shape(PANEL, 26));
        trackCard.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout about = column();
        trackName = text(about, 21, INK);
        trackName.setTypeface(Typeface.DEFAULT_BOLD);
        trackDetail = text(about, 15, SOFT);
        trackCard.addView(about, new LinearLayout.LayoutParams(0, -2, 1));
        trackCard.addView(chip("\u2715", v -> { track = null; showTrack(false); }));
        trackCard.setVisibility(View.GONE);
        bottom.addView(trackCard, new LinearLayout.LayoutParams(gap));

        // The replay of a drive, with the controls of a video player
        replayBar = column();
        replayBar.setPadding(dp(18), dp(7), dp(14), dp(7));
        replayBar.setBackground(shape(PANEL, 26));
        LinearLayout above = row();
        above.setGravity(Gravity.CENTER_VERTICAL);
        replayTime = text(above, 15, INK);
        replayTime.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        above.addView(replayRuns = chip("Pause", v -> replay(p -> p.toggle(SystemClock.elapsedRealtime()))));
        above.addView(replayPace = chip("1x", v -> replay(p -> p.faster(SystemClock.elapsedRealtime()))));
        above.addView(chip("\u2715", v -> start(null)));
        replayBar.addView(above);
        replaySlide = new android.widget.SeekBar(this);
        replaySlide.setContentDescription("Place in the drive");
        replaySlide.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        replaySlide.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(SOFT));
        replaySlide.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        replaySlide.setPadding(dp(8), dp(8), dp(8), dp(10));
        replaySlide.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int to, boolean finger) { if (finger) replay(p -> p.seek(to, SystemClock.elapsedRealtime())); }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { setFollow(true); }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) {}
        });
        replayBar.addView(replaySlide, new LinearLayout.LayoutParams(-1, -2));
        replayBar.setVisibility(View.GONE);
        bottom.addView(replayBar, new LinearLayout.LayoutParams(gap));

        // Gauge and settings: groups of lines, in the order of the iPhone app
        menu = column();
        menu.setPadding(dp(14), dp(4), dp(14), dp(14));
        LinearLayout g = group("Gauge");
        link = line(g, "Connection", "", null);
        mapFrom = line(g, "Map", "", null);
        gaugeDemo = line(g, "Demo on the gauge", "", v -> { if (GaugeService.running != null) GaugeService.running.showOnGauge(!GaugeService.gaugeShows()); closeMenu(); });
        music = line(g, "Music and calls", PAGE, v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        pairing = line(g, "", PAGE, v -> { if (GaugeLink.known(this)) askUnpair(); else showGauges(); });
        watch = line(g, "Vela Nav on a CMF watch", SWITCH, v -> { settings().edit().putBoolean("watch", !WatchLink.on(this)).apply(); if (GaugeService.running != null) GaugeService.running.watchChanged(); refresh(); });
        battery = line(g, "Allow running while locked", PAGE, v -> askBattery());
        g = group("On the map and the gauge");
        themeName = line(g, "Theme", PAGE, v -> showThemes());
        carKind = line(g, "Your car", SWITCH, v -> {
            settings().edit().putBoolean("mustang", !mustang()).apply();
            if (GaugeService.running != null) GaugeService.running.sendCar();
            carView.setImageBitmap(carMark());
            if (style != null) style.addImage("driver", carMark());
            refresh();
        });
        units = line(g, "Units", SWITCH, v -> { settings().edit().putBoolean("miles", !GaugeService.miles(this)).apply(); if (GaugeService.running != null) GaugeService.running.sendUnits(); refresh(); });
        homeState = line(g, "My home", PAGE, v -> askHome());
        g = group("Maps and internet");
        maps = line(g, "Offline maps", PAGE, v -> { menuShown = true; showMaps(); });
        internet = line(g, "Internet and privacy", PAGE, v -> showInternet());
        line(g, "Open Google Maps links here", PAGE, v -> startActivity(new Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:" + getPackageName()))));
        g = group("Drives and GPS");
        line(g, "Drives", PAGE, v -> showDrives());
        line(g, "GPS", PAGE, v -> { openSheet("GPS"); sheet.addView(new GpsPage(this, theme)); });
        demo = line(g, "Demo drive", "", v -> { if (GaugeService.demo != null) start(null); else start(GaugeService.route != null ? GaugeService.ROUTE : DEMO_ROUTE); closeMenu(); setFollow(true); });
        g = group("App");
        set(line(g, "About the map", PAGE, v -> showAbout()).value, "\u00a9 OpenStreetMap");
        line(g, "Stop and close", "", v -> { stopService(new Intent(this, GaugeService.class)); finishAndRemoveTask(); });
        menuBox = new ScrollView(this);
        menuBox.addView(menu);
        menuBox.setBackground(shape(PANEL, 26));
        menuBox.setVisibility(View.GONE);
        add(menuBox, Gravity.TOP, 12, 68, 12, 12);
        sheet = column();
        sheet.setPadding(dp(18), dp(12), dp(18), dp(14));
        sheetBox = new ScrollView(this);
        sheetBox.addView(sheet);
        sheetBox.setBackground(shape(PANEL, 26));
        sheetBox.setVisibility(View.GONE);
        add(sheetBox, Gravity.TOP, 12, 68, 12, 12);
        arrange();
    }

    /** A line of the menu. The value is on the right */
    private record Line(View row, TextView name, TextView value) { }

    private LinearLayout group(String name) {
        TextView t = text(menu, 13, SOFT);
        t.setPadding(dp(14), dp(12), 0, dp(4));
        t.setText(name);
        LinearLayout g = column();
        g.setBackground(shape(CHIP, 16));
        g.setClipToOutline(true);
        GradientDrawable between = new GradientDrawable();
        between.setColor(PANEL);
        between.setSize(0, dp(1));
        g.setDividerDrawable(between);
        g.setDividerPadding(dp(14));
        g.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        menu.addView(g);
        return g;
    }

    private static final String PAGE = "\u203a", SWITCH = "\u21c4"; // what a tap does: it opens a page, or takes the other value

    /** l null: the line only tells something */
    private Line line(LinearLayout group, String name, String mark, View.OnClickListener l) {
        LinearLayout r = row();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(44));
        r.setPadding(dp(14), dp(4), dp(14), dp(4));
        final int half = Theme.between(SOFT, INK); // SOFT is made for the panel, and too pale on a line of a light theme
        TextView n = text(r, 16, INK), v = text(r, 15, half);
        n.setText(name);
        v.setGravity(Gravity.END);
        v.setPadding(dp(12), 0, 0, 0);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        if (!mark.isEmpty()) { TextView t = text(r, mark.equals(PAGE) ? 18 : 14, half); t.setText(mark); t.setPadding(dp(8), 0, 0, dp(2)); t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); }
        if (l != null) {
            TypedArray touch = obtainStyledAttributes(new int[]{android.R.attr.selectableItemBackground});
            r.setBackground(touch.getDrawable(0));
            touch.recycle();
            r.setOnClickListener(l);
        }
        group.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return new Line(r, n, v);
    }

    private boolean opened() { return menuBox.getVisibility() == View.VISIBLE || sheetBox.getVisibility() == View.VISIBLE; }
    private void openMenu() { show(sheetBox, false); show(menuBox, true); refresh(); }
    private void closeMenu() { show(menuBox, false); show(sheetBox, false); }

    private Runnable up = this::openMenu; // where "\u2039" on a page leads
    private boolean backs;
    private final android.window.OnBackInvokedCallback back = this::goBack;
    private void goBack() { if (sheetBox.getVisibility() == View.VISIBLE) up.run(); else closeMenu(); }

    /** Back closes the menu or its page first, and not the app */
    private void watchBack(boolean yes) {
        if (yes == backs) return;
        backs = yes;
        if (yes) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
        else getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
    }

    private void askHome() {
        if (Double.isNaN(GaugeService.home(this)[0])) { findHome(); return; }
        new android.app.AlertDialog.Builder(this).setTitle("My home").setMessage("The phone and the gauge show it.")
                .setNeutralButton("Forget it", (d, w) -> setHome(null)).setNegativeButton("Cancel", null).setPositiveButton("Change it", (d, w) -> findHome()).show();
    }

    private void findHome() {
        closeMenu();
        choose(null);
        seekHome(true);
        search.setText("");
        search.requestFocus();
        getSystemService(InputMethodManager.class).showSoftInput(search, 0);
    }

    private void showAbout() {
        openSheet("About the map");
        for (String t : new String[]{"Map data \u00a9 OpenStreetMap contributors, \u00a9 OpenMapTiles, Natural Earth. More places for the search: Overture Maps Foundation. Drawn with MapLibre.",
                "Your position goes to the gauge. What goes to the internet, and when, is on the page \"Internet and privacy\".", "Report a fault in the map: openstreetmap.org/fixthemap"}) text(sheet, 15, INK).setText(t);
    }

    private Button center, more;
    private int leftInset, keyboard;
    private Button directions, asHome, closeSearch;

    /** Only while there is something to clear or to close */
    private void showClose() { show(closeSearch, search.length() > 0 || search.hasFocus() || adding || asHome.getVisibility() == View.VISIBLE); }

    /** The next place is to be the home: asked for in the menu */
    private void seekHome(boolean yes) {
        search.setHint(yes ? "Where is your home?" : "Where to?");
        show(asHome, yes);
        show(directions, !yes);
    }

    private HorizontalScrollView quickRow;
    private boolean moreShown;
    private HorizontalScrollView choices, tripSlide;
    private LinearLayout buttons, signs, marks, cornerRow, bottomPanels; // marks: the signs and the accuracy

    private boolean wide() { return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE; }

    /** Of the screen, on the left, dp: the panels when the phone lies on its side. The map has the rest. */
    private int panelWidth() { return wide() ? Math.min(360, Math.round(getResources().getConfiguration().screenWidthDp * 0.42f)) : 0; }

    /** Upright the panels are above and below. On its side all of them are in a column on the left, and at the right edge are the speed and the limit above, and the round buttons below. */
    private void arrange() {
        final int width = wide() ? dp(panelWidth()) : -1;
        for (View v : new View[]{searchBar, turnBar, bottomPanels, menuBox, sheetBox}) {
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) v.getLayoutParams();
            p.width = width;
            p.gravity = p.gravity & Gravity.VERTICAL_GRAVITY_MASK | Gravity.LEFT;
            v.setLayoutParams(p);
        }
        if (buttons.getParent() != null) ((ViewGroup) buttons.getParent()).removeView(buttons);
        if (wide()) add(buttons, Gravity.BOTTOM | Gravity.RIGHT, 12, 12, 12, 16);
        else cornerRow.addView(buttons, new LinearLayout.LayoutParams(-2, -2));
        if (marks.getParent() != null) ((ViewGroup) marks.getParent()).removeView(marks);
        marks.setOrientation(wide() ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams above = new LinearLayout.LayoutParams(-2, dp(26));
        above.bottomMargin = dp(wide() ? 0 : 8);
        exact.setLayoutParams(above);
        signs.removeAllViews();
        for (View v : new View[]{speed, limitSign}) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(68), dp(68));
            if (wide()) p.leftMargin = dp(8); else p.rightMargin = dp(8);
            signs.addView(v, p);
        }
        if (wide()) add(marks, Gravity.TOP | Gravity.RIGHT, 12, 12, 12, 0);
        else cornerRow.addView(marks, 0, new LinearLayout.LayoutParams(-2, -2));
        ((int[]) bottomPanels.getTag())[3] = wide() ? 12 : 26;
        turnBar.setPadding(dp(16), dp(wide() ? 8 : 14), dp(16), dp(wide() ? 8 : 14));
        aside.remove(turnBar);
        distance.setTextSize(wide() ? 26 : 32);
        instruction.setTextSize(wide() ? 16 : 18);
        instruction.setMaxLines(wide() ? 2 : 3);
        arrow.setLayoutParams(new LinearLayout.LayoutParams(dp(wide() ? 48 : 64), dp(wide() ? 48 : 64)));
        turned = true;
        page.requestApplyInsets();
    }

    private List<Rect> holes = List.of(); // of the cameras in the screen, while the phone lies on its side
    private final Map<View, int[]> aside = new HashMap<>(); // what clearHoles() has added to the padding of a view, left and right

    /** A panel beside a camera hole keeps its place, and what is in it moves aside. All others use the screen up to the edge */
    private void clearHoles() {
        List<View> all = new ArrayList<>(List.of(turnBar, menuBox, sheetBox, buttons, marks));
        for (LinearLayout l : List.of(searchBar, bottomPanels)) for (int i = 0; i < l.getChildCount(); i++) all.add(l.getChildAt(i));
        for (View v : all) {
            if (!v.isShown() || v.getHeight() == 0) continue;
            int[] at = new int[2], from = new int[2], had = aside.getOrDefault(v, new int[2]);
            v.getLocationInWindow(at);
            page.getLocationInWindow(from);
            int x = at[0] - from[0], y = at[1] - from[1], gap = dp(6), left = 0, right = 0;
            int first = x + v.getPaddingLeft() - had[0], last = x + v.getWidth() - v.getPaddingRight() + had[1]; // of its contents, without a hole
            for (Rect h : holes) {
                if (h.bottom + gap < y || h.top - gap > y + v.getHeight()) continue;
                if (h.centerX() < page.getWidth() / 2) left = Math.max(left, h.right + gap - first);
                else right = Math.max(right, last - h.left + gap);
            }
            if (left == had[0] && right == had[1]) continue;
            v.setPadding(v.getPaddingLeft() - had[0] + left, v.getPaddingTop(), v.getPaddingRight() - had[1] + right, v.getPaddingBottom());
            aside.put(v, new int[]{left, right});
        }
    }

    /** How the map lies on the screen, in pixels: the car is in the middle of the part without panels, a little low, as on the gauge. N turns the map and does not move the car */
    private double[] room() { return new double[]{wide() ? leftInset + dp(panelWidth() + 12) : 0, page.getHeight() * (wide() ? 0.15 : 0.2), 0, 0}; }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        arrange();
    }

    private ScrollView menuBox, sheetBox;
    private LinearLayout sheet, searchBar;
    private TextView areaState;
    private boolean menuShown; // the page is opened from the menu: old news is dropped
    private Button areaButton;

    private void showGauges() {
        openSheet("Pair a gauge");
        text(sheet, 14, SOFT).setText("Turn the gauge on, tap it here, and then tap \"Pair\" on the gauge. If it has another phone, first open Settings, Phone on the gauge.");
        gaugesState = text(sheet, 16, INK);
        gauges = column();
        sheet.addView(gauges);
        gaugesShown = null;
        if (GaugeService.running == null) start(null);
        refresh();
    }

    /** Looks for gauges only while the page is open */
    private void refreshGauges() {
        final GaugeService s = GaugeService.running;
        final boolean open = gauges != null && sheetBox.getVisibility() == View.VISIBLE;
        if (s != null && (open || looks)) { s.look(open); looks = open; }
        if (!open) { gauges = null; return; }
        if (s != null && s.gaugeReady()) {
            sheetBox.setVisibility(View.GONE);
            Toast.makeText(this, "The gauge is connected", Toast.LENGTH_LONG).show();
            return;
        }
        final long now = SystemClock.elapsedRealtime();
        final List<GaugeLink.Near> all = new ArrayList<>(GaugeService.near);
        all.removeIf(g -> now - g.seen() > 10000);
        set(gaugesState, !all.isEmpty() || !GaugeService.linkState.equals("No gauge is paired") ? GaugeService.linkState : "Looking for gauges");
        if (all.equals(gaugesShown)) return;
        gaugesShown = all;
        gauges.removeAllViews();
        for (GaugeLink.Near g : all)
            gauges.addView(main(g.name() + (g.rssi() > -60 ? ", very near" : g.rssi() > -80 ? ", near" : ", farther away"), v -> { if (GaugeService.running != null) GaugeService.running.pair(g.address()); }), buttonSize());
    }

    private void askUnpair() {
        final boolean there = GaugeService.running != null && GaugeService.running.gaugeReady();
        new android.app.AlertDialog.Builder(this).setTitle("Unpair the gauge?")
                .setMessage(there ? "The gauge forgets this phone too." : "The gauge is not connected and does not hear of it. To remove this phone there too, open Settings, Phone on the gauge.")
                .setNegativeButton("Cancel", null).setPositiveButton("Unpair", (d, w) -> {
                    if (GaugeService.running != null) GaugeService.running.unpair();
                    else GaugeService.settings(this).edit().putString("gauge", "").putBoolean("gaugePaired", false).apply();
                    refresh();
                }).show();
    }

    private void openSheet(String title) {
        areaState = null;
        gauges = null;
        up = this::openMenu;
        menuBox.setVisibility(View.GONE);
        sheet.removeAllViews();
        LinearLayout head = row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        Button out = round("\u2039", v -> up.run());
        out.setTextSize(28);
        out.setContentDescription("Back");
        head.addView(out, new LinearLayout.LayoutParams(dp(44), dp(44)));
        text(head, 20, INK).setText(title);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        place.leftMargin = -dp(14); // the arrow is at the edge of the text below
        sheet.addView(head, place);
        sheetBox.scrollTo(0, 0);
        sheetBox.setVisibility(View.VISIBLE);
    }

    private boolean mustang() { return GaugeService.mustang(this); }

    private void showThemes() {
        openSheet("Theme");
        boolean auto = settings().getBoolean("autoTheme", false);
        sheet.addView(main(auto ? "Light by day, dark by night: on" : "Light by day, dark by night: off", v -> {
            settings().edit().putBoolean("autoTheme", !auto).apply();
            if (GaugeService.running != null) GaugeService.running.themeChanged();
            again();
        }), buttonSize());
        for (Theme t : Theme.ALL) {
            Button b = plain(t.name.equals(theme.name) ? t.name + "  \u2713" : t.name, v -> { settings().edit().putString("theme", t.name).putBoolean("autoTheme", false).apply(); if (GaugeService.running != null) GaugeService.running.themeChanged(); again(); });
            b.setTextSize(16);
            b.setTextColor(t.color(t.place));
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{t.color(t.ground), t.color(t.ground), t.color(t.water), t.color(t.roads[4]), t.color(t.roads[6])});
            g.setCornerRadius(dp(24));
            g.setStroke(dp(2), t.name.equals(theme.name) ? ACCENT : CHIP);
            b.setBackground(g);
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setPadding(dp(20), 0, 0, 0);
            sheet.addView(b, buttonSize());
        }
    }

    private void showDrives() {
        openSheet("Drives");
        boolean records = settings().getBoolean("drives", true);
        sheet.addView(main(records ? "Record the drives: on" : "Record the drives: off", v -> { settings().edit().putBoolean("drives", !records).apply(); showDrives(); }), buttonSize());
        TextView wait = text(sheet, 14, SOFT);
        wait.setText("Reading the drives");
        final boolean miles = GaugeService.miles(this);
        new Thread(() -> {
            List<File> all = Drives.all(Drives.folder(this));
            for (File f : all) {
                Drives.Summary s;
                try { s = Drives.read(f); } catch (IOException e) { android.util.Log.w("RoundGauge", "drive", e); continue; }
                if (s.points.size() < 2) continue;
                String when = f.getName().substring(0, 10) + "  " + f.getName().substring(11, 16).replace('-', ':');
                String what = Route.distance(s.meters, miles) + "  \u00b7  " + Math.max(1, Math.round(s.seconds / 60)) + " min  \u00b7  top " + Math.round(s.topSpeed * (miles ? 2.23694 : 3.6)) + (miles ? " mph" : " km/h")
                        + (s.topRpm > 0 ? "  \u00b7  " + Math.round(s.topRpm) + " rpm" : "");
                handler.post(() -> {
                    if (isDestroyed() || wait.getParent() == null) return; // another page is open
                    LinearLayout line = row();
                    line.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout words = column();
                    text(words, 16, INK).setText(when);
                    text(words, 13, SOFT).setText(what);
                    line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
                    line.addView(chip("GPX", v -> {
                        export = f;
                        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/gpx+xml").putExtra(Intent.EXTRA_TITLE, f.getName().replace(".csv", ".gpx")), EXPORT);
                    }));
                    line.addView(chip("Replay", v -> { start(GaugeService.REPLAY + f.getName()); sheetBox.setVisibility(View.GONE); setFollow(true); }));
                    line.addView(chip("Delete", v -> new android.app.AlertDialog.Builder(this).setMessage("Delete the drive of " + when + "?")
                            .setNegativeButton("Keep", null).setPositiveButton("Delete", (d, w) -> { f.delete(); sheet.removeView(line); }).show()));
                    sheet.addView(line);
                });
            }
            handler.post(() -> {
                if (isDestroyed() || wait.getParent() == null) return;
                wait.setText(all.isEmpty() ? records ? "The phone records each drive from now on. The files stay on the phone." : "No drives" : "The files stay on the phone. The newest 200 are kept.");
                if (!all.isEmpty()) sheet.addView(main("Delete all drives", v -> new android.app.AlertDialog.Builder(this).setMessage("Delete all " + all.size() + " drives from the phone?")
                        .setNegativeButton("Keep", null).setPositiveButton("Delete", (d, w) -> { for (File f : all) f.delete(); showDrives(); }).show()), buttonSize());
            });
        }, "drives").start();
    }

    private Button loadMap, star;
    private LinearLayout offerBox, stopList;
    private boolean adding; // the next place is a stop on the way
    private List<Places.Place> stopsShown = List.of();
    private File export;

    private void showStops() {
        stopList.removeAllViews();
        List<Places.Place> all = stopsShown = GaugeService.stops;
        for (Places.Place p : all) {
            LinearLayout line = row();
            line.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = text(line, 16, INK);
            t.setText(p.name);
            t.setSingleLine();
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            if (p != all.get(0)) { Button up = chip("\u2191", v -> { if (GaugeService.running != null) GaugeService.running.raiseStop(p); }); up.setContentDescription("Sooner"); line.addView(up); }
            Button no = chip("\u2715", v -> { if (GaugeService.running != null) GaugeService.running.removeStop(p); });
            no.setContentDescription("Remove the stop " + p.name);
            line.addView(no);
            stopList.addView(line);
        }
    }

    private boolean offline() {
        if (!Internet.rule(this).equals(Internet.NEVER)) return false;
        Toast.makeText(this, "The internet is off: see Internet and privacy in the menu", Toast.LENGTH_LONG).show();
        return true;
    }

    private void showInternet() {
        openSheet("Internet and privacy");
        String rule = Internet.rule(this);
        LinearLayout three = row();
        for (String[] r : new String[][]{{"Never", Internet.NEVER}, {"Ask me", Internet.ASK}, {"Allowed", Internet.ALWAYS}}) {
            Button b = chip(r[0], v -> {
                Internet.setRule(this, r[1]);
                Internet.map = false;
                if (r[1].equals(Internet.NEVER)) Area.stop = true;
                if (styleOnline != Internet.allowsMap(this)) again();
                showInternet();
            });
            boolean on = r[1].equals(rule);
            b.setBackground(shape(on ? ACCENT : CHIP, 18));
            b.setTextColor(on ? theme.onAccent : INK);
            b.setContentDescription(r[0] + (on ? ": on" : ": off"));
            ((LinearLayout.LayoutParams) b.getLayoutParams()).width = 0;
            ((LinearLayout.LayoutParams) b.getLayoutParams()).weight = 1;
            three.addView(b);
        }
        sheet.addView(three);
        text(sheet, 14, SOFT).setText(rule.equals(Internet.NEVER) ? "The app sends nothing to the internet. The gauge is on Bluetooth."
                : rule.equals(Internet.ASK) ? "The app sends something only after a tap: to load the map, to ask the route server, to search, to open a short link, or to download."
                : "Missing maps and routes come from the internet without a question. A search goes there only after a tap.");
        List<Internet.Sent> all = Internet.sent(this);
        TextView head = text(sheet, 18, INK);
        head.setPadding(0, dp(12), 0, dp(2));
        head.setText("What was sent");
        text(sheet, 13, SOFT).setText(all.isEmpty() ? "Nothing was sent." : Internet.requests(this) + " questions. The list stays on the phone. The servers also see the address of your internet connection.");
        if (!all.isEmpty()) sheet.addView(main("Delete the list", v -> { Internet.forget(this); showInternet(); }), buttonSize());
        for (Internet.Sent s : all.subList(0, Math.min(100, all.size()))) {
            text(sheet, 15, INK).setText(s.why + (s.times > 1 ? "  \u00b7  " + s.times + " times" : ""));
            TextView t = text(sheet, 12, SOFT);
            t.setText(android.text.format.DateUtils.formatDateTime(this, s.at, android.text.format.DateUtils.FORMAT_SHOW_DATE | android.text.format.DateUtils.FORMAT_SHOW_TIME | android.text.format.DateUtils.FORMAT_ABBREV_ALL) + "  \u00b7  " + s.to + "\n" + s.what);
            t.setTextIsSelectable(true);
        }
    }

    private void showStates() {
        openSheet("Download a state");
        up = this::showMaps;
        text(sheet, 13, SOFT).setText("The phone converts the file, and needs twice its size for the moment. Keep the app open. Source: download.geofabrik.de");
        for (Area.State s : Area.STATES) {
            Button b = plain(s.name + "  \u00b7  " + s.megabytes + " MB", v -> {
                if (Area.busy || offline()) return;
                Area.download(getApplicationContext(), s);
                showMaps();
            });
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setTextSize(16);
            b.setBackground(null);
            sheet.addView(b, new LinearLayout.LayoutParams(-1, dp(46)));
        }
    }

    private void askAddress() {
        if (Area.busy || offline()) return;
        EditText address = new EditText(this);
        address.setHint("https://");
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        new android.app.AlertDialog.Builder(this).setTitle("Address of a map file").setView(inset(address)).setNegativeButton("Cancel", null).setPositiveButton("Download", (d, w) -> {
            Area.State s = Area.at(address.getText().toString());
            if (s == null) { Toast.makeText(this, "This is no https address of a file .mbtiles, .pmtiles, .db or .tar", Toast.LENGTH_LONG).show(); return; }
            Area.download(getApplicationContext(), s);
            showMaps();
        }).show();
    }

    private void showMaps() {
        openSheet("Offline maps");
        if (!Area.busy && menuShown) Area.state = "";
        menuShown = false;
        for (MapFiles.Pack p : files.packs) {
            LinearLayout line = row();
            line.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout words = column();
            text(words, 16, INK).setText(p.name());
            text(words, 13, SOFT).setText(String.format(Locale.US, "%,d MB  \u00b7  %s", Math.max(1, p.bytes / 1_000_000), p.routes != null ? "with navigation" : "map and search"));
            line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            if (p.own) line.addView(chip("Delete", v -> new android.app.AlertDialog.Builder(this).setMessage("Delete the map \"" + p.name() + "\" from the phone?")
                    .setNegativeButton("Keep", null).setPositiveButton("Delete", (d, w) -> { Area.state = ""; MapFiles.delete(p.folder); MapFiles.version++; }).show()));
            sheet.addView(line);
        }
        areaState = text(sheet, 14, SOFT);
        areaButton = main("", v -> {
            if (Area.busy) { Area.stop = true; return; }
            if (offline()) return;
            LatLngBounds b = map.getProjection().getVisibleRegion().latLngBounds;
            Area.download(getApplicationContext(), b.getLatSouth(), b.getLonWest(), b.getLatNorth(), b.getLonEast());
        });
        sheet.addView(areaButton, buttonSize());
        text(sheet, 13, SOFT).setText("Move the map to the area first. It comes from OpenFreeMap: the map and the search. Routes there need the internet. Save a larger region in several parts, or take a state.");
        sheet.addView(main("Download a state", v -> showStates()), buttonSize());
        text(sheet, 13, SOFT).setText("From Geofabrik: the map and the search for places and streets. House numbers, heights of buildings and the roads for routes are missing.");
        sheet.addView(main("Download from an address", v -> askAddress()), buttonSize());
        text(sheet, 13, SOFT).setText("A file .mbtiles, .pmtiles, .db or .tar at any https address, for example of another source or of your own computer.");
        sheet.addView(main("Add map files", v -> {
            if (Area.busy) return;
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK);
        }), buttonSize());
        text(sheet, 13, SOFT).setText("A file .mbtiles, or files of tools/make_map.sh, made on a computer: choose the .pmtiles, places.db and routes.tar of one folder together. They have the roads for routes without the internet.");
        showArea();
    }

    private void showArea() {
        if (areaState == null || map == null) return;
        LatLngBounds b = map.getProjection().getVisibleRegion().latLngBounds;
        int n = Area.count(b.getLatSouth(), b.getLonWest(), b.getLatNorth(), b.getLonEast());
        boolean fits = Area.fits(n);
        String size = Math.round(Route.meters(b.getLatSouth(), b.getLonWest(), b.getLatSouth(), b.getLonEast()) / 1000) + " x "
                + Math.round(Route.meters(b.getLatSouth(), b.getLonWest(), b.getLatNorth(), b.getLonWest()) / 1000) + " km";
        areaButton.setText(Area.busy ? "Stop" : fits ? "Download the area on the screen" : "Zoom in to download an area");
        areaButton.setEnabled(Area.busy || fits);
        areaButton.setAlpha(Area.busy || fits ? 1 : 0.5f);
        areaState.setText(Area.busy || !Area.state.isEmpty() ? Area.state : "On the screen: " + size);
    }

    @Override protected void onActivityResult(int code, int result, Intent i) {
        super.onActivityResult(code, result, i);
        if (code == EXPORT && result == RESULT_OK && i != null && i.getData() != null && export != null) {
            final File f = export;
            new Thread(() -> {
                String done = "The drive is saved as GPX";
                try (java.io.OutputStream out = getContentResolver().openOutputStream(i.getData())) { out.write(Drives.gpx(f).getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                catch (IOException | RuntimeException e) { android.util.Log.w("RoundGauge", "export", e); done = "The drive was not saved: " + e.getMessage(); }
                final String say = done;
                handler.post(() -> { if (!isDestroyed()) Toast.makeText(this, say, Toast.LENGTH_LONG).show(); });
            }, "export").start();
            return;
        }
        if (code != PICK || result != RESULT_OK || i == null) return;
        java.util.List<Uri> all = new java.util.ArrayList<>();
        if (i.getClipData() != null) for (int k = 0; k < i.getClipData().getItemCount(); k++) all.add(i.getClipData().getItemAt(k).getUri());
        else if (i.getData() != null) all.add(i.getData());
        if (!all.isEmpty()) Area.add(getApplicationContext(), all);
    }

    /** Builds the screen again and keeps what it shows. */
    private void again() {
        if (map != null) { kept = map.getCameraPosition(); keptFollow = follow; }
        keptPlace = chosen;
        keptTrack = track;
        keptMaps = sheetBox.getVisibility() == View.VISIBLE && areaState != null;
        recreate();
    }

    private long lookedAt = -1; // the squares on the screen
    private boolean onlineShown, styleOnline; // styleOnline: the map of the internet is a part of the style
    private boolean missing; // the phone has no map of a part of the screen

    /** Where the phone has no map, the one from the internet. MapLibre keeps what it loaded. */
    private void showOnline() {
        boolean near = map.getCameraPosition().zoom >= MapStyle.NET_ZOOM;
        LatLngBounds b = map.getProjection().getVisibleRegion().latLngBounds;
        // Nine points of the screen, as squares of zoom 14
        int west = square(b.getLonWest(), 14), east = square(b.getLonEast(), 14), north = row(b.getLatNorth(), 14), south = row(b.getLatSouth(), 14);
        long now = near ? ((west * 31L + east) * 31 + north) * 31 + south : -2;
        if (now == lookedAt) return;
        lookedAt = now;
        finder.execute(() -> {
            boolean here = true;
            for (int k = 0; near && here && k < 9; k++) {
                int x = west + (east - west) * (k % 3) / 2, y = north + (south - north) * (k / 3) / 2;
                boolean one = false;
                for (PmTiles m : tiles) try { one = one || m.tile(x, y) != null; } catch (IOException e) { android.util.Log.w("RoundGauge", "map", e); }
                here = one;
            }
            final boolean want = !here;
            handler.post(() -> {
                if (style == null || now != lookedAt) return;
                missing = want;
                if (!styleOnline || want == onlineShown) return;
                onlineShown = want;
                for (org.maplibre.android.style.layers.Layer l : style.getLayers())
                    if (l.getId().endsWith(MapStyle.NET)) l.setProperties(org.maplibre.android.style.layers.PropertyFactory.visibility(want ? "visible" : "none"));
            });
        });
    }

    private final List<PmTiles> tiles = new java.util.ArrayList<>(); // on the finder's thread
    private Button tolls, highways;

    private void avoidButtons(LinearLayout to) {
        to.addView(tolls = chip("", v -> avoid("noTolls", !GaugeService.noTolls(this))));
        to.addView(highways = chip("", v -> avoid("noHighways", !GaugeService.noHighways(this))));
    }

    private void avoid(String what, boolean yes) {
        settings().edit().putBoolean(what, yes).apply();
        showAvoid();
        if (GaugeService.running != null) GaugeService.running.again();
    }

    private void showAvoid() {
        mark(tolls, "No tolls", GaugeService.noTolls(this));
        mark(highways, "No highways", GaugeService.noHighways(this));
    }

    private void mark(Button b, String name, boolean on) {
        b.setText(on ? "\u2713 " + name : name);
        b.setContentDescription(name + (on ? ": on" : ": off"));
        b.setBackground(shape(on ? ACCENT : CHIP, 18));
        b.setTextColor(on ? theme.onAccent : INK);
    }

    private String shownProblem = "";
    private long problemAt;

    private int endShown, fastShown;

    /** A text that stays the same must not lay out the screen again */
    private static void set(TextView v, String text) { if (!text.contentEquals(v.getText())) v.setText(text); }

    private static final int SPEED = 0xFF10141C, TOO_FAST = 0xFFD32F3A;

    private GradientDrawable sign(int color, int rim) {
        GradientDrawable g = shape(color, 14);
        g.setStroke(dp(2), rim);
        return g;
    }

    /** Two lines, one of them small */
    private static void set(TextView v, String above, String below, boolean smallAbove) {
        String text = above + "\n" + below;
        if (text.contentEquals(v.getText())) return;
        android.text.SpannableString s = new android.text.SpannableString(text);
        s.setSpan(new android.text.style.RelativeSizeSpan(0.55f), smallAbove ? 0 : above.length() + 1, smallAbove ? above.length() : text.length(), 0);
        v.setText(s);
    }

    private void refresh() {
        GaugeService s = GaugeService.running;
        Route r = GaugeService.route;
        Motion.Fix f = GaugeService.fix;
        boolean miles = GaugeService.miles(this);
        if (mapsSeen != MapFiles.version) { // a map was added or deleted
            mapsSeen = MapFiles.version;
            if (s != null) s.reload();
            again();
            return;
        }
        if (GaugeService.theme(this) != theme && search.length() == 0 && sheetBox.getVisibility() != View.VISIBLE) { again(); return; } // sunrise or sunset
        show(carButton, GaugeService.parked(this) != null);
        if (style != null) { showOptions(); showRoute(); showMarks(); showOnline(); }
        if (sheetBox.getVisibility() == View.VISIBLE) showArea();
        boolean preview = GaugeService.preview;
        show(turnBar, r != null && !preview && !adding);
        show(begin, preview);
        show(more, !preview);
        if (r == null || preview) moreShown = false;
        show(choices, preview || moreShown);
        show(tripSlide, preview || moreShown);
        show(stopList, preview || moreShown);
        show(center, !follow && !preview && f != null);
        set(end, preview ? "Cancel" : "End");
        if (endShown != (preview ? 1 : 2)) {
            endShown = preview ? 1 : 2;
            end.setBackground(shape(preview ? CHIP : 0xFFD32F3A, 18));
            end.setTextColor(preview ? INK : 0xFFFFFFFF);
        }
        boolean offered = GaugeService.offer;
        if (GaugeService.goal.isEmpty()) adding = false;
        String hint = adding ? "Search for a stop" : asHome.getVisibility() == View.VISIBLE ? "Where is your home?" : "Where to?";
        if (!hint.contentEquals(search.getHint())) search.setHint(hint);
        showClose();
        if (stopsShown != GaugeService.stops) { if (style != null) showGoal(); showStops(); }
        show(offerBox, offered && !adding);
        show(tripBar, r != null && !offered && !adding);
        if (adding) show(turnBar, false);
        show(searchBar, r == null && !offered || adding);
        show(card, r == null && !offered && chosen != null);
        final Playback replay = r == null && !offered && chosen == null ? GaugeService.replay : null;
        show(replayBar, replay != null);
        if (replay != null) showReplay(replay);
        show(trackCard, r == null && !offered && chosen == null && track != null && replay == null);
        show(loadMap, missing && !styleOnline && !offered && chosen == null && Internet.rule(this).equals(Internet.ASK));
        // One thing at a time: the search, or the menu, or a place, or the way
        boolean finding = (r == null || adding) && (search.hasFocus() || resultsScroll.getVisibility() == View.VISIBLE);
        boolean opened = opened();
        watchBack(opened);
        show(bottomPanels, !finding && !(wide() && opened));
        show(quickRow, !(wide() && (finding || opened || chosen != null)));
        show(speed, r != null && !preview || f != null && f.speed > 1);
        if (r != null) {
            Route.Step next = r.next();
            final boolean far = r.far();
            arrow.show(far ? 8 : next.type);
            show(exit, !far && next.exit.length() > 0 && !next.exit.equals("-"));
            set(exit, "EXIT " + next.exit);
            set(distance, Route.distance(r.toStep, miles));
            set(instruction, far ? "Continue" + (r.road().isEmpty() ? "" : " on " + r.road()) : next.shown());
            byte[] now = s == null ? new byte[0] : s.lanes(r);
            show(lanes, now.length > 0);
            lanes.show(now);
            int after = far ? r.step : r.step + 1;
            boolean more = after < r.steps.size();
            show(then, more);
            if (more) set(then, "Then: " + r.steps.get(after).shown());
            long min = Math.round(r.secondsToGo() / 60);
            trip.setText((min >= 60 ? min / 60 + " h " + min % 60 : "" + Math.max(1, min)) + " min  \u00b7  " + Route.distance(r.left, miles) + "  \u00b7  "
                    + LocalTime.now().plusSeconds((long) r.secondsToGo()).format(DateTimeFormatter.ofPattern(miles ? "h:mm a" : "HH:mm", Locale.US)) + (r.tolls ? "  \u00b7  Tolls" : ""));
            set(mute, s != null && s.voice.mute ? "Voice off" : "Voice on");
        }
        String problem = files.maps.isEmpty() && !onlineShown ? "There is no map on the phone yet: see Offline maps in the menu"
                : GaugeService.problem.isEmpty() && f != null && !GaugeService.onMap && !onlineShown ? "The phone has no map of this area" : GaugeService.problem;
        if (!problem.equals(shownProblem)) { shownProblem = problem; problemAt = SystemClock.elapsedRealtime(); }
        if (!GaugeService.problem.isEmpty() && SystemClock.elapsedRealtime() - problemAt > 10000) GaugeService.problem = problem = "";
        boolean shows = GaugeService.GAUGE.equals(GaugeService.demo);
        if (shows && !showsDemo) { show(menuBox, false); setFollow(true); }
        showsDemo = shows;
        if (shows && GaugeService.showIn > 0) problem = "The demo starts in " + GaugeService.showIn;
        else if (f == null && GaugeService.running != null) problem = "Waiting for the position";
        else if (r != null || problem.isEmpty()) problem = GaugeService.running == null || GaugeService.sure() ? "" : "Waiting for GPS: the position is not exact";
        show(note, !problem.isEmpty());
        set(note, problem);
        if (f == null) set(speed, "\u2013"); else set(speed, "" + Math.round(f.speed * (miles ? 2.23694 : 3.6)), miles ? "mph" : "km/h", false);
        int limit = f == null ? 0 : GaugeService.limit;
        show(limitSign, limit > 0 && speed.getVisibility() == View.VISIBLE);
        String gps = GaugeService.accuracy(miles);
        show(exact, !gps.isEmpty());
        set(exact, gps);
        set(limitSign, "LIMIT", "" + (miles ? Math.round(limit / 1.609344 / 5) * 5 : limit), true);
        int fast = limit > 0 && f.speed * 3.6 > limit + 3 ? 1 : 0;
        if (fast != fastShown) {
            fastShown = fast;
            speed.setBackground(sign(fast == 1 ? TOO_FAST : SPEED, 0xFF9AA3B5));
        }
        refreshGauges();
        if (menuBox.getVisibility() != View.VISIBLE) return;
        set(link.value, GaugeService.linkState);
        show(mapFrom.row, !GaugeService.mapState.isEmpty());
        set(mapFrom.value, GaugeService.mapState);
        show(gaugeDemo.row, s != null && s.gaugeReady());
        set(gaugeDemo.value, GaugeService.gaugeShows() ? "Stop" : "Start");
        set(music.value, getSystemService(android.app.NotificationManager.class).isNotificationListenerAccessGranted(new android.content.ComponentName(this, PhoneNotes.class)) ? "On" : "Off");
        set(pairing.name, GaugeLink.known(this) ? "Unpair the gauge" : "Pair a gauge");
        set(watch.value, !WatchLink.on(this) ? "Off" : WatchLink.state.isEmpty() ? "On" : WatchLink.state);
        show(battery.row, !getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()));
        set(battery.value, "Now the gauge freezes");
        set(themeName.value, theme.name);
        set(carKind.value, mustang() ? "Mustang" : "Arrow");
        set(units.value, miles ? "Miles" : "Kilometers");
        set(maps.value, files.packs.isEmpty() ? "None" : files.packs.size() + "");
        String rule = Internet.rule(this);
        set(internet.value, rule.equals(Internet.NEVER) ? "Never" : rule.equals(Internet.ASK) ? "Ask me" : "Allowed");
        show(demo.row, !shows);
        set(demo.value, GaugeService.demo != null ? "Stop" : r != null ? "On this route" : "San Francisco");
    }

    private void emptyResults() { results.removeAllViews(); resultsScroll.scrollTo(0, 0); }

    private void find(String text) {
        if (text.trim().isEmpty() && search.hasFocus()) { showRecent(); return; }
        double[] point = GoogleLink.point(text);
        String link = linkIn(text);
        if (point != null || link != null) {
            emptyResults();
            if (point != null) showResult(new Places.Place(String.format(Locale.US, "%.6f, %.6f", point[0], point[1]), "Coordinates", point[0], point[1]), GaugeService.fix == null ? null : new LatLng(GaugeService.fix.lat, GaugeService.fix.lon));
            else {
                TextView t = text(results, 16, INK);
                t.setText("Open this link of Google Maps");
                t.setPadding(dp(18), dp(12), dp(18), dp(12));
                t.setOnClickListener(v -> { hideKeyboard(); search.setText(""); openGoogle(link); });
            }
            resultsScroll.setVisibility(View.VISIBLE);
            return;
        }
        if (text.trim().length() < 2) { resultsScroll.setVisibility(View.GONE); return; }
        Motion.Fix f = GaugeService.fix;
        // Around the car, or around the part of the map that the driver looks at
        LatLng at = map != null && (f == null || !follow) ? map.getCameraPosition().target : f != null ? new LatLng(f.lat, f.lon) : new LatLng(39.5, -98.35);
        LatLng from = f != null ? new LatLng(f.lat, f.lon) : at;
        finder.execute(() -> {
            List<Places.Place> all = places == null ? List.of() : places.find(text, at.getLatitude(), at.getLongitude());
            handler.post(() -> {
                if (!text.equals(search.getText().toString())) return; // typed on
                emptyResults();
                for (Places.Place p : all) showResult(p, from);
                if (all.isEmpty()) says("Nothing found on the phone");
                if (!Internet.rule(this).equals(Internet.NEVER)) offerSearch(text, all, at, from);
                resultsScroll.setVisibility(View.VISIBLE);
            });
        });
    }

    private TextView says(String what) {
        TextView t = text(results, 16, SOFT);
        t.setText(what);
        t.setPadding(dp(18), dp(12), dp(18), dp(12));
        return t;
    }

    /** The words go to the server only after this tap */
    private void offerSearch(String text, List<Places.Place> known, LatLng at, LatLng from) {
        TextView t = says("Search the internet");
        t.setTextColor(ACCENT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setOnClickListener(v -> {
            hideKeyboard();
            t.setOnClickListener(null);
            t.setText("Searching");
            new Thread(() -> {
                List<Places.Place> found = List.of();
                String why = "Nothing found";
                try { found = WebSearch.find(getApplicationContext(), text, at.getLatitude(), at.getLongitude()); } catch (IOException e) { android.util.Log.w("RoundGauge", "search", e); why = "The search on the internet does not answer"; }
                final List<Places.Place> all = found;
                final String say = why;
                handler.post(() -> {
                    if (isDestroyed() || !text.equals(search.getText().toString())) return;
                    emptyResults();
                    if (all.isEmpty()) says(say);
                    for (Places.Place p : all) showResult(p, from);
                    for (Places.Place p : known) showResult(p, from);
                });
            }, "search").start();
        });
    }

    /** A link of Google Maps, also without https:// */
    private static String linkIn(String text) {
        String link = GoogleLink.in(text);
        return link != null ? link : GoogleLink.in("https://" + text.trim());
    }

    private TextView showResult(Places.Place p, LatLng from) { return showResult(p, from, p); }

    private TextView showResult(Places.Place p, LatLng from, Places.Place to) {
        TextView t = text(results, 16, INK);
        android.text.SpannableStringBuilder s = new android.text.SpannableStringBuilder(p.name + "\n"
                + (from == null ? "" : Route.distance(Route.meters(from.getLatitude(), from.getLongitude(), p.lat, p.lon), GaugeService.miles(this)) + "  \u00b7  ") + p.detail);
        s.setSpan(new android.text.style.ForegroundColorSpan(SOFT), p.name.length(), s.length(), 0);
        s.setSpan(new android.text.style.RelativeSizeSpan(0.85f), p.name.length(), s.length(), 0);
        t.setText(s);
        t.setPadding(dp(18), dp(9), dp(18), dp(9));
        t.setOnClickListener(v -> { hideKeyboard(); search.setText(""); remember(to); choose(to); });
        return t;
    }

    // The last places that were chosen in the search or driven to, the newest first. Only on the phone.

    private List<Places.Place> recent() { return places("recent"); }

    private List<Places.Place> places(String list) {
        List<Places.Place> all = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(settings().getString(list, "[]"));
            for (int i = 0; i < a.length(); i++) { JSONArray p = a.getJSONArray(i); all.add(new Places.Place(p.getString(0), p.getString(1), p.getDouble(2), p.getDouble(3))); }
        } catch (JSONException e) { android.util.Log.w("RoundGauge", "recent places", e); }
        return all;
    }

    private void remember(Places.Place p) { keep(p, true); }

    /** Puts a place first, or takes it out */
    private void keep(Places.Place p, boolean first) {
        List<Places.Place> all = recent();
        all.removeIf(o -> o.name.equals(p.name) && Route.meters(o.lat, o.lon, p.lat, p.lon) < 60);
        if (first) all.add(0, p);
        write("recent", all.subList(0, Math.min(20, all.size())));
    }

    /** The places that the driver has saved: under a name, or not any more */
    private void save(Places.Place p, String name) {
        List<Places.Place> all = places("saved");
        all.removeIf(o -> Route.meters(o.lat, o.lon, p.lat, p.lon) < 1);
        if (name != null) all.add(new Places.Place(name, p.detail, p.lat, p.lon));
        all.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        write("saved", all);
    }

    private boolean isSaved(Places.Place p) { for (Places.Place o : places("saved")) if (Route.meters(o.lat, o.lon, p.lat, p.lon) < 1) return true; return false; }

    private void star(Places.Place p) {
        if (isSaved(p)) { save(p, null); describe(); return; }
        EditText name = new EditText(this);
        name.setText(p.name);
        name.setSelectAllOnFocus(true);
        name.setSingleLine();
        new android.app.AlertDialog.Builder(this).setTitle("Save this place").setView(inset(name)).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> { String n = name.getText().toString().trim(); save(p, n.isEmpty() ? p.name : n); describe(); }).show();
    }

    private View inset(EditText field) {
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(field);
        return f;
    }

    private void write(String list, List<Places.Place> all) {
        JSONArray a = new JSONArray();
        try {
            for (Places.Place o : all) a.put(new JSONArray().put(o.name).put(o.detail).put(o.lat).put(o.lon));
        } catch (JSONException e) { throw new IllegalStateException(e); } // a coordinate that is no number
        settings().edit().putString(list, a.toString()).apply();
    }

    /** With an empty search: a tap chooses the place again, a long press takes it out. */
    private void showRecent() {
        List<Places.Place> all = recent();
        emptyResults();
        Motion.Fix f = GaugeService.fix;
        List<Places.Place> kept = places("saved");
        for (Places.Place p : kept)
            showResult(new Places.Place("\u2605 " + p.name, p.detail, p.lat, p.lon), f == null ? null : new LatLng(f.lat, f.lon), p).setOnLongClickListener(v -> { save(p, null); showRecent(); return true; });
        for (Places.Place p : all)
            showResult(p, f == null ? null : new LatLng(f.lat, f.lon)).setOnLongClickListener(v -> { keep(p, false); showRecent(); return true; });
        if (!all.isEmpty()) {
            TextView t = text(results, 15, SOFT);
            t.setText("Clear the history");
            t.setPadding(dp(18), dp(12), dp(18), dp(14));
            t.setOnClickListener(v -> { settings().edit().remove("recent").apply(); showRecent(); });
        }
        show(resultsScroll, !all.isEmpty() || !kept.isEmpty());
    }

    private double linkZoom = 15.5; // geo:latitude,longitude?z=zoom

    private void choose(Places.Place p) {
        if (p != null && adding) { // a stop
            adding = false;
            show(resultsScroll, false);
            hideKeyboard();
            if (GaugeService.running != null) GaugeService.running.addStop(p);
            refresh();
            return;
        }
        chosen = p;
        showGoal();
        show(resultsScroll, false);
        if (p != null) hideKeyboard();
        refresh();
        if (p == null) return;
        describe();
        if (map == null) return;
        setFollow(false);
        map.animateCamera(CameraUpdateFactory.newCameraPosition(new CameraPosition.Builder().target(new LatLng(p.lat, p.lon)).zoom(linkZoom).tilt(0).bearing(0).padding(0, 0, 0, 0).build()), 700);
    }

    private void describe() {
        if (chosen == null) return;
        cardName.setText(chosen.name);
        cardDetail.setText(chosen.detail);
        show(cardDetail, !chosen.detail.isEmpty());
        star.setText(isSaved(chosen) ? "\u2605" : "\u2606");
        star.setContentDescription(isSaved(chosen) ? "Remove from the saved places" : "Save this place");
    }

    private void go(Places.Place p) {
        GaugeService s = GaugeService.running;
        if (s == null) { start(null); handler.postDelayed(() -> { if (GaugeService.running != null) go(p); }, 500); return; }
        s.navigate(p.lat, p.lon, p.name, false);
        if (!p.name.equals("Home")) remember(p);
        chosen = null;
        setFollow(true);
    }

    private void setHome(Places.Place p) {
        seekHome(false);
        SharedPreferences.Editor e = settings().edit();
        if (p == null) e.remove("homeLat").remove("homeLon");
        else e.putString("homeLat", "" + p.lat).putString("homeLon", "" + p.lon);
        e.apply();
        choose(null);
        showHome();
        if (GaugeService.running != null) GaugeService.running.homeChanged();
    }

    private SharedPreferences settings() { return GaugeService.settings(this); }

    // Life

    /**
     * geo:latitude,longitude?q=name or a GPX file from other apps. For tests: adb shell am start -n dev.roundgauge.map/.MainActivity
     * --es demo san_francisco (or route, with --ei kmh 400 at this speed, with --ei wrong 4 it leaves the route four times, or "off": the real position), and with a geo: address --ez go true to start the navigation
     */
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String route = i.getStringExtra(GaugeService.DEMO);
        demoKmh = i.getIntExtra(GaugeService.KMH, 0);
        demoWrong = i.getIntExtra(GaugeService.WRONG, 0);
        start(DEMO_ROUTE.equals(route) || GaugeService.ROUTE.equals(route) ? route : "off".equals(route) ? null : GaugeService.demo);
        Uri u = i.getData();
        if (u != null || Intent.ACTION_SEND.equals(i.getAction())) closeMenu(); // it would cover the place
        String google = GoogleLink.in(Intent.ACTION_SEND.equals(i.getAction()) ? i.getStringExtra(Intent.EXTRA_TEXT) : u == null ? null : u.toString());
        if (google != null) { openGoogle(google); return; }
        if (Intent.ACTION_SEND.equals(i.getAction())) { Toast.makeText(this, "There is no link of Google Maps in this text", Toast.LENGTH_LONG).show(); return; }
        if (u != null && "content".equals(u.getScheme())) { openTrack(u); return; }
        if (u == null || !"geo".equals(u.getScheme())) return;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(-?[0-9.]+),(-?[0-9.]+)(?:\\(([^)]*)\\))?").matcher(Uri.decode(u.getSchemeSpecificPart()));
        Places.Place p = null;
        while (m.find()) p = new Places.Place(m.group(3) == null ? "Shared place" : m.group(3), m.group(1) + ", " + m.group(2), Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)));
        if (p != null && p.lat == 0 && p.lon == 0) p = null; // geo:0,0?q=text
        if (p == null) { search.setText(u.getSchemeSpecificPart().replaceFirst(".*q=", "").replace('+', ' ')); return; }
        java.util.regex.Matcher z = java.util.regex.Pattern.compile("[?&]z=(\\d{1,2})").matcher(u.toString());
        linkZoom = z.find() ? Math.min(19, Integer.parseInt(z.group(1))) : 15.5;
        if (i.getBooleanExtra("go", false)) go(p); else choose(p);
        if (style != null) linkZoom = 15.5; // else the map shows it when it is ready
    }

    /** The way in a GPX file of another app */
    private void openTrack(Uri u) {
        new Thread(() -> {
            Track read = null;
            String why = "";
            try (java.io.InputStream in = getContentResolver().openInputStream(u)) { read = Track.read(in); } catch (IOException | SecurityException e) { android.util.Log.w("RoundGauge", "track", e); why = e.getMessage(); }
            final Track t = read;
            final String problem = why;
            handler.post(() -> {
                if (isDestroyed()) return;
                if (t == null) { Toast.makeText(this, problem, Toast.LENGTH_LONG).show(); return; }
                choose(null);
                menuBox.setVisibility(View.GONE);
                sheetBox.setVisibility(View.GONE);
                track = t;
                showTrack(true);
            });
        }, "track").start();
    }

    /** whole: with all of it on the screen */
    private void replay(java.util.function.Consumer<Playback> change) {
        Playback p = GaugeService.replay;
        GaugeService s = GaugeService.running;
        if (p == null || s == null) return;
        change.accept(p);
        s.replayChanged();
        showReplay(p);
    }

    private void showReplay(Playback p) {
        final long now = SystemClock.elapsedRealtime();
        final double at = p.at(now);
        final int end = (int) Math.ceil(p.seconds);
        set(replayTime, "Replay  \u00b7  " + Playback.clock(at) + " of " + Playback.clock(p.seconds));
        set(replayRuns, p.runs(now) ? "Pause" : "Play");
        set(replayPace, p.pace() + "x");
        if (replaySlide.getMax() != end) replaySlide.setMax(end);
        if (!replaySlide.isPressed()) replaySlide.setProgress((int) at);
    }

    private void showTrack(boolean whole) {
        if (track != null) {
            trackName.setText(track.name.isEmpty() ? "Shared route" : track.name);
            trackDetail.setText(Route.distance(track.meters, GaugeService.miles(this)) + (track.seconds > 0 ? "  \u00b7  " + Math.max(1, Math.round(track.seconds / 60)) + " min" : ""));
        }
        refresh();
        if (style == null) return; // the map shows it when it is ready
        StringBuilder s = new StringBuilder();
        LatLngBounds.Builder all = new LatLngBounds.Builder();
        if (track != null) for (List<double[]> piece : track.pieces) {
            s.append(s.length() == 0 ? "[" : ",[");
            for (int i = 0; i < piece.size(); i++) {
                double[] p = piece.get(i);
                s.append(i == 0 ? "[" : ",[").append(p[1]).append(',').append(p[0]).append(']');
                all.include(new LatLng(p[0], p[1]));
            }
            s.append(']');
        }
        put(MapStyle.TRACK, track == null ? null : "{\"type\":\"MultiLineString\",\"coordinates\":[" + s + "]}", "");
        if (track == null || !whole) return;
        setFollow(false);
        map.animateCamera(CameraUpdateFactory.newLatLngBounds(all.build(), 0, 0, wide() ? leftInset + dp(panelWidth() + 40) : dp(40), wide() ? dp(40) : dp(160), wide() ? dp(90) : dp(40), wide() ? dp(40) : dp(200)), 700);
    }

    private void openGoogle(String link) {
        String rule = Internet.rule(this);
        GoogleLink known = GoogleLink.read(link); // most links say the place themselves
        if (known != null && known.known() || rule.equals(Internet.ALWAYS)) { follow(link); return; }
        if (rule.equals(Internet.NEVER)) {
            if (known != null) new Thread(() -> byName(known), "link").start();
            else Toast.makeText(this, "This short link needs the internet, which is off", Toast.LENGTH_LONG).show();
            return;
        }
        android.app.AlertDialog.Builder ask = new android.app.AlertDialog.Builder(this).setMessage("Only Google knows the exact place of this link. Ask " + Uri.parse(link).getHost() + "?").setPositiveButton("Ask", (d, w) -> follow(link));
        if (known != null) ask.setNegativeButton("Search the phone", (d, w) -> new Thread(() -> byName(known), "link").start()); else ask.setNegativeButton("No", null);
        ask.show();
    }

    /** Not on the finder's thread: a slow network must not stop the search */
    private void follow(String link) {
        Toast.makeText(this, "Opening the link", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            GoogleLink found = null;
            String why = "This link has no place";
            try { found = GoogleLink.open(link, a -> Internet.open(getApplicationContext(), a, "Link of Google Maps", link, true)); } catch (IOException e) { android.util.Log.w("RoundGauge", "link", e); why = "The link needs the internet"; }
            final GoogleLink g = found;
            if (g != null && !g.known()) { byName(g); return; }
            final String problem = why;
            handler.post(() -> {
                if (isDestroyed()) return;
                if (g == null) Toast.makeText(this, problem, Toast.LENGTH_LONG).show();
                else choose(new Places.Place(g.name.isEmpty() ? "Shared place" : g.name, "From Google Maps", g.lat, g.lon));
            });
        }, "link").start();
    }

    /** The link has a name and an address but no position: the place is looked up on the phone. */
    private void byName(GoogleLink g) {
        Motion.Fix f = GaugeService.fix;
        double lat = g.around != null ? g.around[0] : f != null ? f.lat : 39.5, lon = g.around != null ? g.around[1] : f != null ? f.lon : -98.35;
        finder.execute(() -> {
            Places.Place p = places == null ? null : places.named(g.name, lat, lon, g.around != null);
            handler.post(() -> {
                if (isDestroyed()) return;
                if (p != null) { choose(p); return; }
                if (g.around != null) Toast.makeText(this, "The offline places do not have \u201c" + g.name.split(",")[0] + "\u201d", Toast.LENGTH_LONG).show();
                search.setText(g.name.split(",")[0].trim());
            });
        });
    }

    private void start(String d) {
        wantDemo = d;
        for (String p : NEEDS)
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED && !p.equals(Manifest.permission.POST_NOTIFICATIONS)) {
                requestPermissions(NEEDS, 1);
                return;
            }
        startForegroundService(new Intent(this, GaugeService.class).putExtra(GaugeService.DEMO, d).putExtra(GaugeService.KMH, demoKmh).putExtra(GaugeService.WRONG, demoWrong));
        demoKmh = demoWrong = 0;
        // Some phones stop an app soon after they are locked, also one with a foreground service: ask once
        if (!settings().getBoolean("asked", false) && !getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) {
            settings().edit().putBoolean("asked", true).apply();
            askBattery();
        }
    }

    @SuppressLint("BatteryLife") // the gauge needs the position while the phone is locked
    private void askBattery() { startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))); }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        for (int i = 0; i < names.length; i++)
            if (results[i] != PackageManager.PERMISSION_GRANTED && !names[i].equals(Manifest.permission.POST_NOTIFICATIONS)) {
                Toast.makeText(this, "The map needs precise location and Bluetooth", Toast.LENGTH_LONG).show();
                return;
            }
        if (names.length > 0) start(wantDemo);
    }

    /** The bars of the system come back for a moment with a swipe from the edge */
    private void fullScreen() {
        android.view.WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsets.Type.systemBars());
    }
    @Override public void onWindowFocusChanged(boolean has) { super.onWindowFocusChanged(has); if (has) fullScreen(); }

    @Override protected void onStart() { super.onStart(); view.onStart(); }
    @Override protected void onResume() {
        super.onResume();
        view.onResume();
        showing = true;
        GaugeService.visible = true;
        if (GaugeService.running != null) GaugeService.running.wake();
        GaugeService.usedAt = SystemClock.elapsedRealtime();
        Choreographer.getInstance().removeFrameCallback(frame);
        Choreographer.getInstance().postFrameCallback(frame);
    }
    @Override protected void onPause() { super.onPause(); showing = false; GaugeService.visible = false; if (looks && GaugeService.running != null) GaugeService.running.look(looks = false); Choreographer.getInstance().removeFrameCallback(frame); view.onPause(); }
    @Override protected void onStop() { super.onStop(); view.onStop(); }
    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); view.onSaveInstanceState(b); }
    @Override public void onLowMemory() { super.onLowMemory(); view.onLowMemory(); }
    @Override protected void onDestroy() { super.onDestroy(); view.onDestroy(); finder.execute(() -> { if (places != null) places.close(); for (PmTiles m : tiles) try { m.close(); } catch (IOException e) { android.util.Log.w("RoundGauge", "map", e); } }); finder.shutdown(); }

    // Parts

    private void add(View v, int gravity, int left, int top, int right, int bottom) {
        v.setTag(new int[]{left, top, right, bottom}); // the bars of the system come on top
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams((gravity & Gravity.HORIZONTAL_GRAVITY_MASK) == 0 ? -1 : -2, -2, gravity);
        p.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        page.addView(v, p);
    }

    private static void show(View v, boolean yes) { if ((v.getVisibility() == View.VISIBLE) != yes) v.setVisibility(yes ? View.VISIBLE : View.GONE); }
    private void hideKeyboard() { search.clearFocus(); getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0); }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout row() { return new LinearLayout(this); }
    private LinearLayout.LayoutParams buttonSize() { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(46)); p.setMargins(0, dp(6), 0, dp(6)); return p; }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView text(LinearLayout to, int size, int color) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(2), 0, dp(2));
        to.addView(t);
        return t;
    }

    private Button plain(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(INK);
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(l);
        return b;
    }

    private Button round(String s, View.OnClickListener l) {
        Button b = plain(s, l);
        b.setTextSize(20);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(null);
        return b;
    }

    private Button chip(String s, View.OnClickListener l) {
        Button b = plain(s, l);
        b.setTextSize(14);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setBackground(shape(CHIP, 18));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(38));
        p.setMargins(dp(4), dp(8), dp(4), dp(8));
        b.setLayoutParams(p);
        return b;
    }

    private Button main(String s, View.OnClickListener l) {
        Button b = plain(s, l);
        b.setTextSize(16);
        b.setTextColor(ON);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{theme.from, theme.to});
        g.setCornerRadius(dp(24));
        b.setBackground(g);
        return b;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
