package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/*
 * Air Live critic round 6, group 5 (section 4 of round-6-code.md): the shots the pack still lacked.
 *  - MOVE's motion control: the same first frame as todayLite without Lite, so auto-lite is proven on MOVE as on HEART.
 *  - Tools and Week against week whole inside the frame (they were cut after "Heart tests" / "Games" / Blood oxygen).
 *  - The Quick log with their own buttons, cravings and doses.
 *  - The new U2 / F35 / X15 rows (Ready for today's rating ask and score, WEEK's "This week so far" and "On this day",
 *    Steps today's "Catch up with your usual") at 360 dp and at 360 dp x 1.3, their phone.
 * Made-up sample data, still frames unless named.
 */

internal object R6Shots {
    /** Tall enough that Tools / Week against week end inside the frame at 392 dp (1.0) and at 360 dp x 1.3. */
    const val WHOLE = 12_000
    const val WHOLE_BIG = 16_000

    /**
     * [st] with [key]'s history open, as HistCtl hands it over once read (Hist34: the sample's own days and back-dated
     * scores, the days RedSample is built on), so a number page ends in its chart and rows, not the loading blocks.
     */
    fun open(st: UiState, key: String): UiState {
        val d = Hist34.data(key)
        return st.copy(hist = st.hist.copy(open = key, data = d, weeks = Rollups.of(d, Level.WEEK), months = Rollups.of(d, Level.MONTH)))
    }
    val morning: UiState by lazy { open(RedMoments.morning, "readiness") }
    val rated: UiState by lazy { open(RedMoments.rated, "readiness") }
    val steps: UiState by lazy { open(RedSample.full, "steps") }

    /** The full day with their own Quick log buttons, cravings and two items with doses due today. */
    val logged: UiState by lazy {
        val st = RedSample.full
        st.copy(out = st.out.copy(after = AfterSamples.full, food = FoodSamples.full))
    }
}

/** Renders a REDLINE page and returns what it drew (LocalShown), as R60_R4PagesTest.shownOf, at the rule's frame. */
private fun Paparazzi.redShown(name: String, st: UiState, tab: Int, stack: List<String>, clock: java.time.Clock = sampleClock): List<String> {
    val got = ArrayList<String>()
    try {
        snapshot(name) {
            AirTheme(true, look = AirLook.REDLINE) {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalStill provides true, LocalClock provides clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                    LocalDark provides true, LocalShown provides got, LocalHeartDays provides SampleHeart.days,
                ) { ClearApp(st, noop40, tab, stack, null, null) }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
    return got
}

class R60_R6ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun off() { Lite.saver = false; Lite.reset() }

    /** C-96: MOVE drawn moving at its first frame without Lite: the control for RedlinePackShotsTest_todayLite. */
    @Test fun todayMotion() = paparazzi.redShot("redline", tab = 0, still = false)

    @Test fun toolsWhole() {
        paparazzi.unsafeUpdateConfig(clearDevice(true).copy(screenHeight = R6Shots.WHOLE))
        paparazzi.redShot("redline", tab = 0, stack = listOf(RL_TOOLS_ROUTE))
    }

    @Test fun weekAgainstWeekWhole() {
        paparazzi.unsafeUpdateConfig(clearDevice(true).copy(screenHeight = R6Shots.WHOLE))
        paparazzi.redShot("redline", tab = 4, stack = listOf(RL_WEEK_NUMBERS_ROUTE))
    }

    /** C-96: their own buttons, a craving and the doses due today on Tools > Quick log. */
    @Test fun quickLogOwnButtonsCravingsDoses() {
        paparazzi.unsafeUpdateConfig(clearDevice(true).copy(screenHeight = R6Shots.WHOLE))
        val got = paparazzi.redShown("quickLogFull", R6Shots.logged, 0, listOf(RL_TOOLS_ROUTE))
        assertTrue("own buttons: ${got.take(40)}", got.any { it.equals("Your buttons", true) })
        assertTrue(got.any { it.equals("Cold shower", true) })
        assertTrue(got.any { it.startsWith("Craving", true) })
        assertTrue(got.any { it.equals("Cravings and medicines", true) })
    }
}

/** Their phone: 360 dp wide at font scale 1.0, then 1.3 (R60_R6NarrowBigShotsTest); every page whole inside its frame. */
class R60_R6NarrowShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R6Shots.WHOLE), useDeviceResolution = true)

    @Test fun readyAsk() { paparazzi.redShot("redline", R6Shots.morning, tab = 1, stack = listOf("readiness"), clock = RedMoments.at(8, 10)) }
    @Test fun readyRated() { paparazzi.redShot("redline", R6Shots.rated, tab = 1, stack = listOf("readiness"), clock = RedMoments.at(8, 10)) }
    @Test fun toolsMorning() { paparazzi.redShot("redline", RedMoments.morning, tab = 0, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(8, 10)) }
    @Test fun week() { paparazzi.unsafeUpdateConfig(RedPack.narrow(RedPack.TALL)); paparazzi.redShot("redline", tab = 4) }
    @Test fun onThisDay() = paparazzi.redShot("redline", tab = 4, stack = listOf(RL_MORE_ROUTE + "onthisday"))
    @Test fun weekSoFar() = paparazzi.redShot("redline", tab = 4, stack = listOf(X414b.ROUTE + "catch/week"))
    @Test fun stepsToday() { paparazzi.unsafeUpdateConfig(RedPack.narrow(R6Shots.WHOLE_BIG)); paparazzi.redShot("redline", R6Shots.steps, tab = 0, stack = listOf("steps")) }
    @Test fun catchUp() = paparazzi.redShot("redline", tab = 0, stack = listOf(X414b.ROUTE + "catch"))
}

class R60_R6NarrowBigShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R6Shots.WHOLE_BIG, 1.3f), useDeviceResolution = true)

    @Test fun readyAsk() { paparazzi.redShot("redline", R6Shots.morning, tab = 1, stack = listOf("readiness"), clock = RedMoments.at(8, 10)) }
    @Test fun readyRated() { paparazzi.redShot("redline", R6Shots.rated, tab = 1, stack = listOf("readiness"), clock = RedMoments.at(8, 10)) }
    @Test fun week() { paparazzi.unsafeUpdateConfig(RedPack.narrow(RedPack.TALL_BIG, 1.3f)); paparazzi.redShot("redline", tab = 4) }
    @Test fun onThisDay() = paparazzi.redShot("redline", tab = 4, stack = listOf(RL_MORE_ROUTE + "onthisday"))
    @Test fun weekSoFar() = paparazzi.redShot("redline", tab = 4, stack = listOf(X414b.ROUTE + "catch/week"))
    @Test fun stepsToday() = paparazzi.redShot("redline", R6Shots.steps, tab = 0, stack = listOf("steps"))
    @Test fun catchUp() = paparazzi.redShot("redline", tab = 0, stack = listOf(X414b.ROUTE + "catch"))
    // C-96: Tools and Week against week whole at their size (they were cut after "Games" and after Blood oxygen)
    @Test fun toolsWhole() = paparazzi.redShot("redline", tab = 0, stack = listOf(RL_TOOLS_ROUTE))
    @Test fun weekAgainstWeekWhole() = paparazzi.redShot("redline", tab = 4, stack = listOf(RL_WEEK_NUMBERS_ROUTE))
}
