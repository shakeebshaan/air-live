package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.DonutLarge
import androidx.compose.material.icons.rounded.LocationCity
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * 4.2 "Show": the opt-in space for the decorative G ideas (Settings > Show, never on the daily cards). Each screen is
 * driven by real numbers, says which, and moves or makes a sound only after its switch is on (both off by default).
 * The fork files draw the screens: ClearShowFx.kt (G1, G5, G17, G19, G21), ClearShowViz.kt (G3, G9, G10, G11, G25,
 * G26), ClearShowHeart.kt (G6, G7, G8 and the G12 / G13 moments); this file G4's liquid rings and G15's sky (5.2).
 */

/** One Show screen: its route ("show:<id>"), idea id, title, one line, icon. */
@Immutable
data class ShowItem(val id: String, val idea: String, val title: String, val line: String, val icon: ImageVector)

val SHOW_ITEMS = listOf(
    ShowItem("monitor", "G6", "Monitor mode", "A sweeping trace and a beep on each beat", Icons.Rounded.MonitorHeart),
    ShowItem("heart", "G2", "Beating heart", "A heart that beats on your real beats, blood moving through it", Icons.Rounded.Favorite),
    ShowItem("clock", "G7", "Day clock", "Sleep, steps and heart rate round a 24-hour face", Icons.Rounded.Schedule),
    ShowItem("liquid", "G4", "Liquid rings", "Your goal rings filled with liquid that tilts and sloshes with the phone", Icons.Rounded.WaterDrop),
    ShowItem("replay", "G8", "Day replay", "Today played in 15 seconds", Icons.Rounded.Replay),
    ShowItem("living", "G1", "Living background", "Colour that moves with your heart rate and zone", Icons.Rounded.Gradient),
    ShowItem("hologram", "G3", "Body hologram", "Each part lit by its own reading", Icons.Rounded.AccessibilityNew),
    ShowItem("sparks", "G5", "Real-gravity sparks", "Sparks that fall the way you hold the phone", Icons.Rounded.AutoAwesome),
    ShowItem("sky", "G9", "Sleep as a night sky", "Each night a constellation, deep sleep the brightest stars", Icons.Rounded.Bedtime),
    ShowItem("landscape", "G10", "30 days as a landscape", "A ridge for each day's heart rate", Icons.Rounded.Landscape),
    ShowItem("skyline", "G11", "Steps skyline", "A tower for each hour's steps", Icons.Rounded.LocationCity),
    ShowItem("music", "G17", "Music from your heart", "Tempo from your heart rate, a key for each zone", Icons.Rounded.MusicNote),
    ShowItem("depth", "G19", "Depth cards", "Today's numbers stacked in 3D, turned by the phone", Icons.Rounded.Layers),
    ShowItem("camera", "G21", "Camera view", "Your live readings floating in the room", Icons.Rounded.PhotoCamera),
    ShowItem("rings", "G25", "Year as tree rings", "A ring for each year, a band for each month", Icons.Rounded.DonutLarge), // P-21: a ring, not a plain dot
    ShowItem("weather", "G26", "Body weather", "Readiness as a sky", Icons.Rounded.Cloud),
)

fun showItem(id: String): ShowItem? = SHOW_ITEMS.firstOrNull { it.id == id }

fun isShowRoute(id: String) = id == "show" || id.startsWith("show:")

// ---------------------------------------------------------------- the look flags every screen reads

/**
 * What the settings and the phone allow right now: [lite] = battery saver or the phone ran slow (G20), [rolling] (G14),
 * [feel] (G22), [hear] (G23), Show's [showMotion] / [showSound], and the app's [sounds] / [haptics].
 */
@Immutable
data class Look(
    val rolling: Boolean = false, val feel: Boolean = false, val hear: Boolean = false, val lite: Boolean = false,
    val showMotion: Boolean = false, val showSound: Boolean = false, val sounds: Boolean = false, val haptics: Boolean = true,
    val moments: Boolean = false,
) {
    companion object {
        fun of(st: AppSettings, lite: Boolean) = Look(
            st.rolling, st.feelChart, st.hearChart, lite, st.showMotion, st.showSound, st.sounds, st.haptics, st.moments,
        )
    }
}

val LocalLook = staticCompositionLocalOf { Look() }

/** G15: the sky's phase now (null = Sky not chosen, or no place yet). */
val LocalSky = staticCompositionLocalOf<SkyPhase?> { null }

/** 5.2 G15: the top bar's and the ground's tint under Sky colours (null = off, REDLINE, sunlight mode, Black saver, night). */
val LocalSkyTone = staticCompositionLocalOf<SkyTone?> { null }

/** 5.2 G15: the tone ClearApp shows: Sky chosen with Sky colours on, in CLEAR, not in sunlight mode or Black saver. */
@Composable
fun rememberSkyTone(s: UiState): SkyTone? {
    val st = s.settings
    if (LookNow.redline || st.appearance != Appearance.SKY || !st.skyTint || st.skin == Skin.BLACK || Sunlight.on(s.out)) return null
    val now = LocalClock.current.millis()
    val base = air
    val place = SkyNow.place(s)
    return remember(now / 60_000, place, base) { SkyTint.now(s, now, base) }
}

/** The moment a still Show frame is drawn at (renders pick a moment that shows the idea; seconds since open). */
val LocalShowT = staticCompositionLocalOf { 2.4f }

/**
 * 5.2 clip frames: each frame is a pinned moment ([LocalShowT]) of a moving Show screen, so the still-frame note (shown
 * only while Show holds still) is left out, as it is in the app with Motion in Show on. False in the app and in renders.
 */
internal val LocalShowClip = staticCompositionLocalOf { false }

/** What a Show screen may do: move (Motion in Show on, animations on, not lite), make sound, and its clock. */
class ShowEnv(val motion: Boolean, val sound: Boolean, private val t: () -> Float) {
    /** Seconds since the screen opened; read it in a draw block so only the drawing repeats. */
    fun time(): Float = t()
}

/**
 * The Show clock: frame time while motion is allowed (feeding the slow-phone watch, G20), else a fixed moment. Read
 * [ShowEnv.time] inside Canvas / graphicsLayer blocks only, so a frame never recomposes the screen.
 */
@Composable
fun rememberShowEnv(): ShowEnv {
    val look = LocalLook.current
    val still = LocalStill.current || LocalInspectionMode.current
    val motion = look.showMotion && !still && !look.lite
    val fixed = LocalShowT.current
    val t = remember { mutableFloatStateOf(fixed) }
    val liteAuto = LocalState.current?.settings?.liteWhenSlow ?: true
    LaunchedEffect(motion) {
        if (!motion) { t.floatValue = fixed; return@LaunchedEffect }
        val t0 = withFrameNanos { it }
        var last = t0
        while (true) withFrameNanos { n ->
            Lite.frame(n - last, Hz.now, liteAuto)
            last = n
            t.floatValue = (n - t0) / 1e9f
            // (C-23: no Hz.poke here: a Show screen asks for the top refresh rate only on live beats, Engine's tick)
        }
    }
    return remember(motion, look.showSound) { ShowEnv(motion, look.showSound, { t.floatValue }) }
}

/**
 * The stage's colours: CLEAR tokens in the current theme (PRO LOOK: every Show screen follows the CLEAR design language,
 * light and dark, flat). Read them in composition and pass them into draw blocks.
 */
object ShowInk {
    val bg: Color @Composable @ReadOnlyComposable get() = air.surface
    val bg2: Color @Composable @ReadOnlyComposable get() = air.surface2
    val text: Color @Composable @ReadOnlyComposable get() = air.text
    val text2: Color @Composable @ReadOnlyComposable get() = air.text2
    val faint: Color @Composable @ReadOnlyComposable get() = air.grid
}

/**
 * Every Show screen: the stage (a dark panel [stageH] high), then "Driven by" (the real numbers behind it, each with
 * where it comes from), the motion line, the screen's own [controls] and its [notes] (what it is not).
 */
@Composable
fun ShowFrame(
    id: String,
    info: InfoText?,
    driven: List<Triple<String, String?, String>>,
    notes: List<String> = emptyList(),
    stageH: androidx.compose.ui.unit.Dp = 420.dp,
    stageLabel: String,
    controls: @Composable ColumnScope.() -> Unit = {},
    stage: @Composable BoxScope.(ShowEnv) -> Unit,
) {
    val item = showItem(id)
    val env = rememberShowEnv()
    val look = LocalLook.current
    val a = LocalActs.current
    DetailScreen(item?.title ?: "Show", info) {
        Box(
            Modifier.fillMaxWidth().height(stageH).clip(Radius.card).background(air.surface)
                .clearAndSetSemantics { contentDescription = stageLabel },
        ) { stage(env) }
        if (!env.motion && !LocalShowClip.current) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Note(when {
                look.lite && look.showMotion -> if (Lite.hot) "The phone is warm, so Show holds still until it cools." else if (Lite.saver) "Battery saver is on, so Show holds still." else "This phone ran slow, so Show stopped moving. Switch Motion in Show off and on to try again."
                look.showMotion -> "Animations are off on this phone, so this is a still frame."
                else -> "A still frame. Motion in Show is off."
            })
            if (!look.showMotion) TextButton("Turn on motion") { a.setting(SettingCmd.ShowMotion(true)) }
        }
        if (driven.isNotEmpty()) Section("Driven by") { ValueRows(driven) }
        controls()
        for (n in notes) Note(n)
    }
}

// ---------------------------------------------------------------- the Show home (Settings > Show)

@Composable
fun ShowRoute(id: String, s: UiState) {
    when (id.removePrefix("show:")) {
        "monitor" -> ShowMonitor(s)
        "heart" -> ShowBeatingHeart(s)
        "clock" -> ShowDayClock(s)
        "liquid" -> ShowLiquidRings(s)
        "replay" -> ShowReplay(s)
        "living" -> ShowLivingBg(s)
        "hologram" -> ShowHologram(s)
        "sparks" -> ShowSparks(s)
        "sky" -> ShowNightSky(s)
        "landscape" -> ShowLandscape(s)
        "skyline" -> ShowSkyline(s)
        "music" -> ShowMusic(s)
        "depth" -> ShowDepth(s)
        "camera" -> ShowCamera(s)
        "rings" -> ShowTreeRings(s)
        "weather" -> ShowWeather(s)
        else -> ShowHome(s)
    }
}

@Composable
private fun ShowHome(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val st = s.settings
    DetailScreen("Show", null) {
        Note("Pictures and sounds made from your own numbers, for when you want to look rather than read. Nothing here is on the daily screens.")
        Section("Switches") {
            RowGroup {
                SwitchRow("Motion in Show", "Off = each screen is a still frame", st.showMotion, Icons.Rounded.Animation) { a.setting(SettingCmd.ShowMotion(it)) }
                Divider(56.dp)
                SwitchRow("Sound in Show", "Monitor beeps, music, moment sounds. Off by default.", st.showSound, Icons.Rounded.VolumeUp) { a.setting(SettingCmd.ShowSound(it)) }
                Divider(56.dp)
                SwitchRow("Zone and record moments", "A tunnel into your top zone, a calm sea back at rest and a burst of rays for a goal or a personal best, each with a short tag at the foot of the screen", st.moments, Icons.Rounded.Insights) { a.setting(SettingCmd.Moments(it)) }
            }
            Spacer(Modifier.height(8.dp))
            Note(if (Lite.on) (if (Lite.hot) "The phone is warm: Show holds still until it cools." else if (Lite.saver) "Battery saver is on: Show holds still." else "This phone ran slow, so Show stopped moving (Lite when slow, under Settings > Appearance).")
                else "Moments buzz with Buzz language on (Settings > Sound and haptics) and sound with Sound in Show on.")
        }
        Section("Screens") {
            RowGroup {
                SHOW_ITEMS.forEachIndexed { i, it ->
                    if (i > 0) Divider(56.dp)
                    ListRow(it.title, it.line, it.icon, chevron = true) { nav.open("show:${it.id}") }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- G15 rain on screen

/**
 * G15: while Sky is the appearance and the weather card's last reading (under 2 hours old) has rain falling, thin drops
 * fall over the top of the tab (behind nothing you tap, faint enough to read through). Still with animations off or lite.
 * 5.2: with Sky colours on, the drops keep falling (each at its own speed, wrapping round); without it they fade in once
 * and hold still, as before.
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.SkyRainLayer(s: UiState) {
    if (s.settings.appearance != Appearance.SKY) return
    val now = LocalClock.current.millis()
    if (!SkyNow.raining(s.trail.wx, now)) return
    // CLEAR: nothing loops. The streaks fade in once (300 ms) when the screen opens and then hold still
    val still = LocalStill.current || LocalLook.current.lite || LocalInspectionMode.current
    val k = remember { androidx.compose.animation.core.Animatable(if (still) 1f else 0f) }
    LaunchedEffect(still) { if (!still) k.animateTo(1f, androidx.compose.animation.core.tween(Motion.COUNT, easing = Motion.standard)) else k.snapTo(1f) }
    // 5.2 G15: Sky colours on = the rain moves (its clock read only in the draw block, so a frame never recomposes the tab)
    val moving = s.settings.skyTint && !still
    val pinned = LocalRainAt.current?.takeIf { s.settings.skyTint }
    val fall = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        val t0 = withFrameNanos { it }
        while (true) withFrameNanos { n -> fall.floatValue = (n - t0) / 1e9f }
    }
    val heavy = (s.trail.wx?.rain ?: 0.0) >= 2.5
    val col = if (air.dark) Color(0x40B8D4FF) else Color(0x332F5F9F)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(220.dp).clearAndSetSemantics { }) {
        val drops = SkyRain.drops(if (heavy) 70 else 36)
        val kk = k.value
        val t = pinned ?: if (moving) fall.floatValue else 0f
        for (d in drops) {
            val y = (SkyRain.at(d, t) - 0.1f) * size.height
            val x = d.x * size.width
            val len = d.len * size.height
            // fade out towards the bottom edge so the drops never sit on the headline's last line
            val fade = (1f - (y / size.height)).coerceIn(0f, 1f)
            drawLine(col.copy(alpha = col.alpha * fade * kk), androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x - len * 0.18f, y + len), strokeWidth = 1.5f * density)
        }
    }
}

/** 5.2 clip frames: the falling rain's clock pinned (seconds; only with Sky colours on, as the rain moves only then); null in the app. */
internal val LocalRainAt = staticCompositionLocalOf<Float?> { null }

/** G15: the drops' places and speeds (fixed seeds: the same rain every time, no random in a draw). */
object SkyRain {
    class Drop(val x: Float, val y0: Float, val speed: Float, val len: Float)

    private val cache = HashMap<Int, List<Drop>>()

    fun drops(n: Int): List<Drop> = cache.getOrPut(n) {
        var seed = 0x2545F491L
        fun r(): Float { seed = (seed * 6364136223846793005L + 1442695040888963407L); return ((seed ushr 33) % 10_000).toFloat() / 10_000f }
        List(n) { Drop(r(), r() * 1.2f, 0.55f + r() * 0.5f, 0.05f + r() * 0.06f) }
    }

    /** 5.2: a drop's place down the band (0..1.2) [t] seconds on: it falls [FALL] bands a second at its own speed and starts over at the top. */
    fun at(d: Drop, t: Float): Float = (d.y0 + t * d.speed * FALL) % 1.2f

    const val FALL = 1.1f
}

// ---------------------------------------------------------------- G4 liquid rings (5.2 G-d)

/** Renders: the surface's pose pinned (tilt in radians, wave height in radius units, its phase), as in a frame mid-slosh. */
@Immutable
data class SloshPose(val tilt: Float, val wave: Float, val phase: Float = 0f)

internal val LocalSloshPose = staticCompositionLocalOf<SloshPose?> { null }

/** One vessel: its goal's words, how full (null = no reading), its colour and the page a tap opens. */
private class LiquidGoal(
    val title: String, val value: String?, val of: String, val fill: Float?, val done: Boolean, val color: Color, val route: String,
    val source: String, val talk: String,
)

/** Today's active minutes by Activity's rule (F33), as REDLINE's board counts them. */
private fun activeToday(s: UiState, today: java.time.LocalDate): Double? {
    val cu = s.out.catchUp.takeIf { !s.past && it.ready && it.day == today }
    return cu?.row(CatchKind.ACTIVE)?.now ?: s.zones?.let { z ->
        s.day?.hrMin?.takeIf { it.isNotEmpty() }?.let { l -> Views.activeMinutes(IntArray(l.size) { l[it] ?: 0 }, z)?.toDouble() }
    }
}

/** G4: steps, active minutes and last night's sleep as round vessels filling towards their goals; the liquid keeps level as the phone tilts and sloshes when it moves. */
@Composable
fun ShowLiquidRings(s: UiState) {
    val nav = LocalNav.current
    val clock = LocalClock.current
    val d = s.day
    val stepsGoal = stepGoal(s)
    val actGoal = dayGoal(s).active
    val act = activeToday(s, heartToday(s))
    val need = s.sleepNeed
    // CLEAR: steps green, active the zone orange, sleep the deep-sleep indigo; REDLINE: the livery yellow, the race red, the same indigo
    val redline = LookNow.redline
    val cols = if (redline) listOf(Rl.YELLOW, Rl.RED, air.deep) else listOf(air.good, air.z[2], air.deep)
    val goals = listOf(
        stepsToday(s).let { v -> // round 6 C-146: the one steps number (band + phone), as MOVE's
            val f = LiquidRing.fill(v?.toDouble(), stepsGoal.toDouble())
            LiquidGoal("Steps", v?.let { Fmt.count(it) }, "of ${Fmt.count(stepsGoal)}", f, f == 1f, cols[0], "steps", "Your band, synced today",
                "Steps " + (v?.let { "${Fmt.count(it)} of ${Fmt.count(stepsGoal)}" } ?: "no reading"))
        },
        act.let { v ->
            val f = LiquidRing.fill(v, actGoal.toDouble())
            LiquidGoal("Active", v?.let { Fmt.count(it) + " min" }, "of ${Fmt.count(actGoal)} min", f, f == 1f, cols[1], X414b.ROUTE + "catch", "Worked out from your heart rate",
                "Active minutes " + (v?.let { "${Fmt.count(it)} of ${Fmt.count(actGoal)}" } ?: "no reading"))
        },
        d?.sleepMin.let { v ->
            val f = LiquidRing.fill(v?.toDouble(), need.toDouble())
            LiquidGoal("Sleep", v?.let { Fmt.dur(it) }, "of ${Fmt.dur(need)}", f, f == 1f, cols[2], "night", "Your band, last night",
                // round 6 P-68 / P-106 (2): "you need" only for a need the user set; else the 8 h default is named so
                "Sleep " + (v?.let { "${Fmt.dur(it)} of the ${Fmt.dur(need)} " + (if (s.sleepNeedSet) "you need" else "default") } ?: "no night synced"))
        },
    )
    val look = LocalLook.current
    val moving = look.showMotion && !look.lite && !LocalStill.current && !LocalInspectionMode.current
    val sample = LocalFxSample.current
    val pose = LocalSloshPose.current
    val grav = remember { floatArrayOf(sample?.gx ?: 0f, sample?.gy ?: 9.81f) }
    val push = remember { FloatArray(1) }
    val lowPass = remember { LowPass() }
    val known = remember { mutableStateOf(sample != null) }
    // gravity: the gravity sensor, else the accelerometer's slow part; a shake: the phone's sideways linear acceleration
    SensorWhile(moving && sample == null, android.hardware.Sensor.TYPE_GRAVITY, android.hardware.Sensor.TYPE_ACCELEROMETER) { e ->
        val g = if (e.sensor.type == android.hardware.Sensor.TYPE_GRAVITY) e.values else lowPass.feed(e.values[0], e.values[1], e.values[2])
        val (x, y) = SparkSim.toScreen(g[0], g[1])
        grav[0] = x; grav[1] = y
        if (!known.value) known.value = true
    }
    SensorWhile(moving && sample == null, android.hardware.Sensor.TYPE_LINEAR_ACCELERATION) { e -> push[0] = SparkSim.toScreen(e.values[0], e.values[1]).first }
    val info = InfoText(
        what = "Your three daily goals as round vessels: steps, active minutes and last night's sleep. Each fills with liquid as you get closer to its goal.",
        how = "How full = today's value over its goal (full at the goal or past it). The level is worked out so the liquid's area is that share of the circle, " +
            "so it reads true at any tilt. The surface follows this phone's gravity sensor through a damped spring: it lags, swings past level and settles; " +
            "a shake or a fast turn raises a wave that dies away in about 2 seconds. With Motion in Show off it is a still, level frame.",
        from = "Steps and sleep: your band (synced). Active minutes: worked out by Air Live from your heart rate. Goals: today's steps and active goals and the sleep you set. Tilt and shake: this phone's motion sensors.",
        good = "A picture, not a measure: the numbers are under Driven by and on each goal's page.",
    )
    ShowFrame(
        "liquid", info, stageH = 520.dp,
        driven = goals.map { Triple(it.title, it.source, it.value?.let { v -> "$v ${it.of}" } ?: "No reading") } +
            Triple("Tilt and slosh", "This phone's gravity and motion sensors", when {
                moving && !known.value -> "Reading the sensor…"
                moving || sample != null -> SparkSim.downWords(grav[0], grav[1])
                else -> "Level, until Motion in Show is on"
            }),
        notes = listOf("Tap a vessel to open its page.", "Tilt the phone and the liquid stays level; shake it and it sloshes (with Motion in Show on)."),
        stageLabel = "Liquid rings. " + goals.joinToString(". ") { it.talk } + ".",
    ) { env ->
        val slosh = remember { Slosh() }
        val last = remember { FloatArray(2) { -1f } } // last draw time, last target tilt
        val track = air.grid
        val glass = air.surface2
        val shine = air.text
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.matchParentSize()) {
            val w = maxWidth; val h = maxHeight
            // the steps vessel large on top, active minutes and sleep side by side under it (centre x, centre y, radius); each
            // vessel's words sit under it, so nothing covers the liquid's surface
            val big = minOf(w * 0.25f, h * 0.16f)
            val small = minOf(w * 0.17f, h * 0.11f)
            val spots = listOf(Triple(w * 0.5f, h * 0.23f, big), Triple(w * 0.27f, h * 0.68f, small), Triple(w * 0.73f, h * 0.68f, small))
            val vessels = remember { List(3) { VesselPaths() } } // round 6 C-150: made once, refilled each frame
            Canvas(Modifier.matchParentSize()) {
                val t = env.time()
                val tilt: Float; val wave: Float; val phase: Float
                if (env.motion) {
                    val target = LiquidRing.tilt(grav[0], grav[1], if (last[1] < -9f) 0f else last[1])
                    if (last[0] < 0f) slosh.snap(target) else slosh.step(t - last[0], target, push[0])
                    last[0] = t; last[1] = target
                    tilt = slosh.angle; wave = slosh.wave; phase = slosh.phase
                } else {
                    last[0] = -1f
                    tilt = pose?.tilt ?: (if (sample != null) LiquidRing.tilt(grav[0], grav[1], 0f) else 0f)
                    wave = pose?.wave ?: 0f; phase = pose?.phase ?: 0f
                }
                goals.forEachIndexed { i, g ->
                    val (cx, cy, r) = spots[i]
                    drawVessel(vessels[i], Offset(cx.toPx(), cy.toPx()), r.toPx(), g.fill, g.color, track, glass, shine, tilt, wave, phase + i * 1.7f, redline)
                }
            }
            goals.forEachIndexed { i, g ->
                val (cx, cy, r) = spots[i]
                val half = maxOf(r, 70.dp)
                Column(
                    Modifier.offset(cx - half, cy - r).width(half * 2).clip(Radius.sm).clickable(onClickLabel = g.title) { nav.open(g.route) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(r * 2 + 6.dp))
                    CappedScale(1.3f) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            T(g.title, AirType.label, color = air.text2, maxLines = 1)
                            T(g.value ?: "–", if (i == 0) AirType.titleL else AirType.titleS, maxLines = 1)
                            T(if (g.done) "Goal reached" else g.of, AirType.label, color = if (g.done) air.good else air.text2, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/**
 * One vessel: a glass disc in a thick wall, the goal's ring drawn round the wall (REDLINE: 40 slanted ticks), and the
 * liquid inside, its surface at the level that holds [fill], turned by [tilt] about the centre with the standing wave
 * on top; a second, fainter wave behind gives it depth. No reading: a dashed wall and no liquid.
 */
/**
 * Round 6 C-150: one vessel's four paths, made once per screen and refilled every frame. Building them new (12 Paths and a
 * dash effect a frame for the three vessels) made about 1,400 Paths a second at 120 Hz for the garbage collector.
 */
internal class VesselPaths {
    val disc = Path()
    val back = Path()
    val front = Path()
    val edge = Path()
}

/** The no-reading wall's dashes: one effect for every vessel and frame. */
private val VESSEL_DASH = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f))

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawVessel(
    p: VesselPaths, c: Offset, r: Float, fill: Float?, col: Color, track: Color, glass: Color, shine: Color, tilt: Float, wave: Float, phase: Float, redline: Boolean,
) {
    val wall = 7f * density
    val ri = r - wall * 1.6f
    drawCircle(glass, ri, c)
    if (fill == null) {
        drawCircle(track, r - wall / 2, c, style = Stroke(2f * density, pathEffect = VESSEL_DASH))
        return
    }
    if (redline) {
        // broadcast ring: 40 slanted ticks, lit up to the share done
        val n = 40
        for (k in 0 until n) {
            val a = (k.toFloat() / n) * 2f * PI.toFloat() - PI.toFloat() / 2
            val lit = (k + 0.5f) / n <= fill
            val o = Offset(c.x + cos(a) * (r - wall * 0.1f), c.y + sin(a) * (r - wall * 0.1f))
            val i2 = Offset(c.x + cos(a + 0.05f) * (r - wall), c.y + sin(a + 0.05f) * (r - wall))
            drawLine(if (lit) col else track, i2, o, strokeWidth = 3.2f * density)
        }
    } else {
        drawCircle(track, r - wall / 2, c, style = Stroke(wall))
        if (fill > 0f) drawArc(col, -90f, 360f * fill, false, Offset(c.x - r + wall / 2, c.y - r + wall / 2),
            androidx.compose.ui.geometry.Size((r - wall / 2) * 2, (r - wall / 2) * 2), style = Stroke(wall, cap = StrokeCap.Round))
    }
    if (fill <= 0f) return
    val lvl = LiquidRing.level(fill)
    val disc = p.disc.apply { reset(); addOval(androidx.compose.ui.geometry.Rect(c, ri)) }
    fun liquid(into: Path, amp: Float, ph: Float): Path = into.apply {
        reset()
        val steps = 48
        for (k in 0..steps) {
            val u = -1f + 2f * k / steps
            val x = c.x + u * ri
            val y = c.y - (lvl + Slosh.surface(u, amp, ph)) * ri
            if (k == 0) moveTo(x, y) else lineTo(x, y)
        }
        lineTo(c.x + ri, c.y + ri + 2f); lineTo(c.x - ri, c.y + ri + 2f); close()
    }
    rotate(-Math.toDegrees(tilt.toDouble()).toFloat(), c) {
        clipPath(disc) {
            drawPath(liquid(p.back, wave * 0.8f, phase + 1.3f), col.copy(alpha = 0.38f))
            val front = liquid(p.front, wave, phase)
            drawPath(front, col.copy(alpha = 0.88f))
            // the surface's bright edge
            val edge = p.edge.apply {
                reset()
                for (k in 0..48) {
                    val u = -1f + 2f * k / 48
                    val x = c.x + u * ri; val y = c.y - (lvl + Slosh.surface(u, wave, phase)) * ri
                    if (k == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
            drawPath(edge, androidx.compose.ui.graphics.lerp(col, shine, 0.35f), style = Stroke(2f * density))
        }
    }
}
