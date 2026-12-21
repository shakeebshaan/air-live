package app.small.airlive

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Weekend
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * 4.0 CLEAR, fork A: the Today and Heart tabs (IA.md 2) and the helpers the Heart details share (ClearHeart.kt).
 * Every number comes from the band, Health Connect or the app's own work on this phone; no data = the empty words.
 */

/** Every Heart detail id this file and ClearHeart.kt draw (IA.md 3). Quick log is an action card with no screen. */
val HEART_IDS = setOf("readiness", "live", "zones", "history", "hrv", "stress", "recovery", "fitness", "alerts", "context", "heartgraph")

@Composable
fun HeartDetail(id: String, s: UiState) = when (id) {
    "readiness" -> ReadinessScreen(s)
    "live" -> RlHeartNowScreen(s) // 6.0 C-89: one now page (Live heart); the old Heart now is reachable from nowhere
    "zones" -> ZonesScreen(s)
    "history" -> NumberDetail("rest", s)
    "hrv" -> HrvScreen(s)
    "stress" -> StressScreen(s)
    "recovery" -> RecoveryScreen(s)
    "fitness" -> FitnessScreen(s)
    "alerts" -> AlertsScreen(s)
    "heartgraph" -> HeartGraphScreen(s)
    else -> ContextScreen(s)
}

// ---------------------------------------------------------------- what the Heart screens share

/** "Now" for the screens: the evening of a past day while one is open, else the app's clock (fixed in renders). */
@Composable
@ReadOnlyComposable
internal fun heartNowAt(s: UiState): Instant = s.hist.past?.day?.readAt ?: Instant.now(LocalClock.current)

/** The day the screens show (a past day's date while one is open; 4.13 V10: else the day you are living, DayClock). */
@Composable
@ReadOnlyComposable
internal fun heartToday(s: UiState): LocalDate = s.hist.past?.date ?: DayClock.today(LocalClock.current)

internal val heartZone: ZoneId get() = ZoneId.systemDefault()

/** 6.0 C-51: a beat older than this is not "now". */
internal const val LIVE_STALE_S = 5

/**
 * A live reading on show (and no past day is open): the band linked, or (4.6 Y6) the simulated source running, with a
 * beat under [LIVE_STALE_S] seconds old and the band not reporting it is off the skin (6.0 C-51: an old bpm is never
 * shown as live while the link holds with no beats, or the band lies on the table).
 */
internal fun heartLive(s: UiState): Boolean =
    !s.past && (s.connected || s.out.guard.sim) && s.bpm != null && s.hrStaleS < LIVE_STALE_S && s.contact != false

/** "Mon 16 Nov" against the app's clock (the year only when it is not this one). */
@Composable
@ReadOnlyComposable
internal fun heartDate(d: LocalDate): String = Fmt.date(d, LocalDate.now(LocalClock.current))

internal fun heartClock(t: Instant): String = Fmt.clock(t.atZone(heartZone).toLocalTime())
internal fun heartClock(ms: Long): String = heartClock(Instant.ofEpochMilli(ms))

/** The insights' own words, set in the app's formats: a real minus sign and a thin space before %. */
internal fun heartWords(t: String): String =
    t.replace(Regex("(?<![\\w.])-(?=\\d)"), "−").replace(Regex("(\\d) %"), "$1 %").replace(Regex("(\\d)%"), "$1 %")

/** "Zone 2 · Easy" words for a bpm (null without zones). */
internal fun heartZoneWord(z: Zones?, bpm: Int): String? = z?.let { ZONE_WORDS[it.zoneOf(bpm)] }

/** The readiness call in words: the headline and the advice sentence (F1, F26). */
internal fun readinessWords(ad: Advice?, r: Readiness?): Pair<String, String>? {
    val call = ad?.call ?: r?.label?.let { if (it == "READY") "STEADY" else if (it == "STEADY") "STEADY" else "EASY" } ?: return null
    return when (call) {
        "PUSH" -> "Ready for a hard day" to "A hard workout is fine today."
        "EASY" -> "Take it easy today" to "Keep it light: walk, stretch, sleep early."
        else -> "Ready for a normal day" to "Train as planned, nothing extra."
    }
}

/** The readiness pill: round 6 P-94: the one verdict's word (ReadyWords), never Good / Low beside another call. */
internal fun readinessPill(r: Readiness, off: Boolean, ad: Advice? = null): Pair<Tone, String> = ReadyWords.pill(r, off, ad)

/** The stress score's pill (higher = handling it better). */
internal fun stressPill(score: Int): Pair<Tone, String> = when {
    score >= 67 -> Tone.GOOD to "Good"
    score >= 34 -> Tone.NEUTRAL to "Fair"
    else -> Tone.WATCH to "Watch"
}

/** The HRV 7-night status (the 7-night average against your range) as a tone, a pill word and "below your range (40–48 ms)". */
internal fun hrvStatusWords(hs: HrvStatus): Triple<Tone, String, String> {
    val band = Fmt.range(hs.norm.lo, hs.norm.hi)
    return when (hs.label) {
        "BELOW YOUR RANGE" -> Triple(Tone.WATCH, "Low", "below your range ($band ms)")
        "ABOVE YOUR RANGE" -> Triple(Tone.NEUTRAL, "High", "above your range ($band ms)")
        else -> Triple(Tone.GOOD, "Balanced", "within your range ($band ms)")
    }
}

/** "Worked out on this phone (i)": the source line of a number Air Live computes; the (i) opens how. */
@Composable
internal fun WorkedOut(info: InfoText) {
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

/** A small label over a value (Low / Average / High under a chart). */
@Composable
internal fun HeartStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        T(label, AirType.secondary, color = air.text2)
        T(value, AirType.bodyStrong)
    }
}

// ---------------------------------------------------------------- Today (IA.md 2: 9 cards, contextual ones by their rule)

@Composable
fun TodayTab(s: UiState) {
    // 5.0: REDLINE's Today is the race-day board (RedlineToday.kt); the cards stay one row away
    if (LookNow.redline) { RlTodayTab(s); return }
    val ins = s.insight
    val health = needs("readiness", s)
    val r = ins?.readiness?.takeIf { health == null }
    val words = if (health == null) readinessWords(ins?.advice, r) else null
    val today = heartToday(s)
    val headline = when {
        words != null -> words.first
        health != null -> "Turn on Health Connect to see your day"
        StepsNow.steps(s, today, heartZone) != null -> "${Fmt.count(StepsNow.steps(s, today, heartZone)!!)} steps so far" // 6.0 C-56
        s.history == null && (ins == null || ins.days == 0) -> "Welcome. Your first numbers arrive tonight"
        else -> "Your day so far"
    }
    val sub = heartDate(today) + if (r != null) " · based on last night" else ""
    // 4.5 U1: the headline is the number furthest from its usual (the Today board's), else the readiness call
    val h = if (s.past) null else todayHeadline(s, LocalClock.current.millis())
    TabScreen(0, s, h?.first ?: headline, h?.second ?: sub) {
        // 4.5 V6 pin board, U13 moments of the day: the Today board orders the cards. 4.13 U12: a second view of Today as
        // four questions (the switch on top; the cards stay the default view). 5.2 G-c, G26: Body weather on Today (off by
        // default) puts this morning's sky above them
        TodaySky(s)
        if (TodayViewSwitch(s)) FourQuestions(s) else TodayCards(s)
    }
}

/**
 * 4.5: every Today card by its id, in the default order, with the name the pin board (V6, Settings > Today layout)
 * shows. A contextual card draws nothing when it does not apply (a past day hides the live ones).
 */
val TODAY_CARDS: List<Pair<String, String>> = listOf(
    "sharing" to "Share heart rate check",
    "readiness" to "Readiness",
    "heartnow" to "Heart now",
    "dashboard" to "Everything dashboard",
    "promise" to "Today's promise",
    "floor" to "Your floor",
    "experiment" to "Experiment",
    "steps" to "Steps",
    "pace" to "Pace against your usual",
    "lastnight" to "Last night",
    "firsthour" to "Your first hour",
    // 5.2 B1: T13 the look-alike morning, N8 the day after an event (both lead the morning, U13)
    "lookalike" to "Last time you looked like this",
    "aftermath" to "After yesterday",
    "effort" to "Workout advice",
    "workout" to "Workout result",
    "games" to "Games",
    "move" to "Move reminder",
    "closegap" to "Close today's gap",
    "meeting" to "Next meeting",
    "besthour" to "Best hour to go out",
    "bestslot" to "Best slot today",
    "fact" to "Fact of the day",
    "dayssince" to "Days since",
    "week" to "Your week",
    "weekcatch" to "Week catch-up",
    "moved" to "What moved this month",
    "onthisday" to "On this day",
    "year" to "Your year",
    "spikes" to "Unexplained spikes",
    "daysentence" to "Your day in one line",
    "sleepop" to "Tonight's sleep",
    "datacheck" to "Tonight's data check",
    "quicklog" to "Quick log",
    "ai" to "AI insights",
    "checkup" to "Check-up day",
)

/** 4.5: one Today card by its id ([TODAY_CARDS]). */
@Composable
fun TodayCard(id: String, s: UiState) {
    when (id) {
        "readiness" -> GuessOrReadiness(s) { ReadinessCard(s) }
        "heartnow" -> if (!s.past) HeartNowCard(s, onToday = true)
        "steps" -> StepsCard(s)
        "lastnight" -> LastNightCard(s)
        "move" -> if (!s.past) MoveCard(s)
        "meeting" -> if (!s.past) MeetingCard(s)
        "week" -> WeekCard(s)
        "onthisday" -> OnThisDayCard(s)
        // 4.13 V4: on the first days of a month only
        "moved" -> if (!s.past) MovedMonthTodayCard(s)
        "quicklog" -> if (!s.past) QuickLogCard(s)
        "ai" -> if (!s.past) AiTodayCard(s)
        // 4.11 U8: on the month's check-up day only
        "checkup" -> if (!s.past) CheckupTodayCard(s)
        // 4.5, fork E: the evening and the band
        "sharing" -> if (!s.past) ShareGuardCard(s)
        "sleepop" -> if (!s.past) SleepOpportunityCard(s)
        "datacheck" -> if (!s.past) DataCheckCard(s)
        // 4.5, fork T: the Today board
        "fact" -> if (!s.past) FactCard(s)
        "year" -> if (!s.past) YearCard(s)
        "effort" -> if (!s.past) EffortCard(s)
        "workout" -> if (!s.past) WorkoutResultCard(s)
        "daysentence" -> if (!s.past) DaySentenceCard(s)
        // 4.5, fork P: the day's plans
        "promise" -> if (!s.past) PromiseCard(s)
        "floor" -> if (!s.past) FloorCard(s)
        "besthour" -> if (!s.past) BestHourCard(s)
        "bestslot" -> if (!s.past) BestSlotCard(s)
        "dayssince" -> if (!s.past) DaysSinceCard(s)
        "spikes" -> if (!s.past) SpikesCard(s)
        // 4.7, fork X: the running experiment (N1, N2), on Sundays the offers (N4)
        "experiment" -> if (!s.past) ExperimentTodayCard(s)
        // 4.8, fork M: R11 close today's gap (evenings)
        "closegap" -> if (!s.past) CloseGapTodayCard(s)
        // 4.9, fork H: T15 your first hour (mornings)
        "firsthour" -> if (!s.past) FirstHourTodayCard(s)
        // 5.2 B1: T13 mornings (ClearPulse.kt), N8 the day after an event (ClearAftermath.kt)
        "lookalike" -> if (!s.past) LookAlikeTodayCard(s)
        "aftermath" -> if (!s.past) AfterTodayCard(s)
        // 4.14b: X22 the dashboard (fork E), X11-X13 pace and X15 the week (fork C), the day games (fork B)
        "dashboard" -> if (!s.past) DashTodayCard(s)
        "pace" -> if (!s.past) PaceTodayCard(s)
        "weekcatch" -> if (!s.past) WeekCatchTodayCard(s)
        "games" -> if (!s.past) GamesTodayCard(s)
    }
}

@Composable
private fun ReadinessCard(s: UiState) {
    val nav = LocalNav.current
    val ins = s.insight
    val r = ins?.readiness
    val need = needs("readiness", s)
    val state = when {
        need != null -> CardState.Needs(need)
        ins == null && s.hcError != null -> CardState.Error()
        ins == null && (s.hc == HcState.READING || s.hc == HcState.UNKNOWN) -> CardState.Loading
        r == null -> CardState.Empty("Needs 7 nights of HRV or resting heart rate · ${ins?.baseNights ?: 0} so far")
        else -> CardState.Normal
    }
    val words = readinessWords(ins?.advice, r)
    val today = heartToday(s)
    val from = r?.date?.takeIf { it != today }?.let { "From ${heartDate(it)} · " } ?: ""
    SummaryCard(
        Icons.Rounded.Bolt, "Readiness", r?.score?.toString(),
        status = r?.let { readinessPill(it, ins?.offDay != null, ins?.advice) },
        line = from + (if (ins?.offDay != null) "Off-day signs this morning. " else "") + (words?.second ?: ""),
        lineTone = if (ins?.offDay != null) Tone.WATCH else null,
        state = state,
    ) { nav.open("readiness") }
}

/** Heart now on Today (resting beside it) and on Heart (zone and % of reserve). */
@Composable
private fun HeartNowCard(s: UiState, onToday: Boolean) {
    val nav = LocalNav.current
    val bpm = s.bpm
    val z = s.zones
    val rest = s.day?.restingHr?.takeIf { needs("history", s) == null }
    val need = needs("live", s)
    val state = when {
        need != null && !s.connected -> CardState.Needs(need)
        // 6.0 C-51: an old or off-the-skin reading is no reading
        !heartLive(s) -> CardState.NoReading
        else -> CardState.Normal
    }
    val zoneLine = bpm?.let { b -> z?.let { "Zone ${it.zoneOf(b)} · ${ZONE_WORDS[it.zoneOf(b)]}".replace("Zone 0 · ", "") } }
    val line = if (bpm == null) null else if (onToday) listOfNotNull(zoneLine, rest?.let { "resting $it" }).joinToString(" · ")
    else listOfNotNull(zoneLine, z?.let { "${Fmt.pct(it.hrr(bpm))} of reserve" }, if (z == null) "set your age for zones" else null).joinToString(" · ")
    SummaryCard(
        Icons.Rounded.Favorite, "Heart now", bpm?.toString(), "bpm",
        status = Tone.NEUTRAL to "Live",
        line = line?.ifEmpty { null },
        spark = s.hrHistory.takeLast(90).map { it.toDouble() },
        source = if (onToday) null else "From your band · live",
        state = state,
    ) { nav.open("live") }
}

/** G24: the Steps goal bar, on the Today card and in the Steps page header. */
internal const val GROW_STEPS = "grow:steps-goal"

@Composable
private fun StepsCard(s: UiState) {
    val nav = LocalNav.current
    val h = s.day
    val goal = stepGoal(s)
    val need = needs("steps", s)
    // Round 5 C-97: the number MOVE shows (the phone's steps added where they are higher), not the band's alone
    val steps = StepsNow.steps(s, heartToday(s), LocalClock.current.zone)
    val fc = StepsNow.forecastOf(s, heartToday(s), LocalClock.current.zone, goal) // round 6 C-97 / C-129: the forecast MOVE shows
    val state = when {
        need != null -> CardState.Needs(need)
        h == null && s.hcError != null -> CardState.Error()
        steps == null -> CardState.Empty("Wear your band; your steps show here after it syncs.")
        else -> CardState.Normal
    }
    // 4.6 W2: a tagged day pauses the goal
    val pause = DayTags.goalPause(heartToday(s), s.out.tags.tags)
    val line = if (pause != null) listOfNotNull(pause, h?.distanceM?.let { Fmt.dist(it) }).joinToString(" · ") else listOfNotNull(
        "of ${Fmt.count(goal)}",
        if (fc != null && steps != null && steps < goal) "on pace for ${Fmt.count(fc.projected)}" else h?.distanceM?.let { Fmt.dist(it) },
    ).joinToString(" · ")
    SummaryCard(
        Icons.AutoMirrored.Rounded.DirectionsWalk, "Steps", steps?.let { Fmt.count(it) }, "steps",
        line = line, progress = if (pause != null) null else steps?.let { it.toFloat() / goal }, progressDone = pause == null && (steps ?: 0) >= goal, state = state,
        // 4.5 W8: "Fresh as of 14:05" when the band's newest synced record is old
        source = if (s.past) null else freshAsOf(s, LocalClock.current.millis()),
        grow = GROW_STEPS,
    ) { nav.open("steps") }
}

@Composable
private fun LastNightCard(s: UiState) {
    val nav = LocalNav.current
    val h = s.day
    val need = needs("night", s)
    val asleep = h?.sleepMin
    val sc = s.insight?.sleepScore?.takeIf { it.date == heartToday(s) }
    val state = when {
        need != null -> CardState.Needs(need)
        asleep == null -> CardState.Empty("Wear your band tonight; your sleep shows here in the morning.")
        else -> CardState.Normal
    }
    val span = if (h?.sleepStart != null && h.sleepEnd != null) "${heartClock(h.sleepStart)} to ${heartClock(h.sleepEnd)}" else null
    SummaryCard(
        Icons.Rounded.Bedtime, "Last night", asleep?.let { Fmt.dur(it) },
        status = sc?.let { if (it.score >= 75) Tone.GOOD to "Good" else if (it.score >= 55) Tone.NEUTRAL to "Fair" else Tone.WATCH to "Watch" },
        line = listOfNotNull("asleep", span, sc?.let { "score ${it.score}" }).joinToString(" · "),
        source = if (s.past) null else freshAsOf(s, LocalClock.current.millis()),
        state = state,
    ) { nav.open("night") }
}

/** Contextual: only while you have been still past your alert time (outside quiet hours). */
@Composable
private fun MoveCard(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val b = s.burn
    val sn = b.stillNow ?: return
    if (!b.still.on || sn.quiet != null || sn.stillMin < b.still.minutes || b.live != null) return
    SummaryCard(
        Icons.Rounded.Weekend, "Move reminder", Fmt.dur(sn.stillMin),
        status = Tone.WATCH to "Still",
        line = "still · your alert is after ${Fmt.dur(b.still.minutes)}. Get up: a circuit or 2 minutes of walking.",
        action = CardAction("Start circuit") { a.burn(BurnCmd.Start); nav.open("circuit-run") },
    ) { nav.open("move") }
}

/** Contextual: only in the 2 hours before a calendar event. */
@Composable
private fun MeetingCard(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val p = s.phone
    val m = p.nextMeeting ?: return
    if (!p.calendar) return
    val now = heartNowAt(s).toEpochMilli()
    val inMin = ((m.start - now) / 60_000).toInt()
    if (m.start <= now || inMin > 120) return
    SummaryCard(
        Icons.Rounded.Event, "Next meeting", "in ${Fmt.dur(inMin)}",
        line = "${m.title} at ${heartClock(m.start)} · breathe for 1 minute first",
        action = CardAction("Breathe for 1 minute") { a.phone(PhoneCmd.Breathe); nav.open("context") },
    ) { nav.open("context") }
}

/** Contextual: Sundays (the weekly story) and Mondays (the fat-loss week). */
@Composable
private fun WeekCard(s: UiState) {
    val nav = LocalNav.current
    val ins = s.insight ?: return
    val st = ins.story ?: return
    val dow = ins.today.dayOfWeek
    if (dow != DayOfWeek.SUNDAY && dow != DayOfWeek.MONDAY) return
    // Round 5 C-97: the story's own count: merged steps, each day at its own goal, today once it reaches it
    val zone = LocalClock.current.zone
    val today = ins.today
    val open = if (s.past) null else today
    val by = GoalDays.steps(s, ins.year, open, zone)
    val goalOf = stepGoalOf(s)
    val days = (0L..6L).map { st.from.plusDays(it) }
    if (days.none { !it.isAfter(today) && by[it] != null }) return
    val (over, counted) = GoalDays.count(by, days, today, open, goalOf)
    val goals = days.filter { !it.isAfter(today) }.map(goalOf)
    val burn = s.burn.ins?.week?.takeIf { dow == DayOfWeek.MONDAY }
    val line = "days " + GoalDays.atGoal(goals) + if (dow == DayOfWeek.SUNDAY) " · weekly story ready" else
        " last week · fat-loss week ready" + (burn?.burnMin?.let { " · ${Fmt.dur(it)} in your fat-burn band" } ?: "")
    SummaryCard(Icons.Rounded.DateRange, "Your week", "$over of $counted", line = line) { nav.open("week") }
}

/** Contextual: only when a month or a year ago has data. */
@Composable
private fun OnThisDayCard(s: UiState) {
    val nav = LocalNav.current
    val o = s.insight?.onThisDay ?: return
    val (rec, ago) = o.year?.takeIf { it.steps != null || it.rest != null }?.let { it to "1 year ago" }
        ?: o.month?.takeIf { it.steps != null || it.rest != null }?.let { it to "1 month ago" } ?: return
    val line = listOfNotNull(
        heartDate(rec.date), rec.steps?.let { "${Fmt.count(it)} steps" }, rec.rest?.let { "resting ${it.roundToInt()}" },
    ).joinToString(" · ")
    SummaryCard(Icons.Rounded.History, "On this day", ago, line = line) { nav.open("day") }
}

/** The Quick log action card (E16, PHONE-11, -12): each chip logs with the time; no detail screen. */
@OptIn(ExperimentalLayoutApi::class)
/**
 * Round 6 C-150: the Quick log taps of [day] by DayClock's day (as Undo counts them), so a tap at 01:00 with the day
 * ending at 04:00 counts on the day you are living, never on the calendar date's.
 */
internal fun tapsOn(habits: List<Pair<Long, String>>, day: LocalDate, zone: ZoneId, end: Int = DayClock.endMin): List<Pair<Long, String>> =
    habits.filter { DayClock.dayOfMs(it.first, zone, end) == day }

@Composable
private fun QuickLogCard(s: UiState) {
    val a = LocalActs.current
    val p = s.phone
    val today = heartToday(s)
    val todays = tapsOn(p.habits, today, heartZone)
    val mood = todays.lastOrNull { it.second.startsWith("mood") }?.second?.removePrefix("mood")?.toIntOrNull()
    Column(Modifier.fillMaxWidth().heightIn(min = 112.dp).clip(Radius.card).background(air.surface).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.EditNote, null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T("Quick log", AirType.titleS, Modifier.weight(1f).semantics { heading() })
            // 6.0 C-138: Undo only while the day you are living has a tap to take back
            if (PhoneMath.undoToday(p.habits, DayClock.today(LocalClock.current), heartZone) != null) TextButton("Undo") { a.phone(PhoneCmd.UndoHabit) }
        }
        Note(if (todays.isEmpty()) "A tap logs it with the time. It feeds What helps your sleep." else "${todays.size} logged today. A tap logs it with the time.")
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((k, label) in PhoneMath.HABITS) {
                val n = todays.count { it.second == k }
                LogChip(label, n, "$label, logged $n ${if (n == 1) "time" else "times"} today. Double tap to log.") { a.phone(PhoneCmd.Habit(k)) }
            }
        }
        // 4.7 N9: the log buttons you added yourself
        OwnLogChips(s)
        // 4.8 R7 craving, R12 doses due today
        FoodLogChips(s)
        // 4.13 V7: a short note on today (shows as a dot on every chart)
        NoteQuickRow(s)
        Spacer(Modifier.height(8.dp))
        T("Mood", AirType.label, color = air.text2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (i in 1..5) {
                val word = listOf("Low", "Flat", "OK", "Good", "Great")[i - 1]
                LogChip("$i $word", if (mood == i) 1 else 0, "Mood $i of 5, $word" + (if (mood == i) ", chosen today" else "") + ". Double tap to log.", count = false) { a.phone(PhoneCmd.Habit("mood$i")) }
            }
        }
        // round 7 P-118: the morning ratings log this morning's mood too (rateActs: one input, both stores); it says so
        todayGuess(s)?.takeIf { it.ready == mood }?.let { g -> Note("From your morning ratings: you felt ${g.ready} of 5") }
    }
}

/** A log chip: outlined, accentC once logged today with the count beside the word. */
@Composable
private fun LogChip(text: String, n: Int, talk: String, count: Boolean = true, onClick: () -> Unit) {
    val on = n > 0
    Box(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Log", onClick = onClick).clearAndSetSemantics { contentDescription = talk },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.heightIn(min = 40.dp).clip(Radius.full).background(if (on) air.accentC else air.surface)
                .then(if (on) Modifier else Modifier.border(1.dp, air.outline, Radius.full)).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T(text, AirType.label, color = if (on) air.onAccentC else air.text, maxLines = 1)
            if (on && count) { Spacer(Modifier.width(6.dp)); T("$n", AirType.label, color = air.onAccentC) }
        }
    }
}

// ---------------------------------------------------------------- Heart (IA.md 2: cards 1-8; Heart tests arrives in 4.1)

@Composable
fun HeartTab(s: UiState) {
    // 4.15.3 (user ask, 13 Dec "Very clutered ... rewamp the entire"): the live panel says the bpm, so no headline sentence;
    // the old cards' screens stay where they were, reached from the tiles and rows (ClearHeartHome.kt)
    if (LookNow.redline) TabScreen(1, s, "", null, bar = rlHeartBar(s)) { RlHeartHome(s) }
    else TabScreen(1, s, "", null) { HeartHome(s) }
}

/** 4.1a: the all-day graph on the Heart tab, under Heart now. */
@Composable
private fun HeartAllDay(s: UiState) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("Heart all day", AirType.titleM, Modifier.weight(1f).semantics { heading() })
            IconTarget(Icons.Rounded.Info, "How it is worked out") { nav.info(dayHeartInfo(s)) }
        }
        Spacer(Modifier.height(8.dp))
        DayHeartCard(s)
    }
}

@Composable
private fun RestingCard(s: UiState) {
    val nav = LocalNav.current
    val rest = s.day?.restingHr
    // 5.2 row 16 (P-16): the one usual (YourUsual.rest), as the Heart tab, Trends and the headline judge it
    val vs = YourUsual.rest(s)
    val need = needs("history", s)
    SummaryCard(
        Icons.Rounded.FavoriteBorder, "Resting heart rate", rest?.toString(), "bpm",
        status = vs?.let { it.tone to it.word },
        line = rest?.let { vs?.line ?: if (s.past) "from your band that morning" else "from your band this morning" },
        lineTone = vs?.tone,
        spark = s.insight?.year?.takeLast(30)?.map { it.rest },
        state = when {
            need != null -> CardState.Needs(need)
            rest == null -> CardState.Empty("Your band works this out each morning; it shows here after it syncs.")
            else -> CardState.Normal
        },
    ) { nav.open("history") }
}

@Composable
private fun HrvCard(s: UiState) {
    val nav = LocalNav.current
    // round 7 C-155: the band's HRV only when its own row is last night's (never an older night's as "last night")
    val v = s.day?.let { d -> if (s.past) d.hrvMs else HeartFacts.onNight(d.hrvMs, d.hrvEnd, heartToday(s), d.sleepStart?.let { a -> d.sleepEnd?.let { e -> Sleep(a, e, 0) } }, heartZone) }
    val hs = s.insight?.hrvStatus
    val w = hs?.let { hrvStatusWords(it) }
    val need = needs("hrv", s)
    SummaryCard(
        Icons.AutoMirrored.Rounded.ShowChart, "Heart rate variability", v?.roundToInt()?.toString(), "ms",
        line = (if (v != null) "last night · " else "") +
            (w?.let { "7-night average ${hs.avg7.roundToInt()} ms, ${it.third}" } ?: "the 7-night status needs 5 of the last 7 nights"),
        lineTone = w?.first,
        spark = hs?.rolling?.takeLast(30)?.map { it.value },
        state = when {
            need != null -> CardState.Needs(need)
            v == null && hs == null -> CardState.Empty("Your band measures it while you sleep; it shows here in the morning.")
            else -> CardState.Normal
        },
    ) { nav.open("hrv") }
}

@Composable
private fun StressCard(s: UiState) {
    val nav = LocalNav.current
    val ins = s.insight
    val ss = ins?.stressScore
    val mins = ins?.stressToday
    val need = needs("stress", s)
    val line = listOfNotNull(
        mins?.let { "$it stressed minutes " + (if (s.past) "that day" else "today") + (ins?.stressUsual?.let { u -> " (usual $u)" } ?: "") },
        if (ss != null) "higher = handling it better" else null,
    ).joinToString(" · ")
    SummaryCard(
        Icons.Rounded.SelfImprovement, "Stress", ss?.score?.toString() ?: mins?.toString(), if (ss == null && mins != null) "min" else "",
        status = ss?.let { stressPill(it.score) },
        line = line.ifEmpty { null },
        state = when {
            need != null -> CardState.Needs(need)
            ss == null && mins == null -> CardState.Empty("Needs 7 days of your band's data to know your usual.")
            else -> CardState.Normal
        },
    ) { nav.open("stress") }
}

@Composable
private fun RecoveryCard(s: UiState) {
    val nav = LocalNav.current
    val rv = s.recov
    val all = heartRecoveries(s)
    val last = all.lastOrNull()
    val tests = all.takeLast(8)
    when {
        rv != null && !s.past -> SummaryCard(
            Icons.Rounded.Timer, "Recovery test", TrackMath.clock(rv.secs.toLong()),
            status = Tone.NEUTRAL to "Measuring",
            line = "from ${rv.peak} bpm" + (rv.dropNow?.let { " · ${Fmt.change(-it.toDouble())} bpm so far" } ?: "") + " · stay still",
        ) { nav.open("recovery") }
        last == null -> SummaryCard(
            Icons.Rounded.Timer, "Recovery test", null,
            state = CardState.Empty("Found by itself after a hard effort, or start a test when you stop."),
        ) { nav.open("recovery") }
        else -> SummaryCard(
            Icons.Rounded.Timer, "Recovery test", Fmt.change(-last.drop120.toDouble()), "bpm",
            line = "in 2 minutes · ${heartDate(Instant.ofEpochSecond(last.at).atZone(heartZone).toLocalDate())}" +
                (if (tests.size >= 3) " · your last ${tests.size}: ${Fmt.range(tests.minOf { it.drop120 }, tests.maxOf { it.drop120 })}" else ""),
            spark = tests.map { it.drop120.toDouble() },
        ) { nav.open("recovery") }
    }
}

@Composable
private fun FitnessCard(s: UiState) {
    val nav = LocalNav.current
    val f = s.insight?.fitness
    val vo2 = f?.vo2 ?: s.day?.vo2max
    val need = needs("fitness", s)
    SummaryCard(
        Icons.AutoMirrored.Rounded.DirectionsRun, "Fitness", vo2?.let { Fmt.num(it, 1) }, "VO2 max",
        line = listOfNotNull(
            f?.fitAge?.let { fitAgeWords(it) } ?: if (s.age == null) "fitness age needs your age" else null,
            f?.vo2Per30?.let { "${Fmt.change(it, 1)} in 30 days" },
        ).joinToString(" · ").ifEmpty { null },
        source = "From your band",
        state = when {
            need != null -> CardState.Needs(need)
            vo2 == null -> CardState.Empty("Shows once your band shares a VO2 max estimate.")
            else -> CardState.Normal
        },
    ) { nav.open("fitness") }
}

@Composable
private fun AlertsCard(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val c = s.burn.alerts
    val need = needs("alerts", s)
    val today = heartToday(s)
    val cue = s.burn.cue?.takeIf { it.first in setOf(Cue.HIGH_STILL, Cue.LOW, Cue.LEFT_ZONE) && Instant.ofEpochMilli(it.second).atZone(heartZone).toLocalDate() == today }
    val coach = s.age?.takeIf { s.burn.coachOn }?.let { "zone coach ${Fmt.range(s.burn.band.lo(it, s.zones?.max), s.burn.band.hi(it, s.zones?.max))}" }
    SummaryCard(
        Icons.Rounded.NotificationsActive, "Heart alerts", if (c.on) "On" else "Off",
        line = listOfNotNull(cue?.let { "last alert ${heartClock(it.second)}" } ?: "no alert today", coach).joinToString(" · "),
        action = if (c.on) null else CardAction("Turn on") { a.burn(BurnCmd.SetAlerts(c.copy(on = true))) },
        state = when {
            need != null -> CardState.Needs(need)
            !c.on -> CardState.Off("Off · high while still, below a floor, out of zone" + (coach?.let { " · $it" } ?: ""))
            else -> CardState.Normal
        },
    ) { nav.open("alerts") }
}

@Composable
private fun ContextCard(s: UiState) {
    val nav = LocalNav.current
    val p = s.phone
    val rest = s.day?.restingHr ?: s.restTyped
    val now = heartNowAt(s).toEpochMilli()
    val topMeeting = p.meetings.filter { it.start > now - 7 * 86_400_000L && it.bpm != null }.maxByOrNull { it.bpm!! }
    val topApp = p.apps.maxByOrNull { it.bpm }
    val need = if (!p.calendar && !p.usage) needs("context.meetings", s) ?: needs("context.apps", s) else null
    val (value, line) = when {
        topMeeting != null && rest != null -> Fmt.change((topMeeting.bpm!! - rest).toDouble()) to "over resting in ${topMeeting.title}, your highest meeting this week"
        topMeeting != null -> "${topMeeting.bpm}" to "bpm in ${topMeeting.title}, your highest meeting this week"
        topApp != null && rest != null -> Fmt.change((topApp.bpm - rest).toDouble()) to "over resting while ${topApp.app} is open, your highest app"
        topApp != null -> "${topApp.bpm}" to "bpm while ${topApp.app} is open, your highest app"
        else -> null to null
    }
    SummaryCard(
        Icons.Rounded.CalendarMonth, "Your heart in your day", value, if (value != null) "bpm" else "",
        line = line,
        state = when {
            need != null -> CardState.Needs(need)
            value == null -> CardState.Empty("Meetings, apps and calls show here once the band's minutes cover them.")
            else -> CardState.Normal
        },
    ) { nav.open("context") }
}

/** The recovery tests up to the day shown (a past day hides the later ones). */
@Composable
@ReadOnlyComposable
internal fun heartRecoveries(s: UiState): List<RecoveryResult> {
    if (!s.past) return s.recoveries
    val d = heartToday(s)
    return s.recoveries.filter { !Instant.ofEpochSecond(it.at).atZone(heartZone).toLocalDate().isAfter(d) }
}

/** The minutes between two instants (for "in 42 min", "9 min ago"). */
internal fun heartMinutes(from: Instant, to: Instant): Int = Duration.between(from, to).toMinutes().toInt()

/** "9 min ago", "3 h ago", "2 days ago" against [now]. */
internal fun heartAgo(t: Instant, now: Instant): String {
    val m = heartMinutes(t, now)
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${(m / 60.0).roundToInt()} h ago"
        else -> "${m / 1440} days ago"
    }
}
