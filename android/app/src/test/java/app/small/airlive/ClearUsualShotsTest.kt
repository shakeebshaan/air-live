package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.6 fork I renders: N11 on What helps your sleep (links tested and passed, none passed), O14 night 1 of 2 and two
 * nights on Readiness, W2 day tags (Go to a day, a history screen, the paused step goal on Today and Steps, a frozen
 * run on Records and streaks), W7 a usual that moved (Your numbers, and the section alone). Made-up values only.
 */
private val zone: ZoneId = ZoneId.systemDefault()
private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

internal object UsualSamples {
    private val ins: Ins = CS.ui.ins!!

    val links = listOf(
        Link("a workout day", "deep sleep", 84.0, 66.0, 14, 31, "min", 0.0004),
        Link("bed before 23:10", "HRV next morning", 46.0, 41.0, 22, 23, "ms", 0.006),
    )

    fun withIns(st: UiState = CS.ui, f: (Ins) -> Ins): UiState = st.copy(ins = f(st.ins ?: ins))

    val helps: UiState = withIns { it.copy(helps = Helps(links, 46, 24)) }
    val helpsNone: UiState = withIns { it.copy(helps = Helps(emptyList(), 46, 24)) }

    private val signs = listOf("resting heart rate +6 bpm", "HRV −18 %")
    val nightOne: UiState = withIns(CS.hist("readiness", inputsAt = Sample34.today)) { it.copy(offDay = null, offFirst = OffDay(it.today, signs)) }
    val twoNights: UiState = withIns(CS.hist("readiness", inputsAt = Sample34.today)) { it.copy(offDay = OffDay(it.today, signs), offFirst = null) }

    val tagMap: Map<LocalDate, String> = mapOf(
        today.minusDays(2) to "sick", today.minusDays(3) to "sick", today.minusDays(11) to "travel",
        today.minusDays(25) to "festival", today.minusDays(40) to "bandoff",
    )
    fun tagged(st: UiState = CS.ui, m: Map<LocalDate, String> = tagMap): UiState = st.copy(out = st.out.copy(tags = TagUi(true, m)))
    val todaySick: UiState = tagged(m = tagMap + (today to "sick"))

    val frozenRun: UiState = withIns(tagged()) { i -> i.copy(records = (i.records ?: Records(null, null, null, null, null, 0, 40)).copy(current = 9, frozen = 2)) }

    /** 75 made-up days: resting heart rate 59-61 six weeks ago, 55-57 now; HRV up from 38-42 to 44-48; steps the same. */
    val moved: UiState = withIns { i ->
        val year = (74 downTo 0).map { b ->
            val d = today.minusDays(b.toLong())
            val old = b in 43..72
            val new = b in 1..30
            DayRec(
                d, steps = if (b > 0) 8000 + (b % 5) * 400 else null,
                rest = if (old) 60.0 + (b % 3 - 1) else if (new) 56.0 + (b % 3 - 1) else null,
                hrv = if (old) 40.0 + (b % 5 - 2) else if (new) 46.0 + (b % 5 - 2) else null,
            )
        }
        i.copy(year = year, today = today, days = year.size)
    }
}

/** A section alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.usualAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearUsualShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // N11
    @Test fun helpsTestedAndPassed() = paparazzi.both(UsualSamples.helps, tab = 3, stack = listOf("helps"))
    @Test fun helpsNonePassed() = paparazzi.both(UsualSamples.helpsNone, tab = 3, stack = listOf("helps"))
    @Test fun sleepTabHelpsCard() = paparazzi.both(UsualSamples.helps, tab = 3)

    // O14
    @Test fun readinessNightOne() = paparazzi.both(UsualSamples.nightOne, tab = 1, stack = listOf("readiness"))
    @Test fun readinessTwoNights() = paparazzi.both(UsualSamples.twoNights, tab = 1, stack = listOf("readiness"))

    // W2
    @Test fun goToADayTagged() = paparazzi.both(UsualSamples.tagged(), tab = 4, stack = listOf("day"))
    @Test fun goToADayTodayTagged() = paparazzi.both(UsualSamples.todaySick, tab = 4, stack = listOf("day"))
    @Test fun historyTagged() = paparazzi.both(UsualSamples.tagged(CS.hist("rest")), stack = listOf("number:rest"))
    @Test fun todayGoalPaused() = paparazzi.both(UsualSamples.todaySick, tab = 0)
    @Test fun stepsGoalPaused() = paparazzi.both(UsualSamples.tagged(CS.hist("steps"), UsualSamples.tagMap + (today to "sick")), tab = 2, stack = listOf("steps"))
    @Test fun recordsFrozen() = paparazzi.both(UsualSamples.frozenRun, tab = 4, stack = listOf("records"))

    // W7
    @Test fun usualMoved() = paparazzi.usualAlone(UsualSamples.moved, "Your numbers") { UsualMovedSection(it) }
    @Test fun usualMovedThin() = paparazzi.usualAlone(UsualSamples.withIns { it.copy(year = it.year.takeLast(20)) }, "Your numbers") { UsualMovedSection(it) }
    @Test fun yourNumbers() = paparazzi.both(tab = 4, stack = listOf("numbers"))
}

/** 200 % text: Go to a day with tags, a usual that moved, night 1 of 2. */
class ClearUsualBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun goToADayTaggedBigText() = paparazzi.usualAlone(UsualSamples.todaySick, "Go to a day", only = false) { DayTagSection(it) }
    @Test fun usualMovedBigText() = paparazzi.usualAlone(UsualSamples.moved, "Your numbers", only = false) { UsualMovedSection(it) }
    @Test fun nightOneBigText() = paparazzi.usualAlone(UsualSamples.nightOne, "Readiness", only = false) { Panel { OffDayNightOne(it) } }
}
