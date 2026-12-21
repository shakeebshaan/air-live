package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * Air Live critic round 7, fork H, phase B2 renders (REDLINE, made-up sample data, still frames), at 360 dp and at
 * 360 dp x 1.3:
 *  - P-112: Ready for today rated at 08:10: the call said once (the pill), "This morning · Worked out on this phone", the
 *    feeling-and-score block in the page's card style.
 *  - P-121: the usual plates off the line and the newest point: resting heart rate's history and HRV's.
 *  - P-116 (Strain's live points named by what they count) and P-118 (Tools at 08:10, the Quick log's mood from the
 *    morning ratings) at 360 dp.
 */
class R60_R7HB2ShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R6Shots.WHOLE), useDeviceResolution = true)

    @Test fun readyRated() = paparazzi.redShot("redline", R6Shots.rated, tab = 1, stack = listOf("readiness"), clock = RedMoments.at(8, 10))
    @Test fun restHistory() = paparazzi.redShot("redline", CS.hist("rest"), tab = 1, stack = listOf("history"))
    @Test fun hrvHistory() = paparazzi.redShot("redline", CS.hist("hrv"), tab = 1, stack = listOf("hrv"))
    @Test fun strain() = paparazzi.redShot("redline", tab = 1, stack = listOf(RL_MORE_ROUTE + "strain"))
    @Test fun toolsRated() = paparazzi.redShot("redline", R7HB2Shots.moodRated, tab = 0, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(8, 10))
}

class R60_R7HB2BigShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R6Shots.WHOLE_BIG, 1.3f), useDeviceResolution = true)

    @Test fun readyRated() = paparazzi.redShot("redline", R6Shots.rated, tab = 1, stack = listOf("readiness"), clock = RedMoments.at(8, 10))
    @Test fun restHistory() = paparazzi.redShot("redline", CS.hist("rest"), tab = 1, stack = listOf("history"))
    @Test fun hrvHistory() = paparazzi.redShot("redline", CS.hist("hrv"), tab = 1, stack = listOf("hrv"))
}

internal object R7HB2Shots {
    /** 08:10, rated: the morning ratings' own mood entry at 08:05 in the Quick log's file, no other mood tap that morning. */
    val moodRated: UiState by lazy {
        val zone = java.time.ZoneId.systemDefault()
        val st = RedMoments.rated
        val g = st.out.board.guesses.last { it.date == RedMoments.today }
        val at = RedMoments.today.atTime(8, 5).atZone(zone).toInstant().toEpochMilli()
        val habits = st.phone.habits.filter { !(it.second.startsWith(FeelKinds.MOOD) && DayClock.dayOfMs(it.first, zone) == RedMoments.today) } +
            (at to FeelKinds.MOOD + g.ready)
        st.copy(phone = st.phone.copy(habits = habits))
    }
}
