package app.small.airlive

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import kotlin.math.roundToInt

/**
 * 5.2 row 16, fork D renders (critic round 2 P-16, C-48 c): one made-up state whose resting heart rate this morning sits
 * above its usual, drawn on Today (the headline), Heart (CLEAR and REDLINE), Trends and the dashboard: every screen gives
 * the same side and the same gap from the one usual (YourUsual), Four questions' tile says its numbers are 7-day
 * averages, and the sleep debt tile says 14 nights.
 */
internal object R16D {
    private val base: UiState get() = DashShots.ui
    private val ins0: Ins get() = base.insight!!
    private val today get() = ins0.today

    private fun usual(year: List<DayRec>): Norm = YourUsual.of(today, DayTags.now.keys) { d -> year.firstOrNull { it.date == d }?.rest }!!

    /** This morning's resting rate: 6 bpm over the top of its usual as the screens write it. */
    val rest: Int by lazy { usual(ins0.year).hi.roundToInt() + 6 }

    val ui: UiState by lazy {
        // one morning 45 days back sits higher still, so Trends shows the usual line (not "highest in 90 days")
        val year = ins0.year.map {
            when (it.date) {
                today -> it.copy(rest = rest.toDouble())
                today.minusDays(45) -> it.copy(rest = rest + 2.0)
                else -> it
            }
        }
        base.copy(
            history = base.history!!.copy(restingHr = rest),
            ins = ins0.copy(year = year, bands = ins0.bands + (Kind.RESTING_HR to usual(year))),
        )
    }
}

class Row16DShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun p16Today() = paparazzi.clearShot("light", false, R16D.ui, tab = 0)
    @Test fun p16Heart() = paparazzi.clearShot("light", false, R16D.ui, tab = 1)
    @Test fun p16Trends() = paparazzi.clearShot("light", false, R16D.ui, tab = 4)
    @Test fun p16Dash() = paparazzi.clearShot("light", false, R16D.ui, stack = DashShots.route("dash"))
}

/** REDLINE Heart is longer than 4,600 px: a 7,000 px screen so its number tiles (the resting one) are in the render. */
class Row16DRedShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 7_000), useDeviceResolution = true)

    @Test fun p16HeartRedline() = paparazzi.redShot("redline", R16D.ui, tab = 1)
}
