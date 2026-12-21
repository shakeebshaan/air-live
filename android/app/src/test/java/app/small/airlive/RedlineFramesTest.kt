package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import org.junit.Rule
import org.junit.Test

/**
 * 5.0 REDLINE clip frames (AIR_FRAMES=1 only), 25 a second, from the real page code with the made-up sample: TODAY opens
 * (the parts slam in, the step bar sweeps, the finish flag waves), the livery wipe to HEART (the number kicks on each
 * beat of the sample feed), the wipe to ACTIVITY (the lap board grows). Every moving part reads the pinned effect clock
 * ([LocalFxAt]) and the pinned beat moment ([LocalPulseAt]), so each frame is that exact moment.
 */
class RedlineFramesTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun frames0() = frames(0, 70)
    @Test fun frames1() = frames(70, 140)
    @Test fun frames2() = frames(140, 210)
    @Test fun frames3() = frames(210, Int.MAX_VALUE)

    private fun frames(from: Int, to: Int) {
        if (System.getenv("AIR_FRAMES") != "1") return
        val st = RedSample.full
        for (f in from until minOf(RlClip.N, to)) {
            val (tab, fx, beat) = RlClip.at(f / RlClip.FPS.toFloat())
            try {
                paparazzi.snapshot(name = "f%03d".format(f)) {
                    AirTheme(true, look = AirLook.REDLINE) {
                        CompositionLocalProvider(
                            LocalStill provides true, LocalClock provides sampleClock, LocalDark provides true,
                            LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalPulseAt provides beat, LocalFxAt provides fx,
                        ) { ClearApp(st, noop40, tab, emptyList(), null, null) }
                    }
                }
            } finally { LookNow.look = AirLook.CLEAR }
        }
    }
}

/** The clip's timeline: TODAY, a wipe, HEART, a wipe, ACTIVITY. */
internal object RlClip {
    const val FPS = 25
    private const val HEART_AT = 3.2f
    private const val ACTIVITY_AT = 6.9f
    private const val END = 10.2f
    val N = (END * FPS).toInt()
    private const val WIPE = WIPE_MS / 1000f
    private const val SWAP = WIPE_SWAP_MS / 1000f

    /** The tab shown at clip second [t], its effect clock, and the beat feed's moment (it runs on through the clip). */
    fun at(t: Float): Triple<Int, FxAt, Float> {
        val beat = 1.5f + t
        fun page(tab: Int, from: Float, prev: Int, prevFrom: Float): Triple<Int, FxAt, Float> {
            val w = t - from
            return when {
                w < SWAP -> Triple(prev, FxAt(t - prevFrom, w / WIPE, 1), beat)
                w < WIPE -> Triple(tab, FxAt(w, w / WIPE, 1), beat)
                else -> Triple(tab, FxAt(w), beat)
            }
        }
        return when {
            t < HEART_AT -> Triple(0, FxAt(t), beat)
            t < ACTIVITY_AT -> page(1, HEART_AT, 0, 0f)
            else -> page(2, ACTIVITY_AT, 1, HEART_AT)
        }
    }
}
