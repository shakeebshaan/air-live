package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Critic round 11 (6.4-round11-fix.md), both heart-alert class:
 *
 * P-131 (left open by C-180): a missing reading still set overFrom = -1, so C-164's "10 minutes over the floor end a low
 * stretch" started over at every 3-s gap. On C-180's own reading model (a 3-s gap every 100 s) the stretch never ended:
 * after a first low alert, or a low while asleep, every later low that session was silent (5.2 alerts there). Now a
 * missing reading neither ends nor restarts the stretch; a reading at or under the floor still restarts it.
 *
 * C-182 (added by 1f8d3a0d, term 2): the window kept only the ticks inside its span, so after a pause in ticks (path C,
 * no CPU lock) the readings that kept it open dropped out and the first reading on the alarm side became the whole
 * window (1 of 1). Now the window also keeps the last tick at or before its start (what that tick read held until the
 * next one), which is what the unbroken rule effectively asked.
 *
 * Each case runs the REAL chain at each tick, as BurnCtl.cues does: RecoveryDetector.feed/view -> MoveGate.live ->
 * HeartWatch.feed (where a band runs, the reading is RecoveryDetector.freshBpm of its last packet, as Engine's hrStaleS).
 * [Watch1f8] is 1f8d3a0d's high / low rule copied as it was: each "the finding" line is the red-first proof; [Watch60d] is
 * 60d223ee's (5.2's) unbroken rule, the level the irregular-tick quiet cases are held to. Models after the critics' ports
 * (work-product/r11/watch11.py, critic-code-tmp/r11/ticks11.py, gap11.py, fix11.py, silence11.py).
 */
class R60_R11ATest {
    /** Made-up zones: age 40, resting 60, so zone 3 starts at 144 bpm. */
    private val zones = Zones(40, 60)
    private val half = 30 * 60

    /** HeartWatch's high and low at 1f8d3a0d; [p131] = with this round's P-131 line only (to show C-182 alone). */
    private class Watch1f8(val p131: Boolean = false) {
        private class Span(val span: Long, val need: Int) {
            private var from = -1L
            private val q = ArrayDeque<Pair<Long, Int>>()
            private var hits = 0
            private var fresh = 0
            fun reset() { from = -1L; q.clear(); hits = 0; fresh = 0 }
            private fun drop(sec: Long) {
                while (q.isNotEmpty() && q.first().first < sec - span) {
                    val k = q.removeFirst().second
                    if (k >= 0) fresh--
                    if (k == 1) hits--
                }
            }
            fun gap(sec: Long) { if (from < 0) return; q.addLast(sec to -1); drop(sec) }
            fun add(sec: Long, hit: Boolean): Boolean {
                if (from < 0) { if (!hit) return false; from = sec }
                q.addLast(sec to if (hit) 1 else 0)
                fresh++
                if (hit) hits++
                drop(sec)
                if (hits == 0) { reset(); return false }
                return sec - from >= span && HeartWatch.enough(fresh, q.size, span, need) && HeartWatch.share(hits, fresh)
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
            if (bpm == null) { high.gap(sec); low.gap(sec); if (!p131) overFrom = -1; return null }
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

    /** 60d223ee's (5.2's) high and low: unbroken, a missing reading restarts them (R60_R10ATest's Watch60d). */
    private class Watch60d {
        private var highFrom = -1L
        private var lowFrom = -1L
        private var lowSpent = false
        private var overFrom = -1L
        private val last = HashMap<Cue, Long>()
        fun feed(sec: Long, bpm: Int?, moving: Boolean, cfg: AlertCfg, asleep: Boolean): Cue? {
            if (bpm == null) { highFrom = -1; lowFrom = -1; overFrom = -1; return null }
            fun fire(c: Cue): Cue? { val l = last[c]; if (l != null && sec - l < 600) return null; last[c] = sec; return c }
            highFrom = if (bpm >= cfg.highStill && !moving) (if (highFrom < 0) sec else highFrom) else -1
            if (bpm <= cfg.floor) {
                overFrom = -1
                if (asleep) { lowSpent = true; lowFrom = -1 } else if (!lowSpent && lowFrom < 0) lowFrom = sec
            } else {
                lowFrom = -1
                if (overFrom < 0) overFrom = sec
                if (sec - overFrom >= HeartWatch.LOW_ENDS_S) lowSpent = false
            }
            if (highFrom >= 0 && sec - highFrom >= 120) fire(Cue.HIGH_STILL)?.let { highFrom = -1; return it }
            if (lowFrom >= 0 && sec - lowFrom >= 60) fire(Cue.LOW)?.let { lowFrom = -1; lowSpent = true; return it }
            return null
        }
    }

    private enum class Rule { NOW, AT_1F8, AT_1F8_WITH_P131, AT_60D }

    /** The real chain, one tick at a time. */
    private inner class Chain(val z: Zones?, val cfg: AlertCfg, val rule: Rule = Rule.NOW) {
        private val det = RecoveryDetector(MoveGate.hardFrom(z))
        private val gate = MoveGate()
        private val watch = HeartWatch()
        private val w1f8 = Watch1f8(p131 = rule == Rule.AT_1F8_WITH_P131)
        private val w60d = Watch60d()
        val highs = ArrayList<Long>()
        val lows = ArrayList<Long>()
        private var lastAt = -1L
        private var lastBpm: Int? = null

        /** One engine tick at second [s] with the fresh reading [f] (null = none). */
        fun tick(s: Long, f: Int?, steps: Boolean = false, asleep: Boolean = false) {
            det.effortMin = MoveGate.hardFrom(z) // Engine: recovery.effortMin = z?.bounds?.get(2) ?: 120
            det.feed(s, f)
            val moving = gate.live(s, f, z, steps, det.view(s, f), testing = false)
            val c = when (rule) {
                Rule.NOW -> watch.feed(s, f, moving, z, cfg, asleep)
                Rule.AT_1F8, Rule.AT_1F8_WITH_P131 -> w1f8.feed(s, f, moving, cfg, asleep)
                Rule.AT_60D -> w60d.feed(s, f, moving, cfg, asleep)
            }
            if (c == Cue.HIGH_STILL) highs += s
            if (c == Cue.LOW) lows += s
        }

        /** Second [s] of a band that sends once a second ([packet] null = none); the engine ticks there when [ticks]. */
        fun second(s: Long, packet: Int?, ticks: Boolean, steps: Boolean = false, asleep: Boolean = false) {
            packet?.let { lastAt = s; lastBpm = it }
            if (ticks) tick(s, RecoveryDetector.freshBpm(true, lastBpm, if (lastAt < 0) 0 else (s - lastAt).toInt(), true), steps, asleep)
        }
    }

    /** Fresh readings once a second (null = none that second), as R60_R10ATest's chain. */
    private fun everySecond(cfg: AlertCfg, rule: Rule, trace: List<Int?>, asleep: (Int) -> Boolean = { false }) =
        Chain(zones, cfg, rule).apply { for (s in trace.indices) tick(s.toLong(), trace[s], asleep = asleep(s)) }

    /** The band once a second, the engine's tick where [ticks] says. */
    private fun banded(cfg: AlertCfg, rule: Rule, band: List<Int?>, ticks: BooleanArray, steps: BooleanArray? = null, asleep: BooleanArray? = null) =
        Chain(zones, cfg, rule).apply { for (s in band.indices) second(s.toLong(), band[s], ticks[s], steps?.get(s) == true, asleep?.get(s) == true) }

    /** Path C as the code critic modelled it (ticks11.py 'jitter'): 7 in 10 gaps average 15 s, 3 in 10 average 90 s. */
    private fun pathC(seed: Long, n: Int = half): BooleanArray {
        val r = Random(seed * 11)
        val t = BooleanArray(n)
        var s = 0
        while (s < n) {
            t[s] = true
            val mean = if (r.nextDouble() < 0.7) 15.0 else 90.0
            s += 1 + (-ln(1.0 - r.nextDouble()) * mean).toInt()
        }
        return t
    }

    private fun every(n: Int, len: Int = half) = BooleanArray(len) { it % n == 0 }

    private fun uniform(lo: Int, hi: Int, seed: Long): List<Int> = Random(seed).let { r -> List(half) { lo + r.nextInt(hi - lo + 1) } }

    private fun smooth(mid: Double, sd: Double, mem: Int, seed: Long): List<Int> {
        val r = Random(seed)
        var x = mid
        val a = 1.0 / mem
        return List(half) { x += a * (mid + r.nextGaussian() * sd * sqrt(2.0 * mem - 1) - x); x.roundToInt() }
    }

    // ================================================================ P-131: the low stretch's 10 minutes and reading gaps

    private val floor50 = AlertCfg(on = true, highStill = 110, floor = 50, zone = 0)

    /** R60_R10ATest's C-164 sequence (48 / 55 for 5 min / 48 / 55 for 11 min / 48), a 3-s gap every [g] s EVERYWHERE. */
    private fun c164Sequence(g: Int): List<Int?> {
        val v = ArrayList<Int>()
        for ((n, b) in listOf(120 to 48, 300 to 55, 120 to 48, 660 to 55, 120 to 48)) repeat(n) { v += b }
        return v.mapIndexed { i, b -> if (i % g in 30..32) null else b }
    }

    @Test fun p131TheC164SequenceWithReadingGapsOverTheFloorTooAlertsForBothStretches() {
        for (g in listOf(100, 120, 300, 600)) {
            val t = c164Sequence(g)
            assertEquals("gap every $g s, the finding: the second stretch's alert lost", listOf(60L), everySecond(floor50, Rule.AT_1F8, t).lows)
            assertEquals("gap every $g s", listOf(60L, 1260L), everySecond(floor50, Rule.NOW, t).lows)
        }
    }

    /** Their likely morning: an hour asleep at 39 under a floor of 40, 3 h awake at 65 with reading gaps, then 35 awake. */
    @Test fun p131ASleepingLowThenAGappyMorningThenAnAwake35Alerts() {
        val cfg = AlertCfg(on = true, highStill = 110, floor = 40, zone = 0)
        for (g in listOf(100, 300)) {
            val t = List(3600 + 3 * 3600 + 600) { i -> if (i < 3600) 39 else if (i < 4 * 3600) 65 else 35 }
                .mapIndexed { i, b -> if (i >= 3600 && i % g in 50..52) null else b }
            val asleep: (Int) -> Boolean = { it < 3600 }
            assertEquals("gap every $g s, the finding: the awake low never alerts", emptyList<Long>(), everySecond(cfg, Rule.AT_1F8, t, asleep).lows)
            assertEquals("gap every $g s: 60 s into the awake 35", listOf(14_460L), everySecond(cfg, Rule.NOW, t, asleep).lows)
        }
        // with no gaps it alerted before too (the old good case next to it)
        val clean = List(3600 + 3 * 3600 + 600) { i -> if (i < 3600) 39 else if (i < 4 * 3600) 65 else 35 }
        assertEquals(listOf(14_460L), everySecond(cfg, Rule.AT_1F8, clean, { it < 3600 }).lows)
        assertEquals(listOf(14_460L), everySecond(cfg, Rule.NOW, clean, { it < 3600 }).lows)
    }

    /** C-164's rules with gaps everywhere: before and after the same (a reading at or under the floor still restarts the stretch). */
    @Test fun p131OldGoodCasesOncePerStretchAndNoneAsleepHoldWithGapsEverywhere() {
        val gap: (Int) -> Boolean = { it % 100 in 30..32 }
        for (rule in listOf(Rule.AT_1F8, Rule.NOW)) {
            // 5 min over the floor is the same stretch: no second alert
            val a = List(120 + 300 + 120) { i -> if (gap(i)) null else if (i in 120 until 420) 55 else 48 }
            assertEquals("$rule", listOf(60L), everySecond(floor50, rule, a).lows)
            // a stretch that began asleep runs on past the wake: no alert
            val b = List(600 + 1800) { i -> if (gap(i)) null else if (i < 600) 47 else 48 }
            assertEquals("$rule", emptyList<Long>(), everySecond(floor50, rule, b, { it < 600 }).lows)
            // a sleeping-hours night at 47-49 with gaps: none
            val c = List(2 * 3600) { i -> if (gap(i)) null else 47 + (i / 7) % 3 }
            assertEquals("$rule", emptyList<Long>(), everySecond(floor50, rule, c, { true }).lows)
            // half the readings under the floor: none
            val d = List(600) { i -> if (gap(i)) null else if (i % 2 == 0) 48 else 53 }
            assertEquals("$rule", emptyList<Long>(), everySecond(floor50, rule, d).lows)
        }
    }

    // ================================================================ C-182: a pause in ticks

    private val line110 = AlertCfg(on = true, highStill = 110, floor = 0, zone = 0)
    private val floor40 = AlertCfg(on = true, highStill = 999, floor = 40, zone = 0)

    private fun ticksAt(cfg: AlertCfg, rule: Rule, readings: List<Pair<Long, Int>>) =
        Chain(null, cfg, rule).apply { for ((s, b) in readings) tick(s, b) }

    @Test fun c182TheConstructedHighAndLowAfterAPauseInTicksStayQuiet() {
        // still, line 110: 115 at 0, 100 at 30, 60, 90 (2 of 5 over), the phone asleep, then 115 at 250
        val high = listOf(0L to 115, 30L to 100, 60L to 100, 90L to 100, 250L to 115)
        assertEquals("the finding: 'over 110 for most of 2 minutes' from 2 of 5", listOf(250L), ticksAt(line110, Rule.AT_1F8, high).highs)
        assertEquals("60d223ee", emptyList<Long>(), ticksAt(line110, Rule.AT_60D, high).highs)
        assertEquals(emptyList<Long>(), ticksAt(line110, Rule.NOW, high).highs)
        // floor 40: 38 at 0, 45 at 20 and 40, then 38 at 150
        val low = listOf(0L to 38, 20L to 45, 40L to 45, 150L to 38)
        assertEquals("the finding", listOf(150L), ticksAt(floor40, Rule.AT_1F8, low).lows)
        assertEquals("60d223ee", emptyList<Long>(), ticksAt(floor40, Rule.AT_60D, low).lows)
        assertEquals(emptyList<Long>(), ticksAt(floor40, Rule.NOW, low).lows)
        // the old good case next to them: the same ticks with every reading over the line (under the floor) still alert
        val allOver = listOf(0L to 115, 30L to 115, 60L to 115, 90L to 115, 250L to 115)
        assertEquals(listOf(250L), ticksAt(line110, Rule.AT_60D, allOver).highs)
        assertEquals(listOf(250L), ticksAt(line110, Rule.NOW, allOver).highs)
        val allUnder = listOf(0L to 38, 20L to 38, 40L to 38, 150L to 38)
        assertEquals(listOf(150L), ticksAt(floor40, Rule.NOW, allUnder).lows)
    }

    /** On path C's irregular tick, 105 +-5 and 100 +-8 at a 110 line alert in no more of 100 runs than 60d223ee's rule. */
    @Test fun c182OnPathCsIrregularTickTheQuietRhythmsAlertNoMoreThan60d223ee() {
        fun runs(rule: Rule, trace: (Long) -> List<Int>, cfg: AlertCfg, low: Boolean = false) =
            (1L..100L).count { seed -> banded(cfg, rule, trace(seed), pathC(seed)).let { if (low) it.lows else it.highs }.isNotEmpty() }
        val r105 = listOf(Rule.AT_60D, Rule.AT_1F8, Rule.NOW).map { runs(it, { s -> smooth(105.0, 5.0, 5, s) }, line110) }
        val r100 = listOf(Rule.AT_60D, Rule.AT_1F8, Rule.NOW).map { runs(it, { s -> smooth(100.0, 8.0, 5, s) }, line110) }
        val r140 = listOf(Rule.AT_60D, Rule.AT_1F8, Rule.NOW).map { runs(it, { s -> uniform(140, 180, s) }, line110.copy(highStill = 160)) }
        val r52 = listOf(Rule.AT_60D, Rule.AT_1F8, Rule.NOW).map { runs(it, { s -> smooth(52.0, 3.0, 5, s) }, AlertCfg(on = true, highStill = 999, floor = 50, zone = 0), low = true) }
        println("c182 path-C runs of 100 alerting, 60d223ee / 1f8d3a0d / now: 105+-5 at 110 $r105, 100+-8 at 110 $r100, 140-180 at 160 $r140, 52+-3 at a floor of 50 $r52")
        assertTrue("the finding: 1f8d3a0d above 60d223ee $r105 $r100", r105[1] > r105[0] && r100[1] > r100[0])
        assertTrue("105 +-5: $r105", r105[2] <= r105[0])
        assertTrue("100 +-8: $r100", r100[2] <= r100[0])
    }

    /** ...and every mostly-over (under) rhythm still alerts in every run there, as at every regular tick (R60_R10CTest). */
    @Test fun c182OnPathCsIrregularTickTheMustAlertRhythmsAlertInEveryRun() {
        val gapped: (List<Int>) -> List<Int?> = { t -> t.mapIndexed { s, b -> if (s % 100 in 50..52) null else b } }
        for (seed in 1L..100L) {
            val tk = pathC(seed)
            assertTrue("155-195 at 160, seed $seed", banded(line110.copy(highStill = 160), Rule.NOW, uniform(155, 195, seed), tk).highs.isNotEmpty())
            assertTrue("AF-like 150 sd 25, seed $seed", banded(line110, Rule.NOW, smooth(150.0, 25.0, 3, seed), tk).highs.isNotEmpty())
            assertTrue("flat 150, 3-s gap per 100 s, seed $seed", banded(line110, Rule.NOW, gapped(List(half) { 150 }), tk).highs.isNotEmpty())
            assertTrue("37 under 40, seed $seed", banded(floor40, Rule.NOW, List(half) { 37 }, tk).lows.isNotEmpty())
        }
    }

    /** Recording, the band silent 5 min (the 60-s wake alarm ticks with no reading), then 37 again: not on the 4th second. */
    @Test fun c182TheBandSilenceVariantDoesNotAlertBefore9Seconds() {
        val band = List(30) { 37 } + List<Int?>(300) { null } + List(120) { 37 }
        val ticks = BooleanArray(band.size) { s -> s < 30 || s >= 330 || s % 60 == 0 }
        val was = banded(floor40, Rule.AT_1F8, band, ticks).lows
        val old = banded(floor40, Rule.AT_60D, band, ticks).lows
        val now = banded(floor40, Rule.NOW, band, ticks).lows
        println("c182 band silence: low alert, seconds after the band came back: 60d223ee ${old.map { it - 330 }}, 1f8d3a0d ${was.map { it - 330 }}, now ${now.map { it - 330 }}")
        assertEquals("the finding: 4 s after", listOf(334L), was)
        assertTrue("now: $now", now.size == 1 && now[0] - 330 >= 9)
    }

    /** C-182 changes nothing at a 1-s or a 2-s tick: 40 seeded 2-h traces, the same alerts as 1f8d3a0d with P-131's line. */
    @Test fun c182AtA1sAnd2sTickTheAlertsAre1f8d3a0dsWithP131() {
        val cfg = AlertCfg(on = true, highStill = 110, floor = 55, zone = 0)
        var alerts = 0
        for (seed in 1L..40L) {
            val r = Random(seed)
            val n = 2 * 3600
            val band = arrayOfNulls<Int>(n)
            val steps = BooleanArray(n)
            val asleep = BooleanArray(n)
            var i = 0
            while (i < n) {
                val len = 60 + r.nextInt(840)
                val mid = listOf(36, 45, 52, 58, 70, 100, 106, 112, 125, 150, 170)[r.nextInt(11)]
                val sd = listOf(2, 5, 12, 20)[r.nextInt(4)]
                val mv = r.nextInt(5) == 0
                val sl = r.nextInt(5) == 0
                for (k in i until minOf(n, i + len)) { band[k] = (mid + r.nextGaussian() * sd).roundToInt(); steps[k] = mv; asleep[k] = sl }
                i += len
            }
            var k = 0
            while (k < n) { if (r.nextInt(60) == 0) { val g = 1 + r.nextInt(8); for (j in k until minOf(n, k + g)) band[j] = null; k += g } else k++ }
            for (c in listOf(1, 2)) {
                val was = banded(cfg, Rule.AT_1F8_WITH_P131, band.toList(), every(c, n), steps, asleep)
                val now = banded(cfg, Rule.NOW, band.toList(), every(c, n), steps, asleep)
                assertEquals("seed $seed every $c s: high", was.highs, now.highs)
                assertEquals("seed $seed every $c s: low", was.lows, now.lows)
                alerts += now.highs.size + now.lows.size
            }
        }
        assertTrue("the traces alert at all ($alerts)", alerts > 80)
    }
}
