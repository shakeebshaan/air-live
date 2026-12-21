package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.max
import kotlin.math.roundToInt

// Air Live 4.13 fork C: V3 where a day ranks (every number's history screen), V4 what moved this month (Trends > Your
// numbers, a Today card on the first days of a month, its own screen "x413:ranks/moved"), U9 next milestones (Trends >
// Records and streaks), U12 four questions on Today (a view switch). CLEAR look, the kit's own pieces.

// ---------------------------------------------------------------- V3 where a day ranks

/** "resting heart rate", but "HRV", "SpO2", "VO2 max" kept as written. */
private fun rankName(name: String): String {
    val w = name.substringBefore(' ')
    return if (w.drop(1).any { it.isUpperCase() || it.isDigit() } || w.length > 1 && w[1].isUpperCase()) name else name.replaceFirstChar { it.lowercase() }
}

/**
 * V3, on every number's history screen (NumberDetail.kt, after the summary rows; fork B calls it on its own numbers too):
 * where [day]'s value ranks among the days in [days] ("better than 83 % of your last 365 days") with the spread of the days
 * as bars and the day marked. [up]: true = higher is better, false = lower, null = neither (say "higher than"). [fmt] writes
 * a value with its unit.
 */
@Composable
fun WhereTodayRanks(name: String, up: Boolean?, fmt: (Double) -> String, days: Map<LocalDate, Double>, day: LocalDate?, s: UiState, growing: Boolean = false) {
    val d = day ?: return
    val tags = s.out.tags.tags
    val r = remember(days, d, up, tags) { Ranks.rank(days, d, up, tags.keys, fmt) } // round 4 P-73: the same as shown
    val now = LocalDate.now(LocalClock.current)
    val lname = rankName(name)
    val way = when (up) {
        true -> "\"Better than\" is the share of those days below it"
        false -> "Lower is better here, so \"better than\" is the share of those days above it"
        null -> "This number has no better way, so \"higher than\" is the share of those days below it"
    }
    val info = InfoText(
        what = "Where one day's value ranks among your other days of the last ${Ranks.WINDOW}, for $lname.",
        how = "The other days with a value in the ${Ranks.WINDOW} days up to and including the day are counted below, above and " +
            "equal to it, tagged days left out. $way; days with the same value count half. Needs ${Ranks.MIN_DAYS} days with a value. " +
            "The bars: every one of those days, the day too, in ${Ranks.BINS} equal steps from the lowest to the highest; the day's " +
            "step is outlined and labelled." +
            (if (r.share != null) " Now: ${r.below} below, ${r.above} above and ${r.same} the same, of ${r.others} other days." else ""),
        from = "Your band's days (or the scores worked out for each day) kept on this phone; counted on this phone.",
    )
    Section("Where this day ranks", info) {
        val v = r.value
        when {
            // C-18: a sum like steps still grows today, so a whole-day rank would call a morning "lowest"
            Ranks.waitsForDayEnd(growing, d, now) -> Note("Today is still adding up, so it ranks once the day is over. Pick an earlier day on the chart.")
            v == null -> Note("No $lname on ${Fmt.date(d, now)}: pick a day with a value on the chart.")
            r.share == null -> Note("Shows once there are ${Ranks.MIN_DAYS} days with a value in the last ${Ranks.WINDOW}: ${r.n} of ${Ranks.MIN_DAYS} so far.")
            else -> {
                T(Ranks.rankLine(r, up), AirType.titleS)
                Spacer(Modifier.height(4.dp))
                val tagWord = DayTag.of(tags[d])?.word?.lowercase()
                Note(
                    "${Fmt.date(d, now)}: ${fmt(v)}, against ${r.others} other days with a value since ${r.first?.let { Fmt.date(it, now) } ?: "–"}. " +
                        when (r.same) {
                            0 -> "No other day has the same value (a day with the same value would count half)."
                            1 -> "1 other day has the same value: it counts half."
                            else -> "${r.same} other days have the same value: they count half."
                        } +
                        (if (r.tagged > 0) " ${r.tagged} tagged day${if (r.tagged == 1) "" else "s"} left out." else "") +
                        (if (tagWord != null) " This day is tagged $tagWord: it is ranked, not counted among the others." else ""),
                )
                Spacer(Modifier.height(12.dp))
                val talk = "The spread of your ${r.n} days, from ${fmt(r.lo)} to ${fmt(r.hi)} in ${r.bins.size} equal steps. " +
                    "This day, ${fmt(v)}, is in step ${r.dayBin + 1} with ${r.bins.getOrElse(r.dayBin) { 0 }} days."
                RankBars(r, v, fmt, talk)
            }
        }
    }
}

/** A child placed with its centre at [f] of the width (kept inside the edges). */
@Composable
private fun AtFraction(f: Float, content: @Composable () -> Unit) {
    Layout(content, Modifier.fillMaxWidth()) { ms, cs ->
        val p = ms.first().measure(cs.copy(minWidth = 0))
        val w = cs.maxWidth
        layout(w, p.height) { p.place((f * w - p.width / 2f).roundToInt().coerceIn(0, max(0, w - p.width)), 0) }
    }
}

/** The spread as bars: counts as heights, the day's step filled, outlined and labelled "This day" (never colour alone). */
@Composable
private fun RankBars(r: DayRank, v: Double, fmt: (Double) -> String, talk: String) {
    val c = air
    val k = r.bins.size.coerceAtLeast(1)
    val f = (r.dayBin.coerceAtLeast(0) + 0.5f) / k
    Column(Modifier.fillMaxWidth()) {
        AtFraction(f) { T("This day", AirType.label) }
        Spacer(Modifier.height(4.dp))
        Canvas(Modifier.fillMaxWidth().height(96.dp).clearAndSetSemantics { contentDescription = talk }) {
            val gap = 4.dp.toPx()
            val line = 2.dp.toPx()
            val w = (size.width - gap * (k - 1)) / k
            val top = (r.bins.maxOrNull() ?: 1).coerceAtLeast(1)
            for (i in 0 until k) {
                val x = i * (w + gap)
                val n = r.bins.getOrElse(i) { 0 }
                val h = if (n == 0) 0f else max(line, (size.height - line * 2) * n / top)
                val mine = i == r.dayBin
                if (h > 0f) drawRect(if (mine) c.accent else c.series.copy(alpha = 0.38f), Offset(x, size.height - h), Size(w, h))
                if (mine) drawRect(c.text, Offset(x + line / 2, line / 2), Size(w - line, size.height - line), style = Stroke(line))
            }
            drawLine(c.outline, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1.dp.toPx())
        }
        Spacer(Modifier.height(4.dp))
        AtFraction(f) { T(fmt(v), AirType.bodyStrong) }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            T("Lowest ${fmt(r.lo)}", AirType.secondary, Modifier.weight(1f), air.text2)
            Spacer(Modifier.width(8.dp))
            T("Highest ${fmt(r.hi)}", AirType.secondary, Modifier.weight(1f), air.text2, align = TextAlign.End)
        }
    }
}

// ---------------------------------------------------------------- V4 what moved this month

private fun movedInfo(): InfoText = InfoText(
    what = "Each of the 25 numbers, one month's average against the month before, ordered by how far it moved.",
    how = "Each number's average over the month just ended minus its average over the month before, divided by your usual " +
        "spread: the middle half's width of the earlier month's days (never under half the number's own round step). Under " +
        "a quarter of that spread is about the same. A number needs ${Ranks.MIN_MONTH} days with a value in each month; tagged " +
        "days are left out of both. The three that moved furthest the better way and the three furthest the worse way come " +
        "first; numbers with no better way rank by size only, below. This month so far uses its full days so far against " +
        "the month just ended.",
    from = "Your band's days and the scores worked out for each day, kept on this phone; worked out on this phone.",
)

private fun wayIcon(w: Int): ImageVector = when (w) {
    1 -> Icons.Rounded.ArrowUpward
    -1 -> Icons.Rounded.ArrowDownward
    else -> Icons.AutoMirrored.Rounded.ArrowForward
}

/** Trends > Your numbers (TrNumbersScreen), after 4.6's UsualMovedSection: V4 what moved this month. */
@Composable
fun MovedMonthSection(s: UiState) {
    val r = s.out.ranks
    if (!r.ready) return
    Section("What moved this month", movedInfo()) { MovedBody(s) }
}

/** V4's list: the two comparisons (the month just ended, this month so far), the 3 + 3 on top, the rest by size. */
@Composable
internal fun MovedBody(s: UiState) {
    val r = s.out.ranks
    val ended = r.moved
    if (ended == null) { Note("Working out the months from your band's days…"); return }
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val so = r.soFar
    // short chips (the month alone) so large text never cuts them; the note under them names both months
    ChoiceChips(listOf(Ranks.monthName(ended.nowFrom), "This month so far"), if (so == null) 0 else mode) { mode = it }
    val m = if (mode == 1 && so != null) so else ended
    val beforeDays = (java.time.temporal.ChronoUnit.DAYS.between(m.beforeFrom, m.beforeTo) + 1).toInt()
    Spacer(Modifier.height(8.dp))
    Note(
        "${Ranks.movedTitle(m)}: ${m.nowDays} ${if (m.soFar) "full " else ""}day${if (m.nowDays == 1) "" else "s"} against $beforeDays. " +
            "Each number's average; the change measured in your usual spread (the middle half of ${Ranks.monthName(m.beforeFrom)}'s days), " +
            "about the same under a quarter of it." +
            (if (m.tagged > 0) " ${m.tagged} tagged day${if (m.tagged == 1) "" else "s"} left out." else ""),
    )
    if (m.all.isEmpty()) {
        Spacer(Modifier.height(12.dp))
        EmptyBlock(if (m.soFar && m.nowDays < Ranks.MIN_MONTH) "This month has ${m.nowDays} full day${if (m.nowDays == 1) "" else "s"} so far; each number needs ${Ranks.MIN_MONTH}." else "No number has ${Ranks.MIN_MONTH} days with a value in both months yet.")
    }
    MoveGroup("Moved the better way", m.best)
    MoveGroup("Moved the worse way", m.worst)
    MoveGroup(if (m.best.isEmpty() && m.worst.isEmpty()) "By how far each moved" else "Everything else, by how far it moved", m.rest)
    if (m.few.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        Note(
            "Too few days (under ${Ranks.MIN_MONTH} in a month), listed apart: " +
                m.few.joinToString("; ") { (k, a, b) -> "${Metrics.byKey[k]?.name ?: k} ${a} and ${b}" } + ".",
        )
    }
}

@Composable
private fun MoveGroup(title: String, moves: List<Move>) {
    if (moves.isEmpty()) return
    val nav = LocalNav.current
    Spacer(Modifier.height(16.dp))
    T(title, AirType.titleS)
    Spacer(Modifier.height(8.dp))
    RowGroup {
        moves.forEachIndexed { i, m ->
            if (i > 0) Divider(56.dp)
            val def = Metrics.byKey.getValue(m.key)
            // the short word keeps the row's text wide; the line under the name says "about the same" in full
            ListRow(def.name, Ranks.moveLine(m), wayIcon(m.way), value = if (m.way == 0) "Steady" else Ranks.wayWord(m.way), chevron = true) { nav.open("number:${m.key}") }
        }
    }
}

/** Today card "moved" (TODAY_CARDS, after "Your week"): V4 on the first days of a month only; else draws nothing. */
@Composable
fun MovedMonthTodayCard(s: UiState) {
    val r = s.out.ranks
    val m = r.moved ?: return
    val today = LocalDate.now(LocalClock.current)
    if (!Ranks.cardShows(today, r.seen, m, r.at)) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val month = YearMonth.from(today).toString()
    val better = m.all.count { it.better == true }
    val worse = m.all.count { it.better == false }
    val top = m.all.filter { it.way != 0 }.maxByOrNull { kotlin.math.abs(it.effect) }
    SummaryCard(
        Icons.Rounded.Equalizer, "What moved this month", "${m.moved}", "of ${m.all.size} numbers moved",
        line = "${Ranks.movedTitle(m)}: $better the better way, $worse the worse way" +
            (top?.let { " · furthest: ${Metrics.byKey[it.key]?.name ?: it.key}, ${Ranks.wayWord(it.way).lowercase()}" } ?: ""),
    ) { a.out(OutCmd.Ranks(RanksCmd.Seen(month))); nav.open(X413.ROUTE + "ranks/moved") }
}

// ---------------------------------------------------------------- U9 next milestones

private val MILES_INFO = InfoText(
    what = "The next round mark of each total and run, and about when you reach it at your pace.",
    how = "Totals this year (steps, distance, heartbeats) and all time (shown when your kept days go back before this year " +
        "and the mark comes within a year): the next of 1, 2 or 5 times a power of ten above the total. Runs (days at your step " +
        "goal, your floor, kept bedtime promises): the next of 7, 14, 21, 30, 50, 100, 150, 200 and 365. Pace = the average " +
        "per day of your last 14 full days (7 with a reading at least). About when = what is left ÷ the pace, rounded up to " +
        "whole days, today the first of them; a run needs one more day per day, today included while it can still count. " +
        "When a this-year mark comes after 31 December, the row says where your pace lands by 31 December instead.",
    from = "Your band's days kept on this phone, Records' run of days at your step goal, your floor and your promises; worked out on this phone.",
)

/** Trends > Records and streaks (TrRecordsScreen), right after Streaks: U9 next milestones. */
@Composable
fun MilestonesSection(s: UiState) {
    val ins = s.insight ?: return
    Section("Next milestones", MILES_INFO) {
        if (s.past) { Note("Next milestones are worked out for today. Go back to today to see them."); return@Section }
        val today = DayClock.today(LocalClock.current) // round 5 C-123: the day you live (DayClock), as Records
        val p = s.out.plans
        val tags = s.out.tags.tags.keys
        val totals = s.out.ranks.totals
        val cfg = PlanKeys.floor(s.out)
        // round 5 C-77: today's merged steps (MOVE's) and the run's own words (each day at its own goal)
        val todaySteps = StepsNow.steps(s, today, LocalClock.current.zone)?.toInt()
        // round 6 C-149: the run as Records' header counts it now (GoalDays.recordsNow)
        val runNow = GoalDays.recordsNow(s, ins, LocalClock.current.zone)?.r?.current ?: ins.records?.current
        val miles = remember(ins, totals, p.ready, p.floor, p.promises, tags, today, cfg, todaySteps, runNow) {
            Ranks.miles(MileIn(today, ins.year, totals, runNow, p.floor.takeIf { p.ready }, Floor.words(cfg), p.promises, tags, ins.records?.goal ?: 10_000, todaySteps, ins.records?.let(GoalDays::runWhat)))
        }
        if (miles.isEmpty()) { Note("Shows once your band's days hold steps, distance or heartbeats."); return@Section }
        RowGroup {
            miles.forEachIndexed { i, m ->
                if (i > 0) Divider(56.dp)
                MileRow(m)
            }
        }
        Spacer(Modifier.height(8.dp))
        Note(
            "Round marks: 1, 2 or 5 times a power of ten; runs 7, 14, 21, 30, 50, 100, 150, 200, 365. About when = what is left ÷ " +
                "your pace (the average of your last 14 full days). Active and zone minutes are not kept day by day, so they have no total here.",
        )
    }
}

/** One milestone: the mark, then when (its own line, so long dates and "not at this pace" never squeeze the words), then how. */
@Composable
private fun MileRow(m: Mile) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Rounded.TrackChanges, null, Modifier.padding(top = 2.dp).size(24.dp), tint = air.text2)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            T(m.title, AirType.body)
            T(m.whenText.replaceFirstChar { it.uppercase() }, AirType.bodyStrong)
            T(m.sub, AirType.secondary, color = air.text2)
        }
    }
}

// ---------------------------------------------------------------- U12 four questions

/** Today, on top of the cards: U12 the view switch (cards or four questions); true = draw [FourQuestions] instead of the cards. */
@Composable
fun TodayViewSwitch(s: UiState): Boolean {
    val a = LocalActs.current
    val q = s.out.pref(Ranks.U12_VIEW) == "questions"
    Segmented(listOf("Cards", "Four questions"), if (q) 1 else 0) { a.out(OutCmd.Pref(Ranks.U12_VIEW, if (it == 1) "questions" else null)) }
    return q
}

private fun cueWords(c: Cue): String = when (c) {
    Cue.HIGH_STILL -> "high while still"
    Cue.LOW -> "under the floor"
    else -> "left your zone"
}

/** The four answers for the day Today shows ([real] = the clock's today); null before the insights are read. */
internal fun fourAnswers(s: UiState, real: LocalDate): List<Answer>? {
    val ins = s.insight ?: return null
    val day = s.hist.past?.date ?: real
    val p = s.out.plans
    val alert = s.burn.cue?.takeIf { (c, t) ->
        c in setOf(Cue.HIGH_STILL, Cue.LOW, Cue.LEFT_ZONE) && Instant.ofEpochMilli(t).atZone(heartZone).toLocalDate() == real
    }?.let { (c, t) -> cueWords(c) to t }
    return Ranks.four(FourIn(
        day, real, ins.year, s.out.tags.tags.keys, ins.fitness?.fitAge, ins.load, ins.offDay, ins.offFirst,
        p.spikes.takeIf { p.ready }, alert, s.burn.alerts.on, heartZone,
    ))
}

/** Today in the four-questions view (U12). */
@Composable
fun FourQuestions(s: UiState) {
    val nav = LocalNav.current
    val real = LocalDate.now(LocalClock.current)
    needs("readiness", s)?.let { NeedsBlock(it); return }
    val ins = s.insight
    if (ins == null) { EmptyOrWait("Reading your band's days…"); return }
    val p = s.out.plans
    val answers = remember(ins, p.ready, p.spikes, s.burn.cue, s.burn.alerts.on, s.out.tags.tags, s.hist.past?.date, real) { fourAnswers(s, real) } ?: return
    RowGroup {
        answers.forEachIndexed { i, a ->
            if (i > 0) Divider()
            QuestionRow(a) { nav.info(reasonInfo(a)) }
        }
    }
    Note("Each answer is a fixed rule over numbers Air Live already has, worked out on this phone. Tap one for its rule and the numbers it used.")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionRow(a: Answer, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(role = Role.Button, onClickLabel = "Why", onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            T(Ranks.question(a.id), AirType.titleS)
            Spacer(Modifier.height(4.dp))
            T(a.sentence, AirType.body)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                T(a.number, AirType.bodyStrong)
                StatusPill(a.tone, a.word)
            }
            a.past?.let { Spacer(Modifier.height(4.dp)); Note(it) }
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
    }
}

/** An answer's reason sheet: the fixed rule, the numbers it used with their dates, where each comes from. */
internal fun reasonInfo(a: Answer): InfoText {
    // the rule, then each number it used on its own line
    val how = (RanksText.RULES[a.id] ?: "") + "\n\nNumbers used:\n" + a.used.joinToString("\n") { "· $it." }
    val from = RanksText.FROM[a.id] ?: ""
    val good = listOfNotNull(a.past, if (!a.enough) "It says nothing until it has enough to go on." else null).joinToString(" ").ifEmpty { null }
    return when (a.id) {
        "heart" -> InfoText(what = "Your heart in one sentence: ${a.sentence}", how = how, from = from, good = good, title = "How is my heart?")
        "fit" -> InfoText(what = "Your fitness in one sentence: ${a.sentence}", how = how, from = from, good = good, title = "How fit am I?")
        "off" -> InfoText(what = "Whether something is off, in one sentence: ${a.sentence}", how = how, from = from, good = good, title = "Is something off?")
        else -> InfoText(what = "Where you are heading, in one sentence: ${a.sentence}", how = how, from = from, good = good, title = "Where am I heading?")
    }
}

// ---------------------------------------------------------------- the screen

/** "x413:ranks..." ("ranks/moved": What moved this month, opened from its Today card). */
@Composable
fun RanksScreen(id: String, s: UiState) {
    val a = LocalActs.current
    val today = LocalDate.now(LocalClock.current)
    val month = YearMonth.from(today).toString()
    val r = s.out.ranks
    // opening the full list counts as opening the card: it stays away until next month
    LaunchedEffect(month) { if (r.ready && r.seen != month && today.dayOfMonth <= 7) a.out(OutCmd.Ranks(RanksCmd.Seen(month))) }
    DetailScreen("What moved this month", movedInfo()) {
        if (!r.ready || r.moved == null) EmptyBlock("Working out the months from your band's days…")
        else Column(Modifier.fillMaxWidth()) { MovedBody(s) }
    }
}
