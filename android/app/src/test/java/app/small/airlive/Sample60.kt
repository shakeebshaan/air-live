package app.small.airlive

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 6.0 row 8 (P-44): the one made-up day every shot draws (CS.ui and the REDLINE sample on top of it), made to agree
 * with itself, because the user reads the picture sheet number by number. Sun 6 Dec at 19:30: a 40-minute run at 18:00 (the
 * route's 5.9 km, the band's high 171), the walk home, then sitting since 18:58 (round 5 P-89: the band's minutes, the
 * marks and the phone's steps since the sync all say so; the trail's runs and the recovery tests sit in the band's
 * minutes of their days). So:
 * - the live heart is calm (about 67 bpm), "still 32 min" holds, no walk after the sit and no live cadence;
 * - today's km are its steps at the sample's 0.74 m stride, today's kcal the day record's (the week's numbers come from
 *   the same day records, so the week's averages match its days);
 * - the band's run is the route's 5.9 km and no minute or beat of it goes above its 171 high (Sample31, SampleHeart).
 * Made up, no real readings, places or people.
 */
internal object Sample60 {
    /** The sitting heart rate after the run. */
    const val CALM = 67
    /** The run's high: the band's workout record, the route's top beat and the minutes' ceiling. */
    const val RUN_HIGH = 171
    /** Minutes still at 19:30 (since 18:58). */
    const val STILL_MIN = 32

    /**
     * The last 180 live seconds: sitting, 64 to 70 bpm. Round 4 P-66: whole cycles in every minute, ending on [CALM], so the
     * live number (the newest second, HEART) and the heart graph's minute (its seconds' average) both read 67.
     */
    val calm: List<Int> = List(180) { i -> val k = 179 - i; (CALM + 2 * sin(2 * PI * k / 60.0) + 1.5 * sin(2 * PI * k / 15.0)).roundToInt() }

    /** Today's band steps per 10-minute block from midnight, from the sample day's own minutes (Sample31.mins). */
    fun bins(old: List<Int>): List<Int> {
        val st = Sample31.mins[Sample31.today]?.steps ?: return old
        val per = BandHistory.BIN_MIN
        val last = st.indexOfLast { it > 0 }
        if (last < 0) return old
        return (0..last / per).map { b -> (b * per until minOf(b * per + per, st.size)).sumOf { st[it] } }
    }

    fun coherent(s: UiState): UiState {
        val zone = Sample34.zone
        val today = Sample34.today
        val rec = Sample34.days.lastOrNull { it.date == today }
        val h = s.history ?: return s
        val stillFrom = Sample.now.minusSeconds(STILL_MIN * 60L).toEpochMilli()
        val runEnd = today.atTime(18, 40).atZone(zone).toInstant().toEpochMilli()
        val route = s.trackStats
        val workouts = h.workouts.map { w ->
            if (route == null || w.start.atZone(zone).toLocalDate() != today) w
            else w.copy(distanceM = Math.round(route.distanceM / 100.0) * 100.0, maxHr = RUN_HIGH)
        }
        val total = rec?.kcal ?: h.totalKcal
        val active = if (total != null && h.totalKcal != null && h.activeKcal != null) h.activeKcal + (total - h.totalKcal) else h.activeKcal
        return s.copy(
            bpm = calm.last(), hrHistory = calm, spm = null, spmHistory = emptyList(),
            band = s.band.map { sv -> if (sv.uuid != HeartRate.SERVICE) sv else sv.copy(chars = sv.chars.map { c -> if (c.uuid == HeartRate.MEASUREMENT) c.copy(value = "${calm.last()} bpm") else c }) },
            // round 5 P-75 / P-89: the 10-minute step blocks are the day's own minutes (the walk at 07:10, the run at 18:00), so
            // the Steps line, its last point, the hero and "goal passed" all read one series that adds up to the day's total
            // round 5 P-77 / P-89: the fresh read's night vitals and VO2 max are the kept day record's (one record, as Readiness reads)
            history = h.copy(
                distanceM = rec?.distM ?: h.distanceM, totalKcal = total, activeKcal = active, hrHigh = RUN_HIGH, workouts = workouts, stepBins = bins(h.stepBins),
                hrvMs = rec?.hrv ?: h.hrvMs, breathing = rec?.breath ?: h.breathing, skinTempDeltaC = rec?.skin ?: h.skinTempDeltaC, vo2max = rec?.vo2 ?: h.vo2max,
            ),
            // round 5 P-89 (1): the walk home after the run, then still from 18:58 (no earlier still mark after the run), and
            // the phone counted no steps since the band's sync: the user has sat all along
            marks = (s.marks.filter { it.t < stillFrom && !(it.what == Doing.STILL && it.t > runEnd) } + DoingMark(stillFrom, Doing.STILL, 'g')).sortedBy { it.t },
            phoneGap = s.phoneGap?.copy(steps = 0),
        )
    }
}
