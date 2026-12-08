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
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale

/**
 * 3.0: everything live, in one place that outlives the screen: the band link (2.0's auto-connect, unchanged), the
 * phone's GPS and motion sensors, the Record log and track, heart zones and the recovery test. 2.0 kept this inside the
 * screen (MainActivity), so it stopped when the screen went off; now the screen only shows it, and while Record is on
 * [RecordService] keeps the process running with the screen off. Holds the application context only.
 */
@SuppressLint("MissingPermission") // every Bluetooth, location and activity call is behind a permission check
class Engine private constructor(private val app: Context) : Actions {

    /** What only a screen can do: permission dialogs and opening other apps. */
    interface Host {
        fun askPerms(perms: Array<String>)
        fun askHealth(perms: Set<String>)
        fun open(i: Intent)
        /** 4.0: Android would explain the permission first (refused once; it will still ask). */
        fun rationale(perm: String): Boolean = false
        fun meter(on: Boolean) {}
        fun page(name: String) {}
    }

    companion object {
        @SuppressLint("StaticFieldLeak") // the application context, never a screen
        @Volatile private var one: Engine? = null

        fun get(ctx: Context): Engine = one ?: synchronized(this) { one ?: Engine(ctx.applicationContext).also { one = it } }
        fun peek(): Engine? = one

        const val BURN_PAGE = 2
        const val MOVE_PAGE = 3
        const val MAP_PAGE = 4
        const val PLACES_PAGE = 5
        const val PHONE_PAGE = 9
        val PAGES = listOf("LIVE", "YOU", "BURN", "MOVE", "MAP", "PLACES", "DAY", "SLEEP", "TRENDS", "PHONE", "DATA")

        /** The phone's step counter readings kept by the app (read only; for the nudges with the app closed). */
        fun loadCounter(ctx: Context): List<CounterSample> = try {
            File(ctx.filesDir, "phonesteps.csv").takeIf { it.exists() }?.readLines()?.mapNotNull(CounterSample::parse).orEmpty()
        } catch (_: Exception) { emptyList() }
    }

    var host: Host? = null
    var ui by mutableStateOf(UiState())
        private set

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var visible = false

    // Bluetooth
    private val devices = HashMap<String, BluetoothDevice>()
    private val found = LinkedHashMap<String, Found>()
    private var gatt: BluetoothGatt? = null
    private var wanted: BluetoothDevice? = null
    private var lastHrAt = 0L
    private var lastRscAt = 0L

    // 2.0: connect to the band by itself
    private val prefs = app.getSharedPreferences("airlive", Context.MODE_PRIVATE)
    private var userStopped = false
    private var autoScan = false
    private var connectedAt = 0L
    private var lockedThisLink = false
    private var lastAutoAt = 0L
    private var sounds: Sounds? = null
    private fun snd(): Sounds? = try { sounds ?: Sounds(app).also { sounds = it } } catch (_: Exception) { null }

    // One Bluetooth request at a time: Android drops a read or subscribe sent while another is pending.
    private val ops = ArrayDeque<() -> Boolean>()
    private var opRunning = false

    // Band history from Health Connect
    private val health = HealthReader(app)
    private var historyJob: Job? = null
    private var historyAt = 0L

    // 3.1: the app's own day history (app-private, never uploaded) and the insights worked out from it
    private val archive = Archive(File(app.filesDir, "history"))
    private var archiveJob: Job? = null
    private var archivedSlowAt: Instant? = null
    private var insJob: Job? = null
    private var insAgain = false

    // Phone location (the band has no GPS)
    private var lastGpsAt = 0L
    private var fixAt = 0L
    private var locationOn = false

    // Record: 2.0's CSV log (Share log) and 3.0's track (app-private, for the MAP page)
    private var log: BufferedWriter? = null
    private var logFile: File? = null
    private val rrSinceTick = ArrayList<Int>()
    private var trackOut: BufferedWriter? = null
    private var recordAt = 0L
    private var splitsDone = 0

    // 3.0: zones, recovery, phone motion and steps, what the wearer is doing
    private val zoneSecs = IntArray(6)
    private val recovery = RecoveryDetector()
    private val sm = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val motion = MotionFeed()
    val tiles by lazy { TileStore(app) }
    private var page = 0
    private var motionOn = false
    private var stepsOn = false
    private val cadence = Cadence()
    private var counter: CounterSample? = null
    private var counterSamples = ArrayList<CounterSample>()
    private var doingStarted = false
    private var lastGuess: Doing? = null
    private var tickN = 0L

    // 3.2: fat loss (L1-L14, C7, C13, A8), every day's trail (D26) and places (D5-D25), what the phone knows (E1-E18)
    val burn = BurnCtl(app, { ui }, { ui = ui.copy(burn = it) }, { if (ui.settings.sounds) snd() else null }, { recompute() }) // 4.0: rep ticks and chimes only with Sounds on
    val trails = TrailCtl(app, this)
    val phoneCtl = PhoneCtl(app, this)

    // 4.0: Setup and Settings > Permissions (the permission state of the phone), appearance and sound
    val setupCtl = SetupCtl(app, this, health, scope)
    private val dndChange = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { DndLog.sample(app) }
    }

    // 3.4: all the history (M1-M10): the read-back, change notes, back-dated scores, rollups, the past day, the frame meter
    val hist = HistCtl(app, archive, health, scope, { ui }, { ui = ui.copy(hist = it) }, { ui.history?.source ?: prefs.getString("bandSource", null) })

    init {
        val start = System.currentTimeMillis()
        ui = ui.copy(
            age = prefs.getInt("age", 0).takeIf { it > 0 },
            restTyped = prefs.getInt("restTyped", 0).takeIf { it > 0 },
            noMap = prefs.getBoolean("noMap", false),
            zonesAsked = prefs.getBoolean("zonesAsked", false),
            sleepNeed = prefs.getInt("sleepNeed", 480),
            installedAt = installDay(),
            sessionFrom = start,
            hasStepSensor = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null || sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null,
            hasGyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null,
        )
        ui = ui.copy(burn = burn.load(), trail = trails.load(), phone = phoneCtl.load(), setup = setupCtl.load(),
            settings = AppSettings.parse(prefs.getString("settings", null)))
        Nudges.arm(app)
        // 4.0 E13: Do Not Disturb read from the system's own filter (no notification access): changes while the app runs
        ContextCompat.registerReceiver(app, dndChange, IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        DndLog.sample(app)
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                archive.load()
                Loaded(loadRecoveries(), loadSessions(), Doings.load(app), loadCounter())
            }
            counterSamples = ArrayList(loaded.counter)
            ui = ui.copy(recoveries = loaded.recoveries, sessions = loaded.sessions, marks = loaded.marks)
            showSession(null)
            recompute()
            hist.onLoaded()
        }
    }

    private class Loaded(val recoveries: List<RecoveryResult>, val sessions: List<SessionMeta>, val marks: List<DoingMark>, val counter: List<CounterSample>)

    // ---------------------------------------------------------------- the screen comes and goes

    fun onVisible() {
        visible = true
        startLocation()
        refreshHistory()
        main.removeCallbacks(tick)
        main.post(tick)
        registerBt()
        main.postDelayed({ autoStart() }, 600)
        if (heartNowOpen && ui.settings.heartSound) { main.removeCallbacks(beatLoop); main.post(beatLoop) }
        updateSensors()
        startDoing()
        ui = ui.copy(stepsAllowed = Doings.allowed(app))
        burn.onVisible(true)
        trails.onVisible(true)
        phoneCtl.onVisible(true)
    }

    fun onHidden() {
        visible = false
        main.removeCallbacks(beatLoop)
        if (!ui.recording) quiet()
        updateSensors()
        log?.flush()
        burn.onVisible(false)
        trails.onVisible(false)
        phoneCtl.onVisible(false)
        scope.launch { try { hist.scheduleBackground(health.backgroundAllowed()) } catch (_: Exception) {} }
    }

    /** The app is on screen (the trail and phone controllers ask). */
    fun isVisible() = visible
    fun hostOpen(i: Intent) = host?.open(i)
    fun hostAskPerms(p: Array<String>) = host?.askPerms(p)
    fun hostAskHealth(p: Set<String>) = host?.askHealth(p)
    fun hostRationale(p: String) = host?.rationale(p) ?: false
    /** 4.0: open a Settings screen; false when this phone has nothing for the intent (the guide tries the next link). */
    fun hostTryOpen(i: Intent): Boolean = host?.let { h -> try { h.open(i); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false } } ?: false
    fun setSetup(v: SetupUi) { ui = ui.copy(setup = v) }
    fun setTrail(t: TrailUi) { ui = ui.copy(trail = t) }
    fun minutesRange(from: LocalDate, to: LocalDate): Map<LocalDate, Minutes> = archive.minutesRange(from, to)
    fun dayRecs(): List<DayRec> = archive.days()
    fun sound(): Sounds? = if (ui.settings.sounds) snd() else null
    fun addSessions(m: List<SessionMeta>) { if (m.isNotEmpty()) ui = ui.copy(sessions = (ui.sessions + m).distinctBy { it.start }.sortedByDescending { it.start }) }
    fun setPhone(p: PhoneUi) { ui = ui.copy(phone = p) }
    fun again() = recompute()

    /** A notification (circuit hour, still alert, a meeting's calm) opened the app: show its page. */
    fun openFrom(action: String?) {
        val page = when (action) {
            Nudges.OPEN_CIRCUIT, Nudges.OPEN_BURN -> BURN_PAGE
            Nudges.OPEN_CALM, Nudges.OPEN_PHONE -> PHONE_PAGE
            Nudges.OPEN_MAP -> MAP_PAGE
            TrailService.OPEN -> PLACES_PAGE
            else -> return
        }
        ui = ui.copy(goPage = page, goNonce = ui.goNonce + 1)
        if (action == Nudges.OPEN_CIRCUIT) burn.cmd(BurnCmd.Start) { host?.askHealth(it) }
        if (action == Nudges.OPEN_CALM) phoneCtl.cmd(PhoneCmd.Breathe)
    }

    /** The still alert's snooze came from the notification. */
    fun onNudgeSettings() = main.post { burn.reloadSettings() }

    override fun burn(c: BurnCmd) = burn.cmd(c) { host?.askHealth(it) }
    override fun trail(c: TrailCmd) = trails.cmd(c)
    override fun phone(c: PhoneCmd) = phoneCtl.cmd(c)
    override fun hist(c: HistCmd) {
        hist.cmd(c) { allowOlder() }
        if (c is HistCmd.ViewDay) trails.cmd(TrailCmd.Day(c.date ?: LocalDate.now()))
        if (c is HistCmd.Meter) host?.meter(c.on)
        // the frame meter files the history view's frames under its own name
        if (c is HistCmd.Open) host?.page("HISTORY")
        if (c is HistCmd.Close) host?.page(PAGES.getOrElse(page) { "?" })
    }

    /** 3.4 M1: the read-back carried on by the background job; true = more to read (the job asks to run again). */
    suspend fun backgroundFill(): Boolean {
        val src = prefs.getString("bandSource", null) ?: return false
        if (health.backgroundAllowed() != true || health.historyAllowed() != true) return false
        withContext(Dispatchers.IO) { archive.load() }
        val s0 = hist.state() ?: Backfill.start(LocalDate.now())
        if (s0.done) return false
        val s = withContext(Dispatchers.IO) { hist.runMonths(src, s0, 24) { true } }
        hist.afterArchive()
        return !s.done
    }

    /** Off screen and not recording: stop what 2.0 stopped when the screen went away (the band link stays, as in 2.0). */
    private fun quiet() {
        stopLocation()
        main.removeCallbacks(tick)
        unregisterBt()
    }

    /** The screen was closed for good (not a rotation) and nothing is recording: let go of the band, as 2.0 did. */
    fun closeIfIdle() {
        if (ui.recording || visible) return
        stopScan()
        wanted = null
        gatt?.close()
        gatt = null
        closeLog()
        main.removeCallbacksAndMessages(null)
        try { sounds?.release() } catch (_: Exception) {}
        sounds = null
        updateSensors()
        burn.close()
        ui = ui.copy(device = null, connected = false, scanning = false, found = emptyList(), bpm = null, hrStaleS = 0, status = UiState().status)
    }

    private var btRegistered = false
    private fun registerBt() {
        if (btRegistered) return
        ContextCompat.registerReceiver(app, btState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        btRegistered = true
    }

    private fun unregisterBt() {
        if (!btRegistered) return
        try { app.unregisterReceiver(btState) } catch (_: Exception) {}
        btRegistered = false
    }

    fun neededPerms(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        // 3.0: steps a minute, phone steps, what the wearer is doing (C2-C4) and the recording notification (H1)
        if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun has(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothAllowed() =
        if (Build.VERSION.SDK_INT >= 31) has(Manifest.permission.BLUETOOTH_SCAN) && has(Manifest.permission.BLUETOOTH_CONNECT)
        else has(Manifest.permission.ACCESS_FINE_LOCATION)

    fun btConnectAllowed() = Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT)
    fun locationAllowed() = has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)

    /** The answer to the permission dialogs. */
    fun onPerms() {
        setupCtl.onPerms()
        startLocation()
        ui = ui.copy(stepsAllowed = Doings.allowed(app))
        updateSensors()
        startDoing()
        if (!bluetoothAllowed()) status("Bluetooth permission is off: allow Nearby devices for Air Live, then tap Connect")
        else autoStart()
    }

    fun onHealthAnswer() {
        setupCtl.onHealth()
        health.forget() // new permissions: fetch the 30-day history and workouts again now
        refreshHistory()
    }

    private fun status(text: String) {
        ui = ui.copy(status = text)
    }

    // ---------------------------------------------------------------- Bluetooth heart rate (2.0, unchanged)

    private val adapter: BluetoothAdapter?
        get() = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    override fun scan() {
        if (ui.scanning) return
        userStopped = false
        if (!bluetoothAllowed()) {
            hostAskPerms(neededPerms().toTypedArray())
            return
        }
        val bt = adapter ?: return status("This phone has no Bluetooth")
        if (!bt.isEnabled) {
            status("Turn Bluetooth on, then tap Scan")
            try { host?.open(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (_: Exception) {}
            return
        }
        val scanner = bt.bluetoothLeScanner ?: return status("Bluetooth is starting, tap Scan again")
        found.clear()
        devices.clear()
        sawAdvert = false
        addPairedBands(bt)
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val locationOn = Build.VERSION.SDK_INT < 28 || lm.isLocationEnabled
        ui = ui.copy(
            scanning = true,
            found = sortedFound(),
            status = if (!locationOn) "Location is off. Many phones find no Bluetooth band with it off: turn Location on, then Scan again."
            else if (found.isNotEmpty()) "Tap your band to connect. Still looking for it sharing heart rate…"
            else "Looking for the band. Keep Share heart rate on in Google Health (\"Waiting to connect\").",
        )
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, scanCallback)
        main.postDelayed(scanTimeout, 25_000)
    }

    /** Lists the band from the phone's paired and connected devices too (a connected band may stop advertising). */
    private fun addPairedBands(bt: BluetoothAdapter) {
        val bm = app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val connected = try { bm.getConnectedDevices(BluetoothProfile.GATT) } catch (_: Exception) { emptyList() }
        val bonded = try { bt.bondedDevices.orEmpty() } catch (_: Exception) { emptySet() }
        for (d in connected + bonded) {
            if (d.address in found) continue
            val name = try { d.name } catch (_: SecurityException) { null } ?: continue
            val hr = try { d.uuids?.any { it.uuid == HeartRate.SERVICE } == true } catch (_: Exception) { false }
            if (!name.contains("fitbit", ignoreCase = true) && !hr) continue
            if (d.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue
            devices[d.address] = d
            found[d.address] = Found(name, d.address, 0, hr, paired = true)
        }
    }

    private fun sortedFound() = found.values.sortedWith(
        compareByDescending<Found> { it.rssi != 0 && it.heartRate }
            .thenByDescending { it.name.contains("air", true) && it.name.contains("fitbit", true) }
            .thenByDescending { it.rssi != 0 }.thenByDescending { it.rssi },
    )

    private var sawAdvert = false

    private val scanTimeout = Runnable {
        stopScan()
        if (ui.connected || ui.device != null) return@Runnable
        val paired = found.values.filter { it.paired && it.name.contains("fitbit", ignoreCase = true) }
        if (autoScan && paired.size == 1) {
            autoScan = false
            val f = paired.single()
            val d = devices[f.address] ?: return@Runnable
            wanted = d
            gatt?.close()
            ui = ui.copy(device = f.name, found = emptyList(), status = "Waiting for ${f.name} to share heart rate. In Google Health: Fitbit Air > Share heart rate.")
            gatt = d.connectGatt(app, true, gattCallback, BluetoothDevice.TRANSPORT_LE)
            return@Runnable
        }
        autoScan = false
        if (ui.found.isEmpty()) {
            status("No band found. Turn Location on. In Google Health turn Share heart rate off and on until it says \"Waiting to connect\", then tap Scan. Still nothing: turn this phone's Bluetooth off and on.")
        } else if (!sawAdvert) {
            status("The band is paired but not seen sharing heart rate. Tap it to try, or turn Share heart rate off and on in Google Health, then Scan.")
        }
    }

    private fun stopScan() {
        main.removeCallbacks(scanTimeout)
        if (!ui.scanning) return
        ui = ui.copy(scanning = false)
        if (!bluetoothAllowed()) return
        try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val heartRate = r.scanRecord?.serviceUuids?.any { it.uuid == HeartRate.SERVICE } == true
            val name = r.scanRecord?.deviceName ?: try { r.device.name } catch (_: SecurityException) { null }
            val fitbit = name?.contains("fitbit", ignoreCase = true) == true
            if (!heartRate && !fitbit) return
            main.post {
                devices[r.device.address] = r.device
                val paired = found[r.device.address]?.paired == true
                found[r.device.address] = Found(name ?: "Heart rate sensor", r.device.address, r.rssi, heartRate, paired)
                sawAdvert = true
                if (ui.connected || ui.device != null) return@post
                val air = fitbit || name?.contains("air", ignoreCase = true) == true
                if (autoScan && heartRate && air) {
                    autoScan = false
                    connect(found.getValue(r.device.address))
                    return@post
                }
                ui = ui.copy(found = sortedFound(), status = "Tap your band to connect")
            }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                ui = ui.copy(scanning = false)
                status("Bluetooth scan failed (code $errorCode). Turn Bluetooth off and on, then tap Scan.")
            }
        }
    }

    override fun connect(f: Found) {
        val d = devices[f.address] ?: return
        stopScan()
        userStopped = false
        autoScan = false
        wanted = d
        gatt?.close()
        ui = ui.copy(device = f.name, found = emptyList(), status = "Connecting to ${f.name}…")
        gatt = d.connectGatt(app, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    override fun disconnect() {
        wanted = null
        userStopped = true
        autoScan = false
        val g = gatt
        if (g != null && ui.connected) {
            g.disconnect()
        } else {
            g?.close()
            gatt = null
            ui = ui.copy(device = null, connected = false, status = "Disconnected. Tap Connect and Air Live links again by itself from then on.")
        }
    }

    /** 2.0: straight to the band used last time, otherwise scan and take the first Fitbit band seen sharing heart rate. */
    private fun autoStart() {
        if (userStopped || ui.connected || ui.device != null || ui.scanning) return
        if (!visible && !ui.recording) return
        if (!bluetoothAllowed()) return
        val bt = adapter ?: return
        if (!bt.isEnabled) return status("Bluetooth is off. Turn it on and Air Live connects by itself.")
        lastAutoAt = SystemClock.elapsedRealtime()
        val saved = prefs.getString("band", null)
        if (saved != null && BluetoothAdapter.checkBluetoothAddress(saved)) {
            val d = try { bt.getRemoteDevice(saved) } catch (_: Exception) { null }
            if (d != null) {
                val name = prefs.getString("bandName", null) ?: "your Air"
                wanted = d
                gatt?.close()
                ui = ui.copy(device = name, found = emptyList(), status = "Connecting to $name…")
                gatt = d.connectGatt(app, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                return
            }
        }
        autoScan = true
        scan()
    }

    private val btState = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) main.postDelayed({ autoStart() }, 800)
        }
    }

    private fun reconnect() {
        val d = wanted ?: return
        gatt?.close()
        gatt = d.connectGatt(app, true, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post {
                    connectedAt = SystemClock.elapsedRealtime()
                    lockedThisLink = false
                    ui = ui.copy(connected = true, status = "Connected. Reading everything the band shares…")
                }
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                g.close()
                main.post {
                    if (gatt === g) gatt = null
                    clearOps()
                    ui = ui.copy(connected = false)
                    if (wanted != null) {
                        status("Band connection lost (code $status). Reconnecting when it is back…")
                        main.postDelayed({ reconnect() }, 1_500)
                    } else {
                        ui = ui.copy(device = null, status = "Disconnected")
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post { onDiscovered(g) }
        }

        override fun onServiceChanged(g: BluetoothGatt) {
            g.discoverServices()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS && d.characteristic.uuid == HeartRate.MEASUREMENT) {
                main.post { status("The band refused live heart rate (code $status). Reconnect and try again.") }
            }
            opDone()
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) onValue(ch.uuid, value, notified = false)
            opDone()
        }

        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            if (status == BluetoothGatt.GATT_SUCCESS) ch.value?.let { onValue(ch.uuid, it, notified = false) }
            opDone()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            onNotify(ch.uuid, value)
        }

        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) onNotify(ch.uuid, ch.value ?: return)
        }
    }

    private fun onDiscovered(g: BluetoothGatt) {
        if (gatt !== g) return
        clearOps()
        val services = g.services.orEmpty()
        ui = ui.copy(
            band = services.map { s ->
                BandService(
                    s.uuid, Gatt.serviceName(s.uuid), Gatt.isStandardService(s.uuid),
                    s.characteristics.map { c -> BandChar(c.uuid, Gatt.charName(c.uuid), Gatt.props(c.properties)) },
                )
            },
        )
        val hr = g.getService(HeartRate.SERVICE)?.getCharacteristic(HeartRate.MEASUREMENT)
        if (hr == null) {
            status("Connected, but not to the band's heart rate share. In Google Health turn Share heart rate off and on until it says \"Waiting to connect\", then Disconnect and Scan.")
        } else {
            queue { subscribe(g, hr) }
            status("Waiting for the first beat…")
            prefs.edit().putString("band", g.device.address).putString("bandName", ui.device ?: "your Air").apply()
        }
        val standard = services.filter { Gatt.isStandardService(it.uuid) }.flatMap { it.characteristics }
        for (c in standard) {
            if (c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0 && c.uuid !in Gatt.SKIP_READ && c.uuid != HeartRate.MEASUREMENT) {
                queue { g.readCharacteristic(c) }
            }
        }
        for (c in standard) {
            val live = c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            if (live && c.uuid != HeartRate.MEASUREMENT && c.uuid != Gatt.SERVICE_CHANGED) queue { subscribe(g, c) }
        }
    }

    private fun subscribe(g: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(ch, true)) return false
        val cccd = ch.getDescriptor(HeartRate.CCCD) ?: return false
        val v = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        return if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, v) == BluetoothStatusCodes.SUCCESS else writeDescriptorOld(g, cccd, v)
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptorOld(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean {
        d.value = value
        return g.writeDescriptor(d)
    }

    private val opTimeout = Runnable { opRunning = false; runOps() }

    private fun queue(op: () -> Boolean) {
        ops.addLast(op)
        if (!opRunning) runOps()
    }

    private fun runOps() {
        main.removeCallbacks(opTimeout)
        while (ops.isNotEmpty()) {
            val started = try { ops.removeFirst()() } catch (_: Exception) { false }
            if (started) {
                opRunning = true
                main.postDelayed(opTimeout, 3_000)
                return
            }
        }
        opRunning = false
    }

    private fun opDone() {
        main.post { opRunning = false; runOps() }
    }

    private fun clearOps() {
        ops.clear()
        opRunning = false
        main.removeCallbacks(opTimeout)
    }

    private fun onNotify(uuid: java.util.UUID, value: ByteArray) {
        if (uuid == HeartRate.MEASUREMENT) onHeartRate(value)
        onValue(uuid, value, notified = true)
    }

    private fun onValue(uuid: java.util.UUID, value: ByteArray, notified: Boolean) {
        val text = Gatt.describe(uuid, value)
        val rsc = if (uuid == Gatt.RSC_MEASUREMENT) Gatt.parseRsc(value) else null
        main.post {
            if (rsc != null) lastRscAt = SystemClock.elapsedRealtime()
            ui = ui.copy(
                band = ui.band.map { s ->
                    if (s.chars.none { it.uuid == uuid }) s
                    else s.copy(chars = s.chars.map { if (it.uuid == uuid) it.copy(value = text, updates = it.updates + if (notified) 1 else 0) else it })
                },
                batteryPct = if (uuid == Gatt.BATTERY_LEVEL) value.firstOrNull()?.let { it.toInt() and 0xFF } else ui.batteryPct,
                rsc = rsc ?: ui.rsc,
            )
        }
    }

    private fun onHeartRate(value: ByteArray) {
        val r = HeartRate.parse(value) ?: return
        main.post {
            lastHrAt = SystemClock.elapsedRealtime()
            if (!lockedThisLink) {
                lockedThisLink = true
                if (ui.settings.sounds) try { snd()?.chirp() } catch (_: Exception) {}
            }
            rrSinceTick += r.rrMs
            Band.onPacket(r.bpm, r.rrMs)
            ui = ui.copy(
                bpm = r.bpm,
                contact = r.contact,
                energyKj = r.energyKj ?: ui.energyKj,
                rrMs = r.rrMs.lastOrNull() ?: ui.rrMs,
                hrHistory = (ui.hrHistory + r.bpm).takeLast(180),
                hrPackets = ui.hrPackets + 1,
                hrStaleS = 0,
                status = "Live from ${ui.device ?: "the band"}",
            )
        }
    }

    // ---------------------------------------------------------------- Phone location

    private fun startLocation() {
        if (locationOn || !locationAllowed()) return
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (lm.isProviderEnabled(p)) { lm.requestLocationUpdates(p, 1_000L, 0f, locationListener, Looper.getMainLooper()); locationOn = true }
            } catch (_: Exception) {}
        }
    }

    private fun stopLocation() {
        (app.getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(locationListener)
        locationOn = false
    }

    // All four methods spelled out: on Android 10 and older they are abstract, and a lambda would crash there.
    private val locationListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            val now = SystemClock.elapsedRealtime()
            val gps = loc.provider == LocationManager.GPS_PROVIDER
            if (gps) lastGpsAt = now else if (now - lastGpsAt < 10_000) return // prefer GPS while it has a fix
            fixAt = now
            ui = ui.copy(
                lat = loc.latitude,
                lon = loc.longitude,
                accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
                speedMps = if (loc.hasSpeed()) loc.speed else null,
                altM = if (loc.hasAltitude()) loc.altitude else null,
                fixAgeS = 0,
                locationSource = if (gps) "GPS" else "network",
            )
            if (ui.recording) addPoint(loc, gps)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    override fun openMap() {
        val lat = ui.lat ?: return
        val lon = ui.lon ?: return
        try {
            host?.open(Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", lat, lon))))
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- Band history (Health Connect, unchanged)

    override fun allowHistory() {
        when (health.sdkStatus()) {
            HealthConnectClient.SDK_UNAVAILABLE -> ui = ui.copy(hc = HcState.MISSING)
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> try {
                host?.open(
                    Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${HealthReader.PROVIDER}&url=healthconnect%3A%2F%2Fonboarding"))
                        .setPackage("com.android.vending").putExtra("overlay", true).putExtra("callerId", app.packageName),
                ) ?: run { ui = ui.copy(hc = HcState.UPDATE) }
            } catch (_: Exception) {
                ui = ui.copy(hc = HcState.UPDATE)
            }
            else -> try {
                host?.askHealth(health.permissions())
            } catch (e: Exception) {
                ui = ui.copy(hc = HcState.ERROR, hcError = "Health Connect would not open (${e.javaClass.simpleName})")
            }
        }
    }

    override fun refreshHistory() {
        if (historyJob?.isActive == true) return
        historyAt = SystemClock.elapsedRealtime()
        historyJob = scope.launch {
            when (health.sdkStatus()) {
                HealthConnectClient.SDK_UNAVAILABLE -> { ui = ui.copy(hc = HcState.MISSING); return@launch }
                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> { ui = ui.copy(hc = HcState.UPDATE); return@launch }
            }
            try {
                if (health.granted().none { it in HealthReader.PERMISSIONS }) {
                    ui = ui.copy(hc = HcState.ASK)
                    // 2.0: ask once by itself, so the band's history links without hunting for the button
                    if (!prefs.getBoolean("hcAsked", false) && host != null) {
                        prefs.edit().putBoolean("hcAsked", true).apply()
                        allowHistory()
                    }
                    return@launch
                }
                if (ui.history == null) ui = ui.copy(hc = HcState.READING)
                val day = withContext(Dispatchers.IO) { health.read() }
                ui = ui.copy(hc = HcState.READY, history = day, hcError = null)
                day.source?.let { burn.store.bandSource = it }
                val bg = withContext(Dispatchers.IO) { health.backgroundAllowed() }
                if (bg != ui.burn.bgBand) ui = ui.copy(burn = ui.burn.copy(bgBand = bg))
                matchWorkouts()
                keepArchive(day)
            } catch (e: Exception) {
                ui = ui.copy(hc = HcState.ERROR, hcError = "${e.javaClass.simpleName}: ${e.message?.take(140)}")
            }
        }
    }

    // ---------------------------------------------------------------- Once a second

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            tickN++
            if (ui.connected && ui.bpm != null && lastHrAt != 0L && now - lastHrAt < 5_000) Hz.poke() // live beats move the heart and the pipes
            ui = ui.copy(
                hrStaleS = if (lastHrAt == 0L) 0 else ((now - lastHrAt) / 1000).toInt(),
                fixAgeS = if (fixAt == 0L) null else ((now - fixAt) / 1000).toInt(),
            )
            if (ui.connected && lastHrAt != 0L && ui.hrStaleS in 5..3600 && ui.hrStaleS % 5 == 0) {
                status("No beat for ${ui.hrStaleS}s. Is Share heart rate still on?")
            }
            if (ui.connected && ui.hrPackets == 0 && connectedAt != 0L && now - connectedAt > 12_000) {
                status("Linked to the band, but no heart rate yet. In Google Health open Fitbit Air > Share heart rate.")
            }
            if (!ui.connected && ui.device == null && !ui.scanning && now - lastAutoAt > 60_000) autoStart()
            // Health Connect reads only while Air Live is on screen (Android refuses background reads)
            if (visible && ui.hc == HcState.READY && now - historyAt > 60_000) refreshHistory()
            liveSecond()
            writeRow()
            main.postDelayed(this, 1_000)
        }
    }

    /** 3.0: zones, recovery, cadence, phone steps and the activity guess, once a second. */
    private fun liveSecond() {
        if (tickN % 5 == 0L) guessDoing()
        val s = ui
        val fresh = if (s.connected && s.bpm != null && s.hrStaleS < 3) s.bpm else null
        val z = s.zones
        if (fresh != null && z != null) zoneSecs[z.zoneOf(fresh)]++
        recovery.effortMin = z?.bounds?.get(2) ?: 120
        val nowMs = System.currentTimeMillis()
        val result = recovery.feed(nowMs / 1000, fresh)
        var recoveries = s.recoveries
        if (result != null) {
            recoveries = (recoveries + result).takeLast(60)
            saveRecovery(result)
            uiSound(UiSound.CHIME) // 4.0: chimes only with Sounds on
        }
        val rv = if (recovery.phase == RecoveryDetector.Phase.MEASURE) {
            RecoveryView((nowMs / 1000 - recovery.t0).toInt(), recovery.peak, fresh?.let { recovery.peak - it }, recovery.drop60, recovery.auto)
        } else null
        val spm = cadence.spm(nowMs)
        var gap = s.phoneGap
        if (tickN % 10 == 0L) gap = phoneGap(nowMs)
        var stats = s.trackStats
        if (s.recording && (tickN % 5 == 0L || stats == null) && s.track.size >= 2) {
            stats = TrackMath.stats(s.track)
            val done = stats.splits.count { !it.partial }
            if (done > splitsDone) {
                splitsDone = done
                uiSound(UiSound.CHIME)
            }
        }
        ui = s.copy(
            zoneSecs = zoneSecs.toList(),
            recov = rv,
            recoveries = recoveries,
            spm = spm,
            spmHistory = (s.spmHistory + (spm ?: 0)).takeLast(120),
            phoneGap = gap,
            trackStats = stats,
            recordS = if (s.recording) (nowMs - recordAt) / 1000 else s.recordS,
            motionHz = if (motionOn) motion.hz() else null,
        )
        burn.second(nowMs, ui)
        trails.second(nowMs)
        phoneCtl.second(nowMs)
    }

    // ---------------------------------------------------------------- 2.0: feel each beat

    override fun uiSound(kind: UiSound) {
        // 4.0: Settings > Sound and haptics > Sounds (off by default)
        if (!ui.settings.sounds) return
        try {
            when (kind) {
                UiSound.TICK -> snd()?.tick()
                UiSound.CHIME -> snd()?.chime()
            }
        } catch (_: Exception) {}
    }

    override fun goTo(page: Int) {
        ui = ui.copy(goPage = page, goNonce = ui.goNonce + 1)
    }

    // 4.0: Setup, a card's Turn on, Settings > Permissions; Settings > Appearance and Sounds
    override fun setup(c: SetupCmd) = setupCtl.cmd(c)

    override fun setting(c: SettingCmd) {
        val s = ui.settings
        val n = when (c) {
            is SettingCmd.SetAppearance -> s.copy(appearance = c.a)
            is SettingCmd.Sounds -> s.copy(sounds = c.on, heartSound = s.heartSound && c.on)
            is SettingCmd.HeartSound -> s.copy(heartSound = c.on && s.sounds)
            is SettingCmd.Haptics -> s.copy(haptics = c.on)
        }
        prefs.edit().putString("settings", n.line()).apply()
        ui = ui.copy(settings = n)
        heartNow(heartNowOpen)
    }

    // 4.0: "Heartbeat sound on Heart now" (Settings, off by default): one soft beat for each beat the band reported,
    // only while Heart now is on screen (never a beat the band did not send)
    private var heartNowOpen = false
    private var beatsHeard = -1L

    override fun heartNow(open: Boolean) {
        heartNowOpen = open
        main.removeCallbacks(beatLoop)
        beatsHeard = -1L
        if (open && ui.settings.heartSound) main.post(beatLoop)
    }

    private val beatLoop = object : Runnable {
        override fun run() {
            if (!heartNowOpen || !ui.settings.heartSound || !visible) return
            val n = Band.beats.count(System.nanoTime() / 1e9)
            if (beatsHeard in 0 until n) try { snd()?.beat() } catch (_: Exception) {}
            beatsHeard = n
            main.postDelayed(this, 20L)
        }
    }

    // ---------------------------------------------------------------- Record: the CSV log, the track, screen off

    override fun toggleRecord() {
        if (log != null || ui.recording) stopRecord() else startRecord()
    }

    private fun startRecord() {
        val dir = app.getExternalFilesDir(null) ?: app.filesDir
        val f = File(dir, "airlive-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".csv")
        log = f.bufferedWriter().also {
            it.write("time_utc,bpm,beat_gaps_ms,on_skin,energy_kj,band_battery_pct,band_cadence_spm,band_speed_kmh,lat,lon,accuracy_m,speed_kmh,location_source\n")
        }
        logFile = f
        recordAt = System.currentTimeMillis()
        splitsDone = 0
        zoneSecs.fill(0)
        trackOut = try {
            File(app.filesDir, "tracks").apply { mkdirs() }.let { File(it, "$recordAt.csv").bufferedWriter() }
        } catch (_: Exception) { null }
        ui = ui.copy(
            recording = true, rows = 0, logName = f.name, track = emptyList(), trackStats = null, trackStart = recordAt,
            shownSession = null, recordS = 0, zoneSecs = zoneSecs.toList(), sessionFrom = recordAt, screenOff = null,
        )
        startLocation()
        updateSensors()
        try {
            ContextCompat.startForegroundService(app, Intent(app, RecordService::class.java))
        } catch (e: Exception) {
            screenOffUnavailable(e.javaClass.simpleName)
        }
    }

    /** Stop from the app or from the notification. */
    fun stopRecord() {
        if (!ui.recording && log == null) return
        closeLog()
        val pts = ui.track
        try { trackOut?.close() } catch (_: Exception) {}
        trackOut = null
        val start = ui.trackStart ?: recordAt
        val dir = File(app.filesDir, "tracks")
        var sessions = ui.sessions
        if (pts.size >= 2) {
            val st = TrackMath.stats(pts)
            val meta = SessionMeta(start, pts.last().t, st.distanceM, pts.size)
            try { File(dir, "index.csv").appendText(meta.line() + "\n") } catch (_: Exception) {}
            sessions = (sessions + meta).sortedByDescending { it.start }
            ui = ui.copy(trackStats = st)
        } else {
            File(dir, "$start.csv").delete()
        }
        ui = ui.copy(recording = false, sessions = sessions, shownSession = if (pts.size >= 2) start else ui.shownSession)
        try { app.stopService(Intent(app, RecordService::class.java)) } catch (_: Exception) {}
        Toast.makeText(app, "Saved ${logFile?.name}. Share it from Settings > Band and data.", Toast.LENGTH_LONG).show()
        updateSensors()
        matchWorkouts()
        if (!visible) {
            quiet()
            if (host == null) closeIfIdle()
        }
    }

    fun screenOffUnavailable(why: String) {
        ui = ui.copy(screenOff = "Recording with the screen off is not available ($why): keep Air Live open while it records.")
    }

    private fun addPoint(loc: Location, gps: Boolean) {
        val acc = if (loc.hasAccuracy()) loc.accuracy else 99f
        if (!gps || acc > 50f) return
        val now = System.currentTimeMillis()
        val fresh = lastHrAt != 0L && SystemClock.elapsedRealtime() - lastHrAt < 3_000
        val p = Pt(
            if (kotlin.math.abs(loc.time - now) < 10_000) loc.time else now, loc.latitude, loc.longitude, acc,
            if (loc.hasAltitude()) loc.altitude else null, if (loc.hasSpeed()) loc.speed else null, if (fresh) ui.bpm else null,
        )
        try { trackOut?.write(p.line() + "\n") } catch (_: Exception) {}
        val n = ui.track.size + 1
        if (n % 30 == 0) try { trackOut?.flush() } catch (_: Exception) {}
        ui = ui.copy(track = ui.track + p)
    }

    private fun writeRow() {
        val w = log ?: return
        val s = ui
        val hrFresh = lastHrAt != 0L && s.hrStaleS < 3
        val fixFresh = s.fixAgeS != null && s.fixAgeS < 10
        fun d(v: Double?) = v?.let { String.format(Locale.US, "%.6f", it) } ?: ""
        fun f1(v: Float?) = v?.let { String.format(Locale.US, "%.1f", it) } ?: ""
        val rscFresh = lastRscAt != 0L && SystemClock.elapsedRealtime() - lastRscAt < 3_000
        val row = listOf(
            Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(),
            if (hrFresh) s.bpm?.toString() ?: "" else "",
            rrSinceTick.joinToString(" "),
            s.contact?.toString() ?: "",
            if (hrFresh) s.energyKj?.toString() ?: "" else "",
            s.batteryPct?.toString() ?: "",
            if (rscFresh) s.rsc?.cadenceSpm?.toString() ?: "" else "",
            if (rscFresh) f1(s.rsc?.speedMps?.times(3.6)?.toFloat()) else "",
            if (fixFresh) d(s.lat) else "",
            if (fixFresh) d(s.lon) else "",
            if (fixFresh) f1(s.accuracyM) else "",
            if (fixFresh) f1(s.speedMps?.times(3.6f)) else "",
            if (fixFresh) s.locationSource ?: "" else "",
        )
        w.write(row.joinToString(",") + "\n")
        rrSinceTick.clear()
        ui = ui.copy(rows = s.rows + 1)
        if ((s.rows + 1) % 30 == 0) w.flush()
    }

    private fun closeLog() {
        try { log?.close() } catch (_: Exception) {}
        log = null
        ui = ui.copy(recording = false)
    }

    override fun share() {
        log?.flush()
        val dir = app.getExternalFilesDir(null) ?: app.filesDir
        val f = logFile ?: dir.listFiles { x -> x.name.endsWith(".csv") }?.maxByOrNull { it.lastModified() }
        if (f == null || !f.exists()) {
            Toast.makeText(app, "Nothing recorded yet: tap Record first", Toast.LENGTH_SHORT).show()
            return
        }
        val files = listOfNotNull(f, writeBandTable(dir))
        val uris = ArrayList(files.map { FileProvider.getUriForFile(app, "app.small.airlive.files", it) })
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        host?.open(Intent.createChooser(send, "Send ${f.name}"))
    }

    private fun writeBandTable(dir: File): File? {
        if (ui.band.isEmpty()) return null
        val out = File(dir, "airlive-band-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt")
        out.bufferedWriter().use { w ->
            w.write("Air Live: services exposed by ${ui.device ?: "the band"}\n")
            for (s in ui.band) {
                w.write("\n${s.name}  ${s.uuid}  ${if (s.standard) "standard (read)" else "private (listed only)"}\n")
                for (c in s.chars) w.write("  ${c.name}  ${c.uuid}  [${c.props}]  updates=${c.updates}  last=${c.value ?: "-"}\n")
            }
        }
        return out
    }

    // ---------------------------------------------------------------- 3.0: zones and recovery

    override fun setZones(age: Int?, rest: Int?) {
        val e = prefs.edit()
        if (age != null) e.putInt("age", age) else e.remove("age")
        if (rest != null) e.putInt("restTyped", rest) else e.remove("restTyped")
        e.putBoolean("zonesAsked", true).apply()
        ui = ui.copy(age = age, restTyped = rest, zonesAsked = true)
        recompute()
    }

    // ---------------------------------------------------------------- 3.1: the day history and the insights

    private fun installDay(): LocalDate? = try {
        Instant.ofEpochMilli(app.packageManager.getPackageInfo(app.packageName, 0).firstInstallTime).atZone(ZoneId.systemDefault()).toLocalDate()
    } catch (_: Exception) {
        null
    }

    /**
     * Keeps the app's own day history up to date from what Health Connect just gave: today by the minute each read;
     * with each slow read (every 15 minutes) the last 30 days' lines, yesterday by the minute again, any missing day
     * by the minute once, and (with the history permission) the older days once a day. Then the insights again.
     */
    private fun keepArchive(day: BandDay) {
        val source = day.source ?: return
        if (archiveJob?.isActive == true) return
        archiveJob = scope.launch {
            try {
                val perm = withContext(Dispatchers.IO) {
                    archive.load()
                    val zone = ZoneId.systemDefault()
                    val today = day.readAt.atZone(zone).toLocalDate()
                    day.todayMin?.let { archive.putMinutes(it, save = false) }
                    val slowNew = day.slowAt != null && day.slowAt != archivedSlowAt
                    var perm = ui.historyPerm
                    if (slowNew) {
                        archivedSlowAt = day.slowAt
                        if (prefs.getString("bandSource", null) != source) prefs.edit().putString("bandSource", source).apply()
                        var d = today.minusDays(30)
                        while (d.isBefore(today)) {
                            if (!archive.hasMinutes(d) || d == today.minusDays(1)) health.minutes(d, zone, source)?.let { archive.putMinutes(it) }
                            d = d.plusDays(1)
                        }
                        day.todayMin?.let { archive.putMinutes(it) }
                        perm = health.historyAllowed()
                        // 3.4: Health Connect's change notes (late syncs, edits, deletions); the read-back of older months runs in [HistCtl]
                        try { hist.followChanges(source) } catch (_: Exception) {}
                    }
                    val from = if (slowNew) today.minusDays(30) else today
                    DayBuild.days(day.trends, day.sleeps, { archive.minutes(it) }, from, today, zone).forEach { archive.put(it) }
                    if (slowNew) archive.save()
                    perm
                }
                if (perm != ui.historyPerm) ui = ui.copy(historyPerm = perm)
                hist.afterArchive()
                hist.fill(perm)
            } catch (_: Exception) {}
            recompute()
        }
    }

    /** Works every insight out again off the main thread (a few milliseconds of sums over 35 days). */
    private fun recompute() {
        if (insJob?.isActive == true) { insAgain = true; return }
        insJob = scope.launch {
            do {
                insAgain = false
                val s = ui
                val h = s.history
                val ins = try {
                    withContext(Dispatchers.IO) {
                        val zone = ZoneId.systemDefault()
                        val now = Instant.now()
                        val today = now.atZone(zone).toLocalDate()
                        val mins = archive.minutesRange(today.minusDays(35), today)
                        val habits = phoneCtl.habits()
                        Insights.compute(
                            InsIn(
                                archive.days(), mins, now, zone, s.zones, s.sleepNeed, h?.workouts.orEmpty(), s.recoveries, h?.trends.orEmpty(),
                                h?.steps?.toInt(), h?.stepsNewest, s.installedAt, habits = habits,
                            ),
                        )
                    }
                } catch (_: Exception) {
                    null
                }
                if (ins != null) ui = ui.copy(ins = ins)
                // 3.2: the BURN cards, from the same day history plus the app's own logs
                val samples = ArrayList(counterSamples)
                val st = burn.store
                val b = ui.burn
                val bi = try {
                    withContext(Dispatchers.IO) {
                        val zone = ZoneId.systemDefault()
                        val today = LocalDate.now(zone)
                        BurnMath.compute(
                            BurnIn(
                                System.currentTimeMillis(), zone, archive.minutesRange(today.minusDays(35), today), archive.days(), st.runs(), st.nudged(),
                                st.mealTaps(), b.meals, st.fasts(), st.food(), st.weighs(), b.target, b.plan, b.still, b.band, s.age,
                                phoneMinutes = { d -> PhoneMinutes.of(samples, d, zone) }, marks = s.marks,
                                activeKcal = h?.trends?.get(Kind.ACTIVE_KCAL).orEmpty(), todayBurned = h?.totalKcal, todayFoodHc = h?.more?.get(Kind.FOOD_KCAL),
                                workouts = h?.workouts.orEmpty(), hcWeights = h?.trends?.get(Kind.WEIGHT).orEmpty(),
                            ),
                        )
                    }
                } catch (_: Exception) {
                    null
                }
                if (bi != null) ui = ui.copy(burn = ui.burn.copy(ins = bi))
                phoneCtl.recompute()
                trails.recompute()
            } while (insAgain)
        }
    }

    override fun setSleepNeed(min: Int) {
        prefs.edit().putInt("sleepNeed", min).apply()
        ui = ui.copy(sleepNeed = min)
        recompute()
    }

    /** F23 / F35: Health Connect's history permission, asked only from those cards. */
    override fun allowOlder() {
        try { host?.askHealth(setOf(HealthReader.HISTORY)) } catch (_: Exception) {}
    }

    override fun recoveryTest() {
        if (recovery.phase == RecoveryDetector.Phase.MEASURE) { recovery.cancel(); ui = ui.copy(recov = null); return }
        if (!recovery.start(System.currentTimeMillis() / 1000)) Toast.makeText(app, "No live heart rate yet: connect the band first", Toast.LENGTH_SHORT).show()
    }

    private fun recoveryFile() = File(app.filesDir, "recovery.csv")

    private fun saveRecovery(r: RecoveryResult) {
        try { recoveryFile().appendText(r.line() + "\n") } catch (_: Exception) {}
    }

    private fun loadRecoveries(): List<RecoveryResult> = try {
        recoveryFile().takeIf { it.exists() }?.readLines()?.mapNotNull(RecoveryResult::parse)?.takeLast(60).orEmpty()
    } catch (_: Exception) { emptyList() }

    // ---------------------------------------------------------------- 3.0: tracks and the band's workouts

    private fun loadSessions(): List<SessionMeta> = try {
        File(app.filesDir, "tracks/index.csv").takeIf { it.exists() }?.readLines()?.mapNotNull(SessionMeta::parse)?.sortedByDescending { it.start }.orEmpty()
    } catch (_: Exception) { emptyList() }

    private fun loadTrack(m: SessionMeta): List<Pt> = try {
        File(app.filesDir, "tracks/${m.file}").takeIf { it.exists() }?.readLines()?.mapNotNull(Pt::parse).orEmpty()
    } catch (_: Exception) { emptyList() }

    override fun pickSession(start: Long?) {
        if (ui.recording) return
        showSession(start)
    }

    /** MAP-17: a saved recording as a GPX file, sent only where the user picks in the share sheet. */
    override fun shareSession(start: Long) {
        val m = ui.sessions.firstOrNull { it.start == start } ?: return
        scope.launch {
            val f = withContext(Dispatchers.IO) {
                try {
                    val pts = loadTrack(m)
                    val dir = app.getExternalFilesDir(null)
                    if (pts.size < 2 || dir == null) null else {
                        val name = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm").format(Instant.ofEpochMilli(m.start).atZone(ZoneId.systemDefault()))
                        File(dir, "air-live-recording-$name.gpx").also { it.writeText(TrailMath.gpx(pts, "Air Live $name")) }
                    }
                } catch (_: Exception) { null }
            } ?: return@launch
            try {
                val uri = FileProvider.getUriForFile(app, "app.small.airlive.files", f)
                val send = Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                hostOpen(Intent.createChooser(send, "Send ${f.name}"))
            } catch (_: Exception) {}
        }
    }

    /** Shows a saved recording on the MAP page (null = the newest). */
    private fun showSession(start: Long?) {
        if (ui.recording) return
        val m = (if (start == null) ui.sessions.firstOrNull() else ui.sessions.firstOrNull { it.start == start }) ?: return
        scope.launch {
            val pts = withContext(Dispatchers.IO) { loadTrack(m) }
            if (ui.recording) return@launch
            ui = ui.copy(track = pts, trackStats = if (pts.size >= 2) withContext(Dispatchers.Default) { TrackMath.stats(pts) } else null, shownSession = m.start, trackStart = m.start)
        }
    }

    /** D10: each band workout gets the phone's track for the same minutes (read only; nothing is written to Health Connect). */
    private fun matchWorkouts() {
        val ws = ui.history?.workouts.orEmpty()
        val ss = ui.sessions
        if (ws.isEmpty() || ss.isEmpty()) return
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                val cache = HashMap<Long, List<Pt>>()
                ws.mapNotNull { w ->
                    val a = w.start.toEpochMilli()
                    val b = w.end.toEpochMilli()
                    val m = TrackMath.match(a, b, ss) ?: return@mapNotNull null
                    val pts = TrackMath.clip(cache.getOrPut(m.start) { loadTrack(m) }, a, b)
                    if (pts.size >= 2) a to pts else null
                }.toMap()
            }
            ui = ui.copy(workoutTracks = found)
        }
    }

    override fun toggleMap() {
        val v = !ui.noMap
        prefs.edit().putBoolean("noMap", v).apply()
        ui = ui.copy(noMap = v)
    }

    // ---------------------------------------------------------------- 3.0: the phone's motion and steps

    override fun onPage(page: Int) {
        this.page = page
        updateSensors()
        Hz.poke()
        host?.page(PAGES.getOrElse(page) { "?" })
    }

    // 4.0: the screen on show (a tab or a detail id): motion at 100 a second only on Phone sensors; the frame meter files
    // frames under the screen's name
    override fun onScreen(name: String) {
        page = if (name == "sensors") MOVE_PAGE else 0
        updateSensors()
        Hz.poke()
        host?.page(name)
    }

    override fun allowMotion() {
        if (Build.VERSION.SDK_INT >= 29) host?.askPerms(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION))
    }

    /** Motion at 100 a second only while the MOVE page is on screen; steps while on screen or recording. */
    private fun updateSensors() {
        val wantMotion = visible && page == MOVE_PAGE
        if (wantMotion != motionOn) {
            if (wantMotion) {
                sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(motionListener, it, 10_000) }
                sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(motionListener, it, 10_000) }
            } else {
                sm.unregisterListener(motionListener)
            }
            motionOn = wantMotion
        }
        val wantSteps = (visible || ui.recording) && Doings.allowed(app)
        if (wantSteps != stepsOn) {
            if (wantSteps) {
                sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let { sm.registerListener(stepListener, it, SensorManager.SENSOR_DELAY_FASTEST) }
                sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let { sm.registerListener(stepListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
            } else {
                sm.unregisterListener(stepListener)
            }
            stepsOn = wantSteps
        }
    }

    private val motionListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            when (e.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> motion.accel(e.timestamp, e.values[0], e.values[1], e.values[2])
                Sensor.TYPE_GYROSCOPE -> motion.gyro(e.timestamp, e.values[0], e.values[1], e.values[2])
            }
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val now = System.currentTimeMillis()
            when (e.sensor.type) {
                Sensor.TYPE_STEP_DETECTOR -> cadence.step(now)
                Sensor.TYPE_STEP_COUNTER -> {
                    val c = CounterSample(now, e.values[0].toLong())
                    val first = counter == null
                    counter = c
                    val last = counterSamples.lastOrNull()
                    if (last == null || now - last.t >= 60_000 || c.count < last.count) {
                        counterSamples.add(c)
                        saveCounter(c)
                    }
                    if (first) ui = ui.copy(phoneGap = phoneGap(now))
                }
            }
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    /** C4: phone steps since the band's newest synced steps (or since midnight when the band has none today). */
    private fun phoneGap(now: Long): PhoneGap? {
        val c = counter ?: return null
        val zone = ZoneId.systemDefault()
        val since = ui.history?.stepsNewest?.toEpochMilli() ?: Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        return PhoneSteps.since(counterSamples + c, since)
    }

    private fun counterFile() = File(app.filesDir, "phonesteps.csv")

    private fun saveCounter(c: CounterSample) {
        try { counterFile().appendText(c.line() + "\n") } catch (_: Exception) {}
    }

    private fun loadCounter(): List<CounterSample> = try {
        val f = counterFile()
        if (!f.exists()) emptyList() else {
            val all = f.readLines().mapNotNull(CounterSample::parse)
            val kept = PhoneSteps.prune(all, System.currentTimeMillis())
            if (kept.size < all.size) f.writeText(kept.joinToString("") { it.line() + "\n" })
            kept
        }
    } catch (_: Exception) { emptyList() }

    // ---------------------------------------------------------------- 3.0: what the wearer is doing (C3)

    private fun startDoing() {
        if (doingStarted || !Doings.allowed(app)) return
        doingStarted = true
        if (!Doings.playServices(app)) {
            ui = ui.copy(doingSrc = 'p', doingNote = "Google Play services are missing on this phone: guessed from speed and motion while Air Live runs.")
            return
        }
        Doings.start(app) { err ->
            ui = if (err == null) ui.copy(doingSrc = 'g', doingNote = null)
            else ui.copy(doingSrc = 'p', doingNote = "Play services activity recognition failed ($err): guessed from speed and motion while Air Live runs.")
        }
    }

    /** From [DoingReceiver]: Play services saw a change. */
    fun onDoing(marks: List<DoingMark>) {
        main.post { ui = ui.copy(marks = (ui.marks + marks).sortedBy { it.t }) }
    }

    /** The day's live heart rate for the trail service (null unless the band's live link is fresh). */
    fun freshBpm(): Int? = ui.let { if (it.connected && it.bpm != null && it.hrStaleS < 3) it.bpm else null }

    /** The phone's own guess, used until Play services has reported anything (or when it is missing). */
    private fun guessDoing() {
        if (!stepsOn && !motionOn && !locationOn) return
        if (ui.marks.any { it.src == 'g' }) return
        val fixFresh = ui.fixAgeS != null && ui.fixAgeS!! < 10
        val g = DoingMath.guess(if (fixFresh) ui.speedMps?.times(3.6f) else null, ui.spm, if (motionOn) motion.shake() else null) ?: return
        val prev = lastGuess
        lastGuess = g
        if (g != prev) return // the same guess twice in a row (10 s) before it counts
        if (ui.marks.lastOrNull()?.what == g) return
        val m = DoingMark(System.currentTimeMillis(), g, 'p')
        Doings.append(app, listOf(m))
        ui = ui.copy(marks = ui.marks + m)
        Nudges.onDoing(app, listOf(m))
        trails.onDoing(listOf(m))
    }
}
