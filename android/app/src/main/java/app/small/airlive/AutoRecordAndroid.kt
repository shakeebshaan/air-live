package app.small.airlive

import android.app.ActivityManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.provider.Settings
import androidx.core.location.LocationManagerCompat
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/*
 * Air Live 5.1.2 "Auto record", the phone side (the rules: AutoRecord.kt). Nothing here keeps a listener, a wake lock or a
 * timer of its own running: the step counter is read for a moment (up to 5 s, a low-power on-change sensor) when Android
 * runs Air Live's 15-minute check (RecCheckJob, a periodic job Android batches with others), when a still fix arrives and
 * after a restart; the log is a small text file in the app's private folder (no place in it, 14 days).
 */

/** The phone's step counter readings ("phonesteps.csv"), one store for the engine, the job and the receivers. */
object PhoneCounter {
    private const val FILE = "phonesteps.csv"
    private var cache: ArrayList<CounterSample>? = null
    private var len = -1L
    @Volatile private var bootN: Int? = null

    /** The engine and the closed-app readers hold the last 15 days (the merge shows 14). */
    const val ENGINE_MS = 15 * 86_400_000L

    fun file(c: Context) = File(c.filesDir, FILE)

    /** The last 15 days of readings (reads the file: never on the main thread). */
    fun recent(c: Context, now: Long): List<CounterSample> = all(c).filter { it.t >= now - ENGINE_MS }

    /** Android's boot count (a restart shows in the readings even when the new count passed the old one). */
    fun boot(c: Context): Int? = bootN ?: try { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT) } catch (_: Exception) { null }?.also { bootN = it }

    /** Every kept reading (read again when another part of the app added to the file). */
    @Synchronized fun all(c: Context): List<CounterSample> {
        val f = file(c)
        val l = if (f.exists()) f.length() else 0L
        if (cache == null || l != len) {
            cache = ArrayList(try { if (f.exists()) f.zLines().mapNotNull(CounterSample::parse) else emptyList() } catch (_: Exception) { emptyList() })
            len = l
        }
        return ArrayList(cache!!)
    }

    @Synchronized fun add(c: Context, s: CounterSample) {
        val f = file(c)
        try { f.zAppend(s.line() + "\n") } catch (_: Exception) { return }
        cache?.add(s)
        len = f.length()
    }

    /** Kept for good, thinned (PhoneSteps.prune); the file is written again only when it shrinks. */
    @Synchronized fun prune(c: Context, now: Long): List<CounterSample> {
        cache = null
        val all = all(c)
        val kept = PhoneSteps.prune(all, now)
        if (kept.size < all.size) try {
            file(c).zWrite(kept.joinToString("") { it.line() + "\n" })
            cache = ArrayList(kept)
            len = file(c).length()
        } catch (_: Exception) {}
        return kept
    }

    /** The counter now (blocking up to [waitMs]: never on the main thread); null = no sensor, no permission or no reply. */
    fun read(c: Context, waitMs: Long = 5_000L): CounterSample? {
        if (!Doings.allowed(c)) return null
        val sm = c.getSystemService(SensorManager::class.java) ?: return null
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        val done = CountDownLatch(1)
        var v: Long? = null
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { if (v == null) { v = e.values[0].toLong(); done.countDown() } }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        val th = HandlerThread("airlive-steps").apply { start() }
        val t0 = android.os.SystemClock.elapsedRealtime()
        try {
            if (!sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL, Handler(th.looper))) return null
            done.await(waitMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        } finally {
            try { sm.unregisterListener(l) } catch (_: Exception) {}
            th.quitSafely()
            Pwr.ran(c, PwrPart.SENS_COUNTER, android.os.SystemClock.elapsedRealtime() - t0)
        }
        return v?.let { CounterSample(System.currentTimeMillis(), it, boot(c)) }
    }
}

/** The recording health log ("reclog.csv", 14 days, no place data). */
object RecLogFile {
    private const val FILE = "reclog.csv"
    private var prunedDay: LocalDate? = null

    fun file(c: Context) = File(c.filesDir, FILE)

    /** One line appended (the receivers and services call this on the main thread: nothing else here). */
    @Synchronized fun add(c: Context, e: RecEvent) {
        try { file(c).zAppend(e.line() + "\n") } catch (_: Exception) {}
    }

    /** The 14 days kept: once a day, from the 15-minute check's own thread. */
    @Synchronized fun prune(c: Context) {
        val today = LocalDate.now()
        if (prunedDay == today) return
        prunedDay = today
        try {
            val all = load(c)
            val kept = RecLog.prune(all, System.currentTimeMillis())
            if (kept.size < all.size) file(c).zWrite(kept.joinToString("") { it.line() + "\n" })
        } catch (_: Exception) {}
    }

    fun add(c: Context, ev: RecEv, what: String = "", n: Int = 0) = add(c.applicationContext ?: c, RecEvent(System.currentTimeMillis(), ev, what, n))

    @Synchronized fun load(c: Context): List<RecEvent> = try {
        file(c).takeIf { it.exists() }?.zLines()?.mapNotNull(RecEvent::parse).orEmpty()
    } catch (_: Exception) { emptyList() }
}

/** What Air Live checks with the app closed (the 15-minute job, the still fixes, a restart). */
object RecCheck {
    private fun prefs(c: Context) = c.getSharedPreferences("reccheck", Context.MODE_PRIVATE)

    /** The phone's state now. */
    fun facts(c: Context): RecFacts {
        val pm = c.getSystemService(PowerManager::class.java)
        val am = c.getSystemService(ActivityManager::class.java)
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        return RecFacts(
            always = Trails.background(c),
            unrestricted = try { pm?.isIgnoringBatteryOptimizations(c.packageName) == true } catch (_: Exception) { false },
            restricted = Build.VERSION.SDK_INT >= 28 && try { am?.isBackgroundRestricted == true } catch (_: Exception) { false },
            bucket = if (Build.VERSION.SDK_INT >= 28) try { c.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket } catch (_: Exception) { null } else null,
            saver = try { pm?.isPowerSaveMode == true } catch (_: Exception) { false },
            locationOn = try { lm == null || LocationManagerCompat.isLocationEnabled(lm) } catch (_: Exception) { true },
            autoStart = maker && !c.opened,
            makerPage = maker,
            activity = Doings.allowed(c),
            stepSensor = try { c.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null } catch (_: Exception) { true },
        )
    }

    private val maker: Boolean get() = AutoStart.targets(Build.MANUFACTURER).isNotEmpty()

    /** The maker's auto-start page was opened from Air Live (the warning stops then; Settings keeps the line). */
    private val Context.opened: Boolean get() = try { prefs(this).getBoolean("autostart", false) } catch (_: Exception) { false }

    fun autoStartOpened(c: Context) { try { prefs(c).edit().putBoolean("autostart", true).apply() } catch (_: Exception) {} }

    /** Logs the state when it changed since the last line; returns it. */
    fun state(c: Context): RecFacts {
        val f = facts(c)
        val line = f.line()
        if (try { prefs(c).getString("state", null) } catch (_: Exception) { null } != line) {
            try { prefs(c).edit().putString("state", line).commit() } catch (_: Exception) {}
            RecLogFile.add(c, RecEv.STATE, line)
        }
        return f
    }

    /** Reads the step counter now and keeps it ([who]: job, still, boot, update); returns the reading. Blocking. */
    fun sample(c: Context, who: String): CounterSample? {
        val cur = PhoneCounter.read(c) ?: return null
        val prev = PhoneCounter.all(c).lastOrNull()
        if (prev != null && cur.t - prev.t < 60_000L && !PhoneCount.restarted(prev, cur)) return cur
        PhoneCounter.add(c, cur)
        val rise = prev?.let { PhoneCount.inc(it, cur) } ?: 0L
        val mins = prev?.let { ((cur.t - it.t) / 60_000L).toInt() } ?: 0
        RecLogFile.add(c, RecEvent(cur.t, RecEv.STEPS, "$who/$mins", rise.toInt().coerceAtLeast(0)))
        return cur
    }

    /** The 15-minute check: the state, the counter, and a walk it saw with no trail running starts the day's trail. */
    fun run(c: Context, who: String) {
        val a = c.applicationContext ?: c
        HeatPart.init(a) // 6.0 C-94: the phone's heat before anything may start a trail (the still-fix receiver comes here too)
        RecLogFile.prune(a)
        val f = state(a)
        val cur = sample(a, who)
        // every run is noted, with or without a reading ("Why didn't it record?" counts them and says why there was none)
        RecLogFile.add(a, RecEv.CHECK, who + when {
            cur != null -> ""
            !f.activity -> ":noperm"
            !f.stepSensor -> ":nosensor"
            else -> ":noread"
        })
        if (cur == null) return
        val cfg = Trails.cfg(a)
        if (!cfg.on || cur.t < cfg.pausedUntil || !Trails.fine(a) || TrailService.running) return
        val last = try { prefs(a).getLong("trigger", 0L).takeIf { it > 0 } } catch (_: Exception) { null }
        val steps = WalkTrigger.walking(PhoneCounter.recent(a, cur.t), cur, last) ?: return
        try { prefs(a).edit().putLong("trigger", cur.t).commit() } catch (_: Exception) {}
        RecLogFile.add(a, RecEvent(cur.t, RecEv.TRIGGER, "steps", steps))
        Trails.startMoving(a, Doing.WALK)
    }
}

/** 5.1.2: Air Live's 15-minute check with the app closed (Android batches it with other jobs; a few seconds a run). */
class RecCheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val c = applicationContext
        val t0 = android.os.SystemClock.elapsedRealtime()
        Thread {
            try { RecCheck.run(c, "job") } catch (_: Exception) {}
            // 5.2 row 9b (battery): the Wi-Fi places look rides this job (it had its own 15-minute job, WifiLogJob)
            try { WifiLog.check(c) } catch (_: Exception) {}
            // 5.1.2 part 2: the power log's plain reading, CPU and network, the counts so far (Battery use)
            Pwr.job(c)
            // 5.1.3: the hourly budget (an hour over 1 % steps Air Live down)
            try { HeatPart.check(c) } catch (_: Exception) {}
            Pwr.ran(c, PwrPart.JOB_CHECK, android.os.SystemClock.elapsedRealtime() - t0)
            jobFinished(params, false)
        }.apply { name = "airlive-check" }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    companion object {
        const val JOB_ID = 3512
        private const val EVERY_MS = 15 * 60_000L

        /** Kept scheduled (survives a restart); without Physical activity it still notes the phone's state. */
        fun schedule(c: Context) {
            try {
                val js = c.getSystemService(JobScheduler::class.java) ?: return
                if (js.getPendingJob(JOB_ID) != null) return
                js.schedule(JobInfo.Builder(JOB_ID, ComponentName(c, RecCheckJob::class.java)).setPeriodic(EVERY_MS).setPersisted(true).build())
            } catch (_: Exception) {}
        }
    }
}

/** 5.1.2: the fixes the AUTO RECORD block and "Why didn't it record?" open. */
object RecFixes {
    fun open(c: Context, f: RecFix) {
        val host: (Intent) -> Unit = { i -> Engine.peek()?.hostOpen(i) ?: c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        when (f) {
            RecFix.LOCATION_ON -> tryOpen(host, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) || tryOpen(host, Intent(Settings.ACTION_SETTINGS))
            RecFix.SAVER_OFF -> tryOpen(host, Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) || tryOpen(host, Intent(Settings.ACTION_SETTINGS))
            RecFix.AUTO_START -> { RecCheck.autoStartOpened(c); autoStart(c, host) }
            else -> {}
        }
    }

    private fun tryOpen(host: (Intent) -> Unit, i: Intent): Boolean = try { host(i); true } catch (_: Exception) { false }

    /** The maker's auto-start page (the known ones in turn), else the app's own page in Settings. */
    private fun autoStart(c: Context, host: (Intent) -> Unit) {
        for (t in AutoStart.targets(Build.MANUFACTURER)) if (tryOpen(host, Intent().setComponent(ComponentName(t.pkg, t.cls)))) return
        tryOpen(host, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null)))
    }
}

/** Today's log lines and the state for the block (read once a minute while Air Live runs). */
internal object RecLogUi {
    fun today(c: Context, zone: ZoneId = ZoneId.systemDefault()): List<RecEvent> {
        val (s, _) = TrailRanges.bounds(LocalDate.now(zone), zone)
        // the state line in force at midnight is kept too, so a battery saver spell from the night reads right
        val all = RecLogFile.load(c)
        val before = all.lastOrNull { it.ev == RecEv.STATE && it.t < s }
        return listOfNotNull(before) + all.filter { it.t >= s }
    }
}
