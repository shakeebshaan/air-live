package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Round 10, the review's term 2 (go-round11.txt) on C-180: the window needed a FIXED 100 fresh readings in 120 s (50 in
 * 60 s for the floor), and HeartWatch is fed once per engine tick (BurnCtl.second -> cues -> watch.feed). The tick is not
 * provably once a second: with the screen off a recording ticks on a band packet only once 950 ms have passed since the
 * last tick (Engine.catchUp, CpuRule.rowDue), so 1 or 2 s apart; a hold with no CPU lock (Stand-ups, the lights, the TV
 * page ...) ticks only while the phone happens to be awake (the Handler's second counts awake time), with no lower bound.
 * At a 2-s tick the window holds 61 readings, so a still heart 40 bpm over the line never alerted, nor any floor low.
 * Now "enough readings" is 5 in 6 of the ticks the window holds (at most 100 / 50, so once a second nothing changes), and
 * a window with fewer than 45 readings must also beat chance: readings over the line more than half by 2 x the square
 * root of their number (under 20 readings: every one), so an about-half rhythm cannot alert on a few samples.
 *
 * Each case runs the band once a second ([Ticks.run]'s band: null = no packet that second) and the engine's tick only at
 * the seconds its cadence says, through the REAL chain at each tick: RecoveryDetector.freshBpm (the last packet, fresh
 * under 3 s: Engine's hrStaleS) -> RecoveryDetector.feed/view -> MoveGate.live -> HeartWatch.feed, as BurnCtl.cues does.
 * [WatchFc7] is fc7a8b0e's high / low rule copied as it was: each "the finding" line is the red-first proof.
 */
class R60_R10CTest {
    /** Made-up zones: age 40, resting 60, so zone 3 starts at 144 bpm. */
    private val zones = Zones(40, 60)
    private val high = AlertCfg(on = true, highStill = 110, floor = 40, zone = 0)
    private val half = 30 * 60

    /**
     * HeartWatch's high and low rules at fc7a8b0e: a window of fresh readings, a FIXED 100 (50) of them needed. [p131] = with
     * round 11's P-131 line (a missing reading no longer restarts the low stretch's 10 minutes), for the 1-s pin only.
     */
    private class WatchFc7(val p131: Boolean = false) {
        private class Span(val span: Long, val need: Int) {
            private var from = -1L
            private val q = ArrayDeque<Pair<Long, Boolean>>()
            private var hits = 0
            fun reset() { from = -1L; q.clear(); hits = 0 }
            fun add(sec: Long, hit: Boolean): Boolean {
                if (from < 0) { if (!hit) return false; from = sec }
                q.addLast(sec to hit)
                if (hit) hits++
                while (q.first().first < sec - span) if (q.removeFirst().second) hits--
                if (hits == 0) { reset(); return false }
                return sec - from >= span && q.size >= need && hits * 100 >= q.size * 80
            }
        }
        private val high = Span(120, 100)
        private val low = Span(60, 50)
        private var lowSpent = false
        private var overFrom = -1L
        private val last = HashMap<Cue, Long>()
        fun feed(sec: Long, bpm: Int?, moving: Boolean, cfg: AlertCfg, asleep: Boolean): Cue? {
            if (moving) high.reset()
            if (asleep) low.reset()
            if (bpm == null) { if (!p131) overFrom = -1; return null }
            fun fire(c: Cue): Cue? { val l = last[c]; if (l != null && sec - l < 600) return null; last[c] = sec; return c }
            val highNow = !moving && high.add(sec, bpm >= cfg.highStill)
            if (bpm <= cfg.floor) { overFrom = -1; if (asleep) lowSpent = true } else {
                if (overFrom < 0) overFrom = sec
                if (sec - overFrom >= HeartWatch.LOW_ENDS_S) lowSpent = false
            }
            val lowNow = if (asleep || lowSpent) { low.reset(); false } else low.add(sec, bpm <= cfg.floor)
            if (highNow) fire(Cue.HIGH_STILL)?.let { high.reset(); return it }
            if (lowNow) fire(Cue.LOW)?.let { low.reset(); lowSpent = true; return it }
            return null
        }
    }

    /**
     * The band sends once a second; the engine ticks only where [run]'s tick says. At a tick: the reading as BurnCtl sees it
     * (freshBpm of the last packet, its age in whole seconds as Engine's hrStaleS), then the detector, the gate and the watch.
     */
    private inner class Ticks(val z: Zones?, val cfg: AlertCfg = high, val old: Boolean = false, p131: Boolean = false) {
        val det = RecoveryDetector(MoveGate.hardFrom(z))
        val gate = MoveGate()
        val watch = HeartWatch()
        val fc7 = WatchFc7(p131)
        var s = 0L
        private var lastAt = -1L
        private var lastBpm: Int? = null
        val highs = ArrayList<Long>()
        val lows = ArrayList<Long>()

        fun run(secs: Int, tick: (Long) -> Boolean, steps: Boolean = false, asleep: Boolean = false, band: (Int) -> Int?) {
            for (i in 0 until secs) {
                band(i)?.let { lastAt = s; lastBpm = it }
                if (tick(s)) {
                    val f = RecoveryDetector.freshBpm(true, lastBpm, if (lastAt < 0) 0 else (s - lastAt).toInt(), true)
                    det.effortMin = MoveGate.hardFrom(z) // Engine: recovery.effortMin = z?.bounds?.get(2) ?: 120
                    det.feed(s, f)
                    val moving = gate.live(s, f, z, steps, det.view(s, f), testing = false)
                    val c = if (old) fc7.feed(s, f, moving, cfg, asleep) else watch.feed(s, f, moving, z, cfg, asleep)
                    if (c == Cue.HIGH_STILL) highs += s
                    if (c == Cue.LOW) lows += s
                }
                s++
            }
        }
    }

    /** A tick every [n] seconds. */
    private fun every(n: Int): (Long) -> Boolean = { it % n == 0L }

    /** The screen-off recording's tick: a band packet 950 ms after the last tick runs it, so 1 s, or 2 s when the packet came early (4 in 10, seeded). */
    private fun oneOrTwo(seed: Long): (Long) -> Boolean {
        val r = Random(seed)
        var next = 0L
        return { s -> if (s == next) { next += if (r.nextInt(10) < 4) 2 else 1; true } else false }
    }

    /** Each second an independent beat from [lo] to [hi]. */
    private fun uniform(lo: Int, hi: Int, seed: Long): List<Int> = Random(seed).let { r -> List(half) { lo + r.nextInt(hi - lo + 1) } }

    /** A rhythm around [mid] with spread [sd] and a [mem]-second memory (R60_R10ATest's, the critic's smooth()). */
    private fun smooth(mid: Double, sd: Double, mem: Int, seed: Long): List<Int> {
        val r = Random(seed)
        var x = mid
        val a = 1.0 / mem
        return List(half) { x += a * (mid + r.nextGaussian() * sd * sqrt(2.0 * mem - 1) - x); x.roundToInt() }
    }

    /** [trace] with no packet for 3 s every [every] s, from second [at] of each period. */
    private fun gaps(trace: List<Int>, every: Int, at: Int): List<Int?> = trace.mapIndexed { s, b -> if (s % every in at until at + 3) null else b }

    private fun highs(cfg: AlertCfg, tick: (Long) -> Boolean, t: List<Int?>, old: Boolean = false) =
        Ticks(zones, cfg, old).apply { run(t.size, tick) { t[it] } }.highs

    private fun lows(cfg: AlertCfg, tick: (Long) -> Boolean, t: List<Int?>, old: Boolean = false) =
        Ticks(zones, cfg, old).apply { run(t.size, tick) { t[it] } }.lows

    // ---------------------------------------------------------------- must alert at the slow ticks

    @Test fun term2AtA2sTickAStill150AlertsAt2_12And22MinutesAndAFloorLowAt60s() {
        val flat = List(half) { 150 }
        assertEquals("the finding: never (61 readings in 120 s, under 100)", emptyList<Long>(), highs(high, every(2), flat, old = true))
        assertEquals(listOf(120L, 720L, 1320L), highs(high, every(2), flat))
        val under = List(half) { 37 }
        assertEquals("the finding: never (31 readings in 60 s, under 50)", emptyList<Long>(), lows(high, every(2), under, old = true))
        assertEquals("once: one low stretch (C-164)", listOf(60L), lows(high, every(2), under))
    }

    @Test fun term2AtTheScreenOffRecordingsTickOf1Or2sAStill150LosingAReadingEvery100sAlerts() {
        val t = gaps(List(half) { 150 }, 100, 50)
        for (seed in 1L..5L) {
            // about 86 ticks in 2 minutes: fc7a8b0e alerted only where a run of 1-s ticks happened to reach 100
            val old = highs(high, oneOrTwo(seed), t, old = true)
            assertTrue("seed $seed, the finding: fewer than 3, late ($old)", old.size < 3 && (old.isEmpty() || old.first() > 122))
            val now = highs(high, oneOrTwo(seed), t)
            assertEquals("seed $seed: $now", 3, now.size)
            now.zip(listOf(120L, 720L, 1320L)).forEach { (a, b) -> assertTrue("seed $seed: $now", a in b..b + 2) }
        }
        val low = gaps(List(half) { 37 }, 50, 25)
        for (seed in 1L..5L) {
            val old = lows(high, oneOrTwo(seed), low, old = true)
            assertTrue("seed $seed, the finding: late or never ($old)", old.isEmpty() || old.first() > 62)
            val now = lows(high, oneOrTwo(seed), low)
            assertTrue("seed $seed: once, at 60 or the tick after: $now", now.size == 1 && now[0] in 60L..62L)
        }
    }

    @Test fun term2AtAHoldsSparseTickOf10And30sAStill150AndAFloorLowAlert() {
        for (n in listOf(10, 30)) {
            assertEquals("every $n s, the finding: never", emptyList<Long>(), highs(high, every(n), List(half) { 150 }, old = true))
            assertEquals("every $n s", listOf(120L, 720L, 1320L), highs(high, every(n), List(half) { 150 }))
            assertEquals("every $n s, the finding: never", emptyList<Long>(), lows(high, every(n), List(half) { 37 }, old = true))
            assertEquals("every $n s", listOf(60L), lows(high, every(n), List(half) { 37 }))
        }
    }

    @Test fun term2C180sUneven155To195AtA160LineAlertsAtThe2And10sTicks() {
        val line = high.copy(highStill = 160)
        for (seed in 1L..5L) {
            val t = uniform(155, 195, seed)
            assertEquals("seed $seed, the finding: never", emptyList<Long>(), highs(line, every(2), t, old = true))
            assertEquals("seed $seed, every 2 s", 3, highs(line, every(2), t).size)
            val ten = highs(line, every(10), t)
            assertTrue("seed $seed, every 10 s: $ten", ten.isNotEmpty() && ten.first() >= 120)
        }
    }

    /** Never silent: over 100 seeded 30-min runs at each tick, a rhythm mostly over the line (under the floor) alerts in every run. */
    @Test fun term2MostlyOverTheLineAlertsInEveryRunAtEveryTickFrom1To30s() {
        val cads = listOf(1, 2, 3, 4, 5, 10, 20, 30)
        val line = high.copy(highStill = 160)
        val floor = AlertCfg(on = true, highStill = 110, floor = 40, zone = 0)
        for (n in cads) {
            var silent155 = 0
            var silentAf = 0
            var silentLow = 0
            for (seed in 1L..100L) {
                if (highs(line, every(n), uniform(155, 195, seed)).isEmpty()) silent155++
                if (highs(high, every(n), smooth(150.0, 25.0, 3, seed)).isEmpty()) silentAf++
                val r = Random(seed)
                if (lows(floor, every(n), List(half) { if (r.nextInt(100) < 88) 36 else 45 }).isEmpty()) silentLow++
            }
            println("term2 every $n s: silent runs of 100: 155-195 at 160 $silent155, AF-like 150 sd 25 at 110 $silentAf, 88 % under a floor of 40 $silentLow")
            assertEquals("every $n s: 155-195 at 160", 0, silent155)
            assertEquals("every $n s: AF-like 150 sd 25 at 110", 0, silentAf)
            assertEquals("every $n s: 88 % under the floor", 0, silentLow)
        }
    }

    // ---------------------------------------------------------------- quiet controls at the same ticks

    @Test fun term2QuietControlsAtThe2sAnd10sTicks() {
        for (n in listOf(2, 10)) for (seed in 1L..5L) {
            assertEquals("105 ± 5 every $n s, seed $seed", emptyList<Long>(), highs(high, every(n), smooth(105.0, 5.0, 5, seed)))
            assertEquals("100 ± 8 every $n s, seed $seed", emptyList<Long>(), highs(high, every(n), smooth(100.0, 8.0, 5, seed)))
            assertEquals("the filed 140-180 at 160 every $n s, seed $seed", emptyList<Long>(), highs(high.copy(highStill = 160), every(n), uniform(140, 180, seed)))
        }
        for (n in listOf(2, 10)) {
            // walking at 150 (steps) for 20 min: never (C-163)
            assertEquals("every $n s", emptyList<Long>(), Ticks(zones).apply { run(20 * 60, every(n), steps = true) { 150 } }.highs)
            // a 47-49 night under a floor of 50, asleep: no low (C-164)
            val cfg = AlertCfg(on = true, highStill = 110, floor = 50, zone = 0)
            assertEquals("every $n s", emptyList<Long>(), Ticks(null, cfg).apply { run(2 * 3600, every(n), asleep = true) { 47 + (it / 7) % 3 } }.lows)
        }
    }

    /**
     * The documented limit at the ticks the code allows: over 100 seeded 30-min runs, an about-half rhythm (the filed
     * 140-180 at a 160 line; 48-53 at a floor of 50, half the readings at or under it) alerts in at most 2. Without the
     * chance check, 5 in 6 of the ticks alone let the filed rhythm alert in about 12 % of runs at a 4-s tick, 45 % at 10 s
     * (the Python model, pack-11 r11t2). The low rhythm is held to it up to a 3-s tick: from a 4-s tick its minute holds
     * under 20 readings, so it needs every one at or under the floor, the rule 5.2 had, and alerts as 5.2 did there
     * (printed, not held; README, behaviour to know).
     */
    @Test fun term2TheDocumentedAboutHalfLimitStaysQuietAtEveryTickFrom1To10s() {
        val line = high.copy(highStill = 160)
        val floor = AlertCfg(on = true, highStill = 110, floor = 50, zone = 0)
        for (n in listOf(1, 2, 3, 4, 5, 10)) {
            var hi = 0
            var lo = 0
            for (seed in 1L..100L) {
                if (highs(line, every(n), uniform(140, 180, seed)).isNotEmpty()) hi++
                if (lows(floor, every(n), uniform(48, 53, seed)).isNotEmpty()) lo++
            }
            println("term2 every $n s: runs of 100 that alerted: 140-180 at 160 $hi, 48-53 at a floor of 50 $lo")
            assertTrue("every $n s: 140-180 at 160 alerted in $hi of 100", hi <= 2)
            if (n <= 3) assertTrue("every $n s: 48-53 at 50 alerted in $lo of 100", lo <= 2)
        }
    }

    // ---------------------------------------------------------------- the two rules at their edges

    @Test fun term2EnoughAndShareAtTheirEdges() {
        // once a second a full high window holds 121 ticks: 100 readings, as fc7a8b0e; the low one 61 ticks: 50
        assertTrue(HeartWatch.enough(100, 121, 120, 100)); assertFalse(HeartWatch.enough(99, 121, 120, 100))
        assertTrue(HeartWatch.enough(50, 61, 60, 50)); assertFalse(HeartWatch.enough(49, 61, 60, 50))
        // at a 2-s tick: 61 ticks, 51 readings (5 in 6); the low window's 31 ticks: 26
        assertTrue(HeartWatch.enough(51, 61, 120, 100)); assertFalse(HeartWatch.enough(50, 61, 120, 100))
        assertTrue(HeartWatch.enough(26, 31, 60, 50)); assertFalse(HeartWatch.enough(25, 31, 60, 50))
        // ticks closer than a second (a packet's catch-up beside the Handler) never ask for more than 100
        assertTrue(HeartWatch.enough(100, 130, 120, 100))
        // the share: 80 % from 45 readings up (97 of 121, 49 of 61, 36 of 45), the chance check under it
        assertTrue(HeartWatch.share(97, 121)); assertFalse(HeartWatch.share(96, 121))
        assertTrue(HeartWatch.share(49, 61)); assertFalse(HeartWatch.share(48, 61))
        assertTrue(HeartWatch.share(36, 45)); assertFalse(HeartWatch.share(35, 45))
        assertTrue(HeartWatch.share(34, 41)); assertFalse(HeartWatch.share(33, 41))
        assertTrue(HeartWatch.share(27, 31)); assertFalse(HeartWatch.share(26, 31))
        assertTrue(HeartWatch.share(23, 25)); assertFalse(HeartWatch.share(22, 25))
        assertTrue(HeartWatch.share(19, 20)); assertFalse(HeartWatch.share(18, 20))
        assertTrue(HeartWatch.share(13, 13)); assertFalse(HeartWatch.share(12, 13))
        assertTrue(HeartWatch.share(1, 1)); assertFalse(HeartWatch.share(0, 0))
        // why CHANCE_N is 45: from there on every count that is 80 % also beats half by 2 x the square root
        for (n in HeartWatch.CHANCE_N..400) for (h in (n * 4 + 4) / 5..n) assertTrue("$h of $n", (2 * h - n) * (2 * h - n) >= 16 * n)
    }

    // ---------------------------------------------------------------- once a second: exactly fc7a8b0e's rule

    /**
     * Once a second the rule is fc7a8b0e's to the second: 40 seeded 2-h traces of still and moving spells, rhythms over and
     * under the line and the floor, reading gaps of 1 to 6 s and sleep spells give the same high and low alerts. Round 11:
     * compared with fc7a8b0e plus P-131's one line, which changes 1-s low alerts on purpose (a gap over the floor no longer
     * restarts the stretch's 10 minutes: seed 1 gets its second stretch's alert at 4,365 s); term 2 and C-182 change none.
     */
    @Test fun term2AtA1sTickTheAlertsAreFc7a8b0esExactly() {
        val cfg = AlertCfg(on = true, highStill = 110, floor = 55, zone = 0)
        var alerts = 0
        for (seed in 1L..40L) {
            val r = Random(seed)
            val n = 2 * 3600
            val bpm = arrayOfNulls<Int>(n)
            val moving = BooleanArray(n)
            val asleep = BooleanArray(n)
            var i = 0
            while (i < n) {
                val len = 60 + r.nextInt(840)
                val mid = listOf(45, 52, 58, 70, 100, 106, 112, 125, 150)[r.nextInt(9)]
                val sd = listOf(2, 5, 12)[r.nextInt(3)]
                val mv = r.nextInt(5) == 0
                val sl = r.nextInt(5) == 0
                for (k in i until minOf(n, i + len)) { bpm[k] = (mid + r.nextGaussian() * sd).roundToInt(); moving[k] = mv; asleep[k] = sl }
                i += len
            }
            var k = 0
            while (k < n) { if (r.nextInt(60) == 0) { val g = 1 + r.nextInt(6); for (j in k until minOf(n, k + g)) bpm[j] = null; k += g } else k++ }
            fun go(old: Boolean): Pair<List<Long>, List<Long>> {
                val t = Ticks(zones, cfg, old, p131 = true)
                for (s in 0 until n) t.run(1, every(1), steps = moving[s], asleep = asleep[s]) { bpm[s] }
                return t.highs to t.lows
            }
            val (h0, l0) = go(true)
            val (h1, l1) = go(false)
            assertEquals("seed $seed: high", h0, h1)
            assertEquals("seed $seed: low", l0, l1)
            alerts += h0.size + l0.size
        }
        assertTrue("the traces alert at all ($alerts)", alerts > 40)
    }
}
