package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId

/*
 * 6.0 row 2 (critic round 3, C-56 / P-29 / P-31): one steps number per day, read by every block and screen.
 * - Steps for a day = the merged count (the band's, then the phone's after the band's newest synced record: StepsMerge,
 *   never the same minutes twice) wherever the merge has that day and was made from this read's band count, else the
 *   band's. "band + phone" is said only when the phone added steps.
 * - The forecast ("at this pace") starts from that same number, so the hero and the pace line never disagree.
 * - Comparisons with your usual by this time stay on the band's own steps up to its last sync (the usual is made of
 *   band days) and say so.
 */
internal object StepsNow {
    /** THE steps number for [day] (the day shown): merged when the merge holds it, else the band's; null before any read. */
    fun steps(s: UiState, day: LocalDate, zone: ZoneId): Long? {
        val h = HcFresh.day(s, day, zone)
        return HcFresh.merged(h, s.phoneDays[day])?.total?.toLong() ?: h?.steps
    }

    /** The phone's steps in [steps] on top of the band's count [band] (0 when none). */
    fun phoneAdded(steps: Long?, band: Long?): Long = if (steps == null) 0 else (steps - (band ?: 0)).coerceAtLeast(0)

    /**
     * F12's forecast from the same number the hero shows: the phone's steps after the band's sync are steps already taken,
     * so they move "so far" and the day's end alike; the hours still to come keep your usual.
     */
    fun forecast(fc: Forecast, steps: Long, goal: Int = fc.goal): Forecast {
        val k = (steps - fc.soFar).coerceAtLeast(0).toInt()
        val f = if (k == 0) fc else fc.copy(soFar = fc.soFar + k, projected = fc.projected + k)
        // round 6 C-129: the walk minutes come from this forecast's own end of day: the steps still short of the goal at 100 a minute
        return f.copy(goal = goal, walkMin = walkMin(goal, f.projected))
    }

    /** Round 6 C-129: minutes of walking at 100 steps a minute that close [goal] from [projected] (0 once it is reached). */
    fun walkMin(goal: Int, projected: Int): Int = ((goal - projected).coerceAtLeast(0) + 99) / 100

    /**
     * Round 6 C-129: THE forecast every page reads (MOVE, the Steps page, Tools' Steps card, the (i) sheet): the insights'
     * forecast moved by the phone's steps after the band's sync ([steps], the hero's number), its walk minutes worked out
     * again against [goal] (the day's goal when null). Null on a past day or before any forecast.
     */
    fun forecastOf(s: UiState, day: LocalDate, zone: ZoneId, goal: Int? = null): Forecast? {
        val f = s.insight?.forecast?.takeIf { !s.past } ?: return null
        return forecast(f, steps(s, day, zone) ?: 0L, goal ?: f.goal)
    }

    /**
     * Round 5 P-75: the Steps page's line: 25 points, point k = the steps by (day start + k) o'clock, so the walk at 07:10
     * rises after the 07:00 point and never from 06:00. [cum] = [byHour] (index h = by h + 1 o'clock from the date's
     * midnight); [fromH] = the day's start hour. The newest point is [hero] when it is higher (the phone's steps after the
     * band's sync, StepsNow), so the line ends on the hero's number. Hours not reached yet are null.
     */
    fun line(cum: List<Int>, fromH: Int, hero: Long?): List<Double?> {
        val start = if (fromH == 0) 0.0 else cum.getOrNull(fromH - 1)?.toDouble() ?: 0.0
        val pts = (0..24).map { k -> if (k == 0) start else cum.getOrNull(fromH + k - 1)?.toDouble() }.toMutableList()
        val last = pts.indexOfLast { it != null }
        if (hero != null && last > 0 && hero > (pts[last] ?: 0.0)) pts[last] = hero.toDouble()
        return pts
    }

    /**
     * Round 6 P-102: the Steps page's line by the band's 10-minute blocks ([bins], from the day's start): point k = the
     * steps by the day's start + 10k minutes, 24 h = 145 points. The newest point is the end of the block now is in
     * ([nowBlock]: at most 10 minutes on, never the end of the hour), raised to [hero] when that is higher (the phone's
     * steps after the band's sync); the points after it are null.
     */
    fun line10(bins: List<Int>, nowBlock: Int, hero: Long?): List<Double?> {
        val n = 24 * 60 / BandHistory.BIN_MIN
        val last = (nowBlock + 1).coerceIn(0, n)
        var c = 0.0
        val pts = MutableList<Double?>(n + 1) { null }
        pts[0] = 0.0
        for (k in 1..last) { c += bins.getOrElse(k - 1) { 0 }; pts[k] = c }
        if (hero != null && last > 0 && hero > (pts[last] ?: 0.0)) pts[last] = hero.toDouble()
        return pts
    }

    /**
     * Round 7 C-173 (P-102 on the fallback path): the line of a day with no 10-minute blocks (phone only, or before the band
     * syncs any) by 10 minutes, its newest point at the end of the block now is in ([nowMin]: minutes from the date's
     * midnight, as [cum]), never at the end of the hour: the whole hours as [line] has them, straight between them, then
     * straight from the last whole hour to now's point, which holds the steps so far ([cum]'s newest hour, raised to [hero]
     * when that is higher). The points after it are null. 24 h = 145 points, as [line10].
     */
    fun lineNow(cum: List<Int>, fromH: Int, nowMin: Int, hero: Long?): List<Double?> {
        val per = 60 / BandHistory.BIN_MIN
        val hours = line(cum, fromH, null)
        val last = hours.indexOfLast { it != null }
        val pts = spread(hours, per).toMutableList()
        val k = ((nowMin - fromH * 60 + BandHistory.BIN_MIN - 1) / BandHistory.BIN_MIN).coerceIn(1, 24 * per)
        val base = ((last - 1).coerceAtLeast(0) * per).coerceAtMost(k - 1)
        val v = maxOf(hours.getOrNull(last) ?: 0.0, hero?.toDouble() ?: 0.0)
        val b = pts[base] ?: 0.0
        for (i in base + 1 until pts.size) pts[i] = if (i <= k) b + (v - b) * (i - base) / (k - base) else null
        return pts
    }

    /** Round 6 P-102: an hourly line ([pts], point k = by k hours) at [per] points an hour, straight between the hours. */
    fun spread(pts: List<Double?>, per: Int): List<Double?> = (0..(pts.size - 1) * per).map { i ->
        val h = i / per
        val f = (i % per).toDouble() / per
        val a = pts.getOrNull(h)
        val b = pts.getOrNull(h + 1)
        if (i % per == 0) a else if (a == null || b == null) null else a + (b - a) * f
    }

    /**
     * Round 4 P-54: THE timeline of today's steps, one series for the goal-passed time, the "steps so far" line and the
     * 10-minute bars: the band's steps per 10-minute block ([bins], from the date's midnight), added up to the end of each
     * hour 0 until [hours]. Without bins, the forecast's own hours ([fallback]) as before.
     */
    fun byHour(bins: List<Int>, hours: Int, fallback: List<Int>): List<Int> {
        if (bins.isEmpty()) return fallback.take(hours)
        val per = 60 / BandHistory.BIN_MIN
        var c = 0
        return (0 until hours).map { h -> for (i in h * per until (h + 1) * per) c += bins.getOrElse(i) { 0 }; c }
    }
}
