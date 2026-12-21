package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test

/*
 * 4.13 fork A renders: One day, every lane (a full made-up day, a day with only heart rate, a past day, the readout at a
 * touched minute, the day not read yet), the section on Go to a day and the row on Today's heart. Made-up values only: the
 * 4.2c sample day (SampleHeart, SampleLanes) plus made-up circuits, screen-on spans, calendar times, taps and a day note.
 */
internal object LaneSamples {
    private val zone = Sample34.zone
    val today: LocalDate = SampleLanes.today
    val past: LocalDate = today.minusDays(3)
    private val nowMs = Sample.now.toEpochMilli()
    private fun at(d: LocalDate, min: Int) = d.atStartOfDay(zone).toInstant().toEpochMilli() + min * 60_000L
    private fun span(d: LocalDate, a: Int, b: Int) = at(d, a) to at(d, b)

    /** Today until 19:30: the sample's heart, steps, sleep, walks and places, a circuit, the screen, two meetings, taps and notes. */
    val full: LaneDay by lazy {
        LaneMath.build(
            LaneIn(
                today, zone, 0, nowMs, listOfNotNull(SampleHeart.day(today)), listOfNotNull(SampleLanes.lanes(today)),
                circuits = listOf(CircuitRun(at(today, 12 * 60 + 30), at(today, 12 * 60 + 42), listOf("Push-ups", "Squats", "Lunges"), listOf(15, 15, 12), listOf(15, 15, 12), 72, 131, 28)),
                screen = listOf(span(today, 460, 475), span(today, 550, 565), span(today, 770, 800), span(today, 965, 980), span(today, 1145, 1165)),
                screenFrom = at(today.minusDays(3), 0),
                meetings = listOf(span(today, 9 * 60, 9 * 60 + 45), span(today, 15 * 60, 15 * 60 + 45)),
                taps = listOf(at(today, 8 * 60 + 10) to "coffee", at(today, 11 * 60 + 30) to "water", at(today, 15 * 60 + 50) to "coffee"),
                notes = SampleLanes.notes, dayNotes = listOf(at(today, 17 * 60) to "New shoes"),
            ),
        )
    }

    /** Today with only the band's heart rate: no lanes kept, no Usage access, no calendar. */
    val heartOnly: LaneDay by lazy { LaneMath.build(LaneIn(today, zone, 0, nowMs, listOfNotNull(SampleHeart.day(today)))) }

    /** A weekday three days ago: the walk to work and back, the office, meetings and the screen. */
    val pastDay: LaneDay by lazy {
        LaneMath.build(
            LaneIn(
                past, zone, 0, nowMs, listOfNotNull(SampleHeart.day(past)), listOfNotNull(SampleLanes.lanes(past)),
                screen = listOf(span(past, 420, 440), span(past, 600, 615), span(past, 780, 820), span(past, 1290, 1335)),
                screenFrom = at(past.minusDays(2), 0),
                meetings = listOf(span(past, 10 * 60, 10 * 60 + 30), span(past, 14 * 60, 15 * 60)),
                taps = listOf(at(past, 9 * 60 + 15) to "coffee", at(past, 21 * 60 + 40) to "late meal"),
            ),
        )
    }

    fun state(vararg days: LaneDay): UiState = CS.ui.copy(out = CS.ui.out.copy(lanes = LanesUi(true, days.associateBy { it.date })))

    /** The past day open in the app (Go to a day), its lanes read. */
    fun pastState(): UiState = Hist34.ui(viewDay = past).copy(setup = CS.ui.setup, out = CS.ui.out.copy(lanes = LanesUi(true, mapOf(past to pastDay))))
}

/** Sections alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.lanesAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearLanesShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val lanes = listOf(X413.ROUTE + "lanes")

    @Test fun fullDay() = paparazzi.both(LaneSamples.state(LaneSamples.full), tab = 1, stack = lanes)
    @Test fun touchedMinute() = paparazzi.both(LaneSamples.state(LaneSamples.full), tab = 1, stack = listOf(X413.ROUTE + "lanes/${LaneSamples.today}/10:20"))
    @Test fun heartRateOnly() = paparazzi.both(LaneSamples.state(LaneSamples.heartOnly), tab = 1, stack = lanes)
    @Test fun pastDay() = paparazzi.both(LaneSamples.pastState(), tab = 4, stack = lanes)
    @Test fun notReadYet() = paparazzi.both(CS.ui, tab = 1, stack = lanes)
    @Test fun goToADaySection() = paparazzi.lanesAlone(LaneSamples.pastState(), "Go to a day") { EveryLaneDaySection(it) }
    @Test fun goToADayNotReadYet() = paparazzi.lanesAlone(CS.ui, "Go to a day") { EveryLaneDaySection(it) }
}
