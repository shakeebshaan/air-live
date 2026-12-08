package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * 4.0 CLEAR, fork C: the Sleep and Trends tabs and every detail they open. Made-up data only (ClearSample.kt).
 * States: normal, Health Connect off, the first days (nothing worked out yet), a first week (too few days), a past day,
 * usage access off and the microphone off (phone at night).
 */

private object ST {
    /** Health Connect not granted: every card shows its Turn on. */
    val noHealth: UiState = CS.ui.copy(setup = SetupUi(snap = CS.snap.copy(hcGranted = emptySet()), seen = true))
    /** The first day: linked and live, nothing synced or worked out yet. */
    val firstDays: UiState = CS.ui.copy(history = null, ins = null, recoveries = emptyList(), burn = BurnUi())
    /** The first 4 days of day lines: most cards say how many days they still need. */
    val firstWeek: UiState = CS.ui.copy(ins = Sample31.firstWeek.ins, age = null)
    /** 9 days back, as that day stood. */
    val pastDay: UiState = CS.hist("rest", viewDay = Sample34.today.minusDays(9))
    val noUsage: UiState = CS.ui.copy(setup = SetupUi(snap = CS.snap.copy(usage = false), seen = true))
    val noMic: UiState = CS.ui.copy(setup = SetupUi(snap = CS.snap.copy(granted = CS.snap.granted - Perm.MIC.runtime.toSet()), seen = true))
}

/** The two tab roots at phone height, in each state. */
class ClearSleepTrendsTabShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi()

    @Test fun sleep() = paparazzi.both(tab = 3)
    @Test fun trends() = paparazzi.both(tab = 4)
    @Test fun sleepNeeds() = paparazzi.both(ST.noHealth, tab = 3)
    @Test fun trendsNeeds() = paparazzi.both(ST.noHealth, tab = 4)
    @Test fun sleepFirstDays() = paparazzi.both(ST.firstDays, tab = 3)
    @Test fun trendsFirstDays() = paparazzi.both(ST.firstDays, tab = 4)
    @Test fun sleepFirstWeek() = paparazzi.both(ST.firstWeek, tab = 3)
    @Test fun trendsFirstWeek() = paparazzi.both(ST.firstWeek, tab = 4)
    @Test fun sleepPastDay() = paparazzi.both(ST.pastDay, tab = 3)
    @Test fun trendsPastDay() = paparazzi.both(ST.pastDay, tab = 4)
}

/** Every Sleep and Trends detail, whole (tall). */
class ClearSleepTrendsDetailShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    @Test fun night() = paparazzi.both(tab = 3, stack = listOf("night"))
    @Test fun nightPastDay() = paparazzi.both(ST.pastDay, tab = 3, stack = listOf("night"))
    @Test fun nightFirstDays() = paparazzi.both(ST.firstDays, tab = 3, stack = listOf("night"))
    @Test fun score() = paparazzi.both(CS.hist("sleepScore", inputsAt = Sample34.today), tab = 3, stack = listOf("score"))
    @Test fun debt() = paparazzi.both(tab = 3, stack = listOf("debt"))
    @Test fun debtFirstWeek() = paparazzi.both(ST.firstWeek, tab = 3, stack = listOf("debt"))
    @Test fun rhythm() = paparazzi.both(tab = 3, stack = listOf("rhythm"))
    @Test fun helps() = paparazzi.both(tab = 3, stack = listOf("helps"))
    @Test fun helpsFirstWeek() = paparazzi.both(ST.firstWeek, tab = 3, stack = listOf("helps"))
    @Test fun sleepPhone() = paparazzi.both(tab = 3, stack = listOf("sleepphone"))
    @Test fun sleepPhoneNoUsage() = paparazzi.both(ST.noUsage, tab = 3, stack = listOf("sleepphone"))
    @Test fun sleepPhoneNoMic() = paparazzi.both(ST.noMic, tab = 3, stack = listOf("sleepphone"))
    @Test fun week() = paparazzi.both(tab = 4, stack = listOf("week"))
    @Test fun numbers() = paparazzi.both(tab = 4, stack = listOf("numbers"))
    @Test fun records() = paparazzi.both(tab = 4, stack = listOf("records"))
    @Test fun year() = paparazzi.both(CS.hist("steps"), tab = 4, stack = listOf("year"))
    @Test fun clock() = paparazzi.both(tab = 4, stack = listOf("clock"))
    @Test fun clockFirstWeek() = paparazzi.both(ST.firstWeek, tab = 4, stack = listOf("clock"))
    @Test fun weekGrid() = paparazzi.both(tab = 4, stack = listOf("weekgrid"))
    @Test fun compare() = paparazzi.both(tab = 4, stack = listOf("compare"))
    @Test fun day() = paparazzi.both(tab = 4, stack = listOf("day"))
    @Test fun big() = paparazzi.both(tab = 4, stack = listOf("big"))
}

/** Large text (font scale 2.0): the two tab roots, whole. */
class ClearSleepTrendsBigTextShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun sleep() = paparazzi.both(tab = 3)
    @Test fun trends() = paparazzi.both(tab = 4)
}
