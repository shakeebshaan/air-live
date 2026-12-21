package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * 5.2 G-d renders: G4's liquid rings (a still level frame, a frame mid-slosh with the phone tilted, goals reached, no
 * readings) in CLEAR light, CLEAR dark and REDLINE; the Show space opened from Today's new button; G15's sky colours
 * (CLEAR only: REDLINE is dark only) on Today at sunrise, at midday and at sunset, the rain with them, the switch in
 * Settings, and REDLINE with the switch on (no tint, no switch). Made-up data, still frames.
 */
private object GD {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val sun = Sun.times(LocalDate.of(2026, 12, 6), 46.5, 9.5, zone)!!
    fun at(ms: Long): Clock = Clock.fixed(Instant.ofEpochMilli(ms), zone)
    val sunrise = at(sun.first + 25 * 60_000L)
    val midday = at((sun.first + sun.second) / 2)
    val sunset = at(sun.second - 15 * 60_000L)

    private val skyOn = CS.ui.settings.copy(appearance = Appearance.SKY, skyTint = true, look = AirLook.CLEAR)
    val sky: UiState = CS.ui.copy(lat = 46.5, lon = 9.5, settings = skyOn)
    val skyRain: UiState = sky.copy(trail = sky.trail.copy(wxOn = true, wx = Wx(sun.first + 15 * 60_000L, 6.0, 92.0, 0.0, 30.0, 8.0, rain = 2.8)))

    /** Part way to each goal, so the surfaces show (the sample day has steps past its goal; its active minutes stay past theirs, one full vessel). */
    val part: UiState = CS.ui.copy(history = CS.ui.history?.copy(steps = 5_640L, sleepMin = 312))
    val done: UiState = CS.ui.copy(history = CS.ui.history?.copy(steps = 14_200L, sleepMin = 540))
    val empty: UiState = CS.ui.copy(history = null)
}

/** CLEAR light, CLEAR dark and REDLINE of [stack] over [tab], with the slosh pose pinned and made-up gravity. */
private fun Paparazzi.three(st: UiState, tab: Int = 0, stack: List<String> = emptyList(), pose: SloshPose? = null, fx: FxSample? = null) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalHeartDays provides SampleHeart.days, LocalSloshPose provides pose, LocalFxSample provides fx,
            ) { ClearApp(st, noop40, tab, stack, null, null) }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(
                    LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                    LocalDark provides true, LocalHeartDays provides SampleHeart.days, LocalSloshPose provides pose, LocalFxSample provides fx,
                ) { ClearApp(st, noop40, tab, stack, null, null) }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

/** CLEAR under Sky at [clock] ([dark] as Sky's phase sets it then). */
private fun Paparazzi.sky(name: String, dark: Boolean, st: UiState, clock: Clock, tab: Int = 0, stack: List<String> = emptyList()) = snapshot(name) {
    AirTheme(dark, st.settings.skin) {
        CompositionLocalProvider(
            LocalStill provides true, LocalClock provides clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
            LocalDark provides dark, LocalHeartDays provides SampleHeart.days,
        ) { ClearApp(st, noop40, tab, stack) }
    }
}

class ShowGdShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // G4 liquid rings
    @Test fun liquidLevel() = paparazzi.three(GD.part, stack = listOf("show:liquid"))
    @Test fun liquidSlosh() = paparazzi.three(GD.part, stack = listOf("show:liquid"), pose = SloshPose(0.42f, 0.13f, 0.6f), fx = FxSample(gx = 3.9f, gy = 9.0f))
    @Test fun liquidGoalsReached() = paparazzi.three(GD.done, stack = listOf("show:liquid"), pose = SloshPose(-0.25f, 0.08f, 2.2f))
    @Test fun liquidNoReadings() = paparazzi.three(GD.empty, stack = listOf("show:liquid"))

    // the Show space one tap from Today
    @Test fun showFromToday() = paparazzi.three(CS.ui, stack = listOf("show"))

    // G15 sky colours (CLEAR)
    @Test fun skySunriseToday() = paparazzi.sky("light", false, GD.sky, GD.sunrise)
    @Test fun skyMiddayToday() = paparazzi.sky("light", false, GD.sky, GD.midday)
    @Test fun skySunsetToday() = paparazzi.sky("dark", true, GD.sky, GD.sunset)
    @Test fun skySunriseRain() = paparazzi.sky("light", false, GD.skyRain, GD.sunrise)
    @Test fun skySunsetSleep() = paparazzi.sky("dark", true, GD.sky, GD.sunset, tab = 3)
    @Test fun skyMiddayDetail() = paparazzi.sky("light", false, GD.sky, GD.midday, stack = listOf("show:liquid"))
    @Test fun skySettingsSwitch() = paparazzi.sky("light", false, GD.sky, GD.sunrise, stack = listOf("settings"))
    /** REDLINE is dark only: with Sky colours stored on, no tint and no switch. */
    @Test fun skyRedlineIgnored() {
        val st = GD.sky.copy(settings = GD.sky.settings.copy(look = AirLook.REDLINE))
        try {
            paparazzi.snapshot("redline") {
                AirTheme(true, look = AirLook.REDLINE) {
                    CompositionLocalProvider(LocalStill provides true, LocalClock provides GD.sunrise, LocalBeats provides SampleBeats(sampleRr(72)), LocalDark provides true) {
                        ClearApp(st, noop40, 0, listOf("settings"))
                    }
                }
            }
        } finally { LookNow.look = AirLook.CLEAR }
    }
}
