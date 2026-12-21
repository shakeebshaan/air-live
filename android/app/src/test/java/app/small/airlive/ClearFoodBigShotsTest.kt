package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.8 fork F at 200 % text: the Eating and fasting sections, the Quick log chips and the medicines screen. */
class ClearFoodBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun eatingBigText() = paparazzi.foodAlone(FoodSamples.food(), "Eating and fasting", only = false) { FoodEatingSections(it) }
    @Test fun quickLogBigText() = paparazzi.foodAlone(FoodSamples.food(), "Quick log", only = false) { Panel { FoodLogChips(it) } }
    @Test fun medsBigText() = paparazzi.both(FoodSamples.food(), tab = 0, stack = listOf(X48.ROUTE + "food/meds"))
}
