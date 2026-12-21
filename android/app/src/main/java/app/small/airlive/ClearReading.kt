@file:OptIn(ExperimentalLayoutApi::class)

package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ScatterPlot
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max

// 4.7 Reading your own data on screen, fork R: the Trends cards Before and after (N6), Sweet spots (N7), Find days (V1) and
// Any two numbers (V2), their screens ("x47:read/before", "/sweet", "/find", "/two"), Mark a change on Go to a day (N6) and
// the bedtime rule on What helps your sleep (N7). Every sum is Reading.kt's; nothing here reads the real clock.

// ---------------------------------------------------------------- what every reading tool reads

/** The day table for [s]: every kept day line (the part's), else the last 370 days; today = the day on show. */
@Composable
private fun rememberTable(s: UiState): DayTable {
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val r = s.out.read
    val days = r.days.ifEmpty { s.insight?.year.orEmpty() }
    val habits = s.phone.habits
    val tags = s.out.tags.tags
    return remember(days, habits, r.bites, r.screen, today, tags, zone) { Reading.table(ReadIn(days, habits, r.bites, r.screen, zone, today, tags)) }
}

/** Needs Health Connect, still reading, or null. */
private fun readBase(s: UiState): CardState? =
    needs("numbers", s)?.let { CardState.Needs(it) } ?: if (s.insight == null && s.out.read.days.isEmpty()) slWait(s) else null

private const val FROM = "Your band's days and nights kept on this phone, your quick log, your meal taps and, with Usage access, the phone's screen time; worked out by Air Live on this phone."

private val beforeInfo = InfoText(
    what = "A change you mark in your life (a new mattress, the gym, a new job) and every number for the 30 days before it against the 30 days from it.",
    how = "For each number: the average of the 30 days before the date against the average of the 30 days from it (the marked day is the first day after; today counts only with the numbers already complete in the morning). " +
        "Days you tagged (sick, injured, travel, festival, band off) are left out of both sides. A number needs 10 days on each side. The change is also measured in your usual spread before the date " +
        "(the middle half of those 30 days, read as a spread, never under half the number's own step such as 500 steps or half a coffee), so steps and sleep can be ranked together: under half a spread is about the same, under one is moderate, one or more is large. Biggest change first.",
    from = FROM,
    good = "A before-and-after comparison, not proof: the season, a busy month or anything else that changed at the same time moves the numbers too.",
)

private val sweetInfo = InfoText(
    what = "Which amount of one thing went with your best night and next morning: your days in 4 or 5 groups, and the average result of each group.",
    how = "Each day's amount (steps, bedtime, coffees, hours from your last bite to bed, screen time) is paired with the result of the night that follows and the next morning: HRV next morning, deep sleep and sleep that night, resting heart rate and stress minutes the next day. " +
        "The edges between groups are the days' quarter or fifth points, rounded to amounts you can act on (1,000 steps, 30 minutes, 1 hour, 1 coffee). A group with under 5 days is greyed out and never marked. " +
        "The best group is marked only with 5 days or more and when a Welch t-test of its days against all other days gives p under 0.05; otherwise no group stands out yet. Days you tagged are left out.",
    from = FROM,
    good = "A pattern in your own days, not a cause: a long walk day may also be a sunny, easy day.",
)

private val bedInfo = InfoText(
    what = "Your bedtimes in half-hour steps and how the night and the next morning went after each.",
    how = "Each night's bedtime is the start of the main sleep your band saw. Nights are put in 4 or 5 groups with edges on the half hour (the nights' quarter or fifth points, rounded), and the average deep sleep, sleep and next morning's HRV of each group are set side by side. " +
        "A bedtime is named only with 5 nights or more and when a Welch t-test of its nights against all other nights, times the number of groups it was picked from, gives p under 0.05, and the three results (deep sleep, sleep, HRV) pass a false-discovery check together (Benjamini-Hochberg), as What helps your sleep does. Days you tagged are left out.",
    from = "Your band's nights kept on this phone; worked out by Air Live on this phone.",
    good = "A pattern, not a cause: an early night may also be a quiet evening.",
)

private val findInfo = InfoText(
    what = "Days that match the rows you build (sleep under 6 h, steps over 10,000, weekday) and how every other number ran on them.",
    how = "A day passes when every row is true (rows are joined by and). Each other number's average on those days is set against its average on all other days. " +
        "A day a row cannot judge (that number has no value that day) is left out of both sides and counted. Tagged days are left out unless a row asks for a tag. A number needs 3 days on each side. Plain averages on this phone, no AI.",
    from = FROM,
    good = "Averages of your own days, not causes; with few days a large gap can come by chance.",
)

private val twoInfo = InfoText(
    what = "Two numbers you pick, a dot per day, and how closely they move together on the same day, the next day and two days later.",
    how = "Spearman's rank correlation: each number's days are put in order and the two orders compared, from −1 (one rises as the other falls) to +1 (they rise together). Under 0.1 is no link, under 0.3 weak, under 0.5 medium, 0.5 or more strong. " +
        "It is worked out for the second number the same day, the next day and two days later, each only from 20 day pairs. Because up to three lags are tried, their p values go through the Benjamini-Hochberg correction at 1 false find in 10 before any is called a link; the strongest one that passes is named. " +
        "Sleep numbers belong to the morning the night ended. Tagged days are left out.",
    from = FROM,
    good = "A link, not a cause. A rank correlation sees whether the two rise together, not by how much.",
)

/** A number's name inside a sentence ("deep sleep", "HRV"). */
private fun low(k: String): String = ReadNums.byKey[k]?.lower ?: k

/** A result's name inside a sentence ("HRV next morning", "deep sleep that night"). */
private fun resLow(k: String): String = Reading.resultName(k).let { if (it.startsWith("HRV")) it else it.replaceFirstChar { c -> c.lowercase() } }

/** "p = 0.004" that never breaks across lines. */
private fun pw(p: Double): String = Chance.pWords(p).replace(" ", "\u00A0")

/** "Steps", "Bedtime" ... for the N7 cause chips. */
private fun causeName(k: String): String = when (k) {
    "lastBite" -> "Last bite to bed"
    else -> ReadNums.name(k)
}

/** Short words under a bar: "<4k", "8–10k", "23:30+", "3+". */
private fun tick(cause: String, st: Reading.Step): String {
    fun f(v: Double) = when (cause) {
        "steps" -> if (v >= 1000) "${Fmt.num(v / 1000, if (v % 1000 == 0.0) 0 else 1)}k" else Fmt.count(v)
        "bed" -> clockOfNoon(v.toInt())
        "coffees", "drinks" -> "${v.toInt()}"
        "lastBite" -> "${Fmt.num(v, if (v % 1 == 0.0) 0 else 1)}h"
        "screen" -> if (v >= 60) "${Fmt.num(v / 60, if (v % 60 == 0.0) 0 else 1)}h" else "${v.toInt()}m"
        else -> Fmt.num(v, 1)
    }
    val lo = st.lo
    val hi = st.hi
    return when {
        (cause == "coffees" || cause == "drinks") && lo != null && hi != null && hi - lo <= 1.0 -> f(lo)
        (cause == "coffees" || cause == "drinks") && lo == null && hi != null && hi <= 1.0 -> "0"
        lo == null && hi != null -> "<${f(hi)}"
        hi == null && lo != null -> "${f(lo)}+"
        lo != null && hi != null -> when (cause) {
            "bed" -> f(lo)
            // "6–8k", "1–2h": the unit once, so five labels fit under five bars
            "steps" -> if (lo >= 1000) "${Fmt.num(lo / 1000, if (lo % 1000 == 0.0) 0 else 1)}–${f(hi)}" else "${f(lo)}–${f(hi)}"
            "lastBite" -> "${Fmt.num(lo, if (lo % 1 == 0.0) 0 else 1)}–${f(hi)}"
            "screen" -> if (lo >= 60) "${Fmt.num(lo / 60, if (lo % 60 == 0.0) 0 else 1)}–${f(hi)}" else "${f(lo)}–${f(hi)}"
            else -> "${f(lo)}–${f(hi)}"
        }
        else -> "all"
    }
}

// ---------------------------------------------------------------- the four Trends cards

/** Trends: N6 before and after a date (the newest change marked). */
@Composable
fun BeforeAfterCard(s: UiState) {
    val nav = LocalNav.current
    val t = rememberTable(s)
    val marks = s.out.read.marks
    val newest = marks.maxByOrNull { it.date }
    val ba = remember(t, newest) { newest?.let { Reading.beforeAfter(t, it) } }
    val state = readBase(s) ?: if (newest == null) CardState.Empty("Mark a change in your life on Go to a day to set every number before and after it") else CardState.Normal
    val line = if (ba == null || newest == null) null else {
        val head = "${newest.label}, ${Fmt.dayMonth(newest.date)}"
        val fill = if (ba.afterDays < 30) " · day ${ba.afterDays} of 30" else ""
        val top = ba.shifts.firstOrNull()
        if (top == null) "$head: each number needs 10 days on each side$fill"
        else "$head: ${low(top.key)} ${ReadNums.diff(top.key, top.diff)}, ${Reading.effectWord(top.effect).lowercase()}$fill"
    }
    SummaryCard(
        Icons.AutoMirrored.Rounded.CompareArrows, "Before and after", "${marks.size}", if (marks.size == 1) "change marked" else "changes marked",
        line = line, state = state,
    ) { nav.open(X47.ROUTE + "read/before") }
}

/** Trends: N7 sweet spots (the cause and result last picked; steps against HRV next morning at first). */
@Composable
fun SweetSpotsCard(s: UiState) {
    val nav = LocalNav.current
    val t = rememberTable(s)
    val cause = s.out.pref("n7.cause")?.takeIf { it in Reading.CAUSES } ?: "steps"
    val res = s.out.pref("n7.result")?.takeIf { it in Reading.RESULTS } ?: "hrv"
    val w = remember(t, cause, res) { Reading.sweetOf(t, cause, res) } // round 6 C-135: Your best bedtime's gate
    val state = readBase(s) ?: if (!w.ready) CardState.Empty("${causeName(cause)}: needs 2 groups of 5 days or more · ${w.days} days so far") else CardState.Normal
    val line = Reading.sweetLine(w) ?: "${causeName(cause)}: no group stands out yet for ${resLow(res)} · ${w.days} days"
    SummaryCard(Icons.Rounded.Tune, "Sweet spots", null, line = line, state = state, basis = Bases.at("sweet", w.days)) { nav.open(X47.ROUTE + "read/sweet") }
}

/** Trends: V1 find days (the last filter). */
@Composable
fun FindDaysCard(s: UiState) {
    val nav = LocalNav.current
    val t = rememberTable(s)
    val rows = s.out.read.rows
    val f = remember(t, rows) { if (rows.isEmpty()) null else Reading.find(t, rows) }
    val state = readBase(s) ?: if (f == null) CardState.Empty("Build a filter from plain rows, like sleep under 6 h and weekday") else CardState.Normal
    SummaryCard(
        Icons.Rounded.FilterAlt, "Find days", f?.days?.size?.toString(), if (f?.days?.size == 1) "day matches" else "days match",
        line = rows.joinToString(" and ") { Reading.rowWords(it) }.replaceFirstChar { it.uppercase() }, state = state,
    ) { nav.open(X47.ROUTE + "read/find") }
}

/** Trends: V2 any two numbers (the pair last picked; steps and deep sleep at first). */
@Composable
fun TwoNumbersCard(s: UiState) {
    val nav = LocalNav.current
    val t = rememberTable(s)
    val (x, y) = twoPick(s)
    val w = remember(t, x, y) { Reading.two(t, x, y) }
    val state = readBase(s) ?: if (w.most < Reading.MIN_PAIRS) CardState.Empty("${ReadNums.name(x)} and ${low(y)}: needs ${Reading.MIN_PAIRS} days with both · ${w.most} so far") else CardState.Normal
    val b = w.best
    val value = b?.rho?.let { cap(Reading.strength(it)) }
    val line = if (b != null) Reading.twoLine(w, b) else "${ReadNums.name(x)} and ${low(y)}: no link passed the chance check over ${w.most} days"
    SummaryCard(Icons.Rounded.ScatterPlot, "Any two numbers", value, if (b != null) "link" else "", line = line, state = state, basis = Bases.at("two", w.most)) { nav.open(X47.ROUTE + "read/two") }
}

private fun pickOk(k: String?): String? = k?.takeIf { it in ReadNums.byKey }

/** The two numbers picked for V2 (never the same one twice). */
private fun twoPick(s: UiState): Pair<String, String> {
    val x = pickOk(s.out.pref("v2.x")) ?: "steps"
    val y = pickOk(s.out.pref("v2.y"))?.takeIf { it != x } ?: if (x == "deep") "steps" else "deep"
    return x to y
}

// ---------------------------------------------------------------- N6 on Go to a day

private val MARK_IDEAS = listOf("New mattress", "Started the gym", "New job", "Stopped sugar")

/** Words for the change (an idea chip or your own) and the button that marks [day]. */
@Composable
private fun MarkForm(day: LocalDate, real: LocalDate) {
    val a = LocalActs.current
    val c = air
    var text by remember(day) { mutableStateOf("") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MARK_IDEAS.forEach { w -> Chip(w, text == w) { text = if (text == w) "" else w } }
    }
    Spacer(Modifier.height(8.dp))
    BasicTextField(
        text, { if (it.length <= 40) text = it.replace('\n', ' ') },
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
            .padding(horizontal = 12.dp, vertical = 16.dp).semantics { contentDescription = "The change, in your own words" },
        textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), singleLine = true,
        decorationBox = { inner -> Box { if (text.isEmpty()) T("Or your own words", AirType.body, color = c.text2); inner() } },
    )
    Spacer(Modifier.height(12.dp))
    FilledButton(if (day == real) "Mark today" else "Mark ${Fmt.dayMonth(day)}") {
        if (ReadStore.clean(text).isNotEmpty()) { a.out(OutCmd.Read(ReadCmd.AddMark(Mark(day, text)))); text = "" }
    }
}

/** Trends > Go to a day: N6 mark a change in your life on the chosen day. */
@Composable
fun MarkChangeSection(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val real = LocalDate.now(LocalClock.current)
    val day = s.hist.viewDay ?: real
    val here = s.out.read.marks.filter { it.date == day }
    Section("Mark a change") {
        T(if (day == real) "Today, ${Fmt.date(day, real)}" else Fmt.date(day, real), AirType.bodyStrong)
        Spacer(Modifier.height(8.dp))
        MarkForm(day, real)
        if (here.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            RowGroup {
                here.forEachIndexed { i, m ->
                    if (i > 0) Divider()
                    ListRow(m.label, "Marked on this day", trailing = { TextButton("Remove") { a.out(OutCmd.Read(ReadCmd.RemoveMark(m))) } })
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("A change in your life, like a new mattress, the gym or a new job. Before and after sets every number of the 30 days before it against the 30 days from it.")
        if (s.out.read.marks.isNotEmpty()) TextButton("Open Before and after") { nav.open(X47.ROUTE + "read/before") }
    }
}

// ---------------------------------------------------------------- N7 on What helps your sleep

/** Sleep > What helps your sleep: N7's bedtime version, the bedtime rule. */
@Composable
fun BedtimeSweetSpot(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val t = rememberTable(s)
    val ws = remember(t) { Reading.sweets(t, "bed", Reading.BED_RESULTS) } // round 5 C-112: one gate for the three
    Section("Your best bedtime", bedInfo) {
        if (ws.none { it.ready }) {
            EmptyBlock("Shows once 2 bedtime groups have 5 nights each · ${ws.first().days} nights with a bedtime so far.")
            return@Section
        }
        T(ws.firstNotNullOfOrNull { Reading.sweetLine(it) } ?: "No bedtime stands out yet for your sleep.", AirType.bodyStrong)
        Spacer(Modifier.height(8.dp))
        RowGroup {
            ws.forEachIndexed { i, w ->
                if (i > 0) Divider()
                val b = w.best
                ListRow(
                    Reading.resultName(w.result),
                    when {
                        !w.ready -> "Needs 2 groups with 5 nights each · ${w.days} nights"
                        b != null -> "Best ${w.steps[b].label} · ${w.steps[b].n} nights · ${pw(w.p ?: 1.0)}"
                        else -> "No bedtime stands out yet · ${w.days} nights"
                    },
                    value = b?.let { ReadNums.fmt(w.result, w.steps[it].avg!!) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("Bedtime = the start of each night your band saw. A group with under 5 nights is not counted. A pattern, not a cause.")
        TextButton("Every group in Sweet spots") { a.out(OutCmd.Pref("n7.cause", "bed")); nav.open(X47.ROUTE + "read/sweet") }
    }
}

// ---------------------------------------------------------------- the screens

/** "x47:read..." screens. */
@Composable
fun ReadScreen(id: String, s: UiState) {
    when (id.removePrefix("read").removePrefix("/")) {
        "before" -> BeforeAfterScreen(s)
        "sweet" -> SweetScreen(s)
        "find" -> FindScreen(s)
        "two" -> TwoScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }

@Composable
private fun BeforeAfterScreen(s: UiState) {
    val a = LocalActs.current
    val real = LocalDate.now(LocalClock.current)
    val t = rememberTable(s)
    val marks = s.out.read.marks.sortedByDescending { it.date }
    var sel by remember(marks) { mutableIntStateOf(0) }
    DetailScreen("Before and after", beforeInfo) {
        needs("numbers", s)?.let { NeedsBlock(it); return@DetailScreen }
        if (marks.isEmpty()) {
            EmptyBlock("No change marked yet. Mark one below for today, or on any past day in WEEK > Go to a day.")
            Section("Mark a change") { MarkForm(slToday(s), real) }
            return@DetailScreen
        }
        if (marks.size > 1) Section("Your changes") { ChoiceChips(marks.map { "${it.label} · ${Fmt.dayMonth(it.date)}" }, sel.coerceIn(0, marks.size - 1)) { sel = it } }
        val m = marks[sel.coerceIn(0, marks.size - 1)]
        val ba = remember(t, m) { Reading.beforeAfter(t, m) }
        Section("${m.label}, ${Fmt.date(m.date, real)}", beforeInfo) {
            if (ba.afterDays < 30) { Note("Day ${ba.afterDays} of 30 after the change: the after side fills in day by day."); Spacer(Modifier.height(8.dp)) }
            if (ba.shifts.isEmpty()) EmptyBlock("Each number needs 10 days on each side of the date.")
            else RowGroup {
                ba.shifts.forEachIndexed { i, sh ->
                    if (i > 0) Divider()
                    ShiftRow(sh)
                }
            }
            Spacer(Modifier.height(8.dp))
            val notes = buildList {
                if (ba.thin.isNotEmpty()) add("Not shown, under 10 days on a side: " + ba.thin.joinToString(", ") { "${low(it.first)} (${it.second} and ${it.third})" } + ".")
                if (ba.tagged > 0) add("${ba.tagged} tagged day${if (ba.tagged == 1) "" else "s"} left out.")
                add("Moderate is half your usual spread or more, large is one spread or more; Better or Worse is named for a moderate or large change in a number that has a better way. A before and after, not proof of the cause.")
            }
            Note(notes.joinToString(" "))
            Spacer(Modifier.height(8.dp))
            TextButton("Remove this mark") { a.out(OutCmd.Read(ReadCmd.RemoveMark(m))) }
        }
        Section("Mark a change") { MarkForm(slToday(s), real) }
    }
}

/** One number before and after: name and change on top, the averages and days under, then how big in words (never colour alone). */
@Composable
private fun ShiftRow(sh: Reading.Shift) {
    val c = air
    val word = Reading.effectWord(sh.effect)
    Column(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(ReadNums.name(sh.key), AirType.bodyStrong, Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            T(ReadNums.diff(sh.key, sh.diff), AirType.bodyStrong)
        }
        T("${ReadNums.fmt(sh.key, sh.before)} before, ${ReadNums.fmt(sh.key, sh.after)} after · ${sh.nB} and ${sh.nA} days", AirType.secondary, color = c.text2)
        Spacer(Modifier.height(6.dp))
        val size = (if (abs(sh.effect) >= 0.5) "$word change" else word) + " · ${Reading.spreads(sh.effect)}"
        val better = sh.better
        if (better != null) {
            // the way in a short word on the pill (never cut at large text), the size beside it
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusPill(if (better) Tone.GOOD else Tone.WATCH, if (better) "Better" else "Worse")
                T(size, AirType.secondary, color = c.text2)
            }
        } else T(size, AirType.secondary, color = c.text2)
    }
}

@Composable
private fun SweetScreen(s: UiState) {
    val a = LocalActs.current
    val t = rememberTable(s)
    val cause = s.out.pref("n7.cause")?.takeIf { it in Reading.CAUSES } ?: "steps"
    val res = s.out.pref("n7.result")?.takeIf { it in Reading.RESULTS } ?: "hrv"
    val w = remember(t, cause, res) { Reading.sweetOf(t, cause, res) } // round 6 C-135: Your best bedtime's gate
    var sel by remember(w) { mutableStateOf<Int?>(null) }
    DetailScreen("Sweet spots", sweetInfo) {
        needs("numbers", s)?.let { NeedsBlock(it); return@DetailScreen }
        Section("Group days by") {
            ChoiceChips(Reading.CAUSES.map { causeName(it) }, Reading.CAUSES.indexOf(cause)) { a.out(OutCmd.Pref("n7.cause", Reading.CAUSES[it])) }
        }
        Section("Against") {
            ChoiceChips(Reading.RESULTS.map { Reading.resultName(it) }, Reading.RESULTS.indexOf(res)) { a.out(OutCmd.Pref("n7.result", Reading.RESULTS[it])) }
        }
        Section("${causeName(cause)} and ${resLow(res)}", sweetInfo) {
            if (!w.ready) {
                EmptyBlock("Needs 2 groups with 5 days or more each · ${w.days} day${if (w.days == 1) "" else "s"} with both so far.")
                return@Section
            }
            T(Reading.sweetLine(w) ?: "No group stands out yet.", AirType.titleS)
            Spacer(Modifier.height(4.dp))
            Note(
                if (w.best != null) "Its days against all the others: ${pw(w.p ?: 1.0)} (Welch t-test). From ${w.days} days."
                else "The best-looking group${w.candidate?.let { " (${w.steps[it].label})" } ?: ""} did not pass the check against the other days" +
                    (w.p?.let { " (${pw(it)})" } ?: "") + ". From ${w.days} days.",
            )
            Spacer(Modifier.height(12.dp))
            val c = air
            val cd = ChartData(
                ChartKind.BARS, w.steps.map { it.avg }, w.steps.map { "${it.label}: ${it.n} day${if (it.n == 1) "" else "s"}" },
                w.steps.indices.map { it to tick(cause, w.steps[it]) }, ReadNums.byKey[res]?.unit.orEmpty(), { ReadNums.fmt(res, it) },
                "${causeName(cause)} in ${w.steps.size} groups against ${Reading.resultName(res)}: " +
                    w.steps.joinToString("; ") { st -> "${st.label}, ${st.avg?.let { ReadNums.fmt(res, it) } ?: "none"}, ${st.n} days" } + ".",
                marks = w.best?.let { listOf(it to "Best") }.orEmpty(),
                colors = w.steps.map { if (it.n < Reading.MIN_STEP) c.grid else null },
            )
            Panel { AirChart(cd, sel, { sel = it }) }
            Spacer(Modifier.height(12.dp))
            RowGroup {
                w.steps.forEachIndexed { i, st ->
                    if (i > 0) Divider()
                    ListRow(
                        cap(st.label),
                        "${st.n} day${if (st.n == 1) "" else "s"}" + if (st.n < Reading.MIN_STEP) " · too few days to count" else "",
                        value = st.avg?.let { ReadNums.fmt(res, it) },
                        pill = if (i == w.best) Tone.GOOD to "Best" else null,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Each day's ${causeName(cause).lowercase()} against the night that follows and the next morning. Greyed groups have under 5 days. A pattern in your own days, not a cause.")
        }
    }
}

@Composable
private fun FindScreen(s: UiState) {
    val a = LocalActs.current
    val real = LocalDate.now(LocalClock.current)
    val t = rememberTable(s)
    val rows = s.out.read.rows
    fun set(r: List<FRow>) = a.out(OutCmd.Read(ReadCmd.SetRows(r)))
    DetailScreen("Find days", findInfo) {
        needs("numbers", s)?.let { NeedsBlock(it); return@DetailScreen }
        Section("Your rows") {
            if (rows.isEmpty()) Note("No rows yet. Add one below; rows are joined by and.")
            else {
                RowGroup {
                    rows.forEachIndexed { i, r ->
                        if (i > 0) Divider()
                        ListRow(if (i > 0) "and ${Reading.rowWords(r)}" else cap(Reading.rowWords(r)), trailing = { TextButton("Remove") { set(rows.filterIndexed { k, _ -> k != i }) } })
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton("Clear all rows") { set(emptyList()) }
            }
        }
        if (rows.isEmpty()) {
            Section("Add a row") { RowBuilder(t) { set(rows + it) } }
            return@DetailScreen
        }
        val f = remember(t, rows) { Reading.find(t, rows) }
        Section("${f.days.size} day${if (f.days.size == 1) "" else "s"} match", findInfo) {
            Note(
                listOfNotNull(
                    "Against ${f.others} other day${if (f.others == 1) "" else "s"}.",
                    if (f.unknown > 0) "${f.unknown} day${if (f.unknown == 1) "" else "s"} a row could not judge, left out." else null,
                    if (f.tagged > 0) "${f.tagged} tagged day${if (f.tagged == 1) "" else "s"} left out." else null,
                ).joinToString(" "),
            )
            Spacer(Modifier.height(8.dp))
            if (f.cmp.isEmpty()) EmptyBlock(if (f.days.size < Reading.MIN_FIND) "Needs ${Reading.MIN_FIND} matching days to compare · ${f.days.size} so far." else "No other number has ${Reading.MIN_FIND} days on each side.")
            else RowGroup {
                f.cmp.forEachIndexed { i, c ->
                    if (i > 0) Divider()
                    ListRow(
                        ReadNums.name(c.key),
                        "${ReadNums.fmt(c.key, c.on)} on these days, ${ReadNums.fmt(c.key, c.off)} on the others · ${c.nOn} and ${c.nOff} days",
                        value = ReadNums.diff(c.key, c.diff),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Note(
                (if (f.hidden.isNotEmpty()) "Not shown, under ${Reading.MIN_FIND} days on a side: " + f.hidden.joinToString(", ") { "${low(it.first)} (${it.second} and ${it.third})" } + ". " else "") +
                    "Averages of your own days, not causes.",
            )
        }
        if (f.days.isNotEmpty()) Section("The days") {
            RowGroup {
                f.days.take(SHOW).forEachIndexed { i, d ->
                    if (i > 0) Divider()
                    ListRow(Fmt.date(d, real), dayLine(t, d), chevron = true) { a.hist(HistCmd.ViewDay(if (d == real) null else d)) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note(if (f.days.size > SHOW) "The newest $SHOW of ${f.days.size}. Tap a day to open the whole app on that day." else "Tap a day to open the whole app on that day.")
        }
        Section("Add a row") { RowBuilder(t) { set(rows + it) } }
    }
}

private const val SHOW = 10

/** "7 h 5 m sleep · 8,200 steps · resting 56 bpm" for a found day. */
private fun dayLine(t: DayTable, d: LocalDate): String = listOfNotNull(
    t.v(d, "sleep")?.let { "${ReadNums.fmt("sleep", it)} sleep" },
    t.v(d, "steps")?.let { ReadNums.fmt("steps", it) },
    t.v(d, "rest")?.let { "resting ${ReadNums.fmt("rest", it)}" },
).joinToString(" · ").ifEmpty { "No sleep, steps or resting heart rate kept" }

/** V1: one plain row at a time: a number with under / over / between, weekday, weekend or a tag. */
@Composable
private fun RowBuilder(t: DayTable, onAdd: (FRow) -> Unit) {
    var kind by remember { mutableIntStateOf(0) }
    ChoiceChips(listOf("A number", "Weekday", "Weekend", "A tag"), kind) { kind = it }
    Spacer(Modifier.height(12.dp))
    when (kind) {
        0 -> {
            val keys = t.keys(3).ifEmpty { ReadNums.all.map { it.key } }
            var key by remember(keys) { mutableStateOf(if ("sleep" in keys) "sleep" else keys.first()) }
            var op by remember { mutableIntStateOf(0) }
            val step = ReadNums.byKey[key]?.step ?: 1.0
            var va by remember(key) { mutableDoubleStateOf(Reading.defaultValue(t, key)) }
            var vb by remember(key) { mutableDoubleStateOf(Reading.defaultValue(t, key) + 2 * step) }
            T("Number", AirType.label, color = air.text2)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { keys.forEach { k -> Chip(ReadNums.name(k), k == key) { key = k } } }
            Spacer(Modifier.height(12.dp))
            Segmented(listOf("Under", "Over", "Between"), op) { op = it }
            Spacer(Modifier.height(8.dp))
            ValueStepper(if (op == 2) "From" else "Value", key, va) { va = it }
            if (op == 2) ValueStepper("To", key, vb) { vb = it }
            Spacer(Modifier.height(8.dp))
            val row = FRow("num", key, Op.entries[op], va, vb)
            FilledButton("Add: ${Reading.rowWords(row)}") { onAdd(row) }
        }
        1 -> FilledButton("Add: weekday") { onAdd(FRow("weekday")) }
        2 -> FilledButton("Add: weekend") { onAdd(FRow("weekend")) }
        else -> {
            Note("Days you tagged in WEEK > Go to a day.")
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DayTag.entries.forEach { tg -> Chip(tg.word, false) { onAdd(FRow("tag", tg.key)) } }
            }
        }
    }
}

/** A filter value with − and + by the number's own step (48 dp targets). */
@Composable
private fun ValueStepper(title: String, key: String, v: Double, onChange: (Double) -> Unit) {
    val n = ReadNums.byKey[key]
    val step = n?.step ?: 1.0
    val lo = if (key == "skin") -5.0 else 0.0
    val hi = if (n?.clock == true) 1440.0 - step else Double.MAX_VALUE
    val words = ReadNums.fmt(key, v)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        T(title, AirType.body, Modifier.weight(1f))
        IconTarget(Icons.Rounded.Remove, "Lower $title") { onChange((v - step).coerceIn(lo, hi)) }
        T(words, AirType.bodyStrong, Modifier.width(112.dp).semantics { contentDescription = "$title: $words" }, align = TextAlign.Center)
        IconTarget(Icons.Rounded.Add, "Raise $title") { onChange((v + step).coerceIn(lo, hi)) }
    }
}

@Composable
private fun TwoScreen(s: UiState) {
    val a = LocalActs.current
    val t = rememberTable(s)
    val (x, y) = twoPick(s)
    val keys = t.keys(3).ifEmpty { ReadNums.all.map { it.key } }
    val w = remember(t, x, y) { Reading.two(t, x, y) }
    var lag by remember(w) { mutableIntStateOf(w.best?.lag ?: w.fits.maxByOrNull { it.n }?.lag ?: 0) }
    fun pick(first: Boolean, k: String) {
        if (first) { a.out(OutCmd.Pref("v2.x", k)); if (k == y) a.out(OutCmd.Pref("v2.y", x)) }
        else { a.out(OutCmd.Pref("v2.y", k)); if (k == x) a.out(OutCmd.Pref("v2.x", y)) }
    }
    DetailScreen("Any two numbers", twoInfo) {
        needs("numbers", s)?.let { NeedsBlock(it); return@DetailScreen }
        Section("${ReadNums.name(x)} and ${low(y)}", twoInfo) {
            if (w.most < Reading.MIN_PAIRS) {
                EmptyBlock("Needs ${Reading.MIN_PAIRS} days with both numbers · ${w.most} so far.")
                return@Section
            }
            val b = w.best
            T(if (b != null) Reading.twoLine(w, b) else "No link passed the chance check (${w.tested} lag${if (w.tested == 1) "" else "s"} tested over up to ${w.most} days).", AirType.titleS)
            Spacer(Modifier.height(12.dp))
            Segmented(listOf("Same day", "Next day", "2 days later"), lag) { lag = it }
            Spacer(Modifier.height(12.dp))
            // 5.2 V2: today's dot ringed when today has both numbers, else the newest pair and why not today
            val pts = w.pairs[lag].orEmpty()
            Panel { Scatter(pts, x, y, lag, remember(t, w, lag) { Reading.ring(t, x, y, lag, pts) }) }
            Spacer(Modifier.height(12.dp))
            ValueRows(w.fits.map { f ->
                Triple(
                    cap(Reading.lagWords(f.lag)),
                    if (f.rho == null) "${f.n} day pairs: needs ${Reading.MIN_PAIRS}"
                    else "Rank correlation ${Fmt.num(f.rho, 2)} · ${pw(f.p ?: 1.0)} · ${f.n} days",
                    when { f.rho == null -> "–"; f.pass -> cap(Reading.strength(f.rho)); else -> "No link" },
                )
            })
            Spacer(Modifier.height(8.dp))
            Note("${w.tested} lag${if (w.tested == 1) "" else "s"} tested; a lag counts as a link only after the Benjamini-Hochberg correction at 1 false find in 10. A link, not a cause.")
        }
        Section("First number, across") { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { keys.forEach { k -> Chip(ReadNums.name(k), k == x) { pick(true, k) } } } }
        Section("Second number, up") { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { keys.forEach { k -> Chip(ReadNums.name(k), k == y) { pick(false, k) } } } }
    }
}

/** 5.2 V2: the ring's words: "today", "today's deep sleep, after yesterday's steps", or the newest pair's date and why not today. */
internal fun ringWords(r: Reading.Ring, x: String, y: String, lag: Int, real: LocalDate): String {
    val xn = ReadNums.byKey[x]?.lower ?: x
    val yn = ReadNums.byKey[y]?.lower ?: y
    return when {
        r.today && lag == 0 -> "today"
        r.today && lag == 1 -> "today's $yn, after yesterday's $xn"
        r.today -> "today's $yn, 2 days after $xn"
        else -> "${Fmt.date(r.date, real)}, the newest pair · today has no dot: ${r.why}"
    }
}

/** A dot per day pair; today's ringed (or the newest, with why not today) and named below (never colour alone); one Canvas draw. */
@Composable
private fun Scatter(pts: List<Triple<LocalDate, Double, Double>>, x: String, y: String, lag: Int, ring: Reading.Ring?) {
    val c = air
    val real = LocalDate.now(LocalClock.current)
    if (pts.isEmpty() || ring == null) { EmptyBlock("No day pairs at this lag."); return }
    val newest = Triple(ring.date, ring.x, ring.y)
    val words = ringWords(ring, x, y, lag, real)
    val xs = pts.map { it.second }
    val ys = pts.map { it.third }
    var x0 = xs.min(); var x1 = xs.max(); var y0 = ys.min(); var y1 = ys.max()
    if (x1 - x0 < 1e-9) { x0 -= 1; x1 += 1 }
    if (y1 - y0 < 1e-9) { y0 -= 1; y1 += 1 }
    // short axis words: "91 min", "6.9 h", "8,200"
    fun axis(k: String, v: Double) = when (k) {
        "steps", "kcal" -> Fmt.count(v)
        "deep", "rem", "stress", "screen" -> "${Fmt.num(v)} min"
        "sleep" -> "${Fmt.num(v, 1)} h"
        else -> ReadNums.fmt(k, v)
    }
    val summary = "${pts.size} days: ${ReadNums.name(x)} across, ${ReadNums.name(y)} ${Reading.lagWords(lag)} up. The ring is $words: " +
        "${ReadNums.fmt(x, newest.second)} and ${ReadNums.fmt(y, newest.third)}."
    Column(Modifier.fillMaxWidth()) {
        T(ReadNums.name(y) + ", ${Reading.lagWords(lag)}", AirType.secondary, color = c.text2)
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.height(220.dp).padding(end = 8.dp)) {
                T(axis(y, y1), AirType.secondary, color = c.text2, maxLines = 1)
                Spacer(Modifier.weight(1f))
                T(axis(y, y0), AirType.secondary, color = c.text2, maxLines = 1)
            }
            Column(Modifier.weight(1f)) {
                Canvas(Modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = summary }) {
                    val pad = 8.dp.toPx()
                    val w = size.width - 2 * pad
                    val h = size.height - 2 * pad
                    for (k in 0..3) {
                        val yy = pad + h * k / 3f
                        drawLine(c.grid, Offset(pad, yy), Offset(pad + w, yy), 1.dp.toPx())
                    }
                    fun px(v: Double) = pad + ((v - x0) / (x1 - x0)).toFloat() * w
                    fun py(v: Double) = pad + h - ((v - y0) / (y1 - y0)).toFloat() * h
                    val dot = c.series.copy(alpha = 0.55f)
                    val r = 4.dp.toPx()
                    for ((_, a, b) in pts) drawCircle(dot, r, Offset(px(a), py(b)))
                    val o = Offset(px(newest.second), py(newest.third))
                    drawCircle(c.accent, r * 1.2f, o)
                    drawCircle(c.text, r * 2.4f, o, style = Stroke(2.dp.toPx()))
                }
                Row(Modifier.fillMaxWidth()) {
                    T(axis(x, x0), AirType.secondary, color = c.text2, maxLines = 1)
                    Spacer(Modifier.weight(1f))
                    T(axis(x, x1), AirType.secondary, color = c.text2, maxLines = 1)
                }
            }
        }
        T(ReadNums.name(x), AirType.secondary, Modifier.fillMaxWidth(), color = c.text2, align = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(20.dp)) {
                drawCircle(c.accent, 4.8.dp.toPx())
                drawCircle(c.text, 9.dp.toPx(), style = Stroke(2.dp.toPx()))
            }
            Spacer(Modifier.width(8.dp))
            T("Ring: $words", AirType.secondary, Modifier.weight(1f), color = c.text2)
        }
    }
}
