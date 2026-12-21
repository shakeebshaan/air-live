package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * 4.7 Experiments on screen, fork X: the Today card (the running experiment, today's test or normal day; on Sundays the
 * offers), the Trends card, Sleep rhythm's worst night of the week (P8), and the screens "x47:exp" (running, offers,
 * playbook), "x47:exp-new" (the builder) and "x47:exp/<id>" (one experiment: its days, its result and the sum behind it).
 */

private const val R_EXP = X47.ROUTE + "exp"
private const val R_NEW = X47.ROUTE + "exp-new"
private fun rOne(id: Long) = X47.ROUTE + "exp/$id"

@Composable
private fun today(): LocalDate = DayClock.today(LocalClock.current) // round 6 C-117: the lived day, as ExpMath counts it

@Composable
private fun zone(): ZoneId = LocalClock.current.zone

/** N4: this week's offers from the state the app holds. */
@Composable
private fun offersOf(s: UiState): List<ExpMath.Offer> {
    val ins = s.insight
    val zone = zone()
    val today = today()
    val scores = s.out.exp.scores
    val list = s.out.exp.list
    return remember(ins, scores, list, today) {
        if (ins == null) emptyList()
        else ExpMath.offers(ins.helps, ins.week, WorstNight.of(ins.year, scores, today, zone, DayTags.now.keys), ExpMath.answered(list, today))
    }
}

/** "Test day: no coffee after 2 pm" / "Normal day: your usual day". */
private fun armWords(e: Experiment, d: LocalDate): String =
    if (e.armOf(d) == Arm.TEST) "Test day: ${e.habit.title.replaceFirstChar { it.lowercase() }}" else "Normal day: your usual day"

private fun countWords(v: ExpView?): String {
    v ?: return ""
    val counted = v.days.count { it.state == DayState.COUNTED }
    val left = v.days.count { it.state == DayState.NOT_KEPT || it.state == DayState.NOT_KNOWN || it.state == DayState.NO_READING || it.state == DayState.TAGGED }
    return "$counted counted" + if (left > 0) " · $left left out" else ""
}

private fun verdictTone(v: ExpVerdict): Tone = when (v) {
    ExpVerdict.HELPS -> Tone.GOOD
    ExpVerdict.AGAINST -> Tone.WATCH
    else -> Tone.NEUTRAL
}

// ---------------------------------------------------------------- Today and Trends

/** Today: the running experiment (N1, N2 today's test or normal day), or on Sundays the three offers (N4). */
@Composable
fun ExperimentTodayCard(s: UiState) {
    val u = s.out.exp
    if (!u.ready) return
    val nav = LocalNav.current
    val a = LocalActs.current
    val today = today()
    val e = u.running
    if (e != null) {
        val v = u.views[e.id]
        val no = e.dayNo(today)
        if (no > e.total) {
            SummaryCard(
                Icons.Rounded.Science, "Experiment", "Day ${e.total}", "of ${e.total}", status = Tone.NEUTRAL to "All days done",
                line = "${e.habit.title} · the result comes once the last night syncs · ${countWords(v)}",
            ) { nav.open(rOne(e.id)) }
            return
        }
        val test = e.armOf(today) == Arm.TEST
        val tapped = e.ticks[today]
        val ask = test && e.habit.kind == HabitKind.OWN && tapped == null
        SummaryCard(
            Icons.Rounded.Science, "Experiment", "Day $no", "of ${e.total}",
            status = Tone.NEUTRAL to if (test) "Test day" else "Normal day",
            line = armWords(e, today) + " · ${countWords(v)}" +
                (tapped?.takeIf { test && it.src.startsWith("your tap") }?.let { if (it.kept == Kept.KEPT) " · kept today" else " · not kept today" } ?: ""),
            action = if (ask) CardAction("Kept it today") { a.out(OutCmd.Exp(ExpCmd.Tap(e.id, today, true))) } else null,
        ) { nav.open(rOne(e.id)) }
        return
    }
    if (today.dayOfWeek != DayOfWeek.SUNDAY) return
    val offers = offersOf(s)
    if (offers.isEmpty()) return
    SummaryCard(
        Icons.Rounded.Science, "Experiment", "${offers.size}", if (offers.size == 1) "offer this week" else "offers this week",
        line = "From your own data: " + offers.joinToString(", ") { it.habit.title.replaceFirstChar { c -> c.lowercase() } },
    ) { nav.open(R_EXP) }
}

/** Trends: Experiments (N1-N5). */
@Composable
fun ExperimentsTrendsCard(s: UiState) {
    val nav = LocalNav.current
    val u = s.out.exp
    if (!u.ready) return
    val today = today()
    val e = u.running
    val done = u.list.filter { !it.running }
    when {
        e != null -> {
            val v = u.views[e.id]
            SummaryCard(
                Icons.Rounded.Science, "Experiments", "Day ${e.dayNo(today).coerceAtMost(e.total)}", "of ${e.total}",
                line = e.habit.title + (v?.let { " · " + ExpMath.line(e, it.result) } ?: ""),
            ) { nav.open(R_EXP) }
        }
        done.isNotEmpty() -> {
            val last = done.last()
            SummaryCard(
                Icons.Rounded.Science, "Experiments", "${done.size}", "finished",
                line = last.habit.title + ": " + ExpMath.line(last, last.result!!),
            ) { nav.open(R_EXP) }
        }
        else -> SummaryCard(Icons.Rounded.Science, "Experiments", null, line = "Test one habit against your own normal days: a few weeks, one plain answer.") { nav.open(R_EXP) }
    }
}

// ---------------------------------------------------------------- P8 on Sleep rhythm

private val WORST_INFO = InfoText(
    what = "Your sleep by the night of the week: how long you sleep, your sleep score and when you go to bed, over the last 8 weeks.",
    how = "Each night belongs to the evening it starts (a night that starts after midnight belongs to the evening before). For each " +
        "weekday: the average minutes asleep, the average sleep score where Air Live has kept it, and the middle bedtime. A weekday " +
        "counts from ${WorstNight.MIN} nights. The worst night is the weekday with the least sleep, against the average of every other " +
        "night; it is named when it is ${WorstNight.STANDS_OUT.roundToInt()} minutes short or more. Days you tagged are left out.",
    from = "Your band's nights, kept on this phone. Worked out by Air Live.",
    good = "The fix is usually the evening before: what that evening holds is the first thing to look at.",
)

/** Sleep > Sleep rhythm: P8 worst night of the week. */
@Composable
fun WorstNightSection(s: UiState) {
    val ins = s.insight ?: return
    val today = today()
    val zone = zone()
    val scores = s.out.exp.scores
    val w = remember(ins, scores, today) { WorstNight.of(ins.year, scores, today, zone, DayTags.now.keys) }
    Section("Worst night of the week", WORST_INFO) {
        if (w.worst == null) {
            EmptyBlock("Needs ${WorstNight.MIN} nights on two weekdays or more in the last ${WorstNight.WEEKS} weeks · ${w.nights} night${if (w.nights == 1) "" else "s"} so far.")
            return@Section
        }
        T(if (w.standsOut) w.line()!! else "No night stands out: every weekday is within ${WorstNight.STANDS_OUT.roundToInt()} minutes of your other nights.", AirType.bodyStrong)
        Spacer(Modifier.height(8.dp))
        RowGroup {
            w.rows.forEachIndexed { i, r ->
                if (i > 0) Divider()
                val worst = w.standsOut && r.dow == w.worst.dow
                val ok = r.n >= WorstNight.MIN && r.sleep != null
                // the least-sleep weekday is named in its line (a pill beside the value squeezed the line to three rows)
                ListRow(
                    "${WorstNight.dayWord(r.dow)} nights",
                    if (!ok) "${r.n} night${if (r.n == 1) "" else "s"}, needs ${WorstNight.MIN}"
                    else listOfNotNull(
                        if (worst) "Least sleep" else null,
                        "${r.n} nights",
                        r.bed?.let { "bed ${clockOfNoon(it)}" },
                        r.score?.let { "score ${it.roundToInt()}" + if (r.scoreN < r.n) " (${r.scoreN} kept)" else "" },
                    ).joinToString(" · "),
                    value = if (ok) Fmt.dur(r.sleep!!.roundToInt()) else "–",
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Note(
            "${w.nights} nights over ${w.weeks} week${if (w.weeks == 1) "" else "s"}; each night under the evening it starts." +
                (if (w.rows.none { it.scoreN > 0 }) " Sleep scores are not kept for these nights yet." else "") + " Worked out on this phone.",
        )
    }
}

// ---------------------------------------------------------------- the screens

/** "x47:exp..." screens. */
@Composable
fun ExpScreen(id: String, s: UiState) {
    when {
        id == "exp-new" -> BuilderScreen(s)
        id.startsWith("exp/") -> OneScreen(id.removePrefix("exp/").toLongOrNull(), s)
        else -> ListScreen(s)
    }
}

private val LIST_INFO = InfoText(
    what = "Test one habit at a time against your own normal days, and get one plain answer: helps, no clear effect, or needs more days.",
    how = "You pick a habit and one number. Air Live runs normal days and test days (or flips a coin each morning), ticks each day " +
        "by your band, your quick log or the phone, and leaves out days you did not keep. The answer is the average of the kept test " +
        "days minus the kept normal days; ${Fmt.count(ExpMath.SHUFFLES)} shuffles of the day labels show how often chance alone gives a " +
        "gap that big, and a 90 % range shows where the true gap likely lies. Offers come each Sunday from your own data.",
    from = "Your band's days and minutes, your quick log and, for one habit, the phone's screen use. Worked out by Air Live on this phone.",
    good = "One experiment runs at a time, so two habits never mix. An answer is about you over those days: an answer older than 6 months is offered for a re-test.",
)

@Composable
private fun ListScreen(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val u = s.out.exp
    val today = today()
    val e = u.running
    val offers = offersOf(s)
    DetailScreen("Experiments", LIST_INFO) {
        Section("Running now") {
            if (e == null) {
                EmptyBlock("No experiment running.", CardAction("Start an experiment") { nav.open(R_NEW) })
            } else {
                val v = u.views[e.id]
                RowGroup {
                    ListRow(
                        e.habit.title,
                        "Day ${e.dayNo(today).coerceAtMost(e.total)} of ${e.total} · ${e.outcome.title} · " +
                            (if (e.dayNo(today) <= e.total) armWords(e, today) else "all days done") +
                            (v?.let { " · " + ExpMath.line(e, it.result) } ?: ""),
                        chevron = true,
                    ) { nav.open(rOne(e.id)) }
                }
            }
        }
        Section("This week's offers") {
            if (offers.isEmpty()) {
                EmptyBlock("Offers come from your own data: What helps your sleep, Week by hour and your nights by weekday. They need a few weeks of your band.")
                return@Section
            }
            RowGroup {
                offers.forEachIndexed { i, o ->
                    if (i > 0) Divider()
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        T(o.habit.title, AirType.bodyStrong)
                        T("Against ${o.outcome.pairing} · ${o.plan.words}", AirType.secondary, color = air.text2)
                        Spacer(Modifier.height(4.dp))
                        T(o.why, AirType.body)
                        Spacer(Modifier.height(8.dp))
                        if (e == null) TonalButton("Start this test") { a.out(OutCmd.Exp(ExpCmd.Start(o.habit, o.outcome, o.plan))) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note(if (e != null) "One experiment runs at a time; start an offer when the running one ends." else "One tap starts it today with 7 normal days, then 14 test days.")
        }
        Section("Your playbook") {
            val done = u.list.filter { !it.running }.sortedByDescending { it.done }
            if (done.isEmpty()) {
                EmptyBlock("Every finished experiment lands here: works for you, no effect or not finished, with its size and its days.")
                return@Section
            }
            for (shelf in ExpMath.Shelf.entries) {
                val l = done.filter { ExpMath.shelf(it) == shelf }
                if (l.isEmpty()) continue
                // not SectionLabel: its bottom padding (8 dp minus the 12 dp card gap) is negative and throws
                T(shelf.title, AirType.titleS, Modifier.padding(top = 4.dp, bottom = 8.dp).semantics { heading() }, air.text2)
                RowGroup {
                    l.forEachIndexed { i, x ->
                        if (i > 0) Divider()
                        val stale = ExpMath.stale(x, today)
                        ListRow(
                            x.habit.title,
                            ExpMath.line(x, x.result!!) + " · ${x.done?.let { Fmt.date(it, today) } ?: ""}" + if (stale) " · over 6 months ago" else "",
                            chevron = true,
                        ) { nav.open(rOne(x.id)) }
                        if (stale && e == null) Box(Modifier.padding(start = 16.dp, bottom = 8.dp)) {
                            TextButton("Test again") { a.out(OutCmd.Exp(ExpCmd.Start(x.habit, x.outcome, x.plan))) }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (e == null && offers.isNotEmpty()) FilledButton("Build your own test") { nav.open(R_NEW) }
    }
}

private val NEW_INFO = InfoText(
    what = "Build a test of one habit: what you change, which number you watch and how the days are split.",
    how = "7 normal days then 7 to 14 test days is the simplest. Normal week, test week, normal week, test week spreads both over " +
        "every weekday. Coin-flip days decide each morning, so weekday habits cancel out and two weeks give a cleaner answer than " +
        "this week against last. Each day is read against the night after it (deep sleep, sleep, HRV and resting heart rate the next " +
        "morning); stressed minutes against the day itself.",
    from = "Your choices; the checks read your band, your quick log or the phone.",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuilderScreen(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val today = today()
    val running = s.out.exp.running
    var hi by remember { mutableIntStateOf(0) }
    var own by remember { mutableStateOf("") }
    var oi by remember { mutableIntStateOf(0) }
    var pi by remember { mutableIntStateOf(0) }
    var blockN by remember { mutableIntStateOf(14) }
    var coinN by remember { mutableIntStateOf(14) }
    val habits = ExpHabit.PRESETS + ExpHabit(HabitKind.OWN, own = "Your own habit")
    val outcomes = ExpOutcome.entries
    val plans = listOf(ExpPlan(PlanKind.BLOCK, blockN), ExpPlan(PlanKind.ABAB), ExpPlan(PlanKind.COIN, coinN))
    val ownName = ExpHabit.ownName(own)
    val habit = habits[hi].let { if (it.kind == HabitKind.OWN) it.copy(own = ownName ?: "") else it }
    val plan = plans[pi]
    DetailScreen("New experiment", NEW_INFO) {
        Section("One habit") {
            RowGroup {
                habits.forEachIndexed { i, h ->
                    if (i > 0) Divider()
                    ListRow(
                        h.title, if (i == hi) h.how else null,
                        trailing = { Icon(if (i == hi) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null, Modifier.size(24.dp), tint = if (i == hi) air.accent else air.text2) },
                    ) { hi = i }
                }
            }
            if (habit.kind == HabitKind.OWN) {
                Spacer(Modifier.height(8.dp))
                BasicTextField(
                    own, { if (it.length <= 40) own = it.replace('\n', ' ') },
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).border(1.dp, air.outline, Radius.md)
                        .padding(horizontal = 12.dp, vertical = 16.dp).semantics { contentDescription = "Your habit's name" },
                    textStyle = AirType.body.copy(color = air.text), cursorBrush = SolidColor(air.accent), singleLine = true,
                    decorationBox = { inner -> Box { if (own.isEmpty()) T("Name it, for example No screens after 22:00", AirType.body, color = air.text2); inner() } },
                )
            }
            if (habit.kind == HabitKind.PHONE && !s.phone.usage) {
                Spacer(Modifier.height(8.dp))
                Panel {
                    T("This one is checked by the phone's screen use, which needs Usage access.", AirType.body)
                    Spacer(Modifier.height(8.dp))
                    TonalButton("Turn on Usage access") { a.phone(PhoneCmd.AskUsage) }
                }
            }
        }
        Section("One number") {
            ChoiceChips(outcomes.map { it.title }, oi) { oi = it }
            Spacer(Modifier.height(8.dp))
            Note("Read on the ${outcomes[oi].pairing}.")
        }
        Section("The plan") {
            RowGroup {
                plans.forEachIndexed { i, p ->
                    if (i > 0) Divider()
                    ListRow(
                        when (p.kind) { PlanKind.BLOCK -> "Normal days, then test days"; PlanKind.ABAB -> "Week on, week off"; PlanKind.COIN -> "Coin-flip days" },
                        p.words + if (p.kind == PlanKind.COIN) "" else " · ${p.total} days",
                        trailing = { Icon(if (i == pi) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null, Modifier.size(24.dp), tint = if (i == pi) air.accent else air.text2) },
                    ) { pi = i }
                }
            }
            Spacer(Modifier.height(8.dp))
            when (plan.kind) {
                PlanKind.BLOCK -> { T("Test days", AirType.label, color = air.text2); ChoiceChips(listOf("7", "10", "14"), listOf(7, 10, 14).indexOf(blockN)) { blockN = listOf(7, 10, 14)[it] } }
                PlanKind.COIN -> { T("Days", AirType.label, color = air.text2); ChoiceChips(listOf("14", "21", "28"), listOf(14, 21, 28).indexOf(coinN)) { coinN = listOf(14, 21, 28)[it] } }
                PlanKind.ABAB -> Note("Four 7-day blocks: each holds every weekday once, so a weekday habit cannot tip the answer.")
            }
            Spacer(Modifier.height(8.dp))
            Note("Starts today, ${Fmt.date(today, today)}; last day ${Fmt.date(today.plusDays(plan.total - 1L), today)}. The answer comes once the last night syncs.")
        }
        val ok = running == null && (habit.kind != HabitKind.OWN || ownName != null)
        if (running != null) Note("${running.habit.title} is running. One experiment runs at a time, so two habits never mix.")
        else if (!ok) Note("Name your habit to start.")
        if (ok) FilledButton("Start the experiment") {
            a.out(OutCmd.Exp(ExpCmd.Start(habit, outcomes[oi], plan)))
            nav.back()
        }
    }
}

/** One cell of the day strip: day number, T or N, and the state as a mark and a word for TalkBack (never colour alone). */
@Composable
private fun DayCell(no: Int, d: ExpDay) {
    val test = d.arm == Arm.TEST
    val mark = when (d.state) {
        DayState.COUNTED -> "✓"
        DayState.NOT_KEPT -> "✗"
        DayState.NOT_KNOWN, DayState.NO_READING -> "?"
        DayState.TAGGED -> "–"
        DayState.WAITING -> "…"
        DayState.FUTURE -> ""
    }
    val talk = "Day $no, ${if (test) "test" else "normal"} day, ${d.state.word}"
    Column(
        Modifier.widthIn(min = 44.dp).clip(Radius.sm).background(if (test) air.accentC else air.surface2)
            .then(if (d.state == DayState.FUTURE) Modifier.border(1.dp, air.outline, Radius.sm) else Modifier)
            .padding(horizontal = 6.dp, vertical = 6.dp).clearAndSetSemantics { contentDescription = talk },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val fg = if (test) air.onAccentC else air.text
        T("$no", AirType.label, color = fg)
        T(if (test) "T" else "N", AirType.secondary.copy(fontWeight = FontWeight.SemiBold), color = fg)
        T(mark.ifEmpty { " " }, AirType.label, color = fg)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OneScreen(id: Long?, s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val u = s.out.exp
    val e = u.list.firstOrNull { it.id == id }
    val v = e?.let { u.views[it.id] }
    if (e == null || v == null) { DetailScreen("Experiment", null) { EmptyBlock("This experiment is not on this phone any more.") }; return }
    val today = today()
    val r = v.result
    val o = e.outcome
    val info = InfoText(
        what = "The result of one experiment: ${e.habit.title.replaceFirstChar { it.lowercase() }} against ${o.pairing}.",
        how = "The average of the counted test days minus the counted normal days. To see how often chance alone gives a gap that big, " +
            "the test and normal labels are shuffled ${Fmt.count(ExpMath.SHUFFLES)} times over the same days (p = the share of shuffles " +
            "with a gap as big or bigger, either way). The likely range: each side resampled ${Fmt.count(ExpMath.SHUFFLES)} times, the " +
            "middle 90 % of the gaps. Helps or Works against it: p under ${ExpMath.P_CUT} with ${ExpMath.MIN_DAYS} counted days or more on " +
            "each side. No clear effect: the likely range stays within half your usual spread both ways. Else: needs more days.",
        from = "${e.habit.how} Values: your band's days, kept on this phone. Worked out by Air Live.",
        good = "Days not kept, not known, with no reading, or tagged are left out and counted. A result is about you over these days, not a rule for everyone.",
    )
    DetailScreen(e.habit.title, info) {
        Column(Modifier.fillMaxWidth()) {
            // a flow row: at large text the verdict goes under the number instead of breaking "+10 min" in two
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // no gap yet (under 2 counted days a side): the verdict alone, no lone dash
                r.diff?.let { ValueUnit(o.change(it), "", AirType.numL, Modifier.align(Alignment.CenterVertically)) }
                Box(Modifier.align(Alignment.CenterVertically)) { StatusPill(verdictTone(r.verdict), r.verdict.word) }
            }
            Spacer(Modifier.height(4.dp))
            T(ExpMath.line(e, r), AirType.body)
            ExpMath.chanceWords(r)?.let { Spacer(Modifier.height(4.dp)); Note("$it.") }
            ExpMath.leftOut(r)?.let { Spacer(Modifier.height(4.dp)); Note(it.replaceFirstChar { c -> c.uppercase() } + ".") }
            Spacer(Modifier.height(4.dp))
            Note(
                when {
                    !e.running -> if (e.stopped != null) "Stopped on day ${e.dayNo(e.stopped)} of ${e.total}; kept as not finished." else "Finished ${Fmt.date(e.done ?: today, today)}."
                    e.dayNo(today) > e.total -> "All ${e.total} days done; the answer is kept once the last night syncs."
                    else -> "Day ${e.dayNo(today)} of ${e.total}, worked out as each day lands."
                },
            )
            WorkedOut(info)
        }
        Section("The days") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                v.days.forEachIndexed { i, d -> DayCell(i + 1, d) }
            }
            Spacer(Modifier.height(8.dp))
            Note("T test day, N normal day · ✓ counted, ✗ not kept, ? not known or no reading, – tagged, … waiting for data.")
            Spacer(Modifier.height(8.dp))
            // the newest week first; the strip above shows the whole plan at a glance
            var all by remember(e.id) { mutableStateOf(false) }
            val past = v.days.filter { it.state != DayState.FUTURE }.asReversed()
            RowGroup {
                (if (all) past else past.take(7)).forEachIndexed { i, d ->
                    if (i > 0) Divider()
                    ListRow(
                        "Day ${e.dayNo(d.date)} · ${Fmt.weekday(d.date)} ${Fmt.dayMonth(d.date)} · ${if (d.arm == Arm.TEST) "test" else "normal"}",
                        d.tick?.src ?: "waiting for data",
                        value = if (d.state == DayState.COUNTED && d.value != null) o.value(d.value) else d.state.word,
                    )
                }
            }
            if (past.size > 7) {
                Spacer(Modifier.height(4.dp))
                TextButton(if (all) "Show the last 7 days" else "Show all ${past.size} days") { all = !all }
            }
        }
        if (e.running && e.habit.kind == HabitKind.OWN) Section("Your tap") {
            val d = if (e.armOf(today) == Arm.TEST && e.inPlan(today)) today else v.days.lastOrNull { it.arm == Arm.TEST && it.date.isBefore(today) }?.date
            if (d == null) Note("No test day yet.")
            else {
                val t = e.ticks[d]
                T("${if (d == today) "Today" else Fmt.date(d, today)}: ${habitWord(e)}", AirType.bodyStrong)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Kept it", t?.kept == Kept.KEPT) { a.out(OutCmd.Exp(ExpCmd.Tap(e.id, d, if (t?.kept == Kept.KEPT) null else true))) }
                    Chip("Not kept", t?.kept == Kept.NOT) { a.out(OutCmd.Exp(ExpCmd.Tap(e.id, d, if (t?.kept == Kept.NOT) null else false))) }
                }
                Spacer(Modifier.height(8.dp))
                Note("Checked by your tap, not the sensors. A test day with no tap after 2 days is left out as not known.")
            }
        }
        Section("The sum") {
            Panel {
                ExpMath.sum(e, r).forEachIndexed { i, l ->
                    if (i > 0) Spacer(Modifier.height(6.dp))
                    T(l, AirType.body)
                }
            }
        }
        Section("The plan") {
            ValueRows(listOf(
                Triple("Habit", e.habit.how, e.habit.title),
                Triple("Number", "Read on the ${o.pairing}", o.title),
                Triple("Plan", e.plan.words, "${e.total} days"),
                Triple("Started", null, Fmt.date(e.start, today)),
                Triple(if (e.stopped != null) "Stopped" else "Last day", null, Fmt.date(e.stopped ?: e.end, today)),
            ))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (e.running) OutlinedButton("Stop") { a.out(OutCmd.Exp(ExpCmd.Stop(e.id))) }
            Spacer(Modifier.weight(1f))
            TextButton("Delete") { a.out(OutCmd.Exp(ExpCmd.Delete(e.id))); nav.back() }
        }
    }
}

private fun habitWord(e: Experiment): String = e.habit.title.replaceFirstChar { it.lowercase() }
