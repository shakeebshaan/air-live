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
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/*
 * 4.5 fork T renders: the Today board. U2 guess then see (the morning card, the line under readiness, its screen), U5 the
 * fact of the day, U11 your year (the 31 Dec card pinned, the screen, the Your week row), U13 the moment cards (workout
 * hour, after the workout, the evening) and V6 Today layout (with its Settings row). Made-up data only: the sample's
 * invented history, invented ratings; clocks set to the moment each card belongs to.
 */

internal object BS {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

    /** The sample's day at [h]:[m] (or another day's). */
    fun at(h: Int, m: Int = 0, d: LocalDate = today): Clock = Clock.fixed(d.atStartOfDay(zone).plusMinutes(h * 60L + m).toInstant(), zone)

    private val ins: Ins = CS.ui.insight!!
    private val ready: Readiness = ins.readiness?.copy(date = today) ?: Readiness(
        72, "Ready", listOf(Part("HRV", 20, 25, "Made up"), Part("RESTING HR", 18, 25, "Made up"), Part("SLEEP", 22, 30, "Made up"), Part("LOAD", 12, 20, "Made up")), today, 14,
    )
    private val base: UiState = CS.ui.copy(ins = ins.copy(readiness = ready))
    private val fact: Fact? = Facts.pick(Facts.all(ins.year, today, zone), today, emptyList())

    /** 13 invented mornings before today: the feeling and the score mostly agree, two do not. */
    private val feel = listOf(4, 3, 5, 2, 4, 3, 1, 4, 5, 3, 2, 4, 3)
    private val score = listOf(78, 64, 86, 58, 74, 70, 41, 52, 90, 61, 49, 81, 68)
    val guesses: List<Guess> = feel.indices.map { i ->
        Guess(
            today.minusDays((13 - i).toLong()), listOf((feel[i] + i % 2).coerceAtMost(5), feel[i], 5 - i % 3, 3 + i % 2, feel[i]), score[i],
            ready.parts.mapIndexed { k, p -> p.name to (if (k == 0) p.max * feel[i] / 5 else p.max * score[i] / 100) },
        )
    }
    private val todayGuess = Guess(today, listOf(4, 3, 4, 3, 4), ready.score, ready.parts.map { it.name to it.points })

    private fun boardState(board: BoardUi, prefs: Map<String, String> = emptyMap(), st: UiState = base) =
        st.copy(out = st.out.copy(board = board, prefs = st.out.prefs + prefs))

    private val withFact = BoardUi(guesses = guesses, fact = fact, factDate = today, factDays = ins.year.size)
    val morning: UiState = boardState(withFact)
    val rated: UiState = boardState(withFact.copy(guesses = guesses + todayGuess))
    val pinned: UiState = boardState(withFact, mapOf(BoardKeys.PINS to "steps,quicklog", BoardKeys.HIDDEN to "spikes,onthisday"))
    val yearPinned: UiState = boardState(BoardUi(), mapOf(BoardKeys.PINS to "year"))
    val fewGuesses: UiState = boardState(BoardUi(guesses = guesses.takeLast(3)))
    val thinYear: UiState = boardState(BoardUi(), st = base.copy(ins = ins.copy(readiness = ready, year = ins.year.takeLast(20))))
}

/** A host screen's piece alone on a detail frame at [clock] (Your week is taller than one render). */
private fun Paparazzi.alone(st: UiState, clock: Clock, title: String, body: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides clock, LocalDark provides dark, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72))) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

/** [both] at another time of day. */
private fun Paparazzi.bothAt(clock: Clock, st: UiState, tab: Int = 0, stack: List<String> = emptyList()) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
                ClearApp(st, noop40, tab, stack, null, null)
            }
        }
    }
}

class ClearBoardShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // Today through the day (U13 + U1 headline): the guess before readiness, the rated line, the workout hour, after it, the evening
    @Test fun todayMorningGuess() = paparazzi.bothAt(BS.at(7, 40), BS.morning)
    @Test fun todayMorningRated() = paparazzi.bothAt(BS.at(8, 10), BS.rated)
    @Test fun todayWorkoutHour() = paparazzi.bothAt(BS.at(15, 20), BS.morning) // the sample's circuits put the usual workout hour at 15:00
    @Test fun todayAfterWorkout() = paparazzi.both(BS.morning)
    @Test fun todayEvening() = paparazzi.bothAt(BS.at(21, 30), BS.morning)
    // V6 pins on Today, the 31 Dec year card pinned
    @Test fun todayPinned() = paparazzi.bothAt(BS.at(12, 15), BS.pinned)
    @Test fun todayYearCard() = paparazzi.bothAt(BS.at(10, 0, LocalDate.of(2026, 12, 31)), BS.yearPinned)

    // screens
    @Test fun todayLayout() = paparazzi.both(BS.pinned, stack = listOf("settings", Daily.ROUTE + "today-layout"))
    @Test fun todayLayoutDefault() = paparazzi.both(BS.morning, stack = listOf("settings", Daily.ROUTE + "today-layout"))
    @Test fun settingsRow() = paparazzi.both(BS.pinned, stack = listOf("settings"))
    @Test fun guessScreen() = paparazzi.both(BS.morning, stack = listOf(Daily.ROUTE + "guess"))
    @Test fun guessScreenFew() = paparazzi.both(BS.fewGuesses, stack = listOf(Daily.ROUTE + "guess"))
    @Test fun yearScreen() = paparazzi.both(BS.morning, stack = listOf(Daily.ROUTE + "year"))
    @Test fun yearScreenThin() = paparazzi.both(BS.thinYear, stack = listOf(Daily.ROUTE + "year"))
    @Test fun yourWeekYearRow() = paparazzi.alone(BS.morning, sampleClock, "Your week") { YourYearRow(it) }
}

class ClearBoardBigTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun todayMorningGuess() = paparazzi.bothAt(BS.at(7, 40), BS.morning)
    @Test fun todayLayout() = paparazzi.both(BS.pinned, stack = listOf("settings", Daily.ROUTE + "today-layout"))
}
