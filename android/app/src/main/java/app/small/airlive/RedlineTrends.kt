package app.small.airlive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.ScatterPlot
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * 5.0 REDLINE TRENDS: the key day numbers as 30-day lines, each with its last 7 days against the 7 before (arrow, change,
 * tone: YELLOW better, RED worse, BONE where neither way is better) and its best day of the 30. Only the band's day
 * values the app keeps (the same day lines as Your numbers); a number with no value in the last 7 days folds into one
 * "not measured yet" row. Every block opens the number's history; every Trends card is one row away.
 */

/** Week against week for one day number (pure; RedlineTrendTest). */
internal object RlTrend {
    /** The key numbers in board order. */
    val KEYS = listOf("steps", "sleep", "rest", "hrv", "distance", "kcal", "deep", "vo2", "spo2", "weight")

    /**
     * [line] = 30 days ending on [end] (today, or yesterday for numbers that add up through the day, whose today is not
     * over); [week] = the mean of its last 7 ([weekN] values), [prev] = the mean of the 7 before (both need 2 values),
     * [best] = the index of the best day by [SeriesDef.up] (null when neither way is better).
     */
    class Row(val def: SeriesDef, val end: LocalDate, val line: List<Double?>, val week: Double?, val weekN: Int, val prev: Double?, val best: Int?) {
        /** Round 5 C-109 / P-76: the change between the two values AS SHOWN (RlWeekVs.shown), as WEEK's tab signs it. */
        val delta: Double? get() = if (week != null && prev != null) RlWeekVs.shown(def, week) - RlWeekVs.shown(def, prev) else null
        /** True = better than last week, false = worse, null = neither way is better, level, or no last week. */
        /** Within 1 % of last week (or zero in the number's own format): level. */
        val level: Boolean get() = delta?.let { level(def, it, prev) } ?: false
        fun better(): Boolean? { val d = delta ?: return null; if (level) return null; return def.up?.let { (d > 0) == it } }
    }

    /**
     * 6.0 C-75: [open] = [today] is still being lived; a past day is whole, so its steps, distance and kcal count
     * that day too. A day in [skip] (tagged sick, travel, band off ...) never wins the 30-day best.
     */
    fun of(def: SeriesDef, by: Map<LocalDate, DayRec>, today: LocalDate, open: Boolean = true, skip: Set<LocalDate> = emptySet()): Row {
        val f = def.ofDay ?: return Row(def, today, emptyList(), null, 0, null, null)
        // round 5 C-107: a night's number ends on the newest night kept (before last night syncs: the night before), as SLEEP
        val end = if (def.key in Metrics.GROWS && open) today.minusDays(1) else if (def.key in RlWeekVs.NIGHTS) RlWeekVs.nightRef(by, today) else today
        val line = (29 downTo 0).map { k -> by[end.minusDays(k.toLong())]?.let(f) }
        val a = line.subList(23, 30).filterNotNull()
        val b = line.subList(16, 23).filterNotNull()
        val week = a.takeIf { it.isNotEmpty() }?.average()
        val prev = if (a.size >= 2 && b.size >= 2) b.average() else null
        val idx = line.indices.filter { line[it] != null && end.minusDays((29 - it).toLong()) !in skip }
        val best = def.up?.let { up -> if (up) idx.maxByOrNull { line[it]!! } else idx.minByOrNull { line[it]!! } }
        return Row(def, end, line, week, a.size, prev, best)
    }

    /** A change within 1 % of last week's [base], or one that shows as zero in the number's own format, counts as level. */
    fun level(def: SeriesDef, d: Double, base: Double? = null): Boolean {
        val a = abs(d)
        if (base != null && base != 0.0 && a < abs(base) * 0.01) return true
        return when (def.key) {
            "sleep", "wear" -> (a * 60).roundToInt() == 0
            "deep", "rem" -> a.roundToInt() == 0
            else -> (a * 10.0.pow(def.dec)).roundToInt() == 0
        }
    }

    /** The change in the number's own unit, without its sign: "1,204 steps", "44 min", "2 bpm". */
    fun change(def: SeriesDef, a: Double): String = when (def.key) {
        "sleep", "wear" -> rlDur((a * 60).roundToInt())
        "deep", "rem" -> rlDur(a.roundToInt())
        else -> numLine(def, a)
    }

    /** "+1,204 steps" / "−2 bpm" / "level". */
    fun signed(def: SeriesDef, d: Double, base: Double? = null): String = if (level(def, d, base)) "Level" else (if (d > 0) "+" else "−") + change(def, abs(d))

    /** The value as the board writes it: "12,410" + "steps", "7h 16m" + "", "58" + "bpm". */
    fun value(def: SeriesDef, v: Double): Pair<String, String> = when (def.key) {
        "sleep", "wear" -> rlDur((v * 60).roundToInt()) to ""
        "deep", "rem" -> rlDur(v.roundToInt()) to ""
        else -> numText(def, v)
    }
}

/**
 * 6.0 row 4 (WEEK): the one meaning of a week (Week7): the last 7 finished days against the 7 before. [of] = the mean of
 * the days with a value (each side needs 2), so a missing day never counts as zero (pure; R60_4Test).
 */
internal object RlWeekVs {
    class Pair2(val week: Double, val prev: Double?, val n: Int) {
        val delta: Double? get() = prev?.let { week - it }
    }

    /**
     * 6.0 C-84 / P-56: whether [key]'s 7 days stand apart from the open day: only a number that grows through the day
     * (steps, distance, kcal: Metrics.GROWS). A night or a morning counts once it has ended, so sleep, resting, HRV and
     * the rest count through the day on view: SLEEP's 7 nights and HEART's 7 mornings, and the Every number page's rule
     * ([RlTrend.of]). One rule for every key on both WEEK pages.
     */
    fun opens(key: String, open: Boolean): Boolean = open && key in Metrics.GROWS

    /** Round 5 C-107: the numbers of a night (sleep, deep, REM): their 7 end on the newest night kept, as SLEEP's 7 nights. */
    val NIGHTS: Set<String> = setOf("sleep", "deep", "rem")

    /**
     * Round 5 C-107: the newest day up to [ref] whose night is kept (within the last 7 days), else [ref]. Before last night
     * syncs SLEEP's 7 nights end on the night before; WEEK's ended on today and averaged 6 nights (6h 43m against 7h 00m).
     */
    fun nightRef(by: Map<LocalDate, DayRec>, ref: LocalDate): LocalDate =
        (0L..6L).map { ref.minusDays(it) }.firstOrNull { by[it]?.night != null } ?: ref

    /** [key]'s week against the one before, in the window [opens] gives it (a night's: ending on [nightRef]). */
    fun ofKey(key: String, ref: LocalDate, open: Boolean, by: Map<LocalDate, DayRec>? = null, f: (LocalDate) -> Double?): Pair2? =
        if (key in NIGHTS && by != null) of(nightRef(by, ref), false, f) else of(ref, opens(key, open), f)

    /** 6.0 C-56: the days with the phone's steps merged in (a day on phone steps alone counts, as MOVE's chart counts it). */
    fun merged(year: List<DayRec>, phone: Map<LocalDate, DaySteps>): List<DayRec> {
        // round 6 C-126: a day's kept band + phone total first (it outlives the 14-day merge), then the merge's newer one
        val kept = year.map { r -> r.stepsAll?.takeIf { it != r.steps }?.let { r.copy(steps = it) } ?: r }
        if (phone.isEmpty()) return kept
        val have = kept.map { it.date }.toSet()
        return kept.map { r -> phone[r.date]?.total?.takeIf { it > (r.steps ?: 0) }?.let { r.copy(steps = it) } ?: r } +
            phone.values.filter { it.date !in have && (it.total ?: 0) > 0 }.map { DayRec(it.date, steps = it.total) }
    }

    /** "22–28 Nov" / "29 Nov–5 Dec". */
    fun span(a: LocalDate, b: LocalDate): String =
        if (a.month == b.month) "${a.dayOfMonth}–${Fmt.dayMonth(b)}" else "${Fmt.dayMonth(a)}–${Fmt.dayMonth(b)}"

    fun of(ref: LocalDate, open: Boolean, f: (LocalDate) -> Double?): Pair2? {
        val a = Week7.days(ref, open).mapNotNull(f)
        if (a.size < 2) return null
        val b = Week7.before(ref, open).mapNotNull(f)
        return Pair2(a.average(), if (b.size >= 2) b.average() else null, a.size)
    }

    /** One number's move, this week against the 7 days before; [rel] = its size against the week before. */
    class Move(val def: SeriesDef, val week: Double, val prev: Double, val better: Boolean) {
        val rel: Double get() = abs(week - prev) / (abs(prev).takeIf { it > 0 } ?: 1.0)
    }

    /** WEEK's numbers (RlTrend.KEYS) that moved, better or worse (level ones and those with no better way left out). */
    fun moves(year: List<DayRec>, ref: LocalDate, open: Boolean): List<Move> {
        val by = year.associateBy { it.date }
        // round 5 P-91: distance is steps times the stride, so with steps on the tab it is never picked as its own move
        val stepsOn = Metrics.byKey["steps"]?.ofDay?.let { f -> ofKey("steps", ref, open, by) { d -> by[d]?.let(f) } } != null
        return RlTrend.KEYS.filter { !(stepsOn && it == "distance") }.mapNotNull { Metrics.byKey[it] }.mapNotNull { def ->
            val f = def.ofDay ?: return@mapNotNull null
            val up = def.up ?: return@mapNotNull null
            val v = ofKey(def.key, ref, open, by) { d -> by[d]?.let(f) } ?: return@mapNotNull null
            // both sides as the card shows them, so "+1 ms" never stands beside "39 ms, was 39 ms"
            val w = shown(def, v.week)
            val p = shown(def, v.prev ?: return@mapNotNull null)
            if (w == p || RlTrend.level(def, w - p, p)) null else Move(def, w, p, (w > p) == up)
        }
    }

    /** Round 5 P-86: how many numbers have both these 7 days and the 7 before (0 = a first week: nothing to compare yet). */
    fun compared(year: List<DayRec>, ref: LocalDate, open: Boolean): Int {
        val by = year.associateBy { it.date }
        return RlTrend.KEYS.mapNotNull { Metrics.byKey[it] }.count { def ->
            val f = def.ofDay ?: return@count false
            ofKey(def.key, ref, open, by) { d -> by[d]?.let(f) }?.prev != null
        }
    }

    /** [v] rounded as the board writes it (RlTrend.value): sleep to the minute, deep and REM minutes, else the def's decimals. */
    fun shown(def: SeriesDef, v: Double): Double = when (def.key) {
        "sleep", "wear" -> Math.round(v * 60) / 60.0
        "deep", "rem" -> Math.round(v).toDouble()
        else -> 10.0.pow(def.dec).let { Math.round(v * it) / it }
    }

    /**
     * The header window, short (C-87): "29 Nov–5 Dec vs 22–28 Nov · nights to 6 Dec". 6.0 C-84: the nights and mornings
     * count through the day on view ([opens]), so that end is named when it differs from the days'.
     */
    fun window(ref: LocalDate, open: Boolean, by: Map<LocalDate, DayRec>? = null): String {
        val a = Week7.days(ref, open)
        val b = Week7.before(ref, open)
        val nights = by?.let { nightRef(it, ref) } ?: Week7.days(ref, false).last()
        return "${span(a.first(), a.last())} vs ${span(b.first(), b.last())}" + if (nights != a.last()) " · nights to ${Fmt.dayMonth(nights)}" else ""
    }
}

@Composable
internal fun RlTrendsTab(s: UiState) {
    // 6.0 row 4 (rule 2): WEEK names its 7 days and the 7 they are set against (Week7, the app's one week)
    TabScreen(4, s, "", null, bar = rlWeekBar(s, heartToday(s))) { RlTrends(s) }
}

/** WEEK's deeper page (6.0 row 4): every number, this week against last (the board that used to fill the tab). */
@Composable
internal fun RlWeekNumbersScreen(s: UiState) = DetailScreen("Week against week", null) {
    val ins = s.insight
    val a = LocalActs.current
    when {
        ins != null -> RlTrendBoard(s, ins)
        s.insErr != null -> PitNotice("Couldn't work it out", RlErr.INSIGHTS, CardAction("Try again") { a.refreshHistory() }) // 6.0 C-69
        else -> PitNotice("Reading", "Reading your band's days.", null)
    }
}

private val trBig: Boolean @Composable get() = LocalDensity.current.fontScale > 1.3f

/** Round 6 P-106 (6) / C-150: a finished read with no day kept yet (a new band): WEEK says so, with no week window. */
internal fun rlWeekEmpty(s: UiState): Boolean =
    s.insight?.year?.none { it.steps != null || it.night != null || it.rest != null } == true && s.phoneDays.isEmpty()

/** WEEK's bar: the two weeks' window, never over an empty or switched-off week (round 6 P-106 (6), C-150). */
internal fun rlWeekBar(s: UiState, today: java.time.LocalDate): String = when {
    needs("numbers", s) != null -> "Your days come through Health Connect"
    rlWeekEmpty(s) -> Fmt.date(today, today) + " · no week yet"
    else -> RlWeekVs.window(today, !s.past, s.insight?.year?.associateBy { it.date })
}

@Composable
private fun ColumnScope.RlTrends(s: UiState) {
    val a = LocalActs.current
    val ins = s.insight
    val need = needs("numbers", s)
    when {
        need != null -> PitNotice("Off", PermNeeds.line(need) + " to see your trends.", CardAction("Turn on") { a.setup(SetupCmd.TurnOn(need)) })
        // 6.0 C-69: no dead ends: Try again on a failed read, and a failed work-out says so (never "Reading" for ever)
        ins == null && s.hcError != null -> PitNotice("No data", "Couldn't read Health Connect. Your trends show here once it reads again.", CardAction("Try again") { a.refreshHistory() })
        ins == null && s.insErr != null -> PitNotice("Couldn't work it out", RlErr.INSIGHTS, CardAction("Try again") { a.refreshHistory() })
        ins == null -> PitNotice("Reading", "Reading your band's days.", null)
        // round 5 P-79: a finished read with no day kept yet (a new band) says what comes, in MOVE's form
        rlWeekEmpty(s) ->
            PitNotice("No week yet", "Wear your band for a few days: this week and the one before show here once it syncs.", null)
        else -> {
            // 6.0 row 4: WEEK, one subject (this week against last), built like the Sleep page
            RlWeekHeads(s, ins)
            RlGuideWeeks(s)
            RlWeekAsks(s, ins)
        }
    }
    RlDeeper(
        listOf(
            RlDeep("Every number, week against week", "These 7 days against the 7 before, number by number", Icons.AutoMirrored.Rounded.FormatListBulleted, RL_WEEK_NUMBERS_ROUTE),
            // round 6 P-98: X15 week catch-up (with X16 on-par streaks) and F35 On this day have their REDLINE place here
            RlDeep(RlCatch.WEEK_TITLE, RlCatch.WEEK_SUB, Icons.Rounded.Speed, X414b.ROUTE + "catch/week"),
            RlDeep(RlCatch.DAY_TITLE, RlCatch.DAY_SUB, Icons.Rounded.History, RL_MORE_ROUTE + "onthisday"),
            RlDeep("Your week story", "The weekly story and the fat-loss week", Icons.Rounded.DateRange, "week"),
            RlDeep("Records and streaks", "Your bests and runs", Icons.Rounded.Timeline, "records"),
            RlDeep("Every day of the year", "One square a day for any number", Icons.Rounded.GridOn, "year"),
            // round 4 P-59: two pages that lost their only link
            RlDeep("Week by hour", "Your busiest hours of the week", Icons.Rounded.CalendarViewWeek, "weekgrid"),
            RlDeep("Big numbers", "Your year on foot", Icons.Rounded.Landscape, "big"),
            RlDeep("Compare two days", "Any two days or weeks, hour by hour", Icons.AutoMirrored.Rounded.CompareArrows, "compare"),
            RlDeep("Go to a day", "Any day as it stood that evening", Icons.Rounded.Event, "day"),
            // 6.0 row 4 (the page map): experiments and patterns
            RlDeep("Patterns", "Sweet spots, any two numbers, seasons", Icons.Rounded.ScatterPlot, X414b.ROUTE + "pattern"),
            RlDeep("Experiments", "Try a change and see what it did", Icons.Rounded.Science, X47.ROUTE + "exp"),
            RlDeep("All ${Metrics.all.size} numbers", "Each newest value against your usual of 30 days", Icons.AutoMirrored.Rounded.ViewList, "numbers"),
        ),
    )
}

/** WEEK's three headline numbers (rule 3): steps a day, sleep a night, resting heart, each against the 7 days before. */
@Composable
private fun RlWeekHeads(s: UiState, ins: Ins) {
    val day = heartToday(s)
    val open = !s.past
    // 6.0 C-84 / P-56: each key in its own window (RlWeekVs.opens): steps over the finished days, with the phone's (C-56);
    // sleep and resting through this morning, as SLEEP and HEART count them
    val by = RlWeekVs.merged(ins.year, s.phoneDays).associateBy { it.date }
    val steps = RlWeekVs.ofKey("steps", day, open) { by[it]?.steps?.toDouble() }
    val sleep = RlWeekVs.ofKey("sleep", day, open, by) { by[it]?.night?.asleep?.toDouble() }
    val rest = RlWeekVs.ofKey("rest", day, open) { by[it]?.rest }
    val band = ins.bands[Kind.RESTING_HR]
    val items = listOfNotNull<@Composable (Modifier) -> Unit>(
        steps?.let { v -> { m -> Readout("Steps a day", Fmt.count(Math.round(v.week)), m, sub = v.prev?.let { p -> pctWord(Math.round(v.week).toDouble(), Math.round(p).toDouble()) + " against the 7 before" } ?: "no 7 days before to compare") } },
        // each change from the two values as shown (rounded first), so the sum always checks
        sleep?.let { v -> { m -> Readout("Sleep a night", rlDur(v.week.roundToInt()), m, sub = v.prev?.let { p -> minWord(v.week.roundToInt() - p.roundToInt()) + " against the 7 before" } ?: "no 7 nights before to compare") } },
        rest?.let { v ->
            { m ->
                val r = v.week.roundToInt()
                // round 5 C-109: HEART's own rule (YourUsual.side at whole bpm): 55 beside a 56-58 usual is outside, below it
                val inUsual = band?.let { b -> if (YourUsual.side(v.week, b.lo, b.hi, 1.0) == 0) "inside your usual" else "outside your usual" }
                Readout("Resting heart", "$r bpm", m, sub = listOfNotNull(v.prev?.let { p -> bpmWord(r - p.roundToInt()) + " against the 7 before" }, inUsual).joinToString(" · ").ifEmpty { "the last 7 mornings" })
            }
        },
    )
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth().slamIn(0)) {
        RlTitle("Last 7 days", "a day or a night on average") // P-70: "this week" only for Monday to today
        Spacer(Modifier.height(8.dp))
        RlReadouts(items)
    }
}

private fun pctWord(now: Double, before: Double): String {
    if (before <= 0) return "no comparison"
    val p = Math.round((now - before) * 100.0 / before).toInt()
    return if (p == 0) "level" else (if (p > 0) "+" else "−") + "${abs(p)}\u00A0%" // round 5 C-123: the % never sits alone on a line
}
private fun minWord(d: Int): String = if (d == 0) "level" else (if (d > 0) "+" else "−") + rlDur(abs(d))
private fun bpmWord(d: Int): String = if (d == 0) "level" else (if (d > 0) "+" else "−") + "${abs(d)} bpm"

/** WEEK's ONE chart (rule 4): the four weekly guidelines met, the last 8 calendar weeks, against all 4. */
@Composable
private fun RlGuideWeeks(s: UiState) {
    val p = s.out.price
    if (!p.ready) { RlStepWeeks(s); return }
    val nav = LocalNav.current
    val day = heartToday(s)
    // 6.0 P-63: one week on WEEK: each bar is Week7's 7 finished days (the header's, then back 7 days at a time), never a
    // calendar week; each 7 counted whole. Round 5 C-116: the same helper as the page it opens (guideWeek)
    val weeks = (7 downTo 0).map { k -> guideWeek(s, day, k) }
    val now = weeks.last()
    val bestI = weeks.indices.maxByOrNull { weeks[it].met }
    val bestMet = bestI?.let { weeks[it].met } ?: 0
    val head = "last 7 days ${now.met} of 4 · best $bestMet of 4"
    val talk = "Weekly guidelines met, the last ${weeks.size} spans of 7 days: " + weeks.joinToString(", ") { "from ${Fmt.dayMonth(it.monday)} ${it.met} of 4" } + ". Opens Weekly guideline check."
    RlBlock(talk, { nav.open(X48.ROUTE + "price/week") }, Modifier.slamIn(90)) {
        RlTitle("8 weeks", head)
        Spacer(Modifier.height(10.dp))
        LapBoard(
            // 6.0 P-52: short dates ("11/10") so 8 bars' labels fit at 360 dp x 1.3
            weeks.mapIndexed { i, w -> Lap("${w.monday.dayOfMonth}/${w.monday.monthValue}", w.met.toDouble(), "${w.met}", now = i == weeks.lastIndex, best = i == bestI && bestMet > 0) },
            // round 5 P-90: each target names whose it is; the sleep one is the adult guideline, not their need
            4.0, "All 4 (the WHO's and the adult sleep guidelines): 150 active minutes, 2 strength days, 7 h of sleep a night (your own need is ${durHm(s.sleepNeed)}${if (s.sleepNeedSet) "" else ", the default"}), no sitting over 60 min on 5 days",
        )
    }
}

/**
 * WEEK's ONE chart until the guideline weeks are worked out (their minutes are read later): steps a day, the last 8
 * weeks (each the 7 finished days, as Week7), against your goal.
 */
@Composable
private fun RlStepWeeks(s: UiState) {
    val ins = s.insight ?: return
    val nav = LocalNav.current
    val day = heartToday(s)
    val open = !s.past
    val goal = shownStepGoal(s)
    val by = RlWeekVs.merged(ins.year, s.phoneDays).associateBy { it.date } // 6.0 C-56
    val goalOf = stepGoalOf(s)
    // round 5 C-77: each week at its own days' goals (their mean), never today's eased or raised goal
    val weeks = (7 downTo 0).mapNotNull { k ->
        // each week is Week7's window moved back 7 days at a time (the newest is the header's 7 days): none overlap
        val ref = day.minusDays(7L * k)
        RlWeekVs.of(ref, open) { by[it]?.steps?.toDouble() }?.let { Triple(Week7.days(ref, open).first(), it.week, Week7.days(ref, open).map(goalOf).average()) }
    }
    if (weeks.size < 2) return
    val bestI = weeks.indices.maxByOrNull { weeks[it].second }
    val met = weeks.count { it.second >= it.third }
    val head = "steps a day · at your goal $met of ${weeks.size} weeks"
    val talk = "Steps a day, the last ${weeks.size} weeks: " + weeks.joinToString(", ") { "from ${Fmt.dayMonth(it.first)} ${Fmt.count(Math.round(it.second))}" } + ". Opens Steps history."
    RlBlock(talk, { nav.open("number:steps") }, Modifier.slamIn(90)) {
        RlTitle("${weeks.size} weeks", head)
        Spacer(Modifier.height(10.dp))
        LapBoard(
            // 6.0 P-52: short dates ("11/10") so 8 bars' labels fit at 360 dp x 1.3
            // round 6 C-136: each bar lit against its own week's goal (the head's count), as MOVE's board does
            weeks.mapIndexed { i, w -> Lap("${w.first.dayOfMonth}/${w.first.monthValue}", w.second, rlShort(Math.round(w.second).toInt()), now = i == weeks.lastIndex, best = i == bestI, goal = w.third) },
            goal.toDouble(), (if (weeks.all { Math.round(it.third) == goal.toLong() }) "Your goal, ${Fmt.count(goal)} steps a day" else (if (s.past) "That day's goal, " else "Today's goal, ") + "${Fmt.count(goal)} steps a day (each week counts at its own)") + "; each bar is a week's daily average",
        )
    }
}

/** "a night" for sleep numbers, "a day" for the ones that grow over a day, else "average" (round 4 C-98 / P-69: deep sleep is a night's). */
private fun rlPer(def: SeriesDef): String = when {
    def.key in setOf("sleep", "deep", "rem") -> "a night"
    def.key in Metrics.GROWS -> "a day"
    else -> "average"
}

/** WEEK's two questions (rule 5): what got better, what got worse (the biggest move each way), on the same 7 days. */
@Composable
private fun RlWeekAsks(s: UiState, ins: Ins) {
    val day = heartToday(s)
    val open = !s.past
    val moves = remember(ins, day, open, s.phoneDays) { RlWeekVs.moves(RlWeekVs.merged(ins.year, s.phoneDays), day, open) }
    // round 5 P-86: a first week has nothing to compare: it says so, never "nothing moved up"
    val first = remember(ins, day, open, s.phoneDays) { RlWeekVs.compared(RlWeekVs.merged(ins.year, s.phoneDays), day, open) == 0 }
    val up = moves.filter { it.better }.maxByOrNull { it.rel }
    val down = moves.filter { !it.better }.maxByOrNull { it.rel }
    fun ask(q: String, m: RlWeekVs.Move?, none: String): RlAsk {
        if (m == null) return RlAsk(q, if (first) "Not yet" else "None", "–", none, null, "$q $none.")
        val v = RlTrend.value(m.def, m.week)
        val p = RlTrend.value(m.def, m.prev)
        val signed = RlTrend.signed(m.def, m.week - m.prev, m.prev)
        fun u(x: Pair<String, String>) = x.first + if (x.second.isNotEmpty()) " " + x.second else ""
        // round 4 P-70: a night's number is a night's, and why this one: the biggest move for its size
        val line = "${u(v)} ${rlPer(m.def)} · was ${u(p)} the 7 days before · the biggest ${if (m.better) "gain" else "drop"} for its size, ${Math.round(m.rel * 100)}\u00A0%" // round 5 P-82: "8 %" never parts
        return RlAsk(q, m.def.name, signed, line, "number:" + m.def.key, "$q ${m.def.name}, $line. Opens its history.", if (m.better) Rl.YELLOW else Rl.RED_TEXT)
    }
    val wait = "no week before to compare yet"
    RlAsks(listOf(ask("What got better?", up, if (first) wait else "nothing moved up these 7 days"), ask("What got worse?", down, if (first) wait else "nothing slipped these 7 days")))
}

@Composable
private fun ColumnScope.RlTrendBoard(s: UiState, ins: Ins) {
    val day = heartToday(s)
    val rows = remember(ins, day, s.past, s.phoneDays) {
        val by = RlWeekVs.merged(ins.year, s.phoneDays).associateBy { it.date } // 6.0 C-56: phone-only days count
        RlTrend.KEYS.mapNotNull { Metrics.byKey[it] }.map { RlTrend.of(it, by, day, !s.past, s.out.tags.tags.keys) }
    }
    val shown = rows.filter { it.week != null }
    // 6.0 row 2 (P-37): weight without a weigh-in this week is not "not measured yet" when an older one exists
    val wl = WeightFacts.latest(s)
    val oldWeight = wl != null && rows.any { it.def.key == "weight" && it.week == null }
    val notYet = rows.filter { it.week == null && !(oldWeight && it.def.key == "weight") }
    val judged = shown.filter { it.def.up != null && it.delta != null }
    val better = judged.count { it.better() == true }
    if (judged.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().slamIn(0)) {
            RlTitle("Last 7 days", "against the 7 before") // 6.0 C-84 / P-70: the tab's window, never "this week"
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Numeral("$better/${judged.size}", 110.dp, Modifier.width(if (trBig) 200.dp else 170.dp), talk = "$better of ${judged.size} numbers better than the 7 days before")
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(bottom = 8.dp)) {
                    T("Better than the 7 days before", AirType.titleS, color = air.text, maxLines = 3)
                    val worse = judged.count { it.better() == false }
                    T("$worse worse · ${judged.size - better - worse} level", AirType.secondary, color = air.text2, maxLines = 2)
                }
            }
        }
    }
    shown.forEachIndexed { i, r -> TrendBlock(r, ins.today, Modifier.slamIn(60 + 40 * i.coerceAtMost(6))) }
    if (oldWeight && wl != null) {
        val nav = LocalNav.current
        val line = "No weigh-in in the last 7 days · latest " + WeightFacts.words(wl, ins.today)
        RlBlock("Weight. $line. Opens its history.", { nav.open("number:weight") }) {
            T("Weight", AirType.titleS, color = air.text, maxLines = 1)
            T(line, AirType.secondary, color = air.text2, maxLines = 2)
        }
    }
    if (notYet.isNotEmpty()) NotYetRow(notYet.map { trName(it.def) to "number:${it.def.key}" })
}

private fun trName(def: SeriesDef): String = when (def.key) {
    "hrv" -> "Heart rate variability"
    "spo2" -> "Blood oxygen"
    else -> def.name
}

@Composable
private fun TrendBlock(r: RlTrend.Row, today: LocalDate, modifier: Modifier) {
    val nav = LocalNav.current
    val def = r.def
    val (v, unit) = RlTrend.value(def, r.week!!)
    val d = r.delta
    val better = r.better()
    val tone: Color = when (better) { true -> Rl.YELLOW; false -> Rl.RED_TEXT; null -> air.text }
    val per = rlPer(def)
    val over = if (r.weekN >= 7) "last 7 days" else "${r.weekN} of the last 7 days"
    val bestV = r.best?.let { r.line[it] }
    val bestDay = r.best?.let { r.end.minusDays((29 - it).toLong()) }
    val vals = r.line.filterNotNull()
    val foot = when {
        bestV != null && bestDay != null -> "30-day best " + RlTrend.value(def, bestV).let { (a, b) -> if (b.isEmpty()) a else "$a $b" } + " · " + Fmt.date(bestDay, today)
        vals.size >= 2 -> "30 days: " + RlTrend.value(def, vals.min()).first + "–" + RlTrend.value(def, vals.max()).let { (a, b) -> if (b.isEmpty()) a else "$a $b" }
        else -> null
    }
    val talk = "${trName(def)}, $per over the $over: $v $unit" + (d?.let { ", " + RlTrend.signed(def, it, r.prev) + " against the week before" + when (better) { true -> ", better"; false -> ", worse"; null -> "" } } ?: ", no week before yet") +
        (foot?.let { ". $it" } ?: "") + ". Opens its history."
    RlBlock(talk.replace(' ', ' '), { nav.open("number:${def.key}") }, modifier) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                T(trName(def), AirType.titleS, color = air.text, maxLines = 2)
                T("$per · $over", AirType.label, color = air.text2, maxLines = 2)
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                if (d != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RlArrow(if (r.level) null else d > 0, tone)
                        Spacer(Modifier.width(6.dp))
                        T(RlTrend.signed(def, d, r.prev), AirType.numL.copy(fontSize = 24.sp, lineHeight = 28.sp), color = tone, maxLines = 1)
                    }
                    T("vs the 7 before", AirType.label, color = air.text2, maxLines = 1) // round 5 C-123: the tab's own words
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        val num: @Composable (Modifier) -> Unit = { m ->
            Row(m, verticalAlignment = Alignment.Bottom) {
                T(v, AirType.numL.copy(fontSize = 44.sp, lineHeight = 50.sp), color = air.text, maxLines = 1)
                if (unit.isNotEmpty()) { Spacer(Modifier.width(6.dp)); T(unit, AirType.unit, Modifier.padding(bottom = 6.dp), color = air.text2, maxLines = 1) }
            }
        }
        if (!trBig) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            num(Modifier.width(150.dp))
            Spacer(Modifier.width(10.dp))
            RlLine(r.line, r.best, Modifier.weight(1f).height(64.dp))
        } else {
            num(Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            RlLine(r.line, r.best, Modifier.fillMaxWidth().height(64.dp))
        }
        foot?.let { Spacer(Modifier.height(6.dp)); T(it, AirType.secondary, color = air.text2, maxLines = 2) }
    }
}

// ---------------------------------------------------------------- the Trends screens, one row each
