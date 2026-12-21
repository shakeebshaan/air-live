package app.small.airlive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.ceil
import kotlin.math.floor
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 4.15.3 the Heart tab, rebuilt (user ask, 13 Dec, a phone screenshot of Heart all day in the Telemetry style: an axis to
 * 210 bpm over a line between 60 and 100, two dashed zone lines, seven lanes mostly empty and a five-item legend:
 * "Very clutered and no good uiux rewamp the entire to make sure its badass and looks and usability shoulbe be awesome").
 *
 * Four blocks, nothing else: the live panel (the bpm, a beating heart, the zone gauge with its exact bounds, the last 3
 * minutes), one clean graph (its axis fitted to the data, the line in its zone's colour, sleep and recordings as tints,
 * high and low on the line, a finger readout, Low / Average / High / Resting and the time in each zone), your heart
 * numbers as tiles with their 30-day lines (no value = one "not measured yet" line, never an empty tile), and the
 * other screens as rows. Every tool of the old graph (5 styles, lanes, compare, share, events, every range) is on
 * Heart graph ("heartgraph"), one tap from the graph. CLEAR stays: Inter, the theme's tokens, flat surfaces.
 */

/** The three ranges on the tab; the others are on Heart graph. */
private val HOME_RANGES = listOf(HrRange.H6, HrRange.DAY, HrRange.D7)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HeartHome(s: UiState) {
    if (!s.past) HeartLivePanel(s)
    HeartGraphPanel(s)
    HeartNumbers(s)
    HeartMore(s)
}

// ---------------------------------------------------------------- colours

@Composable
private fun zoneCol(z: Int): Color = if (z in 1..5) air.z[z - 1] else air.series

// ---------------------------------------------------------------- 1. the live panel

@Composable
private fun HeartLivePanel(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val bpm = s.bpm
    val z = s.zones
    val live = heartLive(s)
    val need = needs("live", s)
    val zn = if (live && bpm != null && z != null) z.zoneOf(bpm) else 0
    val zc = if (zn > 0) zoneCol(zn) else air.live
    val rest = s.day?.restingHr?.takeIf { needs("history", s) == null }
    val talk = if (live && bpm != null) "Heart now, $bpm bpm" + (heartZoneWord(z, bpm)?.let { ", $it" } ?: "") + ". Double tap to open."
    else "Heart now, no reading. Double tap to open."
    Column(
        Modifier.fillMaxWidth().clip(Radius.card).background(air.surface)
            .clickable(role = Role.Button, onClickLabel = "Open") { nav.open("live") }
            .semantics(mergeDescendants = true) { contentDescription = talk },
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(if (live) zc else air.surface2))
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveDot(live)
                Spacer(Modifier.width(8.dp))
                T(if (live) "Live" else "Heart now", AirType.label, Modifier.weight(1f), color = air.text2, maxLines = 1)
                if (zn > 0) ZoneTag(zn)
            }
            when {
                live && bpm != null -> {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                            T("$bpm", AirType.hero, color = air.text, maxLines = 1)
                            Spacer(Modifier.width(8.dp))
                            T("bpm", AirType.unit, Modifier.padding(bottom = 16.dp), color = air.text2)
                        }
                        BeatingHeart(bpm, zc)
                    }
                    if (z != null) {
                        ZoneGauge(z, bpm)
                        Spacer(Modifier.height(16.dp))
                    }
                    LiveTrace(s.hrHistory, z)
                }
                need != null && !s.connected -> {
                    Spacer(Modifier.height(12.dp))
                    T(PermNeeds.line(need) + " to " + need.line.replaceFirstChar { it.lowercase() }, AirType.body, color = air.text2)
                    Spacer(Modifier.height(12.dp))
                    TonalButton("Turn on") { a.setup(SetupCmd.TurnOn(need)) }
                }
                else -> {
                    Spacer(Modifier.height(12.dp))
                    T("No reading · band not connected", AirType.titleS, color = air.text)
                    Spacer(Modifier.height(12.dp))
                    TonalButton("Connect", Icons.Rounded.Bluetooth) { a.scan() }
                }
            }
            // live: resting is on the graph and in the tiles, so the panel keeps to now
            if (rest != null && !(live && bpm != null)) {
                Spacer(Modifier.height(16.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(air.divider))
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T("Resting", AirType.label, color = air.text2)
                    Spacer(Modifier.width(8.dp))
                    T("$rest bpm", AirType.num, color = air.text)
                    Spacer(Modifier.width(8.dp))
                    // 5.2 row 16 (P-16): the one usual (YourUsual.rest), as Today, Trends and the headline judge it
                    val vs = YourUsual.rest(s)
                    if (vs != null) {
                        Box(Modifier.size(8.dp).clip(Radius.full).background(toneColors(vs.tone).first))
                        Spacer(Modifier.width(6.dp))
                        T(vs.line, AirType.secondary, Modifier.weight(1f), color = air.text2, maxLines = 2)
                    } else Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** The live dot: red and breathing while live, grey otherwise. */
@Composable
private fun LiveDot(live: Boolean) {
    val still = LocalStill.current
    val col = if (live) air.live else air.outline
    if (!live || still) { Box(Modifier.size(10.dp).clip(Radius.full).background(col)); return }
    val t = rememberInfiniteTransition(label = "live-dot")
    val k = t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "live-dot-a")
    // read in the layer only: the dot breathes without recomposing
    Box(Modifier.size(10.dp).graphicsLayer { alpha = k.value }.clip(Radius.full).background(col))
}

/** "Zone 2 · Easy" on a tint of the zone's colour. */
@Composable
private fun ZoneTag(z: Int) {
    val c = zoneCol(z)
    Row(Modifier.heightIn(min = 28.dp).clip(Radius.full).background(c.copy(alpha = 0.18f)).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(Radius.full).background(c))
        Spacer(Modifier.width(6.dp))
        T("Zone $z · ${ZONE_WORDS[z]}", AirType.label, color = air.text, maxLines = 1)
    }
}

/** A heart that beats at the live rate (a lub and a dub); still in renders and with animations off. */
@Composable
private fun BeatingHeart(bpm: Int, col: Color) {
    val still = LocalStill.current
    val mod = Modifier.size(48.dp)
    if (still || bpm <= 0) { Icon(Icons.Rounded.Favorite, null, mod, tint = col); return }
    val period = (60_000 / bpm.coerceIn(30, 220) / 5) * 5
    val t = rememberInfiniteTransition(label = "beat")
    val k = t.animateFloat(
        1f, 1f,
        infiniteRepeatable(keyframes {
            durationMillis = period
            1f at 0
            1.16f at (period * 0.12f).toInt()
            0.98f at (period * 0.28f).toInt()
            1.07f at (period * 0.40f).toInt()
            1f at (period * 0.62f).toInt()
        }),
        label = "beat-k",
    )
    Icon(Icons.Rounded.Favorite, null, mod.graphicsLayer { scaleX = k.value; scaleY = k.value }, tint = col)
}

/**
 * The five zones side by side, each as wide as its bpm span from resting to your maximum; the zone you are in at full
 * colour, the others faded; a marker at the bpm; each zone's first bpm under its edge.
 */
@Composable
private fun ZoneGauge(z: Zones, bpm: Int) {
    val tm = rememberTextMeasurer(cacheSize = 16)
    val c = air
    val cols = (1..5).map { zoneCol(it) }
    val lab = AirType.secondary.copy(fontSize = 12.sp, lineHeight = 16.sp, color = c.text2, fontFeatureSettings = "tnum")
    val cur = z.zoneOf(bpm)
    Canvas(Modifier.fillMaxWidth().height(44.dp).clearAndSetSemantics { }) {
        val dp = density
        // six equal parts (below zone 1, then zones 1 to 5); a bpm sits in its part by where it falls in that zone's span
        val lo = min(z.rest.toFloat(), z.bounds[0] - 1f); val hi = max(z.max.toFloat(), z.bounds.last() + 1f)
        val edges = listOf(lo) + z.bounds.map { it.toFloat() } + listOf(hi)
        fun x(v: Float): Float {
            val k = (0..5).firstOrNull { v < edges[it + 1] } ?: 5
            val span = edges[k + 1] - edges[k]
            val f = if (span > 0f) ((v - edges[k]) / span).coerceIn(0f, 1f) else 0f
            return (k + f) / 6f * size.width
        }
        val top = 14f * dp; val h = 8f * dp; val gap = 2f * dp
        for (k in 0..5) {
            val x0 = x(edges[k]) + (if (k == 0) 0f else gap / 2); val x1 = x(edges[k + 1]) - (if (k == 5) 0f else gap / 2)
            if (x1 <= x0) continue
            val col = if (k == 0) c.grid else cols[k - 1].copy(alpha = if (k == cur) 1f else 0.38f)
            drawRoundRect(col, Offset(x0, top), Size(x1 - x0, h), CornerRadius(h / 2))
        }
        // the marker: a notch above the bar and a line through it
        val mx = x(bpm.toFloat().coerceIn(lo, hi)).coerceIn(2f * dp, size.width - 2f * dp)
        val p = Path().apply { moveTo(mx - 6f * dp, 2f * dp); lineTo(mx + 6f * dp, 2f * dp); lineTo(mx, 10f * dp); close() }
        drawPath(p, c.text)
        drawLine(c.text, Offset(mx, top - 2f * dp), Offset(mx, top + h + 2f * dp), 2f * dp, StrokeCap.Round)
        // each zone's first bpm under its edge (dropped where two would touch)
        var lastR = -1e9f
        z.bounds.forEach { b ->
            val r = tm.measure("$b", lab)
            val lx = (x(b.toFloat()) - r.size.width / 2f).coerceIn(0f, size.width - r.size.width)
            if (lx > lastR + 12f * dp) { drawText(r, topLeft = Offset(lx, top + h + 4f * dp)); lastR = lx + r.size.width }
        }
    }
}

/** The last 3 minutes, second by second, in the zones' colours. */
@Composable
private fun LiveTrace(hist: List<Int>, z: Zones?) {
    val pts = hist.takeLast(180).filter { it > 0 }
    if (pts.size < 2) return
    val c = air
    val zc = (0..5).map { zoneCol(it) }
    val lo = pts.min(); val hi = pts.max()
    Row(verticalAlignment = Alignment.CenterVertically) {
        T("Last 3 minutes", AirType.secondary, Modifier.weight(1f), color = air.text2)
        T(Fmt.range(lo, hi) + " bpm", AirType.secondary, color = air.text2)
    }
    Spacer(Modifier.height(6.dp))
    Canvas(Modifier.fillMaxWidth().height(64.dp).clearAndSetSemantics { }) {
        val dp = density
        val yLo = lo - 4f; val yHi = max(hi + 4f, yLo + 16f)
        fun x(i: Int) = i * size.width / (pts.size - 1)
        fun y(v: Number) = size.height - (v.toFloat() - yLo) / (yHi - yLo) * size.height
        val area = Path().apply {
            moveTo(0f, size.height)
            pts.forEachIndexed { i, v -> lineTo(x(i), y(v)) }
            lineTo(size.width, size.height); close()
        }
        drawPath(area, Brush.verticalGradient(listOf(c.series.copy(alpha = 0.28f), c.series.copy(alpha = 0f)), 0f, size.height))
        zoneLine(pts.size, { x(it) }, { y(pts[it]) }, z, { y(it) }, zc, 2.5f * dp)
        val ex = x(pts.size - 1); val ey = y(pts.last())
        drawCircle(c.surface, 6f * dp, Offset(ex, ey))
        drawCircle(zc[z?.zoneOf(pts.last()) ?: 0], 4f * dp, Offset(ex, ey))
    }
}

/**
 * Draws the line through points 0 until [n] (NaN y = a gap) once per zone, each copy clipped to that zone's band of the
 * axis ([yOf] turns a bpm into y), so the colour changes exactly where the line crosses a zone's first bpm.
 */
private fun DrawScope.zoneLine(n: Int, x: (Int) -> Float, y: (Int) -> Float, zones: Zones?, yOf: (Float) -> Float, cols: List<Color>, width: Float) {
    val path = Path()
    var open = false
    for (i in 0 until n) {
        val yi = y(i)
        if (yi.isNaN()) { open = false; continue }
        if (!open) { path.moveTo(x(i), yi); open = true } else path.lineTo(x(i), yi)
    }
    val stroke = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    if (zones == null) { drawPath(path, cols[0], style = stroke); return }
    // band k: from bound k-1 (or far below) up to bound k (or far above); y grows downwards
    val edges = listOf(-1e4f) + zones.bounds.map { it.toFloat() } + listOf(1e4f)
    for (k in 0..5) {
        val top = yOf(edges[k + 1]).coerceIn(-1e5f, 1e5f); val bottom = yOf(edges[k]).coerceIn(-1e5f, 1e5f)
        clipRect(left = -width, top = top, right = size.width + width, bottom = bottom) { drawPath(path, cols[k], style = stroke) }
    }
}

// ---------------------------------------------------------------- 2. the graph

/** A day (or 6 hours, or 7 days) cut into about one point per 2 dp: the mean, low and high of each slice. */
private class HomeSeries(val fromMs: Long, val toMs: Long, val mean: FloatArray, val lo: FloatArray, val hi: FloatArray) {
    val n: Int get() = mean.size
    fun tAt(i: Int): Long = fromMs + ((toMs - fromMs) * (i + 0.5) / n).toLong()

    companion object {
        fun of(v: HrView, slices: Int, to: Long = v.win.toMs): HomeSeries {
            val from = v.win.fromMs
            val n = slices.coerceIn(24, 480)
            val sum = DoubleArray(n); val cnt = IntArray(n)
            val lo = FloatArray(n) { Float.NaN }; val hi = FloatArray(n) { Float.NaN }
            val m = v.min
            for (i in 0 until m.size) {
                val b = m.v[i]
                if (b.isNaN()) continue
                val t = m.tAt(i)
                if (t < from || t >= to) continue
                val k = ((t - from).toDouble() / (to - from) * n).toInt().coerceIn(0, n - 1)
                sum[k] += b; cnt[k]++
                val l = if (m.lo[i].isNaN()) b else m.lo[i]; val h = if (m.hi[i].isNaN()) b else m.hi[i]
                if (lo[k].isNaN() || l < lo[k]) lo[k] = l
                if (hi[k].isNaN() || h > hi[k]) hi[k] = h
            }
            val mean = FloatArray(n) { if (cnt[it] == 0) Float.NaN else (sum[it] / cnt[it]).toFloat() }
            return HomeSeries(from, to, mean, lo, hi)
        }
    }
}

/** The axis: whole tens a little beyond the data, at least 40 bpm tall, lines 10 to 50 apart (at most 6 of them). */
internal object HomeAxis {
    fun range(lo: Float, hi: Float): Pair<Int, Int> {
        var a = floor((lo - 5f) / 10f).toInt() * 10
        var b = ceil((hi + 5f) / 10f).toInt() * 10
        if (b - a < 40) { val mid = (a + b) / 2; a = (mid - 20).floorDiv10(); b = a + 40 }
        return max(a, 30) to max(b, max(a, 30) + 40)
    }
    fun step(a: Int, b: Int): Int = listOf(10, 20, 25, 30, 40, 50).firstOrNull { (b - a) / it <= 5 } ?: 50
    private fun Int.floorDiv10(): Int = Math.floorDiv(this, 10) * 10
}

@Composable
private fun rememberHomeView(s: UiState, pick: HrPick): HrView? {
    val src = LocalHeartDays.current
    val clock = LocalClock.current
    val zone = clock.zone
    // 5.2 V10: the day you are living (DayClock), as the merged heart day is
    val today = DayClock.today(clock)
    val zones = s.zones
    fun load(): HrView {
        val w = HrRanges.window(pick, clock.millis(), zone)
        val end = DayClock.dayOfMs(w.toMs - 1, zone, w.endMin)
        val rests = (src?.rests().orEmpty() + listOfNotNull(
            s.restLatest?.let { it.second to it.first },
            s.history?.let { h -> h.restingHr?.let { r -> (h.restAt ?: h.readAt).atZone(zone).toLocalDate() to r } },
        )).toMap()
        val dayOf: (LocalDate) -> HeartDay? = { d -> if (d == today) s.heartToday ?: src?.day(d) else src?.day(d) }
        return HrLoad.view(pick, clock.millis(), zone, zones, dayOf, RestPick.pick(end, rests), s.live3, src?.marks().orEmpty())
    }
    val reachesNow = pick.range.spanMs > 0 || HrRanges.window(pick, clock.millis(), zone).toMs > clock.millis()
    val key: Any? = if (reachesNow) s.heartStamp else null
    val inline = src == null || src.inline
    val loaded = if (inline) remember(pick, key, zones) { load() } else null
    val async by produceState<HrView?>(null, pick, key, zones, inline) {
        if (!inline) value = withContext(Dispatchers.Default) { load() }
    }
    return loaded ?: async
}

@Composable
internal fun HeartGraphPanel(s: UiState) {
    val nav = LocalNav.current
    val clock = LocalClock.current
    val today = DayClock.today(clock)
    val day = heartToday(s)
    val back = ChronoUnit.DAYS.between(day, today).toInt().coerceAtLeast(0)
    var rangeI by rememberSaveable { mutableStateOf(1) }
    val range = if (s.past) HrRange.DAY else HOME_RANGES[rangeI]
    val pick = HrPick(range, if (range == HrRange.DAY) back else 0)
    val v = rememberHomeView(s, pick)
    // P-18 (critic round 2): 24 h like every other clock time in the app (DESIGN.md 2, Fmt.clock)
    val c12 = remember(clock.zone) { Clock12(true, clock.zone) }
    val title = when (range) {
        HrRange.H6 -> "Last 6 hours"
        HrRange.D7 -> "Last 7 days"
        else -> if (back == 0) "Today" else heartDate(day)
    }
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)) {
        val bigText = LocalDensity.current.fontScale >= 1.3f // round 6 P-96: at exactly x1.3 too ("Heart rate · …" was cut)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(title, AirType.titleM, Modifier.semantics { heading() }, maxLines = if (bigText) 2 else 1)
                T("Heart rate · bpm", AirType.secondary, color = air.text2, maxLines = if (bigText) 2 else 1)
            }
            if (!s.past && !bigText) RangePills(rangeI) { rangeI = it }
        }
        // large text: the pills get their own row so the title is never cut
        if (!s.past && bigText) { Spacer(Modifier.height(8.dp)); RangePills(rangeI) { rangeI = it } }
        Spacer(Modifier.height(12.dp))
        // P-22 (critic round 2): with no band connected and no Health Connect the empty graph says what to turn on
        val noSrc = heartNoSource(s)
        val noSrcWords = heartNoSourceWords()
        HomeChart(v, s.zones, c12, if (heartLive(s)) s.bpm else null, when {
            noSrc -> noSrcWords
            // 6.0 P-39: the day's own numbers (resting, HRV ...) can still be there: say what is missing, not "no readings"
            back > 0 -> "No minute-by-minute heart from your band on ${heartDate(day)}. Its daily numbers (resting rate, HRV) are separate records and can still show."
            else -> "No heart readings in this range"
        })
        val st = v?.let { HomeHigh.of(it, if (heartLive(s)) s.bpm else null) }
        if (st != null && st.points > 0) {
            Spacer(Modifier.height(16.dp))
            HomeStats(st)
            // REDLINE shows today's minutes per zone in the rev counter's livery stripes above
            if (!LookNow.redline || s.past) ZoneTime(st)
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(air.divider))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).clickable(role = Role.Button) { nav.open("heartgraph") }.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.OpenInFull, null, Modifier.size(20.dp), tint = air.accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                T("Full graph", AirType.bodyStrong, color = air.accent)
                T("All ranges, styles, layers and compare", AirType.secondary, color = air.text2)
            }
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
        }
    }
}

/** Three small pills: 6 h, Day, 7 days. */
@Composable
private fun RangePills(sel: Int, onPick: (Int) -> Unit) {
    Row(Modifier.clip(Radius.full).background(air.surface2).padding(3.dp)) {
        HOME_RANGES.forEachIndexed { i, r ->
            val on = i == sel
            Box(
                Modifier.heightIn(min = 40.dp).clip(Radius.full).background(if (on) air.accentC else Color.Transparent)
                    .clickable(role = Role.RadioButton) { onPick(i) }
                    .semantics { contentDescription = r.chip + if (on) ", selected" else "" }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { T(r.chip, AirType.label, color = if (on) air.onAccentC else air.text, maxLines = 1) }
        }
    }
}

/**
 * The graph: its axis fitted to the data, the line in its zone's colour over a soft fill, sleep and recordings as
 * tints, High and Low on the line, the resting line, a zone ladder on the right edge, the now dot, and a readout under
 * a finger (drag along the line). Draws in left to right once (0.9 s), then stays still.
 */
@Composable
private fun HomeChart(v: HrView?, zones: Zones?, c12: Clock12, liveBpm: Int?, emptyWords: String) {
    val live = liveBpm != null
    val c = air
    val still = LocalStill.current
    val ld = LocalDensity.current
    val tm = rememberTextMeasurer(cacheSize = 48)
    // the graph's own labels grow with the text size up to 1.5x, so large text never pushes them into the line
    val fs = ld.fontScale
    val cap = min(fs, 1.5f) / fs
    val axis = AirType.secondary.copy(fontSize = (12f * cap).sp, lineHeight = (16f * cap).sp, color = c.text2, fontFeatureSettings = "tnum")
    val tag = AirType.secondary.copy(fontSize = (12f * cap).sp, lineHeight = (16f * cap).sp, color = c.text2, fontWeight = FontWeight.Medium)
    val strong = AirType.label.copy(fontSize = (14f * cap).sp, lineHeight = (20f * cap).sp, color = c.text, fontFeatureSettings = "tnum")
    val zc = (0..5).map { zoneCol(it) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    // about one point per 2 px: a day's line is 3-minute slices, so a short peak keeps its height
    val slices = max(24, ((constraints.maxWidth - 40f * ld.density) / 2f).toInt())
    // today ends an hour or two after now (at least 6 hours shown), so the morning fills the graph instead of its left half
    val hs = remember(v, slices, liveBpm) {
        v?.let {
            val end = if (it.pick.range == HrRange.DAY && it.win.toMs > it.nowMs)
                min(it.win.toMs, max(it.win.fromMs + 6 * 3_600_000L, Instant.ofEpochMilli(it.nowMs).atZone(c12.zone).truncatedTo(ChronoUnit.HOURS).plusHours(2).toInstant().toEpochMilli()))
            else it.win.toMs
            val h = HomeSeries.of(it, slices, end)
            // 6 hours and a day: the slices holding the day's high and low draw through them, so their pins sit on the line
            if (end - it.win.fromMs <= 86_400_000L + 3_600_000L) {
                fun at(t: Long) = ((t - h.fromMs).toDouble() / (h.toMs - h.fromMs) * h.n).toInt()
                val sx = HomeHigh.of(it, liveBpm) // 6.0 C-74: a fresh live beat over the day's high is the high
                sx.high?.let { v0 -> at(sx.highAt).takeIf { k -> k in 0 until h.n }?.let { k -> h.mean[k] = v0.toFloat() } }
                it.stats.low?.let { v0 -> at(it.stats.lowAt).takeIf { k -> k in 0 until h.n }?.let { k -> h.mean[k] = v0.toFloat() } }
            }
            // live: the newest slice ends at the live bpm, so the line ends at the panel's number and the now-dot sits on it
            val at = it.lastAt
            if (liveBpm != null && at != null && it.nowMs - at <= 3 * 60_000L && at in h.fromMs until h.toMs) {
                val k = ((at - h.fromMs).toDouble() / (h.toMs - h.fromMs) * h.n).toInt().coerceIn(0, h.n - 1)
                h.mean[k] = liveBpm.toFloat()
            }
            h
        }
    }
    val drawIn = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(v != null) { if (v != null && !still) drawIn.animateTo(1f, tween(900, easing = Motion.decelerate)) }
    var scrubX by remember { mutableFloatStateOf(-1f) }
    val pulse = if (!still && live) {
        val t = rememberInfiniteTransition(label = "now")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "now-ring")
    } else null
    // where the live now-dot was drawn: the ring around it animates on its own layer, so the graph is not redrawn per frame
    val nowAt = remember { floatArrayOf(-1f, -1f) }
    val empty = v == null || v.empty || hs == null
    val talk = when {
        v == null -> "Heart rate graph, loading."
        v.empty -> "Heart rate graph. $emptyWords."
        else -> "Heart rate graph. Low ${v.stats.low}, average ${v.stats.avg}, high ${v.stats.high} bpm."
    }
    val ch = if (v != null && v.empty) 96.dp else 232.dp
    Box(Modifier.fillMaxWidth().height(ch)) {
        Canvas(
            Modifier.fillMaxWidth().height(ch).semantics { contentDescription = talk }
                // a drag along the graph moves the readout (it stays when the finger lifts); a tap puts it there or clears it.
                // A vertical scroll over the graph never shows it.
                .pointerInput(hs) { detectHorizontalDragGestures(onDragStart = { scrubX = it.x }) { ch, _ -> scrubX = ch.position.x } }
                .pointerInput(hs) { detectTapGestures(onTap = { o -> scrubX = if (scrubX >= 0f) -1f else o.x }) },
        ) {
            val dp = density
            nowAt[0] = -1f
            val padT = 28f * dp; val padB = 24f * dp
            val L = 0f; val R = size.width - 40f * dp
            val plotH = size.height - padT - padB
            val bottom = padT + plotH
            if (empty || hs == null || v == null) {
                val r = tm.measure(if (v == null) "" else emptyWords, tag.copy(fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center),
                    constraints = Constraints(maxWidth = max(1f, size.width - 32f * dp).toInt()))
                drawRoundRect(c.surface2, Offset(0f, 8f * dp), Size(size.width, size.height - 16f * dp), CornerRadius(12f * dp))
                drawText(r, topLeft = Offset((size.width - r.size.width) / 2f, (size.height - r.size.height) / 2f))
                return@Canvas
            }
            val vals = (0 until hs.n).mapNotNull { i -> hs.mean[i].takeIf { !it.isNaN() } }
            if (vals.isEmpty()) return@Canvas
            val (yLo0, yHi) = HomeAxis.range(min(vals.min(), (v.stats.low ?: 999).toFloat()), max(max(vals.max(), (v.stats.high ?: 0).toFloat()), (liveBpm ?: 0).toFloat()))
            // 6.0 P-49: the axis stays fitted to the day's low (the 5.0 rule); a low near the bottom puts its number beside
            // the dot (pin), never 20 bpm of empty chart under it
            val yLo = yLo0
            val step = HomeAxis.step(yLo, yHi)
            fun y(b: Float) = bottom - (b - yLo) / (yHi - yLo) * plotH
            fun xT(t: Long) = L + (t - hs.fromMs).toFloat() / (hs.toMs - hs.fromMs) * (R - L)
            fun xI(i: Int) = L + (i + 0.5f) / hs.n * (R - L)
            // sleep and recordings: tints under everything
            v.marks.forEach { m ->
                val x0 = xT(m.fromMs).coerceIn(L, R); val x1 = xT(m.toMs).coerceIn(L, R)
                if (x1 - x0 < 1f) return@forEach
                val col = if (m.kind == MarkKind.SLEEP) c.surface2 else c.accentC
                drawRect(col, Offset(x0, padT), Size(x1 - x0, plotH))
                val word = if (m.kind == MarkKind.SLEEP) "Sleep" else "Recording"
                val r = tm.measure(word, tag)
                if (x1 - x0 > r.size.width + 8f * dp) drawText(r, topLeft = Offset(x0 + 4f * dp, padT + 4f * dp))
            }
            // grid and its labels on the right
            // round 5 C-122: the grid on round numbers (multiples of the step), not from the fitted floor
            var g = Math.floorDiv(yLo + step - 1, step) * step
            while (g <= yHi) {
                drawLine(c.grid, Offset(L, y(g.toFloat())), Offset(R, y(g.toFloat())), 1f * dp)
                val r = tm.measure("$g", axis)
                drawText(r, topLeft = Offset(R + 10f * dp, y(g.toFloat()) - r.size.height / 2f))
                g += step
            }
            // the zone ladder: a thin bar on the right edge in each zone's colour
            if (zones != null) {
                val edges = listOf(yLo.toFloat()) + zones.bounds.map { it.toFloat() } + listOf(yHi.toFloat())
                for (k in 0..5) {
                    val a = edges[k].coerceIn(yLo.toFloat(), yHi.toFloat()); val b = edges[k + 1].coerceIn(yLo.toFloat(), yHi.toFloat())
                    if (b <= a) continue
                    drawRect(if (k == 0) c.grid else zc[k], Offset(R + 3f * dp, y(b)), Size(3f * dp, y(a) - y(b)))
                }
            }
            // the resting line
            val rest0 = v.rest?.first?.takeIf { it in yLo..yHi }
            rest0?.let { r0 -> drawLine(c.outline, Offset(L, y(r0.toFloat())), Offset(R, y(r0.toFloat())), 1f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * dp, 4f * dp))) }
            // the time axis
            val span = hs.toMs - hs.fromMs
            val tickMs = when {
                span <= 6 * 3_600_000L + 1 -> 2 * 3_600_000L
                span <= 13 * 3_600_000L -> 3 * 3_600_000L
                span <= 86_400_000L + 3_600_000L -> 6 * 3_600_000L
                else -> 86_400_000L
            }
            val off = c12.zone.rules.getOffset(Instant.ofEpochMilli(hs.fromMs)).totalSeconds * 1000L
            var t = ((hs.fromMs + off) / tickMs + 1) * tickMs - off
            if (span > 86_400_000L + 3_600_000L) t = ((hs.fromMs + off) / tickMs) * tickMs - off + tickMs / 2
            var lastR = -1e9f
            while (t < hs.toMs) {
                val x = xT(t)
                val label = if (span > 86_400_000L + 3_600_000L) Instant.ofEpochMilli(t).atZone(c12.zone).dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK)
                else c12.tick(t, false)
                val r = tm.measure(label, axis)
                val lx = (x - r.size.width / 2f).coerceIn(L, R - r.size.width)
                if (lx > lastR + 6f * dp) { drawText(r, topLeft = Offset(lx, bottom + 6f * dp)); lastR = lx + r.size.width }
                t += tickMs
            }
            val k = drawIn.value
            clipRect(left = L, top = 0f, right = L + (R - L) * k, bottom = size.height) {
                // 7 days: each slice's low to high as a soft band behind the line
                if (span > 86_400_000L + 3_600_000L) for (i in 0 until hs.n) {
                    if (hs.lo[i].isNaN()) continue
                    val x = xI(i)
                    drawLine(c.series.copy(alpha = 0.22f), Offset(x, y(hs.hi[i])), Offset(x, y(hs.lo[i])), max(1f, (R - L) / hs.n), StrokeCap.Butt)
                }
                // the fill under each run
                var i = 0
                while (i < hs.n) {
                    if (hs.mean[i].isNaN()) { i++; continue }
                    var j = i
                    while (j + 1 < hs.n && !hs.mean[j + 1].isNaN()) j++
                    if (j > i) {
                        val p = Path().apply {
                            moveTo(xI(i), bottom)
                            for (q in i..j) lineTo(xI(q), y(hs.mean[q]))
                            lineTo(xI(j), bottom); close()
                        }
                        drawPath(p, Brush.verticalGradient(listOf(c.series.copy(alpha = 0.26f), c.series.copy(alpha = 0.02f)), padT, bottom))
                    }
                    i = j + 1
                }
                zoneLine(hs.n, { xI(it) }, { q -> hs.mean[q].let { if (it.isNaN()) Float.NaN else y(it) } }, zones, { y(it) }, zc, 2.5f * dp)
            }
            // High and Low on the line (6 hours and a day)
            if (k >= 1f && span <= 86_400_000L + 3_600_000L) {
                val sx = HomeHigh.of(v, liveBpm) // 6.0 C-74: the line never ends above its own High pin
                sx.high?.let { h -> pin(tm, strong, c, xT(sx.highAt).coerceIn(L, R), y(h.toFloat()), "$h", up = true, L = L, R = R, top = 0f, bottom = bottom, dp = dp) }
                v.stats.low?.let { l -> if (l != sx.high) pin(tm, strong, c, xT(v.stats.lowAt).coerceIn(L, R), y(l.toFloat()), "$l", up = false, L = L, R = R, top = 0f, bottom = bottom, dp = dp) }
            }
            // now: while live, the live bpm at now (the same number as the panel), joined to the line, ringed; not live, the
            // newest point in grey with no ring
            v.lastAt?.let { at ->
                if (hs.toMs - at < 0 || v.nowMs - at > 3 * 60_000L) return@let
                val q = ((at - hs.fromMs).toDouble() / (hs.toMs - hs.fromMs) * hs.n).toInt().coerceIn(0, hs.n - 1)
                val lastI = (q downTo max(0, q - 6)).firstOrNull { !hs.mean[it].isNaN() } ?: return@let
                if (liveBpm != null) {
                    val nx = xI(lastI); val ny = y(hs.mean[lastI])
                    nowAt[0] = nx; nowAt[1] = ny
                    drawCircle(c.surface, 7f * dp, Offset(nx, ny))
                    drawCircle(c.live, 5f * dp, Offset(nx, ny))
                } else {
                    val nx = xI(lastI); val ny = y(hs.mean[lastI])
                    drawCircle(c.surface, 6f * dp, Offset(nx, ny))
                    drawCircle(c.text2, 4f * dp, Offset(nx, ny))
                }
            }
                    rest0?.let { r0 ->
                // 3 dp under the dashed line at its right end; above it only when under would cross the time axis
                // 6.0 C-66: the resting line says its day when it is not the day on view
                val rd = v.rest?.second
                val vd = v.win.days.lastOrNull()
                val r = tm.measure("Resting $r0" + if (rd != null && vd != null && rd != vd) " · " + HeartFacts.whenWords(rd, vd) else "", tag)
                val under = y(r0.toFloat()) + 3f * dp
                val ly = if (under + r.size.height <= bottom - 2f * dp) under else y(r0.toFloat()) - r.size.height - 3f * dp
                val lx = R - r.size.width - 2f * dp
                // never over the line: if any point under the label's box would cross it, the dashed line goes unlabelled
                // (the Resting tile has the number)
                val clash = (0 until hs.n).any { q ->
                    val m = hs.mean[q]
                    !m.isNaN() && xI(q) in (lx - 2f * dp)..(lx + r.size.width + 2f * dp) && y(m) in (ly - 2f * dp)..(ly + r.size.height + 2f * dp)
                }
                if (!clash) drawText(r, topLeft = Offset(lx, ly))
            }
            // the finger readout
            if (scrubX >= 0f) {
                val q = ((scrubX - L) / (R - L) * hs.n).toInt().coerceIn(0, hs.n - 1)
                val hit = (0..8).flatMap { d -> listOf(q - d, q + d) }.firstOrNull { it in 0 until hs.n && !hs.mean[it].isNaN() }
                if (hit != null) {
                    val x = xI(hit); val b = hs.mean[hit]
                    drawLine(c.text.copy(alpha = 0.6f), Offset(x, padT), Offset(x, bottom), 1f * dp)
                    drawCircle(c.surface, 7f * dp, Offset(x, y(b)))
                    drawCircle(zc[zones?.zoneOf(b.roundToInt()) ?: 0], 5f * dp, Offset(x, y(b)))
                    val words = "${b.roundToInt()} bpm · " + (if (span > 86_400_000L + 3_600_000L) Fmt.date(Instant.ofEpochMilli(hs.tAt(hit)).atZone(c12.zone).toLocalDate()) + " " else "") + c12.hm(hs.tAt(hit))
                    val r = tm.measure(words, strong)
                    val bw = r.size.width + 20f * dp; val bh = r.size.height + 10f * dp
                    val bx = (x - bw / 2f).coerceIn(0f, size.width - bw)
                    drawRoundRect(c.surface2, Offset(bx, 0f), Size(bw, bh), CornerRadius(bh / 2))
                    drawText(r, topLeft = Offset(bx + 10f * dp, 5f * dp))
                }
            }
        }
        if (pulse != null) Canvas(Modifier.fillMaxWidth().height(ch).clearAndSetSemantics { }) {
            val p = pulse.value
            // C-34 (critic round 2): no beat ring over the finger readout
            if (nowAt[0] >= 0f && scrubX < 0f) drawCircle(c.live.copy(alpha = (1f - p) * 0.5f), (6f + 14f * p) * density, Offset(nowAt[0], nowAt[1]))
        }
    }
    }
}

/**
 * A value pinned on the line: a ringed dot and its number above (high) or below (low); where that would leave the
 * plot (or cross the time axis) the number goes 8 dp beside the dot instead, on the side with room.
 */
private fun DrawScope.pin(tm: TextMeasurer, st: TextStyle, c: AirColors, x: Float, y: Float, words: String, up: Boolean, L: Float, R: Float, top: Float, bottom: Float, dp: Float) {
    drawCircle(c.surface, 5f * dp, Offset(x, y))
    drawCircle(c.text, 3.5f * dp, Offset(x, y))
    val r = tm.measure(words, st)
    val w = r.size.width; val h = r.size.height
    val ly = if (up) y - h - 6f * dp else y + 6f * dp
    val at = if (ly >= top && ly + h <= bottom - 2f * dp) Offset((x - w / 2f).coerceIn(L, R - w), ly)
    else Offset(if (x + 8f * dp + w <= R) x + 8f * dp else x - 8f * dp - w, (y - h / 2f).coerceIn(top, bottom - h))
    // round 5 C-122: the number sits on its own plate, so the day's line never runs through it
    drawRoundRect(c.surface, Offset(at.x - 3f * dp, at.y - 1f * dp), Size(w + 6f * dp, h + 2f * dp), CornerRadius(4f * dp))
    drawText(r, topLeft = at)
}

/** Low, Average and High in one row (resting is the labelled line on the graph and a tile). */
@Composable
private fun HomeStats(st: HrStats) {
    val items = listOf("Low" to st.low, "Average" to st.avg, "High" to st.high)
    val big = LocalDensity.current.fontScale > 1.3f
    val num = AirType.numL.copy(fontSize = 28.sp, lineHeight = 34.sp)
    @Composable fun Cell(label: String, value: Int?, m: Modifier) = Column(m.semantics(mergeDescendants = true) { }) {
        T(label, AirType.secondary, color = air.text2, maxLines = 1)
        T(value?.toString() ?: "–", num, color = if (value == null) air.text2 else air.text, maxLines = 1)
    }
    if (!big) Row(Modifier.fillMaxWidth()) { items.forEach { (l, v) -> Cell(l, v, Modifier.weight(1f)) } }
    else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (l, v) -> Cell(l, v, Modifier.fillMaxWidth()) }
    }
}

/**
 * Time in each zone as aligned rows, one per zone you were in (none = nothing shown): the zone's name, a bar by its
 * minutes against the longest, the minutes in fixed-width digits.
 */
@Composable
private fun ZoneTime(st: HrStats) {
    val zs = st.zones ?: return
    val mins = (1..5).map { z -> ((zs.getOrElse(z) { 0 }.toLong() * st.stepMs) / 60_000L).toInt() }
    val total = mins.sum()
    if (total <= 0) return
    val most = mins.max().coerceAtLeast(1)
    val big = LocalDensity.current.fontScale > 1.3f
    val talk = "Time in zones: " + (1..5).filter { mins[it - 1] > 0 }.joinToString(", ") { "${ZONE_WORDS[it]} ${Fmt.dur(mins[it - 1])}" } + "."
    Spacer(Modifier.height(16.dp))
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = talk }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("Time in zones", AirType.label, Modifier.weight(1f), color = air.text2)
            T(Fmt.dur(total), AirType.num, color = air.text)
        }
        for (z in 5 downTo 1) {
            val m = mins[z - 1]
            if (m <= 0) continue
            if (big) Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                // large text: the zone's name on its own line, the bar full width under it, the minutes at its right
                T(ZONE_WORDS[z], AirType.secondary, color = air.text)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(8.dp).clip(Radius.full).background(air.surface2)) {
                        Box(Modifier.fillMaxWidth(m.toFloat() / most).fillMaxHeight().clip(Radius.full).background(zoneCol(z)))
                    }
                    Spacer(Modifier.width(8.dp))
                    T(Fmt.dur(m), AirType.num, color = air.text, maxLines = 1)
                }
            } else Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                T("Zone $z · ${ZONE_WORDS[z]}", AirType.secondary, Modifier.width(136.dp), color = air.text, maxLines = 1)
                Spacer(Modifier.width(4.dp))
                Box(Modifier.weight(1f).height(8.dp).clip(Radius.full).background(air.surface2)) {
                    Box(Modifier.fillMaxWidth(m.toFloat() / most).fillMaxHeight().clip(Radius.full).background(zoneCol(z)))
                }
                T(Fmt.dur(m), AirType.num, Modifier.width(64.dp), color = air.text, maxLines = 1, align = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}

// ---------------------------------------------------------------- 3. your heart numbers

internal class HeartNum(
    val id: String, val icon: ImageVector, val title: String, val value: String?, val unit: String,
    val tone: Tone?, val words: String?, val spark: List<Double?>?, val need: Perm?,
    /** 0..1: a meter in place of the 30-day line (Stress: the score out of 100). */
    val meter: Float? = null,
)

/** 6.0 P-61 / C-74: the app's fitness age, never under "from your band": "fitness age about 36, a rough guide from VO2 max". */
internal fun fitAgeWords(age: Int): String = "fitness age about $age, a rough guide worked out from VO2 max"

/**
 * Round 8 P-125: the HEART tile's HRV line, "Balanced · range 38–42": the 7-night average's band is called its range, as
 * the HRV page calls it (round 7 C-156's window: the 30 nights before the 7). What the old line protected, and still
 * does: the status word and the band beside it are the 7-night status's own (hrvStatusWords), never last night's.
 */
internal fun hrvTileLine(hs: HrvStatus): String = "${hrvStatusWords(hs).second} · range ${Fmt.range(hs.norm.lo, hs.norm.hi)}"

@Composable
internal fun heartNums(s: UiState): List<HeartNum> {
    val ins = s.insight
    // 6.0 row 2 (C-66, P-30): one resting rate and one HRV, each with its date (HeartFacts), judged against the one usual
    val day = heartToday(s)
    val restD = HeartFacts.rest(s, day, heartZone)
    val rest = restD?.value
    val vs = if (restD?.date == day) YourUsual.rest(s, rest) else null
    val hrvD = HeartFacts.hrv(s, day)
    val hs = ins?.hrvStatus
    val hw = hs?.let { hrvStatusWords(it) }
    val ss = ins?.stressScore
    val sMin = ins?.stressToday
    // 6.0 row 2 (P-30): the newest recovery, from a test or a band workout, dated, against the usual of the month before it
    val rec = HeartFacts.recovery(s, day, heartZone)
    val f = ins?.fitness
    val vo2 = f?.vo2 ?: s.day?.vo2max
    return listOf(
        HeartNum(
            "history", Icons.Rounded.FavoriteBorder, "Resting", rest?.toString(), "bpm",
            vs?.tone,
            restD?.let { r ->
                if (r.date == day) vs?.line ?: if (s.past) "that morning" else "this morning"
                else HeartFacts.whenWords(r.date, day).replaceFirstChar { it.uppercase() } + if (s.past) "" else " · today's not synced yet"
            },
            ins?.year?.takeLast(30)?.map { it.rest }, needs("history", s),
        ),
        // the 7-night average is the number its tone and line describe (last night alone is on the HRV screen)
        // round 8 P-125: the 7-night average's band is its "range" (the HRV page's word, round 7 C-156's window: the 30 nights
        // before these 7); "usual" is only ever the one nightly usual (P-30), so the tile never names a second usual
        if (hs != null) HeartNum(
            "hrv", Icons.AutoMirrored.Rounded.ShowChart, "HRV · 7 nights", hs.avg7.roundToInt().toString(), "ms",
            hw!!.first, hrvTileLine(hs),
            hs.rolling.takeLast(30).map { it.value }, needs("hrv", s),
        ) else HeartNum(
            "hrv", Icons.AutoMirrored.Rounded.ShowChart, "HRV", hrvD?.value?.roundToInt()?.toString(), "ms",
            null, hrvD?.let { if (it.date == day) "last night" else LastNight.name(it.date) }, null, needs("hrv", s),
        ),
        HeartNum(
            "stress", Icons.Rounded.SelfImprovement, if (ss != null) "Stress score" else "Stress", ss?.score?.toString() ?: sMin?.toString(), if (ss == null && sMin != null) "min" else "",
            ss?.let { stressPill(it.score).first },
            // 6.0 row 3 (C-57, P-33): the app's own score says which way is good and who made it
            ss?.let { stressPill(it.score).second + " · higher = handling it better · worked out" } /* round 6 P-106 (3): one wording */ ?: sMin?.let { "stressed minutes" + (ins?.stressUsual?.let { u -> " · usual $u" } ?: "") },
            null, needs("stress", s), meter = ss?.score?.let { it.coerceIn(0, 100) / 100f },
        ),
        HeartNum(
            "recovery", Icons.Rounded.Timer, "Recovery", rec?.newest?.drop2?.toString(), "bpm drop",
            null, rec?.let { HeartFacts.recoveryWords(it, day, heartZone, s.past) },
            rec?.all?.takeLast(8)?.map { it.drop2.toDouble() }?.takeIf { it.size >= 2 }, null,
        ),
        HeartNum(
            // P-33: VO2 max with its unit and its 30-day change (the fitness age after it)
            "fitness", Icons.AutoMirrored.Rounded.DirectionsRun, "VO2 max", vo2?.let { Fmt.num(it, 1) }, "ml/kg/min",
            // 6.0 P-61 / C-74: the band's VO2 max and its change; the fitness age on its own line, as the app's rough guide
            // round 5 C-74: never a bare "–": no VO2 max yet says so, and a missing fitness age names what it needs
            null, ((f?.vo2Per30?.let { "${Fmt.change(it, 1)} in 30 days" } ?: "") + (f?.fitAge?.let { "\n" + fitAgeWords(it) }
                ?: if (vo2 != null && s.age == null) "\nfitness age needs your age (Settings > Your body and goals)" else "")).trim()
                .ifEmpty { if (vo2 == null) "No VO2 max from your band yet" else null },
            ins?.year?.takeLast(30)?.map { it.vo2 }, needs("fitness", s),
        ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeartNumbers(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val all = heartNums(s)
    val shown = all.filter { it.need == null && it.value != null }
    val locked = all.filter { it.need != null }
    val notYet = all.filter { it.need == null && it.value == null }
    SectionLabel("Your heart numbers")
    shown.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.cardGap)) {
            row.forEach { n -> NumTile(n, Modifier.weight(1f).fillMaxHeight(), wide = row.size == 1) }
        }
    }
    if (locked.isNotEmpty()) Panel {
        T("Needs access", AirType.label, color = air.text2)
        T(locked.joinToString(", ") { it.title }, AirType.body)
        Spacer(Modifier.height(12.dp))
        TonalButton("Turn on") { a.setup(SetupCmd.TurnOn(locked.first().need!!)) }
    }
    if (notYet.isNotEmpty()) Panel(padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        T("Not measured yet", AirType.label, color = air.text2)
        Spacer(Modifier.height(4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            notYet.forEach { n ->
                Row(
                    Modifier.heightIn(min = 48.dp).clip(Radius.full).clickable(role = Role.Button) { nav.open(n.id) }.padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(n.icon, null, Modifier.size(18.dp), tint = air.text2)
                    Spacer(Modifier.width(6.dp))
                    T(n.title, AirType.body, color = air.text)
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = air.text2)
                }
            }
        }
    }
}

/** A number tile: its name, the number, its 30-day line and one short line with its tone. */
@Composable
private fun NumTile(n: HeartNum, modifier: Modifier, wide: Boolean = false) {
    val nav = LocalNav.current
    val talk = n.title + ", " + (n.value ?: "–") + (if (n.unit.isNotEmpty()) " ${n.unit}" else "") + (n.words?.let { ", $it" } ?: "") + ". Double tap to open."
    // a 30-day line needs 5 points; fewer draws a ruler-straight line that looks made up
    val sp = n.spark?.takeIf { l -> l.count { it != null } >= 5 }
    // a tile alone on its row lies sideways: the number and its line on the left, the 30-day line on the right
    if (wide && LocalDensity.current.fontScale <= 1.3f) {
        Row(
            modifier.clip(Radius.card).background(air.surface).clickable(role = Role.Button) { nav.open(n.id) }
                .padding(16.dp).clearAndSetSemantics { contentDescription = talk },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(n.icon, null, Modifier.size(18.dp), tint = air.text2)
                    Spacer(Modifier.width(6.dp))
                    T(n.title, AirType.label, color = air.text2, maxLines = 1)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    T(n.value ?: "–", AirType.numL, color = air.text, maxLines = 1)
                    if (n.unit.isNotEmpty()) { Spacer(Modifier.width(4.dp)); T(n.unit, AirType.secondary, Modifier.padding(bottom = 6.dp), color = air.text2, maxLines = 1) }
                }
                n.words?.let { T(it, AirType.secondary, color = air.text2, maxLines = 2) }
            }
            if (sp != null) { Spacer(Modifier.width(12.dp)); Sparkline(sp, Modifier.size(132.dp, 48.dp)) }
        }
        return
    }
    Column(
        modifier.clip(Radius.card).background(air.surface).clickable(role = Role.Button) { nav.open(n.id) }
            .padding(16.dp).clearAndSetSemantics { contentDescription = talk },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(n.icon, null, Modifier.size(18.dp), tint = air.text2)
            Spacer(Modifier.width(6.dp))
            T(n.title, AirType.label, Modifier.weight(1f), color = air.text2, maxLines = if (LocalDensity.current.fontScale >= 1.3f) 2 else 1)
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            T(n.value ?: "–", AirType.numL, color = air.text, maxLines = 1)
            if (n.unit.isNotEmpty()) { Spacer(Modifier.width(4.dp)); T(n.unit, AirType.secondary, Modifier.padding(bottom = 6.dp), color = air.text2, maxLines = 1) }
        }
        Spacer(Modifier.weight(1f))
        if (sp != null) { Spacer(Modifier.height(6.dp)); Sparkline(sp, Modifier.fillMaxWidth().height(36.dp)) }
        n.meter?.let { m ->
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(8.dp).clip(Radius.full).background(air.surface2)) {
                Box(Modifier.fillMaxWidth(m.coerceIn(0.02f, 1f)).fillMaxHeight().clip(Radius.full).background(n.tone?.let { toneColors(it).first } ?: air.series))
            }
            Row { T("0", AirType.secondary, Modifier.weight(1f), color = air.text2); T("calm", AirType.secondary, color = air.text2); Spacer(Modifier.width(4.dp)); T("100", AirType.secondary, color = air.text2) }
        }
        if (n.words != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                n.tone?.let { Box(Modifier.size(8.dp).clip(Radius.full).background(toneColors(it).first)); Spacer(Modifier.width(6.dp)) }
                T(n.words, AirType.secondary, color = air.text2, maxLines = 2)
            }
        }
    }
}

// ---------------------------------------------------------------- 4. the rest, as rows

@Composable
internal fun HeartMore(s: UiState) {
    val nav = LocalNav.current
    val c = s.burn.alerts
    val today = heartToday(s)
    val cue = s.burn.cue?.takeIf { it.first in setOf(Cue.HIGH_STILL, Cue.LOW, Cue.LEFT_ZONE) && Instant.ofEpochMilli(it.second).atZone(heartZone).toLocalDate() == today }
    val lastTest = s.lab.results.lastOrNull { r -> LabKinds.tests.any { it.key == r.key } }
    // 4.11 O11: blood pressure, shown only once a reading exists
    BloodPressureCard(s)
    SectionLabel("More")
    RowGroup {
        ListRow(
            "Heart alerts", if (c.on) (cue?.let { "last alert ${heartClock(it.second)}" } ?: "no alert today") else "high while still, below a floor, out of zone",
            Icons.Rounded.NotificationsActive, value = if (c.on) "On" else "Off", chevron = true,
        ) { nav.open("alerts") }
        Divider(56.dp)
        ListRow("Your heart in your day", "meetings, apps, calls and noise against your heart", Icons.Rounded.CalendarMonth, chevron = true) { nav.open("context") }
        Divider(56.dp)
        ListRow(
            "Heart tests", lastTest?.let { r -> (LabKinds.tests.firstOrNull { it.key == r.key }?.name ?: "") + " · " + labWhen(r.t) } ?: "breathing, stand-up, walk test and ${LabKinds.tests.size - 3} more",
            Icons.Rounded.MonitorHeart, value = lastTest?.let { labValue(it) }, chevron = true,
        ) { nav.open("tests") }
    }
}

/** Heart graph: the full graph with every tool, its own screen. */
@Composable
internal fun HeartGraphScreen(s: UiState) = DetailScreen("Heart graph", dayHeartInfo(s)) { DayHeartCard(s) }

/**
 * 6.0 C-74: the range's numbers with a fresh live beat counted: the graph's line ends at the live bpm (within 3 min of the
 * newest minute), so a live beat above the minutes' high is the high: its pin and the High stat move to it (pure; R60_7Test).
 */
internal object HomeHigh {
    fun of(v: HrView, liveBpm: Int?): HrStats {
        val at = v.lastAt ?: return v.stats
        if (liveBpm == null || v.nowMs - at > 3 * 60_000L || liveBpm <= (v.stats.high ?: Int.MIN_VALUE)) return v.stats
        return v.stats.copy(high = liveBpm, highAt = at)
    }
}
