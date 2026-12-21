package app.small.airlive

import androidx.compose.runtime.Composable

/*
 * Air Live 4.10 "Your day in context": the hub glue for its four parts on the outside hub ([Out]):
 * - [PulsePart] (Pulse.kt, ClearPulse.kt): the heart in the day: O2 heart histogram, O3 where your heartbeats went, O4 calm
 *   minutes, O15 the reset menu, T2 meeting load, T13 last time you looked like this.
 * - [WaysPart] (Ways.kt, ClearWays.kt): places and moving: T1 office days against home days, T4 when to leave, T5 your usual
 *   walking speed, S5 what heat costs you.
 * - [GaugesPart] (Gauges.kt, ClearGauges.kt): the phone's own gauges: T9 air pressure and how you feel, T10 phone held low,
 *   T12 loud listening minutes, T14 lift or stairs.
 * - [MapPackPart] (MapPack.kt, ClearMapPack.kt): D24 the offline map pack (one region file, downloaded on a tap, drawn on
 *   the phone; no map server sees where you are afterwards).
 * Their screens are routed as "x410:<id>" (ids starting "pulse", "ways", "gauges" or "mappack"). Each part registers its
 * own cards, sheets and numbers for the 4.6 trust layer here ([cards], [noSum], [features], [nums]) so Explain.kt stays
 * one list. Every heart value is the band's; every number worked out from it says how.
 */
object X410 {
    /** The route prefix of every 4.10 screen. */
    const val ROUTE = "x410:"

    /** 4.6 W10: every 4.10 SummaryCard title and its source tag (ExplainTest checks each card has one). */
    val cards: Map<String, Src> get() = PulseText.CARDS + WaysText.CARDS + GaugesText.CARDS + MapPackText.CARDS

    /** 4.6 W11: the 4.10 cards with no arithmetic in their own line, and why. */
    val noSum: Map<String, String> get() = PulseText.NO_SUM + WaysText.NO_SUM + GaugesText.NO_SUM + MapPackText.NO_SUM

    /** 4.6 W12: (i) sheets that describe a tool or a feature rather than one number: the start of their "what", and what it is. */
    val features: Map<String, String> get() = PulseText.FEATURES + WaysText.FEATURES + GaugesText.FEATURES + MapPackText.FEATURES

    /** 4.6 W12: the numbers the 4.10 screens show, each with what it is not and its weakness. */
    val nums: List<Num> get() = PulseText.NUMS + WaysText.NUMS + GaugesText.NUMS + MapPackText.NUMS
}

/** A 4.10 screen by its id (after "x410:"). */
@Composable
fun X410Route(id: String, s: UiState) {
    when {
        id.startsWith("pulse") -> PulseScreen(id, s)
        id.startsWith("ways") -> WaysScreen(id, s)
        id.startsWith("gauges") -> GaugesScreen(id, s)
        id.startsWith("mappack") -> MapPackScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
