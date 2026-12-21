package app.small.airlive

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 row 12 (B9, Outside the app) renders: H6 the floating heart over other apps (its card in CLEAR light and dark and
 * REDLINE, live and as demo mode's sample), the surfaces section with its two floating rows (asking, allowed, showing);
 * W5 demo mode's sample on "How they look", the widgets and the bedside screen saver. Made-up data only.
 */
internal object B9Shots {
    private fun surf(f: (SurfUi) -> SurfUi): UiState = SurfShots.ui.copy(out = SurfShots.ui.out.copy(surf = f(SurfShots.ui.out.surf)))

    /** "Display over other apps" not allowed yet: the row offers Allow. */
    val asking: UiState = surf { it.copy(overlayOk = false) }

    /** Allowed and floating now: the row offers Close. */
    val shown: UiState = surf { it.copy(overlayOk = true, overlay = true) }

    /** Demo mode on: what MainActivity shows (the sample year). */
    val demo: UiState by lazy { DemoShots.ui() }
}

class OutsideB9ShotsTest {
    @get:Rule
    val paparazzi: Paparazzi = clearPaparazzi(tall = true)

    /** A screen in REDLINE (dark only), in demo mode with the sample's heart days. */
    private fun redDemo(name: String, st: UiState, stack: List<String>) {
        try {
            paparazzi.snapshot(name) {
                AirTheme(true, look = AirLook.REDLINE) {
                    CompositionLocalProvider(
                        LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(Demo.rr(st.bpm ?: 72)),
                        LocalDark provides true, LocalHeartDays provides DemoShots.built.heart(inline = true),
                    ) { ClearApp(st, noop40, 0, stack, null, null) }
                }
            }
        } finally { LookNow.look = AirLook.CLEAR }
    }

    @Test fun sectionAsking() = paparazzi.both(B9Shots.asking, stack = listOf("settings", "settings-outside"))

    @Test fun sectionShown() = paparazzi.both(B9Shots.shown, stack = listOf("settings", "settings-outside"))

    @Test fun sectionRedline() = paparazzi.redShot("redline", B9Shots.shown, stack = listOf("settings", "settings-outside"))

    /** W5: "How they look" in demo mode: every surface with the sample, marked Sample. */
    @Test fun lookDemo() = paparazzi.demoBoth(B9Shots.demo, stack = listOf("out:surf/look"))

    @Test fun lookDemoRedline() = redDemo("redline", B9Shots.demo, listOf("out:surf/look"))
}

/** The floating heart over other apps, at its size on a phone, over a plain ground. */
class OutsideB9CardShotsTest {
    @get:Rule
    val paparazzi: Paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 1_000), useDeviceResolution = true)

    private fun cards(dark: Boolean, look: AirLook = AirLook.CLEAR): @Composable () -> Unit = {
        AirTheme(dark, look = look) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalActs provides noop40) {
                // live, the band not linked; demo mode's sample, the sample while it is made
                val rows = listOf(listOf(SurfShots.ui to false, SurfShots.off to false), listOf(B9Shots.demo to true, UiState() to true))
                Column(Modifier.fillMaxSize().background(air.bg).padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    for (r in rows) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        for ((st, sample) in r) Box(Modifier.size(FloatPlace.SIZE_DP.dp)) { FloatOverlayCard(st, sample, {}, {}) }
                    }
                }
            }
        }
    }

    @Test fun overlayCard() {
        paparazzi.snapshot("light", composable = cards(false))
        paparazzi.snapshot("dark", composable = cards(true))
        try { paparazzi.snapshot("redline", composable = cards(true, AirLook.REDLINE)) } finally { LookNow.look = AirLook.CLEAR }
    }
}

/** W5: the real widget layouts and the screen saver filled with demo mode's sample (the same code as on the phone). */
class OutsideB9ViewShotsTest {
    @get:Rule
    val paparazzi: Paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 1_000), useDeviceResolution = true)

    private fun widgets(dark: Boolean): View {
        val ctx = paparazzi.context
        val now = SurfShots.now
        val sample = DemoSurf.snap(DemoShots.built, now)
        val inf = LayoutInflater.from(ctx)
        val col = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(0x5B, 0x65, 0x75))
            setPadding(48, 48, 48, 48)
        }
        val heart = inf.inflate(R.layout.widget_heart, null).also { WidgetFill.heart(ViewSink(it), sample, now, dark, 132) }
        val today = inf.inflate(R.layout.widget_today, null).also { WidgetFill.today(ViewSink(it), sample, now, dark, 242) }
        for ((v, h) in listOf(heart to 230, today to 360)) {
            col.addView(FrameLayout(ctx).apply { addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h)) },
                android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply { bottomMargin = 48 })
        }
        return col
    }

    @Test fun widgetsDemoLight() = paparazzi.snapshot(widgets(false))

    @Test fun widgetsDemoDark() {
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_5.copy(screenHeight = 1_000, nightMode = NightMode.NIGHT))
        paparazzi.snapshot(widgets(true))
    }

    @Test fun bedsideDemo() {
        val now = SurfShots.now
        val since = now - (2 * 60 + 10) * 60_000L
        val bpm = DemoSurf.snap(DemoShots.built, now).bpmNow(now)
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_5.copy(screenWidth = 2340, screenHeight = 1080, orientation = com.android.resources.ScreenOrientation.LANDSCAPE))
        val v = BedsideView(paparazzi.context, since, { now }, { true }) { bpm to true }
        for (m in 0 until 130) for (k in 0 until 12) v.feed(since + m * 60_000L + k * 5_000L, 61 - (m / 40))
        paparazzi.snapshot(v)
    }
}
