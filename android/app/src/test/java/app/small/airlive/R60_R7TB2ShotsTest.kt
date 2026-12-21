package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * Critic round 7, fork T, phase B2: the pages whose look changed, in REDLINE at their phone's 360 dp. Tonight's method line
 * with the debt hour (P-113, at 1.0 and 1.3), Sleep score and the evening Tools card with one source tag each (P-122), and
 * Last night and the Sleep tab after a failed or partial read (C-173). Made-up sample data, still frames.
 */
internal object R7TB2Shots {
    /** The full sample with no night today or yesterday and nothing read today: Last night has no night to show. */
    val noNight: UiState by lazy {
        val f = RedSample.full
        val today = DayClock.today(sampleClock)
        val ins = f.ins!!
        f.copy(history = null, ins = ins.copy(year = ins.year.map { if (!it.date.isBefore(today.minusDays(1))) it.copy(night = null) else it }))
    }
    val failed: UiState by lazy { noNight.copy(hc = HcState.ERROR, hcError = "made-up") }
    val partial: UiState by lazy { noNight.copy(hcPartial = HcPartial(setOf(Kind.SLEEP), null)) }
    /** ClearEveShotsTest's Tonight: alarm 05:15, need 8 h, 1 h of the 17 h 37 m debt, 26 min awake in bed: lights out 19:49. */
    val tonight: UiState by lazy { EveSamples.ui(EveSamples.eve(battery = 14)) }
}

class R60_R7TB2ShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(), useDeviceResolution = true)

    @Test fun tonight() = paparazzi.redShot("redline", R7TB2Shots.tonight, tab = 3, stack = listOf(Daily.ROUTE + "tonight"))
    @Test fun sleepScore() = paparazzi.redShot("redline", CS.hist("sleepScore", inputsAt = Sample34.today), tab = 3, stack = listOf("score"))
    @Test fun eveningCard() = paparazzi.redShot("redline", RedMoments.evening, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(21, 30))
    @Test fun lastNightFailedRead() = paparazzi.redShot("redline", R7TB2Shots.failed, tab = 3, stack = listOf("night"))
    @Test fun sleepTabPartialRead() = paparazzi.redShot("redline", R7TB2Shots.partial, tab = 3)
}

class R60_R7TB2BigShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(6_000, 1.3f), useDeviceResolution = true)

    @Test fun tonight() = paparazzi.redShot("redline", R7TB2Shots.tonight, tab = 3, stack = listOf(Daily.ROUTE + "tonight"))
}
