package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * 5.1.2 "Auto record" renders (made-up data only, the pinned 19:30 sample clock): the AUTO RECORD block in each state
 * (on and waiting with two routes that started by themselves today, recording one now, off, blocked by battery saver,
 * waiting with the battery-use and auto-start warning) in CLEAR light, CLEAR dark and REDLINE; "Why didn't it record?" on
 * a made-up day (a walk at 17:45 Play services missed while battery saver was on); and the Activity tab whole with the
 * phone's steps after the band's sync and a phone-only day.
 */
internal object ArSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = LocalDate.now(sampleClock)
    private fun t(h: Int, m: Int) = today.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private val routes = listOf(SessionMeta(t(7, 42), t(8, 10), 2_430.0, 600), SessionMeta(t(13, 10), t(13, 24), 1_120.0, 300))

    /** The made-up day's log: a walk at 07:41 recorded by the trail; one at 17:45 missed while battery saver was on. */
    val log: List<RecEvent> = run {
        val ok = RecFacts()
        listOf(
            RecEvent(t(0, 1), RecEv.STATE, ok.line()),
            RecEvent(t(7, 30), RecEv.DOING, "STILL"), RecEvent(t(7, 41), RecEv.DOING, "WALK"),
            RecEvent(t(7, 41), RecEv.TRY, "trail"), RecEvent(t(7, 41), RecEv.STARTED, "trail"), RecEvent(t(8, 41), RecEv.FIXES, "trail", 410),
        ) + (0 until 70).flatMap {
            val at = t(1, 0) + it * 15 * 60_000L
            listOf(RecEvent(at, RecEv.STEPS, "job/15", if (it == 67) 1_240 else 20), RecEvent(at, RecEv.CHECK, "job"))
        } + listOf(
            RecEvent(t(16, 50), RecEv.STATE, ok.copy(saver = true).line()),
            RecEvent(t(17, 46), RecEv.TRIGGER, "steps", 1_240), RecEvent(t(17, 46), RecEv.TRY, "trail"),
            RecEvent(t(17, 46), RecEv.REFUSED, "trail:ForegroundServiceStartNotAllowedException"),
            RecEvent(t(18, 30), RecEv.STATE, ok.line()),
        )
    }

    private fun phone(st: UiState): Map<LocalDate, DaySteps> = mapOf(
        today to DaySteps(today, st.day?.steps?.toInt(), 1_240, t(13, 5)),
        today.minusDays(3) to DaySteps(today.minusDays(3), null, 3_180, t(0, 0) - 3 * 86_400_000L),
    )

    private fun ui(u: AutoRecUi, prefs: Map<String, String> = emptyMap(), st: UiState = CS.ui): UiState {
        val s = st.copy(sessions = (st.sessions + routes).sortedByDescending { it.start }, phoneDays = phone(st))
        return s.copy(out = s.out.copy(autoRec = u.copy(kept = u.kept + routes.map { it.start }, log = log), prefs = s.out.prefs + prefs))
    }

    val waiting: UiState by lazy { ui(AutoRecUi(leftToday = 2)) }
    val warn: UiState by lazy { ui(AutoRecUi(facts = RecFacts(unrestricted = false, autoStart = true))) }
    val recording: UiState by lazy { OutingSamples.liveMoving.let { ui(AutoRecUi(auto = it.trackStart), st = it) } }
    val off: UiState by lazy { ui(AutoRecUi(), prefs = mapOf(AutoRecRule.KEY to "0")) }
    val blocked: UiState by lazy { ui(AutoRecUi(facts = RecFacts(saver = true))) }
    /** REDLINE's Activity whole: the full REDLINE sample with the block, the phone's steps and a phone-only day. */
    val redActivity: UiState by lazy { ui(AutoRecUi(leftToday = 2), st = RedSample.full) }
}

/** A block alone on a detail frame: CLEAR light, CLEAR dark, then REDLINE. */
internal fun Paparazzi.threeLooks(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    afterAlone(st, title, body = body)
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides true, LocalState provides st) {
                    Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

class AutoRecordShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun blockWaiting() = paparazzi.threeLooks(ArSamples.waiting, "Activity") { AutoRecordBlock(it) }
    @Test fun blockRecording() = paparazzi.threeLooks(ArSamples.recording, "Activity") { AutoRecordBlock(it) }
    @Test fun blockOff() = paparazzi.threeLooks(ArSamples.off, "Activity") { AutoRecordBlock(it) }
    @Test fun blockBlockedBySaver() = paparazzi.threeLooks(ArSamples.blocked, "Activity") { AutoRecordBlock(it) }
    @Test fun blockWaitingWithWarning() = paparazzi.threeLooks(ArSamples.warn, "Activity") { AutoRecordBlock(it) }

    // "Why didn't it record?" (CLEAR light and dark, then REDLINE)
    @Test fun whySheet() {
        paparazzi.both(ArSamples.warn, tab = 2, stack = listOf(AUTO_WHY_ROUTE))
        paparazzi.redShot("redline", ArSamples.warn, tab = 2, stack = listOf(AUTO_WHY_ROUTE))
    }

    // the Activity tab whole: the block at the top, the last 7 days with the phone's steps (REDLINE), the card (CLEAR)
    @Test fun activityRedline() = paparazzi.redShot("redline", ArSamples.redActivity, tab = 2)
    @Test fun activityClear() = paparazzi.both(ArSamples.waiting, tab = 2)
}
