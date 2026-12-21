package app.small.airlive

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Straighten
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import kotlin.math.roundToInt

// 4.8 The scale and the real burn on screen, fork W: R1 your real daily burn and R9 weekdays and weekends (Activity >
// Calories burned), R2 plateau check, R3 waist, R4 fat and lean, R10 weigh-in routine with R9's Monday bump (Activity >
// Weight); "x48:scale/routine" (every weigh-in outside your routine) and "x48:scale/waist" (every waist entry).

private const val R_ROUTINE = X48.ROUTE + "scale/routine"
private const val R_WAIST = X48.ROUTE + "scale/waist"

private val BURN_INFO = InfoText(
    what = "What you really burn a day, worked out from the food you log and your weight trend, set beside the band's figure.",
    how = "Over the last ${ScaleMath.BURN_MIN} to ${ScaleMath.BURN_MAX} full days: the average eaten on the days with food logged, minus " +
        "the slope of your weight trend (kg a day) times 7,700 kcal a kg. The slope is a straight line through your weigh-ins of " +
        "those days themselves (one a day), not the smoothed weight line, which trails a steady change by weeks. A falling " +
        "trend means you burned more than you ate. Shown " +
        "with ${ScaleMath.BURN_MIN} days of trend, food logged on 8 days in 10 and ${ScaleMath.BURN_WEIGHS} weigh-ins; a result under " +
        "1,000 or over 5,000 kcal a day does not add up and is not shown. The band's figure is its own average for the same days. " +
        "The weekly line repeats the sum over the 21 days ending each Sunday.",
    from = "The food you type here or log in any app that saves to Health Connect, weigh-ins (typed or any scale's), and the band's " +
        "calories. Worked out by Air Live.",
    good = "An estimate: 7,700 kcal a kg is a rule of thumb, water moves the scale, and a meal left out of the log makes it read low.",
)

private val LEAK_INFO = InfoText(
    what = "Weekdays against weekends over the last ${ScaleMath.WEEKS} full weeks: steps, calories, food, the eating window and the gap.",
    how = "Each row is the average a day over the weekdays and over the Saturdays and Sundays with data; a row shows with " +
        "${ScaleMath.MIN_WD} weekdays and ${ScaleMath.MIN_WE} weekend days. The gap is eaten minus the band's burned. The share the " +
        "weekend gives back is the weekend's surplus (2 days) against the weekday gap (5 days). The eating window runs from your first " +
        "bite to your last bite tap (or the first to the last meal you logged). The Monday bump is Monday's weigh-in minus the Friday " +
        "before, averaged over the weeks with both.",
    from = "The band's steps and calories, the food you log, your bite taps and weigh-ins. Worked out by Air Live.",
    good = "Averages of your own days: a single big meal or a day the band was off moves the weekend side a lot.",
)

private val PLATEAU_INFO = InfoText(
    what = "Whether your weight trend has stalled while your logged gap says it should fall, and what changed since it last fell.",
    how = "Flat = the straight line through your weigh-ins (one a day) moved under ${Fmt.num(ScaleMath.FLAT_KG_WEEK, 1)} kg a week over the last ${ScaleMath.FLAT_DAYS} full days " +
        "(${ScaleMath.FLAT_WEIGHS} weigh-ins at least). It counts as a stall only when eaten minus the band's burned averages " +
        "${Fmt.num(ScaleMath.GAP_FALL)} kcal a day or lower over ${ScaleMath.GAP_DAYS} or more of those days (about 0.2 kg a week). Then the " +
        "last 14 days your weigh-ins fell ${Fmt.num(ScaleMath.LOSE_KG_WEEK, 1)} kg a week or faster are set beside the last 14: steps, " +
        "eaten, days logged and sleep.",
    from = "Weigh-ins, the food you log, the band's calories, steps and sleep. Worked out by Air Live.",
    good = "A look at your own days, not a cause: water and salt can hold the scale still for a week or two.",
)

private val WAIST_INFO = InfoText(
    what = "Your waist from a tape, its trend, and your waist divided by your height against the 0.5 guideline.",
    how = "Type it once a week at the same place (the navel, breathing out). The trend is a straight line through your last " +
        "${ScaleMath.WAIST_LAST} entries, in cm a month, from 3 entries over 2 weeks. The ratio is your newest waist divided by your " +
        "height: Health Connect's newest from any app, else the one typed here. Keeping it under 0.5 is a common public guideline.",
    from = "Your own tape and height.",
    good = "The waist often moves when the scale stalls; a tape a little higher or lower moves the number.",
)

private val FAT_INFO = InfoText(
    what = "Your weight split into fat and lean kilos, from the body fat your smart scale saves.",
    how = "Each day with a body fat reading: that day's weigh-in nearest in time times the body fat share = fat kg; the rest is " +
        "lean kg. Each line is smoothed over ${ScaleMath.SMOOTH} days. The change runs from the first smoothed day of the last " +
        "${ScaleMath.SPLIT_DAYS} days to the last; shown from ${ScaleMath.SPLIT_MIN} readings over ${ScaleMath.SMOOTH} days or more.",
    from = "Weight and body fat from any app that saves them to Health Connect. Worked out by Air Live.",
    good = "The scale's estimate: bathroom scales read body fat from a small current, which moves with water and the time of day.",
)

private val ROUTINE_INFO = InfoText(
    what = "The time you usually weigh yourself, and the weigh-ins far from it that are kept out of the trend.",
    how = "Your usual time is the middle clock time of your last ${ScaleMath.ROUTINE_LAST} weigh-ins with a time (from " +
        "${ScaleMath.ROUTINE_MIN}). A weigh-in of that period more than 2 hours from it is marked and kept out of the trend unless you " +
        "tap Include. The nudge comes 15 minutes after your usual wake time: the middle end of your band's last ${ScaleMath.WAKE_NIGHTS} " +
        "main sleeps; not on a day you have weighed.",
    from = "Your weigh-in times (typed here or saved by any scale app) and the band's sleep.",
    good = "Weight swings by a kilogram over a day with food and water; the same time each day keeps the trend honest.",
)

private val WAIST_LIST_INFO = InfoText(
    what = "A tape measure round your waist, kept once a week: every entry, newest first.",
    how = "One entry a day: a second one the same day replaces it. Remove deletes it from this phone.",
    from = "Your own tape.",
)

@Composable
private fun ColumnScope.gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

/** Day-month ticks (never weekday names: these points are a week or more apart), at most 5. */
private fun dateTicks(dates: List<LocalDate>): List<Pair<Int, String>> {
    val n = dates.size
    val step = maxOf(1, (n + 4) / 5)
    return (n - 1 downTo 0 step step).map { it to Fmt.dayMonth(dates[it]) }.reversed()
}

private fun kgWeek(v: Double) = "${Fmt.change(v, 1, "kg")} a week"

private fun clockOf(t: Long) = Fmt.clock(ScaleMath.minOfDay(t, heartZone))

private fun dayOf(t: Long): LocalDate = DayClock.dayOfMs(t, heartZone)

/** A number field: digits and one dot, up to 5 characters. */
@Composable
private fun NumField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    val c = air
    BasicTextField(
        value, { v -> onChange(v.filter { it.isDigit() || it == '.' }.take(5)) },
        modifier.heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
            .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = hint },
        textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        decorationBox = { inner -> if (value.isEmpty()) T(hint, AirType.body, color = c.text2); inner() },
    )
}

// ---------------------------------------------------------------- Calories burned: R1, R9

/** Activity > Calories burned, at the end: R1 your real daily burn, then R9 weekdays and weekends. */
@Composable
fun ScaleCaloriesSections(s: UiState) {
    val u = s.out.scale
    if (!u.ready || s.past) return
    RealBurnSection(u.res)
    WeekendSection(u.res?.leak)
}

@Composable
private fun RealBurnSection(res: ScaleRes?) {
    val today = DayClock.today(LocalClock.current)
    Section("Your real daily burn", BURN_INFO) {
        if (res == null) { EmptyBlock("Reading your weigh-ins and food log…"); return@Section }
        val b = res.burn
        if (b == null) { EmptyBlock("Needs weigh-ins: it is worked out from your weight trend and the food you log, over ${ScaleMath.BURN_MIN} days or more."); return@Section }
        if (!b.shown) {
            if (b.odd) {
                EmptyBlock("Your food log and your weight trend do not add up over these ${b.days} days (it comes out under 1,000 or over 5,000 kcal a day), so it is not shown. Food left out of the log is the usual cause.")
            } else {
                EmptyBlock("Shows with ${ScaleMath.BURN_MIN} days of weight trend, food logged on 8 days in 10 and ${ScaleMath.BURN_WEIGHS} weigh-ins.")
                gap(8)
                ValueRows(listOf(
                    Triple("Days of trend", "needs ${ScaleMath.BURN_MIN}", "${b.days}"),
                    Triple("Days with food logged", "needs ${b.needLogged} of ${b.days}", "${b.logged}"),
                    Triple("Days with a weigh-in", "needs ${ScaleMath.BURN_WEIGHS}", "${b.weighs}"),
                ))
            }
            return@Section
        }
        ValueUnit(Fmt.count(b.real!!), "kcal a day")
        Note("${Fmt.date(b.from, today)} to ${Fmt.date(b.to, today)}: ${b.days} days, food logged on ${b.logged}, ${b.weighs} days with a weigh-in.")
        ScaleMath.burnLine(b)?.let { gap(8); T("$it (${b.bandDays} days).", AirType.bodyStrong) }
        gap(8)
        ValueRows(listOfNotNull(
            Triple("Eaten, a day", "average of the ${b.logged} logged days", Fmt.kcal(b.eaten!!)),
            Triple("Weight trend", "its slope over the ${b.days} days", kgWeek(b.perWeek!!)),
            b.band?.let { Triple("The band's figure, a day", "its own average, ${b.bandDays} days", Fmt.kcal(it)) },
        ))
        gap(8)
        Note("${Fmt.count(b.eaten)} − (${Fmt.change(b.perWeek / 7, 3, "kg")} a day × 7,700) = ${Fmt.count(b.real)} kcal a day. An estimate.")
        if (b.weeks.size >= ScaleMath.WEEK_POINTS) {
            gap()
            var sel by remember { mutableStateOf<Int?>(null) }
            val dates = b.weeks.map { it.first }
            AirChart(
                ChartData(
                    ChartKind.LINE, b.weeks.map { it.second }, dates.map { "21 days to ${Fmt.date(it, today)}" }, dateTicks(dates),
                    "kcal a day", { Fmt.kcal(it) },
                    "Your real burn over the 21 days ending each Sunday, ${b.weeks.size} weeks, against the band's figure dashed.",
                    prev = b.bandWeeks,
                ),
                sel, { sel = it }, plot = 160.dp,
            )
            gap(8)
            Legend(listOf(air.series to "Worked out", air.seriesPrev to "Band"), dashedLast = true)
        }
    }
}

/** "8,900 · 6,100" for a row's weekday and weekend values. */
private fun leakValue(r: ScaleLeakRow): String {
    fun f(v: Double) = when (r.key) {
        "steps" -> Fmt.count(v)
        "window" -> Fmt.dur((v * 60).roundToInt())
        "gap" -> Fmt.change(v, 0, "kcal")
        else -> Fmt.kcal(v)
    }
    return if (!r.shown) "–" else "${f(r.wd!!)} · ${f(r.we!!)}"
}

@Composable
private fun WeekendSection(l: ScaleLeak?) {
    l ?: return
    val today = DayClock.today(LocalClock.current)
    Section("Weekdays and weekends", LEAK_INFO) {
        if (l.rows.none { it.shown }) {
            EmptyBlock("Needs ${ScaleMath.MIN_WD} weekdays and ${ScaleMath.MIN_WE} weekend days with data in the last ${ScaleMath.WEEKS} full weeks, ${Fmt.date(l.from, today)} to ${Fmt.date(l.to, today)}.")
            return@Section
        }
        ScaleMath.leakLine(l)?.let { T("$it.", AirType.bodyStrong); gap(4) }
        ScaleMath.leakSum(l)?.let { Note("$it.") ; gap(8) }
        Note("Weekday · weekend, a day, ${Fmt.date(l.from, today)} to ${Fmt.date(l.to, today)}.")
        gap(4)
        ValueRows(l.rows.map { r ->
            Triple(r.title, if (r.shown) "${r.wdN} · ${r.weN} days" else "too few: ${r.wdN} · ${r.weN} days", leakValue(r))
        } + listOf(bumpRow(l)))
    }
}

private fun bumpRow(l: ScaleLeak): Triple<String, String?, String> =
    if (l.bump != null) Triple("Monday weigh-in bump", "Monday against the Friday before, ${l.bumpN} weeks", Fmt.change(l.bump, 1, "kg"))
    else Triple("Monday weigh-in bump", "needs ${ScaleMath.BUMP_MIN} weeks with both weigh-ins · ${l.bumpN} so far", "–")

// ---------------------------------------------------------------- Weight: R2, R3, R4, R10

/** Activity > Weight, between Trend and Add a weigh-in: R2 plateau check, R3 waist, R4 fat and lean, R10 weigh-in routine. */
@Composable
fun ScaleWeightSections(s: UiState) {
    val u = s.out.scale
    if (!u.ready || s.past) return
    PlateauSection(u.res)
    WaistSection(s, u)
    FatLeanSection(u)
    RoutineSection(s, u)
}

private fun stretchRows(a: ScaleStretch, b: ScaleStretch): List<Triple<String, String?, String>> {
    fun pair(x: Double?, y: Double?, f: (Double) -> String) = "${x?.let(f) ?: "–"} → ${y?.let(f) ?: "–"}"
    return listOf(
        Triple("Weight trend", null, pair(a.perWeek, b.perWeek, ::kgWeek)),
        Triple("Steps, a day", null, pair(a.steps, b.steps) { Fmt.count(it) }),
        Triple("Eaten, a day", "on the days logged", pair(a.eaten, b.eaten) { Fmt.kcal(it) }),
        Triple("Days logged", "of 14", "${a.logged} → ${b.logged}"),
        Triple("Sleep, a night", null, pair(a.sleep, b.sleep) { Fmt.dur(it.roundToInt()) }),
    )
}

@Composable
private fun PlateauSection(res: ScaleRes?) {
    res ?: return
    val today = DayClock.today(LocalClock.current)
    Section("Plateau check", PLATEAU_INFO) {
        val p = res.plateau
        if (p == null) { EmptyBlock("Needs weigh-ins: the check reads the last ${ScaleMath.FLAT_DAYS} days of your weight trend."); return@Section }
        when (p.state) {
            ScalePlateauState.THIN -> EmptyBlock("Needs ${ScaleMath.FLAT_DAYS} days of trend with ${ScaleMath.FLAT_WEIGHS} weigh-ins in them · ${p.weighs} days with a weigh-in in the last ${ScaleMath.FLAT_DAYS}.")
            ScalePlateauState.MOVING -> {
                T("Not stalled: your weigh-ins moved ${kgWeek(p.now.perWeek!!)} over the last ${ScaleMath.FLAT_DAYS} days.", AirType.bodyStrong)
            }
            ScalePlateauState.NO_GAP -> {
                T("Flat: ${kgWeek(p.now.perWeek!!)} over the last ${ScaleMath.FLAT_DAYS} days.", AirType.bodyStrong)
                gap(4)
                Note(
                    if (p.gapDays < ScaleMath.GAP_DAYS || p.gap == null) "Whether it should fall needs ${ScaleMath.GAP_DAYS} days with food logged and the band's calories · ${p.gapDays} so far."
                    else "Your logged gap is ${Fmt.change(p.gap, 0, "kcal")} a day over ${p.gapDays} days: too small to expect a fall (it takes ${Fmt.num(ScaleMath.GAP_FALL)} kcal or lower), so this is not a stall.",
                )
            }
            ScalePlateauState.PLATEAU -> {
                T("Stalled: ${kgWeek(p.now.perWeek!!)} for ${ScaleMath.FLAT_DAYS} days while your logged gap is ${Fmt.change(p.gap!!, 0, "kcal")} a day (${p.gapDays} days).", AirType.bodyStrong)
                gap(8)
                val b = p.before
                if (b == null) Note("No 14 days of falling trend in your kept weigh-ins yet to compare with.")
                else {
                    Note("Then (${Fmt.date(b.from, today)} to ${Fmt.date(b.to, today)}, your last losing stretch) → the last ${ScaleMath.FLAT_DAYS} days:")
                    gap(4)
                    ValueRows(stretchRows(b, p.now))
                    gap(4)
                    Note("What changed, not why: a pattern to look at, not a cause.")
                }
            }
        }
    }
}

@Composable
private fun WaistSection(s: UiState, u: ScaleUi) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val today = DayClock.today(LocalClock.current)
    val w = u.res?.waist ?: ScaleMath.waist(u.waists, null, s.out.pref(ScaleKeys.R3_HEIGHT)?.toDoubleOrNull())
    Section("Waist", WAIST_INFO) {
        if (w.entries.isEmpty()) Note("Type a tape measure once a week. The waist often moves when the scale stalls, which keeps a cut honest.")
        else {
            val last = w.entries.last()
            ValueUnit(Fmt.num(last.second, 1), "cm")
            Note("${Fmt.date(last.first, today)} · ${w.entries.size} ${if (w.entries.size == 1) "entry" else "entries"}" +
                (w.perMonth?.let { " · ${Fmt.change(it, 1, "cm")} a month" } ?: " · the trend shows from 3 entries over 2 weeks"))
            w.ratio?.let { r ->
                gap(8)
                // 5.2 row 16 (C-48 b): the side said is the side of the number shown; near the line a third decimal ("0.499")
                val (rs, dec) = waistShown(r)
                T("Waist to height ${Fmt.num(r, dec)}: ${if (rs < ScaleMath.WAIST_LINE - 1e-9) "under" else "at or over"} the 0.5 guideline.", AirType.bodyStrong)
                Note("Height ${Fmt.num(w.height!!, 0)} cm, ${w.heightFrom}.")
            }
            if (w.entries.size >= 2) {
                gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                val es = w.entries.takeLast(12)
                val h = w.height
                AirChart(
                    if (h != null) ChartData(
                        ChartKind.LINE, es.map { it.second / h }, es.map { Fmt.date(it.first, today) }, dateTicks(es.map { it.first }),
                        "waist to height", { Fmt.num(it, 2) }, "Your waist divided by your height, ${es.size} entries, against the 0.5 guideline.",
                        goal = ScaleMath.WAIST_LINE, goalLabel = "0.5",
                    ) else ChartData(
                        ChartKind.LINE, es.map { it.second }, es.map { Fmt.date(it.first, today) }, dateTicks(es.map { it.first }),
                        "cm", { Fmt.num(it, 1) + " cm" }, "Your waist, ${es.size} entries.",
                    ),
                    sel, { sel = it }, plot = 160.dp,
                )
            }
        }
        gap()
        var cm by remember { mutableStateOf("") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            NumField(cm, { cm = it }, "Waist, cm", Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            TonalButton("Add", Icons.Rounded.Add, Modifier.widthIn(min = 96.dp)) { ScaleMath.cleanCm(cm)?.let { a.out(OutCmd.Scale(ScaleCmd.AddWaist(it, today))) }; cm = "" }
        }
        if (w.height == null) {
            gap(8)
            var h by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                NumField(h, { h = it }, "Height, cm", Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                TonalButton("Set", modifier = Modifier.widthIn(min = 96.dp)) { ScaleMath.cleanCm(h, 100.0, 250.0)?.let { a.out(OutCmd.Scale(ScaleCmd.Height(it))) }; h = "" }
            }
            gap(4)
            Note("For the waist-to-height ratio; Health Connect's height is used when an app saved one.")
        }
        gap(8)
        RowGroup {
            SwitchRow("Weekly tape reminder", "On the weekday of your last entry", s.out.on(ScaleKeys.R3_NUDGE), Icons.Rounded.Straighten) {
                a.out(OutCmd.Switch(ScaleKeys.R3_NUDGE, it))
            }
            if (w.entries.isNotEmpty()) {
                Divider(56.dp)
                ListRow("All entries", "${w.entries.size} kept on this phone", chevron = true) { nav.open(R_WAIST) }
            }
        }
    }
}

@Composable
private fun FatLeanSection(u: ScaleUi) {
    val res = u.res ?: return
    val today = DayClock.today(LocalClock.current)
    Section("Fat and lean", FAT_INFO) {
        val f = res.split
        if (res.fats == 0 || f == null) {
            Note("Shows when a smart scale saves body fat to Health Connect: fat and lean kilos as two smoothed lines." +
                if (!u.hcAllowed) " Health Connect's weight read is off." else "")
            return@Section
        }
        if (!f.shown) {
            EmptyBlock("Needs ${ScaleMath.SPLIT_MIN} weigh-ins with body fat over ${ScaleMath.SMOOTH} days or more · ${f.pts.size} so far.")
            return@Section
        }
        ScaleMath.splitLine(f, today)?.let { T("$it.", AirType.bodyStrong) }
        val last = f.smooth.last()
        gap(8)
        ValueRows(listOf(
            Triple("Fat now", "smoothed over ${ScaleMath.SMOOTH} days", Fmt.kg(last.second)),
            Triple("Lean now", "everything else: muscle, water, bone", Fmt.kg(last.third)),
        ))
        if (f.smooth.size >= 2) {
            val dates = f.smooth.map { it.first }
            for ((name, vals) in listOf("Fat" to f.smooth.map { it.second }, "Lean" to f.smooth.map { it.third })) {
                gap()
                var sel by remember { mutableStateOf<Int?>(null) }
                // at least 2 kg tall, so a change of a few hundred grams is not drawn as a cliff
                val mid = (vals.min() + vals.max()) / 2
                val half = maxOf(1.0, (vals.max() - vals.min()) * 0.6)
                AirChart(
                    ChartData(ChartKind.LINE, vals, dates.map { Fmt.date(it, today) }, dateTicks(dates), "$name, kg", { Fmt.kg(it) },
                        "$name kilos smoothed over ${ScaleMath.SMOOTH} days, ${dates.size} weigh-ins with body fat.",
                        yMin = kotlin.math.floor(mid - half), yMax = kotlin.math.ceil(mid + half)),
                    sel, { sel = it }, plot = 120.dp,
                )
            }
        }
        gap(8)
        Note("Body fat from ${f.origin ?: "a scale app"}: the scale's own estimate times your weight.")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutineSection(s: UiState, u: ScaleUi) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val today = DayClock.today(LocalClock.current)
    val r = u.res?.routine ?: return
    Section("Weigh-in routine", ROUTINE_INFO) {
        if (r.usual == null) Note("Your usual weigh-in time shows after ${ScaleMath.ROUTINE_MIN} weigh-ins with a time · ${r.n} so far.")
        else {
            ValueRows(listOf(
                Triple("Your usual time", "the middle of your last ${r.n} weigh-ins", Fmt.clock(r.usual)),
                Triple("Outside your routine", "more than 2 h from it", "${r.outside.size}"),
                Triple("Kept out of the trend", "tap Include to keep one in", "${r.skip.size}"),
            ))
            r.outside.take(3).forEach { w ->
                gap(8)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T("${Fmt.date(dayOf(w.t), today)}, ${clockOf(w.t)} · ${Fmt.kg(w.kg)}", AirType.body, Modifier.weight(1f))
                    Chip(if (w.t in r.skip) "Include" else "Included", w.t !in r.skip) { a.out(OutCmd.Scale(ScaleCmd.Include(w.t, w.t in r.skip))) }
                }
            }
        }
        u.res?.leak?.let { l -> l.bump?.let { b -> gap(8); Note("Monday weigh-in bump: ${Fmt.change(b, 1, "kg")} against the Friday before (${l.bumpN} weeks).") } }
        gap(8)
        RowGroup {
            SwitchRow(
                "Weigh-in nudge",
                r.nudgeAt?.let { "Daily at ${Fmt.clock(it)}, 15 min after your band's usual wake time; not on a day you weighed" }
                    ?: "Needs 7 nights from your band for your usual wake time · ${r.nights} so far",
                s.out.on(ScaleKeys.R10_NUDGE), Icons.Rounded.NotificationsActive,
            ) { a.out(OutCmd.Switch(ScaleKeys.R10_NUDGE, it)) }
            if (r.usual != null) {
                Divider(56.dp)
                ListRow("All weigh-ins outside your routine", "${r.outside.size} in the period your usual time comes from", chevron = true) { nav.open(R_ROUTINE) }
            }
        }
    }
}

// ---------------------------------------------------------------- the screens

/** A Scale screen by its id ("x48:scale..."). */
@Composable
fun ScaleScreen(id: String, s: UiState) {
    when (id) {
        "scale/routine" -> RoutineScreen(s)
        "scale/waist" -> WaistScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

@Composable
private fun RoutineScreen(s: UiState) {
    val a = LocalActs.current
    val today = DayClock.today(LocalClock.current)
    val u = s.out.scale
    val r = u.res?.routine
    val usual = r?.usual
    DetailScreen("Weigh-in routine", ROUTINE_INFO) {
        if (r == null || usual == null) { EmptyBlock("Your usual weigh-in time shows after ${ScaleMath.ROUTINE_MIN} weigh-ins with a time · ${r?.n ?: 0} so far."); return@DetailScreen }
        Section("Your usual time") {
            ValueUnit(Fmt.clock(usual), "")
            Note("The middle clock time of your last ${r.n} weigh-ins. Weigh-ins more than 2 h from it are kept out of the trend unless included.")
        }
        Section("Outside your routine") {
            if (r.outside.isEmpty()) { EmptyBlock("None: every weigh-in of the period is within 2 hours of your usual time."); return@Section }
            RowGroup {
                r.outside.forEachIndexed { i, w ->
                    if (i > 0) Divider()
                    val out = w.t in r.skip
                    ListRow(
                        "${Fmt.date(dayOf(w.t), today)}, ${clockOf(w.t)} · ${Fmt.kg(w.kg)}",
                        (if (w.typed) "Typed here" else "From ${w.origin ?: "Health Connect"}") + " · " + (if (out) "kept out of the trend" else "in the trend"),
                        trailing = { TextButton(if (out) "Include" else "Keep out") { a.out(OutCmd.Scale(ScaleCmd.Include(w.t, out))) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun WaistScreen(s: UiState) {
    val a = LocalActs.current
    val today = DayClock.today(LocalClock.current)
    val es = s.out.scale.waists
    DetailScreen("Waist entries", WAIST_LIST_INFO) {
        Section("Your entries") {
            if (es.isEmpty()) { EmptyBlock("No waist entries yet. Add one on Weight."); return@Section }
            RowGroup {
                es.reversed().forEachIndexed { i, (d, cm) ->
                    if (i > 0) Divider()
                    ListRow(Fmt.date(d, today), null, value = "${Fmt.num(cm, 1)} cm", trailing = { TextButton("Remove") { a.out(OutCmd.Scale(ScaleCmd.RemoveWaist(d))) } })
                }
            }
        }
    }
}

/**
 * 5.2 row 16 (C-48 b): the waist-to-height ratio as the screen writes it, and its decimals: two, or three within 0.005
 * of the 0.5 line, so 89.9 cm over 180 cm reads "0.499: under", never "0.50: under".
 */
internal fun waistShown(r: Double): Pair<Double, Int> {
    val dec = if (kotlin.math.abs(r - ScaleMath.WAIST_LINE) < 0.005) 3 else 2
    return YourUsual.shown(r, YourUsual.step(dec)) to dec
}
