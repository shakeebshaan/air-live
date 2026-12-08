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

/** The (i) for a number: what it is, how (with today's numbers), where it comes from. */
fun numberInfo(def: SeriesDef, today: Double?, usual: Pair<Double, Double>?, parts: List<Part>? = null): InfoText {
    val now = buildString {
        if (today != null) append(" Today: ${numLine(def, today)}")
        if (today != null && usual != null) append(", your usual ${Fmt.range(usual.first, usual.second, def.dec)}${if (def.unit.isNotEmpty() && def.key !in setOf("sleep", "wear", "deep", "rem", "debt")) " " + def.unit else ""}")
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
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NumberDetail(
    key: String,
    s: UiState,
    title: String? = null,
    above: @Composable ColumnScope.() -> Unit = {},
    below: @Composable ColumnScope.() -> Unit = {},
) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val def = Metrics.byKey.getValue(key)
    LaunchedEffect(key) { if (s.hist.open != key) a.hist(HistCmd.Open(key)) }
    val data = s.hist.data?.takeIf { s.hist.open == key && it.def.key == key }
    var range by rememberSaveable(key) { mutableIntStateOf(1) }
    val pick0 = LocalPick.current
    var picked by rememberSaveable(key) { mutableIntStateOf(pick0 ?: -1) }
    var compare by rememberSaveable(key) { mutableIntStateOf(0) }

    val lastIdx = data?.let { d -> (d.size - 1 downTo 0).firstOrNull { !d.values[it].isNaN() } }
    val focusDay = s.hist.viewDay ?: data?.let { d -> lastIdx?.let { d.dateAt(it) } }
    val usualAtEnd = data?.let { d -> lastIdx?.let { d.usual(it) } }
    val headInfo = numberInfo(def, lastIdx?.let { data.values[it] }, usualAtEnd, s.hist.inputs?.second)

    DetailScreen(title ?: def.name, headInfo) {
        above()
        if (data == null) {
            Section(if (def.ofDay == null) "History" else "Every day") {
                Skeleton(160.dp, 56.dp); Spacer(Modifier.height(12.dp)); Skeleton(280.dp, 200.dp)
            }
            below()
            return@DetailScreen
        }
        if (lastIdx == null) {
            EmptyBlock(if (def.ofDay == null) "Needs 7 days of your band's data before this is worked out." else "No ${def.name.lowercase()} from your band yet. Wear it and it fills in here.")
            below()
            return@DetailScreen
        }
        val endIdx = focusDay?.let { data.indexOf(it) }?.coerceIn(0, data.size - 1) ?: lastIdx
        val today = LocalDate.now(LocalClock.current)
        val view = remember(data, range, endIdx, compare, today) { buildView(data, range, endIdx, compare, s.hist.weeks, s.hist.months, today) }
        val sel = if (picked in view.chart.values.indices) picked else view.chart.values.lastIndex
        val selDate = view.dates.getOrNull(sel)
        val selValue = view.chart.values.getOrNull(sel)
        val selUsual = if (view.days) selDate?.let { data.usual(data.indexOf(it)) } else null

        // 1. header
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selValue != null) numText(def, selValue).let { (v, u) -> ValueUnit(v, u, AirType.numXL, Modifier.weight(1f)) }
                else T("–", AirType.numXL, Modifier.weight(1f), air.text2)
                if (selValue != null && selUsual != null) StatusPill(toneOf(selValue, selUsual.first, selUsual.second, def.up), toneWord(selValue, selUsual.first, selUsual.second, def.up))
            }
            Spacer(Modifier.height(4.dp))
            val when_ = view.chart.labels.getOrElse(sel) { "" }
            val vs = when {
                selValue == null -> "no reading"
                selUsual != null -> Fmt.vsUsual(selValue, selUsual.first, selUsual.second, if (def.key in setOf("sleep", "wear", "deep", "rem", "debt", "load")) "" else def.unit, def.dec)
                !view.days -> "average"
                else -> "not enough days yet for your usual"
            }
            T("$when_ · $vs", AirType.body, color = air.text2)
            if (def.ofDay == null) WorkedOut(headInfo) else Note("From your band")
        }
        // 2. range chips
        ChoiceChips(RANGE_WORDS, range) { range = it; picked = -1 }
        // 3. chart
        Panel { AirChart(view.chart, sel, { picked = it; if (def.ofDay == null && view.days) view.dates.getOrNull(it)?.let { d -> a.hist(HistCmd.Scrub(d)) } }) }
        // 4. compare
        if (view.days) {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Chip("The period before", compare == 1) { compare = if (compare == 1) 0 else 1 }; Chip("A year earlier", compare == 2) { compare = if (compare == 2) 0 else 2 } }
                if (compare != 0) {
                    Legend(listOf(air.series to RANGE_WORDS[range], air.seriesPrev to if (compare == 1) "The period before" else "A year earlier"), dashedLast = true)
                    Spacer(Modifier.height(4.dp))
                    T(compareLine(def, view.chart.values, view.chart.prev, compare), AirType.body, color = air.text2)
                }
            }
        }
        // 5. summary rows
        val shown = view.chart.values.filterNotNull()
        if (shown.isNotEmpty()) {
            val rows = ArrayList<Triple<String, String?, String>>()
            rows += Triple(if (view.days) "Average" else "Average of the ${if (range == 3) "weeks" else "months"}", null, numLine(def, shown.average()))
            if (def.up != null) {
                val best = view.chart.values.indices.filter { view.chart.values[it] != null }.let { ix -> if (def.up) ix.maxByOrNull { view.chart.values[it]!! } else ix.minByOrNull { view.chart.values[it]!! } }
                val worst = view.chart.values.indices.filter { view.chart.values[it] != null }.let { ix -> if (def.up) ix.minByOrNull { view.chart.values[it]!! } else ix.maxByOrNull { view.chart.values[it]!! } }
                best?.let { rows += Triple(if (view.days) "Best day" else "Best", view.chart.labels[it], numLine(def, view.chart.values[it]!!)) }
                worst?.let { rows += Triple(if (view.days) "Hardest day" else "Hardest", view.chart.labels[it], numLine(def, view.chart.values[it]!!)) }
            } else {
                rows += Triple("Highest", view.chart.labels[view.chart.values.indices.filter { view.chart.values[it] != null }.maxBy { view.chart.values[it]!! }], numLine(def, shown.max()))
                rows += Triple("Lowest", view.chart.labels[view.chart.values.indices.filter { view.chart.values[it] != null }.minBy { view.chart.values[it]!! }], numLine(def, shown.min()))
            }
            ValueRows(rows)
        }
        // 6. every year, 7. open this day
        RowGroup {
            ListRow("Every year", "One square a day, tap a day to open it", Icons.Rounded.CalendarMonth, chevron = true) { nav.open("years:$key") }
        }
        if (view.days && selDate != null) OutlinedButton("Open ${Fmt.date(selDate)}", modifier = Modifier.fillMaxWidth()) { a.hist(HistCmd.ViewDay(selDate)) }
        // 8. the screen's own sections
        below()
    }
}

/** What one range of a number draws. [days] false = weeks or months merged into range bars. */
class NumView(val chart: ChartData, val dates: List<LocalDate>, val days: Boolean)

fun buildView(data: SeriesData, range: Int, endIdx: Int, compare: Int, weeks: List<Bucket>, months: List<Bucket>, today: LocalDate = LocalDate.now()): NumView {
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
        val present = values.indices.filter { values[it] != null }
        val marks = if (def.up == null || present.size < 3) emptyList() else {
            val hi = present.maxBy { values[it]!! }; val lo = present.minBy { values[it]!! }
            listOf((if (def.up) hi else lo) to "Best", (if (def.up) lo else hi) to "Hardest")
        }
        val summary = buildString {
            append("${def.name}, last $n days.")
            if (present.isNotEmpty()) {
                val lo = present.minBy { values[it]!! }; val hi = present.maxBy { values[it]!! }
                append(" Lowest ${fmt(values[lo]!!)} on ${Fmt.date(dates[lo], today)}, highest ${fmt(values[hi]!!)} on ${Fmt.date(dates[hi], today)}, average ${fmt(present.map { values[it]!! }.average())}.")
            }
            usual?.let { append(" Usual range ${Fmt.num(it.first, def.dec)} to ${Fmt.num(it.second, def.dec)}.") }
        }
        val goal = if (def.key == "steps") 10_000.0 else null
        return NumView(ChartData(
            kind = if (barsFor(def)) ChartKind.BARS else ChartKind.LINE,
            values = values, labels = dates.map { Fmt.date(it, today) }, ticks = dayTicks(dates, today), unit = unitWord(def), fmt = fmt,
            summary = summary, usual = if (barsFor(def)) null else usual,
            usualLabel = usual?.let { "Your usual ${Fmt.range(it.first, it.second, def.dec)}" }?.takeIf { !barsFor(def) },
            prev = prev, goal = goal, goalLabel = goal?.let { "Goal ${Fmt.count(it)}" }, marks = marks,
        ), dates, true)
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
