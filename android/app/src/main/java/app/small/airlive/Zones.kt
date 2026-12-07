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
data class Zones(val age: Int, val rest: Int) {
    val max: Int = 220 - age
    val reserve: Int = (max - rest).coerceAtLeast(1)

    /** The lowest bpm of zones 1..5. */
    val bounds: List<Int> = listOf(50, 60, 70, 80, 90).map { rest + (reserve * it + 50) / 100 }

    fun zoneOf(bpm: Int): Int = bounds.count { bpm >= it }

    /** Percent of the heart rate reserve used at this bpm. */
    fun hrr(bpm: Int): Int = ((bpm - rest) * 100.0 / reserve).roundToInt()

    companion object {
        val NAMES = listOf("REST", "WARM-UP", "EASY", "AEROBIC", "THRESHOLD", "MAX")

        /** Null until both are known and make sense (the app keeps 2.0's plain bpm bands until then). */
        fun of(age: Int?, rest: Int?): Zones? =
            if (age == null || rest == null || age !in 10..100 || rest !in 30..110 || 220 - age < rest + 30) null else Zones(age, rest)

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
                    if (sec - effortFrom >= EFFORT_S) { phase = Phase.EFFORT; below = 0 }
                }
            }
            Phase.EFFORT -> {
                if (gap && bpm != null) { reset(); return null }
                if (bpm == null) return null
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
                    if (auto) { phase = Phase.EFFORT; below = 0; after.clear(); drop60 = null } else reset()
                    return null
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

    /** The button: measure from now. False when no fresh beat in the last 10 s. */
    fun start(sec: Long): Boolean {
        val top = recent.filter { it.first >= sec - 10 }.maxWithOrNull(compareBy<Pair<Long, Int>> { it.second }.thenBy { it.first }) ?: return false
        begin(top.first, top.second, auto = false)
        return true
    }

    fun cancel() = reset()

    private fun begin(at: Long, hr: Int, auto: Boolean) {
        phase = Phase.MEASURE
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
    }

    companion object {
        const val EFFORT_S = 120
    }
}
