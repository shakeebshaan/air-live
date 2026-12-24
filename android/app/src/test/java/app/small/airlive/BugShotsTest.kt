package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Rule
import org.junit.Test

/*
 * 6.0.1 bug button renders (made-up sample day): the plate on the six first screens (MOVE, HEART, WORKOUTS, SLEEP,
 * WEEK and HEART > Heart alerts) at 360 dp with 1.3x text and at 411 dp with 1.0x, MOVE scrolled to its end, the tab
 * docked by choice, the report sheet (empty note and with a note), Settings with its switch, and (round 2) the tab the
 * button turns into over the AI approval sheet and a Setup step. BugProbeTest checks the same frames pixel by pixel.
 */

internal object BugFrames {
    private val d = DeviceConfig.PIXEL_5
    private fun px(dp: Int) = dp * d.density.dpiValue / 160
    /** A 360 x 780 dp phone with large text (1.3x) and a 411 x 914 dp one at 1.0x. */
    val small: DeviceConfig = d.copy(screenWidth = px(360), screenHeight = px(780), fontScale = 1.3f)
    val large: DeviceConfig = d.copy(screenWidth = px(411), screenHeight = px(914), fontScale = 1f)

    /** The six first screens: name, tab, stack. */
    val pages: List<Triple<String, Int, List<String>>> = listOf(
        Triple("move", 0, emptyList()), Triple("heart", 1, emptyList()), Triple("workouts", 2, emptyList()),
        Triple("sleep", 3, emptyList()), Triple("week", 4, emptyList()), Triple("alerts", 1, listOf("alerts")),
    )

    /** Round 2 (C-6 / P-601-7): an AI request held for their yes (its approval sheet opens by itself). */
    val aiHeld: UiState get() = RedSample.full.copy(ai = TFm.todayHeld.ai)
    /** Setup's first step ("Allow all") and a guide step (location all the time, its main button opens Settings). */
    val setup: UiState get() = RedSample.full.copy(setup = SetupSamples.overview().setup)
    val guide: UiState get() = RedSample.full.copy(setup = SetupSamples.location.setup)

    /**
     * The app as the activity shows it (REDLINE, still), with the bug host around it when [host]. [pageEnd]: the page (and
     * a sheet) opens scrolled to its end with that much more room under it; [rtl]: a right-to-left system language;
     * [st] the app's state, [sheet] a sheet open at the start ("band").
     */
    @Composable
    fun App(
        tab: Int, stack: List<String>, host: Boolean = true, open: String? = null, page: String? = null,
        onLayer: ((GraphicsLayer) -> Unit)? = null, pageEnd: Dp? = null, rtl: Boolean = false,
        st: UiState = RedSample.full, sheet: String? = null, after: @Composable () -> Unit = {},
    ) {
        AirTheme(true, look = AirLook.REDLINE) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides true, LocalHeartDays provides SampleHeart.days, LocalPageEnd provides pageEnd,
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                if (!host) { ClearApp(st, noop40, tab, stack, sheet, null); after() }
                // 6.0.2: the line's version is held at the pictures' own (BugTest checks the real one), so a new version changes no golden
                else BugHost({ BugLine.line("6.0.1", 41, page ?: BugNow.page(), sampleClock.instant().atZone(sampleClock.zone), st.connected, st.history?.newest, false) }, open, onLayer) {
                    ClearApp(st, noop40, tab, stack, sheet, null)
                    after()
                }
            }
        }
    }
}

class BugShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = BugFrames.large, useDeviceResolution = true)

    @After fun clean() { LookNow.look = AirLook.CLEAR; BugNow.reset() }

    private fun pages(cfg: DeviceConfig, size: String) {
        paparazzi.unsafeUpdateConfig(cfg)
        for ((name, tab, stack) in BugFrames.pages) {
            try { paparazzi.snapshot("$size-$name") { BugFrames.App(tab, stack) } } finally { LookNow.look = AirLook.CLEAR }
        }
    }

    @Test fun button360BigText() = pages(BugFrames.small, "360x1.3")
    @Test fun button411() = pages(BugFrames.large, "411x1.0")

    private fun sheet(cfg: DeviceConfig, name: String, note: String) {
        paparazzi.unsafeUpdateConfig(cfg)
        try { paparazzi.snapshot(name) { BugFrames.App(0, emptyList(), open = note, page = "MOVE") } } finally { LookNow.look = AirLook.CLEAR }
    }

    @Test fun sheetEmpty360BigText() = sheet(BugFrames.small, "sheet-empty-360x1.3", "")
    @Test fun sheetNote360BigText() = sheet(BugFrames.small, "sheet-note-360x1.3", "The steps bar jumps back to 0 after I open WEEK and come back to MOVE.")
    @Test fun sheetEmpty411() = sheet(BugFrames.large, "sheet-empty-411x1.0", "")
    @Test fun sheetNote411() = sheet(BugFrames.large, "sheet-note-411x1.0", "The steps bar jumps back to 0 after I open WEEK and come back to MOVE.")

    /** The picture a tap on MOVE takes: the host's recorded layer drawn over the whole screen (no tab in it). */
    @Test fun takenPicture411() {
        paparazzi.unsafeUpdateConfig(BugFrames.large)
        var layer: GraphicsLayer? = null
        try {
            paparazzi.snapshot("taken-411") {
                Box(Modifier.fillMaxSize()) {
                    BugFrames.App(0, emptyList(), onLayer = { layer = it })
                    Canvas(Modifier.fillMaxSize()) { layer?.let { drawLayer(it) } }
                }
            }
        } finally { LookNow.look = AirLook.CLEAR }
    }

    /** Their choice: dragged to the right edge and let go there, the plate docks as the thin tab. */
    @Test fun dockedTab411() {
        paparazzi.unsafeUpdateConfig(BugFrames.large)
        BugNow.setSpot(BugSpot(1f, 0.72f, 1))
        try { paparazzi.snapshot("docked-move") { BugFrames.App(0, emptyList()) } } finally { LookNow.look = AirLook.CLEAR }
    }

    /** MOVE scrolled to its end: the room under the last card clears the plate. */
    @Test fun moveEnd411() {
        paparazzi.unsafeUpdateConfig(BugFrames.large)
        try { paparazzi.snapshot("move-end") { BugFrames.App(0, emptyList(), pageEnd = 0.dp) } } finally { LookNow.look = AirLook.CLEAR }
    }

    /** Round 2 (C-6): the AI approval sheet opened by itself over MOVE, at its end: the button is the right-edge tab. */
    @Test fun aiApproveTab411() {
        paparazzi.unsafeUpdateConfig(BugFrames.large)
        try { paparazzi.snapshot("ai-approve-tab") { BugFrames.App(0, emptyList(), st = BugFrames.aiHeld, pageEnd = 0.dp) } } finally { LookNow.look = AirLook.CLEAR }
    }

    /** Round 2 (P-601-7): a Setup guide step with its pinned buttons: the button is the right-edge tab. */
    @Test fun setupStepTab411() {
        paparazzi.unsafeUpdateConfig(BugFrames.large)
        try { paparazzi.snapshot("setup-step-tab") { BugFrames.App(0, emptyList(), st = BugFrames.guide) } } finally { LookNow.look = AirLook.CLEAR }
    }

    /** Settings with the Bug button switch (on, the default), the whole page. */
    @Test fun settingsSwitch() {
        paparazzi.unsafeUpdateConfig(BugFrames.large.copy(screenHeight = 4_600))
        try { paparazzi.snapshot("settings") { BugFrames.App(0, listOf("settings")) } } finally { LookNow.look = AirLook.CLEAR }
    }
}
