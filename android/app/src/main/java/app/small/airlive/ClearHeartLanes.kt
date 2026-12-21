package app.small.airlive

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 4.2c: what the heart graph draws besides the line (design/day-chart-data/HANDOFF.md): the source strip under the plot,
 * the synced lanes (activity, steps, sleep, HRV, calories, places, night values) on the plot's own time axis, the hour
 * strip of zones, rise and recovery tags, notes on the time axis, the compare line, the rich scrub readout's lane lines,
 * and the two several-day modes (Day ranges, Heat map). One draw pass with the plot; values are read in the draw phase,
 * nothing allocates per point. Shared by the four pro styles and Clear.
 */

/** Heights (dp) of the parts under the plot. */
internal object LaneGeo {
    const val STRIP = 16f
    const val LANE = 30f
    const val HOURS = 34f
    const val HEAT = 420f
    const val HEAT_LEGEND = 64f
    const val RANGE_ROWS = 56f
    const val LABEL_GAP = 8f

    /** The left gutter (dp) of the plot when lanes or the heat map's dates need it: the widest label + 8, at least 44. */
    fun gutter(tm: TextMeasurer, labels: List<String>, dp: Float): Float =
        max(44f, labels.maxOfOrNull { tm.measure(it, AirType.secondary).size.width / dp + LABEL_GAP + 4f } ?: 0f)
}

/** The x mapping and the colours one frame of the parts under the plot needs. */
internal class LaneCtx(
    val c: AirColors, val tm: TextMeasurer, val dp: Float, val zone: ZoneId, val c12: Clock12, val today: LocalDate,
    val plotL: Float, val plotR: Float, val d0: Double, val d1: Double,
    /** Labels left of the plot (pro styles) or right of it (Clear, whose y labels sit on the right). */
    val labelsLeft: Boolean, val style: HeartStyle,
) {
    val W: Float get() = plotR - plotL
    fun x(t: Double): Float = (plotL + (t - d0) / (d1 - d0) * W).toFloat()
    fun t(px: Float): Double = d0 + (px - plotL) / W * (d1 - d0)
    val msPerPx: Double get() = (d1 - d0) / W
}

private val AX: TextStyle get() = AirType.secondary
private val LB: TextStyle get() = AirType.label
private val BS: TextStyle get() = AirType.bodyStrong

internal class LanePainter {
    private val path = Path()
    private var bins = FloatArray(256)
    private var bins2 = FloatArray(256)
    private var hrvKey: Any? = null
    private var hrvUsual: Pair<Double, Double>? = null
    /** Round 7 C-172: the day the lanes were last drawn for as "today" ([LaneCtx.today]), for the readout's "last night". */
    private var today: LocalDate? = null

    private fun grow(n: Int) { if (bins.size < n) { bins = FloatArray(n * 2); bins2 = FloatArray(n * 2) } }

    // ------------------------------------------------------------------------------------------ the source strip

    /** Band live = 4 dp series, Health Connect = 2 dp seriesPrev, no data (a gap) = a dotted outline. */
    fun strip(ds: DrawScope, v: HrView, k: LaneCtx, yc: Float, a: Float) = with(ds) {
        if (a <= 0f) return@with
        val c = k.c
        val s = v.min
        if (s.size == 0) return@with
        val i0 = max(0, s.indexAt(k.d0.toLong()))
        val i1 = min(s.size - 1, s.indexAt(k.d1.toLong()) + 1)
        var runSrc = -1; var runA = 0f; var runB = 0f
        fun flush() {
            if (runSrc <= 0 || runB <= runA) return
            val xa = max(runA, k.plotL); val xb = min(runB, k.plotR)
            if (xb <= xa) return
            if (runSrc == HrSrc.LIVE.ordinal) drawLine(c.series.copy(alpha = a), Offset(xa, yc), Offset(max(xb, xa + 1f), yc), 4f * k.dp)
            else drawLine(c.seriesPrev.copy(alpha = a), Offset(xa, yc), Offset(max(xb, xa + 1f), yc), 2f * k.dp)
        }
        for (i in i0..i1) {
            if (s.v[i].isNaN()) { flush(); runSrc = -1; continue }
            val src = s.src[i].toInt()
            val xa = k.x(s.tAt(i).toDouble()); val xb = k.x((s.tAt(i) + s.stepMs).toDouble())
            if (src != runSrc || xa > runB + 0.5f) { flush(); runSrc = src; runA = xa }
            runB = xb
        }
        flush()
        // gaps with a reason: dotted
        val dot = PathEffect.dashPathEffect(floatArrayOf(2f * k.dp, 3f * k.dp))
        v.gaps.forEach { g ->
            val xa = max(k.x(g.fromMs.toDouble()), k.plotL); val xb = min(k.x(g.toMs.toDouble()), k.plotR)
            if (xb - xa >= 2f) drawLine(c.outline.copy(alpha = a), Offset(xa, yc), Offset(xb, yc), 1f * k.dp, pathEffect = dot)
        }
    }

    /** The gap under [px] on the strip (a tap opens its reason), within 6 dp. */
    fun gapAt(v: HrView, k: LaneCtx, px: Float): HrGap? = v.gaps.firstOrNull { g -> px >= k.x(g.fromMs.toDouble()) - 6f * k.dp && px <= k.x(g.toMs.toDouble()) + 6f * k.dp }

    // ------------------------------------------------------------------------------------------ lanes

    /**
     * The lanes in [rows] from [top]; [hk] = each row's height factor (0..1, a lane switching on or off). [single] = one
     * day (Places draws; several days say "Places show in Day view"). Returns the bottom.
     */
    fun lanes(
        ds: DrawScope, v: HrView, data: DataExtra, rows: List<Lane>, hk: (Lane) -> Float, k: LaneCtx, top: Float, single: Boolean, a: Float,
        /** The open's pen (0..1): lanes draw in with the line. [wipe] = a lane switching on also wipes left to right (A). */
        reveal: Float = 1f, wipe: Boolean = false,
    ): Float = with(ds) {
        today = k.today
        val dp = k.dp
        var y = top
        for (l in rows) {
            val f = hk(l).coerceIn(0f, 1f)
            val h = LaneGeo.LANE * dp * f
            if (h < 0.5f) continue
            val la = a * f
            label(this, l.label, k, y, h, la)
            val inT = y + 6f * dp * f
            val inB = y + h - 6f * dp * f
            val r = min(reveal, if (wipe) f else 1f)
            clipRect(k.plotL - 1f, y, if (r < 1f) k.plotL + k.W * r + 1f else k.plotR + 1f, y + h) {
                val words = emptyWords(l, v, data, k, single)
                if (words != null) {
                    val w = k.tm.measure(words, AX)
                    drawText(w, k.c.text2, Offset(k.plotL, y + h / 2f - w.size.height / 2f), alpha = la)
                    if (words.endsWith("Turn on")) {
                        val pre = k.tm.measure(words.removeSuffix("Turn on"), AX)
                        drawText(k.tm.measure("Turn on", AX), k.c.accent, Offset(k.plotL + pre.size.width, y + h / 2f - w.size.height / 2f), alpha = la)
                    }
                } else when (l) {
                    Lane.ACTIVITY -> activity(this, data, k, inT, inB, la)
                    Lane.STEPS -> steps(this, data, k, inT, inB, la)
                    Lane.SLEEP -> sleep(this, data, k, inT, inB, la)
                    Lane.HRV -> hrv(this, data, k, inT, inB, la)
                    Lane.CALORIES -> calories(this, data, k, inT, inB, la)
                    Lane.PLACES -> places(this, data, k, inT, inB, la)
                    Lane.NIGHT -> night(this, data, k, inT, inB, la)
                }
            }
            y += h
        }
        y
    }

    /** 5.2 row 16a: true when lane [l] has something to draw in view (the redesigned graph never draws an empty lane). */
    fun hasData(l: Lane, v: HrView, data: DataExtra, k: LaneCtx, single: Boolean): Boolean = data.lanes.isNotEmpty() && emptyWords(l, v, data, k, single) == null

    /** 5.2 row 16a: one lane's marks only, between [t] and [b] across the plot (its label is drawn above it by the caller). */
    fun body(ds: DrawScope, l: Lane, data: DataExtra, k: LaneCtx, t: Float, b: Float, a: Float) = with(ds) {
        clipRect(k.plotL - 1f, t - 1f, k.plotR + 1f, b + 1f) {
            when (l) {
                Lane.ACTIVITY -> activity(this, data, k, t, b, a)
                Lane.STEPS -> steps(this, data, k, t, b, a)
                Lane.SLEEP -> sleep(this, data, k, t, b, a)
                Lane.HRV -> hrv(this, data, k, t, b, a)
                Lane.CALORIES -> calories(this, data, k, t, b, a)
                Lane.PLACES -> places(this, data, k, t, b, a)
                Lane.NIGHT -> night(this, data, k, t, b, a)
            }
        }
    }

    /** A row label in the gutter (left of the plot, or right of it in Clear), cut with an ellipsis when the gutter is narrow. */
    fun label(ds: DrawScope, text: String, k: LaneCtx, y: Float, h: Float, a: Float, strong: Boolean = false) = with(ds) {
        val dp = k.dp
        val room = if (k.labelsLeft) k.plotL - LaneGeo.LABEL_GAP * dp - 2f * dp else size.width - k.plotR - LaneGeo.LABEL_GAP * dp
        if (room < 8f * dp) return@with
        val lab = k.tm.measure(text, if (strong) LB else AX, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room.toInt()))
        val ly = y + h / 2f - lab.size.height / 2f
        val col = if (strong) k.c.text else k.c.text2
        if (k.labelsLeft) drawText(lab, col, Offset(k.plotL - LaneGeo.LABEL_GAP * dp - lab.size.width, ly), alpha = a)
        else drawText(lab, col, Offset(k.plotR + LaneGeo.LABEL_GAP * dp, ly), alpha = a)
    }

    /** The lane's empty words for what is in view, or null when it has something to draw. */
    fun emptyWords(l: Lane, v: HrView, data: DataExtra, k: LaneCtx, single: Boolean): String? {
        val ls = data.lanes
        if (ls.isEmpty()) return when (l) { Lane.PLACES -> if (single) "Places is off · Turn on" else "Places show in Day view"; else -> Lanes.empty(l, DayLanes(k.today, 0, 0), false, !single) }
        if (!single) {
            if (l == Lane.PLACES) return "Places show in Day view"
            return if (ls.all { Lanes.empty(l, it, it.date == k.today, true) != null }) Lanes.empty(l, ls.last(), ls.last().date == k.today, true) else null
        }
        val d = ls.last()
        Lanes.empty(l, d, d.date == k.today, false)?.let { return it }
        // zoomed into part of the day: say why the part in view is empty
        val zoomed = (k.d1 - k.d0) < 20 * 3_600_000.0
        if (!zoomed) return null
        val a = k.d0.toLong(); val b = k.d1.toLong()
        return when (l) {
            Lane.SLEEP -> if (d.stages.none { it.toMs > a && it.fromMs < b } && d.sleeps.none { it.second > a && it.first < b }) "Awake all of this time" else null
            Lane.NIGHT -> if (d.night == null || d.night.toMs <= a || d.night.fromMs >= b) "Measured during sleep only" else null
            Lane.HRV -> {
                val live = d.hrvLive?.let { arr -> (0 until arr.size).any { i -> !arr[i].isNaN() && d.startMs + i * 300_000L in a until b } } == true
                val night = d.night?.let { it.toMs > a && it.fromMs < b } == true && d.hrvNight != null
                if (!live && !night) "No HRV reading" else null
            }
            else -> null
        }
    }

    private fun activity(ds: DrawScope, data: DataExtra, k: LaneCtx, t: Float, b: Float, a: Float) = with(ds) {
        val dp = k.dp
        val h = min(16f * dp, b - t)
        val y = (t + b) / 2f - h / 2f
        data.lanes.forEach { d -> d.acts.forEach { s ->
            val xa = k.x(s.fromMs.toDouble()); val xb = k.x(s.toMs.toDouble())
            if (xb < k.plotL || xa > k.plotR) return@forEach
            val w = max(xb - xa, 2f * dp)
            val r = CornerRadius(min(h / 2f, w / 2f))
            when {
                s.src != ActSrc.PHONE -> drawRoundRect(k.c.series.copy(alpha = a), Offset(xa, y), Size(w, h), r)
                s.vehicle -> drawRoundRect(k.c.outline.copy(alpha = a), Offset(xa + 0.75f * dp, y + 0.75f * dp), Size(max(w - 1.5f * dp, 1f), h - 1.5f * dp), r, style = Stroke(1.5f * dp))
                else -> drawRoundRect(k.c.series.copy(alpha = a), Offset(xa + 0.75f * dp, y + 0.75f * dp), Size(max(w - 1.5f * dp, 1f), h - 1.5f * dp), r, style = Stroke(1.5f * dp))
            }
            // the name once the segment is wide enough ("Walk 45 min")
            val name = "${s.name} ${Fmt.dur(s.minutes)}"
            val l = k.tm.measure(name, AX)
            if (w >= l.size.width + 16f * dp && h >= l.size.height - 2f * dp) {
                val col = if (s.src != ActSrc.PHONE) k.c.onAccent else k.c.text
                drawText(l, col, Offset(max(xa, k.plotL) + 8f * dp, y + h / 2f - l.size.height / 2f), alpha = a)
            }
        } }
    }

    /** Minutes per steps bar so a bar is at least 3 dp wide. */
    fun stepsBin(k: LaneCtx): Int = intArrayOf(5, 10, 15, 30, 60, 120, 240, 480, 1440).firstOrNull { it * 60_000.0 / k.msPerPx >= 3f * k.dp } ?: 1440

    private fun steps(ds: DrawScope, data: DataExtra, k: LaneCtx, t: Float, b: Float, a: Float) = with(ds) {
        val dp = k.dp
        val bin = stepsBin(k)
        val binMs = bin * 60_000L
        val from = Math.floorDiv(k.d0.toLong(), binMs) * binMs
        val n = ((k.d1 - from) / binMs).toInt() + 2
        grow(n)
        java.util.Arrays.fill(bins, 0, n, 0f); java.util.Arrays.fill(bins2, 0, n, 0f)
        // align bins to local midnight
        val off = k.zone.rules.getOffset(Instant.ofEpochMilli(k.d0.toLong())).totalSeconds * 1000L
        val base = Math.floorDiv(k.d0.toLong() + off, binMs) * binMs - off
        for (d in data.lanes) {
            val m0 = max(0, ((base - d.startMs) / 60_000L).toInt())
            val m1 = min(d.minutes, ((k.d1.toLong() - d.startMs) / 60_000L).toInt() + 1)
            for (m in m0 until m1) {
                val tm = d.startMs + m * 60_000L
                val i = ((tm - base) / binMs).toInt()
                if (i !in 0 until n) continue
                val band = d.steps?.getOrNull(m) ?: 0
                if (band > 0) bins[i] += band.toFloat()
                else if (d.stepsTo != null && tm >= d.stepsTo) { val p = d.phoneSteps?.getOrNull(m) ?: 0; if (p > 0) bins2[i] += p.toFloat() }
            }
        }
        var mx = 1f
        for (i in 0 until n) mx = max(mx, bins[i] + bins2[i])
        drawLine(k.c.grid.copy(alpha = a), Offset(k.plotL, b), Offset(k.plotR, b), 1f * dp)
        val bw = (binMs / k.msPerPx).toFloat()
        for (i in 0 until n) {
            val tot = bins[i] + bins2[i]
            if (tot <= 0f) continue
            val xa = k.x((base + i * binMs).toDouble())
            if (xa + bw < k.plotL || xa > k.plotR) continue
            val w = max(1f, bw - (if (bw > 4f * dp) 1f * dp else 0f))
            val hb = (b - t) * bins[i] / mx
            val hp = (b - t) * bins2[i] / mx
            if (hb > 0f) drawRect(k.c.series.copy(alpha = a), Offset(xa, b - hb), Size(w, max(hb, 1f)))
            if (hp > 0f) drawRect(k.c.text2.copy(alpha = 0.55f * a), Offset(xa, b - hb - hp), Size(w, max(hp, 1f)))
        }
    }

    private fun stageColor(c: AirColors, s: Int): Color = when (s) { 0 -> c.awake; 1 -> c.rem; 2 -> c.core; else -> c.deep }

    private fun sleep(ds: DrawScope, data: DataExtra, k: LaneCtx, t: Float, b: Float, a: Float) = with(ds) {
        val rowH = (b - t) / 4f
        data.lanes.forEach { d ->
            d.stages.forEach { s ->
                val xa = k.x(s.fromMs.toDouble()); val xb = k.x(s.toMs.toDouble())
                if (xb < k.plotL || xa > k.plotR) return@forEach
                drawRect(stageColor(k.c, s.stage).copy(alpha = a), Offset(xa, t + s.stage * rowH), Size(max(xb - xa, 1f), rowH))
            }
            // a night shared without stages: one bar across its span
            d.sleeps.filter { sp -> d.stages.none { it.fromMs < sp.second && it.toMs > sp.first } }.forEach { sp ->
                val xa = k.x(sp.first.toDouble()); val xb = k.x(sp.second.toDouble())
                if (xb < k.plotL || xa > k.plotR) return@forEach
                drawRoundRect(k.c.text2.copy(alpha = 0.45f * a), Offset(xa, t + rowH), Size(max(xb - xa, 1f), rowH * 2f), CornerRadius(2f * k.dp))
            }
        }
    }

    /**
     * The usual nightly HRV, worked out once per data. Round 7 C-172: HEART's usual (YourUsual, as the trend card:
     * [trendUsual]), never the middle half of the whole 30-day trend with tagged days in.
     */
    private fun hrvBand(data: DataExtra): Pair<Double, Double>? {
        if (hrvKey !== data) {
            hrvKey = data
            hrvUsual = trendUsual(data.hrvTrend, DayTags.now.keys)?.let { it.lo to it.hi }
        }
        return hrvUsual
    }

    /** The span the night's values belong to on [d]: its night values' span, else the sleep that ended that morning. */
    private fun nightSpan(d: DayLanes): Pair<Long, Long>? = d.night?.let { it.fromMs to it.toMs }
        ?: d.sleeps.filter { it.second in d.startMs..(d.startMs + 14 * 3_600_000L) }.maxByOrNull { it.second }

    private fun hrv(ds: DrawScope, data: DataExtra, k: LaneCtx, t: Float, b: Float, a: Float) = with(ds) {
        val dp = k.dp
        val usual = hrvBand(data)
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        usual?.let { lo = min(lo, it.first); hi = max(hi, it.second) }
        data.lanes.forEach { d -> d.hrvNight?.let { lo = min(lo, it); hi = max(hi, it) }; d.hrvLive?.forEach { v -> if (!v.isNaN()) { lo = min(lo, v.toDouble()); hi = max(hi, v.toDouble()) } } }
        if (lo > hi) return@with
        lo -= 3.0; hi += 3.0
        fun y(v: Double) = (b - (v - lo) / (hi - lo) * (b - t)).toFloat()
        data.lanes.forEach { d ->
            val span = nightSpan(d)
            if (span != null && usual != null) {
                val xa = max(k.x(span.first.toDouble()), k.plotL); val xb = min(k.x(span.second.toDouble()), k.plotR)
                if (xb > xa) drawRect(k.c.usualBand.copy(alpha = a), Offset(xa, y(usual.second)), Size(xb - xa, max(1f, y(usual.first) - y(usual.second))))
            }
            val hn = d.hrvNight
            if (hn != null && span != null) {
                val xm = k.x((span.first + span.second) / 2.0)
                if (xm in k.plotL..k.plotR) {
                    if (span.second - span.first > 0) drawLine(k.c.grid.copy(alpha = a), Offset(max(k.x(span.first.toDouble()), k.plotL), y(hn)), Offset(min(k.x(span.second.toDouble()), k.plotR), y(hn)), 1f * dp)
                    drawCircle(k.c.series.copy(alpha = a), 4f * dp, Offset(xm, y(hn)))
                }
            }
            val live = d.hrvLive ?: return@forEach
            val bw = 300_000.0 / k.msPerPx
            path.reset()
            var on = false
            for (i in live.indices) {
                val v = live[i]
                if (v.isNaN()) { on = false; continue }
                val xx = k.x(d.startMs + i * 300_000.0 + 150_000.0)
                if (xx < k.plotL - 10f || xx > k.plotR + 10f) { on = false; continue }
                if (on) path.lineTo(xx, y(v.toDouble())) else path.moveTo(xx, y(v.toDouble()))
                on = true
            }
            drawPath(path, k.c.series.copy(alpha = 0.85f * a), style = Stroke(1f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))
            if (bw >= 8f * dp) for (i in live.indices) {
                val v = live[i]
                if (v.isNaN()) continue
                val xx = k.x(d.startMs + i * 300_000.0 + 150_000.0)
                if (xx in k.plotL..k.plotR) drawCircle(k.c.series.copy(alpha = a), 2.5f * dp, Offset(xx, y(v.toDouble())), style = Stroke(1f * dp))
            }
        }
    }

    private fun calories(ds: DrawScope, data: DataExtra, k: LaneCtx, t: Float, b: Float, a: Float) = with(ds) {
        val dp = k.dp
        val g = intArrayOf(1, 2, 3, 4, 6, 12, 24).firstOrNull { it * 3_600_000.0 / k.msPerPx >= 3f * dp } ?: 24
        var mx = 1f
        data.lanes.forEach { d -> d.kcalHour?.let { kh -> var h = 0; while (h < kh.size) { var s = 0f; for (j in h until min(h + g, kh.size)) if (!kh[j].isNaN()) s += kh[j]; mx = max(mx, s); h += g } } }
        drawLine(k.c.grid.copy(alpha = a), Offset(k.plotL, b), Offset(k.plotR, b), 1f * dp)
        data.lanes.forEach { d ->
            val kh = d.kcalHour ?: return@forEach
            var h = 0
            while (h < kh.size) {
                var s = 0f; var any = false
                for (j in h until min(h + g, kh.size)) if (!kh[j].isNaN()) { s += kh[j]; any = true }
                if (any && s > 0f) {
                    val xa = k.x(d.startMs + h * 3_600_000.0); val xb = k.x(d.startMs + min(h + g, kh.size) * 3_600_000.0)
                    if (xb >= k.plotL && xa <= k.plotR) {
                        val w = max(1f, xb - xa - (if (xb - xa > 6f * dp) 2f * dp else 0f))
                        val hh = max(1f, (b - t) * s / mx)
                        drawRoundRect(k.c.series.copy(alpha = 0.85f * a), Offset(xa, b - hh), Size(w, hh), CornerRadius(min(2f * dp, w / 2f)))
                    }
                }
                h += g
            }
        }
    }

    private fun places(ds: DrawScope, data: DataExtra, k: LaneCtx, t: Float, b: Float, a: Float) = with(ds) {
        val dp = k.dp
        data.lanes.forEach { d -> d.places?.forEach { p ->
            val xa = k.x(p.fromMs.toDouble()); val xb = k.x(p.toMs.toDouble())
            if (xb < k.plotL || xa > k.plotR || xb - xa < 1f) return@forEach
            val w = xb - xa - 2f * dp
            if (w <= 0f) return@forEach
            if (p.name != null) drawRoundRect(k.c.surface2.copy(alpha = a), Offset(xa + 1f * dp, t), Size(w, b - t), CornerRadius(4f * dp))
            else drawRoundRect(k.c.divider.copy(alpha = a), Offset(xa + 1f * dp, t), Size(w, b - t), CornerRadius(4f * dp), style = Stroke(1f * dp))
            val name = p.name ?: return@forEach
            val l = k.tm.measure(name, AX)
            if (w >= l.size.width + 12f * dp) drawText(l, k.c.text, Offset(max(xa, k.plotL) + 7f * dp, (t + b) / 2f - l.size.height / 2f), alpha = a)
        } }
    }

    private fun night(ds: DrawScope, data: DataExtra, k: LaneCtx, t: Float, b: Float, a: Float) = with(ds) {
        val dp = k.dp
        val yc = (t + b) / 2f
        data.lanes.forEach { d ->
            val n = d.night ?: return@forEach
            if (!n.any) return@forEach
            val xa = k.x(n.fromMs.toDouble()); val xb = k.x(n.toMs.toDouble())
            if (xb < k.plotL || xa > k.plotR) return@forEach
            val col = k.c.text2.copy(alpha = a)
            if (xb - xa >= 12f * dp) {
                drawLine(col, Offset(xa, yc), Offset(xb, yc), 1f * dp)
                drawLine(col, Offset(xa, yc - 4f * dp), Offset(xa, yc + 4f * dp), 1f * dp)
                drawLine(col, Offset(xb, yc - 4f * dp), Offset(xb, yc + 4f * dp), 1f * dp)
                val mk = listOf(n.spo2 != null, n.breath != null, n.skin != null)
                mk.forEachIndexed { i, has ->
                    if (!has) return@forEachIndexed
                    val xx = xa + (xb - xa) * (i + 1) / 4f
                    marker(this, i, xx, yc, k.c, a, dp)
                }
            } else marker(this, 0, (xa + xb) / 2f, yc, k.c, a, dp)
        }
    }

    /** 0 = oxygen (a ring), 1 = breathing (a dot), 2 = skin temperature (a diamond): shape, never colour alone. */
    private fun marker(ds: DrawScope, kind: Int, x: Float, y: Float, c: AirColors, a: Float, dp: Float) = with(ds) {
        when (kind) {
            0 -> { drawCircle(c.surface.copy(alpha = a), 4f * dp, Offset(x, y)); drawCircle(c.text2.copy(alpha = a), 4f * dp, Offset(x, y), style = Stroke(1.5f * dp)) }
            1 -> drawCircle(c.text2.copy(alpha = a), 3.5f * dp, Offset(x, y))
            else -> {
                path.reset(); path.moveTo(x, y - 4.5f * dp); path.lineTo(x + 4.5f * dp, y); path.lineTo(x, y + 4.5f * dp); path.lineTo(x - 4.5f * dp, y); path.close()
                drawPath(path, c.text2.copy(alpha = a))
            }
        }
    }

    // ------------------------------------------------------------------------------------------ the hour strip

    /** 24 cells for the day in view: the highest zone held 2+ minutes, its number in the cell; [sel] outlined. */
    fun hours(ds: DrawScope, cells: List<HourCell>, dayStart: Long, k: LaneCtx, top: Float, sel: Int?, a: Float) = with(ds) {
        val dp = k.dp
        val h = 24f * dp
        val y0 = top + (LaneGeo.HOURS * dp - h) / 2f
        label(this, "Zones", k, y0, h, a)
        val tint = if (k.c.dark) 0.42f else 0.22f
        clipRect(k.plotL - 1f, top, k.plotR + 1f, top + LaneGeo.HOURS * dp) {
            for (cell in cells) {
                if (cell.span <= 0) continue
                val xa = k.x(dayStart + cell.hour * 3_600_000.0) + 1f * dp
                val xb = k.x(dayStart + (cell.hour + 1) * 3_600_000.0) - 1f * dp
                if (xb < k.plotL || xa > k.plotR || xb - xa < 1f) continue
                // B (Flight deck): the zone also sets the cell's height (its cells are narrow)
                val ch = if (k.style == HeartStyle.FLIGHT && cell.zone > 0) h * (0.5f + 0.1f * cell.zone) else h
                val cy = y0 + h - ch
                val r = CornerRadius(min(4f * dp, (xb - xa) / 2f))
                when {
                    cell.zone > 0 -> drawRoundRect(k.c.z[cell.zone - 1].copy(alpha = tint * a), Offset(xa, cy), Size(xb - xa, ch), r)
                    cell.data > 0 -> drawRoundRect(k.c.surface2.copy(alpha = a), Offset(xa, cy), Size(xb - xa, ch), r)
                    else -> drawRoundRect(k.c.divider.copy(alpha = a), Offset(xa + 0.5f * dp, cy + 0.5f * dp), Size(xb - xa - 1f * dp, ch - 1f * dp), r, style = Stroke(1f * dp))
                }
                if (cell.zone > 0) {
                    val l = k.tm.measure(cell.zone.toString(), LB)
                    if (xb - xa >= l.size.width + 2f * dp) drawText(l, k.c.text, Offset((xa + xb) / 2f - l.size.width / 2f, cy + ch / 2f - l.size.height / 2f), alpha = a)
                }
                if (sel == cell.hour) drawRoundRect(k.c.text.copy(alpha = a), Offset(xa - 1f * dp, cy - 1f * dp), Size(xb - xa + 2f * dp, ch + 2f * dp), r, style = Stroke(1.5f * dp))
            }
        }
    }

    /** The hour cell under [px] in a strip drawn from [top], or null. */
    fun hourAt(cells: List<HourCell>, dayStart: Long, k: LaneCtx, px: Float, py: Float, top: Float): Int? {
        if (py < top || py > top + LaneGeo.HOURS * k.dp || px < k.plotL || px > k.plotR) return null
        val h = ((k.t(px) - dayStart) / 3_600_000.0).toInt()
        return cells.firstOrNull { it.hour == h && it.span > 0 }?.hour
    }

    /** "18:00–19:00 · Zone 2 · Easy held 6 min" / "Data 60 of 60 min · band live". */
    fun hourWords(cell: HourCell, dayStart: Long, c12: Clock12): Pair<String, String> {
        val (a, b) = hourSpan(dayStart, cell.hour, c12)
        val z = if (cell.zone > 0) "Zone ${cell.zone} · ${ZONE_WORDS[cell.zone]} held ${cell.held} min" else if (cell.data > 0) "No zone held 2 min" else "No readings"
        val src = when { cell.data == 0 -> ""; cell.live * 2 >= cell.data -> " · band live"; else -> " · Health Connect" }
        return "$a–$b · $z" to "Data ${cell.data} of ${cell.span} min$src"
    }

    // ------------------------------------------------------------------------------------------ tags, notes, compare

    /**
     * Rise tags at their peaks ("At rest", "Stairs · 6 floors"), lowest peaks first, each off the line ([colTop] = the
     * line's highest point per pixel column from [plotL]), off the others and [taken]; a leader to the peak's ring.
     * [k] gives each tag's appearance (0..1). Tags that do not fit are left out (the Explain rises card has them all).
     */
    fun riseTags(
        ds: DrawScope, rises: List<Rise>, kk: LaneCtx, y: (Float) -> Float, plotT: Float, plotB: Float, colTop: FloatArray, taken: MutableList<Rect>,
        skipAt: Long?, appear: (Rise) -> Float, a: Float, soft: List<Rect> = emptyList(),
    ) = with(ds) {
        val dp = kk.dp
        for (r in rises.sortedBy { it.bpm }) {
            if (r.atMs == skipAt) continue
            val px = kk.x(r.atMs.toDouble()); val py = y(r.bpm.toFloat())
            if (px < kk.plotL || px > kk.plotR) continue
            val f = appear(r)
            if (f <= 0f) continue
            // at large text a tag may be wider than the plot: it ends in "…" instead
            val l = kk.tm.measure(r.words, LB, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = max(1f, kk.W - 24f * dp).toInt()))
            val w = l.size.width + 20f * dp; val h = max(32f * dp, l.size.height + 8f * dp)
            var placed: Rect? = null
            // [soft] (a zone line's label) is stepped around when a lift allows it, covered when none does
            for (pass in (if (soft.isEmpty()) 1 else 0)..1) for (lift in 0..3) {
                if (placed != null) break
                val by = py - 14f * dp - h - lift * (h + 6f * dp)
                if (by < plotT - 24f * dp) break
                val bx = (px - w / 2f).within(kk.plotL + 2f * dp, kk.plotR - w - 2f * dp)
                val rect = Rect(bx, by, bx + w, by + h)
                if (taken.any { it.overlaps(rect) } || (pass == 0 && soft.any { it.overlaps(rect) })) continue
                // the line stays clear under the tag (2 dp for its stroke)
                var clear = true
                val c0 = max(0, (rect.left - kk.plotL).toInt()); val c1 = min(colTop.size - 1, (rect.right - kk.plotL).toInt())
                for (cc in c0..c1) if (!colTop[cc].isNaN() && colTop[cc] - 2f * dp < rect.bottom) { clear = false; break }
                if (clear) placed = rect
            }
            val rect = placed ?: continue
            taken += rect
            taken += Rect(px - 3f * dp, rect.bottom, px + 3f * dp, py)  // the stem: nothing else is drawn across it
            val al = a * f
            val dy = (1f - f) * 8f * dp
            drawLine(kk.c.text2.copy(alpha = al), Offset(px, rect.bottom + dy), Offset(px, py - 6f * dp), 1f * dp)
            drawCircle(kk.c.text.copy(alpha = al), 5f * dp, Offset(px, py), style = Stroke(1.5f * dp))
            drawRoundRect(kk.c.surface2.copy(alpha = al), Offset(rect.left, rect.top + dy), rect.size, CornerRadius(8f * dp))
            drawText(l, kk.c.text, Offset(rect.left + 10f * dp, rect.top + dy + h / 2f - l.size.height / 2f), alpha = al)
        }
    }

    /** "↓ −14 bpm in 1 min" under the line at an effort's end (efforts of 20+ minutes, where it fits). */
    fun recovTags(ds: DrawScope, rs: List<Recov>, kk: LaneCtx, y: (Float) -> Float, plotT: Float, plotB: Float, colTop: FloatArray, colBot: FloatArray, taken: MutableList<Rect>, a: Float) = with(ds) {
        val dp = kk.dp
        // in a whole day it does not fit beside the line, notes and rise tags: from a 6 h zoom down (readout and card always)
        if (kk.d1 - kk.d0 > 6.5 * 3_600_000.0) return@with
        for (r in rs) {
            if (r.open || r.minutes < Recovery.TAG_MIN) continue
            val tag = r.tag ?: continue
            val px = kk.x(r.toMs.toDouble())
            if (px < kk.plotL || px > kk.plotR) continue
            val l = kk.tm.measure("↓ $tag", AX)
            val w = l.size.width + 8f * dp; val h = l.size.height.toFloat()
            val c = (px - kk.plotL).toInt().coerceIn(0, colTop.size - 1)
            val bx = (px - w / 2f).within(kk.plotL, kk.plotR - w)
            val c0 = max(0, (bx - kk.plotL).toInt()); val c1 = min(colTop.size - 1, (bx + w - kk.plotL).toInt())
            var lowest = -Float.MAX_VALUE; var highest = Float.MAX_VALUE
            for (cc in c0..c1) { if (!colBot[cc].isNaN()) lowest = max(lowest, colBot[cc]); if (!colTop[cc].isNaN()) highest = min(highest, colTop[cc]) }
            if (lowest == -Float.MAX_VALUE) lowest = r.endBpm?.let { y(it.toFloat()) } ?: continue
            val below = Rect(bx, lowest + 6f * dp, bx + w, lowest + 6f * dp + h)
            val above = Rect(bx, (if (highest == Float.MAX_VALUE) lowest else highest) - 6f * dp - h, bx + w, (if (highest == Float.MAX_VALUE) lowest else highest) - 6f * dp)
            val rect = listOf(below, above).firstOrNull { it.bottom <= plotB - 2f * dp && it.top >= plotT && taken.none { o -> o.overlaps(it) } } ?: continue
            taken += rect
            drawText(l, kk.c.text, Offset(rect.left + 4f * dp, rect.top), alpha = a)
            if (c >= 0) drawCircle(kk.c.text.copy(alpha = a), 3f * dp, Offset(px, r.endBpm?.let { y(it.toFloat()) } ?: lowest))
        }
    }

    /** Notes as small marks on the time axis inside the plot foot (a page with two lines: "your note"). */
    fun notes(ds: DrawScope, notes: List<HrNote>, kk: LaneCtx, plotB: Float, appear: (HrNote) -> Float, a: Float) = with(ds) {
        val dp = kk.dp
        for (n in notes) {
            val px = kk.x(n.atMs.toDouble())
            if (px < kk.plotL || px > kk.plotR) continue
            val f = appear(n)
            if (f <= 0f) continue
            val s = 12f * dp
            val top = plotB - s - 4f * dp + (1f - f) * 4f * dp
            val col = kk.c.text2.copy(alpha = a * f)
            drawRoundRect(kk.c.surface.copy(alpha = a * f), Offset(px - s / 2f, top), Size(s, s), CornerRadius(2f * dp))
            drawRoundRect(col, Offset(px - s / 2f, top), Size(s, s), CornerRadius(2f * dp), style = Stroke(1.5f * dp))
            drawLine(col, Offset(px - s / 2f + 3f * dp, top + 4.5f * dp), Offset(px + s / 2f - 3f * dp, top + 4.5f * dp), 1.2f * dp)
            drawLine(col, Offset(px - s / 2f + 3f * dp, top + 7.5f * dp), Offset(px + s / 2f - 5f * dp, top + 7.5f * dp), 1.2f * dp)
        }
    }

    /** The compare day: seriesPrev, dashed, wiping in left to right ([wipe] 0..1). */
    fun compare(ds: DrawScope, cmp: HrCompare, kk: LaneCtx, y: (Float) -> Float, plotT: Float, plotB: Float, env: FloatArray, wipe: Float, a: Float) = with(ds) {
        val cols = max(1, kk.W.toInt())
        HrEnvelope.build(cmp.series, kk.d0, kk.d1, cols, env)
        path.reset()
        var started = false
        for (cc in 0 until cols) {
            val o = cc * HrEnvelope.W
            val f = env[o]
            if (f.isNaN()) continue
            val xx = kk.plotL + cc + 0.5f
            if (!started || env[o + 4] == 1f) path.moveTo(xx, y(f)) else path.lineTo(xx, y(f))
            path.lineTo(xx, y(env[o + 1])); path.lineTo(xx, y(env[o + 2])); path.lineTo(xx, y(env[o + 3]))
            started = true
        }
        clipRect(kk.plotL - 4f, plotT - 6f * kk.dp, kk.plotL + kk.W * wipe.coerceIn(0f, 1f) + 2f, plotB + 4f * kk.dp) {
            drawPath(path, kk.c.seriesPrev.copy(alpha = a), style = Stroke(2f * kk.dp, cap = StrokeCap.Butt, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f * kk.dp, 4f * kk.dp))))
        }
    }

    // ------------------------------------------------------------------------------------------ the readout's lane lines

    /**
     * One line per lane on at [t] ("Walk · band session", "116 steps in 5 min", "HRV 13 ms · worked out by Air Live, 5 min", ...).
     * Round 7 C-172: [today] (the day the lanes were drawn for by default) says which night is "last night".
     */
    fun laneLines(data: DataExtra, rows: List<Lane>, t: Long, single: Boolean, today: LocalDate? = this.today): List<String> {
        val d = data.lanesAt(t) ?: return emptyList()
        val m = d.minuteOf(t)
        return rows.mapNotNull { l ->
            when (l) {
                Lane.ACTIVITY -> d.acts.filter { t >= it.fromMs && t < it.toMs }.let { a -> a.firstOrNull { it.src != ActSrc.PHONE } ?: a.firstOrNull() }?.words ?: "No activity"
                Lane.STEPS -> {
                    val a = m - m % 5
                    val band = (a until a + 5).sumOf { d.steps?.getOrNull(it)?.coerceAtLeast(0) ?: 0 }
                    val ph = if (band == 0 && d.stepsTo != null && t >= d.stepsTo) (a until a + 5).sumOf { d.phoneSteps?.getOrNull(it)?.coerceAtLeast(0) ?: 0 } else 0
                    if (!d.hasSteps) null else if (band > 0) "${Fmt.count(band)} steps in 5 min" else if (ph > 0) "${Fmt.count(ph)} steps in 5 min · phone" else "0 steps in 5 min"
                }
                Lane.SLEEP -> d.stageAt(t)?.let { STAGES[it] + if (it == 0) " in the night" else " sleep" } ?: if (d.asleepAt(t)) "Asleep" else "Not asleep"
                Lane.HRV -> {
                    val b = ((t - d.startMs) / 300_000L).toInt()
                    val live = d.hrvLive?.getOrNull(b)?.takeIf { !it.isNaN() }
                    val night = nightSpanOf(d)?.takeIf { t >= it.first && t < it.second }?.let { d.hrvNight }
                    when {
                        live != null -> "HRV ${live.roundToInt()} ms · ${ReadyWords.BY_US}, 5 min" // round 8 P-128 (1)
                        night != null -> "HRV ${night.roundToInt()} ms · band, " + nightWhen(d.date, today) // round 7 C-172
                        else -> "No HRV reading"
                    }
                }
                Lane.CALORIES -> d.kcalHour?.getOrNull(m / 60)?.takeIf { !it.isNaN() }?.let { "${it.roundToInt()} kcal this hour" } ?: "No calories this hour"
                Lane.PLACES -> if (!single) null else d.places?.firstOrNull { t >= it.fromMs && t < it.toMs }?.let { it.name ?: "Not a saved place" } ?: if (d.places == null) null else "No saved place"
                Lane.NIGHT -> d.night?.takeIf { t >= it.fromMs && t < it.toMs && it.any }?.let { n ->
                    listOfNotNull(n.spo2?.let { "SpO2 ${Fmt.num(it, 1)} %" }, n.breath?.let { "${Fmt.num(it, 1)} breaths/min" }, n.skin?.let { "skin ${HeartRead.signed1(it)} °C" }).joinToString(" · ")
                } ?: "No night values"
            }
        }
    }

    private fun nightSpanOf(d: DayLanes): Pair<Long, Long>? = nightSpan(d)

    // ------------------------------------------------------------------------------------------ several days: Day ranges

    /**
     * Day ranges: a bar per day from the lowest to the highest minute with the average tick and the band's resting dot;
     * [grow] (day index -> 0..1) grows each bar out of its average. Returns the column centres.
     */
    fun ranges(ds: DrawScope, rows: List<DayRange>, kk: LaneCtx, y: (Float) -> Float, plotT: Float, plotB: Float, grow: (Int) -> Float, sel: Int?, a: Float) = with(ds) {
        val dp = kk.dp
        val n = rows.size
        if (n == 0) return@with
        val colW = kk.W / n
        for (i in 1 until n) { val xx = kk.plotL + i * colW; drawLine(kk.c.grid.copy(alpha = a), Offset(xx, plotT), Offset(xx, plotB), 1f * dp) }
        val bw = min(24f * dp, colW * 0.55f).coerceAtLeast(2f)
        rows.forEachIndexed { i, r ->
            val cx = kk.plotL + (i + 0.5f) * colW
            if (sel == i) drawRect(kk.c.surface2.copy(alpha = a), Offset(kk.plotL + i * colW, plotT), Size(colW, plotB - plotT))
            val lo = r.low ?: return@forEachIndexed
            val hi = r.high ?: return@forEachIndexed
            val avg = r.avg ?: ((lo + hi) / 2)
            val g = grow(i)
            val top = y(avg + (hi - avg) * g); val bot = y(avg - (avg - lo) * g)
            drawRoundRect(kk.c.series.copy(alpha = a), Offset(cx - bw / 2f, top), Size(bw, max(bot - top, 1f)), CornerRadius(bw / 2f))
            drawLine((if (kk.c.dark) kk.c.bg else kk.c.text).copy(alpha = a), Offset(cx - bw / 2f, y(avg.toFloat())), Offset(cx + bw / 2f, y(avg.toFloat())), 2f * dp)
            r.rest?.let { rs ->
                val ry = y(rs.toFloat())
                drawCircle(kk.c.surface.copy(alpha = a), min(4f * dp, bw / 2f), Offset(cx, ry))
                drawCircle(kk.c.text.copy(alpha = a), min(4f * dp, bw / 2f), Offset(cx, ry), style = Stroke(1.5f * dp))
            }
        }
    }

    /** The lanes of Day ranges: one value per day (activity minutes, steps, HRV, stacked sleep stages, calories, oxygen). */
    fun rangeLanes(ds: DrawScope, rows: List<DayRange>, lanes: List<Lane>, hk: (Lane) -> Float, kk: LaneCtx, top: Float, a: Float): Float = with(ds) {
        val dp = kk.dp
        val n = rows.size
        val colW = kk.W / max(1, n)
        val bw = min(24f * dp, colW * 0.55f).coerceAtLeast(2f)
        var y = top
        for (l in lanes) {
            val f = hk(l).coerceIn(0f, 1f)
            val h = LaneGeo.LANE * dp * f
            if (h < 0.5f) continue
            val la = a * f
            label(this, l.label, kk, y, h, la)
            val t = y + 6f * dp * f; val b = y + h - 6f * dp * f
            fun bars(vals: List<Double?>) {
                val mx = vals.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: run {
                    val w = kk.tm.measure("No ${l.label.lowercase()} in these days", AX); drawText(w, kk.c.text2, Offset(kk.plotL, y + h / 2f - w.size.height / 2f), alpha = la); return
                }
                drawLine(kk.c.grid.copy(alpha = la), Offset(kk.plotL, b), Offset(kk.plotR, b), 1f * dp)
                vals.forEachIndexed { i, v ->
                    if (v == null || v <= 0) return@forEachIndexed
                    val cx = kk.plotL + (i + 0.5f) * colW
                    val hh = max(1f, ((b - t) * v / mx).toFloat())
                    drawRoundRect(kk.c.series.copy(alpha = la), Offset(cx - bw / 2f, b - hh), Size(bw, hh), CornerRadius(min(3f * dp, bw / 2f)))
                }
            }
            clipRect(kk.plotL - 1f, y, kk.plotR + 1f, y + h) {
                when (l) {
                    Lane.ACTIVITY -> bars(rows.map { it.active?.toDouble() })
                    Lane.STEPS -> bars(rows.map { it.steps?.toDouble() })
                    Lane.CALORIES -> bars(rows.map { it.kcal })
                    Lane.HRV -> {
                        val vs = rows.mapNotNull { it.hrv }
                        if (vs.isEmpty()) { val w = kk.tm.measure("No HRV reading", AX); drawText(w, kk.c.text2, Offset(kk.plotL, y + h / 2f - w.size.height / 2f), alpha = la) }
                        else {
                            val lo = vs.min() - 2; val hi = vs.max() + 2
                            drawLine(kk.c.grid.copy(alpha = la), Offset(kk.plotL, (t + b) / 2f), Offset(kk.plotR, (t + b) / 2f), 1f * dp)
                            rows.forEachIndexed { i, r -> r.hrv?.let { v -> drawCircle(kk.c.series.copy(alpha = la), 3.5f * dp, Offset(kk.plotL + (i + 0.5f) * colW, (b - (v - lo) / (hi - lo) * (b - t)).toFloat())) } }
                        }
                    }
                    Lane.SLEEP -> {
                        val any = rows.any { it.stages != null || it.asleep != null }
                        if (!any) { val w = kk.tm.measure("No sleep stages for these nights", AX); drawText(w, kk.c.text2, Offset(kk.plotL, y + h / 2f - w.size.height / 2f), alpha = la) }
                        rows.forEachIndexed { i, r ->
                            val cx = kk.plotL + (i + 0.5f) * colW
                            val st = r.stages
                            if (st != null && st.sum() > 0) {
                                val tot = st.sum().toFloat()
                                var yy = t
                                for (s in 0..3) { val hh = (b - t) * st[s] / tot; if (hh > 0f) drawRect(stageColor(kk.c, s).copy(alpha = la), Offset(cx - bw / 2f, yy), Size(bw, hh)); yy += hh }
                            } else if (r.asleep != null) drawRoundRect(kk.c.text2.copy(alpha = 0.45f * la), Offset(cx - bw / 2f, t), Size(bw, b - t), CornerRadius(2f * dp))
                        }
                    }
                    Lane.PLACES -> { val w = kk.tm.measure("Places show in Day view", AX); drawText(w, kk.c.text2, Offset(kk.plotL, y + h / 2f - w.size.height / 2f), alpha = la) }
                    Lane.NIGHT -> {
                        if (rows.none { it.spo2 != null }) { val w = kk.tm.measure("No night values: band not worn", AX); drawText(w, kk.c.text2, Offset(kk.plotL, y + h / 2f - w.size.height / 2f), alpha = la) }
                        rows.forEachIndexed { i, r -> if (r.spo2 != null) marker(this, 0, kk.plotL + (i + 0.5f) * colW, (t + b) / 2f, kk.c, la, dp) }
                    }
                }
            }
            y += h
        }
        y
    }

    /** Day names and the "Zone 2 and up" row under Day ranges (numbers only where a column holds them). */
    fun rangeRows(ds: DrawScope, rows: List<DayRange>, kk: LaneCtx, top: Float, a: Float) = with(ds) {
        val dp = kk.dp
        val n = rows.size
        if (n == 0) return@with
        val colW = kk.W / n
        val names = rows.map { r -> if (r.date == kk.today) "Today" else if (n > 7) Fmt.dayMonth(r.date) else Fmt.weekday(r.date) }
        // every k-th day from today, k from the widest name, so "8 Nov" never runs into "12 Nov"
        val widest = names.maxOf { kk.tm.measure(it, LB).size.width }.toFloat()
        val every = max(1, ceil((widest + 8f * dp) / colW).toInt())
        val rowH = 24f * dp
        label(this, "Zone 2 and up", kk, top + rowH, rowH, a) // round 6 C-150 / P-34: one name
        // from today backwards: a name that would touch the one to its right (clamped at the edge) is left out with its number
        var leftEdge = Float.MAX_VALUE
        for (i in n - 1 downTo 0 step every) {
            val r = rows[i]
            val cx = kk.plotL + (i + 0.5f) * colW
            val isToday = r.date == kk.today
            val l = kk.tm.measure(names[i], if (isToday) LB else AX)
            val lx = (cx - l.size.width / 2f).within(kk.plotL, kk.plotR - l.size.width)
            if (lx + l.size.width > leftEdge - 6f * dp) continue
            leftEdge = lx
            drawText(l, if (isToday) kk.c.text else kk.c.text2, Offset(lx, top + rowH / 2f - l.size.height / 2f), alpha = a)
            r.z2?.let { zz ->
                val m = kk.tm.measure(zz.toString(), LB)
                drawText(m, kk.c.text, Offset((cx - m.size.width / 2f).within(kk.plotL, kk.plotR - m.size.width), top + rowH + rowH / 2f - m.size.height / 2f), alpha = a)
            }
        }
    }

    // ------------------------------------------------------------------------------------------ several days: Heat map

    /** 30 rows of days (oldest on top) by 24 hours, average bpm in 8 steps of the series colour; rows fade in top-down. */
    fun heat(ds: DrawScope, g: HeatGrid, kk: LaneCtx, top: Float, bottom: Float, sel: Pair<Int, Int>?, rowIn: (Int) -> Float, a: Float) = with(ds) {
        val dp = kk.dp
        val n = g.days.size
        if (n == 0) return@with
        val cw = kk.W / 24f
        val rh = (bottom - top) / n
        val gap = min(1.5f * dp, min(cw, rh) * 0.2f)
        val r = CornerRadius(min(2f * dp, min(cw, rh) / 3f))
        for (d in 0 until n) {
            val ra = rowIn(d) * a
            if (ra <= 0f) continue
            for (h in 0 until 24) {
                val v = g.at(d, h)
                val o = Offset(kk.plotL + h * cw + gap / 2f, top + d * rh + gap / 2f)
                val s = Size(cw - gap, rh - gap)
                if (v.isNaN()) drawRoundRect(kk.c.divider.copy(alpha = ra), o + Offset(0.5f, 0.5f), Size(s.width - 1f, s.height - 1f), r, style = Stroke(1f))
                else drawRoundRect(kk.c.series.copy(alpha = ra * (0.12f + 0.12f * HeatMap.step(v))), o, s, r)
            }
            // dates every 7 rows (from the newest) in the gutter
            val fromEnd = n - 1 - d
            if (fromEnd % 7 == 0) {
                val day = g.days[d]
                label(this, if (day == kk.today) "Today" else Fmt.dayMonth(day), kk, top + d * rh, rh, ra, strong = day == kk.today)
            }
        }
        sel?.let { (d, h) ->
            if (d in 0 until n) drawRoundRect(kk.c.text.copy(alpha = a), Offset(kk.plotL + h * cw, top + d * rh), Size(cw, rh), r, style = Stroke(2f * dp))
        }
    }

    /** The heat map's legend under the hour labels: "Average bpm per hour", 8 swatches <60 to 120+, No data. */
    fun heatLegend(ds: DrawScope, kk: LaneCtx, top: Float, a: Float) = with(ds) {
        val dp = kk.dp
        val t = kk.tm.measure("Average bpm per hour", AX)
        val x0 = if (kk.labelsLeft) kk.plotL - 40f * dp else kk.plotL
        drawText(t, kk.c.text2, Offset(max(0f, x0), top), alpha = a)
        val nd = kk.tm.measure("No data", AX)
        val avail = kk.plotR - max(0f, x0) - nd.size.width - 20f * dp
        val sw = min(32f * dp, avail / 8f - 2f * dp)
        val sy = top + t.size.height + 6f * dp
        var lastR = -1e9f
        // every swatch is named where the names fit under it, else every second one ("<60 70 90 110"), never "100110"
        val labs = List(8) { s -> when (s) { 0 -> "<60"; 7 -> "120+"; else -> "${50 + s * 10}" } }
        val step = if (labs.maxOf { kk.tm.measure(it, AX).size.width } + 6f * dp > sw + 2f * dp) 2 else 1
        for (s in 0 until 8) {
            val xx = max(0f, x0) + s * (sw + 2f * dp)
            drawRoundRect(kk.c.series.copy(alpha = a * (0.12f + 0.12f * s)), Offset(xx, sy), Size(sw, 12f * dp), CornerRadius(2f * dp))
            if (s % step != 0) continue
            val l = kk.tm.measure(labs[s], AX)
            val lx = (xx + sw / 2f - l.size.width / 2f).coerceAtLeast(0f)
            if (lx >= lastR + 6f * dp && lx + l.size.width <= kk.plotR) {
                drawText(l, kk.c.text2, Offset(lx, sy + 14f * dp), alpha = a)
                lastR = lx + l.size.width
            }
        }
        val nx = max(0f, x0) + 8 * (sw + 2f * dp) + 10f * dp
        drawRoundRect(kk.c.divider.copy(alpha = a), Offset(nx, sy), Size(12f * dp, 12f * dp), CornerRadius(2f * dp), style = Stroke(1f * dp))
        drawText(nd, kk.c.text2, Offset(nx + 16f * dp, sy + 6f * dp - nd.size.height / 2f), alpha = a)
    }

    fun heatAt(g: HeatGrid, kk: LaneCtx, px: Float, py: Float, top: Float, bottom: Float): Pair<Int, Int>? {
        if (px < kk.plotL || px >= kk.plotR || py < top || py >= bottom || g.days.isEmpty()) return null
        val h = ((px - kk.plotL) / (kk.W / 24f)).toInt().coerceIn(0, 23)
        val d = ((py - top) / ((bottom - top) / g.days.size)).toInt().coerceIn(0, g.days.size - 1)
        return d to h
    }

    /** "Sat 14 Nov · 08:00–09:00" / "Average 151 bpm" / "Tap again to open this hour". */
    fun heatWords(g: HeatGrid, d: Int, h: Int, c12: Clock12, zone: ZoneId): Triple<String, String, String> {
        val day = g.days[d]
        // 5.2 V10: the rows' hours run from the day's start (midnight, or the day's end)
        val (a, b) = hourSpan(DayClock.startMs(day, zone), h, c12)
        val v = g.at(d, h)
        return Triple("${Fmt.weekday(day)} ${Fmt.dayMonth(day)} · $a–$b", if (v.isNaN()) "No data in this hour" else "Average ${v.roundToInt()} bpm", "Tap again to open this hour")
    }

    /** A surface2 tooltip with a strong second line, placed at ([ax], [ay]) above (or below when it does not fit). */
    fun tip(ds: DrawScope, kk: LaneCtx, l1: String, l2: String, l3: String?, ax: Float, ay: Float, minY: Float, maxR: Float, a: Float) = with(ds) {
        val dp = kk.dp
        val t1 = kk.tm.measure(l1, AX); val t2 = kk.tm.measure(l2, BS); val t3 = l3?.let { kk.tm.measure(it, AX) }
        val w = maxOf(t1.size.width, t2.size.width, t3?.size?.width ?: 0) + 24f * dp
        val h = t1.size.height + t2.size.height + (t3?.size?.height ?: 0) + 16f * dp
        val bx = (ax - w / 2f).coerceIn(2f * dp, max(2f * dp, maxR - w))
        var by = ay - 10f * dp - h
        if (by < minY) by = ay + 10f * dp
        drawRoundRect(kk.c.surface2.copy(alpha = a), Offset(bx, by), Size(w, h), CornerRadius(8f * dp))
        drawRoundRect(kk.c.outline.copy(alpha = 0.5f * a), Offset(bx, by), Size(w, h), CornerRadius(8f * dp), style = Stroke(1f * dp))
        drawText(t1, kk.c.text2, Offset(bx + 12f * dp, by + 8f * dp), alpha = a)
        drawText(t2, kk.c.text, Offset(bx + 12f * dp, by + 8f * dp + t1.size.height), alpha = a)
        if (t3 != null) drawText(t3, kk.c.text2, Offset(bx + 12f * dp, by + 8f * dp + t1.size.height + t2.size.height), alpha = a)
    }
}

/** The moments the scrub snaps to besides the pro events: rise peaks, recovery ends, notes (and the events). */
/** [coerceIn] that never throws: a label wider than its room starts at [lo] (large text on a narrow plot). */
internal fun Float.within(lo: Float, hi: Float): Float = if (hi < lo) lo else coerceIn(lo, hi)

internal fun snapEvents(v: HrView): List<ProEvent> {
    val base = v.pro?.stats?.events.orEmpty()
    val d = v.data ?: return base
    val out = ArrayList<ProEvent>(base.size + d.rises.size + d.recov.size + d.notes.size)
    out += base
    d.rises.forEach { r -> if (base.none { it.atMs == r.atMs }) out += ProEvent(r.atMs, ProKind.RISE, r.bpm, label = if (r.cause == RiseCause.REST) "Rise at rest" else "Rise") }
    d.recov.forEach { r -> if (!r.open && r.endBpm != null) out += ProEvent(r.toMs - 60_000L, ProKind.RECOV, r.endBpm, label = "Recovery") }
    d.notes.forEach { n -> out += ProEvent(n.atMs, ProKind.NOTE, null, label = "Your note") }
    return out.sortedBy { it.atMs }
}

/** The snapped moment's own line: "+29 bpm in 5 min · At rest", "−14 in 1 min, −20 in 2 min", "Your note: Coffee". */
internal fun snapDetail(v: HrView, e: ProEvent): String? {
    val d = v.data ?: return null
    return when (e.kind) {
        ProKind.RISE -> d.rises.firstOrNull { it.atMs == e.atMs }?.let { "+${it.up} bpm in ${it.mins} min · ${it.words}" }
        ProKind.RECOV -> d.recov.firstOrNull { it.toMs - 60_000L == e.atMs }?.let { r -> listOfNotNull(r.drop1?.let { "${minus(it)} in 1 min" }, r.drop2?.let { "${minus(it)} in 2 min" }).joinToString(", ") + " · " + r.srcWords }
        ProKind.NOTE -> d.notes.firstOrNull { it.atMs == e.atMs }?.let { "Your note: ${it.words}" }
        ProKind.HIGH, ProKind.ENTRY -> d.rises.firstOrNull { it.atMs == e.atMs }?.let { "+${it.up} bpm in ${it.mins} min · ${it.words}" }
        else -> null
    }
}

/** A moment on a local midnight (the "24:00" end of an hour cell). */
internal fun atMidnight(ms: Long, zone: ZoneId): Boolean = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime() == java.time.LocalTime.MIDNIGHT

/**
 * Hour [h] of a day starting at [dayStart] as its two clock times ("08:00" to "09:00"); the last hour ends "24:00" on a
 * 24-hour clock only when the day ends at midnight (5.2 V10: a day ending at 04:00 reads 03:00 to 04:00).
 */
internal fun hourSpan(dayStart: Long, h: Int, c12: Clock12): Pair<String, String> {
    val b0 = dayStart + (h + 1) * 3_600_000L
    return c12.hm(dayStart + h * 3_600_000L) to (if (h == 23 && c12.h24 && atMidnight(b0, c12.zone)) "24:00" else c12.hm(b0))
}

/** The pick that opens [date]'s Day and the zoom fractions of [hour] in it (5.2 V10: hours from the day's start). */
internal fun openHour(date: LocalDate, hour: Int?, nowMs: Long, zone: ZoneId, end: Int = DayClock.endMin): Pair<HrPick, Pair<Float, Float>?> {
    val today = DayClock.dayOfMs(nowMs, zone, end)
    val back = (today.toEpochDay() - date.toEpochDay()).toInt().coerceAtLeast(0)
    val p = HrPick(HrRange.DAY, back)
    if (hour == null) return p to null
    val len = DayClock.minutesIn(date, zone, end) / 60f
    return p to ((hour / len) to ((hour + 1) / len))
}

/**
 * The Share sheet's picture: the graph as on screen (settled, no motion) under the range's title, on the card surface,
 * [w] px wide. PNG bytes, or null before the graph has a size. Nothing leaves the phone until the share sheet sends it.
 */
internal fun heartPng(sh: HrShown, e: ProEnv, w: Int, density: androidx.compose.ui.unit.Density, title: String): ByteArray? {
    if (w <= 0 || sh.cur == null) return null
    val dp = density.density
    val pad = (16f * dp).roundToInt()
    val t = e.tm.measure(title, AirType.titleS)
    val gh = (ProGeo.height(sh, e) * dp).roundToInt()
    val bmp = androidx.compose.ui.graphics.ImageBitmap(w + 2 * pad, gh + 2 * pad + t.size.height + pad / 2)
    val cv = androidx.compose.ui.graphics.Canvas(bmp)
    val scope = androidx.compose.ui.graphics.drawscope.CanvasDrawScope()
    val ld = androidx.compose.ui.unit.LayoutDirection.Ltr
    scope.draw(density, ld, cv, Size(bmp.width.toFloat(), bmp.height.toFloat())) {
        drawRect(e.c.surface)
        drawText(t, e.c.text, Offset(pad.toFloat(), pad.toFloat()))
    }
    cv.save()
    cv.translate(pad.toFloat(), (pad + t.size.height + pad / 2).toFloat())
    scope.draw(density, ld, cv, Size(w.toFloat(), gh.toFloat())) { ProPainter().paint(this, sh, e) }
    cv.restore()
    val out = java.io.ByteArrayOutputStream()
    return if (bmp.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
}

/**
 * Round 7 C-172: the night a lane day's band HRV belongs to (the night that ended on [date]): "last night" only when
 * [date] is [today]; "the night to Mon 14 Dec" for any other day; "that night" when today is not known.
 */
internal fun nightWhen(date: LocalDate, today: LocalDate?): String = when {
    today == null -> "that night"
    date == today -> "last night"
    else -> "the night to " + Fmt.date(date, today)
}

/** TalkBack for the lanes: "Steps lane, 15,811 today, from your band." one sentence per lane on (the last day shown). */
internal fun laneTalk(v: HrView, e: ProEnv): String {
    val d = v.data ?: return ""
    val day = d.lanes.lastOrNull() ?: return e.lanes.shown.joinToString(" ") { "${it.label} lane, nothing yet." }
    val w = if (day.date == e.today) "today" else "on " + Fmt.date(day.date, e.today)
    return e.lanes.shown.joinToString(" ") { l ->
        when (l) {
            Lane.ACTIVITY -> if (day.acts.isEmpty()) "Activity lane, no sessions or phone motion $w." else "Activity lane, ${day.acts.size} ${if (day.acts.size == 1) "activity" else "activities"} $w, ${day.activeMin} active minutes."
            Lane.STEPS -> if (!day.hasSteps) "Steps lane, no steps from your band yet." else "Steps lane, ${Fmt.count(day.stepsTotal)} $w, from your band" + (if (day.phoneSteps != null) " and phone." else ".")
            Lane.SLEEP -> day.stageTotals?.let { "Sleep lane, ${Fmt.dur(it[1] + it[2] + it[3])} asleep, ${it[3]} minutes deep." } ?: if (day.sleeps.isEmpty()) "Sleep lane, no sleep stages for this night." else "Sleep lane, asleep without stages."
            Lane.HRV -> day.hrvNight?.let { "HRV lane, ${it.roundToInt()} milliseconds ${nightWhen(day.date, e.today)}, from your band." } ?: "HRV lane, no HRV reading." // round 7 C-172
            Lane.CALORIES -> day.kcalTotal?.let { "Calories lane, ${Fmt.count(it)} kilocalories $w, from your band." } ?: "Calories lane, no calories from your band yet."
            Lane.PLACES -> day.places?.let { p -> "Places lane, ${p.count { it.name != null }} stays at saved places." } ?: "Places lane, places is off."
            Lane.NIGHT -> day.night?.spo2?.let { "Night lane, oxygen ${Fmt.num(it, 1)} percent." } ?: "Night lane, no night values."
        }
    }
}

/** Bold line style for the readout's first line (a snapped event). */
internal val READ_STRONG: TextStyle get() = AirType.secondary.copy(fontWeight = FontWeight.SemiBold)
