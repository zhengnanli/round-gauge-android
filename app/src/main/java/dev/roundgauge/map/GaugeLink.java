package dev.roundgauge.map;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;

/** Bluetooth to the gauge; the protocol is in main/phone_link.h of the gauge. All methods run on the handler's thread. */
@SuppressLint("MissingPermission") // MainActivity asks before it starts the service
final class GaugeLink {
    interface Listener { void linkChanged(String state, boolean ready); void tileSent(long key); void tilesLost(); void tileOnCard(long key, boolean there); void carSays(byte[] data); void gaugesNear(List<Near> all); }

    /** A gauge that the driver may pair. seen: elapsedRealtime */
    record Near(String address, String name, int rssi, long seen) {}

    private static final UUID SERVICE = UUID.fromString("7d9a0001-52b1-4c5e-9a43-6f1b0c2e8d10");
    private static final UUID STREAM = UUID.fromString("7d9a0002-52b1-4c5e-9a43-6f1b0c2e8d10");
    private static final UUID CAR = UUID.fromString("7d9a0003-52b1-4c5e-9a43-6f1b0c2e8d10"), LISTEN = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int FIRST = 0x40, LAST = 0x80, ASK = 6, PAIR = 19, UNPAIR = 20;
    private static final int WAIT = 0x9A, CLOSED = 0x9C; // pair_answer_t in main/pairing.h of the gauge
    private static final String NONE = "No gauge is paired";

    private final Context context;
    private final Handler handler;
    private final Listener listener;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic stream;
    private boolean closed, scanning, busy, resting, fast;
    // The gauge of this phone: its address, NOBODY after the driver has unpaired it, or null before the first one: then the
    // app takes the one that it finds, as its older versions did, and the gauge asks the driver.
    private static final String NOBODY = "";
    private String mine;
    private boolean paired;   // the gauge has said so. An older one never does
    private boolean accepted; // this connection
    private boolean greeting, leaving; // PAIR or UNPAIR is on its way
    private boolean looking;  // for all gauges, to show them to the driver
    private final Map<String, Near> near = new HashMap<>();
    private int mtu = 23;
    // Small messages: only the newest of each type matters. Large ones wait in line.
    private final Map<Integer, byte[]> small = new LinkedHashMap<>();
    private static final class Large { int type; long key; byte[] data; int at; }
    private final ArrayDeque<Large> large = new ArrayDeque<>();
    private Large finishing;
    private final ArrayDeque<Long> questions = new ArrayDeque<>(); // is this tile on the SD card of the gauge?
    private Long asked;

    GaugeLink(Context context, Handler handler, Listener listener) {
        this.context = context;
        this.handler = handler;
        this.listener = listener;
        mine = settings().getString("gauge", null);
        paired = settings().getBoolean("gaugePaired", false);
    }

    private SharedPreferences settings() { return GaugeService.settings(context); }

    /** Whether the driver can unpair one */
    static boolean known(Context c) { return !GaugeService.settings(c).getString("gauge", NOBODY).equals(NOBODY); }

    private void keep() {
        SharedPreferences.Editor e = settings().edit().putBoolean("gaugePaired", paired);
        (mine == null ? e.remove("gauge") : e.putString("gauge", mine)).apply();
    }

    /** While the page with the gauges is open */
    void look(boolean on) {
        if (on && !NOBODY.equals(mine) && gatt != null) return; // it has one, or tries it now
        if (on == looking) return;
        looking = on;
        near.clear();
        listener.gaugesNear(List.of());
        stopScan();
        open();
    }

    /** The driver chose this one. The gauge asks for a tap too. */
    void pair(String address) {
        look(false);
        mine = address;
        paired = false;
        BluetoothAdapter a = context.getSystemService(BluetoothManager.class).getAdapter();
        if (closed || a == null || !a.isEnabled()) return;
        stopScan();
        connect(a.getRemoteDevice(address));
    }

    void unpair() {
        final boolean tell = accepted && !leaving;
        mine = NOBODY;
        paired = false;
        keep();
        if (!tell) { drop(NONE); return; }
        small.clear();
        large.clear();
        questions.clear();
        small.put(UNPAIR, new byte[0]);
        next();
    }

    /** The gauge does not take this phone: do not come back by itself */
    private void refused(String why) {
        mine = NOBODY;
        paired = false;
        keep();
        drop(why);
    }

    /** The key of this phone, the same for all gauges: they know the phone by it */
    private byte[] key() {
        byte[] k = Base64.decode(settings().getString("phoneKey", ""), Base64.NO_WRAP);
        if (k.length == 16) return k;
        k = new byte[16];
        new SecureRandom().nextBytes(k);
        settings().edit().putString("phoneKey", Base64.encodeToString(k, Base64.NO_WRAP)).apply();
        return k;
    }

    private void greet() {
        String name = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
        if (name == null || !name.matches("[ -~]+")) name = android.os.Build.MODEL; // the gauge has ASCII letters only
        byte[] n = name.getBytes(StandardCharsets.US_ASCII), all = new byte[18 + Math.min(n.length, Math.min(23, Math.max(0, mtu - 22)))];
        all[0] = (byte) (paired ? 0 : 1);
        System.arraycopy(key(), 0, all, 1, 16);
        System.arraycopy(n, 0, all, 17, all.length - 18);
        greeting = busy = write(packet(PAIR | FIRST | LAST, all, 0, all.length));
        if (!busy) drop("Bluetooth write failed");
    }

    private void answered(int status) {
        if (status == BluetoothGatt.GATT_SUCCESS) accept();
        else if (status == WAIT) listener.linkChanged("Tap \"Pair\" on the gauge", false);
        else if (status == CLOSED) refused("The gauge has another phone. On the gauge, open Settings, Phone. Then pair it here.");
        else refused(paired ? "The gauge has unpaired this phone" : "The gauge did not take this phone");
    }

    private void accept() {
        if (accepted) return;
        accepted = true;
        keep();
        listener.linkChanged("Connected to the gauge", true);
    }

    boolean ready() { return accepted; }
    int waiting() { return large.size(); }

    void send(int type, byte[] data) {
        if (!ready()) return;
        if (data.length + 1 <= mtu - 3) small.put(type, data);
        else sendLarge(type, 0, data);
        next();
    }

    void sendLarge(int type, long key, byte[] data) {
        if (!ready()) return;
        Large l = new Large();
        hurry();
        l.type = type;
        l.key = key;
        l.data = new byte[data.length + 4];
        for (int i = 0; i < 4; i++) l.data[i] = (byte) (data.length >> 8 * i);
        System.arraycopy(data, 0, l.data, 4, data.length);
        // An arrow goes before the tiles that have not begun.
        if (key == 0 && !large.isEmpty() && large.peek().at == 0) large.addFirst(l);
        else if (key == 0 && !large.isEmpty()) { Large now = large.poll(); large.addFirst(l); large.addFirst(now); }
        else large.add(l);
        next();
    }

    /** A quick connection costs both sides battery: only for the large messages, and a moment longer for the next one */
    private void hurry() {
        handler.removeCallbacks(calm);
        handler.postDelayed(calm, 5000);
        if (!fast) fast = gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
    }

    private final Runnable calm = new Runnable() {
        @Override public void run() {
            if (gatt == null) return;
            if (!large.isEmpty()) handler.postDelayed(this, 5000);
            else if (gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)) fast = false;
        }
    };

    /** While the car is parked, a slower search for the gauge is enough */
    void rest(boolean yes) {
        if (yes == resting) return;
        resting = yes;
        if (scanning && !closed) { stopScan(); open(); }
    }

    void ask(long key) {
        if (!ready()) return;
        questions.add(key);
        next();
    }

    private void next() {
        if (busy || !ready()) return;
        byte[] packet;
        finishing = null;
        if (!small.isEmpty()) {
            Map.Entry<Integer, byte[]> e = small.entrySet().iterator().next();
            small.remove(e.getKey());
            leaving = e.getKey() == UNPAIR;
            packet = packet(e.getKey() | FIRST | LAST, e.getValue(), 0, e.getValue().length);
        } else if (!questions.isEmpty()) {
            asked = questions.poll();
            int x = (int) (asked >> 32), y = (int) (long) asked;
            packet = packet(ASK | FIRST | LAST, new byte[]{(byte) x, (byte) (x >> 8), (byte) y, (byte) (y >> 8)}, 0, 4);
        } else if (!large.isEmpty()) {
            Large l = large.peek();
            int n = Math.min(mtu - 4, l.data.length - l.at), flags = l.type | (l.at == 0 ? FIRST : 0);
            if (l.at + n == l.data.length) { flags |= LAST; large.poll(); finishing = l; }
            packet = packet(flags, l.data, l.at, n);
            l.at += n;
        } else return;
        busy = write(packet);
        if (!busy) drop("Bluetooth write failed");
    }

    private boolean write(byte[] packet) { return gatt.writeCharacteristic(stream, packet, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS; }

    private static byte[] packet(int flags, byte[] data, int from, int n) {
        byte[] p = new byte[n + 1];
        p[0] = (byte) flags;
        System.arraycopy(data, from, p, 1, n);
        return p;
    }

    void open() {
        if (closed || scanning || gatt != null) return;
        if (NOBODY.equals(mine) && !looking) { listener.linkChanged(NONE, false); return; }
        BluetoothAdapter a = context.getSystemService(BluetoothManager.class).getAdapter();
        if (a == null || !a.isEnabled()) {
            listener.linkChanged("Bluetooth is off", false);
            handler.postDelayed(this::open, 5000);
            return;
        }
        scanning = true;
        if (!looking) listener.linkChanged("Looking for the gauge", false); // else the page keeps the last problem
        a.getBluetoothLeScanner().startScan(
                List.of(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build()),
                new ScanSettings.Builder().setScanMode(looking ? ScanSettings.SCAN_MODE_LOW_LATENCY : resting ? ScanSettings.SCAN_MODE_LOW_POWER : ScanSettings.SCAN_MODE_BALANCED).build(), scan);
    }

    void close() {
        closed = true;
        handler.removeCallbacks(calm);
        stopScan();
        if (gatt != null) { gatt.disconnect(); gatt.close(); gatt = null; }
        stream = null;
        accepted = false;
    }

    private void stopScan() {
        if (!scanning) return;
        scanning = false;
        BluetoothLeScanner s = context.getSystemService(BluetoothManager.class).getAdapter().getBluetoothLeScanner();
        if (s != null) s.stopScan(scan);
    }

    private void drop(String why) {
        if (gatt != null) { gatt.disconnect(); gatt.close(); }
        gatt = null;
        stream = null;
        busy = fast = accepted = greeting = leaving = false;
        handler.removeCallbacks(calm);
        small.clear();
        large.clear();
        questions.clear();
        asked = null;
        listener.linkChanged(why, false);
        if (!closed && (looking || !NOBODY.equals(mine))) handler.postDelayed(this::open, 2000);
    }

    private void connect(BluetoothDevice d) {
        listener.linkChanged("Connecting", false);
        gatt = d.connectGatt(context, false, events, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_2M_MASK, handler);
    }

    private final ScanCallback scan = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) {
            handler.post(() -> {
                if (!scanning || closed) return;
                final String address = r.getDevice().getAddress();
                if (looking) {
                    String name = r.getScanRecord() == null ? null : r.getScanRecord().getDeviceName();
                    near.put(address, new Near(address, name == null ? "Round Gauge" : name, r.getRssi(), SystemClock.elapsedRealtime()));
                    List<Near> all = new ArrayList<>(near.values());
                    all.sort(Comparator.comparingInt(Near::rssi).reversed());
                    listener.gaugesNear(all);
                    return;
                }
                if (mine != null && !mine.equals(address)) return; // the gauge of another car
                mine = address;
                stopScan();
                connect(r.getDevice());
            });
        }
        @Override public void onScanFailed(int code) {
            handler.post(() -> { scanning = false; listener.linkChanged("Bluetooth scan failed (" + code + ")", false); handler.postDelayed(GaugeLink.this::open, 10000); });
        }
    };

    private final BluetoothGattCallback events = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            if (g != gatt) return;
            if (state == BluetoothProfile.STATE_CONNECTED) {
                hurry();
                g.requestMtu(517);
            } else drop(NOBODY.equals(mine) ? NONE : "Gauge disconnected");
        }
        @Override public void onMtuChanged(BluetoothGatt g, int size, int status) {
            if (g != gatt) return;
            mtu = Math.min(size, 512);
            g.discoverServices();
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g != gatt) return;
            BluetoothGattService s = g.getService(SERVICE);
            stream = s == null ? null : s.getCharacteristic(STREAM);
            if (stream == null) drop("The gauge has no map service");
            else {
                // The data of the car; an older gauge does not have them
                BluetoothGattCharacteristic car = s.getCharacteristic(CAR);
                BluetoothGattDescriptor on = car == null ? null : car.getDescriptor(LISTEN);
                busy = on != null && g.setCharacteristicNotification(car, true)
                        && g.writeDescriptor(on, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS;
                android.util.Log.i("RoundGauge", "car data from the gauge: " + busy);
                if (!busy) greet();
            }
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (g != gatt) return;
            busy = false;
            greet();
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            if (g != gatt || leaving) return;
            if (value.length == 2 && value[0] == 6) {
                if (value[1] == 0) { refused(accepted ? "The gauge has unpaired this phone" : "Nobody tapped \"Pair\" on the gauge"); return; }
                if (!paired) { paired = true; keep(); }
                accept();
            } else if (accepted) listener.carSays(value);
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (g != gatt) return;
            busy = false;
            if (leaving) { drop(NONE); return; }
            if (greeting) {
                greeting = false;
                answered(status);
                next();
                return;
            }
            if (asked != null) { // an error is the answer "no"
                long key = asked;
                asked = null;
                listener.tileOnCard(key, status == BluetoothGatt.GATT_SUCCESS);
                next();
                return;
            }
            if (status != BluetoothGatt.GATT_SUCCESS) { // the gauge is behind or lost its place
                large.clear();
                finishing = null;
                listener.tilesLost();
            } else if (finishing != null && finishing.key != 0) listener.tileSent(finishing.key);
            next();
        }
    };
}
