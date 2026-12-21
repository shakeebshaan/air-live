package app.small.airlive

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector

/*
 * Air Live 4.11 "Heart checks": the hub glue for its four parts on the outside hub ([Out]):
 * - [ChecksPart] (Checks.kt, ClearChecks.kt): the short checks: O1 morning 3-minute check, O6 one-minute downshift, O8 slow
 *   breath-out test, O9 breaths a minute with the phone on your chest, U8 the monthly check-up day.
 * - [EffortPart] (Effort.kt, ClearEffort.kt): effort and sessions: O10 threshold test (and zones from it), O17 stand-up
 *   response through the day, S10 best-effort heart curve, Y7 add a session afterwards (and correct a night's times).
 * - [RecordsPart] (Records.kt, ClearRecords.kt): what you log for a doctor: O11 blood pressure log, O16 blood-test log,
 *   O12 the doctor sheet (one PDF page made on the phone; only you send it).
 * - [StrapPart] (Strap.kt, ClearStrap.kt): I3 an external heart strap or arm band speaking the standard Bluetooth Heart
 *   Rate service (true beat-to-beat gaps), and O7 your best breathing pace, which needs unsmoothed beats.
 * Their screens are routed as "x411:<id>" (ids starting "checks", "effort", "records" or "strap"); their tests run through
 * [Lab] as "test:<id>" (Heart tests > Checks). Each part registers its own cards, sheets and numbers for the 4.6 trust layer
 * here ([cards], [noSum], [features], [nums]) so Explain.kt stays one list.
 */
object X411 {
    /** The route prefix of every 4.11 screen. */
    const val ROUTE = "x411:"

    /** 4.6 W10: every 4.11 SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = ChecksText.CARDS + EffortText.CARDS + RecordsText.CARDS + StrapText.CARDS

    /** 4.6 W11: the 4.11 cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = ChecksText.NO_SUM + EffortText.NO_SUM + RecordsText.NO_SUM + StrapText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = ChecksText.FEATURES + EffortText.FEATURES + RecordsText.FEATURES + StrapText.FEATURES

    /** 4.6 W12: the numbers the 4.11 screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = ChecksText.NUMS + EffortText.NUMS + RecordsText.NUMS + StrapText.NUMS
}

/** A 4.11 screen by its id (after "x411:"). */
@Composable
fun X411Route(id: String, s: UiState) {
    when {
        id.startsWith("checks") -> ChecksScreen(id, s)
        id.startsWith("effort") -> EffortScreen(id, s)
        id.startsWith("records") -> RecordsScreen(id, s)
        id.startsWith("strap") -> StrapScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

/** The Heart tests list's icon of a 4.11 test (null = not a 4.11 test). */
fun x411Icon(id: String): ImageVector? = checksIcon(id) ?: effortIcon(id) ?: strapIcon(id)
