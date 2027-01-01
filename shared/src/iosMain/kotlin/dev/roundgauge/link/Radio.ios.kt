package dev.roundgauge.link

import dev.roundgauge.data
import dev.roundgauge.toByteArray
import dev.roundgauge.log
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import platform.CoreBluetooth.*
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSUUID
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/** iOS waits for the gauge without a time limit, and starts the app in the background when it appears. So open it at each start of the app. */
@OptIn(ExperimentalForeignApi::class)
class AppleRadio : Radio {
    private lateinit var events: Radio.Events
    private lateinit var central: CBCentralManager
    private var gauge: CBPeripheral? = null
    private var stream: CBCharacteristic? = null
    private val seen = mutableMapOf<String, CBPeripheral>()

    override val waits = true
    override val problem get() = when (central.state) {
        CBManagerStatePoweredOn -> null
        CBManagerStatePoweredOff -> "Bluetooth is off"
        CBManagerStateUnauthorized -> "Bluetooth is not allowed for this app"
        CBManagerStateUnsupported -> "This device has no Bluetooth LE"
        else -> "Bluetooth starts"
    }

    override fun open(events: Radio.Events) {
        this.events = events
        central = CBCentralManager(link, dispatch_get_main_queue(), mapOf<Any?, Any>(CBCentralManagerOptionRestoreIdentifierKey to "gauge"))
    }

    override fun close() = stopScan()

    override fun scan(effort: Radio.Effort) {
        if (problem != null) return
        val all = effort == Radio.Effort.HIGH // the list for the driver shows how the signal changes
        central.scanForPeripheralsWithServices(listOf(CBUUID.UUIDWithString(Radio.SERVICE)), mapOf<Any?, Any>(CBCentralManagerScanOptionAllowDuplicatesKey to all))
    }

    override fun stopScan() { if (problem == null) central.stopScan() }

    override fun connect(id: String): Boolean {
        if (problem != null) return false
        val p = gauge?.takeIf { it.identifier.UUIDString == id } ?: seen[id]
            ?: central.retrievePeripheralsWithIdentifiers(listOf(NSUUID(id))).firstOrNull() as CBPeripheral? ?: return false
        gauge = p
        p.delegate = link
        if (p.state == CBPeripheralStateConnected) dispatch_async(dispatch_get_main_queue()) { found(p) } // iOS gave it back
        else central.connectPeripheral(p, null)
        return true
    }

    override fun disconnect() {
        val old = gauge ?: return
        gauge = null // what it still says does not matter
        stream = null
        if (problem == null) central.cancelPeripheralConnection(old)
    }

    override fun write(packet: ByteArray): Boolean {
        val to = stream ?: return false
        gauge?.writeValue(packet.data(), to, CBCharacteristicWriteWithResponse) ?: return false
        return true
    }

    override fun hurry() {} // iOS decides

    private fun found(p: CBPeripheral) {
        if (p != gauge) return
        stream = null
        events.connected()
        p.discoverServices(listOf(CBUUID.UUIDWithString(Radio.SERVICE)))
    }

    private fun fail(why: String) {
        disconnect()
        events.closed(why)
    }

    /** iOS keeps only weak references to its delegates */
    private val link = object : NSObject(), CBCentralManagerDelegateProtocol, CBPeripheralDelegateProtocol {
        override fun centralManager(central: CBCentralManager, willRestoreState: Map<Any?, *>) {
            gauge = (willRestoreState[CBCentralManagerRestoredStatePeripheralsKey] as? List<*>)?.firstOrNull() as? CBPeripheral
            gauge?.delegate = this
            log("iOS gave the Bluetooth connection back to the app")
        }

        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            if (problem != null) { gauge = null; stream = null; seen.clear() } // iOS forgets them too
            events.power()
        }

        override fun centralManager(central: CBCentralManager, didDiscoverPeripheral: CBPeripheral, advertisementData: Map<Any?, *>, RSSI: NSNumber) {
            if (RSSI.intValue >= 0) return // 127: not known
            val id = didDiscoverPeripheral.identifier.UUIDString
            seen[id] = didDiscoverPeripheral
            events.found(id, didDiscoverPeripheral.name, RSSI.intValue)
        }

        override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) = found(didConnectPeripheral)

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) {
            log("No connection: ${error?.localizedDescription}")
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 2_000_000_000), dispatch_get_main_queue()) { if (didFailToConnectPeripheral == gauge) fail("No connection") }
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) {
            log("The connection ended: ${error?.localizedDescription}")
            if (didDisconnectPeripheral != gauge) return
            stream = null
            events.closed("Gauge disconnected")
        }

        override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
            if (peripheral != gauge) return
            val service = peripheral.services?.firstOrNull { (it as CBService).UUID == CBUUID.UUIDWithString(Radio.SERVICE) } as CBService? ?: return fail(Radio.NO_SERVICE)
            peripheral.discoverCharacteristics(listOf(Radio.STREAM, Radio.CAR).map(CBUUID::UUIDWithString), service)
        }

        override fun peripheral(peripheral: CBPeripheral, didModifyServices: List<*>) {
            if (peripheral == gauge && didModifyServices.any { (it as CBService).UUID == CBUUID.UUIDWithString(Radio.SERVICE) }) found(peripheral)
        }

        override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) {
            if (peripheral != gauge) return
            fun find(id: String) = didDiscoverCharacteristicsForService.characteristics?.firstOrNull { (it as CBCharacteristic).UUID == CBUUID.UUIDWithString(id) } as CBCharacteristic?
            stream = find(Radio.STREAM) ?: return fail(Radio.NO_SERVICE)
            find(Radio.CAR)?.let { peripheral.setNotifyValue(true, it) }
            events.opened(minOf(peripheral.maximumWriteValueLengthForType(CBCharacteristicWriteWithoutResponse).toInt(), 512))
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didWriteValueForCharacteristic: CBCharacteristic, error: NSError?) {
            if (peripheral == gauge) events.wrote(error?.code?.toInt())
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateNotificationStateForCharacteristic: CBCharacteristic, error: NSError?) {
            if (error != null) log("No data of the car: ${error.localizedDescription}")
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateValueForCharacteristic: CBCharacteristic, error: NSError?) {
            val value: NSData = didUpdateValueForCharacteristic.value ?: return
            if (peripheral == gauge) events.says(value.toByteArray())
        }
    }
}
