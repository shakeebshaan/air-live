package app.small.airlive

import java.time.LocalDate

/*
 * Air Live 6.0 row 3 (C-57, P-33, P-34, P-45): what the app works out says so, and says it in words. Pure; R60_3Test.
 */

/** Readiness in words, with its date when it is not this morning's, and the off-day flag (C-57). */
internal object ReadyWords {
    /**
     * "Ready", "Steady", "Take it easy"; off-day signs read "Off-day signs: go easy" whatever the score. Round 6 P-94: THE
     * verdict every place shows (the HEART row, the Readiness pill and its call, the widget): the day's call when there is
     * one ([ad]: readiness and this week's effort together), else the score's own label.
     */
    fun word(r: Readiness, off: Boolean, ad: Advice? = null): String = when {
        off -> "Off-day signs: go easy"
        ad?.call == "EASY" -> "Take it easy"
        ad?.call == "PUSH" -> "Ready"
        ad != null -> "Steady"
        r.label == "READY" -> "Ready"
        r.label == "STEADY" -> "Steady"
        else -> "Take it easy"
    }

    /** Round 6 P-94: why the call says other than the score's own label ("this week's effort 66 % above your usual"), else null. */
    fun why(r: Readiness, ad: Advice?): String? =
        ad?.takeIf { word(r, false, it) != word(r, false) }?.let { reasons(it).firstOrNull() }?.let { heartWords(it) }

    /**
     * Round 7 C-158: the verdict says go easy ("Take it easy", or "Off-day signs: go easy"). MOVE eases today's goal on
     * this, the call HEART shows, never on the score's own label alone (a score of 50 to 54 reads "Steady" on HEART).
     */
    fun easy(r: Readiness, off: Boolean, ad: Advice? = null): Boolean = off || word(r, false, ad) == "Take it easy"

    /**
     * Round 7 C-158: why MOVE's goal is eased, in HEART's words: "readiness says take it easy", with the reason when the call
     * is not the score's own ("… (this week's effort 60 % above your usual)"), or "readiness says go easy (off-day signs)".
     */
    fun easeWhy(r: Readiness, off: Boolean, ad: Advice? = null): String =
        if (off) "readiness says go easy (off-day signs)" else "readiness says take it easy" + (why(r, ad)?.let { " ($it)" } ?: "")

    /** Round 6 P-94: the pill: the same word ("Go easy" for off-day signs), toned by it. */
    fun pill(r: Readiness, off: Boolean, ad: Advice? = null): Pair<Tone, String> = when (val w = word(r, off, ad)) {
        "Ready" -> Tone.GOOD to w
        "Steady" -> Tone.NEUTRAL to w
        else -> Tone.WATCH to if (off) "Go easy" else w
    }

    /**
     * Round 8 P-126: the pill of the readiness history's picked day. The day the page's call is for ([r]'s date) shows that
     * call, the same pill as the top ([pill]), so one score never gets two verdicts. Any other day is set against its usual
     * band only: "Above usual", "Normal" or "Below usual", never "Good" (that word read as advice beside "Take it easy").
     * What the old rule (toneWord, as every history) protected, and still does: the side is the shown value against the
     * shown band ([step], YourUsual.side), so a day inside the band reads Normal, and the tone says which way is better.
     */
    fun historyPill(date: LocalDate?, v: Double, lo: Double, hi: Double, step: Double, r: Readiness?, off: Boolean, ad: Advice? = null): Pair<Tone, String> {
        if (r != null && date == r.date) return pill(r, off, ad)
        return toneOf(v, lo, hi, true, step) to when (YourUsual.side(v, lo, hi, step)) {
            1 -> "Above usual"
            -1 -> "Below usual"
            else -> "Normal"
        }
    }

    /**
     * The line under the score: "Ready · worked out by Air Live", "Take it easy: this week's effort 66 % above your usual ·
     * worked out by Air Live". Round 7 P-122: never a bare "worked out" after an effort line (it read as "you worked out").
     */
    fun line(r: Readiness, off: Boolean, today: LocalDate, ad: Advice? = null): String =
        word(r, off, ad) + (why(r, ad)?.takeIf { !off }?.let { ": $it" } ?: "") + (if (r.date != today) " · from ${Fmt.weekday(r.date)}" else "") + " · $BY_US"

    /** Round 7 P-122: the source tag on a row, after an effort line too (the Show page's words). */
    const val BY_US = "worked out by Air Live"

    /** P-45: the effort call's reasons without the readiness score itself (it never explains itself with its own number). */
    fun reasons(ad: Advice): List<String> = ad.reasons.filterNot { it.startsWith("readiness ") }

    /** P-45: what each part scores at your usual, so parts "same as usual" read alike or the gap is explained. */
    const val SCALE = "At your usual, HRV and resting heart rate score 70, breathing 80 (it only loses points when faster than usual), " +
        "skin temperature 100 (it loses points only past 0.2 °C away), and sleep is the share of your need slept."
}

/** P-34: a source and what it stands on as one plain line: "From your band, 30 of 30 days", "Worked out on this phone". */
internal object TrustWords {
    fun of(src: Src): String = when (src) {
        Src.LIVE -> "From your band, live"
        Src.SYNCED -> "From your band"
        Src.PHONE -> "From this phone"
        Src.WORKED -> "Worked out on this phone"
        Src.STRAP -> "From your strap, live"
    }

    /** [of] plus the count behind it: "From your band, 30 of 30 days", "…, 12 of 30 days (thin)". */
    fun line(src: Src, have: Int?, window: Int, thin: Boolean): String =
        of(src) + (have?.let { ", " + basis(it, window, thin) } ?: "")

    /** Round 7 P-122: the count alone ("30 of 30 days", "12 of 30 days (thin)"), where a line above already names the source. */
    fun basis(have: Int, window: Int, thin: Boolean): String = "$have of $window days" + if (thin) " (thin)" else ""
}
