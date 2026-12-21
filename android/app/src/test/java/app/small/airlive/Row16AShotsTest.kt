package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * Air Live 5.2 row 16, fork A renders (CLEAR light): C-36 Find my band with a morning spot and no fresh fix (no "from
 * here", the place's own time) and with a fresh fix; C-37 the falling-asleep and wind-down screens' screen-off line;
 * C-50 (b) a new push secret the key store did not keep.
 */
class Row16AShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val now = Sample.now.toEpochMilli()
    private val home = 12.9716 to 77.5946
    /** Linked until 15 minutes ago; the last fix with it was at 09:05 (GPS off since, the old position still in ui.lat). */
    private fun lost(fixAgeS: Int, here: Pair<Double, Double>): UiState = CS.ui.copy(
        connected = false, lat = here.first, lon = here.second, fixAgeS = fixAgeS,
        trail = CS.ui.trail.copy(bandSpot = Triple(now - (10 * 60 + 25) * 60_000L, home.first, home.second), bandLast = now - 15 * 60_000L),
    )

    @Test fun findMyBandNoFreshFix() = paparazzi.clearShot("light", false, lost(10 * 3600, home), sheet = "band")
    @Test fun findMyBandFreshFix() = paparazzi.clearShot("light", false, lost(4, home.first + 0.01 to home.second), sheet = "band")

    @Test fun asleepBefore() = paparazzi.clearShot("light", false, LS.asleepBefore, tab = 3, stack = listOf("night", "test:asleep"))
    @Test fun windDownBefore() = paparazzi.clearShot("light", false, BedSamples.before, tab = 3, stack = listOf("night", "test:winddown"))

    @Test fun pushSecretNotKept() = paparazzi.afterAlone(PushSamples.ui(PushSamples.fresh.copy(secretNotKept = true)), "Your own server", only = false) { PushSecretSection(it.out.push) }
}
