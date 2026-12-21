package app.small.airlive

import androidx.compose.runtime.Composable

/*
 * Air Live 4.14 "Privacy, export and other apps": the hub glue for its eight parts on the outside hub ([Out]):
 * - [SafePart] (Safe.kt, ClearSafe.kt): Z1 the stored history encrypted with a key in the phone's secure hardware, W4 one
 *   password-protected backup file you keep yourself, read back in without doubling a day.
 * - [LedgerPart] (NetLedger.kt, ClearLedger.kt): Z4 every network request the app made, with exactly what was sent; Z3 the
 *   zero-network build (build type "offline": no INTERNET permission, BuildConfig.NET = false); Z5 verify your download.
 * - [PushPart] (Push.kt, ClearPush.kt): Z11 daily totals sent, signed, to a server you run (off by default, payload preview).
 * - [FormatsPart] (Formats.kt, ClearFormats.kt): Z6 export in FHIR, Open mHealth and CSV; Z7 the masked digest file; Z8
 *   never-send switches and approving each AI request (in the 4.1b files).
 * - [DoorsPart] (Doors.kt, ClearDoors.kt): Z9 a read-only door other apps you allow can read through, Z10 start and stop a
 *   session from an automation app, Z12 the buzz inbox (behind the band buzz L2 and its rules).
 * - [ChargePart] (Charge.kt, ClearCharge.kt): W3 the best time to charge the band, with one reminder.
 * - [LockPart] (Lock.kt, ClearLock.kt): Z2 app lock, hidden recent-apps preview, no screenshots of health pages.
 * - [DemoPart] (Demo.kt, ClearDemo.kt): W5 demo mode, a made-up year through the same code under a Sample banner.
 * Their screens are routed as "x414:<id>". Each part registers its own cards, sheets and numbers for the 4.6 trust layer here
 * so Explain.kt stays one list.
 */
object X414 {
    /** The route prefix of every 4.14 screen. */
    const val ROUTE = "x414:"

    /** 4.6 W10: every 4.14 SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = SafeText.CARDS + LedgerText.CARDS + PushText.CARDS + FormatsText.CARDS + DoorsText.CARDS + ChargeText.CARDS + LockText.CARDS + DemoText.CARDS

    /** 4.6 W11: the 4.14 cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = SafeText.NO_SUM + LedgerText.NO_SUM + PushText.NO_SUM + FormatsText.NO_SUM + DoorsText.NO_SUM + ChargeText.NO_SUM + LockText.NO_SUM + DemoText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = SafeText.FEATURES + LedgerText.FEATURES + PushText.FEATURES + FormatsText.FEATURES + DoorsText.FEATURES + ChargeText.FEATURES + LockText.FEATURES + DemoText.FEATURES

    /** 4.6 W12: the numbers the 4.14 screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = SafeText.NUMS + LedgerText.NUMS + PushText.NUMS + FormatsText.NUMS + DoorsText.NUMS + ChargeText.NUMS + LockText.NUMS + DemoText.NUMS
}

/** A 4.14 screen by its id (after "x414:"). */
@Composable
fun X414Route(id: String, s: UiState) {
    when {
        id.startsWith("safe") || id.startsWith("backup") -> SafeScreen(id, s)
        id.startsWith("ledger") || id.startsWith("verify") -> LedgerScreen(id, s)
        id.startsWith("push") -> PushScreen(id, s)
        id.startsWith("formats") || id.startsWith("digest") -> FormatsScreen(id, s)
        id.startsWith("doors") -> DoorsScreen(id, s)
        id.startsWith("charge") -> ChargeScreen(id, s)
        id.startsWith("lock") -> LockScreen(id, s)
        id.startsWith("demo") -> DemoScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
