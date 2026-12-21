package app.small.airlive

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 4.2b: the four professional styles of the all-day heart graph (design/day-chart-pro/HANDOFF.md): A Broadcast,
 * B Flight deck, C Telemetry and D Studio, in CLEAR's tokens, Inter and chart anatomy (y axis with its unit, round ticks,
 * 1 dp gridlines, the usual band, gaps stay gaps, scrub guide + dot + tooltip). The data, ranges, scrub, pinch zoom and
 * Overlay days are the Clear style's (ClearDayHeart.kt). One Canvas draw pass; every moving value (open, range camera,
 * fold, beats, events, scrub glide) is read in the draw phase, so a frame never recomposes. Remove animations = the
 * settled frame. No sound in any style.
 */

/** A range change runs 700 ms in the pro styles: camera 300 standard, then the day labels (150, 40 ms apart). */
internal const val PRO_CHANGE_MS = 700f
/** Overlay days: each day folds in 300 ms standard, 40 ms apart (today first), then the labels 150 ms. */
internal fun proFoldMs(n: Int): Float = 300f + 40f * max(0, n - 1) + 150f
/** The open: the line draws in over 600 ms decelerate; tapes and tags settle by 1 s. */
internal const val PRO_OPEN_MS = 1000f

private val STD = Motion.standard
private val DEC = Motion.decelerate
private fun cl(t: Float, a: Float, d: Float): Float = if (d <= 0f) (if (t >= a) 1f else 0f) else ((t - a) / d).coerceIn(0f, 1f)
private fun mixF(a: Float, b: Float, t: Float): Float = a + (b - a) * t

/** Plot edges in a canvas [w] px wide (the gestures' snap needs them too). */
internal object ProGeo {
    /**
     * Round 6 C-90: a tick's number fits when the unit and a 6 dp gap fit above it. The plot top is reserved to make the top
     * tick's room exactly 0, and float rounding of y() lands it a hair below at some densities (374, 408 dpi), so half a
     * pixel of slack keeps the top number (180).
     */
    fun tickFits(yy: Float, labelH: Float, unitH: Float, dp: Float): Boolean = yy - labelH / 2f - 6f * dp - unitH >= -0.5f

    fun left(dp: Float) = 44f * dp
    /** 4.2c: the gutter also holds the lane labels ([ProEnv.gutter] dp), at most 30 % of the width. */
    fun left(dp: Float, e: ProEnv, w: Float) = max(44f * dp, min(e.gutter * dp, 0.3f * w))
    fun right(w: Float, dp: Float, style: HeartStyle) = w - (if (style == HeartStyle.FLIGHT) 58f else 6f) * dp
    /** 4.2c: A's Day high has its own rail above the plot (one 32 dp line). */
    fun top(style: HeartStyle) = if (style == HeartStyle.BROADCAST) 44f else TOP
    const val TOP = 30f
    const val PLOT = 200f
    const val AXIS = 30f
    const val SNAP = 9f

    /**
     * C-49 (d): copies into [out] the x of each of the first [n] points whose y is in [top]..[bot] (in order, so sorted
     * when [xs] is), and returns how many.
     */
    fun inBand(xs: FloatArray, ys: FloatArray, n: Int, top: Float, bot: Float, out: FloatArray): Int {
        var k = 0
        for (i in 0 until n) if (ys[i] >= top && ys[i] <= bot) out[k++] = xs[i]
        return k
    }

    /** True when one of the first [n] sorted [xs] lies in [a]..[b] (a binary search for the first x >= [a]). */
    fun anyIn(xs: FloatArray, n: Int, a: Float, b: Float): Boolean {
        var lo = 0; var hi = n
        while (lo < hi) { val m = (lo + hi) ushr 1; if (xs[m] < a) lo = m + 1 else hi = m }
        return lo < n && xs[lo] <= b
    }

    /** The hour strip shows for one day (not the 3-minute chip) in the line mode. */
    fun hoursOn(v: HrView?, e: ProEnv): Boolean = e.mode == HrMode.LINE && v?.data?.hours != null && v.win.days.size == 1 && v.pick.range != HrRange.LIVE

    /** The heat map's growth (0..1, the plot grows to 420 dp over SCREEN DEC after the mode opens). */
    fun heatK(sh: HrShown, e: ProEnv): Float = if (e.still) 1f else DEC.transform(cl(sh.penT, 0f, 300f))

    /** The canvas height (dp): read in the layout phase, so a lane switching or the heat map growing only relayouts. */
    fun height(sh: HrShown, e: ProEnv): Float {
        val v = sh.cur
        val top = top(e.style)
        val lanes = if (v?.data == null) 0f else e.lanes.order.sumOf { sh.laneF(it, e.lanes).toDouble() }.toFloat() * LaneGeo.LANE
        return when (e.mode) {
            HrMode.HEAT -> top + mixF(PLOT, LaneGeo.HEAT, heatK(sh, e)) + AXIS + LaneGeo.HEAT_LEGEND
            HrMode.RANGES -> top + PLOT + lanes + LaneGeo.RANGE_ROWS
            HrMode.LINE -> top + PLOT + LaneGeo.STRIP + lanes + (if (hoursOn(v, e)) LaneGeo.HOURS else 0f) + AXIS
        }
    }
}

/** What one frame needs besides the moving values in [HrShown]. */
internal class ProEnv(
    val style: HeartStyle, val zones: Zones?, val c: AirColors, val tm: TextMeasurer, val c12: Clock12, val today: LocalDate,
    val live: Boolean, val beats: BeatFeed, val overlay: Boolean, val still: Boolean,
    /** 4.2c: the view mode in effect, the lanes (order and which are on), the gutter (dp) and the card's data state. */
    val mode: HrMode = HrMode.LINE, val lanes: LaneSet = LaneSet(on = emptySet()), val gutter: Float = 44f, val ui: HrDataUi? = null,
    /** 6.0 C-74: the age set, so "zones need" names what is missing. */
    val age: Int? = null,
)

/** The mode in effect: Day ranges for 2 to 30 days, the heat map for 30 days, else the line. */
internal fun effMode(m: HrMode, p: HrPick, days: Int): HrMode = when {
    m == HrMode.HEAT && p.range == HrRange.D30 -> m
    m == HrMode.RANGES && days >= 2 -> m
    else -> HrMode.LINE
}

/** The start of the (last) day in view (local midnight, or the day's end, 5.2 V10): hour 0 of the hour strip. */
internal fun dayStart(v: HrView, zone: java.time.ZoneId): Long =
    DayClock.startMs(v.win.days.lastOrNull() ?: DayClock.dayOfMs(v.nowMs, zone, v.win.endMin), zone, v.win.endMin)

/** The y range: the 10 under the low (20 at least) to 180 bpm or more for the readings and the top zone; ticks every 30 from 60. */
internal fun proY(v: HrView, zones: Zones?): Pair<Float, Float> {
    val lo = v.stats.low?.toFloat() ?: 60f
    val hi = v.stats.high?.toFloat() ?: 120f
    val a = (floor((lo - 5f) / 10f) * 10f).coerceAtLeast(20f) // 6.0 P-49: the 10 under the low, never pinned at 40 or lower
    val top = max(hi, (zones?.bounds?.last() ?: 0).toFloat())
    val b = max(180f, kotlin.math.ceil((top + 5f) / 30f) * 30f)
    return a to b
}

/** Elapsed ms of an event's animation, or null = settled (seen when the screen opened, or a still render). */
private fun HrShown.el(key: String, still: Boolean): Float? = if (still) null else evStart[key]?.let { (clockMs - it).toFloat() }

/** The newest zone entry still animating (its elapsed ms), for B's ladder and D's band. */
private fun HrShown.entryAnim(v: HrView, still: Boolean): Pair<ProEvent, Float>? {
    val e = v.pro?.stats?.events?.lastOrNull { it.kind == ProKind.ENTRY } ?: return null
    val t = el(e.key, still) ?: return null
    return if (t < 1200f) e to t else null
}

internal class ProPainter {
    private val path = Path()
    private val path2 = Path()
    private val band = Path()
    private var env = FloatArray(0)
    private val one = FloatArray(1)
    /** C-49 (d): the plotted points' x and y once per paint (grown, never shrunk), and the x's in one label's band. */
    private var ptX = FloatArray(0)
    private var ptY = FloatArray(0)
    private var bandX = FloatArray(0)
    private fun env(cols: Int): FloatArray { if (env.size < cols * HrEnvelope.W) env = FloatArray(cols * HrEnvelope.W); return env }

    private val AX: TextStyle = AirType.secondary
    private val LB: TextStyle = AirType.label
    private val BS: TextStyle = AirType.bodyStrong
    /** Labels inside the plot: 14 sp on a tight line, so a 17 dp zone band can hold one. */
    private val IN: TextStyle = AirType.secondary.copy(lineHeight = 17.sp)

    /** C-20: the live dot's pulse over the graph (the only part that redraws on a beat). */
    fun beat(ds: DrawScope, sh: HrShown, e: ProEnv) = with(ds) {
        val x = sh.dotX
        // C-34 (critic round 2): no pulse over the scrub readout (the graph keeps the dot at rest under it)
        if (x.isNaN() || !e.live || e.still || sh.scrubA > 0f) return@with
        if (e.beats.ages(sh.beatT, one) != 1) return@with
        val rr = e.beats.rr(sh.beatT)
        if (rr <= 0f) return@with
        val p = one[0] / min(0.4f * rr, 0.3f)
        if (p !in 0f..1f) return@with
        val s = if (p < 0.3f) 1f + 0.15f * DEC.transform(p / 0.3f) else 1f + 0.15f * (1f - STD.transform((p - 0.3f) / 0.7f))
        val dp = density
        val c = e.c
        drawCircle(c.surface.copy(alpha = sh.dotA), 7f * dp * s, Offset(x, sh.dotY))
        drawCircle(c.live.copy(alpha = sh.dotA), 5f * dp * s, Offset(x, sh.dotY))
    }

    fun paint(ds: DrawScope, sh: HrShown, e: ProEnv) = with(ds) {
        val v = sh.cur ?: return@with
        val c = e.c
        val tm = e.tm
        val st = e.style
        val dp = density
        val zones = e.zones
        val zone = e.c12.zone
        val pro = v.pro
        val pv = sh.prev?.takeIf { it.pick != v.pick }
        val slidePrev = sh.prev?.takeIf { it.pick == v.pick }
        val chMs = if (pv == null) PRO_CHANGE_MS else sh.change * PRO_CHANGE_MS
        val cam = if (pv == null) 1f else STD.transform(cl(chMs, 0f, 300f))
        val data = v.data
        val plotL = ProGeo.left(dp, e, size.width)
        val plotT0 = ProGeo.top(st) * dp
        val plotR = ProGeo.right(size.width, dp, st)
        // 4.2c: the several-day modes draw on their own
        if (e.mode == HrMode.HEAT && data?.heat != null) { paintHeat(this, sh, e, v, data.heat, plotL, plotT0, plotR); return@with }
        val plotB = plotT0 + ProGeo.PLOT * dp
        // round 5 C-90: room above the plot for the unit ("bpm") and 6 dp over the top tick's number at any text size, so
        // the top number (180) is never left out and the unit never reads as an unlabelled gridline's label
        val plotT = max(plotT0, tm.measure("bpm", AX).size.height + 6f * dp + tm.measure("180", AX).size.height / 2f)
        val W = plotR - plotL
        // y, tweened with a range change
        val (yLoN, yHiN) = proY(v, zones)
        val (yLoP, yHiP) = pv?.let { proY(it, zones) } ?: (yLoN to yHiN)
        val yLo = mixF(yLoP, yLoN, cam)
        val yHi = mixF(yHiP, yHiN, cam)
        fun y(b: Float) = plotB - (b - yLo) / (yHi - yLo) * (plotB - plotT)
        // the x domain (zoom and pan), tweened from the old range's: the camera
        fun dom(x: HrView, a: Float, b: Float): Pair<Double, Double> {
            val f = x.win.fromMs.toDouble(); val span = x.win.spanMs.toDouble()
            return (f + a * span) to (f + b * span)
        }
        val (n0, n1) = dom(v, sh.v0, sh.v1)
        val (p0, p1) = pv?.let { dom(it, 0f, 1f) } ?: (n0 to n1)
        val d0 = p0 + (n0 - p0) * cam
        val d1 = p1 + (n1 - p1) * cam
        fun x(t: Double) = (plotL + (t - d0) / (d1 - d0) * W).toFloat()
        fun tAt(px: Float) = d0 + (px - plotL) / W * (d1 - d0)
        val open = if (e.still) 1e9f else sh.penT
        val pen = DEC.transform(cl(open, 0f, 600f))
        val days = v.days
        val nD = days.size
        val foldP = sh.fold(e.overlay)
        val foldMs = foldP * proFoldMs(nD)
        val folded = foldP > 0f && nD in 2..7
        fun dayF(i: Int): Float = if (!folded) 0f else STD.transform(cl(foldMs, 40f * (nD - 1 - i), 300f))
        val foldLab = if (!folded) 0f else cl(foldMs, 300f + 40f * max(0, nD - 1), 150f)
        val single = v.win.spanMs <= 26 * 3_600_000L
        val wholeDay = v.pick.range.spanMs == 0L && v.win.days.size == 1
        val dayView = single && !folded
        val scrubA = sh.scrubA
        val lw = (if (st == HeartStyle.FLIGHT) 2f else 2.5f) * dp
        val events = pro?.stats?.events.orEmpty()
        val lk = LaneCtx(c, tm, dp, zone, e.c12, e.today, plotL, plotR, d0, d1, true, st)
        if (e.mode == HrMode.RANGES && data != null && data.ranges.isNotEmpty()) {
            paintRanges(this, sh, e, v, data, lk, yLo, yHi, plotT, plotB, open); return@with
        }

        // ---- D: zone bands as flat tints (behind the grid); the entered zone deepens 150 ms, settles 300 ms
        if (st == HeartStyle.STUDIO && zones != null) {
            val ent = sh.entryAnim(v, e.still)
            for (z in 2..5) {
                val a = max(zones.bounds[z - 1].toFloat(), yLo)
                val b = min(if (z < 5) zones.bounds[z].toFloat() else yHi, yHi)
                if (b <= a) continue
                val boost = if (ent != null && ent.first.zone == z) 0.12f * STD.transform(cl(ent.second, 0f, 150f)) * (1f - STD.transform(cl(ent.second, 450f, 300f))) else 0f
                drawRect(c.z[z - 1].copy(alpha = ((if (c.dark) 0.045f else 0.04f) * z + boost).coerceAtMost(1f)), Offset(plotL, y(b)), Size(W, y(a) - y(b)))
            }
        }

        // ---- the usual band behind everything, per day of the range (a time-of-day profile)
        val us = pro?.usual
        if (us != null && v.pick.range != HrRange.LIVE && v.win.days.size <= 7) clipRect(plotL, plotT - 6f * dp, plotR, plotB + 6f * dp) {
            v.win.days.forEachIndexed { i, d ->
                val s0 = DayClock.startMs(d, zone, v.win.endMin).toDouble()
                val len = DayClock.minutesIn(d, zone, v.win.endMin) * 60_000.0
                val f = if (folded) dayF(i) else 0f
                if (f == 0f && (x(s0 + len) < plotL || x(s0) > plotR)) return@forEachIndexed
                fun bx(m: Double): Float = mixF(x(s0 + m * 60_000.0), plotL + (m * 60_000.0 / len * W).toFloat(), f)
                var h = 0
                while (h < 48) {
                    if (us.lo[h].isNaN()) { h++; continue }
                    var j = h
                    while (j < 48 && !us.lo[j].isNaN()) j++
                    band.reset()
                    band.moveTo(bx(h * 30.0), y(us.hi[h]))
                    for (k in h until j) band.lineTo(bx(k * 30 + 15.0), y(us.hi[k]))
                    band.lineTo(bx(j * 30.0), y(us.hi[j - 1]))
                    band.lineTo(bx(j * 30.0), y(us.lo[j - 1]))
                    for (k in j - 1 downTo h) band.lineTo(bx(k * 30 + 15.0), y(us.lo[k]))
                    band.lineTo(bx(h * 30.0), y(us.lo[h]))
                    band.close()
                    drawPath(band, c.usualBand)
                    h = j
                }
            }
        }

        // ---- gridlines at the round ticks
        var tk = 60f
        while (tk <= yHi + 0.5f) { if (tk >= yLo + 4f) { val yy = y(tk).roundToInt() + 0.5f; drawLine(c.grid, Offset(plotL, yy), Offset(plotR, yy), 1f * dp) }; tk += 30f }

        // ---- midnights of a multi-day timeline (fold away)
        val dayPx = W * 86_400_000.0 / (d1 - d0)
        if (v.win.days.size >= 2 && dayPx >= 22f * dp && foldP < 1f) {
            val a = (1f - foldP) * (if (pv != null) cam else 1f)
            for (d in v.win.days.drop(1)) {
                val xm = x(DayClock.startMs(d, zone, v.win.endMin).toDouble())
                if (xm in plotL..plotR) drawLine(c.grid.copy(alpha = a), Offset(xm, plotT), Offset(xm, plotB), 1f * dp)
            }
        }

        // ---- under the line: each style's zone layer
        val zoneA = (if (dayView) 1f else 0f) * pen * (if (pv != null) cam else 1f)
        fun zLabel(z: Int) = zones?.let { "Zone $z · ${ZONE_WORDS[z]} ${it.bounds[z - 1]}+" } ?: ""
        val zoneLabs = ArrayList<Rect>(4)  // 4.2c: rise tags step around these
        // P-12 (critic round 1): a zone label steps right along its line to the first place the trace leaves clear of
        // its box; where there is none it keeps the left edge, as before
        // C-49 (d) (critic round 2): the points are placed once per paint into reused float arrays (no boxing per label),
        // and the x's in a label's band stay in time order, so each step right is one binary search
        var pts = -1
        fun clearX(w: Float, top: Float, bot: Float, from: Float): Float {
            val ser = v.min
            if (pts < 0) {
                if (ptX.size < ser.size) { ptX = FloatArray(ser.size); ptY = FloatArray(ser.size); bandX = FloatArray(ser.size) }
                pts = 0
                for (i in 0 until ser.size) {
                    val b = ser.v[i]
                    if (b.isNaN()) continue
                    ptX[pts] = x(ser.tAt(i).toDouble()); ptY[pts] = y(b); pts++
                }
            }
            val n = ProGeo.inBand(ptX, ptY, pts, top - 2f * dp, bot + 2f * dp, bandX)
            if (n == 0) return from
            var cx = from
            while (cx + w <= plotR - 4f * dp) {
                if (!ProGeo.anyIn(bandX, n, cx - 3f * dp, cx + w + 3f * dp)) return cx
                cx += 6f * dp
            }
            return from
        }
        fun labelAbove(text: String, yy: Float, col: Color, a: Float, x0: Float = plotL + 4f * dp) {
            if (a <= 0f || yy < plotT + 4f * dp || yy > plotB) return
            val l = tm.measure(text, IN, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = max(1f, plotR - x0 - 4f * dp).toInt()))
            val xx = clearX(l.size.width.toFloat(), yy - l.size.height - 1f * dp, yy - 1f * dp, x0)
            drawText(l, col, Offset(xx, yy - l.size.height - 1f * dp), alpha = a)
            zoneLabs += Rect(xx, yy - l.size.height - 1f * dp, xx + l.size.width, yy - 1f * dp)
        }
        fun labelBelow(text: String, yy: Float, col: Color, a: Float, x0: Float = plotL + 4f * dp) {
            if (a <= 0f || yy < plotT || yy > plotB - 18f * dp) return
            val l = tm.measure(text, IN, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = max(1f, plotR - x0 - 4f * dp).toInt()))
            val xx = clearX(l.size.width.toFloat(), yy + 2f * dp, yy + 2f * dp + l.size.height, x0)
            drawText(l, col, Offset(xx, yy + 2f * dp), alpha = a)
            zoneLabs += Rect(xx, yy + 2f * dp, xx + l.size.width, yy + 2f * dp + l.size.height)
        }
        if (zones != null) when (st) {
            HeartStyle.BROADCAST -> if (zoneA > 0f) for (z in 2..3) {
                val yy = y(zones.bounds[z - 1].toFloat())
                if (yy !in plotT..plotB) continue
                drawLine(c.z[z - 1].copy(alpha = zoneA), Offset(plotL, yy), Offset(plotR, yy), 1.5f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * dp, 4f * dp)))
                if (z == 2) labelBelow(zLabel(2), yy, c.text2, zoneA)
            }
            HeartStyle.FLIGHT -> {
                val ent = sh.entryAnim(v, e.still)
                for (z in 2..5) {
                    val yy = y(zones.bounds[z - 1].toFloat())
                    if (yy !in plotT - 1f..plotB) continue
                    val hl = if (ent != null && ent.first.zone == z) STD.transform(cl(ent.second, 0f, 150f)) * (1f - STD.transform(cl(ent.second, 750f, 300f))) else 0f
                    drawLine(c.z[z - 1].copy(alpha = if (single) 1f else 0.6f), Offset(plotL, yy), Offset(plotR, yy), (1f + hl) * dp)
                    if (z <= 4) labelAbove(zLabel(z), yy, lerp(c.text2, c.text, hl), zoneA)
                }
            }
            HeartStyle.TELEMETRY -> if (zoneA > 0f) {
                if (wholeDay) for (k in 1..3) {
                    val xs = x(v.win.fromMs + k * 6 * 3_600_000.0).roundToInt() + 0.5f
                    drawLine(c.outline.copy(alpha = zoneA), Offset(xs, plotT), Offset(xs, plotB), 1f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f * dp, 3f * dp)))
                }
                val yy = y(zones.bounds[1].toFloat())
                if (yy in plotT..plotB) {
                    drawLine(c.z[1].copy(alpha = zoneA), Offset(plotL, yy), Offset(plotR, yy), 1.5f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * dp, 4f * dp)))
                    labelBelow(zLabel(2), yy, c.text2, zoneA)
                }
            }
            HeartStyle.STUDIO -> if (zoneA > 0f) for (z in 2..4) {
                val ya = y(zones.bounds[z - 1].toFloat()); val yb = y(zones.bounds[z].toFloat())
                if (ya - yb < 17f * dp || yb < plotT || ya > plotB) continue
                val l = tm.measure("Zone $z · ${ZONE_WORDS[z]}", IN)
                drawText(l, c.text2, Offset(plotL + 8f * dp, (ya + yb) / 2f - l.size.height / 2f), alpha = zoneA)
            }
            HeartStyle.CLEAR -> Unit
        }

        // ---- C: the ghost of your usual weekday, dashed (CLEAR compare), drawn in with the open
        val ghost = us?.ghost
        if (st == HeartStyle.TELEMETRY && ghost != null && wholeDay && !folded) {
            val g = if (e.still) 1f else DEC.transform(cl(open, 0f, 300f))
            val ga = (if (pv != null) cam else 1f)
            if (g > 0f && ga > 0f) {
                path2.reset()
                var on = false
                val end = (288 * g).toInt()
                for (b in 0 until end) {
                    val gv = ghost[b]
                    if (gv.isNaN()) { on = false; continue }
                    val xx = x(v.win.fromMs + (b * 5 + 2.5) * 60_000.0); val yy = y(gv)
                    if (on) path2.lineTo(xx, yy) else path2.moveTo(xx, yy)
                    on = true
                }
                clipRect(plotL, plotT - 4f * dp, plotR, plotB + 4f * dp) {
                    drawPath(path2, c.seriesPrev.copy(alpha = ga), style = Stroke(2f * dp, cap = StrokeCap.Butt, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f * dp, 4f * dp))))
                }
            }
        }

        // ---- 4.2c: the compare day, seriesPrev dashed, wiping in left to right (C's usual weekday is its ghost already)
        val cmp = data?.compare?.takeIf { dayView && !(st == HeartStyle.TELEMETRY && it.pick.kind == CompareKind.USUAL && ghost != null) }
        if (cmp != null) lanes.compare(this, cmp, lk, ::y, plotT, plotB, env(max(1, W.toInt())), sh.cmpK * (if (e.still) 1f else DEC.transform(cl(open, 0f, 600f))), if (pv != null) cam else 1f)

        // ---- the line(s): the envelope per pixel column (30 days by the minute stays one path)
        val cols = max(1, W.toInt())
        fun build(p: Path, ser: HrSeries, a: Double, b: Double, mapX: (Float) -> Float) {
            p.reset()
            val en = env(cols)
            HrEnvelope.build(ser, a, b, cols, en)
            var started = false
            for (cc in 0 until cols) {
                val o = cc * HrEnvelope.W
                val f = en[o]
                if (f.isNaN()) continue
                val xx = mapX(plotL + cc + 0.5f)
                if (!started || en[o + 4] == 1f) p.moveTo(xx, y(f)) else p.lineTo(xx, y(f))
                p.lineTo(xx, y(en[o + 1])); p.lineTo(xx, y(en[o + 2])); p.lineTo(xx, y(en[o + 3]))
                started = true
            }
        }
        fun seriesOf(x0: HrView, span: Double): HrSeries = if (x0.fine != null && span <= 45 * 60_000.0) x0.fine else x0.min
        val lineStroke = Stroke(lw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        clipRect(plotL - 6f * dp, plotT - 8f * dp, plotR + 2f * dp, plotB + 6f * dp) {
            if (pv != null) {
                val a = 1f - cl(chMs, 0f, 150f)
                if (a > 0f) { build(path2, seriesOf(pv, d1 - d0), d0, d1) { it }; drawPath(path2, c.series.copy(alpha = a), style = lineStroke) }
            }
            if (!folded) {
                val revealR = if (pen < 1f) plotL + pen * W else size.width
                val slideR = if (slidePrev != null && sh.slide < 1f) {
                    val oldEnd = slidePrev.lastAt?.let { x(it.toDouble()) } ?: plotR
                    val newEnd = v.lastAt?.let { x(it.toDouble()) } ?: plotR
                    mixF(oldEnd, newEnd, sh.slide) + lw
                } else size.width
                clipRect(-1000f, -1000f, min(revealR, slideR), size.height + 1000f) {
                    build(path, seriesOf(v, d1 - d0), d0, d1) { it }
                    drawPath(path, c.series, style = lineStroke)
                }
                // 4.2c: the line's extent per pixel column, for placing tags off the line
                if (dayView) extents(cols, ::y)
            } else days.forEachIndexed { i, dl ->
                // Overlay days: each day folds onto one 00-24 axis; past days turn seriesPrev at 1.5 dp
                val f = dayF(i)
                val ds0 = dl.series.t0.toDouble()
                val len = Minutes.minutesIn(dl.date, zone) * 60_000.0
                build(path, dl.series, ds0, ds0 + len) { px -> mixF(x(ds0 + (px - plotL) / W * len), px, f) }
                val col = if (dl.today) c.series else lerp(c.series, c.seriesPrev, f)
                drawPath(path, col, style = Stroke(if (dl.today) lw else mixF(lw, 1.5f * dp, f), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        // Overlay days: each past day named at its own high, after the fold
        if (folded && foldLab > 0f) {
            // each past day named at its own high; days whose names would overlap share one label ("Wed · Fri")
            val tags = ArrayList<Triple<Float, Float, String>>() // x, y of the high, name
            days.forEach { dl ->
                if (dl.today) return@forEach
                var hi = -1f; var at = -1
                for (k in 0 until dl.series.size) { val b = dl.series.v[k]; if (!b.isNaN() && b > hi) { hi = b; at = k } }
                if (at < 0) return@forEach
                val len = Minutes.minutesIn(dl.date, zone) * 60_000.0
                tags += Triple(plotL + ((dl.series.tAt(at) - dl.series.t0) / len * W).toFloat(), y(hi), Fmt.weekday(dl.date))
            }
            tags.sortBy { it.first }
            val merged = ArrayList<Triple<Float, Float, String>>()
            for (t in tags) {
                val last = merged.lastOrNull()
                val lw0 = last?.let { tm.measure(it.third, AX).size.width.toFloat() } ?: 0f
                if (last != null && t.first - last.first < lw0 / 2f + 40f * dp && kotlin.math.abs(t.second - last.second) < 24f * dp)
                    merged[merged.lastIndex] = Triple(last.first, min(last.second, t.second), last.third + " · " + t.third)
                else merged += t
            }
            merged.forEach { (xx, yy, name) ->
                val l = tm.measure(name, AX)
                drawText(l, c.text2, Offset((xx - l.size.width / 2f).within(plotL, plotR - l.size.width), (yy - l.size.height - 4f * dp).coerceAtLeast(0f)), alpha = foldLab)
            }
        }

        // ---- gaps keep their reason (wide ones only, at most three)
        if (!folded) {
            val ga = cl(open, 500f, 200f) * (if (pv != null) cam else 1f)
            if (ga > 0f) v.gaps.map { g -> g to (x(g.toMs.toDouble()) - x(g.fromMs.toDouble())) }.filter { it.second >= 56f * dp }
                .sortedByDescending { it.second }.take(3).forEach { (g, w) ->
                    val xa = max(x(g.fromMs.toDouble()), plotL); val xb = min(xa + w, plotR)
                    val l = tm.measure(g.why.words, AX)
                    if (l.size.width > xb - xa - 4f * dp) return@forEach
                    drawText(l, c.text2, Offset((xa + xb) / 2f - l.size.width / 2f, plotB - l.size.height - 4f * dp), alpha = ga)
                }
            // sleep and recordings: a thin bar along the foot of the plot (named on scrub)
            if (v.marks.isNotEmpty()) v.marks.forEach { m ->
                val xa = max(x(m.fromMs.toDouble()), plotL); val xb = min(x(m.toMs.toDouble()), plotR)
                if (xb - xa < 2f * dp) return@forEach
                drawRoundRect((if (m.kind == MarkKind.SESSION) c.accent else c.text2).copy(alpha = 0.45f * ga), Offset(xa, plotB - 3f * dp), Size(xb - xa, 3f * dp), CornerRadius(1.5f * dp))
            }
        }

        // ---- 4.2c: notes in the plot foot, then under the plot: the source strip, the lanes, the hour strip
        val underA = (1f - foldP) * (if (pv != null) cam else 1f)
        if (data != null && underA > 0f) {
            val pa = if (e.still) 1f else pen
            lanes.notes(this, data.notes, lk, plotB, { n -> sh.el(n.key, e.still)?.let { DEC.transform(cl(it, 0f, 150f)) } ?: cl(open, 600f, 150f).let { if (e.still) 1f else it } }, underA)
            clipRect(-1000f, plotB, if (pa < 1f) plotL + pa * W + 1f else size.width + 1000f, size.height) {
                lanes.strip(this, v, lk, plotB + LaneGeo.STRIP / 2f * dp, underA)
            }
            val bottom = lanes.lanes(this, v, data, e.lanes.order, { l -> sh.laneF(l, e.lanes) }, lk, plotB + LaneGeo.STRIP * dp, single, underA,
                reveal = if (pa < 1f) pa else 1f, wipe = st == HeartStyle.BROADCAST)
            if (ProGeo.hoursOn(v, e)) lanes.hours(this, data.hours!!, dayStart(v, zone), lk, bottom, e.ui?.hourSel, underA * (if (e.still) 1f else cl(open, 300f, 300f)))
        }
        val lanesDp = if (data != null) e.lanes.order.sumOf { sh.laneF(it, e.lanes).toDouble() }.toFloat() * LaneGeo.LANE else 0f
        val hoursTop = plotB + (LaneGeo.STRIP + lanesDp) * dp
        val axisTop = hoursTop + (if (ProGeo.hoursOn(v, e)) LaneGeo.HOURS else 0f) * dp

        // ---- the live head: where the newest reading is (within 3 minutes), advancing with each new minute
        val lastAt = v.lastAt?.takeIf { v.nowMs - it < 3 * 60_000L }
        var headX = Float.NaN
        var headY = Float.NaN
        if (lastAt != null && !folded) {
            val li = v.min.indexAt(lastAt)
            if (li in 0 until v.min.size && !v.min.v[li].isNaN()) {
                var hx = x(lastAt.toDouble()); var hy = y(v.min.v[li])
                val ol = slidePrev?.lastAt
                if (ol != null && sh.slide < 1f && ol != lastAt) {
                    val oi = slidePrev.min.indexAt(ol)
                    if (oi in 0 until slidePrev.min.size && !slidePrev.min.v[oi].isNaN()) {
                        hx = mixF(x(ol.toDouble()), hx, sh.slide); hy = mixF(y(slidePrev.min.v[oi]), hy, sh.slide)
                    }
                }
                if (hx in plotL - 1f..plotR + 2f) { headX = hx; headY = hy }
            }
        }
        // A: a short trail of the last 8 minutes in the live colour, fading along, only while minutes stream in
        if (st == HeartStyle.BROADCAST && e.live && !headX.isNaN() && single && open >= 600f) {
            val ser = v.min
            val li = ser.indexAt(lastAt!!)
            clipRect(plotL, plotT - 4f * dp, plotR + 2f * dp, plotB + 4f * dp) {
                for (k in 0 until 8) {
                    val i1 = li - k; val i0 = i1 - 1
                    if (i0 < 0 || ser.v[i0].isNaN() || ser.v[i1].isNaN()) break
                    val x1 = if (k == 0) headX else x(ser.tAt(i1).toDouble())
                    val y1 = if (k == 0) headY else y(ser.v[i1])
                    drawLine(c.live.copy(alpha = 1f - k / 8f), Offset(x(ser.tAt(i0).toDouble()), y(ser.v[i0])), Offset(x1, y1), lw, cap = StrokeCap.Round)
                }
            }
        }

        // ---- B: the calibrated sweep on open (a cursor rides the pen, then fades)
        if (st == HeartStyle.FLIGHT && !e.still && open < 750f) {
            val a = 1f - cl(open, 600f, 150f)
            val xs = plotL + pen * W
            drawLine(c.text2.copy(alpha = a), Offset(xs, plotT), Offset(xs, plotB), 1f * dp)
        }

        // ---- y labels and the unit above them
        tk = 60f
        var topTick = Float.NaN
        // 6.0 C-90: a tick's number is drawn only with room above it for the unit and a 6 dp gap, so at 200 % text the
        // unit never sits on the top number (the top tick leaves its number out instead)
        val unitL = tm.measure("bpm", AX)
        while (tk <= yHi + 0.5f) {
            if (tk >= yLo + 4f) {
                val l = tm.measure(tk.roundToInt().toString(), AX)
                val yy = y(tk)
                if (ProGeo.tickFits(yy, l.size.height.toFloat(), unitL.size.height.toFloat(), dp)) {
                    drawText(l, c.text2, Offset(plotL - 8f * dp - l.size.width, yy - l.size.height / 2f))
                    topTick = yy - l.size.height / 2f
                }
            }
            tk += 30f
        }
        if (!topTick.isNaN()) drawText(unitL, c.text2, Offset(plotL - 8f * dp - unitL.size.width, topTick - 6f * dp - unitL.size.height))

        // ---- x labels: hours (Day, spans, Overlay days), day names arriving after the camera (several days)
        val ty = axisTop + 6f * dp
        // B: no axis label under the head time box (the box is clamped inside the plot, so use its real extent)
        var boxL = Float.NaN; var boxR = Float.NaN
        if (st == HeartStyle.FLIGHT && !headX.isNaN() && lastAt != null) {
            val bw = tm.measure(e.c12.hm(lastAt), LB).size.width + 16f * dp
            boxL = (headX - bw / 2f).within(plotL, plotR - bw) - 6f * dp; boxR = boxL + bw + 12f * dp
        }
        fun underBox(l: Float, r: Float) = !boxL.isNaN() && r > boxL && l < boxR
        fun timeLabels(x0: HrView, a: Float, overlayAxis: Boolean) {
            if (a <= 0f) return
            val spanMs = if (overlayAxis) 86_400_000.0 else (d1 - d0)
            val named = !overlayAxis && x0.win.days.size in 2..14 && spanMs >= 2 * 86_400_000.0
            if (named) {
                x0.win.days.forEachIndexed { i, d ->
                    val s0 = DayClock.startMs(d, zone, x0.win.endMin).toDouble()
                    val s1 = DayClock.startMs(d.plusDays(1), zone, x0.win.endMin).toDouble()
                    val xa = max(x(s0), plotL); val xb = min(x(s1), plotR)
                    if (xb - xa < 28f * dp) return@forEachIndexed
                    val k = if (pv != null && x0 === v) DEC.transform(cl(chMs, 300f + 40f * i, 150f)) else 1f
                    if (k <= 0f) return@forEachIndexed
                    val isToday = d == e.today
                    val l = tm.measure(if (isToday) "Today" else Fmt.weekday(d), if (isToday) LB else AX)
                    if (underBox((xa + xb) / 2f - l.size.width / 2f, (xa + xb) / 2f + l.size.width / 2f)) return@forEachIndexed
                    drawText(l, if (isToday) c.text else c.text2, Offset((xa + xb) / 2f - l.size.width / 2f, ty + (1f - k) * 4f * dp), alpha = a * k)
                }
                return
            }
            val (step, secs) = proTick(spanMs, W / dp)
            val base = if (overlayAxis) x0.days.firstOrNull()?.series?.t0?.toDouble() ?: d0 else d0
            val top = if (overlayAxis) base + spanMs else d1
            val off = zone.rules.getOffset(Instant.ofEpochMilli(base.toLong())).totalSeconds * 1000L
            var t = Math.floorDiv(base.toLong() + off, step) * step - off
            if (t < base - 1) t += step
            var lastR = -1e9f  // 4.2c: a label that would touch the one before it is left out (large text, narrow plot)
            while (t <= top + 1) {
                val xx = if (overlayAxis) (plotL + (t - base) / spanMs * W).toFloat() else x(t.toDouble())
                if (xx >= plotL - 1f && xx <= plotR + 1f) {
                    val end = overlayAxis && t >= top - 1 || (!overlayAxis && x0.pick.range.spanMs == 0L && t.toDouble() >= x0.win.toMs - 1)
                    val txt = when {
                        step >= 86_400_000L -> Fmt.dayMonth(Instant.ofEpochMilli(t).atZone(zone).toLocalDate())
                        // the window's end reads "24:00" only on a midnight (a day ending at 04:00 ends "04:00", as hourSpan)
                        end && e.c12.h24 && atMidnight(t, e.c12.zone) -> "24:00"
                        else -> e.c12.tick(t, secs)
                    }
                    val l = tm.measure(txt, AX)
                    // P-18 (5.2 row 16): centred on its tick, kept inside the canvas (the gutter's empty foot takes an end
                    // label's left half), so 24 h labels ("00:00 06:00 12:00 18:00 24:00") keep every 6 hours on a phone
                    val lx = (xx - l.size.width / 2f).coerceIn(0f, max(0f, size.width - l.size.width))
                    if (!underBox(lx, lx + l.size.width) && lx >= lastR + 6f * dp) { drawText(l, c.text2, Offset(lx, ty), alpha = a); lastR = lx + l.size.width }
                    if (st == HeartStyle.FLIGHT) drawLine(c.text2.copy(alpha = a), Offset(xx, axisTop), Offset(xx, axisTop + 6f * dp), 1f * dp)
                }
                t += step
            }
        }
        if (pv != null) timeLabels(pv, 1f - STD.transform(cl(chMs, 0f, 150f)), false)
        val inA = if (pv != null) { if (v.win.days.size in 2..14 && v.pick.range.spanMs == 0L) 1f else cl(chMs, 300f, 150f) } else 1f
        if (folded) {
            timeLabels(v, inA * (1f - cl(foldMs, 0f, 150f)), false)
            timeLabels(v, foldLab, true)
        } else timeLabels(v, inA, false)

        // ---- B: the time tape (hour ticks) and the bpm tape (zone bars, 5 bpm ticks, the live readout)
        if (st == HeartStyle.FLIGHT) {
            val ta = if (e.still) 1f else STD.transform(cl(open, 200f, 300f))
            val span = d1 - d0
            val tick = when { span <= 26 * 3_600_000.0 -> 3_600_000L; span <= 8 * 86_400_000.0 -> 6 * 3_600_000L; else -> 0L }
            if (tick > 0) {
                val off = zone.rules.getOffset(Instant.ofEpochMilli(d0.toLong())).totalSeconds * 1000L
                var t = Math.floorDiv(d0.toLong() + off, tick) * tick - off
                while (t <= d1) {
                    val xx = x(t.toDouble())
                    if (xx in plotL..plotR) {
                        val local = Math.floorMod(t + off, 86_400_000L)
                        val major = if (tick == 3_600_000L) local % (6 * 3_600_000L) == 0L else local == 0L
                        drawLine(c.text2.copy(alpha = ta), Offset(xx, axisTop), Offset(xx, axisTop + (if (major) 6f else 3f) * dp), 1f * dp)
                    }
                    t += tick
                }
            }
            if (!headX.isNaN() && lastAt != null) {
                val l = tm.measure(e.c12.hm(lastAt), LB)
                val bw = l.size.width + 16f * dp; val bh = l.size.height + 2f * dp
                val bx = (headX - bw / 2f).within(plotL, plotR - bw)
                drawRoundRect(c.surface2.copy(alpha = ta), Offset(bx, ty - 1f * dp), Size(bw, bh), CornerRadius(8f * dp))
                drawText(l, c.text, Offset(bx + 8f * dp, ty), alpha = ta)
            }
            val x0 = plotR + 10f * dp
            if (zones != null) for (z in 1..5) {
                val a = max(zones.bounds[z - 1].toFloat(), yLo); val b = min(if (z < 5) zones.bounds[z].toFloat() else yHi, yHi)
                if (b > a) drawRect(c.z[z - 1].copy(alpha = ta), Offset(x0, y(b)), Size(3f * dp, y(a) - y(b)))
            }
            var bt = (kotlin.math.ceil(yLo / 5f) * 5f)
            while (bt <= yHi) {
                val yy = y(bt).roundToInt() + 0.5f
                drawLine(c.text2.copy(alpha = ta), Offset(x0 + 5f * dp, yy), Offset(x0 + 5f * dp + (if (bt.roundToInt() % 10 == 0) 8f else 4f) * dp, yy), 1f * dp)
                bt += 5f
            }
            val hi = events.lastOrNull { it.kind == ProKind.HIGH }
            if (hi != null && single && hi.bpm != null) {
                val ka = (el(sh, hi.key, e.still)?.let { STD.transform(cl(it, 0f, 150f)) } ?: 1f) * ta
                val yy = y(hi.bpm.toFloat())
                path2.reset(); path2.moveTo(x0 + 16f * dp, yy); path2.lineTo(x0 + 22f * dp, yy - 4f * dp); path2.lineTo(x0 + 22f * dp, yy + 4f * dp); path2.close()
                drawPath(path2, c.text.copy(alpha = ka))
            }
            if (!headX.isNaN() && lastAt != null) {
                val now = v.min.v[v.min.indexAt(lastAt)]
                val yy = headY
                drawRoundRect(c.surface2.copy(alpha = ta), Offset(x0 + 4f * dp, yy - 14f * dp), Size(44f * dp, 28f * dp), CornerRadius(8f * dp))
                path2.reset(); path2.moveTo(x0 + 4f * dp, yy - 5f * dp); path2.lineTo(x0 - 1f * dp, yy); path2.lineTo(x0 + 4f * dp, yy + 5f * dp); path2.close()
                drawPath(path2, c.surface2.copy(alpha = ta))
                val l = tm.measure(now.roundToInt().toString(), BS)
                drawText(l, c.text, Offset(x0 + 26f * dp - l.size.width / 2f, yy - l.size.height / 2f), alpha = ta)
            }
        }

        // ---- the live dot: a surface ring, one pulse per band beat (scale 1 -> 1.15 -> 1 over min(0.4 RR, 300 ms)).
        // C-20: drawn here at rest; the pulse is drawn by [beat] on a small layer of its own, so a beat redraws only that
        val ha = if (headX.isNaN()) 0f else if (e.still) 1f else cl(open, 450f, 150f)
        if (ha > 0f) {
            drawCircle(c.surface.copy(alpha = ha), 7f * dp, Offset(headX, headY))
            drawCircle(c.live.copy(alpha = ha), 5f * dp, Offset(headX, headY))
        }
        sh.dotX = if (ha > 0f) headX else Float.NaN
        sh.dotY = headY
        sh.dotA = ha

        // ---- tags: A's Day high on its rail above the plot (slides 40 dp into place once confirmed), C's personal best
        // and the high's ring; 4.2c: rise tags (lowest peaks first, off the line) and recovery tags where they fit
        val tagA = 1f - scrubA
        val taken = ArrayList<Rect>(8)
        if (!headX.isNaN()) taken += Rect(headX - 9f * dp, headY - 9f * dp, headX + 9f * dp, headY + 9f * dp)
        data?.notes?.forEach { n -> val nx = x(n.atMs.toDouble()); if (nx in plotL..plotR) taken += Rect(nx - 8f * dp, plotB - 18f * dp, nx + 8f * dp, plotB) }
        if (dayView && tagA > 0f && pv == null) {
            val hi = events.lastOrNull { it.kind == ProKind.HIGH }
            if (st == HeartStyle.BROADCAST && hi != null && hi.bpm != null) {
                val t = el(sh, hi.key, e.still)
                val k = t?.let { DEC.transform(cl(it, 0f, 250f)) } ?: 1f
                val fa = t?.let { STD.transform(cl(it, 0f, 150f)) } ?: 1f
                val px = x(hi.atMs.toDouble()); val py = y(hi.bpm.toFloat())
                if (px in plotL..plotR) {
                    val why = data?.let { highWhy(it, hi.atMs) }
                    // the rail runs from the plot's left to the card's edge; the time and cause end in "…" where it is
                    // narrower than the words, and "Day high" becomes "High" at large text
                    val railR = size.width - 2f * dp
                    val l2 = tm.measure("${hi.bpm} bpm", BS)
                    // P-12: "Day high" gives way to "High" before the time is cut; the time is never cut, only the cause
                    val timeW = tm.measure(" · " + e.c12.hm(hi.atMs), AX).size.width
                    val l1 = tm.measure("Highest minute ", AX).let { if (railR - plotL - 24f * dp - it.size.width - l2.size.width - timeW < 0f) tm.measure("High ", AX) else it }
                    val room = railR - plotL - 24f * dp - l1.size.width - l2.size.width
                    val l3 = if (room < timeW) null else tm.measure(" · " + e.c12.hm(hi.atMs) + (why?.let { " · $it" } ?: ""), AX,
                        overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room.toInt()))
                    val w = l1.size.width + l2.size.width + (l3?.size?.width ?: 0) + 24f * dp
                    val h = max(32f * dp, l2.size.height + 8f * dp)
                    val bx = ((px - w / 2f).coerceAtMost(railR - w).coerceAtLeast(plotL)) + (1f - k) * 40f * dp
                    val by = plotT - h - 8f * dp
                    val a = fa * tagA * pen
                    drawLine(c.text2.copy(alpha = a), Offset(px, by + h), Offset(px, py - 7f * dp), 1f * dp)
                    drawCircle(c.text.copy(alpha = a), 5f * dp, Offset(px, py), style = Stroke(1.5f * dp))
                    drawRoundRect(c.surface2.copy(alpha = a), Offset(bx, by), Size(w, h), CornerRadius(8f * dp))
                    val base = by + h / 2f
                    drawText(l1, c.text2, Offset(bx + 12f * dp, base - l1.size.height / 2f), alpha = a)
                    drawText(l2, c.text, Offset(bx + 12f * dp + l1.size.width, base - l2.size.height / 2f), alpha = a)
                    if (l3 != null) drawText(l3, c.text2, Offset(bx + 12f * dp + l1.size.width + l2.size.width, base - l3.size.height / 2f), alpha = a)
                    taken += Rect(px - 7f * dp, py - 7f * dp, px + 7f * dp, py + 7f * dp)
                }
            }
            if (st == HeartStyle.TELEMETRY) {
                if (hi != null && hi.bpm != null) {
                    val a = (el(sh, hi.key, e.still)?.let { STD.transform(cl(it, 0f, 150f)) } ?: 1f) * pen
                    val px = x(hi.atMs.toDouble())
                    if (px in plotL..plotR) drawCircle(c.text.copy(alpha = a), 5f * dp, Offset(px, y(hi.bpm.toFloat())), style = Stroke(1.5f * dp))
                }
                val best = events.lastOrNull { it.kind == ProKind.BEST }
                if (best != null && best.bpm != null) {
                    val k = if (e.still) 1f else DEC.transform(cl(open, 450f, 250f))
                    val px = x(best.atMs.toDouble()); val py = y(best.bpm.toFloat())
                    if (px in plotL..plotR && k > 0f) {
                        val a = k * tagA
                        val l1 = tm.measure("Lowest minute (30 days)", LB)
                        val l2 = tm.measure("Lowest ${best.bpm} bpm · ${e.c12.hm(best.atMs)}", AX)
                        val w = max(l1.size.width, l2.size.width) + 24f * dp
                        val h = l1.size.height + l2.size.height + 16f * dp
                        val bx = (px - 24f * dp).coerceAtMost(plotR - w).coerceAtLeast(plotL + 2f * dp)
                        val by = plotT + 4f * dp + (1f - k) * 8f * dp
                        if (py - 7f * dp > by + h) drawLine(c.accent.copy(alpha = a), Offset(px, by + h), Offset(px, py - 7f * dp), 1f * dp)
                        drawCircle(c.accent.copy(alpha = a), 5f * dp, Offset(px, py), style = Stroke(2f * dp))
                        drawRoundRect(c.surface2.copy(alpha = a), Offset(bx, by), Size(w, h), CornerRadius(8f * dp))
                        drawText(l1, c.accent, Offset(bx + 12f * dp, by + 8f * dp), alpha = a)
                        drawText(l2, c.text2, Offset(bx + 12f * dp, by + 8f * dp + l1.size.height), alpha = a)
                        taken += Rect(bx, by, bx + w, by + h)
                    }
                }
            }
            if (data != null && colTop.size >= cols) {
                // the open clock: a tag appears when the pen reaches its peak; a new rise while streaming: its own clock
                val appear: (Rise) -> Float = { r ->
                    sh.el(r.key, e.still)?.let { DEC.transform(cl(it, 0f, 250f)) }
                        ?: if (e.still) 1f else DEC.transform(cl(open - reachMs(((x(r.atMs.toDouble()) - plotL) / W).coerceIn(0f, 1f)), 0f, 250f))
                }
                lanes.riseTags(this, data.rises, lk, ::y, plotT, plotB, colTop, taken, if (st == HeartStyle.BROADCAST) hi?.atMs else null, appear, tagA, zoneLabs)
                lanes.recovTags(this, data.recov, lk, ::y, plotT, plotB, colTop, colBot, (taken + zoneLabs).toMutableList(), tagA * (if (e.still) 1f else cl(open, 600f, 250f)))
            }
        }

        // ---- scrub: a 1 dp guide through the plot and every lane, the series dot (snaps magnetically to events, rise
        // peaks, recovery ends and notes), the rich readout right of the finger (else left; never over the point)
        val raw = sh.scrubRaw
        if (!raw.isNaN() && scrubA > 0f && !folded) {
            val tRaw = tAt(plotL + raw * W)
            val snapped = HrPro.snap(v.snaps(), tRaw, (d1 - d0) / W, ProGeo.SNAP * dp)
            val disp = sh.scrubDisp(snapped?.let { ((it.atMs - d0) / (d1 - d0)).toFloat() } ?: raw)
            val px = plotL + disp.coerceIn(0f, 1f) * W
            val ser = seriesOf(v, d1 - d0)
            val tShow = snapped?.atMs?.toDouble() ?: tAt(px)
            val i = ser.indexAt(tShow.toLong()).takeIf { it in 0 until ser.size && !ser.v[it].isNaN() }
                ?: HrEnvelope.indexNear(ser, tShow)
            drawLine(c.text2.copy(alpha = scrubA), Offset(px, plotT), Offset(px, axisTop), 1f * dp)
            val l1: String; val l2: String
            val more = ArrayList<String>(10)
            var py = plotB
            val at: Long
            if (i != null) {
                val bpm = snapped?.bpm ?: ser.v[i].roundToInt()
                at = snapped?.atMs ?: ser.tAt(i)
                py = y(snapped?.bpm?.toFloat() ?: ser.v[i])
                val sc = 1f + 0.15f * (1f - sh.snapK)
                drawCircle(c.series.copy(alpha = scrubA), 5f * dp * sc, Offset(px, py))
                val d = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
                val secs = ser.stepMs < 60_000L
                val src = when (ser.src[i].toInt()) { HrSrc.LIVE.ordinal -> "band live"; HrSrc.SYNCED.ordinal -> "Health Connect"; else -> null }
                l1 = listOfNotNull(snapped?.label ?: Fmt.date(d, e.today), e.c12.hm(at, secs && snapped == null), src).joinToString(" · ")
                val zn = zones?.zoneOf(bpm)
                l2 = "$bpm bpm" + (zn?.let { if (it == 0) " · Below zones" else " · Zone $it · ${ZONE_WORDS[it]}" } ?: "")
                snapped?.let { snapDetail(v, it) }?.let { more += it }
                if (data == null || Lane.SLEEP !in e.lanes.on) v.marks.firstOrNull { at >= it.fromMs && at < it.toMs }?.kind?.words?.let { more += it.replaceFirstChar { ch -> ch.uppercase() } }
            } else {
                at = tAt(px).toLong()
                l1 = Fmt.date(Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), e.today) + " · " + e.c12.hm(at)
                l2 = v.gaps.firstOrNull { at >= it.fromMs && at < it.toMs }?.why?.words?.replaceFirstChar { it.uppercase() } ?: "No reading"
            }
            // a lane line the event detail already says ("Walk · band session") is not said twice
            if (data != null) lanes.laneLines(data, e.lanes.shown, at, single, e.today).forEach { ln -> if (more.none { it.contains(ln) }) more += ln }
            readout(this, tm, c, l1, l2, more, px, py, plotT, size.width, size.height, scrubA, dp)
        }

        // ---- 4.2c: the tapped hour's tooltip over the hour strip
        val hs = e.ui?.hourSel
        if (hs != null && data?.hours != null && ProGeo.hoursOn(v, e) && scrubA < 1f) {
            val cell = data.hours.firstOrNull { it.hour == hs }
            if (cell != null) {
                val s0 = dayStart(v, zone)
                val (w1, w2) = lanes.hourWords(cell, s0, e.c12)
                val cx = x(s0 + (hs + 0.5) * 3_600_000.0).coerceIn(plotL, plotR)
                lanes.tip(this, lk, w1.substringBefore(" · "), w1.substringAfter(" · "), w2, cx, hoursTop, 0f, size.width, 1f - scrubA)
            }
        }

        // ---- nothing in this range: say so
        if (v.empty && open > 200f) {
            // P-22: nothing connected and no Health Connect: say what to turn on
            val words = sh.noSource ?: if (v.pick.range == HrRange.LIVE) "Waiting for the band's readings" else "No heart rate in this range yet"
            emptyWords(tm, words, AX, plotL, W, (plotT + plotB) / 2f, c.surface, c.text2)
        }
    }

    private fun el(sh: HrShown, key: String, still: Boolean) = sh.el(key, still)
    private fun abs(f: Float) = kotlin.math.abs(f)

    // ------------------------------------------------------------------------------------------------ 4.2c

    private val lanes = LanePainter()
    private var colTop = FloatArray(0)
    private var colBot = FloatArray(0)

    /** The line's highest and lowest y per pixel column, from the envelope just built (NaN = no line there). */
    private fun extents(cols: Int, y: (Float) -> Float) {
        if (colTop.size < cols) { colTop = FloatArray(cols); colBot = FloatArray(cols) }
        val en = env
        for (cc in 0 until cols) {
            val o = cc * HrEnvelope.W
            if (o + 3 >= en.size || en[o].isNaN()) { colTop[cc] = Float.NaN; colBot[cc] = Float.NaN; continue }
            var t = Float.MAX_VALUE; var b = -Float.MAX_VALUE
            for (k in 0..3) { val v = en[o + k]; if (!v.isNaN()) { val yy = y(v); if (yy < t) t = yy; if (yy > b) b = yy } }
            colTop[cc] = t; colBot[cc] = b
        }
    }

    /** When (ms into the open) the pen (600 ms DEC) reaches the fraction [fx] of the plot. */
    private fun reachMs(fx: Float): Float {
        var lo = 0f; var hi = 600f
        repeat(14) { val m = (lo + hi) / 2f; if (DEC.transform(m / 600f) < fx) lo = m else hi = m }
        return hi
    }

    /** What the day high happened during: the activity at that minute, else the rise's cause ("Run", "Stairs"). */
    private fun highWhy(d: DataExtra, t: Long): String? {
        d.lanesAt(t)?.acts?.firstOrNull { t >= it.fromMs - 60_000L && t < it.toMs + 120_000L }?.let { return it.name }
        return d.rises.firstOrNull { kotlin.math.abs(it.atMs - t) <= 5 * 60_000L }?.words?.substringBefore(" · ")
    }

    /** The rich readout: right of the finger inside the plot, else left, else from the card edge; never over the point. */
    private fun readout(ds: DrawScope, tm: TextMeasurer, c: AirColors, l1: String, l2: String, more: List<String>, px: Float, py: Float, plotT: Float, w: Float, h: Float, a: Float, dp: Float) = with(ds) {
        val t1 = tm.measure(l1, AX); val t2 = tm.measure(l2, BS)
        val ms = more.map { tm.measure(it, AX) }
        val bw = maxOf(t1.size.width, t2.size.width, ms.maxOfOrNull { it.size.width } ?: 0) + 24f * dp
        val bh = t1.size.height + t2.size.height + ms.sumOf { it.size.height } + 16f * dp
        var bx = px + 14f * dp
        if (bx + bw > w - 2f * dp) bx = px - 14f * dp - bw
        if (bx < 0f) bx = 0f
        var by = plotT
        if (px >= bx - 6f * dp && px <= bx + bw + 6f * dp && py >= by - 6f * dp && py <= by + bh + 6f * dp) by = if (py - 14f * dp - bh >= 0f) py - 14f * dp - bh else py + 14f * dp
        by = by.coerceIn(0f, max(0f, h - bh))
        drawRoundRect(c.surface2.copy(alpha = a), Offset(bx, by), Size(bw, bh), CornerRadius(8f * dp))
        var yy = by + 8f * dp
        drawText(t1, c.text2, Offset(bx + 12f * dp, yy), alpha = a); yy += t1.size.height
        drawText(t2, c.text, Offset(bx + 12f * dp, yy), alpha = a); yy += t2.size.height
        ms.forEach { drawText(it, c.text2, Offset(bx + 12f * dp, yy), alpha = a); yy += it.size.height }
    }

    /** Heat map: 30 rows by 24 hours; the plot grows to 420 dp, rows fade in top-down 10 ms apart; 00:00-24:00 under it. */
    private fun paintHeat(ds: DrawScope, sh: HrShown, e: ProEnv, v: HrView, g: HeatGrid, plotL: Float, plotT: Float, plotR: Float) = with(ds) {
        val dp = density
        val c = e.c
        val open = if (e.still) 1e9f else sh.penT
        val bottom = plotT + mixF(ProGeo.PLOT, LaneGeo.HEAT, ProGeo.heatK(sh, e)) * dp
        val lk = LaneCtx(c, e.tm, dp, e.c12.zone, e.c12, e.today, plotL, plotR, 0.0, 1.0, true, e.style)
        lanes.heat(this, g, lk, plotT, bottom, e.ui?.heatSel, { d -> if (e.still) 1f else STD.transform(cl(open, 10f * d, 150f)) }, 1f)
        // 5.2 V10: the hours run from the day's start (midnight, or the day's end): "04:00 ... 04:00"
        val base = DayClock.startMs(e.today, e.c12.zone, v.win.endMin)
        for (hh in 0..24 step 6) {
            val xx = plotL + (plotR - plotL) * hh / 24f
            val txt = if (hh == 24 && e.c12.h24 && v.win.endMin == 0) "24:00" else e.c12.tick(base + hh * 3_600_000L, false)
            val l = e.tm.measure(txt, AX)
            val lx = when (hh) { 0 -> xx; 24 -> xx - l.size.width; else -> xx - l.size.width / 2f }
            drawText(l, c.text2, Offset(lx, bottom + 6f * dp))
        }
        lanes.heatLegend(this, lk, bottom + ProGeo.AXIS * dp, 1f)
        e.ui?.heatSel?.let { (d, hh) ->
            if (d !in g.days.indices) return@let
            val (a1, a2, a3) = lanes.heatWords(g, d, hh, e.c12, e.c12.zone)
            val rh = (bottom - plotT) / g.days.size
            lanes.tip(this, lk, a1, a2, a3, plotL + (plotR - plotL) * (hh + 0.5f) / 24f, plotT + d * rh, 0f, size.width, 1f)
        }
    }

    /** Day ranges: a bar per day low to high with the average tick and the resting dot, lanes as one value per day. */
    private fun paintRanges(ds: DrawScope, sh: HrShown, e: ProEnv, v: HrView, data: DataExtra, lk: LaneCtx, yLo: Float, yHi: Float, plotT: Float, plotB: Float, open: Float) = with(ds) {
        val dp = density
        val c = e.c
        fun y(b: Float) = plotB - (b - yLo) / (yHi - yLo) * (plotB - plotT)
        var tk = 60f
        var topTick = Float.NaN
        val unitL = e.tm.measure("bpm", AX) // 6.0 C-90: the unit keeps 6 dp clear of the top number at any text size
        while (tk <= yHi + 0.5f) {
            if (tk >= yLo + 4f) {
                val yy = y(tk).roundToInt() + 0.5f
                drawLine(c.grid, Offset(lk.plotL, yy), Offset(lk.plotR, yy), 1f * dp)
                val l = e.tm.measure(tk.roundToInt().toString(), AX)
                if (ProGeo.tickFits(yy, l.size.height.toFloat(), unitL.size.height.toFloat(), dp)) {
                    drawText(l, c.text2, Offset(lk.plotL - 8f * dp - l.size.width, yy - l.size.height / 2f))
                    topTick = yy - l.size.height / 2f
                }
            }
            tk += 30f
        }
        if (!topTick.isNaN()) drawText(unitL, c.text2, Offset(lk.plotL - 8f * dp - unitL.size.width, topTick - 6f * dp - unitL.size.height))
        val n = data.ranges.size
        val stagger = if (n > 1) min(40f, 600f / (n - 1)) else 0f
        val scrubA = sh.scrubA
        val raw = sh.scrubRaw
        val sel = if (!raw.isNaN() && scrubA > 0f) (raw * n).toInt().coerceIn(0, n - 1) else null
        lanes.ranges(this, data.ranges, lk, ::y, plotT, plotB, { i -> if (e.still) 1f else DEC.transform(cl(open, stagger * i, 300f)) }, sel, 1f)
        val bottom = lanes.rangeLanes(this, data.ranges, e.lanes.order, { sh.laneF(it, e.lanes) }, lk, plotB, 1f)
        lanes.rangeRows(this, data.ranges, lk, bottom + 4f * dp, 1f)
        if (sel != null) {
            val r = data.ranges[sel]
            val cx = lk.plotL + (sel + 0.5f) * lk.W / n
            val l1 = if (r.date == e.today) "Today" else Fmt.weekday(r.date) + " " + Fmt.dayMonth(r.date)
            val l2 = if (r.low != null && r.high != null) "${r.low}–${r.high} bpm" + (r.avg?.let { " · average $it" } ?: "") else "No readings"
            val more = listOfNotNull(r.rest?.let { "Resting $it bpm (band)" }, r.z2?.let { "Zone 2 and up ${Fmt.dur(it)}" }, r.steps?.let { "${Fmt.count(it)} steps" }, r.hrv?.let { "HRV ${it.roundToInt()} ms" })
            readout(this, e.tm, c, l1, l2, more, cx, r.avg?.let { y(it.toFloat()) } ?: plotB, plotT, size.width, size.height, scrubA, dp)
        }
    }
}

/** A tick step (ms) at least about 56 dp apart, and whether labels need seconds. */
internal fun proTick(spanMs: Double, widthDp: Float): Pair<Long, Boolean> {
    val steps = longArrayOf(5_000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000, 900_000, 1_800_000, 3_600_000, 7_200_000,
        10_800_000, 21_600_000, 43_200_000, 86_400_000, 172_800_000, 432_000_000, 604_800_000)
    val perDp = spanMs / max(1f, widthDp)
    val st = steps.firstOrNull { it / perDp >= 56.0 } ?: steps.last()
    return st to (st < 60_000L)
}

// ======================================================================================================== Compose

/** The plot of a pro style: one Canvas, gestures from the card, the TalkBack summary as its one node. */
@Composable
internal fun ProCanvas(shown: HrShown, e: ProEnv, gestures: Modifier) {
    val painter = remember { ProPainter() }
    val v = shown.cur
    val talk = v?.let { proTalk(it, e) + laneTalk(it, e).let { t -> if (t.isEmpty()) "" else " $t" } } ?: "Heart rate graph, loading."
    // CLEAR 4.8 "Read days": on a range of several days each use reads the next day's numbers
    val readDay = remember(v?.pick) { mutableIntStateOf(-1) }
    Box(Modifier.fillMaxWidth()) {
        Canvas(
            // the height follows the lanes switching and the heat map growing: read in the layout phase only
            Modifier.fillMaxWidth().layout { m, cons ->
                val h = (ProGeo.height(shown, e) * density).roundToInt()
                val pl = m.measure(cons.copy(minHeight = h, maxHeight = h))
                layout(pl.width, h) { pl.place(0, 0) }
            }.semantics {
                contentDescription = talk
                if (v != null && v.win.days.size >= 2) {
                    val i = readDay.intValue
                    if (i in v.win.days.indices) stateDescription = proDayWords(v, i, e.c12.zone, e.zones, e.today)
                    customActions = listOf(CustomAccessibilityAction("Read days") { readDay.intValue = (i + 1) % v.win.days.size; true })
                }
            }.then(gestures),
        ) {
            painter.paint(this, shown, e)
        }
        // C-20: the live dot's beat on a layer of its own: the graph above is not redrawn on each beat
        if (e.live && !e.still && !Lite.on) Canvas(Modifier.matchParentSize().graphicsLayer()) { painter.beat(this, shown, e) } // round 5 C-92: Lite
    }
}

/** One day of a several-day range in words: "Sat 5 Dec: lowest 52, highest 160, average 74 bpm, 42 minutes in zone 2 or higher." */
internal fun proDayWords(v: HrView, i: Int, zone: java.time.ZoneId, zones: Zones?, today: LocalDate): String {
    val d = v.win.days[i]
    val a = DayClock.startMs(d, zone, v.win.endMin)
    val b = DayClock.startMs(d.plusDays(1), zone, v.win.endMin)
    val s = v.min
    var lo = Float.NaN; var hi = Float.NaN; var sum = 0.0; var n = 0; var z = 0
    val floor = zones?.bounds?.get(1)
    for (k in max(0, s.indexAt(a)) until min(s.size, s.indexAt(b))) {
        val x = s.v[k]
        if (x.isNaN()) continue
        if (lo.isNaN() || x < lo) lo = x
        if (hi.isNaN() || x > hi) hi = x
        sum += x; n++
        if (floor != null && x.roundToInt() >= floor) z++
    }
    val name = if (d == today) "Today" else Fmt.date(d, today)
    if (n == 0) return "$name: no readings."
    return "$name: lowest ${lo.roundToInt()}, highest ${hi.roundToInt()}, average ${(sum / n).roundToInt()} bpm" +
        (if (floor != null) ", ${(z * s.stepMs / 60_000L)} minutes in zone 2 and up." else ".")
}

/** "Heart rate, today. Lowest 49 at 04:18, highest 146 at 22:07, average 82. 26 minutes in zone 2 or higher. Your usual range is shown as a band." */
internal fun proTalk(v: HrView, e: ProEnv): String {
    if (v.empty) return "Heart rate graph: no readings in this range yet."
    val st = v.stats
    val p = v.pro
    val single = v.win.days.size == 1
    val what = when {
        v.pick.range == HrRange.LIVE -> "the last 3 minutes"
        single && v.win.days.first() == e.today -> "today"
        single -> Fmt.date(v.win.days.first(), e.today)
        else -> "${v.win.days.size} days"
    }
    return "Heart rate, $what. Lowest ${st.low} at ${e.c12.hm(st.lowAt)}, highest ${st.high} at ${e.c12.hm(st.highAt)}, average ${st.avg}." +
        (p?.stats?.z2?.let { " $it minutes in zone 2 and up." } ?: "") +
        (if (p?.usual != null && v.pick.range != HrRange.LIVE) " Your usual range is shown as a band." else "") +
        (if (v.gaps.isNotEmpty()) " ${v.gaps.size} gap${if (v.gaps.size == 1) "" else "s"} without readings." else "")
}

/** A number that counts (300 ms standard) from its last value to the new one, drawn in the draw phase; [roll] = odometer digits. */
@Composable
private fun ProNum(value: Int?, style: TextStyle, color: Color, roll: Boolean = false, intro: (() -> Float)? = null, fmt: (Int) -> String = { "$it" }) {
    val still = LocalStill.current || LocalHrFx.current != null
    val tm = rememberTextMeasurer(cacheSize = 24)
    val anim = remember { Animatable(1f) }
    val st = remember { IntArray(2).also { it[0] = value ?: 0; it[1] = value ?: 0 } }
    LaunchedEffect(value, still) {
        val to = value ?: return@LaunchedEffect
        if (to == st[1]) return@LaunchedEffect
        st[0] = mixF(st[0].toFloat(), st[1].toFloat(), anim.value).roundToInt(); st[1] = to
        if (still) anim.snapTo(1f) else { anim.snapTo(0f); anim.animateTo(1f, tween(Motion.COUNT, easing = Motion.standard)) }
    }
    if (value != null && st[1] != value && still) { st[0] = value; st[1] = value }
    val final = value?.let(fmt) ?: "–"
    val lay = remember(final, style) { tm.measure(if (roll && value != null) "0".repeat(max(1, final.length)) else final, style) }
    val d = LocalDensity.current
    Box(
        Modifier.size(with(d) { lay.size.width.toDp() + 2.dp }, with(d) { lay.size.height.toDp() })
            .semantics { contentDescription = final }
            .drawBehind {
                if (value == null) { drawText(tm.measure("–", style), color); return@drawBehind }
                val p = if (still) 1f else anim.value
                val vf = mixF(st[0].toFloat(), st[1].toFloat(), p)
                if (!roll) { drawText(tm.measure(fmt(vf.roundToInt()), style), color); return@drawBehind }
                odometer(tm, style, color, vf, if (still) 1f else intro?.invoke() ?: 1f)
            },
    )
}

/** Tabular digits that slide vertically to [v] (each column carries into the next), clipped to the line. */
private fun DrawScope.odometer(tm: TextMeasurer, style: TextStyle, color: Color, v: Float, intro: Float) {
    val n = max(v, 0f).roundToInt().toString().length
    val zero = tm.measure("0", style)
    val cw = zero.size.width.toFloat()
    val lh = zero.size.height.toFloat()
    clipRect(0f, 0f, size.width, size.height) {
        for (i in 0 until n) {
            var p = 1f; repeat(n - 1 - i) { p *= 10f }
            val pos = if (p == 1f) v else { val below = v % p; floor(v / p) + ((below - (p - 1f)).coerceIn(0f, 1f)) }
            val d0 = (floor(pos).toInt() % 10 + 10) % 10
            val fr = pos - floor(pos)
            val k = DEC.transform((intro * 1.4f - i * 0.12f).coerceIn(0f, 1f))
            val dy = (1f - k) * lh
            drawText(tm.measure(d0.toString(), style), color, Offset(i * cw, -fr * lh + dy), alpha = k)
            if (fr > 0.001f) drawText(tm.measure(((d0 + 1) % 10).toString(), style), color, Offset(i * cw, (1f - fr) * lh + dy), alpha = k)
        }
    }
}

/** The card body above and around the plot for a pro style: title, the style's lead, the plot, legend, Overlay days, the style chip. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProBody(
    s: UiState, shown: HrShown, e: ProEnv, pick: HrPick, title: String, canBack: Boolean, canFwd: Boolean, showOverlay: Boolean,
    gestures: Modifier, onStep: (Int) -> Unit, onOverlay: (Boolean) -> Unit, onStyle: () -> Unit, swipe: Modifier,
    first: LocalDate? = null,
) {
    val v = shown.cur
    val p = v?.pro
    val st = e.style
    val wholeDay = v != null && v.pick.range.spanMs == 0L && v.win.days.size == 1
    val us = p?.usual
    val c = e.c
    val lastAt = v?.lastAt?.takeIf { v.nowMs - it < 3 * 60_000L }
    Row(Modifier.fillMaxWidth().then(swipe), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val tt = if (st == HeartStyle.TELEMETRY && wholeDay && us?.weekday != null) (if (v!!.win.days.first() == e.today) "Today" else Fmt.date(v.win.days.first(), e.today)) + " vs ${us.name}" else title
            T(tt, AirType.titleS)
            when (st) {
                HeartStyle.BROADCAST -> if (e.live && lastAt != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(c.live)); Spacer(Modifier.width(6.dp)); T("Live", AirType.label, color = c.text2)
                } else T(if (shown.noSource != null) HEART_NOTHING_YET else "From your band", AirType.secondary, color = c.text2)
                HeartStyle.FLIGHT -> T(when {
                    e.live && lastAt != null -> "Live · ${e.c12.hm(lastAt)}"
                    shown.noSource != null -> HEART_NOTHING_YET  // P-22: never names the band while nothing feeds it
                    else -> "From your band · one point a minute"
                }, AirType.secondary, color = c.text2)
                HeartStyle.TELEMETRY -> TelemetryDelta(v, e)
                else -> Unit
            }
        }
        if (pick.range != HrRange.LIVE) {
            IconTarget(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Earlier", if (canBack) c.text else c.divider) { if (canBack) onStep(-1) }
            IconTarget(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Later", if (canFwd) c.text else c.divider) { if (canFwd) onStep(1) }
        }
    }
    when (st) {
        HeartStyle.TELEMETRY -> Sectors(shown, v, e)
        HeartStyle.STUDIO -> StudioLead(s, shown, v, e)
        else -> Unit
    }
    Spacer(Modifier.height(8.dp))
    ProCanvas(shown, e, gestures)
    // legend (Day ranges: its own; the heat map's is in the canvas)
    if (e.mode == HrMode.RANGES) FlowRow(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        LegendItem("Low to high, average", 6, c.series)
        LegendItem("Resting", 7, c.text)
    } else if (e.mode == HrMode.LINE) FlowRow(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val single = v != null && v.win.days.size == 1
        LegendItem(when {
            v != null && e.overlay && v.days.size in 2..7 && v.days.any { it.today } -> "Today"
            v == null || !single -> "Heart rate"
            v.win.days.first() == e.today -> "Today"
            else -> Fmt.weekday(v.win.days.first())
        }, 0, c.series)
        if (st == HeartStyle.TELEMETRY && wholeDay && us?.ghost != null) LegendItem("Usual " + us.name.removePrefix("usual "), 1, c.seriesPrev)
        if (us != null && v?.pick?.range != HrRange.LIVE) LegendItem(if (st == HeartStyle.TELEMETRY) "Usual range" else "Your usual", 2, c.usualBand)
        if (v != null && v.days.size in 2..7) {
            val past = v.days.filter { !it.today }
            if (past.isNotEmpty()) Box(Modifier.graphicsLayer { alpha = cl(shown.fold(e.overlay) * proFoldMs(v.days.size), 300f + 40f * (v.days.size - 1), 150f) }) {
                LegendItem(Fmt.weekday(past.first().date) + "–" + Fmt.weekday(past.last().date), 0, c.seriesPrev)
            }
        }
        // 4.2c: the source strip's key, then the compare day at the end (so nothing else moves)
        if (v?.data != null) {
            LegendItem("Band live", 3, c.series)
            LegendItem("Health Connect", 4, c.seriesPrev)
            LegendItem("No data", 5, c.outline)
        }
        v?.data?.compare?.let { cm -> if (!(st == HeartStyle.TELEMETRY && cm.pick.kind == CompareKind.USUAL)) LegendItem(cm.label.replaceFirstChar { it.uppercase() }, 1, c.seriesPrev) }
    }
    if (showOverlay) {
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            T("Overlay days", AirType.body, Modifier.weight(1f))
            Switch(
                checked = e.overlay, onCheckedChange = onOverlay,
                colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.surface2, uncheckedBorderColor = c.outline, uncheckedThumbColor = c.outline),
            )
        }
    }
    e.ui?.let { h ->
        if (v != null && v.win.days.size >= 2) ModeChips(h, pick, v.win.days.size)
        DataToolbar(h, v, e.today, first)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        T("Graph style", AirType.body, Modifier.weight(1f))
        StyleChip(st, onStyle)
    }
}

/** 4.2c: Line / Day ranges / Heat map (30 days) for a range of several days. */
@Composable
internal fun ModeChips(h: HrDataUi, pick: HrPick, days: Int) {
    val modes = listOfNotNull(HrMode.LINE, HrMode.RANGES, HrMode.HEAT.takeIf { pick.range == HrRange.D30 })
    val cur = effMode(h.mode, pick, days)
    Box(Modifier.fillMaxWidth().height(1.dp).background(air.divider))
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        modes.forEach { m ->
            val on = m == cur
            Box(
                Modifier.heightIn(min = 48.dp).clickable(role = Role.RadioButton, onClickLabel = m.label) { h.mode = m; h.heatSel = null }
                    .semantics { contentDescription = m.label; stateDescription = if (on) "Selected" else "Not selected" },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.heightIn(min = 36.dp).clip(Radius.full).background(if (on) air.accentC else Color.Transparent)
                        .border(1.dp, if (on) air.accentC else air.outline, Radius.full).padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) { T(m.label, AirType.label, color = if (on) air.onAccentC else air.text, maxLines = 1) }
            }
        }
    }
}

/** 4.2c: Layers · n, Compare with and Share (a 40 dp icon button), under the graph. */
@Composable
internal fun DataToolbar(h: HrDataUi, v: HrView?, today: LocalDate, first: LocalDate?) {
    val host = LocalSheetHost.current
    val n = h.lanes.on.size
    val single = v != null && v.pick.range != HrRange.LIVE && v.win.days.size == 1
    Box(Modifier.fillMaxWidth().height(1.dp).background(air.divider))
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        // the pills share what is left after Share, so at large text they end in "…" and Share stays on the row
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            ToolPill(Icons.Rounded.Layers, "Layers · $n", "Layers, $n on") { host?.open?.invoke { close -> LayersSheet(h, close) } }
            if (single) ToolPill(Icons.Rounded.Difference, "Compare with", if (h.compare.kind == CompareKind.NONE) "Compare with" else "Compare with, ${v?.data?.compare?.label ?: h.compare.kind.label}", Modifier.weight(1f, fill = false)) {
                val shownDay = v!!.win.days.first()
                host?.open?.invoke { close -> CompareSheet(h, shownDay, today, first, v.data?.active, close) }
            }
        }
        Box(
            Modifier.size(48.dp).clickable(role = Role.Button, onClickLabel = "Share") {
                val rows = v?.let { HrCsv.rows(it.min) } ?: 0
                host?.open?.invoke { close -> ShareSheet(rows, h, close) }
            }.semantics { contentDescription = "Share" },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(40.dp).clip(CircleShape).border(1.dp, air.outline, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Share, null, Modifier.size(20.dp), tint = air.text)
            }
        }
    }
}

@Composable
private fun ToolPill(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, talk: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = talk }, contentAlignment = Alignment.Center) {
        Row(
            Modifier.heightIn(min = 40.dp).clip(Radius.full).border(1.dp, air.outline, Radius.full).padding(start = 10.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T(text, AirType.label, maxLines = 1)
        }
    }
}

/** The chip on the graph: the style's name; a tap moves to the next style (and stores it). */
@Composable
internal fun StyleChip(st: HeartStyle, onStyle: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Next style: ${st.next().label}", onClick = onStyle)
            .semantics { contentDescription = "Graph style ${st.label}" },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.heightIn(min = 36.dp).clip(Radius.full).border(1.dp, air.outline, Radius.full).padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T(st.label, AirType.label, maxLines = 1)
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(18.dp), tint = air.text2)
        }
    }
}

/**
 * 0 = a line, 1 = a dashed line, 2 = a band; 4.2c: 3 = band live (4 dp), 4 = Health Connect (2 dp), 5 = no data (dotted),
 * 6 = a day's bar with its average tick, 7 = the resting ring.
 */
@Composable
internal fun LegendItem(text: String, kind: Int, col: Color) {
    Row(Modifier.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
        val bg = air.bg
        Box(Modifier.size(16.dp, 10.dp).drawBehind {
            val ym = size.height / 2f
            when (kind) {
                0 -> drawLine(col, Offset(0f, ym), Offset(size.width, ym), 2.5.dp.toPx(), cap = StrokeCap.Round)
                1 -> drawLine(col, Offset(0f, ym), Offset(size.width, ym), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
                3 -> drawLine(col, Offset(0f, ym), Offset(size.width, ym), 4.dp.toPx())
                4 -> drawLine(col, Offset(0f, ym), Offset(size.width, ym), 2.dp.toPx())
                5 -> drawLine(col, Offset(0f, ym), Offset(size.width, ym), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
                6 -> {
                    val bw = 8.dp.toPx(); val x0 = size.width / 2f - bw / 2f
                    drawRoundRect(col, Offset(x0, 0f), Size(bw, size.height), CornerRadius(bw / 2f))
                    drawLine(bg, Offset(x0, ym), Offset(x0 + bw, ym), 2.dp.toPx())
                }
                7 -> drawCircle(col, 4.dp.toPx(), Offset(size.width / 2f, ym), style = Stroke(1.5.dp.toPx()))
                else -> drawRoundRect(col, cornerRadius = CornerRadius(2.dp.toPx()))
            }
        })
        Spacer(Modifier.width(6.dp))
        T(text, AirType.secondary, color = air.text2, maxLines = 1)
    }
}

/**
 * 4.2c, Clear: the compare day's key under the plot (Clear has no legend row): the dashed swatch, its name and today's
 * zone 2 and up, high and low against it ("Sat · Zone 2 and up +45 min · High +66 · Low same"). Same numbers as the pro chips.
 */
@Composable
internal fun ClearCompareKey(v: HrView) {
    val cm = v.data?.compare ?: return
    val st = v.stats
    val z2 = st.zones?.let { z -> if (cm.z2 == null) null else ((2..5).sumOf { z.getOrElse(it) { 0 } } * st.stepMs / 60_000L).toInt() }
    fun d(now: Int?, then: Int?, unit: String): String? = if (now == null || then == null) null else (now - then).let {
        when { it == 0 -> "same"; it > 0 -> "+$it$unit"; else -> "−${-it}$unit" }
    }
    fun said(now: Int?, then: Int?, what: String, unit: String): String? = if (now == null || then == null) null else (now - then).let {
        when { it == 0 -> "$what the same"; it > 0 -> "$what $it$unit more"; else -> "$what ${-it}$unit fewer" }
    }
    val parts = listOfNotNull(d(z2, cm.z2, " min")?.let { "Zone 2 and up $it" }, d(st.high, cm.high, "")?.let { "High $it" }, d(st.low, cm.low, "")?.let { "Low $it" })
    val talk = "Compared with " + (cm.date?.let { Fmt.date(it) } ?: cm.label) + ": " +
        listOfNotNull(said(z2, cm.z2, "minutes in zone 2 and up", ""), said(st.high, cm.high, "high", " bpm"), said(st.low, cm.low, "low", " bpm")).joinToString(", ")
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(end = 8.dp).semantics(mergeDescendants = true) { contentDescription = talk }, verticalAlignment = Alignment.CenterVertically) {
        val col = air.seriesPrev
        Box(Modifier.size(16.dp, 10.dp).drawBehind {
            drawLine(col, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
        })
        Spacer(Modifier.width(6.dp))
        T((listOf(cm.label.replaceFirstChar { it.uppercase() }) + parts).joinToString(" · "), AirType.secondary, color = air.text2)
    }
}

/** C: today's minutes in zone 2 and up against your usual weekday by now: "↓ −26 min" in watch, ahead in good, 0 in text2. */
@Composable
internal fun TelemetryDelta(v: HrView?, e: ProEnv) {
    val p = v?.pro
    val wholeDay = v != null && v.pick.range.spanMs == 0L && v.win.days.size == 1
    val us = p?.usual
    val z2 = p?.stats?.z2
    when {
        v == null -> Unit
        !wholeDay -> T(if (v.days.size in 2..7) "Minutes in zone 2 and up each day" else "From your band", AirType.secondary, color = e.c.text2)
        us?.weekday == null || us.z2ByNow == null || z2 == null ->
            T(if (e.zones == null) HeartFacts.zonesNeed(e.age).removeSuffix(".") else "No usual ${v.win.days.first().dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)} yet: 4 of them with 6 hours of readings are needed", AirType.secondary, color = e.c.text2)
        else -> {
            val d = z2 - us.z2ByNow
            val col = if (d < 0) e.c.watch else if (d > 0) e.c.good else e.c.text2
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (d != 0) { Icon(if (d < 0) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward, null, Modifier.size(16.dp), tint = col); Spacer(Modifier.width(4.dp)) }
                T(HrPro.delta(d) + " zone 2 and up vs usual" + if (p.reachesNow) " by now" else "", AirType.label, color = col)
            }
        }
    }
}

/** C: four 6-hour sectors with the zone 2 and up delta (one day), or one cell per day with its minutes in zone 2 and up (2 to 7 days). */
@Composable
internal fun Sectors(shown: HrShown, v: HrView?, e: ProEnv) {
    val p = v?.pro ?: return
    val wholeDay = v.pick.range.spanMs == 0L && v.win.days.size == 1
    val mode = when {
        wholeDay && p.stats.sectors != null && p.usual?.sectors != null -> 1
        v.days.size in 2..7 && p.dayZ2.isNotEmpty() -> 2
        else -> 0
    }
    val still = LocalStill.current || LocalHrFx.current != null
    Crossfade(mode, animationSpec = tween(if (still) 0 else Motion.SHORT, easing = Motion.standard), label = "sectors") { m ->
        when (m) {
            1 -> {
                val nowSector = if (p.reachesNow) ((v.nowMs - v.win.fromMs) / (6 * 3_600_000L)).toInt() else -1
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (k in 0..3) {
                        val d = p.stats.sectors!![k] - p.usual!!.sectors!![k]
                        val col = if (d < 0) e.c.watch else if (d > 0) e.c.good else e.c.text2
                        Column(Modifier.weight(1f).clip(Radius.sm).background(if (k == nowSector) e.c.surface2 else Color.Transparent).padding(horizontal = 8.dp, vertical = 6.dp)) {
                            T(String.format(java.util.Locale.US, "%02d–%02d", k * 6, k * 6 + 6), AirType.secondary, color = e.c.text2, maxLines = 1)
                            ProNum(d, AirType.bodyStrong.copy(color = col), col) { HrPro.delta(it) }
                        }
                    }
                }
            }
            2 -> Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                p.dayZ2.forEach { (d, n) ->
                    Column(Modifier.weight(1f).clip(Radius.sm).background(if (d == e.today) e.c.surface2 else Color.Transparent).padding(horizontal = 6.dp, vertical = 6.dp)) {
                        T(if (d == e.today) "Today" else Fmt.weekday(d), AirType.secondary, color = e.c.text2, maxLines = 1)
                        T(Fmt.dur(n), AirType.label, maxLines = 1)
                    }
                }
            }
            else -> Unit
        }
    }
}

/** D: "Now" (or the range's average when nothing is live) as a big number that rolls, with the zone chip. */
@Composable
private fun StudioLead(s: UiState, shown: HrShown, v: HrView?, e: ProEnv) {
    val c = e.c
    val lastAt = v?.lastAt?.takeIf { v.nowMs - it < 3 * 60_000L }
    val liveNow = e.live && lastAt != null
    val value = if (liveNow) (s.bpm ?: v?.min?.let { m -> m.v[m.indexAt(lastAt!!)].takeIf { !it.isNaN() }?.roundToInt() }) else v?.stats?.avg
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (liveNow) { Box(Modifier.size(8.dp).clip(CircleShape).background(c.live)); Spacer(Modifier.width(6.dp)) }
        T(if (liveNow) "Now" else "Average", AirType.label, color = c.text2)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
            ProNum(value, AirType.numXL.copy(color = c.text), c.text, roll = true, intro = { cl(shown.openT, 100f, 300f) })
            if (value != null) { Spacer(Modifier.width(6.dp)); T("bpm", AirType.unit, Modifier.padding(bottom = 8.dp), color = c.text2) }
        }
        val z = value?.let { e.zones?.zoneOf(it) }
        if (z != null) {
            val still = LocalStill.current || LocalHrFx.current != null
            // a zone change fades through: 100 ms out, 100 ms in
            Crossfade(z, animationSpec = tween(if (still) 0 else Motion.MEDIUM), label = "zone") { zz ->
                Row(Modifier.clip(Radius.full).background(c.surface2).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(if (zz in 1..5) c.z[zz - 1] else c.outline))
                    Spacer(Modifier.width(8.dp))
                    T(if (zz == 0) "Below zones" else "Zone $zz · ${ZONE_WORDS[zz]}", AirType.label, maxLines = 1)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------- stats under the card

/** A tap on any number shows how it is worked out, in one line under the stats (a second tap hides it). */
private fun Modifier.why(shown: HrShown, text: String): Modifier =
    clickable(onClickLabel = "How this is worked out") { shown.why = if (shown.why == text) null else text }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProStats(shown: HrShown, e: ProEnv) {
    val v = shown.cur ?: return
    val p = v.pro ?: return
    val ps = p.stats
    val c = e.c
    val multi = v.win.days.size >= 2
    val single = v.win.days.size == 1
    // round 4 C-99 / P-66: a minute's average, so never called the day's high (a single beat can read higher)
    val highL = "Highest minute"
    val hiWhen = if (ps.high != null) (if (multi) Fmt.weekday(Instant.ofEpochMilli(ps.highAt).atZone(e.c12.zone).toLocalDate()) + " " else "") + e.c12.hm(ps.highAt) else ""
    val loWhen = if (ps.low != null) (if (multi) Fmt.weekday(Instant.ofEpochMilli(ps.lowAt).atZone(e.c12.zone).toLocalDate()) + " " else "") + e.c12.hm(ps.lowAt) else ""
    // round 4 P-69: no "Current streak 0 min": the longest one shows until a streak is running
    val streakRow = if (ps.streak != null && ps.streak > 0) Triple("Current run in zone 2 and up", ps.streak, ProWhy.STREAK) else Triple("Longest run in zone 2 and up", ps.longest, ProWhy.LONGEST) // round 5 P-69(4), P-34
    // 4.2c: against the compare day ("−39 vs Mon", "same as Mon")
    val cm = v.data?.compare
    fun vs(now: Int?, then: Int?): String? = cm?.let { Compares.delta(now, then, it.label) }
    val dZ = vs(ps.z2, cm?.z2); val dH = vs(ps.high, cm?.high); val dL = vs(ps.low, cm?.low)
    fun andVs(sub: String?, d: String?): String? = listOfNotNull(sub?.takeIf { it.isNotEmpty() }, d).joinToString(" · ").ifEmpty { null }
    Column(Modifier.fillMaxWidth()) {
        when (e.style) {
            HeartStyle.BROADCAST -> {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ps.z2 != null) StatChip(shown, "Zone 2 and up", ps.z2, "min", ProWhy.z2(e.zones), dZ)
                    if (ps.z2 != null) StatChip(shown, streakRow.first, streakRow.second, "min", streakRow.third)
                    StatChip(shown, highL, ps.high, "bpm", ProWhy.HIGH, dH)
                    StatChip(shown, if (multi) "Lowest" else "Low", ps.low, "bpm", ProWhy.LOW, dL)
                }
                if (single) {
                    Spacer(Modifier.height(20.dp))
                    T(if (v.win.days.first() == e.today) "Events today" else "Events · " + Fmt.date(v.win.days.first(), e.today), AirType.titleM)
                    Spacer(Modifier.height(8.dp))
                    EventRows(shown, v, e)
                }
            }
            HeartStyle.FLIGHT -> RowsCard {
                StatRow(shown, highL, ps.high, "bpm", andVs(hiWhen, dH), ProWhy.HIGH)
                StatRow(shown, if (multi) "Lowest" else "Low", ps.low, "bpm", andVs(loWhen, dL), ProWhy.LOW, divider = true)
                if (ps.z2 != null) StatRow(shown, "Minutes in zone 2 and up", ps.z2, "min", dZ, ProWhy.z2(e.zones), divider = true)
                if (ps.z2 != null) StatRow(shown, streakRow.first, streakRow.second, "min", if (ps.streak != null) "zone 2 and up" else null, streakRow.third, divider = true)
                v.rest?.let { (r, d) ->
                    StatRow(shown, "Resting", r, "bpm", if (d != v.win.days.lastOrNull()) Fmt.date(d, e.today) else null, ProWhy.rest(p.rest), divider = true, pill = p.rest)
                }
            }
            HeartStyle.TELEMETRY -> RowsCard {
                if (ps.z2 != null) StatRow(shown, "Minutes in zone 2 and up", ps.z2, "min",
                    andVs(if (single && p.usual?.z2ByNow != null && p.usual.weekday != null) (if (p.reachesNow) "usual by now " else "usual ") + p.usual.z2ByNow else null, dZ), ProWhy.usual(p.usual).takeIf { p.usual?.weekday != null } ?: ProWhy.z2(e.zones))
                if (ps.longest != null) StatRow(shown, "Longest run in zone 2 and up", ps.longest, "min", null, ProWhy.LONGEST, divider = true)
                StatRow(shown, highL, ps.high, "bpm", andVs(hiWhen, dH), ProWhy.HIGH, divider = true)
                val b = p.best
                if (b != null) StatRow(shown, "Lowest minute (30 days)", b.bpm, "bpm",
                    "lowest · " + (if (Instant.ofEpochMilli(b.atMs).atZone(e.c12.zone).toLocalDate() == e.today) "" else Fmt.date(Instant.ofEpochMilli(b.atMs).atZone(e.c12.zone).toLocalDate(), e.today) + " ") + e.c12.hm(b.atMs),
                    ProWhy.best(b), divider = true, accent = true)
            }
            HeartStyle.STUDIO -> BoxWithConstraints(Modifier.fillMaxWidth()) {
                val large = LocalDensity.current.fontScale > 1.3f
                val cell = if (large) maxWidth else (maxWidth - 12.dp) / 2 - 1.dp
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (ps.z2 != null) Tile(shown, cell, "Minutes in zone 2 and up", dZ, ps.z2, "min", ProWhy.z2(e.zones), 0)
                    if (ps.z2 != null) Tile(shown, cell, streakRow.first, if (ps.streak != null) "zone 2 and up" else null, streakRow.second, "min", streakRow.third, 1)
                    Tile(shown, cell, highL, andVs(hiWhen, dH), ps.high, "bpm", ProWhy.HIGH, 2)
                    Tile(shown, cell, "Lowest", andVs(loWhen, dL), ps.low, "bpm", ProWhy.LOW, 3)
                }
            }
            HeartStyle.CLEAR -> Unit
        }
        Spacer(Modifier.height(8.dp))
        val foot = when (e.style) {
            HeartStyle.TELEMETRY -> p.usual?.let { u -> if (u.weekday != null) "Usual = median of your last 4 ${u.plural}" else "Your usual = the last ${u.days} days (fewer than 4 ${v.win.days.last().dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}s with readings)" }
                ?: "Your usual needs 4 of the same weekday or 3 of the last 7 days with readings"
            else -> if (p.reachesNow && e.live) "From your band · updated every minute" else "From your band"
        }
        Note(foot)
        val w = shown.why
        if (w != null) { Spacer(Modifier.height(4.dp)); T(w, AirType.secondary, color = c.text) }
    }
}

@Composable
private fun RowsCard(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface)) { content() }
}

@Composable
private fun StatChip(shown: HrShown, label: String, value: Int?, unit: String, why: String, delta: String? = null) {
    Row(
        Modifier.heightIn(min = 48.dp).why(shown, why), verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.heightIn(min = 36.dp).clip(Radius.full).background(air.surface).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            T("$label ", AirType.secondary, color = air.text2, maxLines = 1)
            ProNum(value, AirType.label.copy(color = air.text), air.text) { "$it" }
            if (value != null) T(" $unit", AirType.label, maxLines = 1)
            if (delta != null) T(" · $delta", AirType.secondary, color = if (delta.startsWith("−")) air.watch else air.text2, maxLines = 1)
        }
    }
}

@Composable
private fun StatRow(shown: HrShown, label: String, value: Int?, unit: String, sub: String?, why: String, divider: Boolean = false, accent: Boolean = false, pill: ProRest? = null) {
    if (divider) Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(air.divider))
    val below = sub != null && sub.length > 14
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).why(shown, why).padding(horizontal = 16.dp, vertical = if (below) 6.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            T(label, AirType.body, color = if (accent) air.accent else air.text)
            if (below) T(sub!!, AirType.secondary, color = air.text2)
        }
        if (pill != null) {
            val (bg, fg) = when (pill.mark) { RestMark.USUAL -> air.goodC to air.good; RestMark.ABOVE -> air.watchC to air.watch; RestMark.BELOW -> air.surface2 to air.text2 }
            Row(Modifier.clip(Radius.full).background(bg).padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                if (pill.mark == RestMark.USUAL) { Icon(Icons.Rounded.CheckCircle, null, Modifier.size(16.dp), tint = fg); Spacer(Modifier.width(4.dp)) }
                T(pill.mark.words, AirType.label, color = fg, maxLines = 1)
            }
            Spacer(Modifier.width(10.dp))
        }
        if (sub != null && !below) T("$sub · ", AirType.secondary, color = air.text2, maxLines = 1)
        ProNum(value, AirType.bodyStrong.copy(color = air.text), air.text) { "$it" }
        if (value != null) T(" $unit", AirType.bodyStrong, maxLines = 1)
    }
}

@Composable
private fun Tile(shown: HrShown, w: androidx.compose.ui.unit.Dp, label: String, sub: String?, value: Int?, unit: String, why: String, i: Int) {
    Column(Modifier.width(w).clip(Radius.card).background(air.surface).why(shown, why).padding(16.dp)) {
        Row(Modifier.fillMaxWidth()) {
            T(label, AirType.secondary, Modifier.weight(1f), color = air.text2, maxLines = 1)
            if (sub != null) T(sub, AirType.secondary, color = air.text2, maxLines = 1)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            ProNum(value, AirType.numL.copy(color = air.text), air.text, roll = true, intro = { cl(shown.openT, 200f + 40f * i, 300f) })
            if (value != null) { Spacer(Modifier.width(4.dp)); T(unit, AirType.unit, Modifier.padding(bottom = 4.dp), color = air.text2) }
        }
    }
}

/** A's events (newest on top); a new one wipes in left to right (250 ms decelerate) while the rows below move down. */
@Composable
private fun EventRows(shown: HrShown, v: HrView, e: ProEnv) {
    val still = LocalStill.current || LocalHrFx.current != null
    val list = v.pro?.stats?.events.orEmpty().filter { it.kind != ProKind.LOW }.asReversed().take(8)
    if (list.isEmpty()) {
        Note("Zone entries, the day high, personal bests and recordings show here as they happen.")
        return
    }
    RowsCard {
        list.forEachIndexed { i, ev ->
            val prog: () -> Float = { shown.el(ev.key, still)?.let { DEC.transform(cl(it, 0f, 250f)) } ?: 1f }
            Column(
                Modifier.fillMaxWidth()
                    .layout { m, cons -> val pl = m.measure(cons); val h = (pl.height * prog()).roundToInt(); layout(pl.width, h) { pl.place(0, 0) } }
                    .drawWithContent { clipRect(0f, 0f, size.width * prog(), size.height) { this@drawWithContent.drawContent() } },
            ) {
                if (i > 0) Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(air.divider))
                val acc = ev.kind == ProKind.BEST
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).why(shown, ProWhy.event(ev, e.zones)).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        when (ev.kind) {
                            ProKind.HIGH -> Icons.AutoMirrored.Rounded.TrendingUp
                            ProKind.ENTRY -> Icons.Rounded.FavoriteBorder
                            ProKind.SESSION -> Icons.Rounded.FiberManualRecord
                            else -> Icons.Rounded.ArrowDownward
                        }, null, Modifier.size(24.dp), tint = if (acc) air.accent else air.text2,
                    )
                    Spacer(Modifier.width(12.dp))
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        T(ev.label, AirType.body, color = if (acc) air.accent else air.text, maxLines = 1)
                        if (ev.bpm != null && ev.kind != ProKind.ENTRY) T(" · ${ev.bpm} bpm", AirType.bodyStrong, maxLines = 1)
                    }
                    T(e.c12.hm(ev.atMs), AirType.secondary, color = air.text2, maxLines = 1)
                }
            }
        }
    }
}

