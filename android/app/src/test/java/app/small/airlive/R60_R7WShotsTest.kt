package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * Critic round 7, fork W: the pages whose words changed, at their phone's 360 dp, at 1.0 and 1.3. Records (which count each
 * milestone is, where its days come from, the one-time pin note: P-106 part 4, C-137), Your week story (WEEK's windows,
 * each % from the shown values: C-169) and the Week catch-up on the edge week (MOVE's and WEEK's steps: C-157). Made-up
 * sample data, still frames.
 */
internal object R7WShots {
    /** The full sample with a 6,000 pin kept from before round 6, dated today at the first load (the note's day). */
    val pinned: UiState by lazy {
        val f = RedSample.full
        val today = DayClock.today(sampleClock)
        f.copy(out = f.out.copy(prefs = f.out.prefs + (PriceKeys.U6_PIN_STEPS to "6000@$today") + (PinGoal.DATED to "$today")))
    }

    /** The edge week with the catch-up worked out as CatchAndroid does (CatchMath.stepsOf). */
    val edgeCatch: UiState by lazy {
        EdgeSample.atDayEnd {
            val st = EdgeSample.state
            val today = EdgeSample.today
            val (days, now) = CatchMath.stepsOf(st, st.ins!!.year, today, sampleClock.zone)
            val u = CatchMath.work(CatchIn(CatchToday(today, 19 * 60 + 30, bandSteps = st.history!!.steps!!.toInt()), today, days, emptyMap(), emptyMap(), null, now = 1L, stepsToday = now))
            st.copy(out = st.out.copy(catchUp = u))
        }
    }
}

class R60_R7WShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(RedPack.TALL), useDeviceResolution = true)

    @Test fun records() = paparazzi.redShot("redline", R7WShots.pinned, tab = 0, stack = listOf("records"))
    @Test fun weekStory() = EdgeSample.atDayEnd { paparazzi.redShot("redline", EdgeSample.state, tab = 4, stack = listOf("week")) }
    @Test fun weekCatch() = EdgeSample.atDayEnd { paparazzi.redShot("redline", R7WShots.edgeCatch, tab = 4, stack = listOf(X414b.ROUTE + "catch/week")) }
}

class R60_R7WBigShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(RedPack.TALL_BIG, 1.3f), useDeviceResolution = true)

    @Test fun records() = paparazzi.redShot("redline", R7WShots.pinned, tab = 0, stack = listOf("records"))
    @Test fun weekStory() = EdgeSample.atDayEnd { paparazzi.redShot("redline", EdgeSample.state, tab = 4, stack = listOf("week")) }
    @Test fun weekCatch() = EdgeSample.atDayEnd { paparazzi.redShot("redline", R7WShots.edgeCatch, tab = 4, stack = listOf(X414b.ROUTE + "catch/week")) }
}
