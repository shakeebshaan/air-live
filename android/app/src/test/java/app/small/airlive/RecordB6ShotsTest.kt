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

/*
 * 5.2 row B6 (Recording and heart record) renders, CLEAR light, CLEAR dark and REDLINE: Heart now's Mark a moment with the
 * new "Volume down marks with the screen off" switch on (a marker from it, with and without Vibrate), and Record a route's
 * stretches for the recording on the map (live, a dropped link the sync filled, the band off; and an old one with no kept
 * heart record). Made-up values only, laid around the sample's own "now".
 */
private object B6 {
    private const val MIN = 60_000L
    private val now = Sample.now.toEpochMilli()

    private fun mark(haptics: Boolean): UiState {
        val prefs = mapOf(SenseKeys.SHAKE to "1", SenseKeys.VOLUME to "1", SenseKeys.VOLUME_OFF to "1")
        val st = CS.ui.copy(bpm = 132, connected = true, hrStaleS = 0, out = OutUi(prefs = prefs, sense = SenseUi(mark = MarkUi(lastAt = now - 6 * MIN, today = 2, how = "volume key, screen off"))))
        return st.copy(settings = st.settings.copy(haptics = haptics))
    }

    val markScreenOff = mark(haptics = true)
    val markScreenOffNoVibrate = mark(haptics = false)

    /** A 52-minute run that ended 3 h ago: live, a dropped link the band's sync filled, live, the band off 4 min, live. */
    private val start = now - 3 * 60 * MIN - 52 * MIN
    private val end = now - 3 * 60 * MIN
    private fun s(a: Int, b: Int, src: HrSrc) = Stretch(start + a * MIN, start + b * MIN, src)
    private val heal = Heal(
        start, end,
        listOf(s(0, 18, HrSrc.LIVE), s(18, 25, HrSrc.SYNCED), s(25, 39, HrSrc.LIVE), s(39, 43, HrSrc.NONE), s(43, 52, HrSrc.LIVE)),
        liveMin = 41, syncedMin = 7, healed = 7, noneMin = 4,
    )
    private val meta = SessionMeta(start, end, 8_420.0, 3_120)

    private fun rec(h: Heal?): UiState = CS.ui.copy(
        recording = false, sessions = listOf(meta), shownSession = start,
        out = CS.ui.out.copy(guard = GuardUi(ready = true, rec = RecStretches(start, h))),
    )

    val recording = rec(heal)
    val notKept = rec(null)
}

/** A section alone: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.b6Alone(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") { b6Frame(st, dark, title, body) }
    try {
        snapshot("redline") { AirTheme(true, look = AirLook.REDLINE) { b6Body(st, true, title, body) } }
    } finally { LookNow.look = AirLook.CLEAR }
}

@Composable
private fun b6Frame(st: UiState, dark: Boolean, title: String, body: @Composable (UiState) -> Unit) = AirTheme(dark) { b6Body(st, dark, title, body) }

@Composable
private fun b6Body(st: UiState, dark: Boolean, title: String, body: @Composable (UiState) -> Unit) {
    CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
        Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
    }
}

class RecordB6ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // C20: volume down marks during a recording with the screen off
    @Test fun markWithTheScreenOff() = paparazzi.b6Alone(B6.markScreenOff, "Heart now") { ShakeMarkSection(it) }
    @Test fun markWithTheScreenOffNoVibrate() = paparazzi.snapshot("clear-light") { b6Frame(B6.markScreenOffNoVibrate, false, "Heart now") { ShakeMarkSection(it) } }

    // Y3: the stretches of the recording on Record a route's map
    @Test fun recordingStretches() = paparazzi.b6Alone(B6.recording, "Record a route") { RecordingStretchSection(it) }
    @Test fun recordingStretchesNotKept() = paparazzi.snapshot("clear-light") { b6Frame(B6.notKept, false, "Record a route") { RecordingStretchSection(it) } }
}
