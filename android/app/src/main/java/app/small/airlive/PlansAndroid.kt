package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.5, fork P, the Android side: the [DayPlans] part of the outside hub (O5 spikes found in the band's live
 * seconds and synced minutes and labelled by what the phone saw, S4 and U4 worked out from the band's kept days, S6's
 * forecast from Open-Meteo, T3's free slot from the calendar, U3's checks, U10's one notification a day) and the
 * [OneADay] gate. Everything stays in app-private files (filesDir/plans) and the outside hub's preferences; the only
 * network use is S6's two Open-Meteo calls, each only while its switch is on.
 */

/** 4.5 fork P: the day's plans. */
object DayPlans : OutPart {
    const val ONE = "app.small.airlive.d45.p.ONE"
    const val SLOT = "app.small.airlive.d45.p.SLOT"
    /** A tap on the one-a-day or the slot notification: Today. */
    const val OPEN = "app.small.airlive.d45.p.OPEN"
    const val CH_ONE = "oneaday"
    const val CH_SLOT = "slot"
    private const val ID_ONE = 4501
    private const val ID_SLOT = 4502
    private const val RC_ONE = 4511
    private const val RC_ONE_RETRY = 4512
    private const val RC_SLOT = 4513
    private const val RC_OPEN = 4514
    private const val SPIKES_EVERY = 60_000L
    private const val PROMISE_EVERY = 5 * 60_000L
    private const val DAYS_EVERY = 30 * 60_000L
    private const val SLOT_EVERY = 10 * 60_000L
    private const val WX_RETRY = 30 * 60_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io by lazy { Executors.newSingleThreadExecutor() }
    private var app: Context? = null
    private var lastSpikes = 0L
    private var lastPromise = 0L
    private var lastDays = 0L
    private var lastSlot = 0L
    private var lastWxTry = 0L
    @Volatile private var daysBusy = false
    @Volatile private var wxBusy = false
    /** Past days do not change: S4's day facts, keyed by the day and the zones they were counted with. */
    private val sinceCache = HashMap<Triple<LocalDate, Zones?, Int>, SinceDay>()
    /** Heart tests seen running today (a spike during one is labelled). */
    private val tests = ArrayList<Pair<Long, Long>>()
    private var testFrom: Long? = null
    private var testDay: LocalDate? = null

    private val zone: ZoneId get() = ZoneId.systemDefault()

    override fun init(app: Context) {
        this.app = app
        try { channels(app) } catch (_: Exception) {}
        io.execute {
            val spikes = readLines(app, "spikes.csv").mapNotNull(Spike::parse).sortedBy { it.t }
            val promises = readLines(app, "promises.csv").mapNotNull(Promise::parse).sortedBy { it.date }
            val wx = try { file(app, "forecast.txt").takeIf { it.exists() }?.zText()?.let(WxDay::read) } catch (_: Exception) { null }
            val cal = calendarAllowed(app)
            main.post {
                Out.set { it.copy(plans = it.plans.copy(
                    ready = true, spikes = spikes, promises = promises, wx = wx, calendar = cal,
                    remindAt = Out.pref("t3.remind")?.toLongOrNull()?.takeIf { t -> t > System.currentTimeMillis() },
                    sent = Out.pref("u10.sent"),
                )) }
            }
        }
        armOne(app)
        Out.pref("t3.remind")?.toLongOrNull()?.let { if (it > System.currentTimeMillis()) armSlot(app, it) }
    }

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        trackTests(now, s)
        val p = s.out.plans
        if (!p.ready) return
        if (now - lastSpikes >= SPIKES_EVERY) { lastSpikes = now; scanSpikes(a, s) }
        if (now - lastDays >= DAYS_EVERY) days(a, s)
        if (now - lastPromise >= PROMISE_EVERY) { lastPromise = now; checkPromises(a, s) }
        if (s.out.on(PlanKeys.S6_ON)) {
            keepPlace(s)
            val stale = p.wx == null || now - p.wx.at >= BestHour.EVERY_MS || !today(p.wx)
            if (stale && !wxBusy && now - lastWxTry >= WX_RETRY) fetchWx(a, s)
        }
        if (s.out.on(PlanKeys.T3_ON) && now - lastSlot >= SLOT_EVERY) slot(a)
    }

    override fun cmd(c: OutCmd) {
        val a = app ?: return
        val s = Out.ui()
        when (c) {
            is OutCmd.Switch -> when (c.key) {
                PlanKeys.S6_ON -> if (c.on) {
                    if (placeOf(a, s) == null) ask(a, arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                    lastWxTry = 0L
                    fetchWx(a, s)
                }
                PlanKeys.T3_ON -> if (c.on) {
                    if (!calendarAllowed(a)) ask(a, arrayOf(Manifest.permission.READ_CALENDAR))
                    slot(a)
                } else cancelSlot(a)
                PlanKeys.U10_ON -> armOne(a)
            }
            is OutCmd.Pref -> when {
                c.key == PlanKeys.U10_AT -> armOne(a)
                c.key.startsWith("s6.") && c.key != PlanKeys.S6_PLACE -> if (s.out.on(PlanKeys.T3_ON)) slot(a)
                c.key.startsWith("u4.") || c.key.startsWith("s4.") -> { lastDays = 0L; days(a, s) }
            }
            is OutCmd.Plans -> when (val p = c.c) {
                PlanCmd.Refresh -> {
                    Out.set { it.copy(plans = it.plans.copy(calendar = calendarAllowed(a))) }
                    lastSpikes = System.currentTimeMillis(); scanSpikes(a, s)
                    days(a, s)
                    lastPromise = System.currentTimeMillis(); checkPromises(a, s)
                    if (s.out.on(PlanKeys.S6_ON) && !wxBusy && (s.out.plans.wx == null || System.currentTimeMillis() - (s.out.plans.wx?.at ?: 0L) > 15 * 60_000L)) fetchWx(a, s)
                    if (s.out.on(PlanKeys.T3_ON)) slot(a)
                }
                PlanCmd.Cleared -> {
                    sinceCache.clear()
                    cancelSlot(a)
                    Out.setPref(PlanKeys.S6_PLACE, null)
                    Out.setPref("u10.sent", null)
                    Out.set { it.copy(plans = PlansUi(ready = true, calendar = it.plans.calendar)) }
                }
                is PlanCmd.Cause -> {
                    val all = Out.state.plans.spikes.map { if (it.t == p.t) it.copy(mine = p.cause) else it }
                    Out.set { it.copy(plans = it.plans.copy(spikes = all)) }
                    io.execute { writeLines(a, "spikes.csv", all.map { it.line() }) }
                }
                PlanCmd.AskPlace -> ask(a, arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                PlanCmd.AskCalendar -> ask(a, arrayOf(Manifest.permission.READ_CALENDAR))
                PlanCmd.RemindSlot -> s.out.plans.slot?.let { sl ->
                    val at = sl.from - 10 * 60_000L
                    if (at > System.currentTimeMillis()) {
                        Out.setPref("t3.remind", at.toString())
                        Out.setPref("t3.words", BestSlot.words(sl, zone))
                        armSlot(a, at)
                        Out.set { it.copy(plans = it.plans.copy(remindAt = at)) }
                    }
                }
                PlanCmd.CancelSlot -> cancelSlot(a)
                is PlanCmd.MakePromise -> {
                    val date = LocalDate.now(zone).plusDays(1)
                    val all = Promises.make(Out.state.plans.promises, Promise(date, p.kind, p.min, System.currentTimeMillis()))
                    Out.set { it.copy(plans = it.plans.copy(promises = all)) }
                    io.execute { writeLines(a, "promises.csv", all.map { it.line() }) }
                }
                PlanCmd.DropPromise -> {
                    val date = LocalDate.now(zone).plusDays(1)
                    val all = Out.state.plans.promises.filterNot { it.date == date && it.kept == null }
                    Out.set { it.copy(plans = it.plans.copy(promises = all)) }
                    io.execute { writeLines(a, "promises.csv", all.map { it.line() }) }
                }
            }
            else -> {}
        }
    }

    override fun open(app: Context, action: String?, data: Uri?): Boolean {
        if (action != OPEN) return false
        try { NotificationManagerCompat.from(app).cancel(ID_ONE); NotificationManagerCompat.from(app).cancel(ID_SLOT) } catch (_: Exception) {}
        Engine.get(app).goScreen(0, null)
        return true
    }

    override fun alarm(app: Context, i: Intent): Boolean {
        when (i.action) {
            ONE -> { sendOne(app, i.getBooleanExtra("retry", false)); return true }
            SLOT -> { postSlot(app); return true }
        }
        return false
    }

    // ---------------------------------------------------------------- O5

    private fun trackTests(now: Long, s: UiState) {
        val d = LocalDate.now(zone)
        if (testDay != d) { tests.clear(); testDay = d }
        if (s.lab.running) { if (testFrom == null) testFrom = now }
        else testFrom?.let { tests += it to now; testFrom = null }
    }

    private fun scanSpikes(a: Context, s: UiState) {
        val hd = s.heartToday ?: return
        val now = System.currentTimeMillis()
        val running = testFrom?.let { listOf(it to now) }.orEmpty()
        val seen = tests.toList() + running
        io.execute {
            try {
                val today = hd.date
                val secs = hd.secs?.let { b -> IntArray(b.size) { b[it].toInt() and 0xFF } }
                val upToSec = ((now - hd.startMs) / 1000L).toInt()
                val found = (secs?.let { Spikes.fromSeconds(hd.startMs, it, min(upToSec, it.size)) } ?: emptyList()) +
                    Spikes.fromMinutes(hd.startMs, hd.bpm, hd.upTo)
                val kept = Out.state.plans.spikes
                val merged = Spikes.merge(kept, found, today, zone)
                val needs = merged.any { it.phone == null && it.t >= hd.startMs }
                val ctx = if (needs) spikeCtx(a, s, hd, seen) else null
                val out = if (ctx == null) merged else merged.map { sp -> if (sp.phone == null && sp.t >= hd.startMs) sp.copy(phone = Spikes.label(sp, ctx)) else sp }
                if (out != kept) {
                    writeLines(a, "spikes.csv", out.map { it.line() })
                    main.post { Out.set { it.copy(plans = it.plans.copy(spikes = out)) } }
                }
            } catch (_: Exception) {}
        }
    }

    private fun spikeCtx(a: Context, s: UiState, hd: HeartDay, tests: List<Pair<Long, Long>>): SpikeCtx {
        val start = hd.startMs
        // 5.2 V10 (B11): the merged heart day and its lanes run from the day's end to the next
        val end = DayClock.startMs(hd.date.plusDays(1), zone)
        val lanes = try { Engine.get(a).heartDays.lanes(hd.date) } catch (_: Exception) { null }
        val arrivals = (lanes?.places.orEmpty().filter { it.name != null }.map { it.fromMs } +
            s.trail.day?.takeIf { it.date == hd.date }?.stops.orEmpty().map { it.from }).filter { it > start }
        val circuits = s.burn.runs.map { it.start to it.end } + listOfNotNull(s.burn.live?.let { it.startedAt to System.currentTimeMillis() })
        val events = if (calendarAllowed(a)) try { MeetCalm.events(a, start, end).map { it.start to it.end } } catch (_: Exception) { emptyList() } else emptyList()
        val apps = if (usageAccess(a)) appsInFront(a, start, min(end, System.currentTimeMillis())) else emptyList()
        // 5.2 B5 (O5): the day's climbs up stairs from T14 (Lift or stairs), as GaugesWork last read them
        val climbs = s.out.gauges.res?.climbs?.climbs.orEmpty().filter { it.kind == ClimbKind.STAIRS && it.t1 >= start && it.t0 < end }.map { it.t0 to it.t1 }
        return SpikeCtx(
            dayStart = start, steps = lanes?.steps, floors = lanes?.floors, acts = lanes?.acts.orEmpty(), circuits = circuits, tests = tests,
            calls = s.phone.calls.map { it.first.from to it.first.to }, events = events, arrivals = arrivals, apps = apps, climbs = climbs,
        )
    }

    private fun appsInFront(a: Context, from: Long, to: Long): List<Triple<Long, Long, String>> {
        val ev = ArrayList<UseEv>()
        try {
            val q = (a.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(from, to)
            val e = UsageEvents.Event()
            while (q.hasNextEvent()) {
                q.getNextEvent(e)
                if (e.eventType == 1 || e.eventType == 2 || e.eventType == 16) ev += UseEv(e.timeStamp, e.eventType, e.packageName ?: "")
            }
        } catch (_: Exception) { return emptyList() }
        val pm = a.packageManager
        val names = HashMap<String, String>()
        fun name(pkg: String) = names.getOrPut(pkg) {
            try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { PhoneMath.prettyApp(pkg) }
        }
        return PhoneMath.appSpans(ev).filter { it.what != a.packageName && it.what.isNotEmpty() }.map { Triple(it.from, it.to, name(it.what)) }
    }

    // ---------------------------------------------------------------- S4 and U4

    private fun days(a: Context, s: UiState) {
        if (daysBusy) return
        daysBusy = true
        lastDays = System.currentTimeMillis()
        io.execute {
            try {
                val e = Engine.get(a)
                // 5.2 V10 (B11): the days you lived (their minutes joined from the two calendar days, as the lanes are)
                val today = DayClock.dayOf(Instant.now(), zone)
                val from = today.minusDays(DaysSince.LOOK_DAYS - 1L)
                val recs = e.dayRecs().associateBy { it.date }
                val cal = try { e.minutesRange(from, today.plusDays(1)) } catch (_: Exception) { emptyMap() }
                val z = s.zones
                val runsBy = s.burn.runs.groupBy { DayClock.dayOfMs(it.start, zone) }
                val days = (0 until DaysSince.LOOK_DAYS).map { from.plusDays(it.toLong()) }.mapNotNull { d ->
                    sinceDay(e, s, d, today, recs[d], DayClock.lived(d, zone, { c -> cal[c] }), z, runsBy[d]?.size ?: 0)
                }
                val st = Out.state
                val limits = SinceKind.entries.associateWith { PlanKeys.sinceLimit(st, it) }
                val since = DaysSince.compute(days, today, limits)
                val cfg = PlanKeys.floor(st)
                val todaySteps = s.history?.takeIf { DayClock.dayOf(it.readAt, zone) == today }?.steps?.toInt()
                val floor = (61 downTo 0).map { today.minusDays(it.toLong()) }.map { d ->
                    val steps = if (d == today) (todaySteps ?: recs[d]?.steps) else recs[d]?.steps
                    Floor.day(d, today, steps, runsBy[d]?.size ?: 0, recs[d]?.night?.inBed, cfg)
                }
                main.post { Out.set { it.copy(plans = it.plans.copy(since = since, sinceLooked = since.firstOrNull()?.looked ?: 0, floor = floor)) } }
            } catch (_: Exception) {
            } finally { daysBusy = false }
        }
    }

    /** One day's S4 facts: zone minutes from the band's minutes, workouts from the activity lane, circuits, the night. */
    private fun sinceDay(e: Engine, s: UiState, d: LocalDate, today: LocalDate, rec: DayRec?, m: Minutes?, z: Zones?, circuits: Int): SinceDay? {
        val key = Triple(d, z, DayClock.endMin) // 5.2 V10: a change of the day's end reads the days again
        if (d.isBefore(today)) synchronized(sinceCache) { sinceCache[key] }?.let { return it.copy(circuits = circuits) }
        val pm: List<Int?> = if (d == today) s.heartToday?.takeIf { it.date == today }?.perMinute() ?: m?.hr?.map { it.takeIf { v -> v > 0 } }.orEmpty()
            else m?.hr?.map { it.takeIf { v -> v > 0 } }.orEmpty()
        val worn = pm.count { it != null }
        val zm = if (z != null && worn >= 60) Zones.minutes(pm, z) else null
        val lanes = try { e.heartDays.lanes(d) } catch (_: Exception) { null }
        val dayStart = DayClock.startMs(d, zone)
        val works = lanes?.acts.orEmpty().mapNotNull { act ->
            when (act.src) {
                ActSrc.SESSION -> {
                    val i0 = ((act.fromMs - dayStart) / 60_000L).toInt().coerceIn(0, pm.size)
                    val i1 = ((act.toMs - dayStart) / 60_000L).toInt().coerceIn(i0, pm.size)
                    val avg = pm.subList(i0, i1).filterNotNull().takeIf { it.size >= 5 }?.average()?.roundToInt()
                    SinceWork(act.name, act.minutes, avg?.let { b -> z?.zoneOf(b) })
                }
                ActSrc.PHONE -> if (act.name == "Walk") SinceWork("Walk", act.minutes, null, phone = true) else null
                ActSrc.RECORDED -> null
            }
        }
        val out = SinceDay(d, zm?.let { it[4] + it[5] }, zm?.let { it[2] + it[3] + it[4] + it[5] }, worn, works, circuits, rec?.night?.asleep)
        if (rec == null && worn == 0 && works.isEmpty() && circuits == 0) return null
        if (d.isBefore(today)) synchronized(sinceCache) { sinceCache[key] = out }
        return out
    }

    // ---------------------------------------------------------------- S6

    private fun today(w: WxDay): Boolean = w.hours.firstOrNull()?.let { Instant.ofEpochMilli(it.t + 6 * 3_600_000L).atZone(zone).toLocalDate() == LocalDate.now(zone) } ?: false

    /** Keep the rounded place of a fresh fix while the forecast is on (so it works later without one). */
    private fun keepPlace(s: UiState) {
        val la = s.lat ?: return
        val lo = s.lon ?: return
        val v = BestHour.round(la) + "," + BestHour.round(lo)
        if (Out.pref(PlanKeys.S6_PLACE) != v) Out.setPref(PlanKeys.S6_PLACE, v)
    }

    /** The place for the forecast, rounded to 2 decimals: a fix now, the one kept, or the phone's last known one. */
    @SuppressLint("MissingPermission") // checked first
    private fun placeOf(a: Context, s: UiState): Pair<Double, Double>? {
        fun r(v: Double) = BestHour.round(v).toDouble()
        if (s.lat != null && s.lon != null) return r(s.lat) to r(s.lon)
        Out.pref(PlanKeys.S6_PLACE)?.split(',')?.let { p -> val la = p.getOrNull(0)?.toDoubleOrNull(); val lo = p.getOrNull(1)?.toDoubleOrNull(); if (la != null && lo != null) return la to lo }
        val fine = a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = a.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        return try {
            val lm = a.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.getProviders(true).mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (_: Exception) { null } }.maxByOrNull { it.time }
                ?.let { r(it.latitude) to r(it.longitude) }
        } catch (_: Exception) { null }
    }

    private fun fetchWx(a: Context, s: UiState) {
        if (wxBusy) return
        val place = placeOf(a, s)
        if (place == null) { Out.set { it.copy(plans = it.plans.copy(place = false)) }; return }
        wxBusy = true
        lastWxTry = System.currentTimeMillis()
        Out.set { it.copy(plans = it.plans.copy(place = true, wxBusy = true)) }
        io.execute {
            val (lat, lon) = place
            fun get(u: String): String? = try {
                // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
                if (!NetGate.note("Forecast", u, "GET", "User-Agent header: AirLive")) null else (URL(u).openConnection() as HttpURLConnection).run {
                    connectTimeout = 8_000; readTimeout = 8_000
                    setRequestProperty("User-Agent", "AirLive")
                    if (responseCode == 200) inputStream.bufferedReader().readText() else null
                }
            } catch (_: Exception) { null }
            val day = BestHour.parse(get(BestHour.url(lat, lon)), get(BestHour.airUrl(lat, lon)), System.currentTimeMillis(), lat, lon)
            if (day != null) try { file(a, "forecast.txt").apply { parentFile?.mkdirs() }.zWrite(day.text()) } catch (_: Exception) {}
            main.post {
                wxBusy = false
                Out.set { it.copy(plans = it.plans.copy(
                    wx = day ?: it.plans.wx, wxBusy = false,
                    wxError = if (day == null) PlansText.WX_ERROR else null,
                )) }
                if (Out.on(PlanKeys.T3_ON)) slot(a)
            }
        }
    }

    // ---------------------------------------------------------------- T3

    private fun slot(a: Context) {
        lastSlot = System.currentTimeMillis()
        val st = Out.state
        val s = Out.ui()
        io.execute {
            try {
                val now = System.currentTimeMillis()
                val today = LocalDate.now(zone)
                val cal = calendarAllowed(a)
                val end = today.atStartOfDay(zone).plusHours(BestHour.LAST.toLong()).toInstant().toEpochMilli()
                val from = now + 15 * 60_000L
                val wx = st.plans.wx?.takeIf { st.on(PlanKeys.S6_ON) && today(it) }
                val sun = s.trail.sun.firstOrNull { it.date == today }
                val rise = wx?.sunrise ?: sun?.rise
                val set = wx?.sunset ?: sun?.set
                var slot: Slot? = null
                val none: String? = when {
                    !cal -> "Allow the calendar so Air Live can find a free half hour."
                    from + BestSlot.MIN_MIN * 60_000L > end -> "Today's slots are over (they end at 21:00)."
                    else -> {
                        val events = MeetCalm.events(a, today.atStartOfDay(zone).toInstant().toEpochMilli(), end).map { it.start to it.end }
                        val gaps = BestSlot.gaps(events, from, end)
                        slot = BestSlot.pick(gaps, wx, PlanKeys.limits(st), rise, set)
                        when {
                            slot != null -> null
                            gaps.isEmpty() -> "No free 30 minutes left in your calendar today."
                            wx != null -> "No free half hour in daylight inside your limits today."
                            else -> "No free half hour in daylight today."
                        }
                    }
                }
                main.post { Out.set { it.copy(plans = it.plans.copy(slot = slot, slotNone = none, calendar = cal)) } }
            } catch (_: Exception) {}
        }
    }

    private fun armSlot(a: Context, at: Long) {
        val am = a.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = bcast(a, RC_SLOT, SLOT)
        try {
            if (PingDroid.canExact(a)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (_: SecurityException) {
            try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) } catch (_: Exception) {}
        }
    }

    private fun cancelSlot(a: Context) {
        try { (a.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(bcast(a, RC_SLOT, SLOT)) } catch (_: Exception) {}
        Out.setPref("t3.remind", null)
        Out.setPref("t3.words", null)
        Out.set { it.copy(plans = it.plans.copy(remindAt = null)) }
    }

    private fun postSlot(a: Context) {
        val words = Out.pref("t3.words") ?: return
        Out.setPref("t3.remind", null)
        Out.set { it.copy(plans = it.plans.copy(remindAt = null)) }
        post(a, ID_SLOT, CH_SLOT, "Your walk slot starts in 10 minutes", words)
    }

    // ---------------------------------------------------------------- U3

    private fun checkPromises(a: Context, s: UiState) {
        val list = Out.state.plans.promises
        if (list.none { it.kept == null }) { if (Out.state.plans.promiseWhy != null) Out.set { it.copy(plans = it.plans.copy(promiseWhy = null)) }; return }
        io.execute {
            try {
                val e = Engine.get(a)
                val now = System.currentTimeMillis()
                val today = LocalDate.now(zone)
                var why: String? = null
                val recs by lazy { e.dayRecs().associateBy { it.date } }
                val out = list.map { p ->
                    if (p.kept != null) return@map p
                    val r = when (p.kind) {
                        PromiseKind.WALK -> {
                            val dayStart = p.date.atStartOfDay(zone).toInstant().toEpochMilli()
                            val (steps, to) = if (p.date == today) {
                                val l = try { e.heartDays.lanes(today) } catch (_: Exception) { null }
                                l?.steps to l?.stepsTo
                            } else {
                                val m = try { e.minutesRange(p.date, p.date)[p.date] } catch (_: Exception) { null }
                                m?.steps to m?.let { p.date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() }
                            }
                            Promises.checkWalk(p, steps, to, dayStart, now, zone)
                        }
                        PromiseKind.CIRCUIT -> Promises.checkCircuit(p, s.burn.runs.map { it.start }, now, zone)
                        PromiseKind.BED -> Promises.checkBed(p, recs[p.date.plusDays(1)]?.night, now, zone)
                    }
                    when (r) {
                        is PromiseCheck.Done -> p.copy(kept = r.kept, detail = r.detail)
                        is PromiseCheck.Wait -> { if (p.date == today || (p.kind == PromiseKind.BED && p.date == today.minusDays(1))) why = r.why; p }
                    }
                }
                if (out != list) writeLines(a, "promises.csv", out.map { it.line() })
                main.post { Out.set { it.copy(plans = it.plans.copy(promises = out, promiseWhy = why)) } }
            } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- U10

    private fun armOne(a: Context, at: Long? = null, retry: Boolean = false) {
        val am = a.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = bcast(a, if (retry) RC_ONE_RETRY else RC_ONE, ONE, retry)
        try {
            if (!Out.on(PlanKeys.U10_ON)) { am.cancel(pi); return }
            val t = at ?: OneADayRules.nextAt(System.currentTimeMillis(), Out.state.int(PlanKeys.U10_AT, PlanKeys.U10_DEFAULT), zone)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        } catch (_: Exception) {}
    }

    /** The one notification of the day: a data fix first, then today's promise, then the headline. */
    private fun sendOne(a: Context, retry: Boolean) {
        Out.ensure(a)
        if (!Out.on(PlanKeys.U10_ON)) return
        armOne(a) // tomorrow's
        val e = Engine.get(a)
        val s = e.ui
        val now = System.currentTimeMillis()
        // the app was closed: its numbers load first, then one more try 2 minutes later
        if (s.ins == null && !retry) { armOne(a, now + 2 * 60_000L, retry = true); return }
        val today = LocalDate.now(zone)
        val alert = try { dataAlert(s, now) } catch (_: Exception) { null }
        val prom = Out.state.plans.promises.firstOrNull { it.date == today && it.kept == null && Promises.at(it, zone) > now }?.let { "Today's promise: ${it.words}." }
        val head = try { todayHeadline(s, now)?.first } catch (_: Exception) { null }
        val pick = OneADayRules.pick(alert, prom, head)
        val clock = Fmt.clock(Instant.ofEpochMilli(now).atZone(zone).toLocalTime())
        val sent = if (pick == null) "$clock · nothing worth a notification" else "$clock · ${pick.first}: ${pick.second}"
        Out.setPref("u10.sent", sent)
        Out.set { it.copy(plans = it.plans.copy(sent = sent)) }
        if (pick != null) post(a, ID_ONE, CH_ONE, pick.first, pick.second)
    }

    // ---------------------------------------------------------------- shared

    private fun channels(a: Context) {
        val nm = NotificationManagerCompat.from(a)
        nm.createNotificationChannel(NotificationChannelCompat.Builder(CH_ONE, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName("One notification a day").setDescription("When One notification a day is on: the one most useful line, at the time you pick").build())
        nm.createNotificationChannel(NotificationChannelCompat.Builder(CH_SLOT, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName("Best slot reminders").setDescription("10 minutes before the walk slot you asked to be reminded of").build())
    }

    private fun canPost(a: Context) = NotificationManagerCompat.from(a).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(a: Context, id: Int, ch: String, title: String, text: String) {
        if (!canPost(a)) return
        if (OneADay.held(a, ch)) return
        val pi = PendingIntent.getActivity(a, RC_OPEN,
            Intent(a, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(a, ch).setSmallIcon(R.drawable.ic_still).setColor(0xFFECE4D4.toInt())
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(pi).setAutoCancel(true).build()
        try { NotificationManagerCompat.from(a).notify(id, n) } catch (_: SecurityException) {}
    }

    private fun bcast(a: Context, code: Int, action: String, retry: Boolean = false): PendingIntent =
        PendingIntent.getBroadcast(a, code, Daily.intent(a, action).putExtra("retry", retry), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun ask(a: Context, perms: Array<String>) {
        try { Engine.get(a).hostAskPerms(perms) } catch (_: Exception) {}
    }

    private fun calendarAllowed(a: Context) = a.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun file(a: Context, name: String) = File(a.filesDir, "plans/$name")

    private fun readLines(a: Context, name: String): List<String> =
        try { file(a, name).takeIf { it.exists() }?.zLines().orEmpty() } catch (_: Exception) { emptyList() }

    private fun writeLines(a: Context, name: String, lines: List<String>) {
        try {
            val f = file(a, name)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, (lines.joinToString("") { it + "\n" }).toByteArray(), tmp)
        } catch (_: Exception) {}
    }
}

/** U10: the one-notification-a-day gate every counted reminder passes (PingDroid, Nudges, the tilt guard, 4.5's own). */
object OneADay {
    /** True = do not post on [channel] now (the mode is on and the channel counts; or 4.14 W5 demo mode is on: no real
     *  number in a notification then, the wake alarm and medicine reminders excepted). */
    fun held(ctx: Context, channel: String?): Boolean = try {
        Out.ensure(ctx)
        OneADayRules.held(Out.on(PlanKeys.U10_ON), channel) || Demo.holds(channel)
    } catch (_: Exception) { false }
}
