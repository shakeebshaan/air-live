package app.small.airlive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/*
 * 5.2 row 16a (user ask, 15 Dec, "Redesign this is not usable"): the heart graph's range chips ran off a 360 dp phone ("5 D"
 * cut at the edge) in one scrolling row. Now they fill the width in as few rows as fit (two on a phone, at font 1.3 too),
 * each segment at least its word's width, the rest of the row shared out, every target 48 dp tall. No scrolling.
 */

/** Which chips go on which row: contiguous groups in the chips' order, the fewest rows that fit, the rows as even as can be. */
internal object RangeRows {
    /**
     * [w] = each chip's natural width (its word plus padding), [avail] = the row's width, [gap] between chips. The fewest
     * rows whose widest row fits [avail]; for that many rows, the split whose widest row is the narrowest (the earliest
     * such split on a tie). A chip wider than [avail] alone gets its own row.
     */
    fun split(w: List<Float>, avail: Float, gap: Float): List<IntRange> {
        val n = w.size
        if (n == 0) return emptyList()
        fun width(a: Int, b: Int): Float { var s = 0f; for (i in a..b) s += w[i]; return s + gap * (b - a) }
        for (k in 1..n) {
            val best = best(n, k, ::width)
            if (best.first <= avail + 0.5f) return best.second
        }
        return (0 until n).map { it..it }
    }

    /** The k-row split of n chips with the narrowest widest row (small n: every split is tried). */
    private fun best(n: Int, k: Int, width: (Int, Int) -> Float): Pair<Float, List<IntRange>> {
        fun go(from: Int, rows: Int): Pair<Float, List<IntRange>> {
            if (rows == 1) return width(from, n - 1) to listOf(from..n - 1)
            var bw = Float.MAX_VALUE
            var bs: List<IntRange> = emptyList()
            // this row takes from..end; the rest need at least one chip a row
            for (end in from..n - rows) {
                val rest = go(end + 1, rows - 1)
                val m = max(width(from, end), rest.first)
                if (m < bw - 0.01f) { bw = m; bs = listOf(from..end) + rest.second }
            }
            return bw to bs
        }
        return go(0, k)
    }

    /**
     * Each chip's width on its row: the same width for all when the widest word fits that, else its own width plus an
     * equal share of what is left. Never narrower than [w] unless the chip alone is wider than [avail].
     */
    fun widths(w: List<Float>, row: IntRange, avail: Float, gap: Float): List<Float> {
        val n = row.count()
        if (n == 0) return emptyList()
        val free = avail - gap * (n - 1)
        val most = row.maxOf { w[it] }
        if (most * n <= free) return List(n) { free / n }
        val sum = row.sumOf { w[it].toDouble() }.toFloat()
        val extra = (free - sum) / n
        return row.map { if (extra >= 0f) w[it] + extra else min(w[it], avail) }
    }
}

/**
 * The range chips: [fill] / [onFill] = the selected chip's colours (the style's accent, or Clear's line colour). The
 * selection slides between chips (and rows); still frames and renders snap. TalkBack reads each chip's whole words
 * ([HrRange.said], in the app's language) and whether it is selected.
 */
@Composable
internal fun RangePicker(sel: HrRange, fill: Color, onFill: Color, pro: Boolean, onPick: (HrRange) -> Unit) {
    val still = LocalStill.current || LocalHrFx.current != null
    val words = LocalWords.current
    // each chip's place in the picker: x, y, width
    val pos = remember { mutableStateMapOf<Int, Triple<Float, Float, Float>>() }
    val px = remember { Animatable(Float.NaN) }
    val py = remember { Animatable(0f) }
    val pw = remember { Animatable(0f) }
    val target = pos[sel.ordinal]
    LaunchedEffect(sel, target) {
        val p = target ?: return@LaunchedEffect
        if (px.value.isNaN() || still) { px.snapTo(p.first); py.snapTo(p.second); pw.snapTo(p.third); return@LaunchedEffect }
        // a pro style moves the selection 150 ms standard (CLEAR); Clear keeps its spring
        if (pro) {
            launch { pw.animateTo(p.third, tween(Motion.SHORT, easing = Motion.standard)) }
            launch { py.animateTo(p.second, tween(Motion.SHORT, easing = Motion.standard)) }
            px.animateTo(p.first, tween(Motion.SHORT, easing = Motion.standard))
            return@LaunchedEffect
        }
        val sp = spring<Float>(dampingRatio = 0.62f, stiffness = 420f)
        launch { pw.animateTo(p.third, sp) }
        launch { py.animateTo(p.second, sp) }
        px.animateTo(p.first, sp)
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val chipH = with(density) { CHIP_H.toPx() }
    val pillH = with(density) { PILL_H.toPx() }
    val gap = with(density) { GAP.toPx() }
    val rowGap = with(density) { ROW_GAP.toPx() }
    Layout(
        content = {
            HrRange.entries.forEach { r ->
                val on = r == sel
                val said = words?.get(r.said) ?: r.said
                Box(
                    Modifier.onPlaced { c -> c.positionInParent().let { pos[r.ordinal] = Triple(it.x, it.y, c.size.width.toFloat()) } }
                        .heightIn(min = CHIP_H).clip(Radius.full)
                        .selectable(on, role = Role.RadioButton) { onPick(r) }
                        .clearAndSetSemantics { contentDescription = said },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(PILL_H).then(if (on) Modifier else Modifier.border(1.dp, air.outline, Radius.full))
                            .padding(horizontal = RangePickerGeo.padDp(LookNow.redline).dp),
                        contentAlignment = Alignment.Center,
                    ) { T(r.chip, AirType.label, color = if (on) onFill else air.text, maxLines = 1) }
                }
            }
        },
        modifier = Modifier.fillMaxWidth().selectableGroup().drawBehind {
            val now = pos[sel.ordinal] ?: return@drawBehind
            val moving = !px.value.isNaN() && !still
            val x = if (moving) px.value else now.first
            val y = if (moving) py.value else now.second
            val w = if (moving) pw.value else now.third
            drawRoundRect(fill, Offset(x, y + (chipH - pillH) / 2f), Size(w, pillH), CornerRadius(pillH / 2f))
        },
    ) { ms, cs ->
        val avail = if (cs.hasBoundedWidth) cs.maxWidth.toFloat() else ms.sumOf { it.maxIntrinsicWidth(chipH.toInt()) }.toFloat()
        val natural = ms.map { it.maxIntrinsicWidth(chipH.toInt()).toFloat() }
        val rows = RangeRows.split(natural, avail, gap)
        val placed = rows.map { row ->
            val ws = RangeRows.widths(natural, row, avail, gap)
            row.mapIndexed { k, i -> ms[i].measure(Constraints.fixed(max(1, ws[k].toInt()), chipH.toInt())) }
        }
        val h = (placed.size * chipH + max(0, placed.size - 1) * rowGap).toInt()
        layout(avail.toInt(), h) {
            placed.forEachIndexed { ri, row ->
                var x = 0f
                row.forEach { p -> p.place(x.toInt(), (ri * (chipH + rowGap)).toInt()); x += p.width + gap }
            }
        }
    }
}

private val CHIP_H = 48.dp
private val PILL_H = 40.dp
private val GAP = RangePickerGeo.GAP_DP.dp
private val ROW_GAP = 4.dp

/** For tests: the picker's measures (chip padding, gap between chips) in dp. */
internal object RangePickerGeo {
    /** 6 dp a side and 4 dp between: CLEAR's words at font 1.3 then take two rows on a 360 dp phone (row 2: 317 of 328 dp). */
    const val PAD_DP = 6f
    /** REDLINE's chips lean (the top edge 0.3 x the height to the right): 10 dp a side keeps a capital's top clear of the cut. */
    const val PAD_RED_DP = 10f
    const val GAP_DP = 4f

    fun padDp(red: Boolean): Float = if (red) PAD_RED_DP else PAD_DP
}
