package app.small.airlive

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector

/*
 * Air Live 4.14b "Games, catching up and the dashboard": the hub glue for its parts.
 * - Session games (Arcade.kt, ClearArcade.kt), heart tests run through [Lab] as "test:<id>" and listed in Heart tests >
 *   Games next to K1, K2, K4, K6: X3 heart ladder, X4 beat tap, X5 shadow-boxing rounds, X6 plank and wall-sit holds,
 *   X7 skipping counter.
 * - [DayGamesPart] (DayGames.kt, ClearDayGames.kt): the games that run through the day and the Games place (a Games card on
 *   Today, Settings > Games): X1 carb-burn raids, X2 fasted zone quest, X9 move bingo, X10 daily boss.
 * - [CatchPart] (Catch.kt, ClearCatch.kt, Usual8.kt): catching up with your usual: X11 race your average day, X12 pace lines
 *   against your usual, X13 catch-up plan, X14 catch-up nudge, X15 week catch-up, X16 on-par streaks.
 * - [PatternsPart] (Patterns.kt, ClearPatterns.kt) and [CapturePart] (Capture.kt, ClearCapture.kt): X17 pattern cards, X18
 *   weekday by hour map, X19 best-day recipe, X20 slump finder, X21 seasons; X8 zone capture map.
 * - [DashPart] (Dash.kt, ClearDash.kt): X22 the everything dashboard, X23 dashboard replay.
 * Their screens are routed as "x414b:<id>". Each part registers its own cards, sheets and numbers for the 4.6 trust layer
 * here so Explain.kt stays one list.
 */
object X414b {
    /** The route prefix of every 4.14b screen. */
    const val ROUTE = "x414b:"

    /** 4.6 W10: every 4.14b SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = ArcadeText.CARDS + DayGamesText.CARDS + CatchText.CARDS + PatternsText.CARDS + CaptureText.CARDS + DashText.CARDS

    /** 4.6 W11: the 4.14b cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = ArcadeText.NO_SUM + DayGamesText.NO_SUM + CatchText.NO_SUM + PatternsText.NO_SUM + CaptureText.NO_SUM + DashText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = ArcadeText.FEATURES + DayGamesText.FEATURES + CatchText.FEATURES + PatternsText.FEATURES + CaptureText.FEATURES + DashText.FEATURES

    /** 4.6 W12: the numbers the 4.14b screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = ArcadeText.NUMS + DayGamesText.NUMS + CatchText.NUMS + PatternsText.NUMS + CaptureText.NUMS + DashText.NUMS
}

/** A 4.14b screen by its id (after "x414b:"). */
@Composable
fun X414bRoute(id: String, s: UiState) {
    when {
        id.startsWith("games") || id.startsWith("raid") || id.startsWith("quest") || id.startsWith("bingo") || id.startsWith("boss") -> DayGamesScreen(id, s)
        id.startsWith("catch") -> CatchScreen(id, s)
        id.startsWith("pattern") -> PatternsScreen(id, s)
        id.startsWith("capture") -> CaptureScreen(id, s)
        id.startsWith("dash") -> DashScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

/** The Heart tests list's icon of a 4.14b test (null = not a 4.14b test). */
fun x414bIcon(id: String): ImageVector? = arcadeIcon(id)
