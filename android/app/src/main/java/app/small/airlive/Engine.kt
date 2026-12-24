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
import android.app.AlarmManager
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

        /** 5.1.3: the batch hand-over's request code before GPS changes mode (relocate). */
        private const val FLUSH = 3514
        /** 5.1.3 (review): the hand-over before a stop (the batch's fixes reach the route first). */
        private const val FLUSH_STOP = 3515
        /** 5.1.3: with no Air Live screen open, a recording's rows and checkpoint reach storage every 15 s. */
        private const val SAVE_DARK_MS = 15_000L

        /** The phone's step counter readings kept by the app (read only; for the nudges with the app closed). */
        fun loadCounter(ctx: Context): List<CounterSample> = PhoneCounter.recent(ctx, System.currentTimeMillis())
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
    /** 6.0 C-53 (b): failed Health Connect reads in a row (the next try waits HcFresh.retryMs; on screen only). */
    private var hcFails = 0

    // 3.1: the app's own day history (app-private, never uploaded) and the insights worked out from it
    private val archive = Archive(File(app.filesDir, "history"))
    private var archiveJob: Job? = null
    private var archivedSlowAt: Instant? = null
    private var insJob: Job? = null
    private var insAgain = false
    /** 5.2 F10: the light before noon of the 60 days before [lightFor], read once a day (past days' files no longer change). */
    @Volatile private var lightFor: LocalDate? = null
    @Volatile private var lightPast: Map<LocalDate, DayLight> = emptyMap()

    /** 5.2 F10: the room light the phone sampled before noon, per day of the last 61 (today read fresh each time). */
    private fun lightDays(today: LocalDate, zone: ZoneId): Map<LocalDate, DayLight> {
        if (lightFor != today) {
            lightPast = Insights.lightByDay(LightSampler.read(app, today.minusDays(61), today.minusDays(1)), zone).filterKeys { it.isBefore(today) }
            lightFor = today
        }
        return lightPast + Insights.lightByDay(LightSampler.read(app, today, today), zone).filterKeys { it == today }
    }

    // 4.1a: the band's live readings a second at a time (app-private, never uploaded), merged with Health Connect's
    // synced minutes into the all-day heart graph; past days stay merged until their synced minutes change
    private val liveHeart = LiveHeartStore(File(app.filesDir, "liveheart"))
    private var heartJob: Job? = null
    private var heartMinute = -1L
    // 5.2 V10: kept against the calendar days' minutes it was merged from (two when the day ends after midnight) and the day's end
    private class HeartKey(val a: Minutes?, val b: Minutes?, val end: Int) {
        fun same(o: HeartKey) = a === o.a && b === o.b && end == o.end
    }
    private val heartCache = object : LinkedHashMap<LocalDate, Pair<HeartKey, HeartDay>>(40, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalDate, Pair<HeartKey, HeartDay>>?) = size > 40
    }
    /** The days the graph reads, off the main thread. */
    val heartDays = object : HeartDays {
        override fun day(d: LocalDate): HeartDay? = heartDay(d)
        override fun first(): LocalDate? = listOfNotNull(archive.first(), archive.minuteDays().firstOrNull(), liveHeart.days().firstOrNull()).minOrNull()
        override fun rests(): Map<LocalDate, Int> = restMap()
        override fun marks(): List<HrMark> = HrMark.of(
            archive.days().flatMap { listOfNotNull(it.night) + it.naps } + ui.history?.sleeps.orEmpty(), ui.sessions,
        )
        // 4.2c: the lanes under the graph, the notes on it, the band's nightly HRV (the trend)
        override fun lanes(d: LocalDate): DayLanes? = lanesOf(d)
        override fun notes(): List<HrNote> = noteStore.all()
        // round 7 C-155: the newest read's HRV under its own row's date (as the history dates HRV), never stamped today, and
        // only where the kept day line has none for that date
        override fun hrvs(): Map<LocalDate, Double> = archive.days().mapNotNull { r -> r.hrv?.let { r.date to it } }.toMap() +
            listOfNotNull(ui.history?.let { h -> h.hrvMs?.let { v -> h.hrvEnd?.let { e -> e.atZone(ZoneId.systemDefault()).toLocalDate() to v } } }).filter { (d, _) -> archive.day(d)?.hrv == null }
    }

    // 4.2c: what Health Connect gives only for the newest day (stage timeline, calories per hour, floors per minute,
    // workouts) kept per day; RMSSD per 5 minutes from the band's beat intervals while linked; notes on the graph.
    // All app-private, never uploaded; Delete before / Delete all remove them with the rest of the history.
    private val laneStore = LaneStore(File(app.filesDir, "history/lanes"))
    private val liveHrv = LiveHrvStore(File(app.filesDir, "livehrv"))
    private val noteStore = NoteStore(File(app.filesDir, "notes.csv"))
    private val laneCache = object : LinkedHashMap<LocalDate, Pair<String, DayLanes>>(40, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalDate, Pair<String, DayLanes>>?) = size > 40
    }

    // Phone location (the band has no GPS)
    private var lastGpsAt = 0L
    private var prevGpsAt = 0L
    private var fixAt = 0L
    private var locationOn = false

    // Record: 2.0's CSV log (Share log) and 3.0's track (app-private, for the MAP page)
    private var log: BufferedWriter? = null
    private var logFile: File? = null
    private val rrSinceTick = ArrayList<Int>()
    private var trackOut: BufferedWriter? = null
    /** C-17: the barometer while recording (the climb comes from it when the phone has one). */
    private val baro by lazy { RecBaro(app) }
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

    // 4.1b: AI insights from Groq (off by default): masked, rounded summaries only, on a tap or the daily read
    private val aiCtl = AiCtl(app, scope, { ui }, { ui = ui.copy(ai = it) }, { q -> aiInput(q) })

    private suspend fun aiInput(q: AiQ): AiInput? = withContext(Dispatchers.IO) {
        try {
            val zone = ZoneId.systemDefault()
            // 4.13 V10: day 0 is the day you are living (DayClock; midnight unless the day ends later)
            val today = DayClock.dayOf(Instant.now(), zone)
            val s = ui
            val series = (q as? AiQ.Explain)?.let { e -> s.hist.data?.takeIf { it.def.key == e.metric } }
            AiInput.from(s, archive.days(), hist.scoreMap(), today, zone, series)
        } catch (_: Exception) { null }
    }

    override fun ai(c: AiCmd) = aiCtl.cmd(c)

    init {
        val start = System.currentTimeMillis()
        ui = ui.copy(
            age = prefs.getInt("age", 0).takeIf { it > 0 },
            restTyped = prefs.getInt("restTyped", 0).takeIf { it > 0 },
            noMap = prefs.getBoolean("noMap", false),
            zonesAsked = prefs.getBoolean("zonesAsked", false),
            sleepNeed = prefs.getInt("sleepNeed", 480),
            sleepNeedSet = prefs.contains("sleepNeed"),
            installedAt = installDay(),
            sessionFrom = start,
            hasStepSensor = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null || sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null,
            hasGyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null,
        )
        ui = ui.copy(burn = burn.load(), trail = trails.load(), phone = phoneCtl.load(), setup = setupCtl.load(),
            settings = AppSettings.parse(prefs.getString("settings", null)), ai = aiCtl.load())
        aiCtl.loadFiles()
        Nudges.arm(app)
        // 4.1: the heart tests (one at a time, fed from the band, GPS and steps below) and A21's real maximum for the zones
        LabSounds.play = { k -> uiSound(k) }
        Lab.init(app, { ui }, { on, _ -> labHold(on) }) { l -> ui = ui.copy(lab = l, realMax = realMaxOf(l), threshold = thresholdOf(l)); labFixChanged() }
        // 4.1 L2: the band buzz (off by default); a tap cut off by a stopped app gets its strength back at start
        BandBuzzer.onState = { b -> main.post { ui = ui.copy(buzz = b) } }
        ui = ui.copy(buzz = BandBuzzer.state(app))
        BandBuzzer.restoreIfCut(app)
        // 4.3: outside the app (Outside.kt): the parts get the beats and the tick; a part that needs the band link with
        // the screen off holds the record service's notification (as a screen-off heart test does)
        Out.attach(app, { ui }, { o -> ui = ui.copy(out = o) }) { on -> outHold(on) }
        // 4.6 W2: a day tag changes the usual ranges, so the insights are worked out again
        Out.again = { main.post { recompute() } }
        // 4.0 E13: Do Not Disturb read from the system's own filter (no notification access): changes while the app runs
        ContextCompat.registerReceiver(app, dndChange, IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        DndLog.sample(app)
        // 4.6 Y2: a recording Android stopped mid-session is picked up here when its last checkpoint is under 10 minutes
        // old (before anything reads ui.recording: a record service Android starts again then carries on); an older one
        // is closed below with what was saved
        val stopped = pickUp()
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                archive.load()
                Loaded(loadRecoveries(), loadSessions(), Doings.load(app), loadCounter())
            }
            counterSamples = ArrayList(loaded.counter)
            ui = ui.copy(recoveries = loaded.recoveries, sessions = loaded.sessions, marks = loaded.marks)
            stopped?.let { closeStopped(it) }
            showSession(null)
            recompute()
            hist.onLoaded()
            refreshHeart(true)
        }
    }

    private class Loaded(val recoveries: List<RecoveryResult>, val sessions: List<SessionMeta>, val marks: List<DoingMark>, val counter: List<CounterSample>)

    /**
     * 4.6 Y2 (start-up): the checkpoint a stopped recording left. Under 10 minutes old: the same CSV and route files are
     * opened again for appending and the session carries on (the tick, GPS, sensors and the record service follow on the
     * next main-thread turn, once the whole engine is built). A recording with Y6 simulated seconds is deleted, never
     * picked up. Returns the checkpoint to close (too old, or its log is gone), else null.
     */
    private fun pickUp(): RecCheckpoint? {
        val cp = Reliable.pending(app) ?: return null
        val now = System.currentTimeMillis()
        val p = RecResume.decide(cp, now)
        if (p is RecPick.Drop) { Reliable.dropped(app, cp); return null }
        if (p !is RecPick.Resume) return cp
        // C-7: a recording an older build left in the external folder is moved into files/rec; C-39 (critic round 2):
        // here, before it is opened again (the background mover started by MainActivity skips a pending log), so
        // nothing is appended to a file the mover copies and deletes
        val f = AppFiles.claimLog(app, File(cp.log)).takeIf { it.exists() } ?: File(File(app.filesDir, "rec"), File(cp.log).name)
        val tf = File(File(app.filesDir, "tracks"), "${cp.trackStart}.csv")
        try {
            if (!f.exists()) return cp
            log = SafeIo.appender(f).bufferedWriter() // 5.2 B8: through Z1
            logFile = f
            recordAt = cp.start
            splitsDone = cp.splits
            zoneSecs.fill(0)
            cp.zoneSecs.take(zoneSecs.size).forEachIndexed { i, v -> zoneSecs[i] = v }
            trackOut = try { SafeIo.appender(tf).bufferedWriter() } catch (_: Exception) { null }
            baro.start(cp.trackStart, append = true)
            ui = ui.copy(
                recording = true, rows = cp.rows, logName = f.name, track = emptyList(), trackStats = null, trackStart = cp.trackStart,
                shownSession = null, recordS = (now - cp.start) / 1000, zoneSecs = zoneSecs.toList(), sessionFrom = cp.start, screenOff = null,
            )
            Reliable.resumed(cp, p.gapMs, now)
        } catch (_: Exception) {
            try { log?.close() } catch (_: Exception) {}
            log = null
            return cp
        }
        main.post {
            if (!ui.recording || recordAt != cp.start) return@post
            startLocation()
            updateSensors()
            try {
                ContextCompat.startForegroundService(app, Intent(app, RecordService::class.java))
            } catch (e: Exception) {
                screenOffUnavailable(e.javaClass.simpleName)
            }
            main.removeCallbacks(tick)
            main.post(tick)
            registerBt()
            scope.launch {
                val pts = withContext(Dispatchers.IO) { Reliable.points(tf) }
                if (ui.recording && recordAt == cp.start) ui = ui.copy(track = (pts + ui.track).distinctBy { it.t }.sortedBy { it.t })
            }
        }
        return null
    }

    /** 4.6 Y2 (start-up): a session too old to pick up is closed with what was saved and joins the list of sessions. */
    private suspend fun closeStopped(cp: RecCheckpoint) {
        val tf = File(File(app.filesDir, "tracks"), "${cp.trackStart}.csv")
        val pts = withContext(Dispatchers.IO) { Reliable.points(tf) }
        var metres: Double? = null
        val st = if (pts.size >= 2) withContext(Dispatchers.Default) { TrackMath.stats(pts, hpa = RecBaro.load(app, cp.trackStart)) } else null
        // 4.15.2: one that started by itself is kept by D9's rule here too (else its log, route and checkpoint go quietly)
        if (!AutoRec.keep(app, cp.trackStart, pts.lastOrNull()?.t ?: cp.at, pts.lastOrNull()?.t, st?.distanceM ?: 0.0, st?.movingS)) {
            withContext(Dispatchers.IO) { RecBaro.file(app, cp.trackStart).delete() }
            Reliable.dropped(app, cp)
            return
        }
        if (st != null) {
            val meta = SessionMeta(cp.trackStart, pts.last().t, st.distanceM, pts.size)
            if (ui.sessions.none { it.start == meta.start }) {
                withContext(Dispatchers.IO) { try { File(app.filesDir, "tracks/index.csv").zAppend(meta.line() + "\n") } catch (_: Exception) {} }
                ui = ui.copy(sessions = (ui.sessions + meta).sortedByDescending { it.start })
            }
            metres = st.distanceM
        } else {
            withContext(Dispatchers.IO) { tf.delete() }
        }
        Reliable.closed(app, cp, metres, pts.size)
    }

    // ---------------------------------------------------------------- the screen comes and goes

    fun onVisible() {
        visible = true
        if (ScreenUse.wantsLocation(screen, true, ui.recording, Lab.needsFix)) startLocation() // C-10: GPS only where it is shown
        // 6.0 C-53 (c): the phone's steps made again on opening (with the readings kept while closed), not up to 30 s later
        refreshPhoneDays(System.currentTimeMillis(), ui)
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
        // 5.1.3: the band's link at its usual pace on screen; the day trail's GPS at its on-screen pace
        bandPace(true)
        TrailService.relisten(app)
        // round 5 C-124: Android ended the process mid-walk (or heat stopped the trail): opening Air Live brings it back
        // round 6 C-148: off the main thread (it reads doing.csv)
        Thread { try { Trails.resume(app, "open") } catch (_: Exception) {} }.apply { isDaemon = true }.start()
        armWake()
    }

    /**
     * 5.1.3: with no Air Live screen open the band's link asks for the low-power connection interval (about 100 ms instead of
     * 30 to 50: fewer radio wake-ups; the heart still comes once a second). Android may decline; nothing else changes.
     */
    private fun bandPace(onScreen: Boolean) {
        val g = gatt ?: return
        try { g.requestConnectionPriority(if (onScreen) BluetoothGatt.CONNECTION_PRIORITY_BALANCED else BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER) } catch (_: Exception) {}
    }

    fun onHidden() {
        visible = false
        scope.launch(Dispatchers.IO) { liveHeart.flush(); liveHrv.flush() }
        main.removeCallbacks(beatLoop)
        if (!ui.recording && !Lab.keepAlive && !Out.keepAlive) quiet()
        // 5.1.3 (review): a hold (tilt guard, sleep sounds, the alarm) keeps the band and the tick, not the map's GPS
        else if (!ScreenUse.wantsLocation(screen, false, ui.recording, Lab.needsFix)) stopLocation()
        // 5.1.3: a recording goes on in low power (GPS every 10 s handed over every 2 minutes, no network location)
        relocate()
        armWake()
        bandPace(false)
        TrailService.relisten(app)
        updateSensors()
        log?.flush()
        try { trackOut?.flush() } catch (_: Exception) {}
        burn.onVisible(false)
        trails.onVisible(false)
        phoneCtl.onVisible(false)
        scope.launch { try { hist.scheduleBackground(health.backgroundAllowed()) } catch (_: Exception) {} }
    }

    /** The app is on screen (the trail and phone controllers ask). */
    fun isVisible() = visible
    fun hostOpen(i: Intent) = host?.open(i)
    fun hostAskPerms(p: Array<String>) = host?.askPerms(p)
    /** C-47 (critic round 2): any Health Connect sheet (Setup's own step and its Turn on too) is the one ask. */
    fun hostAskHealth(p: Set<String>) { noteHcAsked(HcAutoAsk.marks(sheet = true, wasSeen = ui.setup.seen, seenNow = ui.setup.seen)); askHealthSafe(p) }

    /**
     * Round 6 C-128: every Health Connect permission sheet passes here: shown only when Health Connect can run on this phone
     * (else the Install / Update step, as Setup's), and a sheet that will not open is caught (MainActivity.askHealth).
     */
    private fun askHealthSafe(p: Set<String>) {
        val st = try { health.sdkStatus() } catch (_: Exception) { HealthConnectClient.SDK_UNAVAILABLE }
        if (HcGate.canAsk(st)) host?.askHealth(p) else allowHistory()
    }

    /** Round 6 C-128: the sheet's launch threw (MainActivity): Health Connect is missing or broken; Setup's step shows it. */
    fun onHealthSheetFailed() {
        val st = try { health.sdkStatus() } catch (_: Exception) { HealthConnectClient.SDK_UNAVAILABLE }
        ui = ui.copy(hc = if (st == HealthConnectClient.SDK_AVAILABLE) HcState.ERROR else HcState.MISSING, hcError = HcGate.FAILED)
    }
    fun hostRationale(p: String) = host?.rationale(p) ?: false
    /** 4.0: open a Settings screen; false when this phone has nothing for the intent (the guide tries the next link). */
    fun hostTryOpen(i: Intent): Boolean = host?.let { h -> try { h.open(i); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false } } ?: false
    fun setSetup(v: SetupUi) { noteHcAsked(HcAutoAsk.marks(sheet = false, wasSeen = ui.setup.seen, seenNow = v.seen)); ui = ui.copy(setup = v) }
    private fun noteHcAsked(on: Boolean) { if (on && !prefs.getBoolean("hcAsked", false)) prefs.edit().putBoolean("hcAsked", true).apply() }
    fun setTrail(t: TrailUi) { ui = ui.copy(trail = t) }
    fun minutesRange(from: LocalDate, to: LocalDate): Map<LocalDate, Minutes> = archive.minutesRange(from, to)
    fun dayRecs(): List<DayRec> = archive.days()

    /** 4.8: scale and food records from any app in Health Connect (read only); null when Health Connect cannot be read now. */
    suspend fun scaleFood(from: Instant, to: Instant): ScaleFoodRows? = try { health.scaleFood(from, to) } catch (_: Exception) { null }

    /** 4.8 R8 / R11: the band's calorie records (active and total) and floor blocks from Health Connect; null before the band's app is known or when it cannot be read now. */
    suspend fun bandKcal(from: Instant, to: Instant): List<HcRow>? {
        val src = prefs.getString("bandSource", null) ?: return null
        return try { health.bandKcal(src, from, to) } catch (_: Exception) { null }
    }

    /** 4.9: the band's sleep sessions ending in [from, to] with their stage runs (oldest first); null before the band's app is known or when it cannot be read now. */
    suspend fun nightStages(from: Instant, to: Instant): List<NightRuns>? {
        val src = prefs.getString("bandSource", null) ?: return null
        return try { health.nightStages(src, from, to) } catch (_: Exception) { null }
    }

    /** 4.9 P10: the band's SpO2 readings in [from, to]; null before the band's app is known or when it cannot be read now. */
    suspend fun spo2(from: Instant, to: Instant): List<HcRow>? {
        val src = prefs.getString("bandSource", null) ?: return null
        return try { health.spo2(src, from, to) } catch (_: Exception) { null }
    }

    /** 4.9: the kept stage runs of the night that ended on [d] (the heart graph's lane store, kept since 4.2c); null = none kept. */
    fun keptStages(d: LocalDate): List<StageRun>? = try { laneStore.get(d)?.stages } catch (_: Exception) { null }

    /** 4.8 T8: the phone step counter's kept readings (one a minute while Air Live listens; 5.1.2: also every 15 minutes
     *  with Air Live closed, kept for good, thinned after 2 days). */
    fun phoneCounter(): List<CounterSample> = try { ArrayList(counterSamples) } catch (_: Exception) { emptyList() }
    fun sound(): Sounds? = if (ui.settings.sounds) snd() else null
    fun addSessions(m: List<SessionMeta>) { if (m.isNotEmpty()) ui = ui.copy(sessions = (ui.sessions + m).distinctBy { it.start }.sortedByDescending { it.start }) }
    fun setPhone(p: PhoneUi) { ui = ui.copy(phone = p) }
    fun again() = recompute()

    /** A notification (circuit hour, still alert, a meeting's calm) opened the app: show its page. */
    /** [run] false (C-6: not one of the app's own doors): open the page without starting anything. */
    fun openFrom(action: String?, run: Boolean = true) {
        val page = when (action) {
            Nudges.OPEN_CIRCUIT, Nudges.OPEN_BURN -> BURN_PAGE
            Nudges.OPEN_CALM, Nudges.OPEN_PHONE -> PHONE_PAGE
            Nudges.OPEN_MAP -> MAP_PAGE
            TrailService.OPEN -> PLACES_PAGE
            else -> return
        }
        ui = ui.copy(goPage = page, goScreen = null, goNonce = ui.goNonce + 1)
        if (!run) return
        if (action == Nudges.OPEN_CIRCUIT) burn.cmd(BurnCmd.Start) { askHealthSafe(it) } // round 6 C-128
        if (action == Nudges.OPEN_CALM) phoneCtl.cmd(PhoneCmd.Breathe)
    }

    /** The still alert's snooze came from the notification. */
    fun onNudgeSettings() = main.post { burn.reloadSettings() }

    override fun burn(c: BurnCmd) = burn.cmd(c) { askHealthSafe(it) } // round 6 C-128: Weight's "Read weigh-ins" and the rest
    override fun trail(c: TrailCmd) = trails.cmd(c)
    override fun phone(c: PhoneCmd) = phoneCtl.cmd(c)
    override fun hist(c: HistCmd) {
        hist.cmd(c) { allowOlder() }
        // M10 delete covers the live heart seconds too
        if (c is HistCmd.DeleteBefore) scope.launch(Dispatchers.IO) {
            liveHeart.deleteBefore(c.date); synchronized(heartCache) { heartCache.clear() }
            // 4.2c: the kept lanes, live HRV and notes before that day go too
            laneStore.deleteBefore(c.date); liveHrv.deleteBefore(c.date); synchronized(laneCache) { laneCache.clear() }
            val cut = c.date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            noteStore.all().filter { it.atMs < cut }.forEach { noteStore.remove(it.atMs) }
            main.post { ui = ui.copy(notesStamp = ui.notesStamp + 1) }
        }
        if (c is HistCmd.DeleteAll) scope.launch(Dispatchers.IO) {
            liveHeart.deleteAll(); synchronized(heartCache) { heartCache.clear() }
            laneStore.deleteAll(); liveHrv.deleteAll(); noteStore.deleteAll(); synchronized(laneCache) { laneCache.clear() }
            // 5.2 F10: the light read for What helps your sleep is read again from the (now empty) files
            lightFor = null; lightPast = emptyMap()
            // 4.3: the widgets' last values (outside/live.txt) go too
            try { File(app.filesDir, "outside/live.txt").delete() } catch (_: Exception) {}
            // 4.4: the phone's own sensing (bed-motion nights, metronome runs, the stride, the desk log) and the games' files
            for (d in listOf("sense", "games")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.state.prefs.keys.filter { k -> listOf("c15.", "c16.", "c18.", "c19.", "c20.", "k3.", "k5.").any { k.startsWith(it) } && !k.endsWith(".on") }.forEach { Out.setPref(it, null) } }
            // 4.5: the evening's logs (alarms, mornings), the Today board's (guesses, facts shown) and the plans' (spikes,
            // promises, floor days, the forecast); each part also clears its live state
            for (d in listOf("eve", "board", "plans")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Eve(EveCmd.Cleared)); Out.cmd(OutCmd.Board(BoardCmd.Cleared)); Out.cmd(OutCmd.Plans(PlanCmd.Cleared)) }
            // 4.6: the live checks (audit, dropped readings), the recorder's checkpoints and screen-off tests, the day tags
            // and the method log
            for (d in listOf("guard", "rely", "tags", "trust")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Guard(GuardCmd.Cleared)); Out.cmd(OutCmd.Rely(RelyCmd.Cleared)); Out.cmd(OutCmd.Tags(TagCmd.Cleared)); Out.cmd(OutCmd.Trust(TrustCmd.Cleared)) }
            // 4.7: the experiments, the marked changes and saved filters, the decisions, illness dates and own log buttons
            for (d in listOf("exp", "read", "after")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Exp(ExpCmd.Cleared)); Out.cmd(OutCmd.Read(ReadCmd.Cleared)); Out.cmd(OutCmd.After(AfterCmd.Cleared)) }
            // 4.8: waist and weigh-in marks, cravings and the medicine log, the price list and goals
            for (d in listOf("scale", "food", "price")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Scale(ScaleCmd.Cleared)); Out.cmd(OutCmd.Food(FoodCmd.Cleared)); Out.cmd(OutCmd.Price(PriceCmd.Cleared)) }
            // 4.9: the night's kept cycles and wake-ups, the sleep habits' logs (trip plans, light samples, first-hour marks) and
            // the bedside's wind-down and wake-mission logs
            for (d in listOf("cycles", "habits", "bedside")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Cycles(CyclesCmd.Cleared)); Out.cmd(OutCmd.Habits(HabitsCmd.Cleared)); Out.cmd(OutCmd.Bedside(BedsideCmd.Cleared)) }
            // 4.10: the reset menu and its log, the day-kind and walking-speed caches, the phone's gauge logs (pressure,
            // tilt, loud listening, lift or stairs) and the offline map pack (the region file names where you are)
            for (d in listOf("pulse", "ways", "gauges", "mappack")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Pulse(PulseCmd.Cleared)); Out.cmd(OutCmd.Ways(WaysCmd.Cleared)); Out.cmd(OutCmd.Gauges(GaugesCmd.Cleared)); Out.cmd(OutCmd.MapPack(MapPackCmd.Cleared)) }
            // 4.11: the check-up days and chest-breathing traces, the stand-ups and added sessions, the blood pressure and
            // blood-test logs and doctor sheets, the strap's pairing and beat logs
            for (d in listOf("checks", "effort", "records", "strap")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Checks(ChecksCmd.Cleared)); Out.cmd(OutCmd.Effort(EffortCmd.Cleared)); Out.cmd(OutCmd.Records(RecordsCmd.Cleared)); Out.cmd(OutCmd.Strap(StrapCmd.Cleared)) }
            // 4.12: benchmarks and rep-speed notes, effort ratings, sweat tests and the week sketch, angles, stair tests and
            // the walk-to-run plan, route pauses and photo pins (the photos themselves stay in the gallery)
            for (d in listOf("strength", "training", "measure", "outing")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Strength(StrengthCmd.Cleared)); Out.cmd(OutCmd.Training(TrainingCmd.Cleared)); Out.cmd(OutCmd.Measure(MeasureCmd.Cleared)); Out.cmd(OutCmd.Outing(OutingCmd.Cleared)) }
            // 4.13: saved chart views and your own numbers, the month card's "seen" mark, day notes (the lanes keep nothing;
            // the language, sunlight and day-end choices are settings in Out's prefs and stay as set)
            for (d in listOf("lanes", "views", "ranks", "daynotes", "look")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Lanes(LanesCmd.Cleared)); Out.cmd(OutCmd.Views(ViewsCmd.Cleared)); Out.cmd(OutCmd.Ranks(RanksCmd.Cleared)); Out.cmd(OutCmd.Notes(NotesCmd.Cleared)); Out.cmd(OutCmd.Look(LookCmd.Cleared)) }
            // 4.14: the encryption key's marker and restore notes, the request ledger, the push log, export and digest files,
            // the doors' allowed apps and buzz log, the charge-time log, the lock's state and the demo year (the switches
            // themselves are settings in Out's prefs and stay as set; each part's Cleared drops its own live state)
            for (d in listOf("safe", "ledger", "push", "formats", "doors", "charge", "lock", "demo")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.Safe(SafeCmd.Cleared)); Out.cmd(OutCmd.Ledger(LedgerCmd.Cleared)); Out.cmd(OutCmd.Push(PushCmd.Cleared)); Out.cmd(OutCmd.Formats(FormatsCmd.Cleared)) }
            main.post { Out.cmd(OutCmd.Doors(DoorsCmd.Cleared)); Out.cmd(OutCmd.Charge(ChargeCmd.Cleared)); Out.cmd(OutCmd.Lock(LockCmd.Cleared)); Out.cmd(OutCmd.Demo(DemoCmd.Cleared)) }
            // 4.14b: the day games' boards and bests, the catch-up nudge log, the pattern cards' cache, the captured hexes, the
            // dashboard's pins and order (the session games' results are heart-test results and go with them above)
            for (d in listOf("daygames", "catch", "patterns", "capture", "dash")) try { File(app.filesDir, d).deleteRecursively() } catch (_: Exception) {}
            main.post { Out.cmd(OutCmd.DayGames(DayGamesCmd.Cleared)); Out.cmd(OutCmd.Catch(CatchCmd.Cleared)); Out.cmd(OutCmd.Patterns(PatternsCmd.Cleared)); Out.cmd(OutCmd.Capture(CaptureCmd.Cleared)); Out.cmd(OutCmd.Dash(DashCmd.Cleared)) }
            // C-7: the trails and their towns, weather and Wi-Fi marks, the recordings and their routes, the doing and
            // phone-steps logs, the recovery log, share copies and exports, and the folder older builds wrote outside
            // (a recording still running keeps its two files)
            val keep = if (ui.recording) setOfNotNull(logFile?.absolutePath, File(File(app.filesDir, "tracks"), "$recordAt.csv").absolutePath) else emptySet()
            AppFiles.wipeHistory(app.filesDir, keep)
            AppFiles.wipeExternal(app)
            // 6.0 C-140: heart tests, named places, the phone's own logs and the Quick log, Weight's typed logs, the rooms, the AI
            // request log (its key stays) and Google's cached readings go too; each screen drops what it showed now
            AppFiles.wipePrivate(app.filesDir)
            main.post {
                ui.lab.results.forEach { Lab.cmd(LabCmd.Delete(it.t, it.key)) }
                ui.trail.named.forEach { trails.cmd(TrailCmd.Forget(it.id)) }
                trails.cmd(TrailCmd.Room(RoomCmd.DeleteAll))
                aiCtl.cmd(AiCmd.DeleteSent(null))
                phoneCtl.cleared()
                Out.cmd(OutCmd.Cloud(CloudCmd.Cleared)) // round 7 C-173: the Google account screen drops the readings it held
                ui = ui.copy(burn = ui.burn.copy(runs = burn.store.runs()))
            }
            main.post { ui = ui.copy(sessions = emptyList(), recoveries = emptyList(), marks = emptyList()); trails.cmd(TrailCmd.Day(LocalDate.now())) }
            main.post { ui = ui.copy(notesStamp = ui.notesStamp + 1) }
        }
        if (c is HistCmd.ViewDay) trails.cmd(TrailCmd.Day(c.date ?: LocalDate.now()))
        if (c is HistCmd.Meter) host?.meter(c.on)
        // the frame meter files the history view's frames under its own name
        if (c is HistCmd.Open) host?.page("HISTORY")
        if (c is HistCmd.Close) host?.page(screen ?: PAGES.getOrElse(page) { "?" })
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
        // 6.0 C-67: while a band is linked (or wanted) the Bluetooth watch stays, so Bluetooth back on relinks with the app closed
        if (wanted == null) unregisterBt()
    }

    /** The screen was closed for good (not a rotation) and nothing is recording: let go of the band, as 2.0 did. */
    fun closeIfIdle() {
        if (ui.recording || visible || Lab.keepAlive || Out.keepAlive) return
        stopScan()
        wanted = null
        unregisterBt() // 6.0 C-67: no band wanted, no Bluetooth watch
        if (gatt != null) Pwr.off(app, PwrPart.BT_BAND)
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
        if (ScreenUse.wantsLocation(screen, visible, ui.recording, Lab.needsFix)) startLocation()
        ui = ui.copy(stepsAllowed = Doings.allowed(app))
        updateSensors()
        startDoing()
        if (!bluetoothAllowed()) status(if (Build.VERSION.SDK_INT >= 31) RlHeartGone.NEARBY_OFF else RlHeartGone.LOCATION_PERM_OFF) // round 7 C-172
        else autoStart()
    }

    fun onHealthAnswer() {
        setupCtl.onHealth()
        health.forget() // new permissions: fetch the 30-day history and workouts again now
        refreshHistory()
    }

    /** 4.13 V10: the hour the day ends moved (DayClock): the 30-day history read again now, so those days take the new hours. */
    fun dayEndMoved() {
        health.forget()
        refreshHistory()
    }

    private fun status(text: String) {
        ui = ui.copy(status = text)
    }

    /** Round 6 C-143: the phone's Location switch (any provider below Android 9). */
    private fun phoneLocationOn(): Boolean = try {
        androidx.core.location.LocationManagerCompat.isLocationEnabled(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
    } catch (_: Exception) { true }

    // ---------------------------------------------------------------- Bluetooth heart rate (2.0, unchanged)

    private val adapter: BluetoothAdapter?
        get() = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    override fun scan() {
        if (ui.scanning) return
        userStopped = false
        // 6.0 C-67: with a band set, Connect links to it straight away (the scan below still lists bands to pick another)
        if (wanted != null && !ui.connected && adapter?.isEnabled == true && bluetoothAllowed()) {
            lastAutoAt = SystemClock.elapsedRealtime()
            reconnect()
        }
        if (!bluetoothAllowed()) {
            // round 6 C-143: said first, so a refused-twice dialog (Android shows none) still leaves a visible reason
            status(if (Build.VERSION.SDK_INT >= 31) RlHeartGone.NEARBY_OFF else RlHeartGone.LOCATION_PERM_OFF) // round 7 C-172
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
        // round 6 C-143: Location off matters below Android 12 only (8-11 included), said as a reason HEART and the Band sheet draw
        ui = ui.copy(
            scanning = true,
            found = sortedFound(),
            status = RlHeartGone.scanStatus(Build.VERSION.SDK_INT, phoneLocationOn(), found.isNotEmpty()),
        )
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        Pwr.on(app, PwrPart.SCAN_BAND)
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
            // round 6 C-143: Location off (below Android 12) stays the reason; "Turn Location on" only where it is one
            if (RlHeartGone.locationNeeded(Build.VERSION.SDK_INT) && !phoneLocationOn()) status(RlHeartGone.LOCATION_OFF)
            else status("No band found. In Google Health turn Share heart rate off and on until it says \"Waiting to connect\", then tap Scan. Still nothing: turn this phone's Bluetooth off and on.")
        } else if (!sawAdvert) {
            status("The band is paired but not seen sharing heart rate. Tap it to try, or turn Share heart rate off and on in Google Health, then Scan.")
        }
    }

    private fun stopScan() {
        main.removeCallbacks(scanTimeout)
        if (!ui.scanning) return
        ui = ui.copy(scanning = false)
        Pwr.off(app, PwrPart.SCAN_BAND)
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
                // 6.0 C-67: with a band set but not linked the list still fills (tap one to link), never dropped
                if (ui.connected) return@post
                val air = fitbit || name?.contains("air", ignoreCase = true) == true
                if (autoScan && heartRate && air && ui.device == null) {
                    autoScan = false
                    connect(found.getValue(r.device.address))
                    return@post
                }
                ui = ui.copy(found = sortedFound(), status = "Tap your band to connect")
            }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                // 5.1.2 part 2 (review): stopScan() skips its off once scanning is false, so the failed scan logs it here
                if (ui.scanning) Pwr.off(app, PwrPart.SCAN_BAND)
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
        // 4.6: letting the band go ends a simulation (Y6) and closes a dropout on purpose (Y4: not the band's doing)
        if (simActive) { LiveGuard.stopSim(); simStop() }
        LiveGuard.letGo(System.currentTimeMillis())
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
            if (!simActive) heartGone()
        }
    }

    /** 2.0: straight to the band used last time, otherwise scan and take the first Fitbit band seen sharing heart rate. */
    private fun autoStart(force: Boolean = false) {
        if (userStopped || ui.connected || ui.device != null || ui.scanning) return
        if (!force && !visible && !ui.recording && !Lab.keepAlive && !Out.keepAlive) return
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
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                // 6.0 C-67: a band you linked links again by itself once Bluetooth is back (autoStart skips it: device stays set)
                BluetoothAdapter.STATE_ON -> main.postDelayed({
                    if (wanted != null && !ui.connected && !userStopped) {
                        lastAutoAt = SystemClock.elapsedRealtime()
                        status("Bluetooth is back on. Linking to your band again…")
                        reconnect()
                    } else autoStart()
                }, 800)
                BluetoothAdapter.STATE_OFF -> if (wanted != null) {
                    // 6.0 C-67: Bluetooth off may bring no disconnect callback: the link is marked down here, so it relinks
                    if (bandLinked || ui.connected) main.post {
                        if (gatt != null) Pwr.off(app, PwrPart.BT_BAND)
                        gatt?.close(); gatt = null
                        clearOps()
                        LiveGuard.linkReset()
                        bandLinked = false
                        if (!simActive) { ui = ui.copy(connected = false); heartGone() }
                    }
                    status("Bluetooth is off. Turn it on and Air Live links to your band again by itself.")
                }
            }
        }
    }

    private fun reconnect() {
        val d = wanted ?: return
        // 6.0 C-67: with Bluetooth off a connect cannot land; the STATE_ON receiver and the tick try again
        if (adapter?.isEnabled != true) return
        gatt?.close()
        gatt = try { d.connectGatt(app, true, gattCallback, BluetoothDevice.TRANSPORT_LE) } catch (_: Exception) { null }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Pwr.on(app, PwrPart.BT_BAND)
                main.post {
                    connectedAt = SystemClock.elapsedRealtime()
                    linkLog.onConnect(System.currentTimeMillis())
                    lockedThisLink = false
                    // 4.6 W13 a new link: the filter forgets its neighbours; Y6 the band's own link state under a simulation
                    LiveGuard.linkReset()
                    bandLinked = true
                    // round 5 C-68: the packet count is this link's, so every relink waits for its own first beat (12 s) before
                    // it says Share heart rate is off
                    ui = ui.copy(connected = true, hrPackets = 0, status = if (simActive) ui.status else "Connected. Reading everything the band shares…")
                }
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Pwr.off(app, PwrPart.BT_BAND)
                g.close()
                main.post {
                    if (gatt === g) gatt = null
                    clearOps()
                    // 4.6: the filter forgets its neighbours; under a simulation (Y6) the made-up link stays on show
                    LiveGuard.linkReset()
                    bandLinked = false
                    // 6.0 C-51 / C-52: the link is down, so its last beat is no longer "now" (lastHr keeps it, with its time)
                    if (!simActive) { ui = ui.copy(connected = false); heartGone() }
                    if (wanted != null) BandBuzzer.linkDropped(app)
                    linkLog.onDown(System.currentTimeMillis(), dropped = wanted != null)
                    ui = ui.copy(link = linkLog.ui(System.currentTimeMillis()))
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

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) main.post { if (gatt === g) linkLog.onRssi(rssi, System.currentTimeMillis()) }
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
        // 5.1.3: linked with no Air Live screen open: the low-power link pace once the services are known
        if (!visible) main.postDelayed({ if (!visible) bandPace(false) }, 2_000L)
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
        Pwr.count(app, PwrPart.BT_PACKETS)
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
        // 4.6 W13: a jump of more than 40 that the next reading does not confirm is dropped before anything uses it
        main.post { LiveGuard.offer(System.currentTimeMillis(), r).forEach { heartIn(it, sim = false) } }
    }

    // 4.6 Y6 the simulated heart source (LiveGuard.kt): while it runs the app shows a made-up link (ui.connected) and the
    // band's real link state is kept here; Y4: the newest real beat, for the dropout watcher
    private var simActive = false
    private var simFedAt = 0L
    private var simRec = false
    private var bandLinked = false
    private var lastBandBeat = 0L

    /**
     * One reading after the glitch filter (4.6 W13), or [sim] = a made-up one (Y6). A band reading is always kept as
     * history (live seconds, beat intervals, link counts); while the simulation runs it is not shown. A simulated one feeds
     * every live screen and is never kept: no live seconds, no beat intervals, no link counts, no lab or outside part.
     */
    private fun heartIn(r: HeartRate.Reading, sim: Boolean) {
        val now = System.currentTimeMillis()
        if (!sim) {
            linkLog.onBpm(now)
            liveHeart.onBpm(now, r.bpm)
            if (r.rrMs.isNotEmpty()) liveHrv.onRr(now, r.rrMs)
            lastBandBeat = now
            LiveGuard.beat(now)
            if (simActive) return
        } else simFedAt = now
        lastHrAt = SystemClock.elapsedRealtime()
        if (!sim && !lockedThisLink) {
            lockedThisLink = true
            if (ui.settings.sounds) try { snd()?.chirp() } catch (_: Exception) {}
        }
        rrSinceTick += r.rrMs
        Band.onPacket(r.bpm, r.rrMs)
        if (!sim) Lab.onBpm(now, r.bpm, r.rrMs)
        if (!sim) Out.onBpm(now, r.bpm, r.rrMs)
        ui = ui.copy(
            bpm = r.bpm,
            contact = r.contact,
            energyKj = r.energyKj ?: ui.energyKj,
            rrMs = r.rrMs.lastOrNull() ?: ui.rrMs,
            hrHistory = (ui.hrHistory + r.bpm).takeLast(180),
            hrPackets = ui.hrPackets + 1,
            hrStaleS = 0,
            // 6.0 C-52: the band's newest real reading on the skin and its time ("Last reading 72 · 14:05" once it stops)
            lastHr = if (sim || r.contact == false) ui.lastHr else r.bpm,
            lastHrAt = if (sim || r.contact == false) ui.lastHrAt else now,
            status = if (sim) LiveGuard.simWords() + ": nothing is saved" else "Live from ${ui.device ?: "the band"}",
        )
        if (!sim) catchUp()
    }

    /**
     * 4.6, once a second from the tick: W13 a held jump with no next reading, Y6 the simulated source (it stops when the
     * app leaves the screen or the tick paused), Y4 the dropout watcher (on the band's real link and beats).
     */
    private fun guardSecond() {
        val now = System.currentTimeMillis()
        if (LiveGuard.simOn && (!visible || (simActive && now - simFedAt > 5_000L))) LiveGuard.stopSim()
        if (LiveGuard.simOn != simActive) { if (LiveGuard.simOn) simStart(now) else simStop() }
        if (simActive) LiveGuard.simReading(now)?.let { heartIn(it, sim = true) }
        if (simActive && ui.recording) simRec = true
        if (!ui.recording) simRec = false
        val linked = if (simActive) bandLinked else ui.connected
        val btOn = try { adapter?.isEnabled == true } catch (_: Exception) { false }
        LiveGuard.second(now, (wanted != null || linked) && !userStopped, linked, lastBandBeat, btOn, (ui.spm ?: 0) > 0)
    }

    /**
     * 6.0 C-51 / C-52: the band's link is down: its last bpm, skin contact, beat interval and the readings since the link
     * came up stop being "now" (every live reader gates on them). The newest reading stays in lastHr / lastHrAt, with its time.
     */
    private fun heartGone() {
        lastHrAt = 0L
        ui = ui.copy(bpm = null, contact = null, rrMs = null, hrHistory = emptyList(), hrStaleS = 0)
    }

    private fun simStart(now: Long) {
        simActive = true
        simFedAt = now
        bandLinked = ui.connected
        lastHrAt = 0L
        ui = ui.copy(connected = true, bpm = null, hrHistory = emptyList(), status = LiveGuard.simWords() + ": nothing is saved")
    }

    private fun simStop() {
        simActive = false
        lastHrAt = 0L
        ui = ui.copy(
            connected = bandLinked && gatt != null, bpm = null, hrHistory = emptyList(), hrStaleS = 0,
            status = if (bandLinked && gatt != null) "Simulation off. Waiting for the band's live heart rate…" else "Simulation off.",
        )
    }

    // ---------------------------------------------------------------- Phone location

    private fun startLocation() {
        if (!locationAllowed()) return
        // 5.1.3: already on in another mode (the screen, heat or the budget changed): ask again in the new one
        if (locationOn) return relocate()
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        askGps(lm, wantMode())
        // 5.1.2 part 2: network location only until GPS has a fix (and again when GPS goes quiet: netCheck); 5.1.3: only on screen
        lastGpsAt = 0L
        prevGpsAt = 0L
        network(lm, wantMode().network)
    }

    /** 5.1.3: the mode GPS was asked in (null = not asked); a batched request's hand-over is under way. */
    private var locMode: LocMode? = null
    private var flushing = false

    /** 5.1.3 (Heat.kt): once a second only with an Air Live screen open; else every 10 s handed over every 2 minutes. */
    private fun wantMode(): LocMode = LowPower.mode(visible, labFix, HeatPart.step, HeatPart.stepped)

    @SuppressLint("MissingPermission") // locationAllowed() checked by the callers
    private fun askGps(lm: LocationManager, m: LocMode) {
        try {
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return
            if (gpsReq) { lm.removeUpdates(locationListener); locMode?.let { Pwr.off(app, it.key) } }
            Pwr.on(app, m.key)
            if (m.batchMs > 0 && Build.VERSION.SDK_INT >= 31) {
                // the fixes are taken every m.everyMs and handed over a batch at a time: the phone sleeps in between
                val req = android.location.LocationRequest.Builder(m.everyMs).setMinUpdateIntervalMillis(m.everyMs).setMaxUpdateDelayMillis(m.batchMs).build()
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, req, ContextCompat.getMainExecutor(app), locationListener)
            } else {
                // one by one (on screen; or Android 11 and older, where a fix is handed over only after m.minM metres)
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, m.everyMs, m.minM, locationListener, Looper.getMainLooper())
            }
            locationOn = true
            gpsReq = true
            locMode = m
        } catch (_: Exception) {
            // the old request (if any) was removed above: nothing is asked of GPS now
            Pwr.off(app, m.key)
            gpsReq = false
            locMode = null
        }
    }

    /**
     * 5.1.3: the screen, Android's heat status or the budget changed: GPS in its new mode. A batch's fixes are handed over
     * first (removing a batched request drops them), then the request changes; network location only on screen.
     */
    fun relocate() {
        if (!locationOn || flushing) return
        val m = wantMode()
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (m != locMode || !gpsReq) {
            if (gpsReq && (locMode?.batchMs ?: 0L) > 0L && Build.VERSION.SDK_INT >= 31) try {
                flushing = true
                lm.requestFlush(LocationManager.GPS_PROVIDER, locationListener, FLUSH)
                main.postDelayed(reask, 3_000L) // in case the flush never answers
                return
            } catch (_: Exception) { flushing = false }
            askGps(lm, m)
        }
        if (!m.network) network(lm, false) else netCheck(SystemClock.elapsedRealtime())
    }

    private val reask = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            flushing = false
            if (!locationOn) return
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val m = wantMode()
            if (m != locMode || !gpsReq) askGps(lm, m)
            if (!m.network) network(lm, false)
        }
    }

    /** 5.1.2 part 2: network location's own listener, so it can stop while GPS delivers (LocPlan). */
    private var netOn = false
    private var gpsReq = false

    private fun network(lm: LocationManager, on: Boolean) {
        if (on == netOn) return
        try {
            if (on) {
                if (!lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) return
                Pwr.on(app, PwrPart.NETLOC_APP)
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1_000L, 0f, netListener, Looper.getMainLooper())
                netOn = true
                locationOn = true
            } else {
                Pwr.off(app, PwrPart.NETLOC_APP)
                lm.removeUpdates(netListener)
                netOn = false
            }
        } catch (_: Exception) { if (on) Pwr.off(app, PwrPart.NETLOC_APP) }
    }

    /** Each second while GPS is on: network location off once GPS delivers, back on after 15 s without a GPS fix. */
    private fun netCheck(now: Long) {
        if (!locationOn) return
        val want = wantMode().network && LocPlan.wantNetwork(gpsReq, lastGpsAt, prevGpsAt, now) // 5.1.3: only on screen
        if (want != netOn) network(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager, want)
    }

    /**
     * C-32 / P-17 (critic round 2): a test that needs GPS fixes (the walk test, the pursuer's pace mode) started or ended:
     * GPS follows it, on for the whole test (screen on or off), off after it unless the screen or a recording still wants it.
     */
    private var labFix = false
    private fun labFixChanged() {
        val n = Lab.needsFix
        if (n == labFix) return
        labFix = n
        if (ScreenUse.wantsLocation(screen, visible, ui.recording, n)) startLocation() else stopLocation()
    }

    private fun stopLocation() {
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (gpsReq) locMode?.let { Pwr.off(app, it.key) }
        main.removeCallbacks(reask)
        flushing = false
        lm.removeUpdates(locationListener)
        network(lm, false)
        gpsReq = false
        locMode = null
        locationOn = false
    }

    // All four methods spelled out: on Android 10 and older they are abstract.
    private val netListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = locationListener.onLocationChanged(loc)
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    // All four methods spelled out: on Android 10 and older they are abstract, and a lambda would crash there.
    private val locationListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            val now = SystemClock.elapsedRealtime()
            val gps = loc.provider == LocationManager.GPS_PROVIDER
            Pwr.count(app, PwrPart.FIX_APP)
            if (gps) { prevGpsAt = lastGpsAt; lastGpsAt = now } else if (now - lastGpsAt < 10_000) return // prefer GPS while it has a fix
            if (gps && netOn) netCheck(now)
            // 5.1.3: a batch hands over up to minutes of fixes at once: each keeps its own GPS time, and the age shown is the fix's
            val m = locMode ?: LocMode.FULL
            val wall = System.currentTimeMillis()
            // 5.1.3 (review): from the fix's elapsed-realtime stamp (the phone's own clock, in order), else its GPS time
            val own = if (loc.elapsedRealtimeNanos > 0L) wall - (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000L else loc.time
            val at = if (gps) LowPower.fixTime(own, wall, m) else wall
            fixAt = now - (wall - at).coerceIn(0L, 10 * 60_000L)
            ui = ui.copy(
                lat = loc.latitude,
                lon = loc.longitude,
                accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
                speedMps = if (loc.hasSpeed()) loc.speed else null,
                altM = if (loc.hasAltitude()) loc.altitude else null,
                fixAgeS = ((now - fixAt) / 1000).toInt(),
                locationSource = if (gps) "GPS" else "network",
            )
            if (ui.recording) addPoint(loc, gps, at)
            Lab.onFix(LabFix(at, loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else null,
                if (loc.hasSpeed()) loc.speed else null, if (loc.hasAltitude()) loc.altitude else null))
            catchUp()
        }

        // 5.1.3: a batch: every fix in it, then the second's work once (the CPU may have slept through the ticks)
        override fun onLocationChanged(locations: List<Location>) {
            inBatch = true
            try { for (l in locations) onLocationChanged(l) } finally { inBatch = false }
            catchUp()
        }

        // 5.1.3: the hand-over before a mode change is done: ask in the new mode
        override fun onFlushComplete(requestCode: Int) { if (requestCode == FLUSH) reask.run() else if (requestCode == FLUSH_STOP) stopNow.run() }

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
                hcFails++ // 6.0 C-53 (b): a permission-sheet error retries on the tick's back-off like a failed read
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
                // 6.0 C-69: no Health Connect call may hang the reads: each step has 60 s, then it counts as failed
                if (kotlinx.coroutines.withTimeout(HcFresh.READ_MS) { health.granted() }.none { it in HealthReader.PERMISSIONS }) {
                    ui = ui.copy(hc = HcState.ASK)
                    // 2.0: ask once by itself, so the band's history links without hunting for the button
                    // C-22: not over Setup: Setup has its own Health Connect step (the ask waits until Setup is done)
                    // C-47 (round 2): nor after Setup, where the user answered it (or left it out): see HcAutoAsk
                    if (HcAutoAsk.pops(prefs.getBoolean("hcAsked", false), host != null, ui.setup.seen)) {
                        prefs.edit().putBoolean("hcAsked", true).apply()
                        allowHistory()
                    }
                    return@launch
                }
                if (ui.history == null) ui = ui.copy(hc = HcState.READING)
                val day = kotlinx.coroutines.withTimeout(HcFresh.READ_MS) { withContext(Dispatchers.IO) { health.read() } }
                // 6.0 C-53 (b): a read where some types failed still lands (those types keep today's older rows, named)
                ui = ui.copy(hc = HcState.READY, history = day, hcError = null, hcPartial = health.partial)
                hcFails = 0
                // 6.0 C-53 (c): the steps merged with the phone's are made again from this read at once (not up to 30 s later)
                refreshPhoneDays(System.currentTimeMillis(), ui)
                keepLanes(day)
                refreshHeart(true)
                day.source?.let { burn.store.bandSource = it }
                val bg = kotlinx.coroutines.withTimeoutOrNull(HcFresh.READ_MS) { withContext(Dispatchers.IO) { health.backgroundAllowed() } } ?: ui.burn.bgBand // 6.0 C-69: its own time limit
                if (bg != ui.burn.bgBand) ui = ui.copy(burn = ui.burn.copy(bgBand = bg))
                matchWorkouts()
                keepArchive(day)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                hcFails++
                ui = ui.copy(hc = HcState.ERROR, hcError = "Health Connect did not answer within ${HcFresh.READ_MS / 1000} s")
            } catch (e: Exception) {
                hcFails++
                ui = ui.copy(hc = HcState.ERROR, hcError = "${e.javaClass.simpleName}: ${e.message?.take(140)}")
            }
        }
    }

    // ---------------------------------------------------------------- Once a second

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            // 5.1.3 (review): the whole seconds since the last tick (a tick a band packet or a batch ran can come after 0.95
            // to 5 s): the zones count them all, not one a tick
            val w = System.currentTimeMillis()
            tickCarry += if (tickWall == 0L) 1_000L else (w - tickWall).coerceIn(0L, 5_000L)
            tickSecs = (tickCarry / 1_000L).toInt()
            tickCarry %= 1_000L
            tickWall = w
            tickN++
            netCheck(now)
            // round 5 (3A): the hold's refused start, once more while the floating heart shows; round 6 C-148: only once it is
            // really on screen (unlocked), never milliseconds later under the same keyguard
            if (holdRetry && (!Out.keepAlive || !FloatOverlay.shown)) holdRetry = false
            else if (holdRetry && FloatOverlay.visibleNow(app)) holdStart()
            // 4.6 W13, Y6, Y4 (first: a simulated reading lands before the staleness below is worked out)
            guardSecond()
            // live beats move the heart and the pipes (C-10: only on a screen that draws them)
            if (visible && ScreenUse.beatsMove(screen) && ui.connected && ui.bpm != null && lastHrAt != 0L && now - lastHrAt < 5_000) Hz.poke()
            ui = ui.copy(
                hrStaleS = if (lastHrAt == 0L) 0 else ((now - lastHrAt) / 1000).toInt(),
                linkS = if (ui.connected && connectedAt != 0L) ((now - connectedAt) / 1000).toInt() else 0,
                fixAgeS = if (fixAt == 0L) null else ((now - fixAt) / 1000).toInt(),
            )
            if (ui.connected && lastHrAt != 0L && ui.hrStaleS in 5..3600 && ui.hrStaleS % 5 == 0) {
                status("No beat for ${ui.hrStaleS}s. Is Share heart rate still on?")
            }
            if (ui.connected && ui.hrPackets == 0 && connectedAt != 0L && now - connectedAt > 12_000) {
                status("Linked to the band, but no heart rate yet. In Google Health open Fitbit Air > Share heart rate.")
            }
            if (!ui.connected && ui.device == null && !ui.scanning && now - lastAutoAt > 60_000) autoStart()
            // 6.0 C-67: a linked band whose link never came back (Bluetooth off and on, a reconnect that did not land): one
            // fresh try a minute while Air Live is on screen, never off screen (battery budget)
            else if (visible && !ui.connected && wanted != null && !userStopped && !ui.scanning && now - lastAutoAt > 60_000) {
                lastAutoAt = now
                reconnect()
            }
            // Health Connect reads only while Air Live is on screen (Android refuses background reads)
            if (visible && ui.hc == HcState.READY && now - historyAt > 60_000) refreshHistory()
            // 6.0 C-53 (b): a failed read tries again while Air Live is on screen (30 s, 2 min, then every 5 min), never off screen
            else if (visible && ui.hc == HcState.ERROR && hcFails > 0 && now - historyAt > HcFresh.retryMs(hcFails)) refreshHistory()
            liveSecond()
            heartSecond()
            Lab.onSecond(System.currentTimeMillis())
            Out.onSecond(System.currentTimeMillis(), ui)
            // A16: the signal every 10 s while linked and on screen (or recording), the counts once a second
            // 5.1.3: with the screen off only every minute (each read is a radio exchange and a wake)
            if (ui.connected && (visible || (ui.recording && tickN % 60 == 0L)) && tickN % 10 == 0L) try { gatt?.readRemoteRssi() } catch (_: SecurityException) {}
            linkLog.ui(System.currentTimeMillis()).let { if (it != ui.link) ui = ui.copy(link = it) }
            writeRow()
            armWake()
            main.postDelayed(this, 1_000)
        }
    }

    /**
     * 5.1.3: a recording no longer keeps the CPU awake with no Air Live screen open, and the 1 s Handler counts only the time
     * the phone is awake. A band packet or a batch of fixes (each wakes the phone by itself) runs the second's work when a
     * second has passed since the last one: the rows, the zones and the stop of a recording that started by itself.
     */
    private var tickWall = 0L
    private var tickCarry = 0L
    private var tickSecs = 1
    private var inBatch = false

    private fun catchUp() {
        if (!ui.recording || inBatch || !CpuRule.rowDue(System.currentTimeMillis() - tickWall)) return
        main.removeCallbacks(tick)
        tick.run()
    }

    /**
     * 5.1.3 (review): with no band packets and no fixes (the band away, indoors with no GPS fix, Android 11 and older standing
     * still) nothing else wakes the phone: a recording with no Air Live screen open is woken about once a minute, so its rows,
     * the checks and the stop of one that started by itself go on. Off once a screen shows or the recording ends.
     */
    private var wakeDue = 0L
    private val wakeAlarm = AlarmManager.OnAlarmListener { wakeDue = 0L; catchUp(); armWake() }

    private fun armWake() {
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        if (!ui.recording || visible) {
            if (wakeDue != 0L) { try { am.cancel(wakeAlarm) } catch (_: Exception) {}; wakeDue = 0L }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (wakeDue != 0L && wakeDue - now > 30_000L) return
        try {
            am.cancel(wakeAlarm)
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + 60_000L, "AirLive:rec", wakeAlarm, main)
            wakeDue = now + 60_000L
        } catch (_: Exception) { wakeDue = 0L }
    }

    /** 3.0: zones, recovery, cadence, phone steps and the activity guess, once a second. */
    private fun liveSecond() {
        if (tickN % 5 == 0L) guessDoing()
        val s = ui
        val fresh = RecoveryDetector.freshBpm(s.connected, s.bpm, s.hrStaleS, s.contact) // C-21: no skin contact = no fresh beat
        val z = s.zones
        if (fresh != null && z != null) zoneSecs[z.zoneOf(fresh)] += tickSecs
        recovery.effortMin = z?.bounds?.get(2) ?: 120
        val nowMs = System.currentTimeMillis()
        // 4.6 Y6: a simulated heart never makes a recovery result (they are kept as history)
        val result = recovery.feed(nowMs / 1000, if (simActive) null else fresh)
        var recoveries = s.recoveries
        if (result != null) {
            recoveries = (recoveries + result).takeLast(60)
            saveRecovery(result)
            uiSound(UiSound.CHIME) // 4.0: chimes only with Sounds on
        }
        val rv = recovery.view(nowMs / 1000, fresh)
        val spm = cadence.spm(nowMs)
        var gap = s.phoneGap
        // C-15: the counter only reports a change; while it listens, its last value is the count now, kept every 10 minutes
        counter?.let { c -> if (stepsOn && counterFresh && nowMs - (counterSamples.lastOrNull()?.t ?: 0L) >= PhoneSteps.SAMPLE_MS) CounterSample(nowMs, c.count, PhoneCounter.boot(app)).let { n -> counterSamples.add(n); saveCounter(n) } }
        // 5.1.2 A: the readings kept with Air Live closed join the engine's, and the last 14 days' steps are made, off the
        // main thread (the file is kept for good; the engine holds its last 15 days)
        if (tickN % 30 == 0L || (s.phoneDays.isEmpty() && counterSamples.isNotEmpty())) refreshPhoneDays(nowMs, s)
        if (tickN % 10 == 0L) gap = phoneGap(nowMs)
        var stats = s.trackStats
        if (s.recording && (tickN % 5 == 0L || stats == null) && s.track.size >= 2) {
            stats = TrackMath.stats(s.track, hpa = baro.snapshot())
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
        // 4.6 Y6: alerts can be tried on a simulated heart, but a BURN circuit running then keeps no simulated heart line
        burn.second(nowMs, if (simActive && ui.burn.live != null) ui.copy(connected = false) else ui)
        showSecond(nowMs)
        trails.second(nowMs)
        phoneCtl.second(nowMs)
    }

    // ---------------------------------------------------------------- 2.0: feel each beat

    // ---------------------------------------------------------------- 4.1: the heart tests

    /** A16: today's link counts (dropouts, gaps, minutes linked, signal). */
    private val linkLog = LinkLog()

    override fun lab(c: LabCmd) { Lab.cmd(c) }

    // ---------------------------------------------------------------- 4.2c: notes on the heart graph, sharing it

    override fun note(c: NoteCmd) {
        scope.launch {
            withContext(Dispatchers.IO) { when (c) { is NoteCmd.Put -> noteStore.put(c.note); is NoteCmd.Remove -> noteStore.remove(c.atMs) } }
            ui = ui.copy(notesStamp = ui.notesStamp + 1)
        }
    }

    /** Writes [bytes] to the shared files folder (only the newest share kept there) and opens Android's share sheet. */
    override fun shareFile(name: String, mime: String, bytes: ByteArray) {
        scope.launch {
            val f = withContext(Dispatchers.IO) {
                try {
                    val dir = AppFiles.share(app) // C-7: private; the copy goes after the share sheet closes
                    dir.listFiles()?.forEach { it.delete() }
                    File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "-")).also { it.writeBytes(bytes) }
                } catch (_: Exception) { null }
            } ?: return@launch
            try {
                val uri = AppFiles.uri(app, f)
                val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                hostOpen(Intent.createChooser(send, "Send ${f.name}"))
            } catch (_: Exception) {}
        }
    }

    override fun buzz(c: BuzzCmd) {
        when (c) {
            is BuzzCmd.Switch -> BandBuzzer.switch(app, c.on)
            BuzzCmd.Test -> BandBuzzer.test(app)
        }
    }

    /** A21: the zones use the real maximum only while its switch is on (Heart tests > Your real maximum). */
    // round 6 C-144: the 90-day best worked out whenever the zones are built (it can come down), never the last kept value alone
    private fun realMaxOf(l: LabUi): Int? = RealMax.inUse(l.results, l.prefs, System.currentTimeMillis())

    /** 4.11 O10: the zones use a threshold only while Settings > Your body and goals picks one (the pref holds the kept
     *  result's key: the test's or the past effort's). */
    private fun thresholdOf(l: LabUi): Int? = l.prefs[EffortTests.THRESHOLD_PREF]?.let { k -> l.last(k)?.value?.toInt() }

    /** A screen-off test holds the process and the band link through the record service's notification (Stop ends the test). */
    private fun labHold(on: Boolean) {
        if (on) {
            try { ContextCompat.startForegroundService(app, Intent(app, RecordService::class.java)) } catch (_: Exception) {}
        } else if (!ui.recording && !Out.keepAlive) {
            RecordService.stop(app)
            if (!visible) quiet()
        }
    }

    /** Round 5 (3A): a hold's start was refused; tried once more on the next tick while the floating heart shows. */
    @Volatile private var holdRetry = false

    /**
     * Round 5 (3A, C-124): the hold's record service: no second start while it already runs; a start Android refuses
     * (Android 15+ from the screen-on broadcast while the lock screen hides the floating heart) goes in the recording
     * health log, and the next tick tries once more while the floating heart shows.
     */
    private fun holdStart() {
        if (RecordService.up) { holdRetry = false; return }
        try {
            ContextCompat.startForegroundService(app, Intent(app, RecordService::class.java))
            holdRetry = false
        } catch (e: Exception) {
            RecLogFile.add(app, RecEv.REFUSED, "hold:" + e.javaClass.simpleName)
            holdRetry = !holdRetry // one retry, never a loop
        }
    }

    /** 4.3: a part outside the app needs the band link and the tick with the screen off (the TV page, the lights, the
     *  wake window, sleep sounds ...): the record service's notification names it and keeps the process alive. */
    private fun outHold(on: Boolean) {
        if (on) {
            holdStart()
            // the tick may have stopped with the screen (quiet): start it again so the parts get their second
            main.removeCallbacks(tick)
            main.post(tick)
            registerBt()
        } else if (!ui.recording && !Lab.keepAlive) {
            RecordService.stop(app)
            if (!visible) quiet()
        }
    }

    override fun out(c: OutCmd) = Out.cmd(c)

    /** 4.3: show a tab (0 Today, 1 Heart, 2 Activity, 3 Sleep, 4 Trends) and a screen id on it (null = the tab itself). */
    fun goScreen(tab: Int, id: String?) {
        ui = ui.copy(goPage = null, goScreen = tab to id, goNonce = ui.goNonce + 1)
    }

    /** 4.3: start the band link now if it is not up (the tile, a shortcut, an NFC tag, the band appearing). */
    fun linkNow(user: Boolean = false) {
        if (user) userStopped = false
        if (!ui.connected && ui.device == null && !ui.scanning) autoStart(force = true)
    }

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
        ui = ui.copy(goPage = page, goScreen = null, goNonce = ui.goNonce + 1)
    }

    // 4.0: Setup, a card's Turn on, Settings > Permissions; Settings > Appearance and Sounds
    override fun setup(c: SetupCmd) = setupCtl.cmd(c)

    override fun setting(c: SettingCmd) {
        if (c is SettingCmd.TryBuzz) { Buzz.play(app, BuzzLang.pattern(c.kind), BuzzLang.amps(c.kind)); return }
        val n = ui.settings.with(c)
        prefs.edit().putString("settings", n.line()).apply()
        // turning Motion in Show on again after the phone ran slow gives it a new try
        if (c is SettingCmd.ShowMotion && c.on) Lite.reset()
        ui = ui.copy(settings = n, moment = if (n.moments) ui.moment else null)
        heartNow(heartNowOpen)
    }

    // 4.2: G12 / G13 moments and G18 buzz language: the watch reads the state once a second (zone held, steps goal,
    // records); a moment shows only with Zone and win moments on, buzzes only with Buzz language on, sounds only with
    // Sound in Show on and the app on screen
    private val moments = MomentWatch()

    private fun showSecond(nowMs: Long) {
        val m = moments.second(nowMs, ui) ?: return
        val st = ui.settings
        if (st.moments) ui = ui.copy(moment = m)
        if (st.haptics && st.buzzLang) BuzzLang.kindOf(m.kind)?.let { Buzz.play(app, BuzzLang.pattern(it), BuzzLang.amps(it)) }
        if (st.moments && st.showSound && visible) try { PcmPlayer.play(MomentSound.pcm(m.kind)) } catch (_: Exception) {}
    }

    // 4.0: "Heartbeat sound on Heart now" (Settings, off by default): one soft beat for each beat the band reported,
    // only while Heart now is on screen (never a beat the band did not send)
    private var heartNowOpen = false
    /** C-10: the screen on show (a tab name or a detail id), from [onScreen]. */
    @Volatile private var screen: String? = null
    /** 5.1: the screen on show, for the trail controller (rooms guess every 30 s while TRAILS is open). */
    fun screenNow(): String? = screen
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

    /**
     * 4.15.2 Record by itself (AutoRec): Play services saw a walk, run or ride begin, so the same recording as a Start tap
     * starts, Air Live open or closed (an activity change lets Android 12+ start the record service from the background;
     * its GPS then needs "Allow all the time"). The 1 s tick and the band link start with it, as for a hold with the
     * screen off. True = it started.
     */
    fun recordByItself(): Boolean {
        if (log != null || ui.recording) return false
        startRecord()
        main.removeCallbacks(tick)
        main.post(tick)
        registerBt()
        return ui.recording
    }

    private fun startRecord() {
        val dir = AppFiles.rec(app) // C-7: the app's private folder (was Android/data, readable by other apps on 8-10)
        val f = File(dir, "airlive-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".csv")
        log = SafeIo.appender(f, fresh = true).bufferedWriter().also { // 5.2 B8: through Z1
            it.write("time_utc,bpm,beat_gaps_ms,on_skin,energy_kj,band_battery_pct,band_cadence_spm,band_speed_kmh,lat,lon,accuracy_m,speed_kmh,location_source\n")
        }
        logFile = f
        recordAt = System.currentTimeMillis()
        splitsDone = 0
        zoneSecs.fill(0)
        trackOut = try {
            File(app.filesDir, "tracks").apply { mkdirs() }.let { SafeIo.appender(File(it, "$recordAt.csv"), fresh = true).bufferedWriter() }
        } catch (_: Exception) { null }
        baro.start(recordAt, append = false)
        RecLogFile.add(app, RecEv.TRY, "record")
        ui = ui.copy(
            recording = true, rows = 0, logName = f.name, track = emptyList(), trackStats = null, trackStart = recordAt,
            shownSession = null, recordS = 0, zoneSecs = zoneSecs.toList(), sessionFrom = recordAt, screenOff = null,
        )
        // 4.6 Y2: the notes of the last session (picked up, closed) go; the first checkpoint follows within a second
        Reliable.started()
        startLocation()
        // round 4 C-100: one walk, one GPS: a running day trail hands over; this recording's fixes draw the trail
        Trails.yieldToRecording(app)
        updateSensors()
        try {
            ContextCompat.startForegroundService(app, Intent(app, RecordService::class.java))
        } catch (e: Exception) {
            screenOffUnavailable(e.javaClass.simpleName)
        }
    }

    /** Stop from the app or from the notification; [cutAt] = Record by itself stops one that started by itself (4.15.2:
     *  the route then ends where the stillness began). */
    fun stopRecord(cutAt: Long? = null) {
        if (!ui.recording && log == null) return
        if (stopPending) return
        // 5.1.3 (review): a batched request holds up to 2 minutes of fixes: hand them to the route before it closes
        // (removing the request drops them); 3 s at most
        if (gpsReq && (locMode?.batchMs ?: 0L) > 0L && Build.VERSION.SDK_INT >= 31) try {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            stopPending = true
            stopCut = cutAt
            lm.requestFlush(LocationManager.GPS_PROVIDER, locationListener, FLUSH_STOP)
            main.postDelayed(stopNow, 3_000L)
            return
        } catch (_: Exception) { stopPending = false; stopCut = null }
        finishStop(cutAt)
    }

    private var stopPending = false
    /** 6.0.2: Stop was tapped, the last fixes are being handed over: over for the Safety check-in, so no text goes after it. */
    val stopping: Boolean get() = stopPending
    private var stopCut: Long? = null
    private val stopNow = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            if (!stopPending) return
            stopPending = false
            val c = stopCut
            stopCut = null
            finishStop(c)
        }
    }

    private fun finishStop(cutAt: Long?) {
        if (!ui.recording && log == null) return
        closeLog()
        // 4.6 Y2: stopped on purpose: the checkpoint goes (nothing to pick up)
        Reliable.finished(app)
        val pts = ui.track.let { all -> if (cutAt == null) all else all.filter { it.t <= cutAt } }
        try { trackOut?.close() } catch (_: Exception) {}
        trackOut = null
        baro.stop()
        val start = ui.trackStart ?: recordAt
        val dir = File(app.filesDir, "tracks")
        var sessions = ui.sessions
        // 4.6 Y6: a recording made while the heart was simulated (any second of it) is never kept
        val made = simRec
        val st = if (pts.size >= 2 && !made) TrackMath.stats(pts, hpa = baro.snapshot()) else null
        // 4.15.2: one that started by itself is kept only by D9's rule (5 min or more at 1 m/s or more); else it goes quietly
        val left = !made && !AutoRec.keep(app, start, cutAt, pts.lastOrNull()?.t, st?.distanceM ?: 0.0, st?.movingS)
        if (made || left) try { logFile?.delete() } catch (_: Exception) {}
        if (st != null && !left) {
            if (pts.size < ui.track.size) try { File(dir, "$start.csv").zWrite(pts.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
            val meta = SessionMeta(start, pts.last().t, st.distanceM, pts.size)
            try { File(dir, "index.csv").zAppend(meta.line() + "\n") } catch (_: Exception) {}
            sessions = (sessions + meta).sortedByDescending { it.start }
            ui = ui.copy(trackStats = st, track = pts)
        } else {
            File(dir, "$start.csv").delete()
            RecBaro.file(app, start).delete()
        }
        ui = ui.copy(recording = false, sessions = sessions, shownSession = if (st != null && !left) start else ui.shownSession)
        if (left) {
            // its route goes from the screen too: the route shown before it comes back
            ui = ui.copy(track = emptyList(), trackStats = null)
            showSession(ui.shownSession?.takeIf { s -> ui.sessions.any { it.start == s } })
        }
        // round 4 C-100: still on the move after the recording: the day's trail takes its GPS back. Round 5 C-124: asked
        // while the record service still runs in the foreground, so Android lets the trail's own service start
        try { Trails.afterRecording(app) } catch (_: Exception) {}
        if (!Lab.keepAlive && !Out.keepAlive) RecordService.stop(app)
        if (!ScreenUse.wantsLocation(screen, visible, false, Lab.needsFix)) stopLocation() // C-10
        // Stop tapped on one too short to keep says so (a stop by itself stays quiet)
        if (left && cutAt == null) Toast.makeText(app, AutoRecWords.TAPPED_LEFT, Toast.LENGTH_LONG).show()
        else if (!left) Toast.makeText(app, if (made) "Simulated session: not saved." else "Saved ${logFile?.name}. Share it from Settings > Band and data.", Toast.LENGTH_LONG).show()
        updateSensors()
        armWake() // 5.1.3: the minute alarm off
        matchWorkouts()
        if (!visible && !Lab.keepAlive && !Out.keepAlive) {
            quiet()
            if (host == null) closeIfIdle()
        }
    }

    fun screenOffUnavailable(why: String) {
        // 5.1.2 C: the recording health log ("Why didn't it record?")
        RecLogFile.add(app, RecEv.REFUSED, "record:$why")
        ui = ui.copy(screenOff = "Recording with the screen off is not available ($why): keep Air Live open while it records.")
    }

    private fun addPoint(loc: Location, gps: Boolean, at: Long) {
        val acc = if (loc.hasAccuracy()) loc.accuracy else 99f
        if (!gps || acc > 50f) return
        val now = System.currentTimeMillis()
        // the band's bpm only for a fix that is about now (a batched fix minutes old gets none)
        val fresh = lastHrAt != 0L && SystemClock.elapsedRealtime() - lastHrAt < 3_000 && now - at < 3_000
        // 5.1.3: the fix's own time, also for a batch handed over minutes later (LowPower.fixTime)
        val p = Pt(
            at, loc.latitude, loc.longitude, acc,
            if (loc.hasAltitude()) loc.altitude else null, if (loc.hasSpeed()) loc.speed else null, if (fresh) ui.bpm else null,
        )
        try { trackOut?.write(p.line() + "\n") } catch (_: Exception) {}
        val n = ui.track.size + 1
        if (n % 30 == 0) try { trackOut?.flush() } catch (_: Exception) {}
        ui = ui.copy(track = ui.track + p)
        Out.onFix(p) // 4.12: auto-pause, photo pins and the walk-to-run plan see each kept fix
        Trails.fromRecording(app, p) // round 4 C-100: the day's trail runs no GPS of its own meanwhile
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
        // 4.6 Y2: every second the log and the route reach storage, then the checkpoint says where the session stands
        // (before 4.6: every 30 rows and every 30 points, and the session was listed only at Stop)
        // 5.1.3: with no Air Live screen open, every 15 s (storage written each second kept the flash busy all walk long)
        val wall = System.currentTimeMillis()
        if (visible || wall - savedAt >= SAVE_DARK_MS) {
            savedAt = wall
            try { w.flush() } catch (_: Exception) {}
            try { trackOut?.flush() } catch (_: Exception) {}
            // (Y6: a recording with simulated seconds is marked, so start-up deletes it instead of picking it up)
            logFile?.let { f ->
                Reliable.checkpoint(app, RecCheckpoint(recordAt, ui.trackStart ?: recordAt, f.absolutePath, s.rows + 1, splitsDone, zoneSecs.toList(), wall, sim = simRec || simActive))
            }
        }
    }

    private var savedAt = 0L

    private fun closeLog() {
        try { log?.close() } catch (_: Exception) {}
        log = null
        ui = ui.copy(recording = false)
    }

    override fun share() {
        log?.flush()
        val dir = AppFiles.rec(app)
        val f = logFile ?: dir.listFiles { x -> x.name.endsWith(".csv") }?.maxByOrNull { it.lastModified() }
        if (f == null || !f.exists()) {
            Toast.makeText(app, "Nothing recorded yet: tap Record first", Toast.LENGTH_SHORT).show()
            return
        }
        // 5.2 B8: an encrypted log goes out as a plain copy in the share folder (deleted after the share sheet closes)
        val out = try { if (SafeIo.sealed(f)) File(AppFiles.share(app), f.name).also { it.writeBytes(SafeIo.bytes(f)) } else f } catch (_: Exception) {
            Toast.makeText(app, "This recording cannot be opened now: the phone's key store did not answer.", Toast.LENGTH_SHORT).show()
            return
        }
        val files = listOfNotNull(out, writeBandTable(AppFiles.share(app)))
        val uris = ArrayList(files.map { AppFiles.uri(app, it) })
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
        // round 5 C-124: a read that comes while the last one is still kept waits and runs right after (the newest only),
        // so last night reaches debt, score, brief and bed plan without waiting for the next open
        if (archiveJob?.isActive == true) { archiveNext = day; return }
        archiveNext = null
        archiveJob = scope.launch {
            try {
                val perm = withContext(Dispatchers.IO) {
                    archive.load()
                    val zone = ZoneId.systemDefault()
                    // 4.13 V10: the day line being built is the day you are living (DayClock; midnight unless the day ends later)
                    val today = DayClock.dayOf(day.readAt, zone)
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
                    DayBuild.days(day.trends, day.sleeps, { archive.minutes(it) }, from, today, zone, now = day.readAt).forEach { archive.put(it) }
                    if (slowNew) archive.save()
                    perm
                }
                if (perm != ui.historyPerm) ui = ui.copy(historyPerm = perm)
                hist.afterArchive()
                hist.fill(perm)
            } catch (_: Exception) {}
            recompute()
            archiveNext?.let { next -> archiveNext = null; main.post { keepArchive(next) } }
        }
    }

    /** Round 5 C-124: the newest read that came while [archiveJob] ran (main thread only). */
    private var archiveNext: BandDay? = null

    // ---------------------------------------------------------------- 4.1a: the all-day heart graph

    /** Once a second: the last 3 minutes from the live store; at each new minute, today merged again and the store written. */
    private fun heartSecond() {
        val now = System.currentTimeMillis()
        // 4.6 Y6: the last 3 minutes are the made-up ones while simulated (the band's own stay in the live store)
        val last = if (simActive) LiveGuard.simLast(now, 180) else liveHeart.last(now, 180)
        val old = ui.live3
        if (!(old == null && last.all { it == 0 }) && (old == null || !old.contentEquals(last))) ui = ui.copy(live3 = last)
        val minute = now / 60_000L
        if (minute != heartMinute) {
            heartMinute = minute
            scope.launch(Dispatchers.IO) { liveHeart.flush(); liveHrv.flush() }
            refreshHeart(false)
        }
    }

    /**
     * A calendar day's Health Connect minutes: today's from the newest read while it is today's, else the kept ones (5.2 V10:
     * the day you lived joins two of these when it ends after midnight).
     */
    private fun calMinutes(c: LocalDate): Minutes? = ui.history?.todayMin?.takeIf { it.date == c } ?: archive.minutes(c)

    /** Today merged again off the main thread ([sync] = Health Connect just gave new minutes; the resting value too). */
    private fun refreshHeart(sync: Boolean) {
        if (heartJob?.isActive == true) return
        heartJob = scope.launch {
            val (day, rest) = withContext(Dispatchers.IO) {
                archive.load()
                val zone = ZoneId.systemDefault()
                // 5.2 V10 (B10): today = the day you are living (DayClock), merged from the calendar days it spans
                val today = DayClock.dayOf(Instant.now(), zone)
                val d = HeartMerge.day(today, zone, { liveHeart.seconds(it) }, ::calMinutes, hcNewest(), System.currentTimeMillis())
                d to if (sync || ui.restLatest == null) RestPick.pick(today, restMap())?.takeIf { !it.second.isBefore(today.minusDays(30)) } else ui.restLatest
            }
            ui = ui.copy(heartToday = day, heartStamp = ui.heartStamp + 1, restLatest = rest)
        }
    }

    /** A merged day; a past day is kept until Health Connect's minutes for it (both calendar days it spans) change. */
    private fun heartDay(d: LocalDate): HeartDay? {
        val zone = ZoneId.systemDefault()
        val end = DayClock.endMin
        val today = DayClock.dayOf(Instant.now(), zone, end)
        if (d == today) ui.heartToday?.takeIf { it.date == d }?.let { return it }
        val key = HeartKey(archive.minutes(d), if (end == 0) null else archive.minutes(d.plusDays(1)), end)
        val old = d.isBefore(today.minusDays(1))
        if (old) synchronized(heartCache) { heartCache[d]?.let { (k, h) -> if (k.same(key)) return h } }
        val h = HeartMerge.day(d, zone, { liveHeart.seconds(it) }, ::calMinutes, hcNewest(), System.currentTimeMillis(), end) ?: return null
        if (old) synchronized(heartCache) { heartCache[d] = key to h }
        return h
    }

    // ---------------------------------------------------------------- 4.2c: the lanes under the heart graph

    /** Keeps what this Health Connect read gives only for today: calories per hour, floors per minute, the night's stages, workouts. */
    private fun keepLanes(day: BandDay) {
        if (day.source == null) return
        scope.launch(Dispatchers.IO) {
            try {
                val zone = ZoneId.systemDefault()
                val today = day.readAt.atZone(zone).toLocalDate()
                laneStore.put(today, LaneStore.Part(kcalHour = day.kcalHour, floors = day.floorMin))
                val end = day.sleepEnd
                if (end != null && day.stages.isNotEmpty()) laneStore.put(end.atZone(zone).toLocalDate(), LaneStore.Part(stages = Lanes.stages(day.stages)))
                day.workouts.groupBy { it.start.atZone(zone).toLocalDate() }.forEach { (d, ws) ->
                    laneStore.put(d, LaneStore.Part(workouts = ws.map { Triple(it.start.toEpochMilli(), it.end.toEpochMilli(), Lanes.workoutName(it.type, it.title)) }))
                }
            } catch (_: Exception) {}
        }
    }

    /**
     * One day's lanes (see [DayLanes]). Today is built fresh each time; other days are kept until what they are built
     * from changes (their minutes, day line, lane files, live HRV or trail files).
     */
    private fun lanesOf(d: LocalDate): DayLanes? {
        val zone = ZoneId.systemDefault()
        // 5.2 V10 (B10): the lanes under the heart graph run over the day you lived, like its heart day (DayClock)
        val dayEnd = DayClock.endMin
        val today = DayClock.dayOf(Instant.now(), zone, dayEnd)
        if (d.isAfter(today)) return null
        val mins = DayClock.lived(d, zone, ::calMinutes, dayEnd)
        val rec = archive.day(d)
        fun mtime(f: File) = if (f.exists()) f.lastModified() else 0L
        val d1 = d.plusDays(1)
        val key = if (d == today) null else listOf(
            System.identityHashCode(archive.minutes(d)), System.identityHashCode(rec), mtime(File(app.filesDir, "history/lanes/$d.txt")),
            mtime(File(app.filesDir, "history/lanes/$d1.txt")), mtime(File(app.filesDir, "livehrv/$d.txt")),
            mtime(Trails.file(app, d, "csv")), ui.sessions.size, Trails.cfg(app).on, dayEnd,
            if (dayEnd == 0) "" else "${System.identityHashCode(archive.minutes(d1))},${mtime(File(app.filesDir, "livehrv/$d1.txt"))},${mtime(Trails.file(app, d1, "csv"))}",
        ).joinToString(",")
        if (key != null) synchronized(laneCache) { laneCache[d]?.let { (k, l) -> if (k == key) return l } }
        val l = try { buildLanes(d, today, zone, mins, rec, dayEnd) } catch (_: Exception) { null } ?: return null
        if (key != null) synchronized(laneCache) { laneCache[d] = key to l }
        return l
    }

    /** [mins] = the day you lived's minutes (DayClock.lived); [dayEnd] = the day's end it runs from (0 = midnight). */
    private fun buildLanes(d: LocalDate, today: LocalDate, zone: ZoneId, mins: Minutes?, rec: DayRec?, dayEnd: Int = 0): DayLanes {
        val start = DayClock.startMs(d, zone, dayEnd)
        val end = DayClock.startMs(d.plusDays(1), zone, dayEnd)
        val n = DayClock.minutesIn(d, zone, dayEnd)
        val now = System.currentTimeMillis()
        val isToday = d == today
        val h = ui.history
        val hToday = h?.takeIf { DayClock.dayOf(it.readAt, zone, dayEnd) == today }
        // what the newest read gives per calendar day (calories an hour, floors a minute) belongs to its own calendar day
        val calNow = LocalDate.now(zone)
        val hNow = h?.takeIf { it.readAt.atZone(zone).toLocalDate() == calNow }
        val part = laneStore.get(d)
        val next = laneStore.get(d.plusDays(1))
        // activity: band workouts (kept + the 30 days read now), the app's recordings, the phone's activity changes
        val works = (part?.workouts.orEmpty() + next?.workouts.orEmpty() + h?.workouts.orEmpty().map { Triple(it.start.toEpochMilli(), it.end.toEpochMilli(), Lanes.workoutName(it.type, it.title)) })
            .filter { it.second > start && it.first < end }.distinctBy { it.first }
        val recs = ui.sessions.filter { it.end > start && it.start < end }.map { it.start to it.end }
        val marks = (ui.marks + Trails.modes(app, d)).distinctBy { it.t to it.what }.sortedBy { it.t }
        val doings = marks.filter { it.t in start until end } + listOfNotNull(marks.lastOrNull { it.t < start })
        val acts = Lanes.acts(start, end, works, recs, doings.sortedBy { it.t }, if (isToday) now else end)
        // steps: the band's per minute; today the phone's after the band's newest synced steps
        val steps = mins?.steps?.copyOf()?.takeIf { it.any { v -> v > 0 } }
        val phone = if (isToday) Lanes.phone(PhoneMinutes.of(try { ArrayList(counterSamples) } catch (_: Exception) { emptyList() }, start, n)) else null
        // stages of the night ending this day and of the one starting this evening (kept, plus today's read)
        val stageRuns = (part?.stages.orEmpty() + next?.stages.orEmpty() + (if (isToday || d == today.minusDays(1)) Lanes.stages(hToday?.stages.orEmpty()) else emptyList()))
            .filter { it.toMs > start && it.fromMs < end }.distinctBy { Triple(it.fromMs, it.toMs, it.stage) }.sortedBy { it.fromMs }
        val sl = (listOfNotNull(rec?.night, archive.day(d.plusDays(1))?.night) + rec?.naps.orEmpty() + h?.sleeps.orEmpty())
            .map { it.start.toEpochMilli() to it.end.toEpochMilli() }.filter { it.second > start && it.first < end }.distinct()
        // sleep stays the night that ended on the calendar day (V10)
        // round 7 C-155: today's read's HRV only when its own row is this day's night (the row's date, not the sleep's)
        val hrvNight = rec?.hrv ?: (if (isToday) hToday?.let { b -> HeartFacts.onNight(b.hrvMs, b.hrvEnd, d, b.sleepStart?.let { a -> b.sleepEnd?.let { e -> Sleep(a, e, 0) } }, zone) } else null)
        // 5.2 V10 (B10): calories an hour, floors a minute and live HRV per 5 minutes joined from the calendar days the day spans
        val kcal = DayClock.livedFloats(d, zone, { c -> (if (c == calNow) hNow?.kcalHour else null) ?: laneStore.get(c)?.kcalHour }, 60, dayEnd)
        val floors = DayClock.livedInts(d, zone, { c -> (if (c == calNow) hNow?.floorMin else null) ?: laneStore.get(c)?.floors }, 1, dayEnd)
        val hrvLive = DayClock.livedFloats(d, zone, { c -> liveHrv.rmssd(c) }, 5, dayEnd)
        // places: the day's stays at your saved places, from the phone's trail (only with the trail switch on); the trail is
        // kept per calendar day, so a day that ends after midnight reads both and keeps what falls inside it
        val places = if (!Trails.cfg(app).on) null else {
            val named = Trails.places(app)
            val cals = if (dayEnd == 0) listOf(d) else listOf(d, d.plusDays(1))
            val segs = cals.flatMap<LocalDate, PlaceSeg> { c ->
                val pts = Trails.pts(app, c)
                if (pts.isEmpty()) emptyList() else {
                    val c0 = c.atStartOfDay(zone).toInstant().toEpochMilli()
                    val c1 = c.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    val cm = if (dayEnd == 0) mins else calMinutes(c)
                    val dt = TrailMath.day(c, pts, (Trails.modes(app, c) + ui.marks.filter { it.t in c0 until c1 }).sortedBy { it.t }, cm, zone)
                    PlaceMath.stays(dt, zone, minOf(now, end)).filter { it.to > start && it.from < end }
                        .map { PlaceSeg(maxOf(it.from, start), minOf(it.to, end), PlaceMath.near(it.lat, it.lon, named)?.name) }
                }
            }
            if (dayEnd == 0) segs else PlaceSeg.joined(segs)
        }
        val night = rec?.night?.let { s -> NightVals(s.start.toEpochMilli(), s.end.toEpochMilli(), rec.spo2, rec.breath, rec.skin) }
            // round 7 C-155: today's read's blood oxygen, breathing and skin temperature only when their rows are this night's
            ?: if (isToday) hToday?.let { b -> b.sleepStart?.let { a -> b.sleepEnd?.let { e -> Sleep(a, e, 0).let { sl -> NightVals(a.toEpochMilli(), e.toEpochMilli(), HeartFacts.onNight(b.spo2, b.spo2End, d, sl, zone), HeartFacts.onNight(b.breathing, b.breathingEnd, d, sl, zone), HeartFacts.onNight(b.skinTempDeltaC, b.skinEnd, d, sl, zone)) } } } } else null
        return DayLanes(
            d, start, n, acts, steps, if (isToday) h?.stepsNewest?.toEpochMilli() else null, phone, floors, stageRuns, sl, hrvNight,
            hrvLive, kcal, places, night, rec, bandLinked = isToday && ui.connected,
        )
    }

    /** The newest heart rate reading Google Health has synced: today's, else the last minute of the newest day kept. */
    private fun hcNewest(): Instant? {
        ui.history?.hrNewest?.let { return it }
        val zone = ZoneId.systemDefault()
        val d = archive.minuteDays().lastOrNull { archive.minutes(it)?.hr?.any { v -> v > 0 } == true } ?: return null
        val m = archive.minutes(d) ?: return null
        val last = m.hr.indexOfLast { it > 0 }
        return d.atStartOfDay(zone).toInstant().plusSeconds(last * 60L + 59)
    }

    /** The band's resting heart rate by day: the days kept, the 30-day history, today's reading. */
    private fun restMap(): Map<LocalDate, Int> {
        val zone = ZoneId.systemDefault()
        val out = HashMap<LocalDate, Int>()
        archive.days().forEach { r -> r.rest?.let { out[r.date] = Math.round(it).toInt() } }
        ui.history?.trends?.get(Kind.RESTING_HR)?.forEach { out[it.date] = Math.round(it.value).toInt() }
        ui.history?.let { h -> h.restingHr?.let { r -> out[(h.restAt ?: h.readAt).atZone(zone).toLocalDate()] = r } }
        return out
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
                        // 5.2 F10: the phone's day for What helps your sleep: screen minutes, light before noon, weather
                        val light = try { lightDays(today, zone) } catch (_: Exception) { emptyMap() }
                        val wx = try {
                            File(app.filesDir, "weather.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Wx::parse)?.let { Insights.wxByDay(it, zone) }.orEmpty()
                        } catch (_: Exception) { emptyMap() }
                        Insights.compute(
                            InsIn(
                                // round 4 P-55: typed food over Health Connect's on its day, as the Energy page's bars
                                archive.days(), mins, now, zone, s.zones, s.sleepNeed, h?.workouts.orEmpty(), s.recoveries,
                                Insights.withTypedFood(h?.trends.orEmpty(), burn.store.food()) { DayClock.dayOfMs(it, zone, DayClock.endMin) },
                                h?.steps?.toInt(), h?.stepsNewest, s.installedAt, goal = stepGoal(s), habits = habits,
                                goalOf = stepGoalOf(s), phone = s.phoneDays.mapNotNull { (d, v) -> v.total?.let { d to it } }.toMap(), // 6.0 C-77
                                screen = Out.state.read.screen, light = light, wx = wx, needSet = s.sleepNeedSet, // round 5 P-68
                                age = s.age, // round 6 C-74
                            ),
                        )
                    }
                } catch (e: Exception) {
                    // 4.15.1: a failed work-out was silent (every score tile just read "Nothing kept yet"); keep where it failed
                    ui = ui.copy(insErr = InsErr.of(e))
                    null
                }
                if (ins != null) ui = ui.copy(ins = ins, insErr = null)
                // round 4 P-65: the stored sleep scores, for the score's usual range on SLEEP (the score page reads the same)
                val ss = try { withContext(Dispatchers.IO) { SeriesData.sleepScores(hist.scoreMap()) } } catch (_: Exception) { null }
                if (ss != null && ss != ui.sleepScores) ui = ui.copy(sleepScores = ss)
                // 4.1b: the daily read, once a morning after last night's sleep has synced (when switched on)
                if (ins != null) aiCtl.afterSync()
                // 3.2: the BURN cards, from the same day history plus the app's own logs
                val samples = ArrayList(counterSamples)
                val st = burn.store
                val b = ui.burn
                val bi = try {
                    withContext(Dispatchers.IO) {
                        val zone = ZoneId.systemDefault()
                        val nowMs = System.currentTimeMillis()
                        // 5.2 V10 (B11): the fat-loss day is the day you lived (DayClock.padded: from the date's midnight to the next day's end)
                        val end = DayClock.endMin
                        val today = DayClock.dayOfMs(nowMs, zone, end)
                        val days = (BurnMath.MINS_DAYS downTo 0L).map { today.minusDays(it) }
                        BurnIn(
                            nowMs, zone, DayClock.paddedAll(days, zone, { c -> archive.minutes(c) }, end), archive.days(), st.runs(), st.nudged(),
                            st.mealTaps(), b.meals, st.fasts(), st.food(), st.weighs(), b.target, b.plan, b.still, b.band, s.age, maxHr = s.zones?.max,
                            phoneMinutes = { d -> PhoneMinutes.lived(samples, d, zone, end) }, marks = s.marks,
                            activeKcal = h?.trends?.get(Kind.ACTIVE_KCAL).orEmpty(), todayBurned = h?.totalKcal, todayFoodHc = h?.more?.get(Kind.FOOD_KCAL),
                            workouts = h?.workouts.orEmpty(), hcWeights = h?.trends?.get(Kind.WEIGHT).orEmpty(),
                            // 4.8 R10 / R4 / R1: weigh-ins from any scale app, the ones kept out of the trend, food from any app
                            scaleWeighs = Out.state.scale.hcWeighs, skipWeighs = Out.state.scale.skip, hcFood = Out.state.scale.hcFood, end = end,
                            // 6.0 C-119: older days for a streak past 36, read without filling the minute cache
                            olderMins = { d -> DayClock.padded(d, zone, { c -> archive.minutesPeek(c) }, end) },
                        ).let { BurnMath.compute(it) }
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
        ui = ui.copy(sleepNeed = min, sleepNeedSet = true)
        recompute()
        hist.needChanged()
    }

    /** F23 / F35: Health Connect's history permission, asked only from those cards. */
    override fun allowOlder() {
        try { askHealthSafe(setOf(HealthReader.HISTORY)) } catch (_: Exception) {} // round 6 C-128
    }

    override fun recoveryTest() {
        if (recovery.phase == RecoveryDetector.Phase.MEASURE) { recovery.cancel(); ui = ui.copy(recov = null); return }
        if (!recovery.start(System.currentTimeMillis() / 1000)) Toast.makeText(app, "No live heart rate yet: connect the band first", Toast.LENGTH_SHORT).show()
    }

    private fun recoveryFile() = File(app.filesDir, "recovery.csv")

    private fun saveRecovery(r: RecoveryResult) {
        try { recoveryFile().zAppend(r.line() + "\n") } catch (_: Exception) {}
    }

    private fun loadRecoveries(): List<RecoveryResult> = try {
        recoveryFile().takeIf { it.exists() }?.zLines()?.mapNotNull(RecoveryResult::parse)?.takeLast(60).orEmpty()
    } catch (_: Exception) { emptyList() }

    // ---------------------------------------------------------------- 3.0: tracks and the band's workouts

    private fun loadSessions(): List<SessionMeta> = try {
        File(app.filesDir, "tracks/index.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(SessionMeta::parse)?.sortedByDescending { it.start }.orEmpty()
    } catch (_: Exception) { emptyList() }

    private fun loadTrack(m: SessionMeta): List<Pt> = try {
        File(app.filesDir, "tracks/${m.file}").takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty()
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
                    val dir = AppFiles.share(app) // C-7: private; deleted after the share sheet closes
                    if (pts.size < 2) null else {
                        val name = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm").format(Instant.ofEpochMilli(m.start).atZone(ZoneId.systemDefault()))
                        File(dir, "air-live-recording-$name.gpx").also { it.writeText(TrailMath.gpx(pts, "Air Live $name")) }
                    }
                } catch (_: Exception) { null }
            } ?: return@launch
            try {
                val uri = AppFiles.uri(app, f)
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
            ui = ui.copy(track = pts, trackStats = if (pts.size >= 2) withContext(Dispatchers.Default) { TrackMath.stats(pts, hpa = RecBaro.load(app, m.start)) } else null, shownSession = m.start, trackStart = m.start)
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
        screen = name
        // C-10: GPS on a screen that shows the location (or while recording), off elsewhere
        if (ScreenUse.wantsLocation(name, visible, ui.recording, Lab.needsFix)) startLocation() else stopLocation()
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
        // C-15: the counter (a low-power on-change sensor) also listens while the record service holds the app, so its
        // readings are never hours apart
        val wantSteps = (visible || ui.recording || Lab.keepAlive || Out.keepAlive) && Doings.allowed(app)
        if (wantSteps != stepsOn) {
            Pwr.set(app, PwrPart.SENS_STEPS, wantSteps)
            if (wantSteps) {
                sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let { sm.registerListener(stepListener, it, SensorManager.SENSOR_DELAY_FASTEST) }
                counterFresh = false // C-15: the kept count is old until the counter reports again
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
                Sensor.TYPE_STEP_DETECTOR -> { cadence.step(now); Lab.onStep(now); Out.onStep(now) }
                Sensor.TYPE_STEP_COUNTER -> {
                    val c = CounterSample(now, e.values[0].toLong(), PhoneCounter.boot(app))
                    val first = counter == null
                    counter = c
                    counterFresh = true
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
    /** C-15: the counter has reported since it was last registered (its value is the count now). */
    @Volatile private var counterFresh = false

    private fun phoneGap(now: Long): PhoneGap? {
        val c = counter ?: return null
        val zone = ZoneId.systemDefault()
        val midnight = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        // C-15: after midnight the band's newest synced steps can still be yesterday's: count from midnight then
        val since = maxOf(ui.history?.stepsNewest?.toEpochMilli() ?: midnight, midnight)
        return PhoneSteps.since(counterSamples + c, since)
    }

    @Volatile private var daysBusy = false
    /** 6.0 C-53 (c): a rebuild asked while one runs (a new read landed): made again once that one ends, from the newest state. */
    @Volatile private var daysAgain = false

    /**
     * 5.1.2 A: the last 14 days' steps, the band's then the phone's after the band's newest synced steps (StepsMerge),
     * with the counter readings Air Live's 15-minute check and the still fixes kept with the app closed. Off the main thread.
     */
    private fun refreshPhoneDays(now: Long, s: UiState) {
        if (daysBusy) { daysAgain = true; return }
        daysBusy = true
        val live = counter?.takeIf { counterFresh }
        scope.launch {
            val r = try {
                withContext(Dispatchers.IO) {
                    val kept = PhoneCounter.recent(app, now)
                    val samples = ArrayList(kept).also { l -> if (live != null && (l.lastOrNull()?.t ?: 0L) < live.t) l.add(live) }
                    val zone = ZoneId.systemDefault()
                    // round 7 C-151: the band's days from the store (on a cold start the insights are not worked out yet)
                    kept to PhoneDaysStore.window(s, archive, samples, DayClock.dayOf(Instant.ofEpochMilli(now), zone), zone, now) // 6.0 C-70: the day you lived
                }
            } catch (e: kotlinx.coroutines.CancellationException) { daysBusy = false; throw e } catch (_: Exception) { null }
            daysBusy = false
            if (r != null) {
                // the file holds every reading the engine kept too; any taken since the read stay
                val last = r.first.lastOrNull()?.t ?: 0L
                counterSamples = ArrayList(r.first + counterSamples.filter { it.t > last })
                if (r.second != ui.phoneDays) {
                    ui = ui.copy(phoneDays = r.second)
                    // round 6 C-126: a closed day's band + phone total is kept in the day's line, so it counts after 14 days
                    val today = DayClock.dayOf(Instant.ofEpochMilli(now), ZoneId.systemDefault())
                    withContext(Dispatchers.IO) { try { PhoneDaysStore.keep(archive, r.second, today) } catch (_: Exception) { 0 } }
                }
            }
            if (daysAgain) { daysAgain = false; refreshPhoneDays(System.currentTimeMillis(), ui) }
        }
    }

    private fun saveCounter(c: CounterSample) = PhoneCounter.add(app, c)

    private fun loadCounter(): List<CounterSample> = System.currentTimeMillis().let { now -> PhoneCounter.prune(app, now).filter { it.t >= now - PhoneCounter.ENGINE_MS } }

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
    /** The live bpm for the day's trail and the phone log (kept as history): never a simulated one (4.6 Y6). */
    fun freshBpm(): Int? = if (simActive) null else ui.let { if (it.connected && it.bpm != null && it.hrStaleS < 3) it.bpm else null }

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

/**
 * Critic C-47 (round 2): when the Health Connect sheet may pop by itself. Since C-22 it waited for Setup to be done, but
 * only the pop itself set "asked", so the user skipped or declined Health Connect in Setup and the sheet came up over Today
 * right after. Now every Health Connect sheet counts as the ask, and so does finishing Setup (the user chose what to allow
 * there); the cards' "Turn on" asks again whenever the user wants. Pure (tested).
 */
object HcAutoAsk {
    /** The pop: never asked, the app on screen, Setup done. */
    fun pops(asked: Boolean, onScreen: Boolean, setupSeen: Boolean): Boolean = !asked && onScreen && setupSeen
    /** "Asked" is set by a sheet shown ([sheet]) or Setup finishing now ([wasSeen] false -> [seenNow] true). */
    fun marks(sheet: Boolean, wasSeen: Boolean, seenNow: Boolean): Boolean = sheet || (!wasSeen && seenNow)
}
