package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/** 4.2 fork B renders: body figure (G3), sleep field (G9), ridges (G10), skyline (G11), year rings (G25), body weather (G26), light and dark. Made-up data. */
class ClearShowVizShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    /** No band data at all: every stage says what fills it. */
    private val empty = CS.ui.copy(history = null, ins = null, heartToday = null, connected = false, bpm = null, hist = HistUi())
    private val notLive = CS.ui.copy(connected = false, bpm = null)
    /** Every day kept, opened the way the year grids open it. */
    private val allSteps = CS.ui.copy(hist = CS.ui.hist.copy(open = "steps", data = Hist34.data("steps")))
    private fun ready(label: String, score: Int, off: Boolean = false): UiState {
        val i = CS.ui.ins!!
        val r = i.readiness!!
        return CS.ui.copy(ins = i.copy(
            readiness = r.copy(score = score, label = label),
            offDay = if (off) OffDay(r.date, listOf("resting heart rate +7 bpm", "HRV −21 %")) else null,
        ))
    }

    @Test fun hologram() = paparazzi.viz(CS.ui, "hologram")
    @Test fun hologramResting() = paparazzi.viz(notLive, "hologram")
    @Test fun hologramEmpty() = paparazzi.viz(empty, "hologram")
    @Test fun sky() = paparazzi.viz(CS.ui, "sky")
    @Test fun skyEmpty() = paparazzi.viz(empty, "sky")
    @Test fun landscape() = paparazzi.viz(CS.ui, "landscape")
    @Test fun landscapeEmpty() = paparazzi.viz(empty, "landscape", heart = false)
    @Test fun skyline() = paparazzi.viz(CS.ui, "skyline")
    @Test fun skylineEmpty() = paparazzi.viz(empty, "skyline")
    @Test fun rings() = paparazzi.viz(allSteps, "rings")
    @Test fun ringsEmpty() = paparazzi.viz(empty, "rings")
    @Test fun weatherReady() = paparazzi.viz(ready("READY", 82), "weather")
    @Test fun weatherSteady() = paparazzi.viz(ready("STEADY", 64), "weather")
    @Test fun weatherLow() = paparazzi.viz(ready("TAKE IT EASY", 44), "weather")
    @Test fun weatherStorm() = paparazzi.viz(ready("STEADY", 58, off = true), "weather")
    @Test fun weatherEmpty() = paparazzi.viz(empty, "weather")
}

/** The two busiest stages at 2x text. */
class ClearShowVizLargeTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun hologram() = paparazzi.viz(CS.ui, "hologram")
    @Test fun skyline() = paparazzi.viz(CS.ui, "skyline")
}

/** A fork B Show screen light then dark: the still frame, the made-up kept heart days for the ridges. */
private fun Paparazzi.viz(st: UiState, id: String, heart: Boolean = true) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalHeartDays provides (if (heart) SampleHeart.days else null),
            ) { ClearApp(st, noop40, 0, listOf("show:$id"), null, null) }
        }
    }
}
