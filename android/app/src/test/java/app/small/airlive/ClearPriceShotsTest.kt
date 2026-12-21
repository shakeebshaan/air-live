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
 * 4.8 fork M renders: R8 price list and R11 close today's gap (Calories burned, the Today card), U6 goals (Steps, Settings,
 * their screen), T6 weather with an indoor plan, T7 screen time (Steps, Your heart in your day, its screen), T8 steps with
 * the screen on, U7 weekly guideline check (Your week, its screen), and the not-yet states. Made-up values only.
 */
private val zone: ZoneId = ZoneId.systemDefault()
private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

internal object PriceSamples {
    private val start = today.atStartOfDay(zone).toInstant().toEpochMilli()

    val prices = listOf(
        Price(PriceKind.WALK10, 48.0, 23), Price(PriceKind.KM, 61.0, 18), Price(PriceKind.CIRCUIT, 34.0, 12), Price(PriceKind.FLIGHT, null, 0),
    )

    /** A day's burn shaped like a day: low at night, more in the day. */
    private fun shape(h: Int): Double = when (h) { in 0..6 -> 62.0; in 7..8 -> 95.0; in 9..17 -> 118.0 + (h % 3) * 6; in 18..21 -> 104.0; else -> 70.0 }
    val burns: List<PriceDayBurn> = (14 downTo 1).map { k -> PriceDayBurn(today.minusDays(k.toLong()), List(24) { h -> shape(h) * (1 + (k % 4) * 0.02) }, 1440, 1440) } +
        PriceDayBurn(today, List(24) { h -> if (h < 19) shape(h) * 1.145 else if (h == 19) shape(h) * 0.295 else 0.0 }, 1155, 1155)

    val wx = listOf(
        PriceWxRow(PriceWxKind.RAIN, 9, 6200, -2300), PriceWxRow(PriceWxKind.HOT, 3, null, null), PriceWxRow(PriceWxKind.AIR, 6, 7400, -1100), PriceWxRow(PriceWxKind.FINE, 31, 8500, null),
    )

    val screen: List<PriceScreenDay> = (21 downTo 1).map { k ->
        val d = today.minusDays(k.toLong())
        PriceScreenDay(d, 140 + (k * 37) % 160, 11_800 - ((k * 37) % 160) * 32 + (k % 3) * 150, 38 + (k * 11) % 70, 390 + (k * 13) % 80)
    }
    val idle: List<PriceIdleHour> = listOf(1 to 21, 1 to 22, 2 to 21, 3 to 14, 3 to 21, 4 to 22, 5 to 21, 6 to 9, 6 to 22).map { (k, h) -> PriceIdleHour(today.minusDays(k.toLong()), h, 12 + h % 7) }
    val look: List<PriceLookDay> = (6 downTo 0).map { k ->
        PriceLookDay(today.minusDays(k.toLong()), 420 + k * 95, 4 + k, 180, 8200 + k * 300, if (k == 0) 9 else 0, 40 + k * 3)
    }

    private val mon = PriceGoals.monday(today)
    val goals = listOf(
        PriceGoalWeek(mon.minusWeeks(2), 10_000, 22, "First goal: 10,000 steps until 10 of the last 14 days have band data (6 so far)", "First goal: 22 minutes until 10 of the last 14 days have band data (6 so far)"),
        PriceGoalWeek(mon.minusWeeks(1), 9_000, 24, "Down 10 %, the most it moves in a week: your last 14 days' middle was 7,800", "Up 9 %: your last 14 days' middle was 23"),
        PriceGoalWeek(mon, 8_700, 26, "Down 3 %: your last 14 days' middle was 8,300", "Up 8 %: your last 14 days' middle was 25"),
    )

    /** 63 made-up days: active minutes, sitting, steps; Wednesdays and Saturdays are strength days. */
    val stats: List<PriceDayStat> = (62 downTo 0).map { k ->
        val d = today.minusDays(k.toLong())
        PriceDayStat(d, 7000 + (k * 53) % 4000, 14 + (k * 7) % 28, 880, if (k == 0) null else 35 + (k * 17) % 50)
    }
    val strength: Set<LocalDate> = stats.map { it.date }.filter { it.dayOfWeek.value == 3 || (it.dayOfWeek.value == 6 && it.dayOfMonth % 2 == 0) }.toSet()

    val full = PriceUi(
        ready = true, prices = prices, stretches = 57, floors = false, burns = burns, wx = wx, wxDays = 49,
        screen = screen, link = PriceScreenSteps.link(screen, emptySet()), idle = idle, look = look, lockSeen = true,
        goals = goals, stats = stats, strength = strength, zones = true,
    )
    val empty = PriceUi(ready = true, prices = PriceKind.entries.map { Price(it, null, 2) }, stretches = 6, burns = burns.take(3))

    private val rainDay = WxDay(start, 0.0, 0.0, (0..23).map { h -> WxHour(start + h * 3_600_000L, h, 14.0, 13.0, 80.0, 0.0, if (h >= 21) 70.0 else 10.0) }, null, null)

    fun price(st: UiState = CS.ui, u: PriceUi = full, gap: Int? = 500, eaten: Double? = 2300.0, rain: Boolean = true): UiState {
        val prefs = st.out.prefs + listOfNotNull(gap?.let { PriceKeys.R11_GAP to it.toString() }, PriceKeys.R11_NUDGE to "1")
        val ins = (st.burn.ins ?: BurnIns()).copy(food = FoodBalance(Gap(today, 2140.0, eaten, true), (6 downTo 1).map { k -> Gap(today.minusDays(k.toLong()), 2450.0 + k * 40, 2050.0 + (k % 3) * 120, true) } + Gap(today, 2140.0, eaten, true), null, 0, null))
        val out = st.copy(
            burn = st.burn.copy(ins = ins),
            out = st.out.copy(prefs = prefs, price = u, plans = if (rain) st.out.plans.copy(wx = rainDay) else st.out.plans),
        )
        // The steps forecast is worked out with the goal of the day (Engine: goal = stepGoal(s)), so the sample's follows it.
        return out.copy(ins = out.ins?.let { i -> i.copy(forecast = i.forecast?.copy(goal = stepGoal(out))) })
    }

    fun pinned(st: UiState): UiState = st.copy(out = st.out.copy(prefs = st.out.prefs + (PriceKeys.U6_PIN_STEPS to "12000")))

    fun noUsage(st: UiState): UiState = st.copy(out = st.out.copy(price = st.out.price.copy(idle = null, look = null)))
}

/** A section alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.priceAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearPriceShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // R8 + R11
    @Test fun caloriesSections() = paparazzi.priceAlone(PriceSamples.price(), "Calories burned") { PriceCaloriesSections(it) }
    @Test fun caloriesSectionsNotYet() = paparazzi.priceAlone(PriceSamples.price(u = PriceSamples.empty, gap = null, eaten = null), "Calories burned") { PriceCaloriesSections(it) }
    @Test fun caloriesScreen() = paparazzi.both(PriceSamples.price(), tab = 2, stack = listOf("calories"))
    @Test fun closeGapTodayCard() = paparazzi.priceAlone(PriceSamples.price(), "Today") { CloseGapTodayCard(it) }

    // U6, T6, T7, T8
    @Test fun stepsSections() = paparazzi.priceAlone(PriceSamples.price(), "Steps") { PriceStepsSections(it) }
    @Test fun stepsSectionsNoUsageNoWeather() = paparazzi.priceAlone(PriceSamples.noUsage(PriceSamples.price(u = PriceSamples.full.copy(wx = null), rain = false)), "Steps") { PriceStepsSections(it) }
    @Test fun stepsScreen() = paparazzi.both(PriceSamples.price(), tab = 2, stack = listOf("steps"))
    @Test fun screenTimeScreen() = paparazzi.both(PriceSamples.price(), tab = 2, stack = listOf("steps", X48.ROUTE + "price/screen"))
    @Test fun lookSection() = paparazzi.priceAlone(PriceSamples.price(), "Steps") { LookSection(it) }
    @Test fun lookSectionNoLockScreen() = paparazzi.priceAlone(PriceSamples.price(u = PriceSamples.full.copy(lockSeen = false)), "Steps", only = false) { LookSection(it) }
    @Test fun screenStepsOnYourHeartInYourDay() = paparazzi.priceAlone(PriceSamples.price(), "Your heart in your day") { ScreenStepsSection(it) }
    @Test fun goalsScreen() = paparazzi.both(PriceSamples.pinned(PriceSamples.price()), tab = 2, stack = listOf("steps", X48.ROUTE + "price/goals"))
    @Test fun settingsBodyGoals() = paparazzi.both(PriceSamples.price(), tab = 0, stack = listOf("settings", "settings-body"))

    // U7
    @Test fun guidelineWeekSection() = paparazzi.priceAlone(PriceSamples.price(), "Your week") { GuidelineWeekSection(it) }
    @Test fun guidelineWeeksScreen() = paparazzi.both(PriceSamples.price(), tab = 4, stack = listOf(X48.ROUTE + "price/week"))
}
