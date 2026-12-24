package app.small.airlive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 5.0 REDLINE kit (design/styles/KIT.md sections 1.2-1.6, 2, 3, 6): the parts the REDLINE pages are built from. Every
 * moving part reads its clock only in the draw or layer phase (no per-frame recomposition), stands still and complete
 * with animations off and in renders (LocalStill), and moves on the heart only when the band reports a real beat.
 */

// ---------------------------------------------------------------- the beat (KIT 1.5 SHAKE, 4.2 shift lights)

/** One screen's view of the band's newest beat: [e] = e^(-5.5 ph), [ph] = how far through its interval (0..1). Read in draw only. */
@Stable
class BeatPulse(e0: Float = 0f, ph0: Float = 1f) {
    val e = mutableFloatStateOf(e0)
    val ph = mutableFloatStateOf(ph0)
}

private val PULSE_AGE: ThreadLocal<FloatArray> = ThreadLocal.withInitial { FloatArray(1) }

/** The pulse at [t] on the feed's clock: no beat (or none in the last 2.5 s) = e 0, nothing moves. */
/** [beatAt] written straight into [p] (the frame loop: nothing allocated). */
internal fun beatInto(beats: BeatFeed, t: Float, p: BeatPulse) {
    val a = PULSE_AGE.get()!!
    if (beats.ages(t, a) < 1 || a[0] > 2.5f) { p.e.floatValue = 0f; p.ph.floatValue = 1f; return }
    val rr = beats.rr(t).takeIf { it > 0f } ?: 1f
    val ph = (a[0] / rr).coerceIn(0f, 1f)
    p.e.floatValue = exp(-5.5f * ph); p.ph.floatValue = ph
}

internal fun beatAt(beats: BeatFeed, t: Float): Pair<Float, Float> {
    val a = PULSE_AGE.get()!!
    if (beats.ages(t, a) < 1 || a[0] > 2.5f) return 0f to 1f
    val rr = beats.rr(t).takeIf { it > 0f } ?: 1f
    val ph = (a[0] / rr).coerceIn(0f, 1f)
    return exp(-5.5f * ph) to ph
}

/**
 * The beat of the band for this screen while [live]: a frame loop writes [BeatPulse] (draw-phase readers only). Still
 * (animations off, renders) or no reading = e 0 for good. A fixed moment (LocalPulseAt, the demo clip) is computed once.
 */
@Composable
fun rememberBeatPulse(live: Boolean): BeatPulse {
    val beats = LocalBeats.current
    val at = LocalPulseAt.current
    if (at != null) return remember(at, live) { if (live) beatAt(beats, at).let { BeatPulse(it.first, it.second) } else BeatPulse() }
    val p = remember { BeatPulse() }
    // 6.0 C-92: auto-lite (battery saver, a slow phone, a hot phone) stops the beat as Remove animations does
    val still = LocalStill.current || Lite.on
    if (live && !still) LaunchedEffect(beats) {
        // the band's clock zero is shared with every pulse on screen (read each frame, as another may move it); it is
        // moved here only once it is an hour old (a float clock loses precision)
        if (beats === Band.feed && System.nanoTime() - Band.clockStartNanos > 3_600_000_000_000L) Band.clockStartNanos = System.nanoTime()
        val own = System.nanoTime()
        try {
            while (true) withFrameNanos { now ->
                val t0 = if (beats === Band.feed) Band.clockStartNanos else own
                beatInto(beats, (now - t0) / 1e9f, p) // 6.0 C-92: no Pair a frame
            }
        } finally { p.e.floatValue = 0f; p.ph.floatValue = 1f }
    }
    return p
}

// ---------------------------------------------------------------- slam-in (KIT 1.5 SLAM) and the number roll

private val SLAM_EASE = CubicBezierEasing(0.25f, 0.6f, 0.3f, 1f)

/** KIT SLAM keyframes at linear progress [p]: (x dp, skewX deg, scaleX) at 0 / .58 / .78 / 1, eased within each step. */
internal fun slamAt(p: Float): Triple<Float, Float, Float> {
    val k = listOf(0f to Triple(560f, -28f, 1.45f), 0.58f to Triple(-13f, 5f, 0.97f), 0.78f to Triple(5f, -2f, 1.01f), 1f to Triple(0f, 0f, 1f))
    if (p >= 1f) return Triple(0f, 0f, 1f)
    if (p <= 0f) return k[0].second
    val i = (0 until 3).first { p <= k[it + 1].first }
    val (a, va) = k[i]; val (b, vb) = k[i + 1]
    val f = SLAM_EASE.transform((p - a) / (b - a))
    fun l(x: Float, y: Float) = x + (y - x) * f
    return Triple(l(va.first, vb.first), l(va.second, vb.second), l(va.third, vb.third))
}

/**
 * The demo clip's pinned effect clock: [t] = seconds since the page opened; during a tab change [wipe] = how far the
 * livery band has crossed (0..1) and [wipeDir] its way. While it is set, the page-open parts (slam-in, the segment
 * sweep, the finish flag, the wipe) draw that moment and nothing animates by itself. Null in the app and in renders.
 */
class FxAt(val t: Float, val wipe: Float? = null, val wipeDir: Int = 1)

val LocalFxAt = androidx.compose.runtime.staticCompositionLocalOf<FxAt?> { null }

/** The slam-in's transform at progress [p] (read in the layer and draw phases only). */
private fun Modifier.slamBy(p: () -> Float, lite: Boolean): Modifier = this
    .graphicsLayer {
        val (x, _, sx) = slamAt(p())
        translationX = x * density
        if (!lite) { scaleX = sx; transformOrigin = TransformOrigin(0.5f, 0.5f) }
    }
    .drawWithContent {
        val (_, sk, _) = slamAt(p())
        if (lite || sk == 0f) drawContent()
        else withTransform({
            val m = Matrix(); m.values[Matrix.SkewX] = kotlin.math.tan(sk * PI.toFloat() / 180f)
            translate(size.width / 2f, size.height / 2f); transform(m); translate(-size.width / 2f, -size.height / 2f)
        }) { this@drawWithContent.drawContent() }
    }

/**
 * A part that arrives at speed from the right, smeared, and overshoots (0.52 s after [delayMs]); once per composition.
 * Animations off: in place at once. Lite: no smear (no skew or stretch), the slide only.
 */
@Composable
fun Modifier.slamIn(delayMs: Int = 0): Modifier {
    val fx = LocalFxAt.current
    if (fx != null) {
        val at = ((fx.t * 1000f - delayMs) / 520f).coerceIn(0f, 1f)
        return if (at >= 1f) this else slamBy({ at }, Lite.on)
    }
    // round 5 (section 4): auto-lite (battery saver, a slow or hot phone) is motion off, as Remove animations: no entrance
    val still = LocalStill.current || LocalPulseAt.current != null || Lite.on
    val p = remember { Animatable(if (still) 1f else 0f) }
    if (!still) LaunchedEffect(Unit) { delay(delayMs.toLong()); p.animateTo(1f, tween(520, easing = LinearEasing)) }
    if (still) return this
    return slamBy({ p.value }, Lite.on)
}

// ---------------------------------------------------------------- numerals (KIT 1.3 / 1.4: red offset print + carbon stroke)

/** Saira's figure height (cap 0.688 plus the italic's overshoot) and the room a comma's tail needs below the baseline, in em. */
private const val DIGIT = 0.70f
private const val TAIL = 0.15f

/**
 * A REDLINE numeral: printed twice, the RED copy offset (+0.026 em, +0.023 em), then the BONE face with a CARBON stroke
 * (0.018 em) on top. [em] is the type size before fitting: it shrinks to the width it is given, never grows with
 * the text size (it is already giant). Its box is cap-high (+ the comma's tail), so it sits on its baseline with no line
 * gap. [pulse]: on each real beat the face kicks (scale 1 + .04 e), shakes (5 sin(36 ph) e dp) and the red copy slides out.
 * The number arrives from 60 dp right on a spring when it changes (KIT 1.5 "numbers arrive").
 */
@Composable
fun Numeral(
    text: String, em: Dp, modifier: Modifier = Modifier, family: FontFamily = Saira.hero, face: Color = Rl.BONE,
    shade: Color? = Rl.RED, stroke: Color? = Rl.CARBON, pulse: BeatPulse? = null, talk: String? = null, alignEnd: Boolean = false,
) {
    val tm = rememberTextMeasurer(cacheSize = 8)
    val d = LocalDensity.current
    val still = LocalStill.current || Lite.on // round 5: no roll under auto-lite
    val roll = remember { Animatable(0f) }
    val first = remember { mutableIntStateOf(1) }
    LaunchedEffect(text) {
        if (first.intValue == 1) { first.intValue = 0; return@LaunchedEffect }
        if (still) return@LaunchedEffect
        roll.snapTo(1f); roll.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 520f))
    }
    LocalShown.current?.add(text) // 6.0 C-97: the page-level agreement test reads the numerals too
    BoxWithConstraints(modifier.semantics { contentDescription = talk ?: text }) {
        val maxW = constraints.maxWidth.toFloat()
        // measure at the wanted size, then fit the width (the slant and the red copy included)
        val want = with(d) { em.toPx() }
        // measured at font scale 1: the size is in dp already (Android 14's non-linear text scaling would shrink it)
        val flat = Density(d.density, 1f)
        fun style(px: Float) = TextStyle(fontFamily = family, fontWeight = FontWeight.Black, fontSize = (px / d.density).sp, fontFeatureSettings = "tnum, lnum", lineHeight = TextUnit.Unspecified)
        val probe = remember(text, want, family) { tm.measure(text, style(want), softWrap = false, maxLines = 1, density = flat) }
        val wFull = probe.size.width + want * 0.2f
        val px = if (constraints.hasBoundedWidth && wFull > maxW) want * maxW / wFull else want
        val lay = remember(text, px, family) { if (px == want) probe else tm.measure(text, style(px), softWrap = false, maxLines = 1, density = flat) }
        val w = lay.size.width + px * 0.2f
        // the box: a little air over the digits' tops, the comma's tail only when there is one, room for the red print
        val pad = px * 0.04f
        val tail = if (text.any { it == ',' || it == '.' }) TAIL else 0f
        val h = pad + px * (DIGIT + tail + 0.04f)
        val top = lay.firstBaseline - DIGIT * px - pad
        val boxW = with(d) { w.toDp() }
        // round 5 C-92: the outline's draw style is made once per size, not on every frame of a beat
        val strokeStyle = remember(px) { Stroke(width = px * 0.036f, join = StrokeJoin.Miter) }
        Canvas(Modifier.size(boxW, with(d) { h.toDp() }).graphicsLayer { translationX = roll.value * 60f * density }) {
            val x0 = if (alignEnd) size.width - w else 0f
            val e = pulse?.e?.floatValue ?: 0f
            val ph = pulse?.ph?.floatValue ?: 1f
            val lite = Lite.on
            val sh = if (lite) 0f else 5f * density * sin(36f * ph) * e * (px / (300f * density)).coerceAtMost(1.2f)
            val k = 1f + (if (lite) 0.02f else 0.04f) * e
            withTransform({ scale(k, k, Offset(x0 + w * 0.4f, h * 0.55f)); translate(sh, 0f) }) {
                if (shade != null) {
                    val dx = px * 0.026f + 7f * density * e * (px / (392f * density))
                    val dy = px * 0.023f + 6f * density * e * (px / (392f * density))
                    drawText(lay, shade, Offset(x0 + dx, -top + dy), drawStyle = Fill)
                }
                // the draw style sticks to the laid-out text: every call names its own
                if (stroke != null) drawText(lay, stroke, Offset(x0, -top), drawStyle = strokeStyle)
                drawText(lay, face, Offset(x0, -top), drawStyle = Fill)
            }
        }
    }
}

// ---------------------------------------------------------------- plates, segment bars, the checkered finish

/** A slanted plate path in [x, y, w, h] (top edge pushed right by k x h). */
internal fun lean(x: Float, y: Float, w: Float, h: Float, k: Float = 0.3f): Path = Path().apply {
    val o = h * k
    moveTo(x + o, y); lineTo(x + w + o, y); lineTo(x + w, y + h); lineTo(x, y + h); close()
}

/** A checkered field (BONE and CARBON squares of [sq] px) in [x, y, w, h]; [wave] 0..1 flutters its columns once. */
internal fun DrawScope.checker(x: Float, y: Float, w: Float, h: Float, sq: Float, wave: Float = 0f) {
    val cols = max(1, (w / sq).roundToInt())
    val rows = max(1, (h / sq).roundToInt())
    val cw = w / cols; val rh = h / rows
    clipRect(x, y - h, x + w, y + h * 2) {
        for (c in 0 until cols) {
            val dy = if (wave in 0.001f..0.999f) sin(c * 0.9f - wave * 4f * PI.toFloat()) * (1f - wave) * rh * 0.8f else 0f
            for (r in 0 until rows) {
                val col = if ((r + c) % 2 == 0) Rl.BONE else Rl.CARBON
                drawRect(col, Offset(x + c * cw, y + r * rh + dy), Size(cw + 0.5f, rh + 0.5f))
            }
        }
    }
}

/**
 * KIT hGauge: a segmented progress bar of slanted segments ending in a checkered finish. Lit = BONE up to [frac], the
 * segment the value sits in YELLOW (the gap starts there), the rest [off]. [done]: every segment lit. The segments switch
 * on one per 18 ms when the bar first shows and when the value moves (no recomposition: read in draw). [wave] 0..1: the
 * flag flutters (the goal crossed, once a day).
 */
@Composable
fun SegBar(frac: Float?, done: Boolean, modifier: Modifier = Modifier, segs: Int = 25, height: Dp = 18.dp, off: Color = Rl.ASPHALT, finish: Boolean = true, wave: Animatable<Float, *>? = null) {
    val fx = LocalFxAt.current
    val still = LocalStill.current || LocalPulseAt.current != null || fx != null || Lite.on // round 5: auto-lite fills at once
    val lit = if (done) segs.toFloat() else ((frac ?: 0f).coerceIn(0f, 1f) * segs)
    val shown = remember { Animatable(if (still) lit else 0f) }
    LaunchedEffect(lit, still) {
        if (still) shown.snapTo(lit)
        else shown.animateTo(lit, tween((kotlin.math.abs(lit - shown.value) * 18f).roundToInt().coerceAtLeast(1), easing = LinearEasing))
    }
    // the clip's pinned clock: segments switch on one per 18 ms from the page's open, then the flag waves once (1.4 s)
    val fxLit = fx?.let { min(lit, max(0f, it.t * 1000f / 18f)) }
    val fxWave = fx?.let { if (wave != null && done) ((it.t - segs * 0.018f - 0.12f) / 1.4f).coerceIn(0f, 1f) else 0f }
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics { }) {
        val hh = size.height
        val fw = if (finish) hh * 2.2f else 0f
        val gap = if (finish) hh * 0.45f else 0f
        val pitch = (size.width - fw - gap - hh * 0.3f) / segs
        val sw = pitch * 0.72f
        val n = fxLit ?: shown.value
        for (i in 0 until segs) {
            val col = when {
                i + 1 <= floor(n) -> Rl.BONE
                !done && frac != null && i == floor(n).toInt() && i < segs -> Rl.YELLOW
                else -> off
            }
            drawPath(lean(i * pitch, 0f, sw, hh), col)
        }
        if (finish) {
            val x = size.width - fw
            val p = lean(x, 0f, fw - hh * 0.3f, hh)
            clipPath(p) { checker(x, 0f, fw, hh, hh / 2f, fxWave ?: wave?.value ?: 0f) }
        }
    }
}

/** A slanted plate holding a word or number (the pit board: YELLOW with CARBON, or BONE with CARBON). */
@Composable
fun Plate(bg: Color, modifier: Modifier = Modifier, k: Float = 0.2f, content: @Composable () -> Unit) {
    Box(modifier.clip(LeanShape(k, 12f)).background(bg).padding(horizontal = 14.dp, vertical = 2.dp), contentAlignment = Alignment.Center) { content() }
}

/**
 * 6.0 C-87 / P-52: one line that does not cut: set at [style], shrunk to fit the width (to [min] of its size at most).
 * For tab names, lap-board labels, readout values and the band chip, at 360 dp x 1.3.
 */
@Composable
fun TFit(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = air.text, align: androidx.compose.ui.text.style.TextAlign? = null, min: Float = 0.6f) {
    val w = LocalWords.current
    val said = if (w == null) text else w[text]
    val caps = if (Caps.on(style)) Caps.up(said) else said
    val shown = if (style.fontFeatureSettings?.contains("tnum") == true) Hyphen.narrow(caps) else caps
    val size = style.fontSize
    if (!size.isSp) { T(text, style, modifier, color, maxLines = 2, align = align); return }
    LocalShown.current?.add(caps)
    // the foundation's own auto-size (no subcomposition, so rows that ask for intrinsic sizes still measure it)
    androidx.compose.foundation.text.BasicText(
        shown, if (align != null) modifier.fillMaxWidth() else modifier,
        style = style.merge(TextStyle(color = color, textAlign = align ?: androidx.compose.ui.text.style.TextAlign.Unspecified)),
        maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = size * min, maxFontSize = size, stepSize = 0.5.sp),
    )
}

/** A small stencil section title with its grey label beside it ("24 H   HEART RATE 51-171 BPM"). */
@Composable
fun RlTitle(title: String, label: String? = null, modifier: Modifier = Modifier, color: Color = air.text) {
    Row(modifier.semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
        T(title, AirType.titleM.copy(fontSize = 19.sp, lineHeight = 24.sp), color = color, maxLines = 3)
        // 6.0 C-87: the window wraps, never cut
        if (label != null) { Spacer(Modifier.width(10.dp)); T(label, AirType.label, Modifier.weight(1f, fill = false), color = air.text2, maxLines = 4) }
    }
}

/** A label over a value, the value in Saira Italic (the telemetry readouts: AT THIS PACE, VS USUAL, STREAK). */
@Composable
fun Readout(label: String, value: String, modifier: Modifier = Modifier, color: Color = air.text, sub: String? = null) {
    Column(modifier.semantics(mergeDescendants = true) { }) {
        T(label, AirType.label, color = air.text2, maxLines = 3)
        TFit(value, AirType.numL.copy(fontSize = 30.sp, lineHeight = 34.sp), color = color) // C-87: "7h 55m" whole in a third of 360 dp
        if (sub != null) T(sub, AirType.secondary, color = air.text2, maxLines = 5)
    }
}

// ---------------------------------------------------------------- the ground (KIT 1.2 carbon twill)

/** Carbon twill behind every REDLINE screen: 4 dp bands every 8 dp at -38 degrees (cached; drawn once per size). */
fun Modifier.twill(): Modifier = drawWithCache {
    val step = 8f * density
    val band = 4f * density
    val path = Path()
    // lines at -38 deg: walk the perpendicular across the whole box
    val a = (-38.0 * PI / 180.0)
    val dx = kotlin.math.cos(a).toFloat(); val dy = kotlin.math.sin(a).toFloat()
    val nx = -dy; val ny = dx
    val diag = kotlin.math.hypot(size.width, size.height)
    val cx = size.width / 2f; val cy = size.height / 2f
    var s = -diag
    while (s <= diag) {
        val px = cx + nx * s; val py = cy + ny * s
        path.moveTo(px - dx * diag, py - dy * diag); path.lineTo(px + dx * diag, py + dy * diag)
        s += step
    }
    val st = Stroke(band)
    onDrawBehind { drawPath(path, Rl.TWILL, style = st) }
}

// ---------------------------------------------------------------- the sunstrip (KIT 4.2 top) and the gear strip (KIT 2)

/**
 * The yellow sunstrip on every REDLINE tab: the tab's name in Saira Stencil, [sub] under it, the band chip (link light
 * and battery segments; tap = the Band sheet) and Settings, all CARBON on YELLOW. Its bottom edge falls 10 dp to the left.
 */
@Composable
fun RlTopBar(title: String, sub: String?, s: UiState, show: Boolean = false) {
    val nav = LocalNav.current
    Box(Modifier.fillMaxWidth().drawBehind {
        val drop = 10f * density
        drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width, size.height - drop); lineTo(0f, size.height); close() }, Rl.YELLOW)
    }.statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(start = Space.side, end = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                // 6.0 row 4: a long tab name ("WORKOUTS") sets smaller, never cut to "WORKOU..."
                // 6.0 C-87 / P-52: the name fits (shrinks before it would cut); the window wraps to 4 lines, never cut
                CappedScale(1.3f) { TFit(title, AirType.titleL.copy(fontSize = if (title.length > 6) 25.sp else 32.sp, lineHeight = 36.sp), color = Rl.CARBON) }
                if (sub != null) CappedScale(1.5f) { T(sub, AirType.label, color = Rl.CARBON, maxLines = 6) }
            }
            // 5.2: the Show space one tap from Today (review decision, 13 Dec)
            if (show) Box(Modifier.size(Space.target).clickable(onClickLabel = "Show", role = Role.Button) { nav.open("show") }.semantics { contentDescription = "Show" },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(26.dp), tint = Rl.CARBON)
            }
            RlBandChip(s) { nav.band() }
            Box(Modifier.size(Space.target).clickable(onClickLabel = "Settings", role = Role.Button) { nav.open("settings") }.semantics { contentDescription = "Settings" },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Settings, null, Modifier.size(26.dp), tint = Rl.CARBON)
            }
        }
    }
}

/** The band in the sunstrip: a link light (solid = linked, hollow = not), 10 slanted battery segments and the percent. */
@Composable
fun RlBandChip(s: UiState, onClick: () -> Unit) {
    val now = LocalClock.current.millis()
    val note = linkCauseNote(s, now) ?: bandChipNote(s, now)
    val pct = s.batteryPct ?: s.phone.bandBattery
    val words = note?.first ?: when {
        s.connected -> "Band " + (pct?.let { Fmt.pct(it) } ?: "linked")
        s.scanning -> "Band searching"
        // 6.0 C-67: the live link is down, the band may well be on the wrist and syncing: never "off"
        else -> "Not linked"
    }
    Row(
        Modifier.heightIn(min = Space.target).clickable(onClickLabel = "Band", role = Role.Button, onClick = onClick).padding(horizontal = 6.dp)
            .semantics(mergeDescendants = true) { contentDescription = words },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(12.dp)) {
            if (s.connected) drawRect(Rl.CARBON) else drawRect(Rl.CARBON, style = Stroke(2f * density))
        }
        Spacer(Modifier.width(8.dp))
        if (note == null && s.connected && pct != null) {
            // 6.0 P-47: the battery says whose it is ("BAND 71%"), never a bare row of marks
            CappedScale(1.3f) { T("Band", AirType.label, color = Rl.CARBON, maxLines = 1) }
            Spacer(Modifier.width(6.dp))
            Canvas(Modifier.size(50.dp, 14.dp)) {
                val pitch = size.width / 10f
                val lit = (pct / 10f).roundToInt().coerceIn(0, 10)
                // all 10 as solid slanted blocks: lit CARBON, the empty ones the dim off state (like the shift lights)
                for (i in 0 until 10) drawPath(lean(i * pitch, 0f, pitch * 0.72f, size.height), if (i < lit) Rl.CARBON else Rl.BATT_OFF)
            }
            Spacer(Modifier.width(6.dp))
            CappedScale(1.3f) { T(Fmt.pct(pct).replace("\u202F", "") /* round 6 C-149: Fmt.pct's narrow no-break space */, AirType.numL.copy(fontSize = 24.sp, lineHeight = 28.sp), color = Rl.CARBON, maxLines = 1) }
        } else CappedScale(1.3f) { TFit(if (note == null && !s.connected && !s.scanning) "Not linked" else words, AirType.label, color = Rl.CARBON) }
    }
}

/**
 * KIT 2 the gear strip, flattened for five tabs: five slanted plates "1 TODAY" ... "5 TRENDS", the engaged one RED with
 * BONE words, the others PANEL 2 with GREY words; every plate a 56 dp target with its name. A checkered band under it.
 */
@Composable
fun RlBottomBar(tab: Int, onSelect: (Int) -> Unit) {
    // 6.0.1: its height (the navigation bar included) keeps the bug button above it; read as it is measured, so the
    // button is placed above it in the same frame
    Column(Modifier.fillMaxWidth().bugBar().background(Rl.CARBON).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            RL_TABS.forEachIndexed { i, name ->
                val on = i == tab
                Box(
                    Modifier.weight(1f).heightIn(min = 56.dp).clip(LeanShape(0.22f, 12f)).background(if (on) Rl.RED_PLATE else Rl.PANEL2)
                        .clickable(role = Role.Tab, onClickLabel = name) { onSelect(i) }
                        .semantics(mergeDescendants = true) { contentDescription = name; selected = on },
                    contentAlignment = Alignment.Center,
                ) {
                    CappedScale(1.15f) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 4.dp)) {
                            T("${i + 1}", AirType.numL.copy(fontSize = 24.sp, lineHeight = 24.sp), color = if (on) Rl.BONE else Rl.GREY, maxLines = 1)
                            TFit(name, if (name.length > 6) AirType.nav.copy(fontSize = AirType.nav.fontSize * 0.8f, letterSpacing = 0.sp) else AirType.nav, color = if (on) Rl.BONE else Rl.GREY) // C-87: tab names fit
                        }
                    }
                }
            }
        }
        Canvas(Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp)) { checker(0f, 0f, size.width, size.height, size.height) }
    }
}

// ---------------------------------------------------------------- the tab change (KIT 3: the livery wipe, here <= 300 ms)

/**
 * A livery band (RED core, a YELLOW stripe leading, a BONE stripe trailing) crosses the screen at -12 degrees when the
 * tab changes: right to left for a tab further right, left to right back. 280 ms; the page swaps under it at its middle.
 * Nothing with animations off or lite (the tab cuts).
 */
@Composable
fun LiveryWipe(tab: Int) {
    val fx = LocalFxAt.current
    if (fx != null) {
        // the clip's pinned clock: the band where it is at that moment (nothing when no tab change is on)
        val v = fx.wipe ?: return
        Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) { liveryBand(v, fx.wipeDir) }
        return
    }
    val still = LocalStill.current || LocalPulseAt.current != null || Lite.on
    var last by remember { mutableIntStateOf(tab) }
    var dir by remember { mutableIntStateOf(1) }
    val p = remember { Animatable(1f) }
    LaunchedEffect(tab) {
        if (tab == last) return@LaunchedEffect
        dir = if (tab > last) 1 else -1
        last = tab
        if (still) return@LaunchedEffect
        p.snapTo(0f); p.animateTo(1f, tween(WIPE_MS, easing = LinearEasing))
    }
    if (still) return
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) { liveryBand(p.value, dir) }
}

/** The livery band [v] of the way across (0..1; none at 1), right to left for [dir] 1, mirrored for -1. */
private fun DrawScope.liveryBand(v: Float, dir: Int) {
    if (v >= 1f || v < 0f) return
    val core = size.width * 1.1f
    val stripe = 40f * density
    val total = size.width + core + stripe * 2 + size.height * 0.22f
    // the band's left edge travels from the right edge to past the left one
    val x = size.width - v * total
    val m = Matrix(); m.values[Matrix.SkewX] = -0.2126f // tan 12 deg
    withTransform({ if (dir < 0) scale(-1f, 1f, Offset(size.width / 2f, size.height / 2f)); translate(0f, 0f); transform(m) }) {
        drawRect(Rl.YELLOW, Offset(x, -size.height), Size(stripe, size.height * 3))
        drawRect(Rl.RED, Offset(x + stripe, -size.height), Size(core, size.height * 3))
        drawRect(Rl.BONE, Offset(x + stripe + core, -size.height), Size(stripe, size.height * 3))
    }
}

const val WIPE_MS = 280

/** The page swaps under the band when it covers the screen. */
const val WIPE_SWAP_MS = 110

// ---------------------------------------------------------------- small shared bits

/** A REDLINE "OFF" / "NOT LINKED" pit board (6.0 P-48: the plate says what is wrong, the button what to do): a YELLOW plate with its words and a button under it. */
@Composable
fun PitNotice(title: String, words: String, action: CardAction?) {
    Column(Modifier.fillMaxWidth()) {
        Plate(Rl.YELLOW) { T(title, AirType.titleM, color = Rl.CARBON, maxLines = 3) }
        Spacer(Modifier.height(8.dp))
        T(words, AirType.body, color = air.text)
        action?.let { Spacer(Modifier.height(12.dp)); FilledButton(it.label, onClick = it.onClick) }
    }
}

/** A vertical speed line pattern on a panel (the asphalt speck): small flecks, cached. */
fun Modifier.speck(): Modifier = drawWithCache {
    val sq = 48f * density
    val pts = ArrayList<Triple<Float, Float, Boolean>>()
    var s = 7L
    fun r(): Float { s = (s * 1664525L + 1013904223L) % 4294967296L; return s / 4294967296f }
    repeat(46) { pts += Triple(r() * sq, r() * sq, it % 2 == 1) }
    onDrawBehind {
        var y = 0f
        while (y < size.height) {
            var x = 0f
            while (x < size.width) {
                for ((px, py, a) in pts) drawRect(if (a) Rl.SPECK_A else Rl.SPECK_B, Offset(x + px, y + py), Size(1.2f * density, 1.2f * density))
                x += sq
            }
            y += sq
        }
    }
}

// ---------------------------------------------------------------- Settings > Appearance > Style (5.0)

/**
 * The two styles as big preview tiles, each drawn in its own colours and type whatever the look on screen; tap = the
 * whole app changes (the activity's tree is rebuilt on the new look).
 */
@Composable
fun StylePick(current: AirLook, steps: Long? = null, onPick: (AirLook) -> Unit) {
    T("Style", AirType.label, color = air.text2)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // 6.0 P-51: Clear is out of the pick (the 6.0 page map is the only one); the tile shows their own steps (C-100)
        for (l in listOf(AirLook.REDLINE)) StyleTile(l, l == current, Modifier.weight(1f), steps) { onPick(l) }
    }
    Spacer(Modifier.height(8.dp))
    Note(current.line)
}

@Composable
private fun StyleTile(l: AirLook, on: Boolean, modifier: Modifier, steps: Long?, onClick: () -> Unit) {
    val ring = air.accent
    val shape = if (l == AirLook.REDLINE) RlShape.md else androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    Column(
        modifier.clip(shape).clickable(role = Role.RadioButton, onClickLabel = l.label, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "Style ${l.label}"; selected = on }
            .drawWithContent { drawContent(); if (on) drawOutline(shape.createOutline(size, layoutDirection, this), ring, style = Stroke(3f * density)) },
    ) {
        Box(Modifier.fillMaxWidth().height(120.dp).background(if (l == AirLook.REDLINE) Rl.CARBON else Color(0xFFF2F4F7))) {
            if (l == AirLook.REDLINE) {
                Box(Modifier.fillMaxWidth().height(26.dp).background(Rl.YELLOW).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                    // 6.0 C-100 / P-69(10): the tab is MOVE; the figure is their own steps (none before the first read)
                    androidx.compose.material3.Text("MOVE", style = TextStyle(fontFamily = Saira.stencil, fontSize = 15.sp, color = Rl.CARBON), maxLines = 1)
                }
                if (steps != null) CappedScale(1f) {
                    Box(Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 22.dp)) {
                        androidx.compose.material3.Text(Fmt.count(steps), style = TextStyle(fontFamily = Saira.hero, fontWeight = FontWeight.Black, fontSize = 52.sp, lineHeight = 52.sp, color = Rl.RED), modifier = Modifier.padding(start = 2.dp, top = 2.dp), maxLines = 1)
                        androidx.compose.material3.Text(Fmt.count(steps), style = TextStyle(fontFamily = Saira.hero, fontWeight = FontWeight.Black, fontSize = 52.sp, lineHeight = 52.sp, color = Rl.BONE), maxLines = 1)
                    }
                }
                Canvas(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 10.dp).height(8.dp)) {
                    val pitch = size.width / 14f
                    for (i in 0 until 14) drawPath(lean(i * pitch, 0f, pitch * 0.7f, size.height), if (i < 10) Rl.BONE else if (i == 10) Rl.YELLOW else Rl.ASPHALT)
                }
            } else {
                Column(Modifier.align(Alignment.Center).fillMaxWidth().padding(10.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp)) {
                    CappedScale(1f) {
                        androidx.compose.material3.Text("Steps", style = ClearType.label.copy(color = Color(0xFF5B6472)), maxLines = 1)
                        androidx.compose.material3.Text("9,284", style = ClearType.numL.copy(fontSize = 30.sp, lineHeight = 34.sp, color = Color(0xFF14171C)), maxLines = 1)
                        Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(Color(0xFFDDE2E8))) {
                            Box(Modifier.fillMaxWidth(0.9f).fillMaxHeight().clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(Color(0xFF2F6FDB)))
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(air.surface2).heightIn(min = Space.target).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            T(l.label, AirType.bodyStrong, Modifier.weight(1f), maxLines = 2)
            if (on) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = air.accent)
        }
    }
}

/** Axis labels each centred on its place (0..1 along the width), the end ones kept inside; capped at 1.5x text. */
@Composable
fun AxisRow(labels: List<Pair<Float, String>>, modifier: Modifier = Modifier) {
    CappedScale(1.5f) {
        androidx.compose.ui.layout.Layout(
            content = { for ((_, t) in labels) T(t, AirType.secondary, color = air.text2, maxLines = 1) },
            modifier = modifier.fillMaxWidth().clearAndSetSemantics { },
        ) { ms, c ->
            val ps = ms.map { it.measure(c.copy(minWidth = 0)) }
            val w = c.maxWidth
            val h = ps.maxOfOrNull { it.height } ?: 0
            layout(w, h) {
                ps.forEachIndexed { i, p -> p.place((labels[i].first * w - p.width / 2f).roundToInt().coerceIn(0, (w - p.width).coerceAtLeast(0)), 0) }
            }
        }
    }
}

/** Minutes as "12 min" / "6 h 51 m" for the boards: round 5 P-87, the one format of [Fmt.dur] on every tab and page. */
fun rlDur(min: Int): String = Fmt.dur(min)

/** Minutes as "6h51" for a lap board's bar labels (narrow). */
fun rlDurShort(min: Int): String = if (min < 60) "${min}m" else "${min / 60}h" + String.format(java.util.Locale.US, "%02d", min % 60)

/** The fraction a value is of its target, for the segment bars (null target = no bar). */
fun rlFrac(v: Double?, target: Double?): Float? = if (v == null || target == null || target <= 0.0) null else min(1.0, v / target).toFloat()

@Suppress("unused")
private fun keepImports(m: Modifier) = m.fillMaxHeight()

// ---------------------------------------------------------------- 5.0 release half: the lap board, durations, 30-day lines

/** One bar of a lap board: [value] null = nothing that day (an empty slot); [now] = the open day; [best] = flagged. */
/** [goal] = this lap's own goal when it differs from the board's line (6.0 C-75: a past day keeps that day's goal). */
class Lap(val label: String, val value: Double?, val text: String?, val now: Boolean = false, val best: Boolean = false, val goal: Double? = null)

/**
 * The lap board (KIT 6, the week's laps): one slanted bar per day against a [goal] line (YELLOW dashes), the values in
 * one row over the bars (clear of the goal line), the best day under a checkered flag, the open day YELLOW, days at or
 * over the goal BONE, under it DIM2. The day names under the bars and the goal in words under them ([goalText]). The
 * bars sweep up when the board shows (draw phase only; complete with animations off and in renders).
 */
@Composable
fun LapBoard(
    laps: List<Lap>, goal: Double?, goalText: String?, modifier: Modifier = Modifier, height: Dp = 176.dp,
    // 6.0 C-88: [lowerBetter] lights the bars at or under the goal (resting heart: the lower morning is the better one);
    // [usual] is drawn as a band; [fromLow] starts the scale just under the week's low, so 54 and 63 look apart
    lowerBetter: Boolean = false, usual: Pair<Double, Double>? = null, fromLow: Boolean = false,
) {
    val tm = rememberTextMeasurer()
    val valStyle = AirType.num.copy(fontSize = 16.sp, lineHeight = 18.sp)
    val fx = LocalFxAt.current
    val still = LocalStill.current || LocalPulseAt.current != null || fx != null || Lite.on // round 5: auto-lite draws the bars whole
    val grow = remember { Animatable(if (still) 1f else 0f) }
    if (!still) LaunchedEffect(Unit) { grow.animateTo(1f, tween(420, easing = CubicBezierEasing(0.2f, 0.8f, 0.3f, 1f))) }
    val fxGrow = fx?.let { (it.t * 1000f / 420f).coerceIn(0f, 1f) }
    val txt = air.text
    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(height).clearAndSetSemantics { }) {
            val flat = Density(density, min(fontScale, 1.3f))
            val n = laps.size.coerceAtLeast(1)
            val slot = size.width / n
            val bw = slot * 0.6f
            val valH = tm.measure("0", valStyle, density = flat).size.height.toFloat()
            val flagH = 16f * density
            val top = flagH + valH + 12f * density
            val base = size.height - 2f * density
            val have = laps.mapNotNull { it.value }
            val most = max(have.maxOrNull() ?: 0.0, usual?.second ?: 0.0)
            val low = if (!fromLow) 0.0 else (listOfNotNull(have.minOrNull(), usual?.first).minOrNull() ?: 0.0).let { kotlin.math.floor(it / 5.0) * 5.0 - 5.0 }.coerceAtLeast(0.0)
            val scale = (if (fromLow) max(goal ?: 0.0, most) + (most - low) * 0.08 else max(goal?.let { it * 1.12 } ?: 0.0, most * 1.04)).takeIf { it > low } ?: (low + 1.0)
            fun y(v: Double) = (base - ((v - low) / (scale - low)).toFloat() * (base - top))
            val g = fxGrow ?: grow.value
            // 6.0 C-88: the usual as a band behind the bars
            usual?.let { (a, b) -> drawRect(Rl.YELLOW.copy(alpha = 0.16f), Offset(0f, y(b)), Size(size.width, (y(a) - y(b)).coerceAtLeast(2f * density))) }
            // the base line
            drawRect(Rl.TRACE, Offset(0f, base), Size(size.width, 2f * density))
            laps.forEachIndexed { i, l ->
                val cx = slot * i + slot / 2f
                val v = l.value ?: return@forEachIndexed
                val bh = ((base - y(v)) * g).coerceAtLeast(if (v > 0) 3f * density else 0f)
                val k = min(0.12f, 8f * density / bh.coerceAtLeast(1f))
                val lg = l.goal ?: goal
                val col = when { l.now -> Rl.YELLOW; lg == null -> Rl.BONE; (if (lowerBetter) v <= lg else v >= lg) -> Rl.BONE; else -> Rl.MISS } // round 5 C-110
                if (bh > 0f) drawPath(lean(cx - bw / 2f - bh * k / 2f, base - bh, bw, bh, k), col)
                if (g >= 0.98f && l.text != null) {
                    val t = tm.measure(l.text, valStyle, density = flat)
                    // the values sit in one row over the bars (a timing screen), clear of the goal line
                    val ty = flagH
                    val tx = (cx - t.size.width / 2f).coerceIn(0f, size.width - t.size.width)
                    drawText(t, if (l.now) Rl.YELLOW else txt, Offset(tx, ty))
                    if (l.best) {
                        // a checkered flag on a pole over the best day
                        val fy = ty - flagH + 2f * density
                        val px = cx - 7f * density
                        drawRect(Rl.BONE, Offset(px, fy), Size(2f * density, flagH - 2f * density))
                        checker(px + 2f * density, fy, 14f * density, 9f * density, 4.5f * density)
                    }
                }
            }
            goal?.let { gv ->
                val gy = y(gv)
                var x = 0f
                while (x < size.width) { drawRect(Rl.YELLOW, Offset(x, gy - 1f * density), Size(10f * density, 2.5f * density)); x += 16f * density }
            }
        }
        Spacer(Modifier.height(4.dp))
        CappedScale(1.3f) {
            Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
                // 6.0 C-87 / P-52: each day's label fits its bar ("TODAY", "11/10"), never "TO…"; a dated row
                // (8 weeks, "11/10") starts one size smaller for every label so they read as one row
                val dated = laps.count { it.label.length >= 4 } > 1
                val ls = if (dated) AirType.label.copy(fontSize = AirType.label.fontSize * 0.8f) else AirType.label
                laps.forEach { l -> TFit(l.label, ls, Modifier.weight(1f).padding(horizontal = 2.dp), color = if (l.now) Rl.YELLOW else air.text2, align = androidx.compose.ui.text.style.TextAlign.Center, min = 0.5f) }
            }
        }
        if (goalText != null) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(26.dp, 4.dp)) { drawRect(Rl.YELLOW, size = Size(10f * density, size.height)); drawRect(Rl.YELLOW, Offset(16f * density, 0f), Size(10f * density, size.height)) }
                Spacer(Modifier.width(8.dp))
                T(goalText, AirType.secondary, Modifier.weight(1f, fill = false), color = air.text2) // round 6 P-96: the whole legend, never cut
            }
        }
    }
}

/** A duration as giant numerals with their units in their own case: "7 h 16 m" (hours and minutes as two numerals). */
@Composable
fun DurNumeral(min: Int, em: Dp, modifier: Modifier = Modifier, face: Color = Rl.BONE) {
    val unit: @Composable (String) -> Unit = { u ->
        CappedScale(1.3f) { T(u, AirType.unit.copy(fontSize = 30.sp, lineHeight = 30.sp), Modifier.padding(start = 2.dp, end = 10.dp, bottom = 6.dp), color = air.text2, maxLines = 1) }
    }
    Row(modifier.clearAndSetSemantics { contentDescription = Fmt.dur(min).replace('\u00A0', ' ') }, verticalAlignment = Alignment.Bottom) {
        val h = min / 60
        val mm = if (h > 0) String.format(java.util.Locale.US, "%02d", min % 60) else "${min % 60}"
        // the units are measured first; the two numbers share what is left by their length (each shrinks to its share)
        if (h > 0) { Numeral("$h", em, Modifier.weight("$h".length.toFloat(), fill = false), face = face); unit("h") }
        Numeral(mm, em, Modifier.weight(mm.length.toFloat(), fill = false), face = face); unit(if (h > 0) "m" else "min")
    }
}

/**
 * A 30-day line in REDLINE (KIT 6): the area under it in TRACE, the line BONE, gaps left as gaps, [best] (an index) under a
 * YELLOW pointer, the newest value a RED square. Decorative for TalkBack (the block says the numbers).
 */
@Composable
fun RlLine(values: List<Double?>, best: Int?, modifier: Modifier = Modifier) {
    Canvas(modifier.clearAndSetSemantics { }) {
        val nums = values.filterNotNull()
        if (nums.size < 2) return@Canvas
        val lo = nums.min(); val hi = nums.max().let { if (it - lo < 1e-9) lo + 1 else it }
        val padT = 12f * density; val padB = 4f * density
        val n = values.size
        fun x(i: Int) = if (n <= 1) size.width / 2f else 4f * density + (size.width - 12f * density) * i / (n - 1)
        fun y(v: Double) = (padT + (size.height - padT - padB) * (1 - (v - lo) / (hi - lo))).toFloat()
        val line = Path(); val area = Path()
        var pen = false; var segStart = 0f; var lastX = 0f
        fun closeArea() { if (pen) { area.lineTo(lastX, size.height); area.lineTo(segStart, size.height); area.close() } }
        values.forEachIndexed { i, v ->
            if (v == null) { closeArea(); pen = false; return@forEachIndexed }
            val px = x(i); val py = y(v)
            if (!pen) { line.moveTo(px, py); area.moveTo(px, size.height); area.lineTo(px, py); segStart = px } else { line.lineTo(px, py); area.lineTo(px, py) }
            pen = true; lastX = px
        }
        closeArea()
        drawPath(area, Rl.TRACE)
        drawPath(line, Rl.BONE, style = Stroke(2.2f * density, join = StrokeJoin.Round))
        // a lone day between gaps: a dot so it shows
        values.forEachIndexed { i, v -> if (v != null && values.getOrNull(i - 1) == null && values.getOrNull(i + 1) == null) drawRect(Rl.BONE, Offset(x(i) - 2f * density, y(v) - 2f * density), Size(4f * density, 4f * density)) }
        best?.let { b -> values.getOrNull(b)?.let { v ->
            val t = 5f * density; val bx = x(b); val by = y(v) - 4f * density
            drawPath(Path().apply { moveTo(bx - t, by - t * 1.6f); lineTo(bx + t, by - t * 1.6f); lineTo(bx, by); close() }, Rl.YELLOW)
        } }
        values.indexOfLast { it != null }.takeIf { it >= 0 }?.let { i -> val s = 8f * density; drawRect(Rl.RED, Offset(x(i) - s / 2f, y(values[i]!!) - s / 2f), Size(s, s)) }
    }
}

/** An up or down arrow (a slanted plate's tip) in [color]; [up] null = a level bar. */
@Composable
fun RlArrow(up: Boolean?, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(16.dp).clearAndSetSemantics { }) {
        val w = size.width; val h = size.height
        when (up) {
            true -> drawPath(Path().apply { moveTo(w / 2f, h * 0.1f); lineTo(w, h * 0.85f); lineTo(0f, h * 0.85f); close() }, color)
            false -> drawPath(Path().apply { moveTo(0f, h * 0.15f); lineTo(w, h * 0.15f); lineTo(w / 2f, h * 0.9f); close() }, color)
            null -> drawRect(color, Offset(0f, h * 0.4f), Size(w, h * 0.2f))
        }
    }
}

/** A REDLINE block: an asphalt panel with the cut corner, 16 dp in, opening [onClick] (one TalkBack node: [talk]). */
@Composable
fun RlBlock(talk: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier, speck: Boolean = false, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RlShape.card).background(air.surface).then(if (speck) Modifier.speck() else Modifier)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp).clearAndSetSemantics { contentDescription = talk },
        content = content,
    )
}
