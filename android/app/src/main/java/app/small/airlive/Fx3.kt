package app.small.airlive

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotateRad
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Air Live 3.0: the new effects and charts. Like 2.0, every moving part reads the shared clock
 * (or the sensor ring buffers) only inside draw blocks, so they redraw each frame without recomposing.
 */

/** Which way is down on the screen, in radians (0 = straight down). The look only (liquid rings). */
internal val LocalGravity = staticCompositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

/** Map tiles (null = no map: renders, and the trail-only mode). */
internal val LocalTiles = staticCompositionLocalOf<TileStore?> { null }

/** The phone's live motion (null = no sensors here). */
internal val LocalMotion = staticCompositionLocalOf<MotionFeed?> { null }

/** Battery saver was on when the screen opened: start in lite. */
internal val LocalLiteStart = staticCompositionLocalOf { false }

/** Auto-lite: frames came too slowly (or battery saver), so the heavier effects step down to 2.0's. */
internal val LocalLite = staticCompositionLocalOf { false }

/**
 * Auto-lite: the mean of the last [window] frame times. Over [slowMs] (below about 40 frames a second) the screen
 * switches to lite for the rest of the visit. Pauses over 250 ms (page jumps, the app in the background) and the first
 * frames after opening are not counted.
 */
class FrameBudget(private val window: Int = 90, private val slowMs: Float = 25f) {
    private var last = 0L
    private val buf = FloatArray(window)
    private var n = 0
    private var i = 0
    private var skip = 30
    var lite = false
        private set

    fun frame(nanos: Long): Boolean {
        if (last != 0L) {
            val dt = (nanos - last) / 1_000_000f
            if (dt in 0f..250f) {
                if (skip > 0) skip--
                else {
                    buf[i] = dt
                    i = (i + 1) % window
                    if (n < window) n++
                    if (n == window && buf.average() > slowMs) lite = true
                }
            }
        }
        last = nanos
        return lite
    }
}

// ---------------------------------------------------------------- zone colours

internal val zoneColors = listOf(Color(0xFF6E8BB8), P.Ice, P.Calm, P.Lime, P.Amber, P.Heart)

/** A1: zone name and colour once age is known; 2.0's plain bpm bands until then. */
internal fun heartLook(z: Zones?, bpm: Int?): Intensity =
    if (z == null || bpm == null) intensity(bpm) else z.zoneOf(bpm).let { Intensity(Zones.NAMES[it], zoneColors[it]) }

/** The trail's colour index for a bpm: zone 0-5, or 2.0's band 0-4 without zones; -1 = no heart rate. */
internal fun trailIndex(z: Zones?, bpm: Int?): Int = when {
    bpm == null -> -1
    z != null -> z.zoneOf(bpm)
    bpm < 70 -> 1
    bpm < 100 -> 2
    bpm < 130 -> 3
    bpm < 155 -> 4
    else -> 5
}

internal fun trailColor(i: Int): Color = if (i < 0) P.Dim else zoneColors[i.coerceIn(0, 5)]

// ---------------------------------------------------------------- G1: the living background

private const val AURORA = """
uniform float2 res;
uniform float t;
uniform float beat;
uniform float rate;
uniform float2 lean;
layout(color) uniform half4 tint;
layout(color) uniform half4 deep;

half4 main(float2 p) {
    float2 uv = p / res.y;
    float w = res.x / res.y;
    float tt = t * (0.10 + 0.07 * rate);
    float2 q = uv + lean * 0.004;
    float pl = sin(q.x * 3.1 + tt * 1.9) + sin(q.y * 4.3 - tt * 1.3) + sin((q.x + q.y) * 2.6 + tt * 1.1)
        + sin(length(q - float2(w * 0.5, 0.3)) * 6.0 - tt * 2.4);
    pl = 0.5 + 0.5 * sin(pl * 1.3);
    half3 col = mix(deep.rgb, tint.rgb, half(pl)) * half(0.08 + 0.06 * beat);
    float a = 0.0;
    for (int i = 0; i < 4; i++) {
        float fi = float(i);
        float y = 0.15 + 0.09 * fi + 0.05 * sin(q.x * 2.2 + tt * 1.6 + fi * 1.7) + 0.03 * sin(q.x * 5.3 - tt * 2.1 + fi * 0.9);
        float d = q.y - y;
        float band = exp(-d * d * (190.0 - 35.0 * fi));
        float rays = 0.55 + 0.45 * sin(q.x * (14.0 + 3.0 * fi) + tt * 3.0 + fi);
        a += band * rays * (0.6 - 0.12 * fi);
    }
    col += tint.rgb * half(a * (0.22 + 0.12 * beat));
    col += half3(0.55, 0.45, 1.0) * half(a * 0.05);
    float glow = exp(-length((uv - float2(w * 0.5, 0.2)) * float2(0.9, 1.4)) * 2.2);
    col += tint.rgb * half(glow * (0.10 + 0.12 * beat));
    float fade = 1.0 - smoothstep(0.45, 1.05, uv.y);
    col = col * half(fade) + half3(0.016, 0.02, 0.04);
    return half4(col, 1.0);
}
"""

/** G1: on Android 13+ an aurora and plasma shader in the heart's colour, beating with it; below 13 and in lite, 2.0's background. */
@Composable
internal fun Backdrop(color: Color, bpm: Int?, modifier: Modifier) {
    if (Build.VERSION.SDK_INT >= 33 && !LocalLite.current) Aurora(color, bpm, modifier) else Aura(color, bpm, modifier)
}

@RequiresApi(33)
@Composable
private fun Aurora(color: Color, bpm: Int?, modifier: Modifier) {
    val clock = LocalClock.current
    val tilt = LocalTilt.current
    val c by animateColorAsState(color, tween(1400), label = "aurora")
    val shader = remember { try { RuntimeShader(AURORA) } catch (_: Exception) { null } }
    if (shader == null) return Aura(color, bpm, modifier)
    val brush = remember(shader) { ShaderBrush(shader) }
    val rate = ((bpm ?: 60) / 70f).coerceIn(0.6f, 2.6f)
    Canvas(modifier) {
        val t = clock.value
        shader.setFloatUniform("res", size.width, size.height)
        shader.setFloatUniform("t", t)
        shader.setFloatUniform("beat", beat(t, bpm))
        shader.setFloatUniform("rate", rate)
        shader.setFloatUniform("lean", tilt.value.x, tilt.value.y)
        shader.setColorUniform("tint", c.toArgb())
        shader.setColorUniform("deep", P.Violet.toArgb())
        drawRect(brush)
        sparks(t, rate, c, tilt.value, 36)
    }
}

/** 2.0's rising sparks, faster as the heart beats faster. */
internal fun DrawScope.sparks(t: Float, rate: Float, c: Color, tl: Offset, count: Int = 48) {
    val w = size.width
    val h = size.height
    for (i in 0 until count) {
        val seed = fract(sin(i * 12.9898f) * 43758.547f)
        val speed = 0.02f + 0.05f * fract(sin(i * 78.233f) * 12345.678f)
        val y = 1f - fract(seed * 7.3f + t * speed * rate)
        val x = fract(seed + 0.025f * sin(t * 0.5f + i))
        val twinkle = 0.35f + 0.65f * (0.5f + 0.5f * sin(t * 2.1f + i * 1.7f))
        drawCircle((if (i % 3 == 0) c else Color.White).copy(alpha = 0.24f * twinkle), (1.1f + 1.8f * fract(seed * 3.1f)) * density, Offset(x * w + tl.x * 9f, y * h + tl.y * 9f))
    }
}

// ---------------------------------------------------------------- G4: liquid rings

/** G4: how high the liquid stands in a ring tube. */
object Liquid {
    /** Area of a disc of radius r on the far side of a line at signed distance s from its centre. */
    fun cap(r: Double, s: Double): Double = when {
        s >= r -> 0.0
        s <= -r -> PI * r * r
        else -> r * r * acos(s / r) - s * sqrt(r * r - s * s)
    }

    /**
     * The signed distance from the centre (along "down") of a level surface that leaves [frac] of the ring between
     * radii [ri] and [ro] full: 0 = half full, +ro = empty, -ro = full.
     */
    fun level(frac: Double, ri: Double, ro: Double): Double {
        val f = frac.coerceIn(0.0, 1.0)
        val want = f * PI * (ro * ro - ri * ri)
        var lo = -ro
        var hi = ro
        repeat(50) {
            val mid = (lo + hi) / 2
            if (cap(ro, mid) - cap(ri, mid) > want) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }
}

/** A damped spring that makes the liquid lag behind the phone's tilt and slosh back. */
private class Slosh {
    var ang = Float.NaN
    var vel = 0f
    var last = 0f
    var amp = 0f

    fun step(t: Float, target: Float): Pair<Float, Float> {
        if (ang.isNaN()) { ang = target; last = t }
        val dt = (t - last).coerceIn(0f, 0.05f)
        last = t
        var d = target - ang
        while (d > PI) d -= (2 * PI).toFloat()
        while (d < -PI) d += (2 * PI).toFloat()
        vel += (40f * d - 5f * vel) * dt
        ang += vel * dt
        amp = (amp * exp(-1.5f * dt) + abs(vel) * dt * 7f).coerceAtMost(0.6f)
        return ang to amp
    }

    /** With a frozen clock (renders, clip frames): a slosh that settles, the same for the same second. */
    fun at(t: Float, target: Float): Pair<Float, Float> = (target + 0.22f * exp(-0.7f * t) * sin(t * 5.2f)) to (0.15f + 0.25f * exp(-0.6f * t))
}

/** G4: the goal rings as glass tubes filling with liquid that stays level as the phone tilts and sloshes when it moves. */
@Composable
internal fun LiquidRings(rings: List<Ring>, modifier: Modifier) {
    val clock = LocalClock.current
    val grav = LocalGravity.current
    val fixed = LocalFxTime.current
    val appear = reveal(150, 1800)
    val slosh = remember { Slosh() }
    Canvas(modifier) {
        val t = clock.value
        val (ang, amp) = if (fixed != null) slosh.at(t, grav.value) else slosh.step(t, grav.value)
        val sw = 17.dp.toPx()
        val gap = 6.dp.toPx()
        val rOut = size.minDimension / 2 - 2.dp.toPx()
        rings.forEachIndexed { i, ring ->
            val ro = rOut - i * (sw + gap)
            val ri = ro - sw
            val rc = (ro + ri) / 2
            drawCircle(ring.color.copy(alpha = 0.09f), rc, center, style = Stroke(sw))
            val f = (ring.progress.coerceIn(0f, 1f) * ease(appear * 1.1f - i * 0.1f)).toDouble()
            if (f > 0.003) {
                val s = Liquid.level(f, ri.toDouble(), ro.toDouble()).toFloat()
                val annulus = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addOval(androidx.compose.ui.geometry.Rect(center, ro))
                    addOval(androidx.compose.ui.geometry.Rect(center, ri))
                }
                clipPath(annulus) {
                    rotateRad(-(ang + 0.0f), center) {
                        val waveA = (1.3.dp.toPx() + amp * sw * 0.9f) * (if (f > 0.985) 0.2f else 1f)
                        val left = center.x - ro - 6f
                        val right = center.x + ro + 6f
                        val y0 = center.y + s
                        val surf = Path()
                        val fill = Path().apply { moveTo(left, center.y + ro + 6f) }
                        val steps = 28
                        for (k in 0..steps) {
                            val x = left + (right - left) * k / steps
                            val y = y0 + waveA * sin(x / ro * 4.2f + t * 3.1f + i * 1.9f) + waveA * 0.4f * sin(x / ro * 9f - t * 4.4f)
                            fill.lineTo(x, y)
                            if (k == 0) surf.moveTo(x, y) else surf.lineTo(x, y)
                        }
                        fill.lineTo(right, center.y + ro + 6f)
                        fill.close()
                        drawPath(fill, Brush.verticalGradient(listOf(ring.color, ring.color.copy(alpha = 0.45f)), y0 - waveA, center.y + ro))
                        drawPath(surf, Color.White.copy(alpha = 0.55f), style = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round))
                        // a few bubbles rising through the liquid
                        for (b in 0 until 5) {
                            val seed = fract(sin((i * 7 + b) * 12.9898f) * 43758.547f)
                            val by = center.y + ro - fract(seed + t * (0.12f + 0.05f * b)) * (ro - s)
                            val bx = left + (right - left) * fract(seed * 3.7f + 0.03f * sin(t + b))
                            if (by > y0 + 3f) drawCircle(Color.White.copy(alpha = 0.35f), (1.2f + 1.3f * fract(seed * 5f)) * density, Offset(bx, by))
                        }
                    }
                }
            }
            drawCircle(Color.White.copy(alpha = 0.16f), ro, center, style = Stroke(1.dp.toPx()))
            drawCircle(Color.White.copy(alpha = 0.10f), ri, center, style = Stroke(1.dp.toPx()))
            // glass highlight
            drawArc(Color.White.copy(alpha = 0.10f), 200f, 70f, false, Offset(center.x - rc, center.y - rc), Size(2 * rc, 2 * rc), style = Stroke(sw * 0.35f, cap = StrokeCap.Round))
            if (ring.progress >= 1f) drawCircle(ring.color.copy(alpha = 0.25f * appear), rc, center, style = Stroke(sw * 1.6f))
        }
    }
}

// ---------------------------------------------------------------- C1: live motion

private val axisColors = listOf(P.Heart, P.Lime, P.Cyan)

/** C1: three glowing x/y/z traces of the newest [span] samples from the phone's accelerometer (g) or gyroscope (rad/s). */
@Composable
internal fun MotionScope(gyro: Boolean, modifier: Modifier, span: Int = 320) {
    val feed = LocalMotion.current
    val clock = LocalClock.current
    val tm = rememberTextMeasurer()
    Canvas(modifier) {
        clock.value // redraw every frame
        val w = size.width
        val h = size.height
        for (k in 1..3) drawLine(Color.White.copy(alpha = 0.05f), Offset(0f, h * k / 4), Offset(w, h * k / 4), 1f)
        drawLine(Color.White.copy(alpha = 0.12f), Offset(0f, h / 2), Offset(w, h / 2), 1f)
        val f = feed
        val n = if (f == null) 0 else min(span.toLong(), if (gyro) f.ng else f.na).toInt()
        if (f == null || n < 4) {
            label(tm, if (f == null) "no motion sensor" else "waiting for the phone's sensor", Offset(w / 2, h / 2), txt(12.sp, P.Dim), true)
            return@Canvas
        }
        val xs = if (gyro) f.gx else f.ax
        val ys = if (gyro) f.gy else f.ay
        val zs = if (gyro) f.gz else f.az
        var peak = if (gyro) 3f else 1.5f
        for (k in 0 until n) {
            val i = if (gyro) f.g(k) else f.a(k)
            peak = max(peak, max(abs(xs[i]), max(abs(ys[i]), abs(zs[i]))))
        }
        val scale = h * 0.46f / (peak * 1.05f)
        listOf(xs, ys, zs).forEachIndexed { ax, arr ->
            val p = Path()
            for (k in 0 until n) {
                val i = if (gyro) f.g(k) else f.a(k)
                val x = w - k * w / (span - 1)
                val y = h / 2 - arr[i] * scale
                if (k == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            val c = axisColors[ax]
            drawPath(p, c.copy(alpha = 0.16f), style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(p, c, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val i0 = if (gyro) f.g(0) else f.a(0)
            drawCircle(c.copy(alpha = 0.35f), 5.dp.toPx(), Offset(w, h / 2 - arr[i0] * scale))
            drawCircle(Color.White, 2.dp.toPx(), Offset(w, h / 2 - arr[i0] * scale))
        }
        val unit = if (gyro) "±%.1f rad/s" else "±%.1f g"
        label(tm, unit.format(Locale.US, peak), Offset(4.dp.toPx(), 2.dp.toPx()), txt(10.sp, P.Dim, mono = true))
    }
}

/**
 * C1: the force of the movement as a glowing ball in a 3D cage (gravity removed): it flies the way the phone is
 * pushed. A fading trail shows the last half second; the cage turns slowly and leans with the phone.
 */
@Composable
internal fun ForceBall(modifier: Modifier, color: Color) {
    val feed = LocalMotion.current
    val clock = LocalClock.current
    val tilt = LocalTilt.current
    Canvas(modifier) {
        val t = clock.value
        val c = center
        val r = size.minDimension * 0.22f // camera 5 units back: the nearest corner (x1.5) stays inside the square canvas
        val yaw = t * 0.35f + tilt.value.x * 0.03f
        val pitch = 0.42f + tilt.value.y * 0.02f
        fun proj(x: Float, y: Float, z: Float): Pair<Offset, Float> {
            val xr = x * cos(yaw) - z * sin(yaw)
            val zr = x * sin(yaw) + z * cos(yaw)
            val yr = y * cos(pitch) - zr * sin(pitch)
            val d = y * sin(pitch) + zr * cos(pitch)
            val k = 5f / (5f + d)
            return Offset(c.x + xr * r * k, c.y - yr * r * k) to k
        }
        // floor glow and the cage
        drawOval(Brush.radialGradient(listOf(color.copy(alpha = 0.22f), Color.Transparent), Offset(c.x, c.y + r * 0.9f), r * 1.2f), Offset(c.x - r * 1.2f, c.y + r * 0.5f), Size(r * 2.4f, r * 0.8f))
        val corners = listOf(-1f, 1f).flatMap { x -> listOf(-1f, 1f).flatMap { y -> listOf(-1f, 1f).map { z -> Triple(x, y, z) } } }
        for (a in corners) for (b in corners) {
            val diff = (if (a.first != b.first) 1 else 0) + (if (a.second != b.second) 1 else 0) + (if (a.third != b.third) 1 else 0)
            if (diff == 1 && (a.first + a.second + a.third) < (b.first + b.second + b.third)) {
                drawLine(Color.White.copy(alpha = 0.13f), proj(a.first, a.second, a.third).first, proj(b.first, b.second, b.third).first, 1.dp.toPx())
            }
        }
        listOf(Triple(1f, 0f, 0f), Triple(0f, 1f, 0f), Triple(0f, 0f, 1f)).forEachIndexed { k, (x, y, z) ->
            drawLine(axisColors[k].copy(alpha = 0.35f), proj(-x, -y, -z).first, proj(x, y, z).first, 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 6f)))
        }
        val f = feed ?: return@Canvas
        val n = min(f.na, 50L).toInt()
        if (n < 2) return@Canvas
        fun pos(k: Int): Triple<Float, Float, Float> {
            // average of 4 samples, so the ball is steady enough to follow; 1 g reaches the cage wall
            var x = 0f; var y = 0f; var z = 0f; var m = 0
            for (j in k until min(n, k + 4)) { val i = f.a(j); x += f.lx[i]; y += f.ly[i]; z += f.lz[i]; m++ }
            return Triple((x / m).coerceIn(-1f, 1f), (y / m).coerceIn(-1f, 1f), (z / m).coerceIn(-1f, 1f))
        }
        for (k in n - 2 downTo 1 step 2) {
            val (x, y, z) = pos(k)
            val (p, kk) = proj(x, y, z)
            drawCircle(color.copy(alpha = 0.25f * (1f - k / n.toFloat())), 5.dp.toPx() * kk, p)
        }
        val (x, y, z) = pos(0)
        val (shadow, _) = proj(x, -1f, z)
        drawOval(Color.Black.copy(alpha = 0.35f), Offset(shadow.x - 12.dp.toPx(), shadow.y - 3.dp.toPx()), Size(24.dp.toPx(), 6.dp.toPx()))
        val (p, k) = proj(x, y, z)
        val br = 13.dp.toPx() * k
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.5f), Color.Transparent), p, br * 2.6f), br * 2.6f, p)
        drawCircle(Brush.radialGradient(listOf(Color.White, color, color.copy(alpha = 0.7f)), Offset(p.x - br * 0.35f, p.y - br * 0.35f), br * 1.3f), br, p)
    }
}

/** C1: total force on the phone in g (1 g at rest) on a 0-3 g arc, with the peak of the last 2.5 s held. */
@Composable
internal fun GMeter(modifier: Modifier, color: Color) {
    val feed = LocalMotion.current
    val clock = LocalClock.current
    val tm = rememberTextMeasurer()
    Canvas(modifier) {
        clock.value
        val f = feed
        val g = if (f == null || f.na == 0L) 0f else f.a(0).let { sqrt(f.ax[it] * f.ax[it] + f.ay[it] * f.ay[it] + f.az[it] * f.az[it]) }
        val peak = f?.peakG() ?: 0f
        val sw = 10.dp.toPx()
        val r = min(size.width / 2, size.height * 0.62f) - sw
        val c = Offset(size.width / 2, size.height * 0.66f)
        val tl = Offset(c.x - r, c.y - r)
        val sz = Size(2 * r, 2 * r)
        drawArc(Color.White.copy(alpha = 0.07f), 160f, 220f, false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
        val sweep = 220f * (g / 3f).coerceIn(0f, 1f)
        drawArc(color.copy(alpha = 0.2f), 160f, sweep, false, tl, sz, style = Stroke(sw * 2.2f, cap = StrokeCap.Round))
        drawArc(Brush.sweepGradient(listOf(P.Ice, color, P.Heart), c), 160f, sweep, false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
        val pa = Math.toRadians((160f + 220f * (peak / 3f).coerceIn(0f, 1f)).toDouble())
        val r0 = r - sw * 1.2f
        val r1 = r + sw * 1.2f
        drawLine(Color.White, Offset(c.x + r0 * cos(pa).toFloat(), c.y + r0 * sin(pa).toFloat()), Offset(c.x + r1 * cos(pa).toFloat(), c.y + r1 * sin(pa).toFloat()), 2.dp.toPx(), cap = StrokeCap.Round)
        label(tm, String.format(Locale.US, "%.2f", g), Offset(c.x, c.y - 8.dp.toPx()), txt(26.sp, P.Ink, FontWeight.Black, mono = true), true)
        label(tm, "g", Offset(c.x, c.y + 14.dp.toPx()), txt(11.sp, color, FontWeight.Bold), true)
        label(tm, String.format(Locale.US, "peak %.2f g", peak), Offset(c.x, size.height - 8.dp.toPx()), txt(10.sp, P.Dim, mono = true), true)
    }
}

// ---------------------------------------------------------------- A1: zone rings

/** A1: outer ring = today (the band's synced heart rate, minutes per zone), inner ring = this session (live seconds). */
@Composable
internal fun ZoneDonut(today: IntArray?, session: List<Int>, modifier: Modifier) {
    val appear = reveal(100, 1400)
    Canvas(modifier) {
        val sw = 13.dp.toPx()
        listOf(today?.toList() to 0, session to 1).forEach { (vals, ring) ->
            val rad = size.minDimension / 2 - sw / 2 - ring * (sw + 7.dp.toPx())
            val tl = Offset(center.x - rad, center.y - rad)
            val sz = Size(2 * rad, 2 * rad)
            drawArc(Color.White.copy(alpha = 0.05f), 0f, 360f, false, tl, sz, style = Stroke(sw))
            val v = vals ?: return@forEach
            val total = v.sum().toFloat()
            if (total <= 0f) return@forEach
            var a = -90f
            v.forEachIndexed { z, x ->
                val sweep = 360f * x / total * appear
                if (sweep > 2.5f) {
                    drawArc(zoneColors[z].copy(alpha = 0.2f), a + 1f, sweep - 2f, false, tl, sz, style = Stroke(sw * 1.7f))
                    drawArc(zoneColors[z], a + 1f, sweep - 2f, false, tl, sz, style = Stroke(sw))
                }
                a += sweep
            }
        }
    }
}

// ---------------------------------------------------------------- C3: the day's activities

internal val doingColors = mapOf(Doing.STILL to Color(0xFF5B6B88), Doing.WALK to P.Lime, Doing.RUN to P.Amber, Doing.BIKE to P.Cyan, Doing.VEHICLE to P.Violet)

/** C3: today as coloured stretches of activity, each as tall as the band's average heart rate during it. Tap or drag to read. */
@Composable
internal fun DayTimeline(segs: List<DoingSeg>, dayStart: Long, now: Long, modifier: Modifier) {
    val tm = rememberTextMeasurer()
    val appear = reveal(200, 1500)
    var cursor by remember { mutableStateOf<Float?>(null) }
    val hm = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
    Canvas(modifier.pointerInput(Unit) { detectTapGestures(onPress = { cursor = it.x }) }.pointerInput(Unit) { detectDragGestures { c, _ -> cursor = c.position.x } }) {
        val w = size.width
        val ch = size.height - 16.dp.toPx()
        val day = 24 * 3600_000f
        fun x(t: Long) = (t - dayStart) / day * w
        for (k in 0..4) {
            val xx = w * k / 4
            drawLine(Color.White.copy(alpha = 0.06f), Offset(xx, 0f), Offset(xx, ch), 1f)
            val l = tm.measure("%02d".format(k * 6), txt(10.sp, P.Dim, mono = true))
            drawText(l, topLeft = Offset((xx - l.size.width / 2f).coerceIn(0f, w - l.size.width), ch + 3.dp.toPx()))
        }
        val bpms = segs.mapNotNull { it.avgBpm }
        val lo = (bpms.minOrNull() ?: 50) - 10
        val hi = max((bpms.maxOrNull() ?: 150), lo + 30)
        clipRect(right = w * appear) {
            segs.forEach { s ->
                val c = doingColors.getValue(s.what)
                val x0 = x(s.from)
                val x1 = max(x0 + 1.5f, x(s.to))
                val f = s.avgBpm?.let { 0.25f + 0.75f * (it - lo) / (hi - lo).toFloat() } ?: 0.18f
                val top = ch - ch * f
                drawRoundRect(Brush.verticalGradient(listOf(c, c.copy(alpha = 0.25f)), top, ch), Offset(x0, top), Size(x1 - x0, ch - top), CornerRadius(2.dp.toPx()))
                drawLine(Color.White.copy(alpha = 0.7f), Offset(x0, top), Offset(x1, top), 1.dp.toPx())
            }
        }
        val nx = x(now).coerceIn(0f, w)
        drawLine(Color.White.copy(alpha = 0.45f), Offset(nx, 0f), Offset(nx, ch), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        cursor?.let { cx ->
            val at = dayStart + (cx / w * day).toLong()
            val s = segs.firstOrNull { at in it.from until it.to } ?: return@let
            drawLine(Color.White.copy(alpha = 0.8f), Offset(cx, 0f), Offset(cx, ch), 1.dp.toPx())
            tipBox(tm, "${s.what.label}  ${hm.format(Instant.ofEpochMilli(s.from))}-${hm.format(Instant.ofEpochMilli(s.to))}" + (s.avgBpm?.let { "  $it bpm" } ?: ""), cx, doingColors.getValue(s.what))
        }
    }
}

// ---------------------------------------------------------------- D1: the heart trail on a map

/** OSM tiles turned dark and blue so the glowing trail stands out (the tiles stay OpenStreetMap's, attributed on screen). */
private val darkTiles: ColorFilter = run {
    fun row(k: Float, add: Float) = floatArrayOf(-k * 0.299f, -k * 0.587f, -k * 0.114f, 0f, k * 255f + add)
    ColorFilter.colorMatrix(ColorMatrix(row(0.35f, 8f) + row(0.42f, 12f) + row(0.60f, 22f) + floatArrayOf(0f, 0f, 0f, 1f, 0f)))
}

/**
 * D1: the track coloured by heart rate (zone colours once age is known), on OSM tiles or, in the no-map mode or
 * offline, on a dark metre grid. Pinch to zoom, drag to look around; [follow] centres on the wearer while recording.
 */
@Composable
internal fun HeartMap(pts: List<Pt>, zones: Zones?, live: Boolean, here: Pair<Double, Double>?, noMap: Boolean, bpm: Int?, modifier: Modifier, onRecentre: Int = 0) {
    val tiles = if (noMap) null else LocalTiles.current
    val clock = LocalClock.current
    val tm = rememberTextMeasurer()
    val appear = reveal(200, 2400)
    var zoomAdj by remember(onRecentre) { mutableFloatStateOf(0f) }
    var pan by remember(onRecentre) { mutableStateOf(Offset.Zero) }
    // world pixels at zoom 0, computed once per track
    val world = remember(pts) {
        val step = max(1, pts.size / 2500)
        pts.filterIndexed { i, _ -> i % step == 0 || i == pts.size - 1 }.let { kept ->
            Triple(kept, DoubleArray(kept.size) { Mercator.x(kept[it].lon, 0.0) }, DoubleArray(kept.size) { Mercator.y(kept[it].lat, 0.0) })
        }
    }
    val runs = remember(world, zones) { TrackMath.runs(world.first) { trailIndex(zones, it) } }
    Canvas(
        modifier.pointerInput(Unit) {
            detectTransformGestures { _, p, z, _ ->
                pan += p
                zoomAdj = (zoomAdj + log2(z)).coerceIn(-6f, 6f)
            }
        }.pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoomAdj = 0f; pan = Offset.Zero }) },
    ) {
        val t = clock.value
        val w = size.width
        val h = size.height
        val (kept, wx, wy) = world
        val hx = here?.let { Mercator.x(it.second, 0.0) }
        val hy = here?.let { Mercator.y(it.first, 0.0) }
        var minX = wx.minOrNull() ?: hx ?: 0.0
        var maxX = wx.maxOrNull() ?: hx ?: 0.0
        var minY = wy.minOrNull() ?: hy ?: 0.0
        var maxY = wy.maxOrNull() ?: hy ?: 0.0
        if (live && hx != null && hy != null) { minX = min(minX, hx); maxX = max(maxX, hx); minY = min(minY, hy); maxY = max(maxY, hy) }
        val pad = 36.dp.toPx().toDouble()
        val fitZ = Mercator.fit(Mercator.lat(maxY, 0.0), Mercator.lat(minY, 0.0), Mercator.lon(minX, 0.0), Mercator.lon(maxX, 0.0), w.toDouble(), h.toDouble(), pad, maxZ = 17.0)
        val z = (fitZ + zoomAdj).coerceIn(3.0, 18.0)
        val k = 2.0.pow(z)
        val cx = if (live && hx != null && zoomAdj > 0.5f) hx * k else (minX + maxX) / 2 * k
        val cy = if (live && hy != null && zoomAdj > 0.5f) hy * k else (minY + maxY) / 2 * k
        val left = cx - w / 2 - pan.x
        val top = cy - h / 2 - pan.y
        fun sx(x: Double) = (x * k - left).toFloat()
        fun sy(y: Double) = (y * k - top).toFloat()
        // ground: tiles, or the dark grid
        drawRect(Color(0xFF070B14))
        var shown = 0
        if (tiles != null) {
            tiles.version.intValue // a tile landing redraws only this map
            val zi = floor(z).toInt().coerceIn(0, 19)
            val sc = 2.0.pow(z - zi)
            for ((tz, tx, ty) in TileStore.cover(zi, left / sc, top / sc, w / sc, h / sc)) {
                val img = tiles.get(tz, tx, ty) ?: continue
                val ox = (tx * Mercator.TILE * sc - left)
                val oy = (ty * Mercator.TILE * sc - top)
                val sz = (Mercator.TILE * sc).roundToInt() + 1
                drawImage(img, IntOffset.Zero, IntSize(img.width, img.height), IntOffset(ox.roundToInt(), oy.roundToInt()), IntSize(sz, sz), colorFilter = darkTiles)
                shown++
            }
        }
        if (shown == 0) {
            val mpp = Mercator.metresPerPixel(Mercator.lat(cy / k, 0.0), z)
            val cell = niceMetres(mpp * w / 5) / mpp
            if (cell > 8) {
                val gx0 = -(left % cell).toFloat()
                val gy0 = -(top % cell).toFloat()
                var gx = gx0
                while (gx < w) { drawLine(Color(0xFF3DDCFF).copy(alpha = 0.06f), Offset(gx, 0f), Offset(gx, h), 1f); gx += cell.toFloat() }
                var gy = gy0
                while (gy < h) { drawLine(Color(0xFF3DDCFF).copy(alpha = 0.06f), Offset(0f, gy), Offset(w, gy), 1f); gy += cell.toFloat() }
            }
            drawCircle(Brush.radialGradient(listOf(P.Violet.copy(alpha = 0.10f), Color.Transparent), Offset(w / 2, h / 2), max(w, h) * 0.7f), max(w, h) * 0.7f, Offset(w / 2, h / 2))
        }
        // the trail, run by run in its heart colour, drawn in as it appears
        val upto = (kept.size * appear).toInt()
        for (r in runs) {
            if (r.from >= upto) break
            val p = Path()
            val end = min(r.to, upto)
            var lx = 0f
            var ly = 0f
            for (i in r.from..end) {
                val x = sx(wx[i])
                val y = sy(wy[i])
                // points under 1.5 px from the last one drawn add nothing on screen: skipped, so a long run stays cheap
                if (i == r.from) { p.moveTo(x, y); lx = x; ly = y } else if (i == end || abs(x - lx) + abs(y - ly) > 1.5f) { p.lineTo(x, y); lx = x; ly = y }
            }
            val c = trailColor(r.zone)
            drawPath(p, c.copy(alpha = 0.18f), style = Stroke(10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(p, c, style = Stroke(3.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (kept.isNotEmpty()) {
            val s0 = Offset(sx(wx[0]), sy(wy[0]))
            drawCircle(Color.White, 6.dp.toPx(), s0, style = Stroke(2.dp.toPx()))
            val last = min(upto, kept.size - 1)
            val head = if (live && hx != null && hy != null && appear >= 1f) Offset(sx(hx), sy(hy)) else Offset(sx(wx[last]), sy(wy[last]))
            val b = if (live) beat(t, bpm) else 0.5f + 0.5f * sin(t * 3f)
            val hc = trailColor(trailIndex(zones, bpm ?: kept.getOrNull(last)?.bpm))
            drawCircle(hc.copy(alpha = 0.18f + 0.3f * b), (10f + 9f * b).dp.toPx(), head)
            drawCircle(Color.White, 4.5.dp.toPx(), head)
        } else if (hx != null && hy != null) {
            drawCircle(P.Cyan.copy(alpha = 0.3f), 12.dp.toPx(), Offset(sx(hx), sy(hy)))
            drawCircle(Color.White, 4.dp.toPx(), Offset(sx(hx), sy(hy)))
        }
        // scale bar
        val mpp = Mercator.metresPerPixel(Mercator.lat(cy / k, 0.0), z)
        val m = niceMetres(mpp * w * 0.22)
        val px = (m / mpp).toFloat()
        val y = h - 12.dp.toPx()
        val x0 = 12.dp.toPx()
        drawLine(Color.White.copy(alpha = 0.8f), Offset(x0, y), Offset(x0 + px, y), 2.dp.toPx(), cap = StrokeCap.Round)
        label(tm, if (m >= 1000) "${(m / 1000).toInt()} km" else "${m.toInt()} m", Offset(x0, y - 16.dp.toPx()), txt(10.sp, P.Ink, FontWeight.Bold, mono = true))
        if (shown > 0) {
            val l = tm.measure(TileStore.ATTRIBUTION, txt(9.sp, P.Ink))
            drawRoundRect(Color(0xCC070B14), Offset(w - l.size.width - 10.dp.toPx(), h - l.size.height - 6.dp.toPx()), Size(l.size.width + 8.dp.toPx(), l.size.height + 4.dp.toPx()), CornerRadius(4.dp.toPx()))
            drawText(l, topLeft = Offset(w - l.size.width - 6.dp.toPx(), h - l.size.height - 4.dp.toPx()))
        }
    }
}

/** 1, 2 or 5 times a power of ten metres, at most [m]. */
internal fun niceMetres(m: Double): Double {
    if (m <= 1) return 1.0
    val p = 10.0.pow(floor(kotlin.math.log10(m)))
    return listOf(5.0, 2.0, 1.0).map { it * p }.first { it <= m }
}

/** D10: a workout's phone track, small, in heart colours. */
@Composable
internal fun MiniTrail(pts: List<Pt>, zones: Zones?, modifier: Modifier) {
    val appear = reveal(300, 1400)
    val xy = remember(pts) { TrackMath.local(pts) }
    val runs = remember(pts, zones) { TrackMath.runs(pts) { trailIndex(zones, it) } }
    Canvas(modifier) {
        if (xy.size < 2) return@Canvas
        val minX = xy.minOf { it.first }
        val maxX = xy.maxOf { it.first }
        val minY = xy.minOf { it.second }
        val maxY = xy.maxOf { it.second }
        val pad = 8.dp.toPx()
        val s = min((size.width - 2 * pad) / max(1f, maxX - minX), (size.height - 2 * pad) / max(1f, maxY - minY))
        val ox = (size.width - (maxX - minX) * s) / 2
        val oy = (size.height - (maxY - minY) * s) / 2
        fun o(i: Int) = Offset(ox + (xy[i].first - minX) * s, size.height - (oy + (xy[i].second - minY) * s))
        val upto = (xy.size * appear).toInt()
        for (r in runs) {
            if (r.from >= upto) break
            val p = Path()
            for (i in r.from..min(r.to, upto)) { val q = o(i); if (i == r.from) p.moveTo(q.x, q.y) else p.lineTo(q.x, q.y) }
            drawPath(p, trailColor(r.zone).copy(alpha = 0.2f), style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(p, trailColor(r.zone), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        drawCircle(Color.White, 3.dp.toPx(), o(0))
    }
}

// ---------------------------------------------------------------- D4: route replay in 3D

private class Prep(val x: FloatArray, val y: FloatArray, val h: FloatArray, val bpm: IntArray, val km: FloatArray, val t: LongArray)

/**
 * D4: the route as a ribbon standing on the ground, its height the heart rate, turning slowly. A marker replays the
 * route on its own; drag along the chart to scrub it by finger.
 */
@Composable
internal fun Ribbon3D(pts: List<Pt>, zones: Zones?, modifier: Modifier) {
    val clock = LocalClock.current
    val tilt = LocalTilt.current
    val tm = rememberTextMeasurer()
    val appear = reveal(250, 1800)
    var scrub by remember { mutableStateOf<Float?>(null) }
    val hm = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
    val prep = remember(pts) {
        val step = max(1, pts.size / 220)
        val kept = pts.filterIndexed { i, _ -> i % step == 0 || i == pts.size - 1 }
        if (kept.size < 2) return@remember Prep(FloatArray(0), FloatArray(0), FloatArray(0), IntArray(0), FloatArray(0), LongArray(0))
        val xy = TrackMath.local(kept)
        val cxm = (xy.minOf { it.first } + xy.maxOf { it.first }) / 2
        val cym = (xy.minOf { it.second } + xy.maxOf { it.second }) / 2
        val rad = xy.maxOf { max(abs(it.first - cxm), abs(it.second - cym)) }.coerceAtLeast(1f)
        var last = kept.firstNotNullOfOrNull { it.bpm } ?: 0
        val bpm = IntArray(kept.size) { i -> (kept[i].bpm ?: last).also { last = it } }
        val lo = (bpm.filter { it > 0 }.minOrNull() ?: 60) - 5
        val hi = max(bpm.maxOrNull() ?: 160, lo + 20)
        var d = 0.0
        val km = FloatArray(kept.size) { i -> if (i > 0) d += TrackMath.dist(kept[i - 1], kept[i]); (d / 1000).toFloat() }
        Prep(
            FloatArray(kept.size) { (xy[it].first - cxm) / rad }, FloatArray(kept.size) { (xy[it].second - cym) / rad },
            FloatArray(kept.size) { if (bpm[it] <= 0) 0.08f else 0.12f + 0.78f * (bpm[it] - lo) / (hi - lo).toFloat() }, bpm, km, LongArray(kept.size) { kept[it].t },
        )
    }
    Canvas(
        modifier.pointerInput(Unit) {
            detectDragGestures(onDragEnd = { scrub = null }, onDragCancel = { scrub = null }) { c, _ -> scrub = (c.position.x / size.width).coerceIn(0f, 1f) }
        }.pointerInput(Unit) { detectTapGestures(onPress = { scrub = (it.x / size.width).coerceIn(0f, 1f); tryAwaitRelease(); scrub = null }) },
    ) {
        val n = prep.x.size
        if (n < 2) return@Canvas
        val t = clock.value
        val c = Offset(size.width / 2, size.height * 0.60f)
        val r = min(size.width * 0.42f, size.height * 0.62f)
        val yaw = t * 0.16f + tilt.value.x * 0.02f
        val elev = 0.62f + tilt.value.y * 0.01f
        val cy = cos(yaw)
        val sy = sin(yaw)
        val ce = cos(elev)
        val se = sin(elev)
        fun p(i: Int, up: Float): Pair<Offset, Float> {
            val gx = prep.x[i] * cy - prep.y[i] * sy
            val gy = prep.x[i] * sy + prep.y[i] * cy
            val depth = gy * ce - up * se
            val sc = 3.4f / (3.4f + depth)
            return Offset(c.x + gx * r * sc, c.y - (up * ce + gy * se) * r * sc * 0.9f) to depth
        }
        // ground shadow of the route
        val ground = Path()
        for (i in 0 until n) { val q = p(i, 0f).first; if (i == 0) ground.moveTo(q.x, q.y) else ground.lineTo(q.x, q.y) }
        drawPath(ground, Color.White.copy(alpha = 0.16f), style = Stroke(1.2.dp.toPx(), join = StrokeJoin.Round))
        val upto = max(2, (n * appear).toInt())
        val order = (0 until upto - 1).sortedByDescending { (p(it, 0f).second + p(it + 1, 0f).second) }
        for (i in order) {
            val a0 = p(i, 0f).first
            val b0 = p(i + 1, 0f).first
            val a1 = p(i, prep.h[i] * appear).first
            val b1 = p(i + 1, prep.h[i + 1] * appear).first
            val col = trailColor(trailIndex(zones, prep.bpm[i + 1].takeIf { it > 0 }))
            val quad = Path().apply { moveTo(a0.x, a0.y); lineTo(b0.x, b0.y); lineTo(b1.x, b1.y); lineTo(a1.x, a1.y); close() }
            drawPath(quad, Brush.verticalGradient(listOf(col.copy(alpha = 0.75f), col.copy(alpha = 0.12f)), min(a1.y, b1.y), max(a0.y, b0.y)))
            drawLine(col, a1, b1, 2.dp.toPx(), cap = StrokeCap.Round)
        }
        val f = scrub ?: fract(t / 14f)
        val k = (f * (n - 1)).roundToInt().coerceIn(0, upto - 1)
        val g = p(k, 0f).first
        val top = p(k, prep.h[k] * appear).first
        val col = trailColor(trailIndex(zones, prep.bpm[k].takeIf { it > 0 }))
        drawLine(Color.White.copy(alpha = 0.85f), g, top, 1.5.dp.toPx())
        drawCircle(col.copy(alpha = 0.35f), 11.dp.toPx(), top)
        drawCircle(Color.White, 4.dp.toPx(), top)
        tipBox(tm, "${hm.format(Instant.ofEpochMilli(prep.t[k]))}  ${String.format(Locale.US, "%.2f km", prep.km[k])}" + (prep.bpm[k].takeIf { it > 0 }?.let { "  $it bpm" } ?: ""), size.width / 2, col)
    }
}

// ---------------------------------------------------------------- D3: heart against slope

/** D3: each ~100 m stretch as a dot: its grade against the heart rate on it, with the straight-line fit. */
@Composable
internal fun SlopeScatter(sp: List<SlopePoint>, perGrade: Double?, zones: Zones?, modifier: Modifier) {
    val tm = rememberTextMeasurer()
    val appear = reveal(250, 1200)
    Canvas(modifier) {
        val gut = 30.dp.toPx()
        val w = size.width - gut
        val h = size.height - 16.dp.toPx()
        if (sp.isEmpty()) {
            label(tm, "needs 100 m stretches with height and heart rate", Offset(size.width / 2, h / 2), txt(11.sp, P.Dim), true)
            return@Canvas
        }
        val gMax = max(4.0, sp.maxOf { abs(it.grade) }).coerceAtMost(25.0)
        val bLo = sp.minOf { it.bpm } - 5
        val bHi = max(sp.maxOf { it.bpm } + 5, bLo + 20)
        fun x(g: Double) = gut + ((g.coerceIn(-gMax, gMax) + gMax) / (2 * gMax) * w).toFloat()
        fun y(b: Double) = (h - (b - bLo) / (bHi - bLo) * h).toFloat()
        drawLine(Color.White.copy(alpha = 0.18f), Offset(x(0.0), 0f), Offset(x(0.0), h), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 6f)))
        for (b in listOf(bLo + 5, (bLo + bHi) / 2, bHi - 5)) {
            drawLine(Color.White.copy(alpha = 0.05f), Offset(gut, y(b.toDouble())), Offset(size.width, y(b.toDouble())), 1f)
            label(tm, "$b", Offset(0f, y(b.toDouble()) - 7.dp.toPx()), txt(10.sp, P.Dim, mono = true))
        }
        label(tm, String.format(Locale.US, "-%.0f%%", gMax), Offset(gut, h + 3.dp.toPx()), txt(10.sp, P.Dim, mono = true))
        label(tm, "flat", Offset(x(0.0), h + 9.dp.toPx()), txt(10.sp, P.Dim, mono = true), true)
        val l = tm.measure(String.format(Locale.US, "+%.0f%%", gMax), txt(10.sp, P.Dim, mono = true))
        drawText(l, topLeft = Offset(size.width - l.size.width, h + 3.dp.toPx()))
        if (perGrade != null) {
            val mx = sp.map { it.grade }.average()
            val my = sp.map { it.bpm.toDouble() }.average()
            val a = Offset(x(-gMax), y(my + perGrade * (-gMax - mx)))
            val b = Offset(x(gMax), y(my + perGrade * (gMax - mx)))
            clipRect(left = gut, bottom = h) { drawLine(P.Pink.copy(alpha = 0.7f), a, Offset(a.x + (b.x - a.x) * appear, a.y + (b.y - a.y) * appear), 2.dp.toPx(), cap = StrokeCap.Round) }
        }
        sp.forEachIndexed { i, s ->
            if (i > sp.size * appear) return@forEachIndexed
            val c = trailColor(trailIndex(zones, s.bpm))
            val o = Offset(x(s.grade), y(s.bpm.toDouble()))
            drawCircle(c.copy(alpha = 0.3f), 6.dp.toPx(), o)
            drawCircle(c, 3.dp.toPx(), o)
        }
    }
}

// ---------------------------------------------------------------- small shared pieces

private fun DrawScope.label(tm: TextMeasurer, text: String, at: Offset, style: TextStyle, center: Boolean = false) {
    val l = tm.measure(text, style)
    drawText(l, topLeft = if (center) Offset(at.x - l.size.width / 2f, at.y - l.size.height / 2f) else at)
}

private fun DrawScope.tipBox(tm: TextMeasurer, text: String, x: Float, color: Color) {
    val l = tm.measure(text, txt(11.sp, P.Ink, FontWeight.SemiBold, mono = true))
    val pad = 7.dp.toPx()
    val w = l.size.width + pad * 2
    val h = l.size.height + pad * 1.4f
    val left = (x - w / 2).coerceIn(0f, max(0f, size.width - w))
    drawRoundRect(Color(0xF0101522), Offset(left, 0f), Size(w, h), CornerRadius(8.dp.toPx()))
    drawRoundRect(color.copy(alpha = 0.7f), Offset(left, 0f), Size(w, h), CornerRadius(8.dp.toPx()), style = Stroke(1.dp.toPx()))
    drawText(l, topLeft = Offset(left + pad, pad * 0.7f))
}

/** A small line chart of recent values (steps a minute, recovery drops). */
@Composable
internal fun MiniLine(values: List<Int>, color: Color, modifier: Modifier, bars: Boolean = false) {
    val appear = reveal(200, 1100)
    Canvas(modifier) {
        if (values.isEmpty()) return@Canvas
        val hi = max(1, values.max()).toFloat()
        val w = size.width
        val h = size.height
        if (bars) {
            val bw = w / max(values.size, 8)
            values.forEachIndexed { i, v ->
                val bh = max(2f, v / hi * h * appear)
                val last = i == values.size - 1
                drawRoundRect(if (last) color else color.copy(alpha = 0.45f), Offset(i * bw + bw * 0.15f, h - bh), Size(bw * 0.7f, bh), CornerRadius(2.dp.toPx()))
            }
            return@Canvas
        }
        if (values.size < 2) return@Canvas
        val p = Path()
        values.forEachIndexed { i, v ->
            val x = i * w / (values.size - 1)
            val y = h - v / hi * h * 0.9f * appear
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        drawPath(p, color.copy(alpha = 0.2f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(p, color, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
