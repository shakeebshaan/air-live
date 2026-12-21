package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.8 fork M at 200 % text: the price list and today's gap, the steps sections, the guideline check, the goals in Settings. */
class ClearPriceBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun caloriesBigText() = paparazzi.priceAlone(PriceSamples.price(), "Calories burned", only = false) { PriceCaloriesSections(it) }
    @Test fun stepsBigText() = paparazzi.priceAlone(PriceSamples.price(), "Steps", only = false) { PriceStepsSections(it) }
    @Test fun guidelineBigText() = paparazzi.priceAlone(PriceSamples.price(), "Your week", only = false) { GuidelineWeekSection(it) }
    @Test fun goalsSettingsBigText() = paparazzi.priceAlone(PriceSamples.pinned(PriceSamples.price()), "Your body and goals", only = false) { MovingGoalsSettings(it) }
}
