package app.small.airlive

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/*
 * 4.9 fork H, the Android side: reads the band's kept nights, the phone's alarm times (4.5), screen use (usage events),
 * the day's trail and named places (D26 / D6), the Wi-Fi places seen (E11), the room-light samples (T11's own sampler) and
 * the band's stage runs from Health Connect (read only, every 15 minutes), works P5, P7, P11, T11 and T15 out on one
 * background thread and hands the result to the hub. Nothing leaves the phone.
 */
object HabitsWork {
    private const val MIN_MS = 60_000L
    private const val DAY_MS = 86_400_000L
    private const val HC_EVERY = 15 * MIN_MS

    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "habits-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)
    @Volatile private var runsAt = 0L
    @Volatile private var runs: List<NightRuns>? = null
    /** P11: where each night began, worked out once per night (the newest two nights again on each run). */
    private val placeCache = java.util.concurrent.ConcurrentHashMap<LocalDate, Triple<String?, Boolean, String?>>()

    private fun dir(): File? = Out.app()?.let { File(it.filesDir, "habits") }

    /** Start a run unless one is going (then one more run follows it). */
    fun start(s: UiState) {
        if (!busy.compareAndSet(false, true)) { again.set(true); return }
        pool.execute {
            try {
                var st = s
                do {
                    again.set(false)
                    run(st)
                    st = Out.ui()
                } while (again.get())
            } catch (_: Exception) {
            } finally {
                busy.set(false)
            }
        }
    }

    /** P11 before 5.2: the Wi-Fi places seen while Air Live ran ("epoch ms,name"; read for the older nights, no longer written). */
    private fun wifiLog(d: File): List<Pair<Long, String>> = HabitsFiles.read(d, "wifi.csv").lineSequence().mapNotNull { l ->
        val i = l.indexOf(',')
        if (i <= 0) null else l.substring(0, i).toLongOrNull()?.let { it to l.substring(i + 1).trim() }
    }.toList()

    private fun run(s: UiState) {
        val eng = Engine.peek() ?: return
        val app = Out.app() ?: return
        val d = File(app.filesDir, "habits")
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val nowI = Instant.ofEpochMilli(now)
        val today = LocalDate.now(zone)
        val days = (try { eng.dayRecs() } catch (_: Exception) { emptyList() }).ifEmpty { s.ins?.year.orEmpty() }
        val skip = DayTags.now.keys
        val alarms = s.out.eve.alarms
        val steal = HabitsMath.steal(days, today, alarms, zone, skip)
        val need = HabitsMath.realNeed(days, today, alarms, s.sleepNeed, skip)

        // the band's stage runs (60 days), for its time to the first sleep stage
        if (runs == null || now - runsAt >= HC_EVERY) {
            runsAt = now
            runBlocking { withTimeoutOrNull(60_000L) { eng.nightStages(nowI.minusMillis(61 * DAY_MS), nowI) } }?.let { runs = it }
        }
        val mains = days.filter { it.night != null && !it.date.isAfter(today) && it.date.isAfter(today.minusDays(HabitsMath.WINDOW.toLong())) }.sortedBy { it.date }
        fun runsOf(r: DayRec): NightRuns? {
            val n = r.night!!
            val a = n.start.toEpochMilli(); val b = n.end.toEpochMilli()
            runs?.firstOrNull { abs(it.startMs - a) <= 10 * MIN_MS && abs(it.endMs - b) <= 10 * MIN_MS }?.let { return it }
            val kept = eng.keptStages(r.date)?.filter { it.toMs > a - 10 * MIN_MS && it.fromMs < b + 10 * MIN_MS } ?: return null
            return if (kept.isEmpty()) null else NightRuns(a, b, kept)
        }
        val results = s.lab.results
        fun fall(r: DayRec): Pair<Int?, Boolean> {
            val n = r.night!!
            HabitsMath.a19(results, n.start.toEpochMilli(), n.end.toEpochMilli())?.let { return it to true }
            return runsOf(r)?.let { HabitsMath.bandFall(it) } to false
        }
        val falls = mains.associate { it.date to fall(it) }

        // P11 where each night began
        val cfg = try { Trails.cfg(app) } catch (_: Exception) { TrailCfg() }
        val named = s.trail.named.ifEmpty { try { Trails.places(app) } catch (_: Exception) { emptyList() } }
        val homeGuess = s.trail.places.firstOrNull { it.guess == PlaceKind.HOME && it.place == null }
        val wifis = wifiLog(d)
        // 5.2 B4 (E11): the Wi-Fi place log, kept with Air Live closed too
        val wlog = WifiLog.read(app)
        val visits = WifiMath.visits(wlog, now)
        val newest = mains.takeLast(2).map { it.date }.toSet()
        val placed = mains.map { r ->
            val n = r.night!!
            val (place, home, via) = if (r.date !in newest && placeCache.containsKey(r.date)) placeCache.getValue(r.date)
            else where(app, n.start.toEpochMilli(), zone, named, homeGuess, wifis, visits).also { placeCache[r.date] = it }
            val (f, a19) = falls[r.date] ?: (null to false)
            PlacedNight(r.date, place, home, n.asleep, n.deep, f, a19, via)
        }
        val places = HabitsMath.byPlace(placed)
        val placesOn = cfg.on || named.isNotEmpty() || wifis.isNotEmpty() || wlog.isNotEmpty()

        // T11 screen in the dark: the last 7 nights from usage events, merged into the kept nights
        val kept = HabitsFiles.read(d, "dark.csv").lineSequence().mapNotNull(DarkNight::parse).associateBy { it.date }.toMutableMap()
        val luxFrom = today.minusDays(8)
        val lux = LightSampler.read(app, luxFrom, today)
        if (s.phone.usage) {
            val ev = events(app, now - 8 * DAY_MS, now)
            if (ev != null) {
                val spans = PriceLook.spans(ev, now).first
                var date = today.minusDays(6)
                var changed = false
                while (!date.isAfter(today)) {
                    val end = date.atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
                    if (end <= now) {
                        val r = mains.firstOrNull { it.date == date }
                        val (f, a19) = falls[date] ?: (null to false)
                        kept[date] = HabitsMath.darkNight(date, zone, spans, lux, r?.night?.start?.toEpochMilli(), f, a19)
                        changed = true
                    }
                    date = date.plusDays(1)
                }
                if (changed) {
                    val keep = kept.values.filter { it.date.isAfter(today.minusDays(120)) }.sortedBy { it.date }
                    HabitsFiles.write(d, "dark.csv", keep.joinToString("") { it.line() + "\n" })
                }
            }
        }
        val dark = HabitsMath.dark(kept.values.toList(), today)

        // T15 your first hour
        val firstUse = s.phone.nights.mapNotNull { n -> n.firstUse?.let { n.date to it } }.toMap()
        val luxMorning = LightSampler.read(app, today.minusDays(HabitsMath.FIRST_DAYS.toLong()), today)
        val mornings = mains.filter { it.date.isAfter(today.minusDays(HabitsMath.FIRST_DAYS.toLong())) }.map { r ->
            val wake = r.night!!.end.toEpochMilli()
            val lightAt = luxMorning.entries.filter { it.key * MIN_MS >= wake && it.key * MIN_MS < wake + 6 * 60 * MIN_MS && it.value >= HabitsMath.DAYLIGHT_LUX }.minOfOrNull { it.key }
            val sampled = luxMorning.keys.any { it * MIN_MS >= wake && it * MIN_MS < wake + 3 * 60 * MIN_MS }
            FirstMorning(
                r.date, wake, s.out.eve.outOfBed[r.date], lightAt?.let { HabitsMath.after(wake, it * MIN_MS) }, sampled,
                HabitsMath.after(wake, HabitsMath.firstCoffee(s.phone.habits, wake, zone)), HabitsMath.after(wake, firstUse[r.date]),
            )
        }
        val first = HabitsMath.firstHour(mornings, days, today)

        Out.set { it.copy(habits = it.habits.copy(res = HabitsRes(steal, need, places, placesOn, dark, first))) }
    }

    /**
     * P11: where the phone was when a night began: the last point of the day's trail before [start] (within 36 h) at a named
     * place, at the place found as home, or "Elsewhere"; without one, the Wi-Fi place log's stay at the start or ended in the 3 h
     * before (5.2 B4), else a Wi-Fi place seen in the 3 h before in the older log (Air Live open only). (place, home, via).
     */
    private fun where(
        app: Context, start: Long, zone: ZoneId, named: List<Place>, homeGuess: PlaceSum?, wifis: List<Pair<Long, String>>, visits: List<WifiVisit>,
    ): Triple<String?, Boolean, String?> {
        val day = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        val pt = listOf(day, day.minusDays(1)).firstNotNullOfOrNull { dd ->
            try { Trails.pts(app, dd).filter { it.t <= start }.maxByOrNull { it.t } } catch (_: Exception) { null }
        }?.takeIf { start - it.t <= 36 * 60 * MIN_MS }
        if (pt != null) {
            val p = PlaceMath.near(pt.lat, pt.lon, named)
            return when {
                p != null -> Triple(p.name, p.kind == PlaceKind.HOME, "trail")
                homeGuess != null && TrackMath.dist(pt.lat, pt.lon, homeGuess.lat, homeGuess.lon) <= PlaceMath.R -> Triple(PlaceKind.HOME.label, true, "trail")
                else -> Triple("Elsewhere", false, "trail")
            }
        }
        WifiMath.at(visits, start)?.let { id -> named.firstOrNull { it.id == id } }?.let { p -> return Triple(p.name, p.kind == PlaceKind.HOME, "wifi") }
        val w = wifis.filter { it.first in (start - 3 * 60 * MIN_MS)..start }.maxByOrNull { it.first } ?: return Triple(null, false, null)
        return Triple(w.second, w.second == PlaceKind.HOME.label, "wifi")
    }

    /** Screen on / off and lock-screen events in [from, to] (null = they could not be read). */
    private fun events(a: Context, from: Long, to: Long): List<UseEv>? = try {
        val q = (a.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(from, to)
        val e = UsageEvents.Event()
        val out = ArrayList<UseEv>()
        while (q.hasNextEvent()) {
            q.getNextEvent(e)
            if (e.eventType in 15..18) out += UseEv(e.timeStamp, e.eventType, "")
        }
        out
    } catch (_: Exception) { null }
}

/**
 * T11 / T15: the room light from the phone's light sensor while the screen is on, from 18:00 to 12:00, only while its switch
 * is on. One value a minute (the newest reading) in filesDir/habits/lux-<date>.csv ("epoch minute,lux"), kept 60 days.
 * Screen on and off come from a receiver registered while Air Live's process runs, so minutes when it is not running stay
 * unsampled (the screens count them as not sampled).
 */
object LightSampler : SensorEventListener {
    private const val MIN_MS = 60_000L
    private const val KEEP_DAYS = 60L
    private var app: Context? = null
    private var sm: SensorManager? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "habits-light").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    @Volatile private var screenOn = false
    private var listening = false
    @Volatile private var lux: Float? = null
    private var inited = false

    private val rcv = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_ON -> screenOn = true
                Intent.ACTION_SCREEN_OFF -> screenOn = false
            }
            check()
        }
    }

    fun init(a: Context) {
        if (inited) return
        inited = true
        app = a
        sm = a.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        screenOn = (a.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: false
        try {
            val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
            ContextCompat.registerReceiver(a, rcv, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (_: Exception) {}
        io.execute { prune(a) }
        check()
    }

    /** True from 18:00 to 12:00. */
    fun inWindow(now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val h = Instant.ofEpochMilli(now).atZone(zone).hour
        return h >= HabitsMath.EVENING_HOUR || h < HabitsMath.MORNING_END_HOUR
    }

    /** Start or stop listening: switch on, screen on, inside the window and the phone has a light sensor. */
    fun check() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { check() }; return }
        val m = sm ?: return
        val sensor = m.getDefaultSensor(Sensor.TYPE_LIGHT)
        val on = Out.on(HabitsKeys.T11_ON)
        val want = on && screenOn && sensor != null && inWindow(System.currentTimeMillis())
        if (want && !listening) {
            listening = true
            try { m.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL) } catch (_: Exception) { listening = false }
            main.removeCallbacks(tick)
            main.postDelayed(tick, MIN_MS - System.currentTimeMillis() % MIN_MS + 1_000)
        } else if (!want && listening) {
            listening = false
            try { m.unregisterListener(this) } catch (_: Exception) {}
            lux = null
            main.removeCallbacks(tick)
        }
        // the switch on and the screen on outside the window: look again in 15 minutes (the window may have opened)
        main.removeCallbacks(later)
        if (on && screenOn && sensor != null && !want) main.postDelayed(later, 15 * MIN_MS)
    }

    private val later = Runnable { check() }

    private val tick = object : Runnable {
        override fun run() {
            if (!listening) return
            val v = lux
            val now = System.currentTimeMillis()
            val a = app
            if (v != null && a != null) {
                val minute = now / MIN_MS - 1
                io.execute { append(a, minute, v) }
            }
            check()
            if (listening) main.postDelayed(this, MIN_MS)
        }
    }

    override fun onSensorChanged(e: SensorEvent) { lux = e.values.firstOrNull() }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun file(a: Context, d: LocalDate) = File(File(a.filesDir, "habits"), "lux-$d.csv")

    private fun append(a: Context, minute: Long, v: Float) {
        try {
            val d = Instant.ofEpochMilli(minute * MIN_MS).atZone(ZoneId.systemDefault()).toLocalDate()
            val f = file(a, d)
            f.parentFile?.mkdirs()
            f.zAppend(String.format(java.util.Locale.US, "%d,%.1f\n", minute, v))
        } catch (_: Exception) {}
    }

    private fun prune(a: Context) {
        val cut = LocalDate.now().minusDays(KEEP_DAYS)
        File(a.filesDir, "habits").listFiles()?.forEach { f ->
            val d = f.name.takeIf { it.startsWith("lux-") && it.endsWith(".csv") }?.let { runCatching { LocalDate.parse(it.removePrefix("lux-").removeSuffix(".csv")) }.getOrNull() }
            if (d != null && d.isBefore(cut)) f.delete()
        }
    }

    /** The kept samples from [from] to [to] (dates of the minute), epoch minute to lux; a torn line is skipped. */
    fun read(a: Context, from: LocalDate, to: LocalDate): Map<Long, Float> {
        val out = HashMap<Long, Float>()
        var d = from
        while (!d.isAfter(to)) {
            try {
                file(a, d).takeIf { it.exists() }?.zLines()?.forEach { l ->
                    val i = l.indexOf(',')
                    if (i > 0) { val m = l.substring(0, i).toLongOrNull(); val v = l.substring(i + 1).toFloatOrNull(); if (m != null && v != null) out[m] = v }
                }
            } catch (_: Exception) {}
            d = d.plusDays(1)
        }
        return out
    }
}
