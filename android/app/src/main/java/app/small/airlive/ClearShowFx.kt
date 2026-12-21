package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/* 4.2 Show, fork A: G1 living background, G5 real-gravity sparks, G17 music from your heart, G19 depth cards, G21 camera view. */

/** Renders: made-up sensor readings (gravity on the screen's axes, the tilt) and a stand-in for the camera picture. */
@Immutable
data class FxSample(val gx: Float = 0f, val gy: Float = 9.81f, val pitch: Float = 8f, val roll: Float = -10f, val camera: Boolean = false)

internal val LocalFxSample = staticCompositionLocalOf<FxSample?> { null }

/** The same test as rememberShowEnv: Motion in Show on, animations on, not lite, not a render. */
@Composable
private fun showMoving(): Boolean {
    val look = LocalLook.current
    return look.showMotion && !look.lite && !LocalStill.current && !LocalInspectionMode.current
}

/** The zone colours in the current theme (index 0 = below the zones: the series colour). Read in composition. */
@Composable
private fun zoneCols(): List<Color> = listOf(air.series) + air.z

private fun List<Color>.zone(z: Int): Color = this[z.coerceIn(0, 5)]

/** The band's beat clock starts with the Show clock, so beats and the stage share one time. */
@Composable
private fun AlignBeats(env: ShowEnv, beats: BeatFeed) {
    LaunchedEffect(env.motion, beats) { if (env.motion && beats === Band.feed) Band.clockStartNanos = withFrameNanos { it } }
}

/** One sensor listener while [on], with [alt] when the phone lacks [type]; nothing in renders. */
@Composable
internal fun SensorWhile(on: Boolean, type: Int, alt: Int? = null, onEvent: (SensorEvent) -> Unit) {
    val ctx = LocalContext.current
    val inspection = LocalInspectionMode.current
    val cb by rememberUpdatedState(onEvent)
    val started = rememberStarted() // C-13: registered only while the app is on screen
    DisposableEffect(on, type, started) {
        if (!on || inspection || !started) return@DisposableEffect onDispose {}
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return@DisposableEffect onDispose {}
        val sensor = sm.getDefaultSensor(type) ?: alt?.let { sm.getDefaultSensor(it) } ?: return@DisposableEffect onDispose {}
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) = cb(e)
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_GAME)
        onDispose { sm.unregisterListener(l) }
    }
}

private fun zoneLine(s: UiState, bpm: Int?): String = when {
    bpm == null -> "–"
    s.zones == null -> "Set your age for zones"
    else -> s.zones!!.zoneOf(bpm).let { if (it == 0) "Below zones" else "Zone $it · ${ZONE_WORDS[it]}" }
}

// ---------------------------------------------------------------- G1 living background

/**
 * G1 (5.2 G-b, as the ideas page writes it): on Android 13+ an aurora drawn by the graphics chip (AuroraSky) over a night
 * sky, in the zone's colour, drifting faster as the heart rate rises and brightening on each real beat; below 13, in
 * Lite and in battery saver the flat bands that step with each beat (PosterBands), as before. The bpm sits on a
 * lower-third plate (REDLINE: a slanted plate with a livery bar in the zone colour), readable over either.
 */
@Composable
fun ShowLivingBg(s: UiState) {
    val live = heartLive(s)
    val bpm = s.bpm?.takeIf { live }
    val z = s.zones
    val zone = bpm?.let { b -> z?.zoneOf(b) } ?: 0
    val pct = bpm?.let { b -> z?.hrr(b) }
    val level = PosterBands.level(pct, bpm != null)
    val zc = if (bpm == null) air.text2 else zoneCols().zone(zone)
    val sf = air.surface
    val beats = LocalBeats.current
    val rl = LookNow.redline
    val gpu = Build.VERSION.SDK_INT >= 33
    val aurora = gpu && !LocalLook.current.lite
    val ink = AuroraInk.of(rl, if (bpm == null) null else zone)
    val reserve = pct?.let { " (reserve now ${Fmt.pct(it)})" } ?: ""
    val info = if (aurora) InfoText(
        what = "An aurora in your zone's colour that drifts faster as your heart rate rises and brightens on each heartbeat your band reports.",
        how = "Three curtains of light over a night sky, drawn by this phone's graphics chip: a bright lower edge in your zone's colour fading " +
            "upward into " + (if (rl) "red" else "violet") + ". They drift at a pace set by your heart rate, so at 120 bpm they move twice as fast as at 60. " +
            "Each beat lifts their glow, gone within 0.6 s. How tall and bright they stand follows your share of heart-rate reserve in use$reserve. " +
            "Android 12 and older, Lite and battery saver show flat bands of your zone's colour instead.",
        from = ZoneFrom.livingFrom(z), // C-25: the zones' own source
        good = "A picture of what Heart now shows; it measures nothing new.",
    ) else InfoText(
        what = "Bands of your zone's colour that move one step on each heartbeat your band reports.",
        how = "Six bands, each the surface mixed with your zone's colour in steps of 12 %: deeper bands take more of it. " +
            "The strongest mix = (45 % + 55 % × your share of heart-rate reserve) × 60 %$reserve" +
            ". Each beat moves the edges for 250 ms; between beats they hold still.",
        from = ZoneFrom.livingFrom(z), // C-25: the zones' own source
        good = "A picture of what Heart now shows; it measures nothing new.",
    )
    val driven = if (aurora) listOf(
        Triple("Heart rate", "Your band, live", bpm?.let { Fmt.bpm(it) } ?: "No reading"),
        Triple("Colour", "Your zone", zoneLine(s, bpm)),
        Triple("Drift", "Faster as your heart rate rises", bpm?.let { "${Fmt.num(it / 60.0, 1)} × its pace at 60 bpm" } ?: "Still: no beats"),
        Triple("Glow", "Lifts on each beat your band reports", bpm?.let { "$it times a minute" } ?: "No beats"),
        Triple("Height", "Share of heart-rate reserve in use", pct?.let { Fmt.pct(it) } ?: "–"),
    ) else listOf(
        Triple("Heart rate", "Your band, live", bpm?.let { Fmt.bpm(it) } ?: "No reading"),
        Triple("Colour", "Your zone", zoneLine(s, bpm)),
        Triple("Moves", "One step on each beat", if (bpm == null) "Still: no beats" else "$bpm steps a minute"),
        Triple("Strength", "Share of heart-rate reserve in use", pct?.let { Fmt.pct(it) } ?: "–"),
    )
    ShowFrame(
        "living", info,
        driven = driven,
        notes = listOf(when {
            aurora -> "An aurora drawn by this phone's graphics chip."
            gpu && Lite.saver -> "Battery saver is on, so this shows flat bands of your zone's colour instead of the aurora."
            gpu -> "This phone ran slow, so this shows flat bands of your zone's colour instead of the aurora."
            else -> "The aurora needs Android 13 or newer; this phone shows flat bands of your zone's colour that step with each beat."
        }),
        stageLabel = (if (aurora) "Aurora: " else "Living background: ") + (bpm?.let { "$it beats per minute, ${zoneLine(s, it)}" } ?: "no reading"),
    ) { env ->
        AlignBeats(env, beats)
        val bpmNow by rememberUpdatedState(bpm)
        if (aurora && GpuAurora(env, beats, { bpmNow }, level, ink)) Unit
        else {
            val a = remember { FloatArray(1) }
            val phase: () -> Float = {
                val t = env.time()
                val n = beats.count(t)
                PosterBands.phase(n, if (env.motion && beats.ages(t, a) == 1) a[0] else null)
            }
            DrawnBands(phase, level, zc, sf)
        }
        LivingPlate(s, bpm, pct, if (bpm == null) air.outline else zoneCols().zone(zone), rl)
    }
}

/** The aurora's colours: the zone colour of the lower edge, the tint it fades into, the night sky top and foot, the ridge. */
@Immutable
data class AuroraInk(val edge: Color, val top: Color, val sky0: Color, val sky1: Color, val ground: Color) {
    companion object {
        /**
         * [zone] null = no reading (a dim grey aurora); 0 = below the zones. CLEAR (both themes: the sky is always night)
         * takes its zone colour's hue at full brightness (AuroraSky.vivid), fading into the dark theme's sleep violet;
         * below the zones the dark theme's good green. REDLINE takes its livery (zone 1 dim, 2 bone, 3 yellow, 4 amber, 5 red; below
         * the zones bone) fading into the red plate, over carbon.
         */
        fun of(redline: Boolean, zone: Int?): AuroraInk = if (redline) AuroraInk(
            edge = when (zone) { null -> Rl.DIM; 0 -> Rl.BONE; else -> RedlineAir.z[zone.coerceIn(1, 5) - 1] },
            top = if (zone == null) Rl.TRACE else Rl.RED_PLATE,
            sky0 = Rl.CARBON, sky1 = Color(0xFF1A1613), ground = Color(0xFF050505),
        ) else AuroraInk(
            edge = when (zone) { null -> DarkAir.outline; 0 -> DarkAir.good; else -> AuroraSky.vivid(LightAir.z[zone.coerceIn(1, 5) - 1]) },
            top = if (zone == null) DarkAir.divider else DarkAir.deep,
            sky0 = Color(0xFF04060B), sky1 = Color(0xFF0E1524), ground = Color(0xFF020305),
        )
    }
}

/**
 * The aurora as an AGSL shader (Android 13+); false if this phone cannot build it (then the bands are drawn). Moving: the
 * flow advances each frame at the heart rate's pace and each band beat lifts the glow; still: the frame at the Show
 * clock's fixed moment, no lift.
 */
@RequiresApi(33)
@Composable
private fun BoxScope.GpuAurora(env: ShowEnv, beats: BeatFeed, bpm: () -> Int?, level: Float, ink: AuroraInk): Boolean {
    val shader = remember { try { RuntimeShader(AuroraSky.AGSL) } catch (_: Throwable) { null } } ?: return false
    val brush = remember(shader) { ShaderBrush(shader) }
    val clock = remember { floatArrayOf(-1f, 0f) } // last frame's time, the flow
    val ages = remember { FloatArray(1) }
    Canvas(Modifier.matchParentSize()) {
        val t = env.time()
        val flow: Float
        val pulse: Float
        if (env.motion) {
            clock[1] = AuroraSky.advance(clock[1], if (clock[0] < 0f) 0f else t - clock[0], bpm())
            clock[0] = t
            flow = clock[1]
            pulse = if (beats.ages(t, ages) == 1) AuroraSky.pulse(ages[0]) else 0f
        } else {
            clock[0] = -1f
            flow = t * AuroraSky.speed(bpm())
            pulse = 0f
        }
        shader.setFloatUniform("res", size.width, size.height)
        shader.setFloatUniform("flow", flow)
        shader.setFloatUniform("lvl", level)
        shader.setFloatUniform("pulse", pulse)
        shader.setFloatUniform("zc", ink.edge.red, ink.edge.green, ink.edge.blue)
        shader.setFloatUniform("tc", ink.top.red, ink.top.green, ink.top.blue)
        shader.setFloatUniform("sky0", ink.sky0.red, ink.sky0.green, ink.sky0.blue)
        shader.setFloatUniform("sky1", ink.sky1.red, ink.sky1.green, ink.sky1.blue)
        shader.setFloatUniform("gnd", ink.ground.red, ink.ground.green, ink.ground.blue)
        drawRect(brush)
    }
    return true
}

/** The readout: a lower third at the stage's foot (REDLINE: a slanted plate with a livery bar in [bar], the zone colour). */
@Composable
private fun BoxScope.LivingPlate(s: UiState, bpm: Int?, pct: Int?, bar: Color, rl: Boolean) {
    val shape = if (rl) LeanShape(0.25f, 10f) else Radius.card
    val edge = if (rl) Modifier.drawWithCache {
        val bw = 6f * density
        val o = min(min(size.height * 0.25f, 10f * density), size.width / 3f)
        val p = Path().apply { moveTo(o, 0f); lineTo(o + bw, 0f); lineTo(bw, size.height); lineTo(0f, size.height); close() }
        onDrawBehind { drawPath(p, bar) }
    } else Modifier.border(BorderStroke(1.dp, air.divider), shape)
    Column(
        Modifier.align(Alignment.BottomStart).padding(16.dp).widthIn(max = 320.dp).clip(shape).background(air.surface).then(edge)
            .padding(start = if (rl) 26.dp else 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp),
    ) {
        if (bpm != null) {
            CappedScale(1.3f) { ValueUnit("$bpm", "bpm", AirType.numXL) }
            T(zoneLine(s, bpm), AirType.bodyStrong)
            pct?.let { T("${Fmt.pct(it)} of reserve", AirType.secondary, color = air.text2) }
        } else {
            T("No reading", AirType.titleL)
            T("Connect your band to move it", AirType.secondary, color = air.text2)
        }
    }
}

/** The same flat bands drawn with paths (older phones, renders): reused paths, no allocation per frame. */
@Composable
private fun BoxScope.DrawnBands(phase: () -> Float, level: Float, zc: Color, sf: Color) {
    val n = PosterBands.BANDS
    val paths = remember { List(n) { Path() } }
    val tints = remember(level, zc, sf) { List(n + 1) { j -> lerp(sf, zc, PosterBands.tint(j, level)) } }
    Canvas(Modifier.matchParentSize()) {
        val ph = phase()
        val w = size.width; val h = size.height
        drawRect(tints[0])
        // band j + 1 lies below edge j: fill from the edge down to the bottom, top band first, so deeper bands cover
        for (j in 0 until n) {
            val p = paths[j]
            p.reset()
            for (k in 0..48) {
                val x = k / 48f
                val y = PosterBands.edge(j, x, ph) * h
                if (k == 0) p.moveTo(0f, y) else p.lineTo(x * w, y)
            }
            p.lineTo(w, h); p.lineTo(0f, h); p.close()
            drawPath(p, tints[j + 1])
        }
    }
}

// ---------------------------------------------------------------- G5 real-gravity sparks

/** G5: one spark per beat the band sends, falling the way the phone is held; a shake bursts them. */
@Composable
fun ShowSparks(s: UiState) {
    val live = heartLive(s)
    val bpm = s.bpm?.takeIf { live }
    val zone = bpm?.let { b -> s.zones?.zoneOf(b) } ?: 0
    val beats = LocalBeats.current
    val sample = LocalFxSample.current
    val moving = showMoving()
    val sim = remember { SparkSim() }
    val grav = remember { floatArrayOf(sample?.gx ?: 0f, sample?.gy ?: 9.81f) }
    val burst = remember { BooleanArray(1) }
    val lowPass = remember { LowPass() }
    val shake = remember { ShakeDetect() }
    val gravityKnown = remember { mutableStateOf(sample != null) }
    // gravity: the gravity sensor, else the accelerometer's slow part (both report the phone's axes, y up the screen)
    SensorWhile(moving && sample == null, Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER) { e ->
        val g = if (e.sensor.type == Sensor.TYPE_GRAVITY) e.values else lowPass.feed(e.values[0], e.values[1], e.values[2])
        val (x, y) = SparkSim.toScreen(g[0], g[1])
        grav[0] = x; grav[1] = y
        if (!gravityKnown.value) gravityKnown.value = true
    }
    SensorWhile(moving && sample == null, Sensor.TYPE_LINEAR_ACCELERATION) { e ->
        val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        if (shake.feed(e.timestamp / 1e9, m)) burst[0] = true
    }
    val zoneNow by rememberUpdatedState(zone)
    val bpmNow by rememberUpdatedState(bpm)
    val info = InfoText(
        what = "Sparks born one per heartbeat that fall the way you hold the phone.",
        how = "Each beat your band reports adds one spark in your zone's colour; the phone's gravity sensor pulls them down. A shake over 2.2 g throws them about. " +
            "The still frame shows the last minute's beats" + (bpm?.let { " ($it)" } ?: "") + " lying where gravity points.",
        from = "Beats: your band, live. Zone: worked out by Air Live. Gravity and shake: this phone's motion sensors.",
    )
    ShowFrame(
        "sparks", info,
        driven = listOf(
            Triple("Sparks", "One for each beat your band sends", bpm?.let { "$it a minute" } ?: "None: no reading"),
            Triple("Colour", "Your zone now", zoneLine(s, bpm)),
            Triple("They fall", "This phone's gravity sensor", if (moving && !gravityKnown.value) "Reading the sensor…" else if (moving || sample != null) SparkSim.downWords(grav[0], grav[1]) else "Down, until Motion in Show is on"),
        ),
        notes = listOf("Shake the phone to burst them (with Motion in Show on)."),
        stageLabel = "Sparks: " + (bpm?.let { "one per beat, $it a minute, ${zoneLine(s, it)}" } ?: "none, no reading"),
    ) { env ->
        AlignBeats(env, beats)
        val last = remember { DoubleArray(2) { -1.0 } } // last draw time, last beat count
        val cols = zoneCols()
        Canvas(Modifier.matchParentSize()) {
            val t = env.time()
            val w = size.width; val h = size.height
            val dot = 4f * density
            if (!env.motion) {
                sim.settle(min(sim.capacity, bpmNow ?: 0), grav[0], grav[1], w - dot * 2, h - dot * 2, dot * 2.6f) { zoneNow }
                last[0] = -1.0
            } else {
                val dt = if (last[0] < 0) 0f else (t - last[0]).toFloat()
                last[0] = t.toDouble()
                val c = beats.count(t)
                if (bpmNow != null) {
                    if (last[1] < 0 || c < last[1]) last[1] = c.toDouble()
                    val born = min(8L, c - last[1].toLong())
                    // born on the side opposite gravity, so they fall across the stage
                    val gl = sqrt(grav[0] * grav[0] + grav[1] * grav[1]).coerceAtLeast(0.1f)
                    val sx = w / 2 - grav[0] / gl * w * 0.38f; val sy = h / 2 - grav[1] / gl * h * 0.38f
                    for (k in 0 until born) sim.spawn(sx + (sim.r() - 0.5f) * w * 0.2f, sy, zoneNow, 180f * density)
                    last[1] = c.toDouble()
                } else last[1] = -1.0
                if (burst[0]) { sim.burst(w, h, 520f * density); burst[0] = false }
                sim.step(dt, grav[0], grav[1], w - dot * 2, h - dot * 2, h / 8f)
            }
            // flat dots in the zone colours; the newest beat's dot a little larger (it shrinks to size in 250 ms)
            for (i in 0 until sim.count) {
                val grow = if (env.motion && sim.age[i] < 0.25f) 1f + 0.5f * (1f - sim.age[i] / 0.25f) else 1f
                drawCircle(cols.zone(sim.zone[i]), dot * grow, Offset(sim.x[i] + dot, sim.y[i] + dot))
            }
        }
        Column(Modifier.align(Alignment.TopStart).padding(12.dp).clip(Radius.md).background(air.surface).padding(horizontal = 8.dp, vertical = 4.dp)) {
            T(bpm?.let { "$it bpm · a spark a beat" } ?: "No reading", AirType.bodyStrong)
            if (bpm == null) T("Sparks come with your band's beats", AirType.secondary, color = air.text2)
        }
    }
}

// ---------------------------------------------------------------- G17 music from your heart

/** Streams [HeartSynth] to the speaker on its own thread while playing; a new start makes a new synth. */
private class SynthPlayer {
    @Volatile private var synth: HeartSynth? = null
    @Volatile private var gen = 0
    val playing: Boolean get() = synth != null

    fun set(bpm: Int?, zone: Int, spm: Int?) {
        synth?.let { sy -> bpm?.let { sy.bpm = it }; sy.zone = zone; sy.spm = spm }
    }

    fun start(bpm: Int, zone: Int, spm: Int?) {
        if (synth != null) return
        val sy = HeartSynth().also { it.bpm = bpm; it.zone = zone; it.spm = spm }
        synth = sy
        val my = ++gen
        Thread({
            val rate = sy.rate
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(max(min, 8192)).setTransferMode(AudioTrack.MODE_STREAM).build()
            } catch (_: Exception) { null } ?: return@Thread
            val buf = ShortArray(1024)
            try {
                track.play()
                while (gen == my) { sy.render(buf); track.write(buf, 0, buf.size) }
            } catch (_: Exception) {
            } finally {
                try { track.stop() } catch (_: Exception) {}
                track.release()
            }
        }, "show-music").apply { isDaemon = true; start() }
    }

    fun stop() { gen++; synth = null }
}

/** G17: ambient music made in code: tempo = your heart rate, a key for each zone, your steps on the drums. */
@Composable
fun ShowMusic(s: UiState) {
    val a = LocalActs.current
    val look = LocalLook.current
    val live = heartLive(s)
    val bpm = s.bpm?.takeIf { live }
    val zone = bpm?.let { b -> s.zones?.zoneOf(b) } ?: 0
    val spm = s.spm?.takeIf { it >= 40 }
    val key = HeartMusic.key(zone)
    val player = remember { SynthPlayer() }
    var playing by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(player, lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) { player.stop(); playing = false } }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs); player.stop() }
    }
    LaunchedEffect(bpm, zone, spm) { player.set(bpm, zone, spm) }
    // the band dropped or Sound in Show went off: the music stops
    LaunchedEffect(bpm == null, look.showSound) { if (bpm == null || !look.showSound) { player.stop(); playing = false } }
    val info = InfoText(
        what = "Ambient music made in code from your numbers while it plays.",
        how = "One plucked note on every heartbeat (tempo = your heart rate${bpm?.let { ", now $it a minute" } ?: ""}), a five-note scale in your zone's key " +
            "(below zones A minor, zone 1 C major, zone 2 D minor, zone 3 E major, zone 4 F♯ minor, zone 5 A major), a soft pad on the key's root and fifth, " +
            "and a kick on every step the phone counts (with a hat between), only while you walk.",
        from = "Heart rate: your band, live. Zone: worked out by Air Live. Steps a minute: this phone's step counter.",
        good = "Nothing is recorded or sent; the sound is made on the phone as it plays.",
    )
    ShowFrame(
        "music", info,
        driven = listOf(
            Triple("Tempo", "Your heart rate, from your band", bpm?.let { "$it beats a minute" } ?: "No reading"),
            Triple("Key", "Your zone: ${zoneLine(s, bpm)}", if (bpm == null) "–" else key.name),
            Triple("Drums", "This phone's steps a minute", spm?.let { "$it a minute" } ?: "Quiet: not walking"),
        ),
        notes = listOf("Plays only while this screen is open, through the media volume."),
        stageLabel = "Music from your heart: " + (bpm?.let { "$it beats a minute in ${key.name}" } ?: "no reading"),
        controls = {
            when {
                bpm == null -> Note("Needs your band's live heart rate: the tempo is your heart rate.")
                !look.showSound -> TonalButton("Turn on Sound in Show", Icons.AutoMirrored.Rounded.VolumeUp, Modifier.fillMaxWidth()) { a.setting(SettingCmd.ShowSound(true)) }
                playing -> OutlinedButton("Stop", Icons.Rounded.Stop, Modifier.fillMaxWidth()) { player.stop(); playing = false }
                else -> FilledButton("Play", Icons.Rounded.PlayArrow, Modifier.fillMaxWidth()) { player.start(bpm, zone, spm); playing = true }
            }
        },
    ) { env -> MusicStage(env, bpm, key, spm, playing) }
}

/**
 * The tune on a ring: the scale's five notes round a circle, the note of the latest real beat filled, the last notes
 * joined; below, the current bar of eight beats with a mark for each step the phone counted in it.
 */
@Composable
private fun BoxScope.MusicStage(env: ShowEnv, bpm: Int?, key: MusicKey, spm: Int?, playing: Boolean) {
    val beats = LocalBeats.current
    AlignBeats(env, beats)
    val tm = rememberTextMeasurer(cacheSize = 16)
    val onCol = air.text
    val labelStyle = AirType.label.copy(color = onCol)
    val names = remember(key, onCol) { List(5) { d -> tm.measure(HeartMusic.noteName(key, d), labelStyle) } }
    val col = if (bpm == null) air.text2 else zoneCols().zone(HeartMusic.KEYS.indexOf(key))
    val sf = air.surface; val sf2 = air.surface2; val grid = air.grid; val outline = air.outline; val text2 = air.text2
    val lit = remember(col, sf) { List(7) { k -> lerp(sf, col, 0.85f - k * 0.11f) } }
    val ages = remember { FloatArray(1) }
    Canvas(Modifier.matchParentSize()) {
        val t = env.time()
        val cx = size.width / 2; val cy = size.height * 0.42f
        val r = min(size.width, size.height) * 0.30f
        fun at(d: Int) = Offset(cx + r * cos(-PI / 2 + d * 2 * PI / 5).toFloat(), cy + r * sin(-PI / 2 + d * 2 * PI / 5).toFloat())
        drawCircle(grid, r, Offset(cx, cy), style = Stroke(1.5f * density))
        val n = if (bpm != null) beats.count(t) else -1L
        if (n > 0) {
            // the last six notes joined: older lines lighter tints (flat, no glow)
            for (k in 6 downTo 1) {
                if (n - k < 0) continue
                drawLine(lit[k], at(HeartMusic.degree(n - k)), at(HeartMusic.degree(n - k + 1)), strokeWidth = 3f * density, cap = StrokeCap.Round)
            }
        }
        val cur = if (n > 0) HeartMusic.degree(n) else -1
        // a new beat fills its note in 150 ms (the CLEAR short token); then it holds
        val fill = if (n > 0 && env.motion && beats.ages(t, ages) == 1) (ages[0] / 0.15f).coerceIn(0f, 1f) else 1f
        for (d in 0 until 5) {
            val p = at(d)
            val rr = 22f * density
            drawCircle(if (d == cur) lerp(sf2, col, fill) else sf2, rr, p)
            drawCircle(if (d == cur) col else outline, rr, p, style = Stroke(1.5f * density))
            val m = names[d]
            drawText(m, topLeft = Offset(p.x - m.size.width / 2f, p.y - m.size.height / 2f))
        }
        // the bar: eight beats, the current one outlined, a mark per step counted in each beat
        if (bpm != null) {
            val y = size.height * 0.86f
            val cell = size.width / 9f
            val perBeat = (spm ?: 0) / bpm.toFloat()
            val inBar = if (n > 0) (n % 8).toInt() else 0
            for (b in 0 until 8) {
                val x0 = cell * (b + 0.5f)
                val steps = (kotlin.math.floor((b + 1) * perBeat) - kotlin.math.floor(b * perBeat)).toInt()
                drawRoundRect(if (b == inBar) col else grid, Offset(x0, y - 14f * density), androidx.compose.ui.geometry.Size(cell * 0.86f, 28f * density),
                    androidx.compose.ui.geometry.CornerRadius(6f * density), style = Stroke(1.5f * density))
                for (k in 0 until steps.coerceAtMost(4)) {
                    drawCircle(text2, 3f * density, Offset(x0 + cell * 0.86f * (k + 1) / (steps.coerceAtMost(4) + 1), y))
                }
            }
        }
    }
    Column(Modifier.align(Alignment.Center).offset(y = (-34).dp).clip(Radius.md).background(air.surface).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (bpm != null) {
            T("$bpm bpm · ${key.name}", AirType.bodyStrong)
            T(if (playing) "Playing" else if (spm != null) "Steps on the drums" else "Drums wait for your steps", AirType.secondary, color = air.text2)
        } else T("No reading", AirType.titleM, color = air.text2)
    }
}

// ---------------------------------------------------------------- G19 depth cards

/** G19: today's numbers as a stack of flat cards; tilting the phone slides the deeper cards further (depth by offset and scale). */
@Composable
fun ShowDepth(s: UiState) {
    val nav = LocalNav.current
    val live = heartLive(s)
    val cards = DepthStack.cards(s, live)
    val moving = showMoving()
    val sample = LocalFxSample.current
    val pitch = remember { mutableFloatStateOf(sample?.pitch ?: 8f) }
    val roll = remember { mutableFloatStateOf(sample?.roll ?: -10f) }
    val ref = remember { FloatArray(3) }
    LaunchedEffect(moving) { if (!moving) { pitch.floatValue = sample?.pitch ?: 8f; roll.floatValue = sample?.roll ?: -10f; ref[2] = 0f } }
    SensorWhile(moving && sample == null, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR) { e ->
        val v = e.values
        val w = if (v.size > 3) v[3] else sqrt(max(0f, 1f - v[0] * v[0] - v[1] * v[1] - v[2] * v[2]))
        val (p, r) = DepthStack.tilt(v[0], v[1], v[2], w)
        if (ref[2] == 0f) { ref[0] = p; ref[1] = r; ref[2] = 1f }
        pitch.floatValue = DepthStack.turn(p, ref[0])
        roll.floatValue = DepthStack.turn(r, ref[1])
    }
    val info = InfoText(
        what = "Today's numbers as a stack of cards. Tilt the phone and the stack shifts; the deeper cards slide further, so it reads as depth.",
        how = "The phone's rotation sensor gives its tilt; each card slides by 0.8 × the tilt from how you held it when the screen opened (at most ${DepthStack.MAX_TURN.toInt()}°), times its depth.",
        from = cards.joinToString("; ") { "${it.title}: ${it.source}" }.ifEmpty { "Your band, once it has numbers today." },
    )
    val cols = zoneCols()
    val liveCol = air.live; val seriesCol = air.series; val sleepCol = air.deep; val goodCol = air.good
    val accentOf: (DepthCard) -> Color = { c ->
        when (c.id) {
            "live" -> s.zones?.let { z -> s.bpm?.let { cols.zone(z.zoneOf(it)) } } ?: liveCol
            "steps" -> seriesCol
            "rest" -> liveCol
            "sleep" -> sleepCol
            else -> goodCol
        }
    }
    ShowFrame(
        "depth", info,
        driven = cards.map { Triple(it.title, it.source, (it.value + if (it.unit.isEmpty()) "" else " ${it.unit}")) },
        notes = listOf("Tap a card to open its screen."),
        stageH = 540.dp,
        stageLabel = "Depth cards: " + cards.joinToString(", ") { "${it.title} ${it.value} ${it.unit}".trim() }.ifEmpty { "no numbers yet today" },
    ) { _ ->
        if (cards.isEmpty()) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            T("No numbers yet today", AirType.titleM)
            T("Cards appear as your band syncs or connects.", AirType.secondary, color = air.text2, align = TextAlign.Center)
        } else {
            val n = cards.size
            val dens = LocalDensity.current.density
            // the back card first, so each nearer card lies over the one behind it
            for (i in n - 1 downTo 0) {
                val c = cards[i]
                val accent = accentOf(c)
                Box(
                    Modifier.align(Alignment.TopCenter).padding(top = 24.dp + (78 * (n - 1 - i)).dp).widthIn(max = 340.dp).fillMaxWidth(0.86f)
                        .graphicsLayer {
                            val k = 1f - 0.05f * i
                            scaleX = k; scaleY = k
                            translationX = DepthStack.shift(roll.floatValue, i) * dens
                            translationY = DepthStack.shift(pitch.floatValue, i) * dens * 0.5f
                        }
                        .clip(Radius.card).background(air.surface2).border(BorderStroke(1.dp, air.divider), Radius.card)
                        .clickable(role = Role.Button, onClickLabel = "Open ${c.title}") { nav.open(c.route) }
                        .semantics { contentDescription = "${c.title}, ${c.value} ${c.unit}. Opens ${c.title}." }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(Radius.full).background(accent))
                            Spacer(Modifier.width(8.dp))
                            T(c.title, AirType.label, color = air.text2)
                        }
                        ValueUnit(c.value, c.unit, AirType.numL)
                        T(c.source, AirType.secondary, color = air.text2, maxLines = 1)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- G21 camera view

/** Round 6 C-148: back on screen, the camera's allowed state is read again; "not allowed" goes once it is allowed. */
object CamPerm {
    /** (granted, refused) after a resume: [nowGranted] wins; a refusal stays only while still not allowed. */
    fun onResume(refused: Boolean, nowGranted: Boolean): Pair<Boolean, Boolean> = nowGranted to (refused && !nowGranted)
}

/** G21: the live readings floating over what the back camera sees; the camera starts only on its button. */
@Composable
fun ShowCamera(s: UiState) {
    val ctx = LocalContext.current
    val inspection = LocalInspectionMode.current
    val sample = LocalFxSample.current
    val live = heartLive(s)
    val hasCam = inspection || ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    var granted by remember { mutableStateOf(!inspection && ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var refused by remember { mutableStateOf(false) }
    var on by remember { mutableStateOf(sample?.camera == true) }
    var err by remember { mutableStateOf<String?>(null) }
    // Round 6 C-148: a camera allowed later (Settings > Apps > Air Live) is noticed when this screen comes back, not only when it reopens.
    val camOwner = LocalLifecycleOwner.current
    DisposableEffect(camOwner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME && !inspection) {
                val (g, r) = CamPerm.onResume(refused, ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                granted = g; refused = r
            }
        }
        camOwner.lifecycle.addObserver(o)
        onDispose { camOwner.lifecycle.removeObserver(o) }
    }
    // No result registry in previews and render tests: the button then does nothing there.
    val ask = if (LocalActivityResultRegistryOwner.current == null) null
        else rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; refused = !ok; if (ok) { on = true; err = null } }
    val lines = CamWords.lines(s, live)
    val info = InfoText(
        what = "Your live readings floating over what the back camera sees.",
        how = "The camera picture goes straight to the screen; the readings are drawn over it. Nothing is measured from the picture.",
        from = "Heart rate: your band, live. Zone: worked out by Air Live. Steps: your band, through Health Connect.",
        good = "The picture is only shown, never kept or sent, and never used for heart readings. The camera stops when you leave this screen or the app.",
    )
    ShowFrame(
        "camera", info,
        driven = lines.map { (k, v) -> Triple(k, when (k) { "Heart now" -> "Your band, live"; "Zone" -> "Worked out by Air Live"; else -> "Your band, through Health Connect" }, v) },
        notes = listOf("Uses the camera only while this screen is open. Air Live asks for the camera the first time you start it here."),
        stageH = 520.dp,
        stageLabel = "Camera view: " + (if (on) "camera on, " else "camera off, ") + lines.joinToString(", ") { "${it.first} ${it.second}" },
        controls = {
            when {
                !hasCam -> Note("This phone has no camera Air Live can use.")
                on -> OutlinedButton("Stop camera", Icons.Rounded.Stop, Modifier.fillMaxWidth()) { on = false }
                refused -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Note("Camera not allowed. Allow it under the phone's Settings > Apps > Air Live > Permissions to use this view.")
                    OutlinedButton("Open app settings", modifier = Modifier.fillMaxWidth()) {
                        try { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))) } catch (_: Exception) {}
                    }
                }
                else -> FilledButton("Start camera", Icons.Rounded.PhotoCamera, Modifier.fillMaxWidth()) { if (granted) { on = true; err = null } else ask?.launch(Manifest.permission.CAMERA) }
            }
            err?.let { Note(it) }
        },
    ) { env ->
        when {
            on && sample?.camera == true -> Box(Modifier.matchParentSize().background(air.surface2)) {
                T("Camera picture", AirType.secondary, Modifier.align(Alignment.BottomEnd).padding(16.dp), air.text2)
            }
            on && granted && !inspection -> CameraPreview(Modifier.matchParentSize()) { err = it; on = false }
            else -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(40.dp), tint = air.text2)
                Spacer(Modifier.height(12.dp))
                T("Your readings over the room", AirType.titleM, align = TextAlign.Center)
                T(if (hasCam) "Start camera below. The picture is only shown, never kept." else "No camera on this phone.", AirType.secondary, color = air.text2, align = TextAlign.Center)
            }
        }
        if (on) CamOverlay(lines, live)
    }
}

/** The readings on a surface chip over the picture (the heart pulses on the band's real beats only). */
@Composable
private fun BoxScope.CamOverlay(lines: List<Pair<String, String>>, live: Boolean) {
    val beats = LocalBeats.current
    Column(
        Modifier.align(Alignment.TopStart).padding(20.dp)
            .clip(Radius.card).background(air.surface).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        lines.forEach { (k, v) ->
            if (k == "Heart now") Row(verticalAlignment = Alignment.CenterVertically) {
                PulseHeart(live, if (live) beats else null, 28.dp)
                Spacer(Modifier.width(10.dp))
                T(v, AirType.numL)
            } else Column {
                T(k, AirType.label, color = air.text2)
                T(v, AirType.bodyStrong)
            }
        }
    }
}

/** The back camera's preview in a TextureView (Camera2, no library), centre-cropped, closed on pause and on leaving. */
@Composable
private fun CameraPreview(modifier: Modifier, onError: (String) -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val fail by rememberUpdatedState(onError)
    val cam = remember { CamCtl(ctx) { fail(it) } }
    DisposableEffect(lifecycle, cam) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> cam.resume()
                Lifecycle.Event.ON_PAUSE -> cam.pause()
                else -> {}
            }
        }
        lifecycle.lifecycle.addObserver(obs)
        if (lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) cam.resume()
        onDispose { lifecycle.lifecycle.removeObserver(obs); cam.pause() }
    }
    AndroidView(factory = { c -> TextureView(c).also { cam.attach(it) } }, modifier = modifier)
}

/** Opens the back camera onto the view's surface; everything on its own thread; frames go to the screen only. */
private class CamCtl(private val ctx: Context, private val onError: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var view: TextureView? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    @Volatile private var opening = false
    @Volatile private var wanted = false
    /** Round 6 C-145: bumped by every close(): an open that lands after it closes its own device and thread. */
    @Volatile private var gen = 0

    fun attach(v: TextureView) {
        view = v
        v.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = open()
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { close(); return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        if (v.isAvailable) open()
    }

    fun resume() { wanted = true; open() }
    fun pause() { wanted = false; close() }

    @SuppressLint("MissingPermission")
    private fun open() {
        val v = view ?: return
        if (!wanted || !v.isAvailable || device != null || opening) return
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val mgr = ctx.getSystemService(CameraManager::class.java) ?: return
            val id = mgr.cameraIdList.firstOrNull { mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: mgr.cameraIdList.firstOrNull() ?: run { onError("No camera found on this phone."); return }
            val map = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return
            val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return
            val size = sizes.filter { it.width <= 1920 && it.height <= 1080 }.maxByOrNull { it.width * it.height } ?: sizes.first()
            val t = HandlerThread("show-camera").also { it.start() }
            thread = t
            val h = Handler(t.looper)
            handler = h
            opening = true
            val g = gen
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    opening = false
                    // round 6 C-145: Back before the camera opened: this device is closed here (the green dot goes off),
                    // with its own thread, and the stage opens again if it is wanted by now
                    if (!CamGate.keep(wanted, g, gen)) { d.close(); t.quitSafely(); main.post { open() }; return }
                    device = d
                    if (g != gen) { device = null; d.close(); t.quitSafely(); return }
                    preview(d, size, h)
                }
                override fun onDisconnected(d: CameraDevice) { opening = false; d.close(); if (device === d) device = null; if (g != gen) t.quitSafely() }
                override fun onError(d: CameraDevice, error: Int) {
                    opening = false; d.close(); if (device === d) device = null; if (g != gen) t.quitSafely()
                    main.post { onError("The camera could not be opened (another app may be using it).") }
                }
            }, h)
        } catch (_: Exception) {
            opening = false
            main.post { onError("The camera could not be opened.") }
        }
    }

    private fun preview(d: CameraDevice, size: Size, h: Handler) {
        val st = view?.surfaceTexture ?: return
        st.setDefaultBufferSize(size.width, size.height)
        val surface = Surface(st)
        try {
            val req = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            @Suppress("DEPRECATION")
            d.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device !== d) { s.close(); return }
                    session = s
                    try { s.setRepeatingRequest(req.build(), null, h) } catch (_: Exception) {}
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { main.post { onError("The camera could not show a picture.") } }
            }, h)
        } catch (_: Exception) {}
        main.post { crop(size) }
    }

    /** Centre-crop: the sensor's landscape picture shown upright fills the view without stretching. */
    private fun crop(size: Size) {
        val v = view ?: return
        val vw = v.width.toFloat(); val vh = v.height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val pw = size.height.toFloat(); val ph = size.width.toFloat() // upright on a portrait screen
        val k = max(vw / pw, vh / ph)
        val m = Matrix()
        m.setScale(pw * k / vw, ph * k / vh, vw / 2, vh / 2)
        v.setTransform(m)
    }

    fun close() {
        gen++
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { device?.close() } catch (_: Exception) {}
        device = null
        // round 6 C-145: a camera still opening keeps its thread, so its onOpened runs and closes the device
        if (!opening) thread?.quitSafely()
        thread = null; handler = null
    }
}

/** Round 6 C-145: an opened camera is kept only while still wanted and no close() came after its open (pure; R60_R6Group3bTest). */
internal object CamGate {
    fun keep(wanted: Boolean, openedAt: Int, gen: Int): Boolean = wanted && openedAt == gen
}
