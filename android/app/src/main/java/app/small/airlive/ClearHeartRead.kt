package app.small.airlive

import android.annotation.SuppressLint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 5.2 row 16a, the heart graph redesigned (user ask, 15 Dec on their Heart graph, REDLINE, Day: "Redesign this is not
 * usable"; a phone screenshot). One layout for every graph style in the line mode, the styles are skins:
 *  1. a fixed readout strip above the plot, never over it: the big bpm, the zone word, the time and the source; no touch
 *     = the newest reading ("Now"), a touch or a drag = that minute, a lifted finger keeps it 3 s and then goes back;
 *  2. a full-width plot at least 45 % of the screen's height: y labels inside it on the right, round gridlines, a span
 *     of 40 bpm or more, a 1-minute line (gaps over 10 minutes stay open) over a faint lowest-to-highest band, your usual
 *     as a soft band, zone lines named at the right edge, the line in its zone's colour where it is in one;
 *  3. under it one line of the minute's facts (steps, sleep stage, place, HRV, breathing ...), only those with a value;
 *  4. the lanes on in Layers (Steps and Sleep by default) with data in view, full width, each label above its lane;
 *  5. x labels centred under true hours, never overlapping ("0 6 12 18 24" at large text), the rest of today dimmed after
 *     the now line.
 * The skins: Clear's own line colour; Broadcast and Studio a fill under the line (Studio its zone tints too); Flight a
 * thinner line on a dashed grid; Telemetry your usual weekday as a dashed line. The overlay fold, Day ranges and the
 * heat map keep the earlier canvas (ClearHeartPro.kt), as does HrFx(oldLayout = true) (the before of a before / after).
 */

/** Where the plot sits in its canvas (px): written by each paint, read by the touch. */
internal class ReadGeo {
    var plotL = 0f
    var plotR = 1f
    var plotB = 0f
    fun frac(x: Float): Float = ((x - plotL) / max(1f, plotR - plotL)).coerceIn(0f, 1f)
}

/** The axis and edge labels: 12 sp (they grow with the font scale), so five zone names never crowd the plot. */
internal fun readAx(): TextStyle = AirType.secondary.copy(fontSize = 12.sp, lineHeight = 16.sp)

internal object ReadDims {
    /** The plot: 45 % of the screen's height, at least 220 dp. */
    const val PLOT_SHARE = 0.45f
    const val PLOT_MIN = 220f
    const val PLOT_TOP = 6f
    const val LANE_BODY = 24f
    const val LANE_GAP = 8f
    const val LABEL_GAP = 4f
    fun plot(screenHeightDp: Int): Float = max(PLOT_MIN, PLOT_SHARE * screenHeightDp)
}

/**
 * The plot and lanes run edge to edge inside the card: their canvas spreads [BLEED] dp into the card's 16 dp side padding
 * (the half label each end keeps 0 and 24 inside the card).
 */
internal const val BLEED = 12f

internal fun Modifier.bleed(): Modifier = layout { m, c ->
    val b = (BLEED * density).roundToInt()
    val p = m.measure(c.copy(minWidth = c.minWidth + 2 * b, maxWidth = if (c.hasBoundedWidth) c.maxWidth + 2 * b else c.maxWidth))
    layout(p.width - 2 * b, p.height) { p.place(-b, 0) }
}

/** The redesigned layout draws this view: the line mode without the overlay fold, and not the before render. */
internal fun readLayout(fx: HrFx?, mode: HrMode, overlay: Boolean, days: Int): Boolean =
    fx?.oldLayout != true && mode == HrMode.LINE && !(overlay && days in 2..7)

/** The time under the finger while the scrub shows, or null = no touch (the readout reads now). */
internal fun HrShown.readT(v: HrView): Long? {
    val f = scrubX
    if (f.isNaN() || scrubA <= 0f) return null
    val span = v.win.spanMs.toDouble()
    val d0 = v.win.fromMs + v0 * span
    val d1 = v.win.fromMs + v1 * span
    return (d0 + f.coerceIn(0f, 1f) * (d1 - d0)).toLong()
}

/** The readout: the minute under the finger, or the newest reading. */
internal fun HrShown.read(v: HrView, zones: Zones?): HrRead? = readT(v)?.let { HeartRead.at(v, it, zones) } ?: HeartRead.latest(v, zones)

/** The lanes the graph draws: on in Layers (or switching) with data anywhere in the range. */
internal fun readLanes(sh: HrShown, v: HrView, e: ProEnv, hit: LanePainter, dp: Float): List<Lane> {
    val d = v.data ?: return emptyList()
    val k = LaneCtx(e.c, e.tm, dp, e.c12.zone, e.c12, e.today, 0f, 1f, v.win.fromMs.toDouble(), v.win.toMs.toDouble(), true, e.style)
    val single = v.win.days.size == 1
    return e.lanes.order.filter { (it in e.lanes.on || sh.laneF(it, e.lanes) > 0f) && hit.hasData(it, v, d, k, single) }
}

/** The card body in the redesigned layout: title and arrows, readout, plot, facts, lanes, legend, then the tools. */
// lint: the Modifier parameters are the gestures of the canvases inside, not this composable's own modifier
@SuppressLint("ModifierParameter")
@Composable
internal fun ReadBody(
    s: UiState, shown: HrShown, e: ProEnv, pick: HrPick, title: String, canBack: Boolean, canFwd: Boolean, showOverlay: Boolean,
    geo: ReadGeo, plotTouch: Modifier, laneTouch: Modifier, onStep: (Int) -> Unit, onOverlay: (Boolean) -> Unit, onStyle: () -> Unit,
    swipe: Modifier, first: LocalDate?, lineCol: Color,
) {
    val v = shown.cur
    val c = e.c
    val painter = remember { ReadPainter() }
    Row(Modifier.fillMaxWidth().then(swipe), verticalAlignment = Alignment.CenterVertically) {
        T(title, AirType.titleS, Modifier.weight(1f), maxLines = 2)
        if (pick.range != HrRange.LIVE) {
            IconTarget(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Earlier", if (canBack) c.text else c.divider) { if (canBack) onStep(-1) }
            IconTarget(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Later", if (canFwd) c.text else c.divider) { if (canFwd) onStep(1) }
        }
    }
    ReadStrip(shown, e, lineCol)
    Spacer(Modifier.height(4.dp))
    ReadPlot(shown, e, geo, plotTouch, lineCol, painter)
    FactChips(shown, e)
    ReadLaneRows(shown, e, geo, laneTouch, painter)
    ReadLegend(v, e, lineCol)
    if (showOverlay) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            T("Overlay days", AirType.body, Modifier.weight(1f))
            Switch(
                checked = e.overlay, onCheckedChange = onOverlay,
                colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.surface2, uncheckedBorderColor = c.outline, uncheckedThumbColor = c.outline),
            )
        }
    }
    // Telemetry's own lines sit under the graph (they never push it down); Studio's big live number is the readout now
    if (e.style == HeartStyle.TELEMETRY) { TelemetryDelta(v, e); Sectors(shown, v, e) }
    e.ui?.let { h ->
        if (v != null && v.win.days.size >= 2) ModeChips(h, pick, v.win.days.size)
        DataToolbar(h, v, e.today, first)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        T("Graph style", AirType.body, Modifier.weight(1f))
        StyleChip(e.style, onStyle)
    }
}

/**
 * "Now" (a reading of the last 3 minutes: from Health Connect, or from the band while it is linked), else the minute's
 * time; with its calendar weekday everywhere but on today's own minutes ("Sun 03:59" for the last minute of a Saturday
 * that ends at 04:00, never the day's "Sat").
 */
internal fun readTime(r: HrRead, touched: Boolean, days: List<LocalDate>, today: LocalDate, c12: Clock12, live: Boolean): String {
    // 6.0 C-74: the graph's newest point is a minute's average, the rev counter the newest beat: never both called "Now"
    if (r.now && !touched && (live || r.src != HrSrc.LIVE)) return "This minute"
    val date = Instant.ofEpochMilli(r.atMs).atZone(c12.zone).toLocalDate()
    return if (days.singleOrNull() != today || date != today) Fmt.weekday(date) + " " + c12.hm(r.atMs) else c12.hm(r.atMs)
}

/** The widest time-and-source line this view shows: when it does not fit, the source takes a line of its own. */
internal fun readWidest(v: HrView?, e: ProEnv): String {
    val t = e.today.atTime(23, 58).atZone(e.c12.zone).toInstant().toEpochMilli()
    val day = if (v != null && v.win.days.size >= 2) "Wed " else ""
    return day + e.c12.hm(t) + " · " + HeartRead.srcWords(HrRead(60, null, t, HrSrc.SYNCED, false))
}

/** 1. The readout strip: one row of fixed height above the plot (the same rows whether a minute is touched or not). */
@Composable
internal fun ReadStrip(shown: HrShown, e: ProEnv, lineCol: Color) {
    val v = shown.cur
    val c = e.c
    val words = LocalWords.current
    fun w(x: String) = words?.get(x) ?: x
    val touched = v != null && shown.readT(v) != null
    val r = v?.let { shown.read(it, e.zones) }
    val zoneCol = r?.zone?.takeIf { it in 1..5 }?.let { c.z[it - 1] } ?: lineCol
    val zoneWord = if (r?.bpm != null && e.zones != null) ZONE_WORDS[r.zone ?: 0] else null
    val time = if (r != null && v != null) readTime(r, touched, v.win.days, e.today, e.c12, e.live) else ""
    val src = r?.let { HeartRead.srcWords(it) } ?: if (shown.noSource != null) HEART_NOTHING_YET else "No reading"
    val talk = listOfNotNull(r?.bpm?.let { "$it bpm" }, zoneWord?.let(::w), w(time).takeIf { it.isNotEmpty() }, w(src)).joinToString(", ")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).semantics(mergeDescendants = true) {
            contentDescription = talk
            if (touched) liveRegion = LiveRegionMode.Polite
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(r?.bpm?.toString() ?: "–", AirType.numL, color = if (r?.bpm != null) c.text else c.text2, maxLines = 1)
        Spacer(Modifier.width(4.dp))
        T("bpm", AirType.unit, color = c.text2, maxLines = 1)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            // the zone line keeps its height when there is no zone, so the strip never changes size
            Row(Modifier.graphicsLayer { alpha = if (zoneWord != null) 1f else 0f }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(zoneCol))
                Spacer(Modifier.width(6.dp))
                T(zoneWord ?: ZONE_WORDS[0], AirType.label, maxLines = 1)
            }
            // the time and the source on one line; at large text, where this view's longest line would not fit, the
            // source always takes a line of its own (the strip keeps its height while a finger moves), never cut
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = remember(v?.win?.days?.size, e.c12, words, constraints.maxWidth) {
                    val widest = readWidest(v, e).split(" · ").joinToString(" · ") { w(it) }
                    e.tm.measure(widest, AirType.secondary).size.width > constraints.maxWidth
                }
                if (wide) Column {
                    if (time.isNotEmpty()) T(time, AirType.secondary, color = c.text2, maxLines = 1)
                    T(src, AirType.secondary, color = c.text2, maxLines = 2)
                } else Row {
                    T(time, AirType.secondary, color = c.text2, maxLines = 1)
                    if (time.isNotEmpty()) T(" · ", AirType.secondary, color = c.text2, maxLines = 1)
                    T(src, AirType.secondary, Modifier.weight(1f, fill = false), color = c.text2, maxLines = 2)
                }
            }
        }
    }
}

/** 2. The plot and its x axis, with the now-dot's beat on a layer of its own. */
// lint: the Modifier parameter is the gestures of the canvas inside, not this composable's own modifier; the plot is
// 45 % of the phone's height in dp (the window's size is in px and the same here)
@SuppressLint("ModifierParameter", "ConfigurationScreenWidthHeight")
@Composable
private fun ReadPlot(shown: HrShown, e: ProEnv, geo: ReadGeo, touch: Modifier, lineCol: Color, painter: ReadPainter) {
    val density = LocalDensity.current
    val plotDp = ReadDims.plot(LocalConfiguration.current.screenHeightDp)
    val short = density.fontScale >= 1.25f
    val words = LocalWords.current
    val axisDp = with(density) { e.tm.measure("0", readAx()).size.height.toDp().value } + 12f
    val v = shown.cur
    val talk = v?.let { proTalk(it, e) } ?: "Heart rate graph, loading."
    Box(Modifier.fillMaxWidth().bleed()) {
        Canvas(Modifier.fillMaxWidth().height((ReadDims.PLOT_TOP + plotDp + axisDp).dp).semantics { contentDescription = talk }.then(touch)) {
            painter.plot(this, shown, e, geo, lineCol, plotDp * density.density, short) { words?.get(it) ?: it }
        }
        if (e.live && !e.still && !Lite.on) Canvas(Modifier.matchParentSize().graphicsLayer()) { painter.beat(this, shown, e, lineCol) } // round 5 C-92: Lite
    }
}

/** 3. The facts of the minute read (only those with a value), one line that scrolls sideways when long. */
@Composable
private fun FactChips(shown: HrShown, e: ProEnv) {
    val v = shown.cur
    val t = v?.let { shown.readT(it) ?: HeartRead.latest(it, e.zones)?.atMs }
    val facts = if (v != null && t != null) HeartRead.facts(v.data, t, v.win.days.size == 1) else emptyList()
    if (facts.isEmpty()) {
        // nothing to say about this minute: how to read one (two lines at most at large text)
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
            if (v != null && !v.empty) T("Touch and drag to read any minute", AirType.secondary, color = e.c.text2, maxLines = 2)
        }
        return
    }
    val scroll = rememberScrollState()
    val fadeW = with(LocalDensity.current) { 32.dp.toPx() }
    val bg = e.c.surface
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            // more chips to the right: the row's end fades into the card
            .drawWithContent {
                drawContent()
                if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(bg.copy(alpha = 0f), bg), size.width - fadeW, size.width), Offset(size.width - fadeW, 0f), Size(fadeW, size.height))
            }
            .horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        facts.forEach { f ->
            Box(Modifier.clip(Radius.full).background(e.c.surface2).padding(horizontal = 10.dp, vertical = 6.dp)) { T(f, AirType.secondary, color = e.c.text, maxLines = 1) }
        }
    }
}

/** 4. The lanes, each with its label above it, full width; none when no lane has data. */
// lint: the Modifier parameters are the gestures of the canvases inside, not this composable's own modifier
@SuppressLint("ModifierParameter")
@Composable
private fun ReadLaneRows(shown: HrShown, e: ProEnv, geo: ReadGeo, touch: Modifier, painter: ReadPainter) {
    val v = shown.cur ?: return
    val density = LocalDensity.current
    val words = LocalWords.current
    val rows = readLanes(shown, v, e, painter.lanes, density.density)
    if (rows.isEmpty()) return
    val labDp = with(density) { e.tm.measure("Steps", AirType.secondary).size.height.toDp().value }
    val rowDp = labDp + ReadDims.LABEL_GAP + ReadDims.LANE_BODY + ReadDims.LANE_GAP
    Canvas(
        Modifier.fillMaxWidth().bleed().layout { m, cons ->
            // the height follows a lane switching on or off: read in the layout phase only
            // within the parent's limits: a size past them is centred by the parent and the lanes ride up over the row above
            val h = cons.constrainHeight((rows.sumOf { shown.laneF(it, e.lanes).toDouble() }.toFloat() * rowDp * density.density).roundToInt())
            val pl = m.measure(cons.copy(minHeight = h, maxHeight = h))
            layout(pl.width, h) { pl.place(0, 0) }
        }.semantics { contentDescription = laneTalk(v, e) }.then(touch),
    ) {
        painter.lanes(this, shown, e, geo, rows, labDp * density.density) { words?.get(it) ?: it }
    }
}

/** The legend: one line (the source key is in the Layers sheet). */
@Composable
private fun ReadLegend(v: HrView?, e: ProEnv, lineCol: Color) {
    val c = e.c
    val us = v?.pro?.usual ?: v?.usual
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendItem(when {
            v == null || v.win.days.size != 1 -> "Heart rate"
            v.win.days.first() == e.today -> "Today"
            else -> Fmt.weekday(v.win.days.first())
        }, 0, lineCol)
        if (e.style == HeartStyle.TELEMETRY && v?.win?.days?.size == 1 && us?.ghost != null) LegendItem("Usual " + us.name.removePrefix("usual "), 1, c.seriesPrev)
        if (us != null && v?.pick?.range != HrRange.LIVE) LegendItem("Your usual", 2, c.usualBand)
        v?.data?.compare?.let { cm -> LegendItem(cm.label.replaceFirstChar { it.uppercase() }, 1, c.seriesPrev) }
    }
}

/**
 * The share picture of the redesigned graph: the title, the plot (240 dp) with its x axis and the lanes in view, [w] px
 * wide (the plot canvas's width), English words, on the card's colour.
 */
internal fun readPng(sh: HrShown, e: ProEnv, w: Int, density: androidx.compose.ui.unit.Density, title: String, lineCol: Color): ByteArray? {
    val v = sh.cur ?: return null
    if (w <= 0) return null
    val dp = density.density
    val painter = ReadPainter()
    val pad = (16f * dp).roundToInt()
    val t = e.tm.measure(title, AirType.titleS)
    val plotH = 240f * dp
    val plotCanvas = (ReadDims.PLOT_TOP * dp + plotH + e.tm.measure("0", readAx()).size.height + 12f * dp).roundToInt()
    val rows = readLanes(sh, v, e, painter.lanes, dp)
    val labH = e.tm.measure("Steps", AirType.secondary).size.height.toFloat()
    val lanesH = (rows.size * (labH + (ReadDims.LABEL_GAP + ReadDims.LANE_BODY + ReadDims.LANE_GAP) * dp)).roundToInt()
    val top = pad + t.size.height + pad / 2
    val bmp = androidx.compose.ui.graphics.ImageBitmap(w + 2 * pad, top + plotCanvas + lanesH + pad)
    val cv = androidx.compose.ui.graphics.Canvas(bmp)
    val scope = androidx.compose.ui.graphics.drawscope.CanvasDrawScope()
    val ld = androidx.compose.ui.unit.LayoutDirection.Ltr
    val geo = ReadGeo()
    scope.draw(density, ld, cv, Size(bmp.width.toFloat(), bmp.height.toFloat())) {
        drawRect(e.c.surface)
        drawText(t, e.c.text, Offset(pad.toFloat(), pad.toFloat()))
    }
    cv.save()
    cv.translate(pad.toFloat(), top.toFloat())
    scope.draw(density, ld, cv, Size(w.toFloat(), plotCanvas.toFloat())) { painter.plot(this, sh, e, geo, lineCol, plotH, density.fontScale >= 1.25f) { it } }
    cv.translate(0f, plotCanvas.toFloat())
    if (lanesH > 0) scope.draw(density, ld, cv, Size(w.toFloat(), lanesH.toFloat())) { painter.lanes(this, sh, e, geo, rows, labH) { it } }
    cv.restore()
    val out = java.io.ByteArrayOutputStream()
    return if (bmp.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
}

// ======================================================================================================== the painter

internal class ReadPainter {
    val lanes = LanePainter()
    private val cols = HeartRead.Cols()
    private val zp = Array(6) { Path() }
    private val zEnd = IntArray(6)
    private val band = Path()
    private val fill = Path()
    private val ghost = Path()
    private var env = FloatArray(0)
    private val one = FloatArray(1)
    private val taken = ArrayList<Rect>()

    private val AX: TextStyle get() = readAx()

    /** The plot's side margins: half an end label (so 0 and 24, or a day's name, sit centred under the range's ends). */
    private fun inset(e: ProEnv, short: Boolean, multi: Boolean, dp: Float): Float =
        max(e.tm.measure(if (short) "24" else "00:00", AX).size.width, if (multi) e.tm.measure("Wed", AX).size.width else 0) / 2f + 2f * dp

    /** Labelled x ticks are at least this far apart (dp): a day shows 0 6 12 18 24 on a phone. */
    private val PITCH = 48f

    private fun dom(sh: HrShown, v: HrView): Pair<Double, Double> {
        val f = v.win.fromMs.toDouble(); val sp = v.win.spanMs.toDouble()
        return (f + sh.v0 * sp) to (f + sh.v1 * sp)
    }

    private fun lineW(st: HeartStyle): Float = when (st) { HeartStyle.FLIGHT -> 1.5f; HeartStyle.BROADCAST, HeartStyle.STUDIO -> 2f; else -> 1.75f }

    /** The live dot's pulse (the only part that redraws on a beat). */
    fun beat(ds: DrawScope, sh: HrShown, e: ProEnv, lineCol: Color) = with(ds) {
        val x = sh.dotX
        if (x.isNaN() || !e.live || e.still || sh.scrubA > 0f) return@with
        if (e.beats.ages(sh.beatT, one) != 1) return@with
        val rr = e.beats.rr(sh.beatT)
        if (rr <= 0f) return@with
        val p = one[0] / min(0.4f * rr, 0.3f)
        if (p !in 0f..1f) return@with
        val s = if (p < 0.3f) 1f + 0.25f * Motion.decelerate.transform(p / 0.3f) else 1f + 0.25f * (1f - Motion.standard.transform((p - 0.3f) / 0.7f))
        drawCircle(e.c.surface, 7f * density * s, Offset(x, sh.dotY))
        drawCircle(e.c.live, 5f * density * s, Offset(x, sh.dotY))
    }

    /** The plot and the x axis under it ([plotH] px tall). [w] = a word in the app's language. */
    fun plot(ds: DrawScope, sh: HrShown, e: ProEnv, g: ReadGeo, lineCol: Color, plotH: Float, short: Boolean, w: (String) -> String) = with(ds) {
        val v = sh.cur ?: return@with
        val c = e.c
        val tm = e.tm
        val st = e.style
        val dp = density
        val zones = e.zones
        val zone = e.c12.zone
        val inset = inset(e, short, v.win.days.size >= 2, dp)
        val plotL = inset
        val plotR = size.width - inset
        val plotT = ReadDims.PLOT_TOP * dp
        val plotB = plotT + plotH
        g.plotL = plotL; g.plotR = plotR; g.plotB = plotB
        val W = plotR - plotL
        if (W <= 2f) return@with
        val (d0, d1) = dom(sh, v)
        fun x(t: Double) = (plotL + (t - d0) / (d1 - d0) * W).toFloat()
        val ax = HeartRead.yAxis(v.stats.low?.toFloat(), v.stats.high?.toFloat())
        val yr = (ax.hi - ax.lo).toFloat()
        fun y(b: Float) = plotB - (b - ax.lo) / yr * (plotB - plotT)
        val a = if (sh.prev != null) Motion.decelerate.transform(sh.change.coerceIn(0f, 1f)) else 1f
        val open = if (e.still) 1e9f else sh.penT
        val pen = Motion.decelerate.transform((open / 600f).coerceIn(0f, 1f))
        val us = v.pro?.usual ?: v.usual
        val multi = v.win.days.size >= 2
        val lk = LaneCtx(c, tm, dp, zone, e.c12, e.today, plotL, plotR, d0, d1, true, st)

        // ---- Studio: zone tints behind everything
        if (st == HeartStyle.STUDIO && zones != null) for (z in 1..5) {
            val lo = max(zones.bounds[z - 1].toFloat(), ax.lo.toFloat())
            val hi = min(if (z < 5) zones.bounds[z].toFloat() else ax.hi.toFloat(), ax.hi.toFloat())
            if (hi <= lo) continue
            drawRect(c.z[z - 1].copy(alpha = ((if (c.dark) 0.05f else 0.045f) * z * a).coerceAtMost(1f)), Offset(plotL, y(hi)), Size(W, y(lo) - y(hi)))
        }

        // ---- your usual: a soft band, per day of the range (a time-of-day profile)
        if (us != null && v.pick.range != HrRange.LIVE && v.win.days.size <= 7) clipRect(plotL, plotT, plotR, plotB) {
            v.win.days.forEach { d ->
                val s0 = DayClock.startMs(d, zone, v.win.endMin).toDouble()
                val len = DayClock.minutesIn(d, zone, v.win.endMin) * 60_000.0
                if (x(s0 + len) < plotL || x(s0) > plotR) return@forEach
                fun bx(m: Double): Float = x(s0 + m * 60_000.0)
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
                    drawPath(band, c.usualBand.copy(alpha = a))
                    h = j
                }
            }
        }

        // ---- gridlines at round bpm (Flight: dashed)
        val dash = if (st == HeartStyle.FLIGHT) PathEffect.dashPathEffect(floatArrayOf(3f * dp, 3f * dp)) else null
        for (b in ax.lines) {
            val yy = y(b.toFloat()).roundToInt() + 0.5f
            drawLine(c.grid, Offset(plotL, yy), Offset(plotR, yy), 1f * dp, pathEffect = dash)
        }
        // ---- true hours: a faint line at each labelled tick; the start of each day of a range of several
        val ticks = HeartRead.xTicks(d0, d1, plotL, plotR, size.width, zone, short, multi, 8f * dp, PITCH * dp) { tm.measure(it, AX).size.width.toFloat() }
        for (t in ticks) if (t.label != null && t.x > plotL + 1f && t.x < plotR - 1f) drawLine(c.grid.copy(alpha = 0.6f), Offset(t.x, plotT), Offset(t.x, plotB), 1f * dp)
        if (multi) for (d in v.win.days.drop(1)) {
            val xm = x(DayClock.startMs(d, zone, v.win.endMin).toDouble())
            if (xm > plotL && xm < plotR) drawLine(c.outline.copy(alpha = 0.5f), Offset(xm, plotT), Offset(xm, plotB), 1f * dp)
        }

        // ---- zone lines, dashed in the zone's colour
        if (zones != null) for (z in 1..5) {
            val b = zones.bounds[z - 1]
            if (b <= ax.lo || b >= ax.hi) continue
            val yy = y(b.toFloat())
            drawLine(c.z[z - 1].copy(alpha = 0.85f * a), Offset(plotL, yy), Offset(plotR, yy), 1f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f * dp, 4f * dp)))
        }

        // ---- the rest of today: dimmed after the now line
        val nowX = if (v.win.toMs > v.nowMs && v.nowMs > d0 && v.nowMs < d1) x(v.nowMs.toDouble()).takeIf { it < plotR - 2f * dp } else null
        if (nowX != null) drawRect(c.surface.copy(alpha = 0.6f), Offset(nowX, plotT), Size(plotR - nowX, plotB - plotT))

        // ---- the line: per pixel column, the minutes' mean; the lowest-to-highest band behind; gaps over 10 min open
        val n = max(1, W.toInt())
        // the line stays one across holes up to 10 minutes (the 3-minute chip's seconds: 15 s, its own gap)
        cols.build(v.min, d0, d1, n, if (v.min.stepMs < 60_000L) 15_000L else HeartRead.LINE_GAP_MS)
        val colW = W / n
        fun cx(i: Int) = plotL + (i + 0.5f) * colW
        val lw = lineW(st) * dp
        clipRect(plotL - lw, plotT, plotL + W * pen + lw, plotB) {
            // runs of joined columns: [s, e] (empty columns inside a run are skipped)
            var i = 0
            band.reset(); fill.reset()
            while (i < n) {
                if (cols.mean[i].isNaN()) { i++; continue }
                var j = i
                var k = i + 1
                while (k < n) {
                    if (cols.mean[k].isNaN()) { k++; continue }
                    if (!cols.join[k]) break
                    j = k; k++
                }
                // band: highs left to right, lows back
                var first = true
                for (q in i..j) { if (cols.mean[q].isNaN()) continue; if (first) { band.moveTo(cx(q), y(cols.hi[q])); first = false } else band.lineTo(cx(q), y(cols.hi[q])) }
                for (q in j downTo i) { if (cols.mean[q].isNaN()) continue; band.lineTo(cx(q), y(cols.lo[q])) }
                band.close()
                if (st == HeartStyle.BROADCAST || st == HeartStyle.STUDIO) {
                    fill.moveTo(cx(i), plotB)
                    for (q in i..j) if (!cols.mean[q].isNaN()) fill.lineTo(cx(q), y(cols.mean[q]))
                    fill.lineTo(cx(j), plotB); fill.close()
                }
                i = j + 1
            }
            drawPath(band, lineCol.copy(alpha = (if (c.dark) 0.22f else 0.16f) * a))
            if (st == HeartStyle.BROADCAST || st == HeartStyle.STUDIO) drawPath(fill, Brush.verticalGradient(listOf(lineCol.copy(alpha = 0.18f * a), lineCol.copy(alpha = 0f)), plotT, plotB))

            // Telemetry: your usual weekday's 5-minute medians, dashed
            if (st == HeartStyle.TELEMETRY && us?.ghost != null && v.win.days.size <= 7) {
                ghost.reset()
                v.win.days.forEach { d ->
                    val s0 = DayClock.startMs(d, zone, v.win.endMin).toDouble()
                    var on = false
                    for (b in us.ghost.indices) {
                        val gv = us.ghost[b]
                        if (gv.isNaN()) { on = false; continue }
                        val gx = x(s0 + (b * 5 + 2.5) * 60_000.0)
                        if (!on) { ghost.moveTo(gx, y(gv)); on = true } else ghost.lineTo(gx, y(gv))
                    }
                }
                drawPath(ghost, c.seriesPrev.copy(alpha = a), style = Stroke(1.5f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f * dp, 4f * dp))))
            }
            // the compare day (Compare with)
            v.data?.compare?.let { cm ->
                if (env.size < n * HrEnvelope.W) env = FloatArray(n * HrEnvelope.W)
                lanes.compare(this, cm, lk, ::y, plotT, plotB, env, sh.cmpK, a)
            }

            // the line, each segment in the colour of the zone its higher end is in
            for (p in zp) p.reset()
            java.util.Arrays.fill(zEnd, -1)
            var prev = -1
            for (q in 0 until n) {
                val m = cols.mean[q]
                if (m.isNaN()) continue
                if (prev >= 0 && cols.join[q]) {
                    val z = zones?.zoneOf(max(m, cols.mean[prev]).roundToInt())?.coerceIn(0, 5) ?: 0
                    if (zEnd[z] != prev) zp[z].moveTo(cx(prev), y(cols.mean[prev]))
                    zp[z].lineTo(cx(q), y(m))
                    zEnd[z] = q
                } else {
                    // a lone column (nothing joins it on either side): a dot
                    var nx = q + 1
                    while (nx < n && cols.mean[nx].isNaN()) nx++
                    if (nx >= n || !cols.join[nx]) {
                        val z = zones?.zoneOf(m.roundToInt())?.coerceIn(0, 5) ?: 0
                        drawCircle(if (z == 0) lineCol.copy(alpha = a) else c.z[z - 1].copy(alpha = a), lw * 0.75f, Offset(cx(q), y(m)))
                    }
                }
                prev = q
            }
            val stroke = Stroke(lw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            for (z in 0..5) drawPath(zp[z], if (z == 0) lineCol.copy(alpha = a) else c.z[z - 1].copy(alpha = a), style = stroke)
        }

        // the note marks sit on the plot's floor (12 dp squares, 4 dp up): words and labels keep off them
        val noteR = v.data?.notes.orEmpty().map { lk.x(it.atMs.toDouble()) }.filter { it in plotL..plotR }
            .map { Rect(it - 8f * dp, plotB - 18f * dp, it + 8f * dp, plotB - 2f * dp) }

        // ---- a gap of more than 10 minutes says why, when it is wide enough (over the note marks when they are under it)
        for (gp in v.gaps) {
            if (gp.toMs - gp.fromMs <= HeartRead.LINE_GAP_MS) continue
            val xa = max(x(gp.fromMs.toDouble()), plotL); val xb = min(x(gp.toMs.toDouble()), plotR)
            val lab = tm.measure(w(gp.why.words), AX)
            if (xb - xa < lab.size.width + 12f * dp) continue
            val lx = (xa + xb) / 2f - lab.size.width / 2f
            var top = plotB - lab.size.height - 6f * dp
            if (noteR.any { it.overlaps(Rect(lx, top, lx + lab.size.width, top + lab.size.height)) }) top = plotB - 20f * dp - lab.size.height
            drawText(lab, c.text2, Offset(lx, top), alpha = a)
        }

        // ---- notes (a long press saved them)
        v.data?.notes?.let { lanes.notes(this, it, lk, plotB, { 1f }, a) }

        // ---- the now line (under the labels: their backing covers it)
        if (nowX != null) drawLine(c.text2, Offset(nowX, plotT), Offset(nowX, plotB), 1f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * dp, 3f * dp)))

        // ---- labels on the plot's edge: zone names first (under their line, else over it), then the bpm of each
        // gridline; each at the right edge, else the left, never over the line, the now-dot, a note or another label (else left
        // out; a zone name then sits on its backing)
        taken.clear()
        val lh = tm.measure("0", AX).size.height.toFloat()
        val padX = 4f * dp
        val last = HeartRead.latest(v, zones)
        if (last != null && last.now) {
            val lx = x(last.atMs + v.min.stepMs / 2.0); val ly = y(last.bpm!!.toFloat())
            taken += Rect(lx - 9f * dp, ly - 9f * dp, lx + 9f * dp, ly + 9f * dp)
        }
        taken += noteR
        /**
         * True when the line or its band passes through [r] (the columns under it, 2 dp of air), the steep stroke
         * joining a column to the one before it too.
         */
        fun onLine(r: Rect): Boolean {
            val c0 = max(0, ((r.left - plotL) / colW).toInt() - 1)
            val c1 = min(n - 1, ((r.right - plotL) / colW).toInt() + 1)
            var p = -1
            for (q in c0 - 1 downTo max(0, c0 - 4)) if (!cols.mean[q].isNaN()) { p = q; break }
            for (q in c0..c1) {
                val m = cols.mean[q]
                if (m.isNaN()) continue
                var top = y(cols.hi[q]); var bot = y(cols.lo[q])
                if (p >= 0 && cols.join[q]) { top = min(top, y(max(m, cols.mean[p]))); bot = max(bot, y(min(m, cols.mean[p]))) }
                if (top <= r.bottom + 2f * dp && bot >= r.top - 2f * dp) return true
                p = q
            }
            return false
        }
        fun place(text: String, yy: Float, below: Boolean, edges: List<Boolean> = listOf(true, false), keep: Boolean = true, overLine: Boolean = false): Rect? {
            val wl = tm.measure(text, AX).size.width + 2f * padX
            for (right in edges) for (side in if (below) listOf(true, false) else listOf(false, true)) {
                val top = if (side) yy + 2f * dp else yy - 2f * dp - lh
                val l = if (right) plotR - padX - wl else plotL + padX
                val rect = Rect(l, top, l + wl, top + lh)
                if (rect.top < plotT || rect.bottom > plotB) continue
                if (taken.any { it.overlaps(rect) } || (!overLine && onLine(rect))) continue
                if (keep) taken += rect
                return rect
            }
            return null
        }
        if (zones != null) for (z in 1..5) {
            val b = zones.bounds[z - 1]
            if (b <= ax.lo || b >= ax.hi) continue
            // 6.0 row 3 (P-34): the line says where a zone starts; zone 5 is never "Max 172" (it read as their maximum)
            // round 4 P-67: number and name, as every page names a zone ("Zone 4 · Threshold from 160")
            val text = "Zone $z · " + w(ZONE_WORDS[z]) + " from " + b
            // a zone line keeps its name: where the line fills both edges (30 days), on its backing at the oldest edge
            val rect = place(text, y(b.toFloat()), true) ?: place(text, y(b.toFloat()), true, listOf(false, true), overLine = true) ?: continue
            drawRoundRect(c.surface.copy(alpha = 0.88f), rect.topLeft, rect.size, CornerRadius(4f * dp))
            drawText(tm.measure(text, AX), c.text, Offset(rect.left + padX, rect.top))
            drawLine(c.z[z - 1], Offset(rect.left + 1f * dp, rect.top + 2f * dp), Offset(rect.left + 1f * dp, rect.bottom - 2f * dp), 2f * dp)
        }
        // the bpm labels keep to one edge: the right, unless the left holds more of them
        val onRight = ax.lines.count { place("$it", y(it.toFloat()), false, listOf(true), keep = false) != null }
        val onLeft = ax.lines.count { place("$it", y(it.toFloat()), false, listOf(false), keep = false) != null }
        val yEdge = listOf(onRight >= onLeft)
        for (b in ax.lines) {
            val text = "$b"
            val rect = place(text, y(b.toFloat()), false, yEdge) ?: continue
            drawRoundRect(c.surface.copy(alpha = 0.88f), rect.topLeft, rect.size, CornerRadius(4f * dp))
            drawText(tm.measure(text, AX), c.text2, Offset(rect.left + padX, rect.top))
        }

        // ---- the now-dot at the newest reading (the beat layer pulses it)
        if (last != null && last.now && pen >= 1f) {
            val lx = x(last.atMs + v.min.stepMs / 2.0); val ly = y(last.bpm!!.toFloat())
            if (lx in plotL..plotR) {
                drawCircle(c.surface, 7f * dp, Offset(lx, ly))
                drawCircle(if (e.live) c.live else lineCol, 5f * dp, Offset(lx, ly))
                sh.dotX = lx; sh.dotY = ly
            } else sh.dotX = Float.NaN
        } else sh.dotX = Float.NaN

        // ---- the minute under the finger: a guide and a dot, no box (the readout above says it)
        sh.readT(v)?.let { t ->
            val sa = sh.scrubA
            val xs = x(t.toDouble()).coerceIn(plotL, plotR)
            drawLine(c.text.copy(alpha = 0.6f * sa), Offset(xs, plotT), Offset(xs, plotB), 1.5f * dp)
            val r = HeartRead.at(v, t, zones)
            r.bpm?.let { b ->
                val px = x(r.atMs + v.min.stepMs / 2.0).coerceIn(plotL, plotR); val py = y(b.toFloat())
                val zc = r.zone?.takeIf { it in 1..5 }?.let { c.z[it - 1] } ?: lineCol
                drawCircle(c.surface.copy(alpha = sa), 8f * dp, Offset(px, py))
                drawCircle(zc.copy(alpha = sa), 6f * dp, Offset(px, py))
            }
        }

        // ---- the x axis: a mark at each tick, its label centred under it (the rest of today dimmed)
        drawLine(c.outline.copy(alpha = 0.6f), Offset(plotL, plotB), Offset(plotR, plotB), 1f * dp)
        for (t in ticks) {
            drawLine(c.outline, Offset(t.x, plotB), Offset(t.x, plotB + 4f * dp), 1f * dp)
            val lab = t.label ?: continue
            val l = tm.measure(lab, AX)
            val dim = nowX != null && t.ms > v.nowMs
            drawText(l, c.text2, Offset(t.x - l.size.width / 2f, plotB + 6f * dp), alpha = if (dim) 0.45f else 1f)
        }

        // ---- nothing in this range: say so
        if (v.empty && open > 200f) {
            val words = sh.noSource ?: if (v.pick.range == HrRange.LIVE) "Waiting for the band's readings" else if (v.win.toMs > v.nowMs) "No heart rate in this range yet" else "No heart rate in this range" // round 4 C-99: no "yet" for a range that is over
            emptyWords(tm, w(words), AX, plotL, W, (plotT + plotB) / 2f, c.surface, c.text2)
        }
    }

    /** The lanes ([rows], each [labH] px of label above its marks), the now line and the finger's guide through them. */
    fun lanes(ds: DrawScope, sh: HrShown, e: ProEnv, g: ReadGeo, rows: List<Lane>, labH: Float, w: (String) -> String) = with(ds) {
        val v = sh.cur ?: return@with
        val data = v.data ?: return@with
        val c = e.c
        val dp = density
        // the plot's margins (the plot's canvas has the same width; read again so the first frame needs no plot)
        val plotL = if (g.plotR > g.plotL + 1f) g.plotL else 2f * dp
        val plotR = if (g.plotR > g.plotL + 1f) g.plotR else size.width - 2f * dp
        val (d0, d1) = dom(sh, v)
        val lk = LaneCtx(c, e.tm, dp, e.c12.zone, e.c12, e.today, plotL, plotR, d0, d1, true, e.style)
        val open = if (e.still) 1e9f else sh.penT
        val pen = Motion.decelerate.transform((open / 600f).coerceIn(0f, 1f))
        fun x(t: Double) = (plotL + (t - d0) / (d1 - d0) * (plotR - plotL)).toFloat()
        var y = 0f
        for (l in rows) {
            val f = sh.laneF(l, e.lanes).coerceIn(0f, 1f)
            val h = (labH + (ReadDims.LABEL_GAP + ReadDims.LANE_BODY + ReadDims.LANE_GAP) * dp) * f
            if (h < 0.5f) continue
            clipRect(0f, y, size.width, y + h) {
                drawText(e.tm.measure(w(l.label), AirType.secondary), c.text2, Offset(plotL, y), alpha = f)
                val t = y + labH + ReadDims.LABEL_GAP * dp
                clipRect(0f, t - 1f, plotL + (plotR - plotL) * pen + 1f, t + ReadDims.LANE_BODY * dp + 1f) {
                    lanes.body(this, l, data, lk, t, t + ReadDims.LANE_BODY * dp, f)
                }
            }
            y += h
        }
        if (v.win.toMs > v.nowMs && v.nowMs > d0 && v.nowMs < d1) {
            val xn = x(v.nowMs.toDouble())
            if (xn < plotR - 2f * dp) {
                drawRect(c.surface.copy(alpha = 0.6f), Offset(xn, 0f), Size(plotR - xn, size.height))
                drawLine(c.text2, Offset(xn, 0f), Offset(xn, size.height), 1f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * dp, 3f * dp)))
            }
        }
        sh.readT(v)?.let { t ->
            val xs = x(t.toDouble()).coerceIn(plotL, plotR)
            drawLine(c.text.copy(alpha = 0.6f * sh.scrubA), Offset(xs, 0f), Offset(xs, size.height), 1.5f * dp)
        }
    }
}
