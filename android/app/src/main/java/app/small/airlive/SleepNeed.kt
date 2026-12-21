package app.small.airlive

/*
 * Air Live 6.0 row 3 (C-60): the sleep need is 8 h by default until you set yours. Every screen that measures a night
 * against it says which one it is, and both places that set it allow the same range. Pure; R60_3Test.
 */
internal object SleepNeed {
    /** One range for Settings and the Sleep debt screen: 5 to 11 h, in 15-minute steps. */
    const val MIN = 300
    const val MAX = 660
    const val STEP = 15

    fun clamp(min: Int): Int = min.coerceIn(MIN, MAX)

    /** "your need of 7h 30m" once set; "the 8h default (set yours)" until then. */
    fun words(s: UiState): String =
        if (s.sleepNeedSet) "your need of ${Fmt.dur(s.sleepNeed)}" else "the ${Fmt.dur(s.sleepNeed)} default (set yours)"

    /** The label over the need or the gap: "Your need" / "Gap to your need", or "Default need" / "Gap to 8h default". */
    fun label(s: UiState, met: Boolean): String = when {
        s.sleepNeedSet -> if (met) "Your need" else "Gap to your need"
        met -> "Default need"
        else -> "Gap to ${Fmt.dur(s.sleepNeed)} default"
    }

    /** Round 4 P-68: "of your 7h 30m need" / "of the 8h default need": the default named as one until the user sets their own. */
    fun ofNeed(s: UiState): String = if (s.sleepNeedSet) "of your ${durHm(s.sleepNeed)} need" else "of the ${durHm(s.sleepNeed)} default need"

    /** The 7-night chart's target line: "Your need, 7h 30m a night" or "Default need, 8h a night: set yours in Settings". */
    fun target(s: UiState, dur: String): String =
        if (s.sleepNeedSet) "Your need, $dur a night" else "Default need, $dur a night: set yours in Settings"
}
