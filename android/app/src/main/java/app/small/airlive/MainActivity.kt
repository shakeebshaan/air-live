package app.small.airlive

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.health.connect.client.PermissionController

/** 4.0: the resolved appearance (Settings > Appearance: System, Light or Dark); the CLEAR screens draw from it. */
val LocalDark = compositionLocalOf { true }

/**
 * The screen. Since 3.0 the band link, GPS, sensors and recording live in [Engine] (so Record keeps going with the
 * screen off); this activity shows the engine's state (4.0: the CLEAR screens) and runs the permission requests.
 */
class MainActivity : ComponentActivity(), Engine.Host {

    private val engine by lazy { Engine.get(this) }

    private val lite = mutableStateOf(false)

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { engine.onPerms() }
    private val askHealth = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { engine.onHealthAnswer() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        engine.host = this
        lite.value = (getSystemService(POWER_SERVICE) as PowerManager).isPowerSaveMode // battery saver: the 2.0 background
        setContent {
            // 4.0: Settings > Appearance (System follows the phone's dark theme; uiMode changes arrive without a restart)
            val dark = engine.ui.settings.appearance.dark(isSystemInDarkTheme())
            DisposableEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
                onDispose {}
            }
            AirTheme(dark) {
                CompositionLocalProvider(
                    LocalDark provides dark, LocalTiles provides engine.tiles, LocalMotion provides engine.motion, LocalStill provides still,
                ) { ClearApp(engine.ui, engine) }
            }
        }
        // 4.0: nothing is asked by itself any more: Setup's "Allow all" (first start) or a card's "Turn on" asks
        engine.openFrom(intent?.action)
    }

    /** 3.2: a nudge's notification (Start circuit, a meeting's calm, the trail) opened the app again. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        engine.openFrom(intent.action)
    }

    override fun onStart() {
        super.onStart()
        engine.host = this
        engine.onVisible()
    }

    override fun onStop() {
        super.onStop()
        engine.onHidden()
    }

    override fun onDestroy() {
        if (engine.host === this) engine.host = null
        if (!isChangingConfigurations) engine.closeIfIdle()
        super.onDestroy()
    }

    // 3.4 M7 / M9: the top refresh rate while something moves, and the frame meter (off until switched on, on DATA)
    private val meterHook by lazy { MeterHook(this, engine.hist.meter) }
    private val still by lazy { try { android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f } catch (_: Exception) { false } }
    private val rate = object : Runnable {
        override fun run() {
            Hz.lite = lite.value
            Hz.apply(this@MainActivity, still)
            Hz.rates(this@MainActivity)?.let { (now, top) -> engine.hist.meter.hz = now; engine.hist.meter.topHz = top }
            meterHook.sample()
            window.decorView.postDelayed(this, 500)
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        Hz.poke()
        return super.dispatchTouchEvent(ev)
    }

    override fun meter(on: Boolean) = meterHook.set(on)
    override fun page(name: String) = meterHook.page(name)

    override fun onResume() {
        super.onResume()
        engine.setupCtl.onResume() // back from a Settings page: Setup notices the change
        meterHook.set(engine.hist.meter.on)
        window.decorView.removeCallbacks(rate)
        window.decorView.post(rate)
    }

    override fun onPause() {
        window.decorView.removeCallbacks(rate)
        meterHook.set(false)
        engine.hist.meter.save()
        super.onPause()
    }

    // 4.0: every request passes the Setup logic first (asks counted, a request that comes back with no dialog noticed)
    override fun askPerms(perms: Array<String>) {
        engine.setupCtl.noteAsk(perms)
        askPerms.launch(perms)
    }

    override fun askHealth(perms: Set<String>) {
        engine.setupCtl.noteHealthAsk()
        askHealth.launch(perms)
    }

    override fun rationale(perm: String) = shouldShowRequestPermissionRationale(perm)
    override fun open(i: Intent) = startActivity(i)
}
