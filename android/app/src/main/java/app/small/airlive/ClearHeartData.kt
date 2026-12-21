package app.small.airlive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 4.2c: the heart graph's data cards and sheets (design/day-chart-data/HANDOFF.md sections 3-12), under the graph in
 * every style and in Clear: Explain rises, Recovery, Time in zones, Distribution, Day numbers, Trends; the Layers,
 * Compare with, Note and Share sheets. CLEAR only (Inter, tokens, flat surfaces); every number measured or worked out
 * with its method in an info line.
 */

/** The data features' state, held by the graph card; the sheets and cards read it live. */
internal class HrDataUi {
    /** The Layers setting (kept in step with the settings each composition) and how to store a change. */
    var lanes by mutableStateOf(LaneSet())
    var setLanes: (LaneSet) -> Unit = {}
    var compare by mutableStateOf(ComparePick())
    var mode by mutableStateOf(HrMode.LINE)
    /** The tapped hour-strip cell, the tapped heat-map cell (day row, hour). */
    var hourSel by mutableStateOf<Int?>(null)
    var heatSel by mutableStateOf<Pair<Int, Int>?>(null)
    /**
     * A lane switched on or off: when (System.nanoTime() / 1e6, the frame clock's base) and to which state, for its
     * grow / shrink (absent = settled). The Layers sheet writes it.
     */
    val laneAnim = HashMap<Lane, Pair<Long, Boolean>>()
    var onNote: (NoteCmd) -> Unit = {}
    /** Zooms the shown day to [fromMs, toMs) (hour strip); opens a day, and an hour of it (heat map). */
    var zoomTo: (Long, Long) -> Unit = { _, _ -> }
    var openDay: (LocalDate, Int?) -> Unit = { _, _ -> }
    /** Shares the card as a picture (true) or the minutes as a table (false). */
    var share: (Boolean) -> Unit = {}
    /** The shown range in words for the Share sheet ("Today 00:00–22:15"); the card sets it (null = no line). */
    var rangeWords by mutableStateOf<String?>(null)
}

// ======================================================================================================== words

/** "26 min", "6 h 41 m", "21 h 01 m". */
private fun hmDur(min: Int): String = if (min < 60) "$min min" else String.format(Locale.US, "%d h %02d m", min / 60, min % 60)

/** The range shown, in words: "Today 00:00–22:15", "Mon 7 Dec", "These 5 days". */
internal fun dataRangeWords(v: HrView, e: ProEnv): String {
    val days = v.win.days
    return when {
        v.pick.range == HrRange.LIVE -> "Last 3 minutes"
        v.pick.range == HrRange.H1 -> if (v.pick.back == 0) "Last hour" else e.c12.hm(v.win.fromMs) + "–" + e.c12.hm(v.win.toMs)
        v.pick.range == HrRange.H6 -> if (v.pick.back == 0) "Last 6 hours" else e.c12.hm(v.win.fromMs) + "–" + e.c12.hm(v.win.toMs)
        days.size == 1 && days[0] == e.today -> "Today " + e.c12.hm(v.win.fromMs) + "–" + e.c12.hm(min(v.nowMs, v.win.toMs))
        days.size == 1 -> Fmt.date(days[0], e.today)
        else -> "These ${days.size} days"
    }
}

/**
 * "Normal for you (78–79)", "3 bpm above your usual (78–79)": [diffUnit] follows the difference, [rangeUnit] the range.
 * The mark leads the line as an icon (check, arrow up, arrow down), never colour alone; above or below is not a warning.
 * Round 8 P-128 (2): the mark and the gap come from the shown, rounded value and bound (P-114's rule: YourUsual.side and
 * gap at a step of 1, as every caller writes whole numbers), so "172 beats above your usual (81,203–84,901)" beside
 * "about 85,073" adds up on the page (unrounded, 85,073 − 84,900.5 read 173). What the old rule (DayNumbers.vs)
 * protected, and still does: a value inside the band, or less than one shown step past its edge, reads "Normal for you".
 */
internal fun vsWords(
    v: Double, u: Usual, diffUnit: String = "", rangeUnit: String = "", fmt: (Double) -> String = { it.roundToInt().toString() },
): Pair<VsMark, String> {
    val m = when (YourUsual.side(v, u.lo, u.hi, 1.0)) { 1 -> VsMark.ABOVE; -1 -> VsMark.BELOW; else -> VsMark.NORMAL }
    val d = YourUsual.gap(v, u.lo, u.hi, 1.0)
    val lo = fmt(u.lo); val hi = fmt(u.hi)
    val range = (if (lo == hi) lo else "$lo–$hi") + rangeUnit
    return m to when (m) {
        VsMark.NORMAL -> "Normal for you ($range)"
        VsMark.ABOVE -> "${fmt(d)}$diffUnit above your usual ($range)"
        VsMark.BELOW -> "${fmt(d)}$diffUnit below your usual ($range)"
    }
}

/** A vs-usual line: a check for normal, an arrow for above or below, the words in text2. */
@Composable
private fun VsLine(m: VsMark, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        val (icon, tint) = when (m) {
            VsMark.NORMAL -> Icons.Rounded.CheckCircle to air.good
            VsMark.ABOVE -> Icons.Rounded.ArrowUpward to air.text2
            VsMark.BELOW -> Icons.Rounded.ArrowDownward to air.text2
        }
        Icon(icon, null, Modifier.padding(top = 2.dp).size(18.dp), tint = tint)
        Spacer(Modifier.width(6.dp))
        T(text, AirType.secondary, color = air.text2)
    }
}

/** Text at 150 % and up: a row's trailing value moves under its words so neither is squeezed. */
@Composable
private fun bigText(): Boolean = LocalDensity.current.fontScale >= 1.5f

private fun dropWord(d: Int?): String = d?.let { minus(it) } ?: "–"

private fun plural(name: String): String = name.lowercase(Locale.ROOT).let { if (it.endsWith("s")) it else it + "s" }

// ======================================================================================================== the cards

/** The cards under the graph for the range shown (single day: all of them; several days: zones and trends). */
@Composable
internal fun DataCards(s: UiState, shown: HrShown, e: ProEnv, h: HrDataUi) {
    val v = shown.cur ?: return
    val d = v.data ?: return
    val single = v.pick.range != HrRange.LIVE && v.win.days.size == 1
    val day = v.win.days.lastOrNull() ?: e.today
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(32.dp)) {
        if (single) {
            RisesCard(v, d, e, day)
            // round 7 P-108: the workout usual is HEART's own (HeartFacts.workoutRecovery: one median, one count)
            RecoveryCard(v, d, e, day, HeartFacts.workoutRecovery(s, day, heartZone, open = day == e.today && !s.past))
        }
        if (v.pick.range != HrRange.LIVE) ZonesCard(v, d, e, single)
        if (single) {
            DistCard(shown, v, d, e, day)
            // round 7 P-109: last night's Night dip is the insights' own night (the one dip Last night and the score read)
            NumbersCard(v, d, e, day, s.insight?.night?.takeIf { DayClock.dayOf(it.end, e.c12.zone) == day })
        }
        if (v.pick.range != HrRange.LIVE) TrendsCards(shown, v, d, e)
    }
}

// ---------------------------------------------------------------------------------------------------- Explain rises

/** The row's second line: the tag, and where it was read when the tag does not say it. */
private fun riseSub(r: Rise): String = when (r.cause) {
    RiseCause.SESSION -> if (r.words.endsWith(ActSrc.RECORDED.words)) r.words + " · your recording" else r.words
    RiseCause.ASLEEP -> r.words + " · band sleep"
    RiseCause.REST -> r.words + " · " + r.detail.substringAfter(", ").substringBefore(" in ") + ", no activity"
    else -> r.words
}

/**
 * "22:07 · +25 bpm in 5 min" for a rise; a peak above zone 2 that is not a 25+ climb within 5 minutes says so instead
 * ("18:33 · peak in zone 5"), so a small or zero difference is never shown as a rise.
 */
private fun riseTitle(r: Rise, hm: String, z: Zones?): String {
    if (r.up >= Rises.UP) return "$hm · +${r.up} bpm in ${r.mins} min"
    val zone = z?.zoneOf(r.bpm) ?: 0
    return if (zone >= 3) "$hm · peak in zone $zone" else "$hm · rise of ${Rises.UP}+ bpm"
}

private fun riseTalk(r: Rise, hm: String, z: Zones?): String {
    val cause = when (r.cause) {
        RiseCause.REST -> "at rest: under ${Rises.STEPS} steps, no activity, not asleep"
        else -> r.words.replace(" · ", ", ").lowercase(Locale.ROOT)
    }
    val what = if (r.up >= Rises.UP) "Rise at $hm, up ${r.up} beats per minute in ${r.mins} minute${if (r.mins == 1) "" else "s"}" else riseTitle(r, hm, z).replace(" · ", ", ")
    return "$what, to ${r.bpm} beats per minute, $cause."
}

@Composable
private fun RisesCard(v: HrView, d: DataExtra, e: ProEnv, day: LocalDate) {
    val isToday = day == e.today
    val hasLanes = d.lanes.any { it.date == day }
    Section("Explain rises", riseInfo()) {
        when {
            v.empty -> CardNote("No heart readings ${if (isToday) "today" else "on this day"} yet.")
            !hasLanes -> CardNote("No steps, activity or sleep are kept for this day, so its rises are not named.")
            else -> {
                val open = remember(v.pick, day) { mutableStateMapOf<Long, Boolean>() }
                val big = bigText()
                RowGroup {
                    d.rises.asReversed().forEach { r ->
                        val hm = e.c12.hm(r.atMs)
                        val expanded = open[r.atMs] == true
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 72.dp)
                                .clickable(onClickLabel = if (expanded) "Hide what the lanes held" else "Show what the lanes held") { open[r.atMs] = !expanded }
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .semantics(mergeDescendants = true) { contentDescription = riseTalk(r, hm, e.zones) + if (expanded) " " + r.detail else "" },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.TrendingUp, null, Modifier.size(24.dp), tint = air.text2)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                T(riseTitle(r, hm, e.zones), AirType.body)
                                if (big) T("${r.bpm} bpm", AirType.bodyStrong)
                                T(riseSub(r), AirType.secondary, color = air.text2)
                                if (expanded) T(r.detail.replaceFirstChar { it.uppercase() }, AirType.secondary, color = air.text2)
                            }
                            if (!big) { Spacer(Modifier.width(12.dp)); T("${r.bpm} bpm", AirType.bodyStrong, maxLines = 1) }
                        }
                        Divider(56.dp)
                    }
                    Column(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                        T(if (d.rises.isEmpty()) "No rises of ${Rises.UP}+ bpm within ${Rises.WITHIN} min ${if (isToday) "today" else "on this day"}" else Rises.restWords(d.restRises, d.restUsual, isToday), AirType.body)
                        T("At rest = under ${Rises.STEPS} steps, under ${Rises.FLOORS} floors, no activity, not asleep", AirType.secondary, color = air.text2)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Note("Rises of ${Rises.UP}+ bpm within ${Rises.WITHIN} min, and peaks above zone 2. The tag only names what your band and phone recorded.")
            }
        }
    }
}

/** A short line inside a card (a card's own empty words). */
@Composable
private fun CardNote(text: String) {
    Box(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface).padding(horizontal = 16.dp, vertical = 16.dp)) { T(text, AirType.body, color = air.text2) }
}

// ---------------------------------------------------------------------------------------------------- Recovery

/** One "Usual after a ..." row: [d1] null = the 1-minute drop not read for every effort the usual counts ("–"). */
private class UsualRow(val kind: String, val d1: String?, val d2: String, val n: Int, val sub: String, val talk: String)

/**
 * Round 7 P-108: the usual rows. A workout's is HEART's ([hf] = HeartFacts.workoutRecovery: the 2-minute median and the
 * count of the workouts in the 30 days before the newest one up to this day, written as HEART writes it), with its
 * 1-minute median over the same workouts as this graph reads them, only when the graph holds every one of them. Zone 3+
 * efforts and recordings keep the graph's own usual over the [HrDataLoad.BACK] days before (HEART has none of them).
 */
private fun usualRows(hf: HeartFacts.Recovery?, d: DataExtra, today: LocalDate): List<UsualRow> {
    val own = d.recovUsual.filterKeys { it != "Workout" }.map { (k, u) ->
        val name = k.lowercase(Locale.ROOT)
        UsualRow(k, minus(u.drop1), minus(u.drop2), u.n, "${u.n} ${plural(k)} in the ${HrDataLoad.BACK} days before",
            "Usual after a $name: down ${u.drop1} in 1 minute and ${u.drop2} in 2 minutes, from ${u.n} ${plural(k)}.")
    }
    val work = hf?.usual?.let { u2 ->
        val ends = hf.before.map { it.at.toEpochMilli() }.toSet()
        val ones = (d.recPast + d.recov.filter { !it.open }).filter { Recovery.kind(it.name) == "Workout" && it.toMs in ends }.distinctBy { it.toMs }.mapNotNull { it.drop1 }
        val u1 = if (ones.size == hf.n) HrPro.median(ones) else null
        val newest = (hf.newest.workout ?: "a workout") + " (" + HeartFacts.whenWords(hf.newest.at.atZone(heartZone).toLocalDate(), today, "today") + ")"
        UsualRow(
            "Workout", u1?.let { HeartFacts.usualDrop(it) }, HeartFacts.usualDrop(u2), hf.n, "${hf.n} workouts in the 30 days before $newest, as HEART counts",
            "Usual after a workout, as HEART counts it: down $u2 in 2 minutes" + (u1?.let { " and $it in 1 minute" } ?: "") + ", from ${hf.n} workouts in the 30 days before $newest.",
        )
    }
    return (own + listOfNotNull(work)).sortedByDescending { it.n }.take(3)
}

@Composable
private fun RecoveryCard(v: HrView, d: DataExtra, e: ProEnv, day: LocalDate, hf: HeartFacts.Recovery?) {
    val isToday = day == e.today
    val usuals = usualRows(hf, d, e.today)
    Section("Recovery after effort", recovInfo()) {
        if (d.recov.isEmpty() && usuals.isEmpty()) {
            CardNote("No band session, recording or zone 3+ effort of ${Recovery.EFFORT_MIN} min or more ${if (isToday) "today" else "on this day"}.")
            return@Section
        }
        val hm = e.c12::hm
        Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface)) {
            // the column heads
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp).semantics { contentDescription = "Drop in beats per minute 1 and 2 minutes after each effort ended" }, verticalAlignment = Alignment.CenterVertically) {
                T("Drop in bpm after it ended", AirType.secondary, Modifier.weight(1f), color = air.text2)
                if (!bigText()) {
                    T("1 min", AirType.secondary, Modifier.widthIn(min = 64.dp), color = air.text2, align = androidx.compose.ui.text.style.TextAlign.End)
                    T("2 min", AirType.secondary, Modifier.widthIn(min = 64.dp), color = air.text2, align = androidx.compose.ui.text.style.TextAlign.End)
                }
            }
            val rows = d.recov.sortedWith(compareByDescending<Recov> { it.open && it.drop1 == null }.thenByDescending { it.toMs })
            rows.forEach { r ->
                Divider(16.dp)
                val openNow = r.open && r.toMs >= v.nowMs
                val title = r.name + " " + hm(r.fromMs, false) + "–" + (if (openNow) "now" else hm(r.toMs, false))
                val sub = when {
                    openNow -> (if (r.name == "Recording") "Recording" else r.srcWords) + " · shows 2 min after you stop"
                    r.open -> r.srcWords + " · 2 min mark in a moment"
                    r.drop1 == null -> "No band readings at its end"
                    else -> r.srcWords
                }
                val u = usuals.firstOrNull { it.kind == Recovery.kind(r.name) }
                val talk = if (r.drop1 == null) "$title. $sub." else "${r.name} ${hm(r.fromMs, false)} to ${hm(r.toMs, false)}, heart rate down ${r.drop1} in 1 minute" +
                    (r.drop2?.let { " and $it in 2 minutes" } ?: "") + "." + (u?.let { " " + it.talk } ?: "")
                RecRow(title, sub, dropWord(r.drop1), dropWord(r.drop2), dim = r.drop1 == null, talk = talk)
            }
            usuals.forEach { u ->
                Divider(16.dp)
                RecRow("Usual after a ${u.kind.lowercase(Locale.ROOT)}", u.sub, u.d1 ?: "–", u.d2, dim = false, talk = u.talk)
            }
        }
        if (e.zones != null && d.recov.none { it.name == "Zone 3+ effort" }) {
            Spacer(Modifier.height(8.dp))
            Note("No zone 3+ effort of ${Recovery.EFFORT_MIN} min or more outside a session ${if (isToday) "today" else "on this day"}.")
        }
    }
}

@Composable
private fun RecRow(title: String, sub: String, d1: String, d2: String, dim: Boolean, talk: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) { contentDescription = talk },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val c = if (dim) air.text2 else air.text
        if (bigText()) {
            Column(Modifier.weight(1f)) {
                T(title, AirType.body)
                T("$d1 in 1 min · $d2 in 2 min", AirType.bodyStrong, color = c)
                T(sub, AirType.secondary, color = air.text2)
            }
            return@Row
        }
        Column(Modifier.weight(1f)) {
            T(title, AirType.body)
            T(sub, AirType.secondary, color = air.text2)
        }
        T(d1, AirType.bodyStrong, Modifier.widthIn(min = 64.dp), color = c, align = androidx.compose.ui.text.style.TextAlign.End, maxLines = 1)
        T(d2, AirType.bodyStrong, Modifier.widthIn(min = 64.dp), color = c, align = androidx.compose.ui.text.style.TextAlign.End, maxLines = 1)
    }
}

// ---------------------------------------------------------------------------------------------------- Time in zones

private fun zonesInfo(z: Zones?): InfoText = InfoText(
    what = "Minutes in each heart zone in the range shown, and by hour in the strip under the graph.",
    how = "Each minute's heart rate (the average of the band's readings in it) counts once, in its zone. " +
        // round 4 C-99: the zones in use, said from their own source (threshold, measured or estimated max), never a fixed rule
        (z?.let { it.howWords(it.bounds.joinToString(", ")) + " " } ?: "Zones 1 to 5 start at 50, 60, 70, 80 and 90 % of your heart rate reserve (maximum − resting) above resting; they need your age. ") +
        "The hour strip colours each hour by the highest zone held ${HourZones.HOLD}+ minutes in it.",
    from = "Heart rate: your band, live over Bluetooth or synced by Google Health. Worked out by Air Live.",
    good = "Minutes without a reading count in no zone; the line above the bar says how many have one.",
)

@Composable
private fun ZonesCard(v: HrView, d: DataExtra, e: ProEnv, single: Boolean) {
    val z = e.zones
    val st = v.stats
    Section("Time in zones", zonesInfo(z)) {
        val zs = st.zones
        if (z == null || zs == null) { CardNote(HeartFacts.zonesNeed(e.age)); return@Section }
        if (v.empty) { CardNote(if (v.win.toMs > v.nowMs) "No heart readings in this range yet." else "No heart readings in this range."); return@Section }
        val toMin: (Int) -> Int = { n -> (n * st.stepMs / 60_000L).toInt() }
        val mins = IntArray(6) { toMin(zs[it]) }
        val tot = max(1, mins.sum())
        Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface).padding(16.dp)) {
            T("${dataRangeWords(v, e)} · ${hmDur(mins.sum())} with data", AirType.secondary, color = air.text2)
            Spacer(Modifier.height(12.dp))
            val c = air
            Box(
                Modifier.fillMaxWidth().height(24.dp).semantics { contentDescription = "Time in zones: " + (5 downTo 0).filter { mins[it] > 0 }.joinToString(", ") { k -> (if (k == 0) "below zone 1" else "zone $k") + " " + hmDur(mins[k]) } }
                    .drawBehind {
                        val gap = 2.dp.toPx()
                        val shown = (0..5).filter { mins[it] > 0 }
                        val wAll = size.width - gap * (shown.size - 1).coerceAtLeast(0)
                        var x = 0f
                        shown.forEach { k ->
                            val w = max(2.dp.toPx(), wAll * mins[k] / tot)
                            drawRoundRect(if (k == 0) c.surface2 else c.z[k - 1], Offset(x, 0f), Size(min(w, size.width - x), size.height), CornerRadius(4.dp.toPx()))
                            if (k == 0) drawRoundRect(c.outline, Offset(x + 0.5f, 0.5f), Size(min(w, size.width - x) - 1f, size.height - 1f), CornerRadius(4.dp.toPx()), style = Stroke(1f))
                            x += w + gap
                        }
                    },
            )
            Spacer(Modifier.height(8.dp))
            val big = bigText()
            for (k in 5 downTo 0) {
                val label = if (k == 0) "Below zone 1" else zoneFrom(k, z.bounds[k - 1]) // round 4 P-67
                // 4.6 (BACKLOG 8b): time in a zone that rounds to 0 % reads "<1 %"
                val pct = Share.pct(mins[k].toDouble(), tot.toDouble())
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics(mergeDescendants = true) {
                        contentDescription = (if (k == 0) "Below zone 1" else zoneFrom(k, z.bounds[k - 1])) + ", ${hmDur(mins[k])}, ${Share.words(mins[k].toDouble(), tot.toDouble())}"
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(12.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(if (k == 0) air.surface2 else air.z[k - 1])
                        .then(if (k == 0) Modifier.border(1.dp, air.outline, androidx.compose.foundation.shape.RoundedCornerShape(3.dp)) else Modifier))
                    Spacer(Modifier.width(10.dp))
                    val value = "${hmDur(mins[k])} · $pct"
                    if (big) Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        T(label, AirType.secondary, color = air.text2)
                        T(value, AirType.bodyStrong, color = if (mins[k] > 0) air.text else air.text2)
                    } else {
                        T(label, AirType.secondary, Modifier.weight(1f), color = air.text2)
                        T(value, AirType.bodyStrong, color = if (mins[k] > 0) air.text else air.text2, maxLines = 1)
                    }
                }
            }
        }
        if (single && d.hours != null) { Spacer(Modifier.height(8.dp)); Note("By hour: the zone strip under the graph (tap an hour to zoom).") }
    }
}

// ---------------------------------------------------------------------------------------------------- Distribution

private fun distInfo(): InfoText = InfoText(
    what = "How many minutes of the day sat at each heart rate, in steps of ${Dists.BIN} bpm.",
    how = "Each minute's heart rate (the average of the band's readings in it) adds one to its ${Dists.BIN} bpm step. Your usual is the median count in each step over your last 4 of the same weekday with 6 hours of readings, up to the same time of day. Lowest, median and highest are single minutes.",
    from = "Heart rate: your band. Counts worked out by Air Live.",
    good = "Your usual needs 2 of those days; with fewer the outline is left out.",
)

/** A round step for about 4 gridlines over [0, top]. */
private fun niceStep(top: Float): Int {
    val raw = top / 4f
    return listOf(1, 2, 5, 10, 20, 25, 50, 100, 200, 250, 500, 1000).firstOrNull { it >= raw } ?: (ceil(raw / 1000f) * 1000).toInt()
}

@Composable
private fun DistCard(shown: HrShown, v: HrView, d: DataExtra, e: ProEnv, day: LocalDate) {
    val wd = day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
    Section("Distribution", distInfo()) {
        val dist = d.dist
        if (dist == null) { CardNote("No heart readings ${if (day == e.today) "today" else "on this day"} yet."); return@Section }
        val tm = rememberTextMeasurer(cacheSize = 48)
        val c = air
        val still = e.still || LocalStill.current || LocalHrFx.current != null
        val topBin = dist.top
        val talk = "Most minutes between ${dist.lo + topBin * Dists.BIN} and ${dist.lo + topBin * Dists.BIN + Dists.BIN} bpm; median ${dist.median}."
        Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface).padding(16.dp)) {
            Canvas(Modifier.fillMaxWidth().height(250.dp).semantics { contentDescription = talk }) {
                val k = if (still) 1f else Motion.decelerate.transform(((shown.openT - 200f) / 600f).coerceIn(0f, 1f))
                drawDist(dist, tm, c, k, "${wd}s")
            }
            Spacer(Modifier.height(8.dp))
            FlowRow2 {
                Legend(c.series, 2, "Today, minutes per ${Dists.BIN} bpm")
                if (dist.usual != null) Legend(c.seriesPrev, 1, "Usual $wd")
            }
        }
        Spacer(Modifier.height(8.dp))
        Note(
            if (dist.usual != null) "Usual = median of your last ${dist.usualDays} ${wd}s over the same hours."
            else "Your usual needs 2 of your last 4 ${wd}s with 6 hours of readings.",
        )
    }
}

private fun DrawScope.drawDist(dist: Dist, tm: TextMeasurer, c: AirColors, k: Float, plural: String) {
    val ax: TextStyle = AirType.secondary
    val lab: TextStyle = AirType.label
    val dp = density
    val x0 = 44f * dp; val x1 = size.width - 4f * dp
    val y0 = 72f * dp; val y1 = size.height - 44f * dp
    val n = dist.bins
    val bMax = max(dist.counts.maxOrNull() ?: 0, dist.usual?.maxOrNull()?.roundToInt() ?: 0).coerceAtLeast(1)
    val step = niceStep(bMax.toFloat())
    val top = (ceil(bMax / step.toFloat()) * step).toInt().coerceAtLeast(step)
    fun y(cnt: Float) = y1 - cnt / top * (y1 - y0)
    val lo = dist.lo.toFloat(); val hi = (dist.lo + n * Dists.BIN).toFloat()
    fun x(bpm: Float) = x0 + (bpm - lo) / (hi - lo) * (x1 - x0)
    // gridlines and counts
    val unit = tm.measure("min", ax)
    drawText(unit, c.text2, Offset(x0 - 8f * dp - unit.size.width, y0 - 12f * dp - unit.size.height))
    var t = 0
    while (t <= top) {
        val yy = y(t.toFloat()).roundToInt() + 0.5f
        drawLine(c.grid, Offset(x0, yy), Offset(x1, yy), 1f * dp)
        val l = tm.measure(t.toString(), ax)
        drawText(l, c.text2, Offset(x0 - 8f * dp - l.size.width, yy - l.size.height / 2f))
        t += step
    }
    // today's bars (grow from the floor on open), the usual as an outline step
    val bw = (x1 - x0) / n
    for (i in 0 until n) {
        val cnt = dist.counts[i]
        if (cnt <= 0) continue
        val h = (y1 - y(cnt.toFloat())) * k
        if (h <= 0f) continue
        val r = min(3f * dp, h)
        val p = Path()
        val l = x0 + i * bw + 1f * dp; val rr = x0 + (i + 1) * bw - 1f * dp
        p.moveTo(l, y1); p.lineTo(l, y1 - h + r); p.quadraticTo(l, y1 - h, l + r, y1 - h); p.lineTo(rr - r, y1 - h); p.quadraticTo(rr, y1 - h, rr, y1 - h + r); p.lineTo(rr, y1); p.close()
        drawPath(p, c.series)
    }
    dist.usual?.let { u ->
        val p = Path()
        for (i in 0 until n) {
            val yy = y(u[i])
            if (i == 0) p.moveTo(x0, yy) else p.lineTo(x0 + i * bw, yy)
            p.lineTo(x0 + (i + 1) * bw, yy)
        }
        drawPath(p, c.seriesPrev.copy(alpha = k), style = Stroke(1.5f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * dp, 3f * dp)), join = StrokeJoin.Round))
    }
    // the bpm axis: a label every 20 (every 10 on a narrow day)
    val every = if (hi - lo <= 40f) 10 else 20
    var b = (ceil(lo / every) * every).toInt()
    while (b <= hi) {
        val xx = x(b.toFloat())
        val l = tm.measure(b.toString(), ax)
        val lx = (xx - l.size.width / 2f).within(x0 - 4f * dp, x1 - l.size.width)
        drawText(l, c.text2, Offset(lx, y1 + 6f * dp))
        b += every
    }
    val u2 = tm.measure("bpm", ax)
    drawText(u2, c.text2, Offset(x1 - u2.size.width, y1 + 6f * dp + u2.size.height))
    // lowest, median, highest: a dashed line each and a label above (two rows; a label moves row rather than overlap)
    val marks = listOf("Lowest ${dist.lowest}" to dist.lowest, "Median ${dist.median}" to dist.median, "Highest ${dist.highest}" to dist.highest)
    val placed = ArrayList<Triple<Float, Float, Int>>() // left, right, row
    marks.forEachIndexed { i, (s, v) ->
        val xx = x(v + 0.5f).coerceIn(x0, x1)
        val l = tm.measure(s, lab)
        val w = l.size.width.toFloat()
        val lx = (xx - w / 2f).within(0f, x1 - w)
        val pref = if (i == 1) 1 else 0
        val row = listOf(pref, 1 - pref).firstOrNull { r -> placed.none { it.third == r && lx < it.second + 6f * dp && lx + w > it.first - 6f * dp } } ?: pref
        placed += Triple(lx, lx + w, row)
        val ly = 4f * dp + row * 26f * dp
        drawLine(c.text2, Offset(xx.roundToInt() + 0.5f, ly + l.size.height + 4f * dp), Offset(xx.roundToInt() + 0.5f, y1), 1f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f * dp, 3f * dp)))
        drawRoundRect(c.surface, Offset(lx - 4f * dp, ly), Size(w + 8f * dp, l.size.height.toFloat()), CornerRadius(4f * dp))
        drawText(l, c.text, Offset(lx, ly))
    }
}

/** A legend swatch: 0 = a line, 1 = a dashed line, 2 = a band, 3 = a dot. */
@Composable
private fun Legend(col: Color, kind: Int, text: String) {
    Row(Modifier.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(16.dp, 10.dp).drawBehind {
            when (kind) {
                0 -> drawLine(col, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 2.5.dp.toPx(), cap = StrokeCap.Round)
                1 -> drawLine(col, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
                2 -> drawRoundRect(col, cornerRadius = CornerRadius(2.dp.toPx()))
                else -> drawCircle(col, 4.dp.toPx())
            }
        })
        Spacer(Modifier.width(6.dp))
        T(text, AirType.secondary, Modifier.weight(1f, fill = false), color = air.text2) // round 6 P-96: a legend wraps, never cut
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRow2(content: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) { content() }
}

// ---------------------------------------------------------------------------------------------------- Day numbers

@Composable
private fun NumbersCard(v: HrView, d: DataExtra, e: ProEnv, day: LocalDate, lastNight: NightCurve? = null) {
    val isToday = day == e.today
    Section("Day numbers", numsInfo()) {
        val n = d.nums
        if (n == null || n.cover == 0) { CardNote("No heart readings ${if (isToday) "today" else "on this day"} yet."); return@Section }
        val u = d.numsUsual
        fun st(k: NumKey, diffUnit: String = " bpm", rangeUnit: String = "", fmt: (Double) -> String = { it.roundToInt().toString() }): Pair<VsMark, String>? =
            n.value(k)?.let { x -> u[k]?.let { vsWords(x, it, diffUnit, rangeUnit, fmt) } }
        fun at(ms: Long, vs: Pair<VsMark, String>?): Pair<VsMark, String>? = vs?.let { (m, w) -> m to e.c12.hm(ms) + " · " + w.replaceFirstChar { it.lowercase() } }
        val best = v.pro?.best
        val isBest = best != null && n.low != null && best.days >= HrPro.BEST_DAYS && n.low <= best.bpm
        RowGroup {
            NumRow("Average", n.avg?.let { "$it bpm" }, null, st(NumKey.AVG))
            Divider()
            NumRow("Waking average", n.waking?.let { "$it bpm" }, if (n.waking == null) "No waking minutes yet" else null, st(NumKey.WAKING))
            Divider()
            NumRow("Sleeping average", n.sleeping?.let { "$it bpm" }, if (n.sleeping == null) "No band sleep in this day's minutes" else null, st(NumKey.SLEEPING))
            Divider()
            if (n.low != null) {
                if (isBest) NumRow("Lowest", "${n.low} bpm", e.c12.hm(n.lowAt) + " · lowest minute in 30 days", null, subAccent = true)
                else { val vs = at(n.lowAt, st(NumKey.LOW)); NumRow("Lowest", "${n.low} bpm", if (vs == null) e.c12.hm(n.lowAt) else null, vs) }
                Divider()
            }
            if (n.high != null) {
                val vs = at(n.highAt, st(NumKey.HIGH))
                NumRow("Highest", "${n.high} bpm", if (vs == null) e.c12.hm(n.highAt) else null, vs)
                Divider()
            }
            NumRow("Resting, from your band", n.rest?.let { "$it bpm" }, if (n.rest == null) "Not synced for this day yet" else null, st(NumKey.REST))
            Divider()
            // round 7 P-109: THE dip of the night that ended this day (Insights.nightDip): last night's is the insights' own,
            // the one Last night and the sleep score show; its waking average is the day before's, never this day's
            val dc = lastNight ?: d.dip
            val dip = HrDataLoad.dipPct(dc)
            NumRow(
                "Night dip", dip?.let { "$it %" },
                if (dip == null || dc == null) "Needs a band night that ended this day and the waking hours of the day before"
                else "Lowest 15 minutes asleep ${dc.low} bpm against ${dipAgainst(dc)} of ${dc.dayAvg} bpm",
                dip?.let { x -> u[NumKey.DIP]?.let { vsWords(x.toDouble(), it, " points", " %") } },
            )
            Divider()
            NumRow(if (isToday) "Total beats today" else "Total beats", "about ${Fmt.count(n.beats)} (estimate)", "In ${hmDur(n.cover)} with data", st(NumKey.BEATS, " beats") { Fmt.count(it) })
            Divider()
            NumRow("Coverage", "${n.coverPct} %", "${DayNumbers.coverWords(n)} · ${n.hours} of ${n.hoursSpan} h", st(NumKey.COVER, " points", " %"))
        }
        Spacer(Modifier.height(8.dp))
        val back = u.values.maxOfOrNull { it.days }
        val upTo = if (isToday) ", each to ${e.c12.hm(v.nowMs)}." else ", whole days."
        Note(
            when {
                back == null -> "Your usual needs ${DayNumbers.NEED} days with readings in the ${HrDataLoad.BACK} days before."
                back >= HrDataLoad.BACK -> "Usual = middle half of the ${HrDataLoad.BACK} days before$upTo"
                else -> "Usual = middle half of your $back days with readings in the ${HrDataLoad.BACK} before$upTo"
            } + " Night dip and total beats are worked out from your band's minute values (i).",
        )
    }
}

@Composable
private fun NumRow(title: String, value: String?, sub: String?, vs: Pair<VsMark, String>?, subAccent: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (sub == null && vs == null) 56.dp else 72.dp).padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        val big = bigText()
        Column(Modifier.weight(1f)) {
            T(title, AirType.body)
            if (big) T(value ?: "–", AirType.bodyStrong, color = if (value == null) air.text2 else air.text)
            if (sub != null) T(sub, AirType.secondary, color = if (subAccent) air.accent else air.text2)
            if (vs != null) { Spacer(Modifier.height(2.dp)); VsLine(vs.first, vs.second) }
        }
        if (!big) { Spacer(Modifier.width(12.dp)); T(value ?: "–", AirType.bodyStrong, color = if (value == null) air.text2 else air.text, maxLines = 1) }
    }
}

// ---------------------------------------------------------------------------------------------------- Trends

/**
 * Round 7 C-172: the usual of a trend's newest point, HEART's own (YourUsual: the middle half of the 30 days before that
 * point's day, tagged days left out, 7 values at least), so the Heart graph's trend cards and its HRV lane never show a
 * second usual beside HEART's. [skip] = the tagged days (DayTags.now).
 */
internal fun trendUsual(pts: List<Pair<LocalDate, Double>>, skip: Set<LocalDate>): Usual? {
    val day = pts.maxOfOrNull { it.first } ?: return null
    val by = pts.toMap()
    return YourUsual.of(day, skip) { by[it] }?.let { Usual(it.lo, it.hi, it.n) }
}

@Composable
private fun TrendsCards(shown: HrShown, v: HrView, d: DataExtra, e: ProEnv) {
    val end = v.win.days.lastOrNull() ?: e.today
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth()) {
        T("Trends, 30 days", AirType.titleM, Modifier.semantics { heading() })
        Spacer(Modifier.height(12.dp))
        TrendCard(
            shown, e, "Resting heart rate", "bpm", d.restTrend.map { it.first to it.second.toDouble() }, end,
            empty = "Resting heart rate shows once your band has given 2 days of it.", onOpen = { nav.open("number:rest") },
        ) { last, lastDay, avg ->
            val diff = (last - avg).roundToInt()
            val whenW = if (lastDay == e.today) "today" else "on " + Fmt.date(lastDay, e.today)
            "${last.roundToInt()} bpm $whenW, " + (if (diff == 0) "the same as" else "${abs(diff)} ${if (diff < 0) "below" else "above"}") + " your 30-day average (${avg.roundToInt()})"
        }
        Spacer(Modifier.height(12.dp))
        TrendCard(
            shown, e, "Heart rate variability", "ms", d.hrvTrend, end,
            empty = "Nightly HRV shows once your band has given 2 nights of it.", onOpen = { nav.open("number:hrv") },
        ) { last, lastDay, avg ->
            val diff = (last - avg).roundToInt()
            val whenW = if (lastDay == e.today) "last night" else "the night to " + Fmt.date(lastDay, e.today)
            "${last.roundToInt()} ms $whenW, " + (if (diff == 0) "the same as" else "${abs(diff)} ${if (diff < 0) "below" else "above"}") + " your 30-day average (${avg.roundToInt()})"
        }
        Spacer(Modifier.height(8.dp))
        Note("Tap a trend to open its history.")
    }
}

/** One trend: title + chevron, the vs-usual line, one sentence, a 30-day line with the usual band and the newest dot. */
@Composable
private fun TrendCard(
    shown: HrShown, e: ProEnv, title: String, unit: String, pts0: List<Pair<LocalDate, Double>>, end: LocalDate, empty: String,
    onOpen: () -> Unit, sentence: (Double, LocalDate, Double) -> String,
) {
    val pts = pts0.sortedBy { it.first }
    val still = e.still || LocalStill.current || LocalHrFx.current != null
    val c = air
    val tm = rememberTextMeasurer(cacheSize = 24)
    if (pts.size < 2) {
        Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface).padding(16.dp)) {
            T(title, AirType.titleS)
            Spacer(Modifier.height(4.dp))
            T(empty, AirType.secondary, color = air.text2)
        }
        return
    }
    val (lastDay, last) = pts.last()
    val before = pts.dropLast(1).map { it.second }
    val avg = before.average()
    val usual = trendUsual(pts, DayTags.now.keys) // round 7 C-172: HEART's usual, never a second one
    val status = usual?.let { vsWords(last, it, " $unit") }
    val line = sentence(last, lastDay, avg)
    Column(
        Modifier.fillMaxWidth().clip(Radius.card).background(air.surface)
            .clickable(role = Role.Button, onClickLabel = "Open its history", onClick = onOpen)
            .padding(16.dp)
            .semantics(mergeDescendants = true) { contentDescription = "$title. " + (status?.second?.let { "$it. " } ?: "") + line + "." },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(title, AirType.titleS, Modifier.weight(1f))
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
        }
        if (status != null) { Spacer(Modifier.height(4.dp)); VsLine(status.first, status.second) }
        Spacer(Modifier.height(4.dp))
        T(line, AirType.secondary, color = air.text2)
        Spacer(Modifier.height(12.dp))
        Canvas(Modifier.fillMaxWidth().height(150.dp)) {
            val k = if (still) 1f else Motion.decelerate.transform(((shown.openT - 300f) / 600f).coerceIn(0f, 1f))
            drawTrend(pts, end, usual, unit, tm, c, k, e.today)
        }
    }
}

private fun DrawScope.drawTrend(pts: List<Pair<LocalDate, Double>>, end: LocalDate, usual: Usual?, unit: String, tm: TextMeasurer, c: AirColors, k: Float, today: LocalDate) {
    val ax = AirType.secondary
    val dp = density
    // the usual's key sits top right, above the plot, so it never crosses the line
    val key = usual?.let { val a = it.lo.roundToInt(); val b = it.hi.roundToInt(); tm.measure("Your usual " + if (a == b) "$a" else "$a–$b", ax) }
    val u = tm.measure(unit, ax)
    val x0 = 40f * dp; val x1 = size.width - 8f * dp
    val y0 = max(u.size.height, key?.size?.height ?: 0) + 10f * dp; val y1 = size.height - 28f * dp
    val first = end.minusDays(29)
    val vals = pts.filter { !it.first.isBefore(first) && !it.first.isAfter(end) }
    if (vals.isEmpty()) return
    var lo = vals.minOf { it.second }; var hi = vals.maxOf { it.second }
    usual?.let { lo = min(lo, it.lo); hi = max(hi, it.hi) }
    val step = listOf(1, 2, 4, 5, 10, 20, 25, 50).firstOrNull { (hi - lo) / it <= 3.0 } ?: 100
    val t0 = floor((lo - 0.5) / step) * step
    val t1 = max(t0 + step, ceil((hi + 0.5) / step) * step)
    fun y(v: Double) = (y1 - (v - t0) / (t1 - t0) * (y1 - y0)).toFloat()
    fun x(d: LocalDate) = x0 + (d.toEpochDay() - first.toEpochDay()) / 29f * (x1 - x0)
    // the usual band, gridlines with their values, the unit above them
    usual?.let { drawRect(c.usualBand, Offset(x0, y(it.hi)), Size(x1 - x0, max(1f, y(it.lo) - y(it.hi)))) }
    drawText(u, c.text2, Offset(x0 - 8f * dp - u.size.width, 0f))
    key?.let { l ->
        val lx = x1 - l.size.width
        drawText(l, c.text2, Offset(lx, 0f))
        drawRoundRect(c.usualBand, Offset(lx - 22f * dp, l.size.height / 2f - 6f * dp), Size(16f * dp, 12f * dp), CornerRadius(2f * dp))
    }
    var t = t0
    while (t <= t1 + 1e-6) {
        val yy = y(t).roundToInt() + 0.5f
        drawLine(c.grid, Offset(x0, yy), Offset(x1, yy), 1f * dp)
        val l = tm.measure(t.roundToInt().toString(), ax)
        drawText(l, c.text2, Offset(x0 - 8f * dp - l.size.width, yy - l.size.height / 2f))
        t += step
    }
    // the line (a missing day breaks it), drawn in left to right on open
    val path = Path()
    var on = false
    var prev: LocalDate? = null
    vals.forEach { (d, v) ->
        if (on && prev != null && d.toEpochDay() - prev!!.toEpochDay() > 1) on = false
        if (on) path.lineTo(x(d), y(v)) else path.moveTo(x(d), y(v))
        on = true
        prev = d
    }
    val reveal = x0 + (x1 - x0) * k + 4f * dp
    clipRect(0f, 0f, reveal, size.height) {
        drawPath(path, c.series, style = Stroke(2.5f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    val (ld, lv) = vals.last()
    if (k >= 1f) {
        drawCircle(c.surface, 6f * dp, Offset(x(ld), y(lv)))
        drawCircle(c.series, 4f * dp, Offset(x(ld), y(lv)))
    }
    // dates: the first, the middle and the last day
    val ty = y1 + 6f * dp
    val l0 = tm.measure(Fmt.dayMonth(first), ax)
    drawText(l0, c.text2, Offset(x0, ty))
    val mid = first.plusDays(14)
    val lm = tm.measure(Fmt.dayMonth(mid), ax)
    drawText(lm, c.text2, Offset(x(mid) - lm.size.width / 2f, ty))
    val endW = if (end == today) "Today" else Fmt.dayMonth(end)
    val le = tm.measure(endW, if (end == today) AirType.label else ax)
    drawText(le, if (end == today) c.text else c.text2, Offset(x1 - le.size.width, ty))
}

// ======================================================================================================== sheets

/** The frame clock's base (Choreographer frame times are System.nanoTime based). */
private fun frameMs(): Long = System.nanoTime() / 1_000_000L

/** Layers: a switch per lane and drag to reorder (with Move up / Move down actions for TalkBack). */
@Composable
internal fun LayersSheet(h: HrDataUi, close: () -> Unit) {
    val still = LocalStill.current
    val density = LocalDensity.current
    val dragLane = remember { mutableStateOf<Lane?>(null) }
    val dragY = remember { mutableFloatStateOf(0f) }
    val rowPx = remember { mutableFloatStateOf(with(density) { 64.dp.toPx() }) }
    fun set(n: LaneSet) { h.lanes = n; h.setLanes(n) }
    fun toggle(l: Lane) {
        val on = l !in h.lanes.on
        h.laneAnim[l] = frameMs() to on
        set(h.lanes.toggle(l))
    }
    fun drag(l: Lane, dy: Float) {
        dragY.floatValue += dy
        val i = h.lanes.order.indexOf(l)
        val r = rowPx.floatValue
        if (dragY.floatValue > r / 2f && i < h.lanes.order.lastIndex) { set(h.lanes.move(l, 1)); dragY.floatValue -= r }
        else if (dragY.floatValue < -r / 2f && i > 0) { set(h.lanes.move(l, -1)); dragY.floatValue += r }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            T("Layers", AirType.titleL, Modifier.semantics { heading() })
            Spacer(Modifier.height(4.dp))
            T("Lanes under the graph share its time, scrub and zoom.", AirType.secondary, color = air.text2)
        }
        Spacer(Modifier.height(16.dp))
        val order = h.lanes.order
        order.forEachIndexed { i, l ->
            key(l) {
                val on = l in h.lanes.on
                val dragging = dragLane.value == l
                val slide = remember { Animatable(0f) }
                var lastI by remember { mutableIntStateOf(i) }
                LaunchedEffect(i) {
                    if (i != lastI) {
                        val from = (lastI - i) * rowPx.floatValue
                        lastI = i
                        if (dragLane.value != l && !still) { slide.snapTo(from); slide.animateTo(0f, tween(Motion.LONG, easing = Motion.standard)) }
                    }
                }
                val c = air
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).zIndex(if (dragging) 1f else 0f)
                        .onSizeChanged { if (i == 0) rowPx.floatValue = it.height.toFloat() }
                        .graphicsLayer { translationY = if (dragging) dragY.floatValue else slide.value }
                        .drawBehind {
                            if (dragging) {
                                val inset = 12.dp.toPx()
                                drawRoundRect(c.surface, Offset(inset, 2.dp.toPx()), Size(size.width - 2 * inset, size.height - 4.dp.toPx()), CornerRadius(12.dp.toPx()))
                                drawRoundRect(c.outline, Offset(inset, 2.dp.toPx()), Size(size.width - 2 * inset, size.height - 4.dp.toPx()), CornerRadius(12.dp.toPx()), style = Stroke(1.dp.toPx()))
                            } else if (i > 0 && dragLane.value == null) drawLine(c.divider, Offset(64.dp.toPx(), 0.5f), Offset(size.width - 24.dp.toPx(), 0.5f), 1.dp.toPx())
                        }
                        .pointerInput(l) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragLane.value = l; dragY.floatValue = 0f },
                                onDragEnd = { dragLane.value = null; dragY.floatValue = 0f },
                                onDragCancel = { dragLane.value = null; dragY.floatValue = 0f },
                            ) { ch, amt -> ch.consume(); drag(l, amt.y) }
                        }
                        .toggleable(on, role = Role.Switch) { toggle(l) }
                        .semantics {
                            contentDescription = "${l.label}. ${l.from}"
                            customActions = listOfNotNull(
                                if (i > 0) CustomAccessibilityAction("Move up") { set(h.lanes.move(l, -1)); true } else null,
                                if (i < order.lastIndex) CustomAccessibilityAction("Move down") { set(h.lanes.move(l, 1)); true } else null,
                            )
                        }
                        .padding(start = 12.dp, end = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // the handle drags at once (the row needs a long press)
                    Box(
                        Modifier.size(40.dp, 48.dp).pointerInput(l) {
                            detectDragGestures(
                                onDragStart = { dragLane.value = l; dragY.floatValue = 0f },
                                onDragEnd = { dragLane.value = null; dragY.floatValue = 0f },
                                onDragCancel = { dragLane.value = null; dragY.floatValue = 0f },
                            ) { ch, amt -> ch.consume(); drag(l, amt.y) }
                        },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.DragHandle, null, Modifier.size(24.dp), tint = air.text2) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        T(l.label, AirType.body)
                        T(l.from, AirType.secondary, color = air.text2)
                    }
                    Spacer(Modifier.width(12.dp))
                    AirSwitch(on, null)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val def = LaneSet()
        TextButton("Reset to " + def.shown.joinToString(", ") { it.label }, Modifier.padding(start = 12.dp)) {
            Lane.entries.forEach { l -> if ((l in def.on) != (l in h.lanes.on)) h.laneAnim[l] = frameMs() to (l in def.on) }
            set(def)
        }
        // 5.2 row 16a: the source key left the graph's own legend (one line now) and sits here, under the lanes
        Spacer(Modifier.height(16.dp))
        Box(Modifier.padding(horizontal = 24.dp).fillMaxWidth().height(1.dp).background(air.divider))
        Spacer(Modifier.height(16.dp))
        Column(Modifier.padding(horizontal = 24.dp)) {
            T("Where each minute comes from", AirType.bodyStrong, Modifier.semantics { heading() })
            Spacer(Modifier.height(4.dp))
            SourceKey("Band live", 3, air.series)
            SourceKey("Health Connect", 4, air.seriesPrev)
            SourceKey("No data", 5, air.outline)
        }
    }
}

/** 5.2 row 16a: one line of the source key: the mark the graph draws (3 = band live, 4 = Health Connect, 5 = no data) and its words. */
@Composable
internal fun SourceKey(word: String, kind: Int, col: Color) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp, 12.dp).drawBehind {
            val ym = size.height / 2f
            when (kind) {
                3 -> drawLine(col, Offset(0f, ym), Offset(size.width, ym), 4.dp.toPx())
                4 -> drawLine(col, Offset(0f, ym), Offset(size.width, ym), 2.dp.toPx())
                else -> drawLine(col, Offset(0f, ym), Offset(size.width, ym), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
            }
        })
        Spacer(Modifier.width(12.dp))
        T(word, AirType.body)
    }
}

/** Compare with: Nothing, Yesterday, Usual <weekday>, A day you pick (calendar), Your most active day (30 days). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompareSheet(h: HrDataUi, shown: LocalDate, today: LocalDate, first: LocalDate?, active: ActiveDay?, close: () -> Unit) {
    val wd = shown.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
    val isToday = shown == today
    var picking by remember { mutableStateOf(false) }
    val sel = h.compare
    data class Opt(val kind: CompareKind, val title: String, val sub: String)
    val prev = shown.minusDays(1)
    val opts = listOf(
        Opt(CompareKind.NONE, "Nothing", if (isToday) "Today only" else "This day only"),
        Opt(CompareKind.YESTERDAY, if (isToday) "Yesterday" else "The day before", Fmt.date(prev, today)),
        Opt(CompareKind.USUAL, "Usual $wd", "Median of your last 4 ${wd}s"),
        Opt(CompareKind.DAY, "A day you pick", if (sel.kind == CompareKind.DAY && sel.day != null) Fmt.date(sel.day, today) else "Opens the calendar"),
        Opt(
            CompareKind.ACTIVE, CompareKind.ACTIVE.label,
            when {
                active == null -> "None yet: needs zones and a day with minutes in zone 2 and up"
                active.date == shown -> "${if (isToday) "Today" else "This day"} is it: ${active.z2} min in zone 2 and up"
                else -> "${Fmt.date(active.date, today)} · ${active.z2} min in zone 2 and up"
            },
        ),
    )
    val activeOk = active != null && active.date != shown
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            T("Compare with", AirType.titleL, Modifier.semantics { heading() })
            Spacer(Modifier.height(4.dp))
            T("Draws dashed under ${if (isToday) "today" else "this day"}; the stats show the difference.", AirType.secondary, color = air.text2)
        }
        Spacer(Modifier.height(16.dp))
        opts.forEachIndexed { i, o ->
            val on = sel.kind == o.kind
            if (i > 0) Divider(64.dp)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp)
                    .clickable(role = Role.RadioButton, onClickLabel = o.title) {
                        when (o.kind) {
                            CompareKind.DAY -> picking = true
                            CompareKind.ACTIVE -> if (activeOk) { h.compare = ComparePick(o.kind); close() }
                            else -> { h.compare = ComparePick(o.kind); close() }
                        }
                    }
                    .semantics(mergeDescendants = true) {
                        contentDescription = o.title + ", " + o.sub + (if (on) ", selected" else "") + if (o.kind == CompareKind.ACTIVE && !activeOk) ", not available" else ""
                    }
                    .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (on) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null, Modifier.size(24.dp), tint = if (on) air.accent else air.outline)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    T(o.title, AirType.body, color = if (o.kind == CompareKind.ACTIVE && !activeOk) air.text2 else air.text)
                    T(o.sub, AirType.secondary, color = air.text2)
                }
                if (o.kind == CompareKind.DAY) { Spacer(Modifier.width(12.dp)); Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(24.dp), tint = air.text2) }
            }
        }
    }
    if (picking) {
        fun ms(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val lo = first ?: today.minusDays(30)
        val st = rememberDatePickerState(
            initialSelectedDateMillis = (sel.day ?: prev).takeIf { !it.isBefore(lo) }?.let(::ms),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val d = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
                    return !d.isBefore(lo) && !d.isAfter(today) && d != shown
                }
                override fun isSelectableYear(year: Int) = year in lo.year..today.year
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton("Compare") {
                    val d = st.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    picking = false
                    if (d != null) { h.compare = ComparePick(CompareKind.DAY, d); close() }
                }
            },
            dismissButton = { TextButton("Cancel") { picking = false } },
        ) { DatePicker(st, Modifier.heightIn(max = 520.dp), title = { T("A day to compare with ${if (isToday) "today" else Fmt.date(shown, today)}", AirType.titleS, Modifier.padding(start = 24.dp, top = 16.dp)) }) }
    }
}

/** A note at [atMs]: quick chips and a custom text; [existing] can be removed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoteSheet(h: HrDataUi, atMs: Long, existing: HrNote?, c12: Clock12, today: LocalDate, close: () -> Unit) {
    var kind by remember(atMs) { mutableStateOf(existing?.kind ?: NoteKind.COFFEE) }
    var text by remember(atMs) { mutableStateOf(existing?.text.orEmpty()) }
    val day = Instant.ofEpochMilli(atMs).atZone(c12.zone).toLocalDate()
    val c = air
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        T(if (existing != null) "Your note" else "Add a note", AirType.titleL, Modifier.semantics { heading() })
        Spacer(Modifier.height(4.dp))
        T("${c12.hm(atMs)} · ${Fmt.date(day, today)} · on the graph at this minute", AirType.secondary, color = air.text2)
        Spacer(Modifier.height(16.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoteKind.entries.forEach { k -> Chip(k.label, kind == k) { kind = k } }
        }
        if (kind == NoteKind.CUSTOM) {
            Spacer(Modifier.height(8.dp))
            BasicTextField(
                text, { if (it.length <= 80) text = it.replace('\n', ' ') },
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                    .padding(horizontal = 12.dp, vertical = 16.dp).semantics { contentDescription = "Your note" },
                textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), singleLine = true,
                decorationBox = { inner -> Box { if (text.isEmpty()) T("A word or two", AirType.body, color = c.text2); inner() } },
            )
        }
        Spacer(Modifier.height(16.dp))
        Note("Your note, not band data: it stays on this phone and shows on the graph and in the readout as yours.")
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (existing != null) TextButton("Remove") { h.onNote(NoteCmd.Remove(existing.atMs)); close() }
            Spacer(Modifier.weight(1f))
            TextButton("Cancel", onClick = close)
            Spacer(Modifier.width(8.dp))
            FilledButton("Save", modifier = Modifier.widthIn(min = 120.dp)) {
                h.onNote(NoteCmd.Put(HrNote(atMs, kind, if (kind == NoteKind.CUSTOM) text.trim() else "")))
                close()
            }
        }
    }
}

/** Share: a picture of this card (PNG) or the minutes as a table (CSV, [rows] rows). */
@Composable
internal fun ShareSheet(rows: Int, h: HrDataUi, close: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            T("Share this range", AirType.titleL, Modifier.semantics { heading() })
            h.rangeWords?.let { Spacer(Modifier.height(4.dp)); T(it, AirType.secondary, color = air.text2) }
        }
        Spacer(Modifier.height(16.dp))
        ShareRow(Icons.Rounded.Image, "Picture of this card (PNG)", "The graph, lanes and legend as you see them") { h.share(true); close() }
        Divider(64.dp)
        ShareRow(
            Icons.Rounded.TableChart, "Minutes as a table (CSV)",
            if (rows > 0) "${Fmt.count(rows)} row${if (rows == 1) "" else "s"}: time, bpm, zone, source" else "No minutes with a reading in this range",
            enabled = rows > 0,
        ) { h.share(false); close() }
        Spacer(Modifier.height(12.dp))
        Note("Nothing is uploaded. Android's share sheet opens next and you choose where it goes.", Modifier.padding(horizontal = 24.dp))
    }
}

@Composable
private fun ShareRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp)
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClickLabel = title, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) {}.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = air.text2)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            T(title, AirType.body, color = if (enabled) air.text else air.text2)
            T(sub, AirType.secondary, color = air.text2)
        }
        if (enabled) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
    }
}

// ======================================================================================================== the (i) texts

internal fun riseInfo(): InfoText = InfoText(
    what = "A tag at each rise of ${Rises.UP}+ bpm within ${Rises.WITHIN} min, and at each peak above zone 2.",
    how = "A rise = a minute ${Rises.UP}+ bpm above the lowest minute in the ${Rises.WITHIN} before it; its peak is the highest minute of the climb. " +
        "Peaks less than 10 minutes apart are one rise (the higher). The tag is read from the lanes, in this order: a band session or your recording, " +
        "${Rises.FLOORS}+ floors, ${Rises.STEPS}+ steps, sleep, phone motion; none of them: \"At rest\". Steps and floors count from ${Rises.LEAD} minutes " +
        "before the climb began to its peak. The usual number at rest is the median over the ${HrDataLoad.BACK} days before that have steps (${DayNumbers.NEED} needed).",
    from = "Your band (heart rate, steps, floors, sessions, sleep) · your recordings · this phone's motion.",
    good = "It never guesses a cause the data does not show. A day without lanes gets no tags.",
)

internal fun recovInfo(): InfoText = InfoText(
    what = "How far your heart rate came down 1 and 2 minutes after an effort ended.",
    how = "Every band session or recording, and every stretch of ${Recovery.EFFORT_MIN}+ minutes at zone 3 or higher outside them. " +
        "The drop is the minute holding the effort's end minus the minutes 1 and 2 later: the same rule as HEART's recovery card, the Recovery page and the Workouts page, so one run has one drop. " +
        "Your usual after a workout is HEART's: the median of your workouts' 2-minute drops in the 30 days before the newest one (3 needed), with the 1-minute median of the same workouts where this graph holds them all. " +
            "A zone 3+ effort's usual is the median of zone 3+ efforts over the ${HrDataLoad.BACK} days before this day (3 needed).",
    from = "Your band, live over Bluetooth or synced by Google Health. Worked out by Air Live.",
    good = "A recording still running shows its drops 2 minutes after you stop. On the graph, efforts of ${Recovery.TAG_MIN}+ minutes get a tag where it fits.",
)

internal fun lanesInfo(): InfoText = InfoText(
    what = "Lanes under the graph on the same time axis: activity, steps, sleep, HRV, calories, places and night values. Layers turns them on and off and sets their order.",
    how = "Activity: band sessions and your recordings filled, phone motion outlined. Steps: the band's, and today the phone's after the band's newest synced steps, marked phone. " +
        "Sleep: the band's stages. HRV: the band's nightly value; while live, worked out per 5 minutes from the band's beat intervals (intervals of 300 to 2,000 ms, a jump of more than 20 % dropped, ${LiveHrvStore.MIN_N} differences needed). " +
        "Calories: the band's total per hour. Places: your saved places from the phone's trail. Night: oxygen, breathing and skin temperature, once a night.",
    from = "Your band through Health Connect and Bluetooth · this phone (motion, steps, places).",
    good = "A lane with nothing to draw says why; nothing is filled in.",
)

internal fun numsInfo(): InfoText = InfoText(
    what = "The day's heart numbers, each against your usual.",
    how = "Averages from the band's minutes (each minute is the average of its readings); sleeping = inside a band sleep session. " +
        "Night dip = 1 − the lowest 15 minutes of the night that ended this day ÷ the waking average of the day before (08:00 to 22:00, until bedtime, that day's own sleep and naps left out), the dip Last night and the sleep score show. Total beats = an estimate: each minute's heart rate stands for its beats, gaps up to 30 minutes filled in a straight line, the way Heartbeats today counts, over the minutes this graph holds (today: the band's live and synced minutes up to now), so Heartbeats today shows the same figure. " + // round 5 C-91, round 6 P-100
        "Coverage = minutes with a reading out of the minutes from 00:00 to now (the whole day for an earlier day). " +
        "Your usual = the middle half of the ${HrDataLoad.BACK} days before (${DayNumbers.NEED} days with readings needed); today each of them counts only up to the same time of day.",
    from = "Your band; resting is the band's own value. Worked out by Air Live.",
    good = "\"Normal for you\" = inside that middle half; otherwise how far above or below its edge.",
)

internal fun gapInfo(g: HrGap, c12: Clock12): InfoText = InfoText(
    title = "No band data ${c12.hm(g.fromMs)}–${c12.hm(g.toMs)}",
    what = hmDur(((g.toMs - g.fromMs) / 60_000L).toInt()) + " with no heart readings (" + g.why.words + "). " + when (g.why) {
        GapWhy.NOT_SYNCED -> "Nothing for this time has reached Health Connect yet, and Air Live did not hold the band's link then. It fills in after the next sync."
        GapWhy.BAND_OFF -> "Your band was not connected, and nothing from it reached Health Connect for this time. The graph and lanes leave it empty instead of guessing."
    },
    how = "A stretch of ${HeartMerge.GAP_MIN} minutes or more without a heart reading is a gap: \"not synced yet\" after Health Connect's newest synced reading, \"band off\" before it.",
    from = "Your band (Bluetooth) · Health Connect.",
    good = "The lanes under the graph still show what they hold for this time.",
)
