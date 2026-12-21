package app.small.airlive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * 5.2 release: the G rows' clip frames (AIR_FRAMES=1 only), 25 a second, from the real screen code with the made-up
 * sample. Each segment pins its own clock, so every frame is that exact moment: a = Today with Body weather on Today
 * (G26) and the Show button (held still), b = the aurora (G1, LocalShowT), c = the glowing figure (G3), d = the
 * fly-over (G10, LocalFlyAt), e = the liquid rings sloshing (G4, LocalSloshPose), f = the warp tunnel (G12), g = the calm
 * sea (G12), h = the goal burst (G13, LocalMomentMs), i = Sky colours at sunrise then sunset with the rain falling (G15,
 * LocalClock + LocalRainAt; CLEAR only). REDLINE for all but i. A local script records them
 * (frames52.ps1) and joins them with the Today hold and a caption band (clip52.py). LocalShowClip leaves out the
 * still-frame note, as the app does with Motion in Show on.
 */
class G52FramesTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun today() = seg('a', 0, 1) { _ -> RedlineFrame(G52.today) }
    @Test fun aurora0() = seg('b', 0, 38) { f -> AuroraFrame(f) }
    @Test fun aurora1() = seg('b', 38, 75) { f -> AuroraFrame(f) }
    @Test fun glow() = seg('c', 0, 75) { f -> val t = 1f + f / FPS; RedlineFrame(CS.ui, listOf("show:hologram"), showT = t) }
    @Test fun fly0() = seg('d', 0, 63) { f -> FlyFrame(f) }
    @Test fun fly1() = seg('d', 63, 125) { f -> FlyFrame(f) }
    @Test fun liquid() = seg('e', 0, 75) { f ->
        val t = f / FPS
        // a damped slosh after a tilt: the surface swings back to level and the wave settles
        val tilt = 0.40f * cos(2.4f * t) * exp(-0.45f * t)
        val pose = SloshPose(tilt, 0.13f * exp(-0.55f * t), 4.2f * t)
        RedlineFrame(G52.part, listOf("show:liquid"), pose = pose, fx = FxSample(gx = 9.81f * sin(tilt), gy = 9.81f * cos(tilt)))
    }
    @Test fun tunnel() = seg('f', 0, 50) { f -> MomentFrame(MomentKind.TOP_ZONE, 5, "Zone 5 · Max · 176 bpm", f * 40f, tab = 1, bpm = 176) }
    @Test fun sea0() = seg('g', 0, 40) { f -> MomentFrame(MomentKind.REST, 0, "Back to rest · 68 bpm", f * 40f, tab = 1, bpm = 68) }
    @Test fun sea1() = seg('g', 40, 80) { f -> MomentFrame(MomentKind.REST, 0, "Back to rest · 68 bpm", f * 40f, tab = 1, bpm = 68) }
    @Test fun burst() = seg('h', 0, 40) { f -> MomentFrame(MomentKind.GOAL, 0, "Steps goal · 10,000", f * 40f) }
    @Test fun sky0() = seg('i', 0, 40) { f -> SkyFrame(f) }
    @Test fun sky1() = seg('i', 40, 80) { f -> SkyFrame(f) }

    private fun seg(letter: Char, from: Int, to: Int, body: @Composable (Int) -> Unit) {
        if (System.getenv("AIR_FRAMES") != "1") return
        for (f in from until to) {
            try {
                paparazzi.snapshot(name = "%c%03d".format(letter, f)) { body(f) }
            } finally { LookNow.look = AirLook.CLEAR }
        }
    }

    @Composable private fun AuroraFrame(f: Int) = RedlineFrame(G52.zone5, listOf("show:living"), showT = 2f + f / FPS)

    @Composable private fun FlyFrame(f: Int) =
        RedlineFrame(CS.ui, listOf("show:landscape"), flyAt = FlyOver.camAt(f / FPS * FlyOver.SECONDS / 5f, 30))

    /**
     * Sky colours (CLEAR, Today): the first 40 frames from 5 to 45 minutes after sunrise, the next 40 from 52 to 13 minutes
     * before sunset (windows where the sample's Today cards stay the same, so only the sky moves; light all along).
     */
    @Composable private fun SkyFrame(f: Int) {
        val min = 60_000L
        val ms = if (f < 40) G52.sun.first + 5 * min + f * min else G52.sun.second - 52 * min + (f - 40) * min
        val st = G52.sky.copy(trail = G52.sky.trail.copy(wx = Wx(ms - 10 * 60_000L, 6.0, 92.0, 0.0, 30.0, 8.0, rain = 2.8)))
        val dark = st.settings.isDark(false, SkyNow.of(st, ms, G52.zone))
        AirTheme(dark, st.settings.skin) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides Clock.fixed(Instant.ofEpochMilli(ms), G52.zone),
                LocalBeats provides SampleBeats(sampleRr(72)), LocalDark provides dark, LocalHeartDays provides SampleHeart.days,
                LocalRainAt provides f / FPS,
            ) { ClearApp(st, noop40, 0, emptyList()) }
        }
    }

    /** One REDLINE frame of [stack] over [tab]; the beat feed runs on with the Show clock. */
    @Composable private fun RedlineFrame(
        st: UiState, stack: List<String> = emptyList(), tab: Int = 0, showT: Float = 2.4f, flyAt: Float? = null,
        pose: SloshPose? = null, fx: FxSample? = null, momentMs: Float? = null,
    ) = AirTheme(true, look = AirLook.REDLINE) {
        CompositionLocalProvider(
            LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
            LocalDark provides true, LocalHeartDays provides SampleHeart.days, LocalShowT provides showT, LocalPulseAt provides 1.5f + showT,
            LocalFlyAt provides flyAt, LocalSloshPose provides pose, LocalFxSample provides fx, LocalMomentMs provides momentMs,
            LocalShowClip provides true,
        ) { ClearApp(st, noop40, tab, stack, null, null) }
    }

    /** A moment (Zone and record moments on) at [ms] into its run, on the REDLINE sample (its live [bpm] as the tag says). */
    @Composable private fun MomentFrame(kind: MomentKind, zone: Int, words: String, ms: Float, tab: Int = 0, bpm: Int? = null) {
        val base = RedSample.full.let { if (bpm != null) it.copy(bpm = bpm) else it }
        val st = base.copy(settings = base.settings.copy(moments = true), moment = Moment(kind, zone, Sample.now.toEpochMilli(), words, 1))
        RedlineFrame(st, tab = tab, momentMs = ms, showT = 2.4f + ms / 1000f)
    }

    private companion object { const val FPS = 25f }
}

private object G52 {
    val zone: ZoneId = ZoneId.systemDefault()
    val sun = Sun.times(LocalDate.of(2026, 12, 6), 46.5, 9.5, zone)!!

    /** Today with Body weather on Today switched on (a clear morning: READY 82). */
    val today: UiState = run {
        val i = CS.ui.ins!!
        val r = i.readiness!!
        CS.ui.copy(ins = i.copy(readiness = r.copy(score = 82, label = "READY")), out = CS.ui.out.copy(prefs = CS.ui.out.prefs + (BoardKeys.G26_SKY to "1")))
    }
    val zone5: UiState = CS.ui.copy(connected = true, bpm = 186, hrStaleS = 0)
    /** Part way to each goal, so the liquid's surface shows. */
    val part: UiState = CS.ui.copy(history = CS.ui.history?.copy(steps = 5_640L, sleepMin = 312))
    private val skyOn = CS.ui.settings.copy(appearance = Appearance.SKY, skyTint = true, look = AirLook.CLEAR)
    val sky: UiState = CS.ui.copy(lat = 46.5, lon = 9.5, settings = skyOn)
}
