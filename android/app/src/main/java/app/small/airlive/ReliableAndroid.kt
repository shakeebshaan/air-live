package app.small.airlive

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.health.connect.client.records.StepsCadenceRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.reflect.KClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

// 4.6 the recorder (fork R): the Out part (checkpoints, the screen-off test, the coverage report). Files only under
// filesDir/rely: rec.json (the running recording's checkpoint), test.run (a test in progress), tests.csv (10 results).

object Reliable : OutPart {
    private const val DIR = "rely"
    /** Checkpoint writes and their delete in order, off the main thread. */
    private val io = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var watching = false
    private var checkedAt = 0L

    private fun dir(app: Context) = File(app.filesDir, DIR)

    override fun init(app: Context) {
        io.execute {
            val d = dir(app)
            var results = try { File(d, "tests.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(TestResult::parse).orEmpty() } catch (_: Exception) { emptyList() }
            // a test still marked running: Android closed the app during it
            val run = File(d, "test.run")
            if (run.exists()) {
                val st = try { run.zText().trim().toLongOrNull() } catch (_: Exception) { null }
                run.delete()
                if (st != null) results = saveResults(app, ScreenTests.keep(results, ScreenTests.killed(st, System.currentTimeMillis())))
            }
            val r = results
            Out.set { it.copy(rely = it.rely.copy(ready = true, results = r)) }
        }
    }

    // ------------------------------------------------------------ Y2: checkpoints (called by the Engine)

    /** Once a second while recording, after the CSV log and the route file were flushed. */
    fun checkpoint(app: Context, cp: RecCheckpoint) {
        val p = Out.state.rely.picked
        val full = cp.copy(stops = p?.stops ?: 0, missingS = p?.missingS ?: 0)
        io.execute {
            val ok = try { writeAtomic(File(dir(app), "rec.json"), full.json()); true } catch (_: Exception) { false }
            if (ok) Out.set { it.copy(rely = it.rely.copy(cpAt = full.at)) }
        }
    }

    /** The checkpoint a stopped session left (read at start); null = none. */
    fun pending(app: Context): RecCheckpoint? = try {
        File(dir(app), "rec.json").takeIf { it.exists() }?.zText()?.let(RecCheckpoint::parse)
    } catch (_: Exception) {
        null
    }

    /** A new recording started: the notes of the last one go. */
    fun started() = Out.set { it.copy(rely = it.rely.copy(cpAt = null, picked = null, closed = null)) }

    /** The recording ended (Stop): its checkpoint goes. */
    fun finished(app: Context) {
        io.execute { File(dir(app), "rec.json").delete() }
        Out.set { it.copy(rely = it.rely.copy(cpAt = null, picked = null)) }
    }

    /** The session was picked up [gapMs] after its last checkpoint. */
    fun resumed(cp: RecCheckpoint, gapMs: Long, now: Long) =
        Out.set { it.copy(rely = it.rely.copy(cpAt = null, closed = null, picked = PickedUp(cp.at, now, cp.missingS + gapMs / 1000, cp.stops + 1))) }

    /** The session was too old to pick up: closed with [points] route points ([metres]) saved. */
    fun closed(app: Context, cp: RecCheckpoint, metres: Double?, points: Int) {
        io.execute { File(dir(app), "rec.json").delete() }
        Out.set { it.copy(rely = it.rely.copy(cpAt = null, picked = null, closed = ClosedRec(cp.at, cp.start, metres, points))) }
    }

    /** Y6: a recording with simulated seconds was stopped by Android: its log, route file and checkpoint are deleted. */
    fun dropped(app: Context, cp: RecCheckpoint) {
        io.execute {
            try { File(cp.log).takeIf { it.name.startsWith("airlive-") && it.name.endsWith(".csv") }?.delete() } catch (_: Exception) {}
            try { File(File(app.filesDir, "tracks"), "${cp.trackStart}.csv").delete() } catch (_: Exception) {}
            File(dir(app), "rec.json").delete()
        }
        Out.set { it.copy(rely = it.rely.copy(cpAt = null, picked = null)) }
    }

    /** The route file's points (the Engine reads them on a background thread). */
    fun points(f: File): List<Pt> = try { if (f.exists()) RecResume.points(f.zLines()) else emptyList() } catch (_: Exception) { emptyList() }

    // ------------------------------------------------------------ Y1: the checklist and the 2-minute screen-off test

    override fun holds(s: UiState): String? = if (Out.state.rely.test != null) "Screen-off test" else null

    override fun stopHolds() { stopTest() }

    override fun onSecond(now: Long, s: UiState) {
        val app = Out.app() ?: return
        val r = Out.state.rely
        val t = r.test
        if (t != null) {
            val heartAge = if (s.bpm == null) null else s.hrStaleS
            val t2 = ScreenTests.feed(t, TestSample(now, !interactive(app), heartAge, RecordService.up))
            if (ScreenTests.done(t2, now)) {
                val checks = read(app)
                val res = ScreenTests.result(t2, now, checks)
                io.execute { File(dir(app), "test.run").delete() }
                val kept = ScreenTests.keep(r.results, res)
                io.execute { saveResults(app, kept) }
                Out.set { it.copy(rely = it.rely.copy(test = null, checks = checks, results = kept)) }
            } else if (t2 != t) Out.set { it.copy(rely = it.rely.copy(test = t2)) }
        }
        if (watching && now - checkedAt >= 3_000) {
            checkedAt = now
            val c = read(app)
            if (c != r.checks) Out.set { it.copy(rely = it.rely.copy(checks = c)) }
        }
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Rely) return
        val app = Out.app()
        when (val x = c.c) {
            RelyCmd.Cleared -> { watching = false; Out.set { it.copy(rely = RelyUi(ready = true, checks = it.rely.checks)) } }
            is RelyCmd.Watch -> {
                watching = x.on
                if (x.on && app != null) { checkedAt = System.currentTimeMillis(); val k = read(app); Out.set { it.copy(rely = it.rely.copy(checks = k)) } }
            }
            is RelyCmd.Fix -> if (app != null) fix(app, x.key)
            RelyCmd.StartTest -> if (app != null) startTest(app)
            RelyCmd.StopTest -> stopTest()
            RelyCmd.MakeReport -> if (app != null) makeReport(app)
            RelyCmd.CopyReport -> if (app != null) copyReport(app)
            RelyCmd.ShareReport -> if (app != null) shareReport(app)
        }
    }

    private fun startTest(app: Context) {
        if (Out.state.rely.test != null) return
        val s = Out.ui()
        if (!s.connected || s.bpm == null || s.hrStaleS > 2) {
            Out.set { it.copy(rely = it.rely.copy(testNote = "Link the band and wait for its heart rate first: the test checks that readings keep coming with the screen off.")) }
            return
        }
        val now = System.currentTimeMillis()
        io.execute { try { dir(app).mkdirs(); File(dir(app), "test.run").zWrite(now.toString()) } catch (_: Exception) {} }
        Out.set { it.copy(rely = it.rely.copy(test = ScreenTest(now), testNote = null, checks = read(app))) }
    }

    private fun stopTest() {
        val app = Out.app()
        if (Out.state.rely.test == null) return
        if (app != null) io.execute { File(dir(app), "test.run").delete() }
        Out.set { it.copy(rely = it.rely.copy(test = null)) }
    }

    private fun interactive(app: Context): Boolean = try { (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive } catch (_: Exception) { true }

    /** The phone's settings now. */
    fun read(app: Context): RelyChecks {
        val pkg = app.packageName
        val battery = try { (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(pkg) } catch (_: Exception) { false }
        val restricted = Build.VERSION.SDK_INT >= 28 && try { (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isBackgroundRestricted } catch (_: Exception) { false }
        val notify = try { NotificationManagerCompat.from(app).areNotificationsEnabled() } catch (_: Exception) { false }
        val btOn = try { (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true } catch (_: Exception) { false }
        val btAllowed = Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val dnd = try {
            (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).currentInterruptionFilter.let {
                it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            }
        } catch (_: Exception) { false }
        return RelyChecks(battery, restricted, notify, btOn, btAllowed, PingDroid.canExact(app), dnd)
    }

    private fun fix(app: Context, key: String) {
        when (key) {
            "exact" -> PingDroid.allow(app, "exact")
            "bt" -> open(app, listOf(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)))
            "dnd" -> open(app, listOf(Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS), Intent(Settings.ACTION_SOUND_SETTINGS)))
        }
    }

    private fun open(app: Context, tries: List<Intent>) {
        val eng = Engine.peek()
        for (i in tries) {
            if (eng != null) { if (eng.hostTryOpen(i)) return }
            else try { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
        }
    }

    private fun saveResults(app: Context, list: List<TestResult>): List<TestResult> {
        try { writeAtomic(File(dir(app), "tests.csv"), list.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
        return list
    }

    private fun writeAtomic(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        if (tmp.exists()) throw java.io.IOException("rename")
    }

    // ------------------------------------------------------------ W14: the coverage report

    /** The types a band could write, by their plain names (read only when Health Connect allows the type). */
    private val COV_TYPES: List<Pair<String, KClass<out Record>>> = listOf(
        "Heart rate" to HeartRateRecord::class,
        "Resting heart rate" to RestingHeartRateRecord::class,
        "Heart rate variability" to HeartRateVariabilityRmssdRecord::class,
        "Oxygen saturation (SpO2)" to OxygenSaturationRecord::class,
        "Breathing rate" to RespiratoryRateRecord::class,
        "Skin temperature" to SkinTemperatureRecord::class,
        "Sleep sessions" to SleepSessionRecord::class,
        "Steps" to StepsRecord::class,
        "Steps cadence" to StepsCadenceRecord::class,
        "Distance" to DistanceRecord::class,
        "Floors climbed" to FloorsClimbedRecord::class,
        "Elevation gained" to ElevationGainedRecord::class,
        "Active calories" to ActiveCaloriesBurnedRecord::class,
        "Total calories" to TotalCaloriesBurnedRecord::class,
        "Exercise sessions" to ExerciseSessionRecord::class,
        "Speed" to SpeedRecord::class,
        "VO2 max" to Vo2MaxRecord::class,
    )

    private fun makeReport(app: Context) {
        if (Out.state.rely.cover?.busy == true) return
        Out.set { it.copy(rely = it.rely.copy(cover = CoverUi(busy = true, report = it.rely.cover?.report))) }
        scope.launch {
            val ui = try {
                CoverUi(report = coverage(app))
            } catch (e: Exception) {
                CoverUi(report = Out.state.rely.cover?.report, error = e.message?.take(120) ?: e.javaClass.simpleName)
            }
            Out.set { it.copy(rely = it.rely.copy(cover = ui)) }
        }
    }

    private suspend fun coverage(app: Context): CovReport {
        if (HealthConnectClient.getSdkStatus(app, HealthReader.PROVIDER) != HealthConnectClient.SDK_AVAILABLE) {
            throw IllegalStateException("Health Connect is not available on this phone")
        }
        val client = HealthConnectClient.getOrCreate(app)
        val granted = client.permissionController.getGrantedPermissions()
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val from = Coverage.firstDay(now.toEpochMilli(), zone).atStartOfDay(zone).toInstant()
        val source = Engine.peek()?.ui?.history?.source
        val skinOk = try { client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE } catch (_: Exception) { false }
        val ins = ArrayList<CovIn>()
        var sleeps = emptyList<Pair<Long, Long>>()
        var spo2 = emptyList<Long>()
        for ((name, type) in COV_TYPES) {
            if (type == SkinTemperatureRecord::class && !skinOk) { ins += CovIn(name, allowed = true, available = false); continue }
            if (HealthPermission.getReadPermission(type) !in granted) { ins += CovIn(name, allowed = false); continue }
            try {
                val recs = readAll(client, type, from, now)
                val mine = if (source == null) recs else recs.filter { it.metadata.dataOrigin.packageName == source }
                val times = mine.flatMap(::timesOf)
                ins += CovIn(name, true, true, times, mine.size, recs.size - mine.size)
                if (type == SleepSessionRecord::class) sleeps = mine.filterIsInstance<SleepSessionRecord>().map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() }
                if (type == OxygenSaturationRecord::class) spo2 = times
            } catch (_: SecurityException) {
                ins += CovIn(name, allowed = false)
            } catch (_: Exception) {
                ins += CovIn(name, allowed = true, available = false)
            }
        }
        val version = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?" } catch (_: Exception) { "?" }
        return Coverage.build(ins, sleeps, spo2, CovMeta(version, Build.VERSION.SDK_INT, source, now.toEpochMilli(), zone))
    }

    private suspend fun <T : Record> readAll(client: HealthConnectClient, type: KClass<T>, from: Instant, to: Instant): List<T> {
        val out = ArrayList<T>()
        var token: String? = null
        do {
            val page = client.readRecords(ReadRecordsRequest(type, TimeRangeFilter.between(from, to), pageSize = 5000, pageToken = token))
            out += page.records
            token = page.pageToken
        } while (token != null && out.size < 100_000)
        return out
    }

    /** When each reading of a record was taken (a series record has one per sample; no values are read). */
    private fun timesOf(r: Record): List<Long> = when (r) {
        is HeartRateRecord -> r.samples.map { it.time.toEpochMilli() }
        is StepsCadenceRecord -> r.samples.map { it.time.toEpochMilli() }
        is SpeedRecord -> r.samples.map { it.time.toEpochMilli() }
        is SkinTemperatureRecord -> r.deltas.map { it.time.toEpochMilli() }.ifEmpty { listOf(r.startTime.toEpochMilli()) }
        is RestingHeartRateRecord -> listOf(r.time.toEpochMilli())
        is HeartRateVariabilityRmssdRecord -> listOf(r.time.toEpochMilli())
        is OxygenSaturationRecord -> listOf(r.time.toEpochMilli())
        is RespiratoryRateRecord -> listOf(r.time.toEpochMilli())
        is Vo2MaxRecord -> listOf(r.time.toEpochMilli())
        is StepsRecord -> listOf(r.startTime.toEpochMilli())
        is DistanceRecord -> listOf(r.startTime.toEpochMilli())
        is FloorsClimbedRecord -> listOf(r.startTime.toEpochMilli())
        is ElevationGainedRecord -> listOf(r.startTime.toEpochMilli())
        is ActiveCaloriesBurnedRecord -> listOf(r.startTime.toEpochMilli())
        is TotalCaloriesBurnedRecord -> listOf(r.startTime.toEpochMilli())
        is ExerciseSessionRecord -> listOf(r.startTime.toEpochMilli())
        is SleepSessionRecord -> listOf(r.startTime.toEpochMilli())
        else -> emptyList()
    }

    private fun copyReport(app: Context) {
        val text = Out.state.rely.cover?.report?.text ?: return
        try {
            (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Air Live coverage report", text))
            Out.set { it.copy(rely = it.rely.copy(cover = it.rely.cover?.copy(copied = true))) }
        } catch (_: Exception) {}
    }

    private fun shareReport(app: Context) {
        val text = Out.state.rely.cover?.report?.text ?: return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Air Live coverage report").putExtra(Intent.EXTRA_TEXT, text)
        open(app, listOf(Intent.createChooser(send, "Share the coverage report")))
    }
}
