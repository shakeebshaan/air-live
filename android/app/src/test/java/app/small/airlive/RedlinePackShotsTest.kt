package app.small.airlive

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Rule
import org.junit.Test

/*
 * 6.0 critic round 4 (C-96, P-64, C-87 / P-52, P-63): the required states in the look the user uses, REDLINE (the pack-state
 * classes in ClearPackShotsTest draw CLEAR). Their phone is 360 x 792 dp at font scale 1.3. Made-up sample data, still frames.
 */

internal object RedPack {
    /** 360 dp wide at the Pixel 5's density; [h] px tall (a whole page), at [fontScale]. */
    fun narrow(h: Int = 4_600, fontScale: Float = 1f): DeviceConfig {
        val d = DeviceConfig.PIXEL_5
        return d.copy(screenWidth = 360 * d.density.dpiValue / 160, screenHeight = h, fontScale = fontScale)
    }

    /**
     * Round 4 C-96 / P-64: Health Connect allowed and read today, holding nothing from the band: a read that came back
     * empty (source null, read at the sample's now), as HealthReader returns it; never "no read yet", which says Reading.
     */
    val emptyHc: UiState by lazy {
        // round 5 (section 4, C-96 / P-79): the read came back empty and the insights were worked out from nothing, as the
        // engine does at every start (Engine.recompute), so each tab shows its empty state, never "Reading"
        val zone = Sample34.zone
        val ins = Insights.compute(InsIn(emptyList(), emptyMap(), sampleClock.instant(), zone, Sample34.zones, 480))
        PackStates.emptyHc.copy(history = BandDay(source = null, excluded = emptyMap(), readAt = Sample.now), ins = ins)
    }

    /** Round 5 (section 4): HEART and WEEK whole at 360 dp (px tall at 1.0 and at 1.3). */
    const val TALL = 8_400
    const val TALL_BIG = 10_400

    /** WEEK once the guideline numbers are read (price ready): the chart the user will see on their phone (P-63). */
    val priced: UiState by lazy {
        val st = RedSample.full
        st.copy(out = st.out.copy(price = PriceSamples.full))
    }
}

/** The five tabs at 360 dp x 1.3, whole (C-87 / P-52: nothing cut at their width and text size). */
class RedlineNarrowBigShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(6_400, 1.3f), useDeviceResolution = true)

    @Test fun today() = paparazzi.redShot("redline", tab = 0)
    // round 5 (section 4): HEART and WEEK run past 6,400 px at 1.3: a taller frame, so the whole page is in the shot
    @Test fun heart() { paparazzi.unsafeUpdateConfig(RedPack.narrow(RedPack.TALL_BIG, 1.3f)); paparazzi.redShot("redline", tab = 1) }
    @Test fun activity() = paparazzi.redShot("redline", tab = 2)
    @Test fun sleep() = paparazzi.redShot("redline", tab = 3)
    @Test fun trends() { paparazzi.unsafeUpdateConfig(RedPack.narrow(RedPack.TALL_BIG, 1.3f)); paparazzi.redShot("redline", tab = 4) }
    @Test fun trendsPriced() { paparazzi.unsafeUpdateConfig(RedPack.narrow(RedPack.TALL_BIG, 1.3f)); paparazzi.redShot("redline", RedPack.priced, tab = 4) }
}

/** The five tabs at 360 dp, text at 1.0 (their width, the default size). */
class RedlineNarrowShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(5_200), useDeviceResolution = true)

    @Test fun today() = paparazzi.redShot("redline", tab = 0)
    @Test fun heart() { paparazzi.unsafeUpdateConfig(RedPack.narrow(RedPack.TALL, 1f)); paparazzi.redShot("redline", tab = 1) }
    @Test fun activity() = paparazzi.redShot("redline", tab = 2)
    @Test fun sleep() = paparazzi.redShot("redline", tab = 3)
    @Test fun trends() { paparazzi.unsafeUpdateConfig(RedPack.narrow(RedPack.TALL, 1f)); paparazzi.redShot("redline", tab = 4) }
}

/** Round 5 (section 4): the three 6.0 pages and Zones at their width and text size, 360 dp x 1.3. */
class RedlineNarrowBigPagesShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(6_400, 1.3f), useDeviceResolution = true)

    @Test fun liveHeart() = paparazzi.redShot("redline", tab = 1, stack = listOf(RL_HEART_NOW_ROUTE))
    @Test fun weekAgainstWeek() = paparazzi.redShot("redline", tab = 4, stack = listOf(RL_WEEK_NUMBERS_ROUTE))
    @Test fun tools() = paparazzi.redShot("redline", tab = 0, stack = listOf(RL_TOOLS_ROUTE))
    @Test fun zones() = paparazzi.redShot("redline", tab = 1, stack = listOf("zones"))
}

/** The required states in REDLINE: empty Health Connect, Android 12, auto-lite, and the three 6.0 pages (C-96, P-64). */
class RedlinePackShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun off() { Lite.saver = false; Lite.reset() }

    @Test fun todayEmptyHc() = paparazzi.redShot("redline", RedPack.emptyHc, tab = 0)
    @Test fun heartEmptyHc() = paparazzi.redShot("redline", RedPack.emptyHc, tab = 1)
    @Test fun activityEmptyHc() = paparazzi.redShot("redline", RedPack.emptyHc, tab = 2)
    @Test fun sleepEmptyHc() = paparazzi.redShot("redline", RedPack.emptyHc, tab = 3)
    @Test fun trendsEmptyHc() = paparazzi.redShot("redline", RedPack.emptyHc, tab = 4)

    @Test fun todayAndroid12() = paparazzi.redShot("redline", PackStates.android12, tab = 0)
    @Test fun heartAndroid12() = paparazzi.redShot("redline", PackStates.android12, tab = 1)
    @Test fun setupAndroid12Fresh() = paparazzi.redShot("redline", PackStates.android12Fresh, tab = 0)

    // round 5 (section 4): drawn moving (still = false) at the first frame, so Lite shows what it changes: with it the page
    // stands still and whole; without it (heartMotion) the bars and the slam-in start from their first frame
    @Test fun todayLite() { Lite.saver = true; paparazzi.redShot("redline", tab = 0, still = false) }
    @Test fun heartLite() { Lite.saver = true; paparazzi.redShot("redline", tab = 1, still = false) }
    @Test fun heartMotion() = paparazzi.redShot("redline", tab = 1, still = false)
    // round 5 (section 4, C-110): sunlight mode in REDLINE's high-contrast colours
    @Test fun todaySunlight() = paparazzi.redShot("redline", tab = 0, sun = true)
    @Test fun heartSunlight() = paparazzi.redShot("redline", tab = 1, sun = true)

    @Test fun liveHeart() = paparazzi.redShot("redline", tab = 1, stack = listOf(RL_HEART_NOW_ROUTE))
    @Test fun weekAgainstWeek() = paparazzi.redShot("redline", tab = 4, stack = listOf(RL_WEEK_NUMBERS_ROUTE))
    @Test fun tools() = paparazzi.redShot("redline", tab = 0, stack = listOf(RL_TOOLS_ROUTE))
    @Test fun trendsPriced() = paparazzi.redShot("redline", RedPack.priced, tab = 4)
}
