package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.12 fork L, the screens and placements (all in ClearActivity.kt):
 * - [TrainingSections] (Workouts, after Training load): S1 easy, moderate and hard; S2 sameness of the week; S3 fitness,
 *   fatigue and form (with a row to "x412:training/fresh"); S11 the week sketch (today only).
 * - [RateSessionsSection] (Workouts, near the end) and [RateCircuitRow] (Circuit screen, after "Your last circuit"): Q4.
 * - [SweatSection] (Workouts, at the end): S9, with its screen "x412:training/sweat".
 * - [TrainingScreen]: "training/fresh" (S3 with the event date) and "training/sweat" (S9).
 */

@Composable private fun TGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable private fun TSub(text: String) = T(text, AirType.titleS, Modifier.padding(top = 16.dp, bottom = 8.dp))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TStats(items: List<Pair<String, String>>) {
    if (items.isEmpty()) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEach { (label, value) ->
            Column(Modifier.widthIn(min = 72.dp).semantics(mergeDescendants = true) {}) {
                T(label, AirType.secondary, color = air.text2)
                T(value, AirType.titleM)
            }
        }
    }
}

private fun tClock(ms: Long): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime())

private fun tDate(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

private fun trainingOut(c: TrainingCmd) = OutCmd.Training(c)

// ---------------------------------------------------------------- the (i) sheets

private fun rpeInfo(n: Int) = InfoText(
    what = "How hard each session felt to you, 1 to 10, set against your own usual rating at that load.",
    how = "After a band workout or a day of circuits, one tap from 1 (very easy) to 10 (hardest). Its load is the band's minutes counted by " +
        "zone (zone 3 for 10 minutes = 30), as Workouts works it out; a day of circuits adds up each circuit's minutes. Your usual rating at a " +
        "load is the least-squares line of rating on load over your last ${Rpe.LAST} rated sessions with a load (from ${Rpe.NEED}), read at this " +
        "session's load; with every load the same, their average. The line says \"felt like 8 for a load you usually rate 5\" when your rating " +
        "is ${Rpe.GAP} or more over that usual, rounded to a whole number; the kept number is your rating minus the usual. Rated sessions with a load so far: $n.",
    from = "Your ratings, the band's minutes and workouts, your zones. Worked out on this phone.",
    good = "Feeling harder than usual at the same load can be an early sign of fatigue: a link, not a cause. Days you tagged (sick, travel) are left out of the usual.",
)

private fun splitInfo(v: EasySplit?) = InfoText(
    what = "Your training minutes this week split into easy, moderate and hard by your heart zones.",
    how = "Training minutes: the band's minutes inside your band workouts, plus walks outside them (10 minutes or more in a row at 100 steps " +
        "a minute or more), each with a heart reading. Easy = under the start of zone 3, moderate = zone 3, hard = zone 4 and over. Weeks start " +
        "on Monday. The verdict is fixed: 75 % easy or more = mostly easy, as most endurance plans use; 60 to 75 % = more moderate than the " +
        "80/20 pattern; under 60 % = mostly moderate and hard. Under 60 minutes in a week: too few to split." +
        (v?.let { " Your edges: easy under ${it.easyBelow} bpm, hard from ${it.hardFrom} bpm." } ?: ""),
    from = "The band's minutes (heart rate and steps) and workouts, your zones. Worked out on this phone.",
    good = "About 80 % of training easy is the pattern many endurance plans use: a pattern, not a rule for you.",
)

/** C-43: S2 and S3 on today run to yesterday's end (TrainIn.done). */
private const val WHOLE_DAYS = "Whole days only: today's load counts once the day is over."

private fun sameInfo(v: Sameness?) = InfoText(
    what = "How alike your days' training loads were over the last 7 days.",
    how = "Each day's load: the band's minutes counted by zone (zone 3 for 10 minutes = 30); a day with no band minutes counts 0, as a rest " +
        "day does. Sameness = the 7 days' average load divided by their spread (the population standard deviation). Above 2 is flagged as a " +
        "flat week; a spread of 0 with load = every day the same. It shows from 4 days with band minutes. On today the 7 days end with " +
        "yesterday: a day not yet over would read as a light day." +
        (v?.takeIf { it.shown }?.let { " These 7 days: average ${Fmt.num(it.mean)}, spread ${Fmt.num(it.sd, 1)}." } ?: ""),
    from = "The band's minutes and your zones. Worked out on this phone.",
    good = "Weeks that mix hard and easy days recover better than the same load every day.",
)

private fun freshInfo(f: Fresh?) = InfoText(
    what = "Fitness, fatigue and form: two running averages of your daily load and their difference.",
    how = "The fitness-fatigue model. Each day's load is the band's minutes counted by zone. Fitness moves 1/42 of the way to each day's load " +
        "(about a 6-week average), fatigue 1/7 (about a week), and form = fitness minus fatigue. Both start at your average daily load of the " +
        "first 6 weeks read. Drawn forward 28 days: with no load (if you rested) and with your usual week (each weekday's average load of the " +
        "last 4 weeks, tagged days left out). For an event: each start day from today on is tried (your usual week until it, no load from it " +
        "to the event); the one with the highest form on the event day is the day to start easing off. Whole days only: on today the lines " +
        "end with yesterday, since the load of a day not yet over would read as a light day." +
        (f?.let { " Behind it: ${it.days} days from ${Fmt.date(it.first, it.now.date)}." } ?: ""),
    from = "The band's minutes and your zones. Worked out on this phone.",
    good = "Form under 0 usually means recent training outweighs rest; a model of averages, not a measurement.",
)

private val SKETCH_INFO = InfoText(
    what = "A sketch of your next 7 days: rest, easy, steady and hard, from fixed rules.",
    how = "Your usual training days: weekdays with a band workout or circuits in 3 or more of the last 6 weeks. 2 hard days a week, on the " +
        "usual days you usually go hardest, 2 days apart; 1 when your load is over 1.3 times your usual week. No hard day today when readiness " +
        "is under 50 (where Workout advice says Easy), and none within 48 hours of your last hard session (a workout or circuit day in the top " +
        "quarter of your loads of the last 8 weeks). A hard day that breaks a rule moves to the next usual day that does not, and says why. The " +
        "day after a hard one is easy, the other usual days steady, the rest rest. Worked out again each hour and when readiness changes.",
    from = "Your workouts, circuits, the band's minutes, readiness and your zones. Worked out on this phone.",
    good = "A sketch from fixed rules, not a coach: move it around your life.",
)

private fun sweatInfo() = InfoText(
    what = "Your sweat rate: litres lost an hour in a session, from weighing before and after.",
    how = "Litres an hour = (kg before − kg after + litres drunk) ÷ hours of the session. Weigh before (typed here, or Health Connect's newest " +
        "weigh-in in the 30 minutes before a band workout) and after (typed, or Health Connect's first in the 60 minutes after), with as little " +
        "on as you can. A change under 0.1 kg with nothing drunk is too small for a home scale. The drink plan is a fixed rule: for 2 hours, drink " +
        "about your sweat an hour minus what keeps the whole loss under 2 % of your weight (the common 2 % rule), to the nearest 50 ml. The " +
        "temperature is the hour's, from the weather Air Live already reads (WORKOUTS > Trails > Places tools) when it is on.",
    from = "Your weigh-ins (typed, or Health Connect), what you drank, the session's time. Worked out on this phone.",
    good = "Heat, humidity, pace and clothing change it: compare tests at a similar temperature.",
)

// ---------------------------------------------------------------- Workouts: S1, S2, S3, S11

/** Workouts, after Training load: S1 the 80/20 check, S2 sameness, S3 fresh for a date, S11 the week sketch (own Sections). */
@Composable
fun TrainingSections(s: UiState) {
    val t = s.out.training
    if (!t.ready) return
    val today = LocalDate.now(LocalClock.current)
    val date = s.hist.past?.date ?: today
    if (s.zones == null || t.noZones) {
        Section("Easy, moderate and hard", splitInfo(null)) {
            EmptyBlock("Add your age and resting heart rate in Settings > Your body and goals: training minutes are split and counted by your zones.")
        }
        return
    }
    if (t.at == 0L || t.anchor != date) {
        Section("Easy, moderate and hard", splitInfo(null)) { EmptyBlock("Working out your training minutes…") }
        return
    }
    SplitSection(t.split, date, today)
    SameSection(t.same, today, !s.past)
    FreshSection(s, t.fresh, today)
    if (!s.past) SketchSection(t.sketch, today)
}

// ---- S1

@Composable
internal fun SplitSection(v: EasySplit?, date: LocalDate, today: LocalDate) {
    Section("Easy, moderate and hard", splitInfo(v)) {
        if (v == null || v.weeks.all { it.days == 0 }) { EmptyBlock("No band minutes in these 4 weeks."); return@Section }
        val w = v.now
        val verdict = EasyHard.verdict(w)
        if (verdict == null) {
            ValueUnit(Fmt.dur(w.total), "of ${EasyHard.NEED_MIN} min")
            TGap(4)
            Note("Too few minutes to split this week: ${w.total} of the ${EasyHard.NEED_MIN} needed, from workouts and walks.")
        } else {
            ValueUnit(Fmt.pct(w.easyPct), "easy, ${if (date == today) "this week" else "that week"}")
            TGap(4)
            ToneLine(verdict + ".", if (w.easyPct >= EasyHard.EASY_OK) Tone.GOOD else Tone.NEUTRAL)
            TGap()
            SplitBar(w)
            TGap(8)
            Note(splitWords(w))
        }
        TGap(8)
        SplitLegend()
        TGap(8)
        Note("Easy: under ${v.easyBelow} bpm (under zone 3). Moderate: ${v.easyBelow}–${v.hardFrom - 1} bpm (zone 3). Hard: ${v.hardFrom} bpm and over (zone 4 and over).")
        TSub("The last 4 weeks")
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        v.weeks.reversed().forEachIndexed { i, wk ->
            if (i > 0) TGap(16)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                T(if (wk.from == monday) "This week" else "Week of ${Fmt.dayMonth(wk.from)}", AirType.bodyStrong, Modifier.weight(1f))
                T(Fmt.dur(wk.total), AirType.secondary, color = air.text2)
            }
            TGap(4)
            if (wk.enough) {
                SplitBar(wk)
                TGap(4)
                Note(splitWords(wk) + " · ${Fmt.dur(wk.workoutMin)} in workouts, ${Fmt.dur(wk.walkMin)} walking")
            } else Note("Too few minutes to split: ${wk.total} of ${EasyHard.NEED_MIN}.")
        }
        WorkedOut(splitInfo(v))
    }
}

private fun splitWords(w: EasyWeek): String = "Easy ${Fmt.share(w.pct(w.easy))} · moderate ${Fmt.share(w.pct(w.moderate))} · hard ${Fmt.share(w.pct(w.hard))}"

/** A segment's look: easy solid, moderate with stripes, hard with a grid (never colour alone). */
private fun DrawScope.splitSeg(x: Float, w: Float, k: Int, c: AirColors) {
    val h = size.height
    val fill = when (k) { 0 -> c.series; 1 -> c.watch; else -> c.low }
    drawRect(fill, Offset(x, 0f), Size(w, h))
    if (k == 0) return
    val step = 7.dp.toPx()
    val ink = c.surface.copy(alpha = 0.75f)
    clipRect(x, 0f, x + w, h) {
        var o = x - h
        while (o < x + w) {
            drawLine(ink, Offset(o, h), Offset(o + h, 0f), 1.5.dp.toPx())
            if (k == 2) drawLine(ink, Offset(o, 0f), Offset(o + h, h), 1.5.dp.toPx())
            o += step
        }
    }
}

@Composable
private fun SplitBar(w: EasyWeek) {
    val c = air
    Canvas(Modifier.fillMaxWidth().height(24.dp).clip(Radius.sm).semantics { contentDescription = splitWords(w) + ". The mark: 80 % easy." }) {
        val total = w.total.coerceAtLeast(1).toFloat()
        var x = 0f
        listOf(w.easy, w.moderate, w.hard).forEachIndexed { k, v ->
            val ww = size.width * v / total
            if (ww > 0f) { splitSeg(x, ww, k, c); x += ww }
        }
        val mx = size.width * EasyHard.PATTERN / 100f
        drawLine(c.surface, Offset(mx, 0f), Offset(mx, size.height), 5.dp.toPx())
        drawLine(c.text, Offset(mx, 0f), Offset(mx, size.height), 2.dp.toPx())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SplitLegend() {
    val c = air
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Easy", "Moderate", "Hard").forEachIndexed { k, word ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(20.dp, 14.dp).clip(Radius.sm)) { splitSeg(0f, size.width, k, c) }
                Spacer(Modifier.width(6.dp))
                T(word, AirType.secondary, color = air.text2)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(6.dp, 14.dp)) { drawLine(c.text, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 2.dp.toPx()) }
            Spacer(Modifier.width(6.dp))
            T("The 80 % easy mark", AirType.secondary, color = air.text2)
        }
    }
}

// ---- S2

@Composable
internal fun SameSection(v: Sameness?, today: LocalDate, live: Boolean = false) {
    Section("Sameness of the week", sameInfo(v)) {
        if (v == null || !v.shown) {
            EmptyBlock("Shows from ${Monotony.NEED_DAYS} days with band minutes in the last 7: ${v?.have ?: 0} so far.")
            return@Section
        }
        // C-43: on today the 7 days end yesterday (TrainIn.done); say so, so a missing today reads as meant
        if (live && v.days.last().first.isBefore(today)) { Note(WHOLE_DAYS); TGap(8) }
        val mono = v.monotony
        when {
            v.mean <= 0.0 -> { T("No training load in these 7 days", AirType.bodyStrong); TGap(4); Note("Every day's band minutes stayed under zone 1.") }
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ValueUnit(if (v.same) "–" else Fmt.num(mono ?: 0.0, 1), "average ÷ spread", modifier = Modifier.weight(1f))
                    StatusPill(if (v.flat) Tone.WATCH else Tone.GOOD, if (v.flat) "Flat" else "Varied")
                }
                TGap(4)
                ToneLine(
                    when {
                        v.same -> "Every day the same load: a flat week. Hard and easy days recover better."
                        v.flat -> "A flat week: hard and easy days recover better."
                        else -> "Hard and easy days mixed: under ${Fmt.num(Monotony.FLAT)}, not flagged."
                    },
                    if (v.flat) Tone.WATCH else Tone.NEUTRAL,
                )
            }
        }
        TGap()
        var sel by remember { mutableStateOf<Int?>(null) }
        AirChart(
            ChartData(
                ChartKind.BARS, v.days.map { it.second.toDouble() }, v.days.map { Fmt.date(it.first, today) }, v.days.indices.map { it to Fmt.weekday(v.days[it].first) },
                "load a day (zone minutes × zone)", { Fmt.count(it) },
                "Load each of the last 7 days: " + v.days.joinToString(", ") { "${Fmt.weekday(it.first)} ${it.second}" } + ".",
            ),
            sel, { sel = it }, plot = 140.dp,
        )
        TGap(8)
        Note("${v.have} of the 7 days have band minutes; a day without counts 0.")
        if (v.weeks.count { it.second != null } >= 2) {
            TSub("The last 8 weeks")
            var sel2 by remember { mutableStateOf<Int?>(null) }
            val n = v.weeks.size
            AirChart(
                ChartData(
                    ChartKind.LINE, v.weeks.map { it.second }, v.weeks.map { "7 days to ${Fmt.dayMonth(it.first)}" },
                    listOf(0 to Fmt.dayMonth(v.weeks.first().first), n - 1 to Fmt.dayMonth(v.weeks.last().first)),
                    "sameness (average ÷ spread)", { Fmt.num(it, 1) },
                    "Sameness of each 7 days, the last 8 weeks, oldest first: " + v.weeks.joinToString(", ") { it.second?.let { m -> Fmt.num(m, 1) } ?: "none" } + ".",
                    goal = Monotony.FLAT, goalLabel = "Flat above 2",
                ),
                sel2, { sel2 = it }, plot = 140.dp,
            )
            TGap(8)
            Note("Each point: the 7 days up to that date. A gap: fewer than ${Monotony.NEED_DAYS} days with band minutes, or every day the same.")
        }
        WorkedOut(sameInfo(v))
    }
}

// ---- S3

@Composable
internal fun FreshSection(s: UiState, f: Fresh?, today: LocalDate) {
    val nav = LocalNav.current
    val t = s.out.training
    Section("Fitness, fatigue and form", freshInfo(f)) {
        FreshBody(f, null, if (s.past) null else today)
        if (!s.past && f != null && f.enough) {
            TGap()
            val ev = t.event?.takeIf { it.isAfter(today) && !it.isAfter(today.plusDays(FreshMath.EVENT_MAX.toLong())) }
            val e = remember(f, ev) { ev?.let { FreshMath.ease(f.now, it, f.week) } }
            RowGroup {
                ListRow(
                    "Fresh for a date",
                    if (ev == null || e == null) "Pick an event: when to start easing off" else "${Fmt.date(ev, today)}: " + easeShort(e, today),
                    Icons.Rounded.EventAvailable, chevron = true,
                ) { nav.open(X412.ROUTE + "training/fresh") }
            }
        }
        WorkedOut(freshInfo(f))
    }
}

private fun easeShort(e: FreshEase, today: LocalDate): String =
    if (e.restDays == 0) "keep your usual week up to it" else "start easing off on ${Fmt.date(e.start, today)}"

@Composable
private fun ColumnScope.FreshBody(f: Fresh?, event: LocalDate?, today: LocalDate? = null) {
    if (f == null) { EmptyBlock("Fills in with your band's minutes."); return }
    if (!f.enough) { EmptyBlock("Shows from ${FreshMath.HISTORY} days of band minutes: ${f.days} so far."); return }
    val n = f.now
    TStats(listOf("Fitness" to Fmt.num(n.fit), "Fatigue" to Fmt.num(n.fat), "Form" to Fmt.change(n.form)))
    TGap(4)
    Note("Worked out: two running averages of your daily load (zone minutes × zone) and their difference.")
    // C-43: on today the lines end yesterday (TrainIn.done): today's unfinished load would read as a light day
    if (today != null && n.date.isBefore(today)) { TGap(4); Note(WHOLE_DAYS) }
    TGap()
    var mode by remember { mutableIntStateOf(0) }
    Segmented(listOf("If you rested", "Your usual week"), mode) { mode = it }
    TGap(8)
    val ahead = if (mode == 0) f.rest else f.usual
    FreshChart(f, ahead, event)
    TGap(8)
    FreshLegend(n)
    TGap(8)
    Note(if (mode == 0) "Dashed: the next 28 days with no load (if you rested)." else "Dashed: the next 28 days with your usual week (if you keep your usual week).")
    if (n.form < 0) {
        val back = f.rest.firstOrNull { it.form >= 0 }
        TGap(4)
        ToneLine(
            back?.let { "If you rested, form would be back above 0 on ${Fmt.date(it.date, n.date)}." } ?: "Form stays under 0 for the next 28 days even with rest.",
            Tone.NEUTRAL,
        )
    }
}

/** The three lines over 90 days, then 28 days ahead dashed (shaded); markers at today: circle, square, triangle. */
@Composable
private fun FreshChart(f: Fresh, ahead: List<FreshPt>, event: LocalDate?) {
    val c = air
    val past = f.past
    val all = past + ahead
    val vals = all.flatMap { listOf(it.fit, it.fat, it.form) }
    val lo = min(0.0, vals.min())
    val hi = max(vals.max(), lo + 1.0)
    val pad = (hi - lo) * 0.08
    val yLo = lo - pad
    val yHi = hi + pad
    val n = all.size
    val nowI = past.size - 1
    val evI = event?.let { e -> all.indexOfFirst { it.date == e } }?.takeIf { it >= 0 }
    val now = past.last()
    Column(Modifier.fillMaxWidth()) {
        T("Load a day: ${Fmt.num(lo)} to ${Fmt.num(hi)}, bottom to top; the line across is 0", AirType.secondary, color = air.text2)
        TGap(4)
        Canvas(
            Modifier.fillMaxWidth().height(180.dp).semantics {
                contentDescription = "Fitness, fatigue and form over the last ${past.size} days and 28 days ahead. Up to ${Fmt.dayMonth(now.date)}: fitness ${Fmt.num(now.fit)}, fatigue ${Fmt.num(now.fat)}, form ${Fmt.change(now.form)}."
            },
        ) {
            val w = size.width
            val h = size.height
            fun x(i: Int) = if (n <= 1) 0f else w * i / (n - 1).toFloat()
            fun y(v: Double) = (h - (v - yLo) / (yHi - yLo) * h).toFloat()
            drawRect(c.surface2, Offset(x(nowI), 0f), Size(w - x(nowI), h))
            drawLine(c.grid, Offset(0f, y(0.0)), Offset(w, y(0.0)), 1.dp.toPx())
            drawLine(c.outline, Offset(x(nowI), 0f), Offset(x(nowI), h), 1.dp.toPx())
            evI?.let { drawLine(c.text, Offset(x(it), 0f), Offset(x(it), h), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))) }
            fun line(sel: (FreshPt) -> Double, col: Color, wpx: Float) {
                val p = Path()
                past.forEachIndexed { i, pt -> if (i == 0) p.moveTo(x(i), y(sel(pt))) else p.lineTo(x(i), y(sel(pt))) }
                drawPath(p, col, style = Stroke(width = wpx))
                if (ahead.isNotEmpty()) {
                    val q = Path()
                    q.moveTo(x(nowI), y(sel(now)))
                    ahead.forEachIndexed { k, pt -> q.lineTo(x(nowI + 1 + k), y(sel(pt))) }
                    drawPath(q, col, style = Stroke(width = wpx, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx()))))
                }
            }
            line({ it.fat }, c.seriesPrev, 2.dp.toPx())
            line({ it.form }, c.watch, 2.dp.toPx())
            line({ it.fit }, c.series, 3.dp.toPx())
            val r = 5.dp.toPx()
            freshMark(0, Offset(x(nowI), y(now.fit)), r, c.series, c.surface)
            freshMark(1, Offset(x(nowI), y(now.fat)), r, c.seriesPrev, c.surface)
            freshMark(2, Offset(x(nowI), y(now.form)), r, c.watch, c.surface)
        }
        Row(Modifier.fillMaxWidth()) {
            T(Fmt.dayMonth(past.first().date), AirType.secondary, Modifier.weight(past.size.toFloat()), air.text2)
            T("Today", AirType.secondary, Modifier.weight(max(1, ahead.size).toFloat()), air.text2)
        }
        if (evI != null) { TGap(4); Note("The dotted upright line in the days ahead: your event, ${Fmt.date(all[evI].date, now.date)}.") }
    }
}

/** A marker: 0 circle (fitness), 1 square (fatigue), 2 triangle (form), ringed so it shows on any line. */
private fun DrawScope.freshMark(k: Int, at: Offset, r: Float, col: Color, ring: Color) {
    when (k) {
        0 -> { drawCircle(ring, r + 2f, at); drawCircle(col, r, at) }
        1 -> { drawRect(ring, Offset(at.x - r - 2f, at.y - r - 2f), Size(2 * r + 4f, 2 * r + 4f)); drawRect(col, Offset(at.x - r, at.y - r), Size(2 * r, 2 * r)) }
        else -> {
            fun tri(s: Float) = Path().apply { moveTo(at.x, at.y - s); lineTo(at.x + s, at.y + s * 0.8f); lineTo(at.x - s, at.y + s * 0.8f); close() }
            drawPath(tri(r + 3f), ring)
            drawPath(tri(r + 1f), col)
        }
    }
}

@Composable
private fun FreshLegend(n: FreshPt) {
    val c = air
    val rows = listOf(
        Triple("Fitness: about 6 weeks of load", Fmt.num(n.fit), c.series),
        Triple("Fatigue: about 1 week of load", Fmt.num(n.fat), c.seriesPrev),
        Triple("Form: fitness minus fatigue", Fmt.change(n.form), c.watch),
    )
    Column {
        rows.forEachIndexed { k, (word, value, col) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(28.dp, 20.dp)) {
                    drawLine(col, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), (if (k == 0) 3 else 2).dp.toPx())
                    freshMark(k, Offset(size.width / 2, size.height / 2), 5.dp.toPx(), col, c.bg)
                }
                Spacer(Modifier.width(8.dp))
                T(word, AirType.secondary, Modifier.weight(1f), air.text2)
                T(value, AirType.bodyStrong)
            }
        }
    }
}

// ---- S11

private fun sketchTitle(d: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, d)) {
    0L -> "Today"
    1L -> "Tomorrow"
    else -> Fmt.date(d, today)
}

@Composable
internal fun SketchSection(k: WeekSketch?, today: LocalDate) {
    Section("Week sketch", SKETCH_INFO) {
        if (k == null) { EmptyBlock("Sketching your week…"); return@Section }
        if (k.days.isEmpty()) {
            EmptyBlock("Needs a weekday with a workout or circuits in ${Sketcher.NEED_WEEKS} of the last ${Sketcher.WEEKS} weeks: none yet (${k.sessions6} sessions in those weeks).")
            return@Section
        }
        RowGroup {
            k.days.forEachIndexed { i, d ->
                if (i > 0) Divider()
                ListRow(
                    sketchTitle(d.date, today),
                    d.why + (d.was?.let { " · first sketched as ${it.word.lowercase()}" } ?: ""),
                    value = d.kind.word,
                )
            }
        }
        TGap(8)
        Note("Usual training days: " + k.usual.joinToString(", ") { Fmt.weekday(today.with(TemporalAdjusters.nextOrSame(it))) } + ".")
        TGap(4)
        Note(
            if (k.hard == 1) "1 hard day this week: your load is ${Fmt.num(k.ratio ?: 0.0, 2)} times your usual week (over ${Fmt.num(Sketcher.RATIO, 1)})."
            else "${Sketcher.HARD} hard days a week" + (k.ratio?.let { ": your load is ${Fmt.num(it, 2)} times your usual week." } ?: "."),
        )
        TGap(4)
        Note(k.readiness?.let { "Readiness today: $it (no hard day under ${Sketcher.READY_LINE})." } ?: "Readiness today: not known yet, so it moves nothing.")
        TGap(4)
        Note(
            k.lastHard?.let { "Last hard session: ${Fmt.date(it, today)} (load ${k.hardEdge} or more: the top quarter of the last 8 weeks)." }
                ?: "No hard session to count from: needs ${Sketcher.MIN_TOP} sessions with a load in 8 weeks (${k.sessions8} so far).",
        )
        if (k.tagged > 0) { TGap(4); Note("${k.tagged} sessions on tagged days left out of the usual days.") }
        WorkedOut(SKETCH_INFO)
    }
}

// ---------------------------------------------------------------- Q4 effort ratings

/** One tap, 1 to 10: two rows of five, 48 dp or more each, "1 very easy" and "10 hardest" at the ends. */
@Composable
private fun RateChips(selected: Int?, onPick: (Int) -> Unit) {
    val c = air
    Column(Modifier.fillMaxWidth()) {
        for (row in listOf(1..5, 6..10)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in row) {
                    val on = k == selected
                    Box(
                        Modifier.weight(1f).heightIn(min = 48.dp).clip(Radius.md)
                            .background(if (on) c.accentC else Color.Transparent)
                            .border(1.dp, if (on) c.accent else c.outline, Radius.md)
                            .clickable(role = Role.Button, onClickLabel = "Rate $k of 10") { onPick(k) }
                            .semantics { contentDescription = "$k of 10" + (when (k) { 1 -> ", very easy"; 10 -> ", hardest"; else -> "" }) + (if (on) ", selected" else "") },
                        contentAlignment = Alignment.Center,
                    ) { T("$k", AirType.bodyStrong, color = if (on) c.onAccentC else c.text) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(Modifier.fillMaxWidth()) {
            T("1 very easy", AirType.secondary, Modifier.weight(1f), air.text2)
            T("10 hardest", AirType.secondary, Modifier.weight(1f), air.text2, align = TextAlign.End)
        }
    }
}

@Composable
private fun RateBlock(x: RpeSession, today: LocalDate, onPick: (Int) -> Unit) {
    Panel {
        T(x.name, AirType.bodyStrong)
        Note(listOf("${Fmt.date(x.date, today)} ${tClock(x.at)}", Fmt.dur(x.minutes), x.load?.let { "load $it" } ?: "load when the band's minutes are read").joinToString(" · "))
        TGap(12)
        RateChips(null, onPick)
    }
}

/** Workouts, near the end: Q4 rate the recent sessions not rated yet (draws its own Section). */
@Composable
fun RateSessionsSection(s: UiState) {
    val t = s.out.training
    if (s.past || !t.ready) return
    val a = LocalActs.current
    val zone = ZoneId.systemDefault()
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val items = s.ins?.workouts?.items.orEmpty()
    val sessions = remember(items, s.burn.runs, t.circuitLoads) { Rpe.workouts(items, zone) + Rpe.circuitDays(s.burn.runs, t.circuitLoads, zone) }
    val open = Rpe.open(sessions, t.ratings, today)
    val tags = s.out.tags.tags.keys
    val gaps = remember(t.ratings, tags) { Rpe.gaps(t.ratings, Training.tagged(tags, zone)) }
    val withLoad = t.ratings.count { it.load != null }
    Section("How hard it felt", rpeInfo(withLoad)) {
        if (open.isEmpty() && gaps.isEmpty()) {
            EmptyBlock("After a workout or a day of circuits, rate here how hard it felt: one tap, 1 to 10.")
            return@Section
        }
        open.take(3).forEachIndexed { i, x ->
            if (i > 0) TGap(12)
            RateBlock(x, today) { a.out(trainingOut(TrainingCmd.Rate(x, it))) }
        }
        if (open.size > 3) { TGap(8); Note("${open.size - 3} more sessions of the last ${Rpe.OPEN_DAYS} days follow once these are rated.") }
        val recent = gaps.takeLast(3).reversed()
        if (recent.isNotEmpty()) {
            TSub("Rated lately")
            val names = sessions.associate { it.id to it.name }
            RowGroup {
                recent.forEachIndexed { i, g ->
                    if (i > 0) Divider()
                    ListRow(
                        names[g.r.id] ?: if (Rpe.circuitDate(g.r.id) != null) "Circuits" else "Workout",
                        listOfNotNull(
                            if (g.harder) "Harder than usual" else null,
                            Fmt.date(tDate(g.r.at), today), g.r.load?.let { "load $it" } ?: "load not read yet", Rpe.words(g),
                        ).joinToString(" · "),
                        value = "${g.r.rating} of 10",
                    )
                }
            }
            if (recent.any { it.harder }) { TGap(8); ToneLine("Harder than usual at the same load: an early sign of fatigue, a link, not a cause.", Tone.WATCH) }
            val newest = gaps.maxByOrNull { it.r.t }?.r
            if (newest != null && clock.millis() - newest.t in 0L..10 * 60_000L) {
                TGap(4)
                TextButton("Undo the last rating") { a.out(trainingOut(TrainingCmd.Unrate(newest.id))) }
            }
        }
        val tr = Rpe.trend(gaps)
        if (tr.size >= 2) {
            TSub("Felt against usual")
            var sel by remember { mutableStateOf<Int?>(null) }
            AirChart(
                ChartData(
                    ChartKind.LINE, tr.map { it.gap }, tr.map { Fmt.date(tDate(it.r.at), today) },
                    listOf(0 to Fmt.dayMonth(tDate(tr.first().r.at)), tr.lastIndex to Fmt.dayMonth(tDate(tr.last().r.at))),
                    "your rating − your usual", { Fmt.change(it, 1) },
                    "Your rating minus your usual rating at that load, the last ${tr.size} rated sessions, oldest first; the newest ${Fmt.change(tr.last().gap ?: 0.0, 1)}.",
                    goal = 0.0, goalLabel = "Your usual",
                ),
                sel, { sel = it }, plot = 140.dp,
            )
            TGap(8)
            Note("Above 0: harder than your usual at that load; under 0: easier. Each session against the ${Rpe.LAST} or fewer rated before it.")
        } else {
            TGap(8)
            Note("Your usual rating at a load shows after ${Rpe.NEED} rated sessions with a load: $withLoad so far.")
        }
        WorkedOut(rpeInfo(withLoad))
    }
}

/** Circuit screen with no circuit running, after "Your last circuit": Q4 how hard the last circuit felt (rows, no Section). */
@Composable
fun RateCircuitRow(s: UiState) {
    val t = s.out.training
    if (s.past || !t.ready || s.burn.live != null) return
    val a = LocalActs.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(LocalClock.current)
    val last = s.burn.runs.maxByOrNull { it.start } ?: return
    val day = tDate(last.start)
    if (day.isBefore(today.minusDays(Rpe.OPEN_DAYS - 1L)) || day.isAfter(today)) return
    val sess = Rpe.circuitDays(s.burn.runs.filter { tDate(it.start) == day }, t.circuitLoads, zone).firstOrNull() ?: return
    val rated = t.ratings.firstOrNull { it.id == sess.id }
    val g = rated?.let { r -> Rpe.gaps(t.ratings, Training.tagged(s.out.tags.tags.keys, zone)).firstOrNull { it.r.id == r.id } }
    Column(Modifier.fillMaxWidth()) {
        RowGroup {
            ListRow(
                if (day == today) "How hard today's circuits felt" else "How hard the circuits on ${Fmt.date(day, today)} felt",
                listOf(sess.name, Fmt.dur(sess.minutes), sess.load?.let { "load $it" } ?: "load when the band's minutes are read").joinToString(" · "),
                value = rated?.let { "${it.rating} of 10" },
            )
        }
        if (rated == null) {
            TGap(12)
            RateChips(null) { a.out(trainingOut(TrainingCmd.Rate(sess, it))) }
        } else if (g != null) {
            TGap(8)
            if (g.harder) ToneLine(Rpe.words(g) + ": an early sign of fatigue, a link, not a cause.", Tone.WATCH)
            else Note(Rpe.words(g) + (if (g.usual == null) ". Your usual at a load shows after ${Rpe.NEED} rated sessions with a load." else "."))
        }
    }
}

// ---------------------------------------------------------------- S9 sweat rate

/** Workouts, at the end: S9 the sweat rate test (draws its own Section). */
@Composable
fun SweatSection(s: UiState) {
    val t = s.out.training
    if (s.past || !t.ready) return
    val nav = LocalNav.current
    val last = s.lab.last(Sweat.KEY)
    val d = t.draft
    Section("Sweat rate", sweatInfo()) {
        RowGroup {
            ListRow(
                if (d != null) "Finish your sweat rate test" else "Sweat rate test",
                if (d != null) draftWords(d) else "Weigh before and after a session and type what you drank",
                Icons.Rounded.WaterDrop, chevron = true,
            ) { nav.open(X412.ROUTE + "training/sweat") }
            if (last != null) {
                Divider()
                ListRow("Last result", labWhen(last.t) + " · " + sweatExtraWords(last.extra), value = "${Fmt.num(last.value, 2)} l/h")
            }
        }
    }
}

private fun draftWords(d: SweatDraft): String {
    val session = d.workout != null || d.typedMin != null
    return listOfNotNull(
        d.beforeKg?.let { "Weighed before: ${Fmt.kg(it)}" } ?: if (d.workout != null) "Band workout picked" else "Started",
        when {
            d.afterKg != null -> "weighed after: ${Fmt.kg(d.afterKg)}"
            session -> "add the weight after"
            else -> "add the session and the weight after"
        },
    ).joinToString(" · ")
}

private fun sweatExtraWords(e: String): String {
    val (tc, m, ml) = Sweat.parseExtra(e)
    return listOfNotNull(tc?.let { "${Fmt.num(it)} °C" } ?: "temperature not known", m?.let { Fmt.dur(it) }, ml?.let { "drank $it ml" }).joinToString(" · ")
}

/** A weight field: digits and one dot, up to 5 characters. */
@Composable
private fun KgField(value: String, onChange: (String) -> Unit, label: String) {
    val c = air
    Column(Modifier.fillMaxWidth()) {
        T(label, AirType.secondary, color = c.text2)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value, { v -> onChange(v.filter { it.isDigit() || it == '.' }.take(5)) },
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = label },
            textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            decorationBox = { inner -> if (value.isEmpty()) T("kg, for example 70.5", AirType.body, color = c.text2); inner() },
        )
    }
}

/** A label and value with step buttons beside it; the buttons go under it when they do not fit (large text). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TStepper(label: String, value: String, steps: List<Int>, move: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.padding(top = 8.dp, end = 12.dp)) {
            T(label, AirType.secondary, color = air.text2)
            T(value, AirType.titleM)
        }
        Row { steps.forEach { k -> TextButton(if (k < 0) "−${-k}" else "+$k") { move(k) } } }
    }
}

@Composable
private fun ColumnScope.WeighBlock(typed: Double?, hc: ScaleWeighIn?, gen: Int, none: String, onTyped: (Double?) -> Unit) {
    var text by remember(gen) { mutableStateOf(typed?.let { Fmt.num(it, 1) } ?: "") }
    KgField(text, { v -> text = v; onTyped(Sweat.kg(v)) }, "Weight in kg")
    TGap(8)
    when {
        typed != null -> Note("Typed here: ${Fmt.kg(typed)}.")
        hc != null -> Note("From Health Connect: ${Fmt.kg(hc.kg)} at ${tClock(hc.t)}. Type a weight to use yours instead.")
        else -> Note(none)
    }
}

@Composable
private fun SweatScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val t = s.out.training
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val all = s.history?.workouts.orEmpty()
    val works = all.filter { tDate(it.start.toEpochMilli()) == today }.sortedBy { it.start }
    // with no band workout today the minutes stepper is the session: the 60 it shows counts until changed
    val d = (t.draft ?: SweatDraft()).let { if (it.workout == null && it.typedMin == null && works.isEmpty()) it.copy(typedMin = 60) else it }
    val weighs = s.out.scale.weighIns
    val inp = Sweat.inputs(d, all, weighs)
    var gen by remember { mutableIntStateOf(0) }
    fun put(x: SweatDraft?) = a.out(trainingOut(TrainingCmd.Draft(x)))
    val w = d.workout?.let { id -> all.firstOrNull { it.start.toEpochMilli() == id } }
    val mid = Sweat.mid(inp)
    LaunchedEffect(mid, s.trail.wxOn) { if (mid != null && s.trail.wxOn && t.temp?.mid != mid) a.out(trainingOut(TrainingCmd.ReadTemp(mid))) }
    DetailScreen("Sweat rate test", sweatInfo()) {
        if (!s.past) {
            Section("1. Before the session") {
                val hc = if (d.beforeKg == null) w?.let { Sweat.hcBefore(weighs, it.start.toEpochMilli()) } else null
                WeighBlock(d.beforeKg, hc, gen, "Weigh with as little on as you can, then type it here (or pick a band workout: a Health Connect weigh-in in the 30 minutes before it fills this in).") { kg ->
                    put(d.copy(beforeKg = kg, beforeT = kg?.let { clock.millis() }))
                }
            }
            Section("2. The session") {
                val typed = d.workout == null && d.typedMin != null
                val sel = if (w != null) works.indexOfFirst { it.start.toEpochMilli() == d.workout } else if (typed) works.size else -1
                if (works.isNotEmpty()) {
                    Note("Your band's workouts today, or type the minutes:")
                    TGap(8)
                    ChoiceChips(works.map { "${Lanes.workoutName(it.type, it.title)} ${tClock(it.start.toEpochMilli())}" } + "Type the minutes", sel) { i ->
                        if (i < works.size) put(d.copy(workout = works[i].start.toEpochMilli())) else put(d.copy(workout = null, typedMin = d.typedMin ?: 60))
                    }
                    TGap(8)
                } else Note("No band workout today yet: type the session's minutes.")
                if (w != null) Note("${Fmt.dur(inp.minutes ?: 0)}, ${tClock(w.start.toEpochMilli())} to ${tClock(w.end.toEpochMilli())}, from the band's workout.")
                else if (typed) {
                    val m = d.typedMin ?: 60
                    TStepper("Minutes", Fmt.dur(m), listOf(-10, -1, 1, 10)) { k -> put(d.copy(typedMin = (m + k).coerceIn(Sweat.MIN_MIN, Sweat.MAX_MIN))) }
                }
            }
            Section("3. What you drank") {
                TStepper("Drank during the session", "${d.drunkMl} ml", listOf(-250, -50, 50, 250)) { k -> put(d.copy(drunkMl = (d.drunkMl + k).coerceIn(0, 5000))) }
                Note("Everything you drank between the two weigh-ins.")
            }
            Section("4. After the session") {
                val hc = if (d.afterKg == null) w?.let { Sweat.hcAfter(weighs, it.end.toEpochMilli()) } else null
                WeighBlock(d.afterKg, hc, gen, "Towel off, then weigh with the same as before on (or a Health Connect weigh-in in the 60 minutes after a band workout fills this in).") { kg ->
                    put(d.copy(afterKg = kg, afterT = kg?.let { clock.millis() }))
                }
            }
            Section("Your sweat rate") {
                val c = Sweat.calc(inp)
                val temp = t.temp?.takeIf { it.mid == mid }
                when {
                    c == null -> EmptyBlock("Needs " + listOfNotNull(
                        if (inp.before == null) "the weight before" else null, if (inp.minutes == null) "the session" else null,
                        if (inp.after == null) "the weight after" else null,
                    ).joinToString(", ") + ".")
                    c.problem != null -> ToneLine(c.problem, Tone.WATCH)
                    else -> {
                        val lph = c.lph ?: 0.0
                        ValueUnit(Fmt.num(lph, 2), "litres an hour")
                        TGap(4)
                        Note("(${Fmt.num(inp.before!!.kg, 1)} − ${Fmt.num(inp.after!!.kg, 1)} kg + ${Fmt.num(inp.drunkMl / 1000.0, 2)} l) ÷ ${Fmt.num(c.hours, 2)} h = ${Fmt.num(lph, 2)} l an hour.")
                        TGap(8)
                        Note(
                            when {
                                !s.trail.wxOn -> "Temperature: not known (the weather in WORKOUTS > Trails > Places tools is off)."
                                temp == null -> "Temperature: reading…"
                                temp.tempC == null -> "Temperature: not known (no weather reading within an hour of the session)."
                                else -> "Temperature: about ${Fmt.num(temp.tempC)} °C that hour, from the weather Air Live read."
                            },
                        )
                        TGap()
                        val plan = Sweat.plan(lph, inp.before.kg)
                        ToneLine(
                            "For ${Sweat.PLAN_H} hours at " + (temp?.tempC?.let { "about ${Fmt.num(it)} °C" } ?: "a similar temperature") +
                                ": about $plan ml an hour to lose under ${Fmt.num(Sweat.LOSS_PCT)} % of your weight (the common 2 % rule).",
                            Tone.NEUTRAL,
                        )
                        TGap()
                        FilledButton("Keep the result") { Sweat.result(inp, c, temp?.tempC, clock.millis())?.let { r -> a.out(trainingOut(TrainingCmd.KeepSweat(r))) } }
                    }
                }
                if (t.draft != null) { TGap(8); TextButton("Start over") { gen++; put(null) } }
            }
        }
        val hist = s.lab.of(Sweat.KEY).takeLast(10).reversed()
        Section("History") {
            if (hist.isEmpty()) EmptyBlock("Each result you keep shows here, with the hour's temperature.")
            else RowGroup {
                hist.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    ListRow(labWhen(r.t), sweatExtraWords(r.extra), value = "${Fmt.num(r.value, 2)} l/h")
                }
            }
            if (hist.isNotEmpty()) { TGap(8); TextButton("History of sweat rate") { nav.open("number:${Sweat.KEY}") } }
        }
    }
}

// ---------------------------------------------------------------- S3 fresh for a date (screen)

@Composable
private fun FreshScreen(s: UiState) {
    val a = LocalActs.current
    val t = s.out.training
    val today = LocalDate.now(LocalClock.current)
    val date = s.hist.past?.date ?: today
    val f = t.fresh?.takeIf { t.anchor == date }
    val ev = t.event?.takeIf { it.isAfter(today) && !it.isAfter(today.plusDays(FreshMath.EVENT_MAX.toLong())) }
    DetailScreen("Fresh for a date", freshInfo(f)) {
        if (s.zones == null || t.noZones) {
            EmptyBlock("Add your age and resting heart rate in Settings > Your body and goals: the load is counted by your zones.")
            return@DetailScreen
        }
        if (t.at == 0L || t.anchor != date) { EmptyBlock("Working out your load…"); return@DetailScreen }
        Section("Fitness, fatigue and form") { FreshBody(f, if (s.past) null else ev, if (s.past) null else today) }
        if (!s.past && f != null && f.enough) Section("Your event") {
            if (ev == null) {
                Note("Pick the day of a race or an event, up to ${FreshMath.EVENT_MAX} days ahead: the day to start easing off shows here.")
                TGap()
                TonalButton("Pick an event date", Icons.Rounded.EventAvailable) { a.out(trainingOut(TrainingCmd.Event(today.plusDays(FreshMath.AHEAD.toLong())))) }
            } else {
                val days = ChronoUnit.DAYS.between(today, ev)
                TStepper("Event", "${Fmt.date(ev, today)}, in $days days", listOf(-7, -1, 1, 7)) { k ->
                    val nd = ev.plusDays(k.toLong()).let { if (it.isAfter(today)) it else today.plusDays(1) }.let { if (it.isAfter(today.plusDays(FreshMath.EVENT_MAX.toLong()))) today.plusDays(FreshMath.EVENT_MAX.toLong()) else it }
                    a.out(trainingOut(TrainingCmd.Event(nd)))
                }
                TGap(8)
                val e = remember(f, ev) { FreshMath.ease(f.now, ev, f.week) }
                if (e != null) {
                    if (e.restDays == 0) ToneLine("Keep your usual week up to the event: easing off earlier would not raise your form there.", Tone.NEUTRAL, AirType.bodyStrong)
                    else ToneLine("Start easing off on ${Fmt.date(e.start, today)}: ${e.restDays} days before the event.", Tone.GOOD, AirType.bodyStrong)
                    TGap()
                    TStats(listOf("Form on the day" to Fmt.change(e.form), "Without easing off" to Fmt.change(e.keepForm)))
                    TGap(8)
                    Note("Worked out, a fixed rule: each start day from tomorrow tried, your usual week until it, no load from it to the event; the highest form on the day wins.")
                }
                TGap(8)
                TextButton("Clear the date") { a.out(trainingOut(TrainingCmd.Event(null))) }
            }
        }
        if (f != null && f.enough) Section("Your usual week") {
            val names = DayOfWeek.entries.map { Fmt.weekday(today.with(TemporalAdjusters.nextOrSame(it))) }
            RowGroup {
                f.week.forEachIndexed { i, v ->
                    if (i > 0) Divider()
                    ListRow(names[i], null, value = "load ${Fmt.num(v)}")
                }
            }
            TGap(8)
            Note("Each weekday's average load over the last 4 weeks" + (if (f.tagged > 0) ", ${f.tagged} tagged days left out" else "") + ": the dashed \"usual week\" lines and the event use it.")
        }
    }
}

/** A 4.12 training screen by its id (after "x412:"). */
@Composable
fun TrainingScreen(id: String, s: UiState) {
    when (id) {
        "training/fresh" -> FreshScreen(s)
        "training/sweat" -> SweatScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
