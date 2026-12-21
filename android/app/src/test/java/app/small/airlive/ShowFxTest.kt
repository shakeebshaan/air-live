package app.small.airlive

import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 4.2 Show, fork A: G1 aurora inputs, G5 sparks and shake, G17 music, G19 depth cards and tilt, G21 camera words. */
class ShowFxTest {

    // ---------------------------------------------------------------- G1

    @Test fun bandStrengthFromReserve() {
        assertEquals(0.35f, PosterBands.level(80, live = false), 1e-6f)
        assertEquals(0.6f, PosterBands.level(null, live = true), 1e-6f)
        assertEquals(0.45f, PosterBands.level(0, live = true), 1e-6f)
        assertEquals(1.0f, PosterBands.level(100, live = true), 1e-6f)
        assertEquals(1.0f, PosterBands.level(140, live = true), 1e-6f)
        assertEquals(0.45f, PosterBands.level(-20, live = true), 1e-6f)
    }

    @Test fun tintsArePosterizedAndDeeperIsStronger() {
        for (lvl in listOf(0.35f, 0.6f, 1f)) {
            var last = -1f
            for (j in 0..PosterBands.BANDS) {
                val k = PosterBands.tint(j, lvl)
                val steps = k / PosterBands.STEP
                assertEquals("whole steps at $j, $lvl", Math.round(steps).toFloat(), steps, 1e-4f)
                assertTrue(k >= last); assertTrue(k <= 0.6f + 1e-6f)
                last = k
            }
        }
        assertEquals(0f, PosterBands.tint(0, 1f), 0f)
        assertEquals(0.6f, PosterBands.tint(PosterBands.BANDS, 1f), 1e-6f)
        assertTrue(PosterBands.tint(PosterBands.BANDS, 1f) > PosterBands.tint(PosterBands.BANDS, 0.35f))
    }

    @Test fun edgesStayInOrderOnTheStage() {
        for (ph in listOf(0f, 3.5f, 97f)) for (k in 0..40) {
            val x = k / 40f
            var prev = 0f
            for (j in 0 until PosterBands.BANDS) {
                val y = PosterBands.edge(j, x, ph)
                assertTrue("edge $j at $x: $y", y in 0.05f..0.98f)
                assertTrue(y > prev - 0.12f)
                prev = y
            }
        }
    }

    @Test fun edgesMoveOnlyOnABeat() {
        assertEquals(41f, PosterBands.phase(41, null), 0f)
        assertEquals(41f, PosterBands.phase(41, 0.6f), 0f) // held still between beats
        assertEquals(40f, PosterBands.phase(41, 0f), 0f)   // the beat just landed: the step starts
        val mid = PosterBands.phase(41, 0.1f)
        assertTrue(mid > 40f && mid < 41f)
        assertTrue(PosterBands.phase(41, 0.2f) > mid)
    }

    // ---------------------------------------------------------------- G1 aurora (5.2 G-b)

    @Test fun auroraDriftsAtTheHeartRatesPace() {
        assertEquals(0f, AuroraSky.speed(null), 0f) // no reading: still
        assertEquals(0f, AuroraSky.speed(0), 0f)
        assertEquals(2f * AuroraSky.speed(60), AuroraSky.speed(120), 1e-6f) // 120 bpm drifts twice as fast as 60
        assertEquals(0.5f, AuroraSky.speed(60), 1e-6f)
        // the flow adds up frame by frame; a long gap (a pause, a dropped frame) moves it at most 0.1 s worth
        assertEquals(0.5f * 0.016f * 148 / 60f + 3f, AuroraSky.advance(3f, 0.016f, 148), 1e-5f)
        assertEquals(AuroraSky.advance(3f, 0.1f, 148), AuroraSky.advance(3f, 5f, 148), 0f)
        assertEquals(3f, AuroraSky.advance(3f, -1f, 148), 0f)
        assertEquals(3f, AuroraSky.advance(3f, 0.05f, null), 0f)
        assertTrue(AuroraSky.advance(AuroraSky.FLOW_WRAP - 0.01f, 0.1f, 180) < 1f) // wraps, so the shader keeps its precision
    }

    @Test fun eachBeatLiftsTheGlowThenItSettles() {
        assertEquals(1f, AuroraSky.pulse(0f), 1e-6f)
        assertEquals(0f, AuroraSky.pulse(null), 0f)
        assertEquals(0f, AuroraSky.pulse(AuroraSky.PULSE_LEN), 0f)
        assertEquals(0f, AuroraSky.pulse(-0.1f), 0f)
        var last = 2f
        for (k in 0..59) { val p = AuroraSky.pulse(k / 100f); assertTrue("decelerates only", p < last); last = p }
        assertTrue(AuroraSky.pulse(0.3f) < 0.1f) // mostly gone well before the next beat at 180 bpm (0.33 s)
        assertTrue(AuroraSky.brightness(0.6f, 1f) > AuroraSky.brightness(0.6f, 0f))
    }

    @Test fun moreReserveStandsTallerAndBrighter() {
        val x = 0.37f; val flow = 2.9f
        val above = AuroraSky.edge(0, x, flow) - 0.12f
        assertTrue(AuroraSky.light(x, above, flow, 1f) > AuroraSky.light(x, above, flow, 0.45f))
        assertTrue(AuroraSky.height(0, 1f) > AuroraSky.height(0, 0.45f))
        for (i in 1 until AuroraSky.LAYERS) assertTrue("back curtains shorter", AuroraSky.height(i, 0.7f) < AuroraSky.height(i - 1, 0.7f))
        // the dim no-reading level still shows a faint aurora
        assertTrue(AuroraSky.light(x, AuroraSky.edge(0, x, flow), flow, PosterBands.level(null, false)) > 0.1f)
    }

    @Test fun curtainsHaveASharpLowerEdgeAndFadeUpward() {
        for (flow in listOf(0f, 3.3f, 41.7f)) for (k in 0..20) {
            val x = k / 20f
            val e = AuroraSky.edge(0, x, flow)
            val at = AuroraSky.curtain(0, x, e, flow, 0.7f)
            assertTrue("dark just under the edge", AuroraSky.curtain(0, x, e + 0.04f, flow, 0.7f) < at * 0.05f)
            assertTrue("a soft fade above", AuroraSky.curtain(0, x, e - 0.08f, flow, 0.7f) > at * 0.4f)
            assertTrue("fading", AuroraSky.curtain(0, x, e - 0.3f, flow, 0.7f) < AuroraSky.curtain(0, x, e - 0.08f, flow, 0.7f))
        }
    }

    @Test fun curtainsStayInTheSkyAboveTheRidge() {
        for (i in 0 until AuroraSky.LAYERS) for (f in 0..40) for (k in 0..40) {
            val e = AuroraSky.edge(i, k / 40f, f * 2.37f)
            assertTrue("edge $e", e > 0.38f && e < AuroraSky.RIDGE - 0.12f)
        }
        for (f in 0..10) for (k in 0..40) {
            val r = AuroraSky.rays(1, k / 40f, f * 1.1f); val o = AuroraSky.fold(2, k / 40f, f * 1.1f)
            assertTrue(r in 0.3f..1f && o in 0.1f..1f)
        }
        // the light keeps to 0..1 after the tone curve at the brightest moment
        assertTrue(AuroraSky.light(0.5f, AuroraSky.edge(0, 0.5f, 0f), 0f, 1f, 1f) in 0f..1f)
    }

    @Test fun theShaderUsesTheSameFormulas() {
        val s = AuroraSky.AGSL
        for (u in listOf("res", "flow", "lvl", "pulse", "zc", "tc", "sky0", "sky1", "gnd")) assertTrue(u, Regex("uniform float[23]? $u;").containsMatchIn(s))
        assertTrue(s.contains("return 0.66 - 0.09 * fi + 0.07 * sin(x * 2.3 + fl * 0.31 + fi * 1.9) + 0.025 * sin(x * 6.1 - fl * 0.53 + fi * 2.7);"))
        assertTrue(s.contains("float h = (0.12 + 0.2 * lvl) * (1.0 - 0.22 * fi);"))
        assertTrue(s.contains("float up = d >= 0.0 ? exp(-d / h) : exp(d / 0.012);"))
        assertTrue(s.contains("float fold = 0.55 + 0.3 * sin(uv.x * 3.1 + flow * 0.42 + fi * 2.2) + 0.15 * sin(uv.x * 7.7 - flow * 0.29 + fi * 1.3);"))
        assertTrue(s.contains("return 0.55 + 0.25 * a * b + 0.2 * c * c;"))
        assertTrue(s.contains("float b = (0.5 + 0.5 * lvl) * (1.0 + 0.3 * pulse);"))
        assertTrue(s.contains("float3 au = 1.0 - exp(-acc * b * 1.15);"))
        assertTrue(s.contains("for (int i = 0; i < 3; i++)"))
        assertTrue(s.contains("float ridge = 0.9 + "))
        assertFalse("no exponent notation in the shader's numbers", Regex("\\dE-?\\d").containsMatchIn(s))
    }

    @Test fun vividKeepsTheZonesHueAtFullBrightness() {
        fun hue(c: androidx.compose.ui.graphics.Color): Float { // the hue angle from the colour's a / b opponent axes
            val a = c.red - (c.green + c.blue) / 2f
            val bb = sqrt(3f) / 2f * (c.green - c.blue)
            return Math.toDegrees(kotlin.math.atan2(bb, a).toDouble()).toFloat().let { if (it < 0f) it + 360f else it }
        }
        for (z in LightAir.z) {
            val v = AuroraSky.vivid(z)
            val dh = abs(hue(v) - hue(z)).let { kotlin.math.min(it, 360f - it) }
            assertTrue("hue kept: ${hue(z)} -> ${hue(v)}", dh < 2f)
            assertEquals(1f, maxOf(v.red, v.green, v.blue), 1e-3f)
            assertTrue(v.luminance() > z.luminance())
        }
        // zone by zone the hue walks from orange to crimson, as the zone colours do
        val hues = LightAir.z.map { hue(AuroraSky.vivid(it)).let { h -> if (h > 180f) h - 360f else h } }
        for (i in 1 until hues.size) assertTrue(hues.toString(), hues[i] < hues[i - 1])
        assertEquals(androidx.compose.ui.graphics.Color.White, AuroraSky.vivid(androidx.compose.ui.graphics.Color(0xFF808080)))
    }

    @Test fun auroraColoursFollowTheZoneAndTheLook() {
        assertEquals(AuroraSky.vivid(LightAir.z[2]), AuroraInk.of(false, 3).edge) // CLEAR: the zone's hue, glowing, on a night sky in both themes
        assertEquals(DarkAir.good, AuroraInk.of(false, 0).edge)
        assertEquals(DarkAir.outline, AuroraInk.of(false, null).edge)
        assertEquals(Rl.YELLOW, AuroraInk.of(true, 3).edge) // REDLINE: its livery, fading into the red plate over carbon
        assertEquals(Rl.RED, AuroraInk.of(true, 5).edge)
        assertEquals(Rl.RED_PLATE, AuroraInk.of(true, 4).top)
        assertEquals(Rl.CARBON, AuroraInk.of(true, 2).sky0)
        for (z in listOf(null, 0, 1, 2, 3, 4, 5)) for (rl in listOf(false, true)) {
            val k = AuroraInk.of(rl, z)
            assertTrue("night sky", k.sky0.luminance() < 0.02f && k.sky1.luminance() < 0.02f && k.ground.luminance() < k.sky1.luminance())
        }
    }

    // ---------------------------------------------------------------- G5

    @Test fun poolReplacesItsOldestSpark() {
        val sim = SparkSim(capacity = 4)
        repeat(6) { sim.spawn(it * 10f, 0f, it % 6) }
        assertEquals(4, sim.count)
        // slots 0 and 1 were taken again by sparks 4 and 5
        assertEquals(4, sim.zone[0]); assertEquals(5, sim.zone[1]); assertEquals(2, sim.zone[2])
    }

    @Test fun sparksFallAndSettleWhereGravityPoints() {
        val w = 300f; val h = 500f
        fun run(gx: Float, gy: Float): SparkSim {
            val sim = SparkSim(capacity = 60)
            repeat(60) { sim.spawn(w / 2, h / 2, 2) }
            repeat(900) { sim.step(1 / 60f, gx, gy, w, h, h / 8f) }
            return sim
        }
        val down = run(0f, 9.81f)
        for (i in 0 until down.count) { assertTrue(down.x[i] in 0f..w); assertTrue(down.y[i] in 0f..h) }
        assertTrue((0 until down.count).map { down.y[it] }.average() > 0.95 * h)
        assertTrue("settled: ${down.fastest()}", down.fastest() < 40f)
        val left = run(-9.81f, 0f)
        assertTrue((0 until left.count).map { left.x[it] }.average() < 0.05 * w)
        val up = run(0f, -9.81f)
        assertTrue((0 until up.count).map { up.y[it] }.average() < 0.05 * h)
    }

    @Test fun shakeBurstSpeedsThemUp() {
        val sim = SparkSim(capacity = 30)
        sim.settle(30, 0f, 9.81f, 300f, 500f) { 1 }
        assertEquals(0f, sim.fastest(), 1e-6f)
        sim.burst(300f, 500f)
        assertTrue(sim.fastest() > 300f)
    }

    @Test fun stillFrameIsAHeapOnTheLowSide() {
        val sim = SparkSim(capacity = 240)
        sim.settle(500, 0f, 9.81f, 300f, 500f) { 3 }
        assertEquals(240, sim.count)
        assertTrue((0 until sim.count).all { sim.y[it] > 300f && sim.y[it] <= 500f })
        assertTrue((0 until sim.count).all { sim.zone[it] == 3 })
        sim.settle(50, 9.81f, 0f, 300f, 500f) { 0 }
        assertEquals(50, sim.count)
        assertTrue((0 until sim.count).all { sim.x[it] > 200f })
        sim.settle(0, 0f, 9.81f, 300f, 500f) { 0 }
        assertEquals(0, sim.count)
    }

    @Test fun aZeroStepChangesNothing() {
        val sim = SparkSim(capacity = 3)
        sim.spawn(10f, 10f, 1)
        val x = sim.x[0]; val y = sim.y[0]
        sim.step(0f, 0f, 9.81f, 100f, 100f)
        assertEquals(x, sim.x[0], 0f); assertEquals(y, sim.y[0], 0f)
        sim.step(5f, 0f, 9.81f, 100f, 100f) // a long pause counts as 50 ms
        assertTrue(abs(sim.age[0] - 0.05f) < 1e-6f)
    }

    @Test fun seededRunsRepeat() {
        val a = SparkSim(seed = 7); val b = SparkSim(seed = 7)
        repeat(20) { a.spawn(5f, 5f, 1); b.spawn(5f, 5f, 1) }
        assertTrue(a.vx.contentEquals(b.vx) && a.vy.contentEquals(b.vy))
    }

    @Test fun gravityWordsAndAxes() {
        assertEquals("to the bottom of the screen", SparkSim.downWords(0f, 9.8f))
        assertEquals("to the top of the screen", SparkSim.downWords(0.5f, -9.8f))
        assertEquals("to the right edge", SparkSim.downWords(9f, 2f))
        assertEquals("to the left edge", SparkSim.downWords(-9f, 2f))
        assertEquals("flat: no way is down", SparkSim.downWords(0.2f, 0.3f))
        // held upright the sensor reads +9.81 on y: gravity falls to the bottom; left edge down reads +x: falls left
        assertEquals(0f to 9.81f, SparkSim.toScreen(0f, 9.81f).let { (it.first + 0f) to it.second })
        assertEquals(-9.81f, SparkSim.toScreen(9.81f, 0f).first, 0f)
    }

    @Test fun shakeNeedsTwoGAndAGap() {
        val d = ShakeDetect()
        assertFalse(d.feed(0.0, 15f))
        assertTrue(d.feed(0.1, 25f))
        assertFalse(d.feed(0.3, 30f)) // inside the gap
        assertTrue(d.feed(0.8, 22f))
    }

    @Test fun lowPassFindsGravity() {
        val lp = LowPass()
        var g = floatArrayOf()
        repeat(80) { i -> g = lp.feed(0.3f + if (i % 2 == 0) 3f else -3f, 9.81f, 0.5f) }
        assertEquals(9.81f, g[1], 0.05f)
        assertTrue(abs(g[0] - 0.3f) < 0.5f)
    }

    // ---------------------------------------------------------------- G17

    @Test fun eachZoneHasItsOwnKey() {
        assertEquals(6, HeartMusic.KEYS.map { it.name }.toSet().size)
        assertEquals("A minor", HeartMusic.key(-1).name)
        assertEquals("A major", HeartMusic.key(9).name)
        assertEquals("D minor", HeartMusic.key(2).name)
        assertEquals("C", HeartMusic.noteName(HeartMusic.key(1), 0))
        assertEquals("F♯", HeartMusic.noteName(HeartMusic.key(4), 0))
        assertEquals("C", HeartMusic.noteName(HeartMusic.key(0), 1)) // A minor: A + 3 semitones
        assertEquals("C♯", HeartMusic.noteName(HeartMusic.key(5), 2)) // A major: A + 4
    }

    @Test fun tempoIsTheHeartRateAndStepsTheDrums() {
        assertEquals(1.0, HeartMusic.beatSec(60), 1e-9)
        assertEquals(0.5, HeartMusic.beatSec(120), 1e-9)
        assertEquals(60.0 / 220, HeartMusic.beatSec(400), 1e-9)
        assertNull(HeartMusic.stepSec(null))
        assertNull(HeartMusic.stepSec(30))
        assertEquals(0.5, HeartMusic.stepSec(120)!!, 1e-9)
    }

    @Test fun theTuneStaysInTheScaleAndRepeats() {
        val key = HeartMusic.key(3)
        val inScale = key.steps.map { key.rootHz * Math.pow(2.0, it / 12.0) }
        for (n in 0L until 64) {
            val d = HeartMusic.degree(n)
            assertTrue(d in 0..4)
            val f = HeartMusic.noteHz(key, n)
            assertTrue("beat $n: $f", inScale.any { abs(it - f) < 1e-6 || abs(it * 2 - f) < 1e-6 })
            assertEquals(d, HeartMusic.degree(n))
        }
    }

    @Test fun synthPlaysANoteEachBeatAndAKickEachStep() {
        val s = HeartSynth(rate = 8_000)
        s.bpm = 120; s.zone = 2; s.spm = null
        val buf = ShortArray(8_000)
        repeat(10) { s.render(buf) }
        assertEquals(20.0, s.notes.toDouble(), 1.0)
        assertEquals(0L, s.kicks)
        assertEquals("D minor", s.keyName)
        s.spm = 120
        val k0 = s.kicks
        repeat(10) { s.render(buf) }
        assertEquals(20.0, (s.kicks - k0).toDouble(), 1.0)
        assertTrue(buf.any { abs(it.toInt()) > 1000 })
    }

    @Test fun synthIsTheSameEachTimeAndChangesKeyWithTheZone() {
        fun pcm(zone: Int): ShortArray { val s = HeartSynth(rate = 8_000); s.bpm = 90; s.zone = zone; s.spm = 110; val b = ShortArray(16_000); s.render(b); return b }
        assertTrue(pcm(1).contentEquals(pcm(1)))
        assertFalse(pcm(1).contentEquals(pcm(4)))
        val s = HeartSynth(rate = 8_000); s.bpm = 60; s.zone = 0
        val b = ShortArray(4_000); s.render(b)
        assertEquals("A minor", s.keyName)
        s.zone = 5; s.render(ShortArray(8_000))
        assertEquals("A major", s.keyName)
    }

    // ---------------------------------------------------------------- G19

    @Test fun cardsOnlyForNumbersThatExist() {
        assertTrue(DepthStack.cards(UiState(), live = false).isEmpty())
        val st = CS.ui.copy(connected = true, bpm = 131, hrStaleS = 0)
        val live = DepthStack.cards(st, live = true)
        assertEquals("live", live.first().id)
        assertEquals("131", live.first().value)
        assertTrue(DepthStack.cards(st, live = false).none { it.id == "live" })
        assertTrue(live.all { it.route.isNotEmpty() && it.source.isNotEmpty() })
        // 6.0 C-56: the steps card reads the one steps number (StepsNow), or is absent with none for today
        stepsToday(st)?.let { steps -> assertEquals(Fmt.count(steps), live.first { it.id == "steps" }.value) } ?: assertTrue(live.none { it.id == "steps" })
    }

    @Test fun tiltFromTheRotationVector() {
        val (p0, r0) = DepthStack.tilt(0f, 0f, 0f, 1f)
        assertEquals(0f, p0, 1e-4f); assertEquals(0f, r0, 1e-4f)
        val a = Math.toRadians(15.0)
        val (p, _) = DepthStack.tilt(sin(a).toFloat(), 0f, 0f, cos(a).toFloat())
        assertEquals(30f, p, 0.01f)
        val b = Math.toRadians(10.0)
        val (_, r) = DepthStack.tilt(0f, sin(b).toFloat(), 0f, cos(b).toFloat())
        assertEquals(20f, r, 0.01f)
    }

    @Test fun cardsTurnWithinLimitsAndDeeperOnesSlideFurther() {
        assertEquals(8f, DepthStack.turn(30f, 20f), 1e-5f)
        assertEquals(DepthStack.MAX_TURN, DepthStack.turn(90f, 0f), 0f)
        assertEquals(-DepthStack.MAX_TURN, DepthStack.turn(-90f, 0f), 0f)
        assertTrue(DepthStack.shift(10f, 3) > DepthStack.shift(10f, 0))
        assertEquals(0f, DepthStack.shift(0f, 4), 0f)
    }

    // ---------------------------------------------------------------- G21

    @Test fun cameraWordsSayWhatIsLive() {
        val off = CamWords.lines(UiState(), live = false)
        assertEquals("Heart now" to "No reading", off.first())
        assertEquals(1, off.size)
        val st = CS.ui.copy(connected = true, bpm = 150, hrStaleS = 0)
        val on = CamWords.lines(st, live = true)
        assertEquals("150 bpm", on.first().second)
        if (st.zones != null) assertTrue(on.any { it.first == "Zone" && it.second.startsWith("Zone ") || it.second == "Below zones" })
        assertNotEquals(off, on)
    }
}
