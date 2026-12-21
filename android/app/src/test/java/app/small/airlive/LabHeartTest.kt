package app.small.airlive

import android.hardware.Sensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/* 4.1 fork A: the heart tests' logic on made-up traces (no band, no phone). */
class LabHeartTest {
    private val T0 = 1_800_000_000_000L
    private val utc: ZoneId = ZoneId.of("UTC")

    /** A test bench: made-up app state, a clock, kept results and prefs. */
    private class Bench(var st: UiState = UiState()) {
        var now = 0L
        val kept = ArrayList<LabResult>()
        val prefs = HashMap<String, String>()
        val said = ArrayList<String>()
        val env = LabEnv(
            ui = { st }, now = { now }, say = { said += it }, results = { kept }, keep = { kept += it },
            pref = { prefs[it] }, setPref = { k, v -> if (v == null) prefs.remove(k) else prefs[k] = v },
        )
    }

    /** Feeds one reading a second from [from] for [secs] seconds, with a tick each second. */
    private fun LabTest.feed(from: Long, secs: Int, bpm: (Int) -> Int?) {
        for (i in 0 until secs) {
            val t = from + i * 1000L
            bpm(i)?.let { onBpm(t, it, emptyList()) }
            onTick(t)
        }
    }

    // ---------------------------------------------------------------- shared

    @Test fun median_and_usual_need_three() {
        assertEquals(2.0, HeartMath.median(listOf(3.0, 1.0, 2.0))!!, 1e-9)
        assertEquals(2.5, HeartMath.median(listOf(4.0, 1.0, 2.0, 3.0))!!, 1e-9)
        assertNull(HeartMath.median(emptyList()))
        val r = listOf(LabResult(1, "k", 10.0), LabResult(2, "k", 20.0))
        assertNull(HeartMath.usual(r, "k"))
        assertEquals(20.0, HeartMath.usual(r + LabResult(3, "k", 30.0), "k")!!, 1e-9)
        // the newest (being judged) is left out
        assertNull(HeartMath.usual(r + LabResult(3, "k", 30.0), "k", skipT = 3))
    }

    @Test fun short_gaps_filled_long_gaps_left() {
        val v = HeartMath.fillShort(arrayOf(60, null, null, 66, null, null, null, null, null, 70))
        assertEquals(62.0, v[1]!!, 1e-9)
        assertEquals(64.0, v[2]!!, 1e-9)
        assertNull(v[5])
    }

    // ---------------------------------------------------------------- A3

    @Test fun breath_locked_heart_scores_high() {
        val b = Bench()
        val t = BreathTest(b.env)
        t.start(T0)
        // the heart follows the breath: ±6 bpm at 6 breaths a minute, on a slow drift up
        t.feed(T0, 121) { i -> (70 + 0.03 * i + 6 * sin(2 * PI * (i + 0.5) / 10)).roundToInt() }
        assertTrue(t.done)
        val r = t.view()
        assertTrue("score ${r.score}", r.score!! >= 85)
        assertEquals(12.0, r.swing!!, 1.5)
        b.now = T0 + 120_000
        val res = t.results().single()
        assertEquals("lab.breath", res.key)
        assertEquals(r.score!!.toDouble(), res.value, 1e-9)
    }

    @Test fun breath_flat_band_scores_zero() {
        val t = BreathTest(Bench().env)
        t.start(T0)
        t.feed(T0, 121) { 72 }
        val r = t.view()
        assertEquals(0, r.score)
        assertEquals(0.0, r.swing!!, 1e-9)
    }

    @Test fun breath_noise_scores_low() {
        val rnd = java.util.Random(7)
        val t = BreathTest(Bench().env)
        t.start(T0)
        t.feed(T0, 121) { 70 + rnd.nextInt(11) - 5 }
        assertTrue("score ${t.view().score}", t.view().score!! < 30)
    }

    @Test fun breath_stopped_early_or_few_readings_keeps_nothing() {
        val t = BreathTest(Bench().env)
        t.start(T0)
        t.feed(T0, 60) { 70 }
        t.stop(T0 + 60_000)
        assertTrue(t.done)
        assertTrue(t.results().isEmpty())
        assertNull(t.view().score)
        // a reading only every 5 s: gaps too long to fill, under 90 seconds used
        val u = BreathTest(Bench().env)
        u.start(T0)
        u.feed(T0, 121) { i -> if (i % 5 == 0) 70 else null }
        assertTrue(u.done)
        assertTrue(u.results().isEmpty())
    }

    @Test fun breath_heart_peak_place_in_the_breath() {
        // the wave peaks 4 s into each breath
        val v = Array<Double?>(120) { i -> 70 + 5 * sin(2 * PI * ((i + 0.5) - 4 + 2.5) / 10) }
        val f = BreathTest.fit(v)!!
        assertEquals(4.0, f.peakS, 0.2)
    }

    // ---------------------------------------------------------------- A4

    private val flat = floatArrayOf(0f, 0f, 9.8f)
    private val upright = floatArrayOf(0f, 9.8f, 0f)

    /** Lying still (phone flat) with a reading and 20 motion samples a second. */
    private fun StandTest.lie(from: Long, secs: Int, bpm: Int) {
        for (i in 0 until secs) {
            val t = from + i * 1000L
            onBpm(t, bpm, emptyList())
            for (k in 0 until 20) onSensor(Sensor.TYPE_ACCELEROMETER, t * 1_000_000 + k * 50_000_000L, flat)
            onTick(t)
        }
    }

    @Test fun stand_found_by_the_phone_and_rise_measured() {
        val b = Bench()
        val t = StandTest(b.env)
        t.start(T0)
        t.lie(T0, 120, 62)
        t.onTick(T0 + 120_000)
        assertEquals(StandPhase.STAND, t.view().phase)
        assertTrue(b.said.any { it.contains("Stand up") })
        // the phone turns upright: a stand after half a second of tilt
        val call = T0 + 121_000
        for (k in 0 until 20) t.onSensor(Sensor.TYPE_ACCELEROMETER, call * 1_000_000 + k * 50_000_000L, upright)
        assertEquals(StandPhase.UP, t.view().phase)
        // the heart jumps to 90 by 12 s, then settles to 74
        t.feed(call + 1000, 61) { i -> when { i < 12 -> 62 + i * 28 / 12; i < 30 -> 90 - (i - 12); else -> 74 } }
        assertTrue(t.done)
        val r = t.view()
        assertEquals(62.0, r.lying!!, 1e-9)
        assertEquals(90, r.peak)
        assertEquals(28, r.rise)
        assertEquals(true, r.byPhone)
        assertEquals(74, r.after)
        b.now = call + 62_000
        val res = t.results().single()
        assertEquals("lab.standup", res.key)
        assertEquals(28.0, res.value, 1e-9)
        assertTrue(res.extra.contains("found by the phone"))
    }

    @Test fun stand_tapped_when_the_phone_misses_it() {
        val t = StandTest(Bench().env)
        t.start(T0)
        t.feed(T0, 121) { 60 }
        t.act("stand")
        assertEquals(StandPhase.UP, t.view().phase)
        t.feed(T0 + 122_000, 61) { i -> if (i < 10) 80 else 70 }
        assertEquals(20, t.view().rise)
        assertEquals(false, t.view().byPhone)
        assertTrue(t.results().single().extra.contains("stand tapped"))
    }

    @Test fun stand_never_found_keeps_nothing() {
        val t = StandTest(Bench().env)
        t.start(T0)
        t.feed(T0, 160) { 60 }
        assertTrue(t.done)
        assertNotNull(t.view().failed)
        assertTrue(t.results().isEmpty())
    }

    @Test fun stand_moving_while_lying_restarts_the_lying_time() {
        val b = Bench()
        val t = StandTest(b.env)
        t.start(T0)
        t.lie(T0, 30, 60)
        // a 2-second turn at 30 s
        val m = T0 + 30_000
        t.onBpm(m, 60, emptyList())
        for (k in 0 until 40) t.onSensor(Sensor.TYPE_ACCELEROMETER, m * 1_000_000 + k * 50_000_000L, upright)
        assertEquals(1, t.view().restarts)
        assertEquals(StandTest.LYING_S, t.view().left)
        assertTrue(b.said.any { it.contains("starts again") })
    }

    @Test fun stand_stopped_early_keeps_nothing() {
        val t = StandTest(Bench().env)
        t.start(T0)
        t.feed(T0, 50) { 60 }
        t.stop(T0 + 50_000)
        assertTrue(t.done)
        assertEquals("Stopped before the end: nothing kept.", t.view().failed)
        assertTrue(t.results().isEmpty())
    }

    // ---------------------------------------------------------------- A9

    @Test fun interval_targets_parse() {
        assertEquals(160 to 120, IntervalTest.parse("160:120"))
        assertNull(IntervalTest.parse("125:120"))
        assertNull(IntervalTest.parse("x"))
        assertNull(IntervalTest.parse("300:100"))
    }

    @Test fun interval_rounds_turn_on_the_heart() {
        val b = Bench()
        val t = IntervalTest(b.env, "150:110")
        t.start(T0)
        // round 1: up 2 bpm a second from 100: reaches 150 at 25 s; then down 1 a second: 110 at 40 s later
        var s = T0
        t.feed(s, 28) { i -> 100 + 2 * i }
        assertEquals(IntervalPhase.REST, t.view().phase)
        assertEquals(listOf(25), t.view().works)
        s += 28_000
        // down 1 a second from 152: 110 at 28 + 42 = 70 s
        t.feed(s, 50) { i -> (152 - i).coerceAtLeast(108) }
        assertEquals(IntervalPhase.WORK, t.view().phase)
        assertEquals(2, t.view().round)
        // the rest runs from the first reading at 150 (25 s) to the first at 110 (70 s)
        val rest1 = t.view().rests.single()
        assertEquals(45, rest1)
        t.stop(s + 50_000)
        b.now = s + 50_000
        val res = t.results().single()
        assertEquals("lab.intervals", res.key)
        assertEquals(rest1.toDouble(), res.value, 1e-9)
        assertTrue(b.said.any { it.startsWith("Rest") } && b.said.any { it.startsWith("Round 2") })
    }

    @Test fun interval_one_stray_reading_does_not_turn() {
        val t = IntervalTest(Bench().env, "150:110")
        t.start(T0)
        t.feed(T0, 10) { i -> if (i == 5) 155 else 120 }
        assertEquals(IntervalPhase.WORK, t.view().phase)
        t.stop(T0 + 10_000)
        assertTrue(t.results().isEmpty())
    }

    @Test fun interval_bad_targets_end_at_once() {
        val t = IntervalTest(Bench().env, "120:118")
        t.start(T0)
        assertTrue(t.done)
        assertNotNull(t.view().bad)
        assertTrue(t.results().isEmpty())
    }

    // ---------------------------------------------------------------- A13

    @Test fun pattern_dots_only_for_seconds_in_a_row() {
        assertEquals(listOf(60 to 61, 61 to 62), PatternTest.pairs(arrayOf(60, 61, 62, null, 64)))
        val t = PatternTest(Bench().env)
        t.start(T0)
        t.feed(T0, 90) { i -> if (i == 40) null else 60 + i % 3 }
        t.stop(T0 + 90_000)
        val r = t.view()
        assertTrue(t.done)
        assertEquals(60, r.lo)
        assertEquals(62, r.hi)
        assertTrue(r.pairs.size in 85..89)
        assertTrue(t.results().isEmpty())
    }

    // ---------------------------------------------------------------- A18

    private val zonesState = UiState(age = 35, restTyped = 60)

    @Test fun warm_and_cool_timed_on_the_heart() {
        val b = Bench(zonesState)
        val z = zonesState.zones!!
        assertEquals(135, z.bounds[1])
        val t = WarmTest(b.env, "2")
        t.start(T0)
        // up 1 bpm a second from 90: 135 at 45 s, held after
        t.feed(T0, 120) { i -> (90 + i).coerceAtMost(150) }
        val v = t.view()
        assertEquals(WarmPhase.WORKING, v.phase)
        assertEquals(45, v.warmS)
        assertTrue(b.said.any { it.startsWith("Warm after 0 minutes 45") })
        t.onTick(T0 + 120_000)
        t.act("cool")
        assertEquals(WarmPhase.COOLING, t.view().phase)
        // down 2 bpm a second from 150: 70 (resting + 10) at 40 s
        val c = T0 + 120_000
        t.feed(c, 60) { i -> (150 - 2 * i).coerceAtLeast(66) }
        assertTrue(t.done)
        assertEquals(40, t.view().cooledS)
        b.now = c + 60_000
        val res = t.results()
        assertEquals(listOf("lab.warmup", "lab.cooldown"), res.map { it.key })
        assertEquals(45.0, res[0].value, 1e-9)
        assertEquals(40.0, res[1].value, 1e-9)
    }

    @Test fun warm_never_reached_keeps_nothing_and_needs_zones() {
        val t = WarmTest(Bench(zonesState).env, "3")
        t.start(T0)
        t.feed(T0, 60) { 120 }
        t.stop(T0 + 60_000)
        assertTrue(t.results().isEmpty())
        val u = WarmTest(Bench(UiState()).env, "2")
        u.start(T0)
        assertTrue(u.done)
        assertNotNull(u.view().bad)
        assertTrue(u.results().isEmpty())
    }

    @Test fun warm_hold_breaks_on_a_dip() {
        val reads = (0 until 30).map { T0 + it * 1000L to if (it == 10) 120 else 140 }
        // the span starts after the dip at 10 s
        assertEquals(T0 + 11_000, WarmTest.heldSince(reads, T0 + 29_000, 15, T0) { it >= 135 })
        assertNull(WarmTest.heldSince(reads.take(20), T0 + 19_000, 15, T0) { it >= 135 })
    }

    // ---------------------------------------------------------------- A5

    @Test fun calm_spike_while_still_is_timed() {
        val b = Bench()
        val c = CalmSpotter(b.env)
        var t = T0
        fun feed(secs: Int, bpm: (Int) -> Int) { for (i in 0 until secs) { c.onBpm(t, bpm(i)); c.onTick(t); t += 1000 } }
        feed(150) { 70 }
        // a spike: 100 for 10 s with a peak of 106, then a fall of 2 a second back to 70
        feed(10) { i -> if (i == 6) 106 else 100 }
        val peakT = T0 + 156_000
        feed(15) { i -> 100 - 2 * (i + 1) }
        feed(30) { 71 }
        val r = b.kept.single()
        assertEquals("lab.calm", r.key)
        assertEquals(peakT, r.t)
        // settled from the first reading of 10 s within 75: 100 − 2·13 = 74 at 160 + 12 s
        assertEquals(16.0, r.value, 1.0)
        assertTrue(r.extra.contains("peak 106 bpm from 70 bpm"))
    }

    @Test fun calm_ignores_spikes_while_moving() {
        val b = Bench(UiState(spm = 110))
        val c = CalmSpotter(b.env)
        var t = T0
        for (i in 0 until 240) { c.onBpm(t, if (i in 150..170) 105 else 70); t += 1000 }
        assertTrue(b.kept.isEmpty())
    }

    // ---------------------------------------------------------------- A21

    @Test fun held_peak_keeps_the_day_best_and_raises_a_kept_maximum() {
        val b = Bench()
        val h = HeldPeak(b.env, utc)
        var t = T0
        fun feed(secs: Int, bpm: (Int) -> Int) { for (i in 0 until secs) { h.onBpm(t, bpm(i)); h.onTick(t); t += 1000 } }
        // a 15-second plateau at 171-174 with a one-second spike to 190 before it
        feed(20) { i -> if (i == 5) 190 else 120 + i * 2 }
        feed(15) { i -> 171 + i % 4 }
        feed(90) { 110 }
        val held = b.kept.filter { it.key == RealMax.HELD }
        assertEquals(1, held.size)
        assertEquals(171.0, held[0].value, 1e-9)
        // no maximum worked out yet: none is made up from one live peak
        assertTrue(b.kept.none { it.key == RealMax.KEY })
        // with a kept maximum of 165 (the screen's), a new held peak raises it
        b.kept += LabResult(t, RealMax.KEY, 165.0)
        val h2 = HeldPeak(b.env, utc)
        var u = t + 86_400_000L
        for (i in 0 until 100) { h2.onBpm(u, if (i < 20) 176 else 100); h2.onTick(u); u += 1000 }
        assertEquals(176.0, b.kept.last { it.key == RealMax.KEY }.value, 1e-9)
    }

    @Test fun real_max_from_synced_minutes() {
        val d = LocalDate.of(2026, 11, 20)
        val n = 1440
        val hr = IntArray(n) { if (it in 600..700) 120 else 0 }
        val lo = IntArray(n) { if (it in 600..700) 110 else 0 }
        lo[650] = 172; hr[650] = 175
        // an edge minute (no worn neighbour) with a higher low is not used
        hr[900] = 190; lo[900] = 188
        val m = Minutes(d, hr, IntArray(n), lo, IntArray(n) { hr[it] })
        val p = RealMax.synced(mapOf(d to m), 5, utc)!!
        assertEquals(172, p.bpm)
        assertEquals(d.atStartOfDay(utc).toInstant().toEpochMilli() + 650 * 60_000L, p.t)
        assertTrue(p.synced)
        // a band that reads too seldom, or old files without lows: nothing
        assertNull(RealMax.synced(mapOf(d to m), 60, utc))
        assertNull(RealMax.synced(mapOf(d to Minutes(d, hr, IntArray(n))), 5, utc))
    }

    @Test fun real_max_live_window_and_use() {
        val now = T0
        val r = listOf(
            LabResult(now - 100 * 86_400_000L, RealMax.HELD, 190.0),
            LabResult(now - 10 * 86_400_000L, RealMax.HELD, 178.0),
            LabResult(now - 5 * 86_400_000L, RealMax.HELD, 170.0),
        )
        assertEquals(178, RealMax.live(r, now)!!.bpm)
        assertEquals(180, RealMax.best(RealMax.live(r, now), RealMax.Peak(180, now, true))!!.bpm)
        assertNull(RealMax.unusable(178, 35, 60))
        assertNotNull(RealMax.unusable(150, 35, 60)) // under 90 % of 185
        assertNotNull(RealMax.unusable(178, null, 60))
        assertNotNull(RealMax.unusable(80, 35, 60))
    }

    // ---------------------------------------------------------------- A7

    @Test fun keytel_formula() {
        // male, 80 kg, 35 years, 140 bpm: (−55.0969 + 88.326 + 15.904 + 7.0595) / 4.184
        assertEquals(13.43, LiveBurn.keytel(140.0, 80.0, 35, true), 0.01)
        // female, 60 kg, 30 years, 140 bpm: (−20.4022 + 62.608 − 7.578 + 2.22) / 4.184
        assertEquals(8.81, LiveBurn.keytel(140.0, 60.0, 30, false), 0.01)
    }

    @Test fun burn_minutes_round_trip() {
        val v = listOf(5L to 120, 3L to 90, 5L to 121, 4L to 999)
        assertEquals("3:90,5:120", LiveBurn.format(LiveBurn.parse(LiveBurn.format(v.filter { it.second < 999 }.distinctBy { it.first }))))
        assertTrue(LiveBurn.parse("x,1:2,3").isEmpty())
    }

    @Test fun burn_since_the_sync() {
        val mins = listOf(99L to 150, 101L to 150, 102L to 70, 103L to 120)
        val s = LiveBurn.since(mins, 100, 110, 80.0, 35, true, 1.2)!!
        // 99 is before the sync; 101 and 103 by the formula, 102 at the resting rate
        assertEquals(3, s.live)
        assertEquals(2, s.worked)
        assertEquals(10, s.span)
        val want = LiveBurn.keytel(150.0, 80.0, 35, true) + 1.2 + LiveBurn.keytel(120.0, 80.0, 35, true)
        assertEquals(want, s.kcal, 1e-9)
        // no resting rate: the quiet minute is not counted; no sex: no estimate at all
        assertEquals(1, LiveBurn.since(mins, 100, 110, 80.0, 35, true, null)!!.skipped)
        assertNull(LiveBurn.since(mins, 100, 110, 80.0, 35, null, 1.2))
    }

    @Test fun burn_rest_rate_from_the_band() {
        val newest = LocalDate.of(2026, 12, 6).atStartOfDay(utc).plusHours(12).toInstant()
        val d = BandDay(source = null, excluded = emptyMap(), totalKcal = 1300.0, activeKcal = 400.0, newest = newest, readAt = newest)
        assertEquals(900.0 / 720, LiveBurn.restRate(d, utc)!!, 1e-9)
        assertNull(LiveBurn.restRate(d.copy(activeKcal = null), utc))
        assertNull(LiveBurn.restRate(d.copy(newest = newest.minusSeconds(11 * 3600 + 1800)), utc))
    }

    @Test fun burn_now_only_from_90_bpm() {
        assertNull(LiveBurn.now(List(30) { 80 }, 80.0, 35, true))
        assertEquals(LiveBurn.keytel(130.0, 80.0, 35, true), LiveBurn.now(List(30) { 130 }, 80.0, 35, true)!!, 1e-9)
        assertNull(LiveBurn.now(List(30) { 130 }, null, 35, true))
    }

    @Test fun burn_log_keeps_full_minutes_after_the_sync() {
        val sync = Instant.ofEpochMilli(T0).minusSeconds(120)
        val b = Bench(UiState(history = BandDay(source = null, excluded = emptyMap(), newest = sync, readAt = sync)))
        val log = BurnLog(b.env)
        val m0 = (T0 / 60_000) * 60_000
        // minute 1: 30 readings at 100; minute 2: 10 readings (too few); then a tick into minute 3
        for (i in 0 until 30) log.onBpm(m0 + i * 2000L, 100)
        for (i in 0 until 10) log.onBpm(m0 + 60_000 + i * 1000L, 140)
        log.onTick(m0 + 120_000)
        assertEquals(listOf(m0 / 60_000 to 100), LiveBurn.parse(b.prefs[LiveBurn.PREF]))
        assertFalse(b.prefs[LiveBurn.PREF]!!.contains(":140"))
    }
}
