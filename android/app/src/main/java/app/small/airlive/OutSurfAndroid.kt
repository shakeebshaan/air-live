package app.small.airlive

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.StatusBarManager
import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.service.dreams.DreamService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.service.wallpaper.WallpaperService
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Rational
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.core.net.toUri
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/* Air Live 4.3, fork SURFACES: the Android components (manifest entries written by the hub) and their glue. */

// ---------------------------------------------------------------- H2 home-screen widgets

/** Where a widget's words and pictures go: the launcher's RemoteViews on the phone, plain views in the render tests. */
interface WidgetSink {
    fun text(id: Int, t: CharSequence)
    fun image(id: Int, bm: Bitmap, desc: String?)
    fun shown(id: Int, on: Boolean)
    fun desc(id: Int, d: String)
}

class RemoteSink(val rv: RemoteViews) : WidgetSink {
    override fun text(id: Int, t: CharSequence) = rv.setTextViewText(id, t)
    override fun image(id: Int, bm: Bitmap, desc: String?) { rv.setImageViewBitmap(id, bm); rv.setContentDescription(id, desc) }
    override fun shown(id: Int, on: Boolean) = rv.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
    override fun desc(id: Int, d: String) = rv.setContentDescription(id, d)
}

class ViewSink(val root: View) : WidgetSink {
    override fun text(id: Int, t: CharSequence) { root.findViewById<TextView>(id)?.text = t }
    override fun image(id: Int, bm: Bitmap, desc: String?) { root.findViewById<ImageView>(id)?.apply { setImageBitmap(bm); contentDescription = desc } }
    override fun shown(id: Int, on: Boolean) { root.findViewById<View>(id)?.visibility = if (on) View.VISIBLE else View.GONE }
    override fun desc(id: Int, d: String) { root.findViewById<View>(id)?.contentDescription = d }
}

/** The widgets' contents (the same code fills the launcher's views and the render tests' views). */
object WidgetFill {
    fun heart(sink: WidgetSink, s: LiveSnap, now: Long, dark: Boolean, gaugePx: Int) {
        val h = SurfText.heart(s, now)
        sink.text(R.id.w_bpm, h.big)
        sink.shown(R.id.w_unit, h.big != "–")
        sink.text(R.id.w_line, h.line)
        sink.image(R.id.w_gauge, OutDraw.gauge(gaugePx, h.zone, dark), null)
        sink.desc(R.id.w_root, h.desc)
    }

    fun today(sink: WidgetSink, s: LiveSnap, now: Long, dark: Boolean, ringPx: Int) {
        val t = SurfText.today(s, now)
        val cols = OutDraw.ringColors(OutDraw.air(dark))
        val ids = listOf(R.id.w_l0, R.id.w_l1, R.id.w_l2, R.id.w_l3)
        t.lines.forEachIndexed { i, line ->
            val sb = SpannableStringBuilder()
            if (i < 3) {
                // a coloured dot keys the line to its ring; the words name it too (never colour alone)
                sb.append("● ")
                sb.setSpan(ForegroundColorSpan(cols[i]), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            sb.append(line)
            sink.text(ids[i], sb)
        }
        sink.text(R.id.w_age, t.age ?: "")
        sink.shown(R.id.w_age, t.age != null)
        sink.image(R.id.w_rings, OutDraw.rings(ringPx, SurfText.rings(s, now), dark), null)
        sink.desc(R.id.w_root, t.desc)
    }
}

/** H2: live heart rate, zone and resting; a tap opens Heart now. */
class HeartWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Out.ensure(context)
        Surfaces.widgetsChanged()
        val now = System.currentTimeMillis()
        SurfAndroid.pushHeart(context, Surfaces.current(now) ?: LiveSnap(now), now)
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) =
        onUpdate(context, appWidgetManager, intArrayOf(appWidgetId))

    override fun onDeleted(context: Context, appWidgetIds: IntArray) { Out.ensure(context); Surfaces.widgetsChanged() }
}

/** H2: the rings (steps, zone 2+ minutes, sleep), last night and readiness; a tap opens Today. With the app closed and
 *  Health Connect's background read granted, today's band steps are read again at each update (every 30 minutes). */
class TodayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Out.ensure(context)
        Surfaces.widgetsChanged()
        val now = System.currentTimeMillis()
        val snap = Surfaces.current(now) ?: LiveSnap(now)
        SurfAndroid.pushToday(context, snap, now)
        // round 6 C-130: the background read skips only while the app is on screen (its own tick pushes the steps); an engine
        // alive in the background (the floating heart's hold) no longer freezes the widget's steps
        if (Engine.peek()?.isVisible() == true || Demo.active) return // 4.14 W5: no background step read in demo mode
        val src = context.getSharedPreferences("airlive", Context.MODE_PRIVATE).getString("bandSource", null) ?: return
        val done = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val zone = ZoneId.systemDefault()
                // 6.0 C-70: from the start of the day you live (DayClock), as the pages count, not calendar midnight
                val from = DayClock.startMs(DayClock.dayOfMs(now, zone), zone)
                val steps = HealthReader(context).bandStepsInBackground(src, from, now)
                if (steps != null) {
                    val sn = snap.withBandSteps(steps, now, zone) // round 5 C-106: never under the app's merged total
                    Surfaces.store(context, sn)
                    SurfAndroid.pushToday(context, sn, now)
                }
            } catch (_: Exception) {
            } finally { done.finish() }
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) =
        onUpdate(context, appWidgetManager, intArrayOf(appWidgetId))

    override fun onDeleted(context: Context, appWidgetIds: IntArray) { Out.ensure(context); Surfaces.widgetsChanged() }
}

// ---------------------------------------------------------------- H3 live wallpaper

/**
 * H3: the wallpaper that pulses with the heart ("pulse") or shows the day clock ("clock"). It reads the surfaces'
 * snapshot, so it pulses while Air Live has the band linked and ticking (on screen, recording, or another live piece);
 * otherwise a still ring with the reason. Frames only while visible: 30 a second during each beat's swell (C-19: none
 * between beats; one a second with battery saver or Remove animations), one every 2 s when
 * still, one a minute for the clock. (Inside a WallpaperService, `Engine` is WallpaperService.Engine.)
 */
class AirWallpaper : WallpaperService() {
    override fun onCreateEngine(): WallpaperService.Engine {
        Out.ensure(this)
        return Painter()
    }

    inner class Painter : WallpaperService.Engine() {
        private val handler = Handler(Looper.getMainLooper())
        private var visible = false
        private var w = 0f
        private var h = 0f
        private val num by lazy { OutDraw.inter(this@AirWallpaper, true) }
        private val body by lazy { OutDraw.inter(this@AirWallpaper) }
        private val frame = Runnable { draw() }
        // C-19: one set of Paints; battery saver and Remove animations read again at most once a second
        private val paints = OutDraw.PulsePaints()
        private var stillAt = 0L
        private var stillNow = false
        private fun still(now: Long): Boolean {
            if (now - stillAt >= 1_000L) {
                stillAt = now
                stillNow = try { (getSystemService(POWER_SERVICE) as android.os.PowerManager).isPowerSaveMode } catch (_: Exception) { false } ||
                    try { android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f } catch (_: Exception) { false }
            }
            return stillNow
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            if (visible) draw() else handler.removeCallbacks(frame)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder?, format: Int, width: Int, height: Int) {
            w = width.toFloat(); h = height.toFloat()
            draw()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder?) {
            visible = false
            handler.removeCallbacks(frame)
        }

        override fun onDestroy() {
            handler.removeCallbacks(frame)
            super.onDestroy()
        }

        private fun draw() {
            handler.removeCallbacks(frame)
            if (!visible || w <= 0f) return
            val now = System.currentTimeMillis()
            val snap = if (Demo.active) DemoSurf.now(now) else Surfaces.snap ?: LiveSnap(now) // 5.2 W5: the sample in demo mode, never the stored real one
            val clock = Out.pref("h3.style") == "clock"
            val dark = OutDraw.dark(this@AirWallpaper)
            val bpm = snap.bpmNow(now)
            val still = still(now)
            val since = bpm?.let { PulseShape.sinceBeat(now, it) } ?: 0L
            // C-19: the hardware canvas (API 26+, this app's minimum), the software one only if it is refused
            val c = try { surfaceHolder.lockHardwareCanvas() } catch (_: Exception) { null } ?: try { surfaceHolder.lockCanvas() } catch (_: Exception) { null }
            if (c != null) {
                try {
                    if (clock) OutDraw.dayClock(c, w, h, snap, now, ZoneId.systemDefault(), dark, num, body)
                    else OutDraw.pulse(c, w, h, if (still) PulseShape.IDLE else PulseShape.level(since, bpm), SurfText.heart(snap, now), dark, num, body, paints)
                } finally {
                    try { surfaceHolder.unlockCanvasAndPost(c) } catch (_: Exception) {}
                }
            }
            val next = if (clock) 60_000L - now % 60_000L + 50 else PulseShape.nextFrameMs(since, bpm, still)
            handler.postDelayed(frame, next)
        }
    }
}

// ---------------------------------------------------------------- H5 bedside screen saver

/**
 * H5: Android's screen saver while the phone charges: a dim deep-red clock on black, the live heart rate and the night
 * so far from the beats it saw. While it shows it holds the band link (the record service's notification names it).
 */
class BedsideDream : DreamService() {
    private var view: BedsideView? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false
        Out.ensure(this)
        val e = Engine.get(this)
        val v = BedsideView(this, System.currentTimeMillis(), { System.currentTimeMillis() }, { Demo.active }) {
            val s = e.ui
            // 5.2 W5: demo mode's sample beats (said so on the screen), never the real band's
            if (Demo.active) System.currentTimeMillis().let { t -> DemoSurf.now(t).let { d -> d.bpmNow(t) to d.linked } }
            else (if (s.connected && s.bpm != null && s.hrStaleS < 5) s.bpm else null) to s.connected
        }
        view = v
        setContentView(v)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        Out.cmd(OutCmd.Surf(SurfCmd.Dreaming(true)))
        Engine.get(this).linkNow()
        view?.start()
    }

    override fun onDreamingStopped() {
        view?.stop()
        Out.cmd(OutCmd.Surf(SurfCmd.Dreaming(false)))
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        view?.stop()
        if (Out.state.surf.dreaming) Out.cmd(OutCmd.Surf(SurfCmd.Dreaming(false)))
        super.onDetachedFromWindow()
    }
}

/** The screen saver's one view: redrawn once a second; [sample] = the fresh bpm (or null) and whether the band is linked;
 *  [made] = demo mode's made-up beats (5.2 W5: the screen says "Sample"). */
@SuppressLint("ViewConstructor")
class BedsideView(ctx: Context, private val since: Long, private val clockNow: () -> Long, private val made: () -> Boolean = { false }, private val sample: () -> Pair<Int?, Boolean>) : View(ctx) {
    private val night = NightSoFar(since)
    private val num = OutDraw.inter(ctx, true)
    private val body = OutDraw.inter(ctx)
    private var running = false
    private val tick = object : Runnable {
        override fun run() {
            val (bpm, _) = sample()
            if (bpm != null) night.add(clockNow(), bpm)
            invalidate()
            if (running) postDelayed(this, 1_000)
        }
    }

    fun start() { if (!running) { running = true; post(tick) } }
    fun stop() { running = false; removeCallbacks(tick) }

    override fun onDraw(canvas: Canvas) {
        val now = clockNow()
        val (bpm, linked) = sample()
        val (heart, line) = SurfText.bedside(bpm, linked, since, now, night.low(), sample = made())
        OutDraw.bedside(canvas, width.toFloat(), height.toFloat(), SurfText.clock(now), heart, line, BurnShift.at(now / 60_000), num, body)
    }

    /** Render tests feed made-up beats this way. */
    internal fun feed(t: Long, bpm: Int) = night.add(t, bpm)
}

// ---------------------------------------------------------------- H6 floating heart rate

/**
 * H6: the floating heart rate: this screen goes picture-in-picture at once (a small window over other apps that can be
 * dragged anywhere; no "display over other apps" permission). While it is open it holds the band link.
 */
class FloatActivity : ComponentActivity() {
    private val pip = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Out.ensure(this)
        val e = Engine.get(this)
        one = this
        Out.cmd(OutCmd.Surf(SurfCmd.Floating(true)))
        e.linkNow()
        if (AppLock.secure(Out.state, System.currentTimeMillis())) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) // 4.14 Z2
        setContent {
            val dark = isSystemInDarkTheme()
            // 5.0: the app's stored look here too (REDLINE is dark only)
            val look = e.ui.settings.look
            // round 6 C-110: the app's own sunlight state, or this render would switch REDLINE's Sunlight colours off app-wide
            AirTheme(dark || look == AirLook.REDLINE, sun = Sunlight.on(e.ui.out), look = look) {
                // 5.2 W5: demo mode's sample (said so), never the real band's
                val demo = Demo.active
                CompositionLocalProvider(LocalDark provides (dark || look == AirLook.REDLINE)) { FloatGauge(if (demo) DemoSurf.ui() else e.ui, pip.value, sample = demo) { finish() } }
            }
        }
        if (SurfAndroid.pipUsable(this)) {
            try { setPictureInPictureParams(params()) } catch (_: Exception) {}
            window.decorView.post { enter() }
        }
    }

    private fun params(): PictureInPictureParams = PictureInPictureParams.Builder().setAspectRatio(Rational(1, 1)).apply {
        if (Build.VERSION.SDK_INT >= 31) { setAutoEnterEnabled(true); setSeamlessResizeEnabled(true) }
    }.build()

    private fun enter() {
        try { enterPictureInPictureMode(params()) } catch (_: Exception) {}
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && SurfAndroid.pipUsable(this)) enter()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip.value = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        // the window's own close (X) stops this screen: the float ends
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        if (one === this) one = null
        Out.cmd(OutCmd.Surf(SurfCmd.Floating(false)))
        super.onDestroy()
    }

    companion object {
        @SuppressLint("StaticFieldLeak") // cleared in onDestroy
        @Volatile internal var one: FloatActivity? = null
    }
}

// ---------------------------------------------------------------- H6 over other apps (5.2 B9)

/**
 * 5.2 B9 H6: the floating heart rate as a window over other apps: Android's "Display over other apps" is asked on its own
 * button (picture-in-picture above stays the choice that needs no permission, one window at a time). A small card drawn by
 * [FloatOverlayCard] (the same gauge as the picture-in-picture one): drag it anywhere (where it is dropped is kept), tap it
 * for Heart now, × closes it. While it shows it holds the band link, so the record service keeps the link and this process
 * alive (its notification names "Floating heart rate"); it closes with the service's Stop.
 */
@SuppressLint("StaticFieldLeak") // the overlay window's own view (application context), removed and cleared in hide()
object FloatOverlay {
    /** The × closes the window after its own tap has been handled (never removed in the middle of it). */
    private val later = Handler(Looper.getMainLooper())
    @Volatile var shown: Boolean = false
        private set

    /** Round 5 C-124: "1" while the user wants the floating heart; kept, so a process Android ended overnight shows it again. */
    const val WANT = "surf.overlayWant"

    /**
     * After a process start: the floating heart the user left on comes back (any close by them, Stop or Android's switch clears it).
     * Round 6 C-130: only where the user can see it (FloatRestore.now: screen on and unlocked); a start in the night (a widget's
     * update, an alarm, an activity change, boot) only keeps it wanted, and the next unlock ([watchUnlock]) brings it back
     * with the band link, never the link alone behind the lock screen.
     */
    fun restore(ctx: Context) {
        if (FloatRestore.now(Out.pref(WANT) == "1", shown, allowed(ctx), SurfAndroid.screenOn(ctx), locked(ctx))) show(ctx)
    }

    /** Round 6 C-130 / C-148: the keyguard is up (the overlay would sit behind it). */
    fun locked(ctx: Context): Boolean = try { (ctx.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked } catch (_: Exception) { false }

    /** Round 6 C-148: the floating heart is really on screen (added, the screen on, the phone unlocked). */
    fun visibleNow(ctx: Context): Boolean = shown && SurfAndroid.screenOn(ctx) && !locked(ctx)

    private val unlock = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { try { restore(c.applicationContext ?: c) } catch (_: Exception) {} }
    }
    @Volatile private var watching = false

    /** Round 6 C-130: the unlock (and a screen on with no lock screen) restores a wanted floating heart; once per process. */
    fun watchUnlock(ctx: Context) {
        if (watching) return
        watching = true
        val f = android.content.IntentFilter().apply { addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_SCREEN_ON) }
        try { androidx.core.content.ContextCompat.registerReceiver(ctx.applicationContext ?: ctx, unlock, f, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED) } catch (_: Exception) { watching = false }
    }
    private var root: View? = null
    private var owner: OverlayOwner? = null
    private var lp: WindowManager.LayoutParams? = null

    fun allowed(ctx: Context): Boolean = try { android.provider.Settings.canDrawOverlays(ctx) } catch (_: Exception) { false }

    /** Android's page with Air Live's "Display over other apps" switch. */
    fun askIntent(ctx: Context): Intent =
        Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${ctx.packageName}".toUri())

    fun show(ctx: Context): Boolean {
        if (shown) return true
        if (!allowed(ctx)) return false
        val app = ctx.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return false
        val dm = app.resources.displayMetrics
        val size = (FloatPlace.SIZE_DP * dm.density).toInt()
        val (x, y) = FloatPlace.parse(Out.pref(FloatPlace.KEY))?.let { (px, py) -> FloatPlace.clamp(px, py, dm.widthPixels, dm.heightPixels, size) }
            ?: FloatPlace.start(dm.widthPixels, dm.heightPixels, size, (FloatPlace.MARGIN_DP * dm.density).toInt())
        val p = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            this.x = x; this.y = y
            if (AppLock.secure(Out.state, System.currentTimeMillis())) flags = flags or WindowManager.LayoutParams.FLAG_SECURE // 4.14 Z2
        }
        val e = Engine.get(app)
        val o = OverlayOwner()
        val compose = androidx.compose.ui.platform.ComposeView(app).apply {
            setContent {
                val look = e.ui.settings.look
                val dark = isSystemInDarkTheme() || look == AirLook.REDLINE
                AirTheme(dark, sun = Sunlight.on(e.ui.out), look = look) { // round 6 C-110
                    CompositionLocalProvider(LocalDark provides dark) {
                        // demo mode: the sample (said so), never the real band's
                        val demo = Demo.active
                        FloatOverlayCard(if (demo) DemoSurf.ui() else e.ui, sample = demo, onOpen = { openHeart(app) }, onClose = { later.post { hide(app) } })
                    }
                }
            }
        }
        val frame = DragFrame(app, { dx, dy -> move(app, dx, dy) }) { save() }.apply { addView(compose) }
        for (v in listOf<View>(frame, compose)) {
            v.setViewTreeLifecycleOwner(o)
            v.setViewTreeSavedStateRegistryOwner(o)
        }
        o.start()
        try { wm.addView(frame, p) } catch (_: Exception) { o.stop(); return false }
        root = frame; owner = o; lp = p; shown = true
        Out.cmd(OutCmd.Surf(SurfCmd.Overlay(true)))
        Out.cmd(OutCmd.Pref(WANT, "1"))
        e.linkNow()
        return true
    }

    fun hide(ctx: Context) {
        Out.cmd(OutCmd.Pref(WANT, "0"))
        val r = root ?: run { if (shown) { shown = false; Out.cmd(OutCmd.Surf(SurfCmd.Overlay(false))) }; return }
        try { ctx.applicationContext.getSystemService(WindowManager::class.java)?.removeViewImmediate(r) } catch (_: Exception) {}
        owner?.stop()
        root = null; owner = null; lp = null; shown = false
        Out.cmd(OutCmd.Surf(SurfCmd.Overlay(false)))
    }

    private fun move(ctx: Context, dx: Int, dy: Int) {
        val r = root ?: return
        val p = lp ?: return
        val dm = ctx.resources.displayMetrics
        val (x, y) = FloatPlace.clamp(p.x + dx, p.y + dy, dm.widthPixels, dm.heightPixels, p.width)
        p.x = x; p.y = y
        try { ctx.getSystemService(WindowManager::class.java)?.updateViewLayout(r, p) } catch (_: Exception) {}
    }

    private fun save() { lp?.let { Out.cmd(OutCmd.Pref(FloatPlace.KEY, FloatPlace.text(it.x, it.y))) } }

    private fun openHeart(ctx: Context) {
        val i = OutGate.mark(ctx, Intent(ctx, MainActivity::class.java).setAction(OutActions.SCREEN).setData(SurfOpen.screenUri(1, "live").toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        try { ctx.startActivity(i) } catch (_: Exception) {}
    }
}

/** The overlay's frame: a move past the touch slop drags the window (by the finger's screen position, so it never jitters);
 *  a tap goes on to the card (open, ×). */
@SuppressLint("ViewConstructor")
private class DragFrame(ctx: Context, private val onMove: (Int, Int) -> Unit, private val onDrop: () -> Unit) : android.widget.FrameLayout(ctx) {
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false }
            android.view.MotionEvent.ACTION_MOVE -> if (!dragging && kotlin.math.hypot(e.rawX - downX, e.rawY - downY) > slop) {
                dragging = true; lastX = e.rawX; lastY = e.rawY
            }
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility") // a drag only; taps and TalkBack go to the card's own buttons
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_MOVE -> if (dragging) {
                onMove((e.rawX - lastX).toInt(), (e.rawY - lastY).toInt())
                lastX += (e.rawX - lastX).toInt(); lastY += (e.rawY - lastY).toInt()
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { if (dragging) onDrop(); dragging = false }
        }
        return true
    }
}

/** A lifecycle for a Compose view in a window that no activity owns (the overlay): started when added, destroyed when removed. */
private class OverlayOwner : androidx.lifecycle.LifecycleOwner, androidx.savedstate.SavedStateRegistryOwner {
    private val reg = androidx.lifecycle.LifecycleRegistry(this)
    private val saved = androidx.savedstate.SavedStateRegistryController.create(this)
    override val lifecycle: androidx.lifecycle.Lifecycle get() = reg
    override val savedStateRegistry: androidx.savedstate.SavedStateRegistry get() = saved.savedStateRegistry

    fun start() {
        saved.performRestore(null)
        reg.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
    }

    fun stop() { reg.currentState = androidx.lifecycle.Lifecycle.State.DESTROYED }
}

// ---------------------------------------------------------------- H8 quick settings tile

/** H8: "Air Live" in the pull-down panel: the live bpm, a recording's clock or "Not linked"; a tap links the band, or
 *  (linked) starts or stops a recording in the app. */
class HeartTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        Out.ensure(this)
        update()
    }

    override fun onClick() {
        super.onClick()
        Out.ensure(this)
        // 5.2 B9 W5: the tile shows the sample in demo mode, so a tap opens the app (where it is) and never links the real band
        if (Demo.active) { if (isLocked) unlockAndRun { open(OutActions.SCREEN) } else open(OutActions.SCREEN); return }
        val e = Engine.peek()
        if (e == null || !e.ui.connected) {
            val en = Engine.get(this)
            en.linkNow(user = true)
            if (en.ui.device == null && !en.ui.scanning) open(OutActions.CONNECT) // Bluetooth off or not allowed: the app says why
            else update("Linking…")
            return
        }
        if (isLocked) unlockAndRun { open(OutActions.RECORD) } else open(OutActions.RECORD)
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun open(action: String) {
        val i = OutGate.mark(this, Intent(this, MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        try {
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            else @Suppress("DEPRECATION") startActivityAndCollapse(i)
        } catch (_: Exception) {}
    }

    private fun update(sub: String? = null) {
        val t = qsTile ?: return
        val now = System.currentTimeMillis()
        val snap = Surfaces.current(now) ?: LiveSnap(now)
        val words = sub ?: SurfText.tile(snap, now)
        t.label = "Air Live"
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = words
        t.state = if (snap.linked) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.contentDescription = "Air Live, $words"
        t.updateTile()
    }
}

// ---------------------------------------------------------------- glue

object SurfAndroid {
    private val main = Handler(Looper.getMainLooper())

    private fun comp(ctx: Context, c: Class<*>) = ComponentName(ctx, c)

    private fun open(ctx: Context, tab: Int, id: String?, code: Int): PendingIntent = PendingIntent.getActivity(
        ctx, code,
        Intent(ctx, MainActivity::class.java).setAction(OutActions.SCREEN).setData(Uri.parse(SurfOpen.screenUri(tab, id)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun px(ctx: Context, dp: Int) = (dp * ctx.resources.displayMetrics.density).toInt().coerceIn(32, 600)

    fun pushHeart(ctx: Context, s: LiveSnap, now: Long) { try {
        val m = AppWidgetManager.getInstance(ctx)
        val ids = m.getAppWidgetIds(comp(ctx, HeartWidget::class.java))
        if (ids.isNotEmpty()) {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_heart)
            WidgetFill.heart(RemoteSink(rv), s, now, OutDraw.dark(ctx), px(ctx, 48))
            rv.setOnClickPendingIntent(R.id.w_root, open(ctx, 1, "live", 41))
            m.updateAppWidget(ids, rv)
        }
    } catch (_: Exception) {} }

    fun pushToday(ctx: Context, s: LiveSnap, now: Long) { try {
        val m = AppWidgetManager.getInstance(ctx)
        val ids = m.getAppWidgetIds(comp(ctx, TodayWidget::class.java))
        if (ids.isNotEmpty()) {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_today)
            WidgetFill.today(RemoteSink(rv), s, now, OutDraw.dark(ctx), px(ctx, 88))
            rv.setOnClickPendingIntent(R.id.w_root, open(ctx, 0, null, 42))
            m.updateAppWidget(ids, rv)
        }
    } catch (_: Exception) {} }

    /** 5.1.3: the phone's screen is on (a dream / bedside screen saver counts as on); an error counts as on. */
    fun screenOn(ctx: Context): Boolean = try { (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive } catch (_: Exception) { true }

    fun pokeTile(ctx: Context) = try { TileService.requestListeningState(ctx, comp(ctx, HeartTile::class.java)) } catch (_: Exception) {}

    fun toast(ctx: Context, text: String) = main.post { try { Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show() } catch (_: Exception) {} }

    fun closeFloat() { FloatActivity.one?.let { a -> main.post { a.finish() } } }

    fun pipUsable(ctx: Context): Boolean = pipFeature(ctx) && pipAllowed(ctx)

    private fun pipFeature(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun pipAllowed(ctx: Context): Boolean = try {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), ctx.packageName)
        mode == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) { true }

    /** What the in-app rows show: placed widgets, the wallpaper, what this phone allows. */
    fun read(ctx: Context): SurfUi = try {
        val m = AppWidgetManager.getInstance(ctx)
        val wp = try { WallpaperManager.getInstance(ctx).wallpaperInfo?.component } catch (_: Exception) { null }
        SurfUi(
            heartWidgets = m.getAppWidgetIds(comp(ctx, HeartWidget::class.java)).size,
            todayWidgets = m.getAppWidgetIds(comp(ctx, TodayWidget::class.java)).size,
            wallpaperOn = wp == comp(ctx, AirWallpaper::class.java),
            pipOk = pipFeature(ctx), pipAllowed = pipAllowed(ctx),
            pinOk = m.isRequestPinAppWidgetSupported, tileAsk = Build.VERSION.SDK_INT >= 33,
            overlayOk = FloatOverlay.allowed(ctx),
        )
    } catch (_: Exception) { SurfUi() }

    /** Ask the launcher to place a widget (it shows its own dialog); false = this launcher cannot, add it by hand. */
    fun pinWidget(ctx: Context, heart: Boolean): Boolean = try {
        AppWidgetManager.getInstance(ctx).requestPinAppWidget(comp(ctx, if (heart) HeartWidget::class.java else TodayWidget::class.java), null, null)
    } catch (_: Exception) { false }

    /** Android 13+: one tap adds the tile to the quick settings; false = drag it in from the panel's edit mode. */
    fun addTile(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return try {
            val sb = ctx.getSystemService(StatusBarManager::class.java) ?: return false
            sb.requestAddTileService(comp(ctx, HeartTile::class.java), "Air Live", Icon.createWithResource(ctx, R.drawable.ic_tile), ctx.mainExecutor) {}
            true
        } catch (_: Exception) { false }
    }

    /** The system's live wallpaper preview for Air Live's wallpaper (or the chooser where the preview is missing). */
    fun setWallpaper(ctx: Context): Boolean {
        val direct = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, comp(ctx, AirWallpaper::class.java))
        return start(ctx, direct) || start(ctx, Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
    }

    /** Settings > Display > Screen saver (some phones keep it under Display only). */
    fun dreamSettings(ctx: Context): Boolean =
        start(ctx, Intent(android.provider.Settings.ACTION_DREAM_SETTINGS)) || start(ctx, Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS))

    fun openFloat(ctx: Context): Boolean = start(ctx, Intent(ctx, FloatActivity::class.java))

    /** Air Live's app settings (Picture-in-picture is a switch there on most phones). */
    fun appSettings(ctx: Context): Boolean =
        start(ctx, Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))

    private fun start(ctx: Context, i: Intent): Boolean = try {
        if (ctx !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i); true
    } catch (_: Exception) { false }
}
