package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * 4.0 CLEAR, the Trends tab (IA.md 2 Trends, nine cards) and its details (IA.md 3: week, numbers, records, year, clock,
 * weekgrid, compare, day, big). Day numbers come from the kept day lines (s.insight.year, 370 days); scores that need
 * only day lines (readiness, sleep debt, HRV 7 nights, fitness age) are worked out again for their 60 days with the same
 * Insights functions, so a row's usual matches its history. Nothing here reads the real clock.
 */

val TRENDS_IDS = setOf("week", "numbers", "records", "year", "clock", "weekgrid", "compare", "day", "big")

// ---------------------------------------------------------------- the 25 numbers (TRENDS-04, -05)

/** One number of Your numbers: its value, the vs-usual line, a status, 30 days for the sparkline. */
internal class TrRow(val key: String, val name: String, val value: String?, val line: String, val tone: Tone?, val spark: List<Double?>?, val record: Boolean = false)

private val TR_MOVE = setOf("steps", "distance", "kcal", "beats")
/** Numbers that add up through the day: today's is not over, so the newest full day is shown. */
private val TR_PARTIAL = setOf("wear", "stress")

/** A sparkline only with 7 values or more (fewer draws as a lone stroke at the right). */
private fun trSpark(v: List<Double?>): List<Double?>? = v.takeIf { l -> l.count { it != null } >= 7 }

private val TR_GROUPS = listOf(
    "Heart and body" to listOf("rest", "hrv", "hrv7", "hrAvg", "breath", "spo2", "skin", "vo2", "fitAge", "weight", "wear", "stress"),
    "Sleep" to listOf("sleep", "deep", "rem", "sleepScore", "debt"),
    "Scores" to listOf("readiness", "stressScore", "load", "strain"),
    "Moving" to listOf("steps", "distance", "kcal", "beats"),
)

/** The card's five rows, first ones with a value. */
private val TR_CARD = listOf("rest", "hrv", "steps", "sleep", "weight", "readiness", "sleepScore", "spo2", "hrAvg", "distance", "kcal")

private fun trName(def: SeriesDef): String = when (def.key) {
    "hrv" -> "Heart rate variability"
    "hrv7" -> "Heart rate variability, 7 nights"
    "spo2" -> "Blood oxygen (SpO2)"
    "breath" -> "Breathing"
    else -> def.name
}

internal fun trRows(ins: Ins, need: Int, age: Int?, weighs: List<Weigh>? = null): Map<String, TrRow> {
    val by = ins.year.associateBy { it.date }
    // round 6 C-102: weight from the merged weigh-ins (typed ones too, a typed one winning its day), as Weight's Latest
    val wDay = weighs?.let { BurnMath.dayWeighs(it) }
    val byW = if (wDay == null) by else (by.keys + wDay.keys).associateWith { d -> by[d] ?: DayRec(d) }
    return Metrics.all.associate { def ->
        val f = def.ofDay?.let { f -> if (def.key == "weight" && wDay != null) { r: DayRec -> wDay[r.date]?.kg ?: f(r) } else f }
        def.key to (f?.let { trDayRow(def, it, if (def.key == "weight") byW else by, ins.today) } ?: trScoreRow(def, ins, need, age))
    }
}

private fun trDayRow(def: SeriesDef, f: (DayRec) -> Double?, by: Map<LocalDate, DayRec>, today: LocalDate): TrRow {
    fun v(d: LocalDate): Double? = by[d]?.let(f)
    val name = trName(def)
    if (def.key in TR_MOVE) {
        // counts: today is not over, so the 30 full days before it
        val vals = (30 downTo 1).map { v(today.minusDays(it.toLong())) }
        val have = vals.filterNotNull()
        if (have.size < 3) return TrRow(def.key, name, null, "needs 3 full days · ${have.size} so far", null, null)
        return TrRow(def.key, name, slValue(def, have.average()), "a day, average of ${have.size} full days", null, trSpark(vals))
    }
    val spark = trSpark((29 downTo 0).map { v(today.minusDays(it.toLong())) })
    val from = if (def.key in TR_PARTIAL) 1L else 0L
    val latest = (from..from + 2).firstNotNullOfOrNull { k -> today.minusDays(k).let { d -> v(d)?.let { d to it } } }
        ?: return TrRow(def.key, name, null, "no reading in the last 3 days", null, spark)
    val (d, x) = latest
    val value = slValue(def, x)
    if (def.key == "weight") {
        val pts = (29 downTo 0).mapNotNull { k -> v(today.minusDays(k.toLong()))?.let { -k.toDouble() to it } }
        val slope = if (pts.size >= 3) Stats.slope(pts.map { it.first }, pts.map { it.second }) else null
        if (slope != null) return TrRow(def.key, name, value, Fmt.change(slope * 7, 1, "kg a week"), null, spark)
    }
    val prev = (1L..89L).mapNotNull { v(d.minusDays(it)) }
    if (def.up != null && prev.size >= 30) {
        val lowest = x < prev.min()
        val highest = x > prev.max()
        if (lowest || highest) {
            val good = highest == def.up
            return TrRow(def.key, name, value, if (lowest) "lowest in 90 days" else "highest in 90 days", if (good) Tone.GOOD else Tone.WATCH, spark, true)
        }
    }
    // 4.6 W2: tagged days are left out of the usual; 5.2 row 16 (P-16): the one usual (YourUsual), judged as the row writes it
    val skip = DayTags.now.keys
    val u = YourUsual.of(d, skip) { v(it) }?.let { it.lo to it.hi }
        ?: return TrRow(def.key, name, value, "not enough days yet for your usual", null, spark)
    return TrRow(def.key, name, value, slVs(def, x, u), toneOf(x, u.first, u.second, def.up, YourUsual.step(def)), spark)
}

private fun trScoreRow(def: SeriesDef, ins: Ins, need: Int, age: Int?): TrRow {
    val today = ins.today
    val y = ins.year
    val name = trName(def)
    val skip = DayTags.now.keys
    // 4.6 W2: a tagged day's score stays out of the 30 days that make the usual
    fun series(fn: (LocalDate) -> Double?): List<Double?> = (59 downTo 0).map { k -> today.minusDays(k.toLong()).let { d -> if (k > 0 && d in skip) null else fn(d) } }
    fun of(latest: Double?, ser: List<Double?>?, empty: String, plain: String = ""): TrRow {
        if (latest == null) return TrRow(def.key, name, null, empty, null, null)
        val value = slValue(def, latest)
        if (ser == null) return TrRow(def.key, name, value, plain, null, null)
        val spark = trSpark(ser.takeLast(30))
        val u = slUsualOf(ser.subList(29, 59).filterNotNull()) ?: return TrRow(def.key, name, value, "not enough days yet for your usual", null, spark)
        return TrRow(def.key, name, value, slVs(def, latest, u), toneOf(latest, u.first, u.second, def.up, YourUsual.step(def)), spark)
    }
    return when (def.key) {
        "readiness" -> of(ins.readiness?.score?.toDouble(), series { Insights.readiness(y, it, need, skip)?.score?.toDouble() }, "needs 7 nights of your band's data")
        "debt" -> of(ins.debt?.owed?.toDouble(), series { Insights.debt(y, it, need)?.owed?.toDouble() }, "needs 3 nights in the last 14")
        "hrv7" -> of(ins.hrvStatus?.avg7, series { Insights.hrvStatus(y, it, skip)?.avg7 }, "needs 5 of the last 7 nights")
        "fitAge" -> of(ins.fitness?.fitAge?.toDouble(), series { Insights.fitness(y, it, age)?.fitAge?.toDouble() }, "needs your age and the band's VO2 max")
        "sleepScore" -> of(ins.sleepScore?.score?.toDouble(), null, "shows the morning after a night with your band", "last night, out of 100")
        "stressScore" -> of(ins.stressScore?.score?.toDouble(), null, "needs 7 days of your band's data", "today · higher = handling it better")
        "load" -> of(ins.load?.ratio, null, "needs 14 days of your band's minutes", (ins.load?.label?.lowercase() ?: "") + " · this week against your usual week")
        "strain" -> of(ins.strain?.today?.toDouble(), null, "needs your age for your zones", ins.strain?.usualByNow?.let { "today so far · usual by now $it" } ?: "today so far")
        else -> of(null, null, "not worked out yet")
    }
}

/** "Resting heart rate is the lowest in 90 days", else how many numbers are normal. */
private fun trHeadline(rows: Map<String, TrRow>): String {
    val rec = listOf("rest", "hrv", "sleep", "deep", "spo2", "vo2", "hrAvg").mapNotNull { rows[it] }.firstOrNull { it.record && it.tone == Tone.GOOD }
    if (rec != null) return "${rec.name} is the ${rec.line}"
    val judged = rows.values.filter { it.tone != null }
    if (judged.isEmpty()) return "Your numbers fill in as your band syncs"
    val normal = judged.count { it.line == "normal for you" }
    return "$normal of ${judged.size} numbers normal for you"
}

@Composable
private fun TrNumberRow(r: TrRow, side: Boolean) {
    val nav = LocalNav.current
    SlNumberRow(r.name, r.value, r.line, r.tone, r.line, r.spark, side) { nav.open("number:${r.key}") }
}

// ---------------------------------------------------------------- the tab (IA.md 2 Trends)

@Composable
fun TrendsTab(s: UiState) {
    // 5.0: REDLINE's Trends is the 30-day board (RedlineTrends.kt); these cards stay one row away
    if (LookNow.redline) { RlTrendsTab(s); return }
    val ins = s.insight
    val today = slToday(s)
    val age = s.age
    val rows = remember(ins, s.sleepNeed, age, s.burn.ins?.weight) { ins?.let { trRows(it, s.sleepNeed, age, s.burn.ins?.weight?.weighs) } }
    val miss = needs("numbers", s)
    val head = when {
        miss != null -> "Turn on Health Connect to see your trends"
        rows == null -> "Reading your band's days…"
        else -> trHeadline(rows)
    }
    TabScreen(4, s, head, if (miss != null) "Your band's days reach Air Live through Health Connect" else "Each number against your own usual") { TrendsCards(s, rows, today) }
}

/** The Trends tab's cards (also REDLINE's "All Trends cards" screen, [rows] = null there: worked out here). */
@Composable
internal fun ColumnScope.TrendsCards(s: UiState, given: Map<String, TrRow>? = null, today: LocalDate = slToday(s)) {
        val ins = s.insight
        val age = s.age
        val rows = given ?: remember(ins, s.sleepNeed, age, s.burn.ins?.weight) { ins?.let { trRows(it, s.sleepNeed, age, s.burn.ins?.weight?.weighs) } }
        TrWeekCard(s, today)
        TrNumbersCard(s, rows)
        TrRecordsCard(s)
        TrYearCard(s, today)
        TrClockCard(s, today)
        TrWeekGridCard(s, today)
        TrCompareCard(s)
        TrDayCard(s)
        TrBigCard(s, today)
        // 4.7: experiments (N1-N5), reading tools (N6, N7, V1, V2), after effects (N8)
        ExperimentsTrendsCard(s)
        BeforeAfterCard(s)
        SweetSpotsCard(s)
        FindDaysCard(s)
        TwoNumbersCard(s)
        AfterEffectsCard(s)
        // 4.9: T15 your first hour against how the day goes on
        FirstHourTrendsCard(s)
        // 4.10: T1 office days against home days, T9 air pressure and how you feel
        DayKindTrendsCard(s)
        PressureTrendsCard(s)
        // 4.11: O16 blood tests, O12 the doctor sheet
        BloodTestsTrendsCard(s)
        DoctorSheetTrendsCard(s)
        // 4.13: V8 saved chart views, V9 your own numbers, V7 your day notes (search)
        SavedViewsTrendsCard(s)
        OwnNumbersTrendsCard(s)
        NotesTrendsCard(s)
        // 4.14b: X17 pattern cards and the way into X18-X21 (fork D), X16 on-par streaks (fork C)
        PatternsTrendsCard(s)
        OnParTrendsCard(s)
}

/** Needs, still reading, or null (the card has its data or says when it fills). */
private fun trBase(id: String, s: UiState): CardState? = needs(id, s)?.let { CardState.Needs(it) } ?: if (s.insight == null) slWait(s) else null

@Composable
private fun TrWeekCard(s: UiState, today: LocalDate) {
    val nav = LocalNav.current
    val ins = s.insight
    val st = ins?.story
    // round 5 C-77: the week's merged steps, each day at its own goal (GoalDays, as Records' run)
    val zone = LocalClock.current.zone
    val by = if (ins == null) emptyMap() else GoalDays.steps(s, ins.year, if (s.past) null else today, zone)
    val goalOf = stepGoalOf(s)
    val week = st?.let { w -> by.keys.filter { !it.isBefore(w.from) && !it.isAfter(w.to) } }.orEmpty()
    val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val soFar = ins?.year?.count { !it.date.isBefore(monday) && !it.date.isAfter(today) } ?: 0
    val state = trBase("week", s) ?: if (st == null || week.isEmpty()) CardState.Empty("Your week fills in after 4 days with your band · $soFar so far") else null
    val over = week.count { GoalDays.met(by[it], goalOf(it)) }
    val ready = when (today.dayOfWeek) {
        DayOfWeek.SUNDAY -> "weekly story ready"
        DayOfWeek.MONDAY -> "fat-loss week ready"
        else -> "weekly story ready Sunday"
    }
    SummaryCard(
        Icons.Rounded.DateRange, "Your week", "$over", "of ${week.size} days",
        line = "${GoalDays.atGoal(week.map(goalOf))} · $ready", state = state ?: CardState.Normal,
    ) { nav.open("week") }
}

/** The list card (DESIGN.md 7): five numbers, each its own row opening its history, and All 25 numbers. */
@Composable
private fun TrNumbersCard(s: UiState, rows: Map<String, TrRow>?) {
    val nav = LocalNav.current
    val state = needs("numbers", s)?.let { CardState.Needs(it) } ?: if (rows == null) slWait(s) else null
    if (state != null || rows == null) {
        SummaryCard(Icons.AutoMirrored.Rounded.FormatListBulleted, "Your numbers", null, state = state ?: CardState.Loading) { nav.open("numbers") }
        return
    }
    val top = TR_CARD.mapNotNull { rows[it] }.filter { it.value != null }.take(5)
    Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Open Your numbers") { nav.open("numbers") }
                .semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T("Your numbers", AirType.titleS, Modifier.weight(1f))
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
        }
        Note("Tap one for its whole history")
        if (top.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            T("Your numbers fill in as your band syncs: most need 7 days.", AirType.body, color = air.text2)
        }
        top.forEach { TrNumberRow(it, side = false) }
        TextButton("All ${Metrics.all.size} numbers") { nav.open("numbers") }
    }
}

@Composable
private fun TrRecordsCard(s: UiState) {
    val nav = LocalNav.current
    val date = slDateFn()
    val r = s.insight?.records
    val state = trBase("records", s) ?: if (r == null) CardState.Empty("Needs 3 days kept · ${s.insight?.days ?: 0} so far") else null
    val (value, line) = when {
        r == null -> null to null
        r.current > 0 -> "${r.current}" to (if (r.oneGoal) "of " else "at ") + GoalDays.runWhat(r) + " in a row" + (if (r.streak?.third == r.current) " · your longest" else "") +
            (if (r.frozen > 0) " · frozen on ${r.frozen} tagged day${if (r.frozen == 1) "" else "s"}" else "")
        r.streak != null -> "${r.streak.third}" to "your longest run of ${Fmt.count(r.goal)}+ steps · ${date(r.streak.first)} to ${date(r.streak.second)}"
        else -> "0" to "no run of ${Fmt.count(r.goal)}+ step days yet"
    }
    SummaryCard(Icons.Rounded.Timeline, "Records and streaks", value, "days", line = line, state = state ?: CardState.Normal) { nav.open("records") }
}

@Composable
private fun TrYearCard(s: UiState, today: LocalDate) {
    val nav = LocalNav.current
    val n = s.insight?.year?.count { it.date.year == today.year && !it.date.isAfter(today) } ?: 0
    SummaryCard(
        Icons.Rounded.GridOn, "Every day of the year", "${today.year}",
        line = "one square a day for any number · $n days kept this year",
        state = trBase("year", s) ?: CardState.Normal,
    ) { nav.open("year") }
}

private fun trHour(h: Double): String = Fmt.clock(((h * 60).roundToInt() % 1440 + 1440) % 1440)

@Composable
private fun TrClockCard(s: UiState, today: LocalDate) {
    val nav = LocalNav.current
    val c = s.insight?.clock
    val n = s.insight?.profiles?.keys?.count { it.isBefore(today) && !it.isBefore(today.minusDays(30)) } ?: 0
    val state = trBase("clock", s) ?: if (c == null) CardState.Empty("Needs 5 days of your band's heart rate by the minute · $n so far") else null
    SummaryCard(
        Icons.Rounded.Schedule, "Body clock", c?.let { trHour(it.peak) },
        line = c?.let { "your heart peaks · lowest at ${trHour(it.low)}" }, state = state ?: CardState.Normal,
    ) { nav.open("clock") }
}

private fun trWeekday(i: Int, style: TextStyle = TextStyle.SHORT): String = DayOfWeek.of(i + 1).getDisplayName(style, Locale.UK)

@Composable
private fun TrWeekGridCard(s: UiState, today: LocalDate) {
    val nav = LocalNav.current
    // Round 5 C-116: one Week by hour page (Patterns' map) and one busiest hour, the same on every page that names it
    val u = s.out.patterns
    val b = Patterns.busiest(u)
    val n = u.maps.firstOrNull { it.num == HourNum.STEPS }?.days ?: 0
    val state = trBase("weekgrid", s) ?: if (b == null) CardState.Empty(
        if (!u.ready) "Working out your week by hour…" else "Each hour needs ${Patterns.MIN_CELL} of the same weekday with your band · $n days so far",
    ) else null
    SummaryCard(
        Icons.Rounded.CalendarViewWeek, "Week by hour", b?.let { (_, t) -> "${trWeekday(t.first)} ${Fmt.clock(t.second * 60)}" },
        line = b?.let { (m, _) -> "your busiest hour, the median of ${m.days} days" }, state = state ?: CardState.Normal,
    ) { nav.open("weekgrid") }
}

@Composable
private fun TrCompareCard(s: UiState) {
    val nav = LocalNav.current
    val n = s.insight?.profiles?.size ?: 0
    val state = trBase("compare", s) ?: if (n < 2) CardState.Empty("Needs 2 days of your band's heart rate by the minute · $n so far") else null
    SummaryCard(Icons.AutoMirrored.Rounded.CompareArrows, "Compare two days", null, line = "any two days or weeks, hour by hour", state = state ?: CardState.Normal) { nav.open("compare") }
}

@Composable
private fun TrDayCard(s: UiState) {
    val nav = LocalNav.current
    SummaryCard(Icons.Rounded.Event, "Go to a day", null, line = "see any day as it stood that evening", state = trBase("day", s) ?: CardState.Normal) { nav.open("day") }
}

/** This year so far from the day lines: kilometres, metres climbed, steps. */
private class TrYear(val km: Double, val climb: Double, val steps: Long, val days: Int)

private fun trYear(ins: Ins, today: LocalDate): TrYear {
    val d = ins.year.filter { it.date.year == today.year && !it.date.isAfter(today) }
    return TrYear(d.sumOf { it.distM ?: 0.0 } / 1000, d.sumOf { it.climbM ?: 0.0 }, d.sumOf { (it.stepsAll ?: 0).toLong() } /* round 6 C-149: merged */, d.size)
}

private const val TR_MARATHON = 42.195
private const val TR_TOWER = 300.0

@Composable
private fun TrBigCard(s: UiState, today: LocalDate) {
    val nav = LocalNav.current
    val y = s.insight?.let { trYear(it, today) }
    val state = trBase("big", s) ?: if (y == null || y.km <= 0) CardState.Empty("Fills in as your band's distance syncs.") else null
    SummaryCard(
        Icons.Rounded.Landscape, "Big numbers", y?.let { Fmt.num(it.km, 1) }, "km",
        line = y?.let { "on foot in ${today.year} · ${Fmt.num(it.km / TR_MARATHON, 1)} marathons" }, state = state ?: CardState.Normal,
    ) { nav.open("big") }
}

// ---------------------------------------------------------------- details (IA.md 3)

@Composable
fun TrendsDetail(id: String, s: UiState) = when (id) {
    "week" -> TrWeekScreen(s)
    "numbers" -> TrNumbersScreen(s)
    "records" -> TrRecordsScreen(s)
    "year" -> TrYearScreen(s)
    "clock" -> TrClockScreen(s)
    "weekgrid" -> HoursScreen(s)
    "compare" -> TrCompareScreen(s)
    "day" -> TrDayScreen(s)
    else -> TrBigScreen(s)
}

// ---------------------------------------------------------------- `week` Your week

@Composable
private fun TrWeekScreen(s: UiState) {
    val today = slToday(s)
    val info = InfoText(
        what = "Your week in numbers: the weekly story (ready on Sundays) and the fat-loss week (ready on Mondays).",
        how = "The story sets the last 7 finished days (the 7 WEEK shows) against the 7 before: steps a day, sleep a night, resting heart rate and heart rate variability, its best day, its shortest night and one thing to try, picked from what slipped most. Each number runs over WEEK's own 7 for it: steps over the finished days, sleep over the 7 nights to the newest night kept, resting heart rate and heart rate variability over the 7 mornings to this one. Each change is worked out from the two values as shown. The fat-loss week counts the same 7 days' circuits, reps, move reminders answered, longest sitting, minutes in your fat-burn band, fasts, calorie gap and weight trend." +
            (s.insight?.story?.let { " This story: ${Fmt.dayMonth(it.from)} to ${Fmt.dayMonth(it.to)}." } ?: ""),
        from = "Your band's days, your circuits and what you log; worked out by Air Live on this phone.",
        good = "Nothing here measures fat burned: the numbers are reps, minutes, the band's heart rate and what you log.",
    )
    DetailScreen("Your week", info) {
        needs("week", s)?.let { NeedsBlock(it); return@DetailScreen }
        if (today.dayOfWeek == DayOfWeek.MONDAY) { TrFatLoss(s); TrStory(s, today) } else { TrStory(s, today); TrFatLoss(s) }
        // 4.8 U7: four ticks against public guidelines
        GuidelineWeekSection(s)
        // 4.4 K3: this week's three challenges and the badges kept on this phone
        WeeklyChallengesSection(s)
        // 4.5 U11: your year
        YourYearRow(s)
    }
}

private fun trChangeValue(name: String, v: Double): String = when (name) {
    "STEPS" -> Fmt.count(v)
    "SLEEP" -> Fmt.dur(v.roundToInt())
    "HRV" -> "${v.roundToInt()} ms"
    else -> Fmt.bpm(v)
}

private fun trChangeName(name: String): String = when (name) {
    "STEPS" -> "Steps, a day"
    "SLEEP" -> "Sleep, a night"
    "HRV" -> "Heart rate variability"
    else -> "Resting heart rate"
}

/** F16, YOU-14. */
@Composable
private fun TrStory(s: UiState, today: LocalDate) {
    val date = slDateFn()
    val ins = s.insight
    val st = ins?.story
    Section("Weekly story") {
        if (st == null) {
            val span = Week7.days(today, !s.past) // round 6 P-101: WEEK's 7 finished days
            val n = ins?.year?.count { it.date in span } ?: 0
            EmptyOrWait(if (ins == null) "Reading your band's days…" else "Your weekly story needs 4 of the last 7 days with your band · $n so far.")
            return@Section
        }
        // round 7 C-169: sleep runs over WEEK's 7 nights (to the newest night kept), resting and HRV over its 7 mornings (to
        // this one): their ends are named when they are later than the days', as WEEK's header names them
        val nightsTo = RlWeekVs.nightRef(ins.year.associateBy { it.date }, today)
        val later = listOfNotNull(("nights" to nightsTo).takeIf { nightsTo != st.to }, ("mornings" to today).takeIf { today != st.to })
        val ends = when {
            later.isEmpty() -> ""
            later.size == 2 && nightsTo == today -> " · nights and mornings to ${date(today)}"
            else -> " · " + later.joinToString(", ") { (w, d) -> "$w to ${date(d)}" }
        }
        Note("${date(st.from)} to ${date(st.to)}" + (if (st.fresh) ", this week so far" else "") + ", against the week before" + ends + ".")
        Spacer(Modifier.height(12.dp))
        var sel by remember { mutableStateOf<Int?>(null) }
        // round 5 C-77: each day's merged steps (today's = MOVE's) at that day's own goal, as Records' run counts it;
        // C-116: today is not over, so it counts only once it reaches its goal ("so far")
        val zone = LocalClock.current.zone
        val open = if (s.past) null else today
        val by = remember(ins, s.phoneDays, s.history, open) { GoalDays.steps(s, ins.year, open, zone) }
        val goalOf = stepGoalOf(s)
        val days = (0L..6L).map { st.from.plusDays(it) }
        val vals = days.map { d -> if (d.isAfter(today)) null else by[d]?.toDouble() }
        val prev = days.map { d -> by[d.minusDays(7)]?.toDouble() }
        val goals = days.filter { !it.isAfter(today) }.map(goalOf)
        // round 6 C-149: the Goal line at the days' own goal, never today's eased goal under days judged at another; when the
        // days had different goals the line is the one most of them had, and says so
        val goalN = goals.groupingBy { it }.eachCount()
        val g = goalN.maxWithOrNull(compareBy({ it.value }, { it.key }))?.key ?: goalOf(today)
        val (over, counted) = GoalDays.count(by, days, today, open, goalOf)
        val todayOpen = open != null && open in days && !GoalDays.met(by[open], goalOf(open))
        val cd = ChartData(
            ChartKind.BARS, vals, days.map(date), dayTicks(days, today), "steps", { Fmt.count(it) + " steps" },
            "Steps each day, ${date(st.from)} to ${date(st.to)}. $over of $counted days ${GoalDays.atGoal(goals)}" +
                (if (todayOpen) ", today so far" else "") + ". The week before as a dashed line.",
            prev = prev, goal = g.toDouble(), goalLabel = "Goal ${Fmt.count(g)}" + if (goalN.size > 1) " most days" else "",
        )
        Panel {
            AirChart(cd, sel, { sel = it })
            Spacer(Modifier.height(8.dp))
            Legend(listOf(air.series to "This week", air.seriesPrev to "The week before"), dashedLast = true)
        }
        Spacer(Modifier.height(12.dp))
        RowGroup {
            st.changes.forEachIndexed { i, c ->
                if (i > 0) Divider()
                val now = c.now
                val before = c.before
                // round 7 C-169: the % from the two values as the row shows them (each rounded as written), so 39 ms against
                // 39 ms reads level, never "+2 %", and 57 bpm against 56 bpm reads +2 %
                val a = now?.roundToInt()
                val b = before?.roundToInt()
                val pct = if (a != null && b != null && b != 0) Math.round((a - b) * 100.0 / abs(b)).toInt() else null
                ListRow(
                    trChangeName(c.name),
                    before?.let { "the week before: ${trChangeValue(c.name, it)}" + (pct?.let { p -> " · " + (if (p == 0) "level" else "${Fmt.change(p.toDouble())} %") } ?: "") } ?: "no week before to compare",
                    value = now?.let { trChangeValue(c.name, it) } ?: "–",
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        ValueRows(listOf(
            Triple("Best day", st.best?.first?.let(date) ?: "no full day yet", st.best?.second?.let { Fmt.count(it) + " steps" } ?: "–"),
            Triple("Shortest night", st.worst?.first?.let { "the night before ${date(it)}" } ?: "no night yet", st.worst?.second?.let { Fmt.dur(it) } ?: "–"),
        ))
        Spacer(Modifier.height(12.dp))
        Panel {
            T("One thing to try", AirType.titleS)
            Spacer(Modifier.height(4.dp))
            T(st.tip.replace(" %", " %"), AirType.body)
        }
    }
}

private class TrCmp(val name: String, val now: String?, val before: String?, val pill: Pair<Tone, String>?)

/** L13, BURN-21. */
@Composable
private fun TrFatLoss(s: UiState) {
    val date = slDateFn()
    val w = s.burn.ins?.week
    val p = s.burn.ins?.weekBefore
    Section("Fat-loss week") {
        if (w == null) { EmptyBlock("Your fat-loss week shows on Mondays, from the week of circuits and move reminders before it."); return@Section }
        Note("${date(w.from)} to ${date(w.from.plusDays(6))}, against the week before.")
        Spacer(Modifier.height(12.dp))
        fun cmp(now: Number?, before: Number?, higher: Boolean): Pair<Tone, String>? {
            if (now == null || before == null) return null
            val a = now.toDouble(); val b = before.toDouble()
            if (a == b) return null
            return if ((a > b) == higher) Tone.GOOD to "Better" else Tone.WATCH to "Watch"
        }
        fun asked(n: WeekNums) = (n.answered + n.ignored + n.snoozed).let { if (it == 0) "no reminders" else "${n.answered} of $it" }
        val rows = listOf(
            TrCmp("Circuits", "${w.circuits}", p?.circuits?.toString(), cmp(w.circuits, p?.circuits, true)),
            TrCmp("Reps", Fmt.count(w.reps), p?.reps?.let { Fmt.count(it) }, cmp(w.reps, p?.reps, true)),
            TrCmp("Move reminders answered", asked(w), p?.let(::asked), null),
            TrCmp("Longest sitting", w.longestSit?.let { Fmt.dur(it) }, p?.longestSit?.let { Fmt.dur(it) }, cmp(w.longestSit, p?.longestSit, false)),
            TrCmp("Minutes in your fat-burn band", w.burnMin?.let { Fmt.dur(it) }, p?.burnMin?.let { Fmt.dur(it) }, cmp(w.burnMin, p?.burnMin, true)),
            TrCmp("Average fast", w.fastH?.let { Fmt.dur((it * 60).roundToInt()) }, p?.fastH?.let { Fmt.dur((it * 60).roundToInt()) }, null),
            TrCmp("Calorie gap a day (eaten − burned)", w.gap?.let { Fmt.change(it, 0, "kcal") + " · ${w.gapDays} d" }, p?.gap?.let { Fmt.change(it, 0, "kcal") + " · ${p.gapDays} d" }, cmp(w.gap, p?.gap, false)),
            TrCmp("Weight trend", w.weight?.let { Fmt.kg(it) }, p?.weight?.let { Fmt.kg(it) }, null),
        )
        RowGroup {
            rows.forEachIndexed { i, r ->
                if (i > 0) Divider()
                ListRow(r.name, "the week before: ${r.before ?: "–"}", value = r.now ?: "–", pill = r.pill)
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("Answered = steps or a circuit within 15 minutes of the reminder. Nothing here measures fat burned.")
    }
}

// ---------------------------------------------------------------- `numbers` Your numbers

@Composable
private fun TrNumbersScreen(s: UiState) {
    val ins = s.insight
    val age = s.age
    val rows = remember(ins, s.sleepNeed, age, s.burn.ins?.weight) { ins?.let { trRows(it, s.sleepNeed, age, s.burn.ins?.weight?.weighs) } }
    val judged = rows?.values?.filter { it.tone != null }.orEmpty()
    val info = InfoText(
        what = "Every number Air Live keeps a history of, each against your own usual.",
        how = "Your usual = the middle half of your 30 days before the newest value. Counts (steps, distance, calories, heartbeats) show the average of the last 30 full days. Scores that need your heart by the minute show today's value only." +
            (if (judged.isNotEmpty()) " Now: ${judged.count { it.line == "normal for you" }} of ${judged.size} numbers normal for you." else ""),
        from = "Your band, through Health Connect; scores worked out by Air Live on this phone.",
    )
    DetailScreen("Your numbers", info) {
        needs("numbers", s)?.let { NeedsBlock(it); return@DetailScreen }
        if (rows == null) { EmptyOrWait(slWait(s).let { if (it is CardState.Error) it.text else "Reading your band's days…" }); return@DetailScreen }
        Note("Tap one for its whole history: ranges, a year earlier, every year.")
        // 4.6 W7: a usual range that moved over 6 weeks
        UsualMovedSection(s)
        // 4.13 V4: what moved this month against last month
        MovedMonthSection(s)
        for ((group, keys) in TR_GROUPS) Section(group) {
            RowGroup {
                keys.mapNotNull { rows[it] }.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    TrNumberRow(r, side = true)
                }
            }
        }
        // 4.13 V9: your own numbers (a formula over the numbers above)
        OwnNumbersSection(s)
    }
}

// ---------------------------------------------------------------- `records` Records and streaks

@Composable
private fun TrRecordsScreen(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val date = slDateFn()
    val ins = s.insight
    val zone = LocalClock.current.zone
    // round 6 C-149: the header and streak rows from today's steps as MOVE has them now, as the calendar and milestones count
    val live = ins?.let { GoalDays.recordsNow(s, it, zone) }
    val r = live?.r ?: ins?.records
    val info = InfoText(
        what = "Your best days of all the days kept on this phone, and your runs of days at your step goal.",
        how = "Most steps counts full days (not today); longest sleep, lowest resting heart rate and highest heart rate variability count every day. A run counts days in a row at their step goal or more: each day at its own week's goal (today's is ${Fmt.count(r?.goal ?: 10_000)}, the goal MOVE shows), on its steps with the phone's added, as MOVE counts them; today joins once it reaches it. A tagged day (sick, injured, travel, festival, band off) freezes a run: it neither breaks nor extends it." +
            (r?.let { " Now: ${it.current} days in a row, longest ${it.streak?.third ?: 0}, from ${it.days} days kept." } ?: ""),
        from = "Your band's days; counted by Air Live on this phone.",
    )
    DetailScreen("Records and streaks", info) {
        needs("records", s)?.let { NeedsBlock(it); return@DetailScreen }
        if (r == null) { EmptyOrWait(if (ins == null) "Reading your band's days…" else "Needs 3 days kept · ${ins.days} so far"); return@DetailScreen }
        // round 5 C-77: the words from the run's own goals (one goal: "of 8,000+ steps"; several: "at your step goal")
        SlHeader("${r.current}", "days", null, (if (r.oneGoal) "of ${GoalDays.runWhat(r)}" else "at ${GoalDays.runWhat(r)}") + " in a row now", "Counted on this phone", info)
        // round 7 C-137: on the day a pin kept from before round 6 got its day, say once why the run may be shorter
        val pinDay = DayClock.today(LocalClock.current)
        PinGoal.note(s.out.pref(PinGoal.DATED), PinGoal.on(s.out.pref(PriceKeys.U6_PIN_STEPS), pinDay), PinGoal.on(s.out.pref(PriceKeys.U6_PIN_ACTIVE), pinDay), pinDay)?.let {
            Spacer(Modifier.height(8.dp))
            Note(it)
        }
        // F15, YOU-11
        Section("Records") {
            RowGroup {
                ListRow("Most steps in a day", r.steps?.first?.let(date) ?: "no full day yet", value = r.steps?.second?.let { Fmt.count(it) } ?: "–", chevron = true) { nav.open("number:steps") }
                Divider()
                ListRow("Longest sleep", r.sleep?.first?.let { "the night before ${date(it)}" } ?: "no night yet", value = r.sleep?.second?.let { Fmt.dur(it) } ?: "–", chevron = true) { nav.open("number:sleep") }
                Divider()
                ListRow("Lowest resting heart rate", r.rest?.first?.let(date) ?: "no reading yet", value = r.rest?.second?.let { Fmt.bpm(it) } ?: "–", chevron = true) { nav.open("number:rest") }
                Divider()
                ListRow("Highest heart rate variability", r.hrv?.first?.let(date) ?: "no reading yet", value = r.hrv?.second?.let { "${it.roundToInt()} ms" } ?: "–", chevron = true) { nav.open("number:hrv") }
            }
            Spacer(Modifier.height(8.dp))
            // round 7 P-106 (4): which days and where they come from, from the oldest kept day (On this day's first)
            Note("From ${Fmt.count(r.days)} days kept (read from Health Connect" + (ins?.onThisDay?.first?.let { ", from ${date(it)}" } ?: "") + "). Tap one for its history.")
        }
        // YOU-12
        Section("Streaks") {
            ValueRows(listOf(
                Triple("Now", "days in a row " + (if (r.oneGoal) "with " else "at ") + GoalDays.runWhat(r) + (if (r.frozen > 0) ", frozen on ${r.frozen} tagged day${if (r.frozen == 1) "" else "s"}" else ""), "${r.current} days"),
                Triple("Longest", r.streak?.let { "${date(it.first)} to ${date(it.second)}" } ?: "no run yet", "${r.streak?.third ?: 0} days"),
            ))
        }
        // 4.13 U9: the next round mark of each total and run, and when you reach it at your pace
        MilestonesSection(s)
        Section("Streak calendar") {
            // round 6 C-149: the day you live (DayClock), so tapping today between midnight and the day's end opens today
            val real = DayClock.today(LocalClock.current)
            val last = slToday(s)
            // round 5 C-77: each day's merged steps (today's = MOVE's) against that day's own goal, as the run counts it
            val by = live?.by.orEmpty()
            val goalOf = stepGoalOf(s)
            var month by rememberSaveable { mutableStateOf(YearMonth.from(last)) }
            val first = (by.keys.minOrNull() ?: last).let { if (it.isAfter(last)) last else it }
            Panel {
                TrMonth(
                    month, { month = it }, YearMonth.from(first), YearMonth.from(last), real,
                    enabled = { d -> by[d] != null }, filled = { d -> GoalDays.met(by[d], goalOf(d)) }, selected = s.hist.viewDay,
                    talk = { d -> "${date(d)}, " + (by[d]?.let { "${Fmt.count(it)} steps" + if (GoalDays.met(it, goalOf(d))) ", at that day's goal of ${Fmt.count(goalOf(d))}" else ", under that day's goal of ${Fmt.count(goalOf(d))}" } ?: "no steps kept") },
                ) { d -> a.hist(HistCmd.ViewDay(if (d == real) null else d)) }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(16.dp).background(air.accent, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Note("Days at your step goal. Tap a day to see it as it stood.")
                }
            }
        }
        // 4.5 U4: the floor, day by day
        FloorSection(s)
    }
}

/** A month calendar (48 dp a day): days in [enabled] open with [onDay]; [filled] days in accent; the selected one ringed. */
@Composable
private fun TrMonth(
    month: YearMonth, onMonth: (YearMonth) -> Unit, min: YearMonth, max: YearMonth, today: LocalDate,
    enabled: (LocalDate) -> Boolean, filled: (LocalDate) -> Boolean, selected: LocalDate?, talk: (LocalDate) -> String,
    onDay: (LocalDate) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (month > min) IconTarget(Icons.Rounded.ChevronLeft, "Previous month") { onMonth(month.minusMonths(1)) } else Spacer(Modifier.size(48.dp))
            T("${month.month.getDisplayName(TextStyle.FULL, Locale.UK)} ${month.year}", AirType.titleS, Modifier.weight(1f).semantics { heading() }, align = TextAlign.Center)
            if (month < max) IconTarget(Icons.Rounded.ChevronRight, "Next month") { onMonth(month.plusMonths(1)) } else Spacer(Modifier.size(48.dp))
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            for (i in 0..6) T(trWeekday(i).take(3), AirType.secondary, Modifier.weight(1f), air.text2, align = TextAlign.Center)
        }
        val first = month.atDay(1)
        val off = first.dayOfWeek.value - 1
        val n = month.lengthOfMonth()
        for (r in 0 until (off + n + 6) / 7) Row(Modifier.fillMaxWidth()) {
            for (c in 0..6) {
                val k = r * 7 + c - off
                if (k !in 0 until n) { Spacer(Modifier.weight(1f).height(48.dp)); continue }
                val d = month.atDay(k + 1)
                val on = enabled(d)
                val fill = filled(d)
                val sel = d == selected
                Box(
                    Modifier.weight(1f).height(48.dp)
                        .then(if (on) Modifier.clickable(role = Role.Button, onClickLabel = "Open ${d.dayOfMonth}") { onDay(d) } else Modifier)
                        .semantics { contentDescription = talk(d) + if (sel) ", shown now" else "" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(if (fill) air.accent else Color.Transparent)
                            .then(when {
                                sel -> Modifier.border(2.dp, air.text, CircleShape)
                                d == today -> Modifier.border(1.dp, air.outline, CircleShape)
                                else -> Modifier
                            }),
                        contentAlignment = Alignment.Center,
                    ) {
                        T("${d.dayOfMonth}", if (fill || sel) AirType.bodyStrong else AirType.body, color = when { fill -> air.onAccent; on -> air.text; else -> air.text2 })
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- `year` Every day of the year

private val TR_YEAR_FIRST = listOf("steps", "sleep", "rest", "hrv", "readiness", "sleepScore")

@Composable
private fun TrYearScreen(s: UiState) {
    val a = LocalActs.current
    var key by rememberSaveable { mutableStateOf("steps") }
    var more by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(key) { if (s.hist.open != key) a.hist(HistCmd.Open(key)) }
    val data = s.hist.data?.takeIf { s.hist.open == key && it.def.key == key }
    val def = Metrics.byKey.getValue(key)
    val info = InfoText(
        what = "Every day of every year for one number: a square a day, darker = higher.",
        how = "Each square is shaded in 5 steps from the lowest to the highest day of that year; a light grey square is a day without a value." +
            (data?.let { d -> " ${trName(def)}: ${d.values.count { !it.isNaN() }} days kept since ${Fmt.dayMonth(d.first)} ${d.first.year}." } ?: ""),
        from = if (def.ofDay == null) "Worked out by Air Live on this phone from your band's days." else "Your band, through Health Connect; kept on this phone.",
        good = "Tap a day to see the whole app as it stood that evening.",
    )
    DetailScreen("Every day of the year", info) {
        needs("year", s)?.let { NeedsBlock(it); return@DetailScreen }
        // F23, YOU-13
        Section("Number") {
            val keys = (if (more) Metrics.all.map { it.key } else TR_YEAR_FIRST.let { if (key in it) it else it + key }).filter { s.hist.keys.isEmpty() || it in s.hist.keys || it == key }
            ChoiceChips(keys.map { trName(Metrics.byKey.getValue(it)) } + (if (more) "Fewer" else "More numbers"), keys.indexOf(key)) { i ->
                if (i == keys.size) more = !more else key = keys[i]
            }
        }
        if (data == null) { Skeleton(280.dp, 120.dp); return@DetailScreen }
        val years = (data.dateAt(data.size - 1).year downTo data.first.year).toList()
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("Lower", AirType.secondary, color = air.text2)
            Spacer(Modifier.width(8.dp))
            for (k in 0..4) { Box(Modifier.size(14.dp).clip(RoundedCornerShape(3.dp)).background(air.accent.copy(alpha = 0.2f + 0.2f * k))); Spacer(Modifier.width(4.dp)) }
            Spacer(Modifier.width(4.dp))
            T("Higher", AirType.secondary, color = air.text2)
            Spacer(Modifier.width(12.dp))
            Box(Modifier.size(14.dp).clip(RoundedCornerShape(3.dp)).background(air.surface2))
            Spacer(Modifier.width(4.dp))
            T("No value", AirType.secondary, color = air.text2)
        }
        for (y in years) Section("$y") {
            val n = (0 until data.size).count { data.dateAt(it).year == y && !data.values[it].isNaN() }
            Panel {
                YearGrid(y, { d -> data.at(d) }, { d -> a.hist(HistCmd.ViewDay(d)) }, trName(def))
                Spacer(Modifier.height(4.dp))
                Note("$n days with a value. Tap a day to open it.")
            }
        }
    }
}

// ---------------------------------------------------------------- `clock` Body clock

@Composable
private fun TrClockScreen(s: UiState) {
    val c = s.insight?.clock
    val info = InfoText(
        what = "Your heart's daily rhythm: when in the day it runs highest and lowest.",
        how = "A 24-hour wave fitted to the average heart rate of each hour over the last 30 days. The peak and the lowest point are the wave's, not a single hour's." +
            (c?.let { " Now: peak ${trHour(it.peak)}, lowest ${trHour(it.low)}, ±${it.amp.roundToInt()} bpm around ${it.mesor.roundToInt()} bpm, from ${it.days} days." } ?: ""),
        from = "Your band's heart rate by the minute; worked out by Air Live on this phone.",
        good = "A shift of an hour or more in a week often follows late nights or travel.",
    )
    DetailScreen("Body clock", info) {
        needs("clock", s)?.let { NeedsBlock(it); return@DetailScreen }
        if (c == null) { EmptyOrWait(if (s.insight == null) "Reading your band's days…" else "Needs 5 days of your band's heart rate by the minute."); return@DetailScreen }
        SlHeader(trHour(c.peak), "", null, "your heart peaks · lowest at ${trHour(c.low)}", "Worked out on this phone", info)
        // F8, TRENDS-06
        Section("Your heart's 24-hour rhythm") {
            var sel by remember { mutableStateOf<Int?>(null) }
            // the fitted wave itself (the model the peak and low come from), at each hour's middle
            val wave = (0 until 24).map { h -> c.mesor + c.amp * cos(2 * PI / 24 * (h + 0.5 - c.peak)) }
            val cd = ChartData(
                ChartKind.LINE, c.profile, (0 until 24).map { "${Fmt.clock(it * 60)}–${Fmt.clock(it * 60 + 59)}" },
                listOf(0 to "00:00", 6 to "06:00", 12 to "12:00", 18 to "18:00"), "bpm", { Fmt.bpm(it) },
                "Average heart rate by hour of the day, last ${c.days} days, with the fitted 24-hour wave dashed. The wave peaks at ${trHour(c.peak)} and is lowest at ${trHour(c.low)}.",
                prev = wave,
            )
            Panel {
                AirChart(cd, sel, { sel = it })
                Spacer(Modifier.height(8.dp))
                Legend(listOf(air.series to "Average each hour", air.seriesPrev to "Fitted wave"), dashedLast = true)
            }
            Spacer(Modifier.height(12.dp))
            ValueRows(listOfNotNull(
                Triple("Peak", "of the fitted wave", trHour(c.peak)),
                Triple("Lowest", "12 hours from the peak", trHour(c.low)),
                Triple("Daily swing", "around ${c.mesor.roundToInt()} bpm", "±${c.amp.roundToInt()} bpm"),
                c.shift?.let { Triple("This week", "the last 7 days against the 23 before", if (it == 0) "no shift" else "${Fmt.dur(abs(it))} ${if (it > 0) "later" else "earlier"}") },
                Triple("Days", "with your band's heart rate by the minute", "${c.days}"),
            ))
        }
    }
}

// ---------------------------------------------------------------- `weekgrid` Week by hour
// Round 5 C-116: the route opens Patterns' Week by hour map (HoursScreen), the one page for it.

// ---------------------------------------------------------------- `compare` Compare two days

@Composable
private fun TrCompareScreen(s: UiState) {
    val ins = s.insight
    val clock = LocalClock.current
    val real = LocalDate.now(clock)
    val today = slToday(s)
    val date = slDateFn()
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val days = remember(ins) { ins?.profiles?.keys?.sorted().orEmpty() }
    var ai by rememberSaveable { mutableIntStateOf(-1) }
    var bi by rememberSaveable { mutableIntStateOf(-1) }
    var aw by rememberSaveable { mutableIntStateOf(0) }
    var bw by rememberSaveable { mutableIntStateOf(1) }
    val info = InfoText(
        what = "Any two days, hour by hour, or any two weeks, day by day.",
        how = "Days: the band's heart rate averaged for each hour and the steps added up through the day. Weeks: Monday to Sunday, each day's steps as MOVE counts them (the phone's added, today so far) against that week's step goal, and the band's resting heart rate.",
        from = "Your band's heart rate and steps; hour by hour is kept for the last ${days.size} days on this phone.",
    )
    DetailScreen("Compare two days", info) {
        needs("compare", s)?.let { NeedsBlock(it); return@DetailScreen }
        if (ins == null || days.size < 2) { EmptyOrWait(if (ins == null) "Reading your band's days…" else "Needs 2 days of your band's heart rate by the minute · ${days.size} so far."); return@DetailScreen }
        // F17
        Segmented(listOf("Two days", "Two weeks"), mode) { mode = it }
        if (mode == 0) {
            val aIdx = if (ai in days.indices) ai else days.lastIndex
            val bIdx = if (bi in days.indices) bi else days.indexOf(days[aIdx].minusDays(7)).takeIf { it >= 0 } ?: (aIdx - 1).coerceAtLeast(0)
            val da = days[aIdx]
            val db = days[bIdx]
            TrStepper("First day (solid)", date(da), if (aIdx > 0) { { ai = aIdx - 1 } } else null, if (aIdx < days.lastIndex) { { ai = aIdx + 1 } } else null)
            TrStepper("Second day (dashed)", date(db), if (bIdx > 0) { { bi = bIdx - 1 } } else null, if (bIdx < days.lastIndex) { { bi = bIdx + 1 } } else null)
            val pa = ins.profiles.getValue(da)
            val pb = ins.profiles.getValue(db)
            fun cut(d: LocalDate) = if (!s.past && d == real) LocalTime.now(clock).hour else 23
            val hours = (0 until 24).map { "${Fmt.clock(it * 60)}–${Fmt.clock(it * 60 + 59)}" }
            val ticks = listOf(0 to "00:00", 6 to "06:00", 12 to "12:00", 18 to "18:00")
            val legend = listOf(air.series to date(da), air.seriesPrev to date(db))
            Section("Heart rate by hour") {
                var sel by remember { mutableStateOf<Int?>(null) }
                Panel {
                    val lo = (pa.hr + pb.hr).filterNotNull().minOrNull()?.let { floor((it - 10) / 10) * 10 }?.coerceAtLeast(0.0)
                    AirChart(ChartData(ChartKind.LINE, pa.hr, hours, ticks, "bpm", { Fmt.bpm(it) },
                        "Heart rate by hour, ${date(da)} solid against ${date(db)} dashed.", prev = pb.hr, yMin = lo), sel, { sel = it })
                    Spacer(Modifier.height(8.dp))
                    Legend(legend, dashedLast = true)
                }
            }
            Section("Steps through the day") {
                var sel by remember { mutableStateOf<Int?>(null) }
                val sa = pa.steps.mapIndexed { h, v -> if (h > cut(da)) null else v.toDouble() }
                val sb = pb.steps.mapIndexed { h, v -> if (h > cut(db)) null else v.toDouble() }
                Panel {
                    AirChart(ChartData(ChartKind.LINE, sa, hours, ticks, "steps so far", { Fmt.count(it) + " steps" },
                        "Steps added up through the day, ${date(da)} ${Fmt.count(pa.total)} against ${date(db)} ${Fmt.count(pb.total)}.", prev = sb, yMin = 0.0), sel, { sel = it })
                    Spacer(Modifier.height(8.dp))
                    Legend(legend, dashedLast = true)
                }
                Spacer(Modifier.height(12.dp))
                val ha = pa.hr.filterNotNull().takeIf { it.isNotEmpty() }?.average()
                val hb = pb.hr.filterNotNull().takeIf { it.isNotEmpty() }?.average()
                ValueRows(listOf(
                    Triple("Steps", "${date(da)} against ${date(db)}", "${Fmt.count(pa.total)} · ${Fmt.count(pb.total)}"),
                    Triple("Average heart rate", "of the hours worn", "${ha?.let { Fmt.bpm(it) } ?: "–"} · ${hb?.let { Fmt.bpm(it) } ?: "–"}"),
                ))
            }
        } else {
            val by = remember(ins) { ins.year.associateBy { it.date } }
            val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val first = ins.year.firstOrNull()?.date ?: today
            val most = ((monday.toEpochDay() - first.toEpochDay()) / 7).toInt().coerceAtLeast(1)
            val wa = aw.coerceIn(0, most)
            val wb = bw.coerceIn(0, most)
            val ma = monday.minusWeeks(wa.toLong())
            val mb = monday.minusWeeks(wb.toLong())
            fun label(m: LocalDate) = "Week of ${date(m)}"
            TrStepper("First week (solid)", label(ma), if (wa < most) { { aw = wa + 1 } } else null, if (wa > 0) { { aw = wa - 1 } } else null)
            TrStepper("Second week (dashed)", label(mb), if (wb < most) { { bw = wb + 1 } } else null, if (wb > 0) { { bw = wb - 1 } } else null)
            val names = (0..6).map { trWeekday(it) }
            val ticks = (0..6).map { it to names[it] }
            fun of(m: LocalDate, f: (DayRec) -> Double?) = (0L..6L).map { k -> m.plusDays(k).let { d -> if (d.isAfter(today)) null else by[d]?.let(f) } }
            val legend = listOf(air.series to date(ma), air.seriesPrev to date(mb))
            Section("Steps each day") {
                var sel by remember { mutableStateOf<Int?>(null) }
                // Round 5 C-116: the steps MOVE counts (the phone's added, today's so far) against each day's own goal
                val zone = LocalClock.current.zone
                val merged = remember(ins, s.phoneDays, s.history) { GoalDays.steps(s, ins.year, if (s.past) null else today, zone) }
                fun stepsOf(m: LocalDate) = (0L..6L).map { k -> m.plusDays(k).let { d -> if (d.isAfter(today)) null else merged[d]?.toDouble() } }
                val sa = stepsOf(ma)
                val sb = stepsOf(mb)
                val goalOf = stepGoalOf(s)
                val goals = (0L..6L).map { goalOf(ma.plusDays(it)) }
                val goal = goals.average().roundToInt()
                val dayNames = (0..6).map { i -> trWeekday(i, TextStyle.FULL) + if (!s.past && ma.plusDays(i.toLong()) == today) ", so far" else "" }
                Panel {
                    AirChart(ChartData(ChartKind.BARS, sa, dayNames, ticks, "steps", { Fmt.count(it) + " steps" },
                        "Steps each day, ${label(ma)} as bars against ${label(mb)} dashed.", prev = sb, goal = goal.toDouble(),
                        goalLabel = if (goals.distinct().size == 1) "Goal ${Fmt.count(goal)}" else "Goal ${Fmt.count(goal)}, that week's average"), sel, { sel = it })
                    Spacer(Modifier.height(8.dp))
                    Legend(legend, dashedLast = true)
                }
                Spacer(Modifier.height(12.dp))
                ValueRows(listOf(
                    Triple("Steps", "both weeks added up", "${Fmt.count(sa.filterNotNull().sum())} · ${Fmt.count(sb.filterNotNull().sum())}"),
                    Triple("Sleep, a night", "average", listOf(ma, mb).joinToString(" · ") { m -> of(m) { r -> r.night?.asleep?.toDouble() }.filterNotNull().takeIf { it.isNotEmpty() }?.average()?.let { Fmt.dur(it.roundToInt()) } ?: "–" }),
                ))
            }
            Section("Resting heart rate each day") {
                var sel by remember { mutableStateOf<Int?>(null) }
                Panel {
                    AirChart(ChartData(ChartKind.LINE, of(ma) { it.rest }, (0..6).map { trWeekday(it, TextStyle.FULL) }, ticks, "bpm", { Fmt.bpm(it) },
                        "Resting heart rate each day, ${label(ma)} solid against ${label(mb)} dashed.", prev = of(mb) { it.rest }), sel, { sel = it })
                    Spacer(Modifier.height(8.dp))
                    Legend(legend, dashedLast = true)
                }
            }
        }
    }
}

/** A day or week picker: earlier and later arrows (hidden at the ends), the label and the shown value. */
@Composable
private fun TrStepper(label: String, text: String, earlier: (() -> Unit)?, later: (() -> Unit)?) {
    RowGroup {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (earlier != null) IconTarget(Icons.Rounded.ChevronLeft, "$label: earlier", onClick = earlier) else Spacer(Modifier.size(48.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
                Note(label)
                T(text, AirType.bodyStrong, align = TextAlign.Center)
            }
            if (later != null) IconTarget(Icons.Rounded.ChevronRight, "$label: later", onClick = later) else Spacer(Modifier.size(48.dp))
        }
    }
}

// ---------------------------------------------------------------- `day` Go to a day

@Composable
private fun TrDayScreen(s: UiState) {
    val a = LocalActs.current
    val real = DayClock.today(LocalClock.current) // round 6 C-149: the day you live, so today opens as today
    val date = slDateFn()
    val ins = s.insight
    val first = s.hist.store.first ?: ins?.year?.firstOrNull()?.date ?: real
    var month by rememberSaveable { mutableStateOf(YearMonth.from(s.hist.viewDay ?: real)) }
    fun open(d: LocalDate) = a.hist(HistCmd.ViewDay(if (d == real) null else d))
    val info = InfoText(
        what = "Any day kept on this phone, shown as it stood that evening: every tab, every number.",
        how = "Air Live keeps one line a day and, for recent days, your band's minutes; the scores are worked out again with that day's data only. Kept since ${date(first)}.",
        from = "Your band's days, kept on this phone.",
        good = "While a past day is open, a bar under the top says so; Back to today returns.",
    )
    DetailScreen("Go to a day", info) {
        needs("day", s)?.let { NeedsBlock(it); return@DetailScreen }
        // F35
        Section("Calendar") {
            Panel {
                TrMonth(
                    month, { month = it }, YearMonth.from(first), YearMonth.from(real), real,
                    enabled = { d -> !d.isBefore(first) && !d.isAfter(real) }, filled = { false }, selected = s.hist.viewDay ?: real,
                    talk = { d -> date(d) + if (d.isBefore(first) || d.isAfter(real)) ", not kept" else "" },
                ) { open(it) }
            }
            Spacer(Modifier.height(8.dp))
            Note("Tap a day to see the whole app as it stood that evening. Kept since ${date(first)}.")
        }
        // 4.13 V5: the day shown on every lane
        EveryLaneDaySection(s)
        // 4.6 W2: mark a day as sick, injured, travel, festival or band off
        DayTagSection(s)
        // 4.7 N6: mark a change in your life on this day
        MarkChangeSection(s)
        // 4.13 V7: a note on the day shown
        DayNoteSection(s)
        // 4.11 Y7: add a session afterwards, or correct a night's times, on the day shown
        AddSessionSection(s)
        // YOU-16
        Section("On this day") {
            val o = ins?.onThisDay
            fun line(r: DayRec): String = listOfNotNull(
                date(r.date), r.night?.let { "sleep ${Fmt.dur(it.asleep)}" }, r.steps?.let { "${Fmt.count(it)} steps" }, r.rest?.let { "resting ${Fmt.bpm(it)}" },
            ).joinToString(" · ")
            RowGroup {
                listOf("A month ago" to o?.month, "A year ago" to o?.year).forEachIndexed { i, (t, r) ->
                    if (i > 0) Divider()
                    if (r != null) ListRow(t, line(r), Icons.Rounded.CalendarMonth, chevron = true) { open(r.date) }
                    else ListRow(t, "not kept: Air Live keeps days from ${date(first)}", Icons.Rounded.CalendarMonth)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- `big` Big numbers

@Composable
private fun TrBigScreen(s: UiState) {
    val date = slDateFn()
    val today = slToday(s)
    val ins = s.insight
    val y = ins?.let { trYear(it, today) }
    val b = ins?.big
    val info = InfoText(
        what = "Your year and your month in big numbers.",
        how = "Distance = the band's distance added up; a marathon is 42.195 km. Climbed = the band's metres up; a tall tower is about 300 m. Heartbeats = counted from your heart rate by the minute." +
            (y?.let { " ${today.year} so far: ${Fmt.num(it.km, 1)} km = ${Fmt.num(it.km / TR_MARATHON, 1)} marathons, ${Fmt.count(it.climb)} m climbed = ${Fmt.num(it.climb / TR_TOWER, 1)} towers." } ?: ""),
        from = "Your band's days; added up by Air Live on this phone.",
    )
    DetailScreen("Big numbers", info) {
        needs("big", s)?.let { NeedsBlock(it); return@DetailScreen }
        if (y == null || y.days == 0) { EmptyOrWait(if (ins == null) "Reading your band's days…" else "Fills in as your band's distance syncs."); return@DetailScreen }
        SlHeader(Fmt.num(y.km, 1), "km", null, "on foot in ${today.year}, from ${y.days} days", "Added up on this phone", info)
        // F20, YOU-15
        Section("Marathons and towers") {
            ValueRows(listOf(
                Triple("Marathons", "42.195 km each", Fmt.num(y.km / TR_MARATHON, 1)),
                Triple("Climbed", "metres up", "${Fmt.count(y.climb)} m"),
                Triple("Tall towers", "about 300 m each", Fmt.num(y.climb / TR_TOWER, 1)),
                Triple("Steps", "in ${today.year}", Fmt.count(y.steps)),
            ))
            Spacer(Modifier.height(12.dp))
            var sel by remember { mutableStateOf<Int?>(null) }
            val months = (1..today.monthValue).map { YearMonth.of(today.year, it) }
            val km = months.map { m -> ins.year.filter { YearMonth.from(it.date) == m && !it.date.isAfter(today) }.mapNotNull { it.distM }.takeIf { it.isNotEmpty() }?.sum()?.div(1000) }
            val names = months.map { it.month.getDisplayName(TextStyle.SHORT, Locale.UK).take(3) }
            Panel {
                AirChart(ChartData(
                    ChartKind.BARS, km, months.map { "${it.month.getDisplayName(TextStyle.FULL, Locale.UK)} ${it.year}" },
                    names.indices.filter { months.size <= 6 || it % 2 == 0 }.map { it to names[it] }, "km", { Fmt.num(it, 1) + " km" },
                    "Kilometres on foot each month of ${today.year}. Most in ${km.indices.filter { km[it] != null }.maxByOrNull { km[it]!! }?.let { names[it] } ?: "none"}.",
                ), sel, { sel = it })
            }
        }
        if (b != null) Section("This month") {
            ValueRows(listOf(
                Triple("Distance", "${b.month.month.getDisplayName(TextStyle.FULL, Locale.UK)} so far", "${Fmt.num(b.monthKm, 1)} km"),
                Triple("Climbed", null, "${Fmt.count(b.climbM)} m"),
                Triple("Steps", null, Fmt.count(b.monthSteps)),
            ))
        }
        Section("Heartbeats") {
            ValueRows(listOfNotNull(
                b?.let { Triple("Last 7 days", "from your heart rate by the minute", Fmt.count(it.weekBeats)) },
                ins.beatsToday?.let { Triple("Today so far", null, Fmt.count(it)) },
                ins.beatsSince?.let { Triple("Since you started Air Live", ins.since?.let { d -> "since ${date(d)}" }, Fmt.count(it)) },
            ).ifEmpty { listOf(Triple("Heartbeats", "need your band's heart rate by the minute", "–")) })
        }
    }
}
