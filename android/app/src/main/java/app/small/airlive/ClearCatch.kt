package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stairs
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.max

// Air Live 4.14b fork C on screen: X11 race your average day and X12 pace lines (Today card "pace", screen "x414b:catch"),
// X13 the catch-up plan (on both), X15 week catch-up (Today card "weekcatch", screen "x414b:catch/week"), X16 on-par streaks
// (Trends card, screen "x414b:catch/streaks"), X14 the catch-up nudge (Settings > Alerts and reminders). CLEAR look, the
// kit's own pieces; the charts are drawn here (lines differ by style and are named in a key: never colour alone).

// ---------------------------------------------------------------- sheets

private fun raceInfo(r: PaceRow?): InfoText = InfoText(
    what = "How far your steps are ahead of or behind your usual for this weekday at this clock time. The ghost walks your usual step curve.",
    how = "Your usual curve: at each minute of the day, the middle (median) of the running step totals of the same weekday over " +
        "the last ${Usual8.WEEKS} weeks, from the band's minutes. The shaded band is their middle half (25th to 75th percentile), " +
        "your normal spread. A weekday counts when the band was worn ${CatchMath.WORN / 60} hours or more; days you tagged (sick, " +
        "travel and the rest) are left out. Under ${Usual8.MIN_WEEKS} such weekdays the race is hidden and says how many it has. " +
        "Today's line: the band's steps as synced, then the steps this phone counted since the band's last sync (band first, " +
        "then phone: never counted twice). The ghost is ahead when your usual by this minute is higher than today. The curves " +
        "run midnight to midnight." +
        (r?.takeIf { it.ok }?.let { x ->
            " Now: ${x.kind.fmt(x.now!!)} by ${Fmt.clock(x.at!!)}" + (x.phone?.let { p -> " (this phone counted ${Fmt.count(p)} more since the band's last sync, not added)" } ?: "") +
                " against your usual ${x.kind.fmt(x.usual!!.median)}, from ${x.usual.weeks} ${Usual8.weekdays(x.usual.days.first())}."
        } ?: ""),
    from = "Your band's steps minute by minute, kept on this phone, and this phone's step counter since the band's last sync; worked out on this phone.",
)

private val PACE_INFO = InfoText(
    what = "Today against your usual day by this time of day, number by number: steps, active minutes, zone 2+ minutes, band calories, climb and distance.",
    how = "Each number's usual is the middle of the same weekday over the last ${Usual8.WEEKS} weeks, its normal spread the middle " +
        "half (under ${Usual8.MIN_WEEKS} weeks: hidden, with how many it has). Steps, active minutes and zone 2+ minutes are known " +
        "minute by minute: today's running total against the usual running total at the same clock minute. Active minutes count " +
        "a minute at 40 to 59 % of your heart rate reserve once and 60 % or more twice (Activity's rule); zone 2+ minutes are the " +
        "minutes in heart zone 2 or higher. Band calories, climb and distance are known only as day totals: today's synced total " +
        "against your usual day times the share of the day usually done by the time it is synced to. For climb and distance " +
        "that share comes from your steps curve; for band calories from the band's own calories by the hour (the middle of your " +
        "newest ${PriceGapMath.DAYS} full days, as Close today's gap reads them). A number not synced today says when it last " +
        "came. Floors: Health Connect gives Air Live today's floors only, so the climb in metres (kept for every day) stands in " +
        "for them. The minute curves run midnight to midnight; week and streak totals follow your day's end.",
    from = "Your band's minutes and day lines kept on this phone, this phone's steps since the band's last sync, the band's calories by the hour from Health Connect; worked out on this phone.",
)

private fun planInfo(u: CatchUi): InfoText = InfoText(
    what = "The smallest move that closes the gap to your usual by this time, worked out from your own last 8 weeks.",
    how = "For a number behind its usual (steps, active minutes, zone 2+ minutes): a walk at your usual pace = the gap ÷ what one " +
        "minute of your steady walking gives (steady walking: ${DayMath.WALK_RUN_MIN} minutes or more in a row at " +
        "${DayMath.WALK_MIN_SPM} to ${DayMath.WALK_MAX_SPM} steps a minute, ${CatchMath.WALK_MIN} minutes of it at least), rounded " +
        "up; circuits = the gap ÷ the median a logged circuit gave (${CatchMath.MIN_CIRCUITS} circuits at least), rounded up. The " +
        "shorter of the two is named. Nothing is shown for a number that is not behind. Calories against what you ate are " +
        "Close today's gap (Calories burned), not this." +
        (u.basis?.let { b -> " Now: " + basisWords(b) } ?: ""),
    from = "Your band's minutes of the last 8 weeks and the circuits you logged, kept on this phone; worked out on this phone.",
)

private val WEEK_INFO = InfoText(
    what = "Your week so far against your usual week, and what each day left needs to finish at your usual.",
    how = "Your usual week = the sum of each weekday's usual (the middle of that weekday over the last ${Usual8.WEEKS} weeks, " +
        "${Usual8.MIN_WEEKS} weeks at least each, tagged days left out). Weeks start on Monday. So far = the finished days of this " +
        "week plus today so far. Left = your usual week minus so far; each day left (today counts) needs that over the days left. " +
        "Ahead or behind compares so far with the finished days' usuals plus today's usual by now. Steps are each day's steps as " +
        "MOVE and WEEK count them: the band's, with this phone's added after the band's last sync (a day on this phone alone " +
        "counts), today's as MOVE shows it; today's usual by now is your usual day times the share of it you usually have by now.",
    from = "Your band's day lines and minutes kept on this phone, and this phone's steps; worked out on this phone.",
)

private val STREAK_INFO = InfoText(
    what = "Days in a row at or above your usual, for each number, with the best run of the last ${CatchMath.STREAK_DAYS} days.",
    how = "A day is on par when its total is at or above its own usual (the middle of the same weekday over the ${Usual8.WEEKS} " +
        "weeks before it). Days you tagged and days whose usual has under ${Usual8.MIN_WEEKS} weeks freeze the run: they neither " +
        "break nor extend it. A day with no value (not synced, or the band worn under ${CatchMath.WORN / 60} hours for active and " +
        "zone 2+ minutes) or under its usual ends it. Today joins the run once it has already reached its usual whole day. Steps " +
        "count as MOVE and WEEK count them, this phone's included.",
    from = "Your band's day lines and minutes kept on this phone, and this phone's steps; worked out on this phone.",
)

private val NUDGE_INFO = InfoText(
    what = "A nudge when you fall behind your usual by more than your margin, once a day at the time you pick.",
    how = "At the time you pick, Air Live works out your pace lines. A number you picked that is under its usual by then by more " +
        "than your margin (a share of that usual) is named in one notification, with the catch-up plan; each number at most once " +
        "a day. Nothing is sent inside your quiet hours (Move reminder), while one notification a day is on, or in demo mode. " +
        "The band buzzes too only if you pick it and the band buzz is on (Move reminder > Band buzz). The alarm is inexact, so " +
        "Android may move it by a few minutes; when the phone has not read today's numbers by then, the check runs the next " +
        "time Air Live runs within ${CatchNudge.LATE_MIN / 60} hours.",
    from = "The pace lines worked out on this phone; nothing leaves the phone.",
)

private fun basisWords(b: PlanBasis): String {
    val walk = b.pace?.let { p ->
        "your usual pace is ${Fmt.count(p)} steps a minute, from ${Fmt.count(b.walkMin)} minutes of steady walking" +
            (b.perWalkMinute(CatchKind.ACTIVE)?.let { a -> "; each minute of it gives about ${Fmt.num(a, 1)} active minutes and ${Fmt.num(b.perWalkMinute(CatchKind.ZONE) ?: 0.0, 1)} zone 2+ minutes" } ?: "")
    } ?: "no usual pace yet: needs ${CatchMath.WALK_MIN} minutes of steady walking in the last 8 weeks, has ${b.walkMin}"
    val circ = b.circuitMinutes?.let { m ->
        "${b.circuits.size} circuits logged, each about ${Fmt.count(m)} minutes, ${Fmt.count(b.perCircuit(CatchKind.STEPS) ?: 0.0)} steps" +
            (b.perCircuit(CatchKind.ACTIVE)?.let { ", ${Fmt.count(it)} active minutes" } ?: "") +
            (b.perCircuit(CatchKind.ZONE)?.let { ", ${Fmt.count(it)} zone 2+ minutes" } ?: "") + " (medians)"
    } ?: "circuits need ${CatchMath.MIN_CIRCUITS} logged in the last 8 weeks, has ${b.circuits.size}"
    return "${walk.replaceFirstChar { it.uppercase() }}. ${circ.replaceFirstChar { it.uppercase() }}."
}

// ---------------------------------------------------------------- small pieces

private fun kindIcon(k: CatchKind): ImageVector = when (k) {
    CatchKind.STEPS -> Icons.AutoMirrored.Rounded.DirectionsWalk
    CatchKind.ACTIVE -> Icons.Rounded.Bolt
    CatchKind.ZONE -> Icons.Rounded.Timer
    CatchKind.KCAL -> Icons.Rounded.LocalFireDepartment
    CatchKind.CLIMB -> Icons.Rounded.Stairs
    CatchKind.DIST -> Icons.Rounded.Straighten
}

/** The part's state for the clock's day (a state worked out on another day draws nothing). */
@Composable
private fun current(s: UiState): CatchUi? {
    val u = s.out.catchUp
    return u.takeIf { it.ready && it.day == DayClock.today(LocalClock.current) }
}

@Composable
private fun Label(text: String) = T(text, AirType.label, color = air.text2)

/** "Mo Tu We Th Fr Sa Su". */
private fun two(d: LocalDate): String = Fmt.weekday(d).take(2)

private fun raceTalk(r: PaceRow): String {
    val u = r.usual ?: return ""
    val wd = Usual8.weekdays(u.days.first()).removeSuffix("s")
    return "Today's steps by ${Fmt.clock(r.at ?: 0)}: ${Fmt.count(r.now ?: 0.0)}. Your usual $wd by then: ${Fmt.count(u.median)}, normal spread " +
        "${Fmt.count(u.lo)} to ${Fmt.count(u.hi)}." + (r.curve?.let { " Your usual $wd ends near ${Fmt.count(it.end)}." } ?: "")
}

private fun paceTalk(r: PaceRow): String {
    val u = r.usual ?: return ""
    return "${r.kind.title} today by ${Fmt.clock(r.at ?: 0)}: ${r.kind.fmt(r.now ?: 0.0)}. Your usual by then: ${r.kind.fmt(u.median)}, " +
        "normal spread ${r.kind.num(u.lo)} to ${r.kind.num(u.hi)}."
}

/**
 * Today's running total (solid, the series ink) against the usual curve (the ghost: solid to now, dashed after) with the
 * normal spread shaded; today's point is a dot, the ghost's a ring. [mini] = the Today card's small race (no band, no grid).
 */
@Composable
private fun PaceChart(r: PaceRow, height: Dp, mini: Boolean, talk: String) {
    val c = air
    val cv = r.curve ?: return
    val at = r.at ?: return
    val now = r.now ?: return
    val ghostAt = cv.at(at).first
    val top = max(max(cv.hi.maxOrNull() ?: 0.0, r.line.maxOfOrNull { it.second } ?: 0.0), now).coerceAtLeast(1.0) * 1.08
    Canvas(Modifier.fillMaxWidth().height(height).clearAndSetSemantics { contentDescription = talk }) {
        val w = size.width
        val h = size.height
        val end = cv.endMinute.toFloat().coerceAtLeast(1f)
        fun x(m: Int): Float = m / end * w
        fun y(v: Double): Float = (h - v / top * h).toFloat()
        val thin = 1.dp.toPx()
        if (!mini) {
            for (hh in listOf(6, 12, 18)) drawLine(c.grid, Offset(x(hh * 60), 0f), Offset(x(hh * 60), h), thin)
            val band = Path()
            for (k in cv.hi.indices) { val px = x(k * cv.step); val py = y(cv.hi[k]); if (k == 0) band.moveTo(px, py) else band.lineTo(px, py) }
            for (k in cv.lo.indices.reversed()) band.lineTo(x(k * cv.step), y(cv.lo[k]))
            band.close()
            drawPath(band, c.usualBand)
        }
        val done = Path()
        val rest = Path()
        done.moveTo(x(0), y(cv.med[0]))
        var k = 1
        while (k < cv.med.size && k * cv.step <= at) { done.lineTo(x(k * cv.step), y(cv.med[k])); k++ }
        done.lineTo(x(at), y(ghostAt))
        rest.moveTo(x(at), y(ghostAt))
        while (k < cv.med.size) { rest.lineTo(x(k * cv.step), y(cv.med[k])); k++ }
        val gw = 2.dp.toPx()
        drawPath(done, c.seriesPrev, style = Stroke(gw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(rest, c.seriesPrev, style = Stroke(gw, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
        val t = Path()
        r.line.forEachIndexed { i, (m, v) -> if (i == 0) t.moveTo(x(m), y(v)) else t.lineTo(x(m), y(v)) }
        drawPath(t, c.series, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(c.surface, 5.dp.toPx(), Offset(x(at), y(ghostAt)))
        drawCircle(c.seriesPrev, 4.dp.toPx(), Offset(x(at), y(ghostAt)), style = Stroke(2.dp.toPx()))
        drawCircle(c.series, 4.5.dp.toPx(), Offset(x(at), y(now)))
        drawLine(c.outline, Offset(0f, h - 0.5f), Offset(w, h - 0.5f), thin)
    }
}

/** The chart's key: today solid, your usual dashed, the normal spread shaded (each named, never colour alone). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaceKey(spread: Boolean) {
    val c = air
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(22.dp, 10.dp)) { drawLine(c.series, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 3.dp.toPx(), cap = StrokeCap.Round) }
            Spacer(Modifier.width(6.dp)); T("Today", AirType.secondary, color = c.text2)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(22.dp, 10.dp)) {
                drawLine(c.seriesPrev, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx())))
            }
            Spacer(Modifier.width(6.dp)); T("Your usual (the ghost)", AirType.secondary, color = c.text2)
        }
        if (spread) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(22.dp, 12.dp).clip(Radius.sm).background(c.usualBand))
            Spacer(Modifier.width(6.dp)); T("Normal spread", AirType.secondary, color = c.text2)
        }
    }
}

/** Clock labels under a full-day chart (three, so large text never collides). */
@Composable
private fun DayAxis() {
    Row(Modifier.fillMaxWidth()) {
        T("00:00", AirType.secondary, Modifier.weight(1f), air.text2)
        T("12:00", AirType.secondary, Modifier.weight(1f), air.text2, align = TextAlign.Center)
        T("24:00", AirType.secondary, Modifier.weight(1f), air.text2, align = TextAlign.End)
    }
}

// ---------------------------------------------------------------- Today cards

/** Today card "pace" (TODAY_CARDS, after "Steps"): X11 the race against your average day, X12 pace lines, X13 the catch-up plan. */
@Composable
fun PaceTodayCard(s: UiState) {
    if (s.past) return
    val u = current(s) ?: return
    val r = u.row(CatchKind.STEPS) ?: return
    val nav = LocalNav.current
    val open = { nav.open(X414b.ROUTE + "catch") }
    if (!r.ok) {
        // too few weeks: say why once there is at least one; no usual and no steps at all: nothing to say
        val weeks = r.curve?.weeks ?: 0
        if (weeks == 0 || r.now == null) return
        SummaryCard(Icons.Rounded.Speed, "Pace against your usual", null, state = CardState.Empty((r.why ?: "") + "."), basis = Bases.at("pace", weeks), onClick = open)
        return
    }
    val c = r.curve ?: return
    // before your usual day has 5 % of its steps there is nothing to say
    if (c.end <= 0 || c.at(r.at ?: 0).first < c.end * CatchMath.CARD_FROM) return
    val p = u.plan(CatchKind.STEPS)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SummaryCard(
            Icons.Rounded.Speed, "Pace against your usual", Fmt.count(r.now ?: 0.0), "steps by ${Fmt.clock(r.at ?: 0)}",
            status = CatchMath.status(r),
            line = listOfNotNull(CatchMath.raceLine(r), p?.takeIf { it.pick != null }?.let { pl -> CatchMath.planWords(pl).replaceFirstChar { it.lowercase() } }).joinToString(" · "),
            // 5.2 B7 (W6): the weeks of this weekday behind the usual curve
            basis = Bases.at("pace", c.weeks),
            onClick = open,
        )
        Panel {
            PaceChart(r, 64.dp, mini = true, talk = raceTalk(r))
            Spacer(Modifier.height(8.dp))
            PaceKey(spread = false)
        }
    }
}

/** Today card "weekcatch" (TODAY_CARDS, after "Your week"): X15 your week so far against your usual week. */
@Composable
fun WeekCatchTodayCard(s: UiState) {
    if (s.past) return
    val u = current(s) ?: return
    val w = u.week(CatchKind.STEPS) ?: return
    val nav = LocalNav.current
    val open = { nav.open(X414b.ROUTE + "catch/week") }
    val usual = w.usualWeek
    if (usual == null) {
        // no weekday has a usual at all: nothing to say yet
        if (w.days.all { it.usual == null }) return
        SummaryCard(Icons.Rounded.DateRange, "Week catch-up", null, state = CardState.Empty(thinWeekWords(w)), onClick = open)
        return
    }
    SummaryCard(
        Icons.Rounded.DateRange, "Week catch-up", Fmt.count(w.soFar), "steps this week", status = weekStatus(w),
        line = "Usual week ${Fmt.count(usual)} · " + (CatchMath.weekWords(w) ?: ""), onClick = open,
    )
}

/**
 * Round 8 P-127 (1): which weekdays are too thin for a usual week. All seven: "every weekday has fewer than 3 weeks", not
 * the seven names in a row. What the old words protected, and still do: with some weekdays thin, each one is named, so
 * the user knows which days still need weeks.
 */
internal fun thinWeekWords(w: WeekCatch): String {
    val head = "Your usual week needs ${Usual8.MIN_WEEKS} weeks of each weekday; "
    return if (w.thin.map { it.dayOfWeek }.toSet().size >= 7) head + "every weekday has fewer than ${Usual8.MIN_WEEKS} weeks."
    else head + w.thin.joinToString(", ") { Usual8.weekdays(it) } + " have fewer."
}

/**
 * Round 8 P-127 (1): the head of a week with no usual week. Nothing kept on any day of it (their first weeks of active
 * minutes): "No active minutes kept this week yet", never "0 min so far" over a week of empty rows. What the old head
 * protected, and still does: a week with values says what it holds so far ("4,200 steps so far this week").
 */
internal fun thinWeekHead(w: WeekCatch): String =
    if (w.days.none { it.value != null }) "No ${w.kind.lower} kept this week yet" else "${w.kind.fmt(w.soFar)} so far this week"

private fun weekStatus(w: WeekCatch): Pair<Tone, String>? {
    val d = w.diff ?: return null
    return when {
        w.kind.level(d) -> Tone.NEUTRAL to "On par"
        d > 0 -> Tone.GOOD to "Ahead"
        else -> Tone.NEUTRAL to "Behind"
    }
}

// ---------------------------------------------------------------- Trends card

/** Trends tab, after the 4.14b pattern cards: X16 on-par streaks. */
@Composable
fun OnParTrendsCard(s: UiState) {
    val u = current(s) ?: return
    if (u.streaks.isEmpty()) return
    val nav = LocalNav.current
    val open = { nav.open(X414b.ROUTE + "catch/streaks") }
    if (u.streaks.all { it.judged == 0 && !it.todayIn }) {
        SummaryCard(Icons.Rounded.EventAvailable, "On-par streaks", null,
            state = CardState.Empty("A day is on par at or above its usual. Shows once a number has ${Usual8.MIN_WEEKS} weeks of a weekday."), onClick = open)
        return
    }
    val top = u.streaks.maxBy { it.current }
    val best = u.streaks.maxBy { it.best }
    SummaryCard(
        Icons.Rounded.EventAvailable, "On-par streaks", "${top.current}", if (top.current == 1) "day on par" else "days on par",
        line = "${top.kind.title} at or above your usual" + (if (top.todayIn) ", today included" else "") +
            " · best run ${best.best} day${if (best.best == 1) "" else "s"} (${best.kind.lower}) in the last ${CatchMath.STREAK_DAYS}",
        onClick = open,
    )
}

// ---------------------------------------------------------------- Settings > Alerts and reminders

/** Settings > Alerts and reminders, last: X14 the catch-up nudge (its switch, margin, time, buzz or phone, quiet hours). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CatchNudgeSection(s: UiState) {
    val a = LocalActs.current
    val on = s.out.on(CatchNudge.ON)
    val picked = CatchNudge.picked(s.out.pref(CatchNudge.NUMS))
    val margin = CatchNudge.margin(s.out.pref(CatchNudge.MARGIN))
    val at = CatchNudge.at(s.out.pref(CatchNudge.AT))
    val band = s.out.on(CatchNudge.BAND)
    Section("Catch-up nudge", NUDGE_INFO) {
        RowGroup {
            SwitchRow("Catch-up nudge", "Once a day, when you are behind your usual", on, Icons.Rounded.NotificationsActive) { a.out(OutCmd.Switch(CatchNudge.ON, it)) }
        }
        if (on) {
            Spacer(Modifier.height(12.dp))
            Label("Numbers to watch")
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in CatchNudge.KINDS) Chip(k.title, k in picked) { a.out(OutCmd.Pref(CatchNudge.NUMS, CatchNudge.pickedText(CatchNudge.toggle(picked, k)))) }
            }
            Spacer(Modifier.height(12.dp))
            Label("Behind your usual by more than")
            Spacer(Modifier.height(4.dp))
            ChoiceChips(CatchNudge.MARGINS.map { Fmt.pct(it) }, CatchNudge.MARGINS.indexOf(margin)) { a.out(OutCmd.Pref(CatchNudge.MARGIN, CatchNudge.MARGINS[it].toString())) }
            Spacer(Modifier.height(12.dp))
            Label("When")
            Spacer(Modifier.height(4.dp))
            ChoiceChips(CatchNudge.TIMES.map { Fmt.clock(it) }, CatchNudge.TIMES.indexOf(at)) { a.out(OutCmd.Pref(CatchNudge.AT, CatchNudge.TIMES[it].toString())) }
            Spacer(Modifier.height(12.dp))
            Label("How")
            Spacer(Modifier.height(4.dp))
            Segmented(listOf("Phone", "Phone and band buzz"), if (band) 1 else 0) { a.out(OutCmd.Switch(CatchNudge.BAND, it == 1)) }
            val still = s.burn.still
            val notes = ArrayList<String>()
            if (CatchNudge.quiet(at, still.offFrom, still.offTo)) notes += "${Fmt.clock(at)} is inside your quiet hours (${Fmt.clock(still.offFrom)} to ${Fmt.clock(still.offTo)}): nothing will be sent. Pick another time or change them under Move reminder."
            if (band && !s.buzz.on) notes += "The band buzz is off (Move reminder > Band buzz), so the phone alone nudges."
            if (s.out.on(PlanKeys.U10_ON)) notes += "One notification a day is on, so this nudge is held."
            for (n in notes) { Spacer(Modifier.height(8.dp)); Note(n) }
        }
        Spacer(Modifier.height(8.dp))
        Note("Off by default. At most once a day per number, never in your quiet hours (${Fmt.clock(s.burn.still.offFrom)} to ${Fmt.clock(s.burn.still.offTo)}). One alarm a day, no background sensing.")
        s.out.catchUp.last?.let { Spacer(Modifier.height(4.dp)); Note("Last check: $it") }
    }
}

// ---------------------------------------------------------------- screens

/** "x414b:catch..." screens: "catch" pace against your usual, "catch/week" week catch-up, "catch/streaks" on-par streaks. */
@Composable
fun CatchScreen(id: String, s: UiState) {
    when (id.removePrefix("catch").removePrefix("/")) {
        "week" -> WeekScreen(s)
        "streaks" -> StreaksScreen(s)
        else -> PaceScreen(s)
    }
}

private const val NOTHING_YET = "Nothing yet: your usual day is worked out from your band's minutes once Air Live has read them."

@Composable
private fun PaceScreen(s: UiState) {
    val nav = LocalNav.current
    val u = current(s)
    DetailScreen("Pace against your usual", PACE_INFO) {
        if (u == null) { EmptyBlock(NOTHING_YET); return@DetailScreen }
        val r = u.row(CatchKind.STEPS)
        Section(RlCatch.RACE_HEAD, raceInfo(r)) { RaceBlock(r) } // round 8 P-127 (2): the name of the row that opens it
        Section("Pace lines", PACE_INFO) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { for (row in u.rows) PaceBlock(row) }
        }
        Section("Catch-up plan", planInfo(u)) { PlanBlock(u) }
        Section("More") {
            RowGroup {
                ListRow("Week catch-up", "Your week so far against your usual week", Icons.Rounded.DateRange, chevron = true) { nav.open(X414b.ROUTE + "catch/week") }
                Divider(56.dp)
                ListRow("On-par streaks", "Days in a row at or above your usual", Icons.Rounded.EventAvailable, chevron = true) { nav.open(X414b.ROUTE + "catch/streaks") }
            }
            Spacer(Modifier.height(8.dp))
            Note("A nudge when you fall behind: Settings > Alerts and reminders > Catch-up nudge.")
        }
    }
}

@Composable
private fun RaceBlock(r: PaceRow?) {
    if (r == null) { EmptyBlock(NOTHING_YET); return }
    if (!r.ok) {
        r.now?.let { T("${Fmt.count(it)} steps by ${Fmt.clock(r.at ?: 0)}", AirType.bodyStrong) }
        Note((r.why ?: "") + ".")
        return
    }
    ToneLine(CatchMath.raceLine(r) ?: "", CatchMath.status(r)?.first, AirType.bodyStrong)
    Spacer(Modifier.height(4.dp))
    Note("${Fmt.count(r.now!!)} steps on the band today" + (r.phone?.takeIf { it > 0 }?.let { "; this phone counted ${Fmt.count(it)} more since the band's last sync (left out here: this compares the band's own steps up to its sync with your usual; Today's number adds them)" } ?: "") +
        " · your usual by then ${Fmt.count(r.usual!!.median)}, ${CatchMath.spreadWords(r)}.")
    Spacer(Modifier.height(12.dp))
    Panel {
        PaceChart(r, 160.dp, mini = false, talk = raceTalk(r))
        Spacer(Modifier.height(4.dp))
        DayAxis()
        Spacer(Modifier.height(8.dp))
        PaceKey(spread = true)
    }
    Spacer(Modifier.height(8.dp))
    r.curve?.let { c -> Note("${Usual8.fromWords(c.weeks, c.days.first())} with the band worn ${CatchMath.WORN / 60} hours or more; your usual day ends near ${Fmt.count(c.end)} steps.") }
    WorkedOut(raceInfo(r))
}

/** One number of X12: its words, then the chart (minute numbers) or the day-total sum (synced day totals). */
@Composable
private fun PaceBlock(r: PaceRow) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(kindIcon(r.kind), null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T(r.kind.title, AirType.titleS, Modifier.weight(1f))
            CatchMath.status(r)?.let { (t, w) -> Spacer(Modifier.width(8.dp)); StatusPill(t, w) }
        }
        Spacer(Modifier.height(8.dp))
        val at = r.at?.let { Fmt.clock(it) }
        if (!r.ok) {
            if (r.now != null && at != null) T("${r.kind.fmt(r.now)} ${if (r.kind.curve) "by" else "synced to"} $at", AirType.bodyStrong)
            Note((r.why ?: "") + ".")
            return@Panel
        }
        val u = r.usual!!
        T("${CatchMath.byWords(r)} at $at", AirType.bodyStrong)
        Note("${r.kind.fmt(r.now!!)} today${if (r.kind.curve) "" else ", synced to $at"} · your usual by then ${r.kind.fmt(u.median)}, ${CatchMath.spreadWords(r)}.")
        if (r.kind.curve) {
            Spacer(Modifier.height(8.dp))
            PaceChart(r, 96.dp, mini = false, talk = paceTalk(r))
            Spacer(Modifier.height(4.dp))
            DayAxis()
            Spacer(Modifier.height(4.dp))
            r.curve?.let { Note(Usual8.fromWords(it.weeks, it.days.first()) + ".") }
        } else {
            val d = r.day!!
            Spacer(Modifier.height(4.dp))
            Note("Usual ${Usual8.weekdays(d.days.first()).removeSuffix("s")} ${r.kind.fmt(d.median)} × ${Fmt.pct((r.share ?: 0.0) * 100)} of the day usually done by $at " +
                "(from ${r.shareFrom}). ${Usual8.fromWords(d.weeks, d.days.first())}.")
        }
    }
}

@Composable
private fun PlanBlock(u: CatchUi) {
    val judged = u.rows.filter { it.kind in setOf(CatchKind.STEPS, CatchKind.ACTIVE, CatchKind.ZONE) && it.ok }
    when {
        judged.isEmpty() -> Note("Shows once steps, active minutes or zone 2+ minutes have a usual of ${Usual8.MIN_WEEKS} weeks or more.")
        u.plans.isEmpty() -> T("Nothing to catch up: none of " + judged.joinToString(", ") { it.kind.lower } + " is behind your usual by this time.", AirType.body)
        else -> RowGroup {
            u.plans.forEachIndexed { i, p ->
                if (i > 0) Divider(56.dp)
                ListRow("${p.kind.title}: ${p.kind.fmt(p.gap)} behind", CatchMath.planWords(p), kindIcon(p.kind))
            }
        }
    }
    u.basis?.let { b -> Spacer(Modifier.height(8.dp)); Note(basisWords(b)) }
    Spacer(Modifier.height(4.dp))
    Note("Calories against what you ate: Close today's gap, on Calories burned.")
    WorkedOut(planInfo(u))
}

@Composable
private fun WeekScreen(s: UiState) {
    val nav = LocalNav.current
    val u = current(s)
    DetailScreen("Week catch-up", WEEK_INFO) {
        if (u == null || u.weeks.isEmpty()) { EmptyBlock(NOTHING_YET); return@DetailScreen }
        for (w in u.weeks) Section(w.kind.title) { WeekBlock(w) }
        // round 6 P-98: WEEK's row lands here, so X16's streaks open from here too (as from Pace against your usual)
        Section("More") {
            RowGroup { ListRow("On-par streaks", "Days in a row at or above your usual", Icons.Rounded.EventAvailable, chevron = true) { nav.open(X414b.ROUTE + "catch/streaks") } }
        }
        WorkedOut(WEEK_INFO)
    }
}

@Composable
private fun WeekBlock(w: WeekCatch) {
    val k = w.kind
    val usual = w.usualWeek
    val today = w.days.firstOrNull { it.today }?.date ?: w.monday
    if (usual == null) {
        T(thinWeekHead(w), AirType.bodyStrong)
        Note(thinWeekWords(w))
        // round 8 P-127 (1): nothing kept and no usual on any day: no bars and no seven empty rows under the words
        if (w.days.none { it.value != null || it.usual != null }) return
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(if (usual <= 0.0) "${k.fmt(w.soFar)} this week · your usual week has none" else "${k.num(w.soFar)} of your usual ${k.fmt(usual)}", AirType.bodyStrong, Modifier.weight(1f))
            weekStatus(w)?.let { (t, word) -> Spacer(Modifier.width(8.dp)); StatusPill(t, word) }
        }
        Spacer(Modifier.height(4.dp))
        CatchMath.weekWords(w)?.let { T(it, AirType.body) }
        w.usualSoFar?.let { us ->
            Spacer(Modifier.height(4.dp))
            // round 7 P-114: its two parts named, each as shown, so the sum can be checked on the page
            val past = w.usualPast ?: 0.0
            Note("By now in a usual week: ${k.fmt(us)} (the finished days' usuals ${k.num(past)} + today's usual by this time ${k.num(us - past)}).")
        }
    }
    Spacer(Modifier.height(12.dp))
    Panel { WeekBars(w) }
    Spacer(Modifier.height(8.dp))
    ValueRows(w.days.map { d ->
        val sub = listOfNotNull(
            when { d.today -> "today so far"; !d.past -> "to come"; d.value == null -> "no value"; else -> null },
            d.usual?.let { uu -> if (uu.thin) "usual: ${uu.weeks} of ${Usual8.MIN_WEEKS} weeks" else "usual ${k.fmt(uu.median)}" } ?: "no usual yet",
            d.tag?.let { DayTag.of(it)?.word?.lowercase() },
        ).joinToString(" · ")
        Triple(Fmt.date(d.date, today), sub, d.value?.let { k.fmt(it) } ?: "–")
    })
}

/** The week as 7 bars (each day's value; today's in grey and named "so far" in the rows) with each weekday's usual as a line. */
@Composable
private fun WeekBars(w: WeekCatch) {
    val c = air
    val top = max(w.days.maxOf { max(it.value ?: 0.0, it.usual?.takeIf { u -> !u.thin }?.median ?: 0.0) }, 1.0) * 1.1
    val talk = w.days.joinToString(". ") { d ->
        "${Fmt.weekday(d.date)} ${d.value?.let { w.kind.fmt(it) } ?: "no value"}" + (d.usual?.takeIf { !it.thin }?.let { ", usual ${w.kind.fmt(it.median)}" } ?: "")
    }
    Canvas(Modifier.fillMaxWidth().height(120.dp).clearAndSetSemantics { contentDescription = talk }) {
        val gap = 8.dp.toPx()
        val bw = (size.width - gap * 6) / 7
        val h = size.height
        w.days.forEachIndexed { i, d ->
            val x0 = i * (bw + gap)
            d.value?.let { v ->
                val bh = (v / top * h).toFloat()
                // round 7 P-114: today's bar in grey (the secondary text colour, grey in every look), as the caption says
                if (bh > 0f) drawRect(if (d.today) c.text2 else c.series, Offset(x0, h - bh), Size(bw, bh))
            }
            d.usual?.takeIf { !it.thin }?.let { u ->
                val yy = (h - u.median / top * h).toFloat()
                drawLine(c.text, Offset(x0 - 2.dp.toPx(), yy), Offset(x0 + bw + 2.dp.toPx(), yy), 2.dp.toPx())
            }
        }
        drawLine(c.outline, Offset(0f, h - 0.5f), Offset(size.width, h - 0.5f), 1.dp.toPx())
    }
    Spacer(Modifier.height(4.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (d in w.days) T(two(d.date), if (d.today) AirType.label else AirType.secondary, Modifier.weight(1f), if (d.today) c.text else c.text2, align = TextAlign.Center)
    }
    Spacer(Modifier.height(8.dp))
    Note("Bars: your days (today so far, in grey). Lines: each weekday's usual.")
}

@Composable
private fun StreaksScreen(s: UiState) {
    val u = current(s)
    DetailScreen("On-par streaks", STREAK_INFO) {
        if (u == null || u.streaks.isEmpty()) { EmptyBlock(NOTHING_YET); return@DetailScreen }
        Section("Current run and best run") {
            RowGroup {
                u.streaks.forEachIndexed { i, st ->
                    if (i > 0) Divider(56.dp)
                    val frozen = listOfNotNull(
                        st.frozenTag.takeIf { it > 0 }?.let { "$it tagged day${if (it == 1) "" else "s"} froze it" },
                        st.frozenThin.takeIf { it > 0 }?.let { "$it day${if (it == 1) "" else "s"} with too few weeks froze it" },
                    )
                    val sub = (if (st.judged == 0 && !st.todayIn) "No day judged yet: no usual of ${Usual8.MIN_WEEKS} weeks above zero"
                    else "Best run ${st.best} day${if (st.best == 1) "" else "s"}" + (st.bestEnd?.let { " (to ${Fmt.dayMonth(it)})" } ?: "")) +
                        (if (st.todayIn) " · today included" else "") + frozen.joinToString("") { " · $it" }
                    ListRow(st.kind.title, sub, kindIcon(st.kind), value = "${st.current} day${if (st.current == 1) "" else "s"}")
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("A day is on par at or above its own usual. Tagged days, days whose usual has under ${Usual8.MIN_WEEKS} weeks and days whose usual is zero freeze a run; a day with no value or under its usual ends it. Best runs are of the last ${CatchMath.STREAK_DAYS} days.")
        }
        WorkedOut(STREAK_INFO)
    }
}
