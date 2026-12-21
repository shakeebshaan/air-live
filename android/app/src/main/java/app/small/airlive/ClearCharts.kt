package app.small.airlive

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Haptics on real events only (Settings > Sound and haptics > Vibrate on real events). */
val LocalHaptics = staticCompositionLocalOf { true }

// ---------------------------------------------------------------- the data a chart draws (DESIGN.md 4.8)

enum class ChartKind { LINE, BARS, RANGE }

/**
 * One chart: a slot per day (or week / month / hour). [values] null = a gap (never joined, never zero). RANGE draws
 * [lows]..[highs] with a dot at [values]. [labels] name each slot in the tooltip ("Mon 16 Nov"); [ticks] are the x-axis
 * words at slot positions. [summary] is what TalkBack reads for the whole chart.
 */
data class ChartData(
    val kind: ChartKind,
    val values: List<Double?>,
    val labels: List<String>,
    val ticks: List<Pair<Int, String>>,
    val unit: String,
    val fmt: (Double) -> String,
    val summary: String,
    val lows: List<Double?>? = null,
    val highs: List<Double?>? = null,
    val usual: Pair<Double, Double>? = null,
    val usualLabel: String? = null,
    val prev: List<Double?>? = null,
    val goal: Double? = null,
    val goalLabel: String? = null,
    /** Slots ringed and named ("Best", "Hardest"). */
    val marks: List<Pair<Int, String>> = emptyList(),
    /** Slot ranges shaded behind the series (sleep on a 24-hour chart). */
    val shade: List<IntRange> = emptyList(),
    /** One colour per slot (bars: zone colours); null = the series colour. */
    val colors: List<Color?>? = null,
    /** Fixed y bounds (null = from the data). */
    val yMin: Double? = null,
    val yMax: Double? = null,
    /** 4.13 V7: your day notes as dots under the slots they fall on (slot, the note's words); empty = none drawn. */
    val notes: List<Pair<Int, String>> = emptyList(),
)

/** 3-5 round ticks covering lo..hi. */
fun niceTicks(lo: Double, hi: Double, most: Int = 5): List<Double> {
    if (hi <= lo) return listOf(lo)
    val raw = (hi - lo) / (most - 1)
    val mag = 10.0.pow(floor(log10(raw)))
    val step = listOf(1.0, 2.0, 5.0, 10.0).map { it * mag }.first { (hi - lo) / it <= most - 1 + 1e-9 }
    val start = floor(lo / step) * step
    val end = ceil(hi / step) * step
    val out = ArrayList<Double>()
    var v = start
    while (v <= end + step * 1e-6) { out += v; v += step }
    return out
}

/** Every [n]-th slot gets a tick (about 5 across). */
fun dayTicks(dates: List<LocalDate>, today: LocalDate = LocalDate.now()): List<Pair<Int, String>> {
    if (dates.isEmpty()) return emptyList()
    val n = dates.size
    if (n <= 7) return dates.mapIndexed { i, d -> i to Fmt.weekday(d) }
    val step = max(1, (n + 4) / 5)
    return (n - 1 downTo 0 step step).map { it to Fmt.dayMonth(dates[it]) }.reversed()
}

// ---------------------------------------------------------------- the chart (axes, series, scrub, tooltip)

/**
 * A chart with both axes (unit above the y axis), the usual band, compare series, goal line, marks, and a scrub:
 * tap or drag selects a slot ([onSelect]), a guide line and a dot show it and its tooltip sits in a lane above the plot
 * (never over the data).
 * Each slot crossed while dragging ticks (CLOCK_TICK) when haptics are on.
 */
@Composable
fun AirChart(d: ChartData, selected: Int?, onSelect: ((Int) -> Unit)?, modifier: Modifier = Modifier, plot: Dp = 200.dp) {
    // axis words grow at most 1.3x; the tooltip stays at full scale (DESIGN.md 1.3)
    val full = LocalDensity.current.fontScale
    CappedScale(1.3f) { ChartBody(d, selected, onSelect, modifier, plot, full / min(full, 1.3f)) }
}

@Composable
private fun ChartBody(d: ChartData, selected: Int?, onSelect: ((Int) -> Unit)?, modifier: Modifier, plot: Dp, tipScale: Float) {
    val c = air
    val tm = rememberTextMeasurer()
    val view = LocalView.current
    val haptics = LocalHaptics.current
    val look = LocalLook.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val still = LocalStill.current
    // 4.2 G14: with Rolling numbers on, the chart draws itself in from the left when it opens and when its data changes
    val reveal = remember { androidx.compose.animation.core.Animatable(if (look.rolling && !still) 0f else 1f) }
    androidx.compose.runtime.LaunchedEffect(d.values, look.rolling, still) {
        if (look.rolling && !still) { reveal.snapTo(0f); reveal.animateTo(1f, androidx.compose.animation.core.tween(600, easing = Motion.decelerate)) } else reveal.snapTo(1f)
    }
    val sel by rememberUpdatedState(selected)
    val pick by rememberUpdatedState(onSelect)
    val axis = AirType.secondary.copy(color = c.text2)
    val tip = AirType.bodyStrong.let { it.copy(color = c.text, fontSize = it.fontSize * tipScale, lineHeight = it.lineHeight * tipScale) }
    val tipSub = AirType.secondary.let { it.copy(color = c.text2, fontSize = it.fontSize * tipScale, lineHeight = it.lineHeight * tipScale) }
    val n = d.values.size

    val nums = (d.values + (d.lows ?: emptyList()) + (d.highs ?: emptyList()) + (d.prev ?: emptyList())).filterNotNull() +
        listOfNotNull(d.goal, d.usual?.first, d.usual?.second)
    val lo0 = d.yMin ?: (nums.minOrNull() ?: 0.0).let { if (d.kind == ChartKind.BARS) min(0.0, it) else it }
    // bars always stand on 0 (negative ones hang from it)
    val hi0 = d.yMax ?: (nums.maxOrNull() ?: 1.0).let { if (d.kind == ChartKind.BARS) max(0.0, it) else it }
    val pad = if (d.kind == ChartKind.BARS || d.yMin != null) 0.0 else (hi0 - lo0).coerceAtLeast(1.0) * 0.08
    // a line of counts never gets an axis below 0 just from the padding
    val low = if (lo0 >= 0.0 && lo0 - pad < 0.0) 0.0 else lo0 - pad
    val nice = niceTicks(low, hi0 + pad, 5).let { if (it.size > 5) it.filterIndexed { i, _ -> i % 2 == 0 } else it }
    // fixed bounds: the axis runs exactly from yMin to yMax and only the round ticks inside them are labelled
    val ticks = nice.filter { (d.yMin == null || it >= d.yMin - 1e-9) && (d.yMax == null || it <= d.yMax + 1e-9) }
        .ifEmpty { listOfNotNull(d.yMin ?: nice.first(), d.yMax ?: nice.last()).distinct() }
    val yLo = d.yMin ?: ticks.first()
    val yHi = (d.yMax ?: ticks.last()).let { if (it <= yLo) yLo + 1 else it }

    val talk = buildString {
        append(d.summary)
        selected?.let { i -> d.values.getOrNull(i)?.let { v -> append(" Selected ${d.labels.getOrElse(i) { "" }}: ${d.fmt(v)}.") } }
        // 4.13 V7: your day notes (a chart with none reads exactly as before)
        if (d.notes.isNotEmpty()) {
            selected?.let { i -> d.notes.firstOrNull { it.first == i }?.let { append(" Note: ${it.second}.") } }
            append(" Your notes on this chart: " + d.notes.joinToString("; ") { (i, w) -> "${d.labels.getOrElse(i) { "" }}, $w" } + ".")
        }
    }

    val left = remember(ticks) { ticks.maxOf { tm.measure(tickWord(it), axis).size.width }.toFloat() }
    // the tooltip's lane: only on charts that can be scrubbed (or show a selection), so the height never jumps
    val density = LocalDensity.current
    val lanePx = if (onSelect != null || selected != null) {
        tm.measure("Ag", tipSub).size.height + tm.measure("Ag", tip).size.height + with(density) { 22.dp.toPx() } +
            // 4.13 V7: a line for a slot's note in the tooltip (only on a chart with notes, so the height never jumps)
            (if (d.notes.isEmpty()) 0f else tm.measure("Ag", tipSub).size.height.toFloat())
    } else tm.measure("Ag", axis).size.height / 2f + with(density) { 2.dp.toPx() } // C-9: the top tick's upper half stays inside
    val lane = with(density) { lanePx.toDp() }
    Column(modifier.fillMaxWidth()) {
        T(d.unit, AirType.secondary, color = c.text2)
        Spacer(Modifier.height(4.dp))
        Canvas(
            Modifier.fillMaxWidth().height(lane + plot + 28.dp + (if (d.notes.isEmpty()) 0.dp else NOTE_ROW))
                .clearAndSetSemantics {
                    contentDescription = talk
                    if (selected != null) stateDescription = d.labels.getOrElse(selected) { "" }
                    if (onSelect != null && n > 0) customActions = listOfNotNull(CustomAccessibilityAction("Read days") {
                        val next = ((sel ?: (n - 1)) + 1) % n
                        pick?.invoke(next); true
                    }, if (look.hear) CustomAccessibilityAction("Play as sound") { PcmPlayer.play(ChartTone.pcm(d.values)); true } else null)
                }
                .then(if (onSelect != null && n > 0) Modifier
                    .pointerInput(n, left) {
                        val l = left + 8.dp.toPx()
                        detectTapGestures { p -> slotAt(p.x, size.width.toFloat(), n, l)?.let { pick?.invoke(it) } }
                    }
                    .pointerInput(n, left) {
                        val l = left + 8.dp.toPx()
                        var last = -1
                        detectHorizontalDragGestures(onDragStart = { p ->
                            last = slotAt(p.x, size.width.toFloat(), n, l) ?: -1
                            if (last >= 0) pick?.invoke(last)
                        }) { ch, _ ->
                            val i = slotAt(ch.position.x, size.width.toFloat(), n, l) ?: return@detectHorizontalDragGestures
                            if (i != last) {
                                last = i
                                // G22: feel the chart: harder where the value is higher (a gap gives nothing)
                                if (look.feel) d.values.getOrNull(i)?.let { v -> ChartFeel.pulse(ctx, view, ChartFeel.frac(v, yLo, yHi)) }
                                else if (haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                pick?.invoke(i)
                            }
                        }
                    } else Modifier),
        ) {
            val r = reveal.value
            if (r >= 1f) drawChart(d, sel, tm, axis, tip, tipSub, ticks, yLo, yHi, c, plot.toPx(), left + 8.dp.toPx(), lanePx)
            else clipRect(right = left + 8.dp.toPx() + (size.width - left - 8.dp.toPx()) * r) {
                drawChart(d, sel, tm, axis, tip, tipSub, ticks, yLo, yHi, c, plot.toPx(), left + 8.dp.toPx(), lanePx)
            }
        }
        // G23: with Hear the chart on, the chart read out as a tone, high for high values
        if (look.hear && d.values.any { it != null }) androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
            TextButton("Hear this chart") { PcmPlayer.play(ChartTone.pcm(d.values)) }
        }
    }
}

private fun slotAt(x: Float, w: Float, n: Int, left: Float): Int? {
    if (n <= 0) return null
    val sw = (w - left) / n
    return ((x - left) / sw).toInt().coerceIn(0, n - 1)
}

private fun DrawScope.drawChart(
    d: ChartData, selected: Int?, tm: TextMeasurer, axis: TextStyle, tip: TextStyle, tipSub: TextStyle,
    ticks: List<Double>, yLo: Double, yHi: Double, c: AirColors, plotH: Float, left: Float, lane: Float,
) {
    translate(top = lane) { drawPlot(d, selected, tm, axis, ticks, yLo, yHi, c, plotH, left, lane) }
    // the tooltip, in its lane above the plot, joined to the point by the guide line
    val n = d.values.size
    selected?.takeIf { it in 0 until n && lane > 0f }?.let { i ->
        val sw = if (n > 0) (size.width - left) / n else size.width - left
        val xi = left + sw * (i + 0.5f)
        val v = d.values[i]
        val top = tm.measure(d.labels.getOrElse(i) { "" }, tipSub)
        val bot = tm.measure(v?.let { d.fmt(it) } ?: "No reading", tip)
        // 4.13 V7: "Note: <words>" under the value when the slot has a note (one line, cut to the chart's width)
        val nm = d.notes.firstOrNull { it.first == i }?.second?.let {
            tm.measure("Note: $it", tipSub, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = (size.width - left - 24.dp.toPx()).toInt().coerceAtLeast(1)))
        }
        val pw = maxOf(top.size.width, bot.size.width, nm?.size?.width ?: 0) + 24.dp.toPx()
        val ph = top.size.height + bot.size.height + (nm?.size?.height ?: 0) + 16.dp.toPx()
        val tx = (xi - pw / 2f).coerceIn(left, size.width - pw)
        drawRoundRect(c.surface2, Offset(tx, 0f), Size(pw, ph), CornerRadius(8.dp.toPx()))
        drawText(top, topLeft = Offset(tx + 12.dp.toPx(), 8.dp.toPx()))
        drawText(bot, topLeft = Offset(tx + 12.dp.toPx(), 8.dp.toPx() + top.size.height))
        nm?.let { drawText(it, topLeft = Offset(tx + 12.dp.toPx(), 8.dp.toPx() + top.size.height + bot.size.height)) }
        drawLine(c.text2, Offset(xi, ph), Offset(xi, lane), 1.dp.toPx())
    }
}

/**
 * 6.0 P-106(7): where a chart's mark word ("Highest", "Lowest", best / hardest) goes: above its point, below it, then to the
 * right or left, the first spot inside the plot that no series line runs through (a peak near the top used to get its word
 * below, on the line). [lines] are the drawn series as points (null = a gap, not joined). No clear spot: the old rule.
 * Round 7 (the "Highes●" clash, P-121's rule): never over the newest point ([dot], the scrub's dot, [dotR] round it with
 * the word's surface): the four spots, then the four corners (beside the point, so they may rise to the plot's top or drop
 * to its foot); the first inside the plot, off the dot and crossed by no line, else the one crossing the fewest lines;
 * only when every spot is outside the plot or on the dot, the old rule.
 */
internal fun markLabelSpot(
    px: Float, py: Float, w: Float, h: Float, gap: Float, lines: List<List<Pair<Float, Float>?>>,
    minX: Float, maxX: Float, minY: Float, maxY: Float,
    dot: Pair<Float, Float>? = null, dotR: Float = 0f,
): Pair<Float, Float> {
    val cx = (px - w / 2f).coerceIn(minX, (maxX - w).coerceAtLeast(minX))
    // the corners beside the point may rise to the plot's top (or drop to its foot): beside it, the word cannot cover it
    val up = (py - gap - h).coerceAtLeast(minY)
    val down = (py + gap).coerceAtMost(maxY - h)
    val spots = listOf(
        cx to py - gap - h, cx to py + gap, px + gap to py - h / 2f, px - gap - w to py - h / 2f,
        px + gap to up, px - gap - w to up, px + gap to down, px - gap - w to down,
    )
    fun inside(x: Float, y: Float) = x >= minX && x + w <= maxX && y >= minY && y + h <= maxY
    fun offDot(x: Float, y: Float) = dot == null ||
        !(dot.first + dotR > x && dot.first - dotR < x + w && dot.second + dotR > y && dot.second - dotR < y + h)
    fun crossings(x: Float, y: Float): Int {
        val pad = 2f
        val l = x - pad; val r = x + w + pad; val t = y - pad; val b = y + h + pad
        return lines.sumOf { s -> s.zipWithNext().count { (a, c) -> a != null && c != null && segHitsBox(a.first, a.second, c.first, c.second, l, t, r, b) } }
    }
    // the first spot with the fewest crossings (a clear one when there is one), as usualPlateSpot picks
    return spots.filter { (x, y) -> inside(x, y) && offDot(x, y) }.minByOrNull { (x, y) -> crossings(x, y) }
        ?: (cx to if (py - gap - h > minY) py - gap - h else py + gap)
}

/**
 * Where the usual band's plate goes: the top-left of its words, [w] x [h], with [side] of plate surface beside them;
 * [top] / [bottom] = the band's edges, [gap] = the space from the band, [edge] = the space from the plot's ends; [marks] =
 * the mark words' boxes (l, t, r, b), never covered; [dot] / [dotR] = the newest point (the scrub's dot); [lines] = the
 * drawn strokes as points (null = a gap); the plate stays inside [minX]..[maxX] and above [maxY], at most up to [minY].
 * Round 7 P-121: the plate sat on the data (the right end first: on a swing near the newest day, on the newest point just
 * over the band). Now: the band's left end above it, then below it, then along the band to the right, above then below;
 * the first spot that no stroke crosses; none: the same spots one plate row further out (above, then below); still none:
 * the one crossing the fewest. Never over a mark word or the newest point. Null = no spot.
 */
internal fun usualPlateSpot(
    w: Float, h: Float, side: Float, top: Float, bottom: Float, gap: Float, edge: Float,
    marks: List<FloatArray>, dot: Pair<Float, Float>?, dotR: Float, lines: List<List<Pair<Float, Float>?>>,
    minX: Float, maxX: Float, minY: Float, maxY: Float,
): Pair<Float, Float>? {
    val above = (top - h - gap).coerceAtLeast(minY)
    val below = bottom + gap
    val x0 = minX + edge
    val x1 = maxX - w - edge
    val xs = if (x1 <= x0) listOf(x0) else (0..PLATE_STEPS).map { x0 + (x1 - x0) * it / PLATE_STEPS }
    fun clearOfMarks(x: Float, y: Float) = marks.none { (l, t, r, b) -> x < r && l < x + w && y < b && t < y + h }
    fun clearOfDot(x: Float, y: Float) = dot == null ||
        !(dot.first + dotR > x - side && dot.first - dotR < x + w + side && dot.second + dotR > y && dot.second - dotR < y + h)
    fun crossings(x: Float, y: Float): Int {
        val l = x - side - 2f; val r = x + w + side + 2f; val t = y - 2f; val b = y + h + 2f
        return lines.sumOf { s -> s.zipWithNext().count { (a, c) -> a != null && c != null && segHitsBox(a.first, a.second, c.first, c.second, l, t, r, b) } }
    }
    fun row(a: Float, b: Float) = xs.flatMap { x -> listOf(x to a, x to b) }
        .filter { (x, y) -> y >= minY && y + h <= maxY && clearOfMarks(x, y) && clearOfDot(x, y) }
    val near = row(above, below)
    near.firstOrNull { (x, y) -> crossings(x, y) == 0 }?.let { return it }
    // round 7 (after the "Highes●" fix moved the Highest word onto the one clear spot at x 1.3): every spot beside the band
    // crossed, so one plate row further out, above then below, before the fewest crossings
    return (near + row(above - h - gap, below + h + gap)).minByOrNull { (x, y) -> crossings(x, y) }
}

/** P-121: the spots tried along the usual band (from its left end to its right end). */
private const val PLATE_STEPS = 6

/** Whether the segment (x1,y1)-(x2,y2) touches the box [l,r] x [t,b] (Liang-Barsky clip). */
internal fun segHitsBox(x1: Float, y1: Float, x2: Float, y2: Float, l: Float, t: Float, r: Float, b: Float): Boolean {
    var u0 = 0f; var u1 = 1f
    val dx = x2 - x1; val dy = y2 - y1
    for ((p, q) in listOf(-dx to x1 - l, dx to r - x1, -dy to y1 - t, dy to b - y1)) {
        if (p == 0f) { if (q < 0f) return false; continue }
        val u = q / p
        if (p < 0f) { if (u > u1) return false; if (u > u0) u0 = u } else { if (u < u0) return false; if (u < u1) u1 = u }
    }
    return true
}

/** A word on the plot with a soft surface behind it, so a line passing under it never cuts through the letters. */
private fun DrawScope.labelAt(m: androidx.compose.ui.text.TextLayoutResult, at: Offset, c: AirColors) {
    val p = 3.dp.toPx()
    drawRoundRect(c.surface.copy(alpha = 0.85f), Offset(at.x - p, at.y), Size(m.size.width + 2 * p, m.size.height.toFloat()), CornerRadius(4.dp.toPx()))
    drawText(m, topLeft = at)
}

private fun DrawScope.drawPlot(
    d: ChartData, selected: Int?, tm: TextMeasurer, axis: TextStyle,
    ticks: List<Double>, yLo: Double, yHi: Double, c: AirColors, plotH: Float, left: Float, lane: Float,
) {
    val n = d.values.size
    val w = size.width - left
    val sw = if (n > 0) w / n else w
    fun x(i: Int) = left + sw * (i + 0.5f)
    fun y(v: Double) = (plotH - ((v - yLo) / (yHi - yLo)) * plotH).toFloat()

    // shading (sleep), the usual band, gridlines and y ticks
    for (r in d.shade) drawRect(c.surface2, Offset(left + sw * r.first, 0f), Size(sw * (r.last - r.first + 1), plotH))
    // the scrub's dot: the newest point unless the reader picked another (round 7: the mark words and the usual's plate keep off it)
    val sel = selected?.takeIf { it in 0 until n }
    val dot = sel?.let { i -> d.values[i]?.let { x(i) to y(it) } }
    // where the best / hardest words go (the usual label keeps clear of them)
    val markWords = d.marks.mapNotNull { (i, word) ->
        val v = d.values.getOrNull(i) ?: return@mapNotNull null
        val p = Offset(x(i), y(v))
        val m = tm.measure(word, axis)
        // 6.0 P-106(7): the word goes where no line runs (above, below, beside), not just above-else-below
        val lines = listOfNotNull(d.values.takeIf { d.kind == ChartKind.LINE }, d.prev).map { s -> s.indices.map { j -> s[j]?.let { x(j) to y(it) } } }
        // round 7 ("Highes●"): never over the scrub's dot (its 6 dp ring plus the word's 3 dp surface)
        val (tx, ty) = markLabelSpot(
            p.x, p.y, m.size.width.toFloat(), m.size.height.toFloat(), 10.dp.toPx(), lines, left, size.width, 0f, plotH, dot, 10.dp.toPx(),
        )
        Triple(p, m, Offset(tx, ty))
    }
    // 6.0 C-88: the usual's label is placed here but drawn after the series, so the line never runs through it
    var usualWord: Pair<androidx.compose.ui.text.TextLayoutResult, Offset>? = null
    d.usual?.let { (a, b) ->
        drawRect(c.usualBand, Offset(left, y(b)), Size(w, y(a) - y(b)))
        d.usualLabel?.let { l ->
            val m = tm.measure(l, axis)
            // round 7 P-121: the plate keeps off the mark words, the newest point (the scrub's dot) and every drawn stroke:
            // the series, the ghost and the scrub's guide line (usualPlateSpot)
            val marks = markWords.map { (_, mm, o) -> floatArrayOf(o.x - 6.dp.toPx(), o.y, o.x + mm.size.width + 6.dp.toPx(), o.y + mm.size.height) }
            val strokes = listOfNotNull(d.values.takeIf { d.kind == ChartKind.LINE }, d.prev).map { s -> s.indices.map { j -> s[j]?.let { x(j) to y(it) } } } +
                listOfNotNull(sel?.let { i -> listOf(x(i) to 0f, x(i) to plotH) })
            usualPlateSpot(
                m.size.width.toFloat(), m.size.height.toFloat(), 3.dp.toPx(), y(b), y(a), 2.dp.toPx(), 4.dp.toPx(),
                marks, dot, 7.dp.toPx(), strokes, left, size.width, -lane, plotH,
            )?.let { (px, py) -> usualWord = m to Offset(px, py) }
        }
    }
    if (ticks.none { abs(it - yLo) < 1e-9 }) drawLine(c.grid, Offset(left, plotH), Offset(size.width, plotH), 1.dp.toPx())
    for (t in ticks) {
        val yy = y(t)
        drawLine(c.grid, Offset(left, yy), Offset(size.width, yy), 1.dp.toPx())
        val m = tm.measure(tickWord(t), axis)
        drawText(m, topLeft = Offset(left - 8.dp.toPx() - m.size.width, yy - m.size.height / 2f))
    }
    // x ticks (4.13 V7: under the row of note dots when the chart has notes)
    val nb = if (d.notes.isEmpty()) 0f else NOTE_ROW.toPx()
    var nextLeft = Float.MAX_VALUE
    for ((i, word) in d.ticks.sortedByDescending { it.first }) {
        if (i !in 0 until n) continue
        val m = tm.measure(word, axis)
        val xx = (x(i) - m.size.width / 2f).coerceIn(left, size.width - m.size.width)
        if (xx + m.size.width + 8.dp.toPx() > nextLeft) continue // would touch the newer label: left out
        drawText(m, topLeft = Offset(xx, plotH + 6.dp.toPx() + nb))
        nextLeft = xx
    }
    // 4.13 V7: a dot under each slot with a note (outlined, text-coloured, 6 dp; filled while that slot is selected), between
    // the plot and the tick words, never over the data
    if (d.notes.isNotEmpty()) {
        val ring = 1.5.dp.toPx()
        val r = 3.dp.toPx()
        for ((i, _) in d.notes) {
            if (i !in 0 until n) continue
            val at = Offset(x(i), plotH + 4.dp.toPx() + r)
            if (i == selected) drawCircle(c.text, r, at) else drawCircle(c.text, r - ring / 2f, at, style = Stroke(ring))
        }
    }

    val series = c.series
    when (d.kind) {
        ChartKind.BARS -> {
            val gap = max(2.dp.toPx(), sw * 0.2f)
            val bw = (sw - gap).coerceAtLeast(1f)
            for (i in 0 until n) {
                val v = d.values[i] ?: continue
                val zero = y(0.0.coerceIn(yLo, yHi))
                val col = d.colors?.getOrNull(i) ?: if (selected == null || selected == i) series else series.copy(alpha = 0.55f)
                if (v >= 0) { val top = y(min(v, yHi)); drawRoundTop(col, left + sw * i + gap / 2f, top, bw, zero - top, min(4.dp.toPx(), bw / 2f)) }
                else drawRoundRect(col, Offset(left + sw * i + gap / 2f, zero), Size(bw, y(max(v, yLo)) - zero), CornerRadius(min(2.dp.toPx(), bw / 2f)))
            }
        }
        ChartKind.RANGE -> {
            val bw = min(sw * 0.6f, 12.dp.toPx())
            for (i in 0 until n) {
                val a = d.lows?.getOrNull(i) ?: continue
                val b = d.highs?.getOrNull(i) ?: continue
                drawRoundRect(series.copy(alpha = 0.45f), Offset(x(i) - bw / 2f, y(b)), Size(bw, max(2f, y(a) - y(b))), CornerRadius(bw / 2f))
                d.values.getOrNull(i)?.let { drawCircle(series, 3.dp.toPx(), Offset(x(i), y(it))) }
            }
        }
        ChartKind.LINE -> {
            d.prev?.let { p -> drawSeries(p, ::x, ::y, c.seriesPrev, 2.dp.toPx(), dashed = true) }
            drawSeries(d.values, ::x, ::y, series, 2.5.dp.toPx(), dashed = false)
        }
    }
    if (d.kind == ChartKind.BARS) d.prev?.let { p -> drawSeries(p, ::x, ::y, c.seriesPrev, 2.dp.toPx(), dashed = true) }

    // the goal line
    d.goal?.let { g ->
        val yy = y(g)
        drawLine(c.text2, Offset(left, yy), Offset(size.width, yy), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
        d.goalLabel?.let { l -> val m = tm.measure(l, axis); labelAt(m, Offset(left + 4.dp.toPx(), (yy - m.size.height - 2.dp.toPx()).coerceAtLeast(-lane)), c) }
    }
    usualWord?.let { (m, at) -> labelAt(m, at, c) }
    // best / hardest rings
    for ((p, m, at) in markWords) {
        drawCircle(c.text, 7.dp.toPx(), p, style = Stroke(2.dp.toPx()))
        labelAt(m, at, c)
    }
    // the scrub: the guide line and the dot (the tooltip is in the lane above)
    selected?.takeIf { it in 0 until n }?.let { i ->
        drawLine(c.text2, Offset(x(i), 0f), Offset(x(i), plotH), 1.dp.toPx())
        d.values[i]?.let { v ->
            drawCircle(c.surface, 6.dp.toPx(), Offset(x(i), y(v)))
            drawCircle(c.series, 5.dp.toPx(), Offset(x(i), y(v)))
        }
    }
}

private fun tickWord(v: Double) = Fmt.num(v, if (abs(v - v.roundToInt()) > 1e-6) 1 else 0)

/** 4.13 V7: the row the note dots sit in, between the plot and the x-axis words (only on a chart with notes). */
private val NOTE_ROW = 12.dp

private fun DrawScope.drawRoundTop(col: Color, x: Float, top: Float, w: Float, h: Float, r: Float) {
    if (h <= 0f) return
    val p = Path().apply {
        moveTo(x, top + h); lineTo(x, top + r)
        quadraticTo(x, top, x + r, top); lineTo(x + w - r, top)
        quadraticTo(x + w, top, x + w, top + r); lineTo(x + w, top + h); close()
    }
    drawPath(p, col)
}

private fun DrawScope.drawSeries(v: List<Double?>, x: (Int) -> Float, y: (Double) -> Float, col: Color, width: Float, dashed: Boolean) {
    var path: Path? = null
    var lone: Offset? = null
    fun flush() {
        path?.let { drawPath(it, col, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())) else null)) }
        lone?.let { drawCircle(col, width, it) }
        path = null; lone = null
    }
    for (i in v.indices) {
        val value = v[i]
        if (value == null) { flush(); continue }
        val p = Offset(x(i), y(value))
        if (path == null && lone == null) lone = p
        else {
            if (path == null) { path = Path().apply { moveTo(lone!!.x, lone!!.y) }; lone = null }
            path!!.lineTo(p.x, p.y)
        }
    }
    flush()
}

// ---------------------------------------------------------------- sparkline (cards only; decorative for TalkBack)

@Composable
fun Sparkline(values: List<Double?>, modifier: Modifier = Modifier) {
    if (LocalDensity.current.fontScale > 1.5f) return // DESIGN.md 1.3: above 1.5x sparklines hide, the number gets the room
    val col = air.series
    Canvas(modifier.clearAndSetSemantics { }) {
        val nums = values.filterNotNull()
        if (nums.size < 2) return@Canvas
        val lo = nums.min(); val hi = nums.max().let { if (it - lo < 1e-9) lo + 1 else it }
        val padY = 4.dp.toPx()
        fun x(i: Int) = if (values.size == 1) size.width / 2 else 3.dp.toPx() + (size.width - 6.dp.toPx()) * i / (values.size - 1)
        fun y(v: Double) = (padY + (size.height - 2 * padY) * (1 - (v - lo) / (hi - lo))).toFloat()
        drawSeries(values, ::x, ::y, col, 2.dp.toPx(), dashed = false)
        values.indexOfLast { it != null }.takeIf { it >= 0 }?.let { drawCircle(col, 3.dp.toPx(), Offset(x(it), y(values[it]!!))) }
    }
}

// ---------------------------------------------------------------- zone bars and sleep stages (DESIGN.md 4.8)

/**
 * Five rows, Zone 5 at the top: "Zone 5 · Max" with its bpm range under it, a bar in the zone's colour, minutes on the
 * right. [current] = the zone the heart is in now (ringed).
 */
@Composable
fun ZoneBars(minutes: List<Int>, ranges: List<String>?, current: Int? = null) {
    val most = (minutes.drop(1).maxOrNull() ?: 0).coerceAtLeast(1)
    val talk = (5 downTo 1).joinToString(". ") { z -> "Zone $z ${ZONE_WORDS[z]}, ${Fmt.dur(minutes.getOrElse(z) { 0 })}" }
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Minutes in each zone today. $talk." }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (z in 5 downTo 1) {
            val m = minutes.getOrElse(z) { 0 }
            Row(
                Modifier.fillMaxWidth().clip(Radius.md)
                    .then(if (current == z) Modifier.background(air.surface2) else Modifier).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.widthIn(min = 112.dp)) {
                    T("Zone $z · ${ZONE_WORDS[z]}", AirType.secondary, color = air.text)
                    ranges?.getOrNull(z)?.let { T(it, AirType.secondary, color = air.text2) }
                }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f).height(16.dp)) {
                    Box(Modifier.fillMaxWidth(m.toFloat() / most).height(16.dp).clip(Radius.full).background(air.z[z - 1]))
                }
                Spacer(Modifier.width(8.dp))
                T(Fmt.dur(m), AirType.bodyStrong, Modifier.widthIn(min = 56.dp))
            }
        }
    }
}

/** A block of one sleep stage: minutes from the chart's start and its length. */
data class StageBlock(val stage: Int, val from: Int, val len: Int)

/** Stage words in row order (0 Awake, 1 REM, 2 Light, 3 Deep). */
val STAGES = listOf("Awake", "REM", "Light", "Deep")

@Composable
fun stageColor(i: Int): Color = when (i) { 0 -> air.awake; 1 -> air.rem; 2 -> air.core; else -> air.deep }

/**
 * Four rows Awake / REM / Light / Deep, blocks in the stage colour on their row, clock times on the x axis, totals
 * under it with their colour square and word. [start] = the clock minute the chart starts at; [span] its length.
 */
@Composable
fun StageChart(blocks: List<StageBlock>, start: Int, span: Int, totals: List<Int>) {
    val tm = rememberTextMeasurer()
    val axis = AirType.secondary.copy(color = air.text2)
    val c = air
    val cols = (0..3).map { stageColor(it) }
    val talk = "Sleep stages. " + (0..3).joinToString(", ") { "${STAGES[it]} ${Fmt.dur(totals.getOrElse(it) { 0 })}" } + "."
    Column(Modifier.fillMaxWidth()) {
        CappedScale(1.3f) { StageCanvas(blocks, start, span, talk) }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (i in listOf(3, 2, 1, 0)) Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(Radius.sm).background(cols[i]))
                Spacer(Modifier.width(6.dp))
                T("${STAGES[i]} ${Fmt.dur(totals.getOrElse(i) { 0 })}", AirType.secondary, color = air.text2, maxLines = 1)
            }
        }
    }
}

@Composable
private fun StageCanvas(blocks: List<StageBlock>, start: Int, span: Int, talk: String) {
    val tm = rememberTextMeasurer()
    val axis = AirType.secondary.copy(color = air.text2)
    val c = air
    val cols = (0..3).map { stageColor(it) }
    val labelH = with(LocalDensity.current) { tm.measure("00:00", axis).size.height.toDp() }
    run {
        Canvas(Modifier.fillMaxWidth().height(36.dp * 4 + 8.dp + labelH).clearAndSetSemantics { contentDescription = talk }) {
            val left = STAGES.maxOf { tm.measure(it, axis).size.width }.toFloat() + 12.dp.toPx()
            val w = size.width - left
            val row = 36.dp.toPx()
            for (r in 0..3) {
                val m = tm.measure(STAGES[r], axis)
                drawText(m, topLeft = Offset(0f, r * row + (row - m.size.height) / 2f))
                drawLine(c.grid, Offset(left, (r + 1) * row), Offset(size.width, (r + 1) * row), 1.dp.toPx())
            }
            for (b in blocks) {
                val x0 = left + w * b.from / span
                val bw = max(1.5f, w * b.len / span)
                drawRoundRect(cols[b.stage.coerceIn(0, 3)], Offset(x0, b.stage * row + 6.dp.toPx()), Size(bw, row - 12.dp.toPx()), CornerRadius(3.dp.toPx()))
            }
            // hour ticks: every 1, 2, 3 or 4 hours, the first step whose labels do not touch
            val first = ((start + 59) / 60) * 60
            val lw = tm.measure("00:00", axis).size.width + 12.dp.toPx()
            val every = listOf(60, 120, 180, 240).firstOrNull { w * it / span >= lw } ?: 360
            var t = first
            var lastRight = -Float.MAX_VALUE
            while (t <= start + span) {
                if ((t - first) % every == 0) {
                    val x = left + w * (t - start) / span
                    val m = tm.measure(Fmt.clock(t % 1440), axis)
                    val lx = (x - m.size.width / 2f).coerceIn(left, size.width - m.size.width)
                    if (lx >= lastRight + 8.dp.toPx()) {
                        drawText(m, topLeft = Offset(lx, 4 * row + 4.dp.toPx()))
                        lastRight = lx + m.size.width
                    }
                }
                t += 60
            }
        }
    }
}

/** A year grid: a cell per day shaded by value (5 steps of accent), weeks as columns; tap a day -> [onDay]. */
@Composable
fun YearGrid(year: Int, value: (LocalDate) -> Double?, onDay: ((LocalDate) -> Unit)?, label: String) {
    val c = air
    val first = LocalDate.of(year, 1, 1)
    val days = first.lengthOfYear()
    val nums = (0 until days).mapNotNull { value(first.plusDays(it.toLong())) }
    val lo = nums.minOrNull() ?: 0.0
    val hi = nums.maxOrNull()?.let { if (it - lo < 1e-9) lo + 1 else it } ?: 1.0
    val offset = first.dayOfWeek.value - 1
    val weeks = (days + offset + 6) / 7
    val tm = rememberTextMeasurer()
    val axis = AirType.secondary.copy(color = c.text2)
    val pick by rememberUpdatedState(onDay)
    val labelH = with(LocalDensity.current) { tm.measure("Jan", axis).size.height.toDp() }
    Canvas(
        Modifier.fillMaxWidth().height(9.dp * 7 + 6.dp + labelH).semantics { contentDescription = "$label, $year: ${nums.size} days with a value" }
            .pointerInput(year) {
                detectTapGestures { p ->
                    val cell = min(size.width.toFloat() / weeks, 9.dp.toPx()) // the same cell the drawing uses
                    val wk = (p.x / cell).toInt(); val dow = (p.y / cell).toInt()
                    val idx = wk * 7 + dow - offset
                    if (dow in 0..6 && idx in 0 until days) pick?.invoke(first.plusDays(idx.toLong()))
                }
            },
    ) {
        val cell = min(size.width / weeks, 9.dp.toPx())
        val gap = cell * 0.15f
        for (i in 0 until days) {
            val d = first.plusDays(i.toLong())
            val k = i + offset
            val v = value(d)
            val col = if (v == null) c.surface2 else c.accent.copy(alpha = 0.2f + 0.8f * (((v - lo) / (hi - lo)) * 4).roundToInt() / 4f)
            drawRoundRect(col, Offset((k / 7) * cell, (k % 7) * cell), Size(cell - gap, cell - gap), CornerRadius(1.5.dp.toPx()))
        }
        for (m in 1..12) {
            val d = LocalDate.of(year, m, 1)
            if (m % 3 != 1) continue
            val k = d.dayOfYear - 1 + offset
            val t = tm.measure(d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK).take(3), axis)
            drawText(t, topLeft = Offset((k / 7) * cell, 7 * cell + 4.dp.toPx()))
        }
    }
}

/** A dot and a word (legends). */
@Composable
fun Legend(items: List<Pair<Color, String>>, dashedLast: Boolean = false) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEachIndexed { i, (col, word) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (dashedLast && i == items.lastIndex) Canvas(Modifier.size(16.dp, 4.dp)) {
                    drawLine(col, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
                } else Box(Modifier.size(10.dp).background(col, CircleShape))
                Spacer(Modifier.width(6.dp))
                T(word, AirType.secondary, color = air.text2)
            }
        }
    }
}
