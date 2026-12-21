package app.small.airlive

import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/*
 * 4.13 fork C renders: V3 the rank block (better, lower is better, neither, too few) and on a number's screen, V4 What
 * moved (the section, its screen, the Today card), U9 Next milestones, U12 Today as four questions (a usual day, a day with
 * signs, a past day) and one reason sheet; light and dark. Made-up data only (the 3.4 sample history).
 */
internal object RankShots {
    val today: LocalDate = Sample34.today
    private val zone = Sample34.zone
    private val values: Map<String, Map<LocalDate, Double>> by lazy { Ranks.values(Sample34.days, Sample34.scores) }

    /** V4 and U9's part state as the phone works it out on the sample's day (6 Dec: the card's first week). */
    val ranks: RanksUi by lazy {
        val (ended, soFar) = Ranks.months(values, today)
        RanksUi(ready = true, at = today, moved = ended, soFar = soFar, totals = Ranks.totals(Sample34.days))
    }

    fun days(key: String): Map<LocalDate, Double> = values.getValue(key)

    /** The floor met the last 4 full days (today not yet), and 5 kept bedtime promises with tonight's still open. */
    val plans: PlansUi by lazy {
        val floor = (61 downTo 0).map { today.minusDays(it.toLong()) }.map { d ->
            val met = when {
                d == today -> null
                d.isAfter(today.minusDays(5)) -> true
                else -> d.dayOfMonth % 4 != 0
            }
            FloorDay(d, if (met == false) 3100 else 7400, 0, 410, met, if (met == false) listOf("3,100 of 4,000 steps") else emptyList())
        }
        val made = Sample.now.toEpochMilli()
        val promises = (1..5).map { Promise(today.minusDays(it.toLong()), PromiseKind.BED, 23 * 60, made, true) } +
            Promise(today.minusDays(6), PromiseKind.BED, 23 * 60, made, false) + Promise(today, PromiseKind.BED, 23 * 60, made, null)
        PlansUi(ready = true, floor = floor, promises = promises)
    }

    private fun out(base: UiState, questions: Boolean) = base.out.copy(
        ranks = ranks, plans = plans,
        prefs = if (questions) base.out.prefs + (Ranks.U12_VIEW to "questions") else base.out.prefs,
    )

    val ui: UiState by lazy { CS.ui.copy(out = out(CS.ui, false)) }
    val questions: UiState by lazy { CS.ui.copy(out = out(CS.ui, true)) }

    /** An open spike at 14:20 and a heart alert at 15:05 today. */
    val signs: UiState by lazy {
        val t = today.atTime(14, 20).atZone(zone).toInstant().toEpochMilli()
        val a = today.atTime(15, 5).atZone(zone).toInstant().toEpochMilli()
        questions.copy(
            out = questions.out.copy(plans = plans.copy(spikes = listOf(Spike(t, 71, 117, 'b')))),
            burn = questions.burn.copy(cue = Cue.HIGH_STILL to a, alerts = questions.burn.alerts.copy(on = true)),
        )
    }

    /** A past day open (three days back): the questions answer for that day. */
    val past: UiState by lazy {
        val p = Hist34.ui(viewDay = today.minusDays(3)).copy(setup = CS.ui.setup)
        p.copy(out = out(p, true))
    }

    /** The first answer's reason sheet (How is my heart?). */
    val heartReason: InfoText by lazy { reasonInfo(fourAnswers(questions, today)!!.first()) }
    val headingReason: InfoText by lazy { reasonInfo(fourAnswers(questions, today)!!.last()) }

    /** Too few days: nine. */
    val thin: Map<LocalDate, Double> = (0L until 9L).associate { today.minusDays(it) to 58.0 + it % 3 }
}

class ClearRanksShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun def(k: String) = Metrics.byKey.getValue(k)

    // V3
    @Test fun rankBetterSteps() = paparazzi.afterAlone(RankShots.ui, "Steps") {
        WhereTodayRanks("Steps", true, { v -> numLine(def("steps"), v) }, RankShots.days("steps"), RankShots.today.minusDays(1), it)
    }
    @Test fun rankLowerIsBetterResting() = paparazzi.afterAlone(RankShots.ui, "Resting heart rate") {
        WhereTodayRanks("Resting heart rate", false, { v -> numLine(def("rest"), v) }, RankShots.days("rest"), RankShots.today, it)
    }
    @Test fun rankNeitherCalories() = paparazzi.afterAlone(RankShots.ui, "Calories burned") {
        WhereTodayRanks("Calories burned", null, { v -> numLine(def("kcal"), v) }, RankShots.days("kcal"), RankShots.today.minusDays(2), it)
    }
    @Test fun rankTooFewDays() = paparazzi.afterAlone(RankShots.ui, "Resting heart rate") {
        WhereTodayRanks("Resting heart rate", false, { v -> numLine(def("rest"), v) }, RankShots.thin, RankShots.today, it)
    }
    @Test fun rankOnTheHistoryScreen() = paparazzi.both(CS.hist("hrv").copy(out = RankShots.ui.out), tab = 1, stack = listOf("number:hrv"))

    // V4
    @Test fun movedSection() = paparazzi.afterAlone(RankShots.ui, "Your numbers") { MovedMonthSection(it) }
    @Test fun movedScreen() = paparazzi.both(RankShots.ui, tab = 0, stack = listOf(X413.ROUTE + "ranks/moved"))
    @Test fun movedTodayCard() = paparazzi.afterAlone(RankShots.ui, "Today") { MovedMonthTodayCard(it) }

    // U9
    @Test fun nextMilestones() = paparazzi.afterAlone(RankShots.ui, "Records and streaks") { MilestonesSection(it) }

    // U12
    @Test fun todayFourQuestions() = paparazzi.both(RankShots.questions, tab = 0)
    @Test fun todayFourQuestionsWithSigns() = paparazzi.both(RankShots.signs, tab = 0)
    @Test fun todayFourQuestionsPastDay() = paparazzi.both(RankShots.past, tab = 0)
    // 4.15.1 (user ask, 13 Dec "Everything is stucked"): the four questions while the insights are still being worked out
    @Test fun todayFourQuestionsWaiting() = paparazzi.afterAlone(RankShots.questions.copy(ins = null), "Today") { FourQuestions(it) }
    @Test fun todayViewSwitchOnCards() = paparazzi.afterAlone(RankShots.ui, "Today") { TodayViewSwitch(it) }
    @Test fun reasonSheetHeart() = paparazzi.both(RankShots.questions, tab = 0, info = RankShots.heartReason)
    @Test fun reasonSheetHeading() = paparazzi.both(RankShots.questions, tab = 0, info = RankShots.headingReason)
}
