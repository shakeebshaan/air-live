package app.small.airlive

import org.junit.Rule
import org.junit.Test

/**
 * 5.1 send-kit clip frames (AIR_FRAMES=1 only), 15 a second: TRAILS WEEK replays (the line grows day by day, the bead
 * pulses with the heart rate there, the counts roll), holds, then last month replays. Each replay runs at twice the app's
 * speed (the app: 12 s for a week or a month) so both fit in about 12 s. The pinned effect clock ([LocalFxAt]) drives it.
 */
class TrailsFramesTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun frames0() = frames(0, 50)
    @Test fun frames1() = frames(50, 100)
    @Test fun frames2() = frames(100, 150)
    @Test fun frames3() = frames(150, Int.MAX_VALUE)

    private fun frames(from: Int, to: Int) {
        if (System.getenv("AIR_FRAMES") != "1") return
        val week by lazy { TrailTown.state(TrailRange.WEEK) }
        val month by lazy { TrailTown.state(TrailRange.MONTH, ref = TrailTown.today.minusMonths(1)) }
        for (f in from until minOf(TrailClip.N, to)) {
            val t = f / TrailClip.FPS.toFloat()
            val (wk, fx) = TrailClip.at(t)
            paparazzi.trailShot("f%03d".format(f), if (wk) week else month, card = TrailCard.PEEK, fx = fx)
        }
    }
}

/** The clip's timeline: WEEK replay at 2x, a short hold on the whole week, then last month at 2x. */
internal object TrailClip {
    const val FPS = 15
    private const val SPEED = 2f
    private const val WEEK_END = 6.0f
    private const val MONTH_AT = 6.6f
    private const val END = 12.6f
    val N = (END * FPS).toInt()

    /** WEEK (true) or MONTH at clip second [t], and the effect clock there. */
    fun at(t: Float): Pair<Boolean, FxAt> = when {
        t < WEEK_END -> true to FxAt(t * SPEED)
        t < MONTH_AT -> true to FxAt(WEEK_END * SPEED)
        else -> false to FxAt((t - MONTH_AT) * SPEED)
    }
}
