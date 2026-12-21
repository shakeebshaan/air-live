package app.small.airlive

import java.time.LocalDate
import kotlin.math.pow

/**
 * 5.2 row 16 (critic P-16, C-48 a): THE usual of a day's number, one function for every screen that says "your usual":
 * the Heart tab and Today's resting line (Ins.bands), Trends and the Sleep nights, Today's headline, the number
 * details and the resting worked-out sheet. It is the middle half (25th to 75th percentile) of the values of the
 * [DAYS] days before the value's day, tagged days left out, [MIN] values at least. Four questions keeps its own rule (a
 * 7-day average against the 30 days before those 7, 10 values at least, Ranks.RULE_HEART) and says "7-day average".
 *
 * A value is judged as the screen writes it: the value and both ends rounded to the screen's [step] first, so 58
 * against 58.25 to 61 reads "normal for you (58–61)", never "0 below your usual (58–61)", and the gap is the distance
 * from the nearer end, as shown. Step 0 compares the raw numbers.
 */
object YourUsual {
    const val DAYS = 30
    const val MIN = 7

    /** [d] is one of the [DAYS] days before [day]. */
    fun inWindow(d: LocalDate, day: LocalDate): Boolean = d.isBefore(day) && !d.isBefore(day.minusDays(DAYS.toLong()))

    /** The usual of [day]'s number: [get] for each of the [DAYS] days before it, [skip] (tagged days) left out. */
    fun of(day: LocalDate, skip: Set<LocalDate>, get: (LocalDate) -> Double?): Norm? =
        ofValues((1..DAYS).mapNotNull { k -> day.minusDays(k.toLong()).takeIf { it !in skip }?.let(get) })

    /** The usual of values already picked from the window. */
    fun ofValues(values: List<Double>, min: Int = MIN): Norm? = Stats.norm(values, min)

    /** [v] as the screen writes it: rounded to [step] (0 = as it is). */
    fun shown(v: Double, step: Double): Double = if (step <= 0.0) v else Math.round(v / step) * step

    /** 1 above, -1 below, 0 inside: [v] against [lo] to [hi], all three as shown. */
    fun side(v: Double, lo: Double, hi: Double, step: Double): Int {
        val x = shown(v, step)
        val eps = if (step > 0.0) step * 1e-6 else 0.0
        return when {
            x > shown(hi, step) + eps -> 1
            x < shown(lo, step) - eps -> -1
            else -> 0
        }
    }

    /** How far [v] sits outside [lo] to [hi], from the nearer end, as shown; 0 inside. */
    fun gap(v: Double, lo: Double, hi: Double, step: Double): Double = when (side(v, lo, hi, step)) {
        1 -> shown(v, step) - shown(hi, step)
        -1 -> shown(lo, step) - shown(v, step)
        else -> 0.0
    }

    /** The step of a number written with [dec] decimals. */
    fun step(dec: Int): Double = 10.0.pow(-dec)

    /** The step of a number as the list rows write it and its gap (numText / slDiff): sleep in whole minutes, skin to 0.1 °C ... */
    fun step(def: SeriesDef): Double = when (def.key) {
        "sleep", "wear" -> 1.0 / 60 // hours, written in minutes
        "deep", "rem", "debt", "fitAge" -> 1.0
        "skin", "spo2", "breath", "distance" -> 0.1
        "load" -> 0.01
        else -> step(def.dec)
    }

    /** The kept day line's value of a Health Connect kind (DayBuild fills these from the same reads), null for a kind it has no field for. */
    fun field(k: Kind): ((DayRec) -> Double?)? = when (k) {
        Kind.RESTING_HR -> { r -> r.rest }
        Kind.HRV -> { r -> r.hrv }
        Kind.BREATHING -> { r -> r.breath }
        Kind.SKIN_TEMP -> { r -> r.skin }
        Kind.SPO2 -> { r -> r.spo2 }
        Kind.VO2MAX -> { r -> r.vo2 }
        Kind.WEIGHT -> { r -> r.weight }
        Kind.STEPS -> { r -> r.steps?.toDouble() }
        Kind.DISTANCE -> { r -> r.distM }
        Kind.TOTAL_KCAL -> { r -> r.kcal }
        Kind.FOOD_KCAL -> { r -> r.food }
        Kind.ELEVATION -> { r -> r.climbM }
        else -> null
    }

    /** A verdict against the usual: the side, its tone and pill word, and the line ("3 above your usual (55–61)"). */
    class Verdict(val side: Int, val tone: Tone, val word: String, val line: String)

    /** Resting heart rate against its usual (Ins.bands), as the Heart tab and Today write it; null with no rate or no usual. */
    fun rest(s: UiState, value: Int? = s.day?.restingHr): Verdict? {
        // round 4 C-99: the verdict judges the number on show ([value]: HeartFacts' on HEART), never another read's
        val rest = value?.toDouble() ?: return null
        val band = s.insight?.bands?.get(Kind.RESTING_HR) ?: return null
        return Verdict(side(rest, band.lo, band.hi, 1.0), toneOf(rest, band.lo, band.hi, false, 1.0), toneWord(rest, band.lo, band.hi, false, 1.0), Fmt.vsUsual(rest, band.lo, band.hi))
    }
}
