package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.3 fork DEVICES renders: the section on Outside the app (all off, all on) and the six screens (TV page, two hearts,
 * room lights, repeater, band wake, hooks) in their states, light and dark, two at 200 % text. Made-up data only:
 * private-range addresses, invented heart rates and device labels.
 */
internal object NS {
    private val now = Sample.now.toEpochMilli()

    /** A made-up 10-minute line around [mid] (0 = no reading in [gap]). */
    fun line(mid: Int, amp: Double, phase: Double, gap: IntRange? = null) = IntArray(600) { i ->
        if (gap != null && i in gap) 0 else (mid + amp * sin(i / 40.0 + phase) + 3 * sin(i / 7.0)).roundToInt()
    }

    val bulbs = listOf(Bulb(BulbKind.WIZ, "192.168.1.40", "Desk lamp"), Bulb(BulbKind.GOVEE, "192.168.1.41", "Govee H6000"))

    val two = TwoUi(
        state = StrapState.LINKED, name = "HR Strap 12", bpm = 151, mine = line(140, 10.0, 0.0), theirs = line(142, 12.0, -0.5, 120..150),
        z2Mine = 7 * 60 + 12, z2Theirs = 11 * 60 + 40, low = 74, since = now - 14 * 60_000,
    )

    fun ui(prefs: Map<String, String>, net: NetUi, bpm: Int = 118): UiState =
        CS.ui.copy(bpm = bpm, connected = true, hrStaleS = 0, out = OutUi(prefs = prefs, net = net))

    val allOff = ui(emptyMap(), NetUi())

    val allOn = ui(
        mapOf(NetKeys.TV to "1", NetKeys.LIGHTS to "1", NetKeys.REP to "1", NetKeys.HOOKS to "1", NetKeys.TWO_LABEL to "Gym partner"),
        NetUi(
            tv = TvUi(on = true, url = "http://192.168.1.23:8787", pin = "042517", watching = 1),
            two = two,
            rep = RepUi(on = true, advertising = true, clients = listOf("Indoor bike"), subscribed = 1),
            wake = BandWakeUi(paired = "Air"),
            lights = LightsUi(bulbs = bulbs, last = "zone 3 colour at 70 %", lastAt = now - 40_000),
        ),
    )
}

class ClearOutNetShotsTest {
    @get:Rule val paparazzi: Paparazzi = clearPaparazzi(tall = true)

    private fun section(st: UiState) {
        for (dark in listOf(false, true)) paparazzi.snapshot(if (dark) "dark" else "light") {
            AirTheme(dark) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                    Box(Modifier.fillMaxSize().background(air.bg).padding(horizontal = 16.dp)) { NetSection(st) }
                }
            }
        }
    }

    private fun screen(st: UiState, name: String) = paparazzi.both(st, stack = listOf("settings-outside", "out:net/$name"))

    @Test fun sectionAllOff() = section(NS.allOff)
    @Test fun sectionAllOn() = section(NS.allOn)

    @Test fun tvServing() = screen(NS.allOn, "tv")
    @Test fun tvNotOnWifi() = screen(NS.ui(mapOf(NetKeys.TV to "1"), NetUi(tv = TvUi(on = true, why = "Not on Wi-Fi. Connect the phone to your home Wi-Fi; the page starts by itself."))), "tv")
    @Test fun tvOff() = screen(NS.allOff, "tv")

    @Test fun twoFound() = screen(NS.ui(emptyMap(), NetUi(two = TwoUi(state = StrapState.SCANNING, found = listOf(
        StrapFound("AA:BB:CC:00:00:01", "HR Strap 12", -58), StrapFound("AA:BB:CC:00:00:02", "Arm band", -74),
    )))), "two")
    @Test fun twoLinked() = screen(NS.ui(mapOf(NetKeys.TWO_LABEL to "Gym partner", NetKeys.TWO_AGE to "29"), NetUi(two = NS.two), bpm = 146), "two")
    @Test fun twoLost() = screen(NS.ui(emptyMap(), NetUi(two = NS.two.copy(state = StrapState.LOST, bpm = null, theirs = NS.line(142, 12.0, -0.5, 120..150).also { it.fill(0, 560, 600) }, why = "HR Strap 12 went out of range or stopped sharing; trying again.")), bpm = 146), "two")

    @Test fun lightsOn() = screen(NS.allOn, "lights")
    @Test fun lightsEmpty() = screen(NS.ui(mapOf(NetKeys.LIGHTS_MODE to LightMode.NIGHT.name), NetUi(lights = LightsUi(found = 0))), "lights")

    @Test fun repeaterOn() = screen(NS.allOn, "repeater")
    @Test fun repeaterNoPeripheral() = screen(NS.ui(mapOf(NetKeys.REP to "1"), NetUi(rep = RepUi(on = true, why = "This phone cannot act as a Bluetooth sensor (no peripheral mode), so the repeater cannot run here."))), "repeater")

    @Test fun wakePaired() = screen(NS.ui(mapOf(NetKeys.WAKE_REC to "1"), NetUi(wake = BandWakeUi(paired = "Air", appearedAt = Sample.now.toEpochMilli() - 3 * 3600_000L, goneAt = Sample.now.toEpochMilli() - 3600_000L))), "wake")
    @Test fun wakeNotPaired() = screen(NS.allOff, "wake")

    @Test fun hooksOn() = screen(NS.ui(mapOf(NetKeys.HOOKS to "1", NetKeys.HOOK_ABOVE to "145"), NetUi(hooks = HookUi(sent = 14, last = "ZONE_CHANGED", lastAt = Sample.now.toEpochMilli() - 90_000))), "hooks")
}

/** 200 % text: the duel and the lights screen. */
class ClearOutNetBigTextShotsTest {
    @get:Rule val paparazzi: Paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun twoLinked() = paparazzi.clearShot("light", false, NS.ui(mapOf(NetKeys.TWO_LABEL to "Gym partner", NetKeys.TWO_AGE to "29"), NetUi(two = NS.two), bpm = 146), 0, listOf("settings-outside", "out:net/two"))
    @Test fun lightsOn() = paparazzi.clearShot("dark", true, NS.allOn, 0, listOf("settings-outside", "out:net/lights"))
}
