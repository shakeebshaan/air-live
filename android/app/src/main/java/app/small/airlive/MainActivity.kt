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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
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
    // 4.14 Z2: the phone's own confirm-credential screen (fingerprint, face, PIN, pattern or password)
    // C-7: the share sheet's close: the copies it took go after a short grace
    private val shareSheet = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { AppFiles.shareClosed(this) }
    private val askUnlock = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> LockGate.result(r.resultCode == RESULT_OK) }
    // 4.14 W5: the actions while demo mode is on (anything that would write real data says "Not in demo mode")
    private val demoActs by lazy { DemoActs(engine, this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine.host = this
        Out.ensure(this)
        AppFiles.moveOutOnce(this) // C-7: what older builds left in Android/data moves in or goes
        LockGate.attach(this) { i -> askUnlock.launch(i) } // 4.14 Z2: the lock gate and the secure-window flag
        readLook() // battery saver (the 2.0 background, G20: Show's motion off) and Remove animations
        // C-14: battery saver can turn on or off while the app is open (at 15 %, or from the quick settings)
        try { androidx.core.content.ContextCompat.registerReceiver(this, saverWatch, android.content.IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED) } catch (_: Exception) {}
        // 5.0: the stored look is set before the first frame (the type and shape tokens read it), with its window colour
        LookNow.look = engine.ui.settings.look
        if (LookNow.redline) window.decorView.setBackgroundColor(0xFF0B0B0C.toInt())
        // 6.0.1: the bug button's switch and spot; report pictures older than the share keep time go (C-3: one an app
        // still reads after a restart, a font or language change included, stays)
        BugNow.load(BugPrefs(this))
        BugShare.pruneAsync(this)
        setContent {
            // 4.0: Settings > Appearance (System follows the phone's dark theme; uiMode changes arrive without a restart)
            // 4.2: G15 Sky follows sunrise and sunset where the phone is (its phase read again each minute); G20 skins
            val st = engine.ui.settings
            val minute = System.currentTimeMillis() / 60_000
            val sky = if (st.appearance == Appearance.SKY) remember(minute, SkyNow.place(engine.ui)) { SkyNow.of(engine.ui, System.currentTimeMillis(), java.time.ZoneId.systemDefault()) } else null
            // 4.13 V12 sunlight mode (On, or Automatic above the set brightness) beats the dark theme and skins; V11 the words' language
            val sun = Sunlight.on(engine.ui.out)
            // 5.0: REDLINE is dark only. 6.0 P-51: the 6.0 page map is the only one: REDLINE always (a saved Clear opens as
            // REDLINE), and sunlight mode draws REDLINE in high-contrast colours, never the 5.x CLEAR pages
            val look = AirLook.REDLINE
            val dark = if (look == AirLook.REDLINE) true else st.isDark(isSystemInDarkTheme(), sky) && !sun
            DisposableEffect(dark, look) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
                window.decorView.setBackgroundColor(if (look == AirLook.REDLINE) 0xFF0B0B0C.toInt() else if (dark) 0xFF0D0F12.toInt() else 0xFFF2F4F7.toInt())
                onDispose {}
            }
            // 4.14 W5 demo mode: the made-up year in place of the real state (made off the main thread, remade every 5 minutes),
            // no map tiles, no phone motion, the sample's own heart days and beats; Z2: the cover while the app is locked
            val real = engine.ui
            val demoOn = Demo.on(real.out)
            val built = if (demoOn) DemoHold.built else null
            // 5.1.3: the demo year is remade only while Air Live is on screen (the loop went on with the screen off)
            val started = rememberStarted()
            LaunchedEffect(demoOn, started) {
                if (!demoOn) DemoHold.drop()
                else if (started) while (true) { DemoHold.ensure(real.setup.snap.sdk); kotlinx.coroutines.delay(30_000) }
            }
            val shown = Demo.pick(real, built)
            // C-10 / round 7 C-161: the screen stays on only on the live heart, Show, the recording's page while it records
            // and a test's page while the user watches it run (never a pocket, face-down or laid-down test, never a page to read)
            val keepOn = ScreenUse.keepsScreenOn(keepOnPage.value, real.lab.run, real.lab.running, real.recording)
            DisposableEffect(keepOn) {
                if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose {}
            }
            val demoDays = remember(built) { built?.heart() }
            val demoBeats = remember(shown?.bpm, demoOn) { if (demoOn) SampleBeats(Demo.rr(shown?.bpm ?: 72)) else Band.feed }
            // 5.0: a look change rebuilds the whole tree in the new look (every token is read afresh, nothing kept from the old one)
            key(look, sun) { AirTheme(dark, st.skin, sky, sun, look) {
                CompositionLocalProvider(LocalSky provides sky,
                    LocalDark provides dark, LocalTiles provides (if (demoOn) null else engine.tiles), LocalMotion provides (if (demoOn) null else engine.motion),
                    LocalStill provides still, LocalHeartDays provides (if (demoOn) demoDays else engine.heartDays), LocalBeats provides demoBeats,
                    LocalWords provides Lang.words(engine.ui.out),
                ) {
                    when {
                        real.out.lock.locked -> CompositionLocalProvider(LocalActs provides engine) { LockCover(real) }
                        shown == null -> CompositionLocalProvider(LocalActs provides engine) { DemoMaking(real) }
                        // 6.0.1: the floating bug button over every page (never on the lock cover); the line names the
                        // real band and sync, and says when the sample year is on show
                        else -> BugHost({ BugLine.of(engine.ui, BugNow.page(), System.currentTimeMillis(), java.time.ZoneId.systemDefault(), Demo.on(engine.ui.out)) }) {
                            ClearApp(shown, if (demoOn) demoActs else engine)
                        }
                    }
                }
            } }
        }
        // 4.0: nothing is asked by itself any more: Setup's "Allow all" (first start) or a card's "Turn on" asks
        // C-6: an action runs only from the app's own doors (tile, launcher shortcut, NFC tag, its notifications) or,
        // from another app, while automation commands are on and the app is not locked; otherwise the app just opens
        OutGate.publishShortcuts(applicationContext)
        // C-33 (critic round 2): only a real launch acts. A recreated activity (font size, split screen, a fold) or one
        // brought back from Recents after Android closed the app carries the same intent again: it just opens
        if (OutGate.freshLaunch(savedInstanceState != null, intent?.flags ?: 0)) {
            val run = intent?.let { OutGate.allows(this, it) } ?: true
            engine.openFrom(intent?.action, run)
            // 4.3: a launcher shortcut, the tile, an NFC tag or a 4.3 notification opened the app
            intent?.let { if (run && (it.action != null || it.data != null)) Out.open(this, it.action, it.data) }
        }
        intent?.let { if (OutGate.carries(it.action, it.data != null)) setIntent(OutGate.spent(it)) }
    }

    /** 3.2: a nudge's notification (Start circuit, a meeting's calm, the trail) opened the app again. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val run = OutGate.allows(this, intent)
        engine.openFrom(intent.action, run)
        if (run && (intent.action != null || intent.data != null)) Out.open(this, intent.action, intent.data)
        // C-33: acted on once; a later recreation finds a plain open
        setIntent(if (OutGate.carries(intent.action, intent.data != null)) OutGate.spent(intent) else intent)
    }

    override fun onStart() {
        super.onStart()
        engine.host = this
        LockGate.started(this) // 4.14 Z2: locks when away long enough, then asks the phone's lock once
        engine.onVisible()
        LookSensor.visible(this, true) // 4.13 V12: the light sensor only while on screen, only on Automatic
    }

    override fun onStop() {
        super.onStop()
        LockGate.stopped(this)
        engine.onHidden()
        LookSensor.visible(this, false)
    }

    override fun onDestroy() {
        try { unregisterReceiver(saverWatch) } catch (_: Exception) {}
        LockGate.detach(this)
        if (engine.host === this) engine.host = null
        if (!isChangingConfigurations) engine.closeIfIdle()
        super.onDestroy()
    }

    // 3.4 M7 / M9: the top refresh rate while something moves, and the frame meter (off until switched on, on DATA)
    private val meterHook by lazy { MeterHook(this, engine.hist.meter) }
    /** 5.1.2 part 2: frames drawn and time on each screen for Battery use. */
    private val pwrFrames = PwrFrames()
    // C-14 (critic round 1): read again on every resume and on each battery saver change, not once per activity
    private val stillNow = mutableStateOf(false)
    private val still: Boolean get() = stillNow.value
    private fun readLook() {
        lite.value = try { (getSystemService(POWER_SERVICE) as PowerManager).isPowerSaveMode } catch (_: Exception) { false }
        Lite.saver = lite.value
        stillNow.value = try { android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f } catch (_: Exception) { false }
    }
    private val saverWatch = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: Intent?) = readLook()
    }
    private val rate = object : Runnable {
        override fun run() {
            Hz.lite = lite.value || Lite.on // 6.0 C-92: a hot or slow phone drops the top refresh rate too
            Hz.apply(this@MainActivity, still)
            Hz.rates(this@MainActivity)?.let { (now, top) -> engine.hist.meter.hz = now; engine.hist.meter.topHz = top; Hz.now = now }
            meterHook.sample()
            LockGate.apply(this@MainActivity) // 4.14 Z2: the screenshot block back by itself when Allow screenshots ends
            window.decorView.postDelayed(this, 500)
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        Hz.poke()
        return super.dispatchTouchEvent(ev)
    }

    /** 4.4 C20: a volume key may mark a moment (only with its switch on, and only while the app is on screen). */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        Out.onKey(keyCode, true, event.repeatCount) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        Out.onKey(keyCode, false, 0) || super.onKeyUp(keyCode, event)

    override fun meter(on: Boolean) = meterHook.set(on)
    /** C-10 / round 7 C-161: the page on show, for the keep-on flag (applied in setContent with the running test). */
    private val keepOnPage = mutableStateOf<String?>(null)
    override fun page(name: String) {
        meterHook.page(name)
        pwrFrames.page(applicationContext, name)
        // C-10: the screen stays on only where ScreenUse.keepsScreenOn says; round 7 C-161: it reads the running test and
        // the recording too, so the flag is set in setContent, again whenever any of them changes
        keepOnPage.value = name
    }

    override fun onResume() {
        super.onResume()
        readLook() // C-14
        LockGate.resumed()
        LockGate.apply(this)
        engine.setupCtl.onResume() // back from a Settings page: Setup notices the change
        meterHook.set(engine.hist.meter.on)
        window.decorView.removeCallbacks(rate)
        window.decorView.post(rate)
        pwrFrames.start(window)
    }

    override fun onPause() {
        pwrFrames.stop(applicationContext, window)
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
        // round 6 C-128: below Android 14 Health Connect is an app; with it missing the sheet's intent names no package, so a
        // launch that throws says why and goes to the Install step instead of closing Air Live
        try {
            askHealth.launch(perms)
            engine.setupCtl.noteHealthAsk()
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, HcGate.FAILED, android.widget.Toast.LENGTH_LONG).show()
            engine.onHealthSheetFailed()
        }
    }

    override fun rationale(perm: String) = shouldShowRequestPermissionRationale(perm)

    /** 4.14 Z2: every screen the app opens itself (pickers, settings pages, the share sheet, the phone's lock) passes here: not "leaving". */
    @Deprecated("Deprecated in Java")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        LockGate.hop()
        @Suppress("DEPRECATION") super.startActivityForResult(intent, requestCode, options)
    }
    override fun open(i: Intent) {
        if (i.action == Intent.ACTION_CHOOSER) try { shareSheet.launch(i); return } catch (_: Exception) {}
        startActivity(i)
    }
}
