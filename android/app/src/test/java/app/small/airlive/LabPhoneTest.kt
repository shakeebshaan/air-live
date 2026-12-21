package app.small.airlive

import android.hardware.Sensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/*
 * 4.1 fork C: the phone-sensor tests (C9 steady hand, C10 balance, C11 jump, C8 walk quality) and the pure parts of
 * C6 stairs, C12 compass and C5 phone against band, on made-up traces only.
 */
class LabPhoneTest {
    private val acc = Sensor.TYPE_ACCELEROMETER
    private val t0 = 1_800_000_000_000L

    private class Env(val prefs: Map<String, String> = emptyMap()) {
        var now = 1_800_000_000_000L
        val sounds = ArrayList<UiSound>()
        val env = LabEnv(now = { now }, pref = { prefs[it] }, sound = { sounds += it })
    }

    /** Feeds [secs] of accelerometer readings at [hz], each from [f] (seconds since the first reading -> m/s²). */
    private fun feed(t: LabTest, e: Env, secs: Double, hz: Int = 100, from: Double = 0.0, f: (Double) -> FloatArray) {
        val n = (secs * hz).toInt()
        for (i in 0 until n) {
            val s = from + i / hz.toDouble()
            e.now = t0 + (s * 1000).toLong()
            t.onSensor(acc, (s * 1e9).toLong() + 5_000_000_000L, f(s))
            if (i % hz == 0) t.onTick(e.now)
            if (t.done) return
        }
    }

    private fun still(extraX: Double = 0.0) = floatArrayOf(extraX.toFloat(), 0f, GRAV.toFloat())

    // ---------------------------------------------------------------- C9 steady hand

    @Test fun steadyScoreFormula() {
        assertEquals(100, SteadyTest.score(0.0))
        assertEquals(100, SteadyTest.score(2.0))
        assertEquals(80, SteadyTest.score(12.0))
        assertEquals(0, SteadyTest.score(60.0))
    }

    @Test fun steadyMeasuresAnEightHertzTremor() {
        val e = Env(mapOf("steady.tag" to "Tired"))
        val t = SteadyTest(e.env)
        t.start(t0)
        // 0.1 m/s² at 8 Hz: RMS 0.0707 m/s² = 7.2 mg
        feed(t, e, 20.0) { s -> still(0.1 * sin(2 * PI * 8 * s)) }
        assertTrue(t.done)
        val r = t.view()
        assertNull(r.problem)
        assertEquals(7.2, r.rmsMg!!, 0.6)
        assertEquals(SteadyTest.score(r.rmsMg!!), r.score)
        assertTrue(r.score!! in 87..92)
        assertTrue(r.hz in 95..105)
        val kept = t.results().single()
        assertEquals("lab.steady", kept.key)
        assertTrue(kept.extra, kept.extra.endsWith("; Tired"))
        assertEquals(listOf(UiSound.TICK, UiSound.CHIME), e.sounds)
    }

    @Test fun steadyIgnoresTheGetReadySeconds() {
        val e = Env()
        val t = SteadyTest(e.env)
        t.start(t0)
        // a big shake while getting ready, then still
        feed(t, e, 20.0) { s -> still(if (s < 2.5) 3 * sin(2 * PI * 5 * s) else 0.0) }
        assertEquals(100, t.view().score)
    }

    @Test fun steadyStoppedEarlyKeepsNothing() {
        val e = Env()
        val t = SteadyTest(e.env)
        t.start(t0)
        feed(t, e, 8.0) { still() }
        assertFalse(t.done)
        assertEquals(PhonePhase.GO, t.view().phase)
        t.stop(e.now)
        assertTrue(t.done)
        assertTrue(t.view().problem!!.startsWith("Stopped"))
        assertTrue(t.results().isEmpty())
    }

    @Test fun steadyTooFewReadingsKeepsNothing() {
        val e = Env()
        val t = SteadyTest(e.env)
        t.start(t0)
        feed(t, e, 20.0, hz = 10) { still() }
        assertTrue(t.done)
        assertTrue(t.view().problem!!.startsWith("Too few"))
        assertTrue(t.results().isEmpty())
    }

    @Test fun steadyEndsWhenTheSensorStops() {
        val e = Env()
        val t = SteadyTest(e.env)
        t.start(t0)
        t.onTick(t0 + 10_000)
        assertFalse(t.done)
        t.onTick(t0 + 24_000)
        assertTrue(t.done)
        assertTrue(t.results().isEmpty())
        assertNotNull(t.view().problem)
    }

    // ---------------------------------------------------------------- C10 balance

    @Test fun balanceSwayIsAcrossGravityOnly() {
        val e = Env(mapOf("balance.leg" to "Left"))
        val t = BalanceTest(e.env)
        t.start(t0)
        // sideways sway 0.2 m/s² at 0.5 Hz (RMS 14.4 mg); an up-down bounce that must not count
        feed(t, e, 40.0) { s -> floatArrayOf((0.2 * sin(2 * PI * 0.5 * s)).toFloat(), 0f, (GRAV + 0.3 * sin(2 * PI * 1.3 * s)).toFloat()) }
        assertTrue(t.done)
        val r = t.view()
        assertEquals(14.4, r.swayMg!!, 0.8)
        assertEquals(BalanceTest.score(r.swayMg!!), r.score)
        assertEquals(0, r.jolts)
        val kept = t.results().single()
        assertEquals("lab.balance", kept.key)
        assertTrue(kept.extra, kept.extra.startsWith("Left leg; sway "))
    }

    @Test fun balanceSwayWithATiltedPhone() {
        // gravity along y and z (phone tilted 45°), sway along x: the same 14.4 mg
        val n = 3000
        val s = DoubleArray(3)
        val ss = DoubleArray(9)
        val ref = doubleArrayOf(0.0, 6.93, 6.93)
        for (i in 0 until n) {
            val a = doubleArrayOf(0.2 * sin(2 * PI * 0.5 * i / 100.0), 6.93, 6.93)
            val d = DoubleArray(3) { a[it] - ref[it] }
            for (k in 0..2) { s[k] += d[k]; for (j in k..2) ss[BalanceTest.idx(k, j)] += d[k] * d[j] }
        }
        assertEquals(14.4, BalanceTest.across(n, s, ss, ref)!!, 0.5)
    }

    @Test fun balanceCountsJoltsOncePerSecond() {
        val e = Env()
        val t = BalanceTest(e.env)
        t.start(t0)
        // two kicks 0.4 s apart (one jolt), another 3 s later (a second)
        feed(t, e, 40.0) { s ->
            val kick = (s in 10.0..10.02) || (s in 10.4..10.42) || (s in 13.4..13.42)
            still(if (kick) 6.0 else 0.0)
        }
        assertEquals(2, t.view().jolts)
        assertTrue(t.results().single().extra.contains("2 jolts"))
    }

    @Test fun balanceScoreFormula() {
        assertEquals(100, BalanceTest.score(3.0))
        assertEquals(80, BalanceTest.score(23.0))
        assertEquals(0, BalanceTest.score(150.0))
    }

    // ---------------------------------------------------------------- C11 jump

    /** A jump starting at [at] s: a 0.3 s push at 2 g, [flight] s near 0 g, a 0.1 s thump at [thumpG] g. */
    private fun jumpG(s: Double, at: Double, flight: Double, thumpG: Double = 3.0, fallG: Double = 0.05, push: Boolean = true): Double = when {
        push && s >= at - 0.3 && s < at -> 2.0
        s >= at && s < at + flight -> fallG
        s >= at + flight && s < at + flight + 0.1 -> thumpG
        else -> 1.0
    }

    private fun gAlongZ(g: Double) = floatArrayOf(0f, 0f, (g * GRAV).toFloat())

    @Test fun jumpHeightFromTimeInTheAir() {
        assertEquals(30.6, JumpTest.cm(0.5), 0.1)
        val e = Env()
        val t = JumpTest(e.env)
        t.start(t0)
        feed(t, e, 14.0, hz = 200) { s -> gAlongZ(jumpG(s, 5.0, 0.5)) }
        assertTrue(t.done)
        val r = t.view()
        assertEquals(1, r.jumps.size)
        assertEquals(0.5, r.jumps[0].flightS, 0.01)
        assertEquals(JumpTest.cm(0.5), r.best!!.cm, 1.0)
        val kept = t.results().single()
        assertEquals("lab.jump", kept.key)
        assertTrue(kept.extra.startsWith("best of 1"))
    }

    @Test fun jumpWhileGettingReadyDoesNotCount() {
        val e = Env()
        val t = JumpTest(e.env)
        t.start(t0)
        feed(t, e, 14.0, hz = 200) { s -> gAlongZ(jumpG(s, 1.0, 0.5)) }
        assertTrue(t.done)
        assertTrue(t.view().jumps.isEmpty())
        assertNotNull(t.view().problem)
        assertTrue(t.results().isEmpty())
    }

    @Test fun jumpNeedsAPushAFallAndAThump() {
        val e = Env()
        val t = JumpTest(e.env)
        t.start(t0)
        feed(t, e, 14.0, hz = 200) { s ->
            gAlongZ(
                when {
                    s < 6 -> jumpG(s, 4.0, 0.4, push = false) // no push: never in the air
                    s < 9 -> jumpG(s, 7.0, 0.4, thumpG = 1.2) // soft landing: unclear
                    else -> jumpG(s, 10.0, 0.4, fallG = 0.45) // no real fall: unclear
                },
            )
        }
        val r = t.view()
        assertTrue(r.jumps.isEmpty())
        assertEquals(2, r.unclear)
        assertNotNull(r.note)
    }

    @Test fun jumpADropIsNotAJump() {
        val e = Env()
        val t = JumpTest(e.env)
        t.start(t0)
        feed(t, e, 14.0, hz = 200) { s -> gAlongZ(jumpG(s, 5.0, 1.5)) }
        assertTrue(t.view().jumps.isEmpty())
        assertTrue(t.view().note!!.startsWith("Something fell"))
    }

    @Test fun jumpThreeJumpsEndItAndTheBestIsKept() {
        val e = Env()
        val t = JumpTest(e.env)
        t.start(t0)
        feed(t, e, 14.0, hz = 200) { s ->
            gAlongZ(when { s < 5.5 -> jumpG(s, 4.0, 0.40); s < 8.0 -> jumpG(s, 6.5, 0.55); else -> jumpG(s, 9.0, 0.45) })
        }
        assertTrue(t.done)
        val r = t.view()
        assertEquals(3, r.jumps.size)
        assertEquals(0.55, r.best!!.flightS, 0.01)
        assertTrue(t.results().single().extra.startsWith("best of 3"))
    }

    @Test fun jumpStopEarlyKeepsTheJumpsSoFar() {
        val e = Env()
        val t = JumpTest(e.env)
        t.start(t0)
        feed(t, e, 6.0, hz = 200) { s -> gAlongZ(jumpG(s, 4.0, 0.4)) }
        assertFalse(t.done)
        t.stop(e.now)
        assertEquals(1, t.results().size)
        val none = JumpTest(Env().env)
        none.start(t0)
        none.stop(t0 + 1000)
        assertTrue(none.results().isEmpty())
    }

    // ---------------------------------------------------------------- C8 walk quality

    /** Walking: steps every 0.55 s, the pocket leg's strides (1.1 s) stronger. */
    private fun walkG(s: Double, legs: Double = 0.15) = 1 + 0.3 * sin(2 * PI * s / 0.55) + legs * sin(2 * PI * s / 1.1)

    private fun trace(secs: Double, hz: Int = 100, f: (Double) -> Double): Pair<DoubleArray, DoubleArray> {
        val n = (secs * hz).toInt()
        return DoubleArray(n) { it * 1000.0 / hz } to DoubleArray(n) { f(it / hz.toDouble()) }
    }

    @Test fun gaitEvennessAndSymmetryWithTheStepCounter() {
        val (t, g) = trace(60.0) { walkG(it) }
        val (r, p) = GaitTest.analyze(t, g, 60 / 0.55)
        assertNull(p)
        r!!
        assertTrue("${r.evenness}", r.evenness >= 95)
        // at one step: (0.3²/2 − 0.15²/2) / (0.3²/2 + 0.15²/2) = 0.6
        assertEquals(0.6, r.ad1, 0.05)
        assertEquals(60.0, r.symmetry!!.toDouble(), 5.0)
        assertEquals(1.1, r.strideS, 0.03)
    }

    @Test fun gaitFindsTheStrideWithoutTheStepCounter() {
        val (t, g) = trace(60.0) { walkG(it) }
        val (r, _) = GaitTest.analyze(t, g, null)
        assertEquals(1.1, r!!.strideS, 0.03)
        assertEquals(60.0, r.symmetry!!.toDouble(), 5.0)
    }

    @Test fun gaitLeavesOutLeftAndRightWhenTheOtherLegIsFaint() {
        // the other leg barely reaches the pocket: strides only
        val (t, g) = trace(60.0) { s -> 1 + 0.3 * sin(2 * PI * s / 1.1) + 0.02 * sin(2 * PI * s / 0.55) }
        val (r, _) = GaitTest.analyze(t, g, 60 / 0.55)
        assertTrue(r!!.evenness >= 90)
        assertNull(r.symmetry)
    }

    @Test fun gaitRefusesStillnessShortWalksAndNoRhythm() {
        val (t1, g1) = trace(60.0) { 1.0 + 0.001 * sin(it * 50) }
        assertTrue(GaitTest.analyze(t1, g1, null).second!!.startsWith("Hardly any movement"))
        val (t2, g2) = trace(30.0) { walkG(it) }
        assertTrue(GaitTest.analyze(t2, g2, null).second!!.startsWith("Walk for the whole minute"))
        val rnd = java.util.Random(7)
        val (t3, g3) = trace(60.0) { 1 + 0.3 * rnd.nextGaussian() }
        assertTrue(GaitTest.analyze(t3, g3, null).second!!.startsWith("Your steps were not steady"))
    }

    @Test fun gaitTestEndToEnd() {
        val e = Env()
        val t = GaitTest(e.env)
        t.start(t0)
        var nextStep = 5.0
        feed(t, e, 70.0) { s ->
            if (s >= nextStep) { t.onStep(e.now); nextStep += 0.55 }
            gAlongZ(if (s < 5) 1.0 else walkG(s))
        }
        assertTrue(t.done)
        val r = t.view()
        assertNull(r.problem)
        assertEquals(109.0, r.spm!!.toDouble(), 3.0)
        assertFalse(r.spmFromMotion)
        assertTrue(r.evenness!! >= 90)
        val kept = t.results().single()
        assertEquals("lab.gait", kept.key)
        assertTrue(kept.extra, kept.extra.contains("steps a minute"))
    }

    @Test fun gaitStoppedEarlyKeepsNothing() {
        val e = Env()
        val t = GaitTest(e.env)
        t.start(t0)
        feed(t, e, 20.0) { s -> gAlongZ(walkG(s)) }
        t.stop(e.now)
        assertTrue(t.results().isEmpty())
        assertTrue(t.view().problem!!.startsWith("Walk for the whole minute"))
    }

    // ---------------------------------------------------------------- C6 stairs

    private fun hPa(altM: Double) = 1013.25 * (1 - altM / 44_330.0).pow(5.255)

    @Test fun stairsAltitudeFormula() {
        assertEquals(0.0, StairCounter.altitude(1013.25), 0.01)
        assertEquals(1000.0, StairCounter.altitude(898.75), 5.0)
        assertEquals(123.0, StairCounter.altitude(hPa(123.0)), 0.01)
    }

    @Test fun stairsCountsFloorsWithTheHeartPerFloor() {
        val c = StairCounter()
        // level 10 s at 90 bpm, then climbing 0.2 m/s for 32 s (6.4 m) with the heart rising 1 bpm every 2 s
        for (i in 0..210) {
            val s = i * 0.2
            val alt = if (s < 10) 0.0 else (s - 10) * 0.2
            val bpm = if (s < 10) 90 else 90 + ((s - 10) / 2).toInt()
            c.onPressure(t0 + (s * 1000).toLong(), hPa(alt), bpm)
        }
        val v = c.view()
        assertEquals(2, v.up)
        assertEquals(0, v.down)
        assertEquals(0, v.lifts)
        assertEquals(6.4, v.altM, 0.3)
        // 0.5 bpm a second over about 15 s a floor
        assertEquals(2, v.rises.size)
        assertTrue("${v.rises}", v.rises.all { it in 5..9 })
        assertTrue(v.floors.first().bpmFrom!! in 90..92)
        assertEquals(v.floors[0].bpmAt, v.floors[1].bpmFrom)
    }

    @Test fun stairsLeavesOutALift() {
        val c = StairCounter()
        for (i in 0..100) {
            val s = i * 0.2
            val alt = if (s < 5) 0.0 else ((s - 5) * 1.5).coerceAtMost(9.0)
            c.onPressure(t0 + (s * 1000).toLong(), hPa(alt), null)
        }
        val v = c.view()
        assertEquals(0, v.up)
        assertTrue(v.lifts >= 1)
    }

    @Test fun stairsDownAndNoise() {
        val c = StairCounter()
        val rnd = java.util.Random(3)
        for (i in 0..400) {
            val s = i * 0.2
            val alt = (if (s < 40) 0.0 else -((s - 40) * 0.15).coerceAtMost(3.5)) + rnd.nextGaussian() * 0.15
            c.onPressure(t0 + (s * 1000).toLong(), hPa(alt), 80)
        }
        val v = c.view()
        assertEquals(0, v.up)
        assertEquals(1, v.down)
        assertEquals(0, v.floors.single().rise)
    }

    @Test fun stairsLevelNoiseCountsNothing() {
        val c = StairCounter()
        val rnd = java.util.Random(5)
        for (i in 0..600) c.onPressure(t0 + i * 200L, hPa(rnd.nextGaussian() * 0.25), 70)
        assertEquals(0, c.view().up + c.view().down)
        assertEquals(0, c.view().moving)
    }

    // ---------------------------------------------------------------- C12 compass

    @Test fun compassPointsAndWords() {
        assertEquals("N", CompassMath.point(0.0))
        assertEquals("N", CompassMath.point(359.0))
        assertEquals("NE", CompassMath.point(44.0))
        assertEquals("S", CompassMath.point(200.0))
        assertEquals("north-west", CompassMath.name(-45.0))
        assertEquals(20.0, CompassMath.rel(10.0, 350.0), 1e-9)
        assertEquals(-20.0, CompassMath.rel(350.0, 10.0), 1e-9)
        assertEquals("straight ahead", CompassMath.words(5.0))
        assertEquals("ahead, to your left", CompassMath.words(-40.0))
        assertEquals("to your right", CompassMath.words(90.0))
        assertEquals("behind you, to the right", CompassMath.words(140.0))
        assertEquals("behind you", CompassMath.words(-170.0))
    }

    @Test fun compassHomeAndTheWayThere() {
        val named = UiState(trail = TrailUi(named = listOf(Place(1, 46.5, 9.5, PlaceKind.HOME))))
        assertEquals(46.5 to 9.5, CompassMath.home(named))
        val guessed = UiState(trail = TrailUi(places = listOf(PlaceSum(46.51, 9.5, null, 600, 9, 400, 0, null, null, PlaceKind.HOME))))
        assertEquals(46.51 to 9.5, CompassMath.home(guessed))
        assertNull(CompassMath.home(UiState()))
        val (d, b) = CompassMath.toward(46.5, 9.49, 46.5 to 9.5)
        assertEquals(767.0, d, 10.0)
        assertEquals(90.0, b, 1.0)
    }

    // ---------------------------------------------------------------- C5 phone against band

    private val H = 3_600_000L
    private val M = 60_000L

    @Test fun phoneAgainstBandHourByHour() {
        val now = 10 * H + 30 * M
        // the band: 600 steps a block in hour 8, 100 in hour 9, synced to 10:00
        val bins = List(63) { i -> when (i / 6) { 8 -> 600; 9 -> 100; else -> 0 } }
        // heart readings every minute but 07:00-08:00 (off the wrist), synced to 10:00
        val hr = List(600) { m -> if (m / 60 == 7) null else 70 }
        val samples = ArrayList<CounterSample>()
        samples += CounterSample(3 * H, 1000)
        samples += CounterSample(7 * H + 30 * M, 1500) // a closed stretch: 500 steps over 4.5 h
        var count = 1500L
        for (m in 480..630) {
            if (m > 480) count += 10
            samples += CounterSample(m * M, count)
        }
        val u = PhoneVsBand.of(bins, hr, 10 * H, samples, 0L, now)
        assertEquals(11, u.hours.size)
        val h8 = u.hours[8]
        assertEquals(3600, h8.band)
        assertEquals(600, h8.phone)
        assertTrue(h8.desk) // the phone counted under a fifth of the band
        assertEquals(600, u.hours[9].band)
        assertFalse(u.hours[9].desk)
        assertNull(u.hours[10].band) // past the band's last sync
        assertEquals(300, u.hours[10].phone) // the hour so far: 10:00-10:30
        assertTrue(u.hours[7].bandOff)
        assertFalse(u.hours[6].bandOff)
        assertNull(u.hours[5].phone)
        assertEquals(listOf(8), u.desk)
        assertEquals(listOf(7), u.off)
        val c = u.closed.single()
        assertEquals(500, c.phone)
        assertEquals(0, c.band)
        assertTrue(u.hasPhone)
    }

    @Test fun phoneAgainstBandRestartAndNoReadings() {
        // the phone restarted between two readings: counting goes on from the new reading
        val s = listOf(CounterSample(H, 5000)) + (1..6).map { CounterSample(H + it * 10 * M, 40L + (it - 1) * 100) }
        val u = PhoneVsBand.of(List(18) { 10 }, List(180) { 70 }, 3 * H, s, 0L, 3 * H)
        assertEquals(540, u.hours[1].phone)
        val none = PhoneVsBand.of(List(18) { 10 }, List(180) { 70 }, 3 * H, emptyList(), 0L, 3 * H)
        assertFalse(none.hasPhone)
    }

    @Test fun bandStepsBetweenTwoTimesTakeBlocksInProportion() {
        assertEquals(60, PhoneVsBand.binsBetween(listOf(60, 60), 0L, 5 * M, 15 * M))
        assertEquals(120, PhoneVsBand.binsBetween(listOf(60, 60), 0L, 0L, 20 * M))
    }

    @Test fun hourRunsAsWords() {
        assertEquals("07:00–09:00, 14:00–15:00", spans(listOf(7, 8, 14)))
        assertEquals("", spans(emptyList()))
    }

    @Test fun phaseClockCountsDownOnTheSensorsClock() {
        val c = PhaseClock(3000, 15_000)
        c.start(t0)
        assertEquals(PhonePhase.READY, c.phase())
        assertEquals(3, c.left())
        c.sensor(1_000_000_000L)
        c.sensor(5_500_000_000L)
        assertEquals(PhonePhase.GO, c.phase())
        assertEquals(14, c.left())
        assertEquals(1.5, c.goS, 1e-9)
        c.sensor(19_000_000_000L)
        assertTrue(c.ended)
        assertEquals(PhonePhase.DONE, c.phase())
        assertTrue(abs(c.exact(19_000_500_000L) - 18_000.5) < 1e-6)
    }
}
