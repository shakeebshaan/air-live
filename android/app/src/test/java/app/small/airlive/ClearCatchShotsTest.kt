package app.small.airlive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.LocalDate

/*
 * 4.14b fork C renders: X11 the race and X12 pace lines (Today card, screen), X13 the catch-up plan, X15 week catch-up (Today
 * card on a Sunday and a Tuesday, screen), X16 on-par streaks (Trends card, screen), X14 the nudge settings; thin and empty
 * states; light and dark. Made-up data only (the 3.4 sample history, invented calories by the hour, invented circuits).
 */
internal object CatchShots {
    val today: LocalDate = Sample34.today
    private val zone = Sample34.zone
    private val z = Sample34.zones
    private const val BACK = 150

    /** The kept days' minutes before the sample day (the gap days have none). */
    private val minutes: Map<LocalDate, Minutes> by lazy {
        (1..BACK).mapNotNull { b -> today.minusDays(b.toLong()).let { d -> Sample34.minutes(d)?.let { d to brisk(it) } } }.toMap()
    }

    /** This week's Monday: the week catch-up's first day. */
    val monday: LocalDate = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))

    /** Round 7 P-123 (2): the minutes of a brisk stretch at the end of the morning walk, weekday and weekend. */
    val BRISK_WEEKDAY = 8 * 60 + 20 until 8 * 60 + 30
    val BRISK_WEEKEND = 10 * 60 + 30 until 10 * 60 + 40

    /**
     * Round 7 P-123 (2): in the weeks before this one the morning walk ended with 10 brisk minutes (112 to 115 bpm, over
     * 40 % of the heart rate reserve), so those weeks hold a few active minutes a day and the week catch-up's usual is a few
     * minutes, never "usual 0 min" on six days beside this week's runs. This week (from Monday) keeps the sample's own
     * minutes, so its days read as on every other page; only minutes the band read while walking are lifted.
     */
    private fun brisk(m: Minutes): Minutes {
        if (!m.date.isBefore(monday)) return m
        val we = m.date.dayOfWeek == java.time.DayOfWeek.SATURDAY || m.date.dayOfWeek == java.time.DayOfWeek.SUNDAY
        val hr = m.hr.copyOf()
        for (i in if (we) BRISK_WEEKEND else BRISK_WEEKDAY) if (i < hr.size && hr[i] > 0 && m.steps[i] > 0) hr[i] = 112 + i % 4
        // one reading a minute: a lifted minute's low and high are its reading
        fun keep(a: IntArray?) = a?.let { x -> IntArray(x.size) { if (m.hr[it] != hr[it]) hr[it] else x[it] } }
        return Minutes(m.date, hr, m.steps, keep(m.lo), keep(m.hi), m.n)
    }

    /**
     * Round 7 P-123 (1): the steps this phone counted since the band's last sync, as the sample day itself has them
     * (Sample60: sitting since 18:58, so 0) and as CatchAndroid hands them over (the phone counts, steps allowed), so
     * the race and Steps today's "This phone since then" say the same number.
     */
    val phoneSince: Int? = CS.ui.let { s -> if (s.hasStepSensor && s.stepsAllowed) s.phoneGap?.steps?.toInt() else null }

    private fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    /** Invented circuits: 18:00 to 18:10 once a week for the last 6 weeks. */
    private fun circuits(d: LocalDate): List<Pair<Long, Long>> {
        val b = java.time.temporal.ChronoUnit.DAYS.between(d, today)
        return if (b % 7 == 2L && b < 44) listOf(start(d) + 18 * 3_600_000L to start(d) + 18 * 3_600_000L + 10 * 60_000L) else emptyList()
    }

    private val mins: Map<LocalDate, DayMins> by lazy { minutes.mapValues { (d, m) -> CatchMath.dayMins(m, z, start(d), circuits(d)) } }

    private fun curves(day: LocalDate, weeks: Int): Map<CatchKind, Map<LocalDate, IntArray>> {
        val out = HashMap<CatchKind, HashMap<LocalDate, IntArray>>()
        for (d in Usual8.sameWeekdays(day).take(weeks)) {
            val c = minutes[d]?.let { CatchMath.curves(it, z) } ?: continue
            for ((k, a) in c) out.getOrPut(k) { HashMap() }[d] = a
        }
        return out
    }

    /** Invented band calories by the hour: a quiet night, a busier day, two walks. */
    private fun hours(d: LocalDate): List<Double> {
        val f = 0.95 + 0.1 * ((d.dayOfMonth * 7) % 10) / 10.0
        return List(24) { h -> f * ((if (h < 7 || h >= 22) 70.0 else 115.0) + (if (h == 8 || h == 17) 80.0 else 0.0)) }
    }

    private fun burns(day: LocalDate) = (1L..14L).map { day.minusDays(it) }.map { PriceDayBurn(it, hours(it), 1440, 1440) }

    private fun todayBurn(day: LocalDate, to: Int) = PriceDayBurn(day, hours(day).mapIndexed { h, v ->
        when {
            h < to / 60 -> v
            h == to / 60 -> v * (to % 60) / 60.0
            else -> 0.0
        }
    }, to, to)

    /**
     * The part's input on [day] at [nowMin] (synced 9 minutes before, [phone] steps counted by the phone since), the steps
     * scaled by [scale] for a slower day; [weeks] of same weekdays and [keep] days of history; [kcal] false = no day totals
     * synced today (calories, distance, climb).
     */
    fun input(day: LocalDate = today, nowMin: Int = 19 * 60 + 30, scale: Double = 1.0, phone: Int? = phoneSince, weeks: Int = 8, keep: Int = BACK, kcal: Boolean = true): CatchIn {
        val m = Sample34.minutes(day)!!
        val to = nowMin - 9
        val st = IntArray(m.size) { if (it < to) (m.steps[it] * scale).toInt() else 0 }
        val hr = IntArray(m.size) { if (it < to) m.hr[it] else 0 }
        val first = day.minusDays(keep.toLong())
        val days = Sample34.days.filter { it.date.isBefore(day) && !it.date.isBefore(first) }
        return CatchIn(
            CatchToday(day, nowMin, st, to, null, phone, hr, if (kcal) todayBurn(day, to) else null,
                if (kcal) st.sum() * 0.74 / 1000 else null, to, if (kcal) 9.0 * scale else null, to),
            day, days, mins.filterKeys { it.isBefore(day) && !it.isBefore(first) }, curves(day, weeks), z, emptySet(), emptyMap(),
            burns(day), day.atStartOfDay(zone).toInstant().toEpochMilli() + nowMin * 60_000L,
        )
    }

    private fun ui(c: CatchUi, base: UiState = CS.ui) = base.copy(out = base.out.copy(catchUp = c))

    val sample: UiState by lazy { ui(CatchMath.work(input())) }
    val behind: UiState by lazy { ui(CatchMath.work(input(scale = 0.55))) }
    val thin: UiState by lazy { ui(CatchMath.work(input(weeks = 2, keep = 16))) }
    /** No day totals synced today and no phone step counter: the steps stop at the band's sync. */
    val notSynced: UiState by lazy { ui(CatchMath.work(input(kcal = false, phone = null))) }
    val empty: UiState by lazy { ui(CatchUi()) }

    /** A Tuesday at 14:00 (the week's second day). */
    val tuesday: LocalDate = today.minusDays(5)
    val tuesdayClock: Clock = Clock.fixed(tuesday.atTime(14, 0).atZone(zone).toInstant(), zone)
    val onTuesday: UiState by lazy { ui(CatchMath.work(input(day = tuesday, nowMin = 14 * 60, phone = 90))) }

    private fun prefs(base: UiState, vararg p: Pair<String, String>) = base.copy(out = base.out.copy(prefs = base.out.prefs + p))

    val nudgeOn: UiState by lazy {
        prefs(sample, CatchNudge.ON to "1", CatchNudge.NUMS to "steps,active", CatchNudge.MARGIN to "20", CatchNudge.AT to "${15 * 60}").let {
            it.copy(out = it.out.copy(catchUp = it.out.catchUp.copy(last = "Sat 5 Dec 15:00: nothing behind your usual by more than your margin, nothing sent")))
        }
    }

    /** On, the band buzz picked while L2's band buzz is off, the time inside quiet hours that start at 18:00. */
    val nudgeQuiet: UiState by lazy {
        prefs(sample, CatchNudge.ON to "1", CatchNudge.NUMS to "steps,zone,kcal", CatchNudge.MARGIN to "10", CatchNudge.AT to "${19 * 60}", CatchNudge.BAND to "1").let {
            it.copy(burn = it.burn.copy(still = it.burn.still.copy(offFrom = 18 * 60, offTo = 7 * 60)))
        }
    }
}

/** A body drawn with the clock on [clock] (the cards draw nothing for another day). */
@Composable
internal fun AtClock(clock: Clock, body: @Composable () -> Unit) = CompositionLocalProvider(LocalClock provides clock) { body() }

class ClearCatchShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // X11 / X12 / X13 on Today
    @Test fun paceCard() = paparazzi.afterAlone(CatchShots.sample, "Today") { PaceTodayCard(it) }
    @Test fun paceCardBehind() = paparazzi.afterAlone(CatchShots.behind, "Today") { PaceTodayCard(it) }
    @Test fun paceCardThin() = paparazzi.afterAlone(CatchShots.thin, "Today") { PaceTodayCard(it) }

    // X15 on Today
    @Test fun weekCardSunday() = paparazzi.afterAlone(CatchShots.sample, "Today") { WeekCatchTodayCard(it) }
    @Test fun weekCardTuesday() = paparazzi.afterAlone(CatchShots.onTuesday, "Today") { AtClock(CatchShots.tuesdayClock) { WeekCatchTodayCard(it) } }
    @Test fun weekCardThin() = paparazzi.afterAlone(CatchShots.thin, "Today") { WeekCatchTodayCard(it) }

    // X16 on Trends
    @Test fun onParCard() = paparazzi.afterAlone(CatchShots.sample, "Trends") { OnParTrendsCard(it) }

    // the screens
    @Test fun paceScreen() = paparazzi.both(CatchShots.sample, tab = 0, stack = listOf(X414b.ROUTE + "catch"))
    @Test fun paceScreenBehind() = paparazzi.both(CatchShots.behind, tab = 0, stack = listOf(X414b.ROUTE + "catch"))
    @Test fun paceScreenNotSynced() = paparazzi.both(CatchShots.notSynced, tab = 0, stack = listOf(X414b.ROUTE + "catch"))
    @Test fun paceScreenThin() = paparazzi.both(CatchShots.thin, tab = 0, stack = listOf(X414b.ROUTE + "catch"))
    @Test fun paceScreenNothingYet() = paparazzi.both(CatchShots.empty, tab = 0, stack = listOf(X414b.ROUTE + "catch"))
    @Test fun weekScreen() = paparazzi.both(CatchShots.sample, tab = 0, stack = listOf(X414b.ROUTE + "catch/week"))
    @Test fun streaksScreen() = paparazzi.both(CatchShots.sample, tab = 4, stack = listOf(X414b.ROUTE + "catch/streaks"))

    // X14 in Settings > Alerts and reminders
    @Test fun nudgeOff() = paparazzi.afterAlone(CatchShots.sample, "Alerts and reminders") { CatchNudgeSection(it) }
    @Test fun nudgeOn() = paparazzi.afterAlone(CatchShots.nudgeOn, "Alerts and reminders") { CatchNudgeSection(it) }
    @Test fun nudgeInQuietHours() = paparazzi.afterAlone(CatchShots.nudgeQuiet, "Alerts and reminders") { CatchNudgeSection(it) }
}
