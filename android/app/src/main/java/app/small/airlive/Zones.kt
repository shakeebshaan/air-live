package app.small.airlive

import kotlin.math.roundToInt

/*
 * Air Live 3.0: A1 heart zones and A2 the recovery test. Pure logic, tested
 * off the phone. Age, a typed resting heart rate and every recovery result stay in the app's private storage.
 */

/**
 * A1: Karvonen zones. Max heart rate = 220 - age (the classic estimate, stated on screen), heart rate reserve = max -
 * resting; zone 1..5 start at 50, 60, 70, 80 and 90 % of the reserve above resting. Zone 0 = below zone 1.
 */
data class Zones(val age: Int, val rest: Int, val realMax: Int? = null, val threshold: Int? = null) {
    /** 220 − age, or (A21) the highest heart rate held for 10 s in 90 days when its switch is on. */
    val max: Int = realMax ?: (220 - age)
    val reserve: Int = (max - rest).coerceAtLeast(1)

    /** The lowest bpm of zones 1..5 by the reserve (Karvonen). */
    private val byReserve: List<Int> = listOf(50, 60, 70, 80, 90).map { rest + (reserve * it + 50) / 100 }

    /**
     * The lowest bpm of zones 1..5. 4.11 O10: with a threshold heart rate set, zones 2..5 start at 85, 90, 95 and 100 % of
     * it (Friel's heart-rate zones from the lactate threshold heart rate, named on screen); zone 1 keeps its start from the
     * reserve, or 75 % of the threshold when that start is not below zone 2.
     */
    val bounds: List<Int> = threshold?.let { t ->
        val upper = listOf(85, 90, 95, 100).map { (t * it + 50) / 100 }
        val z1 = byReserve[0].takeIf { it < upper[0] } ?: ((t * 75 + 50) / 100)
        listOf(z1) + upper
    } ?: byReserve

    fun zoneOf(bpm: Int): Int = bounds.count { bpm >= it }

    /** C-25 (c): how the zones are worked out, from the source in use (threshold, measured maximum, or 220 − age). */
    fun howWords(zoneList: String): String = when {
        threshold != null -> "Zones 2 to 5 start at 85, 90, 95 and 100 % of your threshold heart rate ($threshold bpm, the one you set); " +
            "zone 1 at 50 % of the reserve above resting (${rest} bpm), or 75 % of the threshold: " + zoneList + " bpm."
        realMax != null -> "Maximum = the highest heart rate you held for 10 s in 90 days ($max bpm). Reserve = maximum − resting ($rest) = $reserve bpm. " +
            "Zone 1 starts at 50 % of the reserve above resting, zones 2 to 5 at 60, 70, 80 and 90 %: " + zoneList + " bpm."
        else -> "Maximum = 220 − your age ($age) = $max bpm. Reserve = maximum − resting ($rest) = $reserve bpm. " +
            "Zone 1 starts at 50 % of the reserve above resting, zones 2 to 5 at 60, 70, 80 and 90 %: " + zoneList + " bpm."
    }

    /** C-25 (c): the caveat for the source in use. */
    fun caveatWords(): String = when {
        threshold != null -> "A threshold heart rate is best from a test (a 30-minute hard effort); a guessed one moves every zone."
        realMax != null -> "Your measured maximum is only as high as the hardest effort the band saw; a harder one later raises it."
        else -> "220 − age is a population estimate; your real maximum may differ by 10 bpm or more."
    }



    /** Percent of the heart rate reserve used at this bpm. */
    /** 6.0 C-72: floored at 0, so a beat under the resting rate never reads as a negative share. */
    fun hrr(bpm: Int): Int = ((bpm - rest) * 100.0 / reserve).roundToInt().coerceAtLeast(0)

    /** 6.0 row 3 (C-58): the maximum is 220 − age (a population estimate) until a measured one is switched on. */
    val estimated: Boolean get() = realMax == null

    /** C-58: the maximum in use, said as what it is: "estimated max 185 bpm (220 − age)" or "your measured max 192 bpm". */
    fun topWords(): String = if (estimated) "estimated max $max bpm (220 − age)" else "your measured max $max bpm"

    /** C-58: the maximum's formula as actually used, for the info sheets. */
    fun maxFormula(): String = if (estimated) "maximum = 220 − your age ($age) = $max bpm, an estimate"
    else "maximum = the highest heart rate you held for 10 s in 90 days = $max bpm"

    /**
     * P-34, C-58, C-72: where [bpm] sits between resting and the top, in plain words: "61 % of the way from resting to your
     * top"; above the maximum "above your estimated max" (never "108 % of reserve"); under resting "under your resting rate".
     */
    fun pctWords(bpm: Int): String = when {
        bpm > max -> "above your ${if (estimated) "estimated " else "measured "}max ($max bpm)"
        bpm < rest -> "under your resting rate"
        else -> "${hrr(bpm)} % of the way from resting to your ${if (estimated) "estimated" else "measured"} max" // 6.0 C-58
    }

    /** [pctWords] short, for a one-line label: "61 % to your est. max", "above your est. max". */
    fun pctShort(bpm: Int): String = when {
        bpm > max -> "above your ${if (estimated) "est. " else ""}max"
        bpm < rest -> "under resting"
        else -> "${hrr(bpm)} % to your ${if (estimated) "est. " else ""}max" // 6.0 C-58: says when the max is an estimate
    }

    companion object {
        val NAMES = listOf("REST", "WARM-UP", "EASY", "AEROBIC", "THRESHOLD", "PEAK") // round 4 P-67: never "Max"

        /** Null until both are known and make sense (the app keeps 2.0's plain bpm bands until then). */
        fun of(age: Int?, rest: Int?, realMax: Int? = null, threshold: Int? = null): Zones? {
            if (age == null || rest == null || age !in 10..100 || rest !in 30..110 || 220 - age < rest + 30) return null
            // round 6 C-144: the real-max page no longer switches it off; under 90 % of 220 − age it is not used (RealMax.unusable)
            val m = realMax?.takeIf { it in (rest + 30)..230 && it >= 0.9 * (220 - age) }
            val t = threshold?.takeIf { it in (rest + 20)..225 }
            return Zones(age, rest, m, t)
        }

        /** Minutes in each zone (index 0..5) from per-minute average heart rate (null = no reading that minute). */
        fun minutes(perMinute: List<Int?>, z: Zones): IntArray {
            val out = IntArray(6)
            for (v in perMinute) if (v != null) out[z.zoneOf(v)]++
            return out
        }
    }
}

/** A2: one recovery test. at = epoch second the effort ended (the peak); drops are bpm fallen 60 and 120 s later. */
data class RecoveryResult(val at: Long, val peak: Int, val drop60: Int, val drop120: Int, val auto: Boolean) {
    fun line() = "$at,$peak,$drop60,$drop120,${if (auto) 1 else 0}"

    companion object {
        fun parse(line: String): RecoveryResult? {
            val p = line.trim().split(',')
            if (p.size < 5) return null
            return try {
                RecoveryResult(p[0].toLong(), p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4] == "1")
            } catch (_: NumberFormatException) {
                null
            }
        }
    }
}

/**
 * A2: finds the end of an effort in the live heart rate and measures how far it falls 60 and 120 s later.
 * An effort = at least [EFFORT_S] seconds at or above [effortMin] bpm (dips under 10 s allowed). Its end = the heart
 * rate 6 bpm or more below the highest of the last 20 s for 3 readings in a row; t0 is the time of that highest
 * reading. A rise back above the peak (+3) means the effort went on; a gap over 15 s cancels. [start] measures from
 * now instead (the button), from the highest reading of the last 10 s.
 */
class RecoveryDetector(var effortMin: Int = 120) {
    enum class Phase { WATCH, EFFORT, MEASURE }

    var phase = Phase.WATCH
        private set
    var t0 = 0L
        private set
    var peak = 0
        private set
    var drop60: Int? = null
        private set
    var auto = true
        private set

    private val recent = ArrayDeque<Pair<Long, Int>>()
    private val after = ArrayList<Pair<Long, Int>>()
    private var effortFrom = -1L
    private var lastHigh = -1L
    private var lastSeen = -1L
    private var below = 0
    /** Critic C-3: the last second of the effort (a reading at effortMin or more) and whether a measure's end held. */
    private var lastEffort = -1L
    private var ended = false

    /** One call a second; bpm null = no fresh beat this second. Returns the result when the 120 s mark is reached. */
    fun feed(sec: Long, bpm: Int?): RecoveryResult? {
        if (bpm != null) {
            recent.addLast(sec to bpm)
            while (recent.isNotEmpty() && recent.first().first < sec - 30) recent.removeFirst()
        }
        val gap = lastSeen >= 0 && sec - lastSeen > 15
        if (bpm != null) lastSeen = sec
        when (phase) {
            Phase.WATCH -> {
                if (bpm == null) {
                    if (gap) effortFrom = -1
                    return null
                }
                if (bpm >= effortMin) {
                    if (effortFrom < 0 || sec - lastHigh > 10) effortFrom = sec
                    lastHigh = sec
                    if (sec - effortFrom >= EFFORT_S) { phase = Phase.EFFORT; below = 0; lastEffort = sec }
                }
            }
            Phase.EFFORT -> {
                if (gap && bpm != null) { reset(); return null }
                if (bpm == null) return null
                if (bpm >= effortMin) lastEffort = sec
                // critic C-3: a slow cool-down that never drops 6 in 20 s is no effort to measure: after 3 minutes under
                // effortMin the detector watches again, so a later small spike while sitting cannot start a test
                if (sec - lastEffort > EFFORT_IDLE_S) { reset(); return null }
                // the latest of the highest readings: the effort ends at its last peak
                val top = recent.filter { it.first >= sec - 20 }.maxWith(compareBy<Pair<Long, Int>> { it.second }.thenBy { it.first })
                below = if (bpm <= top.second - 6) below + 1 else 0
                if (below >= 3) begin(top.first, top.second, auto = true)
            }
            Phase.MEASURE -> {
                if (gap) { reset(); return null }
                if (bpm == null) return null
                after += sec to bpm
                if (bpm >= peak + 3) {
                    // the effort went on: an automatic test waits for its next end, a manual one is cancelled
                    if (auto) backToEffort(sec) else reset()
                    return null
                }
                if (auto) {
                    // critic C-3: an automatic end counts only when the heart really falls: below effortMin or 12 under
                    // the peak within 30 s, and it stays down (back within 3 of the peak = the effort went on). A dip of
                    // 6 in a steady brisk walk or easy run is not an end.
                    if (bpm < effortMin || bpm <= peak - END_DROP) ended = true
                    if ((!ended && sec > t0 + END_WITHIN_S) || (ended && bpm >= peak - 3)) { backToEffort(sec); return null }
                }
                if (drop60 == null && sec >= t0 + 60) {
                    val v = near(t0 + 60) ?: run { reset(); return null }
                    drop60 = peak - v
                }
                if (sec >= t0 + 120) {
                    val v = near(t0 + 120) ?: run { reset(); return null }
                    val r = RecoveryResult(t0, peak, drop60 ?: (peak - v), peak - v, auto)
                    reset()
                    return r
                }
            }
        }
        return null
    }

    /**
     * What the live card and the alerts see this second ([fresh] the live beat): the test measuring (its seconds since the
     * peak, the drop now, whether it began by itself), null when none measures. Round 9 C-178: one place for Engine and the
     * alert tests, so a test feeds MoveGate exactly what BurnCtl gets.
     */
    fun view(sec: Long, fresh: Int?): RecoveryView? =
        if (phase == Phase.MEASURE) RecoveryView((sec - t0).toInt(), peak, fresh?.let { peak - it }, drop60, auto) else null

    /** The button: measure from now. False when no fresh beat in the last 10 s. */
    fun start(sec: Long): Boolean {
        val top = recent.filter { it.first >= sec - 10 }.maxWithOrNull(compareBy<Pair<Long, Int>> { it.second }.thenBy { it.first }) ?: return false
        begin(top.first, top.second, auto = false)
        return true
    }

    fun cancel() = reset()

    private fun backToEffort(sec: Long) {
        phase = Phase.EFFORT
        below = 0
        after.clear()
        drop60 = null
        ended = false
        lastEffort = sec
    }

    private fun begin(at: Long, hr: Int, auto: Boolean) {
        phase = Phase.MEASURE
        ended = false
        t0 = at
        peak = hr
        this.auto = auto
        drop60 = null
        after.clear()
        after += recent.filter { it.first >= at }
    }

    /** Average of the readings within 3 s of [t]. */
    private fun near(t: Long): Int? = after.filter { kotlin.math.abs(it.first - t) <= 3 }.takeIf { it.isNotEmpty() }?.map { it.second }?.average()?.roundToInt()

    private fun reset() {
        phase = Phase.WATCH
        effortFrom = -1
        below = 0
        drop60 = null
        after.clear()
        ended = false
        lastEffort = -1
    }

    companion object {
        /** C-21: the live bpm counts (zone time, the recovery test) only when fresh and not flagged off the skin. */
        fun freshBpm(connected: Boolean, bpm: Int?, staleS: Int, contact: Boolean?): Int? =
            if (connected && bpm != null && staleS < 3 && contact != false) bpm else null

        const val EFFORT_S = 120
        /** Critic C-3: a real end falls 12 bpm under the peak (or below effortMin) within 30 s. */
        const val END_DROP = 12
        const val END_WITHIN_S = 30
        /** Critic C-3: EFFORT waits at most 3 minutes under effortMin for an end, then watches again. */
        const val EFFORT_IDLE_S = 180
    }
}

/** 6.0 C-74: what the zones still need, in words: the age when it is missing, else a resting rate (never "set your age" when it is set). */
internal object ZonesNeed {
    fun words(age: Int?): String = if (age == null) "Set your age in Settings for zones" else "Zones need a resting rate: wear your band a night, or type one in Settings"
    fun short(age: Int?): String = if (age == null) "Set your age for zones" else "Zones need a resting rate"
}
