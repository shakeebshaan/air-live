package app.small.airlive

import androidx.compose.runtime.Composable
import java.time.Instant

/*
 * Air Live 4.8 "Fat loss and food 2": the hub glue for its three parts on the outside hub ([Out]):
 * - [ScalePart] (Scale.kt, ClearScale.kt): R1 your real daily burn, R2 plateau check, R3 waist log, R4 fat and lean split,
 *   R9 weekend leak, R10 weigh-in routine.
 * - [FoodPart] (Food.kt, ClearFood.kt): R5 protein and water, R6 meal clock, R7 craving log, R12 medicine and supplement log.
 * - [PricePart] (Price.kt, ClearPrice.kt): R8 your price list, R11 close today's gap, T6 what weather does to your steps,
 *   T7 screen against steps, T8 steps with the screen on, U6 goals that move with you, U7 weekly guideline check.
 * Their screens are routed as "x48:<id>" (ids starting "scale", "food" or "price"). Each part registers its own cards,
 * sheets and numbers for the 4.6 trust layer here ([cards], [noSum], [features], [nums]) so Explain.kt stays one list.
 * Nothing here measures fat burned: weight, tape, taps and the band's calorie figure are what the app has.
 */
object X48 {
    /** The route prefix of every 4.8 screen. */
    const val ROUTE = "x48:"

    /** 4.6 W10: every 4.8 SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = ScaleText.CARDS + FoodText.CARDS + PriceText.CARDS

    /** 4.6 W11: the 4.8 cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = ScaleText.NO_SUM + FoodText.NO_SUM + PriceText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = ScaleText.FEATURES + FoodText.FEATURES + PriceText.FEATURES

    /** 4.6 W12: the numbers the 4.8 screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = ScaleText.NUMS + FoodText.NUMS + PriceText.NUMS
}

/** 4.8: one Health Connect record from any app (a smart scale, a food or water log): its time, value and the app that wrote it. */
data class TimedVal(val t: Instant, val v: Double, val origin: String)

/**
 * 4.8: scale and food records from any app, read only (Engine.scaleFood). A list is null when its read permission is not
 * granted (all of them have been asked since 1.5; none is new). Values: weight kg, body fat %, height cm, water litres,
 * protein g and food kcal (both at the record's start; only records that carry them).
 */
data class ScaleFoodRows(
    val weights: List<TimedVal>? = null,
    val fats: List<TimedVal>? = null,
    val heights: List<TimedVal>? = null,
    val water: List<TimedVal>? = null,
    val protein: List<TimedVal>? = null,
    val foodKcal: List<TimedVal>? = null,
)

/** A 4.8 screen by its id (after "x48:"). */
@Composable
fun X48Route(id: String, s: UiState) {
    when {
        id.startsWith("scale") -> ScaleScreen(id, s)
        id.startsWith("food") -> FoodScreen(id, s)
        id.startsWith("price") -> PriceScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
