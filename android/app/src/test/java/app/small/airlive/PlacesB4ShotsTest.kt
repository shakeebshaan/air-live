package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 row B4 (Places) renders, CLEAR light, CLEAR dark and REDLINE: Places tools' Wi-Fi places block (on and working, the
 * "Allow all the time" line, off), and Office and home days with days that had no trail placed by Wi-Fi. Made-up values only.
 */
private object B4 {
    private val now = Sample.now.toEpochMilli()
    val on = CS.ui.trail.copy(wifiPlace = "Home", wifiLog = WifiLogUi(on = true, set = false, fine = true, bg = true, known = 2, arrivals = 11, days = 4, minutes = 2_315, lastAt = now - 9 * 60_000L))
    val noBg = CS.ui.trail.copy(wifiPlace = null, wifiLog = WifiLogUi(on = true, fine = true, bg = false))
    val off = CS.ui.trail.copy(wifiPlace = "Work", wifiLog = WifiLogUi(on = false, set = true, fine = true, bg = true, known = 2))

    /** Office and home days where the newest days had no trail and the Wi-Fi place log placed them. */
    val kinds: UiState = run {
        val st = WaySamples.st(WaySamples.full)
        val k = st.out.ways.kinds!!
        val zone = ZoneId.systemDefault()
        val today = Sample.now.atZone(zone).toLocalDate()
        val wifiDates = setOf(today.minusDays(1), today.minusDays(2), today.minusDays(4))
        val days = k.days.map { d ->
            if (d.date !in wifiDates || d.kind == null) d
            else if (d.kind == DayKind.OFFICE) d.copy(wifi = true, workMin = 505) else d.copy(wifi = true, kind = DayKind.HOME, workMin = 0, homeMin = 690, knownMin = 720)
        }
        st.copy(out = st.out.copy(ways = st.out.ways.copy(kinds = k.copy(days = days, byWifi = days.count { it.wifi && it.kind != null }))), trail = st.trail.copy(wifiLog = on.wifiLog))
    }
}

/** A block alone: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.b4Alone(t: TrailUi) {
    val st = CS.ui.copy(trail = t)
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen("Places tools", null) { WifiPlacesSection(t) } }
            }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides true, LocalState provides st) {
                    Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen("Places tools", null) { WifiPlacesSection(t) } }
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

/** A whole screen: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.b4App(st: UiState, tab: Int, stack: List<String>) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
                ClearApp(st, noop40, tab, stack, null, null)
            }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides true) {
                    ClearApp(st, noop40, tab, stack, null, null)
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

class PlacesB4ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // E11: the Wi-Fi place log on Places tools
    @Test fun wifiPlacesOn() = paparazzi.b4Alone(B4.on)
    @Test fun wifiPlacesNeedsAllTheTime() = paparazzi.b4Alone(B4.noBg)
    @Test fun wifiPlacesOff() = paparazzi.b4Alone(B4.off)

    // T1: days with no trail placed by Wi-Fi
    @Test fun officeHomeDaysByWifi() = paparazzi.b4App(B4.kinds, 4, listOf(X410.ROUTE + "ways/daykinds"))
}
