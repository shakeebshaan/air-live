package app.small.airlive

import androidx.compose.runtime.Composable

/*
 * Air Live 4.7 "Experiments": the hub glue for its three parts on the outside hub ([Out]):
 * - [ExpPart] (Experiments.kt, ClearExperiments.kt): N1 experiment builder, N2 coin-flip days, N3 kept or not checked by
 *   the sensors, N4 the next experiment offered, N5 your playbook, P8 worst night of the week, and U11's "experiments that
 *   worked" (4.5's Your year reads [expYearWins]).
 * - [ReadPart] (Reading.kt, ClearReading.kt): N6 before and after a date, N7 sweet spots, V1 find days, V2 any two numbers.
 * - [AfterPart] (Aftermath.kt, ClearAftermath.kt): N8 aftermath curves, N9 a response curve for every log button (and the
 *   log buttons you add yourself), N10 decision log with your state, O13 illness look-back.
 * Their screens are routed as "x47:<id>" (ids starting "exp", "read" or "after"). Each part registers its own cards, sheets
 * and numbers for the 4.6 trust layer here ([cards], [noSum], [features], [nums]) so Explain.kt stays one list.
 */
object X47 {
    /** The route prefix of every 4.7 screen. */
    const val ROUTE = "x47:"

    /** 4.6 W10: every 4.7 SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = ExpText.CARDS + ReadText.CARDS + AfterText.CARDS

    /** 4.6 W11: the 4.7 cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = ExpText.NO_SUM + ReadText.NO_SUM + AfterText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = ExpText.FEATURES + ReadText.FEATURES + AfterText.FEATURES

    /** 4.6 W12: the numbers the 4.7 screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = ExpText.NUMS + ReadText.NUMS + AfterText.NUMS
}

/** A 4.7 screen by its id (after "x47:"). */
@Composable
fun X47Route(id: String, s: UiState) {
    when {
        id.startsWith("exp") -> ExpScreen(id, s)
        id.startsWith("read") -> ReadScreen(id, s)
        id.startsWith("after") -> AfterScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
