package app.small.airlive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MonitorWeight
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * 5.0 REDLINE TODAY, the race-day board, made to motivate (a look that pulls, motion and useful numbers):
 * every number here is one the app already works out (today's band totals, the day's goals, F12's forecast, the X11
 * usual by this time of day, the step-goal streak, the hours moved, the still timer, last night, readiness, the day's
 * heart and steps by the minute). Each block opens the screen its CLEAR card opens.
 */

/** The pace sums the board shows (pure; RedlinePaceTest). */
internal object RlPace {
    /**
     * The end of the hour (1..24, 24 = midnight; 5.2 V10: hours from the date's midnight, up to 28 when the day ends at 04:00)
     * by which today's steps reach [goal] at this pace: F12's forecast, the steps so far plus each hour still to come at your
     * usual steps for that hour, read hour by hour. Null when the goal is already reached or the forecast does not reach it
     * by the day's end.
     */
    fun goalBy(fc: Forecast, goal: Int): Int? {
        if (goal <= 0 || fc.soFar >= goal || fc.projected < goal || fc.proj.size < 24 || fc.actual.isEmpty()) return null
        val last = fc.proj.size - 1
        val nowH = (fc.actual.size - 1).coerceIn(0, last)
        // the rest of this hour at its usual: what the forecast adds before the hours to come
        val rest = fc.projected - fc.soFar - (fc.proj[last] - fc.proj[nowH])
        for (h in nowH..last) if (fc.soFar + rest + fc.proj[h] - fc.proj[nowH] >= goal) return h + 1
        return last + 1
    }

    /** The minute of the day (end of its 10-minute block) the band's steps passed [goal], or null. */
    fun crossedAt(bins: List<Int>, goal: Int): Int? {
        if (goal <= 0) return null
        var c = 0
        bins.forEachIndexed { i, v -> c += v; if (c >= goal) return (i + 1) * BandHistory.BIN_MIN }
        return null
    }

    /** A gap for the pit board: "−716" (the minus sign, thousands separated). */
    fun gap(v: Double, dec: Int = 0): String = "−" + if (dec == 0) Fmt.count(v) else Fmt.num(v, dec)

    /**
     * 6.0 C-55 / P-32: a number so far today against your usual by this time (no target): "+240", "Even" or "−716", each side
     * rounded the way it is shown before the two are taken apart (so the gap matches the numbers beside it); second = not behind.
     */
    fun vsUsual(k: CatchKind, v: Double, usual: Double): Pair<String, Boolean> {
        val dec = if (k == CatchKind.DIST) 1 else 0
        val f = Math.pow(10.0, dec.toDouble())
        val d = (Math.round(v * f) - Math.round(usual * f)) / f
        return when {
            d == 0.0 || k.level(d) -> "Even" to true
            d > 0 -> "+" + (if (dec == 0) Fmt.count(d) else Fmt.num(d, dec)) to true
            else -> gap(-d, dec) to false
        }
    }

    /** The spoken form of [vsUsual]'s gap. */
    fun vsTalk(g: String): String = when {
        g == "Even" -> "even with it"
        g.startsWith("+") -> g.removePrefix("+") + " ahead"
        else -> g.removePrefix("−") + " behind"
    }
}

/**
 * The finish flag waves once a day: the day it last waved is kept in the settings ([KEY], survives a restart); [waved]
 * holds it for this run until the setting comes back from the engine.
 */
internal object RlFlags {
    const val KEY = "rl.flag.steps"
    val waved = HashSet<String>()
}

@Composable
internal fun RlTodayTab(s: UiState) {
    val day = heartToday(s)
    val clock = LocalClock.current
    // 6.0 row 4 (rule 2): the exact window the numbers cover, from the day's start (DayClock) to now, and the band's newest
    // synced steps ("SUN 6 DEC · 00:00 TO 19:30 · BAND SYNCED 19:21"); a past day: its date, the whole day
    val from = Fmt.clock(DayClock.startOf(day, clock.zone).atZone(clock.zone).toLocalTime())
    // round 4 C-100: a sync on another day carries its day ("Thu 23:50"), never a bare time that reads as later than now
    val synced = HcFresh.day(s, day, clock.zone)?.let { it.stepsNewest ?: it.newest }?.let { " · band synced " + HcFresh.at(it, day, clock.zone) } ?: ""
    // round 4 P-71: one window phrase for a past day, the banner's
    // round 6 C-150: a switched-off or empty MOVE names no window and no sync time over "No steps yet"
    val bar = when {
        s.past -> heartDate(day) + " · as it stood that evening"
        needs("steps", s) != null -> Fmt.date(day, day) + " · your steps come through Health Connect"
        s.insight != null && StepsNow.steps(s, day, clock.zone) == null -> Fmt.date(day, day) + " · no steps yet"
        else -> Fmt.date(day, day) + " · $from to " + Fmt.clock(java.time.LocalTime.now(clock)) + synced
    }
    TabScreen(0, s, "", null, bar = bar) { RlToday(s) }
}

@Composable
private fun ColumnScope.RlToday(s: UiState) {
    // 6.0 row 4: MOVE, one subject (your steps and moving), built like the Sleep page. The live heart chip, last night and
    // readiness belong to HEART and SLEEP; the NOW moments and the 24 h strip moved to TOOLS under the gear; the
    // Everything dashboard, the Today cards list, pins and Today layout left the navigation (the code stays)
    RlStepsHero(s)
    RlStepsWeek(s)
    RlMoveAsks(s)
    RlDeeper(
        listOfNotNull(
            RlDeep("Steps today", "Hour by hour against your usual day", Icons.AutoMirrored.Rounded.DirectionsWalk, "steps"),
            RlDeep("Hours moved and Move reminder", "Your waking hours, the still alert", Icons.Rounded.Timer, "move"),
            RlDeep("Hourly circuit", "Two minutes each hour", Icons.Rounded.FitnessCenter, "circuit"),
            RlDeep("Energy", "Calories burned today and today's gap", Icons.Rounded.LocalFireDepartment, "calories"), // round 5 C-125: the page has no hourly view
            // round 4 P-59: the eating and fasting page lost its only link when the Activity rows left
            RlDeep("Eating and fasting", "First and last bite, the fasting clock", Icons.Rounded.Restaurant, "eating"),
            RlDeep("Weight", "Weigh-ins and the trend", Icons.Rounded.MonitorWeight, "weight"),
        ),
    )
}

/** TOOLS (6.0 row 4): the NOW moments that left MOVE (the moment slot, as it was under the steps hero). */
@Composable
internal fun RlNowTools(s: UiState) = RlMomentSlot(s)

/** MOVE's ONE chart (rule 4): steps, the last 7 finished days against your goal, today apart as "so far" (RlWeek). */
@Composable
private fun RlStepsWeek(s: UiState) {
    if (needs("steps", s) != null) return
    val nav = LocalNav.current
    val day = heartToday(s)
    val goal = shownStepGoal(s)
    val zone = LocalClock.current.zone
    val today = if (s.past) null else StepsNow.steps(s, day, zone)?.toInt()
    // today's count is the hero's (StepsNow), never an older merge; the finished days keep the 5.1.2 merge
    // round 5 C-123: a past day on view keeps its phone steps (only the open day takes StepsNow's count)
    val w = RlWeek.of(s.insight?.year.orEmpty(), day, today, if (s.past) s.phoneDays else s.phoneDays - day, open = !s.past)
    val avg = w.average ?: return
    if (w.counted < 2) return
    val goalOf = stepGoalOf(s)
    val goals = w.days.associate { (d, _) -> d to goalOf(d) }
    // round 4 C-64: a tagged day (sick, travel, rest) pauses its goal, as the streak does: neither a miss nor a hit
    val tags = s.out.tags.tags
    val paused = w.days.map { it.first }.filter { DayTags.goalPause(it, tags) != null }.toSet()
    val (met, judged) = w.goalMet({ goals[it] ?: goal }, paused)
    val pausedWords = DayTags.countWords(paused, tags)?.let { " · $it paused" } ?: ""
    val now = w.today?.second
    // round 4 P-71: a past day on view is lit on its board, as HEART lights it
    val laps = w.days.map { (d, v) -> Lap(Fmt.weekday(d), v?.toDouble(), v?.let { rlShort(it) }, now = s.past && d == day, best = d == w.best, goal = goals[d]?.toDouble()) } +
        listOfNotNull(now?.let { Lap("Today", it.toDouble(), rlShort(it), now = true) })
    val talk = "Steps, the 7 days ${Fmt.date(w.first, day)} to ${Fmt.date(w.last, day)}: " +
        w.days.joinToString(", ") { (d, v) -> Fmt.weekday(d) + " " + (v?.let { Fmt.count(it.toLong()) } ?: "no steps") } +
        ". Average ${Fmt.count(avg.toLong())} a day, " + (if (goals.values.all { it == goal }) "your goal of ${Fmt.count(goal)}" else "each day's own goal") + " met on $met of $judged" + pausedWords +
        (now?.let { ". Today so far ${Fmt.count(it.toLong())}" } ?: "") + ". Opens Steps."
    RlBlock(talk.replace(' ', ' '), { nav.open("steps") }, Modifier.slamIn(90)) {
        RlTitle("7 days", "average ${Fmt.count(avg.toLong())} · goal met $met of $judged$pausedWords")
        Spacer(Modifier.height(10.dp))
        LapBoard(laps, goal.toDouble(), goalWords(goal, goals.values, "Your goal, ${Fmt.count(goal)} steps a day") + if (now != null) "; today, still going, is not in the average" else "") // round 4 P-69
    }
}

/** MOVE's two questions (rule 5): are you on a run of good days (the streak at the same goal), have you sat too long. */
@Composable
private fun RlMoveAsks(s: UiState) {
    val asks = ArrayList<RlAsk>()
    val rec = s.insight?.records
    // round 4 P-60: no streak from steps the page says it cannot count (Health Connect off)
    if (rec != null && rec.days > 0 && needs("steps", s) == null) {
        val best = rec.streak?.third ?: 0
        val v = if (rec.current == 1) "1 day" else "${rec.current} days"
        // 6.0 C-77: each day at its own week's goal; the goal is named only when the whole run had today's
        val line = (if (rec.oneGoal) "in a row at your goal of ${Fmt.count(rec.goal)}" else "in a row, each at its week's goal") + when {
            rec.current == 0 -> ""
            best > rec.current -> " · best $best"
            else -> " · your best"
        }
        asks += RlAsk("Are you on a run of good days?", "Streak", v, line, "records", "Streak $v $line. Opens Records.", Rl.YELLOW.takeIf { rec.current > 0 })
    }
    val b = s.burn
    val sn = b.stillNow
    if (!s.past && sn != null && sn.quiet == null && b.live == null) {
        val late = b.still.on && sn.stillMin >= b.still.minutes
        val line = when {
            late -> "time to move: 2 minutes of walking"
            b.still.on -> "the alert comes at ${Fmt.dur(b.still.minutes)}"
            else -> "Move reminder off"
        }
        asks += RlAsk("Have you sat too long?", "Still now", rlDur(sn.stillMin), line, "move", "Still now ${Fmt.dur(sn.stillMin)}, $line. Opens Move reminder.", if (late) Rl.RED_TEXT else null)
    }
    RlAsks(asks)
}

private val big: Boolean @Composable get() = LocalDensity.current.fontScale > 1.3f

// ---------------------------------------------------------------- STEPS: the giant numeral, the gap, the bar, the telemetry

@Composable
private fun RlStepsHero(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val today = heartToday(s)
    val zone = LocalClock.current.zone
    // 6.0 C-53 (a): a read made on an earlier day never stands as today's (HcFresh.day)
    val h = HcFresh.day(s, today, zone)
    val goal = shownStepGoal(s)
    val need = needs("steps", s)
    // 5.1.2 A: the band's steps, then the phone's after the band's newest sync (labelled under the board); 6.0 C-53 (c): never
    // a merge made from an older band count than this read's
    val merged = HcFresh.merged(h, s.phoneDays[today])
    // 6.0 row 2 (C-56): the one steps number (StepsNow.steps), the same every block and screen reads
    val steps = StepsNow.steps(s, today, zone)
    val pause = DayTags.goalPause(today, s.out.tags.tags)
    // 6.0 C-53: no read today yet (the first read running, an older read, or a failed one): said, with Try again after a failure
    val wait = if (!s.past && h == null) HcFresh.wait(s.hc, s.history, today, zone) else null
    Column(Modifier.fillMaxWidth().slamIn(0)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("Steps", AirType.titleM, color = air.text, maxLines = 1)
            if (pause != null) { Spacer(Modifier.width(10.dp)); T(pause, AirType.label, Modifier.weight(1f), color = air.text2, maxLines = 4) }
        }
        when {
            need != null -> { Spacer(Modifier.height(8.dp)); PitNotice("Off", PermNeeds.line(need) + " to count your steps.", CardAction("Turn on") { a.setup(SetupCmd.TurnOn(need)) }) }
            steps == null && wait != null -> { Spacer(Modifier.height(8.dp)); PitNotice(wait.first, wait.second, if (s.hc == HcState.ERROR) CardAction("Try again") { a.refreshHistory() } else null) }
            steps == null && h == null && s.hcError != null -> { Spacer(Modifier.height(8.dp)); PitNotice("No data", "Couldn't read Health Connect. Your steps show here once it reads again.", CardAction("Try again") { a.refreshHistory() }) }
            // 6.0 C-68: a steps read that failed says so (with Try again), never "wear your band" over "steps not read"
            steps == null && !s.past && s.hcPartial?.kinds?.contains(Kind.STEPS) == true ->
                { Spacer(Modifier.height(8.dp)); PitNotice("Steps not read", "Health Connect didn't answer for your steps. Air Live asks again each minute while it is open, or tap Try again.", CardAction("Try again") { a.refreshHistory() }) }
            steps == null -> { Spacer(Modifier.height(8.dp)); PitNotice("No steps yet", "Wear your band; your steps show here after it syncs.", null) }
            else -> {
                StepsBoard(s, h, steps, goal, pause != null) { nav.open("steps") }
                merged?.let { ArWords.phone(it, zone) }?.let { Spacer(Modifier.height(4.dp)); T(it, AirType.secondary, color = air.text2, maxLines = 4) }
                // phone steps while today's band numbers are not read yet: say so under the count
                if (wait != null) {
                    Spacer(Modifier.height(4.dp))
                    // 6.0 C-53 (b): a failed read under phone steps has its Try again too
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        T(wait.first + " · " + wait.second, AirType.secondary, Modifier.weight(1f), color = air.text2, maxLines = 3)
                        if (s.hc == HcState.ERROR) TextButton("Try again") { a.refreshHistory() }
                    }
                }
            }
        }
        if (steps != null) RlReadLine(s, today, zone) // with no steps the notice above says it once
    }
}

/** 6.0 C-53 (b): under the board, when today's numbers show but the last read failed (or part of it): their time, and Try again. */
@Composable
private fun RlReadLine(s: UiState, today: LocalDate, zone: java.time.ZoneId) {
    if (s.past) return
    val line = HcFresh.line(s.hc, s.history, s.hcPartial, today, zone) ?: return
    val a = LocalActs.current
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        T(line, AirType.secondary, Modifier.weight(1f), color = air.text2, maxLines = 3)
        if (s.hc == HcState.ERROR) TextButton("Try again") { a.refreshHistory() }
    }
}

@Composable
private fun StepsBoard(s: UiState, h: BandDay?, steps: Long, goal: Int, paused: Boolean, open: () -> Unit) {
    val done = !paused && steps >= goal
    val gap = goal - steps
    val talk = "Steps ${Fmt.count(steps)}" + when {
        paused -> ", goal paused today"
        done -> ", goal of ${Fmt.count(goal)} done"
        else -> " of ${Fmt.count(goal)}, ${Fmt.count(gap)} to go"
    } + ". Opens Steps."
    val wave = remember { Animatable(0f) }
    val still = LocalStill.current || LocalPulseAt.current != null || LocalFxAt.current != null || Lite.on // round 5: no flag wave under auto-lite
    val acts = LocalActs.current
    val day = heartToday(s).toString()
    val wavedToday = s.out.pref(RlFlags.KEY) == day
    if (done && !s.past && !still && !wavedToday) LaunchedEffect(day) {
        if (RlFlags.waved.add(day)) {
            acts.out(OutCmd.Pref(RlFlags.KEY, day))
            wave.snapTo(0.001f); wave.animateTo(1f, tween(1400, easing = LinearEasing))
        }
    }
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open Steps", onClick = open)) {
        val side: @Composable (Modifier, Boolean) -> Unit = { m, end ->
            Column(m, horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
                if (!paused) {
                    T("/ ${Fmt.count(goal)}", AirType.numL.copy(fontSize = 30.sp, lineHeight = 34.sp), color = air.text, maxLines = 1)
                    Spacer(Modifier.height(6.dp))
                    TFit(if (done) "Target" else "Gap to target", AirType.label, color = air.text2)
                    Spacer(Modifier.height(2.dp))
                    Plate(if (done) Rl.BONE else Rl.YELLOW) {
                        if (done) T("Done", AirType.titleM, color = Rl.CARBON, maxLines = 1)
                        else T(RlPace.gap(gap.toDouble()), AirType.numL.copy(fontSize = 32.sp, lineHeight = 36.sp), color = Rl.CARBON, maxLines = 1)
                    }
                }
            }
        }
        if (!big) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Numeral(Fmt.count(steps), 156.dp, Modifier.weight(1f), talk = talk)
            Spacer(Modifier.width(8.dp))
            side(Modifier.padding(bottom = 6.dp), true)
        } else {
            Numeral(Fmt.count(steps), 156.dp, Modifier.fillMaxWidth(), talk = talk)
            Spacer(Modifier.height(6.dp))
            side(Modifier.fillMaxWidth(), false)
        }
        if (!paused) {
            Spacer(Modifier.height(12.dp))
            SegBar(steps.toFloat() / goal, done, segs = 25, height = 20.dp, wave = wave)
        }
        if (!s.past) {
            Spacer(Modifier.height(14.dp))
            Telemetry(s, h, steps, goal, done)
        }
    }
}

/** AT THIS PACE (F12), VS YOUR USUAL <weekday> (X11), STREAK (8,000+ steps in a row): the ones that have a value. */
@Composable
private fun Telemetry(s: UiState, h: BandDay?, steps: Long, goal: Int, done: Boolean) {
    val clock = LocalClock.current
    // 6.0 row 2 (C-56): the forecast starts from the hero's number (the phone's steps after the band's sync included)
    val fc = s.insight?.forecast?.let { StepsNow.forecast(it, steps, goal) } // round 6 C-129: its walk minutes too
    val items = ArrayList<@Composable (Modifier) -> Unit>()
    // at this pace: when the goal falls (F12's forecast) or where the day ends; done: when it was passed
    val crossed = if (done) h?.stepBins?.let { RlPace.crossedAt(it, goal) } else null
    val by = if (!done && fc != null) RlPace.goalBy(fc, goal) else null
    when {
        done && crossed != null -> items += { m -> Readout("Goal passed", Fmt.clock(crossed), m, sub = "today") }
        by != null -> items += { m -> Readout("At this pace", "~" + Fmt.clock((by * 60) % (24 * 60)).let { if (by == 24 && fc?.fromH == 0) "24:00" else it }, m, sub = "goal by then") }
        // 5.2 V10 (B11): the day ends at its end hour
        !done && fc != null -> items += { m -> Readout("At this pace", Fmt.count(fc.projected), m, color = Rl.RED_TEXT, sub = if (fc.fromH == 0) "by midnight, short of the goal" else "by ${Fmt.clock(fc.fromH * 60)}, short of the goal") }
    }
    // 6.0 row 4 (rule 3, P-40): MOVE's other two headline numbers. Distance: the band's, named, against your usual for this
    // weekday by the band's last sync (X11); one distance on the page (the trail and the last route are on WORKOUTS)
    val cu = s.out.catchUp.takeIf { it.ready && it.day == DayClock.today(clock) }
    val wd = Fmt.weekday(DayClock.today(clock))
    h?.distanceM?.let { m ->
        val km = m / 1000.0
        val u = cu?.row(CatchKind.DIST)?.takeIf { it.why == null }?.let { r -> r.usual?.takeIf { !it.thin && it.median > 0 }?.let { it.median to r.at } }
        items += { mo -> Readout("Distance", Fmt.num(km, 1) + " km", mo, sub = "from your band" + (u?.let { " · usual $wd by ${it.second?.let { a -> Fmt.clock(a) } ?: "now"}: ${Fmt.num(it.first, 1)} km" } ?: "")) }
    }
    // hours moved: of the waking hours so far (the Move reminder's hours), the ones still to come said apart (C-65, P-46)
    // 6.0 C-86: the one HoursMoved helper (the Move reminder page reads it too); the lived day's minutes, so a day end
    // after midnight keeps its whole day; the window named from the tiles themselves (C-65)
    // round 4 C-65: the hours spent asleep are left out (neither moved nor missed)
    val tl = s.burn.ins?.tiles?.tiles.orEmpty()
    val lived = DayClock.today(clock)
    HoursMoved.of(tl, HoursMoved.nowMin(clock), HoursMoved.asleepHours(lived, clock.zone, tl.map { it.hour }, HoursMoved.sleepsOf(s, lived, clock.zone)), s.burn.still)?.let { hm ->
        items += { mo -> Readout("Hours moved", hm.count(), mo, sub = hm.window()) }
    }
    if (items.isEmpty()) return
    Box(Modifier.fillMaxWidth().height(2.dp).background(air.divider))
    Spacer(Modifier.height(10.dp))
    if (!big) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEach { it(Modifier.weight(1f)) }
    } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { items.forEach { it(Modifier.fillMaxWidth()) } }
}

// ---------------------------------------------------------------- NOW: the moment slot (5.2 B1, U13)

/**
 * The cards with a time or an event on them, at their moment (MomentSlot: the CLEAR order for this moment without the
 * board's own blocks): the first [MomentSlot.MAX] that draw, under a "Now" title, then one row naming the rest that apply
 * now (it opens All Today cards). Draws nothing (and takes no room) when none applies. Each candidate is measured in
 * order and only the chosen ones are placed, so a card's own rule decides, as on CLEAR.
 */
/**
 * The moment slot's cards in their order, for the slot and its "N more for now" page. Round 6 C-139: REDLINE has no
 * screen that pins, orders or hides cards, so the 5.x pins, order and hidden set (CLEAR's Today layout) are not read
 * here: the moment's own order decides, and a card hidden in 5.x is never lost in Tools.
 */
private fun rlMomentIds(s: UiState, m: DayMoment): List<String> {
    val moments = !s.out.on(BoardKeys.U13_OFF)
    return MomentSlot.ids(TODAY_CARDS.map { it.first }, emptyList(), emptyList(), emptySet(), floorLeads(s), if (moments) Moments.leads(m) else emptyList())
}

/** Round 5 C-125: the Tools NOW slot when no card has anything to say (round 6 C-139: no pinned cards in REDLINE). */
const val RL_NOW_EMPTY = "Nothing needs you right now. Cards show here when they matter: a goal in reach, a workout just done, bedtime."

/** Round 5 P-51: "N more for now" opens this moment's cards (pinned ones kept), never the 5.x Today card list. */
const val RL_NOW_ROUTE = "rl-now"

@Composable
internal fun RlNowScreen(s: UiState) {
    val now = LocalClock.current.millis()
    val m = boardMoment(s, now)
    val ids = rlMomentIds(s, m)
    val ask = guessAsk(s) // round 6 P-97: the morning's ratings lead, as in the slot
    DetailScreen("Now", null) {
        Note((MomentSlot.label(m, !s.out.on(BoardKeys.U13_OFF)) ?: "Now") + ": every card for this moment.")
        Column(verticalArrangement = Arrangement.spacedBy(Space.cardGap)) {
            ask?.let { GuessCard(it, it.date) }
            ids.forEach { TodayCard(it, s) }
        }
    }
}

@Composable
private fun RlMomentSlot(s: UiState) {
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    val out = s.out
    val moments = !out.on(BoardKeys.U13_OFF)
    val m = boardMoment(s, now)
    val ids = rlMomentIds(s, m)
    val names = remember { TODAY_CARDS.toMap() }
    val label = MomentSlot.label(m, moments)
    // round 6 P-97 (U2): this morning's five ratings lead the slot until you rate or skip (readiness waits for them)
    val ask = guessAsk(s)
    SubcomposeLayout(Modifier.fillMaxWidth()) { c ->
        val gap = Space.cardGap.roundToPx()
        val loose = Constraints(minWidth = c.maxWidth, maxWidth = c.maxWidth)
        // every candidate measured in order; the ones that drew something, in that order
        val drawn = ArrayList<Pair<String, List<Placeable>>>()
        if (ask != null) drawn += "guess" to subcompose("guess") { GuessCard(ask, ask.date) }.map { it.measure(loose) }
        for (id in ids) {
            val ps = subcompose(id) { TodayCard(id, s) }.map { it.measure(loose) }
            if (ps.any { it.height > 0 }) drawn += id to ps
        }
        // round 5 C-125: nothing for this moment: the title and one line say so, never just the rows under it
        if (drawn.isEmpty()) {
            val empty = subcompose("empty") {
                Column {
                    RlTitle("Now", label)
                    Spacer(Modifier.height(6.dp))
                    T(RL_NOW_EMPTY, AirType.secondary, color = air.text2)
                }
            }.map { it.measure(loose) }
            val eh = gap + empty.sumOf { it.height }
            return@SubcomposeLayout layout(c.maxWidth, eh) { var y = gap; for (p in empty) { p.placeRelative(0, y); y += p.height } }
        }
        val shown = drawn.take(MomentSlot.MAX)
        val rest = drawn.drop(MomentSlot.MAX).map { names[it.first] ?: it.first }
        val head = subcompose("head") { RlTitle("Now", label) }.map { it.measure(loose) }
        val more = if (rest.isEmpty()) emptyList() else subcompose("more") {
            RowGroup {
                ListRow(
                    if (rest.size == 1) "1 more for now" else "${rest.size} more for now", rest.joinToString(" · "),
                    Icons.AutoMirrored.Rounded.ViewList, chevron = true,
                ) { nav.open(RL_NOW_ROUTE) } // round 5 P-51
            }
        }.map { it.measure(loose) }
        // the board's gap above the slot, the title, each card, the row
        val blocks = listOf(head) + shown.map { it.second } + listOfNotNull(more.takeIf { it.isNotEmpty() })
        val h = gap + blocks.sumOf { b -> b.sumOf { it.height } } + gap * (blocks.size - 1)
        layout(c.maxWidth, h) {
            var y = gap
            blocks.forEachIndexed { i, b ->
                if (i > 0) y += gap
                for (p in b) { p.placeRelative(0, y); y += p.height }
            }
        }
    }
}

// ---------------------------------------------------------------- 24 H: heart by the minute, steps per 10 min, sleep, workouts, now

@Composable
internal fun RlDayStrip(s: UiState) {
    // 6.0 C-53 (a): today's strip from a read made today only
    val h = HcFresh.day(s, heartToday(s), LocalClock.current.zone) ?: return
    val nav = LocalNav.current
    val day = heartToday(s)
    // today: the merged minutes the Heart graph draws (the band's live readings + Health Connect), so both show one series
    val merged = s.heartToday?.takeIf { !s.past && it.date == day && it.has() }?.perMinute()
    // 5.2 V10 (B12): the strip is the day you lived, from its start (DayClock): the merged minutes run from there, the band's
    // blocks and minutes from that day's midnight (so they start [off] minutes in); midnight set = 00:00 to 24:00 as before
    val zone = heartZone
    val off = DayClock.padOff(day, zone)
    val hrMin = h.hrMin.drop(off)
    val hrBins = h.hrBins.drop(off / BandHistory.BIN_MIN)
    val hr: List<Int?> = merged ?: hrMin.takeIf { l -> l.any { it != null && it > 0 } } ?: hrBins
    val perMin = merged != null || hr === hrMin
    val stepBins = h.stepBins.drop(off / BandHistory.BIN_MIN)
    if (hr.none { it != null && it > 0 } && stepBins.none { it > 0 }) return
    val clock = LocalClock.current
    val dayStart = DayClock.startOf(day, zone)
    val fromMin = dayStart.atZone(zone).let { it.hour * 60 + it.minute }
    fun minAt(t: Instant): Float = ((t.toEpochMilli() - dayStart.toEpochMilli()) / 60_000f).coerceIn(0f, 1440f)
    val nowMin = if (s.past) null else minAt(Instant.now(clock))
    val upTo = nowMin ?: 1440f
    val sleep = if (h.sleepStart != null && h.sleepEnd != null) minAt(h.sleepStart) to minAt(h.sleepEnd) else null
    val works = h.workouts.filter { DayClock.dayOf(it.start, zone) == day }
    // the range and the title count only what the strip draws (nothing after now)
    // 6.0 C-75: each sample at its own minutes (1 or 10), never stretched over 24 h when the list is short (a cold start)
    val hrStep = if (perMin) 1f else BandHistory.BIN_MIN.toFloat()
    val vals = hr.filterIndexed { i, v -> v != null && v > 0 && i * hrStep < upTo }.filterNotNull()
    val lo = vals.minOrNull()
    val hi = vals.maxOrNull()
    val (ya, yb) = if (lo != null && hi != null) HomeAxis.range(lo.toFloat(), hi.toFloat()) else 40 to 120
    val tm = rememberTextMeasurer()
    val lab = AirType.label.copy(fontSize = 13.sp, lineHeight = 16.sp)
    val c = air
    val talk = (if (s.past) Fmt.date(day, LocalDate.now(clock)) else "Today") + " in 24 hours: heart rate" + (if (lo != null) " $lo to $hi bpm" else " not read") + ", steps per 10 minutes" +
        (sleep?.let { ", asleep ${Fmt.clock(fromMin + it.first.roundToInt())} to ${Fmt.clock(fromMin + it.second.roundToInt())}" } ?: "") +
        works.joinToString("") { ", ${it.title ?: it.type} at ${heartClock(it.start)}" } + ". Opens Heart graph."
    Column(
        Modifier.fillMaxWidth().clip(RlShape.card).background(air.surface).speck().clickable(role = Role.Button) { nav.open("heartgraph") }
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp).clearAndSetSemantics { contentDescription = talk },
    ) {
        RlTitle("24 h", if (lo != null) "Heart rate $lo–$hi bpm" + if (perMin) "" else " (10-min average)" else "Steps per 10 min")
        Spacer(Modifier.height(10.dp))
        Canvas(Modifier.fillMaxWidth().height(170.dp)) {
            val w = size.width
            val hh = size.height
            val stepH = hh * 0.22f
            // chart words at most 1.3x (like the axes); two label rows over the plot: now, then the workouts and sleep
            val flat = androidx.compose.ui.unit.Density(density, kotlin.math.min(fontScale, 1.3f))
            val rowH = tm.measure("NOW", lab, density = flat).size.height.toFloat()
            val row2 = rowH + 4f * density
            val top = row2 + rowH + 6f * density
            val hrBottom = hh - stepH - 6f * density
            fun x(m: Float) = m / 1440f * w
            fun y(v: Int) = hrBottom - (v - ya).toFloat() / (yb - ya) * (hrBottom - top)
            // sleep: hatched
            sleep?.let { (a, b) ->
                if (b > a) {
                    val x0 = x(a); val x1 = x(b)
                    drawRect(Rl.TRACE.copy(alpha = 0.55f), Offset(x0, 0f), Size(x1 - x0, hh))
                    clipRect(x0, 0f, x1, hh) {
                        var k = -hh
                        while (k < x1 - x0 + hh) { drawLine(Rl.TRACE, Offset(x0 + k, hh), Offset(x0 + k + hh, 0f), 2f * density); k += 9f * density }
                    }
                    val l = tm.measure("SLEEP", lab, density = flat)
                    if (l.size.width < x1 - x0 - 8f * density) drawText(l, c.text2, Offset(x0 + 4f * density, row2))
                }
            }
            // steps per 10 minutes along the bottom
            val sMax = stepBins.filterIndexed { i, _ -> i * 10f < upTo }.maxOrNull()?.coerceAtLeast(1) ?: 1
            val bw = w / 144f
            stepBins.forEachIndexed { i, v ->
                if (v <= 0 || i * 10f >= upTo) return@forEachIndexed
                val bh = v.toFloat() / sMax * stepH
                drawRect(Rl.DIM2, Offset(i * bw + bw * 0.15f, hh - bh), Size(bw * 0.7f, bh))
            }
            // heart rate: one line, gaps where there was no reading
            val n = hr.size
            if (n > 0) {
                val step = hrStep
                val p = Path()
                var pen = false
                hr.forEachIndexed { i, v ->
                    if (v == null || v <= 0 || i * step >= upTo) { pen = false; return@forEachIndexed }
                    val px = x(i * step + step / 2f); val py = y(v)
                    if (!pen) p.moveTo(px, py) else p.lineTo(px, py)
                    pen = true
                }
                drawPath(p, Rl.BONE, style = Stroke(if (perMin) 1.6f * density else 2.4f * density, join = StrokeJoin.Round, cap = StrokeCap.Round))
            }
            // workouts: a red pole and flag with its name and time beside it
            for (wk in works) {
                val x0 = x(minAt(wk.start))
                val x1 = max(x(minAt(wk.end)), x0 + 3f * density)
                drawRect(Rl.RED.copy(alpha = 0.35f), Offset(x0, top), Size(x1 - x0, hrBottom - top))
                drawPath(Path().apply { moveTo(x0 + 3f * density, row2); lineTo(x0 + 15f * density, row2 + 5f * density); lineTo(x0 + 3f * density, row2 + 10f * density); close() }, Rl.RED)
                drawRect(Rl.RED, Offset(x0, row2), Size(3f * density, hh - row2))
                val l = tm.measure(((wk.title ?: wk.type).take(14) + " " + heartClock(wk.start)).uppercase(), lab, density = flat)
                val lx = if (x0 + 18f * density + l.size.width < w) x0 + 18f * density else x0 - 6f * density - l.size.width
                drawText(l, c.text, Offset(lx.coerceAtLeast(0f), row2))
            }
            // now: a yellow line and plate
            nowMin?.let { m ->
                val nx = x(m)
                drawRect(Rl.YELLOW, Offset(nx - 1f * density, 0f), Size(2f * density, hh))
                val l = tm.measure("NOW " + Fmt.clock(fromMin + m.roundToInt()), lab, density = flat)
                val pw = l.size.width + 12f * density
                val px = (nx - pw).coerceAtLeast(0f)
                drawPath(lean(px, 0f, pw, l.size.height.toFloat() + 2f * density, 0.2f), Rl.YELLOW)
                drawText(l, Rl.CARBON, Offset(px + 6f * density, 1f * density))
            }
        }
        Spacer(Modifier.height(4.dp))
        // the hours from the day's start: 00 06 12 18 24 with midnight set, 04 10 16 22 04 with 04:00
        val h0 = fromMin / 60
        AxisRow(listOf(0f, 0.25f, 0.5f, 0.75f, 1f).mapIndexed { k, f -> f to if (h0 == 0 && k == 4) "24" else Fmt.clock((h0 + 6 * k) * 60).take(2) })
        Spacer(Modifier.height(6.dp))
        StripKey(sleep != null, works.isNotEmpty())
    }
}

/** The 24 h strip's key: every mark named, never colour alone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StripKey(sleep: Boolean, works: Boolean) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        @Composable fun Key(words: String, mark: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(18.dp, 10.dp), onDraw = mark)
            Spacer(Modifier.width(6.dp))
            T(words, AirType.secondary, color = air.text2, maxLines = 3)
        }
        Key("Heart rate") { drawLine(Rl.BONE, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2.5f * density) }
        Key("Steps per 10 min") { drawRect(Rl.DIM2, Offset(size.width * 0.3f, 0f), Size(size.width * 0.4f, size.height)) }
        if (sleep) Key("Sleep") { drawRect(Rl.TRACE, size = size) }
        if (works) Key("Workout") { drawRect(Rl.RED, size = Size(3f * density, size.height)) }
    }
}

@Suppress("unused")
private fun keep(m: Modifier) = m.graphicsLayer { }.padding(0.dp)
