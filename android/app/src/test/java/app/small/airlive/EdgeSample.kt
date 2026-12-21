package app.small.airlive

import java.time.LocalDate

/**
 * 6.0 critic round 5 (C-120): the cases the round-4 sample was blind to, on top of the full sample (RedSample.full, Sun 6
 * Dec 19:30). Made up, no real readings.
 * - The phone counted [PHONE] steps after the band's sync today (UiState.phoneDays), so MOVE's number is band + phone.
 * - [phoneOnly] is a day the band kept no steps for and the phone counted [PHONE_ONLY] (a phone-only day).
 * - This morning's readiness said take it easy, so today's goal is eased 20 % (10,000 -> 8,000); the days before keep
 *   their own week's 10,000.
 * - The day ends at 04:00 (DayClock.endMin, set by the test while it draws).
 * - A weigh-in was typed today ([TYPED] kg, weights.csv): it is the latest.
 * - Round 6 C-126: [oldPhone], 20 days back (outside the 14-day merge), had no band steps (round 7 C-151: only such a day
 *   keeps a total): the phone's kept count ([OLD_MERGED], DayRec.merged) carried it over the goal.
 * The week's day lines and the insights are worked out again from those inputs, as the Engine does.
 */
internal object EdgeSample {
    const val PHONE = 1_300
    const val PHONE_ONLY = 10_600
    const val TYPED = 69.8
    const val DAY_END = 240
    const val OLD_MERGED = 10_600
    val today: LocalDate = Sample31.today
    val phoneOnly: LocalDate = today.minusDays(3)
    val oldPhone: LocalDate = today.minusDays(20)

    val state: UiState by lazy {
        val f = RedSample.full
        val zone = sampleClock.zone
        val band = f.history!!.steps!!.toInt()
        val phone = mapOf(
            today to DaySteps(today, band = band, phone = PHONE, phoneFrom = Sample.now.minusSeconds(9 * 60).toEpochMilli()),
            phoneOnly to DaySteps(phoneOnly, band = null, phone = PHONE_ONLY, phoneFrom = phoneOnly.atStartOfDay(zone).toInstant().toEpochMilli()),
        )
        val days = Sample31.days.map {
            when (it.date) {
                phoneOnly -> it.copy(steps = null)
                oldPhone -> it.copy(steps = null, merged = OLD_MERGED)
                else -> it
            }
        }
        // this morning's readiness: take it easy (the goal eases only on the day it is for)
        val low = f.ins!!.readiness!!.copy(label = PriceGoals.LOW, date = today)
        val pre = f.copy(phoneDays = phone, ins = f.ins!!.copy(readiness = low))
        val ins = Insights.compute(
            InsIn(
                days, Sample31.mins, Sample.now, zone, Zones(35, 58), 480, f.history!!.workouts, Sample3.recoveries, f.history!!.trends,
                band, Sample.now.minusSeconds(9 * 60), LocalDate.of(2026, 10, 1), goal = stepGoal(pre), goalOf = stepGoalOf(pre),
                phone = phone.mapNotNull { (d, v) -> v.total?.let { d to it } }.toMap(),
            ),
        ).copy(readiness = low)
        val w0 = f.burn.ins?.weight
        val weighs = w0?.weighs.orEmpty().filter { it.date != today } + Weigh(today, TYPED, true, Sample.now.minusSeconds(3_600).toEpochMilli())
        val weight = BurnMath.weight(weighs, today, w0?.target)
        pre.copy(ins = ins, burn = pre.burn.copy(ins = pre.burn.ins?.copy(weight = weight)))
    }

    /** [state] with [key]'s history open, read as HistCtl reads it (the kept day lines, then HistOverlay). */
    fun withHistory(key: String): UiState {
        val s = state
        val def = Metrics.byKey.getValue(key)
        val data = HistOverlay.series(def, s.ins!!.year, emptyMap(), today, HistOverlay.of(key, s))
        return s.copy(hist = s.hist.copy(open = key, data = data, weeks = data?.let { Rollups.of(it, Level.WEEK) }.orEmpty(), months = data?.let { Rollups.of(it, Level.MONTH) }.orEmpty()))
    }

    /** Draws with the 04:00 day end, then puts the day end back (other tests share the JVM). */
    fun <T> atDayEnd(block: () -> T): T {
        val was = DayClock.endMin
        DayClock.endMin = DAY_END
        try { return block() } finally { DayClock.endMin = was }
    }
}
