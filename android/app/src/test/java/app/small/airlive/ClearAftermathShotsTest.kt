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
 * 4.7 fork H renders: N8 after effects (Trends card, the screen, the Readiness section, too few events), N9 response curves
 * (Your heart in your day, the curves screen, your own buttons on Quick log and their screen), N10 decisions (section with
 * one waiting, the screen with counts by state, too few), O13 illness look-back (Readiness section, the screen, none yet).
 * Made-up values only.
 */
private val zone: ZoneId = ZoneId.systemDefault()
private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

internal object AfterSamples {
    private fun dates(n: Int, every: Long, from: Long = 6): List<LocalDate> = (n - 1 downTo 0).map { today.minusDays(from + it * every) }

    val sets: List<AfterSet> = listOf(
        AfterSet(AfterEvent.HARD, dates(7, 9), 7, listOf(
            AfterLine(AfterNum.REST, listOf(4.6, 2.1, 0.5), listOf(7, 7, 7), 1.3),
            AfterLine(AfterNum.HRV, listOf(-8.0, -3.6, -0.8), listOf(7, 7, 6), 3.4),
            AfterLine(AfterNum.SLEEP, listOf(14.0, 5.0, -2.0), listOf(7, 6, 6), 21.0),
        )),
        AfterSet(AfterEvent.SHORT, dates(6, 11), 6, listOf(
            AfterLine(AfterNum.REST, listOf(3.2, 1.6, 0.9), listOf(6, 6, 6), 1.3),
            AfterLine(AfterNum.HRV, listOf(-5.5, -2.0, 0.6), listOf(6, 6, 6), 3.4),
            AfterLine(AfterNum.SLEEP, listOf(null, 41.0, 12.0), listOf(0, 6, 5), 21.0),
        )),
        AfterSet(AfterEvent.DRINK, dates(3, 13), 3, AfterNum.entries.map { AfterLine(it, listOf(1.0, 0.0, 0.0), listOf(3, 3, 3), 1.0) }),
        AfterSet(AfterEvent.TRAVEL, emptyList(), 0, AfterNum.entries.map { AfterLine(it, listOf(null, null, null), listOf(0, 0, 0), null) }),
    )

    private val coffeeBins: List<Double?> = listOf(0.2, -0.1, 0.3, 0.0, 0.4, 0.6, 1.8, 3.4, 4.9, 5.8, 6.2, 6.0, 5.5, 5.1, 4.4, 3.8, 3.1, 2.6, 2.3, 2.1, 1.6, 1.2, 0.9, 0.7, 0.4, null, 0.3, 0.2, 0.1, 0.0)
    private val mealBins: List<Double?> = List(30) { i -> if (i < 6) 0.1 * (i % 3) else 0.4 + 0.9 * kotlin.math.sin(i / 4.0) }

    val curves: List<Response> = listOf(
        Response("coffee", "Coffee", 14, 12, 2, 30, coffeeBins, 0.002, 6.2, 70),
        Response("meal", "A meal", 11, 10, 1, 30, mealBins, 0.31, 1.3, null),
        Response("alcohol", "Alcohol", 5, 4, 1, 30, List(30) { null }, null, null, null),
        Response("own:Cold shower", "Cold shower", 2, 2, 0, 30, List(30) { null }, null, null, null),
    )

    private val nowMs = Sample.now.toEpochMilli()
    private const val DAY = 86_400_000L

    /** 23 decisions over 60 days, 22 rated: 14 rested (10 good), 8 with 2 h+ of debt (3 good); the newest waits for its tap. */
    val decisions: List<Decision> = buildList {
        for (i in 0 until 14) add(Decision(nowMs - (60 - i * 2) * DAY, 72 + i % 4, 70, 440 + i * 3, 20 + i, if (i % 5 == 0) "below" else "in", i % 7 != 3 && i % 7 != 6))
        for (i in 0 until 8) add(Decision(nowMs - (31 - i * 3) * DAY, 88 + i, 71, 330 + i * 4, 135 + i * 5, if (i % 2 == 0) "below" else "in", i % 3 == 0))
        add(Decision(nowMs - 2 * 3_600_000L, 86, 74, 395, 70, "in"))
    }

    val ills: List<LocalDate> = listOf(today.minusDays(90), today.minusDays(55), today.minusDays(20))

    /** 130 made-up days with small day-to-day changes; the 3 days before each sick date run higher resting and lower HRV. */
    private val illYear: List<DayRec> = (129 downTo 0).map { b ->
        val d = today.minusDays(b.toLong())
        val k = ills.firstOrNull { s -> d.isBefore(s) && !d.isBefore(s.minusDays(3)) }?.let { s -> java.time.temporal.ChronoUnit.DAYS.between(d, s).toInt() }
        val lift = when (k) { 1 -> 1.0; 2 -> 0.8; 3 -> 0.5; else -> 0.0 }
        DayRec(
            d, steps = 7000 + (b % 7) * 300,
            rest = 56.0 + (b % 3 - 1) + 5 * lift, hrv = 47.0 + (b % 5 - 2) - 9 * lift,
            skin = if (b % 4 == 0) null else 0.05 * (b % 3 - 1) + 0.5 * lift, breath = 14.2 + 0.1 * (b % 3 - 1) + 0.9 * lift,
        )
    }

    fun after(st: UiState = CS.ui, u: AfterUi = full): UiState = st.copy(out = st.out.copy(after = u))
    /** The two Cold shower taps the curves screen counts, in the quick log. */
    fun withOwnTaps(st: UiState): UiState = st.copy(phone = st.phone.copy(habits = st.phone.habits +
        listOf(3L, 1L).map { d -> nowMs - d * 86_400_000L to OwnButtons.PREFIX + "Cold shower" }))
    fun withYear(st: UiState): UiState = st.copy(ins = (st.ins ?: CS.ui.ins!!).copy(year = illYear))

    val full = AfterUi(true, listOf("Cold shower", "Stretch"), decisions, ills, sets, curves)
    val empty = AfterUi(true, sets = AfterEvent.entries.map { k -> AfterSet(k, emptyList(), if (k == AfterEvent.SHORT) 3 else 0, AfterNum.entries.map { AfterLine(it, listOf(null, null, null), listOf(0, 0, 0), null) }) },
        curves = curves.map { it.copy(used = minOf(it.used, 3)) }.take(3))
    val fewRated = AfterUi(true, decisions = decisions.take(9), sets = sets, curves = curves)

    val readiness: UiState get() = withYear(after(CS.hist("readiness", inputsAt = Sample34.today)))
    val readinessNone: UiState get() = after(CS.hist("readiness", inputsAt = Sample34.today), empty)
}

/** A section alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.afterAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearAftermathShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // N8
    @Test fun afterEffectsCard() = paparazzi.afterAlone(AfterSamples.after(), "Trends") { AfterEffectsCard(it) }
    @Test fun afterEffectsCardTooFew() = paparazzi.afterAlone(AfterSamples.after(u = AfterSamples.empty), "Trends") { AfterEffectsCard(it) }
    @Test fun afterEffectsScreen() = paparazzi.both(AfterSamples.after(), tab = 4, stack = listOf(X47.ROUTE + "after"))
    @Test fun readinessWithAfterEffectsAndSickDates() = paparazzi.both(AfterSamples.readiness, tab = 1, stack = listOf("readiness"))
    @Test fun readinessNothingYet() = paparazzi.both(AfterSamples.readinessNone, tab = 1, stack = listOf("readiness"))

    // N9 and own buttons
    @Test fun yourHeartInYourDay() = paparazzi.both(AfterSamples.after(), tab = 1, stack = listOf("context"))
    @Test fun curvesScreen() = paparazzi.both(AfterSamples.after(), tab = 1, stack = listOf("context", X47.ROUTE + "after/curves"))
    @Test fun ownButtonsScreen() = paparazzi.both(AfterSamples.withOwnTaps(AfterSamples.after()), tab = 0, stack = listOf(X47.ROUTE + "after/buttons"))
    @Test fun ownButtonsOnQuickLog() = paparazzi.afterAlone(AfterSamples.after(), "Quick log") { Panel { OwnLogChips(it) } }
    @Test fun ownButtonsNoneYet() = paparazzi.afterAlone(AfterSamples.after(u = AfterSamples.empty), "Quick log") { Panel { OwnLogChips(it) } }

    // N10
    @Test fun decisionsScreen() = paparazzi.both(AfterSamples.after(), tab = 1, stack = listOf("context", X47.ROUTE + "after/decisions"))
    @Test fun decisionsTooFew() = paparazzi.afterAlone(AfterSamples.after(u = AfterSamples.fewRated), "Your heart in your day") { DecisionLogSection(it) }

    // O13
    @Test fun illScreen() = paparazzi.both(AfterSamples.withYear(AfterSamples.after()), tab = 1, stack = listOf("readiness", X47.ROUTE + "after/ill"))
    @Test fun illNoneYet() = paparazzi.afterAlone(AfterSamples.after(u = AfterSamples.empty), "Readiness") { IllnessLookBackSection(it) }
}
