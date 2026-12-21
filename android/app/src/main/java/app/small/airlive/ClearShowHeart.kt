package app.small.airlive

import android.media.AudioAttributes
import android.media.SoundPool
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * 4.2 Show, fork C: G6 monitor mode, G7 day clock, G8 day replay, the G12 / G13 moments layer, the Heart now rows.
 * PRO LOOK: CLEAR tokens of the current theme only (read in composition, passed into the draw blocks), flat, Inter,
 * CLEAR motion tokens; motion only from real beats, touch, a replay the user starts, or a moment the band caused.
 */

private fun clockWords(min: Int): String = Fmt.clock(min.coerceIn(0, 1439))

/** The zone's token (zone 0 = text2: no zone colour below zone 1). */
private fun zoneColor(c: AirColors, z: Int): Color = if (z in 1..5) c.z[z - 1] else c.text2

// ---------------------------------------------------------------- G6 Monitor mode

@Composable
fun ShowMonitor(s: UiState) {
    val beats = LocalBeats.current
    val real = beats === Band.feed
    val live = heartLive(s)
    val bpm = s.bpm?.takeIf { live }
    val z = s.zones
    val zn = if (bpm != null && z != null) z.zoneOf(bpm) else null
    val rrMs = s.rrMs?.takeIf { live }
    val inspect = LocalInspectionMode.current
    // the band's beats sit on a clock started here (renders use the sample beats at the still frame's moment)
    val t0 = remember { System.nanoTime() }
    DisposableEffect(real) { if (real && !inspect) Band.clockStartNanos = t0; onDispose {} }
    val info = InfoText(
        what = "A monitor-style screen for your live heart rate: a sweeping trace with one blip for each beat your band reports.",
        how = "Each blip is placed at a beat the band reported, spaced by its measured beat-to-beat interval; the trace sweeps 4 seconds across the screen while beats arrive and lies flat without them." +
            (bpm?.let { " Now: ${Fmt.bpm(it)}" + (rrMs?.let { r -> ", the last beat interval $r ms" } ?: "") + "." } ?: ""),
        from = "Heart rate and beat timing: your band over Bluetooth. The blip's outline: drawn by Air Live, the same for every beat.",
        good = "This is not an ECG. The band does not record your heart's electrical signal, so the shape of the trace says nothing about your heart's rhythm or health.",
    )
    val driven = listOf(
        Triple("Heart rate", "Your band, live", bpm?.let { Fmt.bpm(it) } ?: "No reading"),
        Triple("Beat interval", if (rrMs != null) "Your band's beat-to-beat timing" else "From the heart rate (no beat timing sent)", rrMs?.let { "$it ms" } ?: HeartRate.beatMs(bpm)?.let { "$it ms" } ?: "–"),
        Triple("Zone", ZoneFrom.monitorRow(z), if (zn != null) (if (zn in 1..5) "Zone $zn · ${ZONE_WORDS[zn]}" else ZONE_WORDS[0]) else "–"),
    )
    val c = air
    ShowFrame(
        "monitor", info, driven,
        notes = listOf("The trace's shape is drawn from your heart rate and beat timing; it is not an ECG.", "A beep on each beat plays with Sound in Show on, only while this screen is open."),
        stageH = 460.dp,
        stageLabel = if (bpm != null) "Monitor: ${Fmt.bpm(bpm)}, a blip on each beat. Not an ECG." else "Monitor: no reading, a flat line.",
    ) { env ->
        val agesBuf = remember { FloatArray(32) }
        val beatT = remember { FloatArray(32) }
        fun beatClock(): Float = if (real && !inspect) (System.nanoTime() - Band.clockStartNanos) / 1e9f else env.time()
        // the beep on each real beat (Sound in Show), on the same clock as the trace
        if (env.sound && live && !inspect) MonitorBeeps(beats) { beatClock() }
        CappedScale(1.3f) { Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                T("Heart rate", AirType.label, color = c.text2)
                Spacer(Modifier.weight(1f))
                T("Drawn from your beats · not an ECG", AirType.secondary, color = c.text2)
            }
            Canvas(Modifier.fillMaxWidth().height(230.dp).padding(horizontal = 8.dp)) {
                drawMonitorGrid(c.grid)
                // the sweep moves only while beats arrive (and Motion in Show is on); without beats the line lies flat
                if (env.motion && live) env.time()
                val bt = beatClock()
                val n = if (live) beats.ages(bt, agesBuf) else 0
                for (i in 0 until n) beatT[i] = bt - agesBuf[i]
                val rr = beats.rr(bt).takeIf { it > 0f } ?: bpm?.takeIf { HeartRate.plausible(it) }?.let { 60f / it } ?: 1f
                if (n == 0) drawLine(c.good, Offset(0f, size.height * 0.62f), Offset(size.width, size.height * 0.62f), 2.2f * density)
                else drawTrace(bt, beatT, n, rr, c.good)
            }
            Spacer(Modifier.weight(1f))
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    T(bpm?.toString() ?: "–", AirType.hero, color = if (bpm != null) c.text else c.text2)
                    Spacer(Modifier.width(6.dp))
                    T("bpm", AirType.unit, Modifier.padding(bottom = 14.dp), c.text2)
                }
                if (zn != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    if (zn in 1..5) { Box(Modifier.size(12.dp).clip(CircleShape).background(zoneColor(c, zn))); Spacer(Modifier.width(8.dp)) }
                    T(if (zn in 1..5) "Zone $zn · ${ZONE_WORDS[zn]}" else ZONE_WORDS[0], AirType.bodyStrong, color = c.text)
                }
                val iv = rrMs ?: HeartRate.beatMs(bpm) // C-26: never a divide by 0
                T((if (bpm == null) (if (s.connected) "Linked; no reading yet" else "No reading · band not connected") else "From your band, live") +
                    (if (bpm != null && iv != null) " · $iv ms a beat" else ""), AirType.secondary, color = c.text2)
            }
        } }
    }
}

/** The monitor's grid: 1 dp lines every 0.2 s across and five rows down. */
private fun DrawScope.drawMonitorGrid(col: Color) {
    val cols = (MonitorWave.SPAN / 0.2f).toInt()
    for (i in 0..cols) { val x = size.width * i / cols; drawLine(col, Offset(x, 0f), Offset(x, size.height), density) }
    for (j in 0..5) { val y = size.height * j / 5; drawLine(col, Offset(0f, y), Offset(size.width, y), density) }
}

/** The sweep: one flat line, columns 2 dp apart, the gap ahead of the write head left empty, a dot at the head. */
private fun DrawScope.drawTrace(bt: Float, beats: FloatArray, n: Int, rr: Float, col: Color) {
    val head = MonitorWave.head(bt)
    val mid = size.height * 0.62f
    val amp = size.height * 0.5f
    val step = 2f * density
    val cols = (size.width / step).toInt().coerceAtLeast(2)
    var px = Float.NaN; var py = 0f
    val w = 2.2f * density
    for (i in 0..cols) {
        val f = i / cols.toFloat()
        if (MonitorWave.erased(f, head)) { px = Float.NaN; continue }
        val v = MonitorWave.value(bt - MonitorWave.ageAt(f, head), beats, n, rr)
        val x = f * size.width
        val y = mid - v * amp
        if (!px.isNaN() && x > px) drawLine(col, Offset(px, py), Offset(x, y), w, StrokeCap.Round)
        px = x; py = y
    }
    drawCircle(col, 3.5f * density, Offset(head * size.width, mid - MonitorWave.value(bt, beats, n, rr) * amp))
}

/** A beep for each new beat while this is composed (a small SoundPool of its own, released on leaving). */
@Composable
private fun MonitorBeeps(beats: BeatFeed, clock: () -> Float) {
    val ctx = LocalContext.current
    val started = rememberStarted() // C-12: silent (and the loop gone) once the app leaves the screen
    DisposableEffect(beats, started) {
        if (!started) return@DisposableEffect onDispose {}
        val pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        ).build()
        val id = pool.load(File(ctx.cacheDir, "monitor-beep.wav").apply { writeBytes(Sonic.wav(MonitorWave.beep())) }.path, 1)
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        var heard = -1L
        val loop = object : Runnable {
            override fun run() {
                val n = beats.count(clock())
                if (heard in 0 until n) try { pool.play(id, 0.6f, 0.6f, 1, 0, 1f) } catch (_: Exception) {}
                heard = n
                h.postDelayed(this, 15L)
            }
        }
        h.post(loop)
        onDispose { h.removeCallbacks(loop); pool.release() }
    }
}

/** C-23: the day clock's fixed rings and hour words (not made again each frame). */
private val CLOCK_RINGS = floatArrayOf(1.0f, 0.80f, 0.60f)
private val CLOCK_HOURS = listOf(0 to "00", 6 to "06", 12 to "12", 18 to "18")

// ---------------------------------------------------------------- G7 Day clock

@Composable
fun ShowDayClock(s: UiState) {
    val clock = LocalClock.current
    val nav = LocalNav.current
    val nowMs = clock.millis()
    val m = remember(s.heartStamp, s.history, nowMs / 60_000) { DayModels.of(s, nowMs, clock.zone) }
    val hours = remember(m) { m.hours() }
    val fives = remember(m) { m.fives() }
    val range = remember(m) { m.range() }
    val asleep = m.sleep.filter { it.stage != 0 }.sumOf { it.len }
    val bpm = s.bpm?.takeIf { heartLive(s) }
    val info = InfoText(
        what = "Today round a 24-hour clock face, midnight at the top: heart rate on the outer ring, steps by the hour in the middle, last night's sleep inside, the hand at now.",
        how = "Heart rate: the mean of each 5 minutes in its zone colour, longer for higher (${range?.let { "${it.first} to ${it.second} bpm today" } ?: "no readings yet"}). Steps: each hour's steps, longest for the day's busiest hour (${Fmt.count(hours.maxOrNull() ?: 0)}). Sleep: the band's stages of last night.",
        from = "Your band: heart rate minute by minute (synced through Health Connect, and live while linked to Air Live), steps and sleep through Health Connect.",
        good = "Tap a ring to open its screen.",
    )
    val driven = listOf(
        Triple("Heart rate", "Your band, minute by minute", if (m.hasHeart) "${Fmt.count(m.heartMinutes)} minutes with a reading" else "None yet today"),
        Triple("Steps", "Your band, by the hour", m.stepsTotal?.let { "${Fmt.count(it)} so far" } ?: if (m.hasSteps) "${Fmt.count(m.stepsAt(m.nowMin))} so far" else "None yet today"),
        Triple("Sleep", "Your band, last night", if (m.sleep.isEmpty()) "Not synced yet" else Fmt.dur(asleep) + " asleep"),
    )
    val talk = "Day clock at ${clockWords(m.nowMin)}. " + (if (m.empty) "No data yet today." else
        "Heart rate ${range?.let { "${it.first} to ${it.second} bpm" } ?: "not yet"}; ${Fmt.count(m.stepsAt(m.nowMin))} steps; sleep ${if (m.sleep.isEmpty()) "not synced" else Fmt.dur(asleep)}.")
    val c = air
    val stageCols = listOf(c.awake, c.rem, c.core, c.deep, c.core)
    ShowFrame("clock", info, driven, notes = listOf("The face is filled from midnight to now; the rest of today is still to come."), stageLabel = talk, controls = {
        Legend(listOf(c.z[2] to "Heart rate, zone colour", c.series to "Steps by hour", c.deep to "Sleep stages"))
    }) { env ->
        val tm = rememberTextMeasurer(cacheSize = 32)
        val small = AirType.secondary.copy(color = c.text2)
        val big = AirType.numL.copy(color = c.text)
        val sub = AirType.label.copy(color = c.text2)
        // C-23: the styles the centre tries (made once) and the draw-in's end (after it the clock reads no frame time)
        val tries = remember(c) { listOf(big, AirType.titleL.copy(color = c.text), sub.copy(color = c.text)) }
        val grown = remember { booleanArrayOf(false) }
        CappedScale(1.3f) { Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { p ->
                    val ce = Offset(size.width / 2f, size.height / 2f)
                    val r = min(size.width, size.height) / 2f * 0.84f
                    val d = (p - ce).getDistance() / r
                    when {
                        d > 0.78f && d <= 1.02f -> nav.open("live")
                        d > 0.58f -> nav.open("steps")
                        d > 0.42f -> nav.open("night")
                    }
                }
            },
        ) {
            val ce = Offset(size.width / 2f, size.height / 2f)
            val r = min(size.width, size.height) / 2f * 0.84f
            // one draw-in on open (Motion in Show on, 600 ms, decelerate); the still frame is the whole day so far
            val grow = if (env.motion && !grown[0]) Motion.decelerate.transform((env.time() / 0.6f).coerceIn(0f, 1f)) else 1f
            if (grow >= 1f) grown[0] = true
            val upto = (m.nowMin * grow).toInt()
            fun ang(min: Float) = (min / 1440f * 360f - 90f) * (PI / 180f).toFloat()
            fun at(min: Float, rr: Float) = Offset(ce.x + cos(ang(min)) * rr, ce.y + sin(ang(min)) * rr)
            // the face: midnight to now on surface2, the rest of today left plain, 1 dp gridlines at each ring's base
            drawArc(c.surface2, -90f, m.nowMin / 1440f * 360f, true, topLeft = Offset(ce.x - r, ce.y - r), size = Size(2 * r, 2 * r))
            for (k in CLOCK_RINGS) drawCircle(c.grid, r * k, ce, style = Stroke(density))
            for (h in 0 until 24) {
                val major = h % 6 == 0
                drawLine(if (major) c.text2 else c.divider, at(h * 60f, r * (if (major) 0.35f else 0.38f)), at(h * 60f, r * 0.41f), (if (major) 1.5f else 1f) * density)
            }
            for ((h, word) in CLOCK_HOURS) {
                val l = tm.measure(word, small)
                val p = at(h * 60f, r * 1.09f)
                drawText(l, topLeft = Offset(p.x - l.size.width / 2f, p.y - l.size.height / 2f))
            }
            // heart rate: 5-minute means in the zone tokens, longer for higher
            val (lo, hi) = range ?: (0 to 1)
            val zs = s.zones
            for (b in 0 until 288) {
                val v = fives[b]
                if (v <= 0 || b * 5 > upto) continue
                val k = if (hi > lo) (v - lo).toFloat() / (hi - lo) else 0.5f
                val zz = zs?.zoneOf(v) ?: trailIndex(null, v)
                drawLine(if (zz in 1..5) c.z[zz - 1] else c.seriesPrev, at(b * 5f + 2.5f, r * 0.81f), at(b * 5f + 2.5f, r * (0.82f + 0.17f * k)), 2.4f * density, StrokeCap.Butt)
            }
            // steps by the hour
            val top = (hours.maxOrNull() ?: 0).coerceAtLeast(1)
            for (h in 0 until 24) {
                val v = hours[h]
                if (v <= 0 || h * 60 > upto) continue
                val k = v.toFloat() / top
                drawLine(c.series, at(h * 60f + 30f, r * 0.61f), at(h * 60f + 30f, r * (0.62f + 0.15f * k)), (2 * PI.toFloat() * r * 0.6f / 24f) * 0.6f, StrokeCap.Butt)
            }
            // last night (the part before midnight wraps round the face)
            val sw = r * 0.075f
            for (a in m.sleep) {
                val from = ((a.from % 1440) + 1440) % 1440
                drawArc(stageCols[a.stage], from / 1440f * 360f - 90f, a.len / 1440f * 360f, false,
                    topLeft = Offset(ce.x - r * 0.5f, ce.y - r * 0.5f), size = Size(r, r), style = Stroke(sw))
            }
            // the hand at now and the centre: the time and the live heart rate
            drawLine(c.text, at(m.nowMin.toFloat(), r * 0.34f), at(m.nowMin.toFloat(), r), 2f * density, StrokeCap.Round)
            drawCircle(c.surface, r * 0.33f, ce)
            drawCircle(c.divider, r * 0.33f, ce, style = Stroke(density))
            // the time at the largest size that fits inside the centre (clear of the hour ticks)
            val l1 = tries
                .map { tm.measure(clockWords(m.nowMin), it) }.let { ls -> ls.firstOrNull { it.size.width <= r * 0.56f } ?: ls.last() }
            val l2 = tm.measure(bpm?.let { Fmt.bpm(it) } ?: if (m.empty) "No data yet" else "Now", sub)
            drawText(l1, topLeft = Offset(ce.x - l1.size.width / 2f, ce.y - l1.size.height * 0.75f))
            drawText(l2, topLeft = Offset(ce.x - l2.size.width / 2f, ce.y + l1.size.height * 0.25f))
        } }
    }
}

// ---------------------------------------------------------------- G8 Day replay

/** Where a still replay frame stands (0..1 of the day so far) for renders; null = the end (now, the final values). */
internal val LocalReplayAt = staticCompositionLocalOf<Float?> { null }

@Composable
fun ShowReplay(s: UiState) {
    val clock = LocalClock.current
    val nowMs = clock.millis()
    val m = remember(s.heartStamp, s.history, nowMs / 60_000) { DayModels.of(s, nowMs, clock.zone) }
    val range = remember(m) { m.range() }
    val zs = s.zones
    val fixed = LocalReplayAt.current
    // the replay runs only when started (15 s, then it holds at now); a drag stops it at any moment
    val play = remember { Animatable(fixed ?: 1f) }
    val pin = remember { mutableFloatStateOf(-1f) }
    var playing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val info = InfoText(
        what = "Today from midnight to now, played in 15 seconds when you start it: the time, your heart rate and its zone, and your steps so far at each moment.",
        how = "The heart rate shown is the band's reading for that minute (or the nearest within 5 minutes); steps are added up minute by minute (the band's minutes, or its 10-minute blocks spread evenly across each block).",
        from = "Your band: heart rate minute by minute, steps through Health Connect.",
        good = "Drag across the picture to stop at any moment of the day.",
    )
    val driven = listOf(
        Triple("Heart rate", "Your band, minute by minute", if (m.hasHeart) "${Fmt.count(m.heartMinutes)} minutes" + (range?.let { " · ${Fmt.range(it.first, it.second)} bpm" } ?: "") else "None yet today"),
        Triple("Steps", "Your band", if (m.hasSteps) "${Fmt.count(m.stepsAt(m.nowMin))} so far" else "None yet today"),
        Triple("Replay", "00:00 to now in 15 seconds", "${clockWords(0)}–${clockWords(m.nowMin)}"),
    )
    val c = air
    ShowFrame(
        "replay", info, driven,
        stageLabel = if (m.empty) "Day replay: nothing to replay yet today." else "Day replay of today, 00:00 to ${clockWords(m.nowMin)}. Drag to move through the day.",
        controls = {
            if (m.empty) Note("Nothing to replay yet: today's heart rate and steps fill this as the band syncs.")
            else {
                if (LocalLook.current.showMotion && !LocalStill.current && !LocalLook.current.lite) {
                    TonalButton(if (playing) "Playing…" else "Play the day", Icons.Rounded.PlayArrow) {
                        pin.floatValue = -1f
                        playing = true
                        scope.launch { play.snapTo(0f); play.animateTo(1f, tween(15_000, easing = LinearEasing)); playing = false }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Note("Drag across the picture to move through the day.")
            }
        },
    ) { env ->
        val tm = rememberTextMeasurer(cacheSize = 64)
        val timeS = AirType.numXL.copy(color = c.text)
        val bpmS = AirType.numXL.copy(color = c.text)
        val unitS = AirType.unit.copy(color = c.text2)
        val small = AirType.secondary.copy(color = c.text2)
        val bodyS = AirType.bodyStrong.copy(color = c.text)
        val path = remember { Path() }
        val (lo, hi) = range ?: (50 to 120)
        val ticks = remember(lo, hi) { niceTicks(lo - 5.0, hi + 5.0, 4) }
        CappedScale(1.3f) { Canvas(
            Modifier.fillMaxSize().pointerInput(m) {
                detectHorizontalDragGestures(onDragStart = { p -> scope.launch { play.stop() }; playing = false; pin.floatValue = (p.x / size.width).coerceIn(0f, 1f) }) { ch, _ ->
                    pin.floatValue = (ch.position.x / size.width).coerceIn(0f, 1f); ch.consume()
                }
            }.pointerInput(m) { detectTapGestures { p -> scope.launch { play.stop() }; playing = false; pin.floatValue = (p.x / size.width).coerceIn(0f, 1f) } },
        ) {
            val f = if (pin.floatValue >= 0f) pin.floatValue else play.value
            val minute = m.minuteAt(f)
            val v = m.bpmAt(minute)
            val zn = if (v != null) (zs?.zoneOf(v) ?: trailIndex(null, v)) else -1
            val zc = if (zn >= 0) zoneColor(c, zn) else c.text2
            val pad = 20f * density
            // the readout: the time and the heart rate with its zone
            val lt = tm.measure(clockWords(minute), timeS)
            drawText(lt, topLeft = Offset(pad, pad))
            val lb = tm.measure(v?.toString() ?: "–", if (v != null) bpmS else bpmS.copy(color = c.text2))
            val lu = tm.measure("bpm", unitS)
            drawText(lu, topLeft = Offset(size.width - pad - lu.size.width, pad + lb.size.height - lu.size.height * 1.15f))
            drawText(lb, topLeft = Offset(size.width - pad - lu.size.width - 6f * density - lb.size.width, pad))
            val lz = tm.measure(when { zn in 1..5 -> "Zone $zn · ${ZONE_WORDS[zn]}"; zn == 0 -> ZONE_WORDS[0]; else -> "No reading" }, small)
            val zx = size.width - pad - lz.size.width
            val zy = pad + lb.size.height + 2f * density
            drawText(lz, topLeft = Offset(zx, zy))
            if (zn in 1..5) drawCircle(zc, 6f * density, Offset(zx - 12f * density, zy + lz.size.height / 2f))
            // the day's heart rate (CLEAR chart anatomy: unit above the y axis, round ticks, 1 dp gridlines, gaps stay gaps)
            val lUnit = tm.measure("bpm", small)
            val cT = zy + lz.size.height + 20f * density
            drawText(lUnit, topLeft = Offset(pad, cT))
            val pT = cT + lUnit.size.height + 6f * density
            val pH = size.height * 0.34f
            val axisW = ticks.maxOf { tm.measure(Fmt.num(it), small).size.width }.toFloat() + 8f * density
            val pL = pad + axisW
            val pW = size.width - pad - pL
            val yLo = ticks.first().toFloat(); val yHi = ticks.last().toFloat().let { if (it <= yLo) yLo + 1 else it }
            fun x(min: Int) = pL + pW * min / 1440f
            fun y(b: Float) = pT + pH - (b - yLo) / (yHi - yLo) * pH
            for (tk in ticks) {
                val yy = y(tk.toFloat())
                drawLine(c.grid, Offset(pL, yy), Offset(pL + pW, yy), density)
                val l = tm.measure(Fmt.num(tk), small)
                drawText(l, topLeft = Offset(pL - 8f * density - l.size.width, yy - l.size.height / 2f))
            }
            // the played part of the day: a flat tint of the zone token
            drawRect(zc.copy(alpha = 0.12f), Offset(pL, pT), Size(x(minute) - pL, pH))
            path.reset()
            var open = false
            for (b in 0 until 288) {
                var sum = 0; var n = 0
                for (mm in b * 5 until min(m.nowMin, b * 5 + 5)) if (m.bpm[mm] > 0) { sum += m.bpm[mm]; n++ }
                if (n == 0) { open = false; continue }
                val px = x(b * 5 + 2); val py = y(sum.toFloat() / n)
                if (open) path.lineTo(px, py) else path.moveTo(px, py)
                open = true
            }
            drawPath(path, c.series, style = Stroke(2f * density))
            // the guide and the dot at the moment shown
            drawLine(c.text2, Offset(x(minute), pT), Offset(x(minute), pT + pH), density)
            if (v != null) { drawCircle(c.surface, 6f * density, Offset(x(minute), y(v.toFloat()))); drawCircle(c.series, 4.5f * density, Offset(x(minute), y(v.toFloat()))) }
            for ((h, w) in listOf(0 to "00", 6 to "06", 12 to "12", 18 to "18", 24 to "24")) {
                val l = tm.measure(w, small)
                drawText(l, topLeft = Offset((x(h * 60) - l.size.width / 2f).coerceIn(pL, size.width - pad - l.size.width), pT + pH + 6f * density))
            }
            // the steps so far, with a small clock whose hand is at the moment shown
            val bT = pT + pH + 40f * density
            val rC = min(size.height - bT - pad, size.width * 0.16f).coerceAtLeast(10f * density)
            val cc = Offset(pad + rC, bT + rC)
            drawCircle(c.surface2, rC, cc)
            drawArc(c.series.copy(alpha = 0.35f), -90f, minute / 1440f * 360f, true, topLeft = Offset(cc.x - rC, cc.y - rC), size = Size(2 * rC, 2 * rC))
            val a = (minute / 1440f * 360f - 90f) * (PI / 180f).toFloat()
            drawLine(c.text, cc, Offset(cc.x + cos(a) * rC * 0.92f, cc.y + sin(a) * rC * 0.92f), 2f * density, StrokeCap.Round)
            val ls = tm.measure("${Fmt.count(m.stepsAt(minute))} steps", bodyS)
            val lsub = tm.measure("by ${clockWords(minute)}", small)
            val tx = cc.x + rC + 16f * density
            drawText(ls, topLeft = Offset(tx, cc.y - ls.size.height))
            drawText(lsub, topLeft = Offset(tx, cc.y + 2f * density))
            if (m.empty) {
                val le = tm.measure("Nothing to replay yet today", bodyS)
                drawText(le, topLeft = Offset((size.width - le.size.width) / 2f, pT + pH / 2f - le.size.height / 2f))
            }
        } }
    }
}

// ---------------------------------------------------------------- G12 / G13 the moments layer

/** A fixed moment of the overlay, in ms from its start (0..its total) for renders and the demo; null = play it. */
internal val LocalMomentMs = staticCompositionLocalOf<Float?> { null }

/**
 * The moment's timeline: drawn in over 300 ms (decelerate), held, out over 250 ms. 1.6 s in all; the top zone's tunnel
 * 2 s (a 1.5 s run, then the edge frame holds), back to rest's calm sea 3.2 s (it moves slowly).
 */
internal object MomentTime {
    const val IN = 300f
    const val OUT = 250f
    const val TOTAL = 1_600f
    fun total(kind: MomentKind): Float = when (kind) {
        MomentKind.TOP_ZONE -> 2_000f
        MomentKind.REST -> CalmSea.TOTAL
        else -> TOTAL
    }
    /** How far it has drawn in (0..1, decelerate). */
    fun drawn(ms: Float): Float = Motion.decelerate.transform((ms / IN).coerceIn(0f, 1f))
    /** How visible it is (1 until the last 250 ms of [total], then down to 0). */
    fun shown(ms: Float, total: Float = TOTAL): Float = 1f - ((ms - (total - OUT)) / OUT).coerceIn(0f, 1f)
}

/**
 * G12 / G13: the moment overlay at the app's root, no touch handling, only while Zone and record moments is on (off by
 * default). Top zone: a warp tunnel of thin speed lines in the zone token rushing out from a point above the middle, ending
 * in a thin frame round the screen's edge (WarpTunnel); back to rest: a calm sea of slow swells along the foot of the
 * screen (CalmSea); a zone change: one line sweeping up or down; a goal or a personal best: the tag's ring draws closed,
 * then a burst of thin rays leaves it (WinBurst). Each has its tag ("Zone 4 · Threshold · 152 bpm", "Personal best ·
 * 12,210 steps") wiping in like a lower third; REDLINE's is a slanted plate with a livery bar in the zone colour.
 * Animations off or lite: no motion, a still frame held for the moment (the edge frame, the sea at rest, the closed ring).
 */
@Composable
fun BoxScope.MomentsLayer(s: UiState) {
    val m = s.moment ?: return
    val look = LocalLook.current
    if (!look.moments) return
    val fixed = LocalMomentMs.current
    val clock = LocalClock.current
    val still = LocalStill.current || look.lite || LocalInspectionMode.current
    // a still pose (animations off, lite, renders without a fixed time): no tunnel, no burst, the sea standing still
    val pose = still && fixed == null
    val total = MomentTime.total(m.kind)
    var shown by remember(m.n) { mutableStateOf(fixed != null || (clock.millis() - m.at) in -2_000L..3_000L) }
    val t = remember(m.n) { Animatable(fixed ?: if (still) 800f else 0f) }
    LaunchedEffect(m.n) {
        if (!shown || fixed != null) return@LaunchedEffect
        if (still) kotlinx.coroutines.delay(total.toLong()) else t.animateTo(total, tween(total.toInt(), easing = LinearEasing))
        shown = false
    }
    if (!shown) return
    val c = air
    val rl = LookNow.redline
    val zc = if (m.zone in 1..5) c.z[m.zone - 1] else c.accent
    val isTag = m.kind == MomentKind.GOAL || m.kind == MomentKind.RECORD
    if (!isTag) Canvas(Modifier.matchParentSize().clearAndSetSemantics { }) {
        val ms = t.value
        val d = MomentTime.drawn(ms)
        val a = MomentTime.shown(ms, total)
        when (m.kind) {
            MomentKind.TOP_ZONE -> if (pose) drawRays(d, a, zc) else drawWarp(ms, a, zc, c.bg)
            MomentKind.REST -> drawSea(if (pose) CalmSea.RISE + 900f else ms, c.good, c.bg)
            else -> drawSweep(d, a, zc, up = m.kind == MomentKind.ZONE_UP)
        }
    }
    // the tag: a lower third that wipes in from its left edge (REDLINE: a slanted plate with a livery bar)
    val bar = when { isTag -> c.accent; m.kind == MomentKind.REST -> c.good; else -> zc }
    Box(
        Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = Space.side, end = Space.side, bottom = 96.dp)
            .graphicsLayer { alpha = MomentTime.shown(t.value, total) }
            .drawWithWipe { MomentTime.drawn(t.value) }
            .background(c.surface2, if (rl) LeanShape(0.25f, 10f) else Radius.sm)
            .then(if (rl) Modifier.drawBehind { drawPath(liveryBar(size.width, size.height, 6f * density, min(size.height * 0.25f, 10f * density)), bar) } else Modifier)
            .padding(start = if (rl) 24.dp else 16.dp, end = if (rl) 22.dp else 16.dp, top = 12.dp, bottom = 12.dp)
            .widthIn(max = 360.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = m.words },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                isTag -> {
                    val ring = c.accent
                    val track = c.divider
                    val record = m.kind == MomentKind.RECORD
                    Box(Modifier.size(24.dp).drawBehind {
                        val sw = 2.5f * density
                        val ms = t.value
                        // G13: the burst leaves the ring once it has drawn closed (behind the words, out past the tag)
                        if (!pose) {
                            val ce = center
                            val r = size.minDimension / 2f
                            WinBurst.ring(ms, r, density)?.let { (rr, ra) -> drawCircle(ring.copy(alpha = ra), rr, ce, style = Stroke(1.5f * density)) }
                            for (l in WinBurst.lines(ms, ce.x, ce.y, r, density, record)) {
                                drawLine(ring.copy(alpha = l.alpha), Offset(l.x0, l.y0), Offset(l.x1, l.y1), l.widthDp * density, cap = StrokeCap.Round)
                            }
                        }
                        drawCircle(track, size.minDimension / 2f - sw / 2f, style = Stroke(sw))
                        drawArc(ring, -90f, 360f * MomentTime.drawn(ms), false, topLeft = Offset(sw / 2f, sw / 2f), size = Size(size.width - sw, size.height - sw), style = Stroke(sw, cap = StrokeCap.Round))
                    })
                    Spacer(Modifier.width(12.dp))
                }
                m.zone in 1..5 && !rl -> { Box(Modifier.size(12.dp).clip(CircleShape).background(zc)); Spacer(Modifier.width(10.dp)) }
            }
            T(m.words, AirType.titleS)
        }
    }
}

/** REDLINE's livery bar: a slanted strip [bw] px wide down the plate's left edge (the plate's top edge is pushed right by [o]). */
private fun liveryBar(w: Float, h: Float, bw: Float, o: Float): Path = Path().apply {
    val oo = min(o, w / 3f)
    moveTo(oo, 0f); lineTo(oo + bw, 0f); lineTo(bw, h); lineTo(0f, h); close()
}

/**
 * Clips its content to the part wiped in so far ([progress] 0..1, read in the draw phase only). Only the right side is
 * cut: the burst may reach out past the tag's other edges.
 */
private fun Modifier.drawWithWipe(progress: () -> Float): Modifier =
    drawWithContent {
        val big = size.height * 4f + size.width
        clipRect(left = -big, top = -big, right = size.width * progress(), bottom = size.height + big) { this@drawWithContent.drawContent() }
    }

/**
 * G12 top zone, moving: the warp tunnel (WarpTunnel) in the zone token, then the edge frame drawing in as the lines go.
 * [a] = the moment's fade at its end.
 */
private fun DrawScope.drawWarp(ms: Float, a: Float, col: Color, ground: Color) {
    val w = size.width; val h = size.height
    val vx = WarpTunnel.VX * w; val vy = WarpTunnel.VY * h
    val veil = WarpTunnel.veil(ms) * a
    if (veil > 0.01f) {
        val cl = WarpTunnel.CLEAR_R * 1.5f
        drawRect(Brush.radialGradient(0f to ground.copy(alpha = 0f), cl to ground.copy(alpha = 0f), 1f to ground.copy(alpha = veil), center = Offset(vx, vy), radius = WarpTunnel.reach(w, h)))
    }
    for ((sc, fa) in WarpTunnel.frames(ms)) {
        drawRect(col.copy(alpha = fa * a), Offset(vx * (1f - sc), vy * (1f - sc)), Size(w * sc, h * sc), style = Stroke(1.25f * density))
    }
    for (l in WarpTunnel.lines(ms, w, h)) {
        drawLine(col.copy(alpha = l.alpha * a), Offset(l.x0, l.y0), Offset(l.x1, l.y1), l.widthDp * density, cap = StrokeCap.Round)
    }
    val land = WarpTunnel.landing(ms)
    if (land > 0f) drawRays(land, a, col)
}

/** G12 back to rest: the calm sea (CalmSea) at [ms] over a calm field of the ground, the nearest swell with a faint fill below it. */
private fun DrawScope.drawSea(ms: Float, col: Color, ground: Color) {
    val w = size.width; val h = size.height
    val step = 6f * density
    val veil = CalmSea.veil(ms)
    if (veil > 0.01f) {
        val water = Path()
        var vx = 0f
        water.moveTo(0f, CalmSea.y(0, 0f, ms, w, h, density))
        while (vx < w) { vx = min(w, vx + step); water.lineTo(vx, CalmSea.y(0, vx, ms, w, h, density)) }
        water.lineTo(w, h); water.lineTo(0f, h); water.close()
        val top = CalmSea.base(0, h)
        drawPath(water, Brush.verticalGradient(0f to ground.copy(alpha = veil * 0.6f), 1f to ground.copy(alpha = veil), startY = top, endY = h))
    }
    for (row in 0 until CalmSea.ROWS) {
        val a = CalmSea.alpha(row, ms)
        if (a <= 0.01f) continue
        val p = Path()
        var x = 0f
        p.moveTo(0f, CalmSea.y(row, 0f, ms, w, h, density))
        while (x < w) { x = min(w, x + step); p.lineTo(x, CalmSea.y(row, x, ms, w, h, density)) }
        if (row == CalmSea.ROWS - 1) {
            val fill = Path().apply { addPath(p); lineTo(w, h); lineTo(0f, h); close() }
            drawPath(fill, col.copy(alpha = 0.10f * a))
        }
        drawPath(p, col.copy(alpha = a), style = Stroke((1f + 0.25f * row) * density, cap = StrokeCap.Round))
    }
}

/** Top zone (still pose, and the tunnel's landing): a 3 dp frame in the zone token round the screen's edge. */
private fun DrawScope.drawRays(d: Float, a: Float, col: Color) {
    // top zone: a 3 dp frame in the zone token round the screen's edge, drawn out from the middle of each side
    val sw = 3f * density
    val w = size.width; val h = size.height
    val c = col.copy(alpha = a)
    val hx = w / 2f * d; val hy = h / 2f * d
    drawLine(c, Offset(w / 2f - hx, sw / 2f), Offset(w / 2f + hx, sw / 2f), sw)
    drawLine(c, Offset(w / 2f - hx, h - sw / 2f), Offset(w / 2f + hx, h - sw / 2f), sw)
    drawLine(c, Offset(sw / 2f, h / 2f - hy), Offset(sw / 2f, h / 2f + hy), sw)
    drawLine(c, Offset(w - sw / 2f, h / 2f - hy), Offset(w - sw / 2f, h / 2f + hy), sw)
}

/** A zone change: a 2 dp line in the zone token sweeping up (zone up) or down (zone down) once; nothing covers the screen. */
private fun DrawScope.drawSweep(d: Float, a: Float, col: Color, up: Boolean) {
    val h = size.height * d
    val y = if (up) size.height - h else h
    drawLine(col.copy(alpha = a), Offset(0f, y), Offset(size.width, y), 2f * density)
}

// ---------------------------------------------------------------- the rows on Heart now

/** G6 / G7 / G8 on Heart now (IA.md `live` later rows): each opens its Show screen. */
@Composable
fun HeartNowShowRows(s: UiState) {
    val nav = LocalNav.current
    Section("Show") {
        RowGroup {
            ListRow("Monitor mode", "A sweeping trace with a blip on each beat", Icons.Rounded.MonitorHeart, chevron = true) { nav.open("show:monitor") }
            Divider(56.dp)
            ListRow("Day clock", "Today round a 24-hour face", Icons.Rounded.Schedule, chevron = true) { nav.open("show:clock") }
            Divider(56.dp)
            ListRow("Day replay", "Today played in 15 seconds", Icons.Rounded.Replay, chevron = true) { nav.open("show:replay") }
        }
    }
}
