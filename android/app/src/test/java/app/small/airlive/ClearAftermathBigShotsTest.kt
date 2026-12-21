package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.7 fork H at 200 % text: after effects on Readiness, the decision log section, the curves section, the sick dates. */
class ClearAftermathBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun afterEffectsBigText() = paparazzi.afterAlone(AfterSamples.after(), "Readiness", only = false) { AftermathSection(it) }
    @Test fun decisionsBigText() = paparazzi.afterAlone(AfterSamples.after(), "Your heart in your day", only = false) { DecisionLogSection(it) }
    @Test fun curvesBigText() = paparazzi.afterAlone(AfterSamples.after(), "Your heart in your day", only = false) { ResponseCurvesSection(it) }
    @Test fun sickDatesBigText() = paparazzi.afterAlone(AfterSamples.withYear(AfterSamples.after()), "Readiness", only = false) { IllnessLookBackSection(it) }
}
