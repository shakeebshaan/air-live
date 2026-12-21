package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.io.File
import java.util.UUID

/*
 * 4.11 fork S, the Android side of I3: the strap's own Bluetooth scan (only devices that offer the standard Heart Rate service,
 * the band left out), pairing (its address and name in filesDir/strap/strap.json), its own link (a second BluetoothGatt next to
 * the band's), Heart Rate Measurement notifications and one read of the standard Battery Level. The link is up only while Air
 * Live ticks (on screen, recording, a test, a hold): a minute after the last tick it is closed, so the strap costs nothing in
 * the background. Bluetooth permissions are the ones the band link already asks for (no new permission). Nothing leaves the
 * phone.
 */
@SuppressLint("MissingPermission")
object StrapLink {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    /** A link closes this long after the app's last tick. */
    private const val IDLE_MS = 60_000L
    private const val RETRY_MS = 30_000L
    private const val SCAN_MS = 20_000L

    private var app: Context? = null
    private var dev: StrapDev? = null
    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var band: String? = null
    private var watching = false
    private var lastTry = 0L
    @Volatile private var lastTick = 0L

    fun init(a: Context) {
        if (app != null) return
        app = a
        dev = read(a)
        Out.set { it.copy(strap = it.strap.copy(ready = true, paired = dev)) }
    }

    // ---- the pairing file

    private fun dir(a: Context) = File(a.filesDir, "strap")

    private fun read(a: Context): StrapDev? = try {
        File(dir(a), Strap.FILE).takeIf { it.exists() }?.zText()?.let(Strap::parseDev)
    } catch (_: Exception) {
        null
    }

    private fun write(a: Context, d: StrapDev?) {
        try {
            val f = File(dir(a), Strap.FILE)
            if (d == null) { f.delete(); return }
            dir(a).mkdirs()
            val tmp = File(dir(a), Strap.FILE + ".tmp")
            SafeIo.writeAtomic(f, (Strap.devText(d)).toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    // ---- permissions and the adapter

    private fun has(a: Context, p: String) = a.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun perms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun scanAllowed(a: Context) = perms().all { has(a, it) }
    private fun connectAllowed(a: Context) = Build.VERSION.SDK_INT < 31 || has(a, Manifest.permission.BLUETOOTH_CONNECT)

    private fun adapter(): BluetoothAdapter? = (app?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun note(text: String?) = Out.set { it.copy(strap = it.strap.copy(status = text)) }

    // ---- scan and pair

    fun scan() {
        val a = app ?: return
        if (!scanAllowed(a)) {
            // the band link's own ask (same dialogs)
            Engine.peek()?.hostAskPerms(perms())
            note("Allow Bluetooth for Air Live, then tap Find a strap again.")
            return
        }
        val bt = adapter() ?: return note("This phone has no Bluetooth.")
        if (!bt.isEnabled) return note("Turn Bluetooth on, then tap Find a strap.")
        val sc = bt.bluetoothLeScanner ?: return note("Bluetooth is starting: tap Find a strap again.")
        stopScan()
        band = a.getSharedPreferences("airlive", Context.MODE_PRIVATE).getString("band", null)
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(HeartRate.SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            sc.startScan(listOf(filter), settings, scanCb)
            scanning = true
            Out.app()?.let { Pwr.on(it, PwrPart.SCAN_STRAP) }
        } catch (_: Exception) {
            return note("The scan could not start. Turn Bluetooth off and on, then try again.")
        }
        Out.set { it.copy(strap = it.strap.copy(scanning = true, found = emptyList(), status = null)) }
        main.postDelayed(scanEnd, SCAN_MS)
    }

    private val scanEnd = Runnable {
        stopScan()
        if (Out.state.strap.found.isEmpty()) note("No strap found. Put it on (a chest strap wakes with skin contact), keep it near the phone and try again.")
    }

    fun stopScan() {
        main.removeCallbacks(scanEnd)
        if (scanning) {
            Out.app()?.let { Pwr.off(it, PwrPart.SCAN_STRAP) }
            try { adapter()?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: Exception) {}
            scanning = false
        }
        if (Out.state.strap.scanning) Out.set { it.copy(strap = it.strap.copy(scanning = false)) }
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val name = r.scanRecord?.deviceName ?: (try { r.device.name } catch (_: SecurityException) { null }) ?: "Heart rate sensor"
            val f = StrapSeen(r.device.address, name, r.rssi)
            main.post {
                Out.set { it.copy(strap = it.strap.copy(found = Strap.addFound(it.strap.found, f, band, it.strap.paired?.address))) }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                scanning = false
                Out.set { it.copy(strap = it.strap.copy(scanning = false, status = "The scan failed (code $errorCode). Turn Bluetooth off and on, then try again.")) }
            }
        }
    }

    fun pair(f: StrapSeen) {
        val a = app ?: return
        stopScan()
        close()
        val d = StrapDev(f.address, f.name)
        dev = d
        write(a, d)
        Out.set { it.copy(strap = StrapUi(ready = true, paired = d)) }
        lastTry = 0L
        connect()
    }

    fun forget() {
        stopScan()
        close()
        dev = null
        app?.let { write(it, null) }
        Out.set { it.copy(strap = StrapUi(ready = true)) }
    }

    /** Delete all data removed the folder: let the strap go. */
    fun cleared() {
        stopScan()
        close()
        dev = null
    }

    // ---- the link

    /** The app ticked: link the paired strap if it is not, and watch for the ticks to stop. */
    fun tick(now: Long) {
        lastTick = now
        if (dev != null && gatt == null && now - lastTry >= RETRY_MS) connect()
        if (!watching && gatt != null) {
            watching = true
            main.postDelayed(watch, 15_000)
        }
    }

    private val watch = object : Runnable {
        override fun run() {
            if (gatt == null) { watching = false; return }
            if (System.currentTimeMillis() - lastTick > IDLE_MS) { close(); watching = false; return }
            main.postDelayed(this, 15_000)
        }
    }

    private fun connect() {
        val a = app ?: return
        val d = dev ?: return
        if (gatt != null) return
        lastTry = System.currentTimeMillis()
        if (!connectAllowed(a)) return note("Allow Bluetooth for Air Live to link the strap: tap Find a strap and allow it.")
        val bt = adapter() ?: return
        if (!bt.isEnabled || !BluetoothAdapter.checkBluetoothAddress(d.address)) return
        val device = (try { bt.getRemoteDevice(d.address) } catch (_: Exception) { null }) ?: return
        Out.set { it.copy(strap = it.strap.copy(connecting = true, status = null)) }
        gatt = try { device.connectGatt(a, true, gattCb, BluetoothDevice.TRANSPORT_LE) } catch (_: Exception) { null }
        if (gatt == null) Out.set { it.copy(strap = it.strap.copy(connecting = false)) }
    }

    private fun close() {
        val g = gatt
        gatt = null
        if (g != null) try { g.disconnect(); g.close() } catch (_: Exception) {}
        if (Out.state.strap.linked || Out.state.strap.connecting || Out.state.strap.bpm != null) {
            Out.set { it.copy(strap = it.strap.copy(linked = false, connecting = false, bpm = null, contact = null)) }
        }
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post { if (gatt === g) Out.set { it.copy(strap = it.strap.copy(linked = true, connecting = false, status = null)) } }
                try { g.discoverServices() } catch (_: Exception) {}
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                // autoConnect keeps trying while the link is held; the screens say it is linking
                main.post { if (gatt === g) Out.set { it.copy(strap = it.strap.copy(linked = false, connecting = true, bpm = null)) } }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val hr = g.getService(HeartRate.SERVICE)?.getCharacteristic(HeartRate.MEASUREMENT)
            if (hr == null) {
                main.post { note("Linked, but this device does not share heart rate over the standard service.") }
                return
            }
            if (!subscribe(g, hr)) readBattery(g)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            readBattery(g)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (ch.uuid == BATTERY_LEVEL && status == BluetoothGatt.GATT_SUCCESS) battery(value)
        }

        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            if (ch.uuid == BATTERY_LEVEL && status == BluetoothGatt.GATT_SUCCESS) ch.value?.let { battery(it) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (ch.uuid == HeartRate.MEASUREMENT) packet(value)
        }

        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && ch.uuid == HeartRate.MEASUREMENT) packet(ch.value ?: return)
        }
    }

    private fun subscribe(g: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean = try {
        if (!g.setCharacteristicNotification(ch, true)) false
        else {
            val cccd = ch.getDescriptor(HeartRate.CCCD)
            when {
                cccd == null -> false
                Build.VERSION.SDK_INT >= 33 -> g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                else -> writeOld(g, cccd)
            }
        }
    } catch (_: Exception) {
        false
    }

    @Suppress("DEPRECATION")
    private fun writeOld(g: BluetoothGatt, d: BluetoothGattDescriptor): Boolean {
        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return g.writeDescriptor(d)
    }

    private fun readBattery(g: BluetoothGatt) {
        val c = g.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL) ?: return
        try { g.readCharacteristic(c) } catch (_: Exception) {}
    }

    private fun battery(v: ByteArray) {
        val pct = v.firstOrNull()?.toInt()?.and(0xFF)?.takeIf { it in 0..100 } ?: return
        main.post { Out.set { it.copy(strap = it.strap.copy(battery = pct)) } }
    }

    private fun packet(v: ByteArray) {
        val r = HeartRate.parse(v) ?: return
        val t = System.currentTimeMillis()
        main.post { if (gatt != null) StrapPart.onPacket(t, r) }
    }
}
