package app.small.airlive

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max

// 4.7 After effects and your heart in your day on screen, fork H: N8 (Trends card, Readiness section, "x47:after"), N9
// (Your heart in your day section, "x47:after/curves", your own buttons on Quick log and "x47:after/buttons"), N10 (Your
// heart in your day section, "x47:after/decisions"), O13 (Readiness section, "x47:after/ill").

private const val R_AFTER = X47.ROUTE + "after"
private const val R_CURVES = X47.ROUTE + "after/curves"
private const val R_BUTTONS = X47.ROUTE + "after/buttons"
private const val R_DECISIONS = X47.ROUTE + "after/decisions"
private const val R_ILL = X47.ROUTE + "after/ill"

private val AFTER_INFO = InfoText(
    what = "What a hard workout day, a short night, a drink or a travel day does to your next 3 days: resting heart rate, HRV and sleep against your usual.",
    how = "Events are found in your kept days: a hard workout day has ${Aftermath.HARD_MIN} minutes or more at zone 3 or above, in one band " +
        "workout or in the day's band minutes; a short night is under 6 hours asleep; a drink is an alcohol tap in the quick log; a travel " +
        "day is the last of the days you tagged travel. For each event, each number on the 3 days after it minus the middle of your 30 " +
        "days before it (tagged days left out), then the average over the events. Day 1 is the next day; after a short night it is the " +
        "morning that night ended, and that night's own sleep is left out. Back to usual = inside the middle half of your usual. " +
        "A kind shows from ${Aftermath.MIN} events.",
    from = "Your band's days kept on this phone, your quick log and your day tags. Worked out by Air Live.",
    good = "A pattern in your own days, not a cause: other things happen on those days too.",
)

private val CURVE_INFO = InfoText(
    what = "Your heart rate around each log button: from 30 minutes before a tap to 2 hours after, against the same times on days without it.",
    how = "For each tap, the band's heart rate in each still minute (no band steps in that minute or the one before) minus the average of " +
        "the same clock minute on the ${Responses.MATCH_DAYS} newest days with band minutes and no such tap; averaged in 5-minute steps, then " +
        "over the taps. A tap with under ${Responses.MIN_STILL} still minutes after it is left out. The answer says how long the difference " +
        "stays at 2 bpm or more after the tap, and shows only when each tap's first hour, tested against no change, passes the chance " +
        "check (p under 0.05). A button shows from ${Responses.MIN_TAPS} taps.",
    from = "Your band's heart rate and steps by the minute, your quick log taps and the meals you log. Worked out by Air Live.",
    good = "Your own average around the times you tapped; a tap made long after the cup or the meal shifts the curve.",
)

private val BUTTONS_INFO = InfoText(
    what = "Log buttons you add yourself, next to coffee, water, alcohol, late meal and nap on Tools > Quick log.",
    how = "A tap logs the button's name with the time, in the same quick log as the others (Undo works the same). From ${Responses.MIN_TAPS} " +
        "taps the button gets its own heart rate curve on Your heart in your day.",
    from = "Your own taps on this phone.",
)

private val DEC_INFO = InfoText(
    what = "Your state when you made big decisions, and how they turned out by your own good or bad tap.",
    how = "Big decision now keeps the time, the band's live heart rate against your usual for that weekday and hour, last night's sleep, " +
        "your sleep debt and your HRV status. Later you tap good or bad. From ${Decisions.MIN} rated decisions, the good ones are counted " +
        "by state: rested (sleep debt under 1 h) or 2 hours of debt or more, heart ${Decisions.UP}+ bpm over your usual or near it, HRV " +
        "below your range or in it. A state shows from ${Decisions.GROUP_MIN} decisions.",
    from = "Your band (live heart rate, sleep, HRV) and your own taps. Counted by Air Live.",
    good = "Counts only: nothing here judges a decision, and a small count moves a lot with one more.",
)

private val ILL_INFO = InfoText(
    what = "The 7 days before each date you got sick: resting heart rate, HRV, skin temperature and breathing against your usual.",
    how = "For each date you mark, each of the 7 days before it minus the middle of the 30 days before that week (tagged days left out; " +
        "skin temperature is already the band's change from its own usual). From ${IllBack.MIN} dates, the average of each day before " +
        "is your own picture, and the off-day flag (two nights in a row of high resting heart rate and low HRV) is checked in the " +
        "${IllBack.FLAG_DAYS} days before each date.",
    from = "Your band's synced days kept on this phone and the dates you mark. Lined up by Air Live.",
    good = "A look back at your own readings, never a diagnosis. Skin temperature and breathing come from nights and are often missing.",
)

// ---------------------------------------------------------------- N8 the Trends card and the Readiness section

private fun leadSet(sets: List<AfterSet>): AfterSet? = sets.filter { it.enough }.maxByOrNull { set -> set.lead()?.let { it.size(set.firstDay(it)) } ?: 0.0 }

/** The kind nearest to showing: "A night under 6 hours: 3 of 5 events so far". */
private fun nearest(sets: List<AfterSet>): String? = sets.filter { !it.enough }.maxByOrNull { it.used }?.let { "${it.kind.title}: ${Aftermath.soFar(it)}" }

/** Trends: N8 after effects. */
@Composable
fun AfterEffectsCard(s: UiState) {
    val nav = LocalNav.current
    val u = s.out.after
    val sets = u.sets
    val need = needs("numbers", s)
    val ready = sets?.filter { it.enough }.orEmpty()
    val state = when {
        need != null -> CardState.Needs(need)
        !u.ready || sets == null -> CardState.Loading
        ready.isEmpty() -> CardState.Empty("Shows once an event has happened ${Aftermath.MIN} times" + (nearest(sets.orEmpty())?.let { " · $it" } ?: ""))
        else -> CardState.Normal
    }
    SummaryCard(
        Icons.Rounded.Timeline, "After effects", "${ready.size}", "of ${AfterEvent.entries.size} kinds",
        line = leadSet(sets.orEmpty())?.let { Aftermath.line(it) }, state = state,
        // 5.2 B7 (W6): the times behind the kind the line names
        basis = leadSet(sets.orEmpty())?.let { Bases.at("after", it.used) },
    ) { nav.open(R_AFTER) }
}

/**
 * 5.2 B1, N8 on Today (Today card "aftermath"; REDLINE's moment slot): on the day after an event of a kind shown (from
 * [Aftermath.MIN] events), the number that moves most and how long your own days took to come back. Opens After effects.
 */
@Composable
fun AfterTodayCard(s: UiState) {
    val sets = s.out.after.sets ?: return
    if (needs("numbers", s) != null) return
    val set = Aftermath.dayAfter(sets, heartToday(s)) ?: return
    val l = set.lead() ?: return
    val d = l.delta[set.firstDay(l) - 1] ?: return
    val nav = LocalNav.current
    SummaryCard(
        Icons.Rounded.Timeline, "After yesterday", Fmt.change(d), l.num.unit,
        line = Aftermath.line(set) + ".",
        source = "Your days after each one against your usual before it: a pattern, not a cause",
        basis = Bases.at("after", set.used),
    ) { nav.open(R_AFTER) }
}

/** Heart > Readiness: N8 what sets your readiness back. */
@Composable
fun AftermathSection(s: UiState) {
    val sets = s.out.after.sets ?: return
    val nav = LocalNav.current
    Section("What sets your readiness back", AFTER_INFO) {
        val ready = sets.filter { it.enough }
        if (ready.isEmpty()) {
            Note("Shows once a hard workout day, a short night, a drink or a travel day has happened ${Aftermath.MIN} times in your kept days" +
                (nearest(sets)?.let { " · $it" } ?: "") + ".")
            Spacer(Modifier.height(4.dp))
            TextButton("After effects") { nav.open(R_AFTER) }
            return@Section
        }
        RowGroup {
            ready.forEachIndexed { i, set ->
                if (i > 0) Divider()
                ListRow(set.kind.title, Aftermath.line(set)?.substringAfter(": ")?.replaceFirstChar { it.uppercase() }, chevron = true) { nav.open(R_AFTER) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("Your own days after each event against your usual before it. A pattern, not a cause.")
    }
}

// ---------------------------------------------------------------- the screens

/** "x47:after..." screens. */
@Composable
fun AfterScreen(id: String, s: UiState) {
    when (id) {
        "after/curves" -> CurvesScreen(s)
        "after/buttons" -> ButtonsScreen(s)
        "after/decisions" -> DecisionsScreen(s)
        "after/ill" -> IllScreen(s)
        else -> AftermathScreen(s)
    }
}

private fun dayChanges(l: AfterLine, set: AfterSet? = null): String =
    (0 until 3).joinToString(" · ") { k ->
        "day ${k + 1} " + (l.delta[k]?.let { l.num.change(it) }
            ?: if (set != null && k + 1 < set.firstDay(l)) "is the short night itself" else "no readings")
    }.replaceFirstChar { it.uppercase() }

private fun backWords(set: AfterSet, l: AfterLine): String {
    if (l.delta.all { it == null }) return "no data"
    val b = l.backBy
    return when {
        b != null && b <= set.firstDay(l) -> "inside usual"
        b != null -> "back by day $b"
        else -> "not back by day 3"
    }
}

@Composable
private fun AftermathScreen(s: UiState) {
    val u = s.out.after
    val sets = u.sets
    DetailScreen("After effects", AFTER_INFO) {
        needs("numbers", s)?.let { NeedsBlock(it); return@DetailScreen }
        if (sets == null) { EmptyOrWait("Reading your band's days…"); return@DetailScreen }
        for (set in sets) Section(set.kind.title) {
            if (set.kind == AfterEvent.HARD && !u.zones) { EmptyBlock("Needs your age for heart zones, so a hard day can be found (HEART > Zones)."); return@Section }
            if (!set.enough) {
                EmptyBlock("Shows from ${Aftermath.MIN} events · ${set.used} so far" + (set.events.lastOrNull()?.let { " · the last on ${heartDate(it)}" } ?: "") + ".")
                return@Section
            }
            Aftermath.line(set)?.let { T(it, AirType.bodyStrong) }
            Spacer(Modifier.height(8.dp))
            set.lead()?.let { l -> Panel { AfterChart(set, l) } }
            Spacer(Modifier.height(8.dp))
            RowGroup {
                set.lines.forEachIndexed { i, l ->
                    if (i > 0) Divider()
                    ListRow(l.num.title, dayChanges(l, set) + " · " + "${l.n.max()} events", value = backWords(set, l))
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("${set.used} events" + (set.events.size - set.used).let { if (it > 0) " ($it more without readings around them)" else "" } +
                " · the last on ${heartDate(set.events.last())}. Against your usual of the 30 days before each one.")
        }
    }
}

/** The lead number's 3 days after the event as one line, against your usual (0) and its middle half. */
@Composable
private fun AfterChart(set: AfterSet, l: AfterLine) {
    val h = l.half ?: 0.0
    val vals = l.delta
    val top = max(h, vals.filterNotNull().maxOfOrNull { abs(it) } ?: 0.0) * 1.15
    // A round top so the axis always has a step above and below the usual line.
    val hi = listOf(2.0, 5.0, 10.0, 15.0, 20.0, 30.0, 45.0, 60.0, 90.0, 120.0).firstOrNull { it >= top } ?: top
    val cd = ChartData(
        ChartKind.LINE, vals, listOf("Day 1", "Day 2", "Day 3"), listOf(0 to "Day 1", 1 to "Day 2", 2 to "Day 3"), l.num.unit, { l.num.change(it) },
        "${l.num.title} after ${set.kind.title.lowercase()}: " + dayChanges(l, set) + " against your usual.",
        usual = -h to h, usualLabel = "Your usual", goal = 0.0, yMin = -hi, yMax = hi,
    )
    var sel by remember { mutableStateOf<Int?>(null) }
    AirChart(cd, sel, { sel = it }, plot = 140.dp)
}

// ---------------------------------------------------------------- N9 response curves

/** Heart > Your heart in your day: N9 response curves. */
@Composable
fun ResponseCurvesSection(s: UiState) {
    val nav = LocalNav.current
    val u = s.out.after
    if (!u.ready) return
    Section("After each log button", CURVE_INFO) {
        val curves = u.curves
        if (curves == null) { Note("Reading your band's minutes…"); return@Section }
        RowGroup {
            curves.forEachIndexed { i, r ->
                if (i > 0) Divider()
                ListRow(r.title, Responses.line(r).removePrefix("${r.title}: ").replaceFirstChar { it.uppercase() }, chevron = true) { nav.open(R_CURVES) }
            }
            Divider()
            ListRow("Your own buttons", "${u.buttons.size} of ${OwnButtons.MAX}" + if (u.buttons.size < OwnButtons.MAX) " · add one" else "", Icons.Rounded.EditNote, chevron = true) { nav.open(R_BUTTONS) }
        }
        Spacer(Modifier.height(8.dp))
        Note("Still minutes only, against the same times on days without the tap. A pattern, not a cause.")
    }
}

private fun binLabel(b: Int): String {
    val o = b * Responses.BIN - Responses.BEFORE
    return if (o < 0) "${-o} min before" else if (o == 0) "At the tap" else "$o min after"
}

@Composable
private fun CurvesScreen(s: UiState) {
    val nav = LocalNav.current
    val u = s.out.after
    DetailScreen("After each log button", CURVE_INFO) {
        val curves = u.curves
        if (curves == null) { EmptyOrWait("Reading your band's minutes…"); return@DetailScreen }
        for (r in curves) Section(r.title) {
            if (!r.enough) { EmptyBlock("Shows from ${Responses.MIN_TAPS} taps · " + Responses.line(r) + "."); return@Section }
            T(Responses.line(r), AirType.bodyStrong)
            Spacer(Modifier.height(8.dp))
            val ticks = listOf(0 to "−30", Responses.AT to "Tap", Responses.AT + 6 to "+30", Responses.AT + 12 to "+60", Responses.AT + 18 to "+90")
            val cd = ChartData(
                ChartKind.LINE, r.bins, (0 until Responses.BINS).map { binLabel(it) }, ticks, "bpm", { Fmt.change(it, 0, "bpm") },
                "${r.title}: your heart rate against days without it, from 30 minutes before the tap to 2 hours after. " + Responses.line(r) + ".",
                goal = 0.0, marks = listOf(Responses.AT to "Tap"),
            )
            var sel by remember { mutableStateOf<Int?>(null) }
            Panel { AirChart(cd, sel, { sel = it }, plot = 160.dp) }
            Spacer(Modifier.height(8.dp))
            Note(
                "${r.used} taps" + (if (r.noData > 0) ", ${r.noData} left out (under ${Responses.MIN_STILL} still band minutes after)" else "") +
                    " · against ${r.pool} days without it" + (r.p?.let { " · first hour ${Chance.pWords(it)}" } ?: "") +
                    ". Minutes from the tap; the dashed line is your usual for the same minutes; a gap is a step with too few still minutes.",
            )
        }
        Section("Your own buttons") {
            RowGroup { ListRow("Add or remove buttons", "${u.buttons.size} of ${OwnButtons.MAX}", Icons.Rounded.EditNote, chevron = true) { nav.open(R_BUTTONS) } }
        }
    }
}

// ---------------------------------------------------------------- own log buttons

/** Today > Quick log: the buttons you added yourself (N9), after the built-in chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OwnLogChips(s: UiState) {
    val u = s.out.after
    if (!u.ready) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val today = heartToday(s)
    val todays = tapsOn(s.phone.habits, today, heartZone) // round 6 C-150: DayClock's day
    Spacer(Modifier.height(8.dp))
    T("Your buttons", AirType.label, color = air.text2)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in u.buttons) {
            val n = todays.count { it.second == OwnButtons.PREFIX + b }
            Chip(if (n > 0) "$b · $n" else b, n > 0) { a.phone(PhoneCmd.Habit(OwnButtons.PREFIX + b)) }
        }
        if (u.buttons.size < OwnButtons.MAX) Chip(if (u.buttons.isEmpty()) "Add a button" else "Add", false) { nav.open(R_BUTTONS) }
    }
}

@Composable
private fun ButtonsScreen(s: UiState) {
    val a = LocalActs.current
    val u = s.out.after
    var text by remember { mutableStateOf("") }
    DetailScreen("Your log buttons", BUTTONS_INFO) {
        if (u.buttons.size < OwnButtons.MAX) Section("Add a button") {
            val c = air
            BasicTextField(
                text, { text = it.take(OwnButtons.LEN) },
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                    .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = "Button name" },
                textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { inner -> if (text.isEmpty()) T("A name, like Cold shower", AirType.body, color = c.text2); inner() },
            )
            Spacer(Modifier.height(8.dp))
            val clean = OwnButtons.clean(text)
            val dup = clean != null && u.buttons.any { it.equals(clean, ignoreCase = true) }
            FilledButton("Add", Icons.Rounded.Add) { if (clean != null && !dup) { a.out(OutCmd.After(AfterCmd.AddButton(clean))); text = "" } }
            Spacer(Modifier.height(4.dp))
            Note(if (dup) "You have a button with that name." else "Letters, digits and spaces, up to ${OwnButtons.LEN} characters.")
        }
        Section("Your buttons") {
            if (u.buttons.isEmpty()) EmptyBlock("No buttons of your own yet. They show on Tools > Quick log, next to coffee and water.")
            else RowGroup {
                u.buttons.forEachIndexed { i, b ->
                    if (i > 0) Divider()
                    val taps = s.phone.habits.count { it.second == OwnButtons.PREFIX + b }
                    ListRow(b, "$taps tap${if (taps == 1) "" else "s"} kept", trailing = { TextButton("Remove") { a.out(OutCmd.After(AfterCmd.RemoveButton(b))) } })
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Up to ${OwnButtons.MAX}. Removing a button keeps its taps in the quick log.")
        }
    }
}

// ---------------------------------------------------------------- N10 decisions

/** Heart > Your heart in your day: N10 decision log. */
@Composable
fun DecisionLogSection(s: UiState) {
    val u = s.out.after
    if (!u.ready) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    Section("Decisions and your state", DEC_INFO) {
        if (!s.past) {
            FilledButton("Big decision now", Icons.Rounded.Gavel) { a.out(OutCmd.After(AfterCmd.Decide)) }
            Spacer(Modifier.height(4.dp))
            Note("Tap just before a trade, a purchase or a hard talk. Your state is kept; tap good or bad once you know.")
            Spacer(Modifier.height(12.dp))
        }
        // the newest decision still waiting for its good or bad tap (last 30 days)
        u.decisions.lastOrNull { it.good == null && now - it.at < 30 * 86_400_000L }?.let { d ->
            Panel { DecisionBody(d) }
            Spacer(Modifier.height(12.dp))
        }
        val rated = Decisions.rated(u.decisions).size
        RowGroup {
            ListRow(
                Decisions.headline(u.decisions) ?: if (u.decisions.isEmpty()) "No decisions kept yet" else Decisions.soFar(u.decisions),
                if (rated >= Decisions.MIN) "$rated rated decisions" else "Counts by state show from ${Decisions.MIN} rated",
                chevron = u.decisions.isNotEmpty(),
            ) { if (u.decisions.isNotEmpty()) nav.open(R_DECISIONS) }
        }
    }
}

/** One decision: when, the state, Good / Bad. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecisionBody(d: Decision, delete: Boolean = false) {
    val a = LocalActs.current
    val day = Instant.ofEpochMilli(d.at).atZone(heartZone).toLocalDate()
    T("${heartDate(day)}, ${heartClock(d.at)}", AirType.bodyStrong)
    Spacer(Modifier.height(4.dp))
    T(Decisions.stateWords(d).replaceFirstChar { it.uppercase() }, AirType.body, color = air.text2)
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
        Chip("Good", d.good == true) { a.out(OutCmd.After(AfterCmd.Rate(d.at, if (d.good == true) null else true))) }
        Chip("Bad", d.good == false) { a.out(OutCmd.After(AfterCmd.Rate(d.at, if (d.good == false) null else false))) }
        if (delete) TextButton("Delete") { a.out(OutCmd.After(AfterCmd.DeleteDecision(d.at))) }
    }
}

@Composable
private fun DecisionsScreen(s: UiState) {
    val a = LocalActs.current
    val u = s.out.after
    DetailScreen("Decisions", DEC_INFO) {
        if (!s.past) FilledButton("Big decision now", Icons.Rounded.Gavel) { a.out(OutCmd.After(AfterCmd.Decide)) }
        Section("By your state") {
            val head = Decisions.headline(u.decisions)
            if (head == null) { EmptyBlock("Counts by state show from ${Decisions.MIN} rated decisions · ${Decisions.soFar(u.decisions)}."); return@Section }
            T(head, AirType.bodyStrong)
            Spacer(Modifier.height(8.dp))
            val gs = Decisions.groups(u.decisions)
            ValueRows(gs.map { g -> Triple(g.label, "${g.good} good of ${g.n}", Fmt.pct(g.pct)) })
            Spacer(Modifier.height(8.dp))
            Note("Your own good and bad taps, counted by your state when you tapped. A state shows from ${Decisions.GROUP_MIN} decisions.")
        }
        Section("Your decisions") {
            if (u.decisions.isEmpty()) { EmptyBlock("None kept yet."); return@Section }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                u.decisions.asReversed().forEach { d -> Panel { DecisionBody(d, delete = true) } }
            }
        }
    }
}

// ---------------------------------------------------------------- O13 illness look-back

/** Heart > Readiness: O13 illness look-back. */
@Composable
fun IllnessLookBackSection(s: UiState) {
    val u = s.out.after
    if (!u.ready) return
    val nav = LocalNav.current
    val days = s.insight?.year.orEmpty()
    val tags = s.out.tags.tags
    val looks = remember(days, u.ills, tags) { u.ills.map { IllBack.look(it, days, tags.keys) } }
    Section("Before you got sick", ILL_INFO) {
        if (u.ills.isEmpty()) {
            Note("Mark the dates you got sick. The app lines up the 7 days before each one, so you learn your own early signs.")
            Spacer(Modifier.height(8.dp))
            OutlinedButton("I got sick on a date", Icons.Rounded.Event) { nav.open(R_ILL) }
            return@Section
        }
        val p = IllBack.picture(looks)
        if (p != null) {
            T(IllBack.flagLine(p) + ".", AirType.body)
            val strongest = p.days.firstOrNull { it.back == 1 }?.let { IllBack.dayWords(it) }
            if (strongest != null) { Spacer(Modifier.height(4.dp)); Note("The day before, on average: $strongest.") }
            Spacer(Modifier.height(8.dp))
        }
        RowGroup {
            ListRow(
                "${u.ills.size} sick date${if (u.ills.size == 1) "" else "s"} marked",
                if (p == null) "Your own picture shows from ${IllBack.MIN} dates with readings" else "From ${p.n} dates with readings",
                Icons.Rounded.Event, chevron = true,
            ) { nav.open(R_ILL) }
        }
    }
}

@Composable
private fun IllScreen(s: UiState) {
    val a = LocalActs.current
    val u = s.out.after
    val today = heartToday(s)
    val days = s.insight?.year.orEmpty()
    val tags = s.out.tags.tags
    val looks = remember(days, u.ills, tags) { u.ills.map { IllBack.look(it, days, tags.keys) } }
    var day by remember(today) { mutableStateOf(today) }
    DetailScreen("Before you got sick", ILL_INFO) {
        if (!s.past) Section("Mark a date") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTarget(Icons.Rounded.ChevronLeft, "Day before") { day = day.minusDays(1) }
                T(heartDate(day), AirType.bodyStrong, Modifier.weight(1f), align = TextAlign.Center)
                IconTarget(Icons.Rounded.ChevronRight, "Day after") { if (day.isBefore(today)) day = day.plusDays(1) }
            }
            Spacer(Modifier.height(8.dp))
            val marked = day in u.ills
            FilledButton(if (marked) "Marked" else "I got sick on this date") { if (!marked) a.out(OutCmd.After(AfterCmd.AddIll(day))) }
            Spacer(Modifier.height(4.dp))
            Note("The first day you felt ill. Kept on this phone.")
        }
        val p = IllBack.picture(looks)
        Section("Your own picture") {
            if (p == null) { EmptyBlock("Shows from ${IllBack.MIN} sick dates with readings · ${looks.count { it.hasData }} so far."); return@Section }
            T(IllBack.flagLine(p) + ".", AirType.bodyStrong)
            Spacer(Modifier.height(8.dp))
            IllRows(p.days)
            Spacer(Modifier.height(8.dp))
            Note("The average of ${p.n} dates, each day against your usual of the 30 days before that week. Measured readings, lined up.")
        }
        Section("Each date") {
            if (looks.isEmpty()) { EmptyBlock("No dates marked yet."); return@Section }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (l in looks.sortedByDescending { it.date }) Panel {
                    T(heartDate(l.date), AirType.bodyStrong)
                    Spacer(Modifier.height(4.dp))
                    Note(
                        (if (l.flag != null) "Off-day flag up on ${heartDate(l.flag)}" else "No off-day flag in the ${IllBack.FLAG_DAYS} days before") +
                            " · usual from ${l.usualDays} days",
                    )
                    Spacer(Modifier.height(8.dp))
                    if (l.hasData) IllRows(l.days) else Note("No band readings in the 7 days before.")
                    Spacer(Modifier.height(4.dp))
                    Row {
                        if (DayTag.of(tags[l.date]) != DayTag.SICK) TextButton("Tag it sick") { a.out(OutCmd.Tags(TagCmd.Set(l.date, DayTag.SICK))) }
                        TextButton("Delete") { a.out(OutCmd.After(AfterCmd.RemoveIll(l.date))) }
                    }
                }
            }
        }
    }
}

/** Day 7 to day 1 before, each with the readings that were there. */
@Composable
private fun IllRows(days: List<IllDay>) {
    RowGroup {
        days.forEachIndexed { i, d ->
            if (i > 0) Divider()
            ListRow("${d.back} day${if (d.back == 1) "" else "s"} before", IllBack.dayWords(d)?.replaceFirstChar { it.uppercase() } ?: "No readings")
        }
    }
}

