package app.small.airlive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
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
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

// ---------------------------------------------------------------- what every screen reads (a past day or today)

/** The band's day the screens show: the past day's while one is open (M6), else today's. */
val UiState.day: BandDay? get() = hist.past?.day ?: history
/** The insights as they stood: the past day's evening while one is open, else now's. */
val UiState.insight: Ins? get() = hist.past?.ins ?: ins
/** A past day is open: live cards and live sections hide, forecasts hide. */
val UiState.past: Boolean get() = hist.past != null

// ---------------------------------------------------------------- one number, its value and unit (DESIGN.md 2)

/** A number's value and unit as the app writes it ("6 h 27 m" + "", "58" + "bpm", "9,284" + "steps"). */
fun numText(def: SeriesDef, v: Double): Pair<String, String> = when (def.key) {
    "sleep", "wear" -> Fmt.dur((v * 60).roundToInt()) to ""
    "deep", "rem", "debt" -> Fmt.dur(v.roundToInt()) to ""
    "skin" -> Fmt.change(v, 1) to "°C"
    "load" -> String.format(java.util.Locale.US, "%.2f×", v) to ""
    "distance" -> String.format(java.util.Locale.US, "%.1f", v) to "km"
    else -> (if (def.dec == 0) Fmt.count(v) else Fmt.num(v, def.dec)) to def.unit
}

fun numLine(def: SeriesDef, v: Double): String = numText(def, v).let { (a, b) -> if (b.isEmpty()) a else "$a $b" }

/** Counts draw as bars, body numbers and scores as a line (DESIGN.md 4.6). */
fun barsFor(def: SeriesDef) = def.fam == Fam.MOVE || def.key in setOf("sleep", "deep", "rem", "stress", "wear")

/**
 * The (i) for a number: what it is, how (with today's numbers), where it comes from. [soFar] = today's value is still
 * adding up (6.0, C-55): it is named "so far" and not set against your usual whole day.
 */
fun numberInfo(def: SeriesDef, today: Double?, usual: Pair<Double, Double>?, parts: List<Part>? = null, soFar: Boolean = false): InfoText {
    val now = buildString {
        if (today != null) append(if (soFar) " Today so far: ${numLine(def, today)}" else " Today: ${numLine(def, today)}")
        if (today != null && usual != null && !soFar) append(", your usual ${Fmt.range(usual.first, usual.second, def.dec)}${if (def.unit.isNotEmpty() && def.key !in setOf("sleep", "wear", "deep", "rem", "debt")) " " + def.unit else ""}")
        if (today != null) append(".")
        parts?.let { p -> if (p.isNotEmpty()) append(" " + p.joinToString("; ") { "${it.name} ${it.points} of ${it.max} (${it.text})" } + ".") }
    }
    val score = def.ofDay == null
    return InfoText(
        what = def.name + when {
            def.key in setOf("readiness", "sleepScore", "stressScore") -> ", a score out of 100 for each day."
            score -> ", worked out for each day."
            else -> ", one number a day."
        },
        how = def.how.replaceFirstChar { it.uppercase() } + ". \"Your usual\" is the middle half of your 30 days before." + now,
        from = if (score) "Worked out by Air Live on this phone, from your band's days." else "Your band, through Health Connect. Air Live does not change it.",
        good = if (def.key == "weight") "Not measured by the band: weigh-ins you log." else null,
    )
}

// ---------------------------------------------------------------- the pattern (DESIGN.md 4.6)

/** The slot a number's chart opens on (the demo clip's scrub); null = the newest day. */
val LocalPick = androidx.compose.runtime.staticCompositionLocalOf<Int?> { null }

val RANGE_WORDS = listOf("7 days", "30 days", "90 days", "1 year", "All")
private val RANGE_DAYS = listOf(7, 30, 90)

/**
 * The history of one number: header, range chips, chart (scrub moves the header), compare, summary rows, every year,
 * open this day. [above] = the screen's own sections before the history (readiness parts, HRV status); [below] after it.
 * [titled] = [above] ends in its own "History" label (HEART's Ready for today, HRV, Stress): the loading blocks then take
 * no title of their own (round 7 P-115: "History" showed twice until the data landed, then one popped away).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NumberDetail(
    key: String,
    s: UiState,
    title: String? = null,
    above: @Composable ColumnScope.() -> Unit = {},
    below: @Composable ColumnScope.() -> Unit = {},
    titled: Boolean = false,
) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val def = Metrics.byKey.getValue(key)
    LaunchedEffect(key) { if (s.hist.open != key) a.hist(HistCmd.Open(key)) }
    // round 5 C-102: a weigh-in typed on the Weight page joins its history at once (HistOverlay), not on the next open
    val typed = if (key == "weight") s.burn.ins?.weight?.weighs?.size else null
    var seenTyped by remember(key) { mutableStateOf(typed) }
    LaunchedEffect(typed) { if (typed != seenTyped) { seenTyped = typed; a.hist(HistCmd.Open(key)) } }
    val data = s.hist.data?.takeIf { s.hist.open == key && it.def.key == key }
    var range by rememberSaveable(key) { mutableIntStateOf(1) }
    val pick0 = LocalPick.current
    var picked by rememberSaveable(key) { mutableIntStateOf(pick0 ?: -1) }
    var compare by rememberSaveable(key) { mutableIntStateOf(0) }

    val lastIdx = data?.let { d -> (d.size - 1 downTo 0).firstOrNull { !d.values[it].isNaN() } }
    val focusDay = s.hist.viewDay ?: data?.let { d -> lastIdx?.let { d.dateAt(it) } }
    val usualAtEnd = data?.let { d -> lastIdx?.let { d.usual(it) } }
    // 6.0 (C-55): a number that adds up through the day is still growing today: "so far", never judged against whole days,
    // never in the average, best, hardest, highest or lowest
    val openDay = Week7.openDay(key, DayClock.today(LocalClock.current), pastView = false)
    val lastOpen = openDay != null && data != null && lastIdx != null && data.dateAt(lastIdx) == openDay
    val headInfo = numberInfo(def, lastIdx?.let { data.values[it] }, usualAtEnd, s.hist.inputs?.second, soFar = lastOpen)

    DetailScreen(title ?: def.name, headInfo) {
        above()
        if (data == null) {
            val blocks: @Composable ColumnScope.() -> Unit = { Skeleton(160.dp, 56.dp); Spacer(Modifier.height(12.dp)); Skeleton(280.dp, 200.dp) }
            if (titled) Column(Modifier.fillMaxWidth(), content = blocks)
            else Section(if (def.ofDay == null) "History" else "Every day", content = blocks)
            below()
            return@DetailScreen
        }
        if (lastIdx == null) {
            EmptyBlock(
                when {
                    def.ofDay == null -> "Needs 7 days of your band's data before this is worked out."
                    // round 5 C-102: the band never weighs; weigh-ins are typed here or logged in Google Health
                    key == "weight" -> "No weigh-ins yet. Add one on the Weight page, or log one in Google Health."
                    else -> "No ${def.name.lowercase()} from your band yet. Wear it and it fills in here."
                },
            )
            below()
            return@DetailScreen
        }
        val endIdx = focusDay?.let { data.indexOf(it) }?.coerceIn(0, data.size - 1) ?: lastIdx
        // round 5 C-70: the app's day (by the day's end), so the open day is "Today", never "Yesterday" before a 04:00 end
        val today = DayClock.today(LocalClock.current)
        val view = remember(data, range, endIdx, compare, today, shownStepGoal(s), openDay) { buildView(data, range, endIdx, compare, s.hist.weeks, s.hist.months, today, shownStepGoal(s), openDay) }
        val sel = if (picked in view.chart.values.indices) picked else view.chart.values.lastIndex
        val selDate = view.dates.getOrNull(sel)
        val selValue = view.chart.values.getOrNull(sel)
        val selOpen = view.days && sel == view.open
        val selUsual = if (view.days && !selOpen) selDate?.let { data.usual(data.indexOf(it)) } else null

        // 1. header
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selValue != null) numText(def, selValue).let { (v, u) -> ValueUnit(v, u, AirType.numXL, Modifier.weight(1f)) }
                else T("–", AirType.numXL, Modifier.weight(1f), air.text2)
                // round 8 P-126: readiness's own pill (the call on the call's day, else above / below usual), every other
                // number as before
                if (selValue != null && selUsual != null) {
                    val (tone, word) = if (key == "readiness") s.insight.let { ins -> ReadyWords.historyPill(selDate, selValue, selUsual.first, selUsual.second, YourUsual.step(def.dec), ins?.readiness, ins?.offDay != null, ins?.advice) }
                    else toneOf(selValue, selUsual.first, selUsual.second, def.up, YourUsual.step(def.dec)) to toneWord(selValue, selUsual.first, selUsual.second, def.up, YourUsual.step(def.dec))
                    StatusPill(tone, word) // 5.2 row 16 (C-48 a): as the line below writes it
                }
            }
            Spacer(Modifier.height(4.dp))
            val when_ = view.chart.labels.getOrElse(sel) { "" }
            val vs = when {
                selValue == null -> "no reading"
                selOpen -> "the day is not over, so it is not set against your usual day"
                selUsual != null -> Fmt.vsUsual(selValue, selUsual.first, selUsual.second, if (def.key in setOf("sleep", "wear", "deep", "rem", "debt", "load")) "" else def.unit, def.dec)
                !view.days -> "average"
                else -> "not enough days yet for your usual"
            }
            T("$when_ · $vs", AirType.body, color = air.text2)
            if (def.ofDay == null) WorkedOut(headInfo) else Note(HistOverlay.words(key, s) ?: "From your band")
            // 4.6 W10 source tag, W9 method version, W6 what it stands on
            HistoryTrust(def, s)
        }
        // 2. range chips
        ChoiceChips(RANGE_WORDS, range) { range = it; picked = -1 }
        // 3. chart
        // 4.13 V7: your day notes as dots on the chart
        val noted = view.chart.copy(notes = noteSlots(view.dates, view.days, s))
        Panel { AirChart(noted, sel, { picked = it; if (def.ofDay == null && view.days) view.dates.getOrNull(it)?.let { d -> a.hist(HistCmd.Scrub(d)) } }) }
        // 4. compare
        if (view.days) {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Chip("The period before", compare == 1) { compare = if (compare == 1) 0 else 1 }; Chip("A year earlier", compare == 2) { compare = if (compare == 2) 0 else 2 } }
                if (compare != 0) {
                    Legend(listOf(air.series to RANGE_WORDS[range], air.seriesPrev to if (compare == 1) "The period before" else "A year earlier"), dashedLast = true)
                    Spacer(Modifier.height(4.dp))
                    // the open day (today so far) on neither side: whole days against whole days
                    T(compareLine(def, view.chart.values.mapIndexed { i, v -> v.takeIf { i != view.open } }, view.chart.prev?.mapIndexed { i, v -> v.takeIf { i != view.open } }, compare), AirType.body, color = air.text2)
                }
            }
        }
        // 5. summary rows: finished days only (6.0, C-55: today so far is not a whole day)
        val stat = view.statIdx()
        if (stat.isNotEmpty()) {
            val vals = view.chart.values
            val rows = ArrayList<Triple<String, String?, String>>()
            rows += Triple(if (view.days) (if (view.open != null) "Average of finished days" else "Average") else "Average of the ${if (range == 3) "weeks" else "months"}", null, numLine(def, stat.map { vals[it]!! }.average()))
            if (def.up != null) {
                val best = if (def.up) stat.maxByOrNull { vals[it]!! } else stat.minByOrNull { vals[it]!! }
                val worst = if (def.up) stat.minByOrNull { vals[it]!! } else stat.maxByOrNull { vals[it]!! }
                // round 5 P-83: named by the value, never "Hardest" (a resting rate's high morning is not a hard day)
                val (bestW, worstW) = if (def.up) "Highest" to "Lowest" else "Lowest" to "Highest"
                best?.let { rows += Triple(if (view.days) "$bestW day" else bestW, view.chart.labels[it], numLine(def, vals[it]!!)) }
                worst?.let { rows += Triple(if (view.days) "$worstW day" else worstW, view.chart.labels[it], numLine(def, vals[it]!!)) }
            } else {
                val hi = stat.maxBy { vals[it]!! }; val lo = stat.minBy { vals[it]!! }
                rows += Triple("Highest", view.chart.labels[hi], numLine(def, vals[hi]!!))
                rows += Triple("Lowest", view.chart.labels[lo], numLine(def, vals[lo]!!))
            }
            ValueRows(rows)
        }
        // 4.13 V3: where the day shown ranks among your days
        val rankDays = remember(data) { HashMap<LocalDate, Double>().also { m -> for (i in 0 until data.size) if (!data.values[i].isNaN()) m[data.dateAt(i)] = data.values[i] } }
        WhereTodayRanks(def.name, def.up, { numLine(def, it) }, rankDays, if (view.days) selDate else data.dateAt(lastIdx), s, growing = key in Metrics.GROWS)
        // 4.6 W2: tagged days (sick, injured, travel, festival, band off) left out of the usual range
        HistoryTags(def, s)
        // 4.1b: Explain this number (only when AI insights are on)
        AiExplainBlock(key, s)
        // 6. every year, 7. open this day
        RowGroup {
            ListRow("Every year", "One square a day, tap a day to open it", Icons.Rounded.CalendarMonth, chevron = true) { nav.open("years:$key") }
        }
        if (view.days && selDate != null) OutlinedButton("Open ${Fmt.date(selDate)}", modifier = Modifier.fillMaxWidth()) { a.hist(HistCmd.ViewDay(selDate)) }
        // 4.13 V7: a note on the day shown
        if (view.days && selDate != null) HistoryNoteRow(selDate, s)
        // 8. the screen's own sections
        below()
    }
}

/**
 * What one range of a number draws. [days] false = weeks or months merged into range bars. [open] = the index of the day
 * still adding up (today for steps, distance, kcal ...; 6.0 C-55): drawn and labelled "so far", left out of every
 * average, best, hardest, highest and lowest.
 */
class NumView(val chart: ChartData, val dates: List<LocalDate>, val days: Boolean, val open: Int? = null) {
    /** The indices the summary counts: a value, and not the open day. */
    fun statIdx(): List<Int> = chart.values.indices.filter { chart.values[it] != null && it != open }
}

fun buildView(data: SeriesData, range: Int, endIdx: Int, compare: Int, weeks: List<Bucket>, months: List<Bucket>, today: LocalDate = LocalDate.now(), stepGoal: Int = 10_000, openDay: LocalDate? = null): NumView {
    val def = data.def
    val fmt: (Double) -> String = { numLine(def, it) }
    if (range < 3) {
        val n = RANGE_DAYS[range]
        val from = endIdx - n + 1
        val idx = (from..endIdx).toList()
        val dates = idx.map { data.dateAt(it) }
        val values = idx.map { i -> data.values.getOrNull(i)?.takeIf { !it.isNaN() } }
        val prev = when (compare) {
            1 -> idx.map { i -> data.values.getOrNull(i - n)?.takeIf { !it.isNaN() } }
            2 -> idx.map { i -> data.at(data.dateAt(i).minusYears(1)) }
            else -> null
        }
        val usual = data.usual(endIdx)
        val open = openDay?.let { o -> dates.indexOf(o).takeIf { it >= 0 } }
        // the finished days only: today so far is no best and no hardest day
        val present = values.indices.filter { values[it] != null && it != open }
        val marks = if (def.up == null || present.size < 3) emptyList() else {
            val hi = present.maxBy { values[it]!! }; val lo = present.minBy { values[it]!! }
            listOf(hi to "Highest", lo to "Lowest") // round 5 P-83
        }
        val summary = buildString {
            append("${def.name}, last $n days.")
            if (present.isNotEmpty()) {
                val lo = present.minBy { values[it]!! }; val hi = present.maxBy { values[it]!! }
                append(" Lowest ${fmt(values[lo]!!)} on ${Fmt.date(dates[lo], today)}, highest ${fmt(values[hi]!!)} on ${Fmt.date(dates[hi], today)}, average ${fmt(present.map { values[it]!! }.average())}" +
                    (if (open != null) " over the finished days" else "") + ".")
            }
            open?.let { o -> values[o]?.let { append(" ${Fmt.date(dates[o], today)} so far ${fmt(it)}.") } }
            usual?.let { append(" Usual range ${Fmt.num(it.first, def.dec)} to ${Fmt.num(it.second, def.dec)}.") }
        }
        val goal = if (def.key == "steps") stepGoal.toDouble() else null
        val labels = dates.mapIndexed { i, d -> Fmt.date(d, today) + if (i == open) " so far" else "" }
        return NumView(ChartData(
            kind = if (barsFor(def)) ChartKind.BARS else ChartKind.LINE,
            values = values, labels = labels, ticks = dayTicks(dates, today), unit = unitWord(def), fmt = fmt,
            summary = summary, usual = if (barsFor(def)) null else usual,
            usualLabel = usual?.let { "Your usual ${Fmt.range(it.first, it.second, def.dec)}" }?.takeIf { !barsFor(def) },
            prev = prev, goal = goal, goalLabel = goal?.let { "Goal ${Fmt.count(it)}" }, marks = marks,
        ), dates, true, open)
    }
    val buckets = (if (range == 3) weeks.filter { ChronoUnit.DAYS.between(it.start, data.dateAt(endIdx)) < 365 } else months)
    val dates = buckets.map { it.start }
    val labels = buckets.map { if (range == 3) "Week of ${Fmt.date(it.start, today)}" else it.start.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK).take(3) + " ${it.start.year}" }
    val ticks = if (buckets.isEmpty()) emptyList() else {
        val step = maxOf(1, (buckets.size + 4) / 5)
        (buckets.size - 1 downTo 0 step step).map { i -> i to (if (range == 4) "${buckets[i].start.year}" else Fmt.dayMonth(buckets[i].start)) }.reversed()
    }
    val summary = "${def.name}, ${if (range == 3) "the last year by week" else "everything by month"}." +
        (buckets.maxByOrNull { it.mean }?.let { " Highest ${fmt(it.mean)} in ${labels[buckets.indexOf(it)]}." } ?: "") +
        (buckets.minByOrNull { it.mean }?.let { " Lowest ${fmt(it.mean)} in ${labels[buckets.indexOf(it)]}." } ?: "")
    return NumView(ChartData(
        kind = ChartKind.RANGE, values = buckets.map { it.mean }, lows = buckets.map { it.lo }, highs = buckets.map { it.hi },
        labels = labels, ticks = ticks, unit = unitWord(def), fmt = fmt, summary = summary,
    ), dates, false)
}

/** The word above the y axis. */
fun unitWord(def: SeriesDef) = when (def.key) {
    "sleep", "wear" -> "hours"
    "deep", "rem", "debt", "stress" -> "minutes"
    "skin" -> "°C against usual"
    "load" -> "× your usual week"
    "readiness", "sleepScore", "stressScore", "strain" -> "score"
    else -> def.unit
}

/** "On average 1 bpm lower than a year earlier: better". */
fun compareLine(def: SeriesDef, now: List<Double?>, prev: List<Double?>?, mode: Int): String {
    val a = now.filterNotNull(); val b = prev?.filterNotNull().orEmpty()
    val what = if (mode == 1) "the period before" else "a year earlier"
    if (a.isEmpty() || b.isEmpty()) return "No days to compare with $what."
    val diff = a.average() - b.average()
    val step = if (def.dec == 0) 0.5 else 0.05
    if (abs(diff) < step) return "On average the same as $what."
    val size = numText(def, abs(diff)).let { (v, u) -> if (u.isEmpty()) v else "$v $u" }
    val word = if (diff > 0) "higher" else "lower"
    val verdict = def.up?.let { if ((diff > 0) == it) ": better" else ": worse" } ?: ""
    return "On average $size $word than $what$verdict."
}

/** Every year of a number as a grid; a tap opens that day (M5, M6). */
@Composable
fun YearsScreen(key: String, s: UiState) {
    val a = LocalActs.current
    val def = Metrics.byKey.getValue(key)
    LaunchedEffect(key) { if (s.hist.open != key) a.hist(HistCmd.Open(key)) }
    val data = s.hist.data?.takeIf { s.hist.open == key && it.def.key == key }
    DetailScreen("${def.name}, every year", null) {
        if (data == null) { Skeleton(280.dp, 120.dp); return@DetailScreen }
        val years = (data.dateAt(data.size - 1).year downTo data.first.year).toList()
        Note("Each square is a day, darker = higher. Tap a day to see the whole app as it stood.")
        for (y in years) Section("$y") {
            Panel { YearGrid(y, { d -> data.at(d) }, { d -> a.hist(HistCmd.ViewDay(d)) }, def.name) }
        }
    }
}
