package app.small.airlive

import android.hardware.Sensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 4.12 fork M: range-of-motion angles, the stair power test and the walk-to-run plan, on made-up values. */
class MeasureTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 12, 6)
    private val t0: Long = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()

    /** A test's environment with a clock the test moves. */
    private class Clock(var t: Long)

    // ---------------------------------------------------------------- Q6

    /** Gravity tilted by [deg] degrees about the phone's x axis. */
    private fun g(deg: Double, jitter: Double = 0.0): FloatArray {
        val r = Math.toRadians(deg)
        return floatArrayOf(jitter.toFloat(), (9.81 * sin(r)).toFloat(), (9.81 * cos(r)).toFloat())
    }

    @Test fun anglesFromMadeUpVectors() {
        assertEquals(90.0, Rom.angle(doubleArrayOf(0.0, 0.0, 9.81), doubleArrayOf(9.81, 0.0, 0.0)), 1e-9)
        assertEquals(45.0, Rom.angle(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 1.0, 1.0)), 1e-9)
        assertEquals(0.0, Rom.angle(doubleArrayOf(1.0, 2.0, 3.0), doubleArrayOf(2.0, 4.0, 6.0)), 1e-6)
        assertEquals(180.0, Rom.angle(doubleArrayOf(0.0, 0.0, 9.81), doubleArrayOf(0.0, 0.0, -9.81)), 1e-9)
        // the size of the vectors does not matter, only their directions
        assertEquals(60.0, Rom.angle(doubleArrayOf(0.0, 0.0, 0.5), doubleArrayOf(0.0, 9.0 * sin(PI / 3), 9.0 * cos(PI / 3))), 1e-9)
        assertEquals(34.6, Rom.round1(34.56), 1e-9)
    }

    private fun samples(from: Double, to: Double, hz: Double = 16.0, at: (Double) -> Double, jitter: (Int) -> Double = { 0.0 }): List<RomSample> {
        val out = ArrayList<RomSample>()
        var i = 0
        var s = from
        while (s <= to + 1e-9) {
            val v = g(at(s), jitter(i))
            out += RomSample(s, v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
            i++; s = from + i / hz
        }
        return out
    }

    @Test fun stillDetectionNeedsTwoSecondsInsideTheBound() {
        // 2.1 s held at 20 degrees with a small jitter: still, at 20 degrees
        val held = samples(0.0, 2.1, at = { 20.0 }, jitter = { if (it % 2 == 0) 0.02 else -0.02 })
        val v = Rom.still(held)
        assertNotNull(v)
        assertEquals(20.0, Rom.angle(v!!, doubleArrayOf(0.0, 0.0, 1.0)), 0.05)
        // only 1.5 s of readings: not yet
        assertNull(Rom.still(samples(0.0, 1.5, at = { 20.0 })))
        // one reading 3 degrees off inside the window: not still
        assertNull(Rom.still(held.mapIndexed { i, x -> if (i == 20) samples(0.0, 0.0, at = { 23.0 }).first().copy(s = x.s) else x }))
        // a slow drift of 2 degrees a second: not still
        assertNull(Rom.still(samples(0.0, 2.5, at = { 10.0 + 2.0 * it })))
        // fewer than 5 readings: not still
        assertNull(Rom.still(samples(0.0, 2.0, hz = 1.5, at = { 20.0 })))
        // the hold bar: still for the last second after a move
        val moveThenHold = samples(0.0, 3.0, at = { if (it < 2.0) 0.0 else 20.0 })
        assertEquals(1.0, Rom.stillFor(moveThenHold), 0.07)
    }

    @Test fun theLowPassFindsGravityUnderShaking() {
        val lp = Rom.LowPass()
        var out = lp.feed(0.0, doubleArrayOf(9.81, 0.0, 0.0))
        // gravity turns to z: after 0.2 s still far off, after 3 s within a degree
        var s = 0.0
        while (s < 0.2) { s += 1 / 16.0; out = lp.feed(s, doubleArrayOf(0.0, 0.0, 9.81)) }
        assertTrue(Rom.angle(out, doubleArrayOf(0.0, 0.0, 1.0)) > 30.0)
        while (s < 3.0) { s += 1 / 16.0; out = lp.feed(s, doubleArrayOf(0.3 * sin(2 * PI * 3 * s), 0.0, 9.81)) }
        assertTrue(Rom.angle(out, doubleArrayOf(0.0, 0.0, 1.0)) < 1.0)
    }

    /** Feeds a whole angle test: [startS] still at 0 degrees, a turn to [end] degrees over 2 s, then [holdS] still there. */
    private fun runRom(env: LabEnv, c: Clock, arg: String, end: Double, startS: Double = 2.5, holdS: Double = 3.5, shake: Double = 0.0): RomTest {
        val t = RomTest(env, arg)
        t.start(c.t)
        val type = t.sensors[0]
        var i = 0
        val total = startS + 2.0 + holdS
        var s = 0.0
        var lastTick = 0
        while (s <= total && !t.done) {
            val a = when { s < startS -> 0.0; s < startS + 2.0 -> end * (s - startS) / 2.0; else -> end }
            t.onSensor(type, (s * 1e9).toLong() + 1_000_000_000L, g(a, shake * sin(2 * PI * 3 * s)))
            i++; s = i / 16.0
            if (s.toInt() > lastTick) { lastTick = s.toInt(); c.t += 1000; t.onTick(c.t) }
        }
        return t
    }

    @Test fun anAngleTestKeepsTheAngleBetweenTheTwoHolds() {
        val c = Clock(t0)
        val env = LabEnv(ui = { UiState() }, now = { c.t })
        val t = runRom(env, c, "ankle.left", 35.0)
        assertTrue(t.done)
        val v = t.view()
        assertEquals(RomPhase.DONE, v.phase)
        assertEquals(35.0, v.angle!!, 0.2)
        assertTrue(v.gravity)
        assertEquals(Sensor.TYPE_GRAVITY, t.sensors[0])
        val r = t.results().single()
        assertEquals("lab.rom.ankle.left", r.key)
        assertEquals(v.angle!!, r.value, 1e-9)
        assertTrue(r.extra.contains("gravity sensor"))
    }

    @Test fun withoutAGravitySensorTheSmoothedMotionSensorMeasures() {
        val c = Clock(t0)
        val env = LabEnv(ui = { UiState(lab = LabUi(sensorTypes = setOf(Sensor.TYPE_ACCELEROMETER))) }, now = { c.t })
        val t = runRom(env, c, "shoulder.right", 80.0, holdS = 4.5, shake = 0.3)
        assertEquals(Sensor.TYPE_ACCELEROMETER, t.sensors[0])
        val v = t.view()
        assertFalse(v.gravity)
        assertEquals(80.0, v.angle!!, 0.6)
        assertEquals("lab.rom.shoulder.right", t.results().single().key)
    }

    @Test fun anAngleTestWithNoEndHoldKeepsNothing() {
        val c = Clock(t0)
        val t = RomTest(LabEnv(ui = { UiState() }, now = { c.t }), "forward.left")
        t.start(c.t)
        // held still for the start, then never still again (a slow swing) for over a minute
        var i = 0
        while (!t.done && i < 16 * 70) {
            val s = i / 16.0
            val a = if (s < 2.5) 0.0 else 30.0 + 20.0 * sin(s)
            t.onSensor(Sensor.TYPE_GRAVITY, (s * 1e9).toLong() + 1, g(a))
            if (i % 16 == 0) { c.t = t0 + i / 16 * 1000L; t.onTick(c.t) }
            i++
        }
        assertTrue(t.done)
        assertNull(t.view().angle)
        assertNotNull(t.view().problem)
        assertTrue(t.results().isEmpty())
        // forward bend has no side
        assertNull(t.view().side)
        // stopped at the start hold: nothing kept
        val u = RomTest(LabEnv(ui = { UiState() }, now = { c.t }), "leg.right")
        u.start(c.t); u.stop(c.t + 500)
        assertTrue(u.done)
        assertTrue(u.results().isEmpty())
    }

    @Test fun keysNamesAndTheMonthTable() {
        assertEquals(7, Rom.KEYS.size)
        assertEquals("lab.rom.forward", Rom.key("forward", null))
        assertEquals("Ankle bend, left", Rom.name("lab.rom.ankle.left"))
        assertEquals("Forward bend", Rom.name("lab.rom.forward"))
        fun at(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val ankle = Rom.move("ankle")
        val rs = listOf(
            LabResult(at(2026, 4, 3), "lab.rom.ankle.left", 30.0),
            LabResult(at(2026, 6, 3), "lab.rom.ankle.left", 31.0), LabResult(at(2026, 6, 3) + 60_000, "lab.rom.ankle.right", 28.0),
            LabResult(at(2026, 7, 3), "lab.rom.ankle.left", 32.0), LabResult(at(2026, 8, 3), "lab.rom.ankle.left", 32.5),
            LabResult(at(2026, 9, 3), "lab.rom.ankle.right", 30.0), LabResult(at(2026, 10, 3), "lab.rom.ankle.left", 33.0),
            LabResult(at(2026, 12, 1), "lab.rom.ankle.left", 33.5), LabResult(at(2026, 12, 5), "lab.rom.ankle.left", 34.5),
            LabResult(at(2026, 12, 5) + 60_000, "lab.rom.ankle.right", 31.0),
            LabResult(at(2026, 12, 5), "lab.rom.shoulder.left", 150.0), LabResult(at(2026, 12, 5), "lab.rom.forward", 60.0),
        )
        val t = Rom.months(rs, zone, ankle)
        // the last 6 months with a result, newest first (April drops out)
        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2026, 10), YearMonth.of(2026, 9), YearMonth.of(2026, 8), YearMonth.of(2026, 7), YearMonth.of(2026, 6)), t.map { it.month })
        assertEquals(34.5, t[0].left!!, 1e-9)
        assertEquals(31.0, t[0].right!!, 1e-9)
        assertEquals(3.5, t[0].gap!!, 1e-9)
        assertNull(t[1].right)
        assertNull(t[1].gap)
        assertNull(t[2].left)
        // a movement with no side: one column
        val f = Rom.months(rs, zone, Rom.move("forward"))
        assertEquals(1, f.size)
        assertEquals(60.0, f[0].left!!, 1e-9)
        assertNull(f[0].right)
        // the day's value of an angle is the day's best
        val d = LabMetrics.byDay(listOf(LabResult(at(2026, 12, 5), "lab.rom.leg.left", 70.0), LabResult(at(2026, 12, 5) + 1000, "lab.rom.leg.left", 66.0)), zone)
        assertEquals(70.0, d[LocalDate.of(2026, 12, 5)]!!["lab.rom.leg.left"]!!, 1e-9)
    }

    // ---------------------------------------------------------------- Q7

    @Test fun heightFromPressuresAndPower() {
        assertEquals(0.0, Stairs.alt(1013.25), 1e-9)
        val h = Stairs.height(1000.0, 999.0)
        assertTrue(h in 8.3..8.5)
        // the reference cancels: one hPa less is about the same height whatever the day's pressure
        assertEquals(h, Stairs.height(1010.0, 1009.0), 0.15)
        // going down is negative
        assertTrue(Stairs.height(999.0, 1000.0) < 0)
        assertEquals(70 * 9.81 * 9.0 / 12.0, Stairs.power(70.0, 9.0, 12.0)!!, 1e-9)
        assertNull(Stairs.power(70.0, 9.0, 0.0))
        assertEquals(8.5, Stairs.stepsHeight(50, 17.0), 1e-9)
        assertEquals(1000.0, Stairs.median(listOf(1L to 1000.02, 2L to 999.98, 3L to 1000.0, 9L to 900.0), 0, 5)!!, 1e-9)
    }

    @Test fun theDropWindowIsFiftyFiveToSixtyFiveSecondsAfterTheTop() {
        val top = 100_000L
        val reads = listOf(
            top - 5_000 to 140, top + 10_000 to 158, top + 31_000 to 170, // the last one is after the 30 s: not the peak
            top + 50_000 to 130, top + 55_000 to 124, top + 60_000 to 120, top + 65_000 to 116, top + 70_000 to 100,
        )
        assertEquals(158, Stairs.peak(reads, top - 15_000, top + Stairs.PEAK_AFTER_MS))
        assertEquals(120.0, Stairs.dropBase(reads, top)!!, 1e-9)
        assertNull(Stairs.dropBase(listOf(top + 50_000 to 130, top + 66_000 to 120), top))
    }

    private fun stairEnv(c: Clock, ui: UiState) = LabEnv(ui = { ui }, now = { c.t })

    /** A stair test: 3 s count, [climbS] climbing, the top at [topHpa]; the band's beats when [band]. */
    private fun runStairs(ui: UiState, arg: String, topHpa: Double = 999.0, climbS: Int = 15, band: Boolean = true, stopAt: Long? = null): StairTest {
        val c = Clock(t0)
        val t = StairTest(stairEnv(c, ui), arg)
        t.start(c.t)
        val goT = t0 + 3000
        var top: Long? = null
        var ms = 0L
        while (!t.done && ms < 200_000) {
            ms += 200
            c.t = t0 + ms
            if (stopAt != null && ms == stopAt) { t.stop(c.t); break }
            // the pressure: the bottom with a small jitter, falling while climbing, the top after
            val p = when {
                c.t < goT -> 1000.0 + if ((ms / 200) % 2 == 0L) 0.02 else -0.02
                top == null -> 1000.0 - (1000.0 - topHpa) * (c.t - goT) / (climbS * 1000.0)
                else -> topHpa
            }
            if (t.sensors.isNotEmpty()) t.onSensor(Sensor.TYPE_PRESSURE, c.t * 1_000_000L, floatArrayOf(p.toFloat()))
            if (band && ms % 1000 == 0L) {
                val tt = top
                val bpm = when {
                    tt == null -> 90 + ((c.t - t0) / 1000).toInt() * 4
                    c.t - tt < 10_000 -> 160
                    else -> 150 - ((c.t - tt) / 1000).toInt() / 2
                }
                t.onBpm(c.t, bpm.coerceAtMost(165), emptyList())
            }
            if (ms % 1000 == 0L) t.onTick(c.t)
            if (top == null && c.t == goT + climbS * 1000L) { t.act("top"); top = c.t }
        }
        return t
    }

    @Test fun stairPowerFromThePressureWithTheBandsPeakAndDrop() {
        val ui = UiState(connected = true, bpm = 88)
        val t = runStairs(ui, Stairs.arg(70.0, null, null))
        assertTrue(t.done)
        val r = t.view()
        assertNull(r.problem)
        assertTrue(r.fromPressure)
        val h = Rom.round1(Stairs.height(1000.0, 999.0))
        assertEquals(h, r.heightM!!, 1e-9)
        assertEquals(15.0, r.climbS, 1e-9)
        assertEquals(70 * 9.81 * h / 15.0, r.watts!!, 1e-6)
        // the climb's last reading (162) is the highest of the climb and the 30 s after
        assertEquals(162, r.peak)
        // the drop: the peak minus the average of the readings 55 to 65 s after the top
        val base = (55..65).map { 150 - it / 2 }.average()
        assertEquals(162 - base, r.drop!!, 1e-9)
        assertNull(r.note)
        val kept = t.results().single()
        assertEquals(Stairs.KEY, kept.key)
        assertEquals(Math.round(70 * 9.81 * h / 15.0).toDouble(), kept.value, 1e-9)
        assertTrue(kept.extra.contains("from air pressure"))
        assertTrue(kept.extra.contains("peak 162 bpm"))
    }

    @Test fun withoutTheBandPowerOnlyAndTheTestEndsAtTheTop() {
        val t = runStairs(UiState(), Stairs.arg(70.0, null, null), band = false)
        assertTrue(t.done)
        val r = t.view()
        assertNull(r.peak)
        assertNull(r.drop)
        assertEquals(2, r.afterTotal)
        assertTrue(r.note!!.startsWith("No band"))
        assertEquals(1, t.results().size)
    }

    @Test fun withoutAPressureSensorTheTypedStepsGiveTheHeight() {
        val ui = UiState(lab = LabUi(sensorTypes = setOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GRAVITY)))
        val t = runStairs(ui, Stairs.arg(70.0, 50, 17.0), band = false)
        assertEquals(0, t.sensors.size)
        val r = t.view()
        assertFalse(r.fromPressure)
        assertEquals(8.5, r.heightM!!, 1e-9)
        assertTrue(t.results().single().extra.contains("from 50 steps"))
    }

    @Test fun underThreeMetresIsTooLittleToTime() {
        val t = runStairs(UiState(), Stairs.arg(70.0, null, null), topHpa = 999.7, band = false)
        assertTrue(t.done)
        assertTrue(t.view().problem!!.startsWith("Too little height to time"))
        assertNull(t.view().watts)
        assertTrue(t.results().isEmpty())
        // stopped before the top: nothing kept
        val s = runStairs(UiState(), Stairs.arg(70.0, null, null), stopAt = 8_000)
        assertEquals("Stopped before the top: nothing kept.", s.view().problem)
        assertTrue(s.results().isEmpty())
        // stopped in the minute after the top: kept, without the drop
        val m = runStairs(UiState(connected = true, bpm = 88), Stairs.arg(70.0, null, null), stopAt = 3_000 + 15_000 + 40_000)
        assertNull(m.view().drop)
        assertEquals("Stopped before the minute after the top ended: no drop.", m.view().note)
        assertEquals(1, m.results().size)
    }

    @Test fun theWeightIsTheNewerOfTheWeighInAndTheTypedOne() {
        val scale = listOf(ScaleWeighIn(t0 - 86_400_000L, 71.0, false), ScaleWeighIn(t0 - 3 * 86_400_000L, 72.0, true))
        val burn = listOf(Weigh(day.minusDays(2), 73.0, true, null))
        assertEquals(71.0 to (t0 - 86_400_000L), Stairs.newestKg(scale, burn, zone))
        assertEquals(73.0, Stairs.newestKg(emptyList(), burn, zone)!!.first, 1e-9)
        assertNull(Stairs.newestKg(emptyList(), emptyList(), zone))
        assertEquals(69.5 to 123L, Stairs.typedKg("69.5@123"))
        assertNull(Stairs.typedKg("12@123"))
        assertNull(Stairs.typedKg("abc"))
        assertEquals(69.5, Stairs.kgFor(71.0 to 100L, 69.5 to 200L)!!.first, 1e-9)
        assertEquals(71.0, Stairs.kgFor(71.0 to 300L, 69.5 to 200L)!!.first, 1e-9)
        val a = Stairs.parseArg(Stairs.arg(72.5, 40, 18.0))
        assertEquals(72.5, a.kg!!, 1e-9); assertEquals(40, a.steps); assertEquals(18.0, a.cm, 1e-9)
        assertEquals(Stairs.STEP_CM, Stairs.parseArg("kg=70.0").cm, 1e-9)
    }

    // ---------------------------------------------------------------- S7

    @Test fun thePlanTableRisesToThirtyMinutesOfRunning() {
        val runMin = (1..8).map { WalkToRun.running(WalkToRun.week(it)) / 60 }
        assertEquals(listOf(8, 9, 12, 16, 18, 20, 25, 30), runMin)
        for (i in 1 until runMin.size) assertTrue(runMin[i] > runMin[i - 1])
        assertEquals(listOf(30, 31, 34, 34, 34, 34, 35, 40), (1..8).map { WalkToRun.total(WalkToRun.week(it)) / 60 })
        val w1 = WalkToRun.week(1)
        assertEquals(WalkBlock(false, 300), w1.first())
        assertEquals(WalkBlock(false, 300), w1.last())
        assertEquals(18, w1.size)
        assertEquals(WalkBlock(true, 60), w1[1])
        assertEquals(WalkBlock(false, 90), w1[2])
        assertEquals(listOf(WalkBlock(false, 300), WalkBlock(true, 1800), WalkBlock(false, 300)), WalkToRun.week(8))
        assertEquals("5 min walk, 8 × (1 min run / 1 min 30 s walk), 5 min walk", WalkToRun.describe(1))
        assertEquals("5 min walk, 30 min run, 5 min walk", WalkToRun.describe(8))
        // the walks judged: each walk straight after a run (week 1's cool-down follows a walk; week 8's follows the run)
        assertEquals(8, WalkToRun.judged(w1).size)
        assertEquals(listOf(2), WalkToRun.judged(WalkToRun.week(8)))
        assertEquals(1 to 59, WalkToRun.at(w1, 301))
        assertNull(WalkToRun.at(w1, WalkToRun.total(w1)))
        // the line is the first bpm of zone 3
        val z = Zones.of(40, 58)!!
        assertEquals(z.bounds[2], WalkToRun.line(z))
        assertEquals(3, z.zoneOf(WalkToRun.line(z)!!))
        assertEquals(2, z.zoneOf(WalkToRun.line(z)!! - 1))
        assertNull(WalkToRun.line(null))
    }

    @Test fun cameBackNeedsAFifteenSecondAverageUnderTheLineInsideTheWalk() {
        val from = 1_000_000L
        val to = from + 90_000
        // 150 for 20 s then 125: the window (t − 15 s, t] first averages under 143 at 24 s
        val reads = (0 until 90).map { s -> from + s * 1000L + 500 to if (s < 20) 150 else 125 }
        val w = WalkToRun.cameBack(reads, from, to, 143, 2)
        assertEquals(true, w.came)
        assertEquals(24, w.atS)
        assertEquals(125.0, w.low!!, 1e-9)
        assertEquals(2, w.block)
        // never under: not back, with the lowest average said
        val high = WalkToRun.cameBack((0 until 90).map { s -> from + s * 1000L to 145 }, from, to, 143)
        assertEquals(false, high.came)
        assertEquals(145.0, high.low!!, 1e-9)
        // a reading every 3 s: 5 in a window, under 8: not known
        val sparse = WalkToRun.cameBack((0 until 90 step 3).map { s -> from + s * 1000L to 120 }, from, to, 143)
        assertNull(sparse.came)
        assertNull(sparse.low)
        // a gap in the middle: the windows across it are left out, it came back after the gap
        val gap = (0 until 90).filter { it !in 25..55 }.map { s -> from + s * 1000L + 500 to if (s < 40) 150 else 120 }
        val g = WalkToRun.cameBack(gap, from, to, 143)
        assertEquals(true, g.came)
        assertTrue(g.atS!! > 55)
        // readings before the walk or after it do not count
        val outside = listOf(from - 5_000 to 100, from - 1 to 100) + (0 until 90).map { s -> from + s * 1000L to 150 } + listOf(to to 100, to + 1000 to 100)
        assertEquals(false, WalkToRun.cameBack(outside, from, to, 143).came)
        // under 15 s in: no window yet
        assertNull(WalkToRun.cameBack((0 until 14).map { s -> from + s * 1000L to 100 }, from, to, 143).came)
    }

    private fun backs(vararg c: Boolean?) = c.mapIndexed { i, x -> WalkBack(i, x) }

    @Test fun aSessionPassesWithTwoOfEveryThreeWalksBack() {
        assertEquals(WalkVerdict.PASS, WalkToRun.verdict(backs(true, true, true, true, true, true, false, false)))
        assertEquals(WalkVerdict.REPEAT, WalkToRun.verdict(backs(true, true, true, true, true, false, false, false)))
        assertEquals(WalkVerdict.PASS, WalkToRun.verdict(backs(true, false, true)))
        assertEquals(WalkVerdict.REPEAT, WalkToRun.verdict(backs(true, false, false)))
        assertEquals(WalkVerdict.PASS, WalkToRun.verdict(backs(true)))
        assertEquals(WalkVerdict.REPEAT, WalkToRun.verdict(backs(false)))
        // walks with no reading are left out ...
        assertEquals(WalkVerdict.PASS, WalkToRun.verdict(backs(true, true, null, false)))
        // ... unless they are more than half
        assertEquals(WalkVerdict.NOT_JUDGED, WalkToRun.verdict(backs(true, null, null, null)))
        assertEquals(WalkVerdict.NOT_JUDGED, WalkToRun.verdict(backs(null)))
        assertEquals(WalkVerdict.NOT_JUDGED, WalkToRun.verdict(emptyList()))
    }

    @Test fun theWeekMovesUpAfterItsThirdPassedSessionElseRepeats() {
        var p = WalkPlan(week = 3)
        p = WalkToRun.next(p, WalkVerdict.PASS); assertEquals(WalkPlan(3, 1), p)
        p = WalkToRun.next(p, WalkVerdict.PASS); assertEquals(WalkPlan(3, 2), p)
        assertEquals(WalkPlan(3, 0), WalkToRun.next(p, WalkVerdict.REPEAT))
        assertEquals(p, WalkToRun.next(p, WalkVerdict.NOT_JUDGED))
        assertEquals(p, WalkToRun.next(p, WalkVerdict.STOPPED))
        p = WalkToRun.next(p, WalkVerdict.PASS); assertEquals(WalkPlan(4, 0), p)
        assertEquals(1, p.nextN)
        // week 8's third pass finishes the plan; later sessions change nothing
        val last = WalkToRun.next(WalkPlan(8, 2), WalkVerdict.PASS)
        assertTrue(last.done)
        assertEquals(8, last.week)
        assertEquals(8, last.nextWeek)
        assertEquals(last, WalkToRun.next(last, WalkVerdict.REPEAT))
    }

    @Test fun callOutsComeAtEachChangeOnce() {
        val w = WalkToRun.week(1)
        assertNull(WalkToRun.due(w, 0, 299))
        assertEquals(1, WalkToRun.due(w, 0, 300))
        assertNull(WalkToRun.due(w, 1, 359))
        assertEquals(2, WalkToRun.due(w, 1, 360))
        // a late tick calls only the block running now
        assertEquals(WalkToRun.at(w, 700)!!.first, WalkToRun.due(w, 2, 700))
        assertEquals(w.size, WalkToRun.due(w, w.size - 1, WalkToRun.total(w)))
        assertNull(WalkToRun.due(w, w.size, WalkToRun.total(w)))
        assertEquals("Walk 5 minutes to warm up.", WalkToRun.callLine(w, 0))
        assertEquals("Run, 1 minute.", WalkToRun.callLine(w, 1))
        assertEquals("Walk, 1 minute 30.", WalkToRun.callLine(w, 2))
        assertEquals("Walk 5 minutes to cool down.", WalkToRun.callLine(w, w.lastIndex))
        assertEquals("Session done.", WalkToRun.callLine(w, w.size))
    }

    private class Session(val test: WalkRunTest, val calls: List<Pair<Int, String>>, val ended: List<WalkSession>, val buzzes: Int)

    /** A whole session of [plan]'s next week: run blocks at 150, the warm-up at 100, walks by [walkBpm] (seconds into the walk). */
    private fun session(plan: WalkPlan, stopAt: Int? = null, dist: ((Int) -> Double)? = null, walkBpm: (Int) -> Int?): Session {
        val c = Clock(t0)
        var sec = 0
        val calls = ArrayList<Pair<Int, String>>()
        val ended = ArrayList<WalkSession>()
        var buzz = 0
        val ui = {
            UiState(
                age = 40, restLatest = 58 to day, connected = true, bpm = 120, recording = dist != null,
                trackStats = dist?.let { TrackStats(it(sec), sec.toLong(), sec.toLong(), 0.0, null, null, null, emptyList(), null, null, emptyList(), null, 0.0, null) },
                out = OutUi(measure = MeasureUi(ready = true, walk = plan)),
            )
        }
        val env = LabEnv(ui = ui, now = { c.t }, buzz = { buzz++ })
        val t = WalkRunTest(env, voice = { calls += sec to it }, onEnd = { ended += it })
        t.start(c.t)
        val blocks = WalkToRun.week(plan.nextWeek)
        for (s in 0 until WalkToRun.total(blocks)) {
            if (stopAt != null && s == stopAt) { t.stop(c.t); break }
            val (i, left) = WalkToRun.at(blocks, s)!!
            val b = blocks[i]
            val bpm = when { b.run -> 150; i == 0 -> 100; else -> walkBpm(b.secs - left) }
            bpm?.let { t.onBpm(t0 + s * 1000L + 500, it, emptyList()) }
            sec = s + 1
            c.t = t0 + (s + 1) * 1000L
            t.onTick(c.t)
        }
        return Session(t, calls, ended, buzz)
    }

    @Test fun aSessionWhoseWalksComeBackPassesAndCountsTowardsTheWeek() {
        val x = session(WalkPlan(week = 1, passed = 1)) { into -> if (into < 20) 150 else 125 }
        assertTrue(x.test.done)
        // one call at the start, one at each of the 17 changes, one at the end
        assertEquals(19, x.calls.size)
        assertEquals(0 to "Walk 5 minutes to warm up.", x.calls[0])
        assertEquals(300 to "Run, 1 minute.", x.calls[1])
        assertEquals(360 to "Walk, 1 minute 30.", x.calls[2])
        assertEquals(1800 to "Session done.", x.calls.last())
        assertEquals(19, x.buzzes)
        val v = x.test.view()
        assertEquals(WalkVerdict.PASS, v.verdict)
        assertEquals(8, v.walks.size)
        assertTrue(v.walks.all { it.came == true && it.atS == 24 })
        assertEquals(1, v.weekAfter)
        val kept = x.test.results().single()
        assertEquals(WalkToRun.KEY, kept.key)
        assertEquals(1.0, kept.value, 1e-9)
        assertTrue(kept.extra.contains("8 of 8 walks came back under 143 bpm"))
        assertEquals(1, x.ended.size)
        assertEquals(WalkPlan(1, 2), WalkToRun.next(WalkPlan(1, 1), x.ended.single().verdict))
        // results are kept once and the session handed on once
        x.test.results()
        assertEquals(1, x.ended.size)
    }

    @Test fun aSessionWhoseWalksStayHighRepeatsTheWeek() {
        val x = session(WalkPlan(week = 3, passed = 2)) { 150 }
        val v = x.test.view()
        assertEquals(WalkVerdict.REPEAT, v.verdict)
        assertEquals(3, v.weekAfter)
        // the session is handed on when its results are taken (Lab does that once, as the test ends)
        assertEquals(3.0, x.test.results().single().value, 1e-9)
        val s = x.ended.single()
        assertEquals(3, s.week)
        assertEquals(3, s.n)
        assertEquals("Repeat week 3: your heart did not get under 143 bpm in 6 of 6 walks", WalkToRun.why(s))
        assertEquals(WalkPlan(3, 0), WalkToRun.next(WalkPlan(3, 2), s.verdict))
    }

    @Test fun theThirdPassedSessionMovesUpAndAGapLeftSessionIsNotJudged() {
        val up = session(WalkPlan(week = 7, passed = 2)) { into -> if (into < 30) 150 else 120 }
        assertEquals(WalkVerdict.PASS, up.test.view().verdict)
        assertEquals(8, up.test.view().weekAfter)
        assertEquals(8.0, up.test.results().single().value, 1e-9)
        // the band dropped out in every walk: not judged, nothing kept, the session still in the history
        val gaps = session(WalkPlan(week = 2)) { null }
        assertEquals(WalkVerdict.NOT_JUDGED, gaps.test.view().verdict)
        assertTrue(gaps.test.results().isEmpty())
        assertEquals(1, gaps.ended.size)
        assertTrue(WalkToRun.why(gaps.ended.single()).startsWith("Not judged"))
    }

    @Test fun aStoppedSessionIsKeptButNotJudgedAndTheRecordingsDistanceShows() {
        val x = session(WalkPlan(week = 1), stopAt = 600, dist = { s -> 1000.0 + s * 2.0 }) { 125 }
        assertTrue(x.test.done)
        val v = x.test.view()
        assertEquals(WalkVerdict.STOPPED, v.verdict)
        // the distance counts from the session's start, not the recording's
        assertEquals(600 * 2.0 - 0.0, v.distM!!, 2.5)
        assertTrue(x.test.results().isEmpty())
        val s = x.ended.single()
        assertEquals(WalkVerdict.STOPPED, s.verdict)
        assertEquals("Stopped after 10:00: not judged", WalkToRun.why(s))
        assertTrue(x.test.keepAlive)
    }

    @Test fun thePlanFileRoundTrips() {
        val s1 = WalkSession(t0, 2, 1, 1860, WalkVerdict.PASS, listOf(WalkBack(2, true, 31, 128.5), WalkBack(4, null), WalkBack(6, false, null, 147.25)), 143, 3120.5, 2)
        val s2 = WalkSession(t0 + 86_400_000L, 2, 2, 600, WalkVerdict.STOPPED, emptyList(), null, null, 2)
        val p = WalkPlan(2, 1, false, listOf(s1, s2))
        assertEquals(p, WalkToRun.parse(WalkToRun.toJson(p)))
        assertEquals(WalkPlan(8, 3, true), WalkToRun.parse(WalkToRun.toJson(WalkPlan(8, 3, true))))
        assertNull(WalkToRun.parse("not json"))
        // a record keeps the session and applies the rule
        val r = WalkToRun.record(WalkPlan(2, 1), s1)
        assertEquals(2, r.passed)
        assertEquals(listOf(s1), r.sessions)
    }

    // ---------------------------------------------------------------- registry

    @Test fun theTestsAreRegisteredWithTheirNumbers() {
        val e = LabEnv()
        assertTrue(MeasureTests.create("rom", e, "ankle.left") is RomTest)
        assertTrue(MeasureTests.create("stairs", e, "") is StairTest)
        assertTrue(MeasureTests.create("walkrun", e, "") is WalkRunTest)
        assertNull(MeasureTests.create("other", e, ""))
        assertEquals(setOf("rom", "stairs", "walkrun"), MeasureTests.IDS)
        assertEquals(setOf("walkrun"), MeasureTests.BAND)
        assertTrue("walkrun" in LabTests.BAND)
        assertTrue(LabKinds.strength.map { it.id }.containsAll(MeasureTests.IDS))
        for (k in MeasureTests.KINDS) k.key?.let { assertNotNull(it, LabMetrics.byKey[it]) }
        for (k in Rom.KEYS) assertNotNull(k, LabMetrics.byKey[k])
        assertTrue(MeasureMetrics.BEST_HIGH.containsAll(Rom.KEYS + Stairs.KEY))
        // the history's value words
        assertEquals("4 of 8", labValue(LabResult(0L, WalkToRun.KEY, 4.0)))
        assertEquals("412 W", labValue(LabResult(0L, Stairs.KEY, 412.0)))
        // every number has its trust lines
        for (k in Rom.KEYS) assertNotNull(k, Explain.seriesNum(LabMetrics.byKey.getValue(k)))
        assertTrue(MeasureText.PRIVACY.contains("private storage"))
        assertFalse(MeasureText.PRIVACY.contains('!'))
    }
}
