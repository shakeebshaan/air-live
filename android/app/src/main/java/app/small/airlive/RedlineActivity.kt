package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MonitorWeight
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/*
 * 5.0 REDLINE ACTIVITY: this week as a lap board (the band's steps a day against today's step goal, the best day
 * flagged, the week against the same days of last week), the active minutes of the last 7 days (F33's count, the one the
 * Workouts screen shows), the last recorded route and the personal bests the records hold. Every block opens the screen
 * its CLEAR card opens; every other Activity card is one row away (All Activity cards).
 */

/** The lap board's sums (pure; RedlinePagesTest, AutoRecordTest). */
internal object RlWeek {
    const val DAYS = 7

    /**
     * 6.0 (C-55): the last 7 FINISHED days (Week7): while [ref] is the open day they end the day before it, and [today]
     * holds the open day's steps so far apart from every sum. Each day's steps, the total, how many days have a value, the
     * 7 days before's total (null unless all 14 days have a value), the best day and the average all count finished days
     * only; [Week.phoneOnly] = the days whose count is the phone's alone, [Week.phoneAdded] = the phone steps added in the
     * days shown (the 7 and the open day).
     */
    class Week(
        val days: List<Pair<LocalDate, Int?>>, val total: Int, val counted: Int, val lastSame: Int?, val best: LocalDate?,
        val phoneOnly: Set<LocalDate> = emptySet(), val phoneAdded: Int = 0, val today: Pair<LocalDate, Int?>? = null,
    ) {
        val gap: Int? get() = lastSame?.let { total - it }
        fun onGoal(goal: Int): Int = days.count { (it.second ?: 0) >= goal && goal > 0 }
        /** 6.0 C-75: each day judged against its own goal (its week's goal), never today's. */
        fun onGoal(goalOf: (LocalDate) -> Int): Int = days.count { (d, v) -> val g = goalOf(d); g > 0 && (v ?: 0) >= g }
        /**
         * Round 4 C-64: (met, out of) over the counted days that are not [paused] (a sick, travel or rest tag pauses the
         * goal for its day, as the streak does): a paused day is neither a miss nor a hit.
         */
        fun goalMet(goalOf: (LocalDate) -> Int, paused: Set<LocalDate>): Pair<Int, Int> {
            val judged = days.filter { (d, v) -> v != null && d !in paused }
            return judged.count { (d, v) -> val g = goalOf(d); g > 0 && v!! >= g } to judged.size
        }
        val first: LocalDate get() = days.first().first
        val last: LocalDate get() = days.last().first
        /** The average of the counted days, rounded (never truncated); null with none. */
        val average: Int? get() = if (counted == 0) null else Math.round(total.toDouble() / counted).toInt()
    }

    /**
     * [year] the band's days, [refSteps] the band's steps for [ref] so far, [merged] the 5.1.2 merge of band and phone
     * (StepsMerge.window); a day in [merged] uses its total, any other the band's. [open] = [ref] is today and not over (a
     * past day on view is over: its 7 days end on it).
     */
    fun of(year: List<DayRec>, ref: LocalDate, refSteps: Int?, merged: Map<LocalDate, DaySteps> = emptyMap(), open: Boolean = true): Week {
        val by = year.associateBy { it.date }
        fun steps(d: LocalDate): Int? = merged[d]?.total ?: if (d == ref) refSteps ?: by[d]?.steps else by[d]?.steps
        val days = Week7.days(ref, open).map { d -> d to steps(d) }
        val got = days.mapNotNull { it.second }
        val before = Week7.before(ref, open).map { steps(it) }
        val lastSame = if (got.size == DAYS && before.all { it != null }) before.sumOf { it!! } else null
        val best = days.filter { (it.second ?: 0) > 0 }.maxByOrNull { it.second!! }?.first
        val now = Week7.soFar(ref, open)?.let { it to steps(it) }
        val shown = days.map { it.first }.toSet() + listOfNotNull(now?.first)
        val ph = merged.values.filter { it.date in shown }
        return Week(days, got.sum(), got.size, lastSame, best, ph.filter { it.phoneOnly }.map { it.date }.toSet(), ph.sumOf { it.phone }, now)
    }
}

@Composable
internal fun RlActivityTab(s: UiState) {
    val day = heartToday(s)
    // 6.0 row 4 (rule 2): WORKOUTS covers the last 7 finished days (Week7), named by their dates
    val w7 = Week7.days(day, !s.past)
    // round 6 C-150: no week window over a switched-off or empty page (it says what is missing instead)
    val bar = when {
        needs("workouts", s) != null -> "Your workouts come through Health Connect"
        !s.past && s.insight != null && s.insight?.active == null -> if (s.zones == null) "No zones yet" else "No active minutes yet"
        else -> "Last 7 days · ${Fmt.weekday(w7.first())} ${Fmt.dayMonth(w7.first())} to ${Fmt.weekday(w7.last())} ${Fmt.dayMonth(w7.last())}"
    }
    TabScreen(2, s, "", null, bar = bar) { RlActivity(s) }
}

private val rlBig: Boolean @Composable get() = LocalDensity.current.fontScale > 1.3f

@Composable
private fun ColumnScope.RlActivity(s: UiState) {
    // 6.0 row 4: WORKOUTS, one subject (effort and workouts over the last 7 days), built like the Sleep page. The steps
    // week moved to MOVE; auto record left the lead (its status is on Record a route, P-40); trails, bests, energy and
    // weight are deeper pages (Energy and Weight under MOVE), the Activity cards list left the navigation
    // round 4 P-60: Health Connect off says so (active minutes and the band's workouts come through it); a route being
    // recorded on the phone still shows
    val off = needs("workouts", s)
    if (off != null) {
        val a = LocalActs.current
        PitNotice("Off", PermNeeds.line(off) + " to see your active minutes and workouts.", CardAction("Turn on") { a.setup(SetupCmd.TurnOn(off)) })
        if (s.recording && !s.past) RlLastRoute(s)
    } else {
        RlActiveWeek(s)
        RlActiveDays(s)
        if (s.recording && !s.past) RlLastRoute(s) else RlWorkoutAsks(s)
    }
    RlDeeper(
        listOf(
            RlDeep("Workouts", "The band's workouts, zones and recovery", Icons.AutoMirrored.Rounded.DirectionsRun, "workouts"),
            RlDeep("Record a route", "Auto record, and why a walk did not record", Icons.Rounded.FiberManualRecord, "record"),
            RlDeep("Trails", "Day, week, month and year on the map", Icons.Rounded.Explore, "places"),
            RlDeep("Personal bests", "Most steps, longest run and the other records", Icons.Rounded.Timeline, "records"),
            // 6.0 row 4 (the page map): the training pages that belong to WORKOUTS
            RlDeep("Strength", "Benchmarks and your best hour to train", Icons.Rounded.FitnessCenter, X412.ROUTE + "strength"),
            RlDeep("Walk-to-run plan", "From walking to running, week by week", Icons.AutoMirrored.Rounded.DirectionsWalk, X412.ROUTE + "measure/walkrun"),
            RlDeep("Training load", "Load, fatigue and fresh for a date", Icons.AutoMirrored.Rounded.TrendingUp, X412.ROUTE + "training/fresh"),
        ),
    )
}

/** WORKOUTS' ONE chart (rule 4): active minutes per day, the same 7 finished days, against 150 a week (22 a day, rounded up). */
@Composable
private fun RlActiveDays(s: UiState) {
    val act = s.insight?.active ?: return
    if (act.perDay.size < 2) return
    val nav = LocalNav.current
    val target = 150
    val per = PriceGoals.FIRST_ACTIVE.toDouble() // round 5 C-100: the line at the 22 a day the label names, not 21.4
    val best = act.perDay.filter { it.second > 0 }.maxByOrNull { it.second }?.first
    // 6.0 C-85 / P-53: today so far as its own bar, outside the 7-day sum, as MOVE does it
    val now = act.soFar?.takeIf { !s.past }
    // round 5 P-71: a past day on view is lit, as MOVE lights it
    val shownDay = heartToday(s).takeIf { s.past }
    // round 5 P-86: every day of the 7 keeps its slot (a first week's days before the band's first are empty, as on MOVE)
    val byDay = act.perDay.toMap()
    val w7 = Week7.days(heartToday(s), !s.past).takeIf { w -> act.perDay.all { it.first in w } } ?: act.perDay.map { it.first }
    val laps = w7.map { d -> byDay[d].let { m -> Lap(Fmt.weekday(d), m?.toDouble(), m?.let { "$it" }, best = d == best, now = d == shownDay) } } +
        listOfNotNull(now?.let { Lap("Today", it.toDouble(), "$it", now = true) })
    val sum = act.total
    val head = if (sum >= target) "$sum of $target · target met" else "$sum of $target · ${target - sum} to go"
    val talk = "Active minutes per day: " + act.perDay.joinToString(", ") { (d, m) -> Fmt.weekday(d) + " $m" } + ". $head" +
        (now?.let { ". Today so far $it, not in the 7-day sum" } ?: "") + ". Opens Workouts."
    RlBlock(talk, { nav.open("workouts") }, Modifier.slamIn(120)) {
        RlTitle("7 days", head)
        Spacer(Modifier.height(10.dp))
        // round 4 C-100: one daily share everywhere, 22 (150 / 7 rounded up, PriceGoals.FIRST_ACTIVE and the widget's ring)
        LapBoard(laps, per, "150 a week is ${PriceGoals.FIRST_ACTIVE} a day, rounded up (the WHO's guideline)" + if (now != null) "; today, still going, is not in the sum" else "")
    }
}

/** WORKOUTS' two questions (rule 5): what did you do last (the last route), how much did you cover (routes in the 7 days). */
@Composable
private fun RlWorkoutAsks(s: UiState) {
    val day = heartToday(s)
    val w7 = Week7.days(day, !s.past)
    val from = w7.first()
    val to = w7.last()
    val list = if (s.past) s.sessions.filter { Instant.ofEpochMilli(it.start).atZone(heartZone).toLocalDate() <= day } else s.sessions
    val last = list.maxByOrNull { it.start }
    if (last == null) {
        if (!s.past) RlLastRoute(s)
        return
    }
    val start = Instant.ofEpochMilli(last.start).atZone(heartZone)
    val secs = (last.end - last.start) / 1000
    val st = s.trackStats?.takeIf { s.shownSession == last.start }
    val pace = st?.takeIf { it.distanceM > 50 && it.movingS > 0 }?.let { Fmt.pace(it.movingS * 1000.0 / it.distanceM) }
    val km = Fmt.dist(last.metres)
    val when_ = "${Fmt.date(start.toLocalDate(), day)} ${Fmt.clock(start.toLocalTime())}"
    // 6.0 C-71 / P-42: the pace is over the moving time, so the moving time stands beside it and the numbers add up
    val lastLine = RouteWords.line(secs, st?.movingS, pace) + " · $when_"
    val acts = LocalActs.current
    val inWeek = s.sessions.filter { val d = Instant.ofEpochMilli(it.start).atZone(heartZone).toLocalDate(); !d.isBefore(from) && !d.isAfter(to) }
    val weekKm = inWeek.sumOf { it.metres }
    RlAsks(
        listOf(
            RlAsk("What did you do last?", "Last route", km, lastLine, "record", "Last route $km, $lastLine. Opens Record a route.", before = { acts.pickSession(last.start) }),
            RlAsk(
                "How much did you cover?", "Routes", "${inWeek.size}",
                (if (inWeek.isEmpty()) "none" else Fmt.dist(weekKm) + " in all") + ", ${Fmt.dayMonth(from)} to ${Fmt.dayMonth(to)}" +
                    // round 4 P-69: plain words for the open day
                    (if (!s.past && Instant.ofEpochMilli(last.start).atZone(heartZone).toLocalDate() == day) "; today's route is not in these 7" else ""), "places",
                "Routes in these 7 days ${inWeek.size}, ${Fmt.dist(weekKm)} in all. Opens Trails on these 7 days.",
                // round 4 C-100: Trails opens on the same 7 days, never on whatever it showed last
                before = { acts.trail(TrailCmd.Range(TrailRange.WEEK, to, weekFrom = from)) },
            ),
        ),
    )
}

// ---------------------------------------------------------------- THIS WEEK: the lap board

/** A lap board's bar label: "8.3k" from 1,000 up, the count under it. */
// round 4 P-70: one format on a board ("8.3k" beside "11.2k", never "8,278" beside "11.2k")
// round 5 C-123: rounded down to the 100, so 9,951 reads 9.9k and never 10.0k beside a 10,000 goal
internal fun rlShort(v: Int): String = if (v >= 1_000) String.format(java.util.Locale.US, "%.1fk", (v / 100) / 10.0) else Fmt.count(v)

// ---------------------------------------------------------------- ACTIVE MINUTES, the last 7 days

@Composable
private fun RlActiveWeek(s: UiState) {
    val nav = LocalNav.current
    val act = s.insight?.active
    if (act == null) {
        // round 4 C-75: never a block that vanishes with no reason: no zones (no age, or no resting rate) says so, with the fix
        if (s.insight != null && s.zones == null) PitNotice(
            "No zones yet", "Active minutes count from your heart zones. " + HeartFacts.zonesNeed(s.age), // round 6 P-106 (5): HEART's title
            CardAction(if (s.age == null) "Set your age" else "Set a resting rate") { nav.open("settings-body") },
        )
        // round 4 P-72: the page's own subject first (routes come second)
        else if (s.insight != null) PitNotice("No active minutes yet", "No workouts or active minutes yet: they fill in after your band syncs.", null)
        // round 5 C-75 / P-79: the first read says so, never a subject that vanishes without a word
        else PitNotice("Reading", "Working out your workouts and active minutes from your band's days.", null)
        return
    }
    val day = heartToday(s)
    // 5.1.2 B: the last 7 days, the same as the minutes above
    // 6.0 row 2 (C-64): the 7 finished days (Week7), the window the active minutes count, named by its dates
    // 6.0 C-79 / P-58: the header's window (a past day's 7 end on it), as Insights.active counts them
    val w7 = Week7.days(day, !s.past)
    val from = w7.first()
    val to = w7.last()
    // 6.0 C-85 / P-53: every workout known (today's run included); the 7 days for the count only
    val all = boardWorkouts(s).filter { !it.start.atZone(heartZone).toLocalDate().isAfter(day) }
    // round 4 P-72 / C-100: the workouts of the days the chart shows (a first week keeps fewer than 7)
    val shown = act.perDay.map { it.first }.toSet()
    val ws = all.filter { val d = it.start.atZone(heartZone).toLocalDate(); !d.isBefore(from) && !d.isAfter(to) && (shown.isEmpty() || d in shown) }
    val wMin = ws.sumOf { Duration.between(it.start, it.end).toMinutes() }.toInt()
    val target = 150
    val done = act.total >= target
    val talk = "Active minutes, last 7 days: ${act.total} of $target" + (if (done) ", done" else ", ${target - act.total} to go") +
        ". Moderate ${Fmt.dur(act.moderate)}, vigorous ${Fmt.dur(act.vigorous)} counted twice. Workouts in the last 7 days ${ws.size}. Opens Workouts."
    RlBlock(talk, { nav.open("workouts") }, Modifier.slamIn(90)) {
        // 6.0 row 4: the window is in the header; the target says whose it is
        RlTitle("Active minutes", "the WHO's 150 a week")
        Spacer(Modifier.height(6.dp))
        val side: @Composable (Modifier, Boolean) -> Unit = { m, end ->
            Column(m, horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
                T("/ $target", AirType.numL.copy(fontSize = 28.sp, lineHeight = 32.sp), color = air.text, maxLines = 1)
                Spacer(Modifier.height(4.dp))
                // round 4 P-72: one gap wording, the header's "N to go"
                TFit(if (done) "Target" else "To go", AirType.label, color = air.text2)
                Plate(if (done) Rl.BONE else Rl.YELLOW) {
                    if (done) T("Done", AirType.titleM, color = Rl.CARBON, maxLines = 1)
                    else T(Fmt.count((target - act.total).toLong()), AirType.numL.copy(fontSize = 28.sp, lineHeight = 34.sp), color = Rl.CARBON, maxLines = 1)
                }
            }
        }
        if (!rlBig) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Numeral("${act.total}", 96.dp, Modifier.weight(1f))
            side(Modifier.padding(bottom = 4.dp), true)
        } else { Numeral("${act.total}", 96.dp, Modifier.fillMaxWidth()); side(Modifier.fillMaxWidth(), false) }
        Spacer(Modifier.height(10.dp))
        SegBar(act.total / target.toFloat(), done, segs = 25, height = 14.dp)
        Spacer(Modifier.height(12.dp))
        // 6.0 row 4 (rule 3): the other two headline numbers, workouts and the last one; the counting rule said once, in bpm
        // from the zones in use (ActiveRule, row 2)
        val lw = all.maxByOrNull { it.start }
        val items = listOfNotNull<@Composable (Modifier) -> Unit>(
            // round 5 C-123: workouts are read for the last 30 days (HealthReader), so an older week's count is unknown, never 0
            { m ->
                val known = !from.isBefore(DayClock.today(LocalClock.current).minusDays(Insights.WORKOUT_DAYS - 1))
                Readout("Workouts", if (known) "${ws.size}" else "\u2013", m, sub = if (!known) "read for the last 30 days only" else if (ws.isEmpty()) "in these 7 days" else Fmt.dur(wMin) + " in all")
            },
            lw?.let { w ->
                { m ->
                    val name = w.title?.takeIf { it.isNotBlank() } ?: w.type.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
                    val wd = w.start.atZone(heartZone)
                    Readout("Last workout", rlDur(Duration.between(w.start, w.end).toMinutes().toInt()), m,
                        sub = name + " · " + Fmt.date(wd.toLocalDate(), day) + (w.avgHr?.let { " · average $it bpm" } ?: ""))
                }
            },
        )
        RlReadouts(items)
        s.zones?.let { z -> Spacer(Modifier.height(8.dp)); T(ActiveRule.words(z), AirType.secondary, color = air.text2) }
            ?: run { Spacer(Modifier.height(8.dp)); T("Moderate minutes count once, vigorous twice (the WHO's 150 a week). " + (if (s.age == null) "Set your age for the heart rates." else "The heart rates need a resting rate from your band."), AirType.secondary, color = air.text2) }
    }
}

// ---------------------------------------------------------------- the last route

@Composable
private fun RlLastRoute(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val day = heartToday(s)
    val p = Perm.LOCATION.takeIf { PermLogic.applies(it, s.setup.snap.sdk) && !PermLogic.on(it, s.setup.snap) }
    if (p != null) { PitNotice("Record a route", PermNeeds.line(p) + " to record your walks, runs and rides.", CardAction("Turn on") { a.setup(SetupCmd.TurnOn(p)) }); return }
    if (s.recording && !s.past) {
        val st = s.trackStats
        RlBlock("Recording now, ${TrackMath.clock(s.recordS)}" + (st?.let { ", ${Fmt.dist(it.distanceM)}" } ?: "") + ". Opens Record a route.", { nav.open("record") }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Plate(Rl.RED_PLATE) { T("Recording", AirType.titleS, color = Rl.BONE, maxLines = 1) }
                Spacer(Modifier.width(12.dp))
                T(TrackMath.clock(s.recordS), AirType.numL, color = air.text, maxLines = 1)
            }
            st?.let { Spacer(Modifier.height(6.dp)); T(Fmt.dist(it.distanceM), AirType.numL.copy(fontSize = 30.sp, lineHeight = 34.sp), color = air.text, maxLines = 1) }
            Spacer(Modifier.height(10.dp))
            FilledButton("Stop recording") { a.toggleRecord() }
        }
        return
    }
    val list = if (s.past) s.sessions.filter { Instant.ofEpochMilli(it.start).atZone(heartZone).toLocalDate() == day } else s.sessions
    val last = list.maxByOrNull { it.start }
    if (last == null) {
        if (s.past) return
        PitNotice("No routes yet", "Record one before a walk, run or ride: time, distance, pace and your heart on the map.", CardAction("Start recording") { a.toggleRecord() })
        return
    }
    val start = Instant.ofEpochMilli(last.start).atZone(heartZone)
    val secs = (last.end - last.start) / 1000
    // pace and the map only from the route on the map (its own numbers); else time and distance from the list
    val st = s.trackStats?.takeIf { s.shownSession == last.start }
    val pts = s.track.takeIf { s.shownSession == last.start && !s.recording && it.size >= 2 }
    val pace = st?.takeIf { it.distanceM > 50 && it.movingS > 0 }?.let { Fmt.pace(it.movingS * 1000.0 / it.distanceM) }
    val km = Fmt.dist(last.metres)
    val talk = "Last route, ${Fmt.date(start.toLocalDate(), day)} at ${Fmt.clock(start.toLocalTime())}: ${Fmt.durS(secs).replace(' ', ' ')}, $km" + (pace?.let { ", pace $it" } ?: "") + ". Opens Record a route."
    RlBlock(talk, { a.pickSession(last.start); nav.open("record") }, Modifier.slamIn(150), speck = true) {
        RlTitle(if (s.past) "Route that day" else "Last route", "${Fmt.date(start.toLocalDate(), day)} · ${Fmt.clock(start.toLocalTime())}")
        Spacer(Modifier.height(10.dp))
        val nums: @Composable (Modifier) -> Unit = { m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // 6.0 C-71 / P-42: time in all, and the moving time the pace is worked out over
                Readout("Time", TrackMath.clock(secs), Modifier.fillMaxWidth(), sub = st?.takeIf { pace != null }?.let { "moving ${TrackMath.clock(it.movingS)}" })
                Readout("Distance", km, Modifier.fillMaxWidth())
                pace?.let { Readout("Pace", it, Modifier.fillMaxWidth(), sub = "while moving") }
            }
        }
        if (pts != null && !rlBig) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RouteThumb(pts, Modifier.size(150.dp))
            Spacer(Modifier.width(16.dp))
            nums(Modifier.weight(1f))
        } else {
            if (pts != null) { RouteThumb(pts, Modifier.fillMaxWidth().height(180.dp)); Spacer(Modifier.height(10.dp)) }
            nums(Modifier.fillMaxWidth())
        }
    }
}

/** The route's shape on carbon (north up, its own scale): the line BONE, the start YELLOW, the end RED. */
@Composable
private fun RouteThumb(pts: List<Pt>, modifier: Modifier) {
    Canvas(modifier.clip(RlShape.md).background(Rl.CARBON).clearAndSetSemantics { }) {
        val la0 = pts.minOf { it.lat }; val la1 = pts.maxOf { it.lat }
        val k = cos(Math.toRadians((la0 + la1) / 2))
        val xs = pts.map { it.lon * k }; val ys = pts.map { it.lat }
        val x0 = xs.min(); val x1 = xs.max(); val y0 = ys.min(); val y1 = ys.max()
        val pad = 12f * density
        val sc = min((size.width - 2 * pad) / max(1e-9, x1 - x0), (size.height - 2 * pad) / max(1e-9, y1 - y0)).toFloat()
        val ox = (size.width - (x1 - x0).toFloat() * sc) / 2f; val oy = (size.height - (y1 - y0).toFloat() * sc) / 2f
        fun at(i: Int) = Offset(ox + (xs[i] - x0).toFloat() * sc, oy + (y1 - ys[i]).toFloat() * sc)
        val p = Path().apply { moveTo(at(0).x, at(0).y); for (i in 1 until pts.size) lineTo(at(i).x, at(i).y) }
        drawPath(p, Rl.BONE, style = Stroke(3f * density, join = StrokeJoin.Round, cap = StrokeCap.Round))
        val e = 9f * density
        drawRect(Rl.YELLOW, at(0) - Offset(e / 2, e / 2), Size(e, e))
        drawRect(Rl.RED, at(pts.lastIndex) - Offset(e / 2, e / 2), Size(e, e))
    }
}

// ---------------------------------------------------------------- PERSONAL BESTS (the records that exist)

// ---------------------------------------------------------------- the rest of the Activity cards, one row each

/** 6.0 C-71 / P-42: a route's time in words; the pace is over the moving time, so that time stands beside it (pure; R60_7Test). */
internal object RouteWords {
    /** "39:59 · moving 37:41 at 6:23 /km", or the time alone with no pace. */
    fun line(secs: Long, movingS: Long?, pace: String?): String =
        TrackMath.clock(secs) + if (pace != null && movingS != null) " · moving ${TrackMath.clock(movingS)} at $pace" else ""
}
