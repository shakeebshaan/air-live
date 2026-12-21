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
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.8 fork M, the Android side: the part on the outside hub, the background reads (the band's calorie blocks through
 * Health Connect, the band's minutes and days kept by the app, the weather readings D14 kept, Android's screen on / off
 * and lock-screen events with Usage access, the phone's step counter readings) and R11's 18:00 nudge. Nothing leaves the
 * phone; only the files under filesDir/price are written.
 */
object PricePart : OutPart {
    const val GAP = "app.small.airlive.x48.price.gap"
    private const val CH_GAP = "gap"
    private const val ID_GAP = 4871
    private const val RC_GAP = 4872
    private const val RC_OPEN = 4873
    private const val OPEN = "app.small.airlive.x48.price.open"

    private var app: Context? = null
    private var lastKey: Any? = null
    private var lastAt = 0L
    private var fullAt = 0L

    override fun init(app: Context) {
        this.app = app
        // round 7 C-137: a pin saved before round 6 (no day) gets today's day, once (the prefs are read before the parts start)
        PinGoal.firstLoad(Out::pref, DayClock.today(java.time.Clock.systemDefaultZone())).forEach { (k, v) -> Out.setPref(k, v) }
        val d = PriceFiles.dir(app)
        val goals = PriceGoalWeek.parseAll(PriceFiles.read(d, "goals.csv"))
        val burns = PriceFiles.read(d, "burn.csv").lineSequence().mapNotNull { PriceDayBurn.parse(it) }.toList()
        val st = PriceFiles.read(d, "stretches.csv").lineSequence().mapNotNull { PriceStretch.parse(it) }.toList()
        val prices = if (st.isEmpty()) null else PriceMath.prices(st, System.currentTimeMillis())
        Out.set { it.copy(price = it.price.copy(ready = true, goals = goals, burns = burns, prices = prices, stretches = st.size)) }
        arm(app)
    }

    /** Works everything out again (off the main thread) when the days changed, at most once a minute, and every 15 minutes for today's burn. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        lastAt = now
        val key = listOf(s.ins?.today, s.ins?.year?.size, s.ins?.year?.lastOrNull(), s.burn.runs.size, s.zones, s.out.tags.tags.size, s.out.read.screen.size, s.history?.workouts?.size)
        if (key == lastKey && now - fullAt < 15 * 60_000L) return
        lastKey = key
        fullAt = now
        val a = app ?: return
        PriceWork.start(a, s)
    }

    override fun cmd(c: OutCmd) {
        when (c) {
            is OutCmd.Switch -> if (c.key == PriceKeys.R11_NUDGE) app?.let { arm(it) }
            is OutCmd.Pref -> if (c.key == PriceKeys.R11_NUDGE) app?.let { arm(it) }
            is OutCmd.Price -> when (c.c) {
                PriceCmd.Cleared -> { lastKey = null; Out.set { it.copy(price = PriceUi(true)) } }
            }
            else -> {}
        }
    }

    override fun open(app: Context, action: String?, data: android.net.Uri?): Boolean {
        if (action != OPEN) return false
        try { NotificationManagerCompat.from(app).cancel(ID_GAP) } catch (_: Exception) {}
        Engine.get(app).goScreen(2, "calories")
        return true
    }

    override fun alarm(app: Context, i: Intent): Boolean {
        if (i.action != GAP) return false
        fire(app)
        return true
    }

    // ---------------------------------------------------------------- R11's 18:00 nudge

    private fun bcast(a: Context): PendingIntent =
        PendingIntent.getBroadcast(a, RC_GAP, Daily.intent(a, GAP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The next 18:00 while the nudge is on (inexact: Android may move it by a few minutes); cancelled when off. */
    private fun arm(a: Context) {
        val am = a.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = bcast(a)
        try {
            if (!Out.on(PriceKeys.R11_NUDGE)) { am.cancel(pi); return }
            val zone = ZoneId.systemDefault()
            val now = System.currentTimeMillis()
            val d = LocalDate.now(zone)
            // C-50 f: FROM_HOUR on the wall clock (midnight plus N hours is an hour off on a clock-change day)
            var t = WallClock.at(d, PriceGapMath.FROM_HOUR * 60, zone)
            if (t <= now) t = WallClock.at(d.plusDays(1), PriceGapMath.FROM_HOUR * 60, zone)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        } catch (_: Exception) {}
    }

    /** 18:00: posts "Close today's gap" when a gap is set, today's eating is logged and the pace falls short. */
    private fun fire(a: Context) {
        Out.ensure(a)
        arm(a) // tomorrow's
        if (!Out.on(PriceKeys.R11_NUDGE)) return
        val s = try { Engine.get(a).ui } catch (_: Exception) { return }
        val p = Out.state.price
        val today = DayClock.today(java.time.Clock.systemDefaultZone()) // round 5: the day you live; one burned-today number (P-78)
        val g = PriceGapMath.now(PriceGapMath.todayBurn(s.copy(out = Out.state), today, ZoneId.systemDefault()), p.burns, today, s.burn.ins?.food?.today?.eaten,
            Out.state.int(PriceKeys.R11_GAP, 0).takeIf { it > 0 }, p.prices?.firstOrNull { it.kind == PriceKind.WALK10 }) ?: return
        if ((g.short ?: 0.0) <= 0) return
        post(a, "Close today's gap", PriceGapMath.sentence(g))
    }

    private fun canPost(a: Context) = NotificationManagerCompat.from(a).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(a: Context, title: String, text: String) {
        if (!canPost(a) || OneADay.held(a, CH_GAP) || Demo.holds(CH_GAP)) return
        NotificationManagerCompat.from(a).createNotificationChannel(NotificationChannelCompat.Builder(CH_GAP, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName("Close today's gap").setDescription("At 18:00 when you switch it on: today's burn against the gap you set, and the walk that closes it").build())
        val pi = PendingIntent.getActivity(a, RC_OPEN,
            Intent(a, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(a, CH_GAP).setSmallIcon(R.drawable.ic_still).setColor(0xFFECE4D4.toInt())
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(pi).setAutoCancel(true).build()
        try { NotificationManagerCompat.from(a).notify(ID_GAP, n) } catch (_: SecurityException) {}
    }
}

/** The part's files, under filesDir/price, written whole through a temporary file. */
internal object PriceFiles {
    fun dir(a: Context): File = File(a.filesDir, "price")

    fun read(d: File, name: String): String = try { File(d, name).takeIf { it.exists() }?.zText().orEmpty() } catch (_: Exception) { "" }

    fun write(d: File, name: String, text: String) {
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }
}

/** The background run: one at a time on its own low-priority thread; a run asked for while one is going follows it. */
object PriceWork {
    /** Band minutes read for the day numbers (U6, U7 eight weeks, T7). */
    private const val STAT_DAYS = 63L
    /** The calorie blocks are read in pieces of this many days. */
    private const val CHUNK = 10L
    /** The burn by the hour is kept this many days. */
    private const val BURN_DAYS = 15L

    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "price-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)

    fun start(a: Context, s: UiState) {
        if (!busy.compareAndSet(false, true)) { again.set(true); return }
        pool.execute {
            try {
                var st = s
                do {
                    again.set(false)
                    try { run(a, st) } catch (_: Exception) {}
                    st = Out.ui()
                } while (again.get())
            } finally {
                busy.set(false)
            }
        }
    }

    private fun run(a: Context, s: UiState) {
        val eng = Engine.peek() ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val dir = PriceFiles.dir(a)
        val recs = try { eng.dayRecs() } catch (_: Exception) { s.ins?.year.orEmpty() }
        val byDate = recs.associateBy { it.date }
        val mins = try { eng.minutesRange(today.minusDays(STAT_DAYS), today) } catch (_: Exception) { emptyMap() }
        val skip = s.out.tags.tags.keys
        val zones = s.zones

        // U6 / U7 / T7: the band's day numbers
        val stats = mins.entries.sortedBy { it.key }.map { (d, m) ->
            val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val upto = if (d == today) ((now - start) / 60_000L).toInt() + 1 else m.size
            PriceDayStats.of(d, m, zones, PriceDayStats.sleepSkip(d, start, byDate), upto)
        }
        val strength = (s.burn.runs.map { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() } +
            s.history?.workouts.orEmpty().filter { PriceGuide.strengthName(it.type) || PriceGuide.strengthName(it.title.orEmpty()) }.map { it.start.atZone(zone).toLocalDate() }).toSet()

        // R8 / R11: the band's calorie blocks, read for the days not done yet (and always today)
        val kcal = calories(a, eng, dir, s, byDate, mins, zone, today, now)

        // T6: the weather readings D14 kept, joined to the band's steps
        val wxSamples = try { File(a.filesDir, "weather.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Wx::parse).orEmpty() } catch (_: Exception) { emptyList() }
        val kinds = PriceWxSteps.kinds(wxSamples, zone)
        val steps = recs.mapNotNull { r -> r.steps?.let { r.date to it } }.toMap()
        val wx = if (kinds.isEmpty()) null else PriceWxSteps.rows(kinds, steps, skip, today)

        // T7 / T8: screen time (Usage access only)
        val sit = stats.associate { it.date to it.sit }
        val screenDays = PriceScreenSteps.days(s.out.read.screen, byDate, sit)
        val link = PriceScreenSteps.link(screenDays, skip)
        var idle: List<PriceIdleHour>? = null
        var look: List<PriceLookDay>? = null
        var lockSeen = true
        if (usageAccess(a)) {
            val ev = events(a, now - 8 * 86_400_000L, now)
            if (ev != null) {
                val screenOn = PhoneMath.screenOn(ev.filter { it.type == 15 || it.type == 16 }, now).map { it.from to it.to }
                val (open, keyguard) = PriceLook.spans(ev, now)
                lockSeen = keyguard
                val dates = (6L downTo 0L).map { today.minusDays(it) }
                idle = PriceScreenSteps.idle(screenOn, mins, zone, dates)
                val phone = eng.phoneCounter()
                look = dates.mapNotNull { d ->
                    val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
                    val n = Minutes.minutesIn(d, zone)
                    val end = start + n * 60_000L
                    PriceLook.day(d, start, n, open, mins[d], phone.filter { it.t in (start - PriceLook.JOIN_MS)..(end + PriceLook.JOIN_MS) }, byDate[d]?.steps)
                }
            }
        }

        // U6: this Monday's goals, once
        var goals = PriceGoalWeek.parseAll(PriceFiles.read(dir, "goals.csv"))
        val mon = PriceGoals.monday(today)
        if (goals.none { it.monday == mon }) {
            val last = goals.filter { it.monday.isBefore(mon) }.maxByOrNull { it.monday }
            val stepW = PriceGoals.window(mon, skip) { d -> byDate[d]?.steps?.takeIf { it > 0 } }
            val statBy = stats.associateBy { it.date }
            val actW = PriceGoals.window(mon, skip) { d -> statBy[d]?.takeIf { it.worn >= PriceGoals.WORN }?.active }
            val own = Out.state.pref(PlanKeys.U4_STEPS)?.toIntOrNull()
            goals = (goals + PriceGoals.next(mon, last, stepW, actW, PriceGoals.floor(own))).sortedBy { it.monday }.takeLast(60)
            PriceFiles.write(dir, "goals.csv", goals.joinToString("") { it.line() + "\n" })
        }

        Out.set {
            it.copy(price = it.price.copy(
                ready = true, prices = kcal?.prices ?: it.price.prices, stretches = kcal?.stretches ?: it.price.stretches,
                floors = kcal?.floors ?: it.price.floors, climbs = kcal?.climbs ?: it.price.climbs, noKcal = kcal == null && it.price.prices == null,
                burns = kcal?.burns ?: it.price.burns, wx = wx, wxDays = kinds.size,
                screen = screenDays, link = link, idle = idle, look = look, lockSeen = lockSeen,
                goals = goals, stats = stats, strength = strength, zones = zones != null,
            ))
        }
    }

    private class Kcal(val prices: List<Price>, val stretches: Int, val floors: Boolean, val burns: List<PriceDayBurn>, val climbs: Boolean)

    /** 5.2 B5: the stretches were worked out with T14's climbs; a store from before reads its days once more. */
    private const val CLIMBS_VER = "b5"

    /**
     * Reads the band's calorie blocks from the day after the last finished one (at most [PriceMath.DAYS] back) to today,
     * keeps the stretches (60 days) and the burn by the hour (15 days); null = Health Connect could not be read.
     */
    private fun calories(
        a: Context, eng: Engine, dir: File, s: UiState, byDate: Map<LocalDate, DayRec>, mins: Map<LocalDate, Minutes>,
        zone: ZoneId, today: LocalDate, now: Long,
    ): Kcal? {
        // 5.2 B5: the first run with climbs reads the last 60 days again, so days before it get their stairs too
        val fresh = PriceFiles.read(dir, "ver.txt").trim() != CLIMBS_VER
        val doneTo = if (fresh) null else runCatching { LocalDate.parse(PriceFiles.read(dir, "done.txt").trim()) }.getOrNull()
        val cut0 = now - PriceMath.DAYS * 86_400_000L
        val stairs = GaugesFiles.lines(File(a.filesDir, "gauges"), GaugesFiles.CLIMBS).mapNotNull(Climb::parse)
            .filter { it.kind == ClimbKind.STAIRS && it.t0 >= cut0 - 86_400_000L }.map { Triple(it.t0, it.t1, it.riseM) }
        var kept = PriceFiles.read(dir, "stretches.csv").lineSequence().mapNotNull { PriceStretch.parse(it) }.toList()
        var burns = PriceFiles.read(dir, "burn.csv").lineSequence().mapNotNull { PriceDayBurn.parse(it) }.toList()
        val from = maxOf(today.minusDays(PriceMath.DAYS), doneTo?.plusDays(1) ?: today.minusDays(PriceMath.DAYS))
        var floors = PriceFiles.read(dir, "floors.txt").trim() == "1"
        var d = from
        var lastDone = doneTo
        var readAny = false
        while (!d.isAfter(today)) {
            val end = minOf(today, d.plusDays(CHUNK - 1))
            val rows = try {
                kotlinx.coroutines.runBlocking {
                    eng.bandKcal(d.atStartOfDay(zone).toInstant(), end.plusDays(1).atStartOfDay(zone).toInstant())
                }
            } catch (_: Exception) { null } ?: break
            readAny = true
            var x = d
            while (!x.isAfter(end)) {
                val start = x.atStartOfDay(zone).toInstant().toEpochMilli()
                val n = Minutes.minutesIn(x, zone)
                val stop = start + n * 60_000L
                val day = rows.filter { it.end.toEpochMilli() > start && it.start.toEpochMilli() < stop }
                val act = day.filter { it.kind == Kind.ACTIVE_KCAL }.takeIf { it.isNotEmpty() }?.let { PriceMath.perMinute(it, start, n) }
                val tot = day.filter { it.kind == Kind.TOTAL_KCAL }.takeIf { it.isNotEmpty() }?.let { PriceMath.perMinute(it, start, n) }
                val fl = day.filter { it.kind == Kind.FLOORS }.takeIf { it.isNotEmpty() }?.let { PriceMath.perMinute(it, start, n) }
                if (fl != null) floors = true
                val rec = byDate[x]
                val mps = rec?.let { r -> val st = r.steps; val dm = r.distM; if (st != null && st > 500 && dm != null && dm > 0) dm / st else null }
                val runs = s.burn.runs.filter { it.start >= start && it.end <= stop }.map { it.start to it.end }
                val st = PriceMath.stretches(start, act, mins[x]?.steps, fl, mps, runs, stairs.filter { it.first >= start && it.first < stop })
                kept = kept.filter { it.start !in start until stop } + st
                if (tot != null) burns = burns.filter { it.date != x } + PriceGapMath.dayBurn(x, tot)
                if (x.isBefore(today)) lastDone = x
                x = x.plusDays(1)
            }
            d = end.plusDays(1)
        }
        if (!readAny && kept.isEmpty()) return null
        val cut = now - PriceMath.DAYS * 86_400_000L
        kept = kept.filter { it.start >= cut }.sortedBy { it.start }
        burns = burns.filter { !it.date.isBefore(today.minusDays(BURN_DAYS)) }.sortedBy { it.date }
        if (readAny) {
            PriceFiles.write(dir, "stretches.csv", kept.joinToString("") { it.line() + "\n" })
            PriceFiles.write(dir, "burn.csv", burns.joinToString("") { it.line() + "\n" })
            lastDone?.let { PriceFiles.write(dir, "done.txt", it.toString()) }
            PriceFiles.write(dir, "floors.txt", if (floors) "1" else "0")
            if (fresh && lastDone != null) PriceFiles.write(dir, "ver.txt", CLIMBS_VER)
        }
        return Kcal(PriceMath.prices(kept, now), kept.size, floors, burns, stairs.any { it.first >= cut0 })
    }

    /** Screen on / off and lock-screen events since [from] (null = they could not be read). */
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
