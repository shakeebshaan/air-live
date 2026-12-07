package app.small.airlive

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/*
 * Air Live 2.0: the effects and charts.
 * Every effect reads one shared clock only inside draw or graphicsLayer blocks, so the screen redraws each frame
 * without recomposing. Screen renders freeze the clock ([LocalFxTime]) to draw any frame off the phone.
 */

internal object P {
    val Bg = Color(0xFF04050A)
    val Ink = Color(0xFFF3F6FB)
    val Dim = Color(0xFF8C96A8)
    val Faint = Color(0xFF2C3342)
    val Heart = Color(0xFFFF3B5C)
    val Ice = Color(0xFF4DA8FF)
    val Calm = Color(0xFF3DF5C0)
    val Lime = Color(0xFFB8FF4D)
    val Amber = Color(0xFFFFB13D)
    val Violet = Color(0xFF9D7BFF)
    val Deep = Color(0xFF7458FF)
    val Cyan = Color(0xFF3DDCFF)
    val Pink = Color(0xFFFF6FD8)
}

internal fun txt(size: TextUnit, color: Color = P.Ink, weight: FontWeight = FontWeight.Normal, mono: Boolean = false, spacing: TextUnit = TextUnit.Unspecified) =
    TextStyle(color = color, fontSize = size, fontWeight = weight, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default, letterSpacing = spacing)

/** How hard the heart is working, by bpm alone. No age is known, so these are plain bands, not Fitbit's heart rate zones. */
internal data class Intensity(val label: String, val color: Color)

internal fun intensity(bpm: Int?): Intensity = when {
    bpm == null -> Intensity("NO SIGNAL", P.Dim)
    bpm < 70 -> Intensity("CALM", P.Ice)
    bpm < 100 -> Intensity("EASY", P.Calm)
    bpm < 130 -> Intensity("ACTIVE", P.Lime)
    bpm < 155 -> Intensity("HARD", P.Amber)
    else -> Intensity("MAX", P.Heart)
}

private val gaugeBands = listOf(40 to P.Ice, 70 to P.Calm, 100 to P.Lime, 130 to P.Amber, 155 to P.Heart, 200 to P.Heart)
internal val stageColors = mapOf(Kind.AWAKE to P.Heart, Kind.REM to P.Cyan, Kind.LIGHT to P.Violet, Kind.DEEP to P.Deep)
private val stageRow = mapOf(Kind.AWAKE to 0, Kind.REM to 1, Kind.LIGHT to 2, Kind.DEEP to 3)

// ---------------------------------------------------------------- clock, tilt, reveal

/** Set by the screen renders: every effect shows this second, so any frame (and a clip, frame by frame) draws off the phone. */
internal val LocalFxTime = staticCompositionLocalOf<Float?> { null }

/** Seconds since the screen opened, shared by every effect. */
internal val LocalClock = staticCompositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/** How far the phone is tilted from its resting pose, in degrees (x: left/right, y: towards/away). Only the look uses it. */
internal val LocalTilt = staticCompositionLocalOf<State<Offset>> { mutableStateOf(Offset.Zero) }

@Composable
internal fun fxClock(onSlow: () -> Unit = {}): State<Float> {
    val fixed = LocalFxTime.current
    if (fixed != null) return remember(fixed) { mutableFloatStateOf(fixed) }
    val t = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val budget = FrameBudget() // 3.0 auto-lite: frames too slow -> the heavier effects step down
        var told = false
        val start = withFrameNanos { it }
        while (true) withFrameNanos {
            t.floatValue = (it - start) / 1_000_000_000f
            if (budget.frame(it) && !told) { told = true; onSlow() }
        }
    }
    return t
}

internal fun ease(x: Float) = 1f - (1f - x.coerceIn(0f, 1f)).pow(3)

/** 0 to 1 (eased) as a chart first appears; with a frozen clock it follows that clock, so clip frames show it too. */
@Composable
internal fun reveal(delayMs: Int = 0, durMs: Int = 1100): Float {
    val fixed = LocalFxTime.current
    if (fixed != null) return ease((fixed * 1000f - delayMs) / durMs)
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(delayMs.toLong())
        a.animateTo(1f, tween(durMs, easing = LinearEasing))
    }
    return ease(a.value)
}

/** A heartbeat envelope (lub, then dub) at this bpm: 1 on the beat, falling to 0 before the next. */
internal fun beat(t: Float, bpm: Int?): Float {
    if (bpm == null || bpm !in 25..240) return 0f
    val p = (t * bpm / 60f) % 1f
    val lub = exp(-p * 9f)
    val dub = if (p > 0.16f) 0.55f * exp(-(p - 0.16f) * 11f) else 0f
    return (lub + dub).coerceAtMost(1f)
}

internal fun fract(x: Float) = x - floor(x)

internal fun Modifier.glass(radius: Dp = 22.dp, tint: Color = Color.White) = this
    .clip(RoundedCornerShape(radius))
    .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.085f), tint.copy(alpha = 0.03f))))
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.03f))), RoundedCornerShape(radius))

private fun DrawScope.label(tm: TextMeasurer, text: String, at: Offset, style: TextStyle, center: Boolean = false) {
    val l = tm.measure(text, style)
    drawText(l, topLeft = if (center) Offset(at.x - l.size.width / 2f, at.y - l.size.height / 2f) else at)
}

/** A rounded tooltip with [text], kept inside the chart. */
private fun DrawScope.tip(tm: TextMeasurer, text: String, x: Float, color: Color) {
    val l = tm.measure(text, txt(11.sp, P.Ink, FontWeight.SemiBold, mono = true))
    val pad = 7.dp.toPx()
    val w = l.size.width + pad * 2
    val h = l.size.height + pad * 1.4f
    val left = (x - w / 2).coerceIn(0f, size.width - w)
    drawRoundRect(Color(0xF0101522), Offset(left, 0f), Size(w, h), CornerRadius(8.dp.toPx()))
    drawRoundRect(color.copy(alpha = 0.7f), Offset(left, 0f), Size(w, h), CornerRadius(8.dp.toPx()), style = Stroke(1.dp.toPx()))
    drawText(l, topLeft = Offset(left + pad, pad * 0.7f))
}

/** Hold-and-drag (or tap) to read a chart: returns the finger's x, or null. */
private fun Modifier.scrub(onX: (Float?) -> Unit) = this
    .pointerInput(Unit) { detectTapGestures(onPress = { onX(it.x) }) }
    .pointerInput(Unit) { detectDragGesturesAfterLongPress(onDrag = { c, _ -> onX(c.position.x) }) }

// ---------------------------------------------------------------- the living background

/** Drifting light in the colour of the heart's intensity, breathing with each beat, and sparks that rise faster as it beats faster. */
@Composable
internal fun Aura(color: Color, bpm: Int?, modifier: Modifier) {
    val clock = LocalClock.current
    val tilt = LocalTilt.current
    val c by animateColorAsState(color, tween(1400), label = "aura")
    val rate = ((bpm ?: 60) / 70f).coerceIn(0.6f, 2.6f)
    Canvas(modifier) {
        val t = clock.value
        val w = size.width
        val h = size.height
        val tl = tilt.value
        drawRect(P.Bg)
        fun blob(col: Color, cx: Float, cy: Float, r: Float, a: Float) =
            drawCircle(Brush.radialGradient(listOf(col.copy(alpha = a), col.copy(alpha = 0f)), Offset(cx, cy), r), r, Offset(cx, cy))
        val b = beat(t, bpm)
        blob(c, w * (0.5f + 0.16f * sin(t * 0.21f)) + tl.x * 5f, h * (0.2f + 0.05f * cos(t * 0.17f)) + tl.y * 5f, w * (0.9f + 0.07f * b), 0.30f + 0.10f * b)
        blob(P.Violet, w * (0.12f + 0.1f * cos(t * 0.13f)) - tl.x * 4f, h * (0.62f + 0.08f * sin(t * 0.11f)) - tl.y * 4f, w * 0.78f, 0.17f)
        blob(P.Cyan, w * (0.92f + 0.07f * sin(t * 0.09f)) + tl.x * 2f, h * (0.88f + 0.05f * cos(t * 0.15f)), w * 0.7f, 0.11f)
        for (i in 0 until 48) {
            val seed = fract(sin(i * 12.9898f) * 43758.547f)
            val speed = 0.02f + 0.05f * fract(sin(i * 78.233f) * 12345.678f)
            val y = 1f - fract(seed * 7.3f + t * speed * rate)
            val x = fract(seed + 0.025f * sin(t * 0.5f + i))
            val twinkle = 0.35f + 0.65f * (0.5f + 0.5f * sin(t * 2.1f + i * 1.7f))
            drawCircle(
                (if (i % 3 == 0) c else Color.White).copy(alpha = 0.24f * twinkle),
                (1.1f + 1.8f * fract(seed * 3.1f)) * density,
                Offset(x * w + tl.x * 9f, y * h + tl.y * 9f),
            )
        }
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, P.Bg.copy(alpha = 0.8f)), startY = h * 0.6f, endY = h))
    }
}

// ---------------------------------------------------------------- the pulse reactor

/**
 * The live heart: a 40-200 bpm gauge in intensity colours with a sprung needle, three tilted orbits, a core that swells
 * on every beat and a shock ring per beat. Searching shows a radar sweep. The whole thing leans with the phone.
 */
@Composable
internal fun Reactor(bpm: Int?, live: Boolean, searching: Boolean, modifier: Modifier, zones: Zones? = null) {
    val clock = LocalClock.current
    val tilt = LocalTilt.current
    val tm = rememberTextMeasurer()
    val zone = heartLook(zones, if (live) bpm else null)
    // 3.0 A1: once age is known the gauge shows the wearer's own zones
    val bands = if (zones == null) gaugeBands else listOf(40 to zoneColors[0]) + zones.bounds.mapIndexed { i, b -> b.coerceIn(41, 199) to zoneColors[i + 1] } + listOf(200 to P.Heart)
    val col by animateColorAsState(if (live) zone.color else if (searching) P.Cyan else P.Faint, tween(900), label = "zone")
    val target = if (live && bpm != null) ((bpm - 40f) / 160f).coerceIn(0f, 1f) else 0f
    val frac by animateFloatAsState(target, spring(dampingRatio = 0.5f, stiffness = 55f), label = "needle")
    val shown by animateIntAsState(if (live) bpm ?: 0 else 0, tween(600), label = "bpm")
    val appear = reveal(durMs = 1500)
    Box(
        modifier.graphicsLayer {
            rotationX = -tilt.value.y * 0.7f
            rotationY = tilt.value.x * 0.7f
            cameraDistance = 14f * density
        },
        contentAlignment = androidx.compose.ui.BiasAlignment(0f, 0.08f), // the gauge centre sits at 54% of the height
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val t = clock.value
            val b = if (live) beat(t, bpm) else 0f
            val c = Offset(size.width / 2, size.height * 0.54f) // the gauge opens at the bottom: sit it a little low
            val r = min(size.width * 0.40f, size.height * 0.43f)
            val sw = 12.dp.toPx()
            val tl = Offset(c.x - r, c.y - r)
            val sz = Size(2 * r, 2 * r)
            val core = r * (0.6f + 0.08f * b) * appear
            if (core > 1f) drawCircle(Brush.radialGradient(listOf(col.copy(alpha = 0.6f), col.copy(alpha = 0.14f), Color.Transparent), c, core), core, c)
            if (live && bpm != null) {
                val p = (t * bpm / 60f) % 1f
                drawCircle(col.copy(alpha = (1 - p) * 0.4f), r * (0.4f + 0.55f * p), c, style = Stroke(2.dp.toPx()))
            }
            listOf(Triple(0.82f, 0.30f, 14f), Triple(0.68f, 0.44f, -21f), Triple(0.55f, 0.24f, 30f)).forEachIndexed { i, (rf, squash, speed) ->
                val rr = r * rf * appear
                rotate(t * speed + i * 60f, c) {
                    drawOval(Color.White.copy(alpha = 0.10f + 0.05f * i), Offset(c.x - rr, c.y - rr * squash), Size(2 * rr, 2 * rr * squash), style = Stroke(1.2.dp.toPx()))
                    val th = t * (0.9f + i * 0.35f) * (if (i % 2 == 0) 1 else -1)
                    val dot = Offset(c.x + rr * cos(th), c.y + rr * squash * sin(th))
                    drawCircle(col.copy(alpha = 0.4f), 7.dp.toPx(), dot)
                    drawCircle(Color.White, 2.4.dp.toPx(), dot)
                }
            }
            if (searching) {
                rotate(t * 150f, c) {
                    drawArc(
                        Brush.sweepGradient(0f to Color.Transparent, 0.25f to P.Cyan.copy(alpha = 0.4f), 0.2501f to Color.Transparent, center = c),
                        0f, 90f, true, Offset(c.x - r * 0.92f, c.y - r * 0.92f), Size(1.84f * r, 1.84f * r),
                    )
                }
            }
            drawArc(Color.White.copy(alpha = 0.06f), 135f, 270f, false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
            for (k in 0 until bands.size - 1) {
                val (from, bc) = bands[k]
                val to = bands[k + 1].first
                val a0 = 135f + 270f * (from - 40) / 160f
                val a1 = 135f + 270f * (to - 40) / 160f
                drawArc(bc.copy(alpha = 0.2f), a0 + 1f, a1 - a0 - 2f, false, tl, sz, style = Stroke(sw * 0.4f))
            }
            val sweep = 270f * frac * appear
            if (sweep > 0.5f) {
                rotate(135f, c) {
                    val g = Brush.sweepGradient(0f to P.Ice, (sweep / 360f).coerceAtLeast(0.01f) to col, 1f to col, center = c)
                    drawArc(g, 0f, sweep, false, tl, sz, style = Stroke(sw * 2.4f, cap = StrokeCap.Round), alpha = 0.2f)
                    drawArc(g, 0f, sweep, false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
                }
                val a = Math.toRadians((135f + sweep).toDouble())
                val head = Offset(c.x + r * cos(a).toFloat(), c.y + r * sin(a).toFloat())
                drawCircle(col.copy(alpha = 0.3f + 0.35f * b), sw * (1.1f + 0.6f * b), head)
                drawCircle(Color.White, sw * 0.42f, head)
            }
            for (v in 40..200 step 10) {
                val a = Math.toRadians((135f + 270f * (v - 40) / 160f).toDouble())
                val ca = cos(a).toFloat()
                val sa = sin(a).toFloat()
                val major = v % 40 == 20
                val r0 = r + sw * 0.95f
                val r1 = r0 + (if (major) 9.dp.toPx() else 5.dp.toPx())
                drawLine(Color.White.copy(alpha = if (major) 0.4f else 0.16f), Offset(c.x + r0 * ca, c.y + r0 * sa), Offset(c.x + r1 * ca, c.y + r1 * sa), 1.dp.toPx())
                if (major) label(tm, "$v", Offset(c.x + (r1 + 12.dp.toPx()) * ca, c.y + (r1 + 12.dp.toPx()) * sa), txt(10.sp, P.Dim, mono = true), center = true)
            }
        }
        Column(
            Modifier.graphicsLayer {
                val s = 1f + 0.045f * (if (live) beat(clock.value, bpm) else 0f)
                scaleX = s
                scaleY = s
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(if (live && bpm != null) "$shown" else "--", style = txt(86.sp, P.Ink, FontWeight.Black))
            BasicText(
                when {
                    live -> "BPM  ·  ${zone.label}"
                    searching -> "FINDING YOUR AIR"
                    else -> "NOT CONNECTED"
                },
                style = txt(12.sp, if (live) zone.color else if (searching) P.Cyan else P.Dim, FontWeight.Bold, spacing = 3.sp),
            )
        }
    }
}

// ---------------------------------------------------------------- live trace

/** The last minutes of live heart rate: a glowing, smoothed trace with its area lit, the resting line and a beating head. */
@Composable
internal fun Scope(values: List<Int>, resting: Int?, color: Color, live: Boolean, bpm: Int?, modifier: Modifier) {
    val clock = LocalClock.current
    val tm = rememberTextMeasurer()
    val appear = reveal(150, 1200)
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        for (i in 1..3) drawLine(Color.White.copy(alpha = 0.05f), Offset(0f, h * i / 4), Offset(w, h * i / 4), 1f)
        for (i in 1..5) drawLine(Color.White.copy(alpha = 0.035f), Offset(w * i / 6, 0f), Offset(w * i / 6, h), 1f)
        if (values.size < 2) {
            label(tm, "waiting for the first beats", Offset(w / 2, h / 2), txt(12.sp, P.Dim), center = true)
            return@Canvas
        }
        val lo = min(values.min(), resting ?: values.min()) - 5
        val hi = values.max() + 5
        val span = (hi - lo).toFloat()
        fun y(v: Int) = h * 0.08f + (1f - (v - lo) / span) * h * 0.86f
        val slots = max(values.size, 180)
        val step = w / (slots - 1)
        val x0 = w - step * (values.size - 1)
        val n = (values.size * appear).toInt().coerceIn(2, values.size)
        val pts = values.take(n).mapIndexed { i, v -> Offset(x0 + i * step, y(v)) }
        val line = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (i in 1 until pts.size) {
                val p = pts[i - 1]
                val q = pts[i]
                quadraticTo(p.x, p.y, (p.x + q.x) / 2, (p.y + q.y) / 2)
            }
            lineTo(pts.last().x, pts.last().y)
        }
        val fill = Path().apply {
            moveTo(pts[0].x, h)
            pts.forEach { lineTo(it.x, it.y) }
            lineTo(pts.last().x, h)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.34f), Color.Transparent)))
        drawPath(line, color.copy(alpha = 0.10f), style = Stroke(10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(line, color.copy(alpha = 0.28f), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(line, Brush.horizontalGradient(listOf(color.copy(alpha = 0.6f), Color.White), startX = 0f, endX = w), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (resting != null) {
            val yy = y(resting)
            drawLine(P.Ice.copy(alpha = 0.55f), Offset(0f, yy), Offset(w, yy), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
            label(tm, "resting $resting", Offset(4.dp.toPx(), yy - 16.dp.toPx()), txt(10.sp, P.Ice, mono = true))
        }
        val top = values.indices.maxBy { values[it] }
        if (top < n) label(tm, "${values[top]}", Offset(x0 + top * step, y(values[top]) - 12.dp.toPx()), txt(10.sp, P.Ink, FontWeight.Bold, mono = true), center = true)
        val head = pts.last()
        val b = if (live) beat(clock.value, bpm) else 0f
        drawCircle(color.copy(alpha = 0.22f + 0.4f * b), (6f + 7f * b).dp.toPx(), head)
        drawCircle(Color.White, 3.dp.toPx(), head)
    }
}

// ---------------------------------------------------------------- rings

internal data class Ring(val progress: Float, val color: Color)

/** Concentric goal rings that draw themselves in, each with a glow and a bright end cap. */
@Composable
internal fun Rings(rings: List<Ring>, modifier: Modifier) {
    val appear = reveal(150, 1600)
    Canvas(modifier) {
        val sw = 15.dp.toPx()
        val gap = 6.dp.toPx()
        val r0 = size.minDimension / 2 - sw
        rings.forEachIndexed { i, ring ->
            val rad = r0 - i * (sw + gap)
            val tl = Offset(center.x - rad, center.y - rad)
            val sz = Size(2 * rad, 2 * rad)
            drawArc(ring.color.copy(alpha = 0.14f), 0f, 360f, false, tl, sz, style = Stroke(sw))
            val p = ring.progress.coerceIn(0f, 1f) * ease(appear * 1.15f - i * 0.08f)
            val sweep = 360f * p
            if (sweep > 0.5f) {
                rotate(-90f, center) {
                    val g = Brush.sweepGradient(0f to ring.color.copy(alpha = 0.5f), p.coerceAtLeast(0.01f) to ring.color, 1f to ring.color, center = center)
                    drawArc(ring.color.copy(alpha = 0.18f), 0f, sweep, false, tl, sz, style = Stroke(sw * 1.9f, cap = StrokeCap.Round))
                    drawArc(g, 0f, sweep, false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
                }
                val a = Math.toRadians((sweep - 90f).toDouble())
                drawCircle(Color.White.copy(alpha = 0.95f), sw * 0.2f, Offset(center.x + rad * cos(a).toFloat(), center.y + rad * sin(a).toFloat()))
            }
        }
    }
}

// ---------------------------------------------------------------- the day in one ribbon

/**
 * Today from midnight: steps every 10 minutes as lit bars, the band's heart rate as a glowing curve above them and the
 * night's sleep shaded behind. Tap or hold and drag to read any 10 minutes.
 */
@Composable
internal fun DayRibbon(h: BandDay, modifier: Modifier) {
    val tm = rememberTextMeasurer()
    val appear = reveal(250, 1700)
    var cursor by remember { mutableStateOf<Float?>(null) }
    val zone = ZoneId.systemDefault()
    val dayStart = h.readAt.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
    val hm = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(zone)
    val slots = 24 * 60 / BandHistory.BIN_MIN
    Canvas(modifier.scrub { cursor = it }) {
        val w = size.width
        val ch = size.height - 16.dp.toPx()
        val sw = w / slots
        fun xOf(t: Instant) = Duration.between(dayStart, t).seconds / (BandHistory.BIN_MIN * 60f) * sw
        val ss = h.sleepStart
        val se = h.sleepEnd
        if (ss != null && se != null && se.isAfter(dayStart)) {
            val x0 = max(0f, xOf(ss))
            val x1 = min(w, xOf(se))
            drawRect(Brush.verticalGradient(listOf(P.Violet.copy(alpha = 0.22f), P.Violet.copy(alpha = 0.04f)), 0f, ch), Offset(x0, 0f), Size(x1 - x0, ch))
            label(tm, "sleep", Offset(x0 + 4.dp.toPx(), ch - 16.dp.toPx()), txt(10.sp, P.Violet, FontWeight.Bold))
        }
        for (i in 0..4) {
            val x = w * i / 4
            drawLine(Color.White.copy(alpha = 0.06f), Offset(x, 0f), Offset(x, ch), 1f)
            val l = tm.measure("%02d".format(i * 6), txt(10.sp, P.Dim, mono = true))
            drawText(l, topLeft = Offset((x - l.size.width / 2f).coerceIn(0f, w - l.size.width), ch + 3.dp.toPx()))
        }
        clipRect(right = w * appear) {
            val bins = h.stepBins
            val top = (bins.maxOrNull() ?: 0).coerceAtLeast(1)
            bins.forEachIndexed { i, v ->
                if (v > 0) {
                    val bh = max(2f, v / top.toFloat() * ch * 0.46f)
                    drawRect(Brush.verticalGradient(listOf(P.Lime, P.Lime.copy(alpha = 0.2f)), ch - bh, ch), Offset(i * sw + sw * 0.12f, ch - bh), Size(sw * 0.76f, bh))
                }
            }
            val hr = h.hrBins
            val vals = hr.filterNotNull()
            if (vals.size >= 2) {
                val lo = vals.min() - 4
                val hi = vals.max() + 4
                fun y(v: Int) = ch * 0.05f + (1f - (v - lo) / (hi - lo).toFloat()) * ch * 0.6f
                val path = Path()
                var pen = false
                hr.forEachIndexed { i, v ->
                    if (v == null) pen = false
                    else {
                        val x = i * sw + sw / 2
                        if (pen) path.lineTo(x, y(v)) else path.moveTo(x, y(v))
                        pen = true
                    }
                }
                drawPath(path, P.Heart.copy(alpha = 0.16f), style = Stroke(8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path, P.Heart, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        val nx = xOf(h.readAt).coerceIn(0f, w)
        drawLine(Color.White.copy(alpha = 0.45f), Offset(nx, 0f), Offset(nx, ch), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        cursor?.let { cx ->
            val i = (cx / sw).toInt().coerceIn(0, slots - 1)
            val x = i * sw + sw / 2
            drawLine(Color.White.copy(alpha = 0.8f), Offset(x, 0f), Offset(x, ch), 1.dp.toPx())
            val from = dayStart.plusSeconds(i * BandHistory.BIN_MIN * 60L)
            val parts = listOfNotNull(
                hm.format(from),
                h.stepBins.getOrNull(i)?.let { "$it steps" },
                h.hrBins.getOrNull(i)?.let { "$it bpm" },
            )
            tip(tm, parts.joinToString("  "), x, P.Lime)
        }
    }
}

// ---------------------------------------------------------------- sleep

/** Last night stage by stage: four lanes, glowing blocks joined by the path the night took. Tap or hold and drag to read. */
@Composable
internal fun Hypnogram(stages: List<HcRow>, start: Instant, end: Instant, modifier: Modifier) {
    val tm = rememberTextMeasurer()
    val appear = reveal(250, 1700)
    var cursor by remember { mutableStateOf<Float?>(null) }
    val hm = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
    val names = mapOf(Kind.AWAKE to "awake", Kind.REM to "REM", Kind.LIGHT to "light", Kind.DEEP to "deep")
    Canvas(modifier.scrub { cursor = it }) {
        val gutter = 44.dp.toPx()
        val w = size.width - gutter
        val ch = size.height - 16.dp.toPx()
        val lane = ch / 4
        val span = Duration.between(start, end).seconds.toFloat().coerceAtLeast(1f)
        fun xOf(t: Instant) = gutter + Duration.between(start, t).seconds / span * w
        names.forEach { (k, n) ->
            val row = stageRow.getValue(k)
            label(tm, n, Offset(0f, lane * row + lane / 2 - 7.dp.toPx()), txt(10.sp, stageColors.getValue(k), FontWeight.Bold))
            drawLine(Color.White.copy(alpha = 0.05f), Offset(gutter, lane * (row + 1)), Offset(size.width, lane * (row + 1)), 1f)
        }
        clipRect(left = gutter, right = gutter + w * appear) {
            val path = Path()
            stages.forEachIndexed { i, st ->
                val row = stageRow[st.kind] ?: return@forEachIndexed
                val col = stageColors.getValue(st.kind)
                val x0 = xOf(st.start)
                val x1 = max(x0 + 1f, xOf(st.end))
                val yc = lane * row + lane / 2
                drawRoundRect(col.copy(alpha = 0.22f), Offset(x0, yc - lane * 0.42f), Size(x1 - x0, lane * 0.84f), CornerRadius(5.dp.toPx()))
                drawRoundRect(Brush.verticalGradient(listOf(col, col.copy(alpha = 0.6f)), yc - lane * 0.28f, yc + lane * 0.28f), Offset(x0, yc - lane * 0.28f), Size(x1 - x0, lane * 0.56f), CornerRadius(4.dp.toPx()))
                if (i == 0) path.moveTo(x0, yc) else path.lineTo(x0, yc)
                path.lineTo(x1, yc)
            }
            drawPath(path, Color.White.copy(alpha = 0.35f), style = Stroke(1.2.dp.toPx(), join = StrokeJoin.Round))
        }
        label(tm, hm.format(start), Offset(gutter, ch + 3.dp.toPx()), txt(10.sp, P.Dim, mono = true))
        val el = tm.measure(hm.format(end), txt(10.sp, P.Dim, mono = true))
        drawText(el, topLeft = Offset(size.width - el.size.width, ch + 3.dp.toPx()))
        cursor?.let { cx ->
            val x = cx.coerceIn(gutter, size.width)
            val at = start.plusSeconds(((x - gutter) / w * span).toLong())
            val st = stages.firstOrNull { !at.isBefore(it.start) && at.isBefore(it.end) } ?: return@let
            drawLine(Color.White.copy(alpha = 0.8f), Offset(x, 0f), Offset(x, ch), 1.dp.toPx())
            tip(tm, "${names[st.kind]}  ${hm.format(st.start)}-${hm.format(st.end)}  ${st.value.toInt()} min", x, stageColors.getValue(st.kind))
        }
    }
}

/** The night split by stage, as a ring that sweeps round. */
@Composable
internal fun StageDonut(parts: List<Pair<Color, Float>>, modifier: Modifier) {
    val appear = reveal(100, 1400)
    Canvas(modifier) {
        val sw = 16.dp.toPx()
        val rad = size.minDimension / 2 - sw
        val tl = Offset(center.x - rad, center.y - rad)
        val sz = Size(2 * rad, 2 * rad)
        drawArc(Color.White.copy(alpha = 0.05f), 0f, 360f, false, tl, sz, style = Stroke(sw))
        val total = parts.sumOf { it.second.toDouble() }.toFloat().coerceAtLeast(1f)
        var a = -90f
        parts.forEach { (c, v) ->
            val sweep = 360f * v / total * appear
            if (sweep > 3f) {
                drawArc(c.copy(alpha = 0.2f), a + 1.5f, sweep - 3f, false, tl, sz, style = Stroke(sw * 1.8f))
                drawArc(c, a + 1.5f, sweep - 3f, false, tl, sz, style = Stroke(sw))
            }
            a += sweep
        }
    }
}

// ---------------------------------------------------------------- trends

/**
 * Each axis: the newest value against the wearer's own average of the days before (1 = the dashed ring). Outward means
 * higher than usual; nothing here says better or worse.
 */
@Composable
internal fun Radar(axes: List<Pair<String, Float>>, color: Color, modifier: Modifier) {
    val tm = rememberTextMeasurer()
    val appear = reveal(200, 1500)
    val clock = LocalClock.current
    Canvas(modifier) {
        val n = axes.size
        if (n < 3) return@Canvas
        val c = center
        val r = size.minDimension / 2 - 40.dp.toPx()
        fun pt(i: Int, f: Float): Offset {
            val a = Math.toRadians((-90.0 + 360.0 * i / n))
            return Offset(c.x + r * f * cos(a).toFloat(), c.y + r * f * sin(a).toFloat())
        }
        fun poly(fs: List<Float>) = Path().apply { fs.forEachIndexed { i, f -> val p = pt(i, f); if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }; close() }
        listOf(0.25f, 0.5f, 0.75f, 1f).forEach { drawPath(poly(List(n) { _ -> it }), Color.White.copy(alpha = 0.06f), style = Stroke(1f)) }
        for (i in 0 until n) drawLine(Color.White.copy(alpha = 0.07f), c, pt(i, 1f), 1f)
        drawPath(poly(List(n) { 0.625f }), P.Ice.copy(alpha = 0.7f), style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))))
        val breathe = 1f + 0.015f * sin(clock.value * 1.6f)
        val fs = axes.map { (_, ratio) -> (0.25f + 0.75f * (ratio - 0.5f).coerceIn(0f, 1f)) * appear * breathe }
        val shape = poly(fs)
        drawPath(shape, Brush.radialGradient(listOf(color.copy(alpha = 0.5f), color.copy(alpha = 0.12f)), c, r))
        drawPath(shape, color.copy(alpha = 0.25f), style = Stroke(6.dp.toPx(), join = StrokeJoin.Round))
        drawPath(shape, color, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
        axes.forEachIndexed { i, (name, ratio) ->
            val p = pt(i, fs[i])
            drawCircle(Color.White, 3.dp.toPx(), p)
            val pct = ((ratio - 1f) * 100).toInt()
            val at = pt(i, 1f + 24.dp.toPx() / r)
            label(tm, name, Offset(at.x, at.y - 7.dp.toPx()), txt(10.sp, P.Dim, FontWeight.Bold), center = true)
            label(tm, (if (pct >= 0) "+" else "") + "$pct%", Offset(at.x, at.y + 7.dp.toPx()), txt(11.sp, P.Ink, FontWeight.Bold, mono = true), center = true)
        }
    }
}

/** 30 days as a lit area with the average dashed and the newest day glowing. */
@Composable
internal fun AreaSpark(points: List<DayPoint>, first: LocalDate, avg: Double?, color: Color, modifier: Modifier) {
    val appear = reveal(300, 1300)
    Canvas(modifier) {
        if (points.isEmpty()) return@Canvas
        val w = size.width
        val h = size.height
        val lo = points.minOf { it.value }
        val hi = points.maxOf { it.value }
        val span = (hi - lo).takeIf { it > 1e-9 } ?: 1.0
        fun x(d: LocalDate) = ChronoUnit.DAYS.between(first, d).toFloat() / 29f * w
        fun y(v: Double) = (h * 0.1f + (1 - (v - lo) / span).toFloat() * h * 0.8f)
        val pts = points.filter { ChronoUnit.DAYS.between(first, it.date) in 0..29 }.sortedBy { it.date }.map { Offset(x(it.date), y(it.value)) }
        if (pts.isEmpty()) return@Canvas
        clipRect(right = w * appear) {
            if (pts.size > 1) {
                val area = Path().apply { moveTo(pts[0].x, h); pts.forEach { lineTo(it.x, it.y) }; lineTo(pts.last().x, h); close() }
                val line = Path().apply { pts.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }
                drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.38f), Color.Transparent)))
                drawPath(line, color.copy(alpha = 0.2f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(line, color, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            if (avg != null) {
                val ya = y(avg)
                drawLine(Color.White.copy(alpha = 0.4f), Offset(0f, ya), Offset(w, ya), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            }
            val last = pts.last()
            drawCircle(color.copy(alpha = 0.35f), 6.dp.toPx(), last)
            drawCircle(Color.White, 2.6.dp.toPx(), last)
        }
    }
}

/** A thin bar that fills to [frac] when it first appears. */
@Composable
internal fun Meter(frac: Float, color: Color, modifier: Modifier, delayMs: Int = 0) {
    val appear = reveal(delayMs, 1100)
    Canvas(modifier) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Color.White.copy(alpha = 0.07f), cornerRadius = r)
        val w = size.width * frac.coerceIn(0f, 1f) * appear
        if (w > 1f) {
            drawRoundRect(Brush.horizontalGradient(listOf(color.copy(alpha = 0.55f), color), 0f, w), size = Size(w, size.height), cornerRadius = r)
        }
    }
}

// ---------------------------------------------------------------- numbers that count up

/** A number that counts up from 0 when it first appears. */
@Composable
internal fun Count(value: Double?, fmt: (Double) -> String, style: TextStyle, delayMs: Int = 0, modifier: Modifier = Modifier) {
    val p = reveal(delayMs, 1200)
    BasicText(value?.let { fmt(it * p) } ?: "-", modifier, style = if (value == null) style.copy(color = P.Faint) else style)
}

/** Label, counting value and unit, for the stat grids. */
@Composable
internal fun Stat(label: String, value: Double?, fmt: (Double) -> String, unit: String, accent: Color, modifier: Modifier = Modifier, delayMs: Int = 0, big: Boolean = false) {
    Column(modifier) {
        BasicText(label, style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Count(value, fmt, txt(if (big) 30.sp else 21.sp, P.Ink, FontWeight.Bold, mono = true), delayMs)
            if (value != null && unit.isNotEmpty()) {
                Spacer(Modifier.width(3.dp))
                BasicText(unit, Modifier.padding(bottom = if (big) 5.dp else 3.dp), style = txt(11.sp, accent, FontWeight.SemiBold))
            }
        }
    }
}

/** A glass card with a coloured title. */
@Composable
internal fun Deck(title: String, sub: String?, accent: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().glass().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(14.dp).height(3.dp).background(accent, RoundedCornerShape(2.dp)))
            Spacer(Modifier.width(8.dp))
            BasicText(title, style = txt(12.sp, accent, FontWeight.Black, spacing = 2.5.sp))
            if (sub != null) {
                Spacer(Modifier.width(8.dp))
                BasicText(sub, style = txt(11.sp, P.Dim))
            }
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}
