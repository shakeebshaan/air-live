package app.small.airlive

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 5.2 row 16a (user ask, 15 Dec, their Heart graph on REDLINE, Day: "Redesign this is not usable"): the redesigned graph's
 * logic, pure so it is unit tested. The readout above the plot (the latest reading, or the minute under the finger),
 * the one line of facts under the plot, the y axis (round gridlines, a span of 40 bpm or more), the x ticks (true hours,
 * labels centred under them, never overlapping) and the line's columns (a 1-minute line, gaps of more than 10 minutes
 * left open, each column's lowest and highest for the faint band behind it).
 */

/** The readout: [bpm] null = no reading at [atMs] ([gap] = why, when a gap covers it); [now] = the latest live minute. */
data class HrRead(val bpm: Int?, val zone: Int?, val atMs: Long, val src: HrSrc, val now: Boolean, val gap: GapWhy? = null)

/** The y axis: [lo]..[hi] bpm with a gridline every [step] (round numbers). */
data class HrYAxis(val lo: Int, val hi: Int, val step: Int) {
    /** The round gridlines: the step's multiples from [lo] up (6.0 P-49: [lo] itself may sit between two, on a 10). */
    val lines: List<Int> get() = (Math.floorDiv(lo + step - 1, step) * step..hi step step).toList()
}

/** An x tick at a true time; [label] null = the mark only (its label would leave the canvas). */
data class HrXTick(val ms: Long, val x: Float, val label: String?)

object HeartRead {
    /** A lifted finger keeps its minute this long, then the readout goes back to now. */
    const val HOLD_MS = 3000L
    /** The line stays one line across holes up to this long; a longer one is a gap. */
    const val LINE_GAP_MS = 10 * 60_000L
    /** The y axis spans at least this many bpm. */
    const val MIN_SPAN = 40
    /** The newest reading reads "Now" while it is this fresh. */
    const val NOW_MS = 3 * 60_000L

    // ------------------------------------------------------------------------------------------ the readout

    /** The newest reading of [v] (a past range: its last one), or null when the range has none. */
    fun latest(v: HrView, zones: Zones?): HrRead? {
        val s = v.min
        val i = (s.size - 1 downTo 0).firstOrNull { !s.v[it].isNaN() } ?: return null
        val bpm = s.v[i].roundToInt()
        val at = s.tAt(i)
        return HrRead(bpm, zones?.zoneOf(bpm), at, srcOf(s, i), v.nowMs - at < NOW_MS + s.stepMs && v.win.toMs >= v.nowMs)
    }

    /**
     * The reading of the minute under the finger at [t]: that minute's value, else the nearest within 2 points (a
     * column between two minutes), else no reading with the gap's reason when a gap covers [t].
     */
    fun at(v: HrView, t: Long, zones: Zones?): HrRead {
        val s = v.min
        if (s.size == 0) return HrRead(null, null, t, HrSrc.NONE, false, gapAt(v, t))
        val i0 = s.indexAt(t).coerceIn(0, s.size - 1)
        val i = sequenceOf(0, -1, 1, -2, 2).map { i0 + it }.firstOrNull { it in 0 until s.size && !s.v[it].isNaN() }
            ?: return HrRead(null, null, s.tAt(i0), HrSrc.NONE, false, gapAt(v, t))
        val bpm = s.v[i].roundToInt()
        return HrRead(bpm, zones?.zoneOf(bpm), s.tAt(i), srcOf(s, i), false)
    }

    private fun srcOf(s: HrSeries, i: Int): HrSrc = HrSrc.entries.getOrElse(s.src[i].toInt()) { HrSrc.NONE }

    private fun gapAt(v: HrView, t: Long): GapWhy? = v.gaps.firstOrNull { t >= it.fromMs && t < it.toMs }?.why

    /** Where a reading came from, in the readout's words. */
    fun srcWords(r: HrRead): String = when {
        r.bpm == null -> r.gap?.let { "No reading · ${it.words}" } ?: "No reading"
        r.src == HrSrc.LIVE -> "Band live"
        else -> "Health Connect"
    }

    // ------------------------------------------------------------------------------------------ the facts under the plot

    /** "+0.4", "−0.3", and "±0.0" for anything that rounds to zero (never "−0.0"). */
    fun signed1(x: Double): String = if (abs(x) < 0.05) "±0.0" else (if (x > 0) "+" else "−") + Fmt.num(abs(x), 1)

    /**
     * The facts of the minute at [t] that have a value, in this order: activity, steps (the 5 minutes holding it), sleep
     * stage, place ([single] day only), HRV, the night's oxygen, breathing and skin temperature. Empty when none has one.
     */
    fun facts(data: DataExtra?, t: Long, single: Boolean): List<String> {
        val d = data?.lanesAt(t) ?: return emptyList()
        val m = d.minuteOf(t)
        val out = ArrayList<String>()
        // 6.0 row 3 (C-57): a chip keeps its source when it is not the band's ("phone", "worked out"), as the lanes say it
        d.acts.filter { t >= it.fromMs && t < it.toMs }.let { a -> a.firstOrNull { it.src != ActSrc.PHONE } ?: a.firstOrNull() }
            ?.let { out += it.words + if (it.src == ActSrc.PHONE) " · phone" else "" }
        val a = m - Math.floorMod(m, 5)
        val band = (a until a + 5).sumOf { d.steps?.getOrNull(it)?.coerceAtLeast(0) ?: 0 }
        val steps = d.stepsIn(a, a + 5)
        if (steps > 0) out += "${Fmt.count(steps)} steps in 5 min" + if (band == 0) " · phone" else ""
        d.stageAt(t)?.let { out += STAGES[it] + if (it == 0) " in the night" else " sleep" } ?: run { if (d.asleepAt(t)) out += "Asleep" }
        if (single) d.places?.firstOrNull { t >= it.fromMs && t < it.toMs }?.name?.let { out += it }
        val live = d.hrvLive?.getOrNull(((t - d.startMs) / 300_000L).toInt())?.takeIf { !it.isNaN() }
        val night = d.night?.takeIf { t >= it.fromMs && t < it.toMs }
        when {
            live != null -> out += "HRV ${live.roundToInt()} ms · ${ReadyWords.BY_US}" // round 8 P-128 (1): never a bare "worked out" (it read as "you worked out")
            night != null && d.hrvNight != null -> out += "HRV ${d.hrvNight.roundToInt()} ms"
        }
        night?.let { n ->
            n.spo2?.let { out += "SpO2 ${Fmt.num(it, 1)} %" }
            n.breath?.let { out += "${Fmt.num(it, 1)} breaths/min" }
            n.skin?.let { out += "skin ${signed1(it)} °C" }
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ the y axis

    private val STEPS = intArrayOf(10, 20, 25, 30, 40, 50, 60)

    /**
     * Round gridlines over the readings [lo]..[hi] (null = none yet: 50 to 130): padded 5 bpm, at least [MIN_SPAN] bpm
     * (widened around the middle), then the smallest round step that gives 3 to 6 lines, the ends on that step.
     */
    fun yAxis(lo: Float?, hi: Float?): HrYAxis {
        var a = (lo ?: 60f) - 5f
        var b = (hi ?: 120f) + 5f
        if (b - a < MIN_SPAN) { val mid = (a + b) / 2f; a = mid - MIN_SPAN / 2f; b = mid + MIN_SPAN / 2f }
        a = max(a, 20f)
        for (st in STEPS) {
            val l = (floor(a / st) * st).toInt()
            val h = (ceil(b / st) * st).toInt()
            val n = (h - l) / st + 1
            // 6.0 P-49: the floor is the 10 under the padded low (a 52 low = 40), never a whole step lower (30)
            if (n <= 6) return HrYAxis(max(l, (floor(a / 10f) * 10).toInt()), h, st)
        }
        val st = 100
        return HrYAxis((floor(a / st) * st).toInt(), (ceil(b / st) * st).toInt(), st)
    }

    // ------------------------------------------------------------------------------------------ the x ticks

    private val TICK_MIN = longArrayOf(1, 2, 5, 10, 15, 30, 60, 120, 180, 360, 720, 1440, 2880, 10080)

    /** The label of a tick at [ms] for a step of [stepMin] minutes ([short] = hours as "6", for large text). */
    fun tickLabel(ms: Long, stepMin: Long, zone: ZoneId, short: Boolean, multiDay: Boolean, endOfRange: Boolean): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val midnight = t.toLocalTime() == LocalTime.MIDNIGHT
        // a day's end reads 24 (its 00:00 belongs to the next day)
        val h = if (midnight && endOfRange && !multiDay) 24 else t.hour
        return when {
            stepMin >= 2880 -> "${t.dayOfMonth} " + t.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK)
            stepMin >= 1440 -> Fmt.weekday(t.toLocalDate())
            midnight && multiDay -> Fmt.weekday(t.toLocalDate())
            stepMin < 60 -> String.format(java.util.Locale.US, "%02d:%02d", h, t.minute)
            short -> "$h"
            else -> String.format(java.util.Locale.US, "%02d:00", h)
        }
    }

    /**
     * Ticks at true times (local hours from midnight, or whole days) over [d0]..[d1] drawn on [plotL]..[plotR] of a canvas
     * [canvasW] wide: the smallest step at least [pitch] px apart whose labels, each centred under its tick, keep [gap] px
     * apart. A label that would leave the canvas is dropped (its mark stays). [width] = a label's width in px.
     */
    fun xTicks(
        d0: Double, d1: Double, plotL: Float, plotR: Float, canvasW: Float, zone: ZoneId, short: Boolean, multiDay: Boolean,
        gap: Float, pitch: Float, width: (String) -> Float,
    ): List<HrXTick> {
        if (d1 <= d0 || plotR <= plotL) return emptyList()
        val span = d1 - d0
        for (stepMin in TICK_MIN) {
            val per = span / (stepMin * 60_000.0)
            if (per > 40 || (plotR - plotL) / per < pitch) continue
            val ts = times(d0.toLong(), d1.toLong(), stepMin, zone)
            val out = ArrayList<HrXTick>(ts.size)
            var lastR = Float.NEGATIVE_INFINITY
            var ok = true
            for (ms in ts) {
                val x = (plotL + (ms - d0) / span * (plotR - plotL)).toFloat()
                val lab = tickLabel(ms, stepMin, zone, short, multiDay, ms.toDouble() >= d1 - 1)
                val w = width(lab)
                val l = x - w / 2f; val r = x + w / 2f
                if (l < 0f || r > canvasW) { out += HrXTick(ms, x, null); continue }
                if (l < lastR + gap) { ok = false; break }
                out += HrXTick(ms, x, lab)
                lastR = r
            }
            if (ok && out.count { it.label != null } >= 1) return out
        }
        return emptyList()
    }

    /** Local times on a [stepMin] grid from midnight (days: every [stepMin] / 1440 days) within [a]..[b]. */
    fun times(a: Long, b: Long, stepMin: Long, zone: ZoneId): List<Long> {
        val out = ArrayList<Long>()
        val startDay = Instant.ofEpochMilli(a).atZone(zone).toLocalDate()
        var t: LocalDateTime = startDay.atStartOfDay()
        var guard = 0
        while (guard++ < 2000) {
            val ms = t.atZone(zone).toInstant().toEpochMilli()
            if (ms > b) break
            if (ms >= a) out += ms
            t = if (stepMin >= 1440) t.plusDays(stepMin / 1440) else {
                val next = t.plusMinutes(stepMin)
                // the grid restarts at each midnight (so 6-hour ticks stay on 0, 6, 12, 18 across a DST change)
                if (next.toLocalDate() != t.toLocalDate()) next.toLocalDate().atStartOfDay() else next
            }
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ the line's columns

    /**
     * Per pixel column over [d0]..[d1]: the mean of its points ([mean], NaN = none), its lowest and highest ([lo], [hi],
     * from each minute's own lowest and highest) and whether the line joins it to the column before ([join]: the time
     * from the last point before to its first is [gapMs] or less, [LINE_GAP_MS] by default). Buffers are reused while big enough.
     */
    class Cols {
        var n = 0; private set
        var mean = FloatArray(0); private set
        var lo = FloatArray(0); private set
        var hi = FloatArray(0); private set
        var join = BooleanArray(0); private set
        private var first = LongArray(0)
        private var last = LongArray(0)
        private var cnt = IntArray(0)

        fun build(s: HrSeries, d0: Double, d1: Double, cols: Int, gapMs: Long = LINE_GAP_MS): Cols {
            n = max(0, cols)
            if (mean.size < n) { mean = FloatArray(n); lo = FloatArray(n); hi = FloatArray(n); join = BooleanArray(n); first = LongArray(n); last = LongArray(n); cnt = IntArray(n) }
            java.util.Arrays.fill(mean, 0, n, 0f); java.util.Arrays.fill(lo, 0, n, Float.NaN); java.util.Arrays.fill(hi, 0, n, Float.NaN)
            java.util.Arrays.fill(join, 0, n, false); java.util.Arrays.fill(cnt, 0, n, 0)
            if (n == 0 || s.size == 0 || d1 <= d0) { java.util.Arrays.fill(mean, 0, n, Float.NaN); return this }
            val per = (d1 - d0) / n
            // one point before and after the view, so the line runs to the edges
            var prevT = Long.MIN_VALUE
            val i0 = max(0, ((d0 - s.t0) / s.stepMs).toInt() - 1)
            val i1 = min(s.size - 1, ((d1 - s.t0) / s.stepMs).toInt() + 1)
            var k = i0 - 1
            while (k >= 0 && s.v[k].isNaN()) k--
            if (k >= 0) prevT = s.tAt(k)
            var lastCol = -1
            for (i in i0..i1) {
                val x = s.v[i]
                if (x.isNaN()) continue
                val t = s.tAt(i)
                val c = floor((t - d0) / per).toInt().coerceIn(0, n - 1)
                if (cnt[c] == 0) {
                    first[c] = t
                    // joins the column before when the hole since the previous point is short
                    join[c] = prevT != Long.MIN_VALUE && t - prevT <= gapMs + s.stepMs && lastCol >= 0
                }
                cnt[c]++; mean[c] += x; last[c] = t
                val l = if (s.lo[i].isNaN()) x else s.lo[i]; val h = if (s.hi[i].isNaN()) x else s.hi[i]
                lo[c] = if (lo[c].isNaN()) l else min(lo[c], l)
                hi[c] = if (hi[c].isNaN()) h else max(hi[c], h)
                prevT = t; lastCol = c
            }
            for (c in 0 until n) mean[c] = if (cnt[c] == 0) Float.NaN else mean[c] / cnt[c]
            return this
        }
    }
}
