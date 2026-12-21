package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId

/*
 * 4.14 fork E renders, W5 demo mode: Today, Heart and Trends on the made-up year under the Sample banner, a number's
 * history and a past day on it, Settings > Privacy and licences with demo mode off and on, the demo screen (off and on) and
 * the short screen while the year is being made. The "real" state under it is the renders' own made-up sample (CS.ui):
 * demo mode replaces it, as it replaces a real one.
 */
internal object DemoShots {
    val zone: ZoneId = ZoneId.systemDefault()
    val built: DemoBuilt by lazy { Demo.build(DemoYear(Sample.now.atZone(zone).toLocalDate(), zone), Sample.now, 35) }

    /** The app's state with demo mode switched on (and the part's state after the year was made). */
    fun real(vararg p: Pair<String, String>, demo: Boolean = true): UiState {
        val y = built.year
        val d = if (demo) DemoUi(ready = true, first = y.first, last = y.last, days = built.days.size) else DemoUi(ready = true)
        val prefs = CS.ui.out.prefs + p.toMap() + (if (demo) mapOf(Demo.KEY to "1") else emptyMap())
        return CS.ui.copy(out = CS.ui.out.copy(prefs = prefs, demo = d, lock = LockUi(ready = true, secure = true)))
    }

    /** What MainActivity shows with demo mode on. */
    fun ui(b: DemoBuilt = built, real: UiState = real()): UiState = Demo.pick(real, b)!!
}

/** A screen as MainActivity draws it in demo mode: the sample's heart days and beats, the renders' fixed clock. */
internal fun Paparazzi.demoShot(name: String, st: UiState, dark: Boolean, tab: Int = 0, stack: List<String> = emptyList(), b: DemoBuilt = DemoShots.built) = snapshot(name) {
    AirTheme(dark) {
        CompositionLocalProvider(
            LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(Demo.rr(st.bpm ?: 72)),
            LocalDark provides dark, LocalHeartDays provides b.heart(inline = true),
        ) { ClearApp(st, noop40, tab, stack) }
    }
}

internal fun Paparazzi.demoBoth(st: UiState, tab: Int = 0, stack: List<String> = emptyList(), b: DemoBuilt = DemoShots.built) {
    demoShot("light", st, false, tab, stack, b)
    demoShot("dark", st, true, tab, stack, b)
}

class ClearDemoShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val privacy = listOf("settings", "settings-privacy")

    // Today, Heart and Trends in demo mode, with the banner
    @Test fun todayDemo() = paparazzi.demoBoth(DemoShots.ui())
    @Test fun heartDemo() = paparazzi.demoBoth(DemoShots.ui(), tab = 1)
    @Test fun trendsDemo() = paparazzi.demoBoth(DemoShots.ui(), tab = 4)
    @Test fun sleepDemo() = paparazzi.demoShot("light", DemoShots.ui(), false, tab = 3)

    // a number's history and a past day, answered by the sample
    @Test fun restHistoryDemo() {
        val b = Demo.hist(DemoShots.built, HistCmd.Open("rest"))
        paparazzi.demoBoth(DemoShots.ui(b), tab = 1, stack = listOf("number:rest"), b = b)
    }
    @Test fun pastDayDemo() {
        val b = Demo.hist(DemoShots.built, HistCmd.ViewDay(DemoShots.built.today.minusDays(2)))
        paparazzi.demoShot("light", DemoShots.ui(b), false, b = b)
    }

    // Settings > Privacy and licences: off (the real app) and on (in demo mode)
    @Test fun privacyDemoOff() = paparazzi.both(DemoShots.real(demo = false), stack = privacy)
    @Test fun privacyDemoOn() = paparazzi.demoBoth(DemoShots.ui(), stack = privacy)

    // the demo screen, off and on; the screen while the year is made
    @Test fun demoScreenOff() = paparazzi.both(DemoShots.real(demo = false), stack = listOf("settings", X414.ROUTE + "demo"))
    @Test fun demoScreenOn() = paparazzi.demoBoth(DemoShots.ui(), stack = listOf("settings", X414.ROUTE + "demo"))
    @Test fun demoMaking() {
        val st = DemoShots.real().copy(out = DemoShots.real().out.copy(demo = DemoUi(ready = true, making = true)))
        for ((name, dark) in listOf("light" to false, "dark" to true)) paparazzi.snapshot(name) {
            AirTheme(dark) { CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark) { DemoMaking(st) } }
        }
    }
}
