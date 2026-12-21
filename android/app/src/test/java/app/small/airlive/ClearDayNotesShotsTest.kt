package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/*
 * 4.13 fork D renders: V7 the quick-log note row and its sheet, a number's history chart with note dots (a scrubbed noted day
 * and its readout), a day's notes, Go to a day, the Trends card and the search; V10 the day's end setting; light and dark.
 * Made-up notes and days only.
 */
internal object NoteSamples {
    val today: LocalDate = Sample34.today
    private val zone = Sample34.zone

    private fun at(daysAgo: Long, h: Int, m: Int) = today.minusDays(daysAgo).atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    val notes: List<DayNote> = listOf(
        DayNote(today.minusDays(75), at(75, 9, 0), "started running again"),
        DayNote(today.minusDays(40), at(40, 21, 5), "new mattress"),
        DayNote(today.minusDays(24), at(24, 18, 40), "shoes rubbed on the long walk"),
        DayNote(today.minusDays(16), at(16, 7, 15), "long flight, little sleep"),
        DayNote(today.minusDays(9), at(9, 23, 10), "wedding"),
        DayNote(today.minusDays(3), at(3, 8, 30), "fever"),
        DayNote(today.minusDays(3), at(3, 20, 0), "early night"),
        DayNote(today, at(0, 8, 10), "new shoes"),
    ).map { it.copy(text = DayNotes.clean(it.text)) }

    fun with(st: UiState, n: List<DayNote> = notes): UiState = st.copy(out = st.out.copy(dayNotes = NotesUi(true, n)))

    val ui: UiState = with(CS.ui)
    val none: UiState = with(CS.ui, emptyList())
    val rest: UiState get() = with(CS.hist("rest"))
    val steps: UiState get() = with(CS.hist("steps"))
    /** Go to a day with the day of the fever open. */
    val fever: UiState get() = with(Hist34.ui(viewDay = today.minusDays(3)).copy(setup = CS.ui.setup))

    fun dayEnd(end: Int): UiState = CS.ui.copy(out = CS.ui.out.copy(prefs = CS.ui.out.prefs + (DayClock.KEY to "$end")))
}

/** The app with [pick] as the chart's selected slot (LocalPick: the scrubbed day and its readout). */
internal fun Paparazzi.pickedShot(st: UiState, tab: Int, stack: List<String>, pick: Int, only: Boolean? = null) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalPick provides pick,
            ) {
                ClearApp(st, noop40, tab, stack, null, null)
            }
        }
    }
}

/** The quick-log row with the note sheet open over it. */
internal fun Paparazzi.noteSheetShot(st: UiState, only: Boolean? = null, body: @Composable ColumnScope.() -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) {
                    DetailScreen("Quick log", null) { Panel { NoteQuickRow(st) } }
                    Sheet(visible = true, onClose = {}) { body() }
                }
            }
        }
    }
}

class ClearDayNotesShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val today = NoteSamples.today

    // Today > Quick log and the sheet
    @Test fun quickLogNoteRow() = paparazzi.afterAlone(NoteSamples.ui, "Quick log") { Panel { NoteQuickRow(it) } }
    @Test fun quickLogNoNoteYet() = paparazzi.afterAlone(NoteSamples.none, "Quick log") { Panel { NoteQuickRow(it) } }
    @Test fun noteSheetNew() = paparazzi.noteSheetShot(NoteSamples.none) { DayNoteSheet(today, null, {}) }
    @Test fun noteSheetTyped() = paparazzi.noteSheetShot(NoteSamples.none) { DayNoteSheet(today, null, {}, start = "slept badly after the late coffee") }
    @Test fun noteSheetEdit() = paparazzi.noteSheetShot(NoteSamples.ui) { DayNoteSheet(today, NoteSamples.notes.last(), {}) }

    // the dots on a number's history chart (a line and a bar chart), a noted day scrubbed: its readout says the note
    @Test fun restHistoryNoteDotsScrubbed() = paparazzi.pickedShot(NoteSamples.rest, 4, listOf("number:rest"), 26)
    @Test fun stepsHistoryNoteDots() = paparazzi.pickedShot(NoteSamples.steps, 4, listOf("number:steps"), 20)
    @Test fun restHistoryNoNotes() = paparazzi.pickedShot(CS.hist("rest"), 4, listOf("number:rest"), 26, only = false)
    @Test fun historyNoteRows() = paparazzi.afterAlone(NoteSamples.ui, "Resting heart rate") { HistoryNoteRow(today.minusDays(3), it); HistoryNoteRow(today.minusDays(5), it) }

    // Go to a day
    @Test fun goToADayNotes() = paparazzi.afterAlone(NoteSamples.fever, "Go to a day") { DayNoteSection(it) }
    @Test fun goToADayScreen() = paparazzi.both(NoteSamples.fever, tab = 4, stack = listOf("day"))

    // Trends card and the search
    @Test fun trendsCard() = paparazzi.afterAlone(NoteSamples.ui, "Trends") { NotesTrendsCard(it) }
    @Test fun trendsCardNoNotes() = paparazzi.afterAlone(NoteSamples.none, "Trends") { NotesTrendsCard(it) }
    @Test fun searchAll() = paparazzi.both(NoteSamples.ui, tab = 4, stack = listOf(X413.ROUTE + "notes"))
    @Test fun searchWords() = paparazzi.both(NoteSamples.ui, tab = 4, stack = listOf(X413.ROUTE + "notes/shoes"))
    @Test fun searchNothingFound() = paparazzi.both(NoteSamples.ui, tab = 4, stack = listOf(X413.ROUTE + "notes/zzz"))
    @Test fun searchNoNotesYet() = paparazzi.both(NoteSamples.none, tab = 4, stack = listOf(X413.ROUTE + "notes"))

    // V10 the day's end
    @Test fun dayEndsAtMidnight() = paparazzi.afterAlone(NoteSamples.dayEnd(0), "Your body and goals") { DayEndSection(it) }
    @Test fun dayEndsAtFour() = paparazzi.afterAlone(NoteSamples.dayEnd(240), "Your body and goals") { DayEndSection(it) }
    @Test fun bodySettingsScreen() = paparazzi.both(NoteSamples.dayEnd(240), tab = 0, stack = listOf("settings", "settings-body"))
}
