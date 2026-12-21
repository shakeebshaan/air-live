package app.small.airlive

import java.time.LocalDate

/*
 * 6.0 critic round 5 (C-102, C-97 / C-56): a number's history page reads the same values the rest of the app shows.
 * - Weight: the weigh-ins you typed (weights.csv) join Health Connect's (Burn.weight's list: a typed one wins on its day);
 *   the band never weighs, so a typed-only history is a history, never "no weight from your band yet".
 * - Steps: each day's merged count (the phone's total where it is higher than the band's, RlWeekVs.merged), so the history
 *   header, its chart and MOVE count the same steps, and a phone-only day is a bar, not a hole.
 * One function for HistCtl's read and the shot sample.
 */
internal object HistOverlay {
    /** The day values that replace the kept day lines' for [key], or empty when nothing overrides them. */
    fun of(key: String, s: UiState): Map<LocalDate, Double> = when (key) {
        "weight" -> s.burn.ins?.weight?.weighs.orEmpty().associate { it.date to it.kg }
        "steps" -> s.phoneDays.values.mapNotNull { d -> d.total?.takeIf { it > 0 }?.let { d.date to it.toDouble() } }.toMap()
        else -> emptyMap()
    }

    /** The source words when [of] put anything in: "From your band and this phone" (steps), "Your weigh-ins" (weight). */
    fun words(key: String, s: UiState): String? = when {
        key == "steps" && of(key, s).isNotEmpty() -> "From your band and this phone"
        key == "weight" && s.burn.ins?.weight?.weighs.orEmpty().any { it.typed } -> "Your weigh-ins, typed here and from Google Health"
        else -> null
    }

    /** Whether [key]'s override wins outright (weight: the typed list is the list) or only when higher (steps: the merge). */
    private fun wins(key: String): Boolean = key == "weight"

    /** [key]'s series from [days] and [scores] with [over] put in (see [of]); null when there is no value at all. */
    fun series(def: SeriesDef, days: List<DayRec>, scores: Map<LocalDate, Map<String, Double>>, today: LocalDate, over: Map<LocalDate, Double>): SeriesData? {
        if (over.isEmpty() || def.ofDay == null) return SeriesData.of(def, days, scores, today)
        val pts = HashMap<LocalDate, Double>()
        for (d in days) def.ofDay.invoke(d)?.let { pts[d.date] = it }
        for ((d, v) in over) {
            if (d.isAfter(today)) continue
            val old = pts[d]
            pts[d] = if (wins(def.key) || old == null) v else maxOf(old, v)
        }
        if (pts.isEmpty()) return null
        val first = pts.keys.min()
        val n = java.time.temporal.ChronoUnit.DAYS.between(first, today).toInt() + 1
        if (n <= 0) return null
        val vals = DoubleArray(n) { Double.NaN }
        for ((d, v) in pts) { val i = java.time.temporal.ChronoUnit.DAYS.between(first, d).toInt(); if (i in 0 until n) vals[i] = v }
        return SeriesData(def, first, vals)
    }
}
