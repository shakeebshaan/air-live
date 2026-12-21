package app.small.airlive

import android.content.Context
import android.content.Intent
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.14 fork D: W3 the best time to charge the band. From the band's own battery readings (kept in filesDir/charge
 * whenever the percentage changes while the band is linked, and every 30 minutes; plus the band_battery_pct column of the
 * recordings) and 4 weeks of steps, workouts and sleep by hour: the drain an hour (falling stretches), the charge rate
 * (rising stretches; "not measured yet" until one is seen, and no rate is assumed), and the waking window with no sleep and
 * the fewest workouts and steps, weekdays and weekends apart. Fewer than 14 days of data: no suggestion, with the count.
 * One reminder at the window's start (off by default; inexact; at most once a day) on the app's Smart reminders channel.
 * Pure here; Android glue in ChargeAndroid.kt.
 */

object ChargeKeys {
    /** The reminder at the window's start. */
    const val REMIND = "w3.remind"
}

/** One band battery reading: epoch ms and percent. */
data class BattRead(val t: Long, val pct: Int)

/** A run of readings one way (no gap over [ChargeMath.GAP_MS]): its change in points and its least-squares slope (points an hour). */
data class BattStretch(val from: Long, val to: Long, val n: Int, val change: Int, val perHour: Double) {
    val hours: Double get() = (to - from) / 3_600_000.0
}

/** A rate (points an hour, positive) and what stands behind it. */
data class BattRate(val perHour: Double, val stretches: Int, val hours: Double)

/** One local day by hour (24 each): band steps, minutes asleep, minutes in a workout or recording. */
class DayHours(val date: LocalDate, val steps: IntArray, val sleep: IntArray, val work: IntArray) {
    val weekend: Boolean get() = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
}

/** The window for weekdays or weekends ([fromMin] to [toMin], minutes of the day) and what falls in it over the [days] behind it. */
data class ChargeWindow(
    val weekend: Boolean, val fromMin: Int, val toMin: Int, val days: Int,
    /** Days of this kind with sleep or a workout inside the window (0 and 0 = nothing lost). */
    val sleepDays: Int, val workDays: Int,
    /** The median steps in the window's hours on those days. */
    val steps: Int,
)

/** W3's result. */
data class ChargePlan(
    /** Days of data in the last 28 (band steps and a night recorded), weekdays and weekend days among them. */
    val days: Int, val weekdays: Int, val weekends: Int,
    val drain: BattRate?, val charge: BattRate?,
    /** Minutes on the charger to put back a day's drain (rounded up to 10; null until both rates are measured). */
    val minutes: Int?,
    val weekday: ChargeWindow?, val weekend: ChargeWindow?,
    /** Battery readings behind the rates. */
    val reads: Int,
    /** Hours of falling stretches so far (the drain shows from [ChargeMath.MIN_DRAIN_H]). */
    val drainHours: Double = 0.0,
) {
    val enough: Boolean get() = days >= ChargeMath.MIN_DAYS
}

data class ChargeUi(
    val ready: Boolean = false,
    val plan: ChargePlan? = null,
    /** When the plan was last worked out (epoch ms; 0 = not yet). */
    val at: Long = 0L,
    val working: Boolean = false,
)

sealed interface ChargeCmd {
    /** Delete all data removed filesDir/charge: drop the live state too. */
    data object Cleared : ChargeCmd
    /** Work the plan out again now (its screen opened). */
    data object Refresh : ChargeCmd
}

/** The battery log: what is kept, and the readings of a recording's CSV. */
object ChargeLog {
    /** A reading is kept when the percentage changed, and every 30 minutes while it holds (so a gap means the band was away). */
    const val HOLD_MS = 30 * 60_000L

    fun keep(last: BattRead?, pct: Int, now: Long): Boolean = pct in 0..100 && (last == null || last.pct != pct || now - last.t >= HOLD_MS)

    fun line(r: BattRead): String = "${r.t},${r.pct}\n"

    fun parse(text: String): List<BattRead> = text.lineSequence().mapNotNull { l ->
        val p = l.trim().split(',')
        if (p.size < 2) null else {
            val t = p[0].toLongOrNull(); val v = p[1].toIntOrNull()
            if (t == null || v == null || v !in 0..100) null else BattRead(t, v)
        }
    }.sortedBy { it.t }.toList()

    /** A recording's CSV (time_utc first, band_battery_pct the 6th column): its readings, thinned by [keep]. */
    fun fromCsv(lines: Sequence<String>): List<BattRead> {
        val out = ArrayList<BattRead>()
        var col = 5
        for ((k, l) in lines.withIndex()) {
            val p = l.split(',')
            if (k == 0 && p.firstOrNull() == "time_utc") { col = p.indexOf("band_battery_pct").takeIf { it >= 0 } ?: return emptyList(); continue }
            val v = p.getOrNull(col)?.trim()?.toIntOrNull() ?: continue
            val t = try { Instant.parse(p[0].trim()).toEpochMilli() } catch (_: Exception) { continue }
            if (keep(out.lastOrNull(), v, t)) out += BattRead(t, v)
        }
        return out
    }
}

object ChargeMath {
    const val SPAN_DAYS = 28
    const val MIN_DAYS = 14
    /** Days of one kind (weekdays or weekend days) a window needs. */
    const val MIN_KIND_DAYS = 4
    /** A gap longer than this between readings ends a stretch (the band was not linked: nothing known in between). */
    const val GAP_MS = 3 * 3_600_000L
    /** Falling stretches: at least half an hour and one point each; the drain shows from 6 hours of them. */
    const val MIN_STRETCH_H = 0.5
    const val MIN_DRAIN_H = 6.0
    /** A rising stretch counts from 5 points. */
    const val MIN_RISE = 5
    /** An hour counts as waking when the band counted steps in it on at least this share of the days. */
    const val AWAKE_SHARE = 0.75
    /** The plan is worked out again after this long. */
    const val REPLAN_MS = 60 * 60_000L

    /** Least-squares slope of percent against hours. */
    fun slope(seg: List<BattRead>): Double {
        if (seg.size < 2) return 0.0
        val t0 = seg.first().t
        val xs = seg.map { (it.t - t0) / 3_600_000.0 }
        val ys = seg.map { it.pct.toDouble() }
        val mx = xs.average(); val my = ys.average()
        var sxy = 0.0; var sxx = 0.0
        for (k in xs.indices) { sxy += (xs[k] - mx) * (ys[k] - my); sxx += (xs[k] - mx) * (xs[k] - mx) }
        return if (sxx == 0.0) 0.0 else sxy / sxx
    }

    /** The readings cut into runs that go one way (equal values join either), at each turn and each gap over [GAP_MS]. */
    fun stretches(reads: List<BattRead>): List<BattStretch> {
        val r = reads.sortedBy { it.t }.distinctBy { it.t }
        val out = ArrayList<BattStretch>()
        if (r.size < 2) return out
        var start = 0
        var dir = 0
        fun close(end: Int) {
            if (end > start && dir != 0) {
                val seg = r.subList(start, end + 1)
                out += BattStretch(seg.first().t, seg.last().t, seg.size, seg.last().pct - seg.first().pct, slope(seg))
            }
        }
        for (i in 1 until r.size) {
            if (r[i].t - r[i - 1].t > GAP_MS) { close(i - 1); start = i; dir = 0; continue }
            val d = Integer.signum(r[i].pct - r[i - 1].pct)
            if (d == 0) continue
            if (dir == 0) { dir = d; continue }
            if (d != dir) {
                close(i - 1)
                // the new run starts at the turn: the last reading of a run of equal values before it
                var s = i - 1
                while (s > start && r[s - 1].pct == r[i - 1].pct) s--
                start = s
                dir = d
            }
        }
        close(r.lastIndex)
        return out
    }

    /** Drain: the falling stretches' slopes, weighted by their hours; null below [MIN_DRAIN_H] hours of them. */
    fun drain(st: List<BattStretch>): BattRate? {
        val f = st.filter { it.change <= -1 && it.hours >= MIN_STRETCH_H && it.perHour < 0 }
        val h = f.sumOf { it.hours }
        if (h < MIN_DRAIN_H) return null
        return BattRate(-f.sumOf { it.perHour * it.hours } / h, f.size, h)
    }

    /** Hours of falling stretches so far (the "has" of "needs 6 hours"). */
    fun drainHours(st: List<BattStretch>): Double = st.filter { it.change <= -1 && it.hours >= MIN_STRETCH_H && it.perHour < 0 }.sumOf { it.hours }

    /** Charge rate: the rising stretches of [MIN_RISE] points or more, weighted by their hours; null = not measured yet. */
    fun charge(st: List<BattStretch>): BattRate? {
        val f = st.filter { it.change >= MIN_RISE && it.hours > 0 && it.perHour > 0 }
        val h = f.sumOf { it.hours }
        if (f.isEmpty() || h <= 0) return null
        return BattRate(f.sumOf { it.perHour * it.hours } / h, f.size, h)
    }

    /** Minutes on the charger for a day's drain (24 h of it), rounded up to 10, at least 10, at most 180. */
    fun need(drain: BattRate, charge: BattRate): Int {
        val m = drain.perHour * 24 / charge.perHour * 60
        return (ceil(m / 10.0).toInt() * 10).coerceIn(10, 180)
    }

    /** One local day by hour from the band's steps a minute and the spans (epoch ms) of sleep and workouts. */
    fun hoursOf(d: LocalDate, zone: ZoneId, stepsPerMin: IntArray?, sleeps: List<Pair<Long, Long>>, works: List<Pair<Long, Long>>): DayHours {
        val start = d.atStartOfDay(zone)
        val steps = IntArray(24)
        stepsPerMin?.forEachIndexed { m, v -> if (v > 0) steps[start.plusMinutes(m.toLong()).hour] += v }
        fun minutes(spans: List<Pair<Long, Long>>): IntArray = IntArray(24) { h ->
            val a = d.atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
            val b = a + 3_600_000L
            (spans.sumOf { (x, y) -> max(0L, min(b, y) - max(a, x)) } / 60_000L).toInt().coerceAtMost(60)
        }
        return DayHours(d, steps, minutes(sleeps), minutes(works))
    }

    private fun median(v: List<Int>): Int {
        if (v.isEmpty()) return 0
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else ((s[s.size / 2 - 1] + s[s.size / 2]) / 2.0).roundToInt()
    }

    /**
     * The window for one kind of day: whole hours ([lenMin] rounded up to hours, 1 when unknown) starting on the hour,
     * among the waking hours (steps on [AWAKE_SHARE] of the days, no sleep on any). The fewest days with sleep in it, then
     * with a workout, then the fewest steps (median), then the earliest. Null below [MIN_KIND_DAYS] days of the kind.
     */
    fun window(days: List<DayHours>, weekend: Boolean, lenMin: Int?): ChargeWindow? {
        val ds = days.filter { it.weekend == weekend }
        if (ds.size < MIN_KIND_DAYS) return null
        val k = lenMin?.let { ceil(it / 60.0).toInt().coerceIn(1, 3) } ?: 1
        data class Cand(val h: Int, val sleep: Int, val work: Int, val steps: Int)
        val cands = (0..24 - k).mapNotNull { h ->
            val hrs = h until h + k
            val awake = hrs.all { x -> ds.count { it.steps[x] > 0 } >= ceil(ds.size * AWAKE_SHARE) }
            if (!awake) null else Cand(
                h, ds.count { d -> hrs.any { d.sleep[it] > 0 } }, ds.count { d -> hrs.any { d.work[it] > 0 } },
                median(ds.map { d -> hrs.sumOf { d.steps[it] } }),
            )
        }
        val best = cands.minWithOrNull(compareBy<Cand>({ it.sleep }, { it.work }, { it.steps }, { it.h })) ?: return null
        val from = best.h * 60
        return ChargeWindow(weekend, from, from + (lenMin ?: 60).coerceAtMost(k * 60), ds.size, best.sleep, best.work, best.steps)
    }

    fun plan(reads: List<BattRead>, days: List<DayHours>): ChargePlan {
        val st = stretches(reads)
        val drain = drain(st)
        val charge = charge(st)
        val minutes = if (drain != null && charge != null) need(drain, charge) else null
        val enough = days.size >= MIN_DAYS
        return ChargePlan(
            days.size, days.count { !it.weekend }, days.count { it.weekend }, drain, charge, minutes,
            if (enough) window(days, false, minutes) else null, if (enough) window(days, true, minutes) else null, reads.size,
            drainHours(st),
        )
    }

    /** "Charge 10:00 to 10:40 on weekdays: no sleep and no workout is lost." */
    fun sentence(w: ChargeWindow): String =
        "Charge ${Fmt.clock(w.fromMin)} to ${Fmt.clock(w.toMin)} on ${if (w.weekend) "weekends" else "weekdays"}: ${lost(w)}"

    fun lost(w: ChargeWindow): String {
        if (w.sleepDays == 0 && w.workDays == 0) return "no sleep and no workout is lost."
        val kind = if (w.weekend) "weekend days" else "weekdays"
        return listOfNotNull(
            if (w.sleepDays > 0) "sleep on ${w.sleepDays} of ${w.days} $kind" else null,
            if (w.workDays > 0) "a workout on ${w.workDays} of ${w.days} $kind" else null,
        ).joinToString(" and ") + " fell in it."
    }

    /** "10:00–10:40". */
    fun span(w: ChargeWindow): String = Fmt.clock(w.fromMin) + "–" + Fmt.clock(w.toMin)
}

/** W3's reminder: when it goes next. */
object ChargeRemind {
    /** A window kept for the reminder: "600-640". */
    fun spanLine(w: ChargeWindow?): String = w?.let { "${it.fromMin}-${it.toMin}" }.orEmpty()

    fun parseSpan(s: String?): Pair<Int, Int>? {
        val p = s?.split('-') ?: return null
        val a = p.getOrNull(0)?.toIntOrNull() ?: return null
        val b = p.getOrNull(1)?.toIntOrNull() ?: return null
        return if (a in 0 until 24 * 60 && b > a) a to b else null
    }

    fun weekendDay(d: LocalDate): Boolean = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY

    /** The next window start after [now] on a day with no reminder sent yet (after [sentOn]); null = no window to remind of. */
    fun next(now: Long, zone: ZoneId, weekday: Pair<Int, Int>?, weekend: Pair<Int, Int>?, sentOn: LocalDate?): Long? {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        for (k in 0..7) {
            val d = today.plusDays(k.toLong())
            if (sentOn != null && !d.isAfter(sentOn)) continue
            val w = (if (weekendDay(d)) weekend else weekday) ?: continue
            val t = d.atStartOfDay(zone).plusMinutes(w.first.toLong()).toInstant().toEpochMilli()
            if (t > now) return t
        }
        return null
    }

    /** True = an alarm that arrives at [now] still falls inside today's window (Android may deliver an inexact one late). */
    fun due(now: Long, zone: ZoneId, weekday: Pair<Int, Int>?, weekend: Pair<Int, Int>?, sentOn: LocalDate?): Boolean {
        val z = Instant.ofEpochMilli(now).atZone(zone)
        val d = z.toLocalDate()
        if (sentOn == d) return false
        val w = (if (weekendDay(d)) weekend else weekday) ?: return false
        val m = z.hour * 60 + z.minute
        return m >= w.first - 5 && m < w.second
    }
}

object ChargeText {
    /** One privacy paragraph. */
    const val PRIVACY = "Best time to charge (4.14): Air Live keeps the band's battery percentage with its time in the app's private " +
        "storage on this phone (filesDir/charge) whenever it changes while the band is linked, and every 30 minutes while it holds, " +
        "until Delete all history. To work out the window it also reads, on this phone, the battery column of your recordings and 4 " +
        "weeks of the band's steps, workouts and sleep by hour; the window it picks is kept in the same folder for the reminder. " +
        "The reminder, if you switch it on, is one notification on this phone. Nothing leaves the phone."
    val CARDS: Map<String, Src> = mapOf("Best time to charge" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        "Best time to charge" to "a window picked by fixed rules from counts of sleep, workouts and steps by hour; the counts and both rates are listed under it",
    )
    val FEATURES: Map<String, String> = mapOf(
        "The best time to charge the band" to "a suggestion of when to charge the band, from your waking hours with the least going on",
    )
    val NUMS: List<Num> = listOf(
        Num("chargeDrain", Src.WORKED, listOf("How fast the band's battery falls"),
            not = "Not the band's own estimate of the days it has left.",
            weak = "Only stretches while the band was linked to this phone count; hours away from the phone are missing, and a busy day drains faster than a quiet one."),
        Num("chargeRate", Src.WORKED, listOf("How fast the band's battery fills"),
            not = "Not the charger's rating or the maker's charge time.",
            weak = "Seen only while the band stays linked to this phone on its charger; the last few percent to full often go slower."),
    )
}

/** W3's part on the outside hub. */
object ChargePart : OutPart {
    /** The last reading kept (the glue sets it from the log at start). */
    @Volatile var last: BattRead? = null
    private var planAt = 0L

    override fun init(app: Context) {
        Out.set { it.copy(charge = it.charge.copy(ready = true)) }
        ChargeDroid.init(app)
    }

    override fun onSecond(now: Long, s: UiState) {
        val pct = s.batteryPct
        if (s.connected && pct != null && ChargeLog.keep(last, pct, now)) {
            val r = BattRead(now, pct)
            last = r
            ChargeDroid.append(r)
        }
        if (now - planAt >= ChargeMath.REPLAN_MS) { planAt = now; ChargeDroid.plan(s) }
    }

    override fun cmd(c: OutCmd) {
        when (c) {
            is OutCmd.Switch -> if (c.key == ChargeKeys.REMIND) ChargeDroid.arm()
            is OutCmd.Charge -> when (c.c) {
                ChargeCmd.Cleared -> { last = null; planAt = 0L; Out.set { it.copy(charge = ChargeUi(ready = true)) } }
                ChargeCmd.Refresh -> { planAt = System.currentTimeMillis(); ChargeDroid.plan(Out.ui()) }
            }
            else -> {}
        }
    }

    override fun alarm(app: Context, i: Intent): Boolean = ChargeDroid.alarm(app, i)
}
