package app.small.airlive

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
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
 * 4.3 fork SURFACES renders: Settings > Outside the app's surfaces section, "How they look", the floating heart (in its
 * small window and full), the real widget layouts filled by the same code as on the phone, and the bedside screen
 * saver's view. Made-up data only (ClearSample.kt).
 */
internal object SurfShots {
    val now: Long = sampleClock.millis()

    /** The sample with the band live, two widgets placed, the wallpaper on, the tile offer (Android 13+). */
    val ui: UiState = CS.ui.copy(
        connected = true, bpm = 128, hrStaleS = 1, batteryPct = 62,
        out = OutUi(surf = SurfUi(heartWidgets = 1, todayWidgets = 0, wallpaperOn = true, pipOk = true, pipAllowed = true, pinOk = true, tileAsk = true)),
    )

    /** Nothing placed, the band not linked, picture-in-picture switched off for the app, an older Android. */
    val off: UiState = CS.ui.copy(
        connected = false, bpm = null,
        out = OutUi(prefs = mapOf("h3.style" to "clock"), surf = SurfUi(pipOk = true, pipAllowed = false, pinOk = false, tileAsk = false)),
    )

    fun snap(st: UiState = ui): LiveSnap = LiveSnap.of(st, now)
}

class ClearOutSurfShotsTest {
    @get:Rule
    val paparazzi: Paparazzi = clearPaparazzi(tall = true)

    private fun frame(name: String, st: UiState, body: @Composable BoxScope.() -> Unit) {
        for (dark in listOf(false, true)) paparazzi.snapshot("$name-" + if (dark) "dark" else "light") {
            AirTheme(dark) {
                CompositionLocalProvider(
                    LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalActs provides noop40, LocalState provides st,
                ) { Box(Modifier.fillMaxSize().background(air.bg)) { body() } }
            }
        }
    }

    @Test fun section() = frame("live", SurfShots.ui) { DetailScreen("Outside the app", null) { SurfSection(SurfShots.ui) } }

    @Test fun sectionOff() = frame("off", SurfShots.off) { DetailScreen("Outside the app", null) { SurfSection(SurfShots.off) } }

    @Test fun look() = paparazzi.both(SurfShots.ui, stack = listOf("out:surf/look"))

    @Test fun lookNoBand() = paparazzi.clearShot("off-light", false, SurfShots.off, stack = listOf("out:surf/look"))

    @Test fun float() {
        frame("pip", SurfShots.ui) { Box(Modifier.size(220.dp)) { FloatGauge(SurfShots.ui, pip = true) {} } }
        frame("pip-off", SurfShots.off) { Box(Modifier.size(220.dp)) { FloatGauge(SurfShots.off, pip = true) {} } }
        frame("full", SurfShots.ui) { FloatGauge(SurfShots.ui, pip = false) {} }
    }
}

/** The real widget layouts and the screen saver's view (Android views, a phone-sized frame each). */
class OutSurfViewShotsTest {
    @get:Rule
    val paparazzi: Paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 1400), useDeviceResolution = true)

    private fun board(views: List<Pair<View, Int>>): View {
        val ctx = paparazzi.context
        val col = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(0x5B, 0x65, 0x75)) // a plain home-screen ground
            setPadding(48, 48, 48, 48)
        }
        views.forEach { (v, hPx) ->
            col.addView(FrameLayout(ctx).apply { addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hPx)) },
                android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hPx).apply { bottomMargin = 48 })
        }
        return col
    }

    private fun widgets(dark: Boolean): View {
        val inf = LayoutInflater.from(paparazzi.context)
        val now = SurfShots.now
        val live = SurfShots.snap()
        val heart = inf.inflate(R.layout.widget_heart, null).also { WidgetFill.heart(ViewSink(it), live, now, dark, 132) }
        val stale = inf.inflate(R.layout.widget_heart, null).also { WidgetFill.heart(ViewSink(it), live, now + 15 * 60_000L, dark, 132) }
        val today = inf.inflate(R.layout.widget_today, null).also { WidgetFill.today(ViewSink(it), live, now, dark, 242) }
        val old = inf.inflate(R.layout.widget_today, null).also { WidgetFill.today(ViewSink(it), live, now + 18 * 3_600_000L, dark, 242) }
        return board(listOf(heart to 230, stale to 230, today to 360, old to 360))
    }

    @Test fun widgetsLight() = paparazzi.snapshot(widgets(false))

    @Test fun widgetsDark() {
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_5.copy(screenHeight = 1400, nightMode = NightMode.NIGHT))
        paparazzi.snapshot(widgets(true))
    }

    @Test fun bedside() {
        val now = SurfShots.now
        val since = now - (3 * 60 + 25) * 60_000L
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_5.copy(screenWidth = 2340, screenHeight = 1080, orientation = com.android.resources.ScreenOrientation.LANDSCAPE))
        val v = BedsideView(paparazzi.context, since, { now }) { 54 to true }
        for (m in 0 until 200) for (s in 0 until 12) v.feed(since + m * 60_000L + s * 5_000L, 58 - (m / 40))
        paparazzi.snapshot(v)
    }
}

/** The surfaces section at 200 % text. */
class ClearOutSurfBigTextShotsTest {
    @get:Rule
    val paparazzi: Paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun section() = paparazzi.snapshot("light") {
        AirTheme(false) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides false, LocalActs provides noop40, LocalState provides SurfShots.ui) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen("Outside the app", null) { SurfSection(SurfShots.ui) } }
            }
        }
    }
}
