package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ViewDay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Air Live 4.13 fork A (V5 one day, every lane): the row on Today's heart, the section on Go to a day and the screen
// "x413:lanes" (today), "x413:lanes/<date>" (that day) or "x413:lanes/<date>/<HH:MM>" (that day with the minute touched).
// The lanes draw in one pass from a plan worked out once per day and width (paths, bins, text); the touched minute is
// read in the draw phase.

// round 6 C-150: EveryLaneRow (the old Heart now row) is gone: nothing drew it; Go to a day keeps its section below.

/** Trends > Go to a day (ClearTrends.kt TrDayScreen), right after Calendar: the day shown on every lane. */
@Composable
fun EveryLaneDaySection(s: UiState) {
    val nav = LocalNav.current
    val date = s.hist.viewDay ?: LaneMath.dayOf(LocalClock.current.millis(), heartZone, DayClock.endMin)
    LaneWant(date)
    val day = s.out.lanes.days[date]
    val open = { nav.open(X413.ROUTE + "lanes/" + date) }
    Section("The day on every lane") {
        if (day != null) {
            Panel(Modifier.clickable(onClickLabel = "Open the day on every lane", role = Role.Button, onClick = open), PaddingValues(12.dp)) {
                LanesChart(day, remember { mutableStateOf<Int?>(null) }, null, compact = true)
                Spacer(Modifier.height(8.dp))
                Note("${day.withData} of 8 lanes have data that day")
            }
            Spacer(Modifier.height(8.dp))
        }
        RowGroup {
            ListRow("Open this day on every lane", "Touch any minute to read every lane at it", Icons.Rounded.ViewDay, chevron = true, onClick = open)
        }
    }
}

/** Asks the part to read [date] while this composable shows it. */
@Composable
private fun LaneWant(date: LocalDate) {
    val a = LocalActs.current
    DisposableEffect(date) {
        a.out(OutCmd.Lanes(LanesCmd.Want(date)))
        onDispose { a.out(OutCmd.Lanes(LanesCmd.Leave(date))) }
    }
}

/** The screen's (i): what the lanes are and where each comes from. */
internal fun lanesInfo(endMin: Int): InfoText = InfoText(
    what = "A day as stacked lanes on one time axis: sleep stages, heart rate, steps, activity, place, phone use, meetings and your taps. Touch any minute to read every lane at it.",
    how = "Each lane shows what Air Live already keeps for the day, ${LaneMath.windowWords(endMin)}. Sleep: your band's stages of the night " +
        "that ended that morning and the one that started that evening (awake, REM, core, deep; a night shared without stages as one bar). " +
        "Heart: your band's minutes, live and synced; a hole of 1 or 2 minutes is joined, 3 or more stays open. Steps: your band's per " +
        "minute, drawn as bars of several minutes; today the phone's after the band's newest synced minute, lighter. Activity: your band's " +
        "workouts, your recorded routes and your circuits, with their names. Place: your trail's stays at your saved places, moving between " +
        "two stays. Phone: the screen turning on and off (Usage access). Meetings: your calendar's busy times. Taps: your quick-log taps " +
        "and notes; the readout names those within ${LaneMath.NEAR} minutes of the minute you touch.",
    from = "Your band (through Health Connect and the live link), this phone's trail, screen events and calendar, and what you logged. " +
        "Read on this phone; nothing is sent.",
    good = "A lane with nothing kept says so in its row: an empty row never means zero. Meetings show their times only (titles are not " +
        "read); phone use is the screen on or off, never which apps.",
)

/** "x413:lanes..." */
@Composable
fun LanesScreen(id: String, s: UiState) {
    val clock = LocalClock.current
    val zone = heartZone
    val end = DayClock.endMin
    val parts = id.split('/')
    val today = LaneMath.dayOf(clock.millis(), zone, end)
    val asked = parts.getOrNull(1)?.let { try { LocalDate.parse(it) } catch (_: Exception) { null } }
    val first = asked ?: s.hist.past?.date ?: today
    var shown by rememberSaveable(id) { mutableStateOf(first.toString()) }
    val date = try { LocalDate.parse(shown) } catch (_: Exception) { first }
    val askedMin = parts.getOrNull(2)?.split(':')?.takeIf { it.size == 2 }?.let { (h, m) -> h.toIntOrNull()?.let { hh -> m.toIntOrNull()?.let { mm -> hh * 60 + mm } } }
    val sel = rememberSaveable(shown) {
        mutableStateOf(if (date == first && askedMin != null) LaneMath.minuteOfClock(date, zone, end, askedMin) else null)
    }
    LaneWant(date)
    val day = s.out.lanes.days[date]
    val oldest = s.hist.store.first
    DetailScreen("One day, every lane", lanesInfo(end)) {
        LaneDayStepper(
            Fmt.date(date, today) + if (date == today) " · today" else "",
            earlier = if (oldest == null || date.isAfter(oldest)) ({ shown = date.minusDays(1).toString() }) else null,
            later = if (date.isBefore(today)) ({ shown = date.plusDays(1).toString() }) else null,
        )
        if (day == null) {
            EmptyBlock("Reading this day's lanes from what Air Live keeps on this phone.")
            return@DetailScreen
        }
        Panel(padding = PaddingValues(12.dp)) {
            LanesChart(day, sel, { sel.value = it }, compact = false)
            Spacer(Modifier.height(12.dp))
            if (day.row(LaneId.SLEEP).spans.isNotEmpty()) {
                Legend(listOf(air.awake to "Awake", air.rem to "REM", air.core to "Core", air.deep to "Deep"))
                Spacer(Modifier.height(8.dp))
            }
            Note(
                "Sleep rows, top to bottom: awake, REM, core, deep. Activity: filled = a band workout, outlined = a recorded route, " +
                    "amber = a circuit. Place: a bar = a stay, a dashed line = moving. Taps: a line each; a dot on top = a note." +
                    if (day.today) " Shaded: later than now." else "",
            )
        }
        LaneButtons(day, sel)
        LaneReadout(day, sel)
        LaneAccess(day)
        Note("Read on this phone from what Air Live already keeps; nothing is sent. The day runs ${LaneMath.windowWords(day.endMin)}.")
    }
}

/** Earlier and later day arrows around the day shown. */
@Composable
private fun LaneDayStepper(text: String, earlier: (() -> Unit)?, later: (() -> Unit)?) {
    RowGroup {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (earlier != null) IconTarget(Icons.Rounded.ChevronLeft, "Earlier day", onClick = earlier) else Spacer(Modifier.size(48.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
                Note("Day shown")
                T(text, AirType.bodyStrong)
            }
            if (later != null) IconTarget(Icons.Rounded.ChevronRight, "Later day", onClick = later) else Spacer(Modifier.size(48.dp))
        }
    }
}

/** Move the touched minute without dragging (TalkBack, or a finger too wide for one minute). */
@Composable
private fun LaneButtons(d: LaneDay, sel: MutableState<Int?>) {
    fun move(by: Int) {
        val cur = sel.value
        val base = if (d.today) max(0, d.upTo - 1) else d.minutes / 2
        sel.value = if (cur == null) base else (cur + by).coerceIn(0, d.minutes - 1)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton("15 min earlier", Icons.Rounded.ChevronLeft) { move(-15) }
        OutlinedButton("15 min later", Icons.Rounded.ChevronRight) { move(15) }
        if (sel.value != null) TextButton("Whole day") { sel.value = null }
    }
}

/** Every lane at the touched minute, or the whole day per lane with nothing touched. */
@Composable
internal fun LaneReadout(d: LaneDay, sel: State<Int?>) {
    val m = sel.value
    Panel {
        if (m == null) {
            T("The day at a glance", AirType.titleS, Modifier.semantics { heading() })
            Spacer(Modifier.height(4.dp))
            Note("Touch or drag across the lanes to read every lane at one minute, or move 15 minutes at a time with the buttons.")
            Spacer(Modifier.height(8.dp))
            LaneValueRows(LaneMath.summary(d).map { Triple(it.first, it.second, d.row(it.first).let { r -> r.has && r.words == null }) })
        } else {
            val r = LaneMath.read(d, m)
            T(r.clock, AirType.numL, Modifier.semantics { liveRegion = LiveRegionMode.Polite; contentDescription = r.line })
            Spacer(Modifier.height(4.dp))
            LaneValueRows(r.items)
        }
    }
}

@Composable
private fun LaneValueRows(items: List<Triple<LaneId, String, Boolean>>) {
    val big = LocalDensity.current.fontScale > 1.5f
    items.forEachIndexed { i, (id, v, has) ->
        if (i > 0) Divider(0.dp)
        val col = if (has) air.text else air.text2
        val st = if (has) AirType.bodyStrong else AirType.body
        if (big) Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) {}) {
            T(id.label, AirType.secondary, color = air.text2)
            T(v, st, color = col)
        } else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 8.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            T(id.label, AirType.secondary, Modifier.weight(0.3f), air.text2)
            Spacer(Modifier.width(12.dp))
            T(v, st, Modifier.weight(0.7f), col)
        }
    }
}

/** The existing turn-on routes of the lanes that wait for an access (never asked for by itself). */
@Composable
private fun LaneAccess(d: LaneDay) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val rows = listOfNotNull(
        if (d.row(LaneId.PHONE).none == LaneMath.NEEDS_USAGE) Triple("Phone use needs Usage access", "The screen on or off only, never which apps", { a.phone(PhoneCmd.AskUsage) }) else null,
        if (d.row(LaneId.MEETINGS).none == LaneMath.NO_CALENDAR) Triple("Meetings need your calendar", "Start and end times only; titles are not read", { a.phone(PhoneCmd.AskCalendar) }) else null,
        if (d.row(LaneId.PLACE).none == LaneMath.PLACES_OFF) Triple("Places is off", "Turn on the trail in Places to see where you were", { nav.open("places") }) else null,
    )
    if (rows.isEmpty()) return
    RowGroup {
        rows.forEachIndexed { i, (t, sub, go) ->
            if (i > 0) Divider()
            ListRow(t, sub, chevron = true, onClick = go)
        }
    }
}

// ---------------------------------------------------------------- the chart

/** One lane's place on the canvas: [t]..[b] the marks, its label (left of the plot or above the lane) and its words. */
private class LaneBox(
    val id: LaneId, val t: Float, val b: Float,
    val label: TextLayoutResult, val lx: Float, val ly: Float,
    val sub: TextLayoutResult?, val sx: Float, val sy: Float,
    val words: TextLayoutResult?,
    /** Names drawn inside the spans that fit them (same order as the row's spans; null = no room). */
    val names: Array<TextLayoutResult?>,
)

/** Everything one day's chart draws at one width, worked out once (no work per point in the draw). */
private class LanePlan(
    val height: Float, val plotL: Float, val plotR: Float, val n: Int, val dp: Float,
    val boxes: List<LaneBox>, val top: Float, val bottom: Float,
    val heart: Path?, val dots: FloatArray, val hrLo: Float, val hrHi: Float,
    val bin: Int, val band: FloatArray?, val phone: FloatArray?, val binMax: Float,
    val axisY: Float, val ticks: FloatArray, val grid: FloatArray, val hourLabels: List<Pair<Float, TextLayoutResult>>,
    val dash: PathEffect, val dot: PathEffect,
    /** Labels sit above each lane (large text): lines across the lanes stop at each lane so they never cross a label. */
    val above: Boolean,
) {
    val w: Float get() = plotR - plotL
    fun x(m: Float): Float = plotL + m / n * w
    fun minuteAt(px: Float): Int = (((px - plotL) / w) * n).toInt().coerceIn(0, n - 1)
    fun box(id: LaneId): LaneBox = boxes.first { it.id == id }
    /** The vertical stretches a line across the lanes covers: all of them at once, or lane by lane when labels sit above. */
    inline fun spansY(f: (Float, Float) -> Unit) {
        if (!above) f(top, bottom) else for (bx in boxes) f(bx.t, bx.b)
    }
    fun hrY(v: Int): Float {
        val bx = box(LaneId.HEART)
        return bx.b - (v - hrLo) / max(1f, hrHi - hrLo) * (bx.b - bx.t)
    }
}

/** Base heights (dp) of the lanes, full and compact. */
private fun baseH(id: LaneId, compact: Boolean): Float = if (compact) when (id) {
    LaneId.HEART -> 36f
    LaneId.SLEEP -> 24f
    else -> 20f
} else when (id) {
    LaneId.SLEEP -> 44f
    LaneId.HEART -> 72f
    LaneId.STEPS -> 44f
    LaneId.PHONE, LaneId.MEETINGS -> 26f
    LaneId.TAPS -> 30f
    else -> 32f
}

private fun lanePlan(d: LaneDay, tm: TextMeasurer, w: Float, dp: Float, compact: Boolean): LanePlan {
    val n = max(1, d.minutes)
    val lab = AirType.label
    val sec = AirType.secondary
    // heart's scale: the day's lowest to highest, to the nearest 10 beyond
    val lo = d.hr?.let { ((d.hrLo - 5) / 10) * 10 } ?: 40
    val hi = d.hr?.let { ((d.hrHi + 14) / 10) * 10 } ?: 160
    // steps: bars of the fewest minutes that are 2.5 dp wide
    val guessW = w * 0.75f
    val bin = intArrayOf(5, 10, 15, 30, 60).firstOrNull { it * guessW / n >= 2.5f * dp } ?: 60
    fun sub(id: LaneId): String? = if (compact) null else when (id) {
        LaneId.HEART -> if (d.hr != null) "${Fmt.range(lo, hi)} bpm" else null
        LaneId.STEPS -> if (d.steps != null) "per $bin min" else null
        else -> null
    }
    val labels = d.rows.map { tm.measure(it.id.label, lab, maxLines = 1) }
    val subs = d.rows.map { r -> sub(r.id)?.let { tm.measure(it, sec, maxLines = 1) } }
    val gutter = (labels.indices.maxOf { i -> max(labels[i].size.width, subs[i]?.size?.width ?: 0) }) + 10f * dp
    val above = gutter > w * 0.34f
    val plotL = if (above) 0f else gutter
    val plotR = w
    val gap = (if (compact) 4f else 6f) * dp
    val boxes = ArrayList<LaneBox>()
    var y = 0f
    val first = y
    for ((i, r) in d.rows.withIndex()) {
        val l = labels[i]
        val s = subs[i]
        val wordsText = r.words
        val words = wordsText?.let { tm.measure(it, sec, maxLines = 1, overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = max(1, (plotR - plotL - 8f * dp).toInt()))) }
        var labelLine = 0f
        if (above) {
            labelLine = l.size.height + (s?.size?.height ?: 0) + 2f * dp
        }
        val need = max(baseH(r.id, compact) * dp, max(words?.size?.height?.toFloat() ?: 0f, if (above) 0f else l.size.height + (s?.size?.height ?: 0).toFloat()) + 6f * dp)
        val t = y + labelLine
        val b = t + need
        val ly = if (above) y else t + need / 2f - (l.size.height + (s?.size?.height ?: 0)) / 2f
        val names = arrayOfNulls<TextLayoutResult>(r.spans.size)
        if (r.id == LaneId.ACTIVITY || r.id == LaneId.PLACE) for ((k, sp) in r.spans.withIndex()) {
            if (sp.kind == LaneMath.MOVING && r.id == LaneId.PLACE) continue
            val sw = sp.minutes.toFloat() / n * (plotR - plotL)
            val name = sp.words.substringBefore(" (").substringBefore(":")
            val nl = tm.measure(name, lab, maxLines = 1)
            if (nl.size.width + 8f * dp <= sw && nl.size.height <= need) names[k] = nl
        }
        boxes += LaneBox(
            r.id, t, b, l, if (above) plotL else plotL - 10f * dp - l.size.width, ly,
            s, if (above) plotL else plotL - 10f * dp - (s?.size?.width ?: 0), ly + l.size.height, words, names,
        )
        y = b + gap
    }
    val bottom = y - gap
    // the hour axis under the lanes
    val axisY = bottom + 4f * dp
    val ticks = FloatArray(d.hours.size) { k -> plotL + d.hours[k].first.toFloat() / n * (plotR - plotL) }
    val probe = tm.measure("00:00", sec, maxLines = 1)
    val perHour = (plotR - plotL) / (n / 60f)
    val step = intArrayOf(1, 2, 3, 4, 6, 8, 12).firstOrNull { it * perHour >= probe.size.width + 8f * dp } ?: 12
    val labelled = d.hours.filter { it.second % step == 0 }
    val grid = FloatArray(labelled.size) { k -> plotL + labelled[k].first.toFloat() / n * (plotR - plotL) }
    val hourLabels = ArrayList<Pair<Float, TextLayoutResult>>()
    var lastEnd = -1f
    for ((m, h) in labelled) {
        val t = tm.measure(Fmt.clock(h * 60), sec, maxLines = 1)
        val x = (plotL + m.toFloat() / n * (plotR - plotL) - t.size.width / 2f).coerceIn(0f, max(0f, w - t.size.width))
        if (lastEnd >= 0f && x < lastEnd + 6f * dp) continue
        hourLabels += x to t
        lastEnd = x + t.size.width
    }
    val height = axisY + 4f * dp + probe.size.height + 2f * dp

    // the heart line: one path, runs of readings with short holes joined, single readings as dots
    var heart: Path? = null
    val dots = ArrayList<Float>()
    val hb = boxes.first { it.id == LaneId.HEART }
    d.hr?.let { hr ->
        val p = Path()
        fun xi(m: Int) = plotL + (m + 0.5f) / n * (plotR - plotL)
        fun yi(v: Int) = hb.b - (v - lo).toFloat() / max(1, hi - lo) * (hb.b - hb.t)
        for (run in LaneMath.heartRuns(hr, d.upTo)) {
            if (run.first == run.last) { dots += xi(run.first); dots += yi(hr[run.first]); continue }
            p.moveTo(xi(run.first), yi(hr[run.first]))
            for (m in run.first + 1..run.last) if (hr[m] > 0) p.lineTo(xi(m), yi(hr[m]))
        }
        heart = p
    }
    val bins = LaneMath.bins(d, bin)
    var mx = 1f
    bins?.let { (a, b) -> for (k in a.indices) mx = max(mx, a[k] + b[k]) }
    return LanePlan(
        height, plotL, plotR, n, dp, boxes, first, bottom, heart, dots.toFloatArray(), lo.toFloat(), hi.toFloat(),
        bin, bins?.first, bins?.second, mx, axisY, ticks, grid, hourLabels,
        PathEffect.dashPathEffect(floatArrayOf(5f * dp, 4f * dp)), PathEffect.dashPathEffect(floatArrayOf(1.5f * dp, 3f * dp)), above,
    )
}

/**
 * The day's lanes on one time axis. [onSel] null = a still preview (no touch). With a minute touched: one line across
 * every lane; TalkBack reads the readout and can move the minute like a slider.
 */
@Composable
internal fun LanesChart(d: LaneDay, sel: State<Int?>, onSel: ((Int) -> Unit)?, compact: Boolean) {
    val tm = rememberTextMeasurer()
    val c = air
    val dens = LocalDensity.current
    val pick = rememberUpdatedState(onSel)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wPx = constraints.maxWidth.toFloat()
        val plan = remember(d, wPx, compact, dens.density, dens.fontScale) { lanePlan(d, tm, wPx, dens.density, compact) }
        val m = sel.value
        val talk = if (m == null) LaneMath.overview(d) else LaneMath.read(d, m).line
        val touch = onSel != null
        Canvas(
            Modifier.fillMaxWidth().height(with(dens) { plan.height.toDp() })
                .semantics {
                    contentDescription = talk
                    if (touch) {
                        stateDescription = if (m == null) "No minute touched" else LaneMath.clockAt(d, m)
                        progressBarRangeInfo = ProgressBarRangeInfo((m ?: 0).toFloat(), 0f..(plan.n - 1).toFloat())
                        setProgress("Move the minute") { v -> pick.value?.invoke(v.roundToInt().coerceIn(0, plan.n - 1)); true }
                    }
                }
                .then(if (touch) Modifier
                    .pointerInput(plan) { detectTapGestures { o -> pick.value?.invoke(plan.minuteAt(o.x)) } }
                    .pointerInput(plan) {
                        detectHorizontalDragGestures(onDragStart = { o -> pick.value?.invoke(plan.minuteAt(o.x)) }) { ch, _ ->
                            ch.consume()
                            pick.value?.invoke(plan.minuteAt(ch.position.x))
                        }
                    } else Modifier),
        ) { drawLanes(plan, d, c, sel.value) }
    }
}

private fun DrawScope.drawLanes(p: LanePlan, d: LaneDay, c: AirColors, sel: Int?) {
    val dp = p.dp
    // later than now (today): shaded, with a dashed line at now; the hour grid at the labelled hours
    val xn = if (d.today && d.upTo < p.n) p.x(d.upTo.toFloat()) else -1f
    p.spansY { y0, y1 ->
        if (xn >= 0f) {
            drawRect(c.surface2, Offset(xn, y0), Size(p.plotR - xn, y1 - y0), alpha = 0.7f)
            drawLine(c.text2, Offset(xn, y0), Offset(xn, y1), 1f * dp, pathEffect = p.dash)
        }
        for (x in p.grid) drawLine(c.grid, Offset(x, y0), Offset(x, y1), 1f)
    }
    for (bx in p.boxes) {
        val r = d.row(bx.id)
        drawText(bx.label, c.text, Offset(bx.lx, bx.ly))
        bx.sub?.let { drawText(it, c.text2, Offset(bx.sx, bx.sy)) }
        drawLine(c.divider, Offset(p.plotL, bx.b), Offset(p.plotR, bx.b), 1f)
        val words = bx.words
        if (words != null) {
            val wy = (bx.t + bx.b) / 2f - words.size.height / 2f
            drawRect(c.surface, Offset(p.plotL + 1f, wy), Size(words.size.width + 8f * dp, words.size.height.toFloat()))
            drawText(words, c.text2, Offset(p.plotL + 4f * dp, wy))
            continue
        }
        val t = bx.t + 2f * dp
        val b = bx.b - 2f * dp
        when (bx.id) {
            LaneId.SLEEP -> {
                val rh = (b - t) / 4f
                for (sp in r.spans) {
                    val xa = p.x(sp.from.toFloat())
                    val wd = max(1f, p.x(sp.to.toFloat()) - xa)
                    if (sp.kind == LaneMath.ASLEEP) drawRoundRect(c.text2, Offset(xa, t + rh), Size(wd, 2f * rh), CornerRadius(2f * dp), alpha = 0.45f)
                    else drawRect(stageCol(c, sp.kind), Offset(xa, t + sp.kind * rh), Size(wd, rh))
                }
            }
            LaneId.HEART -> {
                p.heart?.let { drawPath(it, c.series, style = Stroke(1.5f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                var k = 0
                while (k + 1 < p.dots.size) { drawCircle(c.series, 1.75f * dp, Offset(p.dots[k], p.dots[k + 1])); k += 2 }
            }
            LaneId.STEPS -> {
                val a = p.band ?: continue
                val ph = p.phone!!
                val bw = p.bin.toFloat() / p.n * p.w
                val gapW = if (bw > 4f * dp) 1f * dp else 0f
                for (k in a.indices) {
                    val tot = a[k] + ph[k]
                    if (tot <= 0f) continue
                    val xa = p.x((k * p.bin).toFloat())
                    val hb = (b - t) * a[k] / p.binMax
                    val hp = (b - t) * ph[k] / p.binMax
                    if (hb > 0f) drawRect(c.series, Offset(xa, b - hb), Size(max(1f, bw - gapW), max(1f, hb)))
                    if (hp > 0f) drawRect(c.text2, Offset(xa, b - hb - hp), Size(max(1f, bw - gapW), max(1f, hp)), alpha = 0.55f)
                }
            }
            LaneId.ACTIVITY -> {
                for ((k, sp) in r.spans.withIndex()) {
                    val xa = p.x(sp.from.toFloat())
                    val wd = max(2f * dp, p.x(sp.to.toFloat()) - xa)
                    val cr = CornerRadius(min(4f * dp, wd / 2f))
                    val txt = when (sp.kind) {
                        LaneMath.WORKOUT -> { drawRoundRect(c.series, Offset(xa, t), Size(wd, b - t), cr); c.onAccent }
                        LaneMath.ROUTE -> {
                            drawRoundRect(c.accentC, Offset(xa, t), Size(wd, b - t), cr)
                            drawRoundRect(c.series, Offset(xa + 0.75f * dp, t + 0.75f * dp), Size(max(1f, wd - 1.5f * dp), b - t - 1.5f * dp), cr, style = Stroke(1.5f * dp))
                            c.onAccentC
                        }
                        else -> {
                            drawRoundRect(c.watchC, Offset(xa, t), Size(wd, b - t), cr)
                            drawRoundRect(c.watch, Offset(xa + 0.75f * dp, t + 0.75f * dp), Size(max(1f, wd - 1.5f * dp), b - t - 1.5f * dp), cr, style = Stroke(1.5f * dp))
                            c.text
                        }
                    }
                    bx.names.getOrNull(k)?.let { drawText(it, txt, Offset(xa + 4f * dp, (t + b) / 2f - it.size.height / 2f)) }
                }
            }
            LaneId.PLACE -> {
                for ((k, sp) in r.spans.withIndex()) {
                    val xa = p.x(sp.from.toFloat())
                    val xb = p.x(sp.to.toFloat())
                    val wd = max(1f, xb - xa)
                    when (sp.kind) {
                        LaneMath.MOVING -> drawLine(c.outline, Offset(xa, (t + b) / 2f), Offset(xb, (t + b) / 2f), 2f * dp, pathEffect = p.dash)
                        LaneMath.NAMED -> drawRoundRect(c.accentC, Offset(xa, t), Size(wd, b - t), CornerRadius(min(4f * dp, wd / 2f)))
                        else -> {
                            drawRoundRect(c.surface2, Offset(xa, t), Size(wd, b - t), CornerRadius(min(4f * dp, wd / 2f)))
                            drawRoundRect(c.outline, Offset(xa, t), Size(wd, b - t), CornerRadius(min(4f * dp, wd / 2f)), style = Stroke(1f * dp))
                        }
                    }
                    bx.names.getOrNull(k)?.let { drawText(it, if (sp.kind == LaneMath.NAMED) c.onAccentC else c.text2, Offset(xa + 4f * dp, (t + b) / 2f - it.size.height / 2f)) }
                }
            }
            LaneId.PHONE -> {
                if (r.knownFrom > 0) drawLine(c.outline, Offset(p.plotL, (t + b) / 2f), Offset(p.x(r.knownFrom.toFloat()), (t + b) / 2f), 1.5f * dp, pathEffect = p.dot)
                val h = (b - t) * 0.6f
                for (sp in r.spans) {
                    val xa = p.x(sp.from.toFloat())
                    drawRect(c.text2, Offset(xa, (t + b) / 2f - h / 2f), Size(max(1f, p.x(sp.to.toFloat()) - xa), h), alpha = 0.75f)
                }
            }
            LaneId.MEETINGS -> {
                for (sp in r.spans) {
                    val xa = p.x(sp.from.toFloat())
                    val wd = max(2f * dp, p.x(sp.to.toFloat()) - xa)
                    drawRoundRect(c.seriesPrev, Offset(xa, t), Size(wd, b - t), CornerRadius(min(3f * dp, wd / 2f)))
                }
            }
            LaneId.TAPS -> {
                for (tk in r.ticks) {
                    val x = p.x(tk.at + 0.5f)
                    drawLine(c.text, Offset(x, t + 6f * dp), Offset(x, b), 2f * dp)
                    when (tk.kind) {
                        LaneMath.NOTE -> drawCircle(c.accent, 3f * dp, Offset(x, t + 3f * dp))
                        LaneMath.DAY_NOTE -> drawRect(c.text, Offset(x - 3f * dp, t), Size(6f * dp, 6f * dp), style = Stroke(1.5f * dp))
                        else -> {}
                    }
                }
            }
        }
    }
    // the hour axis
    drawLine(c.outline, Offset(p.plotL, p.axisY), Offset(p.plotR, p.axisY), 1f * dp)
    for (x in p.ticks) drawLine(c.outline, Offset(x, p.axisY), Offset(x, p.axisY + 4f * dp), 1f * dp)
    for ((x, t) in p.hourLabels) drawText(t, c.text2, Offset(x, p.axisY + 6f * dp))
    // the touched minute: one line across every lane, a dot on the heart line
    if (sel != null && sel in 0 until p.n) {
        val x = p.x(sel + 0.5f)
        p.spansY { y0, y1 -> drawLine(c.text, Offset(x, y0), Offset(x, y1), 2f * dp) }
        val v = d.hr?.getOrNull(sel) ?: 0
        if (v > 0 && sel < d.upTo) {
            val yv = p.hrY(v)
            drawCircle(c.surface, 5f * dp, Offset(x, yv))
            drawCircle(c.series, 3.5f * dp, Offset(x, yv))
        }
    }
}

private fun stageCol(c: AirColors, k: Int) = when (k) {
    LaneMath.AWAKE -> c.awake
    LaneMath.REM -> c.rem
    LaneMath.CORE -> c.core
    else -> c.deep
}
