package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 4.6 fork S renders: the source tags and tappable sums on Today's cards, a number's (i) sheet with its source, basis,
 * step-by-step sum, method and "what it is not", the sum sheet, Band and data's "What each number stands on", a history
 * screen's tags, a card hidden as too thin, and 200 % text. The made-up sample only (ClearSample.kt).
 */
internal object ExplainSamples {
    val readinessInfo = InfoText(
        what = "How ready your body is for effort today, a score out of 100 each morning.",
        how = "Each part is scored against your own last 30 days, then weighted.",
        from = "Your band's night (HRV, resting heart rate, sleep, skin temperature, breathing). Worked out by Air Live.",
        good = "Advice only, never a diagnosis.",
        key = "Readiness",
    )
    val sleepScoreInfo = InfoText(
        what = "Our own sleep score out of 100, from five parts of the night.",
        how = "Length 40, deep + REM 20, awake 15, regular bedtime 15, heart dip 10.",
        from = "Your band's night. Worked out by Air Live.",
        key = "Sleep score",
    )

    /** The sample with the score history worked out again today (W9's line). */
    val reworked: UiState = CS.ui.copy(out = CS.ui.out.copy(trust = TrustUi(true, listOf(Rework(Sample.now.atZone(java.time.ZoneId.systemDefault()).toLocalDate(), 1, Methods.ALG)))))

    /** Stressed minutes with only 1 h of band wear today: hidden as too thin (W6). */
    fun thin(): UiState {
        val ins = CS.ui.ins!!
        return CS.ui.copy(ins = ins.copy(stressScore = null, stressToday = 21, wear = listOf(WearDay(ins.today, 70, emptyList(), 600))))
    }
}

/** A piece alone on a detail frame (light then dark), with the state on LocalState as the app gives it. */
internal fun Paparazzi.explainAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

/** The sum sheet as it opens over a screen (light then dark). */
internal fun Paparazzi.sumSheet(sum: Sum, only: Boolean? = null) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark) {
                Box(Modifier.fillMaxSize().background(air.surface2)) {
                    Column(Modifier.fillMaxWidth().padding(top = 28.dp)) { SumSheetContent(sum) {} }
                }
            }
        }
    }
}

class ClearExplainShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    /** W10 + W11 on Today: every card's tag, the lines with a sum carry the calculator mark. */
    @Test fun todayTags() = paparazzi.both(CS.ui)

    @Test fun readinessSheet() = paparazzi.both(ExplainSamples.reworked, stack = listOf("readiness"), info = ExplainSamples.readinessInfo)

    @Test fun sleepScoreSheet() = paparazzi.both(CS.ui, info = ExplainSamples.sleepScoreInfo)

    @Test fun readinessSum() = paparazzi.sumSheet(Sums.card("Readiness", CS.ui, Sample.now)!!)

    @Test fun sleepDebtSum() = paparazzi.sumSheet(Sums.card("Sleep debt", CS.ui, Sample.now)!!)

    @Test fun basisSection() = paparazzi.explainAlone(CS.ui, "Band and data") { BasisSection(it) }

    @Test fun historyTags() = paparazzi.both(CS.hist("readiness", inputsAt = Sample34.today), stack = listOf("number:readiness"))

    @Test fun historyTagsBandNumber() = paparazzi.both(CS.hist("rest"), stack = listOf("number:rest"))

    /** W6: stressed minutes on 1 h of wear hide themselves and say why; a band reading beside it stays. */
    @Test fun thinCardHides() = paparazzi.explainAlone(ExplainSamples.thin(), "Today") {
        Column(verticalArrangement = Arrangement.spacedBy(Space.cardGap)) {
            SummaryCard(Icons.Rounded.SelfImprovement, "Stress", "21", "min", line = "21 stressed minutes today")
            SummaryCard(Icons.Rounded.Bolt, "Readiness", it.insight?.readiness?.score?.toString(), line = "Steady day")
        }
    }
}

class ClearExplainBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun todayTagsBigText() = paparazzi.clearShot("light", false, CS.ui)

    @Test fun readinessSheetBigText() = paparazzi.clearShot("light", false, ExplainSamples.reworked, stack = listOf("readiness"), info = ExplainSamples.readinessInfo)

    @Test fun readinessSumBigText() = paparazzi.sumSheet(Sums.card("Readiness", CS.ui, Sample.now)!!, only = false)
}
