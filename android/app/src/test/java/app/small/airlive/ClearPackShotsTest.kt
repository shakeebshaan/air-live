package app.small.airlive

import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Rule
import org.junit.Test

/*
 * Critic loop pack-1 (12 Dec 2026): the states no older render showed. Empty Health Connect (allowed, nothing in it, the
 * band still live), auto-lite (the phone ran slow / battery saver), Android 12 (below 13: no AGSL shader, Health Connect
 * as its own app), font scale 1.3 and a 360 dp wide screen. Made-up data (ClearSample.kt), still frames.
 * The other states (no band = *NoReading / *NoBand, permissions not given = *Needs / Setup overview, the first days)
 * are in the older classes.
 */

internal object PackStates {
    /** Health Connect allowed and read, but it holds nothing: no band day, no history, no heart graph, no scores. */
    val emptyHc: UiState = CS.ui.copy(
        hc = HcState.READY, history = null, ins = null, recoveries = emptyList(), burn = BurnUi(),
        heartToday = null, restLatest = null,
        hist = HistUi(fill = FillUi(state = FillState(next = null, done = true, records = 0), allowed = true), store = StoreUi()),
    )

    /** Android 12 (API 32): every permission it has given, Health Connect as its own app. */
    val android12: UiState = CS.ui.copy(setup = SetupUi(snap = allOn(32), seen = true))

    /** Android 12, first start: nothing given yet. */
    val android12Fresh: UiState = CS.ui.copy(setup = SetupUi(snap = PermSnapshot(sdk = 32, hcWanted = SetupSamples.hc)))

    /** 360 dp wide at the Pixel 5's density (990 px at 440 dpi). */
    fun narrow(tall: Boolean): DeviceConfig {
        val d = DeviceConfig.PIXEL_5
        return d.copy(screenWidth = 360 * d.density.dpiValue / 160, screenHeight = if (tall) 4_600 else 2_340)
    }

    /** The screens the font-scale and width sweeps draw: the five tabs, then the busiest details. */
    val tabs = listOf(0, 1, 2, 3, 4)
    val details: List<List<String>> = listOf(
        listOf("settings"), listOf("settings", "permissions"), listOf("live"), listOf("number:rest"),
        listOf("settings", "show"), listOf("tests"), listOf(X414b.ROUTE + "dash"), listOf(X414b.ROUTE + "games"),
    )
}

/** A Show screen (or any stack) with the Show locals the Show renders use; light then dark unless [lightOnly]. */
private fun Paparazzi.packShot(st: UiState, stack: List<String>, tab: Int = 0, lightOnly: Boolean = false) {
    for (dark in if (lightOnly) listOf(false) else listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalFxSample provides FxSample(), LocalShowT provides 2.4f,
            ) { ClearApp(st, noop40, tab, stack, null, null) }
        }
    }
}

/** Empty Health Connect: the five tabs at phone height. */
class ClearPackEmptyHcShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun today() = paparazzi.both(PackStates.emptyHc, tab = 0)
    @Test fun heart() = paparazzi.both(PackStates.emptyHc, tab = 1)
    @Test fun activity() = paparazzi.both(PackStates.emptyHc, tab = 2)
    @Test fun sleep() = paparazzi.both(PackStates.emptyHc, tab = 3)
    @Test fun trends() = paparazzi.both(PackStates.emptyHc, tab = 4)
}

/** Empty Health Connect: Settings > Band and data, a number's history, the Everything dashboard (whole, tall). */
class ClearPackEmptyHcDetailShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun bandAndData() = paparazzi.both(PackStates.emptyHc, stack = listOf("settings", "settings-data"))
    @Test fun numberRest() = paparazzi.both(PackStates.emptyHc, stack = listOf("number:rest"))
    @Test fun dashboard() = paparazzi.both(PackStates.emptyHc, stack = listOf(X414b.ROUTE + "dash"))
}

/** Auto-lite (G20): the phone ran slow, or battery saver is on; Show holds still and says why. */
class ClearPackLiteShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun off() { Lite.saver = false; Lite.reset() }

    /** Motion in Show on (lite only matters then), the band live in zone 3. */
    private val moving = CS.ui.copy(settings = CS.ui.settings.copy(showMotion = true), connected = true, bpm = 148, hrStaleS = 0)

    @Test fun showHomeRanSlow() { Lite.slow = true; paparazzi.packShot(moving, listOf("settings", "show")) }
    @Test fun livingRanSlow() { Lite.slow = true; paparazzi.packShot(moving, listOf("show:living")) }
    @Test fun livingBatterySaver() { Lite.saver = true; paparazzi.packShot(moving, listOf("show:living")) }
    @Test fun monitorRanSlow() { Lite.slow = true; paparazzi.packShot(moving, listOf("show:monitor")) }
}

/**
 * Android 12 (below 13): Setup and Permissions at API 32, and the living background's note with Build.VERSION.SDK_INT
 * set to 32 for that one render (the AGSL bands need 33; renders always draw the other way, as on such a phone).
 */
class ClearPackOldAndroidShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private var sdkWas: Int? = null

    @After fun sdkBack() { sdkWas?.let { setSdk(it) }; sdkWas = null }

    @Test fun setupOverview() = paparazzi.both(PackStates.android12Fresh)
    @Test fun permissions() = paparazzi.both(PackStates.android12, stack = listOf("settings", "permissions"))
    @Test fun today() = paparazzi.both(PackStates.android12, tab = 0)
    @Test fun livingBackground() {
        sdkWas = Build.VERSION.SDK_INT
        setSdk(32)
        check(Build.VERSION.SDK_INT == 32) { "SDK_INT not set" }
        paparazzi.packShot(PackStates.android12.copy(connected = true, bpm = 148, hrStaleS = 0), listOf("show:living"))
    }

    /** Build.VERSION.SDK_INT is a static final set at start-up (not a constant): written through Unsafe, test only. */
    private fun setSdk(v: Int) {
        val f = Build.VERSION::class.java.getField("SDK_INT")
        val uc = Class.forName("sun.misc.Unsafe")
        val u = uc.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val base = uc.getMethod("staticFieldBase", java.lang.reflect.Field::class.java).invoke(u, f)
        val off = uc.getMethod("staticFieldOffset", java.lang.reflect.Field::class.java).invoke(u, f) as Long
        uc.getMethod("putInt", Any::class.java, Long::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(u, base, off, v)
    }
}

/** Font scale 1.3: the five tabs at phone height, light. */
class ClearPackFont13ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(fontScale = 1.3f)

    @Test fun tabs() = PackStates.tabs.forEach { t -> paparazzi.clearShot("tab$t", false, CS.ui, t) }
}

/** Font scale 1.3: Settings, Permissions, Heart now, a number, Show, Heart tests, the dashboard, Games (whole, light). */
class ClearPackFont13DetailShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 1.3f)

    @Test fun details() = PackStates.details.forEach { st -> paparazzi.clearShot(name(st), false, CS.ui, 0, st) }
}

/** 360 dp wide: the five tabs at phone height, light. */
class ClearPackNarrowShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = PackStates.narrow(tall = false), useDeviceResolution = true)

    @Test fun tabs() = PackStates.tabs.forEach { t -> paparazzi.clearShot("tab$t", false, CS.ui, t) }
}

/** 360 dp wide: the same details as the font-scale sweep (whole, light). */
class ClearPackNarrowDetailShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = PackStates.narrow(tall = true), useDeviceResolution = true)

    @Test fun details() = PackStates.details.forEach { st -> paparazzi.clearShot(name(st), false, CS.ui, 0, st) }
}

/** A file-name-safe label for a stack's last screen. */
private fun name(stack: List<String>): String = stack.last().replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')
