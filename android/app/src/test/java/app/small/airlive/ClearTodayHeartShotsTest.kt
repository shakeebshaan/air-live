package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 4.0 CLEAR, fork A: the Today and Heart tabs, the Heart details, Settings > Band and data and Screen speed.
 * Every state the screens have: live, no reading, a permission off, the first days (nothing yet), a past day.
 */

private object TH {
    /** The band not linked: no live reading anywhere. */
    val noReading: UiState = CS.ui.copy(connected = false, bpm = null, scanning = false, hrHistory = emptyList())
    /** First start, nothing granted (every card shows its Turn on). */
    val needs: UiState = CS.ui.copy(setup = SetupUi(snap = SetupSamples.fresh, seen = true))
    /** The first day: linked and live, nothing synced or worked out yet. */
    val firstDays: UiState = CS.ui.copy(history = null, ins = null, recoveries = emptyList(), phone = PhoneUi(calendar = true, usage = true, phoneState = true, mic = true), burn = BurnUi())
    /** 9 days back, as that day stood. */
    val pastDay: UiState = CS.hist("rest", viewDay = Sample34.today.minusDays(9))
    val recording: UiState = CS.ui.copy(recording = true, recordS = 754, rows = 754)
    val recoveryRunning: UiState = CS.ui.copy(recov = RecoveryView(48, 152, 19, null, false))
    val breathing: UiState = CS.ui.copy(phone = CS.ui.phone.copy(breathing = Sample.now.toEpochMilli() - 12_000))
    val speed: UiState = Hist34.ui(meter = Hist34.meter).copy(setup = CS.ui.setup)
}

/** The two tab roots at phone height, in each state. */
class ClearTodayHeartTabShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi()

    @Test fun today() = paparazzi.both(tab = 0)
    @Test fun heart() = paparazzi.both(tab = 1)
    @Test fun todayNoReading() = paparazzi.both(TH.noReading, tab = 0)
    @Test fun heartNoReading() = paparazzi.both(TH.noReading, tab = 1)
    @Test fun todayNeeds() = paparazzi.both(TH.needs, tab = 0)
    @Test fun heartNeeds() = paparazzi.both(TH.needs, tab = 1)
    @Test fun todayFirstDays() = paparazzi.both(TH.firstDays, tab = 0)
    @Test fun heartFirstDays() = paparazzi.both(TH.firstDays, tab = 1)
    @Test fun todayPastDay() = paparazzi.both(TH.pastDay, tab = 0)
    @Test fun heartPastDay() = paparazzi.both(TH.pastDay, tab = 1)
}

/** Every Heart detail and the two Settings screens, whole (tall). */
class ClearTodayHeartDetailShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    /** Both tabs with every card at normal text size. */
    @Test fun todayWhole() = paparazzi.both(tab = 0)
    @Test fun heartWhole() = paparazzi.both(tab = 1)
    /** 4.15.3: the full graph with every tool, reached from the Heart tab's graph. */
    @Test fun heartGraph() = paparazzi.both(tab = 1, stack = listOf("heartgraph"))
    @Test fun readiness() = paparazzi.both(CS.hist("readiness", inputsAt = Sample34.today), tab = 1, stack = listOf("readiness"))
    @Test fun live() = paparazzi.both(tab = 1, stack = listOf("live"))
    @Test fun liveNoReading() = paparazzi.both(TH.noReading, tab = 1, stack = listOf("live"))
    @Test fun liveRecording() = paparazzi.both(TH.recording, tab = 1, stack = listOf("live"))
    @Test fun livePastDay() = paparazzi.both(TH.pastDay, tab = 1, stack = listOf("live"))
    @Test fun liveFirstDays() = paparazzi.both(TH.firstDays, tab = 1, stack = listOf("live"))
    @Test fun resting() = paparazzi.both(CS.hist("rest"), tab = 1, stack = listOf("history"))
    @Test fun hrv() = paparazzi.both(CS.hist("hrv"), tab = 1, stack = listOf("hrv"))
    @Test fun stress() = paparazzi.both(CS.hist("stressScore", inputsAt = Sample34.today), tab = 1, stack = listOf("stress"))
    @Test fun recovery() = paparazzi.both(tab = 1, stack = listOf("recovery"))
    @Test fun recoveryRunning() = paparazzi.both(TH.recoveryRunning, tab = 1, stack = listOf("recovery"))
    @Test fun fitness() = paparazzi.both(tab = 1, stack = listOf("fitness"))
    @Test fun alerts() = paparazzi.both(tab = 1, stack = listOf("alerts"))
    @Test fun context() = paparazzi.both(tab = 1, stack = listOf("context"))
    @Test fun contextBreathing() = paparazzi.both(TH.breathing, tab = 1, stack = listOf("context"))
    @Test fun contextNeeds() = paparazzi.both(TH.needs, tab = 1, stack = listOf("context"))
    @Test fun bandAndData() = paparazzi.both(stack = listOf("settings", "settings-data"))
    @Test fun screenSpeed() = paparazzi.both(TH.speed, stack = listOf("settings", "settings-speed"))
}

/** Large text (font scale 2.0): the two tab roots, whole. */
class ClearTodayHeartBigTextShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun today() = paparazzi.both(tab = 0)
    @Test fun heart() = paparazzi.both(tab = 1)
    @Test fun alerts() = paparazzi.both(tab = 1, stack = listOf("alerts"))
}

/** The longest screens whole (1080 x 12000): Heart now, Your heart in your day and Band and data to the end. */
class ClearTodayHeartLongShotsTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = clearDevice(tall = true).copy(screenHeight = 12_000), useDeviceResolution = true)

    @Test fun live() = paparazzi.both(TH.recording, tab = 1, stack = listOf("live"))
    @Test fun context() = paparazzi.both(TH.breathing, tab = 1, stack = listOf("context"))
    @Test fun bandAndData() = paparazzi.both(stack = listOf("settings", "settings-data"))
}
