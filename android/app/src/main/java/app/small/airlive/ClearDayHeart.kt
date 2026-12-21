package app.small.airlive

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 4.1a: the all-day heart graph (Heart now and the Heart tab). Looks and motion follow tasks/4.1a-look-animated.md:
 * dotted zone lines, grey min-max bars per fixed time bin, a cyan line with a dark outline that takes a zone's colour
 * above that zone's line, gaps with their reason, High and Low pills, a beating now-dot, scrub with a readout and a
 * haptic tick at each zone line, range chips with a sliding pill, the time domain tweening between ranges, and an
 * overlay that folds each day onto one 00-24 axis. Every animated value is read in the draw phase.
 */

/** The days the graph reads (the engine gives the real ones; renders give made-up ones). [day] runs off the main thread. */
interface HeartDays : LaneSource {
    fun day(d: LocalDate): HeartDay?
    fun first(): LocalDate?
    /** The band's resting heart rate by day. */
    fun rests(): Map<LocalDate, Int>
    /** The band's sleep and the app's recordings, marked under the line. */
    fun marks(): List<HrMark> = emptyList()
    /** True for renders: data is read on the composing thread so a still frame already has it. */
    val inline: Boolean get() = false
}

val LocalHeartDays = staticCompositionLocalOf<HeartDays?> { null }

/**
 * Renders pin the motion: [openMs] since the card opened, a range change from [prev] at [change] (0..1), the overlay
 * fold at [fold] (0..1, null = the switch's own state), a scrub at [scrub] (0..1 of the plot), a zoom (window fractions).
 */
data class HrFx(
    val openMs: Float = 1e9f, val prev: HrPick? = null, val change: Float = 1f, val fold: Float? = null,
    val scrub: Float? = null, val zoom: Pair<Float, Float>? = null, val pick: HrPick? = null, val overlay: Boolean = false,
    /** 4.2b: the graph's style for a render (null = the setting's). */
    val style: HeartStyle? = null,
    /** 4.2c: a render's lanes, compare pick, multi-day mode, tapped hour cell and heat-map cell (null = the card's own). */
    val lanes: LaneSet? = null, val compare: ComparePick? = null, val mode: HrMode? = null,
    val hourSel: Int? = null, val heatSel: Pair<Int, Int>? = null,
    /** 5.2 row 16a: draw the layout before the redesign (the before render of a before / after pair; same data). */
    val oldLayout: Boolean = false,
)

val LocalHrFx = staticCompositionLocalOf<HrFx?> { null }

/** "How it is worked out" for the all-day graph. */
fun dayHeartInfo(s: UiState): InfoText = InfoText(
    what = "Your heart rate across the day, or any span back to the first day Air Live holds: one point a minute, every reading for the last 3 minutes.",
    how = "Two routes from the band are merged minute by minute: the readings Air Live gets live over Bluetooth while it holds the link, and the samples Google Health syncs into Health Connect. " +
        "Each minute shows the route with more readings in it; the two are never averaged. Each grey bar runs from the lowest to the highest reading in its block of time (20 minutes for a day, 2 hours for 5 days). " +
        "A stretch of 3 minutes or more without a reading is a gap: \"not synced yet\" after Health Connect's newest synced reading, \"band off\" where the band had nothing to sync." +
        (s.zones?.let { z -> " Dotted lines: where zones 1 to 5 start (" + z.bounds.joinToString(", ") + " bpm), from " + (if (z.threshold != null) "your threshold heart rate (${z.threshold} bpm)" else if (z.estimated) "220 − your age (an estimate) and your resting heart rate" else "your measured maximum and your resting heart rate") + "." } ?: ""),
    from = "Heart rate: your band, live over Bluetooth or synced by Google Health. Resting: your band's. Bars, gaps, zones and the numbers under the graph: worked out by Air Live.",
    good = "Air Live only holds the link while it is open or recording, so live readings cover those times; the rest of the day fills in when Google Health syncs." +
        (if (s.settings.heartStyle.pro) " Graph styles (Settings > Appearance, or the chip on the graph) change only the look. Your usual: the middle half of your readings in each half hour " +
            "over your last 4 of the same weekday (or the last 7 days when fewer are held); Telemetry's usual line is their median in each 5 minutes. Minutes in zone 2 and up and their streaks count minutes at zone 2 or higher; " +
            "a zone entry is the first of at least 2 such minutes after 3 below; the day high counts once a later minute is lower; personal best (30 days) is the lowest minute in the last 30 days (7 with readings needed). " +
            "Tap any number for its own line." else ""),
)

// ---------------------------------------------------------------- palette (the reference chart's colours, readable in both themes)

private class HrPal(
    val line: Color, val onLine: Color, val outline: Color, val bar: Color, val floor: Color, val zones: List<Color>,
    val pill: Color, val midnight: Color, val days: List<Color>, val pen: Color, val sleep: Color,
)

private val DARK_PAL = HrPal(
    line = Color(0xFF38C6F4), onLine = Color(0xFF06212C), outline = Color(0xFF07090C), bar = Color(0xFF42464E), floor = Color(0xFF4FC3F7),
    zones = listOf(Color(0xFF7FD8BE), Color(0xFF5BD16B), Color(0xFFF5B83D), Color(0xFFF28C4B), Color(0xFFF2736B)),
    pill = Color(0xFF2C3038), midnight = Color(0xFF5A5F68),
    days = listOf(Color(0xFFB39DDB), Color(0xFFF48FB1), Color(0xFFFFCC80), Color(0xFF80CBC4), Color(0xFFC5E1A5), Color(0xFFFFAB91)),
    pen = Color(0xFFBFF0FF), sleep = Color(0xFFA9B4F0),
)

private val LIGHT_PAL = HrPal(
    line = Color(0xFF0A78AD), onLine = Color(0xFFFFFFFF), outline = Color(0xFFFFFFFF), bar = Color(0xFFD3D8DF), floor = Color(0xFF2D8FD0),
    zones = listOf(Color(0xFF1B8A70), Color(0xFF2E8540), Color(0xFFA06600), Color(0xFFB4501A), Color(0xFFC0392F)),
    pill = Color(0xFFE9EDF2), midnight = Color(0xFF9AA2AE),
    days = listOf(Color(0xFF7357B8), Color(0xFFC2185B), Color(0xFFB26A00), Color(0xFF00796B), Color(0xFF558B2F), Color(0xFFBF360C)),
    pen = Color(0xFF7FD3F5), sleep = Color(0xFF4F5DB8),
)

@Composable
private fun hrPal(): HrPal = if (air.dark) DARK_PAL else LIGHT_PAL

/** The colour of zone [z] (0 = below zones: the floor's). */
private fun HrPal.zone(z: Int): Color = if (z in 1..5) zones[z - 1] else floor

/** The colour of overlay day [i] of [n]; today is always the line's cyan. */
private fun HrPal.day(i: Int, n: Int, today: Boolean): Color = if (today) line else days[i % days.size]

// ---------------------------------------------------------------- small maths

private val EASE_IN_OUT = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
private val EASE_OUT = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private fun seg(t: Float, a: Float, b: Float): Float = ((t - a) / (b - a)).coerceIn(0f, 1f)
private fun lerpF(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun lerpD(a: Double, b: Double, t: Float) = a + (b - a) * t
private fun overshoot(t: Float): Float { val c = 1.70158f; val x = t - 1f; return 1f + (c + 1f) * x * x * x + c * x * x }

/** Open timeline (ms): card rise 0-500, zone lines from 0 staggered 120, the line 300-1900, numbers count 300-1900. */
private const val PEN_A = 300f
private const val PEN_B = 1900f
private const val OPEN_END = 3200f

// ---------------------------------------------------------------- time words

internal class Clock12(val h24: Boolean, val zone: ZoneId) {
    fun hm(ms: Long, secs: Boolean = false): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val s = if (secs) ":%02d".format(t.second) else ""
        return if (h24) String.format(java.util.Locale.US, "%02d:%02d", t.hour, t.minute) + s
        else "${(t.hour + 11) % 12 + 1}:${"%02d".format(t.minute)}$s ${if (t.hour < 12) "am" else "pm"}"
    }
    /** An axis label: "6am" / "06:00", with minutes only when not on the hour. */
    fun tick(ms: Long, secs: Boolean): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        if (secs) return hm(ms, true)
        if (h24) return String.format(java.util.Locale.US, "%02d:%02d", t.hour, t.minute)
        val h = (t.hour + 11) % 12 + 1
        val ap = if (t.hour < 12) "am" else "pm"
        return if (t.minute == 0) "$h$ap" else "$h:${"%02d".format(t.minute)}$ap"
    }
}

/** P-22 (critic round 2): nothing can feed the heart graph: no band connected and no Health Connect access. */
internal fun heartNoSource(s: UiState): Boolean = !s.connected && needs("history", s) != null

internal const val HEART_NO_SOURCE = "Connect your band or turn on Health Connect to see your heart here"

/** P-22: the full graph's source line while nothing feeds it. */
internal const val HEART_NOTHING_YET = "Nothing connected yet"

/** [HEART_NO_SOURCE] in the app's language (canvas text does not pass through T()). */
@Composable
internal fun heartNoSourceWords(): String = LocalWords.current?.get(HEART_NO_SOURCE) ?: HEART_NO_SOURCE

/**
 * P-22: an empty graph's words centred on the plot (at most two lines across it) on the card's colour, so no grid line
 * runs through them; a short line sits as a label on the grid, a long one covers its band edge to edge.
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.emptyWords(
    tm: TextMeasurer, words: String, style: TextStyle, plotL: Float, w: Float, cy: Float, bg: Color, fg: Color,
) {
    val dp = density
    val l = tm.measure(words, style.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), constraints = androidx.compose.ui.unit.Constraints(maxWidth = max(1f, w).toInt()))
    var ink = 0f
    for (i in 0 until l.lineCount) ink = max(ink, l.getLineRight(i) - l.getLineLeft(i))
    val half = min(ink / 2f + 12f * dp, w / 2f + 4f * dp)
    val cx = plotL + w / 2f
    drawRoundRect(bg, Offset(cx - half, cy - l.size.height / 2f - 6f * dp), Size(2f * half, l.size.height + 12f * dp), CornerRadius(8f * dp))
    drawText(l, fg, Offset(cx - l.size.width / 2f, cy - l.size.height / 2f))
}

/** C-46 (critic round 2): canvas text skips T(), so a word hyphen in a tnum style is narrowed here ("Warm-up"). */
private fun TextMeasurer.tnum(text: String, style: TextStyle): TextLayoutResult = measure(Hyphen.narrow(text), style)

// ---------------------------------------------------------------- the card

private val pickSaver = Saver<HrPick, String>(
    save = { "${it.range.name},${it.back},${it.from ?: ""},${it.to ?: ""}" },
    restore = { s ->
        val p = s.split(',')
        HrPick(
            HrRange.entries.firstOrNull { it.name == p.getOrNull(0) } ?: HrRange.DAY, p.getOrNull(1)?.toIntOrNull() ?: 0,
            p.getOrNull(2)?.takeIf { it.isNotEmpty() }?.let(LocalDate::parse), p.getOrNull(3)?.takeIf { it.isNotEmpty() }?.let(LocalDate::parse),
        )
    },
)

/**
 * The view the graph shows and the one it is leaving (a range change), with every moving value. A render pins them
 * through [pin] (read in place of the animations, so a still frame needs no effect to have run).
 */
internal class HrShown {
    /** G22: the last point felt while scrubbing (one pulse per new point). */
    var feltAt = -1L
    var cur by mutableStateOf<HrView?>(null)
    var prev by mutableStateOf<HrView?>(null)
    var pin: HrFx? = null
    val changeA = Animatable(1f)
    val slideA = Animatable(1f)
    /** The visible part of the window as fractions (zoom and pan). */
    val v0A = Animatable(0f)
    val v1A = Animatable(1f)
    val foldA = Animatable(0f)
    var openT by mutableFloatStateOf(0f)
    var beatT by mutableFloatStateOf(0f)
    /** C-20: where the now-dot is (the big graph writes it, the small beat overlay reads it); NaN = not drawn. */
    var dotX by mutableFloatStateOf(Float.NaN)
    var dotY by mutableFloatStateOf(Float.NaN)
    var dotA by mutableFloatStateOf(1f)
    /** C-20: the beat overlay's buffer (no allocation per frame). */
    val ages = FloatArray(1)
    var scrubXs by mutableFloatStateOf(Float.NaN)
    val scrubAA = Animatable(0f)
    /** 5.2 row 16a: the wait before a lifted finger's minute goes back to now (a new touch cancels it). */
    var holdJob: kotlinx.coroutines.Job? = null
    /** The zone under the finger last frame (the haptic tick fires on a change); not state. */
    var lastZone = -1
    /** P-22: what an empty graph says when nothing feeds it (no band connected, no Health Connect); null = the usual line. */
    var noSource by mutableStateOf<String?>(null)

    val change: Float get() = pin?.change ?: changeA.value
    val slide: Float get() = if (pin != null) 1f else slideA.value
    val v0: Float get() = pin?.zoom?.first ?: v0A.value
    val v1: Float get() = pin?.zoom?.second ?: v1A.value
    fun fold(overlay: Boolean): Float = pin?.let { it.fold ?: if (overlay) 1f else 0f } ?: foldA.value
    val scrubX: Float get() = pin?.let { it.scrub ?: Float.NaN } ?: scrubXs
    val scrubA: Float get() = pin?.let { if (it.scrub != null) 1f else 0f } ?: scrubAA.value

    // 4.2b pro styles: the event clock (frame ms, read only in draw and layout), when each event's animation started
    // (absent = settled), the tapped number's one-line "how", and the scrub's magnetic snap
    var clockMs by mutableLongStateOf(0L)
    val evStart = HashMap<String, Long>()
    val evKnown = HashSet<String>()
    var evPick: HrPick? = null
    var why by mutableStateOf<String?>(null)
    /** The shown scrub (a fraction of the plot) while it glides to a snapped event; NaN = follow the finger. */
    val glideA = Animatable(Float.NaN, Float.VectorConverter)
    /** 0 -> 1 over 150 ms after a snap: the dot eases from 1.15 back to 1. */
    val snapA = Animatable(1f)
    var snapKey: String? = null
    var scrubDay = Long.MIN_VALUE
    /** Pro styles: the finger's place as a fraction of the plot. */
    val scrubRaw: Float get() = scrubX
    fun scrubDisp(target: Float): Float = if (pin != null || glideA.value.isNaN()) target else glideA.value
    val snapK: Float get() = if (pin != null) 1f else snapA.value

    // 4.2c: each lane's height factor (0..1 while it switches), the compare line's wipe
    val laneA = HashMap<Lane, Animatable<Float, AnimationVector1D>>()
    fun laneF(l: Lane, set: LaneSet): Float = if (pin != null) (if (l in set.on) 1f else 0f) else laneA[l]?.value ?: (if (l in set.on) 1f else 0f)
    val cmpA = Animatable(1f)
    val cmpK: Float get() = if (pin != null) 1f else cmpA.value
    /** ms since the view mode changed (Day ranges grow, heat rows fade in, the line draws in again); settled = 1e9. */
    var modeT by mutableFloatStateOf(1e9f)
    /** The open and mode clocks together: the earlier of the two. */
    val penT: Float get() = if (pin != null) openT else min(openT, modeT)
}

/**
 * The all-day heart graph with its range chips, title, arrows, overlay switch, stats and time in zones.
 * [s] gives today's merged day ([UiState.heartToday]), the last 3 minutes and the zones; past days come from [LocalHeartDays].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DayHeartCard(s: UiState, modifier: Modifier = Modifier) {
    val src = LocalHeartDays.current
    val fx = LocalHrFx.current
    val still = LocalStill.current
    val clock = LocalClock.current
    val zone = clock.zone
    val pal = hrPal()
    val zones = s.zones
    // 5.2 V10: the graph's today is the day you are living (DayClock), as the merged heart day is
    val today = DayClock.today(clock)
    // 4.2b: the graph's style (the setting; Broadcast by default); the chip on the graph moves to the next one
    val style = fx?.style ?: s.settings.heartStyle
    val pro = style.pro
    val acts = LocalActs.current
    var pick by rememberSaveable(stateSaver = pickSaver) { mutableStateOf(fx?.pick ?: HrPick()) }
    var overlay by rememberSaveable { mutableStateOf(fx?.overlay ?: false) }
    var picking by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    // P-18 (critic round 2): clock times are 24 h on every screen (DESIGN.md 2, Fmt.clock), the graph's too, whatever the
    // phone's 12 / 24-hour setting, so the Heart graph never reads "6:33 pm" beside an "18:33" elsewhere
    val c12 = remember(zone) { Clock12(true, zone) }
    // 4.2c: the data features' state: lanes from the settings, the compare day, the mode, the tapped hour / cell
    val h = remember { HrDataUi() }
    val laneSet = fx?.lanes ?: s.settings.lanes
    if (h.lanes != laneSet) h.lanes = laneSet
    h.setLanes = { acts.setting(SettingCmd.SetLanes(it)) }
    h.onNote = { acts.note(it) }
    if (fx != null) {
        fx.compare?.let { if (h.compare != it) h.compare = it }
        fx.mode?.let { if (h.mode != it) h.mode = it }
        if (h.hourSel != fx.hourSel) h.hourSel = fx.hourSel
        if (h.heatSel != fx.heatSel) h.heatSel = fx.heatSel
    }
    val cmpPick = h.compare

    fun load(p: HrPick): HrView {
        val w = HrRanges.window(p, clock.millis(), zone)
        val end = DayClock.dayOfMs(w.toMs - 1, zone, w.endMin)
        val rests = (src?.rests().orEmpty() + listOfNotNull(
            s.restLatest?.let { it.second to it.first },
            s.history?.let { h -> h.restingHr?.let { r -> (h.restAt ?: h.readAt).atZone(zone).toLocalDate() to r } },
        )).toMap()
        val dayOf: (LocalDate) -> HeartDay? = { d -> if (d == today) s.heartToday ?: src?.day(d) else src?.day(d) }
        val v = HrLoad.view(p, clock.millis(), zone, zones, dayOf, RestPick.pick(end, rests), s.live3, src?.marks().orEmpty())
        if (pro) v.pro = HrPro.extra(v, zones, zone, dayOf, rests)
        // 5.2 row 16a: the redesigned graph draws your usual as a band in the Clear style too
        else if (fx?.oldLayout != true && p.range != HrRange.LIVE) v.usual = HrPro.extra(v, zones, zone, dayOf, rests).usual
        // 4.2c: lanes, rises, recovery, zones by hour, day numbers, trends, the modes' data, the compare line, notes
        v.data = HrDataLoad.extra(v, zones, zone, dayOf, src, rests, cmpPick, { c12.hm(it) }, if (s.recording) s.sessionFrom else null)
        return v
    }

    // today's data moves the key once a minute (and the 3-minute chip every second); past ranges load once
    val reachesNow = pick.range.spanMs > 0 || HrRanges.window(pick, clock.millis(), zone).toMs > clock.millis()
    val liveKey: Any? = when {
        pick.range == HrRange.LIVE -> s.live3
        reachesNow -> s.heartStamp
        else -> null
    }
    // nothing to read from disk (no engine: today is already in memory), renders, or the 3-minute chip: read here
    val inline = fx != null || src == null || src.inline || pick.range == HrRange.LIVE
    val loaded = if (inline) remember(pick, liveKey, zones, pro, cmpPick, s.notesStamp) { load(pick) } else null
    val async by produceState<HrView?>(null, pick, liveKey, zones, inline, pro, cmpPick, s.notesStamp) {
        if (!inline) value = withContext(Dispatchers.Default) { load(pick) }
    }
    val view = loaded ?: async

    val shown = remember { HrShown().also { if (still) it.openT = 1e9f } }
    // P-22: nothing connected and no Health Connect: an empty graph says what to turn on
    val noSrc = if (heartNoSource(s)) heartNoSourceWords() else null
    if (shown.noSource != noSrc) shown.noSource = noSrc
    val pinned = fx != null
    shown.pin = fx
    // a pinned render: the views and the motion at fixed values
    val pinnedPrev = fx?.prev?.let { remember(it, pro) { load(it) } }
    if (pinned) {
        shown.cur = view
        shown.prev = pinnedPrev
        shown.openT = fx!!.openMs
    } else if ((still || shown.cur == null) && view != null && shown.cur !== view) {
        // the first data (and every change with animations off) shows at once
        shown.cur = view
        shown.prev = null
    }
    LaunchedEffect(view, pinned) {
        if (pinned) return@LaunchedEffect
        val v = view ?: return@LaunchedEffect
        val old = shown.cur
        if (old === v) return@LaunchedEffect
        when {
            old == null || still -> { shown.cur = v; shown.prev = null }
            old.pick != v.pick -> {
                shown.prev = old; shown.cur = v
                shown.v0A.snapTo(0f); shown.v1A.snapTo(1f)
                shown.changeA.snapTo(0f)
                shown.changeA.animateTo(1f, tween(if (pro) PRO_CHANGE_MS.toInt() else 1200, easing = LinearEasing))
                shown.prev = null
            }
            else -> {
                shown.prev = old; shown.cur = v
                shown.slideA.snapTo(0f)
                shown.slideA.animateTo(1f, tween(300, easing = EASE_OUT))
                shown.prev = null
            }
        }
    }
    // the open: starts with the first data, runs about 3 s (a pro style 1 s, again when the style changes), then stops
    LaunchedEffect(shown.cur != null, pinned, style) {
        if (pinned || shown.cur == null) return@LaunchedEffect
        if (still) { shown.openT = 1e9f; return@LaunchedEffect }
        val end = if (pro) PRO_OPEN_MS else OPEN_END
        shown.openT = 0f
        val t0 = withFrameMillis { it }
        while (shown.openT < end) withFrameMillis { shown.openT = (it - t0).toFloat() }
    }
    // 4.2b events (a zone entry, a confirmed day high ...): seen on open or after a range change = settled; a new one
    // while the screen is open starts its own animation on the event clock (frames only while one runs)
    if (pro && !pinned && !still) LaunchedEffect(shown.cur) {
        val v = shown.cur ?: return@LaunchedEffect
        // 4.2c: a new rise tag or a saved note animates on the same clock
        val keys = v.pro?.stats?.events?.map { it.key }.orEmpty() + v.data?.rises?.map { it.key }.orEmpty() + v.data?.notes?.map { it.key }.orEmpty()
        if (shown.evPick != v.pick) { shown.evPick = v.pick; shown.evKnown.clear(); shown.evKnown += keys; shown.evStart.clear(); return@LaunchedEffect }
        val fresh = keys.filter { it !in shown.evKnown }
        if (fresh.isEmpty()) return@LaunchedEffect
        val t0 = withFrameMillis { it }
        fresh.forEach { shown.evStart[it] = t0; shown.evKnown += it }
        shown.clockMs = t0
        while (shown.clockMs - t0 < 1200) withFrameMillis { shown.clockMs = it }
    }
    // 4.2c: a lane switched on grows LONG 250 DEC, 40 ms apart; off, the same reversed (ACC)
    Lane.entries.forEach { l -> shown.laneA.getOrPut(l) { Animatable(if (l in laneSet.on) 1f else 0f) } }
    LaunchedEffect(laneSet.on, pinned) {
        val changed = Lane.entries.filter { l -> shown.laneA.getValue(l).targetValue != (if (l in laneSet.on) 1f else 0f) }
        changed.forEachIndexed { i, l ->
            val to = if (l in laneSet.on) 1f else 0f
            launch {
                if (still || pinned) shown.laneA.getValue(l).snapTo(to)
                else { kotlinx.coroutines.delay(40L * i); shown.laneA.getValue(l).animateTo(to, tween(Motion.LONG, easing = if (to > 0f) Motion.decelerate else Motion.accelerate)) }
            }
        }
    }
    // the compare day wipes in left to right (SCREEN 300 STD) once its line has loaded
    val cmpShown = shown.cur?.data?.compare?.pick
    LaunchedEffect(cmpShown) {
        if (cmpShown == null || still || pinned) { shown.cmpA.snapTo(1f); return@LaunchedEffect }
        shown.cmpA.snapTo(0f); shown.cmpA.animateTo(1f, tween(Motion.SCREEN, easing = Motion.standard))
    }
    // a heat-map cell tapped twice opens its day; once that day shows, zoom to the hour (SCREEN 300 STD)
    var pendingZoom by remember { mutableStateOf<Pair<HrPick, Pair<Float, Float>>?>(null) }
    LaunchedEffect(shown.cur, pendingZoom) {
        val pz = pendingZoom ?: return@LaunchedEffect
        if (shown.cur?.pick != pz.first) return@LaunchedEffect
        pendingZoom = null
        if (still || pinned) { shown.v0A.snapTo(pz.second.first); shown.v1A.snapTo(pz.second.second); return@LaunchedEffect }
        kotlinx.coroutines.delay(PRO_CHANGE_MS.toLong())
        launch { shown.v0A.animateTo(pz.second.first, tween(Motion.SCREEN, easing = Motion.standard)) }
        shown.v1A.animateTo(pz.second.second, tween(Motion.SCREEN, easing = Motion.standard))
    }
    // the view mode in effect; a change runs the mode clock (bars grow, heat rows fade in, the line draws in again)
    val mode = effMode(h.mode, pick, shown.cur?.win?.days?.size ?: 0)
    val lastMode = remember { arrayOf(mode) }
    LaunchedEffect(mode, pinned) {
        if (pinned || still || lastMode[0] == mode) { lastMode[0] = mode; return@LaunchedEffect }
        lastMode[0] = mode
        if (mode != HrMode.HEAT) h.heatSel = null
        shown.modeT = 0f
        val t0 = withFrameMillis { it }
        while (shown.modeT < 1500f) withFrameMillis { shown.modeT = (it - t0).toFloat() }
        shown.modeT = 1e9f
    }
    // the overlay fold: each day 700 ms, 110 ms apart
    val nDays = shown.cur?.days?.size ?: 0
    LaunchedEffect(overlay, pinned) {
        if (pinned) return@LaunchedEffect
        val target = if (overlay) 1f else 0f
        if (still) shown.foldA.snapTo(target)
        else shown.foldA.animateTo(target, tween(if (pro) proFoldMs(nDays).toInt() else 700 + 110 * max(0, nDays - 1), easing = LinearEasing))
    }
    // the now-dot beats with the band: a frame loop only while live and on screen
    val live = heartLive(s) && view?.let { v -> v.lastAt?.let { clock.millis() - it < 3 * 60_000L } == true } == true
    val beats = LocalBeats.current
    val pulseAt = LocalPulseAt.current
    // 5.1.3: only while Air Live is on screen (its 150 ms wait for a beat went on after the screen went off)
    val started = rememberStarted()
    if (pulseAt != null) shown.beatT = pulseAt
    // round 5 C-92: Lite (battery saver, a slow or hot phone) keeps the live dot still, as the beat pulse does
    else if (live && !still && !Lite.on && !pinned && started) LaunchedEffect(beats, pro) {
        if (!pro) while (true) withFrameNanos { now -> shown.beatT = ((now - Band.clockStartNanos) / 1e9).toFloat() }
        // a pro style's dot only moves during a beat's pulse (min(0.4 RR, 300 ms)): sleep until the next known beat
        while (true) {
            val t = ((System.nanoTime() - Band.clockStartNanos) / 1e9).toFloat()
            val nx = beats.next(t)
            if (nx < 0f) { kotlinx.coroutines.delay(150); continue }
            if (nx > 0.02f) kotlinx.coroutines.delay((nx * 1000f).toLong())
            val rr = beats.rr(t + nx).takeIf { it > 0f } ?: 1f
            val end = System.nanoTime() + ((min(0.4f * rr, 0.3f) + 0.04f) * 1e9f).toLong()
            do { withFrameNanos { now -> shown.beatT = ((now - Band.clockStartNanos) / 1e9).toFloat() } } while (System.nanoTime() < end)
        }
    }

    val density = LocalDensity.current
    val rise = with(density) { 24.dp.toPx() }
    val cur = shown.cur
    Column(
        modifier.fillMaxWidth().graphicsLayer {
            val k = EASE_OUT.transform(seg(shown.openT, 0f, 500f))
            translationY = (1f - k) * rise
            alpha = if (cur == null && !still) 0f else k
        },
    ) {
        RangeChips(pick.range, pal, pro) { r ->
            if (r == HrRange.CUSTOM) picking = true
            else { pick = HrPick(r); if (!r.multiDay || r.days > 7) overlay = false }
        }
        Spacer(Modifier.height(12.dp))
        val first = src?.first()
        val onScale: (Boolean, Long) -> Unit = { out, at ->
            // G16: a pinch past the range's edges (or into one day of several) steps the same graph to the next scale
            val next = if (out) HrScale.out(pick, at, clock.millis(), zone) else HrScale.into(pick, at, clock.millis(), zone)
            if (next != null && next != pick) { pick = next; if (!next.range.multiDay || next.range.days > 7) overlay = false }
        }
        val onStyle: () -> Unit = { acts.setting(SettingCmd.SetHeartStyle(style.next())) }
        // 4.2c: one environment for the graph, its cards and the share picture; taps on strips, cells and notes
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val host = LocalSheetHost.current
        val nav = LocalNav.current
        val hit = remember { LanePainter() }
        val tmD = rememberTextMeasurer(cacheSize = 160)
        val gutter = remember(tmD, density) { LaneGeo.gutter(tmD, Lane.entries.map { it.label } + listOf("Zones", "Zone 2 and up", "30 Nov", "Today") /* round 6 C-150: the Day ranges row's whole name fits */, density.density) }
        val env = ProEnv(style, zones, air, tmD, c12, today, live, beats, overlay, still, mode, laneSet, gutter, h, age = s.age)
        val canvasW = remember { IntArray(1) }
        cur?.let { v -> dataRangeWords(v, env).let { if (h.rangeWords != it) h.rangeWords = it } }
        h.zoomTo = { a, b ->
            shown.cur?.let { v ->
                val sp = v.win.spanMs.toFloat()
                val f0 = ((a - v.win.fromMs) / sp).coerceIn(0f, 1f); val f1 = ((b - v.win.fromMs) / sp).coerceIn(0f, 1f)
                scope.launch {
                    if (still || pinned) { shown.v0A.snapTo(f0); shown.v1A.snapTo(f1) }
                    else { launch { shown.v0A.animateTo(f0, tween(Motion.SCREEN, easing = Motion.standard)) }; shown.v1A.animateTo(f1, tween(Motion.SCREEN, easing = Motion.standard)) }
                }
            }
        }
        h.openDay = { d, hr ->
            val (p, z) = openHour(d, hr, clock.millis(), zone)
            pendingZoom = z?.let { p to it }
            h.heatSel = null; overlay = false; pick = p
        }
        h.share = { png ->
            shown.cur?.let { v ->
                val stamp = (v.win.days.lastOrNull() ?: today).toString()
                if (!png) acts.shareFile("air-live-heart-$stamp.csv", "text/csv", HrCsv.minutes(v.min, zones, zone).toByteArray())
                else {
                    val pe = ProEnv(style, zones, env.c, tmD, c12, today, false, beats, overlay, true, mode, laneSet, gutter, h, age = s.age)
                    val title = rangeTitle(pick, today, zone, clock.millis(), c12)
                    // 5.2 row 16a: the picture is the graph as it shows (the redesigned layout, else the earlier canvas)
                    (if (readLayout(fx, mode, overlay, v.days.size)) readPng(shown, pe, canvasW[0], density, title, if (style == HeartStyle.CLEAR) pal.line else env.c.series)
                    else heartPng(shown, pe, canvasW[0], density, title))
                        ?.let { acts.shareFile("air-live-heart-$stamp.png", "image/png", it) }
                }
            }
        }
        fun openNote(atMs: Long, existing: HrNote?) { host?.open?.invoke { close -> NoteSheet(h, atMs, existing, c12, today, close) } }
        /** A tap on the source strip (a gap's reason), an hour cell (select + zoom), a note marker or a heat cell. */
        fun dataTap(v: HrView, x: Float, y: Float, lk: LaneCtx, stripTop: Float, hoursTop: Float, plotB: Float, heatTop: Float, heatBottom: Float): Boolean {
            val d = v.data ?: return false
            val dp = density.density
            if (mode == HrMode.HEAT) {
                val g = d.heat ?: return false
                val cell = hit.heatAt(g, lk, x, y, heatTop, heatBottom)
                if (cell == null) { h.heatSel = null; return true }
                if (h.heatSel == cell) h.openDay(g.days[cell.first], cell.second) else h.heatSel = cell
                return true
            }
            if (mode != HrMode.LINE) return false
            if (y >= stripTop && y <= stripTop + LaneGeo.STRIP * dp) hit.gapAt(v, lk, x)?.let { g -> nav.info(gapInfo(g, c12)); return true }
            if (d.hours != null && v.win.days.size == 1 && v.pick.range != HrRange.LIVE) {
                val s0 = dayStart(v, zone)
                hit.hourAt(d.hours, s0, lk, x, y, hoursTop)?.let { hr -> h.hourSel = hr; h.zoomTo(s0 + hr * 3_600_000L, s0 + (hr + 1) * 3_600_000L); return true }
            }
            d.notes.firstOrNull { abs(lk.x(it.atMs.toDouble()) - x) <= 12f * dp && y >= plotB - 22f * dp && y <= plotB + 4f * dp }?.let { n -> openNote(n.atMs, n); return true }
            if (h.hourSel != null) h.hourSel = null
            return false
        }
        /** A long press on the line: the note sheet at that minute (an existing note within the minute opens itself). */
        fun dataLong(v: HrView, f: Float) {
            if (mode != HrMode.LINE) return
            val span = v.win.spanMs.toDouble()
            val d0 = v.win.fromMs + shown.v0 * span; val d1 = v.win.fromMs + shown.v1 * span
            val t = ((d0 + f.coerceIn(0f, 1f) * (d1 - d0)).toLong() / 60_000L) * 60_000L
            if (t > clock.millis()) return
            val ex = v.data?.notes?.firstOrNull { abs(it.atMs - t) < 60_000L }
            openNote(ex?.atMs ?: t, ex)
        }
        val view = LocalView.current
        val look = LocalLook.current
        val haptics = LocalHaptics.current
        val swipe = with(density) { 64.dp.toPx() }
        fun lkAt(v: HrView, w: Float): LaneCtx {
            val dp = density.density
            val span = v.win.spanMs.toDouble()
            return LaneCtx(env.c, tmD, dp, zone, c12, today, ProGeo.left(dp, env, w), ProGeo.right(w, dp, style),
                v.win.fromMs + shown.v0 * span, v.win.fromMs + shown.v1 * span, true, style)
        }
        val gestures = Modifier.onSizeChanged { canvasW[0] = it.width }.hrGestures(shown, cur, still || pinned, scope, Motion.SHORT, Motion.SHORT, onScale,
            restart = listOf(mode, laneSet, env.gutter, style),
            onTap = { x, y, w ->
                val v = shown.cur
                if (v == null) false else {
                    val dp = density.density
                    val plotT = ProGeo.top(style) * dp
                    val plotB = plotT + ProGeo.PLOT * dp
                    val lanesDp = if (v.data == null) 0f else laneSet.order.sumOf { shown.laneF(it, laneSet).toDouble() }.toFloat() * LaneGeo.LANE
                    dataTap(v, x, y, lkAt(v, w), plotB, plotB + (LaneGeo.STRIP + lanesDp) * dp, plotB, plotT, plotT + LaneGeo.HEAT * dp)
                }
            },
            onLong = { x, y, w ->
                val v = shown.cur
                val dp = density.density
                val plotT = ProGeo.top(style) * dp
                if (v != null && y >= plotT && y <= plotT + ProGeo.PLOT * dp) {
                    val pl = ProGeo.left(dp, env, w)
                    dataLong(v, (x - pl) / (ProGeo.right(w, dp, style) - pl))
                }
            },
        ) { x, w ->
            val dp = density.density
            val pl = ProGeo.left(dp, env, w); val W = ProGeo.right(w, dp, style) - pl
            val f = ((x - pl) / W).coerceIn(0f, 1f)
            shown.cur?.let { v ->
                if (look.feel) HrFeel.at(v, shown.v0, shown.v1, (f * (w - 48f * dp) + 2f * dp) / w, w, dp)?.let { (k, frac) ->
                    if (k != shown.feltAt) { shown.feltAt = k; ChartFeel.pulse(ctx, view, frac) }
                }
                val span = v.win.spanMs.toDouble()
                val d0 = v.win.fromMs + shown.v0 * span; val d1 = v.win.fromMs + shown.v1 * span
                val t = d0 + f * (d1 - d0)
                val ev = if (mode == HrMode.LINE) HrPro.snap(v.snaps(), t, (d1 - d0) / W, ProGeo.SNAP * dp) else null
                val target = ev?.let { ((it.atMs - d0) / (d1 - d0)).toFloat() } ?: f
                // a tick on each snap and each day crossed (CLEAR 1.7), none otherwise
                val day = Math.floorDiv((ev?.atMs?.toDouble() ?: t).toLong() + zone.rules.getOffset(Instant.ofEpochMilli(t.toLong())).totalSeconds * 1000L, 86_400_000L)
                val tick = (ev != null && ev.key != shown.snapKey) || (v.win.days.size >= 2 && shown.scrubDay != Long.MIN_VALUE && day != shown.scrubDay)
                if (tick && haptics && !still) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                shown.scrubDay = day
                if (ev?.key != shown.snapKey) {
                    shown.snapKey = ev?.key
                    if (ev != null) {
                        scope.launch { shown.snapA.snapTo(0f); shown.snapA.animateTo(1f, tween(Motion.SHORT, easing = Motion.standard)) }
                        scope.launch { if (shown.glideA.value.isNaN()) shown.glideA.snapTo(f); shown.glideA.animateTo(target, tween(Motion.SHORT, easing = Motion.standard)) }
                    } else scope.launch { shown.glideA.snapTo(target) }
                } else if (ev == null) scope.launch { shown.glideA.snapTo(target) }
            }
            shown.scrubXs = f
        }
        // 5.2 row 16a: the redesigned layout (every style in the line mode; see ClearHeartRead.kt)
        val geo = remember { ReadGeo() }
        fun readTouch(notes: Boolean) = (if (notes) Modifier.onSizeChanged { canvasW[0] = it.width } else Modifier).hrGestures(shown, cur, still || pinned, scope, Motion.SHORT, Motion.SHORT, onScale,
            restart = listOf(mode, laneSet, style),
            hold = HeartRead.HOLD_MS,
            onTap = if (!notes) null else { x, y, _ ->
                // a note's marker on the plot's foot opens it; anything else reads the minute
                val v = shown.cur
                val dp = density.density
                val n = v?.data?.notes?.takeIf { y >= geo.plotB - 22f * dp && y <= geo.plotB + 4f * dp }?.firstOrNull { nt ->
                    val span = v.win.spanMs.toDouble()
                    val d0 = v.win.fromMs + shown.v0 * span; val d1 = v.win.fromMs + shown.v1 * span
                    abs(geo.plotL + ((nt.atMs - d0) / (d1 - d0)).toFloat() * (geo.plotR - geo.plotL) - x) <= 12f * dp
                }
                if (n != null) { openNote(n.atMs, n); true } else false
            },
            onLong = { x, _, _ -> shown.cur?.let { dataLong(it, geo.frac(x)) } },
        ) { x, _ ->
            val f = geo.frac(x)
            shown.cur?.let { v ->
                // HrFeel reads a fraction of the canvas on its own margins: map the plot's fraction onto them
                val cw = max(1f, geo.plotR + geo.plotL); val dp = density.density
                if (look.feel) HrFeel.at(v, shown.v0, shown.v1, (f * (cw - 48f * dp) + 2f * dp) / cw, cw, dp)?.let { (k, frac) ->
                    if (k != shown.feltAt) { shown.feltAt = k; ChartFeel.pulse(ctx, view, frac) }
                }
                val span = v.win.spanMs.toDouble()
                val t = v.win.fromMs + shown.v0 * span + f * (shown.v1 - shown.v0) * span
                // a tick on each zone entered and each day crossed under the finger
                val z = HeartRead.at(v, t.toLong(), zones).zone ?: -1
                val day = Math.floorDiv(t.toLong() + zone.rules.getOffset(Instant.ofEpochMilli(t.toLong())).totalSeconds * 1000L, 86_400_000L)
                val tick = (shown.lastZone >= 0 && z >= 0 && z != shown.lastZone) || (v.win.days.size >= 2 && shown.scrubDay != Long.MIN_VALUE && day != shown.scrubDay)
                if (tick && haptics && !still) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                shown.scrubDay = day
                if (z >= 0) shown.lastZone = z
            }
            shown.scrubXs = f
        }
        val swipeM = Modifier.pointerInput(pick) {
            var acc = 0f
            detectHorizontalDragGestures(onDragStart = { acc = 0f }, onDragEnd = { if (abs(acc) > swipe) pick = HrRanges.step(pick, if (acc > 0) -1 else 1, today, first) }) { _, dx -> acc += dx }
        }
        if (readLayout(fx, mode, overlay, cur?.days?.size ?: 0)) Panel(padding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
            ReadBody(
                s, shown, env, pick, rangeTitle(pick, today, zone, clock.millis(), c12),
                HrRanges.step(pick, -1, today, first) != pick, HrRanges.canForward(pick, today), (cur?.days?.size ?: 0) in 2..7,
                geo, readTouch(true), readTouch(false), onStep = { d -> pick = HrRanges.step(pick, d, today, first) }, onOverlay = { overlay = it }, onStyle = onStyle,
                swipe = swipeM, first = first, lineCol = if (style == HeartStyle.CLEAR) pal.line else env.c.series,
            )
            HearGraph(shown)
        } else if (!pro) Panel(padding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 12.dp)) {
            // the scrub readout rises over the header: the header steps back while it shows
            // a Column: the header and the Overlay days row are two rows (in a Box they were drawn over each other)
            Column(Modifier.graphicsLayer { alpha = 1f - 0.92f * shown.scrubA }) {
                HeaderRow(pick, today, first, c12, overlay && (cur?.days?.size ?: 0) in 2..7, cur?.win?.days?.size ?: 0, shown.noSource != null,
                    onStep = { d -> pick = HrRanges.step(pick, d, today, first) },
                    onOverlay = { overlay = it },
                )
            }
            Spacer(Modifier.height(12.dp))
            if (mode == HrMode.LINE) {
                HrCanvas(shown, pal, c12, zones, live, beats, overlay, onScale, env, { x, y, _, lk, plotB -> shown.cur?.let { dataTap(it, x, y, lk, -1e9f, -1e9f, plotB, 0f, 0f) } ?: false }, { f -> shown.cur?.let { dataLong(it, f) } })
                LaneCanvas(shown, env, onScale, still || pinned, scope) { x, y, lk, hoursTop -> shown.cur?.let { dataTap(it, x, y, lk, 0f, hoursTop, -1e9f, 0f, 0f) } ?: false }
            } else Box(Modifier.padding(end = 8.dp)) { ProCanvas(shown, env, gestures) }
            OverlayLegend(shown, pal, today, overlay)
            if (mode == HrMode.LINE) cur?.let { ClearCompareKey(it) }
            HearGraph(shown)
            Column(Modifier.padding(end = 8.dp)) {
                if (cur != null && cur.win.days.size >= 2) ModeChips(h, pick, cur.win.days.size)
                DataToolbar(h, cur, today, first)
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                T("Graph style", AirType.body, Modifier.weight(1f))
                StyleChip(style, onStyle)
            }
        } else Panel(padding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
            ProBody(
                s, shown, env, pick, rangeTitle(pick, today, zone, clock.millis(), c12),
                HrRanges.step(pick, -1, today, first) != pick, HrRanges.canForward(pick, today), (cur?.days?.size ?: 0) in 2..7,
                gestures, onStep = { d -> pick = HrRanges.step(pick, d, today, first) }, onOverlay = { overlay = it }, onStyle = onStyle,
                swipe = swipeM,
                first = first,
            )
            HearGraph(shown)
        }
        Spacer(Modifier.height(16.dp))
        if (pro) {
            val tm = rememberTextMeasurer(cacheSize = 8)
            ProStats(shown, ProEnv(style, zones, air, tm, c12, today, live, beats, overlay, still, mode, laneSet, gutter, h, age = s.age))
            Spacer(Modifier.height(16.dp))
        }
        StatsBlock(shown, pal, today, zones, compact = pro, zonesRows = cur?.data == null)
        if (cur?.data != null) {
            Spacer(Modifier.height(16.dp))
            DataCards(s, shown, env, h)
        }
    }
    if (picking) RangeDialog(today, src?.first(), pick, { picking = false }) { a, b -> pick = HrPick(HrRange.CUSTOM, 0, a, b); if (b.toEpochDay() - a.toEpochDay() > 6) overlay = false; picking = false }
}

// ---------------------------------------------------------------- chips with a sliding pill

@Composable
private fun RangeChips(sel: HrRange, pal: HrPal, pro: Boolean, onPick: (HrRange) -> Unit) =
    // 5.2 row 16a: no scrolling row any more; the chips fill the width in as few rows as fit (ClearRangePicker.kt)
    RangePicker(sel, if (pro) air.accentC else pal.line, if (pro) air.onAccentC else pal.onLine, pro, onPick)

// ---------------------------------------------------------------- the card's title row

internal fun rangeTitle(p: HrPick, today: LocalDate, zone: ZoneId, nowMs: Long, c12: Clock12): String {
    val w = HrRanges.window(p, nowMs, zone)
    fun day(d: LocalDate) = when (d) { today -> "Today · " + Fmt.date(d, today); today.minusDays(1) -> "Yesterday · " + Fmt.date(d, today); else -> Fmt.date(d, today) }
    return when {
        p.range == HrRange.LIVE -> "Last 3 minutes"
        p.range.spanMs > 0 -> if (p.back == 0) (if (p.range == HrRange.H1) "Last hour" else "Last 6 hours") else "${c12.hm(w.fromMs)} – ${c12.hm(w.toMs)}"
        w.days.size == 1 -> day(w.days.first())
        else -> {
            val a = w.days.first(); val b = w.days.last()
            "${Fmt.weekday(a)} ${a.dayOfMonth}" + (if (a.month != b.month) " ${Fmt.dayMonth(a).substringAfter(' ')}" else "") + " – " + Fmt.date(b, today)
        }
    }
}

@Composable
private fun HeaderRow(
    pick: HrPick, today: LocalDate, first: LocalDate?, c12: Clock12, overlayOn: Boolean, days: Int, noSource: Boolean,
    onStep: (Int) -> Unit, onOverlay: (Boolean) -> Unit,
) {
    val clock = LocalClock.current
    val swipe = with(LocalDensity.current) { 64.dp.toPx() }
    val canBack = HrRanges.step(pick, -1, today, first) != pick
    val canFwd = HrRanges.canForward(pick, today)
    Row(
        Modifier.fillMaxWidth().pointerInput(pick) {
            var acc = 0f
            detectHorizontalDragGestures(onDragStart = { acc = 0f }, onDragEnd = { if (abs(acc) > swipe) onStep(if (acc > 0) -1 else 1) }) { _, dx -> acc += dx }
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T(rangeTitle(pick, today, clock.zone, clock.millis(), c12), AirType.titleS)
            // P-22: nothing connected or granted: the line never says the band is feeding the graph
            T(when {
                noSource -> HEART_NOTHING_YET
                pick.range == HrRange.LIVE -> "every reading · from your band, live"
                else -> "one point a minute · from your band"
            }, AirType.secondary, color = air.text2)
        }
        if (pick.range != HrRange.LIVE) {
            IconTarget(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Earlier", if (canBack) air.text else air.divider) { if (canBack) onStep(-1) }
            IconTarget(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Later", if (canFwd) air.text else air.divider) { if (canFwd) onStep(1) }
        }
    }
    if (days in 2..7) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            T("Overlay days", AirType.body, Modifier.weight(1f))
            OverlaySwitch(overlayOn, onOverlay)
        }
    }
}

@Composable
private fun OverlaySwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    val pal = hrPal()
    Switch(
        checked = on, onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedTrackColor = pal.line, checkedThumbColor = pal.onLine, uncheckedTrackColor = air.surface2,
            uncheckedBorderColor = air.outline, uncheckedThumbColor = air.outline,
        ),
    )
}

// ---------------------------------------------------------------- the plot

/** Label styles: 13 sp and up (readable first). */
private val AXIS = TextStyle(fontFamily = Inter.text, fontWeight = FontWeight.Medium, fontSize = 13.sp, fontFeatureSettings = "tnum")
private val VALUE = TextStyle(fontFamily = Inter.text, fontWeight = FontWeight.Medium, fontSize = 14.sp, fontFeatureSettings = "tnum")
private val READ1 = TextStyle(fontFamily = Inter.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, fontFeatureSettings = "tnum")
private val READ2 = TextStyle(fontFamily = Inter.text, fontWeight = FontWeight.Normal, fontSize = 13.sp, fontFeatureSettings = "tnum")

/** The y axis: bpm at the floor and the top, from the data, the resting value and the zone lines. */
private class YAx(val lo: Float, val hi: Float)

private fun yAxis(v: HrView?, zones: Zones?): YAx {
    var lo = Float.NaN; var hi = Float.NaN
    v?.bins?.let { b -> for (i in 0 until b.size) { if (!b.lo[i].isNaN()) { if (lo.isNaN() || b.lo[i] < lo) lo = b.lo[i]; if (hi.isNaN() || b.hi[i] > hi) hi = b.hi[i] } } }
    v?.min?.let { m -> for (i in 0 until m.size) { val x = m.v[i]; if (!x.isNaN()) { if (lo.isNaN() || x < lo) lo = x; if (hi.isNaN() || x > hi) hi = x } } }
    if (lo.isNaN()) { lo = 50f; hi = 110f }
    v?.rest?.first?.let { r -> lo = min(lo, r.toFloat()) }
    val floor = max(30f, (((lo - 12f) / 10f).toInt() * 10).toFloat())
    val top = max(hi + 10f, (zones?.bounds?.last()?.toFloat() ?: hi) + 10f)
    return YAx(floor, top)
}

/** Everything one frame needs that is not state (buffers reused frame to frame). */
private class HrBuf {
    var env = FloatArray(0)
    val path = Path()
    val path2 = Path()
    fun env(cols: Int): FloatArray { if (env.size < cols * HrEnvelope.W) env = FloatArray(cols * HrEnvelope.W); return env }
    // 4.2c: the line's extent per pixel column (tags stay off it), the lanes' painter
    var top = FloatArray(0)
    var bot = FloatArray(0)
    val lanes = LanePainter()
    fun extents(cols: Int, y: (Float) -> Float) {
        if (top.size < cols) { top = FloatArray(cols); bot = FloatArray(cols) }
        for (c in 0 until cols) {
            val o = c * HrEnvelope.W
            if (o + 3 >= env.size || env[o].isNaN()) { top[c] = Float.NaN; bot[c] = Float.NaN; continue }
            var t = Float.MAX_VALUE; var b = -Float.MAX_VALUE
            for (k in 0..3) { val v = env[o + k]; if (!v.isNaN()) { val yy = y(v); if (yy < t) t = yy; if (yy > b) b = yy } }
            top[c] = t; bot[c] = b
        }
    }
}

/** 4.2c Clear: the label column at the right holds the lane labels too once the data features are on. */
private fun clearLabelW(env: ProEnv?, v: HrView?, dp: Float): Float = if (env != null && v?.data != null) max(46f, env.gutter) * dp else 46f * dp

@Composable
private fun HrCanvas(
    shown: HrShown, pal: HrPal, c12: Clock12, zones: Zones?, live: Boolean, beats: BeatFeed, overlay: Boolean, onScale: (Boolean, Long) -> Unit,
    env: ProEnv? = null, onTap: ((Float, Float, Float, LaneCtx, Float) -> Boolean)? = null, onLong: ((Float) -> Unit)? = null,
) {
    val look = LocalLook.current
    val ctx = LocalContext.current
    val tm = rememberTextMeasurer(cacheSize = 96)
    val density = LocalDensity.current
    val view = LocalView.current
    val haptics = LocalHaptics.current
    val still = LocalStill.current || LocalHrFx.current != null
    val buf = remember { HrBuf() }
    val textC = air.text
    val text2C = air.text2
    val surface = air.surface
    val today = DayClock.today(LocalClock.current)
    val cur = shown.cur
    val plotH = 248.dp
    val axisH = 30.dp
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val talk = cur?.let { v ->
        val st = v.stats
        if (v.empty) "Heart rate graph: no readings in this range yet."
        else "Heart rate graph. Lowest ${st.low} at ${c12.hm(st.lowAt)}, highest ${st.high} at ${c12.hm(st.highAt)}, average ${st.avg} beats per minute." +
            (if (v.gaps.isNotEmpty()) " ${v.gaps.size} gap${if (v.gaps.size == 1) "" else "s"}: " + v.gaps.take(3).joinToString(", ") { "${it.why.words} ${c12.hm(it.fromMs)} to ${c12.hm(it.toMs)}" } + "." else "") +
            (if (v.marks.isNotEmpty()) " " + v.marks.take(4).joinToString(", ") { "${it.kind.words.replaceFirstChar { c -> c.uppercase() }} ${c12.hm(it.fromMs)} to ${c12.hm(it.toMs)}" } + "." else "")
    } ?: "Heart rate graph, loading."

    // 4.2c: the LaneCtx of this frame's x mapping (Clear: plot from 2 dp, labels on the right), for taps
    fun lkOf(w: Float): LaneCtx? {
        val v = shown.cur ?: return null
        val e = env ?: return null
        val dp = density.density
        val span = v.win.spanMs.toDouble()
        return LaneCtx(e.c, e.tm, dp, c12.zone, c12, today, 2f * dp, w - clearLabelW(e, v, dp), v.win.fromMs + shown.v0 * span, v.win.fromMs + shown.v1 * span, false, HeartStyle.CLEAR)
    }
    // C-20: the graph is drawn once per change; only the small layer on top redraws each frame, for the live now-dot
    Box(Modifier.fillMaxWidth()) {
        Canvas(
            Modifier.fillMaxWidth().height(plotH + axisH).semantics { contentDescription = talk }
                .hrGestures(shown, cur, still, scope, 160, 220, onScale,
                    onTap = if (onTap == null) null else { x, y, w -> lkOf(w)?.let { onTap(x, y, w, it, with(density) { 10.dp.toPx() + plotH.toPx() - 16.dp.toPx() }) } ?: false },
                    onLong = if (onLong == null) null else { x, _, w -> onLong(x / w) },
                    restart = env?.let { listOf(it.lanes, it.gutter) },
                ) { x, w ->
                    val fx = (x / w).coerceIn(0f, 1f)
                    // G22: feel the graph: a pulse as strong as the heart rate under the finger, each new minute
                    if (look.feel) cur?.let { v -> HrFeel.at(v, shown.v0, shown.v1, fx, w, density.density)?.let { (k, frac) ->
                        if (k != shown.feltAt) { shown.feltAt = k; ChartFeel.pulse(ctx, view, frac) }
                    } }
                    shown.scrubXs = fx
                },
        ) {
            val v = shown.cur ?: return@Canvas
            val pv = shown.prev
            val ch = if (pv == null) 1f else EASE_IN_OUT.transform(shown.change)
            val chRaw = if (pv == null) 1f else shown.change
            val dp = density.density
            val plotL = 2f * dp
            val labelW = clearLabelW(env, v, dp)
            val plotR = size.width - labelW
            val plotT = 10f * dp
            val plotB = plotT + plotH.toPx() - 16f * dp
            val W = plotR - plotL
            // the y axis tweens with a range change
            val yaN = yAxis(v, zones)
            val yaP = pv?.let { yAxis(it, zones) } ?: yaN
            val yLo = lerpF(yaP.lo, yaN.lo, ch)
            val yHi = lerpF(yaP.hi, yaN.hi, ch)
            fun y(b: Float) = plotB - (b - yLo) / (yHi - yLo) * (plotB - plotT)
            // the time domain: the window (or the zoomed part of it), tweened from the old range's
            fun dom(x: HrView, a: Float, b: Float): Pair<Double, Double> {
                val f = x.win.fromMs.toDouble(); val span = x.win.spanMs.toDouble()
                return (f + a * span) to (f + b * span)
            }
            val (n0, n1) = dom(v, shown.v0, shown.v1)
            val (p0, p1) = pv?.let { dom(it, 0f, 1f) } ?: (n0 to n1)
            val d0 = lerpD(p0, n0, ch)
            val d1 = lerpD(p1, n1, ch)
            fun x(t: Double) = (plotL + (t - d0) / (d1 - d0) * W).toFloat()
            fun tAtX(px: Float) = d0 + (px - plotL) / W * (d1 - d0)
            val open = shown.openT
            val pen = EASE_IN_OUT.transform(seg(open, PEN_A, PEN_B))
            val penX = plotL + pen * W
            val foldP = shown.fold(overlay)
            val days = v.days
            val nD = days.size
            fun dayFold(i: Int): Float {
                val total = 700f + 110f * max(0, nD - 1)
                return EASE_IN_OUT.transform(seg(foldP * total, i * 110f, i * 110f + 700f))
            }
            val folded = foldP > 0f && nD in 2..7
            // 4.2c: the data features on the same x mapping (labels at the right)
            val data = if (env != null) v.data else null
            val lk = env?.let { LaneCtx(it.c, it.tm, dp, c12.zone, c12, today, plotL, plotR, d0, d1, false, HeartStyle.CLEAR) }
            val dayView = !folded && v.win.days.size == 1 && v.pick.range != HrRange.LIVE

            // midnight lines (a multi-day timeline), fading out as the days fold; left out when the
            // days sit too close for a line each (the axis ticks carry the dates then)
            val dayPx = W * 86_400_000.0 / (d1 - d0)
            if (v.win.days.size >= 2 && dayPx >= 22f * dp) {
                val a = (1f - foldP) * seg(chRaw, 0.6f, 1f)
                if (a > 0f) for (d in v.win.days.drop(1)) {
                    val xm = x(DayClock.startMs(d, c12.zone, v.win.endMin).toDouble())
                    if (xm in plotL..plotR) drawLine(pal.midnight.copy(alpha = 0.6f * a), Offset(xm, plotT - 4f * dp), Offset(xm, plotB + 6f * dp), 1f * dp,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * dp, 4f * dp)))
                }
            }

            // zone lines: dotted, drawn in dot by dot left to right, staggered; the floor line in light blue
            val labels = ArrayList<Triple<Float, String, Color>>()
            val dotGap = 9f * dp
            val dotR = 1.5f * dp
            fun dotted(yy: Float, c: Color, k: Float) {
                if (yy < plotT - 2f || yy > plotB + 2f) return
                var xx = plotL + dotGap / 2f
                val end = plotL + k * W
                while (xx < plotR && xx <= end) { drawCircle(c, dotR, Offset(xx, yy)); xx += dotGap }
            }
            zones?.bounds?.forEachIndexed { i, b ->
                val k = EASE_OUT.transform(seg(open, i * 120f, i * 120f + 700f))
                dotted(y(b.toFloat()), pal.zones[i], k)
                labels += Triple(y(b.toFloat()), (b * k).roundToInt().toString(), pal.zones[i])
            }
            val kf = EASE_OUT.transform(seg(open, 600f, 1300f))
            dotted(plotB, pal.floor, kf)
            labels += Triple(plotB, (yLo * kf).roundToInt().toString(), pal.floor)
            // labels at the right end, never on top of each other (top zone, floor and resting first)
            val placed = ArrayList<Pair<Float, Float>>()
            val rest = v.rest?.first
            val lh = 15.5f * dp * (density.fontScale.coerceAtLeast(1f))
            fun free(yc: Float, h: Float) = placed.none { (a, b) -> yc + h / 2 > a && yc - h / 2 < b }
            fun put(yc: Float, h: Float) { placed += (yc - h / 2) to (yc + h / 2) }
            val order = labels.indices.sortedBy { i -> when (i) { labels.lastIndex -> 0; zones?.bounds?.lastIndex -> 1; 0 -> 2; 2 -> 3; else -> 4 + i } }
            if (rest != null) {
                val ry = y(rest.toFloat())
                val a = seg(open, 700f, 1300f)
                if (ry in plotT..plotB && a > 0f) {
                    put(ry + 6f * dp, lh * 2f)
                    val l1 = tm.measure("$rest", VALUE)
                    val l2 = tm.tnum("rest", READ2)
                    drawText(l1, textC.copy(alpha = a), Offset(plotR + 8f * dp, ry - l1.size.height / 2f))
                    drawText(l2, text2C.copy(alpha = a), Offset(plotR + 8f * dp, ry + l1.size.height / 2f - 2f * dp))
                }
            }
            for (i in order) {
                val (yy, t, _) = labels[i]
                if (yy < plotT - 4f || yy > plotB + 4f || !free(yy, lh)) continue
                put(yy, lh)
                val l = tm.measure(t, VALUE)
                drawText(l, text2C, Offset(plotR + 8f * dp, yy - l.size.height / 2f))
            }

            // the band's sleep and the app's recordings: a faint column behind everything, named at its top when it fits
            // (the foot is where the Low pill of a night usually sits)
            if (v.marks.isNotEmpty() && !folded) {
                val ma = seg(open, PEN_B - 200f, PEN_B + 300f) * (if (pv != null && pv.pick != v.pick) seg(chRaw, 0.6f, 1f) else 1f)
                if (ma > 0f) v.marks.forEach { m ->
                    val xa = max(x(m.fromMs.toDouble()), plotL); val xb = min(x(m.toMs.toDouble()), plotR)
                    if (xb - xa < 1f) return@forEach
                    val c = if (m.kind == MarkKind.SLEEP) pal.sleep else text2C
                    drawRect(c.copy(alpha = 0.10f * ma), Offset(xa, plotT), Size(xb - xa, plotB - plotT))
                    if (xb - xa >= 64f * dp) {
                        val l = tm.tnum(m.kind.words, AXIS)
                        if (l.size.width + 12f * dp <= xb - xa) drawText(l, c.copy(alpha = ma), Offset(xa + 6f * dp, plotT + 2f * dp))
                    }
                }
            }

            // grey min-max bars per fixed bin, growing from the bin's mean just behind the pen; cross-fade between bin sizes
            fun bars(b: HrBins, alpha: Float) {
                val binPx = x(b.t0.toDouble() + b.binMs) - x(b.t0.toDouble())
                // zoomed in past the bin size, a lone bar says nothing the line does not: it fades out
                val a = alpha * (1f - seg(binPx, 18f * dp, 36f * dp))
                if (a <= 0f) return
                val bw = (binPx * 0.55f).coerceIn(2f * dp, 9f * dp)
                for (i in 0 until b.size) {
                    if (b.mean[i].isNaN()) continue
                    val xc = x(b.t0 + (i + 0.5) * b.binMs)
                    if (xc < plotL - bw || xc > plotR + bw) continue
                    val g = EASE_OUT.transform(seg(penX - xc, 0f, 40f * dp))
                    if (g <= 0f) continue
                    val ym = y(b.mean[i])
                    val top = lerpF(ym, y(b.hi[i]), g)
                    val bot = lerpF(ym, y(b.lo[i]), g)
                    val h = max(bot - top, bw)
                    drawRoundRect(pal.bar.copy(alpha = a), Offset(xc - bw / 2f, (top + bot) / 2f - h / 2f), Size(bw, h), CornerRadius(bw / 2f))
                }
            }
            val barA = 1f - foldP
            if (pv != null) bars(pv.bins, barA * (1f - seg(chRaw, 0.3f, 0.8f)))
            bars(v.bins, barA * (if (pv == null) 1f else seg(chRaw, 0.3f, 0.8f)))

            // 4.2c: the compare day, dashed, wiping in left to right behind the line
            val cmp = data?.compare
            if (cmp != null && lk != null && dayView) buf.lanes.compare(this, cmp, lk, ::y, plotT, plotB, buf.env(max(1, W.toInt())), shown.cmpK * pen, if (pv != null && pv.pick != v.pick) seg(chRaw, 0.6f, 1f) else 1f)

            // the line from the per-pixel envelope: outline under, cyan over, a zone's colour above that zone's line
            val cols = max(1, W.toInt())
            fun build(path: Path, ser: HrSeries, a: Double, b: Double, mapX: (Float) -> Float) {
                path.reset()
                val env = buf.env(cols)
                HrEnvelope.build(ser, a, b, cols, env)
                var started = false
                for (c in 0 until cols) {
                    val o = c * HrEnvelope.W
                    val f = env[o]
                    if (f.isNaN()) continue
                    val xx = mapX(plotL + c + 0.5f)
                    if (!started || env[o + 4] == 1f) path.moveTo(xx, y(f)) else path.lineTo(xx, y(f))
                    path.lineTo(xx, y(env[o + 1])); path.lineTo(xx, y(env[o + 2])); path.lineTo(xx, y(env[o + 3]))
                    started = true
                }
            }
            val lineW = 2.6f * dp
            fun stroke(path: Path, base: Color, alpha: Float, w: Float = lineW, zoned: Boolean = true) {
                if (alpha <= 0f) return
                drawPath(path, pal.outline.copy(alpha = alpha), style = Stroke(w + 3f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path, base.copy(alpha = alpha), style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
                if (zoned) zones?.bounds?.forEachIndexed { i, b ->
                    val yy = y(b.toFloat())
                    if (yy > plotT) clipRect(0f, -1000f, size.width, yy) {
                        drawPath(path, pal.zones[i].copy(alpha = alpha), style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            }
            // a zoomed-in view reads seconds where Air Live had them
            fun seriesOf(x: HrView, span: Double): HrSeries = if (x.fine != null && span <= 45 * 60_000.0) x.fine else x.min
            val revealR = if (open < PEN_B) penX else size.width
            clipRect(plotL - 6f * dp, -1000f, revealR, size.height) {
                if (pv != null && pv.pick != v.pick) {
                    val pa = 1f - seg(chRaw, 0.3f, 0.8f)
                    if (pa > 0f) { build(buf.path2, seriesOf(pv, d1 - d0), d0, d1) { it }; stroke(buf.path2, pal.line, pa) }
                }
                val na = if (pv != null && pv.pick != v.pick) seg(chRaw, 0.3f, 0.8f) else 1f
                if (!folded) {
                    // a new minute slides in over 300 ms: the newest stretch is revealed from the old end
                    val slideClip = if (pv != null && pv.pick == v.pick && shown.slide < 1f) {
                        val oldEnd = pv.lastAt?.let { x(it.toDouble()) } ?: plotR
                        val newEnd = v.lastAt?.let { x(it.toDouble()) } ?: plotR
                        lerpF(oldEnd, newEnd, shown.slide) + lineW
                    } else size.width
                    clipRect(-1000f, -1000f, slideClip, size.height + 1000f) {
                        build(buf.path, seriesOf(v, d1 - d0), d0, d1) { it }
                        stroke(buf.path, pal.line, na)
                    }
                    if (data != null && dayView) buf.extents(cols, ::y)
                } else {
                    // overlay: each day folds from its place on the timeline onto one 00-24 axis, its colour tweening from cyan
                    days.forEachIndexed { i, dl ->
                        val f = dayFold(i)
                        val ds = dl.series.t0.toDouble()
                        val dayLen = Minutes.minutesIn(dl.date, c12.zone) * 60_000.0
                        build(buf.path, dl.series, ds, ds + dayLen) { px ->
                            val t = ds + (px - plotL) / W * dayLen
                            lerpF(x(t), px, f)
                        }
                        val c = lerp(pal.line, pal.day(i, nD, dl.today), f)
                        stroke(buf.path, c, na, lineW - 0.2f * dp * f, zoned = false)
                    }
                }
            }
            // the pen head while the line draws
            if (open in PEN_A..PEN_B && !folded) {
                val t = tAtX(penX)
                val ser = seriesOf(v, d1 - d0)
                HrEnvelope.indexNear(ser, t)?.let { i ->
                    val py = y(ser.v[i])
                    drawCircle(Brush.radialGradient(listOf(pal.line.copy(alpha = 0.55f), Color.Transparent), Offset(penX, py), 14f * dp), 14f * dp, Offset(penX, py))
                    drawCircle(pal.pen, 3.5f * dp, Offset(penX, py))
                }
            }

            // gaps: a short dashed bracket with the reason under it (wide gaps only, at most three)
            if (!folded) {
                val ga = seg(open, PEN_B - 200f, PEN_B + 300f) * (if (pv != null && pv.pick != v.pick) seg(chRaw, 0.6f, 1f) else 1f)
                if (ga > 0f) v.gaps.map { g -> g to (x(g.toMs.toDouble()) - x(g.fromMs.toDouble())) }.filter { it.second >= 44f * dp }
                    .sortedByDescending { it.second }.take(3).forEach { (g, w) ->
                        val xa = x(g.fromMs.toDouble()); val xb = xa + w
                        val xc = ((max(xa, plotL) + min(xb, plotR)) / 2f)
                        val by = plotB - 46f * dp
                        val half = min(w / 2f - 6f * dp, 18f * dp)
                        drawLine(text2C.copy(alpha = 0.8f * ga), Offset(xc - half, by), Offset(xc + half, by), 1.2f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * dp, 3f * dp)))
                        val l = tm.tnum(g.why.words, AXIS)
                        drawText(l, text2C.copy(alpha = ga), Offset(xc - l.size.width / 2f, by + 4f * dp))
                    }
            }

            // 4.2c: notes on the time axis in the plot foot
            if (data != null && lk != null && !folded) buf.lanes.notes(this, data.notes, lk, plotB, { 1f }, seg(open, PEN_B - 200f, PEN_B + 300f).let { if (still) 1f else it })

            // High and Low pills pop (with a small overshoot) once the line has passed them
            val pillRects = ArrayList<androidx.compose.ui.geometry.Rect>(2)
            if (!v.empty && !folded) {
                val st = v.stats
                val multiDay = v.win.days.size >= 2
                fun pill(label: String, at: Long, value: Int, above: Boolean) {
                    val px = x(at.toDouble())
                    if (px < plotL || px > plotR) return
                    val passed = (pen - (px - plotL) / W) * (PEN_B - PEN_A)
                    val k = if (open >= OPEN_END) 1f else seg(passed, 0f, 380f)
                    if (k <= 0f) return
                    val a = if (pv != null && pv.pick != v.pick) seg(chRaw, 0.6f, 1f) else 1f
                    val sc = overshoot(k)
                    val py = y(value.toFloat())
                    val words = "$label $value · " + (if (multiDay) Fmt.weekday(Instant.ofEpochMilli(at).atZone(c12.zone).toLocalDate()) + " " else "") + c12.hm(at)
                    // 4.2c: a Low pill over a note icon in the plot foot drops its time ("Low 49"); if it still meets a note
                    // it sits just above the notes row
                    fun meetsNote(cx: Float, pw: Float) = !above && data != null && lk != null && data.notes.any { n -> abs(x(n.atMs.toDouble()) - cx) < pw / 2f + 10f * dp }
                    var l = tm.measure(words, VALUE)
                    var pw = l.size.width + 20f * dp
                    var cx = px.within(plotL + pw / 2f, plotR - pw / 2f)
                    if (meetsNote(cx, pw)) {
                        l = tm.measure("$label $value", VALUE); pw = l.size.width + 20f * dp; cx = px.within(plotL + pw / 2f, plotR - pw / 2f)
                    }
                    val ph = l.size.height + 8f * dp
                    val foot = if (meetsNote(cx, pw)) 20f * dp else 4f * dp
                    val cy = if (above) max(plotT + ph / 2f, py - 22f * dp) else min(plotB - ph / 2f - foot, py + 24f * dp)
                    pillRects += androidx.compose.ui.geometry.Rect(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f)
                    drawCircle(text2C.copy(alpha = a * min(1f, k * 2f)), 4.5f * dp, Offset(px, py))
                    withTransform({ scale(sc, sc, Offset(cx, cy)) }) {
                        drawRoundRect(pal.pill.copy(alpha = 0.94f * a), Offset(cx - pw / 2f, cy - ph / 2f), Size(pw, ph), CornerRadius(ph / 2f))
                        drawText(l, textC.copy(alpha = a), Offset(cx - l.size.width / 2f, cy - l.size.height / 2f))
                    }
                }
                if (st.high != null) pill("High", st.highAt, st.high, true)
                if (st.low != null && st.lowAt != st.highAt) pill("Low", st.lowAt, st.low, false)
            }

            // 4.2c: rise tags (lowest peaks first, off the line and the pills) as the pen passes; recovery tags where they fit
            val tagA = 1f - shown.scrubA
            if (data != null && lk != null && dayView && (pv == null || pv.pick == v.pick) && tagA > 0f) {
                val taken = ArrayList(pillRects)
                data.notes.forEach { n -> val nx = x(n.atMs.toDouble()); if (nx in plotL..plotR) taken += androidx.compose.ui.geometry.Rect(nx - 8f * dp, plotB - 18f * dp, nx + 8f * dp, plotB) }
                val appear: (Rise) -> Float = { r ->
                    if (still || open >= OPEN_END) 1f
                    else Motion.decelerate.transform(seg((pen - (x(r.atMs.toDouble()) - plotL) / W) * (PEN_B - PEN_A), 0f, 250f))
                }
                buf.lanes.riseTags(this, data.rises, lk, ::y, plotT, plotB, buf.top, taken, null, appear, tagA)
                buf.lanes.recovTags(this, data.recov, lk, ::y, plotT, plotB, buf.top, buf.bot, taken, tagA * seg(open, PEN_B, PEN_B + 250f).let { if (still) 1f else it })
            }

            // the now-dot beats at the live bpm (a core bump and a ring), in step with the heart by the big number. C-20: while
            // live it is drawn by the small overlay below (the only part that redraws each frame); this graph only says where
            val lastAt = v.lastAt?.takeIf { v.nowMs - it < 3 * 60_000L }
            var dotX = Float.NaN
            var dotY = Float.NaN
            if (lastAt != null && !folded && open >= PEN_B - 100f) {
                val nx = x(lastAt.toDouble())
                val ser = v.min
                val li = ser.indexAt(lastAt)
                if (nx in plotL..plotR + 2f && li in 0 until ser.size) {
                    val ny = y(ser.v[li])
                    dotX = nx; dotY = ny
                    // C-34 (critic round 2): while the scrub readout shows, the live dot is drawn here, under the readout
                    // (the beat overlay above the graph steps aside), so its ring never covers the readout's words
                    if (!live || shown.scrubA > 0f) nowDot(pal, nx, ny, 0f, -1f, false, dp)
                }
            }
            shown.dotX = dotX
            shown.dotY = dotY

            // scrub: a hairline, the point grows and fills with its zone's colour, a readout bubble clamped inside the card
            val sx = shown.scrubX
            val sa = shown.scrubA
            if (!sx.isNaN() && sa > 0f && !folded) {
                val px = plotL + sx * W
                val ser = seriesOf(v, d1 - d0)
                val t = tAtX(px)
                val i = HrEnvelope.indexNear(ser, t) ?: (ser.indexAt(t.toLong())).let { k ->
                    // nearest point within 2 % of the plot when the line is sparse
                    val reach = ((d1 - d0) * 0.02 / ser.stepMs).toInt().coerceAtLeast(1)
                    (0..reach).asSequence().flatMap { sequenceOf(k - it, k + it) }.firstOrNull { it in 0 until ser.size && !ser.v[it].isNaN() }
                }
                drawLine(text2C.copy(alpha = 0.9f * sa), Offset(px, plotT - 8f * dp), Offset(px, if (data != null) size.height else plotB), 1.2f * dp)
                val l1: String
                val l2: String
                var zc = text2C
                var atT = t.toLong()
                var pyT = plotB
                if (i != null) {
                    val bpm = ser.v[i].roundToInt()
                    val at = ser.tAt(i)
                    atT = at; pyT = y(bpm.toFloat())
                    val px2 = x(at.toDouble())
                    val zn = zones?.zoneOf(bpm) ?: -1
                    // a light tick when the finger crosses a zone line (no permission needed)
                    if (zn != shown.lastZone && shown.lastZone != -1 && !still && haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    shown.lastZone = zn
                    zc = if (zn >= 0) pal.zone(zn) else pal.line
                    val py = y(bpm.toFloat())
                    drawCircle(Color.White.copy(alpha = sa), (5f + 2f * sa) * dp, Offset(px2, py))
                    drawCircle(zc.copy(alpha = sa), (3.6f + 2f * sa) * dp, Offset(px2, py))
                    val multiDay = v.win.days.size >= 2
                    val secs = ser.stepMs < 60_000L
                    l1 = (if (multiDay) Fmt.weekday(Instant.ofEpochMilli(at).atZone(c12.zone).toLocalDate()) + " " else "") + c12.hm(at, secs) + "  ·  $bpm bpm"
                    l2 = (if (zn >= 0) (if (zn == 0) "Below zones" else "Zone $zn · ${ZONE_WORDS[zn]}") + " · " else "") + HrSrc.entries[ser.src[i].toInt()].words +
                        (v.marks.firstOrNull { at >= it.fromMs && at < it.toMs }?.let { " · " + it.kind.words } ?: "")
                } else {
                    l1 = c12.hm(t.toLong())
                    l2 = v.gaps.firstOrNull { t >= it.fromMs && t < it.toMs }?.why?.words?.replaceFirstChar { it.uppercase() } ?: "No reading"
                }
                val a = tm.tnum(l1, READ1)
                val b = tm.tnum(l2, READ2)
                // 4.2c: one line per lane on; the readout then sits right of the finger inside the plot (else left), never over the point
                val more = if (data != null && env != null) buf.lanes.laneLines(data, env.lanes.shown, atT, v.win.spanMs <= 26 * 3_600_000L, env.today).map { tm.tnum(it, READ2) } else emptyList()
                val bw = maxOf(a.size.width.toFloat(), b.size.width + 14f * dp, more.maxOfOrNull { it.size.width.toFloat() } ?: 0f) + 24f * dp
                val bh = a.size.height + b.size.height + more.sumOf { it.size.height } + 14f * dp
                var bx = (px - bw / 2f).coerceIn(0f, max(0f, size.width - bw))
                var by = -bh + 2f * dp
                if (data != null) {
                    bx = px + 14f * dp
                    if (bx + bw > size.width) bx = px - 14f * dp - bw
                    if (bx < 0f) bx = 0f
                    by = plotT
                    if (px >= bx - 6f * dp && px <= bx + bw + 6f * dp && pyT >= by - 6f * dp && pyT <= by + bh + 6f * dp) by = if (pyT - 14f * dp - bh >= -bh / 2f) pyT - 14f * dp - bh else pyT + 14f * dp
                }
                drawRoundRect(pal.pill.copy(alpha = sa), Offset(bx, by), Size(bw, bh), CornerRadius(12f * dp))
                drawText(a, textC.copy(alpha = sa), Offset(bx + 12f * dp, by + 6f * dp))
                drawCircle(zc.copy(alpha = sa), 4f * dp, Offset(bx + 16f * dp, by + 8f * dp + a.size.height + b.size.height / 2f))
                drawText(b, text2C.copy(alpha = sa), Offset(bx + 26f * dp, by + 8f * dp + a.size.height))
                var my = by + 8f * dp + a.size.height + b.size.height
                more.forEach { drawText(it, text2C.copy(alpha = sa), Offset(bx + 12f * dp, my)); my += it.size.height }
            }

            // the time axis: outgoing labels fade in the first 30 %, incoming in the last 40 % (never two sets readable at once)
            fun axis(x0: HrView, a: Float, overlayAxis: Boolean) {
                if (a <= 0f) return
                val ty = plotB + 12f * dp
                val spanMs = if (overlayAxis) 86_400_000.0 else (d1 - d0)
                // a multi-day timeline names its days instead (a tick at each midnight)
                val named = !overlayAxis && x0.win.days.size in 2..14 && spanMs >= 2 * 86_400_000.0
                val (step, secs) = if (named) 86_400_000L to false else tickStep(spanMs, W / dp)
                val base = if (overlayAxis) x0.days.firstOrNull()?.series?.t0?.toDouble() ?: d0 else d0
                val top = if (overlayAxis) base + spanMs else d1
                val zoneOff = c12.zone.rules.getOffset(Instant.ofEpochMilli(base.toLong())).totalSeconds * 1000L
                var t = Math.floorDiv(base.toLong() + zoneOff, step) * step - zoneOff
                while (t <= top + 1) {
                    val xx = if (overlayAxis) (plotL + (t - base) / spanMs * W).toFloat() else x(t.toDouble())
                    if (xx >= plotL - 1f && xx <= plotR + 1f) {
                        drawLine(text2C.copy(alpha = 0.7f * a), Offset(xx, ty - 6f * dp), Offset(xx, ty - 1f * dp), 1.5f * dp)
                        if (named) { t += step; continue }
                        val l = tm.measure(if (step >= 86_400_000L) Fmt.dayMonth(Instant.ofEpochMilli(t).atZone(c12.zone).toLocalDate()) else c12.tick(t, secs), AXIS)
                        val lx = (xx - l.size.width / 2f).coerceIn(-plotL, size.width - l.size.width)
                        drawText(l, text2C.copy(alpha = a), Offset(lx, ty + 2f * dp))
                    }
                    t += step
                }
                // day names under each day of a multi-day timeline (Today in cyan)
                if (named) {
                    x0.win.days.forEach { d ->
                        val s0 = DayClock.startMs(d, c12.zone, x0.win.endMin).toDouble()
                        val s1 = DayClock.startMs(d.plusDays(1), c12.zone, x0.win.endMin).toDouble()
                        val xa = max(x(s0), plotL); val xb = min(x(s1), plotR)
                        if (xb - xa < 30f * dp) return@forEach
                        val l = tm.measure(if (d == today) "Today" else Fmt.weekday(d), AXIS.copy(fontWeight = FontWeight.SemiBold))
                        drawText(l, (if (d == today) pal.line else textC).copy(alpha = a), Offset((xa + xb) / 2f - l.size.width / 2f, ty + 2f * dp))
                    }
                }
            }
            val chOut = 1f - seg(chRaw, 0f, 0.3f)
            val chIn = if (pv != null && pv.pick != v.pick) seg(chRaw, 0.6f, 1f) else 1f
            if (pv != null && pv.pick != v.pick) axis(pv, chOut, false)
            if (folded) {
                axis(v, chIn * (1f - seg(foldP, 0f, 0.3f)), false)
                axis(v, chIn * seg(foldP, 0.6f, 1f), true)
            } else axis(v, chIn, false)

            // nothing in this range: say so in the plot
            if (v.empty && open > 200f) {
                val words = shown.noSource ?: if (v.pick.range == HrRange.LIVE) "Waiting for the band's readings" else "No heart rate in this range yet"
                emptyWords(tm, words, VALUE, plotL, W, (plotT + plotB) / 2f, surface, text2C)
            }
        }
        if (live) Canvas(Modifier.matchParentSize().graphicsLayer()) {
            val nx = shown.dotX
            val ny = shown.dotY
            // C-34: no beat ring over the scrub readout (the graph draws the dot under it meanwhile)
            if (nx.isNaN() || ny.isNaN() || shown.scrubA > 0f) return@Canvas
            var bump = 0f
            var ring = -1f
            if (beats.ages(shown.beatT, shown.ages) == 1) {
                val rr = beats.rr(shown.beatT).takeIf { it > 0f } ?: 1f
                val p = shown.ages[0] / rr
                if (p in 0f..1f) { bump = sin(PI.toFloat() * seg(p, 0f, 0.35f)); ring = p }
            }
            nowDot(pal, nx, ny, bump, ring, true, density.density)
        }
    }
}

/** The now-dot: a core (bumped on a beat), and while live a ring that widens and fades after each beat. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.nowDot(pal: HrPal, nx: Float, ny: Float, bump: Float, ring: Float, live: Boolean, dp: Float) {
    if (ring >= 0f) drawCircle(pal.line.copy(alpha = 0.55f * (1f - ring)), (6f + 16f * ring) * dp, Offset(nx, ny), style = Stroke(1.6f * dp))
    else if (live) drawCircle(pal.line.copy(alpha = 0.25f), 18f * dp, Offset(nx, ny), style = Stroke(1.6f * dp))
    val r = (4.5f + 1.8f * bump) * dp
    drawCircle(pal.outline, r + 1.5f * dp, Offset(nx, ny))
    drawCircle(if (pal === DARK_PAL) Color.White else pal.line, r, Offset(nx, ny))
    drawCircle(pal.line, r, Offset(nx, ny), style = Stroke(1.6f * dp))
}

/**
 * 4.2c Clear: the source strip, the lanes and the hour strip under the plot, on the plot's own x mapping (the same
 * domain tween, zoom and scrub), labels at the right. Its height follows the lanes switching (layout phase only).
 */
@Composable
private fun LaneCanvas(
    shown: HrShown, env: ProEnv, onScale: (Boolean, Long) -> Unit, still: Boolean, scope: kotlinx.coroutines.CoroutineScope,
    onTap: (Float, Float, LaneCtx, Float) -> Boolean,
) {
    val cur = shown.cur
    if (cur?.data == null) return
    val density = LocalDensity.current
    val c12 = env.c12
    val painter = remember { LanePainter() }
    fun lanesDp() = env.lanes.order.sumOf { shown.laneF(it, env.lanes).toDouble() }.toFloat() * LaneGeo.LANE
    fun lkOf(w: Float, v: HrView, d0: Double, d1: Double): LaneCtx =
        LaneCtx(env.c, env.tm, density.density, c12.zone, c12, env.today, 2f * density.density, w - clearLabelW(env, v, density.density), d0, d1, false, HeartStyle.CLEAR)
    Canvas(
        Modifier.fillMaxWidth().layout { m, cons ->
            val h = ((LaneGeo.STRIP + lanesDp() + (if (ProGeo.hoursOn(shown.cur, env)) LaneGeo.HOURS else 0f)) * density.density).roundToInt()
            val pl = m.measure(cons.copy(minHeight = h, maxHeight = h))
            layout(pl.width, h) { pl.place(0, 0) }
        }.semantics { contentDescription = laneTalk(cur, env) }
            .hrGestures(shown, cur, still, scope, 160, 220, onScale,
                restart = listOf(env.lanes, env.gutter),
                onTap = { x, y, w ->
                    val v = shown.cur
                    if (v == null) false else {
                        val span = v.win.spanMs.toDouble()
                        onTap(x, y, lkOf(w, v, v.win.fromMs + shown.v0 * span, v.win.fromMs + shown.v1 * span), (LaneGeo.STRIP + lanesDp()) * density.density)
                    }
                },
            ) { x, w -> shown.scrubXs = (x / w).coerceIn(0f, 1f) },
    ) {
        val v = shown.cur ?: return@Canvas
        val data = v.data ?: return@Canvas
        val pv = shown.prev
        val ch = if (pv == null) 1f else EASE_IN_OUT.transform(shown.change)
        fun dom(x: HrView, a: Float, b: Float): Pair<Double, Double> {
            val f = x.win.fromMs.toDouble(); val span = x.win.spanMs.toDouble()
            return (f + a * span) to (f + b * span)
        }
        val (n0, n1) = dom(v, shown.v0, shown.v1)
        val (p0, p1) = pv?.let { dom(it, 0f, 1f) } ?: (n0 to n1)
        val lk = lkOf(size.width, v, lerpD(p0, n0, ch), lerpD(p1, n1, ch))
        val dp = density.density
        val open = shown.openT
        val pen = if (still) 1f else EASE_IN_OUT.transform(seg(open, PEN_A, PEN_B))
        val a = (1f - shown.fold(env.overlay)) * (if (pv != null && pv.pick != v.pick) seg(shown.change, 0.6f, 1f) else 1f)
        if (a <= 0f) return@Canvas
        val single = v.win.spanMs <= 26 * 3_600_000L
        clipRect(-1000f, 0f, if (pen < 1f) lk.plotL + pen * lk.W + 1f else size.width + 1000f, size.height) {
            painter.strip(this, v, lk, LaneGeo.STRIP / 2f * dp, a)
        }
        val bottom = painter.lanes(this, v, data, env.lanes.order, { shown.laneF(it, env.lanes) }, lk, LaneGeo.STRIP * dp, single, a, reveal = pen)
        if (ProGeo.hoursOn(v, env)) {
            painter.hours(this, data.hours!!, dayStart(v, c12.zone), lk, bottom, env.ui?.hourSel, a * (if (still) 1f else seg(open, PEN_B - 200f, PEN_B + 300f)))
            env.ui?.hourSel?.let { hs ->
                data.hours.firstOrNull { it.hour == hs }?.let { cell ->
                    val s0 = dayStart(v, c12.zone)
                    val (w1, w2) = painter.hourWords(cell, s0, c12)
                    // below the strip would leave the canvas: the tooltip sits over the lanes, above the cell
                    painter.tip(this, lk, w1.substringBefore(" · "), w1.substringAfter(" · "), w2, lk.x(s0 + (hs + 0.5) * 3_600_000.0).coerceIn(lk.plotL, lk.plotR), bottom, -1e9f, size.width, 1f - shown.scrubA)
                }
            }
        }
        // the scrub's guide goes on through every lane
        val sx = shown.scrubX
        if (!sx.isNaN() && shown.scrubA > 0f) {
            val px = lk.plotL + sx * lk.W
            drawLine(env.c.text2.copy(alpha = 0.9f * shown.scrubA), Offset(px, 0f), Offset(px, bottom), 1.2f * dp)
        }
    }
}

/**
 * The graph's touch: drag to scrub ([scrubAt] gets the finger's x and the canvas width), tap to read a point, pinch to
 * zoom down to seconds with a fling and the ends springing back, and G16 (a pinch past the edges steps the range).
 */
internal fun Modifier.hrGestures(
    shown: HrShown, cur: HrView?, still: Boolean, scope: kotlinx.coroutines.CoroutineScope, fadeIn: Int, fadeOut: Int,
    onScale: (Boolean, Long) -> Unit,
    /** 4.2c: a tap on a strip, cell or marker (x, y, width); true = handled (no point read). */
    onTap: ((Float, Float, Float) -> Boolean)? = null,
    /** 4.2c: a long press without moving (x, y, width): the note sheet. */
    onLong: ((Float, Float, Float) -> Unit)? = null,
    /** 4.2c: what the lambdas read (mode, lanes, gutter, style): a change restarts the handler, so a tap never runs an old mode. */
    restart: Any? = null,
    /**
     * 5.2 row 16a (the redesigned graph): a lifted finger's minute, a tap's too, stays this long (ms) and then goes back
     * to now; a new touch cancels the wait. null = the earlier graph's (a scrub fades 1.4 s after the lift, a tap stays).
     */
    hold: Long? = null,
    scrubAt: (Float, Float) -> Unit,
): Modifier = pointerInput(cur?.pick, onTap != null, onLong != null, restart, hold) {
    val zoomMin = if ((cur?.win?.spanMs ?: 0L) > 30 * 3_600_000L) 3_600_000.0 else if (cur?.fine != null) 120_000.0 else 20 * 60_000.0
    fun back(after: Long): kotlinx.coroutines.Job = scope.launch {
        kotlinx.coroutines.delay(after); shown.scrubAA.animateTo(0f, tween(fadeOut)); shown.scrubXs = Float.NaN
        shown.snapKey = null; shown.scrubDay = Long.MIN_VALUE; shown.glideA.snapTo(Float.NaN)
    }
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (hold != null) { shown.holdJob?.cancel(); shown.holdJob = null }
        var scrubbing = false
        var pinching = false
        var moved = Offset.Zero
        val vt = VelocityTracker()
        var lastCentroid = down.position
        var lastSpread = 0f
        var nowUp = down.uptimeMillis
        while (true) {
            // a long press: still under the touch slop when the long-press time runs out
            val waitLong = onLong != null && !scrubbing && !pinching && moved.getDistance() <= viewConfiguration.touchSlop
            val left = viewConfiguration.longPressTimeoutMillis - (nowUp - down.uptimeMillis)
            val ev = if (waitLong) withTimeoutOrNull(max(1L, left)) { awaitPointerEvent() } else awaitPointerEvent()
            ev?.changes?.firstOrNull()?.let { nowUp = it.uptimeMillis }
            if (ev == null) {
                onLong!!(down.position.x, down.position.y, size.width.toFloat())
                // swallow the rest of this press
                while (true) { val e2 = awaitPointerEvent(); e2.changes.forEach { it.consume() }; if (e2.changes.none { it.pressed }) break }
                return@awaitEachGesture
            }
            val pressed = ev.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size >= 2) {
                val c = pressed.fold(Offset.Zero) { a, p -> a + p.position } / pressed.size.toFloat()
                val spread = pressed.map { (it.position - c).getDistance() }.average().toFloat()
                if (!pinching) { pinching = true; scrubbing = false; shown.scrubXs = Float.NaN; lastCentroid = c; lastSpread = spread }
                val w = size.width.toFloat()
                val span = (shown.v1 - shown.v0)
                val k = if (lastSpread > 0f && spread > 0f) lastSpread / spread else 1f
                val win = cur?.win?.spanMs?.toDouble() ?: 1.0
                val newSpan = (span * k).coerceIn((zoomMin / win).toFloat().coerceAtMost(1f), 1.2f)
                val fx = c.x / w
                val at = shown.v0 + fx * span
                val dx = (c.x - lastCentroid.x) / w * newSpan
                val a = at - fx * newSpan - dx
                scope.launch { shown.v0A.snapTo(a); shown.v1A.snapTo(a + newSpan) }
                vt.addPosition(ev.changes.first().uptimeMillis, c)
                lastCentroid = c; lastSpread = spread
                ev.changes.forEach { it.consume() }
            } else if (!pinching) {
                val ch = pressed.first()
                moved += ch.positionChange()
                if (!scrubbing && abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) > abs(moved.y)) scrubbing = true
                if (!scrubbing && abs(moved.y) > viewConfiguration.touchSlop) break // the page scrolls
                if (scrubbing) {
                    scrubAt(ch.position.x, size.width.toFloat())
                    scope.launch { if (shown.scrubAA.targetValue != 1f) shown.scrubAA.animateTo(1f, tween(fadeIn)) }
                    ch.consume()
                }
            }
        }
        if (!scrubbing && !pinching && onTap?.invoke(down.position.x, down.position.y, size.width.toFloat()) == true) Unit
        else if (!scrubbing && !pinching) { // a tap reads that point
            scrubAt(down.position.x, size.width.toFloat())
            scope.launch { shown.scrubAA.snapTo(0f); shown.scrubAA.animateTo(1f, tween(fadeIn)) }
            if (hold != null) shown.holdJob = back(hold + fadeIn)
        } else if (scrubbing) {
            if (hold != null) shown.holdJob = back(hold) else back(1400)
        }
        if (pinching) cur?.let { cv ->
            // G16: past the edges = the next range out; one day or less of several = that day
            val span = shown.v1 - shown.v0
            val mid = cv.win.fromMs + ((shown.v0 + span / 2f).coerceIn(0f, 1f) * cv.win.spanMs).toLong()
            if (span > 1.1f) onScale(true, mid)
            else if (cv.pick.range.multiDay && span * cv.win.spanMs <= 26 * 3_600_000L) onScale(false, mid)
        }
        if (pinching) scope.launch {
            val v = vt.calculateVelocity().x / size.width * (shown.v1 - shown.v0)
            val span = shown.v1 - shown.v0
            if (!still && abs(v) > 0.02f) {
                launch { shown.v0A.animateDecay(-v, exponentialDecay(1.5f)) }
                shown.v1A.animateDecay(-v, exponentialDecay(1.5f))
            }
            // the range's ends spring back
            val s0 = shown.v0
            val fixed = when {
                span >= 1f -> 0f
                s0 < 0f -> 0f
                s0 + span > 1f -> 1f - span
                else -> s0
            }
            val sp = min(span, 1f)
            if (fixed != s0 || sp != span) {
                val spec = spring<Float>(dampingRatio = 0.8f, stiffness = 300f)
                launch { shown.v0A.animateTo(fixed, spec) }
                shown.v1A.animateTo(fixed + sp, spec)
            }
        }
    }
}

/** A tick step (ms) at least about 64 dp apart over [widthDp], and whether the labels need seconds. */
private fun tickStep(spanMs: Double, widthDp: Float): Pair<Long, Boolean> {
    val steps = longArrayOf(5_000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000, 900_000, 1_800_000, 3_600_000, 7_200_000,
        10_800_000, 21_600_000, 43_200_000, 86_400_000, 172_800_000, 432_000_000, 604_800_000)
    val perDp = spanMs / max(1f, widthDp)
    val st = steps.firstOrNull { it / perDp >= 64.0 } ?: steps.last()
    return st to (st < 60_000L)
}

// ---------------------------------------------------------------- the overlay legend

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverlayLegend(shown: HrShown, pal: HrPal, today: LocalDate, overlay: Boolean) {
    val v = shown.cur ?: return
    val days = v.days
    if (days.size !in 2..7 || (!overlay && shown.fold(overlay) == 0f)) return
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 4.dp).graphicsLayer { alpha = seg(shown.fold(overlay), 0.5f, 1f) },
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        days.forEachIndexed { i, d ->
            Row(Modifier.heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = 16.dp, height = 4.dp).clip(Radius.full).drawBehind { drawRect(pal.day(i, days.size, d.today)) })
                Spacer(Modifier.width(6.dp))
                T(if (d.date == today) "Today" else Fmt.weekday(d.date), AirType.label)
            }
        }
    }
}

// ---------------------------------------------------------------- stats under the card (counted in the draw phase)

/** A number that counts in the draw phase: [value] from [from] by [progress] (no recomposition per frame). */
@Composable
private fun CountNum(value: Int?, from: Int?, progress: () -> Float, style: TextStyle, color: Color, fmt: (Int) -> String) {
    val tm = rememberTextMeasurer(cacheSize = 32)
    val final = value?.let(fmt) ?: "–"
    val widest = listOfNotNull(final, from?.let(fmt)).maxBy { it.length }
    val lay = remember(widest, style) { tm.measure(widest, style) }
    val d = LocalDensity.current
    Box(
        Modifier.size(with(d) { lay.size.width.toDp() + 2.dp }, with(d) { lay.size.height.toDp() })
            .semantics { contentDescription = final }
            .drawBehind {
                val p = progress()
                val txt = if (value == null) "–" else fmt(lerpF((from ?: 0).toFloat(), value.toFloat(), p).roundToInt())
                drawText(tm.measure(txt, style), color)
            },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatsBlock(shown: HrShown, pal: HrPal, today: LocalDate, zones: Zones?, compact: Boolean = false, zonesRows: Boolean = true) {
    val v = shown.cur ?: return
    val pv = shown.prev?.takeIf { it.pick != v.pick }
    val st = v.stats
    val ps = pv?.stats
    val numStyle = AirType.titleL.copy(fontFamily = Inter.display, fontFeatureSettings = "tnum", color = air.text)
    // counts up on open, then from the old range's numbers to the new one's
    val prog: () -> Float = {
        if (pv != null) EASE_IN_OUT.transform(shown.change)
        else EASE_IN_OUT.transform(seg(shown.openT, PEN_A, PEN_B))
    }
    val title = when {
        v.pick.range == HrRange.LIVE -> "Last 3 minutes"
        v.win.days.size == 1 && v.pick.range.spanMs == 0L -> if (v.win.days.first() == today) "Today" else Fmt.date(v.win.days.first(), today)
        v.pick.range.spanMs > 0 -> if (v.pick.range == HrRange.H1) "This hour" else "These 6 hours"
        else -> "These ${v.win.days.size} days"
    }
    val large = LocalDensity.current.fontScale > 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val full = maxWidth
        val cell = (if (large) full / 2 else full / 4) - 1.dp
        Column {
            T(title, AirType.titleS, color = air.text2)
            Spacer(Modifier.height(8.dp))
            FlowRow(Modifier.fillMaxWidth()) {
                // a pro style shows low and high above (compact): average and resting stay here
                listOf(
                    Triple("Low", st.low, ps?.low), Triple("Average", st.avg, ps?.avg), Triple("High", st.high, ps?.high),
                ).filter { !compact || it.first == "Average" }.forEach { (k, n, o) ->
                    Column(Modifier.width(cell).padding(bottom = 12.dp)) {
                        T(k, AirType.secondary, color = air.text2)
                        Row(verticalAlignment = Alignment.Bottom) {
                            CountNum(n, o, prog, numStyle, air.text) { "$it" }
                            if (n != null) { Spacer(Modifier.width(4.dp)); T("bpm", AirType.secondary, color = air.text2) }
                        }
                    }
                }
                Column(Modifier.width(cell).padding(bottom = 12.dp)) {
                    T("Resting", AirType.secondary, color = air.text2)
                    val r = v.rest
                    Row(verticalAlignment = Alignment.Bottom) {
                        CountNum(r?.first, pv?.rest?.first, prog, numStyle, air.text) { "$it" }
                        if (r != null) { Spacer(Modifier.width(4.dp)); T("bpm", AirType.secondary, color = air.text2) }
                    }
                    r?.second?.takeIf { it != v.win.days.lastOrNull() }?.let { d ->
                        T(if (d == today.minusDays(1)) "yesterday" else Fmt.date(d, today), AirType.secondary, color = air.text2)
                    }
                }
            }
            if (zonesRows && zones != null && st.zones != null) {
                Spacer(Modifier.height(8.dp))
                T("Time in zones", AirType.titleS, color = air.text2)
                Spacer(Modifier.height(8.dp))
                val zcell = (if (large) full / 2 else full / 3) - 1.dp
                FlowRow(Modifier.fillMaxWidth()) {
                    (0..5).forEach { z ->
                        Column(Modifier.width(zcell).padding(bottom = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(10.dp).clip(CircleShape).drawBehind { drawRect(pal.zone(z)) })
                                Spacer(Modifier.width(6.dp))
                                T(if (z == 0) "Below zones" else ZONE_WORDS[z], AirType.label, maxLines = 1)
                            }
                            val toMin: (Int) -> Int = { n -> (n * st.stepMs / 60_000L).toInt() }
                            val fmt: (Int) -> String = if (st.stepMs < 60_000L) { n -> if (n < 60) "$n s" else "${n / 60} m ${n % 60} s" } else { n -> Fmt.dur(n) }
                            val unitN = if (st.stepMs < 60_000L) st.zones[z] else toMin(st.zones[z])
                            val unitO = ps?.zones?.let { if (ps.stepMs < 60_000L) it[z] else (it[z] * ps.stepMs / 60_000L).toInt() }
                            CountNum(unitN, unitO, prog, AirType.titleS.copy(fontFeatureSettings = "tnum", color = air.text), air.text, fmt)
                        }
                    }
                }
            }
            if (!v.empty) {
                Note(
                    (if (st.stepMs < 60_000L) "${st.points} readings" else Fmt.dur((st.hours * 60).roundToInt()) + " with readings") +
                        (if (st.live > 0 && st.synced > 0) " · ${Fmt.dur(minOf(st.live, st.points).let { (it * st.stepMs / 60_000L).toInt() })} live, ${Fmt.dur((st.synced * st.stepMs / 60_000L).toInt())} synced"
                        else if (st.live > 0) " · all live over Bluetooth" else " · all synced through Health Connect") +
                        (if (st.stepMs < 60_000L) ". Low and high are single readings." else ". Low and high are a minute's average."),
                )
            }
        }
    }
}

// ---------------------------------------------------------------- Custom: a date-range picker back to the first day held

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RangeDialog(today: LocalDate, first: LocalDate?, pick: HrPick, onClose: () -> Unit, onPick: (LocalDate, LocalDate) -> Unit) {
    fun ms(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val lo = first ?: today.minusDays(30)
    val st = rememberDateRangePickerState(
        initialSelectedStartDateMillis = pick.from?.let(::ms), initialSelectedEndDateMillis = pick.to?.let(::ms),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean { val d = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate(); return !d.isBefore(lo) && !d.isAfter(today) }
            override fun isSelectableYear(year: Int) = year in lo.year..today.year
        },
    )
    DatePickerDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton("Show") {
                val a = st.selectedStartDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                val b = st.selectedEndDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() } ?: a
                if (a != null && b != null) onPick(a, b) else onClose()
            }
        },
        dismissButton = { TextButton("Cancel", onClick = onClose) },
    ) { DateRangePicker(st, Modifier.heightIn(max = 520.dp), title = { T("Any days back to ${Fmt.date(lo, today)}", AirType.titleS, Modifier.padding(start = 24.dp, top = 16.dp)) }) }
}

// ---------------------------------------------------------------- 4.2 G22 feel and G23 hear the heart graph

/** G22: the point under a scrub at [fx] (0..1 of the canvas) of [v] zoomed to [v0]..[v1]: its key and strength 0..1. */
internal object HrFeel {
    fun at(v: HrView, v0: Float, v1: Float, fx: Float, widthPx: Float, dp: Float): Pair<Long, Float>? {
        val plotL = 2f * dp
        val plotR = widthPx - 46f * dp
        if (plotR <= plotL) return null
        val f = ((fx * widthPx - plotL) / (plotR - plotL)).coerceIn(0f, 1f)
        val span = v.win.spanMs.toDouble()
        val t = v.win.fromMs + ((v0 + f * (v1 - v0)) * span).toLong()
        val fine = v.fine?.takeIf { (v1 - v0) * span <= 45 * 60_000.0 }
        val ser = fine ?: v.min
        val i = ser.indexAt(t)
        if (i !in 0 until ser.size) return null
        val bpm = ser.v[i]
        val lo = v.stats.low ?: return null
        val hi = v.stats.high ?: return null
        if (bpm.isNaN()) return null
        return (i.toLong() + if (fine != null) 1_000_000_000L else 0L) to ChartFeel.frac(bpm.toDouble(), lo.toDouble(), hi.toDouble())
    }

    /** G23: the shown range as about [n] slots (each the mean of its minutes; null where none). */
    fun slots(v: HrView, n: Int = 160): List<Double?> {
        val ser = v.min
        if (ser.size == 0) return emptyList()
        val k = maxOf(1, (ser.size + n - 1) / n)
        return (0 until ser.size step k).map { a ->
            var sum = 0.0; var c = 0
            for (i in a until minOf(ser.size, a + k)) if (!ser.v[i].isNaN()) { sum += ser.v[i]; c++ }
            if (c == 0) null else sum / c
        }
    }
}

/** G23: with Hear the chart on, a button under the graph plays the shown range as a rising and falling tone. */
@Composable
private fun HearGraph(shown: HrShown) {
    if (!LocalLook.current.hear) return
    val v = shown.cur ?: return
    if (v.empty) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton("Hear this graph") { PcmPlayer.play(ChartTone.pcm(HrFeel.slots(v))) }
    }
}
