package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.13 fork D at 200 % text: the quick-log note row and sheet, a history chart with a scrubbed noted day, the search, the day's end. */
class ClearDayNotesBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    private val today = NoteSamples.today

    @Test fun quickLogNoteRowBigText() = paparazzi.afterAlone(NoteSamples.ui, "Quick log", only = false) { Panel { NoteQuickRow(it) } }
    @Test fun noteSheetBigText() = paparazzi.noteSheetShot(NoteSamples.none, only = true) { DayNoteSheet(today, null, {}, start = "slept badly after the late coffee") }
    @Test fun restHistoryNoteDotsBigText() = paparazzi.pickedShot(NoteSamples.rest, 4, listOf("number:rest"), 26, only = false)
    @Test fun searchBigText() = paparazzi.clearShot("dark", true, NoteSamples.ui, 4, listOf(X413.ROUTE + "notes/shoes"))
    @Test fun goToADayNotesBigText() = paparazzi.afterAlone(NoteSamples.fever, "Go to a day", only = true) { DayNoteSection(it) }
    @Test fun trendsCardBigText() = paparazzi.afterAlone(NoteSamples.ui, "Trends", only = false) { NotesTrendsCard(it) }
    @Test fun dayEndsAtFourBigText() = paparazzi.afterAlone(NoteSamples.dayEnd(240), "Your body and goals", only = false) { DayEndSection(it) }
}
