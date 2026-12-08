package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi

/*
 * 4.0 CLEAR render helpers: every screen is drawn light and dark (two images per test), animations off (LocalStill),
 * made-up beats, made-up data (ClearSample.kt). A phone-high frame for tabs, a tall one for details (all of a screen).
 */

/** A Pixel 5 (1080 x 2340); [tall] = 1080 x 4600 so a whole detail screen fits; [fontScale] for the large-text renders. */
internal fun clearDevice(tall: Boolean = false, fontScale: Float = 1f): DeviceConfig =
    DeviceConfig.PIXEL_5.copy(screenHeight = if (tall) 4_600 else 2_340, fontScale = fontScale)

/** The rule every CLEAR render test uses: full device resolution (1080 wide). */
internal fun clearPaparazzi(tall: Boolean = false, fontScale: Float = 1f) =
    Paparazzi(deviceConfig = clearDevice(tall, fontScale), useDeviceResolution = true)

internal fun Paparazzi.clearShot(
    name: String, dark: Boolean, st: UiState = CS.ui, tab: Int = 0, stack: List<String> = emptyList(),
    sheet: String? = null, info: InfoText? = null,
) = snapshot(name) {
    AirTheme(dark) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
            ClearApp(st, noop40, tab, stack, sheet, info)
        }
    }
}

/** The made-up sample's "now" (19:30 on 6 Dec 2026): renders never depend on the day they run. */
internal val sampleClock: java.time.Clock = java.time.Clock.fixed(Sample.now, java.time.ZoneId.systemDefault())

/** The same screen light then dark. */
internal fun Paparazzi.both(st: UiState = CS.ui, tab: Int = 0, stack: List<String> = emptyList(), sheet: String? = null, info: InfoText? = null) {
    clearShot("light", false, st, tab, stack, sheet, info)
    clearShot("dark", true, st, tab, stack, sheet, info)
}

/** Made-up Setup states (DESIGN.md 6) at Android 15 unless said. */
internal object SetupSamples {
    private const val PKG = "app.small.airlive"
    val hc = setOf("hc")
    /** First start: nothing granted. */
    val fresh = PermSnapshot(sdk = 35, hcWanted = hc)
    /** After the dialogs and the Health Connect sheet: the three guide steps left. */
    val afterDialogs = PermSnapshot(sdk = 35, granted = PermLogic.dialogPerms(fresh).toSet(), hcWanted = hc, hcGranted = hc)

    fun overview(): UiState = CS.ui.copy(setup = SetupUi(snap = fresh))

    fun guide(kind: GuideKind, at: SetupStep, passed: Set<SetupStep>, snap: PermSnapshot = afterDialogs, perm: Perm? = null, back: Boolean? = null): UiState =
        CS.ui.copy(setup = SetupUi(
            snap = snap, run = SetupRun(at = at, passed = passed), guide = Guides.guide(kind, snap, PKG, perm), back = back,
        ))

    /** A card's Turn on opened a guide (no flow, no progress line). */
    fun turnOn(kind: GuideKind, snap: PermSnapshot, perm: Perm?): UiState =
        CS.ui.copy(setup = SetupUi(snap = snap, guide = Guides.guide(kind, snap, PKG, perm), seen = true))

    val location get() = guide(GuideKind.LOCATION_ALWAYS, SetupStep.LOCATION_ALWAYS, setOf(SetupStep.DIALOGS, SetupStep.HEALTH))
    val battery get() = guide(GuideKind.BATTERY, SetupStep.BATTERY, setOf(SetupStep.DIALOGS, SetupStep.HEALTH, SetupStep.LOCATION_ALWAYS))
    val usage get() = guide(GuideKind.USAGE, SetupStep.USAGE, setOf(SetupStep.DIALOGS, SetupStep.HEALTH, SetupStep.LOCATION_ALWAYS, SetupStep.BATTERY))

    /** Done with two left off (usage access, location all the time). */
    fun done(): UiState {
        val snap = afterDialogs.copy(battery = true)
        return CS.ui.copy(setup = SetupUi(snap = snap, run = SetupRun(at = SetupStep.DONE, passed = setOf(SetupStep.DIALOGS, SetupStep.HEALTH, SetupStep.LOCATION_ALWAYS, SetupStep.BATTERY, SetupStep.USAGE))))
    }
}
