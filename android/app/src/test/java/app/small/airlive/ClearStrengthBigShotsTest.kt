package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.12 fork C at 200 % text: rep speed live, the Hourly circuit sections, the best-hour screen, a benchmark counting and its check. */
class ClearStrengthBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun repSpeedLiveBigText() = paparazzi.afterAlone(QS.live, "Circuit", only = false) { RepFadeSection(it) }
    @Test fun repSpeedLastCircuitBigText() = paparazzi.afterAlone(QS.ui, "Circuit", only = true) { RepFadeSection(it) }
    @Test fun hourlyCircuitBalanceBigText() = paparazzi.afterAlone(QS.ui, "Hourly circuit", only = false) { PushPullSection(it) }
    @Test fun hourlyCircuitBenchmarksBigText() = paparazzi.afterAlone(QS.ui, "Hourly circuit", only = true) { BenchSection(it) }
    @Test fun bestHourScreenBigText() = paparazzi.clearShot("dark", true, QS.ui, 2, listOf("workouts", X412.ROUTE + "strength/besthour"))
    @Test fun benchCountingBigText() = paparazzi.clearShot("light", false, QS.benchCounting, 1, listOf("tests", "test:bench"))
    @Test fun benchCheckBigText() = paparazzi.clearShot("dark", true, QS.benchCheck, 1, listOf("tests", "test:bench"))
}
