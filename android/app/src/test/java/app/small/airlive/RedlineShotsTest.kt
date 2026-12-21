package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 5.0 REDLINE renders (made-up sample data, the pinned 19:30 clock, animations still): TODAY and HEART in every state,
 * the five pages in every state, each page whole (the full sample and a first week), large text at 1.3x and 2x, and
 * the dense detail screens the token swap restyled.
 * REDLINE is dark only: one shot per screen. The look is set back to CLEAR after each shot so the CLEAR classes that
 * share the JVM render as before.
 */

/** One REDLINE shot of the app on [stack] over [tab]. */
internal fun Paparazzi.redShot(
    name: String, st: UiState = RedSample.full, tab: Int = 0, stack: List<String> = emptyList(), clock: java.time.Clock = sampleClock,
    // round 5 (section 4): [still] false draws the first frame of the motion (so Lite's still page shows what it changes);
    // [sun] draws sunlight mode's high-contrast REDLINE
    still: Boolean = true, sun: Boolean = false,
) {
    try {
        snapshot(name) {
            AirTheme(true, sun = sun, look = AirLook.REDLINE) {
                CompositionLocalProvider(
                    LocalStill provides still, LocalClock provides clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides true,
                    // round 5 P-89 (5): the kept heart days, as MainActivity always provides them, so the heart graph's lower
                    // half (steps, activity, sleep, resting) draws from the sample instead of saying none are kept
                    LocalHeartDays provides SampleHeart.days,
                ) { ClearApp(st, noop40, tab, stack, null, null) }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR; Rl.sun = false }
}

internal object RedSample {
    /** The full sample day with X11's usual by this time worked out (CatchShots). */
    val full: UiState by lazy { CatchShots.sample }

    /**
     * The first week: the band linked and today synced, six days kept, no test taken (Readiness, streaks and the usual
     * by this time all short of history).
     */
    val firstWeek: UiState by lazy {
        val d = Sample34.today
        val days = Sample34.days.filter { !it.date.isAfter(d) }.takeLast(6)
        val w = (0L..5L).mapNotNull { k -> d.minusDays(k).let { x -> Sample34.minutes(x)?.let { x to it } } }.toMap()
        val ins = Insights.compute(InsIn(days, w, ScoreHistory.endOf(d, Sample34.zone), Sample34.zone, Sample34.zones, 480))
        val base = CS.ui.copy(ins = ins, recoveries = emptyList(), lab = LabUi())
        base.copy(out = base.out.copy(catchUp = CatchMath.work(CatchShots.input(weeks = 1, keep = 6))))
    }

    val noReading: UiState by lazy { full.copy(connected = false, bpm = null, scanning = false, hrHistory = emptyList(), live3 = null) }
    /** The first day: linked and live, nothing synced or worked out yet (no day, no insights, no circuits). */
    val empty: UiState by lazy { full.copy(history = null, ins = null, recoveries = emptyList(), burn = BurnUi(), sessions = emptyList(), track = emptyList(), trackStats = null) }
    val needs: UiState by lazy { full.copy(setup = SetupUi(snap = SetupSamples.fresh, seen = true)) }
    val pastDay: UiState by lazy { CS.hist("rest", viewDay = Sample34.today.minusDays(9)) }

    /** A past day short of the step goal (the newest such day in the last 40): the gaps and part-filled bars. */
    val shortDay: UiState by lazy {
        val t = Sample34.today
        val d = Sample34.days.lastOrNull { it.date.isBefore(t) && !it.date.isBefore(t.minusDays(40)) && (it.steps ?: 0) in 1..8_999 }?.date ?: t.minusDays(2)
        CS.hist("rest", viewDay = d)
    }
}

/** A whole page in one image, [h] px tall (the page's own length, so no empty ground under it). */
internal fun Paparazzi.redWhole(st: UiState, tab: Int, h: Int, fontScale: Float = 1f, stack: List<String> = emptyList()) {
    frame(h, fontScale)
    redShot("redline", st, tab, stack)
}

/** The five pages at phone height, in each state. */
class RedlineTabShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun today() = paparazzi.redShot("redline", tab = 0)
    @Test fun heart() = paparazzi.redShot("redline", tab = 1)
    @Test fun todayFirstWeek() = paparazzi.redShot("redline", RedSample.firstWeek, tab = 0)
    @Test fun heartFirstWeek() = paparazzi.redShot("redline", RedSample.firstWeek, tab = 1)
    @Test fun todayNoReading() = paparazzi.redShot("redline", RedSample.noReading, tab = 0)
    @Test fun heartNoReading() = paparazzi.redShot("redline", RedSample.noReading, tab = 1)
    @Test fun todayNeeds() = paparazzi.redShot("redline", RedSample.needs, tab = 0)
    @Test fun heartNeeds() = paparazzi.redShot("redline", RedSample.needs, tab = 1)
    @Test fun todayPastDay() = paparazzi.redShot("redline", RedSample.pastDay, tab = 0)
    @Test fun heartPastDay() = paparazzi.redShot("redline", RedSample.pastDay, tab = 1)
    @Test fun todayShortDay() = paparazzi.redShot("redline", RedSample.shortDay, tab = 0)

    @Test fun activity() = paparazzi.redShot("redline", tab = 2)
    @Test fun activityFirstWeek() = paparazzi.redShot("redline", RedSample.firstWeek, tab = 2)
    @Test fun activityNoReading() = paparazzi.redShot("redline", RedSample.noReading, tab = 2)
    @Test fun activityNeeds() = paparazzi.redShot("redline", RedSample.needs, tab = 2)
    @Test fun activityEmpty() = paparazzi.redShot("redline", RedSample.empty, tab = 2)
    @Test fun activityPastDay() = paparazzi.redShot("redline", RedSample.pastDay, tab = 2)

    @Test fun sleep() = paparazzi.redShot("redline", tab = 3)
    @Test fun sleepFirstWeek() = paparazzi.redShot("redline", RedSample.firstWeek, tab = 3)
    @Test fun sleepNoReading() = paparazzi.redShot("redline", RedSample.noReading, tab = 3)
    @Test fun sleepNeeds() = paparazzi.redShot("redline", RedSample.needs, tab = 3)
    @Test fun sleepEmpty() = paparazzi.redShot("redline", RedSample.empty, tab = 3)
    @Test fun sleepPastDay() = paparazzi.redShot("redline", RedSample.pastDay, tab = 3)

    @Test fun trends() = paparazzi.redShot("redline", tab = 4)
    @Test fun trendsFirstWeek() = paparazzi.redShot("redline", RedSample.firstWeek, tab = 4)
    @Test fun trendsNoReading() = paparazzi.redShot("redline", RedSample.noReading, tab = 4)
    @Test fun trendsNeeds() = paparazzi.redShot("redline", RedSample.needs, tab = 4)
    @Test fun trendsEmpty() = paparazzi.redShot("redline", RedSample.empty, tab = 4)
    @Test fun trendsPastDay() = paparazzi.redShot("redline", RedSample.pastDay, tab = 4)
}

/** Each page whole, the full sample and the first week, each image as tall as its page. */
class RedlineWholeShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun today() = paparazzi.redWhole(RedSample.full, 0, H.today)
    @Test fun heart() = paparazzi.redWhole(RedSample.full, 1, H.heart)
    @Test fun todayFirstWeek() = paparazzi.redWhole(RedSample.firstWeek, 0, H.todayFirst)
    @Test fun heartFirstWeek() = paparazzi.redWhole(RedSample.firstWeek, 1, H.heartFirst)
    @Test fun activity() = paparazzi.redWhole(RedSample.full, 2, H.activity)
    @Test fun activityFirstWeek() = paparazzi.redWhole(RedSample.firstWeek, 2, H.activityFirst)
    @Test fun sleep() = paparazzi.redWhole(RedSample.full, 3, H.sleep)
    @Test fun sleepFirstWeek() = paparazzi.redWhole(RedSample.firstWeek, 3, H.sleepFirst)
    @Test fun trends() = paparazzi.redWhole(RedSample.full, 4, H.trends)
    @Test fun trendsFirstWeek() = paparazzi.redWhole(RedSample.firstWeek, 4, H.trendsFirst)

    /**
     * Each page's length in px at 1080 wide, measured from a 16,000 px render of the 6.0 row 8 sample (P-50): the last
     * block, 48 dp of end space, the tab bar (a local measuring script, measure_h.py).
     */
    object H {
        const val today = 4190; const val heart = 5440; const val todayFirst = 4130; const val heartFirst = 5170
        const val activity = 4760; const val activityFirst = 4790; const val sleep = 4430; const val sleepFirst = 4430
        const val trends = 4480; const val trendsFirst = 3570
        // large text 1.3x and 2x
        const val todayBig = 5140; const val heartBig = 6550; const val activityBig = 6090; const val sleepBig = 5460; const val trendsBig = 5780
        const val todayHuge = 8150; const val heartHuge = 9440
        // dense detail screens that scroll (the heart graph, the record map and the dashboard fill the frame)
        const val settings = 9170; const val history = 4760; const val activityCards = 7760
    }
}

/** Large text 1.3x, each page whole. */
class RedlineBigTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 1.3f)

    @Test fun today() = paparazzi.redWhole(RedSample.full, 0, RedlineWholeShotsTest.H.todayBig, 1.3f)
    @Test fun heart() = paparazzi.redWhole(RedSample.full, 1, RedlineWholeShotsTest.H.heartBig, 1.3f)
    @Test fun activity() = paparazzi.redWhole(RedSample.full, 2, RedlineWholeShotsTest.H.activityBig, 1.3f)
    @Test fun sleep() = paparazzi.redWhole(RedSample.full, 3, RedlineWholeShotsTest.H.sleepBig, 1.3f)
    @Test fun trends() = paparazzi.redWhole(RedSample.full, 4, RedlineWholeShotsTest.H.trendsBig, 1.3f)
}

/** Large text 2x, TODAY and HEART whole. */
class RedlineHugeTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun today() = paparazzi.redWhole(RedSample.full, 0, RedlineWholeShotsTest.H.todayHuge, 2f)
    @Test fun heart() = paparazzi.redWhole(RedSample.full, 1, RedlineWholeShotsTest.H.heartHuge, 2f)
}

/** Six dense detail screens restyled by the tokens alone (tall), the Activity cards screen, and Appearance at phone height. */
class RedlineDenseShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // 6.0 P-50: the scrolling ones as tall as their page, so a critic sees each end
    @Test fun settings() { paparazzi.frame(RedlineWholeShotsTest.H.settings); paparazzi.redShot("redline", stack = listOf("settings")) }
    @Test fun history() { paparazzi.frame(RedlineWholeShotsTest.H.history); paparazzi.redShot("redline", CS.hist("rest"), tab = 1, stack = listOf("history")) }
    @Test fun dashboard() = paparazzi.redShot("redline", DashShots.ui, stack = DashShots.route("dash"))
    @Test fun heartGraph() = paparazzi.redShot("redline", tab = 1, stack = listOf("heartgraph"))
    @Test fun record() = paparazzi.redShot("redline", tab = 2, stack = listOf("record"))
    @Test fun activityCards() { paparazzi.frame(RedlineWholeShotsTest.H.activityCards); paparazzi.redShot("redline", tab = 2, stack = listOf(ACTIVITY_CARDS_ROUTE)) }
}

class RedlineAppearanceShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun appearance() = paparazzi.redShot("redline", stack = listOf("settings"))
}
