package app.small.airlive

import androidx.compose.runtime.Composable

/*
 * Air Live 4.9 "Sleep 2": the hub glue for its three parts on the outside hub ([Out]):
 * - [CyclesPart] (Cycles.kt, ClearCycles.kt): the night read closely: P3 sleep cycles, P4 wake-ups and your usual wake-up
 *   minute, P6 wind-down slope, P10 night oxygen spread, P13 fast-heart minutes while asleep, P14 waking heart response.
 * - [HabitsPart] (Habits.kt, ClearHabits.kt): sleep habits: P5 what a late night steals, P7 your real sleep need, P9 jet-lag
 *   plan before a trip, P11 sleep by place, T11 screen in the dark, T15 your first hour.
 * - [BedsidePart] (Bedside.kt, ClearBedside.kt): at the bedside: P15 wind-down exercises, P16 wake missions, P18 wake proof
 *   from the wrist (the last two on the 4.3 H15 wake window's alarm).
 * Their screens are routed as "x49:<id>" (ids starting "cycles", "habits" or "bedside"). Each part registers its own cards,
 * sheets and numbers for the 4.6 trust layer here ([cards], [noSum], [features], [nums]) so Explain.kt stays one list.
 * Every heart value is the band's; stages are the band's estimate, and every number worked out from them says how.
 */
object X49 {
    /** The route prefix of every 4.9 screen. */
    const val ROUTE = "x49:"

    /** 4.6 W10: every 4.9 SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = CyclesText.CARDS + HabitsText.CARDS + BedsideText.CARDS

    /** 4.6 W11: the 4.9 cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = CyclesText.NO_SUM + HabitsText.NO_SUM + BedsideText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = CyclesText.FEATURES + HabitsText.FEATURES + BedsideText.FEATURES

    /** 4.6 W12: the numbers the 4.9 screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = CyclesText.NUMS + HabitsText.NUMS + BedsideText.NUMS
}

/**
 * 4.9: one band sleep session as Health Connect holds it: start and end (epoch ms) and its stage runs in order ([StageRun]:
 * 0 awake, 1 REM, 2 light, 3 deep). Empty [runs] = the band shared the night without stages.
 */
data class NightRuns(val startMs: Long, val endMs: Long, val runs: List<StageRun>)

/** A 4.9 screen by its id (after "x49:"). */
@Composable
fun X49Route(id: String, s: UiState) {
    when {
        id.startsWith("cycles") -> CyclesScreen(id, s)
        id.startsWith("habits") -> HabitsScreen(id, s)
        id.startsWith("bedside") -> BedsideScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
