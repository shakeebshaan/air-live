package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.14b fork D: the pattern screens. Trends card "Patterns in your days" (X17's top three) opens "x414b:pattern": every
 * pattern that passed the chance check and the way into X18 "pattern/hours" (weekday by hour map), X19 "pattern/best" (best-day
 * recipe), X20 "pattern/slumps" (slump finder) and X21 "pattern/seasons". CLEAR look, the kit's own pieces; every number says
 * the days behind it; two things side by side always say "a link, not a cause".
 */

private const val R_MAIN = "pattern"
private const val R_HOURS = "pattern/hours"
private const val R_BEST = "pattern/best"
private const val R_SLUMPS = "pattern/slumps"
private const val R_SEASONS = "pattern/seasons"

private const val NOT_A_CAUSE = "A link, not a cause: other things happen on those days too, and a pattern can fade as your weeks change."

private fun dateSpan(a: LocalDate, b: LocalDate, today: LocalDate): String = "${Fmt.date(a, today)} to ${Fmt.date(b, today)}"

// ---------------------------------------------------------------- Trends card

/** Trends tab, after the 4.13 cards: X17 pattern cards (the top three) and the way into X18-X21. */
@Composable
fun PatternsTrendsCard(s: UiState) {
    val u = s.out.patterns
    if (!u.ready) return
    val nav = LocalNav.current
    val f = u.found
    val state = when {
        f == null -> CardState.Loading
        f.tested == 0 -> CardState.Empty("Needs ${Patterns.MIN_N} of each weekday in your last ${Patterns.WEEKS} weeks of band days · ${f.days} days so far")
        else -> CardState.Normal
    }
    val top = f?.shown.orEmpty().take(3)
    SummaryCard(
        Icons.Rounded.Insights, "Patterns in your days", f?.let { "${it.shown.size}" },
        unit = if (f?.shown?.size == 1) "pattern found" else "patterns found",
        line = when {
            f == null -> null
            top.isEmpty() -> "None passed the chance check in ${f.tested} comparisons over ${f.days} days"
            else -> top.joinToString("\n") { Patterns.sentence(it) }
        },
        state = state,
    ) { nav.open(X414b.ROUTE + R_MAIN) }
}

// ---------------------------------------------------------------- the screens

/** "x414b:pattern..." screens. */
@Composable
fun PatternsScreen(id: String, s: UiState) {
    when (id) {
        R_HOURS -> HoursScreen(s)
        R_BEST -> BestScreen(s)
        R_SLUMPS -> SlumpsScreen(s)
        R_SEASONS -> SeasonsScreen(s)
        else -> PatternsMain(s)
    }
}

private val MAIN_INFO = InfoText(
    what = "Patterns in your days, found by fixed comparisons: each weekday and part of the day against your other days.",
    how = "The last ${Patterns.WEEKS} weeks before today, tagged days left out. For steps, zone 2+ minutes and stress minutes: " +
        "each weekday's mornings (06:00–12:00), afternoons (12:00–18:00), evenings (18:00–24:00) and whole days against the same " +
        "part of the other days; a part counts when the band read heart rate in half its minutes (a whole day: 10 hours). Sleep " +
        "(each weekday's night) and resting heart rate (each weekday) against the other days. A comparison needs " +
        "${Patterns.MIN_N} days on each side. Each is tested with Welch's t-test, then the Benjamini-Hochberg correction runs over " +
        "every comparison tested at 1 false find in 10 (the chance check). Shown: the ones that pass and differ by at least 10 % " +
        "(and 200 steps, or 3 minutes), 15 minutes of sleep or 1 bpm. The effect size is the difference in pooled standard " +
        "deviations (under 0.2 very small, 0.5 small, 0.8 medium, above large).",
    from = "Your band's minutes (steps, heart rate), its nights and resting heart rate, kept on this phone; worked out on this phone. " +
        "Zone 2+ minutes use your heart zones as set now.",
    good = NOT_A_CAUSE,
)

@Composable
private fun PatternsMain(s: UiState) {
    val u = s.out.patterns
    val nav = LocalNav.current
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("Patterns in your days", MAIN_INFO) {
        val f = u.found
        if (!u.ready || f == null) { EmptyBlock("Working out patterns from your band's days…"); return@DetailScreen }
        Headline(
            if (f.shown.isEmpty()) "No pattern passed the chance check" else "${f.shown.size} pattern${if (f.shown.size == 1) "" else "s"} in your days",
            "${f.tested} comparisons over ${f.days} days, ${dateSpan(f.from, f.to, today)}",
        )
        Section("Patterns", MAIN_INFO) {
            when {
                f.tested == 0 -> EmptyBlock("Needs ${Patterns.MIN_N} of each weekday with your band in the last ${Patterns.WEEKS} weeks · ${f.days} days so far.")
                f.shown.isEmpty() -> EmptyBlock("None of the ${f.tested} comparisons passed the chance check: your weekdays look alike, which is an answer too.")
                else -> RowGroup {
                    f.shown.forEachIndexed { i, p ->
                        if (i > 0) Divider()
                        PatternRow(p)
                    }
                }
            }
            val notes = ArrayList<String>()
            if (f.small > 0) notes += "${f.small} more passed the chance check but differ too little to matter, so they are not listed."
            if (f.missing.isNotEmpty()) notes += "Not compared: " + f.missing.joinToString("; ") + "."
            if (notes.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Note(notes.joinToString(" ")) }
            Spacer(Modifier.height(8.dp))
            Note(NOT_A_CAUSE)
        }
        Section("More from your history") {
            val steps = u.maps.firstOrNull { it.num == HourNum.STEPS }?.top
            val best = u.recipes.firstOrNull { it.num == Patterns.bestDefault(u) }
            val slump = u.slumps.firstOrNull { it.num == SlumpNum.STEPS }
            val season = u.seasons.firstOrNull { it.num == SeasonNum.STEPS }
            RowGroup {
                ListRow(
                    "Week by hour map",
                    steps?.let { (w, h, v) -> "Steps: busiest ${Patterns.dayName(DayOfWeek.of(w + 1))} ${Fmt.clock(h * 60)} (median ${Fmt.count(v)})" } ?: "Every number by weekday and hour",
                    Icons.Rounded.GridOn, chevron = true,
                ) { nav.open(X414b.ROUTE + R_HOURS) }
                Divider(56.dp)
                ListRow(
                    "Best-day recipe",
                    best?.let { r -> if (r.thin) "Needs 100 days with ${r.num.title.lowercase()} · ${r.days} so far" else "Your best ${r.nBest} days by ${r.num.title.lowercase()} against the rest" } ?: "What your best days had in common",
                    Icons.Rounded.Checklist, chevron = true,
                ) { nav.open(X414b.ROUTE + R_BEST) }
                Divider(56.dp)
                ListRow(
                    "Slump finder",
                    slump?.let { "${it.runs.size} run${if (it.runs.size == 1) "" else "s"} of 3+ days below your usual steps in a year" } ?: "Runs of days below your usual",
                    Icons.AutoMirrored.Rounded.TrendingDown, chevron = true,
                ) { nav.open(X414b.ROUTE + R_SLUMPS) }
                Divider(56.dp)
                ListRow(
                    "Seasons",
                    season?.let { if (it.enough) "Your numbers by month across ${it.months.maxOfOrNull { m -> m.years } ?: 1} calendar years" else "Needs ${Patterns.SEASON_DAYS} days of history · ${it.span} so far" } ?: "Your numbers by month of the year",
                    Icons.Rounded.CalendarMonth, chevron = true,
                ) { nav.open(X414b.ROUTE + R_SEASONS) }
            }
        }
    }
}

/** One pattern: its sentence, the two averages as labelled bars, the numbers behind it. */
@Composable
private fun PatternRow(p: Pattern) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
        T(Patterns.sentence(p), AirType.body)
        Spacer(Modifier.height(8.dp))
        val who = "${Patterns.dayName(p.weekday)}${if (p.num == PatNum.SLEEP) " nights" else "s"}"
        TwoBars(who, Patterns.valueWords(p.num, p.mean), p.mean, "Other ${if (p.num == PatNum.SLEEP) "nights" else "days"}", Patterns.valueWords(p.num, p.restMean), p.restMean)
        Spacer(Modifier.height(8.dp))
        Note(Patterns.detail(p))
    }
}

/** Two averages as labelled horizontal bars (the label and the value name each; never colour alone). */
@Composable
private fun TwoBars(a: String, av: String, a0: Double, b: String, bv: String, b0: Double) {
    val c = air
    val top = max(max(abs(a0), abs(b0)), 1e-9)
    for ((i, row) in listOf(Triple(a, av, a0), Triple(b, bv, b0)).withIndex()) {
        if (i > 0) Spacer(Modifier.height(6.dp))
        T("${row.first}: ${row.second}", AirType.secondary, color = c.text2)
        Spacer(Modifier.height(2.dp))
        Box(Modifier.fillMaxWidth().height(8.dp).clip(Radius.full).background(c.surface2)) {
            Box(Modifier.fillMaxWidth((abs(row.third) / top).toFloat().coerceIn(0.02f, 1f)).height(8.dp).clip(Radius.full).background(if (i == 0) c.series else c.seriesPrev))
        }
    }
}

// ---------------------------------------------------------------- X18 week by hour map

private val HOURS_INFO = InfoText(
    what = "Your week by hour for one number: the median of each weekday's hour over your last ${Patterns.WEEKS} weeks.",
    how = "Each of the 7 × 24 cells is the median of that weekday's hour over the days that count in it, tagged days and today " +
        "left out; a cell shows from ${Patterns.MIN_CELL} days. Steps, stress minutes and zone 2+ minutes count an hour when the " +
        "band read heart rate in 30 of its minutes; heart rate needs 20 minutes with a reading; time worn counts every day the " +
        "band's minutes were kept; sleep counts the minutes inside the band's sleep records on days with a night around them. " +
        "Hours run from local midnight (a clock-change day is an hour off). Darker = more; the number in the cell is the " +
        "median, and a tap gives it with its days.",
    from = "Your band's minutes and nights kept on this phone; stress minutes from your resting heart rate (F7), zone minutes " +
        "from your heart zones as set now; worked out on this phone.",
)

private fun cellShort(n: HourNum, v: Double): String = when (n) {
    HourNum.STEPS -> if (v < 1000) "${v.roundToInt()}" else if (v < 10_000) String.format(Locale.US, "%.1fk", v / 1000) else "${(v / 1000).roundToInt()}k"
    else -> "${v.roundToInt()}"
}

private fun cellLong(n: HourNum, v: Double): String = when (n) {
    HourNum.STEPS -> "${Fmt.count(v)} steps"
    HourNum.HEART -> Fmt.bpm(v)
    else -> Fmt.dur(v.roundToInt())
}

private fun hourSpan(h: Int): String = "${Fmt.clock(h * 60)}–${if (h == 23) "24:00" else Fmt.clock((h + 1) * 60)}"

@Composable
internal fun HoursScreen(s: UiState) {
    val u = s.out.patterns
    val today = LocalDate.now(LocalClock.current)
    var pick by rememberSaveable { mutableIntStateOf(0) }
    DetailScreen("Week by hour map", HOURS_INFO) {
        if (!u.ready || u.maps.isEmpty()) { EmptyBlock("Working out your week by hour from your band's minutes…"); return@DetailScreen }
        ChoiceChips(HourNum.entries.map { it.title }, pick) { pick = it }
        val m = u.maps.firstOrNull { it.num == HourNum.entries[pick] } ?: return@DetailScreen
        if (m.shown == 0) {
            EmptyBlock(
                when (m.num) {
                    HourNum.ZONE -> "No zone 2+ minutes to map: heart zones need your age and resting heart rate, and hours with 30 minutes worn."
                    HourNum.STRESS -> "No stress minutes to map: they need the band's resting heart rate and its minutes."
                    HourNum.SLEEP -> "No sleep to map: the band's nights have not reached Air Live yet."
                    else -> "Each cell needs ${Patterns.MIN_CELL} days of your band's minutes · ${m.days} days so far."
                },
            )
            return@DetailScreen
        }
        Note("${m.days} days, ${m.from?.let { dateSpan(it, m.to ?: it, today) } ?: ""}. Each cell: the median ${m.num.unit}; blank under ${Patterns.MIN_CELL} days.")
        val big = LocalDensity.current.fontScale > 1.5f
        if (big) HourList(m) else HourGrid(m)
        if (m.num == HourNum.STEPS) {
            m.top?.let { (w, h, v) -> Spacer(Modifier.height(8.dp)); Note("Busiest: ${Patterns.dayName(DayOfWeek.of(w + 1))} ${hourSpan(h)}, median ${Fmt.count(v)} steps.") }
            val q = Patterns.quietHours(m)
            Spacer(Modifier.height(8.dp))
            Note(
                if (q.isEmpty()) "Every hour from 08:00 to 21:00 has 60 steps or more on the middle weekday."
                else "Quiet hours, under 60 steps: " + q.joinToString(", ") { Fmt.clock(it * 60) } + ". A short walk in one of them adds up over a week.",
            )
        }
    }
}

/** The 7 × 24 map: a column per weekday, a row per hour, the median written in each cell; tap a cell for its days. */
@Composable
private fun HourGrid(m: HourMap) {
    val c = air
    val top = m.top
    var sel by remember(m) { mutableStateOf(top?.let { it.first to it.second }) }
    val maxV = top?.third?.takeIf { it > 0 } ?: 1.0
    val names = (1..7).map { Fmt.weekday(LocalDate.of(2024, 1, it)) } // 1 Jan 2024 was a Monday
    val readout = sel?.let { (w, h) ->
        val v = m.med[w][h]
        val n = m.n[w][h]
        val day = Patterns.dayName(DayOfWeek.of(w + 1))
        if (v == null) "$day ${hourSpan(h)}: $n day${if (n == 1) "" else "s"}, under ${Patterns.MIN_CELL} to show"
        else "$day ${hourSpan(h)}: median ${cellLong(m.num, v)} over $n ${day}s"
    } ?: "Tap a cell for its median and days"
    T(readout, AirType.bodyStrong)
    Spacer(Modifier.height(8.dp))
    val talk = "${m.num.title} by weekday and hour, the median over ${m.days} days." +
        (top?.let { (w, h, v) -> " Highest: ${Patterns.dayName(DayOfWeek.of(w + 1))} ${Fmt.clock(h * 60)}, ${cellLong(m.num, v)}." } ?: "") +
        " Pick a weekday at large text for a list."
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
        CappedScale(1.15f) {
            val tm = rememberTextMeasurer()
            val label = AirType.secondary.copy(color = c.text2)
            val cellText = AirType.label
            Canvas(
                Modifier.fillMaxWidth().height((24 + 24 * 28).dp)
                    .clearAndSetSemantics { contentDescription = talk }
                    .pointerInput(m) {
                        detectTapGestures { p ->
                            val lw = 48.dp.toPx()
                            val head = 24.dp.toPx()
                            val cw = (size.width - lw) / 7f
                            val rh = 28.dp.toPx()
                            val w = ((p.x - lw) / cw).toInt()
                            val h = ((p.y - head) / rh).toInt()
                            if (p.x >= lw && p.y >= head && w in 0..6 && h in 0..23) sel = w to h
                        }
                    },
            ) {
                val lw = 48.dp.toPx()
                val head = 24.dp.toPx()
                val cw = (size.width - lw) / 7f
                val rh = 28.dp.toPx()
                val gap = 2.dp.toPx()
                for (w in 0 until 7) {
                    val l = tm.measure(names[w], label)
                    drawText(l, topLeft = Offset(lw + w * cw + (cw - l.size.width) / 2f, (head - l.size.height) / 2f))
                }
                for (h in 0 until 24) {
                    val y = head + h * rh
                    if (h % 3 == 0) {
                        val l = tm.measure(Fmt.clock(h * 60), label)
                        drawText(l, topLeft = Offset(0f, y + (rh - l.size.height) / 2f))
                    }
                    for (w in 0 until 7) {
                        val x = lw + w * cw
                        val v = m.med[w][h]
                        val o = Offset(x + gap / 2, y + gap / 2)
                        val sz = Size(cw - gap, rh - gap)
                        if (v == null) {
                            drawRoundRect(c.grid, o, sz, CornerRadius(4.dp.toPx()), style = Stroke(1.dp.toPx()))
                            continue
                        }
                        val a = (0.08f + 0.72f * (v / maxV).toFloat()).coerceIn(0.08f, 0.8f)
                        drawRoundRect(c.series.copy(alpha = a), o, sz, CornerRadius(4.dp.toPx()))
                        val t = tm.measure(cellShort(m.num, v), cellText.copy(color = if (a > 0.5f) c.onAccent else c.text))
                        if (t.size.width <= sz.width - 2 && t.size.height <= sz.height + 2) {
                            drawText(t, topLeft = Offset(x + (cw - t.size.width) / 2f, y + (rh - t.size.height) / 2f))
                        }
                    }
                }
                sel?.let { (w, h) ->
                    drawRoundRect(c.text, Offset(lw + w * cw + gap / 2, head + h * rh + gap / 2), Size(cw - gap, rh - gap), CornerRadius(4.dp.toPx()), style = Stroke(2.dp.toPx()))
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Note("Lighter = less, darker = more, up to ${top?.let { cellLong(m.num, it.third) } ?: "–"} (the highest cell). A blank cell has under ${Patterns.MIN_CELL} days.")
}

/** At large text: one weekday at a time as a list of its 24 hours with their medians and days. */
@Composable
private fun HourList(m: HourMap) {
    var day by rememberSaveable { mutableIntStateOf(m.top?.first ?: 0) }
    ChoiceChips((1..7).map { Fmt.weekday(LocalDate.of(2024, 1, it)) }, day) { day = it }
    Spacer(Modifier.height(8.dp))
    val name = Patterns.dayName(DayOfWeek.of(day + 1))
    ValueRows((0 until 24).map { h ->
        val v = m.med[day][h]
        val n = m.n[day][h]
        Triple(hourSpan(h), "$n ${name}${if (n == 1) "" else "s"}", v?.let { cellLong(m.num, it) } ?: "–")
    })
}

// ---------------------------------------------------------------- X19 best-day recipe

private val BEST_INFO = InfoText(
    what = "What your best days had in common: your top 10 % of days by the number you pick, against the rest.",
    how = "The last ${Patterns.YEAR} days before today, tagged days left out. Best = the top 10 % by the number (the lowest 10 % " +
        "for resting heart rate); it needs ${Patterns.MIN_BEST} best days, so 100 days with a value. Each fixed feature (sleep and " +
        "bedtime the night before, steps and stress minutes the day before, a Saturday or Sunday, an office or home day) is set " +
        "side by side: medians for numbers, shares for yes or no, with the days behind each. A number is tested with Welch's " +
        "t-test, a yes-or-no share with Fisher's exact test (${Patterns.MIN_SIDE} days each side at least), then Benjamini-Hochberg over the features at 1 false find in 10 (the " +
        "chance check). A feature that is part of the number itself (sleep in readiness, sleep and bedtime in the sleep score) is " +
        "left out.",
    from = "Your band's days, the scores worked out for each day and your office and home days (WORKOUTS > Trails), kept " +
        "on this phone; worked out on this phone.",
    good = NOT_A_CAUSE,
)

@Composable
private fun BestScreen(s: UiState) {
    val u = s.out.patterns
    val today = LocalDate.now(LocalClock.current)
    var pick by rememberSaveable { mutableIntStateOf(-1) }
    DetailScreen("Best-day recipe", BEST_INFO) {
        if (!u.ready || u.recipes.isEmpty()) { EmptyBlock("Working out your best days…"); return@DetailScreen }
        val num = if (pick in BestNum.entries.indices) BestNum.entries[pick] else Patterns.bestDefault(u)
        ChoiceChips(BestNum.entries.map { it.title }, num.ordinal) { pick = it }
        val r = u.recipes.firstOrNull { it.num == num } ?: return@DetailScreen
        if (r.thin) {
            EmptyBlock("Needs ${Patterns.MIN_BEST} best days, so 100 days with ${num.title.lowercase()} in the last ${Patterns.YEAR}: ${r.days} so far.")
            return@DetailScreen
        }
        Headline(
            "Your best ${r.nBest} days by ${num.title.lowercase()}",
            "The ${if (num.up) "top" else "lowest"} 10 % of ${r.days} days, ${dateSpan(r.from, r.to, today)}: " +
                "${r.cut?.let { Patterns.bestWords(num, it) } ?: "–"} or ${if (num.up) "more" else "less"}. Tagged days left out.",
        )
        Section("Against your other days", BEST_INFO) {
            RowGroup {
                r.rows.forEachIndexed { i, row ->
                    if (i > 0) Divider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                        T(row.name, AirType.bodyStrong)
                        Spacer(Modifier.height(4.dp))
                        T(Patterns.rowWords(row), AirType.body)
                        Spacer(Modifier.height(4.dp))
                        Note(Patterns.guardWords(row.p, row.pass))
                    }
                }
            }
            if (r.left.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Note("Left out: " + r.left.joinToString("; ") + ".") }
            Spacer(Modifier.height(8.dp))
            Note(NOT_A_CAUSE)
        }
    }
}

// ---------------------------------------------------------------- X20 slump finder

private val SLUMPS_INFO = InfoText(
    what = "Runs of 3 or more days below your usual, what came before them and what ended them.",
    how = "Each of the last ${Patterns.YEAR} days against its usual: the median of the same weekday over the 8 weeks before " +
        "(tagged days left out of it; under 3 such weeks the usual is too thin and the day is skipped). Below = under that " +
        "median. A run = ${Patterns.RUN} or more days below; a skipped day neither breaks nor extends it, but ${Patterns.GAP} in a " +
        "row end it. How far below = the median of each day's share under its usual. For each run: the 3 days before it and the " +
        "day it ended (the first day at or over the usual). The counts set each run's share against the same thing on your " +
        "other days (at or over the usual, outside any run), tested with Fisher's exact test and Benjamini-Hochberg at 1 " +
        "false find in 10 (the chance check) once there are ${Patterns.TEST_RUNS} runs; with fewer, the counts show untested.",
    from = "Your band's days and the scores worked out for each day, your day tags and day notes, kept on this phone; worked " +
        "out on this phone.",
    good = "No cause is claimed: a run sits next to these things, nothing more.",
)

@Composable
private fun SlumpsScreen(s: UiState) {
    val u = s.out.patterns
    val today = LocalDate.now(LocalClock.current)
    var pick by rememberSaveable { mutableIntStateOf(0) }
    DetailScreen("Slump finder", SLUMPS_INFO) {
        if (!u.ready || u.slumps.isEmpty()) { EmptyBlock("Looking for slumps in your band's days…"); return@DetailScreen }
        ChoiceChips(SlumpNum.entries.map { it.title }, pick) { pick = it }
        val sl = u.slumps.firstOrNull { it.num == SlumpNum.entries[pick] } ?: return@DetailScreen
        val name = sl.num.title.lowercase().replace("heart rate variability", "HRV")
        Headline(
            "${sl.runs.size} run${if (sl.runs.size == 1) "" else "s"} of 3 or more days below your usual $name",
            "${dateSpan(sl.from, sl.to, today)}: ${sl.checked} days had a usual to compare with; ${sl.skipped} were skipped (no reading, or under 3 of the same weekday in 8 weeks)",
        )
        if (sl.runs.isEmpty()) {
            EmptyBlock(if (sl.checked == 0) "Needs 3 of the same weekday with $name in 8 weeks before a day has a usual." else "No run of 3 or more days below your usual in the last ${Patterns.YEAR} days.")
            return@DetailScreen
        }
        Section("What came before and what ended them", SLUMPS_INFO) {
            RowGroup {
                sl.counts.forEachIndexed { i, cn ->
                    if (i > 0) Divider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                        T(cn.words, AirType.body)
                        Spacer(Modifier.height(4.dp))
                        T(Patterns.countWords(cn), AirType.bodyStrong)
                        // round 5 C-101: under 8 runs the counts stand alone (no chance-check line)
                        if (cn.p != null) Note(Patterns.guardWords(cn.p, cn.pass))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (sl.runs.size < Patterns.TEST_RUNS) Note("Counts only: the chance check needs ${Patterns.TEST_RUNS} runs, ${sl.runs.size} so far.")
            Note("No cause is claimed: these are counts of what sat next to each run.")
        }
        Section("Each run, newest first") {
            sl.runs.take(20).forEachIndexed { i, r ->
                if (i > 0) Spacer(Modifier.height(12.dp))
                Panel {
                    T(if (r.from == r.to) Fmt.date(r.from, today) else dateSpan(r.from, r.to, today), AirType.bodyStrong)
                    T(
                        "${r.below} days below, a median ${Fmt.pct(r.pct)} under your usual" +
                            (if (r.skipped > 0) " (${r.skipped} day${if (r.skipped == 1) "" else "s"} with no reading inside)" else ""),
                        AirType.body,
                    )
                    Spacer(Modifier.height(8.dp))
                    T("The 3 days before", AirType.label, color = air.text2)
                    r.before.forEach { d -> Note(Patterns.dayLine(sl.num, d, today)) }
                    Spacer(Modifier.height(8.dp))
                    T(if (r.open) "Still going" else "Ended", AirType.label, color = air.text2)
                    Note(
                        when {
                            r.open -> "Up to yesterday it is still below your usual."
                            r.end == null -> "It ran into ${Patterns.GAP} days with no reading."
                            else -> Patterns.dayLine(sl.num, r.end, today)
                        },
                    )
                }
            }
            if (sl.runs.size > 20) { Spacer(Modifier.height(8.dp)); Note("The 20 newest of ${sl.runs.size} runs; the counts above use them all.") }
        }
    }
}

// ---------------------------------------------------------------- X21 seasons

private val SEASONS_INFO = InfoText(
    what = "Your seasons: your numbers by month of the year across years, and on the days you tagged.",
    how = "Once your kept days reach back more than a year (${Patterns.SEASON_DAYS} days from the first to yesterday). Each month: " +
        "the median of its days in every year, tagged days left out, with the days and years behind it. Each month with " +
        "${Patterns.MIN_MONTH} days or more is set against the other months, and the days you tagged festival or travel against " +
        "your untagged days (${Patterns.MIN_SIDE} days at least); each with Welch's t-test, then Benjamini-Hochberg over them all " +
        "at 1 false find in 10 (the chance check). Sentences only for those that pass and differ by at least 10 % (and 200 steps " +
        "or 3 ms), 15 minutes of sleep or 1 bpm.",
    from = "Your band's days kept on this phone and your day tags, and with calendar access the public holidays of the phone's " +
        "holiday calendar (dates only; observances and restricted holidays left out; your own events are never read); " +
        "worked out on this phone. Holidays are set against your untagged other days since the first holiday the calendar holds.",
    good = "A year or two is few seasons: one unusual month (a trip, an illness) can make a month stand out.",
)

@Composable
private fun SeasonsScreen(s: UiState) {
    val u = s.out.patterns
    val a = LocalActs.current
    val today = LocalDate.now(LocalClock.current)
    var pick by rememberSaveable { mutableIntStateOf(0) }
    DetailScreen("Seasons", SEASONS_INFO) {
        if (!u.ready || u.seasons.isEmpty()) { EmptyBlock("Reading your history by month…"); return@DetailScreen }
        ChoiceChips(SeasonNum.entries.map { it.title }, pick) { pick = it }
        val se = u.seasons.firstOrNull { it.num == SeasonNum.entries[pick] } ?: return@DetailScreen
        if (!se.enough) {
            EmptyBlock("Seasons need more than a year of history: ${se.span} of ${Patterns.SEASON_DAYS} days so far (${se.days} with ${se.num.title.lowercase()}).")
            return@DetailScreen
        }
        val years = se.months.maxOfOrNull { it.years } ?: 0
        Headline(
            "${se.num.title} by month",
            "${se.days} days with a value since ${se.first?.let { Fmt.date(it, today) } ?: "–"}, in $years calendar year${if (years == 1) "" else "s"}; tagged days left out of the months",
        )
        Section("Month medians") {
            var sel by remember(se) { mutableStateOf<Int?>(null) }
            val fmt: (Double) -> String = { v -> Patterns.seasonWords(se.num, v) }
            val cd = ChartData(
                ChartKind.BARS, se.months.map { it.median }, se.months.map { "${Patterns.monthName(it.month)}: ${it.n} days over ${it.years} years" },
                listOf(0, 3, 6, 9).map { it to Patterns.monthName(it + 1).take(3) },
                when (se.num) { SeasonNum.STEPS -> "steps a day"; SeasonNum.SLEEP -> "min asleep"; SeasonNum.REST -> "bpm"; SeasonNum.HRV -> "ms" },
                fmt,
                "${se.num.title}, the median of each month across $years years." +
                    (se.months.filter { it.median != null }.maxByOrNull { it.median!! }?.let { " Highest: ${Patterns.monthName(it.month)}, ${fmt(it.median!!)}." } ?: ""),
                yMin = if (se.num == SeasonNum.REST || se.num == SeasonNum.HRV) null else 0.0,
            )
            Panel { AirChart(cd, sel, { sel = it }) }
        }
        Section("What stands out", SEASONS_INFO) {
            val stand = se.months.filter { it.pass && it.big }
            if (stand.isEmpty()) Note("No month differs from the rest of your year by more than chance and the set sizes.")
            else RowGroup {
                stand.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                        T(Patterns.monthSentence(se.num, r), AirType.body)
                        Note("Median ${r.median?.let { Patterns.seasonWords(se.num, it) } ?: "–"} · ${Patterns.guardWords(r.p, r.pass)}")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Months tested: ${se.months.count { it.p != null }} of 12 (${Patterns.MIN_MONTH} days each at least). $NOT_A_CAUSE")
        }
        Section("Holidays and days away") {
            // 5.2 B7 (X21): the public holidays of the phone's holiday calendar
            val h = u.holidays
            when (h.state) {
                HolState.NO_ACCESS -> {
                    Note("Allow calendar access and Air Live reads the public holidays of the holiday calendar on this phone: their dates only, never your own events.")
                    TextButton("Allow calendar") { a.phone(PhoneCmd.AskCalendar) }
                }
                HolState.NONE -> Note("No holiday calendar on this phone. Add your country's holidays in your calendar app and they show here.")
                HolState.READ -> {
                    val r = se.holiday
                    if (r == null || r.n == 0) EmptyBlock("No public holiday in your kept days yet (${h.calendars.joinToString(", ")}).")
                    else {
                        RowGroup {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                                T(if (r.pass && r.big) Patterns.holidaySentence(se.num, r) else "Public holidays: ${r.n}", AirType.body)
                                Note(
                                    "Median ${r.median?.let { Patterns.seasonWords(se.num, it) } ?: "–"} against ${r.restMedian?.let { Patterns.seasonWords(se.num, it) } ?: "–"} on ${r.restN} other days · " +
                                        Patterns.guardWords(r.p, r.pass),
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Note("From ${h.calendars.joinToString(", ")} on this phone, since ${Fmt.date(r.from, today)}; observances and restricted holidays left out.")
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            T("Days you tagged", AirType.titleS)
            Spacer(Modifier.height(4.dp))
            Note("The days you tagged festival or travel (day tags), against your untagged days.")
            Spacer(Modifier.height(8.dp))
            if (se.tags.isEmpty()) EmptyBlock("No festival or travel days tagged yet. Tag a day from WEEK > Go to a day.") // round 5 C-125: a REDLINE place
            else RowGroup {
                se.tags.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
                        T(if (r.pass && r.big) Patterns.tagSentence(se.num, r) else "${r.tag.word} days: ${r.n}", AirType.body)
                        Note(
                            "Median ${r.median?.let { Patterns.seasonWords(se.num, it) } ?: "–"} against ${r.restMedian?.let { Patterns.seasonWords(se.num, it) } ?: "–"} on untagged days · " +
                                Patterns.guardWords(r.p, r.pass),
                        )
                    }
                }
            }
        }
    }
}
