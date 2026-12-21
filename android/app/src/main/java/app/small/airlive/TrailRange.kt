package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/*
 * Air Live 5.1 B "TRAILS": the day's trails over a day, a week, a month, a year and all time. Pure parts (tested off the
 * phone): the periods (week Monday to Sunday, in the phone's time zone), each day's trail boiled down once ([DayBase]:
 * the line simplified with every change of heart zone and way of moving kept, its legs, stays, walks and 25 m cells), and
 * the range view the screen draws ([RangeView]: one line in time order, the paths walked on many days thicker, stays
 * summed per place, the numbers against the previous same range, the day tiles). Every number comes from the existing leg,
 * stay and D20 code: nothing here estimates.
 */

enum class TrailRange(val label: String) { DAY("Day"), WEEK("Week"), MONTH("Month"), YEAR("Year"), ALL("All") }

/** How the lines are coloured on WEEK and longer (DAY is always by heart zone). */
enum class TrailColour(val label: String) { ZONE("Zone"), DAY("Day"), MODE("Mode") }

/** A period of [range] from [from] to [to], both included (local dates). */
data class Period(val range: TrailRange, val from: LocalDate, val to: LocalDate) {
    fun has(d: LocalDate) = !d.isBefore(from) && !d.isAfter(to)
}

object TrailRanges {
    /**
     * The period of [r] holding [ref]; ALL runs from the first kept day ([first], else [today]) to [today]. 5.1.2 B: a WEEK
     * from [weekFrom] when given (the last 7 days and the 7-day spans before them), else Monday to Sunday.
     */
    fun period(r: TrailRange, ref: LocalDate, first: LocalDate?, today: LocalDate, weekFrom: LocalDate? = null): Period = when (r) {
        TrailRange.DAY -> Period(r, ref, ref)
        TrailRange.WEEK -> (weekFrom ?: ref.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))).let { Period(r, it, it.plusDays(6)) }
        TrailRange.MONTH -> ref.withDayOfMonth(1).let { Period(r, it, it.with(TemporalAdjusters.lastDayOfMonth())) }
        TrailRange.YEAR -> ref.withDayOfYear(1).let { Period(r, it, it.with(TemporalAdjusters.lastDayOfYear())) }
        TrailRange.ALL -> Period(r, minOf(first ?: today, today), today)
    }

    /** 5.1.2 B: the last 7 days ending [today] (Activity's TRAILS card; set against the 7 days before). */
    fun last7(today: LocalDate): Period = Period(TrailRange.WEEK, today.minusDays(6), today)

    /**
     * 6.0 (C-54): a WEEK's name says what it holds. Monday to Sunday is a week ("This week" while it holds [today], else
     * "Week"); any other 7 days in a row (the last 7 days Activity opens, and the 7-day spans stepped back from it) is
     * "Last 7 days" while it ends today, else "7 days".
     */
    fun weekTitle(p: Period, today: LocalDate): String = when {
        p.from.dayOfWeek == DayOfWeek.MONDAY -> if (p.has(today)) "This week" else "Week"
        p.to == today -> "Last 7 days"
        else -> "7 days"
    }

    /** 6.0 (C-54): what a delete removes: the period cut at [today] (a day to come has no trail to delete). */
    fun deleteSpan(p: Period, today: LocalDate): Period = Period(p.range, p.from, minOf(p.to, today))

    /**
     * 6.0 (C-54): the delete row names its dates, so it deletes exactly what it says: "Sun 13 Dec", "11–17 Dec",
     * "28 Dec – 3 Jan", a whole past month "Nov 2026", this month so far "1–17 Dec".
     */
    fun deleteWords(p: Period, today: LocalDate): String {
        val d = deleteSpan(p, today)
        return when {
            d.from == d.to -> label(Period(TrailRange.DAY, d.from, d.to), today)
            p.range == TrailRange.MONTH && d.to == p.to -> label(p, today)
            else -> label(Period(TrailRange.WEEK, d.from, d.to), today)
        }
    }

    /** The next ([dir] 1) or previous (-1) period; null past today or before the first kept day, and for ALL. */
    fun step(p: Period, dir: Int, first: LocalDate?, today: LocalDate): Period? {
        if (p.range == TrailRange.ALL) return null
        val ref = when (p.range) {
            TrailRange.DAY -> p.from.plusDays(dir.toLong())
            TrailRange.WEEK -> p.from.plusWeeks(dir.toLong())
            TrailRange.MONTH -> p.from.plusMonths(dir.toLong())
            else -> p.from.plusYears(dir.toLong())
        }
        // a WEEK keeps its first day (Monday, or the last 7 days' first day)
        val n = period(p.range, ref, first, today, ref.takeIf { p.range == TrailRange.WEEK })
        if (n.from.isAfter(today)) return null
        if (first != null && n.to.isBefore(first)) return null
        return n
    }

    /** The previous same range (the one the numbers are set against); none for ALL. */
    fun prev(p: Period): Period? = when (p.range) {
        TrailRange.ALL -> null
        TrailRange.DAY -> Period(p.range, p.from.minusDays(1), p.from.minusDays(1))
        TrailRange.WEEK -> Period(p.range, p.from.minusWeeks(1), p.to.minusWeeks(1))
        TrailRange.MONTH -> p.from.minusMonths(1).let { Period(p.range, it, it.with(TemporalAdjusters.lastDayOfMonth())) }
        TrailRange.YEAR -> p.from.minusYears(1).let { Period(p.range, it, it.with(TemporalAdjusters.lastDayOfYear())) }
    }

    private fun mon(d: LocalDate) = d.month.getDisplayName(TextStyle.SHORT, Locale.UK).take(3)
    private fun wd(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.UK)

    /** The stepper's words: "Sun 13 Dec", "7–13 Dec", "28 Dec – 3 Jan", "Dec 2026", "2026", "Since 3 Mar 2026". */
    fun label(p: Period, today: LocalDate): String {
        val y = if (p.to.year != today.year) " ${p.to.year}" else ""
        return when (p.range) {
            TrailRange.DAY -> "${wd(p.from)} ${p.from.dayOfMonth} ${mon(p.from)}" + (if (p.from.year != today.year) " ${p.from.year}" else "")
            TrailRange.WEEK ->
                if (p.from.month == p.to.month) "${p.from.dayOfMonth}–${p.to.dayOfMonth} ${mon(p.to)}$y"
                else "${p.from.dayOfMonth} ${mon(p.from)} – ${p.to.dayOfMonth} ${mon(p.to)}$y"
            TrailRange.MONTH -> "${mon(p.from)} ${p.from.year}"
            TrailRange.YEAR -> "${p.from.year}"
            TrailRange.ALL -> "Since ${p.from.dayOfMonth} ${mon(p.from)} ${p.from.year}"
        }
    }

    /** The period's days up to [today] (a future day has no trail and is never "not recorded"). */
    fun days(p: Period, today: LocalDate): List<LocalDate> {
        val end = minOf(p.to, today)
        if (end.isBefore(p.from)) return emptyList()
        val n = ChronoUnit.DAYS.between(p.from, end)
        return (0..n).map { p.from.plusDays(it) }
    }

    /** A local day's start and end (epoch ms) in [zone]: 24 h, or 23 / 25 h on a clock-change day. */
    fun bounds(d: LocalDate, zone: ZoneId): Pair<Long, Long> =
        d.atStartOfDay(zone).toInstant().toEpochMilli() to d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    /** The local day a fix belongs to (by its own instant in [zone], so a time-zone change moves the day line, never the fix). */
    fun dayOf(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    /**
     * What the open period is set against: the previous same range cut to the same elapsed time (the same number of days,
     * the last one to the same clock time). A finished period: the whole previous one. Returns the days to sum with the
     * cut (epoch ms, null = whole day) of the last one, and the words ("vs yesterday by 19:30", "vs the same 5 days last week").
     */
    fun compare(p: Period, today: LocalDate, nowMs: Long, zone: ZoneId): Triple<List<LocalDate>, Long?, String>? {
        val q = prev(p) ?: return null
        val open = p.has(today)
        val word = when (p.range) { TrailRange.DAY -> "yesterday"; TrailRange.WEEK -> "last week"; TrailRange.MONTH -> "last month"; else -> "last year" }
        if (!open) return Triple(days(q, today), null, "vs $word")
        val k = ChronoUnit.DAYS.between(p.from, today).toInt() + 1
        val qd = days(q, today).take(k)
        if (qd.isEmpty()) return null
        val startToday = bounds(today, zone).first
        val sinceStart = nowMs - startToday
        val last = qd.last()
        val cut = bounds(last, zone).first + sinceStart
        val clock = Fmt.clock(java.time.LocalTime.ofSecondOfDay(((sinceStart / 1000).coerceIn(0, 86_399))))
        val words = when {
            p == last7(today) -> "vs the 7 days before"
            p.range == TrailRange.DAY -> "vs yesterday by $clock"
            else -> if (qd.size == 1) "vs the same day $word by $clock" else "vs the same ${qd.size} days $word"
        }
        return Triple(qd, cut, words)
    }
}

// ---------------------------------------------------------------- simplification that keeps the colours

object TrailSimplify {
    /**
     * Douglas-Peucker on [pts] with tolerance [tolM] metres, run separately on each stretch of one [key] (heart zone and
     * way of moving), so every point where the colour changes is kept, and on each side of a break ([brk] i = the line
     * breaks before point i: a gap of more than [TrailMath.GAP_MS] in raw fixes). Returns the kept indexes in order.
     */
    fun keep(pts: List<Pt>, key: (Int) -> Int, tolM: Double, brk: (Int) -> Boolean = { i -> pts[i].t - pts[i - 1].t > TrailMath.GAP_MS }): IntArray {
        val n = pts.size
        if (n <= 2) return IntArray(n) { it }
        val keep = BooleanArray(n)
        var a = 0
        for (i in 1..n) {
            val end = i == n || key(i) != key(i - 1) || brk(i)
            if (!end) continue
            val b = i - 1
            keep[a] = true; keep[b] = true
            if (b - a >= 2) dp(pts, a, b, tolM, keep)
            // the colour changes at i: the next stretch starts at the last point of this one (no hole in the line), except at a break
            a = if (i < n && !brk(i)) b else i
            if (i < n) keep[i] = true
        }
        var c = 0
        for (k in keep) if (k) c++
        val out = IntArray(c)
        var j = 0
        for (i in 0 until n) if (keep[i]) out[j++] = i
        return out
    }

    private fun dp(pts: List<Pt>, a0: Int, b0: Int, tol: Double, keep: BooleanArray) {
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(a0 to b0)
        // a flat local frame (metres) around the stretch's start: plenty for a few km
        val lat0 = pts[a0].lat
        val kx = 111_320.0 * kotlin.math.cos(Math.toRadians(lat0))
        val ky = 110_540.0
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b - a < 2) continue
            val ax = pts[a].lon * kx; val ay = pts[a].lat * ky
            val bx = pts[b].lon * kx; val by = pts[b].lat * ky
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            var far = -1.0; var at = -1
            for (i in a + 1 until b) {
                val px = pts[i].lon * kx - ax; val py = pts[i].lat * ky - ay
                val d = if (len2 < 1e-9) kotlin.math.hypot(px, py) else {
                    val t = ((px * dx + py * dy) / len2).coerceIn(0.0, 1.0)
                    kotlin.math.hypot(px - t * dx, py - t * dy)
                }
                if (d > far) { far = d; at = i }
            }
            if (far > tol && at > 0) {
                keep[at] = true
                stack.addLast(a to at); stack.addLast(at to b)
            }
        }
    }

    /**
     * Break flags of a thinned line: kept point q breaks when any point after the previous kept one, up to it, broke in
     * the source ([srcBrk]); the first point always does.
     */
    fun breaks(ix: IntArray, srcBrk: (Int) -> Boolean): BooleanArray = BooleanArray(ix.size) { q ->
        q == 0 || (ix[q - 1] + 1..ix[q]).any { srcBrk(it) }
    }

    /** The tolerance (m) for a range: the day keeps its fixes; longer ranges draw coarser lines. */
    fun tol(r: TrailRange): Double = when (r) {
        TrailRange.DAY -> 0.0
        TrailRange.WEEK -> 4.0
        TrailRange.MONTH -> 8.0
        TrailRange.YEAR, TrailRange.ALL -> 15.0
    }
}

// ---------------------------------------------------------------- one day, boiled down once

/** A leg's numbers only (the day's legs from [TrailMath.legs]). */
data class LegLite(val start: Long, val end: Long, val mode: Doing, val metres: Double)

/**
 * One day's trail for the range views, worked out once per day file: [pts] = the cleaned fixes simplified at 3 m with every
 * colour change kept, [zone] / [mode] per point (heart zone index as [trailIndex], the leg's way of moving or -1 between
 * legs), the legs, km per way, moving time, the stays, whether it had a walk (D9's rule on foot), and the 25 m cells walked
 * or cycled (D20's, with a point each).
 */
class DayBase(
    val date: LocalDate, val pts: List<Pt>, val zone: IntArray, val mode: IntArray, val legs: List<LegLite>, val km: Map<Doing, Double>,
    val movingS: Long, val stays: List<Stay>, val walk: Boolean, val cells: Map<Long, Pair<Double, Double>>, val raw: Int,
    /** The line breaks before point i (a gap in the raw fixes; kept points far apart in time on a straight street do not break). */
    val brk: BooleanArray = BooleanArray(pts.size) { it == 0 },
) {
    val footKm: Double get() = (km[Doing.WALK] ?: 0.0) + (km[Doing.RUN] ?: 0.0)
    val bikeKm: Double get() = km[Doing.BIKE] ?: 0.0
    val vehicleKm: Double get() = km[Doing.VEHICLE] ?: 0.0
    /** 6.0 C-71: on foot and by bike, never the vehicle km. */
    val movedKm: Double get() = footKm + bikeKm
    /** The day's own km under its own power (on foot and by bike): what "best day" ranks. */
    val activeKm: Double get() = footKm + bikeKm
    val totalKm: Double get() = km.values.sum()
    val hasTrail: Boolean get() = pts.size >= 2 || stays.isNotEmpty()

    companion object {
        const val CELL_M = 25.0

        fun of(d: DayTrail, stays: List<Stay>, zones: Zones?): DayBase {
            val n = d.pts.size
            val mode = IntArray(n) { -1 }
            for (l in d.legs) for (i in l.from..l.to.coerceAtMost(n - 1)) mode[i] = l.mode.ordinal
            val zone = IntArray(n) { trailIndex(zones, d.pts[it].bpm) }
            val keepIx = TrailSimplify.keep(d.pts, { zone[it] * 16 + mode[it] + 1 }, 3.0)
            val rawBrk = { i: Int -> i == 0 || d.pts[i].t - d.pts[i - 1].t > TrailMath.GAP_MS }
            val cells = HashMap<Long, Pair<Double, Double>>()
            for (l in d.legs) if (l.mode != Doing.VEHICLE) {
                var last: Pt? = null
                for (p in d.legPts(l)) {
                    cells.getOrPut(Grid.cell(p.lat, p.lon, CELL_M)) { p.lat to p.lon }
                    val q = last
                    // fill between fixes a few seconds apart, as D20 does, so a street counts whole
                    if (q != null && p.t - q.t <= 30_000) {
                        val dd = TrackMath.dist(q, p)
                        val k = (dd / (CELL_M / 2)).toInt().coerceAtMost(40)
                        for (j in 1 until k) {
                            val f = j.toDouble() / k
                            val la = q.lat + (p.lat - q.lat) * f; val lo = q.lon + (p.lon - q.lon) * f
                            cells.getOrPut(Grid.cell(la, lo, CELL_M)) { la to lo }
                        }
                    }
                    last = p
                }
            }
            val walk = AutoWorkout.of(d).any { it.mode == Doing.WALK || it.mode == Doing.RUN }
            return DayBase(
                d.date, keepIx.map { d.pts[it] }, IntArray(keepIx.size) { zone[keepIx[it]] }, IntArray(keepIx.size) { mode[keepIx[it]] },
                d.legs.map { LegLite(it.start, it.end, it.mode, it.metres) }, d.km, d.movingS, stays, walk, cells, n,
                TrailSimplify.breaks(keepIx, rawBrk),
            )
        }
    }
}

// ---------------------------------------------------------------- the range view

/** A place where the phone stayed in the range: total minutes, visits, and (one visit, DAY) its times. */
data class StaySpot(val lat: Double, val lon: Double, val minutes: Int, val visits: Int, val from: Long, val to: Long)

/** The numbers card: each from the legs, stays and D20 cells of the period's days. */
data class RangeNums(
    val footKm: Double, val bikeKm: Double, val vehicleKm: Double, val movingS: Long, val activeDays: Int, val places: Int,
    val newCells: Int?, val farthestM: Double?, val walkDays: Int, val dayCount: Int, val streak: Int, val bestDay: LocalDate?, val bestKm: Double,
) {
    val totalKm: Double get() = footKm + bikeKm + vehicleKm

    /** 6.0 C-71: the km you moved yourself (on foot and by bike); vehicle km are shown apart, never added in. */
    val movedKm: Double get() = footKm + bikeKm
}

/** A day tile (WEEK / MONTH), a month tile (YEAR) or a year tile (ALL): its words, km and a coarse thumbnail ([brk]: breaks). */
class TrailTile(val label: String, val from: LocalDate, val to: LocalDate, val km: Double, val thumb: List<Pt>, val best: Boolean, val brk: BooleanArray = BooleanArray(thumb.size) { it == 0 })

/**
 * What TRAILS draws for a period: [line] = every day's line in time order (simplified for the range), with per point the
 * day it is from ([dayIx] into [days]), its heart zone index, way of moving, weekday (0 = Monday) and [weight] 1-4 (the
 * number of days on its 25 m cell: 1, 2-3, 4-7, 8+). [stays] summed per place, [nums] and [prev] (the previous same range
 * cut to the same elapsed time, [prevWords]), [notRecorded] = days of the period up to today with no trail, [tiles].
 */
class RangeView(
    val period: Period,
    val days: List<DayBase>,
    val line: List<Pt>,
    /** The line breaks before point i (a new day, or a gap in that day's raw fixes). */
    val brk: BooleanArray,
    val dayIx: IntArray,
    val zone: IntArray,
    val mode: IntArray,
    val weekday: IntArray,
    val weight: IntArray,
    val stays: List<StaySpot>,
    val nums: RangeNums,
    val prev: RangeNums?,
    val prevWords: String?,
    val notRecorded: Int,
    val tiles: List<TrailTile>,
    val rawPts: Int,
    /** DAY: the day's full line (every kept fix) for the taps: time, km so far, heart there. */
    val full: DayTrail? = null,
) {
    val empty: Boolean get() = days.none { it.hasTrail }

    fun withFull(d: DayTrail) = RangeView(period, days, line, brk, dayIx, zone, mode, weekday, weight, stays, nums, prev, prevWords, notRecorded, tiles, rawPts, d)
}

object RangeMath {
    /** Stays merged per place (within [PlaceMath.R] of a group's first stay, longest first), 5 minutes or more. */
    fun spots(stays: List<Stay>, oneEach: Boolean): List<StaySpot> {
        val ok = stays.filter { it.minutes >= 5 }
        if (oneEach) return ok.map { StaySpot(it.lat, it.lon, it.minutes, 1, it.from, it.to) }
        class G(val lat: Double, val lon: Double) { var min = 0; var n = 0; var from = Long.MAX_VALUE; var to = 0L }
        val gs = ArrayList<G>()
        for (s in ok.sortedByDescending { it.minutes }) {
            val g = gs.firstOrNull { TrackMath.dist(it.lat, it.lon, s.lat, s.lon) <= PlaceMath.R } ?: G(s.lat, s.lon).also { gs += it }
            g.min += s.minutes; g.n++; g.from = min(g.from, s.from); g.to = max(g.to, s.to)
        }
        return gs.map { StaySpot(it.lat, it.lon, it.min, it.n, it.from, it.to) }.sortedByDescending { it.minutes }
    }

    /** A day cut at [cut] (epoch ms; null = whole): its km per way of moving (whole legs, the leg running at the cut up to it). */
    private fun kmUpTo(d: DayBase, cut: Long?): Triple<Double, Double, Double> {
        if (cut == null) return Triple(d.footKm, d.bikeKm, d.vehicleKm)
        var foot = 0.0; var bike = 0.0; var veh = 0.0
        for (l in d.legs) {
            val m = when {
                l.end <= cut -> l.metres
                l.start >= cut -> 0.0
                else -> {
                    // the part of the running leg before the cut, measured along the day's (3 m) line
                    var acc = 0.0; var last: Pt? = null
                    for (p in d.pts) { if (p.t < l.start) continue; if (p.t > cut) break; last?.let { acc += TrackMath.dist(it, p) }; last = p }
                    acc
                }
            }
            when (l.mode) { Doing.WALK, Doing.RUN -> foot += m; Doing.BIKE -> bike += m; Doing.VEHICLE -> veh += m; else -> {} }
        }
        return Triple(foot / 1000, bike / 1000, veh / 1000)
    }

    /**
     * The numbers of [days] (the last one cut at [cut] when given). [home] = the home place for "farthest from home" and
     * D20's 2 km circle; [seenBefore] = 25 m cells lit before the period (null = not known: no "new streets"); [walkOn]
     * tells the streak about days before the period; [streakEnd] = the day the streak counts back from.
     */
    fun nums(
        days: List<DayBase>, dayCount: Int, cut: Long?, home: Pair<Double, Double>?, seenBefore: Set<Long>?,
        walkOn: (LocalDate) -> Boolean, streakEnd: LocalDate?,
    ): RangeNums {
        var foot = 0.0; var bike = 0.0; var veh = 0.0; var moving = 0L
        var active = 0; var walks = 0
        var best: DayBase? = null; var bestKm = 0.0
        val stays = ArrayList<Stay>()
        val lit = HashSet<Long>()
        var far: Double? = null
        days.forEachIndexed { i, d ->
            val c = if (i == days.lastIndex) cut else null
            val (f, b, v) = kmUpTo(d, c)
            foot += f; bike += b; veh += v
            moving += if (c == null) d.movingS else d.legs.sumOf { l -> ((min(l.end, c) - l.start).coerceAtLeast(0)) / 1000 }
            if (f + b >= 0.05) active++
            if (d.walk && (c == null || d.legs.any { it.start < c && (it.mode == Doing.WALK || it.mode == Doing.RUN) })) walks++
            if (c == null && d.activeKm > bestKm + 1e-9) { bestKm = d.activeKm; best = d }
            stays += if (c == null) d.stays else d.stays.filter { it.from < c }.map { if (it.to > c) it.copy(to = c) else it }
            if (home != null) {
                for ((id, ll) in d.cells) if (TrackMath.dist(home.first, home.second, ll.first, ll.second) <= 2_000.0) lit += id
                for (p in d.pts) if (c == null || p.t <= c) {
                    val m = TrackMath.dist(home.first, home.second, p.lat, p.lon)
                    if (far == null || m > far!!) far = m
                }
                for (s in d.stays) if (c == null || s.from < c) {
                    val m = TrackMath.dist(home.first, home.second, s.lat, s.lon)
                    if (far == null || m > far!!) far = m
                }
            }
        }
        var streak = 0
        if (streakEnd != null) {
            var d: LocalDate = streakEnd
            // a day that has not had its walk yet does not end the streak until it is over
            if (!walkOn(d)) d = d.minusDays(1)
            while (walkOn(d) && streak < 3660) { streak++; d = d.minusDays(1) }
        }
        return RangeNums(
            foot, bike, veh, moving, active, spots(stays, false).size,
            if (home != null && seenBefore != null) lit.count { it !in seenBefore } else null,
            far, walks, dayCount, streak, best?.date, bestKm,
        )
    }

    /** Points per cell weight class: 1 day, 2-3, 4-7, 8 or more. */
    fun weightOf(days: Int): Int = when { days <= 1 -> 1; days <= 3 -> 2; days <= 7 -> 3; else -> 4 }

    /**
     * The view of [period]: [bases] = the kept days' boiled-down trails (any days; those in the period are used), [prevBases]
     * for the comparison (with [compare]'s days and cut), [home], [cellsBefore] (cells lit before the period; null = unknown),
     * [walkOn] for the streak.
     */
    fun view(
        period: Period, today: LocalDate, bases: List<DayBase>, prevBases: List<DayBase>, compare: Triple<List<LocalDate>, Long?, String>?,
        home: Pair<Double, Double>?, cellsBefore: Set<Long>?, first: LocalDate? = null, walkOn: (LocalDate) -> Boolean,
    ): RangeView {
        val inRange = bases.filter { period.has(it.date) && it.hasTrail }.sortedBy { it.date }
        val tol = TrailSimplify.tol(period.range)
        // one line in time order; on longer ranges each day simplified at the range's tolerance (colour changes kept)
        val line = ArrayList<Pt>(); val brk = ArrayList<Boolean>(); val dayIx = ArrayList<Int>(); val zone = ArrayList<Int>(); val mode = ArrayList<Int>(); val wd = ArrayList<Int>()
        inRange.forEachIndexed { k, d ->
            val ix = if (tol <= 0.0) IntArray(d.pts.size) { it } else TrailSimplify.keep(d.pts, { d.zone[it] * 16 + d.mode[it] + 1 }, tol) { i -> d.brk[i] }
            val b = TrailSimplify.breaks(ix) { i -> d.brk[i] }
            ix.forEachIndexed { q, i -> line += d.pts[i]; brk += b[q]; dayIx += k; zone += d.zone[i]; mode += d.mode[i]; wd += d.date.dayOfWeek.value - 1 }
        }
        // paths walked again and again draw thicker: the days on each point's 25 m cell
        val cellDays = HashMap<Long, Int>()
        for (d in inRange) { val seen = HashSet<Long>(); for (p in d.pts) seen += Grid.cell(p.lat, p.lon, DayBase.CELL_M); for (c in seen) cellDays[c] = (cellDays[c] ?: 0) + 1 }
        val weight = IntArray(line.size) { weightOf(cellDays[Grid.cell(line[it].lat, line[it].lon, DayBase.CELL_M)] ?: 1) }
        val all = TrailRanges.days(period, today)
        val streakEnd = minOf(period.to, today).takeIf { !it.isBefore(period.from) }
        val nums = nums(inRange, all.size, null, home, cellsBefore, walkOn, streakEnd)
        // nothing kept yet in the range it would be set against (the first week, the first year): no gap, no +/- (a gap
        // against days before the first kept day would be the whole range, not a change)
        val cmpKept = compare?.takeIf { (ds, _, _) -> first == null || ds.any { !it.isBefore(first) } }
        val prev = cmpKept?.let { (ds, cut, _) ->
            val set = ds.toSet()
            val pb = prevBases.filter { it.date in set && it.hasTrail }.sortedBy { it.date }
            // the cut applies to the comparison's last day only when that day has a trail
            val c = if (pb.lastOrNull()?.date == ds.lastOrNull()) cut else null
            nums(pb, ds.size, c, home, null, walkOn, null)
        }
        val stays = spots(inRange.flatMap { it.stays }, period.range == TrailRange.DAY)
        val notRec = all.count { d -> inRange.none { it.date == d } }
        return RangeView(
            period, inRange, line, brk.toBooleanArray(), dayIx.toIntArray(), zone.toIntArray(), mode.toIntArray(), wd.toIntArray(), weight, stays, nums, prev,
            cmpKept?.third, notRec, tiles(period, inRange, nums.bestDay), inRange.sumOf { it.raw },
        )
    }

    /** A coarse outline for a tile (about 40 m), at most [maxPts] points, with its breaks. */
    fun thumb(ds: List<DayBase>, maxPts: Int = 400): Pair<List<Pt>, BooleanArray> {
        val pts = ds.flatMap { it.pts }
        val src = BooleanArray(pts.size)
        var o = 0
        for (d in ds) { for (j in d.pts.indices) src[o + j] = j == 0 || d.brk[j]; o += d.pts.size }
        if (pts.size <= 2) return pts to BooleanArray(pts.size) { it == 0 || src[it] }
        val ix0 = TrailSimplify.keep(pts, { 0 }, 40.0) { i -> src[i] }
        val step = max(1, ix0.size / maxPts)
        val ix = ix0.filterIndexed { i, _ -> i % step == 0 || i == ix0.lastIndex }.toIntArray()
        return ix.map { pts[it] } to TrailSimplify.breaks(ix) { i -> src[i] }
    }

    /**
     * Tiles: a day each for DAY / WEEK / MONTH, a month each for YEAR, a year each for ALL (only those with a trail). Round 4
     * C-71: each tile's km are the ones you moved yourself (foot and bike), as the headline and Best day count them.
     */
    fun tiles(p: Period, ds: List<DayBase>, best: LocalDate?): List<TrailTile> = when (p.range) {
        TrailRange.DAY, TrailRange.WEEK, TrailRange.MONTH -> ds.map { d ->
            val l = if (p.range == TrailRange.MONTH) "${d.date.dayOfMonth}" else "${d.date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.UK)} ${d.date.dayOfMonth}"
            val (th, b) = thumb(listOf(d))
            TrailTile(l, d.date, d.date, d.activeKm, th, d.date == best, b)
        }
        TrailRange.YEAR -> ds.groupBy { it.date.withDayOfMonth(1) }.toSortedMap().map { (m, g) ->
            val bestM = g.maxByOrNull { it.activeKm }
            val (th, b) = thumb(g)
            TrailTile(m.month.getDisplayName(TextStyle.SHORT, Locale.UK).take(3), m, m.with(TemporalAdjusters.lastDayOfMonth()), g.sumOf { it.activeKm }, th, bestM?.date == best && best != null, b)
        }
        TrailRange.ALL -> ds.groupBy { it.date.year }.toSortedMap().map { (y, g) ->
            val (th, b) = thumb(g)
            TrailTile("$y", LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31), g.sumOf { it.activeKm }, th, g.any { it.date == best }, b)
        }
    }

    /** The first index of [line] on day [dayIx] (for "Open day" and the replay's day marks). */
    fun dayStart(v: RangeView, dayIx: Int): Int = v.dayIx.indexOfFirst { it == dayIx }.coerceAtLeast(0)
}
