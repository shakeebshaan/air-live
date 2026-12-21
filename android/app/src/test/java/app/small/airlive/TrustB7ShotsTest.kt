package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 row B7 (Trust and seasons) renders, CLEAR light, CLEAR dark and REDLINE: W6's Solid / Thin mark beside the source tag
 * on the worked-out cards (Today, Activity, Sleep and Trends tabs), readiness Thin and readiness not shown yet (REDLINE's
 * board says how many nights it still needs), and X21's seasons with the phone's holiday calendar read, with no holiday
 * calendar on the phone and with calendar access off. Made-up data only (the 3.4 sample history).
 */
private object B7 {
    val ui: UiState = CS.ui
    private val ins = ui.insight!!

    /** Readiness on 10 nights: Thin (Solid from 14). */
    val thin: UiState = ui.copy(ins = ins.copy(readiness = ins.readiness!!.copy(nights = 10)))

    /** 4 nights so far: readiness not shown yet (shown from 7). */
    val hidden: UiState = ui.copy(ins = ins.copy(readiness = null, baseNights = 4))

    /** REDLINE's board (its whole page, where the night strip sits low): the same two on the REDLINE sample. */
    private val rl: UiState get() = RedSample.full
    val rlThin: UiState by lazy { rl.copy(ins = rl.insight!!.copy(readiness = rl.insight!!.readiness!!.copy(nights = 10))) }
    val rlHidden: UiState by lazy { rl.copy(ins = rl.insight!!.copy(readiness = null, baseNights = 4)) }
}

/** A whole screen: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.b7App(st: UiState, tab: Int, stack: List<String> = emptyList()) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
                ClearApp(st, noop40, tab, stack, null, null)
            }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides true) {
                    ClearApp(st, noop40, tab, stack, null, null)
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

class TrustB7ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // W6: the mark on the worked-out cards of each tab (Weight hands its own count of weigh-ins)
    @Test fun todayReadinessThin() = paparazzi.b7App(B7.thin, tab = 0)
    @Test fun todayReadinessNotShownYet() = paparazzi.b7App(B7.hidden, tab = 0)
    @Test fun redlineBoardReadinessThin() = paparazzi.redWhole(B7.rlThin, 0, RedlineWholeShotsTest.H.today)
    @Test fun redlineBoardReadinessNotShownYet() = paparazzi.redWhole(B7.rlHidden, 0, RedlineWholeShotsTest.H.today)
    @Test fun activityTabMarks() = paparazzi.b7App(B7.ui, tab = 2)
    @Test fun sleepTabMarks() = paparazzi.b7App(B7.ui, tab = 3)
    @Test fun trendsTabMarks() = paparazzi.b7App(B7.ui, tab = 4)

    // X21: the phone's holiday calendar read; none on the phone; calendar access off
    @Test fun seasonsWithHolidays() = paparazzi.b7App(PatShots.holUi, tab = 4, stack = PatShots.route("pattern/seasons"))
    @Test fun seasonsNoHolidayCalendar() = paparazzi.b7App(PatShots.noHolUi, tab = 4, stack = PatShots.route("pattern/seasons"))
    @Test fun seasonsCalendarAccessOff() = paparazzi.b7App(PatShots.ui, tab = 4, stack = PatShots.route("pattern/seasons"))
}
