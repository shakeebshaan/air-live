package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/*
 * 4.14b fork E renders: X22 the everything dashboard (the board with pins, a tab's numbers, a search, no pins, a past day,
 * Remove animations on, arranging, the Today card with and without pins) and X23 replay (the whole day, mid-day, Motion off
 * in hour steps, a day with no minutes); light and dark. Made-up data only (the 3.4 sample history).
 */
internal object DashShots {
    val today: LocalDate = Sample34.today

    /** The last 40 days of the back-dated scores, as the part keeps them for the score tiles' lines. */
    val scores: Map<String, Map<LocalDate, Double>> by lazy {
        val out = HashMap<String, HashMap<LocalDate, Double>>()
        for ((d, m) in Sample34.scores) if (!d.isBefore(today.minusDays(40))) for ((k, v) in m) out.getOrPut(k) { HashMap() }[d] = v
        out
    }

    val pins = listOf("s:readiness", "n:heartNow", "s:steps", "s:sleep", "s:rest")

    private fun with(base: UiState, dash: DashUi) = base.copy(out = base.out.copy(dash = dash))

    val ui: UiState by lazy { with(CS.ui, DashUi(ready = true, pins = pins, scores = scores)) }
    val noPins: UiState by lazy { with(CS.ui, DashUi(ready = true, scores = scores)) }

    /** 4.15.1: band data but no test or game taken (the user's board on 13 Dec): the empty tiles fold under each group. */
    val noTests: UiState by lazy { with(CS.ui.copy(lab = LabUi()), DashUi(ready = true, scores = scores)) }

    /** A past day open (three days back). */
    val past: UiState by lazy {
        val p = Hist34.ui(viewDay = today.minusDays(3)).copy(setup = CS.ui.setup)
        with(p, DashUi(ready = true, pins = pins, scores = scores))
    }

    val replayDate: LocalDate = today.minusDays(1)
    val replayDay: ReplayDay by lazy { Replay.of(Sample34.minutes(replayDate)!!, Sample34.zones) }
    val replay: UiState by lazy { with(ui, ui.out.dash.copy(replayAsk = replayDate, replay = replayDay)) }
    val replayNone: UiState by lazy { with(ui, ui.out.dash.copy(replayAsk = replayDate, replayNone = true)) }

    fun route(r: String) = listOf(X414b.ROUTE + r)
}

/** The same screen light then dark, with [still] as the phone's Remove animations (false: the Motion choice shows as set). */
internal fun Paparazzi.dash(st: UiState, stack: List<String>, still: Boolean = false) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides still, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark,
            ) { ClearApp(st, noop40, 0, stack, null, null) }
        }
    }
}

class ClearDashShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // X22
    @Test fun board() = paparazzi.dash(DashShots.ui, DashShots.route("dash"))
    @Test fun boardRemoveAnimationsOn() = paparazzi.dash(DashShots.ui, DashShots.route("dash/group/Today"), still = true)
    @Test fun boardSleepTab() = paparazzi.dash(DashShots.ui, DashShots.route("dash/group/Sleep"))
    @Test fun boardGamesTab() = paparazzi.dash(DashShots.ui, DashShots.route("dash/group/Games"))
    @Test fun boardSearch() = paparazzi.dash(DashShots.ui, DashShots.route("dash/find/heart"))
    @Test fun boardSearchNothing() = paparazzi.dash(DashShots.ui, DashShots.route("dash/find/zzqx"))
    @Test fun boardNoPins() = paparazzi.dash(DashShots.noPins, DashShots.route("dash"))
    @Test fun boardNoTestsTaken() = paparazzi.dash(DashShots.noTests, DashShots.route("dash"))
    @Test fun boardScoresFailed() = paparazzi.dash(
        DashShots.noTests.copy(insErr = "java.lang.IllegalStateException: made-up | a.b.c:12 < a.b.d:40 < a.e.f:7"), DashShots.route("dash/group/Today"),
    )
    @Test fun boardPastDay() = paparazzi.dash(DashShots.past, DashShots.route("dash"))
    @Test fun boardTrendsTabWithoutATile() = paparazzi.dash(DashShots.ui, DashShots.route("dash/group/Trends"))
    @Test fun arrange() = paparazzi.dash(DashShots.ui, DashShots.route("dash/arrange"))
    @Test fun todayCard() = paparazzi.afterAlone(DashShots.ui, "Today") { DashTodayCard(it) }
    @Test fun todayCardNoPins() = paparazzi.afterAlone(DashShots.noPins, "Today") { DashTodayCard(it) }

    // X23
    @Test fun replayWholeDay() = paparazzi.dash(DashShots.replay, DashShots.route("dash/replay/${DashShots.replayDate}"))
    @Test fun replayMidDay() = paparazzi.afterAlone(DashShots.replay, "Replay a day") {
        ReplayBody(DashShots.replayDay, Sample34.zones, DashMotion.FULL, DashShots.today, start = 14 * 60 + 30)
    }
    @Test fun replayMotionOffHourSteps() = paparazzi.afterAlone(DashShots.replay, "Replay a day") {
        ReplayBody(DashShots.replayDay, Sample34.zones, DashMotion.OFF, DashShots.today, start = 9 * 60)
    }
    @Test fun replayNoMinutes() = paparazzi.dash(DashShots.replayNone, DashShots.route("dash/replay/${DashShots.replayDate}"))
}
