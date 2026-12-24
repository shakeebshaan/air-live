@file:OptIn(ExperimentalLayoutApi::class)

package app.small.airlive

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MonitorWeight
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * 4.0 CLEAR, fork B: the Activity tab (IA.md 2: 10 cards in 4 sections) and its details (IA.md 3). Every number comes
 * from the band (Health Connect, the live link) or from this phone's own sensors and taps; the ones Air Live works out
 * itself carry "Worked out on this phone (i)". "Now" is LocalClock (renders fix it), never the real clock.
 */

val ACTIVITY_IDS = setOf("steps", "move", "circuit", "circuit-run", "workouts", "record", "places", "calories", "eating", "weight", "sensors")

/** The app's step goal (InsIn.goal) when the day's forecast has not been worked out yet. */

private val zone: ZoneId get() = ZoneId.systemDefault()
private fun hm(ms: Long): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime())
private fun hm(t: Instant): String = hm(t.toEpochMilli())
// 5.2 V10 (B12): every date on these screens is the day you lived (DayClock: midnight unless the day ends later), as the
// fat-loss day, the circuits and the move tiles count it; with midnight set these are the calendar day's, as before
private fun dateOf(ms: Long): LocalDate = DayClock.dayOfMs(ms, zone)
private fun startOf(d: LocalDate): Long = DayClock.startMs(d, zone)
private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }
private fun wrapMin(m: Int) = ((m % 1440) + 1440) % 1440
private const val EN = '–'

/** "Fmt.dist(5920.0)" = "5.9 km" split into the number and its unit for a ValueUnit. */
private fun split(v: String): Pair<String, String> = v.substringBefore(' ') to v.substringAfter(' ', "")

/** Minutes as a big value and its unit: "47" "min" + [tail], or "1 h 5 m" + [tail]. */
private fun durValue(min: Int, tail: String): Pair<String, String> =
    if (min < 60) "$min" to ("min" + if (tail.isEmpty()) "" else " $tail") else Fmt.dur(min) to tail

/** "Today", "Yesterday" or "Sat 5 Dec". */
private fun dayWord(d: LocalDate, today: LocalDate): String = when (d) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> Fmt.date(d, today)
}

/** A clock time, with its day when it is not today: "21:40" or "Mon 07:00". */
private fun whenWord(ms: Long, today: LocalDate): String = dateOf(ms).let { d -> if (d == today) hm(ms) else "${Fmt.weekday(d)} ${hm(ms)}" }

/** The first of [p] this phone still needs (only those that apply on its Android version). */
private fun miss(s: UiState, vararg p: Perm): Perm? = p.firstOrNull { PermLogic.applies(it, s.setup.snap.sdk) && !PermLogic.on(it, s.setup.snap) }

private fun workoutName(w: Workout) = w.title?.takeIf { it.isNotBlank() } ?: cap(w.type.lowercase().replace('_', ' '))

/** Ticks every 6 hours on a day chart of [n] slots with [perHour] slots an hour. */
private fun hourTicks(n: Int, perHour: Int, fromMin: Int = 0): List<Pair<Int, String>> =
    listOf(0, 6, 12, 18).map { it * perHour }.filter { it < n }.map { it to Fmt.clock(fromMin + it / perHour * 60) }

/** Ticks for a list of dates (passing today from the clock, not the real one). */
private fun dateTicks(dates: List<LocalDate>, today: LocalDate) = dayTicks(dates, today)

// ---------------------------------------------------------------- small blocks used across these screens

/** "Worked out on this phone (i)": the source line of a number Air Live computes; the (i) opens how. */
@Composable
private fun Computed(info: InfoText) {
    val nav = LocalNav.current
    Row(
        Modifier.heightIn(min = Space.target).clickable(onClickLabel = "How it is worked out", role = Role.Button) { nav.info(info) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Note("Worked out on this phone")
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Rounded.Info, "How it is worked out", Modifier.size(20.dp), tint = air.text2)
    }
}

/** Small label over a value, wrapping onto more lines at large text. */
@Composable
private fun Stats(items: List<Pair<String, String>>) {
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

/** Round 6 P-104: the band's climb, named by its source (Record a route names GPS height or the barometer). */
internal const val CLIMB_BAND = "Climbed, your band's floors"

/**
 * Round 6 P-104: when a GPS route climbed more than the band's floors counted all day ([band] m), the reason, so the whole
 * day never seems to climb less than one part of it; null otherwise (a barometer climb, or no band number).
 */
internal fun gpsWander(route: Double?, approx: Boolean, band: Double?): String? =
    if (route == null || band == null || !approx || route <= band) null
    else "GPS heights wander, so a route's climb reads high: your band's floors counted ${Fmt.num(band)} m for the whole day."

/** A row with − value + (minutes, hours, reps). */
@Composable
private fun StepRow(title: String, value: String, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        T(title, AirType.body, Modifier.weight(1f))
        IconTarget(Icons.Rounded.Remove, "Less: $title", air.accent, minus)
        T(value, AirType.bodyStrong, Modifier.widthIn(min = 56.dp), align = TextAlign.Center)
        IconTarget(Icons.Rounded.Add, "More: $title", air.accent, plus)
    }
}

/** A one-line text field (a number, a phone number). */
@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, phone: Boolean = false) {
    val c = air
    Column(modifier) {
        T(label, AirType.secondary, color = c.text2)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = label },
            textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = if (phone) KeyboardType.Phone else KeyboardType.Decimal),
        )
    }
}

/**
 * A section label between groups of cards: 24 dp above, 8 dp below (the tab's column adds 12 dp each side). Written here
 * because the kit's SectionLabel pads its bottom by 8 dp - 12 dp, a negative padding that throws.
 */
@Composable
private fun GroupLabel(text: String, first: Boolean = false) {
    T(
        text, AirType.titleS,
        Modifier.padding(top = if (first) 0.dp else 24.dp - Space.cardGap).layout { m, c ->
            val p = m.measure(c)
            val cut = (Space.cardGap - 8.dp).roundToPx()
            layout(p.width, (p.height - cut).coerceAtLeast(0)) { p.place(0, 0) }
        }.semantics { heading() },
        air.text2,
    )
}

@Composable
private fun SubTitle(text: String) {
    T(text, AirType.titleS, Modifier.padding(top = 16.dp, bottom = 8.dp))
}

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

// ---------------------------------------------------------------- the tab (IA.md 2 Activity)

@Composable
fun ActivityTab(s: UiState) {
    // 5.0: REDLINE's Activity is the lap board (RedlineActivity.kt); these cards stay one row away
    if (LookNow.redline) { RlActivityTab(s); return }
    val today = DayClock.today(LocalClock.current)
    val d = s.day
    val fc = StepsNow.forecastOf(s, heartToday(s), LocalClock.current.zone) // round 6 C-129: the one forecast
    // 5.1.2 A: the band's steps, then the phone's after the band's newest sync
    val steps = StepsNow.steps(s, heartToday(s), LocalClock.current.zone) // 6.0 C-56: the one steps number
    val head = when {
        steps == null -> "No steps from your band yet"
        fc != null && fc.projected > steps -> "${Fmt.count(steps)} steps, on pace for ${Fmt.count(fc.projected)}"
        else -> "${Fmt.count(steps)} steps"
    }
    val sub = listOfNotNull(
        s.hist.past?.date?.let { Fmt.date(it, today) } ?: "Today so far",
        d?.distanceM?.let { Fmt.dist(it) },
        d?.totalKcal?.let { Fmt.kcal(it) + " burned" },
    ).joinToString(" · ")
    TabScreen(2, s, head, sub) { ActivityCards(s) }
}

/** The Activity tab's cards (also REDLINE's "All Activity cards" screen). */
@Composable
internal fun ColumnScope.ActivityCards(s: UiState) {
        GroupLabel("Today", first = true)
        StepsCard(s)
        // 5.1.2 C: Auto record near the top (its state, today's routes and trail, why it did not record)
        if (!s.past && !LookNow.redline) AutoRecordBlock(s)
        if (!s.past) MoveCard(s)
        CircuitCard(s)
        CaloriesCard(s)
        GroupLabel("Workouts and routes")
        WorkoutsCard(s)
        RecordCard(s)
        TrailCard(s)
        GroupLabel("Food and weight")
        EatingCard(s)
        WeightCard(s)
        if (!s.past) {
            GroupLabel("Phone sensors")
            SensorsCard(s)
        }
}

@Composable
private fun StepsCard(s: UiState) {
    val nav = LocalNav.current
    val d = s.day
    val goal = s.insight?.forecast?.goal ?: stepGoal(s)
    // 5.1.2 A: the band's steps, then the phone's after the band's newest sync (labelled)
    val merged = s.phoneDays[heartToday(s)]
    val steps = StepsNow.steps(s, heartToday(s), LocalClock.current.zone) // 6.0 C-56: the one steps number
    val phone = merged?.let { ArWords.phone(it, java.time.ZoneId.systemDefault()) }
    val p = miss(s, Perm.HEALTH)
    val st = when {
        p != null -> CardState.Needs(p)
        d == null && s.hcError != null -> CardState.Error()
        d == null && s.hc == HcState.READING -> CardState.Loading
        steps == null -> CardState.Empty("Fills in when your band syncs today's steps to Health Connect.")
        else -> CardState.Normal
    }
    // 4.6 W2: a tagged day pauses the goal
    val pause = DayTags.goalPause(heartToday(s), s.out.tags.tags)
    SummaryCard(
        Icons.AutoMirrored.Rounded.DirectionsWalk, "Steps", steps?.let { Fmt.count(it) }, "steps",
        line = listOfNotNull(pause ?: "of ${Fmt.count(goal)}", phone ?: d?.distanceM?.let { Fmt.dist(it) }).joinToString(" · "),
        progress = if (pause != null) null else steps?.let { it.toFloat() / goal }, progressDone = pause == null && (steps ?: 0) >= goal,
        state = st, onClick = { nav.open("steps") },
    )
}

@Composable
private fun MoveCard(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val c = s.burn.still
    val n = s.burn.stillNow
    val tiles = s.burn.ins?.tiles
    val p = miss(s, Perm.NOTIFY, Perm.ACTIVITY)
    val st = when {
        p != null -> CardState.Needs(p)
        !c.on -> CardState.Off("Off · no nudge after sitting still")
        n == null -> CardState.Empty("Starts counting at the phone's next activity change.")
        else -> CardState.Normal
    }
    val (v, u) = n?.let { durValue(it.stillMin, "still") } ?: (null to "")
    val status = when {
        n == null -> null
        n.quiet != null -> Tone.NEUTRAL to "Quiet"
        n.stillMin >= c.minutes -> Tone.WATCH to "Time to move"
        else -> null
    }
    SummaryCard(
        Icons.Rounded.Timer, "Move reminder", v, u, status = status,
        // 6.0 C-86 / P-57: the one hours-moved number (HoursMoved), so far, as MOVE shows it
        line = listOfNotNull(n?.quiet?.let { "Quiet: ${it.why}" } ?: "Alert after ${c.minutes} min", tiles?.let { t -> val ck = LocalClock.current; val d = DayClock.today(ck); HoursMoved.of(t.tiles, HoursMoved.nowMin(ck), HoursMoved.asleepHours(d, ck.zone, t.tiles.map { it.hour }, HoursMoved.sleepsOf(s, d, ck.zone)), c)?.let { "${it.count()} hours moved so far" } }).joinToString(" · "),
        action = if (!c.on) CardAction("Turn on") { a.burn(BurnCmd.SetStill(c.copy(on = true))) } else null,
        state = st, onClick = { nav.open("move") },
    )
}

@Composable
private fun CircuitCard(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val today = DayClock.today(LocalClock.current)
    val b = s.burn
    val date = s.hist.past?.date ?: today
    val runs = b.runs.filter { dateOf(it.start) == date }
    val hours = max(1, b.plan.toH - b.plan.fromH)
    val l = b.live
    SummaryCard(
        Icons.Rounded.FitnessCenter, "Hourly circuit", "${runs.size}", "of $hours",
        status = if (l != null && !s.past) Tone.NEUTRAL to "Running" else null,
        line = if (l != null && !s.past) "Now: ${l.current?.name ?: "cooling down"} · ${min(l.index + 1, l.plan.items.size)} of ${l.plan.items.size}"
            else if (s.past) "done that day" else "done today",
        progress = runs.size.toFloat() / hours, progressDone = runs.size >= hours,
        action = when {
            s.past -> null
            l != null -> CardAction("Open circuit") { nav.open("circuit-run") }
            else -> CardAction("Start circuit") { a.burn(BurnCmd.Start); nav.open("circuit-run") }
        },
        onClick = { nav.open("circuit") },
    )
}

@Composable
private fun CaloriesCard(s: UiState) {
    val nav = LocalNav.current
    val d = s.day
    val p = miss(s, Perm.HEALTH)
    val eaten = if (s.past) null else s.burn.ins?.food?.today?.eaten
    val total = d?.totalKcal
    val st = when {
        p != null -> CardState.Needs(p)
        d == null && s.hc == HcState.READING -> CardState.Loading
        total == null -> CardState.Empty("Fills in when your band syncs today's calories to Health Connect.")
        else -> CardState.Normal
    }
    SummaryCard(
        Icons.Rounded.LocalFireDepartment, "Calories burned", total?.let { Fmt.count(it) }, "kcal",
        line = listOfNotNull(d?.activeKcal?.let { "${Fmt.count(it)} active" }, eaten?.let { "${Fmt.count(it)} eaten" }).joinToString(" · ").ifEmpty { null },
        state = st, onClick = { nav.open("calories") },
    )
}

/** Band workouts: the 30 days the insights hold, else the band day's 7. */
private fun workoutList(s: UiState): List<Workout> = s.insight?.workouts?.items?.map { it.w } ?: s.day?.workouts.orEmpty()

@Composable
private fun WorkoutsCard(s: UiState) {
    val nav = LocalNav.current
    val today = DayClock.today(LocalClock.current)
    val now = LocalClock.current.millis()
    val ref = s.hist.past?.date ?: today
    val monday = ref.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val all = workoutList(s)
    val week = all.filter { val d = dateOf(it.start.toEpochMilli()); !d.isBefore(monday) && !d.isAfter(ref) }
    val min = week.sumOf { Duration.between(it.start, it.end).toMinutes() }.toInt()
    val rec = s.insight?.recover?.let { r -> if (r.until.toEpochMilli() > now) "recovering until ${whenWord(r.until.toEpochMilli(), today)}" else "recovered" }
    val p = miss(s, Perm.HEALTH)
    val st = when {
        p != null -> CardState.Needs(p)
        all.isEmpty() -> CardState.Empty("Fills in when your band records a workout.")
        else -> CardState.Normal
    }
    SummaryCard(
        Icons.AutoMirrored.Rounded.DirectionsRun, "Workouts", "${week.size}", "this week",
        line = listOfNotNull(Fmt.dur(min), rec).joinToString(" · "),
        state = st, onClick = { nav.open("workouts") },
    )
}

@Composable
private fun RecordCard(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val today = DayClock.today(LocalClock.current)
    val p = miss(s, Perm.LOCATION)
    val past = s.hist.past?.date
    if (p != null) {
        SummaryCard(Icons.Rounded.Map, "Record a route", null, state = CardState.Needs(p), onClick = { nav.open("record") })
        return
    }
    if (past != null) {
        val that = s.sessions.filter { dateOf(it.start) == past }
        val m = that.sumOf { it.metres }
        SummaryCard(
            Icons.Rounded.Map, "Record a route", split(Fmt.dist(m)).first, split(Fmt.dist(m)).second,
            line = "${that.size} recorded that day",
            state = if (that.isEmpty()) CardState.Empty("No route recorded on this day.") else CardState.Normal, onClick = { nav.open("record") },
        )
        return
    }
    if (s.recording) {
        val st = s.trackStats
        SummaryCard(
            Icons.Rounded.Map, "Record a route", TrackMath.clock(s.recordS), "", status = Tone.NEUTRAL to "Recording",
            line = listOfNotNull(st?.let { Fmt.dist(it.distanceM) }, s.bpm?.takeIf { s.connected }?.let { Fmt.bpm(it) }).joinToString(" · ").ifEmpty { "Waiting for GPS" },
            action = CardAction("Stop recording") { a.toggleRecord() }, onClick = { nav.open("record") },
        )
        return
    }
    val last = s.sessions.maxByOrNull { it.start }
    SummaryCard(
        Icons.Rounded.Map, "Record a route", last?.let { split(Fmt.dist(it.metres)).first }, last?.let { split(Fmt.dist(it.metres)).second } ?: "",
        line = last?.let { "last, ${Fmt.date(dateOf(it.start), today)} · ${Fmt.durS((it.end - it.start) / 1000)}" } ?: "No recordings yet. Start one before a walk, run or ride.",
        action = CardAction("Start recording") { a.toggleRecord() }, onClick = { nav.open("record") },
    )
}

@Composable
private fun TrailCard(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val today = DayClock.today(LocalClock.current)
    val now = LocalClock.current.millis()
    val t = s.trail
    val date = s.hist.past?.date ?: today
    val d = t.day?.takeIf { it.date == date }
    val p = miss(s, Perm.LOCATION, Perm.LOCATION_ALWAYS)
    val st = when {
        p != null -> CardState.Needs(p)
        !t.cfg.on -> CardState.Off("Off · switch it on to draw every walk, ride and drive by itself")
        d == null || d.pts.size < 2 -> CardState.Empty(if (s.past) "No trail on this day." else "Draws itself the next time you walk, run, cycle or ride.")
        else -> CardState.Normal
    }
    val km = d?.let { split(Fmt.dist(it.totalKm * 1000)) }
    SummaryCard(
        Icons.Rounded.Explore, "Today's trail and places", km?.first, km?.second ?: "",
        status = if (t.cfg.pausedUntil > now) Tone.NEUTRAL to "Paused" else null,
        line = d?.let { "moved ${if (s.past) "that day" else "today"} · ${it.stops.size} stop" + if (it.stops.size == 1) "" else "s" },
        action = if (!t.cfg.on) CardAction("Turn on") { a.trail(TrailCmd.Toggle) } else null,
        state = st, onClick = { nav.open("places") },
    )
}

@Composable
private fun EatingCard(s: UiState) {
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    val f = s.burn.ins?.fasting
    val cfg = s.burn.fastCfg
    val window = "window ${Fmt.clock(cfg.open)}$EN${Fmt.clock(cfg.close)}"
    val past = s.hist.past?.date
    if (past != null) {
        val fast = f?.fasts?.filter { dateOf(it.second) == past }?.maxByOrNull { it.second - it.first }
        val (v, u) = fast?.let { durValue(((it.second - it.first) / 60_000).toInt(), "fasted") } ?: (null to "")
        SummaryCard(
            Icons.Rounded.Restaurant, "Eating and fasting", v, u, line = fast?.let { "first bite at ${hm(it.second)}" },
            state = if (fast == null) CardState.Empty("No fast logged that ended on this day.") else CardState.Normal, onClick = { nav.open("eating") },
        )
        return
    }
    val since = f?.since
    val open = f?.windowToday?.takeIf { it.second == null }
    when {
        since != null -> {
            val (v, u) = durValue(((now - since) / 60_000).toInt(), "fasted")
            SummaryCard(Icons.Rounded.Restaurant, "Eating and fasting", v, u, line = "since ${whenWord(since, DayClock.today(LocalClock.current))} · $window", onClick = { nav.open("eating") })
        }
        open != null -> {
            val (v, u) = durValue(((now - open.first) / 60_000).toInt(), "eating")
            SummaryCard(Icons.Rounded.Restaurant, "Eating and fasting", v, u, line = "first bite at ${hm(open.first)} · $window", onClick = { nav.open("eating") })
        }
        else -> SummaryCard(
            Icons.Rounded.Restaurant, "Eating and fasting", null,
            state = CardState.Empty("Tap First bite and Last bite in here and the fasting clock starts."), onClick = { nav.open("eating") },
        )
    }
}

@Composable
private fun WeightCard(s: UiState) {
    val nav = LocalNav.current
    val w = s.burn.ins?.weight
    val past = s.hist.past?.date
    val weighs = w?.weighs.orEmpty().filter { past == null || !it.date.isAfter(past) }
    val latest = if (past == null) w?.latest ?: weighs.lastOrNull()?.kg else weighs.lastOrNull()?.kg
    val p = miss(s, Perm.HEALTH)
    val st = when {
        latest == null && p != null -> CardState.Needs(p)
        latest == null -> CardState.Empty("Add a weigh-in, or log one in Google Health. The trend starts after 3.")
        else -> CardState.Normal
    }
    val rate = w?.perWeek?.takeIf { past == null && weighs.size >= 3 }
    val v = latest?.let { split(Fmt.kg(it)) }
    SummaryCard(
        Icons.Rounded.MonitorWeight, "Weight", v?.first, v?.second ?: "",
        line = rate?.let { "${Fmt.change(it, 1, "kg")} a week" } ?: "${weighs.size} weigh-in" + (if (weighs.size == 1) "" else "s") + if (weighs.size < 3) "; the trend starts after 3" else "",
        spark = w?.trend?.takeLast(14)?.map { it.second }?.takeIf { past == null },
        source = if (rate != null) "Worked out on this phone" else null,
        // 5.2 B7 (W6): the trend rests on the weigh-ins (Solid from 3, when it starts)
        basis = Bases.at("weight", maxOf(weighs.size, if (latest != null) 1 else 0)),
        state = st, onClick = { nav.open("weight") },
    )
}

@Composable
private fun SensorsCard(s: UiState) {
    val nav = LocalNav.current
    val p = miss(s, Perm.ACTIVITY)
    val doing = s.doing
    val st = when {
        p != null -> CardState.Needs(p)
        doing == null && s.spm == null -> CardState.Empty("Shows what the phone senses the next time it sees you move.")
        else -> CardState.Normal
    }
    SummaryCard(
        Icons.Rounded.Sensors, "Phone sensors", doing?.let { cap(it.label) } ?: "Moving", "",
        line = s.spm?.let { "$it steps a minute" } ?: "No steps this minute",
        state = st, onClick = { nav.open("sensors") },
    )
}

// ---------------------------------------------------------------- the details (IA.md 3 Activity)

@Composable
fun ActivityDetail(id: String, s: UiState) = when (id) {
    "steps" -> StepsScreen(s)
    "move" -> MoveScreen(s)
    "circuit" -> CircuitScreen(s)
    "circuit-run" -> CircuitRunScreen(s)
    "workouts" -> WorkoutsScreen(s)
    "record" -> RecordScreen(s)
    "places" -> TrailsScreen(s)
    "calories" -> CaloriesScreen(s)
    "eating" -> EatingScreen(s)
    "weight" -> WeightScreen(s)
    "sensors" -> SensorsScreen(s)
    else -> DetailScreen(id, null) {}
}

// ---------------------------------------------------------------- steps

@Composable
private fun StepsScreen(s: UiState) {
    val nav = LocalNav.current
    NumberDetail("steps", s, "Steps", above = { StepsAbove(s) }, below = {
        // round 7 P-119: the catch-up row moved up, under the top chart (StepsAbove)
        RowGroup { ListRow("Calories burned", "What the band counts you burned, by day", Icons.Rounded.LocalFireDepartment, chevron = true) { nav.open("calories") } }
    })
}

@Composable
private fun StepsAbove(s: UiState) {
    val clock = LocalClock.current
    val today = DayClock.today(clock) // 5.2 V10 (B11): the day you lived
    val now = clock.millis()
    val date = s.hist.past?.date ?: today
    // 6.0 C-53 (a): the day read for the date on screen (HcFresh), never yesterday's undated day before today's first read
    val d = HcFresh.day(s, date, clock.zone)
    val ins = s.insight
    val goal = ins?.forecast?.goal ?: stepGoal(s)
    // 6.0 row 2 (C-56): the one steps number the Today board shows (StepsNow.steps: band, then the phone after its sync)
    val steps = StepsNow.steps(s, date, clock.zone)
    val added = StepsNow.phoneAdded(steps, d?.steps)
    // 6.0 C-56: the forecast starts from that same number (MOVE's), so "so far" and "on pace" never disagree with the hero
    val fc = StepsNow.forecastOf(s, date, clock.zone, goal) // round 6 C-129: the one forecast, its walk minutes against this goal
    val c = air
    Section(if (s.past) Fmt.date(date, today) else "Today") {
        val p = miss(s, Perm.HEALTH)
        if (p != null) { NeedsBlock(p); return@Section }
        if (d == null || steps == null) { EmptyBlock("Fills in when your band syncs today's steps to Health Connect."); return@Section }
        ValueUnit(Fmt.count(steps), "steps")
        if (added > 0) Note("Band ${Fmt.count(d.steps ?: 0)} + phone ${Fmt.count(added)} after the band's last sync")
        Gap(8)
        // 4.6 W2: a tagged day pauses the goal
        val pause = DayTags.goalPause(date, s.out.tags.tags)
        if (pause != null) Note("$pause. The day is kept, but not counted against your goal of ${Fmt.count(goal)}.")
        else {
            ProgressBar(steps.toFloat() / goal, steps >= goal, GROW_STEPS)
            Gap(4)
            Note(if (steps >= goal) "Goal of ${Fmt.count(goal)} reached" else "${Fmt.count(goal - steps)} to go to ${Fmt.count(goal)}")
        }
        Gap(16)
        Stats(listOfNotNull(
            d.distanceM?.let { "Distance" to Fmt.dist(it) },
            d.floors?.let { "Floors" to Fmt.num(it) },
            d.elevationM?.let { CLIMB_BAND to "${Fmt.num(it)} m" }, // round 6 P-104: the source named
            d.exerciseMin?.let { "Band active time" to Fmt.dur(it) }, // 6.0 P-28: the band's own count, not Active minutes
            d.cadencePeak?.let { "Fastest steps" to "$it a minute" },
        ))
        if (fc != null) {
            Gap(16)
            val reach = fc.projected >= goal
            ToneLine(
                if (reach || pause != null) "On pace for ${Fmt.count(fc.projected)} by the end of the day"
                else "On pace for ${Fmt.count(fc.projected)}; about ${fc.walkMin} min of walking reaches ${Fmt.count(goal)}",
                if (pause != null) null else if (reach) Tone.GOOD else Tone.WATCH,
            )
            Gap()
            var sel by remember { mutableStateOf<Int?>(null) }
            // round 4 P-54: the line reads the same 10-minute blocks as the bars below and MOVE's "goal passed" (StepsNow.byHour)
            // round 5 P-75: "by HH:00" is drawn AT HH:00 (point 0 = the day's start, 0 steps), never under the hour before it;
            // and the line ends on the hero's number (StepsNow: the phone's steps after the band's sync included)
            // round 6 P-102: with the band's 10-minute blocks the line runs by 10 minutes, so its newest point is now (the block
            // now is in), never the end of the hour; the usual day's hours drawn straight between them
            val from10 = DayClock.padOff(date, clock.zone) / BandHistory.BIN_MIN
            val blocks = d?.stepBins.orEmpty().drop(from10)
            val per = 60 / BandHistory.BIN_MIN // round 7 C-173: the hourly fallback runs by 10 minutes too, its newest point at now
            val startMin = if (blocks.isNotEmpty()) from10 * BandHistory.BIN_MIN else fc.fromH * 60
            val soFar = if (blocks.isNotEmpty()) StepsNow.line10(blocks, blocks.size - 1, steps)
                else StepsNow.lineNow(StepsNow.byHour(d?.stepBins.orEmpty(), fc.actual.size, fc.actual), fc.fromH,
                    ((now - date.atStartOfDay(clock.zone).toInstant().toEpochMilli()) / 60_000L).toInt(), steps)
            val usualLine = StepsNow.spread(listOf(0.0) + (0 until 24).map { fc.proj.getOrNull(fc.fromH + it)?.toDouble() ?: 0.0 }, per)
            AirChart(
                ChartData(
                    // 5.2 V10 (B11): the day's 24 hours from its end hour (the forecast's hours count from the date's midnight)
                    ChartKind.LINE, soFar, (0..24 * per).map { "By ${Fmt.clock((startMin + it * 60 / per) % (24 * 60))}" },
                    hourTicks(24 * per + 1, per, startMin), "steps so far", { Fmt.count(it) },
                    "Steps so far by the hour against your usual day; on pace for ${Fmt.count(fc.projected)}.",
                    prev = usualLine, goal = goal.toDouble(), goalLabel = "Goal",
                ),
                sel, { sel = it },
            )
            ClearMapLegend(listOf(RouteInk(c.series, "Today"), RouteInk(c.seriesPrev, "Your usual day", dashed = true)))
            Computed(InfoText(
                "Where today's steps are heading if the rest of the day goes like your usual days.",
                "Your steps so far plus what your last ${fc.days} days added after this hour, on average. Now: ${Fmt.count(fc.soFar)} so far, ${Fmt.count(fc.projected)} by the end of the day.",
                "The band's steps by the minute, through Health Connect.",
                "It moves as the day goes on: a walk now changes it straight away.",
            ))
        }
    }
    // round 7 P-119: X11 to X13 (race your usual day, pace lines, the catch-up plan) right under the top chart, where its
    // ghost line ("Your usual day") is drawn, never at the foot of the page under Calories burned
    if (!s.past) {
        val nav = LocalNav.current
        Gap(8)
        RowGroup { ListRow(RlCatch.PACE_TITLE, RlCatch.PACE_SUB, Icons.Rounded.Speed, chevron = true) { nav.open(X414b.ROUTE + "catch") } }
    }
    Section("Steps every 10 minutes") {
        // 5.2 V10 (B12): the day you lived, from its end hour (the blocks count from that day's midnight, so the day's start is
        // block padOff / 10 and a block still reads as its clock time); midnight set = the blocks from 00:00 as before
        val from = DayClock.padOff(date, zone) / BandHistory.BIN_MIN
        val bins = d?.stepBins.orEmpty().drop(from)
        if (bins.isEmpty()) { EmptyBlock("Fills in when the band syncs today's steps."); return@Section }
        val n = 24 * 60 / BandHistory.BIN_MIN
        val top = bins.indices.maxByOrNull { bins[it] }?.takeIf { bins[it] > 0 }
        fun at(i: Int) = Fmt.clock((from + i) * BandHistory.BIN_MIN)
        var sel by remember { mutableStateOf<Int?>(null) }
        AirChart(
            ChartData(
                ChartKind.BARS, (0 until n).map { bins.getOrNull(it)?.toDouble() }, (0 until n).map { "${at(it)}$EN${at(it + 1)}" },
                hourTicks(n, 60 / BandHistory.BIN_MIN, from * BandHistory.BIN_MIN), "steps", { Fmt.count(it) },
                "Steps every 10 minutes" + (top?.let { ", most from ${at(it)}: ${Fmt.count(bins[it])}" } ?: "") + ".",
            ),
            sel, { sel = it },
        )
    }
    Section("Your day by activity") {
        val start = startOf(date)
        val end = if (s.past) startOf(date.plusDays(1)) else now
        // 5.2 V10 (B12): the band's minutes count from the day's midnight; the day starts padOff minutes in
        val hrMin = d?.hrMin.orEmpty().drop(DayClock.padOff(date, zone))
        val segs = remember(s.marks, start, end, hrMin) { DoingMath.segments(s.marks, start, end, hrMin) }
        if (segs.isEmpty()) {
            val p = miss(s, Perm.ACTIVITY)
            if (p != null) NeedsBlock(p) else EmptyBlock("Fills in once the phone sees you walk, ride or sit.")
            return@Section
        }
        val by = Doing.entries.mapNotNull { w ->
            val l = segs.filter { it.what == w }.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val ms = l.sumOf { it.to - it.from }
            val hr = l.filter { it.avgBpm != null }.let { h -> if (h.isEmpty()) null else h.sumOf { it.avgBpm!!.toLong() * (it.to - it.from) } / h.sumOf { it.to - it.from }.coerceAtLeast(1) }
            Triple(cap(w.label), hr?.let { "Heart ${Fmt.bpm(it)} on average" }, Fmt.dur((ms / 60_000).toInt()))
        }
        ValueRows(by)
        val moves = segs.filter { it.what != Doing.STILL && it.to - it.from >= 60_000 }.sortedByDescending { it.to - it.from }.take(5).sortedBy { it.from }
        if (moves.isNotEmpty()) {
            SubTitle("Longest times on the move")
            RowGroup {
                moves.forEachIndexed { i, g ->
                    if (i > 0) Divider()
                    ListRow("${hm(g.from)}$EN${hm(g.to)}", cap(g.what.label) + (g.avgBpm?.let { " · ${Fmt.bpm(it)}" } ?: ""), value = Fmt.dur(((g.to - g.from) / 60_000).toInt()))
                }
            }
        }
        Gap(8)
        Note("From Android's activity recognition on this phone; the heart rate is the band's synced minutes.")
    }
    RaceSection(s, ins, today)
    if (!s.past) Section("Since the band last synced") {
        val p = miss(s, Perm.ACTIVITY)
        if (p != null) { NeedsBlock(p); return@Section }
        if (!s.hasStepSensor) { Note("This phone has no step counter, so only the band's synced steps count."); return@Section }
        val g = s.phoneGap
        if (g == null) { EmptyBlock("Steps you take after the band's last sync show here, counted by this phone."); return@Section }
        val band = d?.steps ?: 0L
        // 6.0 C-97: "Together" is the steps number every page shows (StepsNow: MOVE's hero), so the phone's part is what that
        // number adds; the phone's own count waits here until it joins the day's merge
        val joined = StepsNow.phoneAdded(steps, d?.steps)
        val about = g.about && joined > 0
        ValueRows(listOfNotNull(
            Triple("The band's steps", d?.stepsNewest?.let { "Synced up to ${hm(it)}" }, Fmt.count(band)),
            Triple("This phone since then", when {
                joined == 0L && g.steps > 0 -> "From ${hm(g.since)}: ${Fmt.count(g.steps)} counted, added at the next minute's merge"
                g.about -> "From ${hm(g.since)}; about: the phone's readings around the sync are far apart"
                g.exact -> "From ${hm(g.since)}"
                else -> "From ${hm(g.since)}; the phone's count starts a little after the sync"
            }, (if (about) "about " else "") + Fmt.count(joined)),
            Triple("Together", "Band first, then phone: never counted twice; the number on MOVE", (if (about) "about " else "") + Fmt.count(steps ?: band)),
        ))
        s.spm?.let { Gap(8); Note("Walking now at $it steps a minute.") }
    }
    if (!s.past) PhoneVsBandSection(s)
    // 4.8 U6 goals that move, T6 weather and steps, T7 screen against steps, T8 steps with the screen on
    PriceStepsSections(s)
    // 4.10 T5 your usual walking speed (compact), T14 lift or stairs
    WalkSpeedSection(s, full = false)
    LiftStairsSection(s)
}

/** F34: today's running steps against yesterday's and your best day's (5.2 V10: from the day's start; its own block so a render can show it). */
@Composable
internal fun RaceSection(s: UiState, ins: Ins?, today: LocalDate) {
    val c = air
    val race = ins?.race
    if (race != null && race.today.isNotEmpty()) Section("Race yesterday and your best day") {
        var vs by remember { mutableIntStateOf(0) }
        ChoiceChips(listOf("Yesterday", "Your best day"), vs) { vs = it }
        Gap(8)
        val other = if (vs == 0) race.yesterday else race.best
        val at = race.today.lastIndex
        val gap = other.getOrNull(at)?.let { race.today[at] - it }
        val who = if (vs == 0) "yesterday" else "your best day"
        if (gap != null) ToneLine(
            when {
                gap > 0 -> "${Fmt.count(gap)} steps ahead of $who at this time"
                gap < 0 -> "${Fmt.count(-gap)} steps behind $who at this time"
                else -> "Level with $who at this time"
            },
            if (gap >= 0) Tone.GOOD else Tone.NEUTRAL,
        )
        Gap(8)
        val n = 24 * 60 / BandHistory.BIN_MIN
        var sel by remember { mutableStateOf<Int?>(null) }
        AirChart(
            ChartData(
                // 5.2 V10 (B11): from the day's end hour (the race counts every 10 minutes from the date's midnight)
                ChartKind.LINE, (0 until n).map { race.today.getOrNull(race.from + it)?.toDouble() }, (0 until n).map { "By ${Fmt.clock((race.from + it) * 10 + 10)}" },
                hourTicks(n, 6, race.from * 10), "steps so far", { Fmt.count(it) }, "Today's steps so far against $who, every 10 minutes.",
                prev = (0 until n).map { other.getOrNull(race.from + it)?.toDouble() },
            ),
            sel, { sel = it },
        )
        ClearMapLegend(listOf(RouteInk(c.series, if (s.past) "This day" else "Today"), RouteInk(c.seriesPrev, cap(who), dashed = true)))
        if (vs == 1) race.bestDate?.let { Note("Your best day of the last 30: ${Fmt.date(it, today)}") }
    }
}

// ---------------------------------------------------------------- move reminder

@Composable
private fun MoveScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val now = clock.millis()
    val today = DayClock.today(clock)
    val b = s.burn
    val c = b.still
    val n = b.stillNow
    val date = s.hist.past?.date ?: today
    DetailScreen("Move reminder", InfoText(
        "A nudge when you have sat still too long.",
        "Still means the phone has not moved and neither the phone nor the band counted steps. It stays quiet in a vehicle, while recording or doing a circuit, in Do Not Disturb, while asleep and in your quiet hours.",
        "Android's activity recognition, this phone's step counter and the band's synced steps.",
    )) {
        if (!s.past) Section("Still now") {
            val p = miss(s, Perm.NOTIFY, Perm.ACTIVITY)
            if (p != null) { NeedsBlock(p); return@Section }
            Panel {
                when {
                    !c.on -> T("Off: no nudge after sitting still.", AirType.body, color = air.text2)
                    n == null -> T("Starts counting at the phone's next activity change.", AirType.body, color = air.text2)
                    else -> {
                        val (v, u) = durValue(n.stillMin, "still")
                        ValueUnit(v, u)
                        Gap(8)
                        ProgressBar(n.stillMin.toFloat() / c.minutes)
                        Gap(8)
                        ToneLine(
                            n.quiet?.let { "Quiet now: ${it.why}" } ?: if (n.stillMin >= c.minutes) "Time to move: past your ${c.minutes} min" else "The alert comes at ${c.minutes} min",
                            if (n.quiet == null && n.stillMin >= c.minutes) Tone.WATCH else null,
                        )
                        n.nextAt?.let { Note("Next check at ${whenWord(it, today)}") }
                    }
                }
                if (c.snoozeUntil > now) Note("Snoozed until ${whenWord(c.snoozeUntil, today)}")
                Gap()
                if (b.live == null) FilledButton("Start circuit", Icons.Rounded.PlayArrow, Modifier.fillMaxWidth()) { a.burn(BurnCmd.Start); nav.open("circuit-run") }
                else FilledButton("Back to your circuit", Icons.Rounded.FitnessCenter, Modifier.fillMaxWidth()) { nav.open("circuit-run") }
                if (c.on) {
                    Gap(8)
                    if (c.snoozeUntil > now) OutlinedButton("Stop snoozing", modifier = Modifier.fillMaxWidth()) { a.burn(BurnCmd.SetStill(c.copy(snoozeUntil = 0))) }
                    else OutlinedButton("Snooze 1 hour", modifier = Modifier.fillMaxWidth()) { a.burn(BurnCmd.SetStill(c.copy(snoozeUntil = now + 3_600_000L))) }
                }
            }
            Gap(8)
            when (b.bgBand) {
                false -> {
                    Note("The band's steps are checked only while Air Live is open.")
                    TextButton("Check them with the app closed too") { a.burn(BurnCmd.AllowBandBackground) }
                }
                null -> Note("This phone's Health Connect cannot read with the app closed, so the phone's own signals decide then.")
                true -> Note("The band's steps are checked with the app closed too.")
            }
            if (miss(s, Perm.BATTERY) != null) { Gap(8); NeedsBlock(Perm.BATTERY) }
        }
        Section("Alert") {
            RowGroup {
                SwitchRow("Move reminder", if (c.on) "A buzz and a notification" else "Off", c.on) { a.burn(BurnCmd.SetStill(c.copy(on = it))) }
            }
            SubTitle("Alert after")
            Segmented(StillCfg.CHOICES.map { "$it min" }, StillCfg.CHOICES.indexOf(c.minutes)) { a.burn(BurnCmd.SetStill(c.copy(minutes = StillCfg.CHOICES[it]))) }
            SubTitle("Quiet hours")
            RowGroup {
                StepRow("From", Fmt.clock(c.offFrom), { a.burn(BurnCmd.SetStill(c.copy(offFrom = wrapMin(c.offFrom - 30)))) }, { a.burn(BurnCmd.SetStill(c.copy(offFrom = wrapMin(c.offFrom + 30)))) })
                Divider()
                StepRow("Until", Fmt.clock(c.offTo), { a.burn(BurnCmd.SetStill(c.copy(offTo = wrapMin(c.offTo - 30)))) }, { a.burn(BurnCmd.SetStill(c.copy(offTo = wrapMin(c.offTo + 30)))) })
            }
            Gap(8)
            Note("No nudges from ${Fmt.clock(c.offFrom)} to ${Fmt.clock(c.offTo)}. The notification has Snooze 15 min and Start circuit.")
        }
        // L2 (4.1): the band's buzz sits with the alert's own settings
        BuzzSection(s)
        Section(if (s.past) "Hours you moved, ${Fmt.date(date, today)}" else "Hours you moved") {
            val hours = if (s.past) pastTiles(s.day, c, b.runs, date) else b.ins?.tiles?.tiles.orEmpty()
            // 6.0 C-86 / P-57 / P-46: the one HoursMoved number (MOVE's), so far; hours still to come are drawn empty, never missed
            // round 4 C-65: hours spent asleep are left out
            val hm = HoursMoved.of(hours, if (s.past) null else HoursMoved.nowMin(clock), HoursMoved.asleepHours(date, clock.zone, hours.map { it.hour }, HoursMoved.sleepsOf(s, date, clock.zone)), c)
            if (hours.isEmpty() || hm == null) { EmptyBlock("Fills in when the band syncs today's steps."); return@Section }
            T("${hm.count()} waking hours moved", AirType.bodyStrong)
            T(hm.window().replaceFirstChar { it.uppercase() }, AirType.secondary, color = air.text2)
            Gap(8)
            var sel by remember { mutableStateOf<Int?>(null) }
            val good = air.good
            AirChart(
                ChartData(
                    ChartKind.BARS, hours.map { if (it.hour in hm.done) it.steps.toDouble() else null },
                    hours.map { "${Fmt.clock(it.hour * 60)}$EN${Fmt.clock(it.hour * 60 + 60)}" + (if (it.circuit) " · circuit" else "") + if (it.lit) " · moved" else if (it.hour !in hm.done) " · to come" else "" },
                    hours.indices.filter { it % 3 == 0 }.map { it to Fmt.clock(hours[it].hour * 60) }, "steps an hour", { Fmt.count(it) },
                    "Steps in each waking hour; ${hm.count()} hours moved so far" + (if (hm.toCome > 0) ", ${hm.toCome} to come." else "."),
                    // round 5 C-123: an hour over and not moved is drawn grey, so moved and unmoved never share a colour
                    goal = 250.0, goalLabel = "250", colors = hours.map { if (it.lit) good else air.text2 },
                ),
                sel, { sel = it },
            )
            ClearMapLegend(listOf(RouteInk(air.good, "Moved: 250 steps or a circuit"), RouteInk(air.series, "Under 250 steps")))
        }
        Section("Sitting blocks", sitInfo(b.ins?.sitting)) {
            val sit = if (s.past) null else b.ins?.sitting
            if (sit == null) EmptyBlock(if (s.past) "Sitting blocks are worked out for today; the last 7 days show below." else "Fills in when the band syncs today's minutes.")
            else if (sit.blocks.isEmpty()) EmptyBlock("No sitting block of 20 minutes or more today.")
            else {
                Stats(listOf("Longest" to (sit.longest?.let { Fmt.dur(it.len) } ?: "–"), "An hour or more" to "${sit.over60}", "In blocks" to Fmt.dur(sit.sitMin)))
                Gap()
                RowGroup {
                    sit.blocks.sortedByDescending { it.len }.take(5).sortedBy { it.from }.forEachIndexed { i, bl ->
                        if (i > 0) Divider()
                        ListRow("${Fmt.clock(bl.from)}$EN${Fmt.clock(bl.from + bl.len)}", value = Fmt.dur(bl.len))
                    }
                }
            }
            val days = b.ins?.sitDays.orEmpty()
            if (days.size >= 2) {
                SubTitle("Longest block, last ${days.size} days")
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.BARS, days.map { it.second.toDouble() }, days.map { Fmt.date(it.first, today) }, dateTicks(days.map { it.first }, today),
                        "minutes", { Fmt.dur(it.roundToInt()) }, "The longest sitting block of each of the last ${days.size} days.", goal = 60.0, goalLabel = "1 h",
                    ),
                    sel, { sel = it },
                )
            }
            Computed(sitInfo(sit))
        }
    }
}

private fun sitInfo(sit: Sitting?) = InfoText(
    "Stretches of the day you sat still.",
    "A minute counts as sitting when the band read a heart rate (worn) and counted under 10 steps, and you were not asleep or in a vehicle. Blocks of 20 minutes or more are kept." +
        (sit?.let { " Today: ${it.blocks.size} blocks, the longest ${it.longest?.let { b -> Fmt.dur(b.len) } ?: "none"}." } ?: ""),
    "The band's synced minutes and the phone's activity changes.",
    "Breaking a long sit every hour helps more than one long walk.",
)

/** L6 for a past day: steps in each waking hour from the band's 10-minute bins, lit with 250 steps or a circuit. */
private fun pastTiles(d: BandDay?, c: StillCfg, runs: List<CircuitRun>, date: LocalDate): List<HourTile> {
    val bins = d?.stepBins.orEmpty()
    if (bins.isEmpty()) return emptyList()
    val fromH = StillCfg.wakeFromH(c) // round 5 P-88: the Move page's hours, as BurnMath counts them
    val toH = StillCfg.wakeToH(c)
    val per = 60 / BandHistory.BIN_MIN
    val ch = runs.filter { dateOf(it.start) == date }.map { Instant.ofEpochMilli(it.start).atZone(zone).hour }.toSet()
    return (fromH until max(fromH + 1, toH)).map { h -> HourTile(h, (h * per until (h + 1) * per).sumOf { bins.getOrElse(it) { 0 } }, h in ch) }
}

// ---------------------------------------------------------------- hourly circuit

@Composable
private fun CircuitScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val today = DayClock.today(LocalClock.current)
    val b = s.burn
    val p = b.plan
    val date = s.hist.past?.date ?: today
    val runs = b.runs.filter { dateOf(it.start) == date }.sortedBy { it.start }
    val hours = max(1, p.toH - p.fromH)
    DetailScreen("Hourly circuit", null) {
        Section(if (s.past) Fmt.date(date, today) else "Today") {
            ValueUnit("${runs.size}", "of $hours circuits")
            Gap(8)
            ProgressBar(runs.size.toFloat() / hours, runs.size >= hours)
            Gap(8)
            Note(if (p.hourly) "Offered every hour from ${Fmt.clock(p.fromH * 60)} to ${Fmt.clock(p.toH * 60)}" else "Only when you start one")
            if (runs.isNotEmpty()) {
                Gap()
                RowGroup {
                    runs.forEachIndexed { i, r ->
                        if (i > 0) Divider()
                        ListRow(
                            hm(r.start), r.names.indices.joinToString(", ") { k -> "${r.reps.getOrElse(k) { 0 }} ${r.names[k].lowercase()}" },
                            pill = if (r.complete) Tone.GOOD to "Done" else Tone.NEUTRAL to "Part done",
                        )
                    }
                }
            }
            b.ins?.tiles?.repsToday?.takeIf { it.isNotEmpty() && !s.past }?.let { reps ->
                Gap()
                Stats(reps.entries.map { (k, v) -> k to Fmt.count(v) })
            }
            if (!s.past) {
                Gap(16)
                if (b.live == null) FilledButton("Start circuit", Icons.Rounded.PlayArrow, Modifier.fillMaxWidth()) { a.burn(BurnCmd.Start); nav.open("circuit-run") }
                else FilledButton("Back to your circuit", Icons.Rounded.FitnessCenter, Modifier.fillMaxWidth()) { nav.open("circuit-run") }
                if (p.hourly) miss(s, Perm.NOTIFY)?.let { Gap(); NeedsBlock(it) }
            }
        }
        Section("Your circuit") {
            fun set(q: Plan) = a.burn(BurnCmd.SetPlan(q))
            RowGroup {
                p.items.forEachIndexed { k, e ->
                    if (k > 0) Divider()
                    Column(Modifier.padding(bottom = 8.dp)) {
                        val step = if (e.timed) 5 else 1
                        StepRow(
                            "${k + 1}. ${e.name}", if (e.timed) "${e.reps} s" else "${e.reps}",
                            { set(p.copy(items = p.items.mapIndexed { i, x -> if (i == k) x.copy(reps = max(1, x.reps - step)) else x })) },
                            { set(p.copy(items = p.items.mapIndexed { i, x -> if (i == k) x.copy(reps = min(999, x.reps + step)) else x })) },
                        )
                        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Note(cap(if (e.count == Counting.NEAR && !b.hasProximity) "this phone has no proximity sensor: tap + for each rep" else e.count.how), Modifier.weight(1f))
                            if (p.items.size > 1) IconTarget(Icons.Rounded.Delete, "Remove ${e.name}") { set(p.copy(items = p.items.filterIndexed { i, _ -> i != k })) }
                        }
                    }
                }
            }
            val more = Moves.CATALOG.filter { m -> p.items.none { it.name == m.name } }
            if (more.isNotEmpty()) {
                SubTitle("Add an exercise")
                ChoiceChips(more.map { it.name }, -1) { i -> set(p.copy(items = p.items + more[i])) }
            }
            SubTitle("Rest between exercises")
            val rests = listOf(0, 30, 45, 60, 90, 120)
            ChoiceChips(rests.map { if (it == 0) "None" else "$it s" }, rests.indexOf(p.restS)) { set(p.copy(restS = rests[it])) }
            Gap(16)
            RowGroup {
                SwitchRow("Offer it every hour", if (p.hourly) "A nudge in each hour you have not done one" else "Only when you start one", p.hourly) { set(p.copy(hourly = it)) }
                if (p.hourly) {
                    Divider()
                    StepRow("From", Fmt.clock(p.fromH * 60), { set(p.copy(fromH = max(0, p.fromH - 1))) }, { set(p.copy(fromH = min(p.toH - 1, p.fromH + 1))) })
                    Divider()
                    StepRow("Until", Fmt.clock(p.toH * 60), { set(p.copy(toH = max(p.fromH + 1, p.toH - 1))) }, { set(p.copy(toH = min(24, p.toH + 1))) })
                }
            }
        }
        Section("Heart in your last circuit") {
            val r = b.ins?.lastRun ?: b.runs.maxByOrNull { it.start }
            if (r == null) { EmptyBlock("Fills in after your first circuit with the band connected."); return@Section }
            Note("${Fmt.date(dateOf(r.start), today)} at ${hm(r.start)}")
            Gap(8)
            if (r.restHr == null && r.peakHr == null) { Note("No heart reading: the band was not connected."); return@Section }
            Stats(listOfNotNull(
                r.restHr?.let { "At the start" to Fmt.bpm(it) },
                r.peakHr?.let { "Peak" to Fmt.bpm(it) },
                r.rise?.let { "Rise" to Fmt.change(it.toDouble(), 0, "bpm") },
                r.drop60?.let { "Fall in 1 min after" to Fmt.change(-it.toDouble(), 0, "bpm") },
            ))
            Gap(8)
            Note("From the band's live heart rate: the lowest reading in the minute before you started, the highest during, and the minute after.")
        }
        Section("The same circuit over 4 weeks") {
            val sc = b.ins?.same
            if (sc == null || sc.pts.size < 2) { EmptyBlock("Fills in after 2 circuits of the same exercises with the band connected."); return@Section }
            var sel by remember { mutableStateOf<Int?>(null) }
            val labels = sc.pts.map { "${Fmt.date(dateOf(it.first), today)} ${hm(it.first)}" }
            AirChart(
                ChartData(
                    ChartKind.LINE, sc.pts.map { it.second.toDouble() }, labels,
                    listOf(0 to Fmt.dayMonth(dateOf(sc.pts.first().first)), sc.pts.lastIndex to Fmt.dayMonth(dateOf(sc.pts.last().first))),
                    "heart rise, bpm", { Fmt.change(it, 0, "bpm") }, "How far your heart rose in each of ${sc.n} circuits of ${sc.key.replace("+", ", ")}.",
                ),
                sel, { sel = it },
            )
            if (sc.early != null && sc.late != null) {
                val d = sc.late - sc.early
                ToneLine(
                    if (d < -0.5) "Rises ${Fmt.num(-d)} bpm less than at first: the same work got easier" else if (d > 0.5) "Rises ${Fmt.num(d)} bpm more than at first" else "Rises about the same as at first",
                    if (d < -0.5) Tone.GOOD else Tone.NEUTRAL,
                )
            }
            Computed(InfoText(
                "How hard the same circuit works your heart, over time.",
                "For each circuit: the peak heart rate minus the one at the start. Then the average of your first runs against your latest." +
                    (if (sc.early != null && sc.late != null) " Now: ${Fmt.num(sc.early)} bpm at first, ${Fmt.num(sc.late)} bpm lately." else ""),
                "The band's live heart rate during your circuits.",
                "A smaller rise for the same reps usually means you got fitter.",
            ))
        }
        Section("Streak and progression") {
            val t = b.ins?.tiles
            if (t == null) { EmptyBlock("Fills in once the band syncs today's steps."); return@Section }
            Stats(listOf(
                "Days in a row" to "${t.streak}",
                "Reps since Monday" to Fmt.count(t.repsWeek.values.sum()),
                "Reps in all" to Fmt.count(t.repsAll.values.sum()),
            ))
            Gap(8)
            Note("A day counts for the streak with ${t.target} or more hours moved." + frozenWords(t.frozen))
            val lv = b.ins?.level
            if (lv != null) {
                Gap()
                ToneLine(lv.why, if (lv.up == true) Tone.GOOD else null)
                if (lv.changes.isNotEmpty()) {
                    Gap(8)
                    RowGroup {
                        lv.changes.forEachIndexed { i, (from, to) ->
                            if (i > 0) Divider()
                            ListRow(to.name, "instead of ${from.name.lowercase()}", value = if (to.timed) "${to.reps} s" else "${to.reps}")
                        }
                    }
                    Gap(8)
                    TonalButton(if (lv.up == true) "Make it harder" else "Make it easier") { a.burn(BurnCmd.ApplyLevel) }
                }
            }
        }
        // 4.12 Q2 push, pull and legs balance, Q5 circuit time, Q8 your best hour, Q3 the strength benchmarks
        StrengthCircuitSections(s)
    }
}

// ---------------------------------------------------------------- a circuit in progress

@Composable
private fun CircuitRunScreen(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val now = clock.millis()
    val today = DayClock.today(clock)
    val b = s.burn
    val l = b.live
    val view = LocalView.current
    val haptics = LocalHaptics.current
    DetailScreen("Circuit", null) {
        if (l == null) {
            EmptyBlock("No circuit running.", CardAction("Start circuit") { a.burn(BurnCmd.Start) })
            (b.ins?.lastRun ?: b.runs.maxByOrNull { it.start })?.let { r ->
                Section("Your last circuit") {
                    ValueRows(r.names.indices.map { k -> Triple(r.names[k], null, "${r.reps.getOrElse(k) { 0 }} of ${r.targets.getOrElse(k) { 0 }}") })
                    Gap(8)
                    Note("${Fmt.date(dateOf(r.start), today)} at ${hm(r.start)}")
                }
            }
            // 4.12 Q1 the last circuit's rep speed, set by set; Q4 how hard it felt
            RepFadeSection(s)
            RateCircuitRow(s)
            return@DetailScreen
        }
        val items = l.plan.items
        val e = l.current
        val reps = l.reps.getOrElse(l.index) { 0 }
        // CIRCUIT-02: a light tick for each rep counted, only with haptics on
        val last = remember(l.index) { mutableIntStateOf(reps) }
        LaunchedEffect(reps, l.index) {
            if (haptics && reps > last.intValue) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            last.intValue = reps
        }
        Panel {
            when (l.phase) {
                CircuitLive.Phase.WORK -> if (e != null) {
                    T("Exercise ${l.index + 1} of ${items.size}", AirType.secondary, color = air.text2)
                    T(e.name, AirType.headline)
                    Gap(8)
                    if (e.timed) {
                        ValueUnit("${l.left}", "s left", AirType.hero)
                        ProgressBar(1f - l.left.toFloat() / max(1, e.reps))
                    } else {
                        ValueUnit("$reps", "of ${e.reps}", AirType.hero)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton("One less", Icons.Rounded.Remove, Modifier.weight(1f)) { a.burn(BurnCmd.Minus) }
                            FilledButton("One more", Icons.Rounded.Add, Modifier.weight(1f)) { a.burn(BurnCmd.Plus) }
                        }
                    }
                    Gap()
                    TonalButton(if (e.timed) "Done" else "Done with ${e.name.lowercase()}", modifier = Modifier.fillMaxWidth()) { a.burn(BurnCmd.Done) }
                    Gap(8)
                    Note("Counted: " + if (e.count == Counting.NEAR && !b.hasProximity) "this phone has no proximity sensor, tap One more for each rep." else e.count.how + ".")
                    // 4.4 C18: why the rep counter is paused (the phone on a desk or in a bag)
                    RepPlaceNote(s, e.count)
                    if (e.count == Counting.NEAR && l.near) Note("The phone sees you close.")
                }
                CircuitLive.Phase.REST -> {
                    T("Rest", AirType.headline)
                    Gap(8)
                    ValueUnit("${l.left}", "s", AirType.hero)
                    ProgressBar(1f - l.left.toFloat() / max(1, l.plan.restS))
                    Gap(8)
                    l.next?.let { T("Next: ${if (it.timed) "${it.name} ${it.reps} s" else "${it.reps} ${it.name.lowercase()}"}", AirType.bodyStrong) }
                    Gap()
                    FilledButton("Skip rest", modifier = Modifier.fillMaxWidth()) { a.burn(BurnCmd.SkipRest) }
                }
                CircuitLive.Phase.COOL -> {
                    T("Done. Now stand easy", AirType.headline)
                    Gap(8)
                    ValueUnit("${l.coolLeft}", "s", AirType.hero)
                    Note("Measuring how far your heart falls in the minute after.")
                    l.peak?.let { Note("Peak: ${Fmt.bpm(it)}") }
                    Gap()
                    OutlinedButton("Save now", modifier = Modifier.fillMaxWidth()) { a.burn(BurnCmd.Stop) }
                }
            }
        }
        Section("The exercises") {
            RowGroup {
                items.forEachIndexed { k, x ->
                    if (k > 0) Divider()
                    val done = l.reps.getOrElse(k) { 0 }
                    val pill = when {
                        k < l.index || (k == l.index && l.phase != CircuitLive.Phase.WORK) -> Tone.GOOD to "Done"
                        k == l.index -> Tone.NEUTRAL to "Now"
                        k == l.index + 1 -> Tone.NEUTRAL to "Next"
                        else -> null
                    }
                    ListRow(x.name, if (x.timed) "${x.reps} s" else "$done of ${x.reps}", pill = pill)
                }
            }
        }
        Section("Your heart") {
            val bpm = s.bpm
            if (!s.connected || bpm == null) {
                Panel {
                    T("No reading · band not connected", AirType.body, color = air.text2)
                    Gap(8)
                    TonalButton("Connect") { a.scan() }
                }
                return@Section
            }
            // wraps at large text instead of squeezing "bpm" letter by letter
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ValueUnit("$bpm", "bpm")
                s.zones?.let { z -> z.zoneOf(bpm).let { ZoneChip(it, ZONE_WORDS[it]) } }
            }
            val secs = ((now - l.startedAt) / 1000).toInt().coerceAtLeast(2)
            val hist = s.hrHistory.takeLast(min(secs, s.hrHistory.size))
            if (hist.size >= 2) {
                Gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.LINE, hist.map { it.toDouble() }, hist.indices.map { "${hist.size - 1 - it} s ago" },
                        listOf(0 to "${(hist.size / 60).coerceAtLeast(1)} min ago", hist.lastIndex to "Now"), "bpm", { Fmt.bpm(it) },
                        "Your heart during this circuit: now ${Fmt.bpm(bpm)}" + (l.restHr?.let { ", ${Fmt.bpm(it)} at the start" } ?: "") + ".",
                        goal = l.restHr?.toDouble(), goalLabel = "Start",
                    ),
                    sel, { sel = it }, plot = 160.dp,
                )
            }
        }
        // 4.12 Q1 rep speed live: each rep's time, the slow ones marked
        RepFadeSection(s)
        Section("This circuit") {
            val todayRuns = b.runs.filter { dateOf(it.start) == today }
            Stats(listOfNotNull(
                "Today" to "${todayRuns.size + 1} of ${max(1, l.plan.toH - l.plan.fromH)}",
                "Started" to hm(l.startedAt),
                l.stillMin?.let { "Sat still before" to Fmt.dur(it) },
            ))
            if (todayRuns.isNotEmpty()) { Gap(8); Note("Earlier today: " + todayRuns.joinToString(", ") { hm(it.start) }) }
            Gap()
            if (l.phase != CircuitLive.Phase.COOL) OutlinedButton("Stop circuit", Icons.Rounded.Stop, Modifier.fillMaxWidth()) { a.burn(BurnCmd.Stop) }
        }
    }
}

// ---------------------------------------------------------------- workouts

/**
 * Round 5 P-81: a band workout's distance with its source: the route recorded over it (GPS) first, the band's figure
 * then named "band estimate"; [gps] = the longest recording that overlaps it (over 50 m), null without one.
 */
internal object WorkoutDist {
    class Of(val gps: Double?, val band: Double?)

    fun of(w: Workout, sessions: List<SessionMeta>): Of {
        val a = w.start.toEpochMilli(); val b = w.end.toEpochMilli()
        val gps = sessions.filter { it.start < b && it.end > a && it.metres > 50 }.maxOfOrNull { it.metres }
        return Of(gps, w.distanceM?.takeIf { it > 0 })
    }

    /** "5.9 km by GPS" / "6.4 km, band estimate" (the list row). */
    fun line(d: Of): String? = d.gps?.let { "${Fmt.dist(it)} by GPS" } ?: d.band?.let { "${Fmt.dist(it)}, band estimate" }
}

@Composable
private fun WorkoutsScreen(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val now = clock.millis()
    val today = DayClock.today(clock)
    val ins = s.insight
    val items = ins?.workouts?.items ?: s.day?.workouts.orEmpty().map { WorkoutIns(it, null, null, null) }
    val z = s.zones
    DetailScreen("Workouts", null) {
        val p = miss(s, Perm.HEALTH)
        if (p != null) NeedsBlock(p)
        Section("Recent workouts") {
            if (items.isEmpty()) { EmptyBlock("Fills in when your band records a workout."); return@Section }
            val list = items.sortedByDescending { it.w.start }.take(10)
            var open by remember { mutableStateOf<Long?>(list.firstOrNull()?.w?.start?.toEpochMilli()) }
            RowGroup {
                list.forEachIndexed { i, wi ->
                    val w = wi.w
                    if (i > 0) Divider()
                    val key = w.start.toEpochMilli()
                    ListRow(
                        workoutName(w),
                        listOfNotNull(
                            "${Fmt.date(dateOf(w.start.toEpochMilli()), today)} ${hm(w.start)}",
                            Fmt.dur(Duration.between(w.start, w.end).toMinutes().toInt()),
                            WorkoutDist.line(WorkoutDist.of(w, s.sessions)), // round 5 P-81: each distance names its source
                            w.avgHr?.let { Fmt.bpm(it) },
                        ).joinToString(" · "),
                        pill = if (open == key) Tone.NEUTRAL to "Shown" else null,
                    ) { open = if (open == key) null else key }
                }
            }
            val sel = list.firstOrNull { it.w.start.toEpochMilli() == open } ?: return@Section
            val w = sel.w
            SubTitle(workoutName(w) + ", " + Fmt.date(dateOf(w.start.toEpochMilli()), today))
            Stats(listOfNotNull(
                "Time" to Fmt.dur(Duration.between(w.start, w.end).toMinutes().toInt()),
                // round 5 P-81: with a route recorded over it the GPS distance leads; the band's figure is its estimate
                WorkoutDist.of(w, s.sessions).let { d -> d.gps?.let { "Distance by GPS" to Fmt.dist(it) } },
                WorkoutDist.of(w, s.sessions).band?.let { "Band estimate" to Fmt.dist(it) },
                // round 5 C-123: two measures of one run name their source (the route's own average reads 149 where the band's says 150)
                w.avgHr?.let { (if (WorkoutDist.of(w, s.sessions).gps != null) "Heart, band's average" else "Heart") to Fmt.bpm(it) },
                w.maxHr?.let { "Highest" to Fmt.bpm(it) },
                w.kcal?.let { "Burned" to Fmt.kcal(it) },
                w.steps?.let { "Steps" to Fmt.count(it) },
            ))
            sel.zoneMin?.takeIf { it.sum() > 0 }?.let { zm ->
                Gap(16)
                T("Minutes in each zone", AirType.titleS)
                Gap(8)
                ZoneBars(zm.toList(), z?.words(), null)
            }
            if (sel.drop2 != null || sel.load != null) {
                Gap()
                Stats(listOfNotNull(
                    sel.drop2?.let { "Fall 2 min after" to Fmt.change(-it.toDouble(), 0, "bpm") },
                    sel.load?.let { "Load" to "$it" },
                ))
                Computed(InfoText(
                    "How hard the workout was and how fast your heart came back down.",
                    "Load: minutes in each zone times the zone's number (zone 3 for 10 min = 30). Fall: the heart rate at the end minus 2 minutes later." +
                        (sel.load?.let { " This one: load $it" } ?: "") + (sel.drop2?.let { ", fell $it bpm." } ?: "."),
                    "The band's heart rate by the minute, with zones from " + ZoneFrom.of(z) + ".", // C-25: the zones' own source
                    "A faster fall after the same effort usually means better fitness.",
                ))
            }
            val route = s.workoutTracks[w.start.toEpochMilli()]
            if (route != null && route.size >= 2) {
                var see by remember(open) { mutableStateOf(false) }
                Gap(8)
                RowGroup { ListRow("See the route", "From this phone's GPS during the workout", Icons.Rounded.Map, chevron = !see) { see = !see } }
                if (see) {
                    Gap(8)
                    val inks = routeHeartInks(z)
                    val keyOf = remember(route, z) { { i: Int -> trailIndex(z, route.getOrNull(i)?.bpm) } }
                    ClearRouteMap(route, keyOf, inks, "Map of the route, coloured by heart rate.", noMap = s.noMap, height = 240.dp)
                    Gap(8)
                    ClearMapLegend(inks.values)
                }
            }
        }
        val same = ins?.workouts?.sameKind.orEmpty()
        if (same.isNotEmpty()) Section("The same workout over time") {
            val kinds = same.keys.toList()
            var k by remember { mutableIntStateOf(0) }
            if (kinds.size > 1) { ChoiceChips(kinds.map { cap(it.lowercase().replace('_', ' ')) }, k) { k = it }; Gap(8) }
            val l = same.getValue(kinds[k.coerceIn(0, kinds.lastIndex)])
            var sel by remember(k) { mutableStateOf<Int?>(null) }
            AirChart(
                ChartData(
                    ChartKind.LINE, l.map { it.second.toDouble() }, l.map { Fmt.date(it.first, today) }, dateTicks(l.map { it.first }, today),
                    "average heart, bpm", { Fmt.bpm(it) }, "Average heart rate in each of ${l.size} workouts of this kind, oldest first.",
                ),
                sel, { sel = it },
            )
            val d = l.last().second - l.first().second
            ToneLine(if (d < 0) "${-d} bpm lower than the first time" else if (d > 0) "$d bpm higher than the first time" else "The same as the first time", if (d < 0) Tone.GOOD else Tone.NEUTRAL)
            Note("The same kind of workout at a lower heart rate usually means it got easier for you.")
        }
        val load = ins?.load
        if (load != null) Section("Training load") {
            val word = cap(load.label.lowercase())
            val tone = when (load.label) { "STEADY" -> Tone.GOOD; "BUILDING FAST" -> Tone.WATCH; else -> Tone.NEUTRAL }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ValueUnit(load.ratio?.let { Fmt.num(it, 2) } ?: "–", "x your usual", modifier = Modifier.weight(1f))
                StatusPill(tone, word)
            }
            Gap()
            var sel by remember { mutableStateOf<Int?>(null) }
            val n = load.weeks.size
            AirChart(
                ChartData(
                    ChartKind.BARS, load.weeks.map { it.toDouble() }, (0 until n).map { if (it == n - 1) "Last 7 days" else "${n - 1 - it} weeks before" },
                    (0 until n).map { it to if (it == n - 1) "Now" else "−${n - 1 - it} w" }, "zone minutes × zone", { Fmt.count(it) },
                    "Training load each week, oldest first; the last 7 days: ${Fmt.count(load.acute)}.",
                ),
                sel, { sel = it },
            )
            // 5.2 W2: tagged days are left out of the usual week, and said
            if (load.tagged > 0) { Gap(8); Note("${load.tagged} tagged ${if (load.tagged == 1) "day" else "days"} of the last 28 left out of your usual week.") }
            Computed(InfoText(
                "How much training the last 7 days held against your usual week.",
                "Each minute in a zone counts as the zone's number. Last 7 days: ${Fmt.count(load.acute)}; your average week of the last 28 days: ${Fmt.count(load.chronic)}" +
                    (if (load.tagged > 0) " (the average of the ${28 - load.tagged} untagged days, times 7: days tagged sick, injured, travel, festival or band off are left out)" else "") +
                    (load.ratio?.let { "; ${Fmt.num(it, 2)} times your usual." } ?: "."),
                "The band's heart rate by the minute over ${load.days} days.",
                "Between 0.8 and 1.3 times your usual is steady; well above builds fast and needs rest after.",
            ))
        }
        // 4.12 S1 the 80/20 check, S2 sameness of the week, S3 fresh for a date, S11 the week sketch
        TrainingSections(s)
        val rec = ins?.recover
        if (rec != null) Section("Recovery time") {
            val left = rec.until.toEpochMilli() > now
            ToneLine(if (left) "Recovering until ${whenWord(rec.until.toEpochMilli(), today)}" else "Recovered", if (left) Tone.WATCH else Tone.GOOD, AirType.bodyStrong)
            Gap(8)
            Note("After ${workoutName(rec.w)} on ${Fmt.date(dateOf(rec.w.start.toEpochMilli()), today)}: about ${Fmt.num(rec.hours)} h.")
            rec.reasons.forEach { Note("· $it") }
            Computed(InfoText(
                "About how long your body needs after your last hard workout.",
                "From the workout's minutes in each zone, then longer after a short night or a raised resting heart rate. This one: ${Fmt.num(rec.hours)} h.",
                "The band's heart rate, sleep and resting heart rate.",
                "Easy movement while recovering is fine; hard efforts are better after.",
            ))
        }
        val act = ins?.active
        if (act != null) Section("Active minutes, last 7 days") {
            ValueUnit("${act.total}", "of 150 min")
            Gap(8)
            ProgressBar(act.total / 150f, act.total >= 150)
            Gap(8)
            Stats(listOf("Moderate" to Fmt.dur(act.moderate), "Vigorous" to Fmt.dur(act.vigorous), "Counted" to "Vigorous twice"))
            if (act.perDay.size >= 2) {
                Gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.BARS, act.perDay.map { it.second.toDouble() }, act.perDay.map { Fmt.date(it.first, today) }, dateTicks(act.perDay.map { it.first }, today),
                        "active minutes", { Fmt.dur(it.roundToInt()) }, "Active minutes each day of the last 7.",
                    ),
                    sel, { sel = it },
                )
            }
            Note("Counted from the band's heart rate: minutes at 40 % or more of your heart rate reserve, 60 % or more counting twice.")
        }
        Section("Workouts that start themselves") {
            val t = s.trail
            RowGroup {
                SwitchRow("Save walks, runs and rides by themselves", "5 minutes or more on foot or by bike, from your day's trail", t.cfg.autoWorkouts) { a.trail(TrailCmd.Autos(it)) }
            }
            if (t.autos.isNotEmpty()) {
                Gap()
                RowGroup {
                    t.autos.sortedByDescending { it.start }.take(5).forEachIndexed { i, w ->
                        if (i > 0) Divider()
                        val secs = (w.end - w.start) / 1000
                        val pace = if (w.metres > 50) secs * 1000.0 / w.metres else null
                        ListRow(
                            "${cap(w.mode.label)}, ${Fmt.date(w.date, today)} ${hm(w.start)}",
                            listOfNotNull(Fmt.durS(secs), w.avgBpm?.let { Fmt.bpm(it) }, pace?.let { Fmt.pace(it) }, w.flatPace?.let { "as if flat ${Fmt.pace(it)}" }).joinToString(" · "),
                            value = Fmt.dist(w.metres),
                        )
                    }
                }
                Gap(8)
                // round 5 P-81: the distance names its source; one that a band workout or a recording covers is listed there only
                Note("Distance from your day's trail (the phone's location). One your band also recorded as a workout, or you recorded as a route, is listed there, not here.")
                Gap(4)
                Note("“As if flat” is the pace with the hills taken out, worked out on this phone from a published running-cost formula.")
            } else if (t.cfg.on) {
                Gap(8); Note("None yet. They come from the day's trail, so the trail needs to be on.")
            } else {
                Gap(8); Note("They come from the day's trail, which is off. Switch it on in WORKOUTS > Trails.")
            }
        }
        DriftSection(s)
        // 4.5 S4: days since a hard effort, a long walk, a rest day, a strength day, a long night
        DaysSinceSection(s)
        // 4.10 S5 what heat costs you on steady walks and runs
        HeatCostSection(s)
        // 4.11 S10 the best-effort heart curve, this month against last
        BestEffortSection(s, full = false)
        // 4.12 Q4 how hard each session felt, Q8 your best hour, S7 the walk-to-run plan, S9 the sweat rate test
        RateSessionsSection(s)
        BestHourWorkoutsRow(s)
        WalkRunSection(s)
        SweatSection(s)
    }
}

// ---------------------------------------------------------------- record a route

@Composable
private fun RecordScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val today = DayClock.today(clock)
    val z = s.zones
    val t = s.trail
    var band by remember { mutableStateOf<Long?>(null) }
    val bandPts = band?.let { s.workoutTracks[it] }?.takeIf { !s.recording }
    val pts = bandPts ?: s.track
    val stats = if (bandPts != null) remember(bandPts) { TrackMath.stats(bandPts) } else s.trackStats
    var replay by remember(pts) { mutableStateOf<Int?>(null) }
    val inks = routeHeartInks(z)
    val keyOf = remember(pts, z) { { i: Int -> trailIndex(z, pts.getOrNull(i)?.bpm) } }
    val dist = remember(pts) { DoubleArray(pts.size).also { for (i in 1 until pts.size) it[i] = it[i - 1] + TrackMath.dist(pts[i - 1], pts[i]) } }
    val waiting = s.recording && (s.lat == null || (s.fixAgeS ?: Int.MAX_VALUE) > 10)
    val shown = s.sessions.firstOrNull { it.start == s.shownSession }
    DetailScreen("Record a route", null) {
        miss(s, Perm.LOCATION)?.let { NeedsBlock(it) }
        Section(
            when {
                s.recording -> "Recording now"
                bandPts != null -> "A band workout's route"
                shown != null -> "${Fmt.date(dateOf(shown.start), today)}, ${hm(shown.start)}"
                else -> "Map"
            },
        ) {
            val here = s.lat?.let { la -> s.lon?.let { la to it } }
            ClearRouteMap(
                pts, keyOf, inks,
                "Map of the route" + (stats?.let { ", ${Fmt.dist(it.distanceM)}" } ?: "") + ", coloured by heart rate.",
                noMap = s.noMap, live = s.recording && bandPts == null, here = here, waiting = waiting, pins = t.named, marker = replay,
                readout = { i ->
                    val q = pts[i]
                    listOfNotNull(hm(q.t), Fmt.dist(dist.getOrElse(i) { 0.0 }), q.bpm?.let { b -> Fmt.bpm(b) + (z?.zoneOf(b)?.takeIf { it > 0 }?.let { " · zone $it" } ?: "") }).joinToString(" · ")
                },
                empty = if (s.recording) "Waiting for GPS. Step outside, away from tall buildings." else "Start a recording and your route draws here, coloured by your heart.",
            )
            Gap(8)
            ClearMapLegend(inks.values, listOf("Start" to false, (if (s.recording) "You now" else "End") to true))
            Gap(8)
            RowGroup {
                SwitchRow("Street map", if (s.noMap) "Off: the route on a plain grid, no network" else if (OfflineTiles.pack != null) "Your offline map pack; no map server is asked" else if (!NetGate.on) NetGate.OFF_WORDS else "OpenStreetMap; its server sees only the area shown", !s.noMap) { a.toggleMap() }
            }
            // 4.10 D24 the offline map pack
            MapPackRow(s)
            // 5.1: every day's trail on the same map, a day, a week, a month (TRAILS)
            Gap(8)
            RowGroup { ListRow("All your trails: day, week, month", "Every walk, ride and drive, drawn by itself", Icons.Rounded.Explore, chevron = true) { a.trail(TrailCmd.Range(TrailRange.DAY)); nav.open("places") } }
            if (pts.size >= 2) { Gap(4); Note("Tap the route for the time, distance and heart there. Pinch to zoom, double tap to fit.") }
        }
        Section(if (s.recording) "Live" else "This route") {
            // 4.15.2 Record by itself, just above Auto-pause (shown with no route too: it is how a route starts)
            if (stats == null && !s.recording) { Note("No route shown yet."); AutoRecRow(s); return@Section }
            val st = stats
            Stats(listOfNotNull(
                "Time" to TrackMath.clock(if (s.recording) s.recordS else st?.elapsedS ?: 0),
                // 6.0 P-42: the moving time the pace is worked out over, beside the time in all (as the WORKOUTS card says it)
                st?.takeIf { it.distanceM > 50 && it.movingS > 0 }?.let { "Moving" to TrackMath.clock(it.movingS) },
                st?.let { "Distance" to Fmt.dist(it.distanceM) },
                // round 5 C-123: the word in the label, never inside the value ("6:23 /km MOVING")
                st?.takeIf { it.distanceM > 50 && it.movingS > 0 }?.let { "Moving pace" to Fmt.pace(it.movingS * 1000.0 / it.distanceM) },
                if (s.recording && s.connected && s.bpm != null) "Heart" to Fmt.bpm(s.bpm) else st?.avgBpm?.let { "Heart, route average" to Fmt.bpm(it) },
                st?.maxBpm?.let { "Highest" to Fmt.bpm(it) },
                // C-17: GPS height alone is approximate (the barometer's climb is not); round 6 P-104: the source named
                st?.let { (if (it.climbApprox) "Climbed, GPS height" else "Climbed, barometer") to (if (it.climbApprox) "about " else "") + "${Fmt.num(it.climbM)} m" },
            ))
            // round 6 P-104: GPS height reading more than the band's floors for the whole day says why
            val bandClimb = if (s.past) null else HcFresh.day(s, DayClock.today(LocalClock.current), LocalClock.current.zone)?.elevationM
            gpsWander(st?.climbM, st?.climbApprox == true, bandClimb)?.let { Gap(8); Note(it) }
            if (s.recording && s.connected && s.bpm != null && z != null) { Gap(8); z.zoneOf(s.bpm).let { ZoneChip(it, ZONE_WORDS[it]) } }
            if (s.recording && (!s.connected || s.bpm == null)) { Gap(8); Note("No heart rate: the band is not connected, so the route is drawn dashed.") }
            AutoRecRow(s)
            // 4.12 S12 auto-pause: paused now, the time paused, the switch
            AutoPauseRow(s)
        }
        Column {
            if (bandPts != null) {
                OutlinedButton("Back to your recordings", modifier = Modifier.fillMaxWidth()) { band = null }
                Gap(8)
            }
            FilledButton(if (s.recording) "Stop recording" else "Start recording", if (s.recording) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, Modifier.fillMaxWidth()) { a.toggleRecord() }
            if (s.recording) s.screenOff?.let { Gap(8); Note(it) }
            // 4.6 Y2: the recording's checkpoint dot (healthy, late, stopped) and a session picked up after a stop
            RecordHealth(s)
            if (!s.recording) miss(s, Perm.NOTIFY)?.let { Gap(8); Note("Recording with the screen off shows a notification: turn on notifications in Settings, Permissions.") }
            // 4.12 S7 a walk-to-run session with this recording; S13 take a photo that pins to this point
            WalkRunRecordRow(s)
            PhotoButtonRow(s)
        }
        val st = stats
        if (st != null && st.splits.isNotEmpty()) Section("Splits") {
            val sp = st.splits
            var sel by remember(pts) { mutableStateOf<Int?>(null) }
            val every = max(1, (sp.size + 7) / 8)
            AirChart(
                ChartData(
                    ChartKind.BARS, sp.map { it.pace / 60.0 }, sp.map { "Km ${it.km}" + (if (it.partial) ", last ${Fmt.dist(it.metres)}" else "") + (it.avgBpm?.let { b -> " · ${Fmt.bpm(b)}" } ?: "") },
                    sp.indices.filter { it % every == 0 }.map { it to "${sp[it].km}" }, "minutes per km", { Fmt.pace(it * 60) },
                    "Pace for each kilometre" + (st.bestKmS?.let { "; best kilometre ${TrackMath.clock(it)}" } ?: "") + ".",
                ),
                sel, { sel = it },
            )
            Note("Tap a bar for its pace and heart rate.")
            Gap()
            Stats(listOfNotNull(
                st.bestKmS?.let { "Best kilometre" to TrackMath.clock(it) },
                st.mPerBeat?.let { "Per heartbeat" to "${Fmt.num(it, 2)} m" },
                st.beats.takeIf { it > 0 }?.let { "Heartbeats" to Fmt.count(it) },
            ))
            if (st.mPerBeat != null) Computed(InfoText(
                "How far each heartbeat carried you on this route.",
                "The distance divided by the heartbeats counted from the band's heart rate along it: ${Fmt.dist(st.distanceM)} over ${Fmt.count(st.beats)} beats.",
                "This phone's GPS and the band's live heart rate.",
                "On the same route, more metres per beat means fitter.",
            ))
        }
        // 4.12 S8 pacing score of the route shown; S13 its photo pins on the route and the heart line
        PacingSection(s, pts)
        PhotoPinsSection(s, pts)
        if (st != null && pts.size >= 2) Section("Hills") {
            val prof = remember(pts) { Height.profile(pts, emptyList()) }
            if (prof.size >= 2) {
                T("Height along the route", AirType.titleS)
                Gap(8)
                val step = max(1, prof.size / 120)
                val pp = prof.filterIndexed { i, _ -> i % step == 0 || i == prof.lastIndex }
                var sel by remember(pts) { mutableStateOf<Int?>(null) }
                val q = max(1, pp.size / 4)
                AirChart(
                    ChartData(
                        ChartKind.LINE, pp.map { it.second }, pp.map { "At ${Fmt.dist(it.first * 1000)}" },
                        pp.indices.filter { it % q == 0 }.map { it to Fmt.dist(pp[it].first * 1000) }, "height, m", { "${Fmt.num(it)} m" },
                        "Height along the route; ${if (st.climbApprox) "about " else ""}${Fmt.num(st.climbM)} m climbed.",
                    ),
                    sel, { sel = it },
                )
                Gap(8)
                Note("GPS height, smoothed; a few metres of wander is normal.")
            } else Note("No height on this route: the phone gave no GPS height.")
            val sl = st.slope
            if (sl.size >= 3) {
                SubTitle("Heart against slope")
                val buckets = sl.groupBy { (it.grade / 2.0).roundToInt().coerceIn(-4, 4) * 2 }.toSortedMap()
                val keys = buckets.keys.toList()
                var sel by remember(pts) { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.BARS, keys.map { k -> buckets.getValue(k).map { it.bpm }.average() },
                        keys.map { k -> "Slope ${Fmt.change(k.toDouble())} %, ${buckets.getValue(k).size} stretches" }, keys.indices.map { it to Fmt.change(keys[it].toDouble()) },
                        "average heart, bpm", { Fmt.bpm(it) }, "Average heart rate on each slope, downhill on the left.",
                        yMin = (sl.minOf { it.bpm } - 10).coerceAtLeast(0).toDouble(),
                    ),
                    sel, { sel = it },
                )
                Note("Slope in %, from about 100 m stretches; downhill on the left.")
            }
            val flat = remember(pts) { Height.flatPace(pts) }
            Gap()
            Stats(listOfNotNull(
                st.bpmPerGrade?.let { "Per 1 % of slope" to Fmt.change(it, 1, "bpm") },
                flat?.let { "Pace as if flat" to Fmt.pace(it) },
            ))
            if (st.bpmPerGrade != null || flat != null) Computed(InfoText(
                "What the hills cost your heart and your pace.",
                "Heart per slope: a straight line through each stretch's slope and average heart rate" + (st.bpmPerGrade?.let { " (${Fmt.change(it, 1)} bpm for each 1 %)" } ?: "") +
                    ". Pace as if flat: each stretch's time scaled by how much harder its slope is to run, from a published running-cost formula" + (flat?.let { " (${Fmt.pace(it)})" } ?: "") + ".",
                "This phone's GPS (height included) and the band's live heart rate.",
            ))
        }
        if (!s.recording && pts.size >= 2) Section("Replay") {
            val step = max(1, pts.size / 120)
            val idx = remember(pts) { pts.indices.filter { it % step == 0 || it == pts.lastIndex } }
            val hasHr = pts.any { it.bpm != null }
            var playing by remember(pts) { mutableStateOf(false) }
            val still = LocalStill.current
            LaunchedEffect(playing, still) {
                if (playing && !still) {
                    var k = idx.indexOfFirst { it >= (replay ?: 0) }.coerceAtLeast(0)
                    if (k >= idx.lastIndex) k = 0
                    while (k < idx.size) { replay = idx[k]; k++; delay(60) }
                    playing = false
                }
            }
            val t0 = pts.first().t
            val q = max(1, idx.size / 4)
            AirChart(
                ChartData(
                    ChartKind.LINE, idx.map { i -> if (hasHr) pts[i].bpm?.toDouble() else dist[i] / 1000 },
                    idx.map { i -> "${hm(pts[i].t)}, ${Fmt.dist(dist[i])}" }, idx.indices.filter { it % q == 0 }.map { it to "${(pts[idx[it]].t - t0) / 60_000} min" },
                    if (hasHr) "heart, bpm" else "distance, km", { if (hasHr) Fmt.bpm(it) else Fmt.dist(it * 1000) },
                    "Drag along the chart to move the dot along the route on the map.",
                ),
                replay?.let { r -> idx.indexOfFirst { it >= r }.takeIf { it >= 0 } }, { replay = idx[it] },
            )
            Gap(8)
            TonalButton(if (playing) "Pause" else "Play the route", if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow) { playing = !playing }
        }
        // 5.2 B6 Y3: where each stretch of this recording's heart comes from
        if (bandPts == null) RecordingStretchSection(s)
        Section("Recordings") {
            val list = s.sessions.sortedByDescending { it.start }
            if (list.isEmpty()) EmptyBlock("Your recordings show here. Each is kept on this phone only.")
            else {
                RowGroup {
                    list.take(12).forEachIndexed { i, m ->
                        if (i > 0) Divider()
                        ListRow(
                            "${Fmt.date(dateOf(m.start), today)}, ${hm(m.start)}", "${Fmt.dist(m.metres)} · ${Fmt.durS((m.end - m.start) / 1000)}" +
                                (if (m.start in s.out.autoRec.kept) " · started by itself" else ""),
                            pill = if (m.start == s.shownSession && bandPts == null && !s.recording) Tone.NEUTRAL to "On the map" else null,
                            trailing = { IconTarget(Icons.Rounded.Share, "Share as a GPX file") { a.shareSession(m.start) } },
                        ) { band = null; a.pickSession(m.start) }
                    }
                }
                Gap(8)
                Note("Tap one to show it on the map. Share makes a GPX file and sends it only where you choose.")
            }
            val routes = workoutList(s).filter { (s.workoutTracks[it.start.toEpochMilli()]?.size ?: 0) >= 2 }
            if (routes.isNotEmpty()) {
                SubTitle("Band workouts with a route")
                RowGroup {
                    routes.sortedByDescending { it.start }.take(6).forEachIndexed { i, w ->
                        if (i > 0) Divider()
                        val key = w.start.toEpochMilli()
                        ListRow(
                            workoutName(w), "${Fmt.date(dateOf(w.start.toEpochMilli()), today)}, ${hm(w.start)} · from this phone's GPS",
                            pill = if (band == key && bandPts != null) Tone.NEUTRAL to "On the map" else null,
                        ) { band = key }
                    }
                }
            }
        }
        Section("Ghost race and your stretches") {
            val choices = s.sessions.filter { it.metres >= 500 }.sortedByDescending { it.start }.take(6)
            if (choices.isEmpty()) Note("Record a route of 500 m or more and you can race it again here.")
            else {
                Note("Pick an old recording of the same route; while you record, you see how far ahead or behind it you are.")
                Gap(8)
                ChoiceChips(choices.map { "${Fmt.dayMonth(dateOf(it.start))} · ${Fmt.dist(it.metres)}" }, choices.indexOfFirst { it.start == t.ghost }) { i ->
                    val m = choices[i]
                    a.trail(TrailCmd.Ghost(if (t.ghost == m.start) null else m.start))
                }
            }
            t.ghostGap?.let { (ahead, hr) ->
                Gap(8)
                Panel {
                    ValueUnit("${abs(ahead)}", if (ahead >= 0) "s ahead of your ghost" else "s behind your ghost")
                    hr?.let { Note("Heart ${Fmt.change(it.toDouble(), 0, "bpm")} against then, at the same spot") }
                }
            }
            if (t.segments.isNotEmpty()) {
                SubTitle("Stretches you repeat")
                RowGroup {
                    t.segments.sortedByDescending { it.passes.size }.take(3).forEachIndexed { i, g ->
                        if (i > 0) Divider()
                        ListRow(
                            "${Fmt.dist(g.metres)} stretch", "${g.passes.size} times · best ${TrackMath.clock(g.best.toLong())} · last ${TrackMath.clock(g.last.second.toLong())}",
                            pill = if (g.newBest) Tone.GOOD to "New best" else null,
                        )
                    }
                }
                Gap(8)
                Note("A stretch is the same 400 m to 3 km passed on 2 or more outings. Only your own times, only on this phone.")
            }
        }
        Section("Turn-around") {
            val c = t.turn
            RowGroup {
                SwitchRow(
                    "Tell me when to turn back",
                    if (!c.on) "Off" else if (c.byTime) "At ${Fmt.dur(c.minutes / 2)}, half of ${Fmt.dur(c.minutes)}" else "At ${Fmt.dist(c.metres / 2.0)}, half of ${Fmt.dist(c.metres.toDouble())}",
                    c.on,
                ) { a.trail(TrailCmd.SetTurn(c.copy(on = it))) }
                if (c.on) {
                    Divider()
                    if (c.byTime) StepRow("Whole outing", Fmt.dur(c.minutes), { a.trail(TrailCmd.SetTurn(c.copy(minutes = max(10, c.minutes - 5)))) }, { a.trail(TrailCmd.SetTurn(c.copy(minutes = min(240, c.minutes + 5)))) })
                    else StepRow("Whole outing", Fmt.dist(c.metres.toDouble()), { a.trail(TrailCmd.SetTurn(c.copy(metres = max(1_000, c.metres - 1_000)))) }, { a.trail(TrailCmd.SetTurn(c.copy(metres = min(60_000, c.metres + 1_000)))) })
                }
            }
            if (c.on) {
                Gap()
                Segmented(listOf("By time", "By distance"), if (c.byTime) 0 else 1) { a.trail(TrailCmd.SetTurn(c.copy(byTime = it == 0))) }
            }
            if (t.turned) {
                Gap()
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Navigation, if (t.arrow == null) null else "Arrow back to the start", Modifier.size(48.dp).rotate((t.arrow ?: 0.0).toFloat()), tint = if (t.arrow == null) air.text2 else air.accent)
                        Spacer(Modifier.width(16.dp))
                        Column {
                            T("Turn around", AirType.titleM)
                            Note(if (t.arrow == null) "Keep moving a few metres for the arrow." else "The arrow points back to the start, against the way you are heading.")
                        }
                    }
                }
            }
            Gap(8)
            Note("During a recording: at half the time or distance, a buzz and a notification.")
        }
        Section("Safety check-in") {
            if (!t.hasSms) { Note("This phone cannot send texts, so the safety check-in is not available."); return@Section }
            val c = t.safety
            var num by remember { mutableStateOf(c.number) }
            if (t.askAt > 0) {
                Panel {
                    T("Are you OK?", AirType.titleM)
                    Note("A text goes to your contact in ${t.askLeft} s.")
                    Gap(8)
                    TonalButton("I'm OK", modifier = Modifier.fillMaxWidth()) { a.trail(TrailCmd.SafeOk) }
                }
                Gap()
            } else if (t.sent) { ToneLine("The safety text went to your contact.", Tone.WATCH); Gap() }
            RowGroup {
                SwitchRow("Check in when I stop", if (c.on) "During a recording, after ${c.minutes} min still" else "Off", c.on) { a.trail(TrailCmd.SetSafety(c.copy(on = it, number = num))) }
            }
            if (c.on) needs("record.safety", s)?.let { Gap(8); NeedsBlock(it) }
            if (c.on && t.askOff) { Gap(8); ToneLine("Safety cannot ask you now, so no text will go: Air Live's notifications, or its Safety check-in ones, are off in the phone's settings.", Tone.WATCH) }
            SubTitle("Ask after")
            val mins = listOf(5, 10, 20, 30)
            ChoiceChips(mins.map { "$it min" }, mins.indexOf(c.minutes)) { a.trail(TrailCmd.SetSafety(c.copy(minutes = mins[it], number = num))) }
            Gap()
            Field(num, { v -> num = v.filter { it.isDigit() || it == '+' }.take(16); a.trail(TrailCmd.SetSafety(c.copy(number = num))) }, "One contact's phone number", phone = true)
            Gap(8)
            Note("Only during a recording: if you stay still that long, the phone asks “OK?” for 60 seconds. With no answer, one text with a map link to your last place goes to this number, at your carrier's normal rate, once per outing. Nothing else is sent.")
            Gap(8)
            Note("It works in a recording you start yourself. One that starts by itself ends after 3 minutes still, before Safety can ask.")
        }
        Section("GPS signal") {
            val sats = t.sats
            if (sats.isEmpty()) { EmptyBlock("Satellites show while this screen is open and the phone's GPS is on."); return@Section }
            Stats(listOfNotNull("In use" to "${sats.count { it.used }} of ${sats.size}", t.acc?.let { "Accuracy" to "${Fmt.num(it.toDouble())} m" }))
            Gap()
            ValueRows(Sky.counts(sats).map { (name, all, used) -> Triple(name, null, "$used of $all in use") })
            Gap(8)
            Note("The satellites in view, by system, and how many your position uses. More in use usually means a steadier route.")
        }
        // 4.3 H9: the voice coach during a recording
        VoiceCoachSection(s)
        // 4.4 C15: the step metronome
        StepMetronomeSection(s)
        // 4.5 S6: the best hour to go out today
        BestHourSection(s)
    }
}

// ---------------------------------------------------------------- the day's trail and places

/** 5.1: the old PLACES cards (D5-D25), one row away from TRAILS ("Places tools"). */
const val PLACES_TOOLS_ROUTE = "places-tools"

@Composable
internal fun PlacesToolsScreen(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val now = clock.millis()
    val today = DayClock.today(clock)
    val t = s.trail
    val d = t.day
    val c = air
    DetailScreen("Places tools", null) {
        Section("Trail") {
            miss(s, Perm.LOCATION, Perm.LOCATION_ALWAYS)?.let { NeedsBlock(it); Gap() }
            val days = t.days.keys.sortedDescending().take(7)
            if (days.isNotEmpty()) {
                ChoiceChips(days.map { if (it.isBefore(today.minusDays(1))) Fmt.weekday(it) else dayWord(it, today) }, days.indexOf(d?.date ?: t.date)) { a.trail(TrailCmd.Day(days[it])) }
                Gap(8)
            }
            var heart by remember { mutableIntStateOf(0) }
            if (d != null && d.pts.size >= 2) {
                val inks = if (heart == 1) routeHeartInks(s.zones) else routeMoveInks()
                val keyOf = remember(d, heart, s.zones) { if (heart == 1) ({ i: Int -> trailIndex(s.zones, d.pts.getOrNull(i)?.bpm) }) else routeLegKeys(d.pts.size, d.legs) }
                ClearRouteMap(
                    d.pts, keyOf, inks, "Map of the trail on ${Fmt.date(d.date, today)}: ${Fmt.dist(d.totalKm * 1000)}, ${d.stops.size} stops.",
                    noMap = s.noMap, live = t.running && d.date == today, here = if (d.date == today) s.lat?.let { la -> s.lon?.let { la to it } } else null,
                    stops = d.stops, pins = t.named,
                    readout = { i ->
                        val q = d.pts[i]
                        val leg = d.legs.firstOrNull { i in it.from..it.to }
                        listOfNotNull(hm(q.t), leg?.let { cap(it.mode.label) }, q.bpm?.let { Fmt.bpm(it) }).joinToString(" · ")
                    },
                )
                Gap(8)
                Segmented(listOf("Way of moving", "Heart"), heart) { heart = it }
                Gap(8)
                ClearMapLegend(inks.values, listOf("Start" to false, "Stop, 5 min or more" to false))
                Gap()
                Stats(listOfNotNull(
                    "In all" to Fmt.dist(d.totalKm * 1000),
                    "Moving" to Fmt.durS(d.movingS),
                ) + listOf(Doing.WALK, Doing.RUN, Doing.BIKE, Doing.VEHICLE).mapNotNull { m -> d.km[m]?.takeIf { it >= 0.05 }?.let { cap(m.label) to Fmt.dist(it * 1000) } })
                if (d.stops.isNotEmpty()) {
                    SubTitle("Stops")
                    RowGroup {
                        d.stops.takeLast(6).forEachIndexed { i, st ->
                            if (i > 0) Divider()
                            ListRow("${hm(st.from)}$EN${hm(st.to)}", PlaceMath.near(st.lat, st.lon, t.named)?.name, value = Fmt.dur(st.minutes))
                        }
                    }
                }
                Gap(8)
                // round 7 P-120: counts with thousands separators
                Note("Heart colours: ${Fmt.count(d.liveHr)} points with the band's live heart rate, ${Fmt.count(d.syncedHr)} with its synced minute. GPS ran ${Fmt.dur(t.gpsMin)}, only while moving; ${Fmt.count(d.dropped)} rough points left out.")
            } else {
                EmptyBlock(if (t.cfg.on) "No trail on this day yet. It starts by itself when you walk, run, cycle or ride." else "Switch it on and every walk, run, ride and drive draws itself here, a map a day.")
            }
            Gap()
            RowGroup {
                SwitchRow("Record my trail", if (t.cfg.on) (if (t.running) "Recording now" else "Waits for you to move") else "Off", t.cfg.on) { a.trail(TrailCmd.Toggle) }
            }
            if (t.cfg.on && (!t.allowed || !t.bgAllowed)) {
                Gap(8)
                Note(if (!t.allowed) "Needs precise location." else "To start with Air Live closed, location needs “Allow all the time”. Without it the trail records only while Air Live is open.")
                TextButton(if (!t.allowed) "Allow location" else "Allow all the time") { a.trail(TrailCmd.AllowBackground) }
            }
            Gap(8)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (t.cfg.on) {
                    if (t.cfg.pausedUntil > now) TonalButton("Resume, paused until ${hm(t.cfg.pausedUntil)}") { a.trail(TrailCmd.Pause(0)) }
                    else TonalButton("Pause 1 hour", Icons.Rounded.Pause) { a.trail(TrailCmd.Pause(1)) }
                }
                if (d != null) {
                    OutlinedButton("Save as GPX", Icons.Rounded.Share) { a.trail(TrailCmd.Export(d.date)) }
                    var sure by remember(d.date) { mutableStateOf(false) }
                    TextButton(if (sure) "Tap again to delete ${dayWord(d.date, today).lowercase()}" else "Delete this day") { if (sure) a.trail(TrailCmd.Delete(d.date)) else sure = true }
                }
            }
            Gap(8)
            Note("Starts when the phone sees you walk, run, cycle or ride, and stops 2 minutes after you stay put. Kept on this phone only.")
        }
        Section("Your places") {
            if (t.places.isEmpty()) { EmptyBlock("Places appear once the trail has seen you stay somewhere 5 minutes or more. You name them; Air Live only suggests home and work."); return@Section }
            t.places.take(6).forEachIndexed { i, pl ->
                if (i > 0) Gap(8)
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T(pl.place?.name ?: pl.guess?.let { "${it.label}?" } ?: "Unnamed place", AirType.titleS, Modifier.weight(1f))
                        T(Fmt.dur(pl.minutes), AirType.bodyStrong)
                    }
                    Note(listOfNotNull(
                        "${Fmt.count(pl.visits)} ${if (pl.visits == 1) "stay" else "stays"}", pl.avgHr?.let { "heart ${Fmt.bpm(it)}" }, pl.stepsPerH?.let { "${Fmt.count(it)} steps an hour" },
                        pl.calmMin?.let { "settles in ${Fmt.dur(it.roundToInt())}" },
                    ).joinToString(" · "))
                    Gap(8)
                    if (pl.place != null) TextButton("Forget this name") { a.trail(TrailCmd.Forget(pl.place.id)) }
                    else {
                        val kinds = PlaceKind.entries
                        ChoiceChips(kinds.map { it.label }, -1) { k -> a.trail(TrailCmd.Name(pl.lat, pl.lon, kinds[k])) }
                    }
                }
            }
            Gap(8)
            Note("Heart and steps are the band's synced minutes during your stays. Settles = minutes after arriving until your heart holds near its resting rate.")
        }
        WifiPlacesSection(t)
        if (t.heat.isNotEmpty()) Section("Heart map") {
            val cells = t.heat
            val calm = cells.minBy { it.bpm }
            val hot = cells.maxBy { it.bpm }
            val inks = routeHeartInks(s.zones)
            fun nameOf(h: HeatCell) = PlaceMath.near(h.lat, h.lon, t.named, 250.0)?.name
                ?: t.fogCentre?.let { f -> "a spot ${Fmt.dist(TrackMath.dist(h.lat, h.lon, f.first, f.second))} from home" } ?: "a spot on your trails"
            ClearRouteMap(
                emptyList(), { -1 }, emptyMap(), "Heart map: ${cells.size} spots, calmest ${Fmt.bpm(calm.bpm)}, highest ${Fmt.bpm(hot.bpm)}.",
                noMap = s.noMap, height = 240.dp, pins = t.named, dots = cells.map { it.lat to it.lon },
                dotColor = { i -> inks[trailIndex(s.zones, cells[i].bpm.roundToInt())]?.color ?: c.outline }, dotSize = 5.dp,
            )
            Gap(8)
            ClearMapLegend(inks.values.filter { !it.dashed })
            Gap()
            ValueRows(listOf(
                Triple("Calmest", nameOf(calm), Fmt.bpm(calm.bpm)),
                Triple("Highest", nameOf(hot), Fmt.bpm(hot.bpm)),
                Triple("Spots", "With 10 or more readings", "${cells.size}"),
            ))
            Gap(8)
            Note("The band's heart rate on your trails and at your stays, per 200 m, over 60 days. Moving lifts it, so compare like with like.")
        }
        if (t.commutes.isNotEmpty()) Section("Commute") {
            val cm = t.commutes.takeLast(10)
            val avg = cm.map { it.minutes }.average().roundToInt()
            ValueUnit("$avg", "min door to door on average")
            Gap()
            var sel by remember { mutableStateOf<Int?>(null) }
            AirChart(
                ChartData(
                    ChartKind.BARS, cm.map { it.minutes.toDouble() }, cm.map { "${Fmt.date(it.date, today)}, ${if (it.toWork) "to work" else "home"} at ${hm(it.leave)}" },
                    cm.indices.filter { it % max(1, cm.size / 4) == 0 }.map { it to Fmt.dayMonth(cm[it].date) }, "minutes", { Fmt.dur(it.roundToInt()) },
                    "Your last ${cm.size} trips between home and work, ${avg} min on average.",
                    colors = cm.map { if (it.toWork) c.series else c.seriesPrev },
                ),
                sel, { sel = it },
            )
            ClearMapLegend(listOf(RouteInk(c.series, "To work"), RouteInk(c.seriesPrev, "Home")))
            Gap(8)
            cm.mapNotNull { it.hr }.takeIf { it.isNotEmpty() }?.let { Note("Heart on the way: ${Fmt.bpm(it.average())} on average, from the band.") }
        }
        // 4.10 T4 when to leave
        LeaveTimeSection(s)
        if (t.travel.isNotEmpty()) Section("Travel log") {
            val tr = t.travel
            var sel by remember { mutableStateOf<Int?>(tr.lastIndex) }
            AirChart(
                ChartData(
                    ChartKind.BARS, tr.map { it.foot + it.bike + it.vehicle }, tr.map { Fmt.date(it.date, today) }, dateTicks(tr.map { it.date }, today),
                    "km a day", { Fmt.dist(it * 1000) }, "Distance travelled each day, ${Fmt.dist(tr.sumOf { it.foot + it.bike + it.vehicle } * 1000)} in ${tr.size} days.",
                ),
                sel, { sel = it },
            )
            val day = tr.getOrNull(sel ?: tr.lastIndex) ?: tr.last()
            Gap(8)
            Stats(listOf("On foot" to Fmt.dist(day.foot * 1000), "By bike" to Fmt.dist(day.bike * 1000), "In vehicles" to Fmt.dist(day.vehicle * 1000)))
            Gap(8)
            when {
                day.towns == null -> {
                    TonalButton("Look up towns for ${dayWord(day.date, today).lowercase()}") { a.trail(TrailCmd.Towns(day.date)) }
                    Note("Town names come from Android's place look-up (Google's service): one point every 5 km, rounded to about 1 km, only when you tap.")
                }
                day.towns.isEmpty() -> Note("No town names found for this day.")
                else -> Note("Through " + day.towns.joinToString(", "))
            }
            val hop = s.phone.zones.lastOrNull()
            if (hop != null) {
                SubTitle("Time zone change")
                Note("${Fmt.date(dateOf(hop.t), today)}, ${hm(hop.t)}: ${hop.from} to ${hop.to}. Your sleep since, on both clocks:")
                if (s.phone.jetNights.isEmpty()) Note("Nights show once the band syncs one.")
                else ValueRows(s.phone.jetNights.map { (dd, old, new) -> Triple(Fmt.date(dd, today), "Old clock $old", new) })
            }
        }
        if (t.fogCentre != null && t.fog.isNotEmpty()) Section("Explored") {
            ValueUnit(Fmt.num((t.fogShare ?: 0.0) * 100, 1), "% of 2 km around home")
            Gap()
            ClearRouteMap(
                emptyList(), { -1 }, emptyMap(), "Streets you have explored within 2 km of home: ${Fmt.num((t.fogShare ?: 0.0) * 100, 1)} percent.",
                noMap = s.noMap, height = 240.dp, pins = t.named.filter { it.kind == PlaceKind.HOME }, dots = t.fog, dotSize = 3.dp,
            )
            Gap(8)
            Note("Each 25 m of street you walk or cycle lights up; the share is lit cells over the circle's area, so a new road raises it.")
        }
        if (t.sun.isNotEmpty()) Section("Daylight") {
            val last = t.sun.last()
            Stats(listOfNotNull(
                last.rise?.let { "Sunrise" to hm(it) }, last.set?.let { "Sunset" to hm(it) }, "Outdoors in daylight" to Fmt.dur(last.outdoor),
            ))
            if (t.sun.size >= 2) {
                Gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.BARS, t.sun.map { it.outdoor.toDouble() }, t.sun.map { Fmt.date(it.date, today) }, dateTicks(t.sun.map { it.date }, today),
                        "minutes outdoors", { Fmt.dur(it.roundToInt()) }, "Minutes outdoors in daylight each day.",
                    ),
                    sel, { sel = it },
                )
            }
            t.sunR?.let { r ->
                val n = t.sun.count { it.sleep != null }
                ToneLine(
                    if (abs(r) < 0.3) "No clear link yet between daylight and your sleep" else if (r > 0) "More daylight has gone with longer sleep" else "More daylight has gone with shorter sleep",
                    null,
                )
                Computed(InfoText(
                    "Whether your days outdoors go with how long you sleep.",
                    "Minutes on foot or by bike between sunrise and sunset, set against the next night's sleep over $n days: a correlation of ${Fmt.num(r, 2)} (0 = no link, 1 = always together).",
                    "This phone's trail and sun times for your place; the band's sleep.",
                    "A link is not a cause; it only says the two moved together so far.",
                ))
            }
        }
        Section("Weather, UV and air") {
            if (!NetGate.on) { Note(NetGate.OFF_WORDS); return@Section } // 4.14 Z3
            RowGroup {
                SwitchRow("Weather where you are", if (t.wxOn) "On, about 1 km around you" else "Off", t.wxOn) { a.trail(TrailCmd.Weather(it)) }
            }
            val w = t.wx
            if (t.wxOn && w != null) {
                Gap()
                Stats(listOfNotNull(
                    w.tempC?.let { "Now" to "${Fmt.num(it)} °C" }, w.tMax?.let { "Today's high" to "${Fmt.num(it)} °C" },
                    w.humidity?.let { "Humidity" to Fmt.pct(it) }, w.uv?.let { "UV" to Fmt.num(it) }, w.aqi?.let { "Air quality" to Fmt.num(it) },
                ))
                if (t.wxDays.size >= 2) {
                    Gap()
                    var sel by remember { mutableStateOf<Int?>(null) }
                    AirChart(
                        ChartData(
                            ChartKind.LINE, t.wxDays.map { it.second.tMax }, t.wxDays.map { Fmt.date(it.first, today) }, dateTicks(t.wxDays.map { it.first }, today),
                            "day's high, °C", { "${Fmt.num(it)} °C" }, "The day's high temperature over the last ${t.wxDays.size} days.",
                        ),
                        sel, { sel = it },
                    )
                }
            }
            Gap(8)
            Note("From Open-Meteo, a free service with no account: it gets your place rounded to about 1 km, at most once an hour while this screen is open. Off until you switch it on. With it on, What heat costs you (Workouts) also asks once a day per place for the past hours' temperatures of walks or runs that have none.")
        }
        Section("Nudges at your places") {
            val gym = t.named.any { it.kind == PlaceKind.GYM }
            val home = t.named.any { it.kind == PlaceKind.HOME }
            ValueRows(listOf(
                Triple("Arriving at the gym", "A tap-to-open nudge to start a workout", if (gym) "On" else "Name a gym"),
                Triple("Home in the evening", "After 20:00: a nudge to wind down", if (home) "On" else "Name home"),
                Triple("Calm at the door", "How long your heart takes to settle after you arrive", if (t.places.any { it.calmMin != null }) "Shown above" else "After a few stays"),
                Triple("Wi-Fi", "Knows a place by its Wi-Fi, with GPS off", t.wifiPlace ?: "Not on a known one"),
            ))
        }
    }
}

/** 5.2 B4 (E11): Wi-Fi places, kept with Air Live closed: the switch, what stops it, what it placed. */
@Composable
internal fun WifiPlacesSection(t: TrailUi) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val w = t.wifiLog
    Section("Wi-Fi places") {
        t.wifiPlace?.let { ToneLine("On this Wi-Fi: $it", Tone.GOOD); Gap(8) }
        RowGroup {
            SwitchRow(
                "Keep Wi-Fi places with Air Live closed",
                if (w.on) "Each time the phone joins a Wi-Fi, and every 15 minutes" else "Off: only while Air Live is open",
                w.on,
            ) { a.trail(TrailCmd.WifiBg(it)) }
        }
        Gap(8)
        when {
            !w.on -> Note("Turn it on to place days with no trail by your places' Wi-Fi: office and home days, sleep by place and your places' time.")
            !w.fine -> Note("Needs precise location: Android tells an app which Wi-Fi it is on only then.")
            !w.bg -> {
                ToneLine("Location is not set to “Allow all the time”, so Wi-Fi places are kept only while Air Live is open.", Tone.WATCH)
                Gap(8)
                TonalButton("Turn on") { a.trail(TrailCmd.AllowBackground) }
            }
            w.known == 0 -> Note("No Wi-Fi is tied to a place yet. It is learned while the trail sees you at a named place on its Wi-Fi.")
            else -> ValueRows(listOfNotNull(
                Triple("Wi-Fi tied to your places", "Learned while the trail saw you there", "${w.known}"),
                Triple("Arrivals, last 7 days", "At a named place, told by its Wi-Fi", "${w.arrivals}"),
                Triple("Days with no trail", "Placed by Wi-Fi, last 60 days", if (w.days == 0) "None yet" else "${w.days} · ${Fmt.dur(w.minutes)}"),
                w.lastAt?.let { at -> val z = Instant.ofEpochMilli(at).atZone(clock.zone); Triple("Last noted", null, "${Fmt.date(DayClock.dayOf(z.toInstant(), clock.zone), DayClock.today(clock))}, ${Fmt.clock(z.toLocalTime())}") },
            ))
        }
        Gap(8)
        Note("Air Live keeps the time and which of your places the Wi-Fi belongs to, never the network's name or address (only a scrambled code). With the phone's location off, Android hides which Wi-Fi it is, so nothing is kept then. Pause on the trail pauses it. Kept 62 days on this phone.")
    }
}

// ---------------------------------------------------------------- calories

@Composable
private fun CaloriesScreen(s: UiState) = NumberDetail("kcal", s, "Calories burned", above = { CaloriesAbove(s) })

@Composable
private fun CaloriesAbove(s: UiState) {
    val a = LocalActs.current
    val today = DayClock.today(LocalClock.current)
    // 6.0 C-53 (a): the day read for the date on screen (HcFresh), never yesterday's undated day before today's first read
    val d = HcFresh.day(s, s.hist.past?.date ?: today, LocalClock.current.zone)
    val c = air
    Section(if (s.past) "Burned, ${Fmt.date(s.hist.past!!.date, today)}" else "Burned today") {
        val p = miss(s, Perm.HEALTH)
        if (p != null) { NeedsBlock(p); return@Section }
        val total = d?.totalKcal
        if (total == null) { EmptyBlock("Fills in when your band syncs today's calories to Health Connect."); return@Section }
        ValueUnit(Fmt.count(total), "kcal")
        Note("The band's own estimate: what your body used at rest plus moving.")
        Gap()
        Stats(listOfNotNull(
            d.activeKcal?.let { "Moving" to Fmt.kcal(it) },
            // 6.0 C-97: the steps number every page shows (StepsNow)
            (StepsNow.steps(s, s.hist.past?.date ?: today, LocalClock.current.zone) ?: d.steps)?.let { "Steps" to Fmt.count(it) },
            d.distanceM?.let { "Distance" to Fmt.dist(it) },
            d.floors?.let { "Floors" to Fmt.num(it) },
            d.exerciseMin?.let { "Band active time" to Fmt.dur(it) }, // 6.0 P-28: the band's own count, not Active minutes
            // round 6 P-104: the source named, as Record a route names its own
            d.elevationM?.let { CLIMB_BAND to "${Fmt.num(it)} m" },
        ))
    }
    if (!s.past) Section("Burned against eaten") {
        val f = s.burn.ins?.food
        var add by remember { mutableStateOf("") }
        if (f == null || (f.days.none { it.eaten != null } && f.today.eaten == null)) { // 6.0 C-118: today's food counts too
            EmptyBlock("Type what you ate below, or log food in an app that writes to Health Connect, and the gap shows here.")
        } else {
            // 6.0 P-55: ONE burned-today, the band's day total the block above shows; the gap = eaten minus that
            val g0 = f.today
            val g = d?.totalKcal?.let { g0.copy(burned = it) } ?: g0
            Stats(listOfNotNull(
                g.burned?.let { "Burned" to Fmt.kcal(it) },
                "Eaten" to (g.eaten?.let { Fmt.kcal(it) } ?: "–"),
                g.gap?.let { "Gap" to Fmt.change(it, 0, "kcal") },
            ))
            val days = f.days.filter { it.gap != null }
            if (days.size >= 2) {
                Gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.BARS, days.map { it.gap }, days.map { Fmt.date(it.date, today) + if (it.typed) ", typed" else "" }, dateTicks(days.map { it.date }, today),
                        "eaten minus burned, kcal", { Fmt.change(it, 0, "kcal") }, "Calories eaten minus burned on ${days.size} days with food logged.",
                        colors = days.map { if ((it.gap ?: 0.0) < 0) c.good else c.watch },
                    ),
                    sel, { sel = it },
                )
                ClearMapLegend(listOf(RouteInk(c.good, "Under what you burned"), RouteInk(c.watch, "Over")))
            }
            // weekGap is the sum over those days (Burn.foodBalance), kgEst that sum at 7,700 kcal a kilogram
            f.weekGap?.let { Gap(8); Note("Over the last ${f.weekDays} days with food: ${Fmt.change(it, 0, "kcal")} in all, ${Fmt.change(it / f.weekDays.coerceAtLeast(1), 0, "kcal")} a day.") }
            f.kgEst?.let { ToneLine("About ${Fmt.change(it, 2, "kg")} over those ${f.weekDays} days", null) }
            Computed(InfoText(
                "Calories eaten set against calories burned.",
                "Eaten minus burned for each day with food logged; those days added up, and about 7,700 kcal to a kilogram." +
                    (g.gap?.let { " Today: ${Fmt.change(it, 0, "kcal")}." } ?: ""),
                "Burned: the band's estimate. Eaten: what you typed here, else what Health Connect holds.",
                "Both sides are estimates, so watch the trend over weeks, not a single day.",
            ))
        }
        Gap()
        Row(verticalAlignment = Alignment.Bottom) {
            Field(add, { v -> add = v.filter { it.isDigit() }.take(4) }, "Add food, kcal", Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            TonalButton("Add") { add.toIntOrNull()?.let { a.burn(BurnCmd.Food(it)) }; add = "" }
        }
        s.insight?.balance?.takeIf { it.days > 0 }?.let { bal ->
            Gap()
            // round 6 P-95: ONE weight rate on MOVE: the Weight page's (your weigh-ins over 28 days, typed ones too), its window named
            val rate = if (s.past) null else s.burn.ins?.weight?.perWeek
            Note("Last 30 days: food logged on ${bal.days} days" + (bal.kcalIn?.let { ", ${Fmt.kcal(it)} in" } ?: "") + (bal.kcalOut?.let { " and ${Fmt.kcal(it)} out on those days" } ?: "") +
                (rate?.let { "; weight ${Fmt.change(it, 1, "kg")} a week over your weigh-ins of the last 28 days, as Weight shows" } ?: "") + ".")
        }
    }
    val neat = if (s.past) null else s.burn.ins?.neat
    if (neat != null) Section("Everyday movement") {
        val n = neat.today
        Stats(listOfNotNull(
            n?.let { "Today" to Fmt.dur(it.minutes) }, n?.kcal?.let { "Burned by it" to Fmt.kcal(it) },
            neat.avgMin?.let { "Usual day" to Fmt.dur(it.roundToInt()) },
        ))
        if (neat.days.size >= 2) {
            Gap()
            var sel by remember { mutableStateOf<Int?>(null) }
            AirChart(
                ChartData(
                    ChartKind.BARS, neat.days.map { it.minutes.toDouble() }, neat.days.map { Fmt.date(it.date, today) }, dateTicks(neat.days.map { it.date }, today),
                    "minutes", { Fmt.dur(it.roundToInt()) }, "Minutes moving outside workouts each day.",
                ),
                sel, { sel = it },
            )
        }
        Computed(InfoText(
            "The movement of an ordinary day: walking about, stairs, chores, not workouts.",
            "Minutes moving outside your workouts, and the band's active calories minus its workouts' calories." + (n?.let { " Today: ${Fmt.dur(it.minutes)}." } ?: ""),
            "The band's minutes and workouts through Health Connect.",
            "For most people it burns more than workouts do, day after day.",
        ))
    }
    // 4.8 R8 price list, R11 close today's gap; R1 your real daily burn, R9 weekend leak
    PriceCaloriesSections(s)
    ScaleCaloriesSections(s)
}

// ---------------------------------------------------------------- eating and fasting

@Composable
private fun EatingScreen(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val now = clock.millis()
    val today = DayClock.today(clock)
    val b = s.burn
    val f = b.ins?.fasting
    val cfg = b.fastCfg
    DetailScreen("Eating and fasting", null) {
        Section("Fasting clock") {
            val since = f?.since
            val open = f?.windowToday
            when {
                // round 5 C-125: under the past-day banner nothing counts or logs "now"
                s.past -> Note("The fasting clock runs on today only. Your past fasts are in the chart below.")
                since != null -> {
                    val (v, u) = durValue(((now - since) / 60_000).toInt(), "fasted")
                    ValueUnit(v, u)
                    Note("Since your last bite at ${whenWord(since, today)}")
                }
                open != null && open.second == null -> {
                    val (v, u) = durValue(((now - open.first) / 60_000).toInt(), "eating")
                    ValueUnit(v, u)
                    Note("Window open since your first bite at ${hm(open.first)}")
                }
                else -> Note("Tap First bite when you start eating and Last bite when you stop; the clock runs from your last bite.")
            }
            if (!s.past) {
                open?.second?.let { close -> Note("Today's window: ${hm(open.first)}$EN${hm(close)}") }
                Gap()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TonalButton("First bite", modifier = Modifier.weight(1f)) { a.burn(BurnCmd.Fast(true)) }
                    TonalButton("Last bite", modifier = Modifier.weight(1f)) { a.burn(BurnCmd.Fast(false)) }
                }
            }
            Gap()
            Stats(listOfNotNull(
                f?.weekAvgH?.let { "Fast, this week" to Fmt.dur((it * 60).roundToInt()) },
                f?.longestH?.let { "Longest" to Fmt.dur((it * 60).roundToInt()) },
                f?.windowAvgH?.let { "Eating window" to Fmt.dur((it * 60).roundToInt()) },
            ))
            val fasts = f?.fasts?.takeLast(10).orEmpty()
            if (fasts.size >= 2) {
                Gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.BARS, fasts.map { (it.second - it.first) / 3_600_000.0 }, fasts.map { "Until ${Fmt.date(dateOf(it.second), today)}, ${hm(it.second)}" },
                        fasts.indices.filter { it % max(1, fasts.size / 4) == 0 }.map { it to Fmt.dayMonth(dateOf(fasts[it].second)) }, "hours fasted", { Fmt.dur((it * 60).roundToInt()) },
                        "Your last ${fasts.size} fasts, from last bite to first bite.",
                    ),
                    sel, { sel = it },
                )
            }
            SubTitle("Planned eating window")
            RowGroup {
                StepRow("Opens", Fmt.clock(cfg.open), { a.burn(BurnCmd.SetFast(cfg.copy(open = wrapMin(cfg.open - 30)))) }, { a.burn(BurnCmd.SetFast(cfg.copy(open = wrapMin(cfg.open + 30)))) })
                Divider()
                StepRow("Closes", Fmt.clock(cfg.close), { a.burn(BurnCmd.SetFast(cfg.copy(close = wrapMin(cfg.close - 30)))) }, { a.burn(BurnCmd.SetFast(cfg.copy(close = wrapMin(cfg.close + 30)))) })
                Divider()
                SwitchRow("Buzz when it opens and closes", null, cfg.buzz) { a.burn(BurnCmd.SetFast(cfg.copy(buzz = it))) }
            }
        }
        Section("Walks after meals") {
            val walks = b.ins?.walks.orEmpty()
            val bi = b.ins
            if (bi == null || walks.isEmpty()) EmptyBlock("Tap I just ate after a meal; a walk in the hour after shows here.")
            else {
                if (bi.walksAll > 0) { T("${bi.walksDone} of ${bi.walksAll} meals had a walk after", AirType.bodyStrong); Gap(8) }
                RowGroup {
                    walks.takeLast(6).forEachIndexed { i, w ->
                        if (i > 0) Divider()
                        ListRow(
                            "Meal at ${whenWord(w.meal, today)}", if (w.steps > 0) "${Fmt.count(w.steps)} steps in the best 10 minutes" else "No steps counted after",
                            pill = when (w.done) { true -> Tone.GOOD to "Walked"; false -> Tone.NEUTRAL to "No walk"; null -> Tone.NEUTRAL to "Waiting" },
                        )
                    }
                }
            }
            Gap()
            if (!s.past) { TonalButton("I just ate", Icons.Rounded.Restaurant, Modifier.fillMaxWidth()) { a.burn(BurnCmd.Ate) }; Gap() }
            RowGroup {
                SwitchRow("Remind me to walk after meals", if (b.meals.on) "At " + b.meals.times.joinToString(", ") { Fmt.clock(it) } else "Off", b.meals.on) { a.burn(BurnCmd.SetMeals(b.meals.copy(on = it))) }
            }
            Gap(8)
            // 6.0 C-118: the same 800 steps BurnMath.WALK_STEPS counts (a test holds the two together)
            Note("A walk counts when the band or phone counted 800 steps or more in 10 minutes, 15 to 60 minutes after the meal.")
        }
        // 4.8 R5 protein and water, R6 meal clock, R7 craving log
        FoodEatingSections(s)
    }
}

// ---------------------------------------------------------------- weight

@Composable
private fun WeightScreen(s: UiState) = NumberDetail("weight", s, "Weight", above = { WeightAbove(s) })

@Composable
private fun WeightAbove(s: UiState) {
    val a = LocalActs.current
    val today = DayClock.today(LocalClock.current)
    val w = s.burn.ins?.weight
    val weighs = w?.weighs.orEmpty()
    Section("Trend") {
        if (weighs.size < 3) {
            EmptyBlock("The trend, weekly rate and target date show after 3 weigh-ins. ${weighs.size} so far.")
        } else {
            val tr = w!!.trend
            Stats(listOfNotNull(
                // round 5 C-102: Latest = the last weigh-in (as the list below and WEEK); the smoothed value is the Trend
                w.latest?.let { "Latest" to Fmt.kg(it) },
                w.trendKg?.let { "Trend" to Fmt.kg(it) },
                w.perWeek?.let { "Rate, 28 days" to "${Fmt.change(it, 1, "kg")} a week" }, // round 6 C-102: its window named, as Plateau's 14
                w.target?.let { "Target" to Fmt.kg(it) },
                w.eta?.let { "Reached around" to Fmt.date(it, today) },
            ))
            if (tr.size >= 2) {
                Gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.LINE, tr.map { it.second }, tr.map { Fmt.date(it.first, today) }, dateTicks(tr.map { it.first }, today),
                        "kg", { Fmt.kg(it) }, "Your weight trend over ${tr.size} days" + (w.perWeek?.let { ", ${Fmt.change(it, 1, "kg")} a week" } ?: "") + ".",
                        goal = w.target, goalLabel = "Target",
                    ),
                    sel, { sel = it },
                )
            }
            Computed(InfoText(
                "Where your weight is heading, with the day-to-day swings smoothed out.",
                "Latest is your last weigh-in. Trend is a smoothed line through your weigh-ins (10 % a day). Rate is the straight line " +
                    "through your weigh-ins of the last 28 days, the same as the plateau check" + (w.perWeek?.let { " (${Fmt.change(it, 1, "kg")} a week)" } ?: "") +
                    (if (w.target != null) "; the target date is where that rate takes your last weigh-in to your target." else "."),
                "Weigh-ins you typed here and ones logged in Google Health (the band does not weigh).",
                "Water and food move it by a kilogram from day to day; the trend is what counts.",
            ))
        }
    }
    // 4.8 R2 plateau check, R3 waist log, R4 fat and lean split, R9 Monday bump, R10 weigh-in routine
    ScaleWeightSections(s)
    Section("Add a weigh-in") {
        var kg by remember { mutableStateOf("") }
        var target by remember { mutableStateOf(w?.target?.let { Fmt.num(it, 1) } ?: "") }
        Row(verticalAlignment = Alignment.Bottom) {
            Field(kg, { v -> kg = v.filter { it.isDigit() || it == '.' }.take(5) }, "Weight, kg", Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            TonalButton("Add") { kg.toDoubleOrNull()?.let { a.burn(BurnCmd.Weight(it)) }; kg = "" }
        }
        Gap()
        Row(verticalAlignment = Alignment.Bottom) {
            Field(target, { v -> target = v.filter { it.isDigit() || it == '.' }.take(5) }, "Target, kg", Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            TonalButton(if (target.isEmpty()) "Clear" else "Set") { a.burn(BurnCmd.Target(target.toDoubleOrNull())) }
        }
        if (weighs.isNotEmpty()) {
            SubTitle("Latest weigh-ins")
            ValueRows(weighs.takeLast(5).reversed().map { Triple(Fmt.date(it.date, today), if (it.typed) "Typed here" else "From ${it.origin ?: "Google Health"}", Fmt.kg(it.kg)) })
        }
        Gap(8)
        // round 6 C-128: the sheet only where Health Connect can run; else its Install / Update step (Turn on)
        if (HcGate.app(s.setup.snap)) TextButton("Read weigh-ins from Health Connect") { a.burn(BurnCmd.AllowWeight) }
        else NeedsBlock(Perm.HEALTH)
    }
}

// ---------------------------------------------------------------- phone sensors

@Composable
private fun SensorsScreen(s: UiState) {
    val clock = LocalClock.current
    val today = DayClock.today(clock)
    val feed = LocalMotion.current
    val c = air
    DetailScreen("Phone sensors", null) {
        miss(s, Perm.ACTIVITY)?.let { NeedsBlock(it) }
        Section("Doing now") {
            val doing = s.doing
            if (doing == null) { EmptyBlock("Shows once the phone sees you move or sit."); return@Section }
            ValueUnit(cap(doing.label), "")
            s.marks.lastOrNull()?.let { m ->
                Note("Since ${whenWord(m.t, today)} · " + if (m.src == 'g') "from Android's activity recognition" else "the phone's own guess from speed, steps and movement")
            }
            s.doingNote?.let { Note(it) }
        }
        Section("Steps a minute") {
            if (!s.hasStepSensor) { Note("This phone has no step detector."); return@Section }
            ValueUnit(s.spm?.toString() ?: "–", "steps a minute")
            val bps = Cadence.beatsPerStep(s.bpm?.takeIf { s.connected }, s.spm)
            if (bps != null) {
                Gap(8)
                Stats(listOf("Heartbeats a step" to Fmt.num(bps, 2)))
                Computed(InfoText(
                    "How many heartbeats each step takes right now.",
                    "The band's live heart rate over the phone's steps a minute: ${s.bpm} over ${s.spm} = ${Fmt.num(bps, 2)}.",
                    "The band's live heart rate and this phone's step detector.",
                    "At the same pace, fewer beats a step means an easier walk for your heart.",
                ))
            }
            val h = s.spmHistory.takeLast(120)
            if (h.size >= 2) {
                Gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.LINE, h.map { it.toDouble() }, h.indices.map { "${h.size - 1 - it} s ago" }, listOf(0 to "${(h.size + 59) / 60} min ago", h.lastIndex to "Now"),
                        "steps a minute", { "${it.roundToInt()} a minute" }, "Your steps a minute over the last ${(h.size + 59) / 60} min.",
                        yMin = 0.0,
                    ),
                    sel, { sel = it }, plot = 140.dp,
                )
            } else Note("Walk with the phone and your pace shows here over the last 2 minutes.")
        }
        Section("Motion") {
            if (feed == null || feed.na == 0L) { EmptyBlock("Motion shows while this screen is open: tilt, the force of each movement and turning."); return@Section }
            MotionPanel(feed, s.hasGyro, c)
        }
        PhoneSensorsMore(s)
        // 4.4 C19: indoor pace from cadence and your stride
        IndoorPaceSection(s)
        // 4.10 T10 phone held low
        PhoneLowSection(s)
        // 4.12 Q6 range-of-motion angles, the phone as an angle gauge
        RomSection(s)
    }
}

/** The phone's own motion: tilt from gravity, total force with its peak, and three-axis lines (accelerometer, gyroscope). */
@Composable
private fun MotionPanel(feed: MotionFeed, gyro: Boolean, c: AirColors) {
    val still = LocalStill.current
    var tick by remember { mutableLongStateOf(0L) }
    // 5.1.3: only while Air Live is on screen (a delay() loop goes on after the screen goes off, 10 times a second)
    val started = rememberStarted()
    LaunchedEffect(feed, still, started) { if (!still && started) while (true) { delay(100); tick++ } }
    val i = if (tick >= 0) feed.a(0) else -1
    if (i < 0) return
    val ax = feed.ax[i]; val ay = feed.ay[i]; val az = feed.az[i]
    val g = sqrt(ax * ax + ay * ay + az * az)
    val tilt = if (g > 0.05f) Math.toDegrees(acos((az / g).coerceIn(-1f, 1f).toDouble())) else 0.0
    Stats(listOf(
        "Tilt from flat" to "${tilt.roundToInt()}°",
        "Force now" to "${Fmt.num(g.toDouble(), 2)} g",
        "Peak, 2.5 s" to "${Fmt.num(feed.peakG().toDouble(), 2)} g",
        "Readings" to "${feed.hz()} a second",
    ))
    Gap()
    T("Movement, gravity removed", AirType.titleS)
    Gap(8)
    Trace(feed, false, c, tick, "g", "Movement of the phone along its three axes, gravity removed.")
    if (gyro) {
        Gap()
        T("Turning", AirType.titleS)
        Gap(8)
        Trace(feed, true, c, tick, "rad/s", "How fast the phone turns about its three axes.")
    } else {
        Gap(8)
        Note("This phone has no gyroscope, so turning is not shown.")
    }
    Gap(8)
    ClearMapLegend(listOf(RouteInk(c.series, "Across (x)"), RouteInk(c.z[3], "Along (y)", dashed = true), RouteInk(c.good, "Through the screen (z)")))
}

/** The newest 2.5 s of three axes as lines, with both axes (unit above). The motion feed is live; no kit chart draws it. */
@Composable
private fun Trace(feed: MotionFeed, gyro: Boolean, c: AirColors, tick: Long, unit: String, talk: String) {
    val tm = rememberTextMeasurer()
    val axis = AirType.secondary.copy(color = c.text2)
    CappedScale(1.3f) {
        Column {
            T(unit, AirType.secondary, color = c.text2)
            Spacer(Modifier.height(4.dp))
            Canvas(Modifier.fillMaxWidth().height(150.dp).clearAndSetSemantics { contentDescription = talk }) {
                if (tick < 0) return@Canvas
                val n = min(if (gyro) feed.ng else feed.na, 250L).toInt()
                val left = 40.dp.toPx()
                val bottom = size.height - 20.dp.toPx()
                val top = 12.dp.toPx()
                var peak = 0.2f
                for (k in 0 until n) {
                    val j = if (gyro) feed.g(k) else feed.a(k)
                    if (j < 0) break
                    val xs = if (gyro) floatArrayOf(feed.gx[j], feed.gy[j], feed.gz[j]) else floatArrayOf(feed.lx[j], feed.ly[j], feed.lz[j])
                    for (v in xs) peak = max(peak, abs(v))
                }
                val span = listOf(0.25f, 0.5f, 1f, 2f, 4f, 8f, 16f).first { it >= peak }
                fun y(v: Float) = top + (bottom - top) * (0.5f - v / (2 * span))
                for (tv in listOf(-span, 0f, span)) {
                    drawLine(c.grid, Offset(left, y(tv)), Offset(size.width, y(tv)), 1.dp.toPx())
                    val l = tm.measure(Fmt.num(tv.toDouble(), if (span < 1f) 2 else 0), axis)
                    drawText(l, topLeft = Offset(left - l.size.width - 6.dp.toPx(), y(tv) - l.size.height / 2f))
                }
                val lx = tm.measure("2.5 s ago", axis)
                drawText(lx, topLeft = Offset(left, bottom + 2.dp.toPx()))
                val ln = tm.measure("Now", axis)
                drawText(ln, topLeft = Offset(size.width - ln.size.width, bottom + 2.dp.toPx()))
                if (n < 2) return@Canvas
                val inks = listOf(c.series to null, c.z[3] to PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx())), c.good to null)
                for ((ax, ink) in inks.withIndex()) {
                    val path = androidx.compose.ui.graphics.Path()
                    for (k in 0 until n) {
                        val j = if (gyro) feed.g(k) else feed.a(k)
                        if (j < 0) break
                        val v = if (gyro) listOf(feed.gx, feed.gy, feed.gz)[ax][j] else listOf(feed.lx, feed.ly, feed.lz)[ax][j]
                        val x = size.width - (size.width - left) * k / (n - 1).toFloat()
                        if (k == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
                    }
                    drawPath(path, ink.first, style = Stroke(2.dp.toPx(), pathEffect = ink.second))
                }
            }
        }
    }
}
