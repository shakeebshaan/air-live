package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 4.2b: the heart graph's styles, and what the four professional styles (design/day-chart-pro/HANDOFF.md) read beyond
 * the 4.1a view: minutes in zone 2 and up, the current and the longest zone 2 streak, the day high (confirmed once a later
 * minute is lower), zone entries, the lowest minute in 30 days, your usual day (the same weekday over the last 4 weeks,
 * else the last 7 days) and the resting heart rate against your own last 30 days. Every number comes from the band's
 * readings; [ProWhy] says in one line how each one is worked out (shown when it is tapped). Nothing here is a model.
 */

/** How the all-day heart graph is drawn. The data, ranges, scrub, zoom and Overlay days are the same in each. */
enum class HeartStyle(val label: String, val line: String) {
    BROADCAST("Broadcast", "The live end and today's events lead"),
    FLIGHT("Flight deck", "A thin line, a zone ladder and a bpm tape at the live end"),
    TELEMETRY("Telemetry", "Today against your usual day for this weekday, in four 6-hour parts"),
    STUDIO("Studio", "Big numbers, zone bands as flat tints"),
    CLEAR("Clear", "The first graph: grey bars, dotted zone lines, High and Low pills");

    val pro: Boolean get() = this != CLEAR

    /** The style chip on the graph cycles through all five. */
    fun next(): HeartStyle = entries[(ordinal + 1) % entries.size]

    companion object {
        val DEFAULT = BROADCAST
        fun of(name: String?): HeartStyle = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** RISE, RECOV and NOTE (4.2c) are snap targets only: the styles' event marks and rows stay on the first five. */
enum class ProKind { ENTRY, HIGH, LOW, BEST, SESSION, RISE, RECOV, NOTE }

/** One moment the scrub snaps to and a style may mark. [key] stays the same while the event does (no second animation). */
data class ProEvent(val atMs: Long, val kind: ProKind, val bpm: Int?, val zone: Int = 0, val label: String) {
    val key: String get() = "${kind.name}@$atMs"
}

/** The 30-day lowest minute: [days] = days with readings in those 30. */
data class ProBest(val bpm: Int, val atMs: Long, val days: Int)

enum class RestMark(val words: String) { USUAL("Usual"), ABOVE("Above usual"), BELOW("Below usual") }

/** Resting against the median of the band's resting values over the 30 days before ([median], [days] of them). */
/** Round 5 P-30: [lo]..[hi] = the usual range HEART and Readiness show (YourUsual), [median] its middle. */
data class ProRest(val mark: RestMark, val median: Int, val days: Int, val lo: Int = median, val hi: Int = median)

/**
 * The counters for the range shown, in minutes. [streak] only when the range reaches now; [sectors] (minutes in zone 2 and up
 * in 00-06, 06-12, 12-18, 18-24) only for one whole day.
 */
class ProStats(
    val z2: Int?, val streak: Int?, val longest: Int?,
    val high: Int?, val highAt: Long, val highConfirmed: Boolean,
    val low: Int?, val lowAt: Long,
    val events: List<ProEvent>,
    val sectors: IntArray?,
)

/**
 * Your usual day. With 4 of the same weekday ([weekday] set): [ghost] = the median of their readings in each 5 minutes
 * (288 values, NaN under 2 readings), [z2ByNow] and [sectors] = the median of their minutes in zone 2 and up up to the same time
 * of day. Otherwise the last 7 days (any weekday, at least 3 with 6 hours of readings): the band only.
 * [lo] / [hi] = the 25th and 75th percentile of the readings in each half hour (48 values, NaN under 10 readings).
 */
class ProUsual(
    val weekday: DayOfWeek?, val days: Int,
    val ghost: FloatArray?, val lo: FloatArray, val hi: FloatArray,
    val z2ByNow: Int?, val sectors: IntArray?,
) {
    val name: String get() = weekday?.let { "usual " + it.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) } ?: "usual day"
    val plural: String get() = weekday?.let { it.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) + "s" } ?: "days"
}

/** Everything the pro styles add to one [HrView], worked out with it off the main thread. */
class ProExtra(
    val stats: ProStats, val usual: ProUsual?, val best: ProBest?, val rest: ProRest?,
    /** 2 to 7 days: minutes in zone 2 and up of each day (Telemetry's day cells). */
    val dayZ2: List<Pair<LocalDate, Int>>,
    /** The range ends now (today or a span up to now). */
    val reachesNow: Boolean,
)

object HrPro {
    /** A run in zone 2 and up must last this long to count as an entry, after this long below. */
    const val ENTRY_MIN = 2
    const val ENTRY_BELOW = 3
    /** Hours of readings a day needs to be part of your usual day. */
    const val USUAL_MIN = 360
    /** Days with readings the 30-day lowest needs before it is called a personal best. */
    const val BEST_DAYS = 7

    fun extra(
        v: HrView, zones: Zones?, zone: ZoneId, day: (LocalDate) -> HeartDay?, rests: Map<LocalDate, Int>,
    ): ProExtra {
        // 5.2 V10: days as the window cut them (from the day's end when it is later than midnight)
        val today = DayClock.dayOfMs(v.nowMs, zone, v.win.endMin)
        val end = DayClock.dayOfMs(v.win.toMs - 1, zone, v.win.endMin)
        val reachesNow = v.win.toMs >= v.nowMs - 60_000L
        val single = v.win.spanMs <= 26 * 3_600_000L
        val best = if (v.pick.range == HrRange.LIVE) null else best30(end, day)
        val wholeDay = v.pick.range.spanMs == 0L && v.win.days.size == 1
        val st = stats(v, zones, reachesNow, best, wholeDay, zone)
        val byMin = if (end == today) ((v.nowMs - DayClock.startMs(today, zone, v.win.endMin)) / 60_000L).toInt() else 1440
        val us = if (v.pick.range == HrRange.LIVE) null else usual(end, day, zones, byMin, weekday = single)
        val rest = v.rest?.let { (r, d) -> restMark(r, rests, d) }
        val dayZ2 = if (zones != null) v.days.map { it.date to z2Minutes(it.series, zones) } else emptyList()
        return ProExtra(st, us, best, rest, dayZ2, reachesNow)
    }

    /** Minutes at zone 2 or higher in [s]. */
    fun z2Minutes(s: HrSeries, zones: Zones): Int {
        val floor = zones.bounds[1]
        var n = 0
        for (i in 0 until s.size) if (!s.v[i].isNaN() && s.v[i].roundToInt() >= floor) n++
        return (n * s.stepMs / 60_000L).toInt()
    }

    fun stats(v: HrView, zones: Zones?, reachesNow: Boolean, best: ProBest?, wholeDay: Boolean, zone: ZoneId): ProStats {
        val s = v.min
        val perMin = 60_000.0 / s.stepMs
        val floor = zones?.bounds?.get(1)
        var z2 = 0; var run = 0; var longest = 0
        var hi = Float.NaN; var hiI = -1; var lo = Float.NaN; var loI = -1; var last = -1; var runAtLast = 0
        for (i in 0 until s.size) {
            val x = s.v[i]
            if (x.isNaN()) { run = 0; continue }
            last = i
            if (hi.isNaN() || x > hi) { hi = x; hiI = i }
            if (lo.isNaN() || x < lo) { lo = x; loI = i }
            if (floor != null && x.roundToInt() >= floor) { z2++; run++; if (run > longest) longest = run } else run = 0
            runAtLast = run
        }
        // the current streak runs only while the newest reading is recent (5 minutes)
        val streakPts = if (last >= 0 && v.nowMs - s.tAt(last) <= 5 * 60_000L + s.stepMs) runAtLast else 0
        fun mins(pts: Int) = (pts / perMin).toInt()
        val multi = v.win.days.size >= 2 && v.pick.range.spanMs == 0L
        val events = ArrayList<ProEvent>()
        if (floor != null && zones != null && v.win.spanMs <= 26 * 3_600_000L) events += entries(s, zones)
        val high = if (hiI >= 0) hi.roundToInt() else null
        val low = if (loI >= 0) lo.roundToInt() else null
        val confirmed = hiI >= 0 && (!reachesNow || hiI < last)
        if (high != null && confirmed) events += ProEvent(s.tAt(hiI), ProKind.HIGH, high, label = if (multi) "High" else "Highest minute")
        if (low != null) {
            val isBest = best != null && low <= best.bpm && best.days >= BEST_DAYS
            events += ProEvent(s.tAt(loI), if (isBest) ProKind.BEST else ProKind.LOW, low, label = if (isBest) "Lowest minute (30 days)" else if (multi) "Lowest" else "Low")
        }
        v.marks.filter { it.kind == MarkKind.SESSION && it.fromMs >= v.win.fromMs && it.fromMs < v.win.toMs }
            .forEach { events += ProEvent(it.fromMs, ProKind.SESSION, null, label = "Recording started") }
        events.sortBy { it.atMs }
        val sectors = if (wholeDay && zones != null) {
            val out = IntArray(4)
            val dayStart = v.win.fromMs
            for (i in 0 until s.size) {
                val x = s.v[i]
                if (x.isNaN() || x.roundToInt() < floor!!) continue
                val m = ((s.tAt(i) - dayStart) / 60_000L).toInt()
                if (m in 0 until 1440) out[m / 360] += 1
            }
            if (s.stepMs != 60_000L) for (k in 0..3) out[k] = (out[k] / perMin).toInt()
            out
        } else null
        return ProStats(
            if (floor != null) mins(z2) else null,
            if (floor != null && reachesNow) mins(streakPts) else null,
            if (floor != null) mins(longest) else null,
            high, if (hiI >= 0) s.tAt(hiI) else 0L, confirmed,
            low, if (loI >= 0) s.tAt(loI) else 0L,
            events, sectors,
        )
    }

    /**
     * Zone entries: a run of at least [ENTRY_MIN] minutes at zone 2 or higher that starts after at least [ENTRY_BELOW]
     * minutes below zone 2 (or without readings). The event's zone is the zone of the run's first reading.
     */
    fun entries(s: HrSeries, zones: Zones): List<ProEvent> {
        val floor = zones.bounds[1]
        val perMin = (60_000L / s.stepMs).toInt().coerceAtLeast(1)
        val out = ArrayList<ProEvent>()
        var below = Int.MAX_VALUE / 2
        var i = 0
        while (i < s.size) {
            val x = s.v[i]
            val inZ = !x.isNaN() && x.roundToInt() >= floor
            if (!inZ) { below++; i++; continue }
            var j = i
            while (j < s.size && !s.v[j].isNaN() && s.v[j].roundToInt() >= floor) j++
            if (j - i >= ENTRY_MIN * perMin && below >= ENTRY_BELOW * perMin) {
                val z = zones.zoneOf(x.roundToInt())
                out += ProEvent(s.tAt(i), ProKind.ENTRY, x.roundToInt(), z, "Entered zone $z · ${ZONE_WORDS[z]}")
            }
            below = 0
            i = j
        }
        return out
    }

    /** The lowest minute over the 30 days ending [end] (earliest on a tie); null under [BEST_DAYS] days with readings. */
    fun best30(end: LocalDate, day: (LocalDate) -> HeartDay?): ProBest? {
        var best = Int.MAX_VALUE; var at = 0L; var days = 0
        for (k in 29 downTo 0) {
            val d = day(end.minusDays(k.toLong())) ?: continue
            var any = false
            for (m in 0 until minOf(d.upTo, d.minutes)) {
                val b = d.bpm[m]
                if (b <= 0) continue
                any = true
                if (b < best) { best = b; at = d.startMs + m * 60_000L }
            }
            if (any) days++
        }
        return if (days < BEST_DAYS || best == Int.MAX_VALUE) null else ProBest(best, at, days)
    }

    private fun covered(d: HeartDay): Boolean { var n = 0; for (m in 0 until minOf(d.upTo, d.minutes)) if (d.bpm[m] > 0) n++; return n >= USUAL_MIN }

    /** See [ProUsual]. [byMin] = minutes since midnight now (1440 for a past day). [weekday] = try the same weekday first. */
    fun usual(end: LocalDate, day: (LocalDate) -> HeartDay?, zones: Zones?, byMin: Int, weekday: Boolean): ProUsual? {
        // 4.6 W2: tagged days (sick, travel ...) are left out of the usual
        val same = if (weekday) (1..4).mapNotNull { k -> end.minusWeeks(k.toLong()).takeIf { it !in DayTags.now }?.let(day)?.takeIf(::covered) } else emptyList()
        val use: List<HeartDay>
        val wd: DayOfWeek?
        if (same.size == 4) { use = same; wd = end.dayOfWeek } else {
            use = (1..7).mapNotNull { k -> end.minusDays(k.toLong()).takeIf { it !in DayTags.now }?.let(day)?.takeIf(::covered) }
            wd = null
            if (use.size < 3) return null
        }
        val lo = FloatArray(48) { Float.NaN }; val hi = FloatArray(48) { Float.NaN }
        val buf = IntArray(30 * use.size)
        for (h in 0 until 48) {
            var n = 0
            for (d in use) for (m in h * 30 until minOf(h * 30 + 30, d.upTo, d.minutes)) if (d.bpm[m] > 0) buf[n++] = d.bpm[m]
            if (n < 10) continue
            java.util.Arrays.sort(buf, 0, n)
            lo[h] = pct(buf, n, 0.25); hi[h] = pct(buf, n, 0.75)
        }
        if (wd == null) return ProUsual(null, use.size, null, lo, hi, null, null)
        val ghost = FloatArray(288) { Float.NaN }
        val g = IntArray(5 * use.size)
        for (b in 0 until 288) {
            var n = 0
            for (d in use) for (m in b * 5 until minOf(b * 5 + 5, d.upTo, d.minutes)) if (d.bpm[m] > 0) g[n++] = d.bpm[m]
            if (n < 2) continue
            java.util.Arrays.sort(g, 0, n)
            ghost[b] = pct(g, n, 0.5)
        }
        val floor = zones?.bounds?.get(1)
        val z2 = floor?.let { f -> median(use.map { d -> (0 until minOf(byMin, d.upTo, d.minutes)).count { d.bpm[it] >= f } }) }
        val sectors = floor?.let { f ->
            IntArray(4) { k -> median(use.map { d -> (k * 360 until minOf(k * 360 + 360, byMin, d.upTo, d.minutes)).count { m -> m >= 0 && d.bpm[m] >= f } }) }
        }
        return ProUsual(wd, use.size, ghost, lo, hi, z2, sectors)
    }

    /** The [q] quantile of the first [n] sorted values (linear between ranks). */
    fun pct(sorted: IntArray, n: Int, q: Double): Float {
        if (n == 0) return Float.NaN
        val r = q * (n - 1)
        val a = r.toInt()
        val b = minOf(a + 1, n - 1)
        return (sorted[a] + (sorted[b] - sorted[a]) * (r - a)).toFloat()
    }

    /** The median of whole numbers, rounded (the mean of the middle two for an even count). */
    fun median(xs: List<Int>): Int {
        if (xs.isEmpty()) return 0
        val s = xs.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else ((s[n / 2 - 1] + s[n / 2]) / 2.0).roundToInt()
    }

    /**
     * Resting [rest] on [day] against the 30 days before it; null under 7 of them. Round 5 P-30: the one usual range every
     * page shows (YourUsual, the middle half of the 30 days, whole bpm), never "within 3 bpm of the median".
     */
    fun restMark(rest: Int, rests: Map<LocalDate, Int>, day: LocalDate, skip: Set<LocalDate> = DayTags.now.keys): ProRest? {
        // round 6 C-150: a tagged day (sick, travel, band off ...) is left out of the usual, as on every other page
        val back = rests.filterKeys { YourUsual.inWindow(it, day) && it !in skip }.values.map { it.toDouble() }
        val n = YourUsual.ofValues(back) ?: return null
        val mark = when (YourUsual.side(rest.toDouble(), n.lo, n.hi, 1.0)) { 1 -> RestMark.ABOVE; -1 -> RestMark.BELOW; else -> RestMark.USUAL }
        return ProRest(mark, n.med.roundToInt(), back.size, YourUsual.shown(n.lo, 1.0).roundToInt(), YourUsual.shown(n.hi, 1.0).roundToInt())
    }

    /** The event nearest [tMs] within [reachPx] at [msPerPx], else null (the scrub's magnetic snap). */
    fun snap(events: List<ProEvent>, tMs: Double, msPerPx: Double, reachPx: Float): ProEvent? {
        var best: ProEvent? = null
        var bd = Double.MAX_VALUE
        for (e in events) { val d = abs(e.atMs - tMs); if (d < bd) { bd = d; best = e } }
        return best?.takeIf { bd / msPerPx <= reachPx }
    }

    /** "+4 min", "−30 min" (a real minus) or "0 min". */
    fun delta(n: Int): String = when { n > 0 -> "+$n min"; n < 0 -> "−${-n} min"; else -> "0 min" }
}

/** One line each: how a number on the pro styles is worked out (shown when it is tapped). */
object ProWhy {
    fun z2(z: Zones?) = z?.let { "Minutes in zone 2 and up: minutes at ${it.bounds[1]} bpm and up in this range, from your band's readings." }
        ?: "Minutes in zone 2 and up need your age (Settings > Your body and goals)."
    const val STREAK = "Current run in zone 2 and up: minutes in a row at zone 2 and up, up to your newest reading."
    const val LONGEST = "Longest run in zone 2 and up: the longest run of minutes in a row at zone 2 and up in this range."
    const val HIGH = "Highest minute: your highest minute in this range (each minute is the average of the band's readings in it, so a single beat can read higher)."
    const val LOW = "Low: your lowest minute in this range (each minute is the average of the band's readings in it)."
    fun best(b: ProBest?) = b?.let { "Lowest minute (30 days): the lowest minute in the last 30 days Air Live holds (${it.days} days with readings)." }
        ?: "Lowest minute (30 days) needs ${HrPro.BEST_DAYS} days with readings in the last 30."
    fun usual(u: ProUsual?) = when {
        u == null -> "Your usual needs 4 of the same weekday or 3 of the last 7 days with 6 hours of readings each."
        u.weekday != null -> "Usual by now: the median of your last 4 ${u.plural}' minutes in zone 2 and up, up to this time of day."
        else -> "Your usual: the middle half of your readings in each half hour over the last ${u.days} days."
    }
    fun rest(r: ProRest?) = r?.let { "Resting: \"${it.mark.words}\" = inside your usual range, the middle half of your band's resting heart rate over the 30 days before (${it.lo}–${it.hi} bpm, ${it.days} days), as HEART shows it." }
        ?: "Resting needs 7 of the band's resting values in the last 30 days to compare against."
    fun event(e: ProEvent, z: Zones?) = when (e.kind) {
        ProKind.ENTRY -> "Entered: the first minute of at least ${HrPro.ENTRY_MIN} minutes in a row at zone 2 or higher" + (z?.let { " (${it.bounds[1]} bpm and up)" } ?: "") + ", after ${HrPro.ENTRY_BELOW} minutes below."
        ProKind.HIGH -> HIGH
        ProKind.LOW -> LOW
        ProKind.BEST -> "Lowest minute (30 days): the lowest minute in the last 30 days Air Live holds."
        ProKind.SESSION -> "A recording you started in Air Live."
        ProKind.RISE -> "A rise: 25 bpm or more above the lowest of the 5 minutes before."
        ProKind.RECOV -> "Recovery: how far your heart rate fell 1 and 2 minutes after an effort ended."
        ProKind.NOTE -> "A note you added on the graph, kept only on this phone."
    }
}
