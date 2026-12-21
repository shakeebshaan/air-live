package app.small.airlive

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector

/*
 * Air Live 4.12 "Strength and the training plan": the hub glue for its four parts on the outside hub ([Out]):
 * - [StrengthPart] (Strength.kt, ClearStrength.kt): the circuit as strength work: Q1 rep speed fade, Q2 push, pull and legs
 *   balance, Q3 the monthly strength benchmarks, Q5 circuit time (work against rest, reps a minute), Q8 your best hour to train.
 * - [TrainingPart] (Training.kt, ClearTraining.kt): the training plan: Q4 effort rating after a session, S1 the 80/20 check,
 *   S2 sameness of the week, S3 fresh for a date (fitness, fatigue and form), S9 sweat rate test, S11 the week sketch that
 *   bends to recovery.
 * - [MeasurePart] (Measure.kt, MeasureAndroid.kt, ClearMeasure.kt): tests with the phone as the instrument: Q6 range-of-motion angles, Q7 stair
 *   power, S7 the walk-to-run plan led by your heart.
 * - [OutingPart] (Outing.kt, ClearOuting.kt): a recorded route: S8 pacing score, S12 auto-pause, S13 photo pins.
 * Their screens are routed as "x412:<id>" (ids starting "strength", "training", "measure" or "outing"); their tests run
 * through [Lab] as "test:<id>" (Heart tests > Strength and movement). Each part registers its own cards, sheets and numbers
 * for the 4.6 trust layer here ([cards], [noSum], [features], [nums]) so Explain.kt stays one list.
 */
object X412 {
    /** The route prefix of every 4.12 screen. */
    const val ROUTE = "x412:"

    /** 4.6 W10: every 4.12 SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = StrengthText.CARDS + TrainingText.CARDS + MeasureText.CARDS + OutingText.CARDS

    /** 4.6 W11: the 4.12 cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = StrengthText.NO_SUM + TrainingText.NO_SUM + MeasureText.NO_SUM + OutingText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = StrengthText.FEATURES + TrainingText.FEATURES + MeasureText.FEATURES + OutingText.FEATURES

    /** 4.6 W12: the numbers the 4.12 screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = StrengthText.NUMS + TrainingText.NUMS + MeasureText.NUMS + OutingText.NUMS
}

/** A 4.12 screen by its id (after "x412:"). */
@Composable
fun X412Route(id: String, s: UiState) {
    when {
        id.startsWith("strength") -> StrengthScreen(id, s)
        id.startsWith("training") -> TrainingScreen(id, s)
        id.startsWith("measure") -> MeasureScreen(id, s)
        id.startsWith("outing") -> OutingScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

/** The Heart tests list's icon of a 4.12 test (null = not a 4.12 test). */
fun x412Icon(id: String): ImageVector? = strengthIcon(id) ?: measureIcon(id)
