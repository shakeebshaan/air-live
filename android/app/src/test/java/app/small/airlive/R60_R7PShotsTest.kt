package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * Air Live critic round 7, fork P: the screens whose look changed (made-up sample data, still frames, REDLINE).
 *  - P-111: HEART > Ready for today with Body weather on and the band linked, under each sky: clear (a ready call), cloud
 *    (the sample's "Take it easy" call at 84) and storm (off-day signs), at 360 dp and at 360 dp x 1.3 (a large text size).
 *  - P-110: Show > Body weather at 08:10 before this morning is rated (the sky, no score), with the new stage sky.
 *  - P-119: MOVE > Steps today with the catch-up row under the top chart.
 */
internal object R7PShots {
    /** Tall enough for the readiness head and its parts at 1.0 and at 1.3. */
    const val READY = 5_200
    const val STEPS = 6_400

    private fun sky(st: UiState) = st.copy(out = st.out.copy(prefs = st.out.prefs + (BoardKeys.G26_SKY to "1")))

    /** The sample day (the band linked, 19:30) with the sky on and the readiness history read. */
    private val base: UiState by lazy { R6Shots.open(sky(RedSample.full), "readiness") }

    /** The sample's own morning: 84 under a "Take it easy" call (this week's effort), clouded over. */
    val cloud: UiState by lazy { base }

    /** A ready call: the same morning with the effort call "push" and no off-day signs. */
    val clear: UiState by lazy {
        val i = base.ins!!
        base.copy(ins = i.copy(readiness = i.readiness!!.copy(label = "READY"), advice = Advice("PUSH", emptyList()), offDay = null))
    }

    /** Off-day signs this morning (resting heart rate up while HRV is down): a storm whatever the score. */
    val storm: UiState by lazy {
        val i = base.ins!!
        base.copy(ins = i.copy(offDay = OffDay(i.readiness!!.date, listOf("resting heart rate +7 bpm", "HRV −21 %"))))
    }

    /** 08:10, readiness in and the five ratings still to give, the sky on. */
    val asking: UiState by lazy { R6Shots.open(sky(RedMoments.morning), "readiness") }

    val steps: UiState by lazy { R6Shots.open(RedSample.full, "steps") }
}

class R60_R7PShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R7PShots.READY), useDeviceResolution = true)

    @Test fun readySkyClear() = paparazzi.redShot("redline", R7PShots.clear, tab = 1, stack = listOf("readiness"))
    @Test fun readySkyCloud() = paparazzi.redShot("redline", R7PShots.cloud, tab = 1, stack = listOf("readiness"))
    @Test fun readySkyStorm() = paparazzi.redShot("redline", R7PShots.storm, tab = 1, stack = listOf("readiness"))
    @Test fun showWeatherAsking() = paparazzi.redShot("redline", R7PShots.asking, tab = 1, stack = listOf("show:weather"), clock = RedMoments.at(8, 10))

    @Test fun stepsTodayCatchRow() {
        paparazzi.unsafeUpdateConfig(RedPack.narrow(R7PShots.STEPS))
        paparazzi.redShot("redline", R7PShots.steps, tab = 0, stack = listOf("steps"))
    }
}

/** A large text size: 360 dp at 1.3. */
class R60_R7PBigShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R7PShots.READY, 1.3f), useDeviceResolution = true)

    @Test fun readySkyClear() = paparazzi.redShot("redline", R7PShots.clear, tab = 1, stack = listOf("readiness"))
    @Test fun readySkyCloud() = paparazzi.redShot("redline", R7PShots.cloud, tab = 1, stack = listOf("readiness"))
    @Test fun readySkyStorm() = paparazzi.redShot("redline", R7PShots.storm, tab = 1, stack = listOf("readiness"))
}
