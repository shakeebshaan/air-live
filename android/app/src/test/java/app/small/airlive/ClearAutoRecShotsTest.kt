package app.small.airlive

import android.Manifest
import org.junit.Rule
import org.junit.Test

/*
 * 4.15.2 Record by itself renders: its row on Record a route (on, a permission to turn on, recording by itself with two
 * short ones left out, the battery low, held after a Stop, off, a phone without Play services) and the whole screen with
 * the row above Auto-pause, idle and while one that started by itself records. Made-up data only (ClearSample.kt, the
 * invented sample run of OutingSamples).
 */
internal object AutoRecSamples {
    private fun ui(u: AutoRecUi, base: UiState = CS.ui, prefs: Map<String, String> = emptyMap()): UiState =
        base.copy(out = base.out.copy(autoRec = u, prefs = base.out.prefs + prefs))

    /** On, everything allowed; the sample's newest recording kept as one that started by itself. */
    val on: UiState = ui(AutoRecUi(kept = CS.ui.sessions.take(1).map { it.start }.toSet()))
    /** Location "Allow all the time" not given. */
    val needsAllTheTime: UiState = on.copy(setup = on.setup.copy(snap = CS.snap.copy(granted = CS.snap.granted - Manifest.permission.ACCESS_BACKGROUND_LOCATION)))
    /** A walk started one by itself; two short ones were left out earlier today. */
    val recording: UiState = OutingSamples.liveMoving.let { ui(AutoRecUi(auto = it.trackStart, leftToday = 2), it) }
    val lowBattery: UiState = ui(AutoRecUi(battery = 8))
    val held: UiState = ui(AutoRecUi(held = true, leftToday = 1))
    val off: UiState = ui(AutoRecUi(), prefs = mapOf(AutoRecRule.KEY to "0"))
    val noPlayServices: UiState = ui(AutoRecUi(playServices = false))
}

class ClearAutoRecShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val record = listOf("record")

    @Test fun rowOn() = paparazzi.afterAlone(AutoRecSamples.on, "Record a route") { Section("This route") { AutoRecRow(it); AutoPauseRow(it) } }
    @Test fun rowNeedsAllTheTime() = paparazzi.afterAlone(AutoRecSamples.needsAllTheTime, "Record a route") { Section("This route") { AutoRecRow(it) } }
    @Test fun rowRecordingByItself() = paparazzi.afterAlone(AutoRecSamples.recording, "Record a route") { Section("Live") { AutoRecRow(it); AutoPauseRow(it) } }
    @Test fun rowLowBattery() = paparazzi.afterAlone(AutoRecSamples.lowBattery, "Record a route") { Section("This route") { AutoRecRow(it) } }
    @Test fun rowHeldAfterAStop() = paparazzi.afterAlone(AutoRecSamples.held, "Record a route") { Section("This route") { AutoRecRow(it) } }
    @Test fun rowOff() = paparazzi.afterAlone(AutoRecSamples.off, "Record a route") { Section("This route") { AutoRecRow(it) } }
    @Test fun rowNoPlayServices() = paparazzi.afterAlone(AutoRecSamples.noPlayServices, "Record a route") { Section("This route") { AutoRecRow(it) } }

    // Record a route whole, the row just above Auto-pause
    @Test fun recordScreen() = paparazzi.both(AutoRecSamples.on, tab = 2, stack = record)
    @Test fun recordScreenRecordingByItself() = paparazzi.both(AutoRecSamples.recording, tab = 2, stack = record)
    @Test fun recordScreenNeedsAllTheTime() = paparazzi.both(AutoRecSamples.needsAllTheTime, tab = 2, stack = record)
}
