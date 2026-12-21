package app.small.airlive

import androidx.compose.foundation.layout.Column
import org.junit.Rule
import org.junit.Test

/** 4.12 fork L at 200 % text: the 80/20 bars, the week sketch with a moved hard day, the rating chips, the event screen and the sweat result. */
class ClearTrainingBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun splitBigText() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts", only = false) { SplitSection(TS.split, TS.today, TS.today) }
    @Test fun sameBigText() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts", only = true) { SameSection(TS.sameFlat, TS.today) }
    @Test fun sketchMovedBigText() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts", only = true) { SketchSection(TS.sketchMoved, TS.today) }
    @Test fun rateSessionsBigText() = paparazzi.afterAlone(TS.rateFull, "Workouts", only = false) { RateSessionsSection(it) }
    @Test fun rateCircuitBigText() = paparazzi.afterAlone(TS.circuitOpen, "Circuit", only = true) { Column { RateCircuitRow(it) } }
    @Test fun freshScreenBigText() = paparazzi.clearShot("light", false, TS.ui(TS.full), 2, listOf("workouts", X412.ROUTE + "training/fresh"))
    @Test fun sweatResultBigText() = paparazzi.clearShot("dark", true, TS.sweatResult, 2, listOf("workouts", X412.ROUTE + "training/sweat"))
}
