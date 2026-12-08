package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * 4.0 demo clip (AIR_FRAMES=1 only), 15 frames a second, from the real screen code with made-up data and beats: Setup,
 * a guide step and its tick, Today, Heart now pulsing on each beat, a number's history being scrubbed, the hourly
 * circuit counting reps, a recovery result, Sleep and Trends. The sound cues (the app's own sounds: a beat per heartbeat
 * on Heart now, a tick per rep, the recovery chime) come from the same timeline ([ClearCuesTest] writes them).
 */
class ClearFramesTest {
    @get:Rule
    val paparazzi = clearPaparazzi()

    @Test fun frames0() = frames(0, 75)
    @Test fun frames1() = frames(75, 150)
    @Test fun frames2() = frames(150, Int.MAX_VALUE)

    private fun frames(from: Int, to: Int) {
        if (System.getenv("AIR_FRAMES") != "1") return
        for (f in from until minOf(Clip40.N, to)) {
            val (sc, lt) = Clip40.at(f / 15f)
            val st = sc.ui(lt)
            paparazzi.snapshot(name = "f%03d".format(f)) {
                AirTheme(sc.dark) {
                    CompositionLocalProvider(
                        LocalStill provides true, LocalClock provides sampleClock, LocalDark provides sc.dark, LocalBeats provides Clip40.beats(st),
                        LocalPulseAt provides (if (sc.pulse) sc.t0 + lt else null), LocalPick provides sc.pick?.invoke(lt),
                    ) { ClearApp(st, noop40, sc.tab, sc.stack, null, null) }
                }
            }
        }
    }
}

/** The clip's timeline: each scene shows one screen for [Scene.secs]; [Scene.ui] and [Scene.pick] may move with the scene's own time. */
internal object Clip40 {
    class Scene(
        val name: String, val tab: Int, val stack: List<String>, val dark: Boolean, val secs: Float,
        val ui: (Float) -> UiState, val pulse: Boolean = false, val t0: Float = 0f, val pick: ((Float) -> Int)? = null,
        val cues: (Scene) -> List<Pair<Float, String>> = { emptyList() },
    )

    /** Sounds on (the clip plays them), the heartbeat sound too: what the Heart now and circuit scenes show. */
    private val loud: UiState = CS.ui.copy(settings = CS.ui.settings.copy(sounds = true, heartSound = true))
    private val granted = SetupSamples.guide(GuideKind.LOCATION_ALWAYS, SetupStep.LOCATION_ALWAYS, setOf(SetupStep.DIALOGS, SetupStep.HEALTH), back = true)
    private val circuit: UiState = Sample32.circuit.copy(setup = loud.setup, settings = loud.settings, hist = loud.hist)
    private const val REP_EVERY = 0.45f

    /** Reps of the second exercise go 11, 12, ... one every [REP_EVERY] s from 0.3 s. */
    private fun reps(lt: Float): Int = 11 + if (lt < 0.3f) 0 else 1 + ((lt - 0.3f) / REP_EVERY).toInt()

    private fun circuitAt(lt: Float): UiState {
        val live = circuit.burn.live ?: return circuit
        return circuit.copy(burn = circuit.burn.copy(live = live.copy(reps = live.reps.mapIndexed { i, r -> if (i == live.index) reps(lt) else r })))
    }

    fun beats(st: UiState): BeatFeed = SampleBeats(sampleRr(st.bpm ?: 72))

    val scenes: List<Scene> = listOf(
        Scene("setup", 0, emptyList(), false, 1.2f, { SetupSamples.overview() }),
        Scene("guide", 0, emptyList(), false, 1.0f, { SetupSamples.location }),
        Scene("granted", 0, emptyList(), false, 0.5f, { granted }),
        Scene("today", 0, emptyList(), false, 1.4f, { CS.ui }),
        // Heart now in dark: the heart pulses on each made-up beat, the clip plays the app's beat sound with it
        Scene("heart", 1, listOf("live"), true, 2.8f, { loud }, pulse = true, t0 = 2f, cues = { sc -> beatCues(sc) }),
        // a number's history: the finger scrubs back across 12 days (haptic only, no sound)
        Scene("rest", 1, listOf("number:rest"), true, 1.8f, { CS.hist("rest") }, pick = { lt -> 29 - (lt / 1.8f * 13).toInt().coerceIn(0, 12) }),
        Scene("circuit", 2, listOf("circuit-run"), false, 2.2f, ::circuitAt, cues = { sc -> repCues(sc) }),
        Scene("recovery", 1, listOf("recovery"), false, 1.2f, { loud }, cues = { listOf(0.25f to "chime") }),
        Scene("sleep", 3, emptyList(), true, 1.0f, { CS.ui }),
        Scene("trends", 4, emptyList(), true, 1.0f, { CS.ui }),
    )

    val starts: List<Float> = scenes.runningFold(0f) { a, s -> a + s.secs }
    val seconds: Float = starts.last()
    val N: Int = (seconds * 15).toInt()

    fun at(t: Float): Pair<Scene, Float> {
        val i = scenes.indices.lastOrNull { starts[it] <= t + 1e-4f } ?: 0
        return scenes[i] to (t - starts[i])
    }

    /** Scene-local times of each beat the heart shows (the same made-up feed the frames use). */
    private fun beatCues(sc: Scene): List<Pair<Float, String>> {
        val feed = beats(sc.ui(0f))
        val out = ArrayList<Pair<Float, String>>()
        var last = feed.count(sc.t0)
        for (ms in 1..(sc.secs * 1000).toInt()) {
            val c = feed.count(sc.t0 + ms / 1000f)
            if (c != last) { out += ms / 1000f to "beat"; last = c }
        }
        return out
    }

    private fun repCues(sc: Scene): List<Pair<Float, String>> {
        val out = ArrayList<Pair<Float, String>>()
        var last = reps(0f)
        for (ms in 1..(sc.secs * 1000).toInt()) {
            val r = reps(ms / 1000f)
            if (r != last) { out += ms / 1000f to "tick"; last = r }
        }
        return out
    }

    fun cues(): List<Pair<Float, String>> = scenes.flatMapIndexed { i, s -> s.cues(s).map { (c, n) -> starts[i] + c to n } }.sortedBy { it.first }
}

/** Writes the clip's cue list (time, sound) and scene starts (frame, name) for the mix; checks every cue falls inside the clip. */
class ClearCuesTest {
    @Test fun cues() {
        val c = Clip40.cues()
        assertTrue(c.isNotEmpty() && c.all { it.first >= 0f && it.first < Clip40.seconds })
        assertTrue(c.count { it.second == "beat" } >= 3 && c.count { it.second == "tick" } >= 3)
        assertTrue(Clip40.seconds in 10f..15f)
        System.getenv("AIR_WAV_DIR")?.let { d ->
            File(d, "cues40.txt").writeText(c.joinToString("") { "%.3f %s\n".format(java.util.Locale.US, it.first, it.second) })
            File(d, "scenes40.txt").writeText(Clip40.scenes.indices.joinToString("") { "%d %s\n".format(Math.round(Clip40.starts[it] * 15), Clip40.scenes[it].name) })
        }
    }
}
