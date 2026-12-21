package app.small.airlive

import android.hardware.Sensor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.14b fork A renders: the session games X3-X7 in Heart tests > Games (before, running, paused or resting, result) and the
 * Games list with their personal bests. Made-up data only: every trace below is an invented curve of heart readings, taps
 * and motion fed through the real game logic (Arcade.kt); the older results are invented numbers.
 */

internal object AS {
    private val now = Sample.now.toEpochMilli()
    private const val DAY = 86_400_000L
    private const val G = 9.80665f
    private class C(var t: Long)

    /** The sample with a live band and zones (age 35, the band's resting heart rate). */
    val live: UiState = CS.ui.copy(age = 35, connected = true, bpm = 128, hrStaleS = 0)
    private val b: List<Int> = (live.zones ?: Zones(35, 60)).bounds
    private val today = Sample.now.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    private val hold: LadderHold = LadderMath.hold(live.ins?.fitness, live.ins?.year.orEmpty(), today)

    private fun env(c: C, results: List<LabResult> = emptyList()) = LabEnv(ui = { live }, now = { c.t }, results = { results })

    /** Run a made-up session twice: once to learn its length, then so that it ends now. */
    private fun <T> endingNow(run: (Long) -> Pair<T, Long>): T = run(now - run(0L).second).first

    private fun at(daysAgo: Int, hour: Int) = now - daysAgo * DAY - (19 - hour) * 3_600_000L

    // ---------------------------------------------------------------- X3 heart ladder

    private val ladderOlder = listOf(Triple(13, 3, 262), Triple(8, 4, 341), Triple(4, 4, 318)).flatMap { (d, n, secs) ->
        val extra = "squats; holds of ${hold.secs} s; top zone 4; $n of 4 rungs; ${n * 11} squats counted by the phone"
        val t = at(d, 8)
        listOf(LabResult(t, ArcadeKeys.LADDER, n.toDouble(), extra), LabResult(t, ArcadeKeys.LADDER_TIME, secs.toDouble(), extra))
    }

    /** A heart that heads for the middle of each step's zone (faster up than down), a squat every 2 s on the climbs (the
     *  motion sensor at 25 readings a second); it runs until [until] (or every step is held), then pauses [pauseS] s. */
    private fun ladderSim(t0: Long, until: (LadderRun) -> Boolean, pauseS: Int = 0): Pair<LadderTest, Long> {
        val c = C(t0)
        val t = LadderTest(env(c, ladderOlder), LadderArg(LadderMove.SQUATS, hold.secs, 4, b))
        t.start(t0)
        var hr = 92.0
        var ms = 0L
        for (k in 1..900) {
            val v = t.view()
            if (v.done || until(v)) break
            val rung = v.rung ?: break
            val climb = rung.kind == RungKind.CLIMB
            val lo = if (rung.zone <= 0) b[0] - 18 else b[rung.zone - 1]
            val hi = if (rung.zone <= 0) b[0] - 1 else if (rung.zone < 5) b[rung.zone] - 1 else b[4] + 12
            val aim = (lo + hi) / 2.0 + if (climb) 2.0 else -2.0
            hr += (aim - hr) * (if (aim > hr) 0.07 else 0.04)
            for (i in 0 until 25) {
                val tm = ms + i * 40
                val g = if (climb) 1f + 0.32f * sin(2 * PI * tm / 2000.0).toFloat() else 1f
                t.onSensor(Sensor.TYPE_ACCELEROMETER, tm * 1_000_000L, floatArrayOf(0f, 0f, g * G))
            }
            ms += 1000
            c.t = t0 + ms
            t.onBpm(c.t, (hr + 1.6 * sin(k / 2.3)).roundToInt(), emptyList())
            t.onTick(c.t)
        }
        if (pauseS > 0) {
            // paused: the band keeps sending (the heart eases), nothing is counted
            t.act("pause")
            for (p in 1..pauseS) {
                hr += (112.0 - hr) * 0.04
                ms += 1000
                c.t = t0 + ms
                t.onBpm(c.t, hr.roundToInt(), emptyList())
                t.onTick(c.t)
            }
        }
        return t to ms
    }

    val ladderBefore = live.copy(lab = LabUi(results = ladderOlder))
    val ladderClimbing = live.copy(lab = LabUi(
        run = endingNow { ladderSim(it, { v -> v.rung == LadderRung(RungKind.CLIMB, 3) && v.stepSecs >= 17 }) }.view(), running = true, results = ladderOlder,
    ))
    val ladderBreathing = live.copy(lab = LabUi(
        run = endingNow { ladderSim(it, { v -> v.rung == LadderRung(RungKind.DOWN, 2) && v.stepSecs >= 9 }) }.view(), running = true, results = ladderOlder,
    ))
    val ladderPaused = live.copy(lab = LabUi(
        run = endingNow { ladderSim(it, { v -> v.rung == LadderRung(RungKind.CLIMB, 2) && v.stepSecs >= 12 }, pauseS = 40) }.view(), running = true, results = ladderOlder,
    ))
    private val ladderDone = endingNow { ladderSim(it, { false }) }
    private val ladderKept = ladderDone.results()
    val ladderResult = live.copy(lab = LabUi(run = ladderDone.view(), results = ladderOlder + ladderKept, justKept = ladderKept))

    // ---------------------------------------------------------------- X4 beat tap

    private val smoothTest = LabResult(at(20, 9), BeatMath.SMOOTH_KEY, 64.0, "made-up smoothing test")
    private val beatOlder = listOf(Triple(12, 58, 47), Triple(7, 49, 55), Triple(3, 44, 61)).flatMap { (d, gap, share) ->
        val extra = "compared with the band's heart rate; ${60 + d} tap gaps measured; ${d % 4} left out; the band smooths its number (smoothing test)"
        val t = at(d, 21)
        listOf(LabResult(t, ArcadeKeys.BEAT_GAP, gap.toDouble(), extra), LabResult(t, ArcadeKeys.BEAT_SHARE, share.toDouble(), extra))
    }
    private val beatAll = listOf(smoothTest) + beatOlder
    private val tapNoise = listOf(-40, 95, 70, -15, 130, -100, 5, 35, -125, 20, -30, 55)

    /** A heart near 68 bpm and taps that follow it with a made-up spread (one beat missed), for [secs] seconds. */
    private fun beatSim(t0: Long, secs: Int): Pair<BeatTapTest, Long> {
        val c = C(t0)
        val t = BeatTapTest(env(c, beatAll))
        t.start(t0)
        var nextTap = t0 + 1_400L
        var i = 0
        for (ms in 0..secs * 1000 step 20) {
            c.t = t0 + ms
            val bpm = 68 + (3 * sin(ms / 9000.0)).roundToInt()
            if (ms % 1000 == 0) { t.onBpm(c.t, bpm, emptyList()); t.onTick(c.t) }
            if (c.t >= nextTap) {
                t.act("tap:${c.t}")
                nextTap = c.t + BeatMath.heartMs(bpm) + tapNoise[i % tapNoise.size] + if (i == 23) 640 else 0
                i++
            }
            if (t.done) break
        }
        return t to (c.t - t0)
    }

    val beatBefore = live.copy(lab = LabUi(results = beatAll))
    val beatRunning = live.copy(lab = LabUi(run = endingNow { beatSim(it, 34) }.view(), running = true, results = beatAll))
    private val beatDone = endingNow { beatSim(it, 61) }
    private val beatKept = beatDone.results()
    val beatResult = live.copy(lab = LabUi(run = beatDone.view(), results = beatAll + beatKept, justKept = beatKept))

    // ---------------------------------------------------------------- X5 shadow-boxing rounds

    private val boxOlder = listOf(Triple(10, 78.3, 38.0), Triple(6, 82.7, 41.3), Triple(2, 85.0, 43.7)).flatMap { (d, p, drop) ->
        val extra = "3 rounds of 60 s; punches ${p.roundToInt() + 2} / ${p.roundToInt()} / ${p.roundToInt() - 2}; peaks 164 / 167 / 169 bpm; drops ${drop.roundToInt() + 1} / ${drop.roundToInt()} / ${drop.roundToInt() - 1} bpm"
        val t = at(d, 18)
        listOf(LabResult(t, ArcadeKeys.PUNCHES, p, extra), LabResult(t, ArcadeKeys.BOX_DROP, drop, extra))
    }

    /** Punches about every 0.6-0.8 s in the work (a little slower each round), a heart that rises in the work and falls in
     *  the rest; the linear acceleration sensor at 50 readings a second, until active second [toS]. */
    private fun boxSim(t0: Long, toS: Int): Pair<BoxTest, Long> {
        val c = C(t0)
        val t = BoxTest(env(c, boxOlder), "3")
        t.start(t0)
        var hr = 96.0
        var nextPunch = 0L
        var n = 0
        for (ms in 0..toS * 1000 step 20) {
            c.t = t0 + ms
            val (ph, k, _) = BoxMath.at(ms / 1000, 3)
            if (ms % 1000 == 0) {
                val aim = when (ph) { BoxPhase.WORK -> 166.0 + 3 * k; BoxPhase.REST -> 112.0 + 4 * k; else -> 96.0 }
                hr += (aim - hr) * (if (aim > hr) 0.055 else 0.04)
                t.onBpm(c.t, hr.roundToInt(), emptyList())
                t.onTick(c.t)
            }
            val hit = ph == BoxPhase.WORK && ms >= nextPunch
            if (hit) { nextPunch = ms + 680L + 60 * k + (90 * sin(n * 1.7)).roundToInt(); n++ }
            val g = if (hit) 2.3f else 0.15f + 0.1f * sin(ms / 170.0).toFloat()
            t.onSensor(Sensor.TYPE_LINEAR_ACCELERATION, ms * 1_000_000L, floatArrayOf(g * G * 0.8f, g * G * 0.6f, 0f))
            if (t.done) break
        }
        return t to (c.t - t0)
    }

    val boxBefore = live.copy(lab = LabUi(results = boxOlder))
    val boxRound = live.copy(lab = LabUi(run = endingNow { boxSim(it, 147) }.view(), running = true, results = boxOlder))
    val boxRest = live.copy(lab = LabUi(run = endingNow { boxSim(it, 223) }.view(), running = true, results = boxOlder))
    private val boxDone = endingNow { boxSim(it, 365) }
    private val boxKept = boxDone.results()
    val boxResult = live.copy(lab = LabUi(run = boxDone.view(), results = boxOlder + boxKept, justKept = boxKept))

    // ---------------------------------------------------------------- X6 plank and wall-sit holds

    private val holdOlder = listOf(Triple(11, 64, 18), Triple(6, 78, 22), Triple(2, 85, 24)).flatMap { (d, secs, rise) ->
        val extra = "no form notes; ended when the phone tipped past 45 degrees; heart 84 to ${84 + rise} bpm"
        val t = at(d, 7)
        listOf(LabResult(t, ArcadeKeys.PLANK, secs.toDouble(), extra), LabResult(t, ArcadeKeys.PLANK_RISE, rise.toDouble(), extra))
    } + listOf(LabResult(at(9, 7), ArcadeKeys.WALL_SIT, 71.0, "no form notes; ended when you pressed Stop; heart 86 to 112 bpm"),
        LabResult(at(9, 7), ArcadeKeys.WALL_SIT_RISE, 26.0, "no form notes; ended when you pressed Stop; heart 86 to 112 bpm"))

    /** Gravity of a flat phone turned [sag] degrees about its side-to-side axis and [tilt] about its length (m/s²). */
    private fun gravity(sag: Double, tilt: Double): FloatArray {
        val p = Math.toRadians(sag)
        val q = Math.toRadians(tilt)
        return floatArrayOf((9.81 * sin(q) * cos(p)).toFloat(), (9.81 * sin(p)).toFloat(), (9.81 * cos(q) * cos(p)).toFloat())
    }

    /** A plank: 1.8 s of settling, a slow sag drift, a sag at 31 s and a tilt at 70 s, a tip at [tipAt] ms; a heart rising
     *  from 84 bpm; the gravity sensor every 100 ms until [toMs]. */
    private fun holdSim(t0: Long, toMs: Int, tipAt: Int? = null): Pair<HoldTest, Long> {
        val c = C(t0)
        val t = HoldTest(env(c, holdOlder), "plank")
        t.start(t0)
        for (ms in 0..toMs step 100) {
            c.t = t0 + ms
            val s = ms / 1000.0
            if (ms % 1000 == 0) {
                t.onBpm(c.t, (84 + 30 * (1 - exp(-s / 45))).roundToInt() + (ms / 1000) % 3 - 1, emptyList())
                t.onTick(c.t)
            }
            val settling = ms < 1_800
            val sag = when {
                settling -> 6.0 * sin(ms / 90.0)
                tipAt != null && ms >= tipAt -> 58.0
                s in 31.0..34.5 -> 13.5
                else -> 1.5 + 4.5 * (s / 90.0) + 0.6 * sin(s * 1.3)
            }
            val tilt = when {
                settling -> 4.0 * cos(ms / 70.0)
                s in 70.0..73.0 -> -12.5
                else -> -1.2 + 0.8 * sin(s / 3.0)
            }
            t.onSensor(Sensor.TYPE_GRAVITY, ms * 1_000_000L, gravity(sag, tilt))
            if (t.done) break
        }
        return t to (c.t - t0)
    }

    val holdBefore = live.copy(lab = LabUi(results = holdOlder))
    val holdRunning = live.copy(lab = LabUi(run = endingNow { holdSim(it, 52_000) }.view(), running = true, results = holdOlder))
    private val holdDone = endingNow { holdSim(it, 100_000, tipAt = 94_000) }
    private val holdKept = holdDone.results()
    val holdResult = live.copy(lab = LabUi(run = holdDone.view(), results = holdOlder + holdKept, justKept = holdKept))

    // ---------------------------------------------------------------- X7 skipping counter

    private val skipOlder = listOf(Triple(12, 124.6, 121.4), Triple(7, 128.2, 118.9), Triple(3, 131.0, 116.2)).flatMap { (d, rate, beats) ->
        val extra = "${200 + d * 3} jumps; 1:42 of skipping; average heart rate ${(rate * beats / 100).roundToInt()} bpm from 102 readings"
        val t = at(d, 17)
        listOf(LabResult(t, ArcadeKeys.SKIP_RATE, rate, extra), LabResult(t, ArcadeKeys.SKIP_BEATS, beats, extra))
    }

    /** Skipping with the phone in a pocket (a jump each 0.46 s, then each 0.44 s from 70 s), standing still in [stops], a heart
     *  rising towards 162 bpm; the motion sensor at 50 readings a second until [toMs], then End session when [end]. */
    private fun skipSim(t0: Long, toMs: Int, stops: List<IntRange>, end: Boolean): Pair<SkipTest, Long> {
        val c = C(t0)
        val t = SkipTest(env(c, skipOlder))
        t.start(t0)
        var hr = 98.0
        for (ms in 0..toMs step 20) {
            c.t = t0 + ms
            val still = stops.any { ms in it }
            if (ms % 1000 == 0) {
                hr += ((if (still) 120.0 else 162.0) - hr) * (if (still) 0.05 else 0.03)
                t.onBpm(c.t, hr.roundToInt(), emptyList())
                t.onTick(c.t)
            }
            val period = if (ms < 70_000) 460 else 440
            val off = ms % period
            val g = if (still) 1f else when {
                off in 100 until 200 -> 0.25f
                off == 200 -> 2.6f
                else -> 1f + 0.1f * sin(off / 40.0).toFloat()
            }
            t.onSensor(Sensor.TYPE_ACCELEROMETER, ms * 1_000_000L, floatArrayOf(0f, 0f, g * G))
        }
        if (end) t.stop(c.t)
        return t to (c.t - t0)
    }

    val skipBefore = live.copy(lab = LabUi(results = skipOlder))
    val skipRunning = live.copy(lab = LabUi(run = endingNow { skipSim(it, 72_000, listOf(40_000..44_000), false) }.view(), running = true, results = skipOlder))
    private val skipDone = endingNow { skipSim(it, 180_000, listOf(40_000..44_000, 95_000..98_500), true) }
    private val skipKept = skipDone.results()
    val skipResult = live.copy(lab = LabUi(run = skipDone.view(), results = skipOlder + skipKept, justKept = skipKept))

    // ---------------------------------------------------------------- Heart tests > Games

    /** Every game's kept results, a plank running. */
    val testsGames = live.copy(lab = LabUi(
        run = holdRunning.lab.run, running = true, results = ladderOlder + beatOlder + boxOlder + holdOlder + skipOlder,
    ))
}

/**
 * Heart tests > Games alone on a detail frame: the rows as ClearLab.kt's tests list draws them (the section sits below the
 * 4600-pixel render of the whole list).
 */
@Composable
private fun GamesAlone(s: UiState) {
    Section("Games") {
        RowGroup {
            LabKinds.games.forEachIndexed { i, k ->
                if (i > 0) Divider()
                val best = k.key?.let { gameBest(it, s) }
                ListRow(
                    k.name,
                    best?.let { "Personal best · ${labWhen(it.t)}" } ?: k.takes,
                    labIcon(k.id),
                    value = best?.let { labValue(it) },
                    pill = if (s.lab.running && s.lab.run?.kind == k.id) Tone.NEUTRAL to "Running" else null,
                    chevron = true,
                ) {}
            }
        }
    }
}

private fun Paparazzi.aAlone(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72))) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearArcadeShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun game(id: String) = listOf("tests", "test:$id")

    @Test fun testsGamesAlone() = paparazzi.aAlone(AS.testsGames, "Heart tests") { GamesAlone(it) }

    // X3
    @Test fun ladderBefore() = paparazzi.both(AS.ladderBefore, tab = 1, stack = game(ArcadeTests.LADDER))
    @Test fun ladderClimbing() = paparazzi.both(AS.ladderClimbing, tab = 1, stack = game(ArcadeTests.LADDER))
    @Test fun ladderBreathing() = paparazzi.both(AS.ladderBreathing, tab = 1, stack = game(ArcadeTests.LADDER))
    @Test fun ladderPaused() = paparazzi.both(AS.ladderPaused, tab = 1, stack = game(ArcadeTests.LADDER))
    @Test fun ladderResult() = paparazzi.both(AS.ladderResult, tab = 1, stack = game(ArcadeTests.LADDER))

    // X4
    @Test fun beatTapBefore() = paparazzi.both(AS.beatBefore, tab = 1, stack = game(ArcadeTests.BEAT))
    @Test fun beatTapRunning() = paparazzi.both(AS.beatRunning, tab = 1, stack = game(ArcadeTests.BEAT))
    @Test fun beatTapResult() = paparazzi.both(AS.beatResult, tab = 1, stack = game(ArcadeTests.BEAT))

    // X5
    @Test fun boxBefore() = paparazzi.both(AS.boxBefore, tab = 1, stack = game(ArcadeTests.BOX))
    @Test fun boxRound() = paparazzi.both(AS.boxRound, tab = 1, stack = game(ArcadeTests.BOX))
    @Test fun boxRest() = paparazzi.both(AS.boxRest, tab = 1, stack = game(ArcadeTests.BOX))
    @Test fun boxResult() = paparazzi.both(AS.boxResult, tab = 1, stack = game(ArcadeTests.BOX))

    // X6
    @Test fun holdBefore() = paparazzi.both(AS.holdBefore, tab = 1, stack = game(ArcadeTests.HOLDS))
    @Test fun holdRunning() = paparazzi.both(AS.holdRunning, tab = 1, stack = game(ArcadeTests.HOLDS))
    @Test fun holdResult() = paparazzi.both(AS.holdResult, tab = 1, stack = game(ArcadeTests.HOLDS))

    // X7
    @Test fun skipBefore() = paparazzi.both(AS.skipBefore, tab = 1, stack = game(ArcadeTests.SKIP))
    @Test fun skipRunning() = paparazzi.both(AS.skipRunning, tab = 1, stack = game(ArcadeTests.SKIP))
    @Test fun skipResult() = paparazzi.both(AS.skipResult, tab = 1, stack = game(ArcadeTests.SKIP))
}
