package app.small.airlive

import android.content.Context
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Air Live 4.14 fork E: W5 demo mode. One switch ("w5.demo", off until switched on) shows the whole app on a year of
 * made-up data under a Sample banner, for showing it to someone, for screenshots and for the open-source page.
 *
 * Pure here (no android.* in the logic). [DemoYear] makes a deterministic year of invented band days from fixed formulas
 * and an integer hash of the date (the same date always gives the same numbers): every day minute by minute (heart rate
 * with its low and high, steps), nights with stages, naps, a run most third days, walks to work, an off spell every two
 * months, six days with the band away (a gap, never filled in), weigh-ins on Mondays, recordings on an invented loop and
 * places named only Home and Work, with the made-up towns "Testville" and "Sample Bay", around an invented spot at sea.
 * [Demo.build] runs it through the app's own code: DayMath (wear, beats, stress, walks), Insights.historyPoint (the
 * back-dated scores, day by day with no look-ahead), Insights.compute (today's insights and usual ranges), SeriesData and
 * Rollups (the history views), PastDay (a past day), HeartMerge (the heart graph), TrackMath, TrailMath and PlaceMath.
 * [Demo.overlay] then puts back only what is not a reading: the look settings, the Android version for the permission rows,
 * and the lock, language, sunlight and demo switches. Nothing of the real state reaches the demo state otherwise (DemoTest
 * proves it with marker values). Actions that would write real data say "Not in demo mode" ([Demo.allows]).
 * Nothing is kept in files: filesDir/demo stays empty.
 */

/** What this part draws (OutUi.demo): the sample year being made and the span it covers. */
data class DemoUi(
    val ready: Boolean = false,
    /** The sample year is being made (the switch just went on, or a new day began). */
    val making: Boolean = false,
    /** The sample year on show: its first and last day and the days that hold data (null = not made yet). */
    val first: LocalDate? = null,
    val last: LocalDate? = null,
    val days: Int = 0,
    /** Taps refused while on, this run ("Not in demo mode"). */
    val refused: Int = 0,
)

sealed interface DemoCmd {
    /** Delete all data removed filesDir/demo: drop the live state too. */
    data object Cleared : DemoCmd
    /** The glue started making a sample year. */
    data object Making : DemoCmd
    /** The glue made a sample year: [first]..[last], [days] of them with data. */
    data class Made(val first: LocalDate, val last: LocalDate, val days: Int) : DemoCmd
    /** An action was refused while on. */
    data object Refused : DemoCmd
}

/** One made-up year run through the app's code: the state the screens draw, and what the history views and the graph read. */
class DemoBuilt(
    val ui: UiState,
    val year: DemoYear,
    val now: Instant,
    /** Every day line of the year, today's as far as the last made-up sync. */
    val days: List<DayRec>,
    /** The back-dated scores of every day (today's from the same function). */
    val scores: Map<LocalDate, Map<String, Double>>,
    /** Today's minutes up to the last made-up sync, and the seconds the app held the link today. */
    val todayMin: Minutes,
    val live: ByteArray,
    val synced: Instant,
) {
    val nowMs: Long get() = now.toEpochMilli()
    val today: LocalDate get() = year.last

    /** The same year with another state on show (a history view opened, a past day). */
    fun with(u: UiState): DemoBuilt = DemoBuilt(u, year, now, days, scores, todayMin, live, synced)

    /** The minutes of a day as the history holds them (today's up to the sync). */
    fun minutes(d: LocalDate): Minutes? = if (d == today) todayMin else year.minutes(d)

    /** The days the heart graph reads ([inline] = read on the composing thread, for renders). */
    fun heart(inline: Boolean = false): HeartDays = DemoHeartDays(this, inline)
}

/** W5's rules: the switch, what a demo keeps, what it lets through. */
object Demo {
    const val KEY = "w5.demo"
    const val NO = "Not in demo mode"
    /** The switches a demo keeps from the app: demo mode itself, the lock (Z2), language and sunlight (4.13). */
    val KEEP = listOf("w5.", "z2.", "v11.", "v12.")
    /** Made-up: the band's app as the source name, a band name, an age. */
    const val SOURCE = "com.fitbit.FitbitMobile"
    const val DEVICE = "Sample band"
    const val AGE = 34
    /** Days before today in the sample year (so 366 days with today). */
    const val YEAR_DAYS = 365
    /** Remade after this long, so the sample's "now" keeps up with the clock. */
    const val FRESH_MS = 5 * 60_000L
    /** The made-up last sync is this long before now. */
    const val SYNC_LAG_S = 9 * 60L
    /** The made-up live link: the last this-many seconds a second at a time. */
    const val LIVE_S = 25 * 60
    /** The invented spot at sea the recordings and places sit around (no real place, nobody lives there). */
    const val LAT = 0.5
    const val LON = 0.5

    /** The record service's notification while on: the sample's numbers, said so (5.2 B9 W5); none while it is made. */
    const val NOTE_TITLE = "Air Live"
    const val NOTE_TEXT = "Demo mode is on: the sample is being made"

    /** 5.2 B9 W5: the notification's line from the sample snapshot [s] ("Sample · 72 bpm · zone 1"). */
    fun noteText(s: LiveSnap, now: Long): String = if (s.bpmNow(now) == null) NOTE_TEXT else SurfText.tile(s, now)

    fun on(o: OutUi): Boolean = o.on(KEY)

    /** Demo mode is on now (the hub's state, for widgets, the tile, the wallpaper and notifications). */
    val active: Boolean get() = Out.state.on(KEY)

    /** The channels demo mode never holds: the wake alarm, medicine reminders and (6.0.2) the Safety check-in. */
    val PASS: Set<String> = setOf("wake", "meds", "safety")

    /** True = hold this notification back while demo mode is on (all but [PASS]). */
    fun holds(channel: String?): Boolean = active && channel !in PASS

    /** The prefs a demo keeps (the switches of [KEEP]); every other setting and switch is left out. */
    fun keep(prefs: Map<String, String>): Map<String, String> = prefs.filterKeys { k -> KEEP.any { k.startsWith(it) } }

    /** A command a screen may send while on: demo mode, the lock, language and sunlight. Anything else writes real data. */
    fun allows(c: OutCmd): Boolean = when (c) {
        is OutCmd.Demo, is OutCmd.Lock -> true
        is OutCmd.Pref -> KEEP.any { c.key.startsWith(it) }
        is OutCmd.Switch -> KEEP.any { c.key.startsWith(it) }
        else -> false
    }

    /** The history commands the demo answers itself (open, close, scrub, a past day); the rest write real data. */
    fun allows(c: HistCmd): Boolean = c is HistCmd.Open || c == HistCmd.Close || c is HistCmd.Scrub || c is HistCmd.ViewDay

    /** What the screens draw: the real state when off; while on the sample with only [real]'s look and switches (null = still making). */
    fun pick(real: UiState, built: DemoBuilt?): UiState? = if (!on(real.out)) real else built?.let { overlay(it.ui, real) }

    /** The sample state with what is not a reading put back from [real]. */
    fun overlay(base: UiState, real: UiState): UiState = base.copy(
        settings = real.settings,
        setup = base.setup.copy(snap = allOn(real.setup.snap.sdk)),
        goPage = real.goPage, goNonce = real.goNonce, goScreen = real.goScreen,
        out = OutUi(prefs = keep(real.out.prefs), look = real.out.look, lock = real.out.lock, demo = real.out.demo),
    )

    /** Made-up beat-to-beat intervals (ms) around [bpm], slightly uneven, for the beating heart on screen. */
    fun rr(bpm: Int): IntArray {
        val base = 60_000 / bpm.coerceIn(30, 220)
        return IntArray(17) { base + listOf(-9, 4, 11, -3, -12, 6, 2, -6, 9, -1, 5, -8, 3, 7, -4, 0, -5)[it] }
    }

    /** An integer hash of [i] as a number in [0, 1): the same on every phone and every run. */
    fun noise(i: Int): Double {
        var h = i * -0x61c88647
        h = (h xor (h ushr 16)) * 0x45d9f3b
        h = (h xor (h ushr 16)) * 0x45d9f3b
        h = h xor (h ushr 16)
        return (h ushr 8) / 16_777_216.0
    }

    // ------------------------------------------------------------ the state

    /** The sample year at [now] through the app's own code. [sdk] = the phone's Android version (the permission rows). */
    fun build(y: DemoYear, now: Instant, sdk: Int = 35): DemoBuilt {
        val zone = y.zone
        val today = y.last
        val nowMs = now.toEpochMilli()
        val synced = now.minusSeconds(SYNC_LAG_S)
        val dayStart = today.atStartOfDay(zone).toInstant()
        val cut = ((synced.epochSecond - dayStart.epochSecond) / 60).toInt().coerceAtLeast(0)
        val tMin = y.upTo(today, cut)
        val night = y.night(today).takeIf { !it.end.isAfter(synced) }
        val naps = listOfNotNull(y.nap(today)).filter { !it.end.isAfter(synced) }
        val todayRec = y.rec(today, tMin, night, naps, partial = true)
        val days = y.past.first + todayRec
        val zones = Zones(AGE, (todayRec.rest ?: 57.0).roundToInt())
        val mins = LinkedHashMap<LocalDate, Minutes>()
        for (b in ScoreHistory.MIN_WINDOW downTo 1L) today.minusDays(b).let { d -> y.minutes(d)?.let { mins[d] = it } }
        mins[today] = tMin
        val workouts = y.workouts(synced)
        val trends = y.trends(days)
        val recov = y.recoveries(now)
        val ins = Insights.compute(InsIn(days, mins, now, zone, zones, 480, workouts, recov, trends, tMin.steps.sum(), synced, y.first, tags = emptyMap()))
        val todayPoint = Insights.historyPoint(InsIn(days, mins, now, zone, zones, 480, tags = emptyMap()))
        val scores = y.past.second + (today to todayPoint)

        // the live link: the last LIVE_S seconds, a second at a time, around the day's own minutes
        val live = y.liveSecs(today, nowMs)
        // 5.2 V10: the day you lived (DayClock), joined from the calendar days it spans; midnight to midnight by default
        val heartToday = HeartMerge.day(today, zone, { c -> if (c == today) live else null }, { c -> if (c == today) tMin else y.minutes(c) }, synced, nowMs)
            ?: HeartMerge.merge(today, zone, live, tMin, synced, nowMs, 0)
        val nowSec = ((nowMs - dayStart.toEpochMilli()) / 1000).toInt()
        val live3 = IntArray(180) { k -> live.getOrNull(nowSec - 179 + k)?.toInt()?.and(0xFF) ?: 0 }
        val bpm = live3.lastOrNull { it > 0 } ?: 72
        val hrHistory = live3.filter { it > 0 }.ifEmpty { listOf(bpm) }

        // the band's day as the pages read it: the same reader a past day uses, plus what only today carries
        val week = workouts.filter { !it.start.isBefore(dayStart.minusSeconds(6 * 86_400L)) }
        val history = PastDay.band(todayRec, tMin, SOURCE, today, zone, DayClock.padded(today, zone, { c -> if (c == today) tMin else y.minutes(c) })).copy(
            newest = synced, readAt = now, stepsNewest = synced, hrNewest = synced, slowAt = now,
            activeKcal = (todayRec.kcal ?: 0.0) - 1640.0 * cut / 1440.0, totalKcal = todayRec.kcal,
            exerciseMin = week.filter { !it.start.isBefore(dayStart) }.sumOf { ChronoUnit.MINUTES.between(it.start, it.end).toInt() },
            exerciseCount = week.count { !it.start.isBefore(dayStart) },
            workouts = week, trends = trends, stages = y.stages(night), sleepEnd = night?.end, sleepStart = night?.start,
            sleeps = (30 downTo 0).flatMap { b -> today.minusDays(b.toLong()).let { d -> if (d == today) listOfNotNull(night) + naps else listOfNotNull(days.firstOrNull { it.date == d }?.night) + days.firstOrNull { it.date == d }?.naps.orEmpty() } },
            grainS = mapOf(Kind.STEPS to 60L, Kind.HEART_RATE to 5L), vo2max = todayRec.vo2,
            counts = mapOf(Kind.HEART_RATE to heartToday.minutes, Kind.STEPS to cut),
        )

        // a recording: the newest run's 40 minutes on the invented loop, and an older walk
        val runDay = (0L..10L).map { today.minusDays(it) }.firstOrNull { d -> y.runDay(d) && y.has(d) && d.atStartOfDay(zone).toInstant().plusSeconds((18 * 60 + 40) * 60L).isBefore(synced) }
        val track = runDay?.let { y.track(it) }.orEmpty()
        val stats = if (track.size >= 2) TrackMath.stats(track) else null
        val sessions = listOfNotNull(
            stats?.let { SessionMeta(track.first().t, track.last().t, it.distanceM, track.size) },
            SessionMeta(at(today.minusDays(9), 7 * 60 + 15, zone), at(today.minusDays(9), 7 * 60 + 52, zone), 3_180.0, 2_220),
        )
        val wTracks = runDay?.let { d -> workouts.firstOrNull { it.start == Instant.ofEpochMilli(at(d, 18 * 60, zone)) }?.let { w -> mapOf(w.start.toEpochMilli() to track) } }.orEmpty()

        val zoneMin = Zones.minutes(heartToday.perMinute(), zones)
        val marks = y.marks(today, nowMs)
        val first = y.first
        val keys = Metrics.all.filter { !it.lab && SeriesData.of(it, days, scores, today) != null }.map { it.key }
        val withData = days.size
        val hist = HistUi(
            keys = keys,
            fill = FillUi(state = FillState(null, 0, true, 12, YearMonth.from(first), records = withData * 1_610L), allowed = true),
            store = StoreUi(first, withData, withData, withData * 4_200L),
            origins = mapOf(
                Kind.HEART_RATE to mapOf(SOURCE to withData * 1_380),
                Kind.STEPS to mapOf(SOURCE to withData * 980),
                Kind.SLEEP to mapOf(SOURCE to withData),
                Kind.RESTING_HR to mapOf(SOURCE to withData),
            ),
        )
        val ui = UiState(
            status = "Sample: made-up data, nothing real is shown", device = DEVICE, connected = true, bpm = bpm, contact = true,
            hrHistory = hrHistory, hrPackets = 2_417, hrStaleS = 0, batteryPct = 64, hc = HcState.READY, history = history,
            age = AGE, zonesAsked = true, zoneSecs = List(6) { (zoneMin.getOrNull(it) ?: 0) * 60 }, sessionFrom = dayStart.toEpochMilli(),
            recoveries = recov, track = track, trackStats = stats, trackStart = track.firstOrNull()?.t, sessions = sessions,
            shownSession = sessions.firstOrNull()?.start, workoutTracks = wTracks, noMap = true,
            marks = marks, doingSrc = 'g', ins = ins, sleepNeed = 480, historyPerm = true, installedAt = first,
            sleepScores = SeriesData.sleepScores(scores), // round 4 P-65
            trail = y.trail(now), hist = hist, setup = SetupUi(snap = allOn(sdk), seen = true),
            heartToday = heartToday, live3 = live3, restLatest = todayRec.rest?.let { it.roundToInt() to today }, heartStamp = nowMs,
            out = OutUi(prefs = mapOf(KEY to "1")),
        )
        return DemoBuilt(ui, y, now, days, scores, tMin, live, synced)
    }

    private fun at(d: LocalDate, min: Int, zone: ZoneId): Long = d.atStartOfDay(zone).toInstant().toEpochMilli() + min * 60_000L

    // ------------------------------------------------------------ the history views and a past day, answered by the demo

    /** A history command on the sample: the same functions the history controller runs, on the made-up days. */
    fun hist(b: DemoBuilt, c: HistCmd): DemoBuilt {
        val h = b.ui.hist
        val u = when (c) {
            is HistCmd.Open -> {
                val def = Metrics.byKey[c.key]
                val data = def?.takeIf { !it.lab }?.let { SeriesData.of(it, b.days, b.scores, b.today) }
                b.ui.copy(hist = h.copy(open = c.key, data = data, inputs = null,
                    weeks = data?.let { Rollups.of(it, Level.WEEK) }.orEmpty(), months = data?.let { Rollups.of(it, Level.MONTH) }.orEmpty()))
            }
            HistCmd.Close -> b.ui.copy(hist = h.copy(open = null, data = null, inputs = null, weeks = emptyList(), months = emptyList()))
            is HistCmd.Scrub -> {
                val key = h.open
                if (key == null || key !in Metrics.SCORES) b.ui else {
                    val ins = pastIns(b, c.date)
                    val parts = when (key) {
                        "readiness" -> ins?.readiness?.parts
                        "sleepScore" -> ins?.sleepScore?.parts
                        "stressScore" -> ins?.stressScore?.parts
                        else -> null
                    }
                    b.ui.copy(hist = h.copy(inputs = parts?.let { c.date to it }))
                }
            }
            is HistCmd.ViewDay -> {
                val d = c.date
                if (d == null || !d.isBefore(b.today)) b.ui.copy(hist = h.copy(viewDay = null, past = null))
                else {
                    val ins = pastIns(b, d)
                    val past = ins?.let { Past(d, PastDay.band(b.days.firstOrNull { it.date == d }, b.year.minutes(d), SOURCE, d, b.year.zone, DayClock.padded(d, b.year.zone, { c -> b.year.minutes(c) })), it) }
                    b.ui.copy(hist = h.copy(viewDay = d, past = past))
                }
            }
            else -> b.ui
        }
        return b.with(u)
    }

    /** The insights as they stood at the end of [date]: the data up to that day only. */
    fun pastIns(b: DemoBuilt, date: LocalDate): Ins? {
        val days = b.days.filter { !it.date.isAfter(date) }
        if (days.isEmpty()) return null
        val mins = LinkedHashMap<LocalDate, Minutes>()
        for (k in ScoreHistory.MIN_WINDOW downTo 0L) date.minusDays(k).let { d -> b.minutes(d)?.let { mins[d] = it } }
        return Insights.compute(InsIn(days, mins, ScoreHistory.endOf(date, b.year.zone), b.year.zone, b.ui.zones, 480, installed = b.year.first, tags = emptyMap()))
    }

    /** A remade sample keeps what was open on the old one (a history view, a past day, the shown recording). */
    fun carry(old: DemoBuilt, new: DemoBuilt): DemoBuilt {
        var b = new
        val o = old.ui.hist
        o.open?.let { b = hist(b, HistCmd.Open(it)) }
        o.viewDay?.let { b = hist(b, HistCmd.ViewDay(it)) }
        old.ui.shownSession?.takeIf { s -> b.ui.sessions.any { it.start == s } }?.let { s -> b = b.with(b.ui.copy(shownSession = s)) }
        return b
    }
}

/** The heart graph's days on the sample (the same merge the engine runs on the band's readings). */
private class DemoHeartDays(private val b: DemoBuilt, private val now: Boolean) : HeartDays {
    private val cache = object : LinkedHashMap<LocalDate, HeartDay?>(40, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalDate, HeartDay?>?) = size > 40
    }

    override fun day(d: LocalDate): HeartDay? = synchronized(cache) {
        if (cache.containsKey(d)) return@synchronized cache[d]
        // 5.2 V10: the day you lived, joined from the calendar days it spans (DayClock)
        val v = if (b.minutes(d) == null) null else HeartMerge.day(d, b.year.zone, { c -> if (c == b.today) b.live else null }, { c -> b.minutes(c) }, b.synced, b.nowMs)
        cache[d] = v
        v
    }

    private val recs: Map<LocalDate, DayRec> by lazy { b.days.associateBy { it.date } }
    private val laneCache = object : LinkedHashMap<LocalDate, DayLanes?>(40, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalDate, DayLanes?>?) = size > 40
    }

    /** The graph's lanes under the line (activity, steps, sleep, night values), from the same made-up year. */
    override fun lanes(d: LocalDate): DayLanes? = synchronized(laneCache) {
        if (laneCache.containsKey(d)) return@synchronized laneCache[d]
        val v = try { lanesOf(d) } catch (_: Exception) { null }
        laneCache[d] = v
        v
    }

    private fun lanesOf(d: LocalDate): DayLanes? {
        val y = b.year
        if (!y.has(d) || d.isAfter(b.today)) return null
        val zone = y.zone
        // 5.2 V10: the lanes run over the day you lived, like the heart day (DayClock)
        val start = DayClock.startMs(d, zone)
        val end = DayClock.startMs(d.plusDays(1), zone)
        val isToday = d == b.today
        val stop = if (isToday) b.nowMs else end
        val rec = recs[d]
        val next = recs[d.plusDays(1)]
        val runFrom = d.atStartOfDay(zone).toInstant().toEpochMilli() + 18 * 3_600_000L
        val runTo = runFrom + 40 * 60_000L
        val works = if (y.runDay(d) && runTo <= b.synced.toEpochMilli()) listOf(Triple(runFrom, runTo, Lanes.workoutName("running", null))) else emptyList()
        val sessions = b.ui.sessions.filter { it.end > start && it.start < end }.map { it.start to it.end }
        val acts = Lanes.acts(start, end, works, sessions, y.marks(d, stop), stop)
        val steps = DayClock.livedInts(d, zone, { c -> b.minutes(c)?.steps }, 1)?.copyOf()?.takeIf { it.any { v -> v > 0 } }
        val stages = Lanes.stages(y.stages(rec?.night) + y.stages(next?.night)).filter { it.toMs > start && it.fromMs < end }
        val sleeps = (listOfNotNull(rec?.night, next?.night) + rec?.naps.orEmpty()).map { it.start.toEpochMilli() to it.end.toEpochMilli() }
            .filter { it.second > start && it.first < end && it.first < stop }
        val night = rec?.night?.let { s -> NightVals(s.start.toEpochMilli(), s.end.toEpochMilli(), rec.spo2, rec.breath, rec.skin) }
        return DayLanes(
            d, start, DayClock.minutesIn(d, zone), acts, steps, if (isToday) b.synced.toEpochMilli() else null, null, null,
            stages.filter { it.fromMs < stop }, sleeps, rec?.hrv, null, null, null, night, rec, bandLinked = isToday && b.ui.connected,
        )
    }

    override fun first(): LocalDate? = b.days.firstOrNull()?.date
    override fun rests(): Map<LocalDate, Int> = b.days.mapNotNull { r -> r.rest?.let { r.date to it.roundToInt() } }.toMap()
    override fun marks(): List<HrMark> = HrMark.of(b.days.flatMap { listOfNotNull(it.night) + it.naps }, b.ui.sessions)
    override fun hrvs(): Map<LocalDate, Double> = b.days.mapNotNull { r -> r.hrv?.let { r.date to it } }.toMap()
    override val inline: Boolean get() = now
}

/**
 * The made-up year ending on [last] (its days in [zone]): 366 days, six of them with the band away. Every value is a fixed
 * formula of the date and [Demo.noise]; nothing is random and nothing is read from the phone.
 */
class DemoYear(val last: LocalDate, val zone: ZoneId) {
    val first: LocalDate = last.minusDays(Demo.YEAR_DAYS.toLong())
    /** Six days about 200 days back with the band away: no data at all (a gap on every chart). */
    val away: Set<LocalDate> = (0 until 6).map { last.minusDays(200L + it) }.toSet()

    private fun k(d: LocalDate): Int = d.toEpochDay().toInt()
    private fun n(i: Int): Double = Demo.noise(i)
    /** 1 in mid-July, -1 in mid-January. */
    private fun season(d: LocalDate): Double = cos(2 * PI * (d.dayOfYear - 196) / 365.0)
    private fun since(d: LocalDate): Double = ChronoUnit.DAYS.between(first, d).toDouble()
    private fun at(d: LocalDate, min: Int): Instant = d.atStartOfDay(zone).toInstant().plusSeconds(min * 60L)

    fun weekend(d: LocalDate): Boolean = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
    /** An off spell: two days every 61 (resting heart up, HRV down, a shorter night). */
    fun off(d: LocalDate): Boolean = Math.floorMod(k(d), 61) in 17..18
    /** A run at 18:00 on most third days (never on a Sunday or an off day). */
    fun runDay(d: LocalDate): Boolean = Math.floorMod(k(d), 3) == 0 && d.dayOfWeek != DayOfWeek.SUNDAY && !off(d)
    /** The year holds this day (inside the year and the band not away). */
    fun has(d: LocalDate): Boolean = !d.isBefore(first) && !d.isAfter(last) && d !in away

    // round 4 P-73: whole bpm, as the band writes a resting rate
    fun rest(d: LocalDate): Double = Math.round(58.0 + 2.0 * sin(k(d) / 9.0) + 2.0 * (n(k(d)) - 0.5) - 0.006 * since(d) - 0.6 * season(d) + (if (off(d)) 6.5 else 0.0)).toDouble()
    fun hrv(d: LocalDate): Double = 43.0 + 5.0 * sin(k(d) / 11.0 + 1) + 6.0 * (n(k(d) + 3) - 0.5) + 0.012 * since(d) - (if (off(d)) 13.0 else 0.0)
    private fun breath(d: LocalDate) = 14.6 + 0.5 * (n(k(d) + 24) - 0.5) + (if (off(d)) 1.2 else 0.0)
    private fun skin(d: LocalDate) = 0.3 * (n(k(d) + 25) - 0.5) + (if (off(d)) 0.6 else 0.0)
    private fun spo2(d: LocalDate) = 95.8 + 0.6 * n(k(d) + 26)
    private fun vo2(d: LocalDate) = 41.8 + 0.004 * since(d)
    /** A weigh-in each Monday, logged in the band's app. */
    private fun weight(d: LocalDate): Double? = if (d.dayOfWeek == DayOfWeek.MONDAY) 72.2 - 0.004 * since(d) + 0.6 * (n(k(d) + 27) - 0.5) else null

    /** The night that ended on [d]: in bed from about 23:00 (an hour later on weekend nights), 6.5 to 8 hours. */
    fun night(d: LocalDate): Sleep {
        val kk = k(d)
        val prev = d.minusDays(1)
        val late = if (prev.dayOfWeek == DayOfWeek.FRIDAY || prev.dayOfWeek == DayOfWeek.SATURDAY) 55 else 0
        val bed = 23 * 60 - 25 + (n(kk + 11) * 55).toInt() + late
        val inBed = 400 + (n(kk + 12) * 85).toInt() - (if (off(d)) 60 else 0)
        val start = prev.atStartOfDay(zone).toInstant().plusSeconds(bed * 60L)
        val awake = 18 + (n(kk + 13) * 22).toInt()
        val asleep = inBed - awake
        val deep = (asleep * (0.15 + 0.05 * n(kk + 14))).roundToInt()
        val rem = (asleep * (0.20 + 0.05 * n(kk + 15))).roundToInt()
        return Sleep(start, start.plusSeconds(inBed * 60L), asleep, deep, asleep - deep - rem, rem, awake)
    }

    /** A 38-minute nap at 14:10 on some weekend days. */
    fun nap(d: LocalDate): Sleep? = if (!weekend(d) || Math.floorMod(k(d), 5) != 1) null else at(d, 14 * 60 + 10).let { Sleep(it, it.plusSeconds(38 * 60L), 31) }

    private val cache = object : LinkedHashMap<LocalDate, Minutes>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalDate, Minutes>?) = size > 48
    }

    /** A kept day minute by minute (the whole day; null outside the year or with the band away). */
    fun minutes(d: LocalDate): Minutes? {
        if (!has(d)) return null
        return synchronized(cache) { cache.getOrPut(d) { make(d) } }
    }

    /** [d]'s minutes with nothing after minute [cut] (today: nothing after the last sync). */
    fun upTo(d: LocalDate, cut: Int): Minutes {
        val m = minutes(d) ?: return Minutes(d, IntArray(Minutes.minutesIn(d, zone)), IntArray(Minutes.minutesIn(d, zone)))
        fun c(a: IntArray?) = a?.let { x -> IntArray(x.size) { i -> if (i < cut) x[i] else 0 } }
        return Minutes(d, c(m.hr)!!, c(m.steps)!!, c(m.lo), c(m.hi))
    }

    /** One invented day: asleep, walks to work and back on weekdays, a run on run days, a racing patch some afternoons, the band charging most evenings. */
    private fun make(d: LocalDate): Minutes {
        val len = Minutes.minutesIn(d, zone)
        val hr = IntArray(len)
        val st = IntArray(len)
        val lo = IntArray(len)
        val hi = IntArray(len)
        val kk = k(d)
        val r = rest(d)
        val start = d.atStartOfDay(zone).toInstant()
        val sleeps = listOfNotNull(night(d), night(d.plusDays(1)), nap(d))
        val wd = !weekend(d)
        val run = runDay(d)
        val longer = (season(d) * 20).toInt()
        for (i in 0 until len) {
            val t = start.plusSeconds(i * 60L)
            val s = sleeps.firstOrNull { !t.isBefore(it.start) && t.isBefore(it.end) }
            val z = n(kk * 1440 + i)
            when {
                s != null -> {
                    val f = (t.epochSecond - s.start.epochSecond).toDouble() / (s.end.epochSecond - s.start.epochSecond)
                    val g = (f - 0.4) / 0.2
                    hr[i] = (r + 3 - 9 * exp(-g * g) + 3 * z).roundToInt()
                }
                i in 20 * 60 + 5 until 20 * 60 + 45 && Math.floorMod(kk, 4) != 0 -> {} // the band on its charger
                run && i in 18 * 60 until 18 * 60 + 40 -> {
                    val f = (i - 18 * 60) / 40.0
                    hr[i] = (128 + 36 * (1 - exp(-f * 5)) + 8 * sin(f * 9) + 4 * z).roundToInt()
                    st[i] = 158 + (z * 12).toInt()
                }
                run && i in 18 * 60 + 40 until 18 * 60 + 44 -> hr[i] = (160 - (i - 18 * 60 - 40) * 11 + 3 * z).roundToInt()
                (wd && (i in 8 * 60 + 5 until 8 * 60 + 35 || i in 17 * 60 + 20 until 17 * 60 + 50)) || (!wd && i in 10 * 60 until 11 * 60 + 10 + longer) -> {
                    hr[i] = (98 + 9 * z).roundToInt()
                    st[i] = 104 + (z * 22).toInt()
                }
                wd && i in 15 * 60 until 15 * 60 + 22 && Math.floorMod(kk, 2) == 0 -> hr[i] = (r + 26 + 5 * z).roundToInt()
                i in 13 * 60 until 13 * 60 + 15 -> { hr[i] = (88 + 6 * z).roundToInt(); st[i] = 70 + (z * 30).toInt() }
                else -> {
                    hr[i] = (69 + 7 * sin(i / 180.0 - 1.2) + 6 * z).roundToInt()
                    st[i] = if (z < 0.55) 0 else ((z - 0.55) * 60).toInt()
                }
            }
            if (hr[i] > 0) {
                lo[i] = hr[i] - 1 - (z * 3).toInt()
                hi[i] = hr[i] + 1 + (n(kk * 1440 + i + 7) * 4).toInt()
            }
        }
        return Minutes(d, hr, st, lo, hi)
    }

    /** A day's line from its minutes ([nt] and [nps]: the sleep that has ended by then; null = the day's own). */
    fun rec(d: LocalDate, m: Minutes, nt: Sleep? = null, nps: List<Sleep>? = null, partial: Boolean = false): DayRec {
        val kk = k(d)
        val sl = if (partial) nt else nt ?: night(d)
        val ns = nps ?: listOfNotNull(nap(d))
        val dv = DayMath.derive(m, rest(d), listOfNotNull(sl, night(d.plusDays(1))) + ns, zone)
        val steps = m.steps.sum()
        return DayRec(
            d, steps, steps * 0.74, 2_240 + steps * 0.036 + 120 * n(kk + 22), null, 12 + 40 * n(kk + 23),
            rest(d), hrv(d), breath(d), skin(d), spo2(d), vo2(d), weight(d),
            sl, ns, dv.wear, dv.beats, dv.stress, dv.walkSteps, dv.walkBeats, dv.hrAvg,
        )
    }

    /** The made-up zones the back-dated scores use (the same for every day, as the phone's pass does). */
    private val zones = Zones(Demo.AGE, 57)

    /**
     * Every complete day (first..yesterday) and its back-dated scores, in one pass: day D sees only the lines and the
     * minutes up to D (Insights.historyPoint, as the score history's own pass; no day tags in a demo).
     */
    val past: Pair<List<DayRec>, Map<LocalDate, Map<String, Double>>> by lazy {
        val recs = ArrayList<DayRec>()
        val scores = java.util.TreeMap<LocalDate, Map<String, Double>>()
        val window = LinkedHashMap<LocalDate, Minutes>()
        var d = first
        while (d.isBefore(last)) {
            val m = minutes(d)
            window.keys.filter { it.isBefore(d.minusDays(ScoreHistory.MIN_WINDOW)) }.forEach { window.remove(it) }
            if (m != null) {
                window[d] = m
                recs += rec(d, m)
            }
            if (recs.isNotEmpty()) {
                val p = Insights.historyPoint(InsIn(ArrayList(recs), LinkedHashMap(window), ScoreHistory.endOf(d, zone), zone, zones, 480, tags = emptyMap()))
                if (p.isNotEmpty()) scores[d] = p
            }
            d = d.plusDays(1)
        }
        recs to scores
    }

    /** The day lines with data (complete days and today). */
    val count: Int get() = past.first.size + 1

    /** The runs the band recorded as workouts (the last 30 days, ended before [synced]). */
    fun workouts(synced: Instant): List<Workout> = (30 downTo 0).map { last.minusDays(it.toLong()) }.filter { runDay(it) && has(it) }.mapNotNull { d ->
        val s = at(d, 18 * 60)
        val e = at(d, 18 * 60 + 40)
        if (e.isAfter(synced)) return@mapNotNull null
        val m = minutes(d) ?: return@mapNotNull null
        val hrs = (18 * 60 until 18 * 60 + 40).map { m.hr[it] }.filter { it > 0 }
        if (hrs.isEmpty()) return@mapNotNull null
        Workout("running", null, s, e, avgHr = hrs.average().roundToInt(), maxHr = hrs.maxOrNull(), steps = (18 * 60 until 18 * 60 + 40).sumOf { m.steps[it] }.toLong(),
            distanceM = 6_200.0 + 400 * n(k(d) + 31), kcal = 410.0 + 40 * n(k(d) + 32))
    }.sortedByDescending { it.start }

    /** The 30-day tiles the band's app syncs, from the day lines. */
    fun trends(days: List<DayRec>): Map<Kind, List<DayPoint>> {
        val from = last.minusDays(29)
        val recent = days.filter { !it.date.isBefore(from) }
        fun of(f: (DayRec) -> Double?): List<DayPoint> = recent.mapNotNull { r -> f(r)?.let { DayPoint(r.date, it) } }
        return linkedMapOf(
            Kind.STEPS to of { it.steps?.toDouble() }, Kind.DISTANCE to of { it.distM }, Kind.TOTAL_KCAL to of { it.kcal },
            Kind.SLEEP to of { it.night?.asleep?.toDouble() }, Kind.RESTING_HR to of { it.rest }, Kind.HRV to of { it.hrv },
            Kind.SPO2 to of { it.spo2 }, Kind.BREATHING to of { it.breath }, Kind.SKIN_TEMP to of { it.skin }, Kind.VO2MAX to of { it.vo2 },
            Kind.WEIGHT to of { it.weight },
        )
    }

    /** Recovery tests after the last eight runs (epoch seconds). */
    fun recoveries(now: Instant): List<RecoveryResult> = (0 until 40).map { last.minusDays(it.toLong()) }.filter { runDay(it) && has(it) }
        .map { it to at(it, 18 * 60 + 41) }.filter { it.second.isBefore(now) }.take(8).reversed().mapIndexed { i, (d, t) ->
            val drop = 21 + (n(k(d) + 41) * 9).toInt()
            RecoveryResult(t.epochSecond, 160 + (n(k(d) + 42) * 12).toInt(), drop, drop + 12 + (n(k(d) + 43) * 6).toInt(), i % 3 != 0)
        }

    /** Today's moves as the phone saw them, up to [nowMs]. */
    fun marks(d: LocalDate, nowMs: Long): List<DoingMark> {
        val wd = !weekend(d)
        val list = ArrayList<DoingMark>()
        fun m(min: Int, w: Doing) { list += DoingMark(at(d, min).toEpochMilli(), w, 'g') }
        m(0, Doing.STILL)
        if (wd) { m(8 * 60 + 5, Doing.WALK); m(8 * 60 + 35, Doing.STILL); m(17 * 60 + 20, Doing.WALK); m(17 * 60 + 50, Doing.STILL) }
        else { m(10 * 60, Doing.WALK); m(11 * 60 + 10, Doing.STILL) }
        m(13 * 60, Doing.WALK); m(13 * 60 + 15, Doing.STILL)
        if (runDay(d)) { m(18 * 60, Doing.RUN); m(18 * 60 + 40, Doing.WALK); m(18 * 60 + 46, Doing.STILL) }
        return list.filter { it.t <= nowMs }.sortedBy { it.t }
    }

    /** The stages of a night in order (light, deep, REM, awake), as the band's app syncs them. */
    fun stages(nt: Sleep?): List<HcRow> {
        if (nt == null) return emptyList()
        val deep: Int = nt.deep ?: return emptyList()
        val rem: Int = nt.rem ?: return emptyList()
        val light: Int = nt.light ?: return emptyList()
        val awake: Int = nt.awake ?: 0
        val plan = listOf(
            Kind.LIGHT to light * 0.12, Kind.DEEP to deep * 0.45, Kind.LIGHT to light * 0.18, Kind.REM to rem * 0.2, Kind.AWAKE to awake * 0.2,
            Kind.LIGHT to light * 0.2, Kind.DEEP to deep * 0.35, Kind.LIGHT to light * 0.15, Kind.REM to rem * 0.35, Kind.AWAKE to awake * 0.3,
            Kind.LIGHT to light * 0.2, Kind.DEEP to deep * 0.2, Kind.REM to rem * 0.45, Kind.LIGHT to light * 0.15, Kind.AWAKE to awake * 0.5,
        )
        var t = nt.start
        return plan.map { (kind, m) ->
            val mins = m.roundToInt().coerceAtLeast(1)
            HcRow(kind, Demo.SOURCE, t, t.plusSeconds(mins * 60L).also { t = it }, mins.toDouble())
        }
    }

    /** The seconds the app held the link on [d]: the last [Demo.LIVE_S] before [nowMs], around the day's own minutes. */
    fun liveSecs(d: LocalDate, nowMs: Long): ByteArray {
        val len = Minutes.minutesIn(d, zone) * 60
        val out = ByteArray(len)
        val m = minutes(d) ?: return out
        val startMs = d.atStartOfDay(zone).toInstant().toEpochMilli()
        val nowSec = ((nowMs - startMs) / 1000).toInt()
        for (i in (nowSec - Demo.LIVE_S + 1).coerceAtLeast(0)..nowSec.coerceAtMost(len - 1)) {
            val base = m.hr.getOrNull(i / 60)?.takeIf { it > 0 } ?: continue
            out[i] = (base + 3 * sin(i / 9.0) + 2 * (n(k(d) * 86_400 + i) - 0.5)).roundToInt().coerceIn(40, 200).toByte()
        }
        return out
    }

    /** The newest run as a recording: 40 minutes on an invented loop around the spot at sea, one second a point, the run's own minutes as its heart rate. */
    fun track(d: LocalDate): List<Pt> {
        val m = minutes(d) ?: return emptyList()
        val start = at(d, 18 * 60).toEpochMilli()
        val mLat = 111_195.0
        val mLon = mLat * cos(Math.toRadians(Demo.LAT))
        val out = ArrayList<Pt>()
        for (s in 0 until 2_400) {
            val th = 2 * PI * s / 2_400.0
            val r = 930 + 230 * sin(3 * th) + 110 * cos(5 * th + 0.7)
            val x = r * cos(th)
            val y = 0.72 * r * sin(th)
            val alt = 12 + 38 * exp(-((th - 1.9) * (th - 1.9)) / 0.35)
            val bpm = m.hr.getOrNull(18 * 60 + s / 60)?.takeIf { it > 0 }
            out += Pt(start + s * 1000L, Demo.LAT + y / mLat, Demo.LON + x / mLon, 4f + 2 * n(s + 7).toFloat(), alt, 2.7f, bpm)
        }
        return out
    }

    // ------------------------------------------------------------ places: Home and Work around the spot at sea

    private val home = Demo.LAT to Demo.LON
    private val work = Demo.LAT to Demo.LON + 0.135

    private fun loop(t0: Long, secs: Int, c: Pair<Double, Double>, r: Double, bpm: Int, j: Int): List<Pt> = (0..secs step 5).map { s ->
        val f = s.toDouble() / secs
        val a = 2 * PI * f
        val jit = (n(j * 31 + s) - 0.5) * 6 / 111_320.0
        Pt(t0 + s * 1000L, c.first + r / 111_320.0 - r * cos(a) / 111_320.0 + jit, c.second + r * sin(a) / 111_320.0 + jit, 6f, 14.0 + 10 * sin(a), null, bpm + (6 * sin(f * 9)).toInt())
    }

    private fun line(t0: Long, secs: Int, a: Pair<Double, Double>, b: Pair<Double, Double>, bpm: Int): List<Pt> = (0..secs step 5).map { s ->
        val f = s.toDouble() / secs
        Pt(t0 + s * 1000L, a.first + (b.first - a.first) * f + 0.0008 * sin(f * PI), a.second + (b.second - a.second) * f, 8f, 12.0, null, bpm + (6 * sin(f * 9)).toInt())
    }

    private fun dayPts(d: LocalDate, nowMs: Long): Pair<List<Pt>, List<DoingMark>> {
        val pts = ArrayList<Pt>()
        val marks = ArrayList<DoingMark>()
        fun ms(min: Int) = at(d, min).toEpochMilli()
        pts += loop(ms(7 * 60 + 40), 1_500, home, 250.0, 96, k(d))
        marks += DoingMark(ms(7 * 60 + 40), Doing.WALK, 'g'); marks += DoingMark(ms(8 * 60 + 6), Doing.STILL, 'g')
        if (!weekend(d)) {
            pts += line(ms(8 * 60 + 20), 1_800, home, work, 84)
            pts += loop(ms(12 * 60 + 30), 900, work, 150.0, 92, k(d) + 50)
            pts += line(ms(18 * 60 + 50), 2_100, work, home, 88)
            marks += DoingMark(ms(8 * 60 + 20), Doing.VEHICLE, 'g'); marks += DoingMark(ms(8 * 60 + 51), Doing.STILL, 'g')
            marks += DoingMark(ms(12 * 60 + 30), Doing.WALK, 'g'); marks += DoingMark(ms(12 * 60 + 46), Doing.STILL, 'g')
            marks += DoingMark(ms(18 * 60 + 50), Doing.VEHICLE, 'g'); marks += DoingMark(ms(19 * 60 + 26), Doing.STILL, 'g')
        }
        return pts.filter { it.t < nowMs } to marks.filter { it.t < nowMs }
    }

    /** Two weeks of the phone's own trail (Today's trail on): the places, the commutes, the made-up towns. */
    fun trail(now: Instant): TrailUi {
        val nowMs = now.toEpochMilli()
        val days = (13 downTo 0).map { last.minusDays(it.toLong()) }.filter { has(it) }.map { d ->
            val (p, mk) = dayPts(d, nowMs)
            TrailMath.day(d, p, mk, minutes(d), zone)
        }
        val named = listOf(Place(1, home.first, home.second, PlaceKind.HOME), Place(2, work.first, work.second, PlaceKind.WORK))
        val stays = days.flatMap { PlaceMath.stays(it, zone, nowMs) }
        fun minuteAt(t: Long): Pair<Minutes?, Int> {
            val z = Instant.ofEpochMilli(t).atZone(zone)
            return minutes(z.toLocalDate()) to (z.hour * 60 + z.minute)
        }
        val places = PlaceMath.places(stays, named, zone,
            { t -> minuteAt(t).let { (m, i) -> m?.hr?.getOrNull(i)?.takeIf { it > 0 } } },
            { t -> minuteAt(t).let { (m, i) -> m?.steps?.getOrNull(i) } })
        val sel = days.lastOrNull()
        return TrailUi(
            cfg = TrailCfg(true), allowed = true, bgAllowed = true, running = false, date = sel?.date, day = sel,
            days = days.associate { it.date to it.totalKm }, gpsMin = sel?.legs?.sumOf { it.secs }?.div(60)?.toInt() ?: 0,
            places = places, named = named, commutes = PlaceMath.commutes(days, named, zone, nowMs), acc = 4.5f,
            travel = days.map { d -> TravelDay(d.date, (d.km[Doing.WALK] ?: 0.0) + (d.km[Doing.RUN] ?: 0.0), d.km[Doing.BIKE] ?: 0.0, d.km[Doing.VEHICLE] ?: 0.0, if (d.date == sel?.date) listOf("Testville", "Sample Bay") else null) },
        )
    }
}

object DemoText {
    /** One privacy paragraph. */
    const val PRIVACY = "Demo mode (4.14): its switch is kept in the app's private storage on this phone until you change it or uninstall " +
        "Air Live. The sample year is made on the phone from fixed formulas, held in memory only while demo mode is on and never " +
        "written to a file; your own data stays where it is, untouched, and nothing leaves the phone. While it is on, the screens, " +
        "widgets, the tile, the wallpaper and Air Live's notifications show no real number (the wake alarm and medicine reminders still come)."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "The whole app on a year of made-up data" to "demo mode, a made-up year under a Sample banner (a feature, no number of its own)",
    )
    val NUMS: List<Num> = emptyList()
}

object DemoPart : OutPart {
    override fun init(app: Context) {
        Out.set { it.copy(demo = it.demo.copy(ready = true)) }
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Demo) return
        when (val d = c.c) {
            DemoCmd.Cleared -> Out.set { it.copy(demo = DemoUi(ready = true)) }
            DemoCmd.Making -> Out.set { it.copy(demo = it.demo.copy(making = true)) }
            is DemoCmd.Made -> Out.set { it.copy(demo = it.demo.copy(making = false, first = d.first, last = d.last, days = d.days)) }
            DemoCmd.Refused -> Out.set { it.copy(demo = it.demo.copy(refused = it.demo.refused + 1)) }
        }
    }
}
