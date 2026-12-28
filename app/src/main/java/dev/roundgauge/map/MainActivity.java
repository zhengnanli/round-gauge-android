package dev.roundgauge.map;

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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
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
    private static final int PICK = 2;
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
    private String wantDemo;

    private FrameLayout page;
    private EditText search;
    private LinearLayout results, turnBar, tripBar, card, menu;
    private ScrollView resultsScroll;
    private TurnView arrow;
    private TextView distance, instruction, then, trip, speed, cardName, cardDetail, status, link, mapFrom, note;
    private Button demo, units, battery, homeButton, mute, north;
    private ImageButton here;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        MapLibre.getInstance(this);
        theme = Theme.named(settings().getString("theme", "Vice"));
        INK = theme.ink; SOFT = theme.soft; PANEL = theme.panel; ACCENT = theme.accent; CHIP = theme.chip;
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
        page.addView(view, new FrameLayout.LayoutParams(-1, -1));
        buildPanels();
        setContentView(page);
        int dark = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(theme.light ? dark : 0, dark);
        page.setOnApplyWindowInsetsListener((v, w) -> {
            Insets bars = w.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            for (int i = 1; i < page.getChildCount(); i++) {
                FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) page.getChildAt(i).getLayoutParams();
                int[] m = (int[]) page.getChildAt(i).getTag();
                p.setMargins(dp(m[0]), dp(m[1]) + bars.top, dp(m[2]), dp(m[3]) + bars.bottom);
                page.getChildAt(i).setLayoutParams(p);
            }
            return w;
        });
        view.getMapAsync(this::mapReady);
        if (b == null) onNewIntent(getIntent());
        else {
            chosen = keptPlace;
            keptPlace = null;
            describe();
            if (keptMaps) showMaps();
            keptMaps = false;
        }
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
        map.setStyle(new Style.Builder().fromJson(MapStyle.json(files.maps, theme)), s -> {
            for (String n : TileEncoder.BLIPS) s.addImage(n, asset(n));
            s.addImage("home", asset("home"));
            s.addImage("driver", carMark());
            s.addImage("goal", goalMark());
            style = s;
            marked = "";
            onlineShown = false;
            lookedAt = -1;
            drawn = null;
            drawnDone = -1;
            showHome();
            showGoal();
            if (chosen != null && !restored) choose(chosen); // from a link
            linkZoom = 15.5;
        });
        map.addOnCameraMoveStartedListener(why -> { if (why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) setFollow(false); });
        map.addOnMapClickListener(p -> {
            hideKeyboard();
            menuBox.setVisibility(View.GONE);
            sheetBox.setVisibility(View.GONE);
            if (GaugeService.route != null || style == null) return false;
            PointF s = map.getProjection().toScreenLocation(p);
            float r = dp(16);
            String[] layers = new String[files.maps.size() + 1];
            for (int i = 0; i < files.maps.size(); i++) layers[i] = MapStyle.PLACES + i;
            layers[files.maps.size()] = MapStyle.PLACES + MapStyle.NET;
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

    private Bitmap carMark() { // the arrow of the gauge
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
        p.addCircle(32, 24, 18, Path.Direction.CW);
        Path tip = new Path();
        tip.moveTo(16, 33);
        tip.lineTo(32, 61);
        tip.lineTo(48, 33);
        tip.close();
        p.op(tip, Path.Op.UNION);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setStyle(Paint.Style.STROKE);
        q.setStrokeWidth(5);
        q.setColor(0xFF12052A);
        c.drawPath(p, q);
        q.setStyle(Paint.Style.FILL);
        q.setColor(ROUTE);
        c.drawPath(p, q);
        q.setColor(0xFF12052A);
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
        homeButton.setVisibility(Double.isNaN(h[0]) ? View.GONE : View.VISIBLE);
        if (style != null) put(MapStyle.HOME, Double.isNaN(h[0]) ? null : point(h[0], h[1]), "");
    }

    private void showGoal() {
        if (style == null) return;
        Route r = GaugeService.route;
        put(MapStyle.GOAL, r != null ? point(r.lat[r.lat.length - 1], r.lon[r.lon.length - 1]) : chosen != null ? point(chosen.lat, chosen.lon) : null, "");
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

    private void showRoute() {
        Route r = GaugeService.route;
        if (r == drawn && (r == null || Math.abs(r.done - drawnDone) < 3)) return;
        if (r != drawn) { drawn = r; showGoal(); }
        if (r == null) { put(MapStyle.ROUTE, null, ""); return; }
        drawnDone = r.done;
        double[] from = r.at(r.done);
        StringBuilder s = new StringBuilder("{\"type\":\"LineString\",\"coordinates\":[");
        s.append(String.format(Locale.US, "[%.6f,%.6f]", from[1], from[0]));
        for (int i = 0; i < r.lat.length; i++) if (r.metersAt(i) > r.done) s.append(",[").append(r.lon[i]).append(",").append(r.lat[i]).append("]");
        if (s.charAt(s.length() - 2) == '[') { put(MapStyle.ROUTE, null, ""); return; }
        put(MapStyle.ROUTE, s.append("]}").toString(), "");
    }

    private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
        @Override public void doFrame(long nanos) {
            if (!showing) return;
            Choreographer.getInstance().postFrameCallback(this);
            long now = SystemClock.elapsedRealtime();
            double dt = Math.min(0.25, (nanos - lastFrame) / 1e9);
            lastFrame = nanos;
            Motion.Fix f = GaugeService.fix;
            if (f != null && map != null && style != null && (car.step(f, now, dt) || turned)) {
                turned = false;
                put(MapStyle.CAR, point(car.lat, car.lon), String.format(Locale.US, "\"bearing\":%.2f", car.bearing));
                if (follow) {
                    // Nearer in town, farther on the highway; the car is low on the screen
                    double want = 16.6 - Math.min(1.8, f.speed / 18);
                    zoom += (want - zoom) * (1 - Math.exp(-dt / 1.5));
                    map.moveCamera(CameraUpdateFactory.newCameraPosition(new CameraPosition.Builder().target(new LatLng(car.lat, car.lon))
                            .bearing(northUp ? 0 : car.bearing).tilt(0).zoom(zoom).padding(0, page.getHeight() * (northUp ? 0 : 0.4), 0, 0).build()));
                }
            }
            if (now - lastUpdate > 250) { lastUpdate = now; refresh(); }
        }
    };

    private boolean turned; // draw again although the car stands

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
        if (yes && map != null) zoom = Math.max(14, map.getCameraPosition().zoom);
    }

    // The panels

    private void buildPanels() {
        // Search
        LinearLayout top = column();
        LinearLayout bar = row();
        search = new EditText(this);
        search.setHint("Search for a place or an address");
        search.setHintTextColor(SOFT);
        search.setTextColor(INK);
        search.setTextSize(17);
        search.setSingleLine();
        search.setBackground(null);
        search.setPadding(dp(18), dp(12), dp(8), dp(12));
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        bar.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(round("\u2715", v -> { search.setText(""); hideKeyboard(); }), new LinearLayout.LayoutParams(dp(44), dp(48)));
        bar.addView(round("\u2630", v -> { hideKeyboard(); boolean open = menuBox.getVisibility() == View.VISIBLE || sheetBox.getVisibility() == View.VISIBLE; sheetBox.setVisibility(View.GONE); menuBox.setVisibility(open ? View.GONE : View.VISIBLE); }), new LinearLayout.LayoutParams(dp(48), dp(48)));
        bar.setBackground(shape(PANEL, 26));
        top.addView(bar);
        LinearLayout quick = row();
        homeButton = chip("Home", v -> { double[] h = GaugeService.home(this); choose(new Places.Place("Home", "", h[0], h[1])); });
        quick.addView(homeButton);
        for (String[] q : new String[][]{{"Banks", "bank"}, {"Gas", "gas station"}, {"Food", "restaurant"}, {"Stores", "supermarket"}})
            quick.addView(chip(q[0], v -> { search.setText(q[1]); hideKeyboard(); }));
        HorizontalScrollView slide = new HorizontalScrollView(this);
        slide.setHorizontalScrollBarEnabled(false);
        slide.addView(quick);
        top.addView(slide);
        results = column();
        resultsScroll = new ScrollView(this) {
            @Override protected void onMeasure(int w, int h) { super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(dp(330), View.MeasureSpec.AT_MOST)); }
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
            @Override public void afterTextChanged(Editable e) { find(e.toString()); }
        });
        search.setOnFocusChangeListener((v, on) -> { if (search.length() == 0) find(""); });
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
        distance = text(words, 32, ON);
        distance.setTypeface(Typeface.DEFAULT_BOLD);
        instruction = text(words, 18, ON);
        instruction.setMaxLines(3);
        now.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        turnBar.addView(now);
        then = text(turnBar, 15, ON);
        then.setSingleLine();
        then.setEllipsize(TextUtils.TruncateAt.END);
        turnBar.setVisibility(View.GONE);
        add(turnBar, Gravity.TOP, 12, 8, 12, 0);

        // At the bottom, one above the other
        LinearLayout bottom = column();
        LinearLayout corners = new LinearLayout(this);
        corners.setGravity(Gravity.CENTER_VERTICAL);
        speed = new TextView(this);
        speed.setTextColor(INK);
        speed.setGravity(Gravity.CENTER);
        speed.setTextSize(20);
        speed.setTypeface(Typeface.DEFAULT_BOLD);
        speed.setBackground(shape(PANEL, 34));
        corners.addView(speed, new LinearLayout.LayoutParams(dp(68), dp(68)));
        corners.addView(new Space(this), new LinearLayout.LayoutParams(0, 1, 1));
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
        beside.rightMargin = dp(8);
        corners.addView(north, beside);
        here = new ImageButton(this);
        here.setBackground(shape(PANEL, 28));
        here.setContentDescription("My location");
        here.setImageDrawable(target(ROUTE));
        here.setOnClickListener(v -> {
            if (GaugeService.running == null || GaugeService.demo != null) start(null); // the real position, not the demo
            setFollow(true);
            zoom = 16.6;
        });
        corners.addView(here, new LinearLayout.LayoutParams(dp(56), dp(56)));
        bottom.addView(corners);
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
        tripBar.setPadding(dp(18), dp(10), dp(14), dp(4));
        tripBar.setBackground(shape(PANEL, 26));
        trip = new TextView(this);
        trip.setTextColor(INK);
        trip.setTextSize(17);
        tripBar.addView(trip);
        LinearLayout tripButtons = row();
        tripBar.addView(tripButtons);
        mute = chip("", v -> {
            GaugeService s = GaugeService.running;
            if (s == null) return;
            s.voice.mute = !s.voice.mute;
            if (s.voice.mute) s.voice.silence();
            settings().edit().putBoolean("mute", s.voice.mute).apply();
            refresh();
        });
        tripButtons.addView(mute);
        tripButtons.addView(tolls[0] = tollButton());
        tripButtons.addView(new Space(this), new LinearLayout.LayoutParams(0, 1, 1));
        tripButtons.addView(chip("End", v -> { if (GaugeService.running != null) GaugeService.running.end(); }));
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
        act.addView(main("Drive there", v -> { if (chosen != null) go(chosen); }), new LinearLayout.LayoutParams(0, dp(48), 1));
        act.addView(chip("Set as home", v -> setHome(chosen)));
        act.addView(chip("\u2715", v -> choose(null)));
        act.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(act);
        card.addView(tolls[1] = tollButton());
        showTolls();
        card.setVisibility(View.GONE);
        bottom.addView(card, new LinearLayout.LayoutParams(gap));

        // Gauge and settings
        menu = column();
        menu.setPadding(dp(18), dp(12), dp(18), dp(14));
        text(menu, 20, INK).setText("Gauge");
        link = text(menu, 16, INK);
        mapFrom = text(menu, 14, SOFT);
        battery = main("Allow running while locked", v -> askBattery());
        menu.addView(battery, buttonSize());
        status = text(menu, 14, SOFT);
        units = main("", v -> { settings().edit().putBoolean("miles", !GaugeService.miles(this)).apply(); refresh(); });
        menu.addView(units, buttonSize());
        demo = main("", v -> { if (GaugeService.demo != null) start(null); else start(GaugeService.route != null ? GaugeService.ROUTE : DEMO_ROUTE); menuBox.setVisibility(View.GONE); setFollow(true); });
        menu.addView(demo, buttonSize());
        menu.addView(main("Offline maps", v -> { menuShown = true; showMaps(); }), buttonSize());
        menu.addView(main("Theme: " + theme.name, v -> showThemes()), buttonSize());
        menu.addView(main("Open Google Maps links here", v -> startActivity(new Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:" + getPackageName())))), buttonSize());
        menu.addView(main("Forget my home", v -> setHome(null)), buttonSize());
        menu.addView(main("Stop and close", v -> { stopService(new Intent(this, GaugeService.class)); finishAndRemoveTask(); }), buttonSize());
        text(menu, 12, SOFT).setText("\u24d8  Map data \u00a9 OpenStreetMap contributors, \u00a9 OpenMapTiles, Natural Earth. More places for the search: Overture Maps Foundation. Drawn with MapLibre. Your position goes to the gauge. Where the phone or the gauge "
                + "has no map, the app asks OpenFreeMap for the squares it needs. Where it has no roads, it sends the start and the goal of the route to the server of FOSSGIS. A link of Google Maps is opened at Google. "
                + "Report a fault in the map: openstreetmap.org/fixthemap");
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
    }

    private ScrollView menuBox, sheetBox;
    private LinearLayout sheet, searchBar;
    private TextView areaState;
    private boolean menuShown; // the page is opened from the menu: old news is dropped
    private Button areaButton;

    private void openSheet(String title) {
        areaState = null;
        menuBox.setVisibility(View.GONE);
        sheet.removeAllViews();
        text(sheet, 20, INK).setText(title);
        sheetBox.scrollTo(0, 0);
        sheetBox.setVisibility(View.VISIBLE);
    }

    private void showThemes() {
        openSheet("Theme");
        for (Theme t : Theme.ALL) {
            Button b = plain(t.name.equals(theme.name) ? t.name + "  \u2713" : t.name, v -> { settings().edit().putString("theme", t.name).apply(); if (GaugeService.running != null) GaugeService.running.themeChanged(); again(); });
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
            LatLngBounds b = map.getProjection().getVisibleRegion().latLngBounds;
            Area.download(getApplicationContext(), b.getLatSouth(), b.getLonWest(), b.getLatNorth(), b.getLonEast());
        });
        sheet.addView(areaButton, buttonSize());
        text(sheet, 13, SOFT).setText("Move the map to the area first. It comes from OpenFreeMap: the map and the search. Routes there need the internet. Save a larger region in several parts.");
        sheet.addView(main("Add map files", v -> {
            if (Area.busy) return;
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK);
        }), buttonSize());
        text(sheet, 13, SOFT).setText("Files of tools/make_map.sh, made on a computer: choose the .pmtiles, places.db and routes.tar of one folder together. They have the roads for routes without the internet.");
        Button net = main("", null);
        Runnable name = () -> net.setText(GaugeService.online(this) ? "Missing maps and routes from the internet: on" : "Missing maps and routes from the internet: off");
        name.run();
        net.setOnClickListener(v -> { settings().edit().putBoolean("online", !GaugeService.online(this)).apply(); lookedAt = -1; name.run(); });
        sheet.addView(net, buttonSize());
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
        keptMaps = sheetBox.getVisibility() == View.VISIBLE && areaState != null;
        recreate();
    }

    private long lookedAt = -1; // the squares on the screen
    private boolean onlineShown;

    /** Where the phone has no map, the one from the internet. MapLibre keeps what it loaded. */
    private void showOnline() {
        boolean near = map.getCameraPosition().zoom >= MapStyle.NET_ZOOM && GaugeService.online(this);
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
                if (style == null || now != lookedAt || want == onlineShown) return;
                onlineShown = want;
                for (org.maplibre.android.style.layers.Layer l : style.getLayers())
                    if (l.getId().endsWith(MapStyle.NET)) l.setProperties(org.maplibre.android.style.layers.PropertyFactory.visibility(want ? "visible" : "none"));
            });
        });
    }

    private final List<PmTiles> tiles = new java.util.ArrayList<>(); // on the finder's thread
    private final Button[] tolls = new Button[2]; // on the trip and on the place

    private Button tollButton() {
        return chip("", v -> {
            settings().edit().putBoolean("noTolls", !GaugeService.noTolls(this)).apply();
            showTolls();
            if (GaugeService.running != null) GaugeService.running.again();
        });
    }

    private void showTolls() {
        boolean avoid = GaugeService.noTolls(this);
        for (Button b : tolls) {
            b.setText(avoid ? "Avoid tolls: on" : "Avoid tolls: off");
            b.setBackground(shape(avoid ? ACCENT : CHIP, 18));
            b.setTextColor(avoid ? theme.onAccent : INK);
        }
    }

    private String shownProblem = "";
    private long problemAt;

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
        if (style != null) { showRoute(); showMarks(); showOnline(); }
        if (sheetBox.getVisibility() == View.VISIBLE) showArea();
        show(turnBar, r != null);
        show(tripBar, r != null);
        show(searchBar, r == null);
        show(card, r == null && chosen != null);
        if (r != null) {
            Route.Step next = r.next();
            arrow.show(next.type);
            distance.setText(Route.distance(r.toStep, miles));
            instruction.setText(next.text);
            boolean more = r.step + 1 < r.steps.size();
            show(then, more);
            if (more) then.setText("Then: " + r.steps.get(r.step + 1).text);
            long min = Math.round(r.secondsLeft / 60);
            trip.setText((min >= 60 ? min / 60 + " h " + min % 60 : "" + Math.max(1, min)) + " min  \u00b7  " + Route.distance(r.left, miles) + "  \u00b7  "
                    + LocalTime.now().plusSeconds((long) r.secondsLeft).format(DateTimeFormatter.ofPattern(miles ? "h:mm a" : "HH:mm", Locale.US)) + (r.tolls ? "  \u00b7  Tolls" : ""));
            mute.setText(s != null && s.voice.mute ? "Voice off" : "Voice on");
        }
        String problem = files.maps.isEmpty() && !onlineShown ? "There is no map on the phone yet: see Offline maps in the menu"
                : GaugeService.problem.isEmpty() && f != null && !GaugeService.onMap && !onlineShown ? "The phone has no map of this area" : GaugeService.problem;
        if (!problem.equals(shownProblem)) { shownProblem = problem; problemAt = SystemClock.elapsedRealtime(); }
        if (!GaugeService.problem.isEmpty() && SystemClock.elapsedRealtime() - problemAt > 10000) GaugeService.problem = problem = "";
        if (f == null && GaugeService.running != null) problem = "Waiting for the position";
        else if (r != null || problem.isEmpty()) problem = GaugeService.running == null || GaugeService.sure() ? "" : "Waiting for GPS: the position is not exact";
        show(note, !problem.isEmpty());
        note.setText(problem);
        speed.setText(f == null ? "\u2013" : Math.round(f.speed * (miles ? 2.23694 : 3.6)) + (miles ? "\nmph" : "\nkm/h"));
        if (menuBox.getVisibility() != View.VISIBLE) return;
        boolean free = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        show(battery, !free);
        status.setText(free ? "Runs while the phone is locked" : "Now the phone stops the app when it is locked, and the gauge freezes");
        link.setText(GaugeService.linkState);
        mapFrom.setText(GaugeService.mapState);
        units.setText(miles ? "Units: miles" : "Units: kilometers");
        demo.setText(GaugeService.demo != null ? "Stop the demo drive" : r != null ? "Demo drive on this route" : "Demo drive in San Francisco");
    }

    private void find(String text) {
        if (text.trim().isEmpty() && search.hasFocus()) { showRecent(); return; }
        double[] point = GoogleLink.point(text);
        String link = linkIn(text);
        if (point != null || link != null) {
            results.removeAllViews();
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
        if (places == null || text.trim().length() < 2) { resultsScroll.setVisibility(View.GONE); return; }
        Motion.Fix f = GaugeService.fix;
        // Around the car, or around the part of the map that the driver looks at
        LatLng at = map != null && (f == null || !follow) ? map.getCameraPosition().target : f != null ? new LatLng(f.lat, f.lon) : new LatLng(39.5, -98.35);
        LatLng from = f != null ? new LatLng(f.lat, f.lon) : at;
        finder.execute(() -> {
            List<Places.Place> all = places.find(text, at.getLatitude(), at.getLongitude());
            handler.post(() -> {
                if (!text.equals(search.getText().toString())) return; // typed on
                results.removeAllViews();
                for (Places.Place p : all) showResult(p, from);
                if (all.isEmpty()) { TextView t = text(results, 16, SOFT); t.setText("Nothing found"); t.setPadding(dp(18), dp(12), dp(18), dp(12)); }
                resultsScroll.setVisibility(View.VISIBLE);
            });
        });
    }

    /** A link of Google Maps, also without https:// */
    private static String linkIn(String text) {
        String link = GoogleLink.in(text);
        return link != null ? link : GoogleLink.in("https://" + text.trim());
    }

    private TextView showResult(Places.Place p, LatLng from) {
        TextView t = text(results, 16, INK);
        android.text.SpannableStringBuilder s = new android.text.SpannableStringBuilder(p.name + "\n"
                + (from == null ? "" : Route.distance(Route.meters(from.getLatitude(), from.getLongitude(), p.lat, p.lon), GaugeService.miles(this)) + "  \u00b7  ") + p.detail);
        s.setSpan(new android.text.style.ForegroundColorSpan(SOFT), p.name.length(), s.length(), 0);
        s.setSpan(new android.text.style.RelativeSizeSpan(0.85f), p.name.length(), s.length(), 0);
        t.setText(s);
        t.setPadding(dp(18), dp(9), dp(18), dp(9));
        t.setOnClickListener(v -> { hideKeyboard(); search.setText(""); remember(p); choose(p); });
        return t;
    }

    // The last places that were chosen in the search or driven to, the newest first. Only on the phone.

    private List<Places.Place> recent() {
        List<Places.Place> all = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(settings().getString("recent", "[]"));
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
        JSONArray a = new JSONArray();
        try {
            for (Places.Place o : all.subList(0, Math.min(20, all.size()))) a.put(new JSONArray().put(o.name).put(o.detail).put(o.lat).put(o.lon));
        } catch (JSONException e) { throw new IllegalStateException(e); } // a coordinate that is no number
        settings().edit().putString("recent", a.toString()).apply();
    }

    /** With an empty search: a tap chooses the place again, a long press takes it out. */
    private void showRecent() {
        List<Places.Place> all = recent();
        results.removeAllViews();
        Motion.Fix f = GaugeService.fix;
        for (Places.Place p : all)
            showResult(p, f == null ? null : new LatLng(f.lat, f.lon)).setOnLongClickListener(v -> { keep(p, false); showRecent(); return true; });
        if (!all.isEmpty()) {
            TextView t = text(results, 15, SOFT);
            t.setText("Clear the history");
            t.setPadding(dp(18), dp(12), dp(18), dp(14));
            t.setOnClickListener(v -> { settings().edit().remove("recent").apply(); showRecent(); });
        }
        show(resultsScroll, !all.isEmpty());
    }

    private double linkZoom = 15.5; // geo:latitude,longitude?z=zoom

    private void choose(Places.Place p) {
        chosen = p;
        showGoal();
        show(card, p != null);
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
    }

    private void go(Places.Place p) {
        GaugeService s = GaugeService.running;
        if (s == null) { start(null); handler.postDelayed(() -> { if (GaugeService.running != null) go(p); }, 500); return; }
        s.navigate(p.lat, p.lon, p.name);
        if (!p.name.equals("Home")) remember(p);
        chosen = null;
        setFollow(true);
    }

    private void setHome(Places.Place p) {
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
     * geo:latitude,longitude?q=name from other apps. For tests: adb shell am start -n dev.roundgauge.map/.MainActivity
     * --es demo san_francisco (or route, or "off": the real position), and with a geo: address --ez go true to start the navigation
     */
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String route = i.getStringExtra(GaugeService.DEMO);
        start(DEMO_ROUTE.equals(route) || GaugeService.ROUTE.equals(route) ? route : "off".equals(route) ? null : GaugeService.demo);
        Uri u = i.getData();
        String google = GoogleLink.in(Intent.ACTION_SEND.equals(i.getAction()) ? i.getStringExtra(Intent.EXTRA_TEXT) : u == null ? null : u.toString());
        if (google != null) { openGoogle(google); return; }
        if (Intent.ACTION_SEND.equals(i.getAction())) { Toast.makeText(this, "There is no link of Google Maps in this text", Toast.LENGTH_LONG).show(); return; }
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

    /** Not on the finder's thread: a slow network must not stop the search */
    private void openGoogle(String link) {
        Toast.makeText(this, "Opening the link", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            GoogleLink found = null;
            String why = "This link has no place";
            try { found = GoogleLink.open(link); } catch (IOException e) { android.util.Log.w("RoundGauge", "link", e); why = "The link needs the internet"; }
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
        startForegroundService(new Intent(this, GaugeService.class).putExtra(GaugeService.DEMO, d));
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

    @Override protected void onStart() { super.onStart(); view.onStart(); }
    @Override protected void onResume() {
        super.onResume();
        view.onResume();
        showing = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Choreographer.getInstance().postFrameCallback(frame);
    }
    @Override protected void onPause() { super.onPause(); showing = false; view.onPause(); }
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
