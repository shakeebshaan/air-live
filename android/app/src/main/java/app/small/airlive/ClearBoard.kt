package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * Air Live 4.5, fork T: the Today board on screen. TodayCards orders Today (V6 pins, U13 moments), the tab's headline is
 * U1's, the readiness card waits for U2's guess in the morning, and the moment-only cards (the workout advice, the
 * workout's result, the day in one line, the fact of the day) show when they matter. Screens: Today layout, Guess then
 * see, Your year (routed as "d45:<id>").
 */

val BOARD_IDS: Set<String> = setOf("today-layout", "guess", "year")

@Composable
fun BoardScreen(id: String, s: UiState) {
    when (id) {
        "today-layout" -> TodayLayoutScreen(s)
        "guess" -> GuessScreen(s)
        else -> YearScreen(s)
    }
}

// ---------------------------------------------------------------- what the board reads from the app's state

private val boardZone: ZoneId get() = ZoneId.systemDefault()

/** The band's workouts the app holds (7 days from Health Connect, 30 in the insights), newest first, each once. */
internal fun boardWorkouts(s: UiState): List<Workout> =
    (s.day?.workouts.orEmpty() + s.insight?.workouts?.items?.map { it.w }.orEmpty()).distinctBy { it.start }.sortedByDescending { it.start }

/** Tonight's bedtime plan (the 4.3 evening nudge's: usual wake time minus the sleep need, some debt, the usual awake time). */
internal fun boardBedPlan(s: UiState, today: LocalDate): BedPlan? =
    s.insight?.let { ins -> Brief.planNights(ins.year, today, s.out.tags.tags.keys).let { ns -> Brief.bedPlan(ns, s.sleepNeed, ins.debt?.owed, boardZone, Brief.fall(s.lab.results, ns)) } } // round 5 C-114

/** U13: the moment of the day at [nowMs] from the band's wake time, your usual workout hour, today's last workout or
 *  circuit and tonight's bedtime. */
internal fun boardMoment(s: UiState, nowMs: Long): DayMoment {
    val zone = boardZone
    val now = Instant.ofEpochMilli(nowMs)
    val z = now.atZone(zone)
    val today = z.toLocalDate()
    val wake = (s.insight?.year?.firstOrNull { it.date == today }?.night?.end ?: s.day?.sleepEnd)
        ?.takeIf { !it.isAfter(now) && it.atZone(zone).toLocalDate() == today }?.atZone(zone)?.let { it.hour * 60 + it.minute }
    val ws = boardWorkouts(s)
    val hour = Moments.usualHour(ws.map { it.start } + s.burn.runs.map { Instant.ofEpochMilli(it.start) }, now, zone)
    val lastEnd = (ws.map { it.end.toEpochMilli() } + s.burn.runs.map { it.end })
        .filter { it <= nowMs && Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today }.maxOrNull()
    val since = lastEnd?.let { ((nowMs - it) / 60_000).toInt() }
    // round 7 C-159: tonight's one plan (the alarm when it is tonight's wake) for lights out, and the usual wake
    val plan = boardBedPlan(s, today)
    return Moments.of(z.hour * 60 + z.minute, wake, hour, since, Brief.withAlarm(plan, s.out.eve.nextAlarm, nowMs, zone)?.bedMin, plan?.wakeMin)
}

private fun nowMinOf(nowMs: Long): Int = Instant.ofEpochMilli(nowMs).atZone(boardZone).let { it.hour * 60 + it.minute }
/** 6.0 C-70: the day you are living (DayClock: the day ends when you say), as every other page cuts it. */
private fun todayOf(nowMs: Long): LocalDate = DayClock.dayOfMs(nowMs, boardZone)

// ---------------------------------------------------------------- Today: order, headline, guess

/** Every Today card in order: V6 pins first, then the floor after a miss, then U13's moment, then the rest in the user's
 *  order; hidden cards left out. "Edit Today" at the end opens Today layout. */
@Composable
fun TodayCards(s: UiState) {
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    val out = s.out
    val m = if (s.past) DayMoment.DAY else boardMoment(s, now)
    val ids = BoardOrder.order(
        TODAY_CARDS.map { it.first },
        BoardOrder.parse(out.pref(BoardKeys.PINS)),
        BoardOrder.parse(out.pref(BoardKeys.ORDER)),
        BoardOrder.parse(out.pref(BoardKeys.HIDDEN)).toSet(),
        !s.past && floorLeads(s),
        if (s.past || out.on(BoardKeys.U13_OFF)) emptyList() else Moments.leads(m),
    )
    for (id in ids) key(id) { TodayCard(id, s) }
    if (!s.past) TextButton("Edit Today") { nav.open(Daily.ROUTE + "today-layout") }
}

/** U1: the number furthest from its usual in the last 24 hours, with the log or event next to it (null = the tab's own). */
fun todayHeadline(s: UiState, nowMs: Long): Pair<String, String?>? {
    if (s.past) return null
    val ins = s.insight ?: return null
    val now = Instant.ofEpochMilli(nowMs)
    val h = Headlines.pick(ins.year, todayOf(nowMs), now, boardZone, s.phone.habits, boardWorkouts(s), ins.rhythm?.bedMed, s.zones) ?: return null
    return h.text to h.sub
}

/** U2: their morning (5 h from their wake, Brief.rateWindow), before today's readiness shows, the five ratings; then the readiness card with the guess. */
@Composable
fun GuessOrReadiness(s: UiState, readiness: @Composable () -> Unit) {
    val r = guessAsk(s)
    if (r != null) GuessCard(r, r.date) else {
        readiness()
        todayGuess(s)?.let { GuessLine(it) }
    }
}

/**
 * U2's gate, shared by CLEAR's readiness card and 5.2 B1's REDLINE night strip: today's readiness while the five ratings
 * are still to give (in their morning, Brief.rateWindow; not switched off or skipped today, today's score in); null = show readiness.
 */
@Composable
internal fun guessAsk(s: UiState): Readiness? {
    val r = s.insight?.readiness
    // round 7 P-110: one rule with the morning brief and the widget (Brief.rateFirst)
    return r?.takeIf { !s.past && Brief.rateFirst(s.out, it, LocalClock.current.millis(), boardZone, s.insight?.year) } // round 8 C-176: their morning
}

/** Round 6 P-97: under the readiness score once this morning is rated: the feeling, the score and how often they agree. */
@Composable
internal fun GuessAgreeLine(s: UiState) {
    val g = todayGuess(s) ?: return
    val today = todayOf(LocalClock.current.millis())
    val gs = s.out.board.guesses
    GuessLine(g, GuessAgree.words(GuessMath.stats(gs, s.insight?.year.orEmpty(), today), gs.count { it.score != null }))
}

/** Today's rating (U2), for the line under readiness; null on a past day or before you rate. */
@Composable
internal fun todayGuess(s: UiState): Guess? {
    if (s.past) return null
    val today = todayOf(LocalClock.current.millis())
    return s.out.board.guesses.lastOrNull { it.date == today }
}

/** What "Show my scores" stores: [board] = the five ratings (U2's file); [mood] = a Quick log entry, or null. */
internal class RateActs(val board: OutCmd, val mood: PhoneCmd?)

/**
 * Round 7 P-118: one input, both stores. The five ratings go to U2's file, and the feeling they give ("You felt 4 of 5",
 * the readiness rating) is logged as this morning's mood in the Quick log's file at the same tap, so its MOOD shows
 * answered (it says it came from the ratings; a later mood tap replaces it, as any tap does).
 */
internal fun rateActs(g: Guess): RateActs = RateActs(OutCmd.Board(BoardCmd.Rate(g)), PhoneCmd.Habit(FeelKinds.MOOD + g.ready))

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuessCard(r: Readiness, today: LocalDate) {
    val a = LocalActs.current
    val picks = remember(today) { mutableStateListOf(0, 0, 0, 0, 0) }
    Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.SelfImprovement, null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T("How do you feel?", AirType.titleS, Modifier.weight(1f).semantics { heading() })
        }
        Spacer(Modifier.height(4.dp))
        Note("Rate five things, then your readiness shows. 1 is the low end, 5 the good end.")
        for ((i, row) in GuessScale.ROWS.withIndex()) {
            Spacer(Modifier.height(12.dp))
            T(row.first, AirType.bodyStrong)
            T("1 ${row.second} · 5 ${row.third}", AirType.secondary, color = air.text2)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (v in 1..5) RateChip("$v", picks[i] == v, "${row.first} $v of 5" + when (v) { 1 -> ", ${row.second}"; 5 -> ", ${row.third}"; else -> "" }) { picks[i] = v }
            }
        }
        Spacer(Modifier.height(16.dp))
        val set = picks.count { it > 0 }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (set == 5) FilledButton("Show my scores") {
                val x = rateActs(Guess(today, picks.toList(), r.score, r.parts.map { it.name to it.points }))
                a.out(x.board)
                x.mood?.let { a.phone(it) }
            } else T("$set of 5 set", AirType.secondary, color = air.text2)
            Spacer(Modifier.weight(1f))
            TextButton("Skip") { a.out(OutCmd.Pref(BoardKeys.U2_SKIP, today.toString())) }
        }
        // offset by the button's own padding so its words line up with the card's text
        TextButton("Don't ask again", Modifier.offset(x = (-12).dp)) { a.out(OutCmd.Switch(BoardKeys.U2_OFF, true)) }
    }
}

/** A 1-5 rating: outlined, accentC once picked; TalkBack hears the row, the number and the end word. */
@Composable
private fun RateChip(text: String, on: Boolean, talk: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.RadioButton, onClickLabel = "Choose", onClick = onClick)
            .clearAndSetSemantics { contentDescription = talk + if (on) ", chosen" else "" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.heightIn(min = 40.dp).widthIn(min = 48.dp).clip(Radius.full).background(if (on) air.accentC else air.surface)
                .then(if (on) Modifier else Modifier.border(1.dp, air.outline, Radius.full)).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) { T(text, AirType.label, color = if (on) air.onAccentC else air.text, maxLines = 1) }
    }
}

/**
 * Under the readiness card once rated: the feeling against the score, opening the comparison. Round 6 P-97: on HEART >
 * Ready for today with [agree], how often they agree ([GuessAgree]).
 */
@Composable
internal fun GuessLine(g: Guess, agree: String? = null) {
    val nav = LocalNav.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.card)
            .clickable(onClickLabel = "Open guess, then see", role = Role.Button) { nav.open(Daily.ROUTE + "guess") }
            .padding(horizontal = 16.dp, vertical = if (agree != null) 8.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T("You felt ${g.ready} of 5" + (g.score?.let { " · score $it" } ?: ""), AirType.secondary, color = air.text2)
            if (agree != null) T(agree, AirType.secondary, color = air.text)
        }
        T("How they compare", AirType.label, color = air.accent)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp), tint = air.accent)
    }
}

// ---------------------------------------------------------------- the moment cards (U13), the fact (U5), the year (U11)

/** U5: the day's fact, until 14:00 while Today follows the time of day (all day when it does not). */
@Composable
fun FactCard(s: UiState) {
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    val b = s.out.board
    val f = b.fact ?: return
    if (b.factDate != todayOf(now)) return
    if (!s.out.on(BoardKeys.U13_OFF) && !Moments.shows("fact", DayMoment.DAY, nowMinOf(now))) return
    val info = InfoText(
        what = "One true line a day from your own history: about 60 fixed patterns over records, anniversaries, totals and comparisons. None repeats within 60 days.",
        how = f.how + " Each pattern is a fixed count over the days kept on this phone; a pattern with too few days says nothing.",
        from = "Your band's days, kept on this phone; counted by Air Live.",
    )
    SummaryCard(
        Icons.Rounded.Lightbulb, "Fact of the day", null, line = f.text,
        source = "Counted on this phone from your band's kept days",
    ) { nav.info(info) }
}

/** U11: on 31 Dec and 1 Jan, the year in one card. */
@Composable
fun YearCard(s: UiState) {
    val nav = LocalNav.current
    val today = todayOf(LocalClock.current.millis())
    if (!((today.monthValue == 12 && today.dayOfMonth == 31) || (today.monthValue == 1 && today.dayOfMonth == 1))) return
    val y = Facts.yearOf(today)
    val n = s.insight?.year?.count { it.date.year == y } ?: 0
    if (n == 0) return
    SummaryCard(
        Icons.Rounded.EventAvailable, "Your year", "$y",
        line = "Twelve facts of your year, your best month and your biggest change · from $n kept days",
    ) { nav.open(Daily.ROUTE + "year") }
}

/** U13, at your usual workout hour: the readiness advice, the zone to aim for and when you are fresh again. */
@Composable
fun EffortCard(s: UiState) {
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    if (boardMoment(s, now) != DayMoment.WORKOUT_HOUR) return
    val ins = s.insight
    val words = readinessWords(ins?.advice, ins?.readiness)
    val call = ins?.advice?.call
    val zr = when (call) { "PUSH" -> 3..4; "EASY" -> 1..2; else -> 2..3 }
    val zone = s.zones?.let { z -> "zone ${zr.first}–${zr.last} (${Fmt.range(z.rangeOf(zr.first).first, z.rangeOf(zr.last).last)} bpm)" }
    // only a workout that has ended (the recovery of one still to come says nothing yet)
    val rec = ins?.recover?.takeIf { it.until.toEpochMilli() > now && it.w.end.toEpochMilli() <= now }
    val ws = boardWorkouts(s)
    val starts = ws.map { it.start } + s.burn.runs.map { Instant.ofEpochMilli(it.start) }
    val hour = Moments.usualHour(starts, Instant.ofEpochMilli(now), boardZone)
    val line = listOfNotNull(
        words?.second,
        zone?.let { if (call == "EASY") "If you train, stay in $it." else "Aim for $it." },
        rec?.let { r ->
            val later = if (r.until.atZone(boardZone).toLocalDate() != todayOf(now)) " tomorrow" else ""
            "Fresh again by ${heartClock(r.until)}$later after your ${Headlines.typeWord(r.w.type)}."
        },
    ).joinToString(" ")
    if (line.isEmpty()) return
    SummaryCard(
        Icons.AutoMirrored.Rounded.DirectionsRun, "Workout advice", null,
        status = when (call) { "PUSH" -> Tone.GOOD to "Hard is fine"; "EASY" -> Tone.WATCH to "Keep it light"; null -> null; else -> Tone.NEUTRAL to "As planned" },
        line = line,
        source = hour?.let { "Your usual start is about ${Fmt.clock(it * 60)} (the middle of your last workouts)" },
    ) { nav.open("readiness") }
}

/** U13, in the 2 hours after a band workout or a circuit ended today: its result. */
@Composable
fun WorkoutResultCard(s: UiState) {
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    if (boardMoment(s, now) != DayMoment.AFTER_WORKOUT) return
    val today = todayOf(now)
    val items = s.insight?.workouts?.items.orEmpty()
    val w = boardWorkouts(s).filter { it.end.toEpochMilli() <= now && it.end.atZone(boardZone).toLocalDate() == today }.maxByOrNull { it.end }
    val c = s.burn.runs.filter { it.end <= now && Instant.ofEpochMilli(it.end).atZone(boardZone).toLocalDate() == today }.maxByOrNull { it.end }
    if (c != null && (w == null || c.end > w.end.toEpochMilli())) {
        val min = ((c.end - c.start) / 60_000).toInt()
        SummaryCard(
            Icons.Rounded.Timer, "Workout result", Fmt.dur(min),
            line = listOfNotNull("Circuit · ${c.totalReps} reps", c.peakHr?.let { "top $it bpm" }, c.drop60?.let { "$it bpm lower a minute after" }).joinToString(" · "),
            source = if (c.peakHr != null) "Heart rate from your band; reps counted by the phone" else "Reps counted by the phone",
        ) { nav.open("circuit") }
        return
    }
    // P-11 (critic round 1): a band workout comes from Health Connect, so the card waits for that permission like the others
    if (w == null || needs("workouts", s) != null) return
    val wi = items.firstOrNull { it.w.start == w.start }
    val z2 = wi?.zoneMin?.let { zm -> (2..5).sumOf { zm.getOrElse(it) { 0 } } }
    val min = ChronoUnit.MINUTES.between(w.start, w.end).toInt()
    SummaryCard(
        Icons.AutoMirrored.Rounded.DirectionsRun, "Workout result", Fmt.dur(min),
        line = listOfNotNull(
            w.title ?: Headlines.typeWord(w.type).replaceFirstChar { it.uppercase() },
            w.avgHr?.let { "average $it bpm" }, w.maxHr?.let { "top $it" },
            z2?.let { "${Fmt.dur(it)} in zone 2 and up" } /* round 6 P-106 (1) */, wi?.drop2?.takeIf { it > 0 }?.let { "$it bpm lower 2 minutes after" },
        ).joinToString(" · "),
        source = "From your band · zones and the drop worked out on this phone",
    ) { nav.open("workouts") }
}

/** U13, in the evening: the day in one sentence against your usual. */
@Composable
fun DaySentenceCard(s: UiState) {
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    if (boardMoment(s, now) != DayMoment.EVENING) return
    val text = daySentence(s, todayOf(now)) ?: return
    SummaryCard(
        Icons.Rounded.WbTwilight, "Your day in one line", null, line = text,
        source = "From your band; compared with your usual (the middle of your last 30 days) on this phone",
    ) { nav.open("day") }
}

/** The day in one sentence: steps against usual, minutes in zone 2 and up, stressed minutes against usual, resting heart rate if
 *  outside its usual range. Null with nothing to say. */
internal fun daySentence(s: UiState, today: LocalDate): String? {
    val ins = s.insight
    val days = ins?.year.orEmpty()
    val parts = ArrayList<String>()
    StepsNow.steps(s, today, java.time.ZoneId.systemDefault())?.let { st -> // 6.0 C-56: the one steps number
        val u = Headlines.usual(days, today) { r -> r.steps?.toDouble() }
        parts += "${Fmt.count(st)} steps" + (u?.let { n ->
            val d = st - n.med
            if (kotlin.math.abs(d) < n.med * 0.1) " (about usual)" else " (${Fmt.count(kotlin.math.abs(d))} ${if (d > 0) "more" else "fewer"} than usual)"
        } ?: "")
    }
    val z = s.zones
    val mins = s.day?.hrMin.orEmpty()
    if (z != null && mins.any { it != null }) {
        val z2 = mins.count { it != null && z.zoneOf(it) >= 2 }
        parts += "${Fmt.dur(z2)} in zone 2 and up"
    }
    ins?.stressToday?.let { st -> parts += "$st stressed minutes" + (ins.stressUsual?.let { " (usual $it)" } ?: "") }
    s.day?.restingHr?.let { r ->
        Headlines.usual(days, today) { it.rest }?.takeIf { YourUsual.side(r.toDouble(), it.lo, it.hi, 1.0) != 0 }?.let { n -> parts += "resting $r bpm (usual ${Fmt.range(n.lo, n.hi)})" }
    }
    if (parts.isEmpty()) return null
    val joined = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    return joined.replaceFirstChar { it.uppercase() } + "."
}

/** U11 on Trends > Your week: the year so far (or the year just ended in its first week). */
@Composable
fun YourYearRow(s: UiState) {
    val nav = LocalNav.current
    if (s.past) return
    val today = todayOf(LocalClock.current.millis())
    val y = Facts.yearOf(today)
    val title = if (y < today.year || (today.monthValue == 12 && today.dayOfMonth == 31)) "Your $y" else "Your year so far"
    Section("Your year") {
        RowGroup { ListRow(title, "Twelve facts, your best month, your biggest change", Icons.Rounded.CalendarMonth, chevron = true) { nav.open(Daily.ROUTE + "year") } }
    }
}

/** Settings > Today layout's row line. */
fun todayLayoutLine(s: UiState): String {
    val all = TODAY_CARDS.map { it.first }.toSet()
    val pins = BoardOrder.parse(s.out.pref(BoardKeys.PINS)).count { it in all }
    val hidden = BoardOrder.parse(s.out.pref(BoardKeys.HIDDEN)).count { it in all }
    if (pins == 0 && hidden == 0) return "Pin, reorder and hide Today's cards"
    return listOfNotNull(if (pins > 0) "$pins pinned" else null, if (hidden > 0) "$hidden hidden" else null).joinToString(" · ")
}

// ---------------------------------------------------------------- V6 Today layout

@Composable
private fun TodayLayoutScreen(s: UiState) {
    val a = LocalActs.current
    val out = s.out
    val all = TODAY_CARDS.map { it.first }
    val names = TODAY_CARDS.toMap()
    val pins = BoardOrder.parse(out.pref(BoardKeys.PINS)).filter { it in all }
    val hidden = BoardOrder.parse(out.pref(BoardKeys.HIDDEN)).filter { it in all }
    val rest = BoardOrder.base(all, BoardOrder.parse(out.pref(BoardKeys.ORDER))).filter { it !in pins && it !in hidden }
    var full by remember { mutableStateOf(false) }
    fun put(k: String, l: List<String>) = a.out(OutCmd.Pref(k, BoardOrder.join(l)))
    val info = InfoText(
        what = "The order of Today's cards: up to 4 pinned at the top, the rest in your order, and the cards you never read hidden.",
        how = "Pinned cards come first. Then, while Today follows the time of day, the cards of the moment: last night and " +
            "readiness in the morning, steps and the best time to go out at midday, the workout advice at your usual workout " +
            "hour, its result after it, and your day and your bedtime in the evening. Then the rest in your order. A card " +
            "that has nothing to show today stays out of the way wherever it sits.",
        from = "Settings on this phone.",
    )
    DetailScreen("Today layout", info) {
        Section("Today's order") {
            RowGroup {
                SwitchRow("Follow the time of day", "Morning: last night and readiness first. Midday: steps. Workout hour: the advice. After it: its result. Evening: your day and your bedtime.", !out.on(BoardKeys.U13_OFF)) {
                    a.out(OutCmd.Switch(BoardKeys.U13_OFF, !it))
                }
                Divider()
                SwitchRow("Guess before the morning scores", "Rate how you feel in 10 seconds, then see your readiness", !out.on(BoardKeys.U2_OFF)) {
                    a.out(OutCmd.Switch(BoardKeys.U2_OFF, !it))
                }
                Divider()
                BodyWeatherOnTodayRow(s)
            }
        }
        Section("Pinned · ${pins.size} of ${BoardOrder.MAX_PINS}") {
            if (pins.isEmpty()) Note("Pin up to ${BoardOrder.MAX_PINS} cards to keep them first in Tools, under Now.") // round 5 C-125: where REDLINE draws pins
            else RowGroup {
                pins.forEachIndexed { i, id ->
                    if (i > 0) Divider()
                    val n = names[id] ?: id
                    LayoutRow(n, listOf(
                        RowAct(Icons.Rounded.KeyboardArrowUp, "Move $n up", i > 0) { put(BoardKeys.PINS, BoardOrder.move(pins, id, true)) },
                        RowAct(Icons.Rounded.KeyboardArrowDown, "Move $n down", i < pins.size - 1) { put(BoardKeys.PINS, BoardOrder.move(pins, id, false)) },
                        RowAct(Icons.Rounded.PushPin, "Unpin $n", true, on = true) { full = false; put(BoardKeys.PINS, pins - id) },
                    ))
                }
            }
        }
        Section("The rest, in order") {
            if (full) { Note("${BoardOrder.MAX_PINS} cards are pinned: unpin one first."); Spacer(Modifier.height(8.dp)) }
            RowGroup {
                rest.forEachIndexed { i, id ->
                    if (i > 0) Divider()
                    val n = names[id] ?: id
                    LayoutRow(n, listOf(
                        RowAct(Icons.Rounded.PushPin, "Pin $n", true) { val p = BoardOrder.togglePin(pins, id); if (p == null) full = true else put(BoardKeys.PINS, p) },
                        RowAct(Icons.Rounded.KeyboardArrowUp, "Move $n up", i > 0) { put(BoardKeys.ORDER, BoardOrder.move(rest, id, true)) },
                        RowAct(Icons.Rounded.KeyboardArrowDown, "Move $n down", i < rest.size - 1) { put(BoardKeys.ORDER, BoardOrder.move(rest, id, false)) },
                        RowAct(Icons.Rounded.VisibilityOff, "Hide $n", true) { put(BoardKeys.HIDDEN, hidden + id) },
                    ))
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Many cards show only when they have something to say (the move reminder, a meeting, the evening's checks).")
        }
        if (hidden.isNotEmpty()) Section("Hidden") {
            RowGroup {
                hidden.forEachIndexed { i, id ->
                    if (i > 0) Divider()
                    val n = names[id] ?: id
                    LayoutRow(n, listOf(RowAct(Icons.Rounded.Visibility, "Show $n", true) { put(BoardKeys.HIDDEN, hidden - id) }))
                }
            }
        }
        OutlinedButton("Back to the default order", modifier = Modifier.fillMaxWidth()) {
            full = false
            put(BoardKeys.PINS, emptyList()); put(BoardKeys.ORDER, emptyList()); put(BoardKeys.HIDDEN, emptyList())
        }
    }
}

private class RowAct(val icon: ImageVector, val label: String, val enabled: Boolean, val on: Boolean = false, val onClick: () -> Unit)

@Composable
private fun LayoutRow(name: String, acts: List<RowAct>) {
    val icons: @Composable () -> Unit = {
        for (x in acts) IconTarget(x.icon, x.label, tint = when { !x.enabled -> air.outline; x.on -> air.accent; else -> air.text2 }) { if (x.enabled) x.onClick() }
    }
    // large text: the name gets the whole width, its buttons go under it
    if (LocalDensity.current.fontScale > 1.5f) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp)) {
        T(name, AirType.body)
        Row { icons() }
    } else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        T(name, AirType.body, Modifier.weight(1f))
        icons()
    }
}

// ---------------------------------------------------------------- U2 Guess, then see

private val PART_NAMES = mapOf("RESTING HR" to "Resting heart rate", "SKIN TEMP" to "Skin temperature")
private fun partName(n: String) = PART_NAMES[n] ?: if (n == "HRV") n else n.lowercase().replaceFirstChar { it.uppercase() }

@Composable
private fun GuessScreen(s: UiState) {
    val now = LocalClock.current.millis()
    val today = todayOf(now)
    val gs = s.out.board.guesses
    val st = GuessMath.stats(gs, s.insight?.year.orEmpty(), today)
    val rated = gs.count { it.score != null }
    val info = InfoText(
        what = "Before the morning scores show, you rate sleep, tiredness, soreness, stress and readiness from 1 to 5. Over the weeks this page checks your feeling against the readiness score.",
        how = "Agree: on a morning your readiness rating and the readiness score are both above their own middle (median), or both below; " +
            "mornings on a middle are left out. The same rule compares each part of the score with your readiness rating. On the " +
            "mornings they disagreed, the day decides: its full-day steps above your middle count as a good day, below as a poor " +
            "one (stressed minutes when there are no steps). Needs ${GuessMath.MIN} rated mornings.",
        from = "Your ratings and the readiness score on this phone; the band's steps and stressed minutes.",
    )
    DetailScreen("Guess, then see", info) {
        if (st == null) {
            EmptyBlock("Needs ${GuessMath.MIN} mornings rated with a readiness score · $rated so far.")
        } else {
            Section("Your feeling and the score") {
                ValueUnit("${st.agree} of ${st.compared}", "mornings agree")
                Spacer(Modifier.height(4.dp))
                Note("Your readiness rating and the readiness score fell on the same side of their own middles, of ${st.mornings} rated mornings.")
            }
            Section("Which part tracks your feeling") {
                val ps = st.parts.filter { it.compared > 0 }.sortedByDescending { it.agree.toDouble() / it.compared }
                if (ps.isEmpty()) EmptyBlock("Needs ${GuessMath.MIN} mornings with each part.")
                else {
                    st.bestPart?.let { T("${partName(it.name)} tracks your feeling best: ${it.agree} of ${it.compared} mornings.", AirType.body); Spacer(Modifier.height(8.dp)) }
                    ValueRows(ps.map { Triple(partName(it.name), null, "${it.agree} of ${it.compared}") })
                }
            }
            Section("When they disagreed") {
                T(
                    if (st.disagreed == 0) "They have not disagreed yet."
                    else "On ${st.disagreed} morning${if (st.disagreed == 1) "" else "s"} they disagreed. The day sided with your feeling on ${st.dayFeeling} and with the score on ${st.dayScore}" +
                        (if (st.disagreed - st.dayFeeling - st.dayScore > 0) "; ${st.disagreed - st.dayFeeling - st.dayScore} could not be told (no full day yet, or the day sat on your middle)." else "."),
                    AirType.body,
                )
            }
        }
        Section("Your last mornings") {
            val last = gs.takeLast(14).reversed()
            // round 6 P-97: REDLINE asks on HEART > Ready for today (it has no Today)
            if (last.isEmpty()) EmptyBlock(if (LookNow.redline) GuessAgree.EMPTY else "Rate a morning on Today, before your readiness shows.")
            else ValueRows(last.map { g ->
                Triple(Fmt.date(g.date, today), GuessScale.ROWS.indices.joinToString(" · ") { i -> "${GuessScale.ROWS[i].first} ${g.r[i]}" }, (g.score?.let { "score $it" } ?: "no score"))
            })
        }
    }
}

// ---------------------------------------------------------------- U11 Your year

private fun monthWord(ym: YearMonth): String = ym.month.getDisplayName(TextStyle.FULL, Locale.UK)

@Composable
private fun YearScreen(s: UiState) {
    val now = LocalClock.current.millis()
    val today = todayOf(now)
    val y = Facts.yearOf(today)
    val days = s.insight?.year.orEmpty()
    // 4.7: the experiments that worked come from the experiment builder (N1)
    val exp = s.out.exp
    val sum = remember(days, y, today, exp) { Facts.year(days, y, today, boardZone).copy(experiments = expYearWins(exp, y)) }
    val info = InfoText(
        what = "Your year from the days kept on this phone: twelve facts, your best month, your biggest change and the experiments that worked.",
        how = "The facts are the fact-of-the-day patterns counted over this year's days only. The best month is the one with the most " +
            "steps a day (and the most sleep a night) among months with 10 or more days. The biggest change sets your first and " +
            "last months with 10 or more days side by side for resting heart rate, HRV, VO2 max, weight and steps, and picks the " +
            "one that moved most against its own spread over the year.",
        from = "Your band's days, kept on this phone; counted by Air Live.",
    )
    DetailScreen("Your year", info) {
        SlHeader("$y", "", line = "${sum.days} kept day${if (sum.days == 1) "" else "s"}", source = "Counted on this phone", info = info)
        if (sum.days == 0) { EmptyBlock("No days kept for $y yet."); return@DetailScreen }
        if (sum.thin) Note("Only ${sum.days} days are kept for $y so far; the year fills in as days are kept.")
        Section("Twelve facts of $y") {
            if (sum.facts.isEmpty()) EmptyBlock("Needs ${Facts.MIN} or more days of a number.")
            else RowGroup {
                sum.facts.forEachIndexed { i, f ->
                    if (i > 0) Divider()
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                        T("${i + 1}", AirType.label, Modifier.width(28.dp), air.text2)
                        T(f.text, AirType.body, Modifier.weight(1f))
                    }
                }
            }
            if (sum.facts.isNotEmpty() && sum.facts.size < 12) { Spacer(Modifier.height(8.dp)); Note("${sum.facts.size} of 12: the others need more days.") }
        }
        Section("Best month") {
            val rows = listOfNotNull(
                sum.bestSteps?.let { Triple("Most steps", monthWord(it.first), it.second) },
                sum.bestSleep?.let { Triple("Most sleep", monthWord(it.first), it.second) },
            )
            if (rows.isEmpty()) EmptyBlock("Needs a month with 10 or more days.") else ValueRows(rows)
        }
        Section("Biggest change") {
            val c = sum.change
            if (c == null) EmptyBlock("Needs two months with 10 or more days of the same number.")
            else {
                ValueRows(listOf(Triple(c.name, "${monthWord(c.fromMonth)} to ${monthWord(c.toMonth)}", "${c.from} → ${c.to}")))
                Spacer(Modifier.height(8.dp))
                Note("Month averages, first against last; the largest move against its own spread this year.")
            }
        }
        Section("Experiments that worked") {
            if (sum.experiments.isEmpty()) Note("No experiments finished this year.")
            else RowGroup { sum.experiments.forEachIndexed { i, e -> if (i > 0) Divider(); ListRow(e) } }
        }
    }
}
