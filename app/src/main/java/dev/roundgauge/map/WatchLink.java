package dev.roundgauge.map;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Shows the navigation in Vela Nav on a CMF watch with the patched firmware, only during a route and only when the driver has
 * turned it on. It uses the connection that Nothing X has. All methods run on the handler's thread.
 */
@SuppressLint("MissingPermission") // MainActivity asks before it starts the service
final class WatchLink {
    static volatile String state = ""; // for the menu; empty: no route

    private static final UUID SERVICE_WRITE = uuid("0000fff2-0000-1000-8000-00805f9b34fb"), SERVICE_HEAR = uuid("0000fff1-0000-1000-8000-00805f9b34fb");
    private static final UUID SHELL_WRITE = uuid("77d4ff01-2fe2-2334-0d35-9ccd078f529c"), SHELL_HEAR = uuid("77d4ff02-2fe2-2334-0d35-9ccd078f529c");
    private static final UUID LISTEN = uuid("00002902-0000-1000-8000-00805f9b34fb");
    private static final int NOBODY = -1, TRIES = 3;
    private static final long SECOND = 1000, SILENT = 4000, AGAIN = 5000, GOAL = 20000; // ms
    private static final double NEXT_LINE_M = 3000, NEXT_STREETS_M = 300;

    private final GaugeService context;
    private final Handler handler;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic write;
    private byte[] key; // of the watch. It is not kept: whoever has it can write to the watch
    private String shell = "";
    private VelaNav.Reader reader;
    private boolean writing;    // Android has not finished the last write: another one would fail. The answer may come before that
    private boolean busy;       // a frame waits for its answer
    private int asked;          // what it was
    private byte[] last;        // the frame, to send it again
    private int silent, number, id;
    private int slot = NOBODY;  // of Vela Nav on the watch, when it is open
    private long askedAt, pingAt, goalUntil;
    private Route route;        // null: none
    private Route hopeless;     // the watch does not answer during this one
    private VelaNav.Line line;
    private final ArrayDeque<byte[]> parts = new ArrayDeque<>(), streets = new ArrayDeque<>(); // of the line and of the streets, still to send
    private double streetsFrom; // meters: where the car was for the last streets; NaN: the watch has none
    private long streetsAt;
    private int frame;          // counts the routes
    private byte[] text;
    private boolean news, complete, bye; // a second has gone by; the watch waits for all; the last message is on its way

    WatchLink(GaugeService context, Handler handler) { this.context = context; this.handler = handler; }

    private static UUID uuid(String s) { return UUID.fromString(s); }
    static boolean on(Context c) { return GaugeService.settings(c).getBoolean("watch", false); }

    /** The route that the car drives; null: none */
    void drive(Route r) {
        if (!on(context)) r = null;
        else if (r == null && route != null && route.arrived) { // the watch shows the arrival for a moment
            if (goalUntil == 0) goalUntil = SystemClock.elapsedRealtime() + GOAL;
            return;
        }
        if (r == route || r != null && r == hopeless) return;
        boolean begins = route == null;
        route = r;
        goalUntil = 0;
        if (r == null) { end(); return; }
        frame++;
        noStreets();
        if (slot != NOBODY) sendLine();
        if (!begins) return;
        handler.removeCallbacks(tick);
        handler.post(tick);
        if (gatt == null) open();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (route == null) return;
            if (goalUntil > 0 && SystemClock.elapsedRealtime() > goalUntil) { route = null; goalUntil = 0; end(); return; }
            handler.postDelayed(this, SECOND);
            news = true;
            if (slot != NOBODY && parts.isEmpty() && line.coarse && route.done - line.from > NEXT_LINE_M) sendLine();
            if (slot != NOBODY && parts.isEmpty() && streets.isEmpty() && !(Math.abs(route.done - streetsFrom) < NEXT_STREETS_M)) sendStreets();
            next();
        }
    };

    private void noStreets() { streets.clear(); streetsFrom = Double.NaN; }

    private void sendStreets() {
        List<TileEncoder> squares = context.squares(route, VelaNav.AHEAD_M, VelaNav.REACH_M);
        if (squares == null) return;
        streetsFrom = route.done;
        streetsAt = SystemClock.elapsedRealtime();
        streets.addAll(VelaNav.streets(line, squares, ++id));
    }

    private void sendLine() {
        line = new VelaNav.Line(route);
        parts.clear();
        parts.addAll(line.bodies(++id, frame));
        news = true;
        next();
    }

    private void end() {
        handler.removeCallbacks(tick);
        if (slot == NOBODY) { close(); return; }
        parts.clear();
        noStreets();
        handler.postDelayed(this::endNow, SILENT);
        next();
    }

    private void endNow() { if (route == null) close(); }

    // Bluetooth

    private void open() {
        if (gatt != null || route == null) return;
        BluetoothAdapter a = context.getSystemService(BluetoothManager.class).getAdapter();
        BluetoothDevice watch = null;
        if (a != null && a.isEnabled()) for (BluetoothDevice d : a.getBondedDevices()) if (d.getName() != null && d.getName().startsWith("CMF Watch")) watch = d;
        if (watch == null) {
            state = a == null || !a.isEnabled() ? "Bluetooth is off" : "No CMF watch";
            handler.postDelayed(this::open, AGAIN);
            return;
        }
        state = "Connecting";
        // With "auto" it does not hold up the connection to the gauge when the watch is away
        gatt = watch.connectGatt(context, true, events, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler);
    }

    void close() {
        handler.removeCallbacks(tick);
        route = null;
        forget();
        state = "";
    }

    private void forget() {
        handler.removeCallbacks(noAnswer);
        handler.removeCallbacks(repeat);
        // Nothing X hears the watch over the same connection: do not turn its notifications off
        if (gatt != null) { gatt.disconnect(); gatt.close(); }
        gatt = null;
        write = null;
        key = last = text = null;
        shell = "";
        writing = busy = complete = bye = false;
        slot = NOBODY;
        silent = asked = 0;
        parts.clear();
        noStreets();
    }

    private void drop(String why) {
        Log.i("RoundGauge", "watch: " + why);
        forget();
        if (route == null) { state = ""; return; }
        state = why;
        handler.postDelayed(this::open, AGAIN);
    }

    private boolean hear(BluetoothGatt g, UUID what) {
        BluetoothGattCharacteristic c = find(g, what);
        BluetoothGattDescriptor d = c == null ? null : c.getDescriptor(LISTEN);
        return d != null && g.setCharacteristicNotification(c, true) && g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS;
    }

    private static BluetoothGattCharacteristic find(BluetoothGatt g, UUID what) {
        for (BluetoothGattService s : g.getServices()) if (s.getCharacteristic(what) != null) return s.getCharacteristic(what);
        return null;
    }

    private boolean put(BluetoothGattCharacteristic c, byte[] data) {
        return writing = c != null && gatt.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS;
    }

    private final BluetoothGattCallback events = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int now) {
            if (g != gatt) return;
            if (now != BluetoothProfile.STATE_CONNECTED) { drop("Watch disconnected"); return; }
            handler.postDelayed(noAnswer, 3 * SILENT); // until it has told its key
            g.requestMtu(517);
        }
        @Override public void onMtuChanged(BluetoothGatt g, int size, int status) { if (g == gatt && write == null) g.discoverServices(); }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g != gatt) return;
            write = find(g, SERVICE_WRITE);
            if (write == null || !hear(g, SERVICE_HEAR)) drop("Not a watch for Vela Nav");
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (g != gatt) return;
            boolean first = d.getCharacteristic().getUuid().equals(SERVICE_HEAR);
            if (status != BluetoothGatt.GATT_SUCCESS || !(first ? hear(g, SHELL_HEAR) : put(find(g, SHELL_WRITE), "AT GETSECRET\r\n".getBytes(StandardCharsets.US_ASCII)))) drop("Bluetooth write failed");
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (g != gatt) return;
            if (status != BluetoothGatt.GATT_SUCCESS) { drop("Bluetooth write failed"); return; }
            writing = false;
            next();
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            if (g != gatt) return;
            if (key != null) {
                if (c.getUuid().equals(SERVICE_HEAR)) for (VelaNav.Frame f : reader.read(key, value)) if (gatt != null) heard(f.what(), f.data());
            } else if (c.getUuid().equals(SHELL_HEAR)) {
                shell += new String(value, StandardCharsets.US_ASCII);
                key = VelaNav.key(shell);
                if (key == null) return;
                shell = "";
                reader = new VelaNav.Reader();
                pingAt = 0;
                next();
            }
        }
    };

    // Messages, one at a time: the watch answers each

    private void next() {
        if (busy || writing || key == null) return;
        long now = SystemClock.elapsedRealtime();
        if (slot == NOBODY) { // from the first one on the watch tells when Vela Nav opens
            if (now < pingAt) return;
            pingAt = now + AGAIN;
            ask(VelaNav.PING, new byte[1]);
            return;
        }
        byte[] body = null;
        if (route == null) { body = VelaNav.end(); bye = true; }
        else if (!parts.isEmpty()) body = parts.poll();
        else {
            byte[] t = VelaNav.text(route);
            if (!Arrays.equals(t, text)) body = text = t;
            else if (news) {
                news = false;
                body = state();
            } else if (!streets.isEmpty()) { // last: the car must not wait for them
                body = streets.poll();
                if (streets.isEmpty()) Log.i("RoundGauge", "watch: streets sent in " + (now - streetsAt) + " ms");
            }
        }
        if (body == null) return;
        byte[] m = VelaNav.message(number++, body), all = new byte[m.length + 1];
        all[0] = (byte) slot;
        System.arraycopy(m, 0, all, 1, m.length);
        ask(VelaNav.MESSAGE, all);
    }

    private byte[] state() {
        Motion.Fix f = GaugeService.fix;
        boolean miles = GaugeService.miles(context), all = complete;
        complete = false;
        int limit = miles ? (int) Math.round(GaugeService.limit / 1.609344 / 5) * 5 : GaugeService.limit;
        // A parked car may stand beside the road: it is not lost
        return VelaNav.state(line, f == null ? route.onLat : f.lat, f == null ? route.onLon : f.lon, f == null ? route.onBearing : f.bearing,
                f != null && GaugeService.sure(), !route.near && f != null && f.speed > 2, limit, miles, DateFormat.is24HourFormat(context), all);
    }

    private void ask(int what, byte[] data) {
        asked = what;
        last = VelaNav.frame(key, what, data);
        repeat.run();
    }

    private final Runnable repeat = new Runnable() {
        @Override public void run() {
            busy = true;
            handler.removeCallbacks(noAnswer);
            handler.postDelayed(noAnswer, SILENT);
            if (!put(write, last)) drop("Bluetooth write failed");
        }
    };

    private final Runnable noAnswer = new Runnable() {
        @Override public void run() {
            busy = false;
            if (asked == VelaNav.PING && ++silent >= TRIES) { // no patched firmware: do not try again before there is another route
                Log.i("RoundGauge", "watch: no answer to a ping");
                hopeless = route;
                close();
                state = "Needs the patched firmware";
            } else if (asked != VelaNav.PING) drop("The watch does not answer");
        }
    };

    private void heard(int what, byte[] data) {
        if (what == VelaNav.FROM_APP) {
            if (data.length > 2 && Arrays.equals(data, 2, data.length, VelaNav.ASKS, 0, VelaNav.ASKS.length)) wanted(data[1]);
            return;
        }
        if (!busy || what != asked + VelaNav.ANSWER || data.length == 0) return;
        handler.removeCallbacks(noAnswer);
        silent = 0;
        if (asked == VelaNav.PING) { if (slot == NOBODY) state = "Open Vela Nav"; }
        else if (bye) { close(); return; }
        else if (data[0] == VelaNav.FULL || data[0] == VelaNav.PAUSED) { handler.postDelayed(repeat, data[0] == VelaNav.FULL ? 200 : SECOND); return; }
        else if (data[0] == VelaNav.NO_APP) { slot = NOBODY; parts.clear(); noStreets(); state = "Open Vela Nav"; }
        else if (data[0] != VelaNav.OK) Log.w("RoundGauge", "watch: refused a message, " + data[0]);
        busy = false;
        next();
    }

    /** Vela Nav has opened, or missed something. It asks again each 3 s until it has all: do not begin again for that */
    private void wanted(int from) {
        long now = SystemClock.elapsedRealtime();
        boolean waits = from == slot && complete && now - askedAt > 2500;
        askedAt = now;
        if (waits || route == null) return;
        if (slot != from) Log.i("RoundGauge", "watch: Vela Nav asks, slot " + from);
        slot = from;
        state = "Shown";
        text = null;
        complete = true;
        noStreets();
        sendLine();
    }
}
