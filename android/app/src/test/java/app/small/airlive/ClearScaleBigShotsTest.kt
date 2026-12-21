package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.8 fork W at 200 % text: the real burn and weekdays against weekends, and the Weight sections. */
class ClearScaleBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun caloriesBigText() = paparazzi.afterAlone(ScaleSamples.scale(), "Calories burned", only = false) { ScaleCaloriesSections(it) }
    @Test fun weightBigText() = paparazzi.afterAlone(ScaleSamples.scale(), "Weight", only = false) { ScaleWeightSections(it) }
}
