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
    }

    val left = remember(ticks) { ticks.maxOf { tm.measure(tickWord(it), axis).size.width }.toFloat() }
    // the tooltip's lane: only on charts that can be scrubbed (or show a selection), so the height never jumps
    val density = LocalDensity.current
    val lanePx = if (onSelect != null || selected != null) {
        tm.measure("Ag", tipSub).size.height + tm.measure("Ag", tip).size.height + with(density) { 22.dp.toPx() }
    } else 0f
    val lane = with(density) { lanePx.toDp() }
    Column(modifier.fillMaxWidth()) {
        T(d.unit, AirType.secondary, color = c.text2)
        Spacer(Modifier.height(4.dp))
        Canvas(
            Modifier.fillMaxWidth().height(lane + plot + 28.dp)
                .clearAndSetSemantics {
                    contentDescription = talk
                    if (selected != null) stateDescription = d.labels.getOrElse(selected) { "" }
                    if (onSelect != null && n > 0) customActions = listOf(CustomAccessibilityAction("Read days") {
                        val next = ((sel ?: (n - 1)) + 1) % n
                        pick?.invoke(next); true
                    })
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
                                if (haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                pick?.invoke(i)
                            }
                        }
                    } else Modifier),
        ) {
            drawChart(d, sel, tm, axis, tip, tipSub, ticks, yLo, yHi, c, plot.toPx(), left + 8.dp.toPx(), lanePx)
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
        val pw = max(top.size.width, bot.size.width) + 24.dp.toPx()
        val ph = top.size.height + bot.size.height + 16.dp.toPx()
        val tx = (xi - pw / 2f).coerceIn(left, size.width - pw)
        drawRoundRect(c.surface2, Offset(tx, 0f), Size(pw, ph), CornerRadius(8.dp.toPx()))
        drawText(top, topLeft = Offset(tx + 12.dp.toPx(), 8.dp.toPx()))
        drawText(bot, topLeft = Offset(tx + 12.dp.toPx(), 8.dp.toPx() + top.size.height))
        drawLine(c.text2, Offset(xi, ph), Offset(xi, lane), 1.dp.toPx())
    }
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
    // where the best / hardest words go (the usual label keeps clear of them)
    val markWords = d.marks.mapNotNull { (i, word) ->
        val v = d.values.getOrNull(i) ?: return@mapNotNull null
        val p = Offset(x(i), y(v))
        val m = tm.measure(word, axis)
        val ty = if (p.y - 10.dp.toPx() - m.size.height > 0) p.y - 10.dp.toPx() - m.size.height else p.y + 10.dp.toPx()
        Triple(p, m, Offset((p.x - m.size.width / 2f).coerceIn(left, size.width - m.size.width), ty))
    }
    fun clear(at: Offset, m: androidx.compose.ui.text.TextLayoutResult): Boolean = markWords.none { (_, mm, o) ->
        at.x < o.x + mm.size.width + 6.dp.toPx() && o.x < at.x + m.size.width + 6.dp.toPx() && at.y < o.y + mm.size.height && o.y < at.y + m.size.height
    }
    d.usual?.let { (a, b) ->
        drawRect(c.usualBand, Offset(left, y(b)), Size(w, y(a) - y(b)))
        d.usualLabel?.let { l ->
            val m = tm.measure(l, axis)
            val above = (y(b) - m.size.height - 2.dp.toPx()).coerceAtLeast(-lane)
            val below = y(a) + 2.dp.toPx()
            listOf(
                Offset(size.width - m.size.width - 4.dp.toPx(), above), Offset(left + 4.dp.toPx(), above),
                Offset(size.width - m.size.width - 4.dp.toPx(), below), Offset(left + 4.dp.toPx(), below),
            ).firstOrNull { clear(it, m) && it.y + m.size.height <= plotH }?.let { labelAt(m, it, c) }
        }
    }
    if (ticks.none { abs(it - yLo) < 1e-9 }) drawLine(c.grid, Offset(left, plotH), Offset(size.width, plotH), 1.dp.toPx())
    for (t in ticks) {
        val yy = y(t)
        drawLine(c.grid, Offset(left, yy), Offset(size.width, yy), 1.dp.toPx())
        val m = tm.measure(tickWord(t), axis)
        drawText(m, topLeft = Offset(left - 8.dp.toPx() - m.size.width, yy - m.size.height / 2f))
    }
    // x ticks
    var nextLeft = Float.MAX_VALUE
    for ((i, word) in d.ticks.sortedByDescending { it.first }) {
        if (i !in 0 until n) continue
        val m = tm.measure(word, axis)
        val xx = (x(i) - m.size.width / 2f).coerceIn(left, size.width - m.size.width)
        if (xx + m.size.width + 8.dp.toPx() > nextLeft) continue // would touch the newer label: left out
        drawText(m, topLeft = Offset(xx, plotH + 6.dp.toPx()))
        nextLeft = xx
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
