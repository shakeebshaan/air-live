package app.small.airlive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 5.1 TRAILS (route "places": the id is kept, so every link still works). The day's trails for a day, a week,
 * a month, a year and all time on the map (the offline map pack when it is on), by the 10 Dec map rule: the map runs
 * under the whole screen and every window floats on it as glass (a see-through carbon panel: Compose has no backdrop
 * blur, so it is the opaque fallback, tinted enough for text to read), no stats strip (the counts sit in the title line),
 * one card at a time at about half height (drag it to full), a Full screen button. The lines are coloured by heart zone
 * (as Record a route), by day or by way of moving; paths walked again and again draw thicker. REPLAY plays the range in
 * time order. Every number comes from the trail's legs, stays and D20 cells (TrailRange.kt): nothing is estimated here.
 */

/** How high the card opens (the app opens at HALF; renders pin HALF or FULL). */
internal enum class TrailCard { PEEK, HALF, FULL }
internal val LocalTrailCard = staticCompositionLocalOf { TrailCard.HALF }
/** Renders: the screen opens with this line point picked (the pick card). */
internal val LocalTrailPick = staticCompositionLocalOf<Int?> { null }
/** The clip's frames: the pinned effect clock ([LocalFxAt]) drives the replay. */
internal val LocalTrailReplay = staticCompositionLocalOf { false }

/** The replay's length: about 8 s for a day, 12 s for a week or a month, 20 s for a year or all. */
internal fun replaySecs(r: TrailRange): Float = when (r) {
    TrailRange.DAY -> 8f
    TrailRange.WEEK, TrailRange.MONTH -> 12f
    else -> 20f
}

/** Where each day starts in the view's line (index), and the line's cumulative km (no jump between days). */
internal class LineMarks(val starts: IntArray, val km: DoubleArray) {
    companion object {
        fun of(v: RangeView): LineMarks {
            val n = v.line.size
            val starts = IntArray(v.days.size) { -1 }
            val km = DoubleArray(n)
            for (i in 0 until n) {
                val d = v.dayIx[i]
                if (d in starts.indices && starts[d] < 0) starts[d] = i
                km[i] = if (i > 0) km[i - 1] + (if (!v.brk[i]) TrackMath.dist(v.line[i - 1], v.line[i]) / 1000 else 0.0) else 0.0
            }
            for (k in starts.indices.reversed()) if (starts[k] < 0) starts[k] = if (k + 1 < starts.size) starts[k + 1] else n
            return LineMarks(starts, km)
        }
    }
}

/** The replay's newest point at progress [p] (0..1): a day plays point by point; longer ranges give each day equal time. */
internal fun replayIndex(v: RangeView, m: LineMarks, p: Float): Int {
    val n = v.line.size
    if (n == 0) return -1
    if (p >= 1f) return n - 1
    val days = v.days.size
    if (v.period.range == TrailRange.DAY || days <= 1) return (p.coerceAtLeast(0f) * (n - 1)).roundToInt()
    val k = floor(p * days).toInt().coerceIn(0, days - 1)
    val f = p * days - k
    val a = m.starts[k]
    val b = (if (k + 1 < days) m.starts[k + 1] else n) - 1
    return (a + (f * (b - a)).roundToInt()).coerceIn(0, n - 1)
}

/** The bead's pulse at replay second [secs] with [bpm] recorded there: a beat each 60 / bpm s, none without a reading. */
internal fun beadPulse(secs: Float, bpm: Int?): Float {
    if (bpm == null || bpm <= 0) return 0f
    val ph = (secs * bpm / 60f) % 1f
    return exp(-5.5f * ph)
}

private fun capW(s: String) = s.replaceFirstChar { it.uppercase() }
private fun tHm(ms: Long): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(heartZone).toLocalTime())
/**
 * Round 7 P-120: the one km formatter of TRAILS: one decimal with thousands separators ("1,715.6 km"), and nothing moved
 * reads "0 km" among the km, never "0 m".
 */
internal fun trailKm(km: Double): String = if (abs(km) < 0.05) "0 km" else Fmt.num(km, 1) + " km"
private fun km1(km: Double): String = trailKm(km)
/** 6.0 C-72: the sign follows the number as printed, so a gap that prints as zero reads "±0.0", never "+0.0" or "−0.0". */
internal fun signed(v: Double, f: (Double) -> String): String {
    val t = f(abs(v))
    val zero = t.none { it in '1'..'9' }
    return (if (zero) "±" else if (v > 0) "+" else "−") + t
}
private fun wd(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.UK)
private fun dShort(d: LocalDate) = "${wd(d)} ${d.dayOfMonth} ${d.month.getDisplayName(TextStyle.SHORT, Locale.UK).take(3)}"

/** The glass a window floats on over the map: carbon (or the light surface) a little see-through, with a hairline. */
@Composable
private fun Modifier.glass(shape: Shape, opaque: Boolean = false): Modifier {
    val c = air
    return this.clip(shape).background((if (c.dark) c.bg else c.surface).copy(alpha = if (opaque) 1f else if (c.dark) 0.88f else 0.93f)).border(1.dp, c.divider, shape)
}

/** Weekday colours (Monday first) for the DAY colouring. */
@Composable
internal fun weekdayInks(v: RangeView?): Map<Int, RouteInk> {
    val c = air
    val cols = listOf(c.series, c.z[2], c.z[3], c.z[4], c.rem, c.deep, c.seriesPrev)
    val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val week = v?.period?.range == TrailRange.WEEK
    val m = LinkedHashMap<Int, RouteInk>()
    for (k in 0..6) {
        // a week names each day by its date, and only the days it has; longer ranges name the weekdays
        val day = if (week) v!!.days.firstOrNull { it.date.dayOfWeek.value - 1 == k }?.date else null
        if (week && day == null) continue
        m[k] = RouteInk(cols[k], if (day != null) "${names[k]} ${day.dayOfMonth}" else names[k])
    }
    return m
}

/** Way-of-moving colours for TRAILS: on foot, by bike, in a vehicle (dashed). */
@Composable
internal fun trailModeInks(): Map<Int, RouteInk> {
    val c = air
    return linkedMapOf(0 to RouteInk(c.series, "On foot"), 1 to RouteInk(c.z[2], "By bike"), 2 to RouteInk(c.seriesPrev, "In a vehicle", dashed = true))
}

/** The map's inks for the range and the colouring chosen (DAY is always by heart zone). */
@Composable
private fun trailInks(s: UiState, v: RangeView?): Map<Int, RouteInk> = when {
    v?.period?.range == TrailRange.DAY || s.trail.colour == TrailColour.ZONE -> routeHeartInks(s.zones)
    s.trail.colour == TrailColour.DAY -> weekdayInks(v)
    else -> trailModeInks()
}

/** The map's legend at the top of the card: only the colours the line uses (and DAY's start ring and end dot). */
@Composable
private fun TrailLegend(s: UiState, v: RangeView) {
    val day = v.period.range == TrailRange.DAY
    val used: Set<Int> = remember(v, s.trail.colour, s.zones) {
        when {
            day && v.full != null -> v.full.pts.mapTo(HashSet()) { trailIndex(s.zones, it.bpm) }
            day || s.trail.colour == TrailColour.ZONE -> v.zone.toHashSet()
            s.trail.colour == TrailColour.DAY -> v.weekday.toHashSet()
            else -> v.mode.mapTo(HashSet()) { modeKey(it) }
        }
    }
    // short words so the legend stays on one or two lines over the numbers ("Zone 3", not "Zone 3 · Aerobic")
    val inks = trailInks(s, v).filterKeys { it in used }.values.map { RouteInk(it.color, it.word.substringBefore(" · "), it.dashed) }
    if (inks.isEmpty()) return
    ClearMapLegend(inks)
}

private fun modeKey(m: Int): Int = when (m) {
    Doing.WALK.ordinal, Doing.RUN.ordinal -> 0
    Doing.BIKE.ordinal -> 1
    Doing.VEHICLE.ordinal -> 2
    else -> -9
}

// ---------------------------------------------------------------- the screen

@Composable
internal fun TrailsScreen(s: UiState) {
    val t = s.trail
    val v = t.view
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val still = LocalStill.current
    val fx = LocalFxAt.current
    val fxReplay = LocalTrailReplay.current && fx != null
    val density = LocalDensity.current
    var full by remember { mutableStateOf(false) }
    val startCard = LocalTrailCard.current
    var card by remember { mutableStateOf(startCard) }
    val startPick = LocalTrailPick.current
    var pick by remember(v) { mutableStateOf(startPick) }
    // REPLAY: progress 0..1 (the pinned clock in the clip's frames)
    var playing by remember(v) { mutableStateOf(false) }
    val prog = remember(v) { Animatable(0f) }
    val secs = replaySecs(v?.period?.range ?: t.range)
    LaunchedEffect(playing, v) {
        if (playing && !still) {
            prog.snapTo(0f)
            prog.animateTo(1f, tween((secs * 1000).toInt(), easing = LinearEasing))
            playing = false
        }
    }
    val replayOn = fxReplay || playing
    val progress: () -> Float? = { if (fxReplay) (fx!!.t / secs).coerceIn(0f, 1f) else if (playing) prog.value else null }
    val marks = remember(v) { v?.let { LineMarks.of(it) } }

    BoxWithConstraints(Modifier.fillMaxSize().background(air.bg)) {
        val maxH = maxHeight
        val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        // the top glass's height before it is measured (title, rocker, stepper, chips: about 230 dp, 240 at large text)
        var topH by remember { mutableStateOf(statusTop + 240.dp) }
        fun cardH(c: TrailCard): Dp = when (c) { TrailCard.PEEK -> maxH * 0.30f; TrailCard.HALF -> maxH * 0.5f; TrailCard.FULL -> maxH * 0.9f }

        TrailsMap(s, v, marks, progress, replayOn, secs, if (full) 0.dp else topH, if (full) 0.dp else cardH(if (card == TrailCard.FULL) TrailCard.HALF else card), pick, { pick = it; if (it != null) playing = false })

        if (!full) {
            TopGlass(s, v, marks, progress, replayOn, today, { full = true }, {
                if (replayOn) playing = false else { pick = null; playing = true }
            }, Modifier.align(Alignment.TopCenter).onSizeChanged { sz -> with(density) { sz.height.toDp() }.let { if (abs((it - topH).value) > 1f) topH = it } })
            TrailSheet(s, v, card, { card = it }, maxH, ::cardH, pick, { pick = null }, Modifier.align(Alignment.BottomCenter))
        } else {
            Row(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp).glass(RlShape.md)) {
                IconTarget(Icons.Rounded.FullscreenExit, "Leave full screen", air.text) { full = false }
            }
        }
    }
}

/** The map under everything: the range's lines, stays, the named places; DAY reads like Record a route. */
@Composable
private fun TrailsMap(
    s: UiState, v: RangeView?, marks: LineMarks?, progress: () -> Float?, replayOn: Boolean, secs: Float,
    insetTop: Dp, insetBottom: Dp, pick: Int?, onPick: (Int?) -> Unit,
) {
    val t = s.trail
    val z = s.zones
    val today = LocalDate.now(LocalClock.current)
    val day = v?.period?.range == TrailRange.DAY
    val dayFull = v?.full?.takeIf { day }
    val pts = dayFull?.pts ?: v?.line.orEmpty()
    val inks = trailInks(s, v)
    val keyOf: (Int) -> Int = remember(v, dayFull, t.colour, z) {
        when {
            dayFull != null -> { i -> trailIndex(z, dayFull.pts.getOrNull(i)?.bpm) }
            v == null -> { _ -> -1 }
            day || t.colour == TrailColour.ZONE -> { i -> v.zone.getOrElse(i) { -1 } }
            t.colour == TrailColour.DAY -> { i -> v.weekday.getOrElse(i) { -1 } }
            else -> { i -> modeKey(v.mode.getOrElse(i) { -1 }) }
        }
    }
    val dist = remember(dayFull) { dayFull?.let { d -> DoubleArray(d.pts.size).also { for (i in 1 until d.pts.size) it[i] = it[i - 1] + if (d.pts[i].t - d.pts[i - 1].t <= TrailMath.GAP_MS) TrackMath.dist(d.pts[i - 1], d.pts[i]) else 0.0 } } }
    // the replay: the newest point (in the drawn line) and the bead's pulse with the heart rate there
    val p = progress()
    val upto: Int? = if (replayOn && v != null && marks != null && p != null) {
        val k = replayIndex(v, marks, p)
        if (dayFull != null) {
            // a day replays its full line: the same moment in time
            val tt = v.line.getOrNull(k)?.t ?: 0L
            dayFull.pts.indexOfLast { it.t <= tt }.coerceAtLeast(0)
        } else k
    } else null
    val beadE = upto?.let { u -> beadPulse((p ?: 0f) * secs, pts.getOrNull(u)?.bpm) } ?: 0f
    val talk = when {
        v == null -> "Map of your trails, working out."
        v.empty -> "Map: no trail in this ${v.period.range.label.lowercase()} yet."
        else -> "Map of your trails, ${TrailRanges.label(v.period, today)}: ${km1(v.nums.movedKm)} on foot and by bike on ${Fmt.count(v.days.size)} ${if (v.days.size == 1) "day" else "days"}, coloured by " +
            (if (day || t.colour == TrailColour.ZONE) "heart zone" else if (t.colour == TrailColour.DAY) "day" else "way of moving") + "."
    }
    ClearRouteMap(
        pts, keyOf, inks, talk,
        noMap = s.noMap, fill = true, insetTop = insetTop, insetBottom = insetBottom,
        live = day && v?.period?.from == today && t.running && !replayOn,
        here = if (day && v?.period?.from == today) s.lat?.let { la -> s.lon?.let { la to it } } else null,
        pins = t.named,
        weightOf = if (!day && v != null && dayFull == null) ({ i -> v.weight.getOrElse(i) { 1 } }) else null,
        upto = upto, bead = { beadE },
        spots = if (replayOn) emptyList() else v?.stays.orEmpty().let { sp -> if (day) sp else sp.take(40) },
        // a stay at a named place: its pin already says where, so no time label over the pin's name
        spotWords = if (day) ({ sp -> if (t.named.any { TrackMath.dist(it.lat, it.lon, sp.lat, sp.lon) < 120.0 }) null else "${tHm(sp.from)}–${tHm(sp.to)}" }) else null,
        maxPts = 60_000,
        startEnd = day,
        readout = if (dayFull != null) ({ i ->
            val q = dayFull.pts[i]
            val leg = dayFull.legs.firstOrNull { i in it.from..it.to }
            listOfNotNull(tHm(q.t), Fmt.dist(dist?.getOrElse(i) { 0.0 } ?: 0.0) + " so far", leg?.let { capW(it.mode.label) }, q.bpm?.let { b -> Fmt.bpm(b) + (z?.zoneOf(b)?.takeIf { it > 0 }?.let { " · zone $it" } ?: "") }).joinToString(" · ")
        }) else null,
        onPick = if (!day && v != null) onPick else null,
        fitKey = v?.period,
        breakAt = if (dayFull == null && v != null) ({ i -> v.brk.getOrElse(i) { true } }) else null,
        empty = when {
            v == null && t.viewFailed -> "Couldn't work out your trails. Try again below."
            v == null -> "Working out your trails…"
            !t.cfg.on -> "Trails are off. Switch on Record my trail in the card below."
            else -> "No trail in " + (if (v.period.range == TrailRange.WEEK && v.period.from.dayOfWeek != java.time.DayOfWeek.MONDAY) "these 7 days" else "this ${v.period.range.label.lowercase()}") + ". It draws itself as you move."
        },
    )
}

// ---------------------------------------------------------------- the top glass: title, range rocker, stepper, colour chips

@Composable
private fun TopGlass(
    s: UiState, v: RangeView?, marks: LineMarks?, progress: () -> Float?, replayOn: Boolean, today: LocalDate,
    onFull: () -> Unit, onReplay: () -> Unit, modifier: Modifier,
) {
    val t = s.trail
    val a = LocalActs.current
    val nav = LocalNav.current
    val range = v?.period?.range ?: t.range
    val p = v?.period ?: TrailRanges.period(t.range, t.ref ?: today, t.first, today)
    Column(modifier.fillMaxWidth().glass(RlShape.sheet).statusBarsPadding().padding(start = 4.dp, end = 4.dp, bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.AutoMirrored.Rounded.ArrowBack, "Back", air.text) { nav.back() }
            TitleLine(v, marks, progress, replayOn, Modifier.weight(1f).padding(start = 4.dp))
            IconTarget(Icons.Rounded.Fullscreen, "Full screen map", air.text) { onFull() }
        }
        Rocker(range) { r -> a.trail(TrailCmd.Range(r, t.ref)) }
        Spacer(Modifier.height(6.dp))
        Stepper(p, t.first, today) { dir -> a.trail(TrailCmd.Step(dir)) }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (range != TrailRange.DAY) {
                TrailColour.entries.forEach { c ->
                    TrailChip(c.label, t.colour == c) { a.trail(TrailCmd.Colour(c)) }
                    Spacer(Modifier.width(6.dp))
                }
            } else if (t.rooms.atHome && t.rooms.rooms.isNotEmpty()) {
                TrailChip("Rooms", false) { nav.open("rooms") }
            }
            Spacer(Modifier.weight(1f))
            if (v != null && !v.empty) ReplayKey(replayOn, onReplay)
        }
    }
}

/** "TRAILS" and the range's counts ("5 days · 23.4 km"); during REPLAY the date ticks and the km roll. */
@Composable
private fun TitleLine(v: RangeView?, marks: LineMarks?, progress: () -> Float?, replayOn: Boolean, modifier: Modifier) {
    val p = progress()
    val counts = when {
        v == null -> "Working out…"
        replayOn && marks != null && p != null && v.line.isNotEmpty() -> {
            val k = replayIndex(v, marks, p).coerceAtLeast(0)
            val d = v.days.getOrNull(v.dayIx[k])?.date
            (d?.let { dShort(it) } ?: "") + " · " + km1(marks.km[k])
        }
        v.empty -> "No trail yet"
        v.period.range == TrailRange.DAY -> listOfNotNull(km1(v.nums.movedKm), v.stays.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "stay" else "stays"}" }).joinToString(" · ")
        else -> "${Fmt.count(v.days.size)} ${if (v.days.size == 1) "day" else "days"} · ${km1(v.nums.movedKm)}"
    }
    Column(modifier.semantics(mergeDescendants = true) { heading() }) {
        CappedScale(1.3f) { T("Trails", AirType.titleL.copy(fontSize = 28.sp, lineHeight = 32.sp), color = air.text, maxLines = 1) }
        CappedScale(1.5f) { T(counts, if (replayOn) AirType.numL.copy(fontSize = 22.sp, lineHeight = 26.sp) else AirType.label, color = if (replayOn) air.accent else air.text2, maxLines = 1) }
    }
}

/** DAY · WEEK · MONTH · YEAR · ALL as five slanted blocks, the one on show lit (red in REDLINE). */
@Composable
private fun Rocker(on: TrailRange, pick: (TrailRange) -> Unit) {
    val rl = LookNow.redline
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TrailRange.entries.forEach { r ->
            val sel = r == on
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(LeanShape(0.3f, 10f))
                    .background(if (sel) (if (rl) Rl.RED_PLATE else air.accent) else air.surface)
                    .clickable(role = Role.Tab, onClickLabel = "Show ${r.label.lowercase()}") { pick(r) }
                    .semantics { contentDescription = r.label + if (sel) ", shown" else "" },
                contentAlignment = Alignment.Center,
            ) {
                CappedScale(1.3f) { T(r.label, AirType.label, color = if (sel) (if (rl) Rl.BONE else air.onAccent) else air.text2, maxLines = 1) }
            }
        }
    }
}

/** ‹ SUN 13 DEC ›: the period on show; the arrows or a swipe go to the next or previous one. */
@Composable
private fun Stepper(p: Period, first: LocalDate?, today: LocalDate, step: (Int) -> Unit) {
    val prev = TrailRanges.step(p, -1, first, today)
    val next = TrailRanges.step(p, 1, first, today)
    val density = LocalDensity.current
    var drag by remember { mutableFloatStateOf(0f) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp).pointerInput(p) {
            detectHorizontalDragGestures(
                onDragEnd = {
                    val lim = with(density) { 56.dp.toPx() }
                    // swipe left = later, right = earlier
                    if (drag < -lim && next != null) step(1) else if (drag > lim && prev != null) step(-1)
                    drag = 0f
                },
                onDragCancel = { drag = 0f },
            ) { _, dx -> drag += dx }
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Space.target).then(if (prev != null) Modifier.clickable(role = Role.Button, onClickLabel = "Earlier") { step(-1) } else Modifier), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, if (prev != null) "Earlier" else null, Modifier.size(28.dp), tint = if (prev != null) air.text else air.divider)
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            CappedScale(1.3f) { T(TrailRanges.label(p, today), AirType.titleS, color = air.text, maxLines = 1) }
        }
        Box(Modifier.size(Space.target).then(if (next != null) Modifier.clickable(role = Role.Button, onClickLabel = "Later") { step(1) } else Modifier), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, if (next != null) "Later" else null, Modifier.size(28.dp), tint = if (next != null) air.text else air.divider)
        }
    }
}

@Composable
private fun TrailChip(word: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 40.dp).clip(LeanShape(0.25f, 8f)).background(if (on) air.text else air.surface)
            .clickable(role = Role.RadioButton, onClickLabel = word) { onClick() }.padding(horizontal = 14.dp)
            .semantics { contentDescription = "Colour by ${word.lowercase()}" + if (on) ", on" else "" },
        contentAlignment = Alignment.Center,
    ) { CappedScale(1.3f) { T(word, AirType.label, color = if (on) air.bg else air.text2, maxLines = 1) } }
}

@Composable
private fun ReplayKey(on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 40.dp).clip(LeanShape(0.25f, 8f)).background(air.accent)
            .clickable(role = Role.Button, onClickLabel = if (on) "Stop the replay" else "Replay") { onClick() }.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (on) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null, Modifier.size(20.dp), tint = air.onAccent)
        Spacer(Modifier.width(4.dp))
        CappedScale(1.3f) { T(if (on) "Stop" else "Replay", AirType.label, color = air.onAccent, maxLines = 1) }
    }
}

// ---------------------------------------------------------------- the card (one at a time: the numbers, or a picked line)

@Composable
private fun TrailSheet(
    s: UiState, v: RangeView?, card: TrailCard, setCard: (TrailCard) -> Unit, maxH: Dp, cardH: (TrailCard) -> Dp,
    pick: Int?, unpick: () -> Unit, modifier: Modifier,
) {
    val density = LocalDensity.current
    val still = LocalStill.current
    val scope = rememberCoroutineScope()
    val h = remember { Animatable(with(density) { cardH(card).toPx() }) }
    LaunchedEffect(card, maxH) { val to = with(density) { cardH(card).toPx() }; if (still) h.snapTo(to) else h.animateTo(to, tween(220)) }
    val drag = rememberDraggableState { d ->
        scope.launch { h.snapTo((h.value - d).coerceIn(with(density) { cardH(TrailCard.PEEK).toPx() }, with(density) { cardH(TrailCard.FULL).toPx() })) }
    }
    Column(
        modifier.fillMaxWidth().height(with(density) { h.value.toDp() }).glass(RlShape.sheet, opaque = true)
            .draggable(drag, Orientation.Vertical, onDragStopped = {
                val now = h.value
                val near = TrailCard.entries.minBy { abs(with(density) { cardH(it).toPx() } - now) }
                setCard(near)
                scope.launch { val to = with(density) { cardH(near).toPx() }; if (still) h.snapTo(to) else h.animateTo(to, tween(200)) }
            }),
    ) {
        // the handle: a slanted bone bar (drag, or tap to go half / full)
        Box(
            Modifier.fillMaxWidth().height(28.dp).clickable(role = Role.Button, onClickLabel = if (card == TrailCard.FULL) "Card to half height" else "Card to full height") {
                setCard(if (card == TrailCard.FULL) TrailCard.HALF else TrailCard.FULL)
            },
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(56.dp, 6.dp).clip(LeanShape(0.6f, 4f)).background(air.outline)) }
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.side).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (pick != null && v != null && pick in v.line.indices) PickCard(s, v, pick, unpick) else TrailCardBody(s, v)
            // 6.0.1: room to scroll the card's end clear of the bug button
            Spacer(Modifier.height(12.dp + bugRoom(underBar = false)))
        }
    }
}

/** A tapped line: that day's date, the time there, the day's km, the heart rate there; Open day jumps to DAY. */
@Composable
private fun PickCard(s: UiState, v: RangeView, i: Int, close: () -> Unit) {
    val a = LocalActs.current
    val d = v.days[v.dayIx[i]]
    val q = v.line[i]
    val z = s.zones
    RlTitle(dShort(d.date), "${tHm(d.pts.first().t)}–${tHm(d.pts.last().t)}")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Readout("There at", tHm(q.t), Modifier.weight(1f))
        Readout("That day", km1(d.movedKm), Modifier.weight(1f), sub = "on foot and by bike")
        Readout("Heart there", q.bpm?.let { Fmt.bpm(it) } ?: "No reading", Modifier.weight(1f), sub = q.bpm?.let { b -> z?.zoneOf(b)?.takeIf { it > 0 }?.let { "zone $it" } })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledButton("Open day") { a.trail(TrailCmd.Range(TrailRange.DAY, d.date)) }
        OutlinedButton("Back to the numbers") { close() }
    }
}

/** The numbers card: km against the previous same range (the yellow pit board), the readouts, the streak, the best day, the tiles. */
@Composable
private fun ColumnScope.TrailCardBody(s: UiState, v: RangeView?) {
    val t = s.trail
    val a = LocalActs.current
    val today = LocalDate.now(LocalClock.current)
    // what stops the trail, one line each (none when all is well)
    if (!t.allowed) PitNotice("Off", "Location lets Air Live draw your trails.", CardAction("Turn on") { a.setup(SetupCmd.TurnOn(Perm.LOCATION)) })
    else if (t.cfg.on) for (b in t.blocks) BlockLine(b)
    // 6.0 C-69: a failed job says so with Try again, never "Working out…" for ever
    if (v == null && t.viewFailed) { PitNotice("Couldn't work it out", "Your trails could not be worked out this time.", CardAction("Try again") { a.trail(TrailCmd.Retry) }); TrailTools(s, null); return }
    if (v == null) { Note("Working out your trails…"); TrailTools(s, null); return }
    val p = v.period
    val n = v.nums
    val pv = v.prev
    val title = when (p.range) {
        TrailRange.DAY -> if (p.from == today) "Today" else dShort(p.from)
        // 6.0 (C-54): "This week" only for Monday to Sunday; the rolling 7 days Activity opens are "Last 7 days"
        TrailRange.WEEK -> TrailRanges.weekTitle(p, today)
        TrailRange.MONTH -> if (p.has(today)) "This month" else p.from.month.getDisplayName(TextStyle.FULL, Locale.UK)
        TrailRange.YEAR -> if (p.has(today)) "This year" else "${p.from.year}"
        TrailRange.ALL -> "All your trails"
    }
    if (v.empty) {
        RlTitle(title, TrailRanges.label(p, today))
        T(if (t.cfg.on) "No trail in " + (if (p.range == TrailRange.WEEK && p.from.dayOfWeek != java.time.DayOfWeek.MONDAY) "these 7 days" else "this ${p.range.label.lowercase()}") + ". Every walk, ride and drive draws itself here." else "Trails are off. Switch on Record my trail below and every walk, ride and drive draws itself here.", AirType.body)
        TrailTools(s, v)
        return
    }
    TrailLegend(s, v)
    RlTitle(title, v.prevWords?.let { it.removePrefix("vs ").let { w -> "against $w" } } ?: TrailRanges.label(p, today))
    // the hero: km in all, the gap to the previous same range on the yellow pit board
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
            // 6.0 C-71: the hero is the km you moved yourself; a drive shows apart in the readouts, never added in
            Numeral(Fmt.num(n.movedKm, 1), 64.dp, talk = "${km1(n.movedKm)} on foot and by bike")
            Spacer(Modifier.width(6.dp))
            T("km on foot\nand by bike", AirType.unit, Modifier.padding(bottom = 4.dp), color = air.text2, maxLines = 2)
        }
        if (pv != null) {
            val gap = n.movedKm - pv.movedKm
            Column(horizontalAlignment = Alignment.End) {
                Plate(air.accent) { T(signed(gap) { Fmt.num(it, 1) } + " km", AirType.numL.copy(fontSize = 22.sp, lineHeight = 28.sp), color = air.onAccent, maxLines = 1) }
                T(v.prevWords ?: "", AirType.label, color = air.text2, maxLines = 2)
            }
        }
    }
    if (pv == null && p.range != TrailRange.ALL) Note("The first ${p.range.label.lowercase()} kept: nothing earlier to set it against yet.")
    // the readouts, two a row; a way of moving with nothing in either range is left out
    val items = ArrayList<Triple<String, String, String?>>()
    fun kmItem(label: String, now: Double, was: Double?) { if (now >= 0.05 || (was ?: 0.0) >= 0.05) items += Triple(label, km1(now), was?.let { signed(now - it) { x -> km1(x) } }) }
    kmItem("On foot", n.footKm, pv?.footKm)
    kmItem("By bike", n.bikeKm, pv?.bikeKm)
    kmItem("In a vehicle", n.vehicleKm, pv?.vehicleKm)
    items += Triple("Moving", rlDur((n.movingS / 60).toInt()), pv?.let { signed(((n.movingS - it.movingS) / 60).toDouble()) { x -> rlDur(x.roundToInt()) } })
    if (p.range != TrailRange.DAY) items += Triple("Active days", "${Fmt.count(n.activeDays)} of ${Fmt.count(n.dayCount)}", pv?.let { signed((n.activeDays - it.activeDays).toDouble()) { x -> Fmt.count(x) } })
    items += Triple("Places visited", "${n.places}", pv?.let { signed((n.places - it.places).toDouble()) { x -> "${x.roundToInt()}" } })
    n.newCells?.takeIf { it > 0 }?.let { items += Triple("New streets", Fmt.count(it), "25 m stretches near home, first walked") }
    n.farthestM?.let { items += Triple("Farthest from home", Fmt.dist(it), pv?.farthestM?.let { w -> signed(it - w) { x -> Fmt.dist(x) } }) }
    items.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { (l, value, sub) -> NumReadout(l, value, sub, Modifier.weight(1f)) }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    // the streak
    StreakLine(v)
    // the best day of the range, flagged
    if (p.range != TrailRange.DAY && n.bestDay != null && n.bestKm >= 0.05) BestDay(n.bestDay, n.bestKm)
    // DAY: the legs and the stays; WEEK and longer: the tiles
    if (p.range == TrailRange.DAY) DayLists(s, v) else Tiles(v)
    // rooms at home (only where the Wi-Fi guess is good)
    if (t.rooms.good) {
        if (p.range == TrailRange.DAY) RoomsStrip(t.rooms, p.from)
        else if (p.range == TrailRange.WEEK || p.range == TrailRange.MONTH) RoomsBars(t.rooms, TrailRanges.days(p, today))
    }
    TrailTools(s, v)
}

@Composable
private fun NumReadout(label: String, value: String, delta: String?, modifier: Modifier) {
    Column(modifier.semantics(mergeDescendants = true) { }) {
        T(label, AirType.label, color = air.text2, maxLines = 2)
        T(value, AirType.numL.copy(fontSize = 28.sp, lineHeight = 32.sp), color = air.text, maxLines = 1)
        if (delta != null) T(delta, AirType.secondary, color = if (delta.startsWith("±") || delta.startsWith("25 m")) air.text2 else air.accent, maxLines = 3)
    }
}

@Composable
private fun StreakLine(v: RangeView) {
    val n = v.nums
    val words = if (v.period.range == TrailRange.DAY) (if (n.walkDays > 0) "A walk this day" else "No walk this day yet")
        else "Days with a walk: ${Fmt.count(n.walkDays)} of ${Fmt.count(n.dayCount)}"
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
        Plate(air.text) { T("Streak ${n.streak}", AirType.label, color = air.bg, maxLines = 1) }
        Spacer(Modifier.width(10.dp))
        T("$words · ${if (n.streak == 1) "1 day" else "${Fmt.count(n.streak)} days"} in a row", AirType.body, Modifier.weight(1f), maxLines = 3)
    }
}

@Composable
private fun BestDay(d: LocalDate, km: Double) {
    val a = LocalActs.current
    Row(
        Modifier.fillMaxWidth().clip(RlShape.md).background(air.surface).clickable(role = Role.Button, onClickLabel = "Open the best day") { a.trail(TrailCmd.Range(TrailRange.DAY, d)) }
            .padding(horizontal = 12.dp, vertical = 10.dp).semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(34.dp, 24.dp).clearAndSetSemantics { }) { clipPath(lean(0f, 0f, size.width * 0.8f, size.height)) { checker(0f, 0f, size.width, size.height, size.height / 3f) } }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            T("Best day", AirType.label, color = air.text2)
            T("${dShort(d)} · ${km1(km)} on foot and by bike", AirType.bodyStrong, maxLines = 2)
        }
    }
}

/** DAY: each leg (way, times, km) and each stay (times, the place's name when it has one). */
@Composable
private fun DayLists(s: UiState, v: RangeView) {
    val t = s.trail
    val legs = v.full?.legs.orEmpty()
    if (legs.isNotEmpty()) {
        RlTitle("Moves", "${legs.size}")
        RowGroup {
            legs.takeLast(8).forEachIndexed { i, l ->
                if (i > 0) Divider()
                ListRow(capW(l.mode.label), "${tHm(l.start)}–${tHm(l.end)}", value = Fmt.dist(l.metres))
            }
        }
    }
    if (v.stays.isNotEmpty()) {
        RlTitle("Stays", "${v.stays.size}")
        RowGroup {
            v.stays.sortedBy { it.from }.takeLast(8).forEachIndexed { i, st ->
                if (i > 0) Divider()
                ListRow("${tHm(st.from)}–${tHm(st.to)}", PlaceMath.near(st.lat, st.lon, t.named)?.name, value = rlDur(st.minutes))
            }
        }
    }
}

/** A tile per day (WEEK / MONTH), month (YEAR) or year (ALL): a mini trail, its km; days without a trail fold into one line. */
@Composable
private fun Tiles(v: RangeView) {
    val a = LocalActs.current
    val p = v.period
    if (v.tiles.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            v.tiles.forEach { tile ->
                val to = when (p.range) { TrailRange.YEAR -> TrailRange.MONTH; TrailRange.ALL -> TrailRange.YEAR; else -> TrailRange.DAY }
                TileBox(tile) { a.trail(TrailCmd.Range(to, tile.from)) }
            }
        }
    }
    if (v.notRecorded > 0 && p.range != TrailRange.ALL) {
        val unit = if (v.notRecorded == 1) "day" else "days"
        Note("${Fmt.count(v.notRecorded)} $unit not recorded in this ${p.range.label.lowercase()}" + if (p.range == TrailRange.WEEK || p.range == TrailRange.MONTH) " (no trail those days)" else "")
    }
}

@Composable
private fun TileBox(tile: TrailTile, onClick: () -> Unit) {
    Column(
        Modifier.width(96.dp).clip(RlShape.md).background(air.surface).clickable(role = Role.Button, onClickLabel = "Open ${tile.label}") { onClick() }
            .padding(8.dp).semantics(mergeDescendants = true) { contentDescription = "${tile.label}, ${km1(tile.km)}" + if (tile.best) ", best" else "" },
    ) {
        Box(Modifier.fillMaxWidth().height(64.dp)) {
            TrailThumb(tile.thumb, tile.brk, Modifier.fillMaxSize())
            if (tile.best) Canvas(Modifier.align(Alignment.TopEnd).size(18.dp, 12.dp)) { checker(0f, 0f, size.width, size.height, size.height / 2f) }
        }
        Spacer(Modifier.height(4.dp))
        CappedScale(1.3f) { T(tile.label, AirType.label, color = air.text2, maxLines = 1) }
        CappedScale(1.3f) { T(km1(tile.km), AirType.num, color = air.text, maxLines = 1) }
    }
}

/** A trail's outline on the ground colour (north up, its own scale), the line in bone; breaks at gaps. */
@Composable
internal fun TrailThumb(pts: List<Pt>, brk: BooleanArray, modifier: Modifier) {
    val c = air
    Canvas(modifier.clip(RlShape.sm).background(c.bg).clearAndSetSemantics { }) {
        if (pts.size < 2) return@Canvas
        val la0 = pts.minOf { it.lat }; val la1 = pts.maxOf { it.lat }
        val k = cos(Math.toRadians((la0 + la1) / 2))
        val x0 = pts.minOf { it.lon * k }; val x1 = pts.maxOf { it.lon * k }
        val pad = 6f * density
        val sc = min((size.width - 2 * pad) / max(1e-9, x1 - x0), (size.height - 2 * pad) / max(1e-9, la1 - la0)).toFloat()
        val ox = (size.width - (x1 - x0).toFloat() * sc) / 2f; val oy = (size.height - (la1 - la0).toFloat() * sc) / 2f
        fun at(p: Pt) = Offset(ox + (p.lon * k - x0).toFloat() * sc, oy + (la1 - p.lat).toFloat() * sc)
        val path = Path()
        pts.forEachIndexed { i, p ->
            val o = at(p)
            if (brk.getOrElse(i) { true }) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
        }
        drawPath(path, c.text, style = Stroke(2f * density, join = StrokeJoin.Round, cap = StrokeCap.Round))
    }
}

/** A line of what stops the trail, with its one Turn on. */
@Composable
private fun BlockLine(b: TrailBlock) {
    val a = LocalActs.current
    val (line, btn) = StayFix.words(b)
    Row(
        Modifier.fillMaxWidth().clip(RlShape.md).background(air.watchC).padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(line, AirType.body, Modifier.weight(1f), color = air.text)
        TextButton(btn) { a.trail(TrailCmd.Fix(b)) }
    }
}

/** The trail's switch, pause, rooms, the old PLACES cards, GPX, delete, and its size on the phone. */
@Composable
private fun TrailTools(s: UiState, v: RangeView?) {
    val t = s.trail
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val now = clock.millis()
    val today = LocalDate.now(clock)
    val p = v?.period
    RowGroup {
        SwitchRow("Record my trail", if (!t.cfg.on) "Off" else if (t.cfg.pausedUntil > now) "Paused until ${tHm(t.cfg.pausedUntil)}" else if (t.running) "Recording now" else "On: GPS while you move, a low-power place fix while still", t.cfg.on) { a.trail(TrailCmd.Toggle) }
        if (t.cfg.on) {
            Divider(56.dp)
            if (t.cfg.pausedUntil > now) ListRow("Resume now", "Paused until ${tHm(t.cfg.pausedUntil)}", Icons.Rounded.PlayArrow) { a.trail(TrailCmd.Pause(0)) }
            else ListRow("Pause 1 hour", "Nothing is recorded for an hour", Icons.Rounded.Pause) { a.trail(TrailCmd.Pause(1)) }
        }
        Divider(56.dp)
        ListRow("Rooms at home", when {
            t.rooms.rooms.isEmpty() -> "Teach your rooms: a Wi-Fi guess, shown only where it is good"
            t.rooms.good -> t.rooms.overall?.let { (r, of) -> "Told apart right $r of $of times" }
            else -> "Off: under 70 % right in your teach scans"
        }, Icons.Rounded.Home, chevron = true) { nav.open("rooms") }
        Divider(56.dp)
        ListRow("Places tools", "Your places, heart map, commute, travel, daylight, weather", Icons.Rounded.Tune, chevron = true) { nav.open(PLACES_TOOLS_ROUTE) }
        if (p != null && p.range == TrailRange.DAY && v.full != null) {
            Divider(56.dp)
            ListRow("Save as GPX", "The day's trail as a file to share", Icons.Rounded.Share) { a.trail(TrailCmd.Export(p.from)) }
        }
        if (p != null && !v.empty && p.range in setOf(TrailRange.DAY, TrailRange.WEEK, TrailRange.MONTH)) {
            Divider(56.dp)
            var sure by remember(p) { mutableStateOf(false) }
            // 6.0 (C-54): the row names the dates it deletes, and deletes exactly those (never a day it does not name)
            val del = TrailRanges.deleteSpan(p, today)
            val what = TrailRanges.deleteWords(p, today)
            val kept = v.days.count { del.has(it.date) }
            ListRow(if (sure) "Tap again to delete $what" else "Delete $what", if (sure) "$kept ${if (kept == 1) "day" else "days"} of trail and their Wi-Fi place lines, for good" else null, Icons.Rounded.Delete) {
                if (!sure) sure = true
                else if (del.from == del.to) a.trail(TrailCmd.Delete(del.from)) else a.trail(TrailCmd.DeleteRange(del.from, del.to))
            }
        }
    }
    Note("Trails on this phone: ${bytesWords(t.bytes)}, kept until you delete them. GPS runs only while you move; while still, a low-power place fix every 15 minutes. Nothing leaves the phone.")
}

private fun bytesWords(b: Long): String = when {
    b < 1024 -> "$b bytes"
    b < 1024 * 1024 -> "${(b / 1024.0).roundToInt()} KB"
    else -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
}

// ---------------------------------------------------------------- ACTIVITY: the TRAILS block above the last route
