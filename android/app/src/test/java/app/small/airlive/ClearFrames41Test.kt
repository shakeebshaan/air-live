package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Clock
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 4.1 demo clip (AIR_FRAMES=1 only), 15 frames a second, from the real screen code with made-up data: the Heart tests
 * list, the breathing coach pacing (its tick at each turn), a stand-up result, the interval trainer, the walk test, the
 * balance test, Buzz the band too (asking the band, then buzzed), link health in the Band sheet and a test number's
 * history being scrubbed. The sound cues are the app's own (tick, chime) from the same timeline ([ClearCues41Test]).
 */
class ClearFrames41Test {
    @get:Rule
    val paparazzi = clearPaparazzi()

    @Test fun frames0() = frames(0, 75)
    @Test fun frames1() = frames(75, 150)
    @Test fun frames2() = frames(150, Int.MAX_VALUE)

    private fun frames(from: Int, to: Int) {
        if (System.getenv("AIR_FRAMES") != "1") return
        for (f in from until minOf(Clip41.N, to)) {
            val (sc, lt) = Clip41.at(f / 15f)
            val st = sc.ui(lt)
            // the breathing scene runs the pacer on the clip's own clock (smooth), every other scene is drawn still
            val clock = if (sc.live) Clock.fixed(Sample.now.plusMillis((lt * 1000).toLong()), ZoneId.systemDefault()) else sampleClock
            paparazzi.snapshot(name = "f%03d".format(f)) {
                AirTheme(sc.dark) {
                    CompositionLocalProvider(
                        LocalStill provides !sc.live, LocalClock provides clock, LocalDark provides sc.dark,
                        LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalPick provides sc.pick?.invoke(lt),
                    ) {
                        val alone = sc.alone
                        if (alone != null) Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(alone, null) { BuzzSection(st) } }
                        else ClearApp(st, noop40, sc.tab, sc.stack, sc.sheet, null)
                    }
                }
            }
        }
    }
}

/** The clip's timeline: each scene shows one screen for [Scene.secs]; [Scene.ui] and [Scene.pick] may move with the scene's own time. */
internal object Clip41 {
    class Scene(
        val name: String, val tab: Int, val stack: List<String>, val dark: Boolean, val secs: Float,
        val ui: (Float) -> UiState, val sheet: String? = null, val alone: String? = null, val live: Boolean = false,
        val pick: ((Float) -> Int)? = null, val cues: (Scene) -> List<Pair<Float, String>> = { emptyList() },
    )

    private val loud: UiState = TL.withKept.copy(settings = CS.ui.settings.copy(sounds = true))
    private val now = Sample.now.toEpochMilli()

    // A3: the pacer 43.5 s in, at 1x; the trace grows with it (made-up 6-a-minute swing)
    private const val BREATH_FROM = 43.5f
    private val breathTrace = List(120) { i -> (68 + 0.02 * i + 4.5 * sin(2 * PI * (i + 0.5 - 1.5) / 10)).roundToInt() }
    private fun breathAt(lt: Float): UiState {
        val secs = (BREATH_FROM + lt).toInt()
        val run = BreathRun(t0 = now - (BREATH_FROM * 1000).toLong(), secs = secs, bpm = breathTrace[secs], trace = breathTrace.take(secs))
        return loud.copy(lab = LabUi(run = run, running = true, results = HLS.breathPast))
    }

    /** Ticks where the pacer turns (in and out every 5 s), as the test plays them. */
    private fun breathCues(sc: Scene): List<Pair<Float, String>> =
        (0 until (sc.secs * 1000).toInt()).filter { ms -> ms > 0 && ((BREATH_FROM * 1000).toInt() + ms) % 5000 == 0 }.map { it / 1000f to "tick" }

    // L2: the test button asks the band, then the band has buzzed
    private fun buzzAt(lt: Float): UiState = CS.ui.copy(
        buzz = if (lt < 0.8f) BuzzUi(on = true, busy = true) else BuzzUi(on = true, last = "Buzzed", lastOk = true, lastAt = now),
    )

    // a test number's history: the breathing sync, tries every few days for 6 weeks
    private val breathHistory: UiState = run {
        val def = Metrics.byKey.getValue("lab.breath")
        val n = 43
        val first = Sample34.today.minusDays((n - 1).toLong())
        val v = DoubleArray(n) { Double.NaN }
        listOf(0 to 52.0, 3 to 55.0, 6 to 54.0, 10 to 58.0, 13 to 57.0, 17 to 61.0, 20 to 60.0, 24 to 63.0, 27 to 66.0, 31 to 64.0,
            34 to 68.0, 38 to 70.0, 42 to 74.0).forEach { (i, x) -> v[i] = x }
        val data = SeriesData(def, first, v)
        TL.withKept.copy(hist = CS.ui.hist.copy(open = "lab.breath", data = data, weeks = Rollups.of(data, Level.WEEK), months = Rollups.of(data, Level.MONTH)))
    }

    // the history scene scrubs back over the 30-day chart's days that have a result (chart index = data index - 13)
    private val SCRUB = listOf(29, 25, 21, 18, 14, 11)

    val scenes: List<Scene> = listOf(
        Scene("tests", 1, listOf("tests"), false, 1.3f, { TL.withKept }),
        Scene("breathe", 1, listOf("tests", "test:breathe"), true, 3.0f, ::breathAt, live = true, cues = { sc -> breathCues(sc) }),
        Scene("stand", 1, listOf("tests", "test:standup"), false, 1.4f,
            { HLS.at(HLS.standDone, false, HLS.standPast, listOf(HLS.standKept)) }, cues = { listOf(0.2f to "chime") }),
        Scene("intervals", 1, listOf("tests", "test:intervals"), true, 1.4f, { HLS.at(HLS.intervalRunning, true) }),
        Scene("walk", 1, listOf("tests", "test:walk"), false, 1.3f, { LS.walkWalking }),
        Scene("balance", 1, listOf("tests", "test:balance"), false, 1.3f, { TP.balanceHold }),
        Scene("buzz", 2, emptyList(), false, 2.0f, ::buzzAt, alone = "Move reminder"),
        Scene("link", 0, emptyList(), true, 1.3f, { TL.linkGood }, sheet = "band"),
        Scene("history", 1, listOf("number:lab.breath"), true, 1.6f, { breathHistory },
            pick = { lt -> SCRUB[(lt / 1.6f * SCRUB.size).toInt().coerceIn(0, SCRUB.size - 1)] }),
    )

    val starts: List<Float> = scenes.runningFold(0f) { a, s -> a + s.secs }
    val seconds: Float = starts.last()
    val N: Int = (seconds * 15).toInt()

    fun at(t: Float): Pair<Scene, Float> {
        val i = scenes.indices.lastOrNull { starts[it] <= t + 1e-4f } ?: 0
        return scenes[i] to (t - starts[i])
    }

    fun cues(): List<Pair<Float, String>> = scenes.flatMapIndexed { i, s -> s.cues(s).map { (c, n) -> starts[i] + c to n } }.sortedBy { it.first }
}

/** Writes the 4.1 clip's cue list (time, sound) and scene starts (frame, name) for the mix; checks every cue falls inside the clip. */
class ClearCues41Test {
    @Test fun cues() {
        val c = Clip41.cues()
        assertTrue(c.isNotEmpty() && c.all { it.first >= 0f && it.first < Clip41.seconds })
        assertTrue(c.count { it.second == "tick" } >= 1 && c.count { it.second == "chime" } >= 1)
        assertTrue(Clip41.seconds in 10f..15f)
        System.getenv("AIR_WAV_DIR")?.let { d ->
            File(d, "cues41.txt").writeText(c.joinToString("") { "%.3f %s\n".format(java.util.Locale.US, it.first, it.second) })
            File(d, "scenes41.txt").writeText(Clip41.scenes.indices.joinToString("") { "%d %s\n".format(Math.round(Clip41.starts[it] * 15), Clip41.scenes[it].name) })
        }
    }
}
