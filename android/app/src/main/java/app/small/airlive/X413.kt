package app.small.airlive

import androidx.compose.runtime.Composable

/*
 * Air Live 4.13 "Tools for reading": the hub glue for its five parts on the outside hub ([Out]):
 * - [LanesPart] (Lanes.kt, ClearLanes.kt): V5 one day, every lane (sleep stages, heart rate, steps, activity, place, phone
 *   use, meetings and your taps on one time axis; touch a minute to read every lane at it).
 * - [ViewsPart] (Views.kt, ClearViews.kt): V8 saved chart views (two or three numbers on one time axis, named and kept), V9 your
 *   own number (a small formula over the numbers the app holds, with its own history and usual range; shared as a small file).
 * - [RanksPart] (Ranks.kt, ClearRanks.kt): V3 where today ranks on every number, V4 what moved this month, U9 next milestones,
 *   U12 four questions on Today (a second view of Today).
 * - [NotesPart] (DayNotes.kt, DayClock.kt, ClearDayNotes.kt): V7 notes on every chart (a short note on a day, dots on the charts,
 *   searchable, never in an AI request), V10 your day ends when you say.
 * - [LookPart] (Look.kt, ClearLook.kt): V11 the app in Hindi, Telugu or Urdu (words only), V12 sunlight mode.
 * Their screens are routed as "x413:<id>" (ids starting "lanes", "views", "ranks", "notes" or "look"). Each part registers
 * its own cards, sheets and numbers for the 4.6 trust layer here so Explain.kt stays one list.
 */
object X413 {
    /** The route prefix of every 4.13 screen. */
    const val ROUTE = "x413:"

    /** 4.6 W10: every 4.13 SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = LanesText.CARDS + ViewsText.CARDS + RanksText.CARDS + NotesText.CARDS + LookText.CARDS

    /** 4.6 W11: the 4.13 cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = LanesText.NO_SUM + ViewsText.NO_SUM + RanksText.NO_SUM + NotesText.NO_SUM + LookText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = LanesText.FEATURES + ViewsText.FEATURES + RanksText.FEATURES + NotesText.FEATURES + LookText.FEATURES

    /** 4.6 W12: the numbers the 4.13 screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = LanesText.NUMS + ViewsText.NUMS + RanksText.NUMS + NotesText.NUMS + LookText.NUMS
}

/** A 4.13 screen by its id (after "x413:"). */
@Composable
fun X413Route(id: String, s: UiState) {
    when {
        id.startsWith("lanes") -> LanesScreen(id, s)
        id.startsWith("views") -> ViewsScreen(id, s)
        id.startsWith("ranks") -> RanksScreen(id, s)
        id.startsWith("notes") -> NotesScreen(id, s)
        id.startsWith("look") -> AppLookScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
