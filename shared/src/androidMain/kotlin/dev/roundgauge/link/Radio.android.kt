package dev.roundgauge.link

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import dev.roundgauge.log
import java.util.UUID

@SuppressLint("MissingPermission") // the app asks before it opens the radio
class AndroidRadio(private val context: Context) : Radio {
    private val main = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java).adapter
    private lateinit var events: Radio.Events
    private var gatt: BluetoothGatt? = null
    private var stream: BluetoothGattCharacteristic? = null
    private var scanning = false
    private var room = 20
    private var fast = false

    override val waits = false
    private val allowed get() = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    override val problem get() = if (!allowed) "Bluetooth is not allowed" else if (adapter?.isEnabled == true) null else "Bluetooth is off"

    override fun open(events: Radio.Events) { this.events = events }
    override fun close() = disconnect()

    override fun scan(effort: Radio.Effort) {
        val scanner = adapter?.bluetoothLeScanner ?: return
        stopScan()
        scanning = true
        val mode = when (effort) {
            Radio.Effort.LOW -> ScanSettings.SCAN_MODE_LOW_POWER
            Radio.Effort.NORMAL -> ScanSettings.SCAN_MODE_BALANCED
            Radio.Effort.HIGH -> ScanSettings.SCAN_MODE_LOW_LATENCY
        }
        scanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(Radio.SERVICE)).build()), ScanSettings.Builder().setScanMode(mode).build(), found)
    }

    override fun stopScan() {
        if (!scanning) return
        scanning = false
        adapter?.bluetoothLeScanner?.stopScan(found)
    }

    private val found = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) { main.post { if (scanning) events.found(r.device.address, r.scanRecord?.deviceName, r.rssi) } }
        override fun onScanFailed(code: Int) { main.post { scanning = false; events.closed("Bluetooth scan failed ($code)") } }
    }

    override fun connect(id: String): Boolean {
        stream = null
        gatt = adapter?.getRemoteDevice(id)?.connectGatt(context, false, link, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_2M_MASK, main)
        return gatt != null
    }

    override fun disconnect() {
        main.removeCallbacks(calm)
        fast = false
        stream = null
        gatt?.run { disconnect(); close() }
        gatt = null
    }

    override fun write(packet: ByteArray): Boolean {
        val to = stream ?: return false
        return gatt?.writeCharacteristic(to, packet, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
    }

    /** And a moment longer, for the next large message */
    override fun hurry() {
        main.removeCallbacks(calm)
        main.postDelayed(calm, 5000)
        if (!fast) fast = gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) == true
    }

    private val calm = Runnable { if (gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED) == true) fast = false }

    /** The end of the connection, from this side */
    private fun fail(why: String) {
        disconnect()
        events.closed(why)
    }

    private val link = object : BluetoothGattCallback() { // on the handler's thread, which is the main one
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (g != gatt) return
            if (state != BluetoothProfile.STATE_CONNECTED) return fail("Gauge disconnected")
            events.connected()
            hurry()
            g.requestMtu(517)
        }

        override fun onMtuChanged(g: BluetoothGatt, size: Int, status: Int) {
            if (g != gatt) return
            room = minOf(size, 512) - 3
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g != gatt) return
            val service = g.getService(UUID.fromString(Radio.SERVICE))
            stream = service?.getCharacteristic(UUID.fromString(Radio.STREAM)) ?: return fail(Radio.NO_SERVICE)
            val car = service.getCharacteristic(UUID.fromString(Radio.CAR))
            val on = car?.getDescriptor(LISTEN)
            val listens = on != null && g.setCharacteristicNotification(car, true) &&
                g.writeDescriptor(on, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
            log("car data from the gauge: $listens")
            if (!listens) events.opened(room)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { if (g == gatt) events.opened(room) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { if (g == gatt) events.says(value) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { if (g == gatt) events.wrote(status.takeIf { it != BluetoothGatt.GATT_SUCCESS }) }
    }

    private companion object { val LISTEN: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb") }
}
