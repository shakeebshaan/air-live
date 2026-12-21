package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * Air Live 4.11 fork R on screen: O11 the blood pressure card (Heart tab, only once a reading exists) and its screen (the
 * readings, the 7-day home routine, type a reading), O16 the blood tests card (Trends) and screen (each marker over time
 * against its report's own range, type a result), O12 the doctor sheet (Trends card, Settings > Band and data, a preview of
 * exactly what the page holds, make the PDF, share it yourself). The numbers and your usual range only: no category words,
 * no verdict, no colour that judges.
 */

private const val R_BP = "records/bp"
private const val R_BP_ADD = "records/bp/add"
private const val R_LABS = "records/labs"
private const val R_LAB_ADD = "records/labs/add"
private const val R_SHEET = "records/sheet"

private val BP_INFO = InfoText(
    what = "Blood pressure readings from your cuff, typed here or saved by the cuff's own app to Health Connect.",
    how = "Every reading is shown as the cuff gave it. A typed reading with the same two numbers as an app's reading within " +
        "5 minutes is the same reading and is counted once. Your usual range is the middle half of each number over the last " +
        "30 days (the 25th to 75th percentile), from 5 readings.",
    from = "Your cuff: typed by you, or read from Health Connect (any app that saves blood pressure there). Kept on this phone.",
    good = "The numbers and your usual range only. A reading straight after effort, coffee or talking reads higher; the home " +
        "routine below keeps the conditions the same.",
)

private val USUAL_INFO = InfoText(
    what = "Your usual blood pressure range: the middle half of your own readings over the last 30 days.",
    how = "The readings of the last 30 days are put in order for each number; the range runs from the one a quarter of the way " +
        "up to the one three quarters of the way up. It shows from 5 readings.",
    from = "Your cuff's readings (typed or from Health Connect). Worked out on this phone.",
    good = "It describes your own readings, not what they should be.",
)

private val BP_ADD_INFO = InfoText(
    what = "Type a blood pressure reading as your cuff shows it: the upper and lower number, and the pulse if you like.",
    how = "The reading is kept with the day and time you set. A home cuff shows 60 to 260 for the upper number and 30 to 160 " +
        "for the lower one; anything else is not kept.",
    from = "You, from your cuff. Kept on this phone.",
)

private val ROUTINE_INFO = InfoText(
    what = "The home routine for blood pressure: two readings a minute apart, morning and evening, for 7 days.",
    how = "Each day has a morning slot (04:00 to 12:00) and an evening slot (16:00 to 24:00); readings taken in them count. " +
        "The averages use days 2 to 7: day 1 is left out, as the home routine does, because first readings tend to run high. " +
        "They show from ${Recs.RESULT_MIN} readings, beside the band's resting heart rate and your nights' sleep of the same days.",
    from = "Your cuff's readings; resting heart rate and sleep from your band through Health Connect.",
    good = "Sit for 5 minutes first, back supported, feet flat, the cuffed arm resting at heart height, no coffee or smoking in the half hour before.",
)

private val ROUTINE_RESULT_INFO = InfoText(
    what = "The averages of the home routine: each finished week's readings from days 2 to 7.",
    how = "The mean of the upper and of the lower numbers of the readings taken in the routine's slots on days 2 to 7, with " +
        "how many there were; beside them the average of the band's resting heart rate and of your nights asleep on those days.",
    from = "Your cuff's readings; resting heart rate and sleep from your band. Worked out on this phone.",
    good = "Weeks compare best when the cuff, the arm and the times stay the same.",
)

private val LABS_INFO = InfoText(
    what = "Results typed from your lab reports, each with the range printed on that report.",
    how = "Each marker's results are drawn over time; the shaded band is the newest report's own range. A result is marked " +
        "only when it lies above or below the range printed on its own report. Labs use different ranges and units, so each " +
        "result keeps its own.",
    from = "You, from your lab reports. Kept on this phone.",
    good = "Air Live says nothing more about a result: what it means is for you and your doctor.",
)

private val LAB_ADD_INFO = InfoText(
    what = "Type a result from a lab report: the marker, the value, the unit and the range as printed.",
    how = "Pick the marker (or Other with its name), type the value and the unit exactly as the report prints them, and the " +
        "report's own low and high ends. Leave an end blank when the report has none.",
    from = "You, from your lab report. Kept on this phone.",
)

private val SHEET_INFO = InfoText(
    what = "One page for a doctor: your own numbers over the dates you pick, made on this phone as a PDF.",
    how = "For each number: the average, the lowest and highest day, the days behind it and its direction (the second half of " +
        "the range against the first; steady within a small band per number: resting heart rate 2 bpm, HRV 3 ms, breathing " +
        "and SpO2 0.5, sleep 15 minutes, weight 0.5 kg, active minutes 5). Active minutes are counted as on MOVE > Active minutes: a " +
        "band minute at 40 to 59 % of your heart rate reserve counts once, 60 % or more twice, on whole days the band was worn " +
        "8 hours or more (today is left out until it is over). Bed-time regularity is the spread (standard deviation) of bed times. Blood pressure, blood " +
        "tests and your notes on the heart graph are added when there are some in the range.",
    from = "Your band through Health Connect, your scale app or typed weights, your cuff and lab reports as typed. Made on this phone.",
    good = "Nothing is scored and nothing is sent: the page leaves the phone only when you share it.",
)

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

private fun plural(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

/** The end of the day shown (a past day) or now. */
@Composable
private fun upTo(s: UiState): Long {
    val clock = LocalClock.current
    return s.hist.past?.date?.let { it.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1 } ?: clock.millis()
}

@Composable
private fun whenWords(t: Long): String {
    val z = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())
    return Fmt.date(z.toLocalDate(), LocalDate.now(LocalClock.current)) + " " + Fmt.clock(z.toLocalTime())
}

private fun srcWords(r: BpReading): String = r.src ?: "typed"

private fun usualWords(u: BpUsual): String = "${Fmt.range(u.sysLo, u.sysHi)} / ${Fmt.range(u.diaLo, u.diaHi)}"

// ---------------------------------------------------------------- O11 on the Heart tab

/** Heart tab, before Heart tests: shown only once a reading exists. */
@Composable
fun BloodPressureCard(s: UiState) {
    val r = s.out.records
    if (!r.ready) return
    val nav = LocalNav.current
    val all = r.bp
    val end = upTo(s)
    val last = Recs.latest(all, end) ?: return
    val u = Recs.usual(all, end)
    SummaryCard(
        Icons.Rounded.Favorite, "Blood pressure", "${last.sys}/${last.dia}", "mmHg",
        line = listOfNotNull(whenWords(last.t), srcWords(last), u?.let { "your usual ${usualWords(it)}" }).joinToString(" · "),
    ) { nav.open(X411.ROUTE + R_BP) }
}

// ---------------------------------------------------------------- O16 and O12 on Trends, O12 in Band and data

@Composable
fun BloodTestsTrendsCard(s: UiState) {
    val r = s.out.records
    if (!r.ready) return
    val nav = LocalNav.current
    val sum = Recs.labSum(r.labs)
    val today = LocalDate.now(LocalClock.current)
    SummaryCard(
        Icons.Rounded.Science, "Blood tests", sum?.markers?.toString(), if (sum?.markers == 1) "marker" else "markers",
        line = sum?.let { x ->
            "Newest report ${Fmt.date(x.newest, today)} · " +
                if (x.outside == 0) "none outside its report's range" else "${x.outside} outside the report's range"
        },
        state = if (sum == null) CardState.Empty("Type results from a lab report, each with the range printed on it") else CardState.Normal,
    ) { nav.open(X411.ROUTE + R_LABS) }
}

@Composable
fun DoctorSheetTrendsCard(s: UiState) {
    val r = s.out.records
    if (!r.ready) return
    val nav = LocalNav.current
    val last = r.made.firstOrNull()
    val today = LocalDate.now(LocalClock.current)
    SummaryCard(
        Icons.Rounded.Description, "Doctor sheet", null,
        line = last?.let { "Last made ${Fmt.date(Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()).toLocalDate(), today)} · ${Recs.rangeWords(it.from, it.to)}" }
            ?: "One page of your numbers for any dates, made on this phone",
    ) { nav.open(X411.ROUTE + R_SHEET) }
}

/** Settings > Band and data, after the strap's section. */
@Composable
fun DoctorSheetSection(s: UiState) {
    val nav = LocalNav.current
    Section("For your doctor") {
        RowGroup {
            ListRow("Doctor sheet", "One PDF page for any dates; only you send it", Icons.Rounded.Description, chevron = true) { nav.open(X411.ROUTE + R_SHEET) }
            Divider()
            ListRow("Blood pressure", plural(s.out.records.bp.size, "reading") + " · typed or from a cuff app", Icons.Rounded.Favorite, chevron = true) { nav.open(X411.ROUTE + R_BP) }
            Divider()
            ListRow("Blood tests", plural(s.out.records.labs.size, "result") + " typed from lab reports", Icons.Rounded.Science, chevron = true) { nav.open(X411.ROUTE + R_LABS) }
        }
    }
}

// ---------------------------------------------------------------- the screens

/** A 4.11 fork R screen ("x411:records..."). */
@Composable
fun RecordsScreen(id: String, s: UiState) {
    when (id) {
        R_BP -> BpScreen(s)
        R_BP_ADD -> BpAddScreen(s)
        R_LABS -> LabsScreen(s)
        R_LAB_ADD -> LabAddScreen(s)
        R_SHEET -> SheetScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---- O11

@Composable
private fun BpScreen(s: UiState) {
    val r = s.out.records
    val nav = LocalNav.current
    val a = LocalActs.current
    val zone = ZoneId.systemDefault()
    val end = upTo(s)
    val all = r.bp.filter { it.t <= end }
    val today = s.hist.past?.date ?: LocalDate.now(LocalClock.current)
    DetailScreen("Blood pressure", BP_INFO) {
        val last = all.lastOrNull()
        val u = Recs.usual(all, end)
        Section("Your numbers", USUAL_INFO) {
            if (last == null) {
                EmptyBlock("No readings yet. Type one from your cuff, or let your cuff's app save to Health Connect.")
            } else {
                NumRows(listOfNotNull(
                    Triple("Latest", "${whenWords(last.t)} · ${srcWords(last)}" + (last.pulse?.let { " · pulse $it" } ?: ""), "${last.sys}/${last.dia} mmHg"),
                    Triple("Your usual range", u?.let { "middle half of ${plural(it.n, "reading")}, last ${Recs.USUAL_DAYS} days" }
                        ?: "shows from ${Recs.USUAL_MIN} readings in ${Recs.USUAL_DAYS} days", u?.let { usualWords(it) } ?: "–"),
                ))
            }
            Gap()
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledButton("Type a reading", Icons.Rounded.Add) { nav.open(X411.ROUTE + R_BP_ADD) }
            }
            if (!r.hcAllowed) { Gap(8); Note("Readings a cuff app saves to Health Connect show here once Air Live may read blood pressure there (Settings > Permissions).") }
        }
        val recent = all.takeLast(30)
        if (recent.size >= 2) Section("Your readings") {
            BpChart("Upper number", recent.map { it.sys.toDouble() }, recent, u?.let { it.sysLo.toDouble() to it.sysHi.toDouble() })
            Gap()
            BpChart("Lower number", recent.map { it.dia.toDouble() }, recent, u?.let { it.diaLo.toDouble() to it.diaHi.toDouble() })
            Gap(8)
            Note("The last ${plural(recent.size, "reading")}; the band is your usual range.")
        }
        Section("Home routine", ROUTINE_INFO) { RoutineBlock(s, all, today, zone) }
        val done = r.routines.filter { !it.plusDays(Recs.ROUTINE_DAYS.toLong()).isAfter(today) }.reversed().take(5)
        if (done.isNotEmpty()) Section("Your routines", ROUTINE_RESULT_INFO) {
            val days = s.insight?.year.orEmpty().associateBy { it.date }
            RowGroup {
                done.forEachIndexed { i, st ->
                    if (i > 0) Divider()
                    val rt = Recs.routine(st, all, today, zone, days)
                    NumRow("Started ${Fmt.date(st, today)}", rt.result?.let { routineLine(it) } ?: "too few readings: ${rt.counted} of ${Recs.RESULT_MIN} in days 2 to 7",
                        rt.result?.let { "${it.sys.roundToInt()}/${it.dia.roundToInt()}" })
                }
            }
        }
        Section("All readings") {
            if (all.isEmpty()) { Note("None yet."); return@Section }
            RowGroup {
                all.reversed().take(60).forEachIndexed { i, x ->
                    if (i > 0) Divider()
                    ListRow(
                        "${x.sys}/${x.dia} mmHg", listOfNotNull(whenWords(x.t), srcWords(x), x.pulse?.let { "pulse $it" }, x.arm?.let { "$it arm" }).joinToString(" · "),
                        trailing = if (x.typed) ({ IconTarget(Icons.Rounded.Delete, "Delete the reading of ${whenWords(x.t)}") { a.out(OutCmd.Records(RecordsCmd.DeleteBp(x.t))) } }) else null,
                    )
                }
            }
            if (all.size > 60) { Gap(8); Note("The newest 60 of ${all.size}.") }
            Gap()
            OutlinedButton("Read Health Connect again") { a.out(OutCmd.Records(RecordsCmd.Refresh)) }
        }
    }
}

private fun routineLine(x: BpRoutineResult): String = listOfNotNull(
    "${plural(x.n, "reading")}, days 2 to 7",
    x.rest?.let { "resting ${Fmt.bpm(it)} (${plural(x.restN, "day")})" },
    x.asleep?.let { "asleep ${Fmt.dur(it.roundToInt())} (${plural(x.asleepN, "night")})" },
).joinToString(" · ")

@Composable
private fun BpChart(title: String, v: List<Double>, rs: List<BpReading>, usual: Pair<Double, Double>?) {
    var sel by remember(rs.size) { mutableStateOf<Int?>(null) }
    val zone = ZoneId.systemDefault()
    val dates = rs.map { Instant.ofEpochMilli(it.t).atZone(zone) }
    val step = maxOf(1, (rs.size + 3) / 4)
    T(title, AirType.label, color = air.text2)
    Gap(4)
    AirChart(
        ChartData(
            ChartKind.LINE, v, dates.map { "${Fmt.dayMonth(it.toLocalDate())} ${Fmt.clock(it.toLocalTime())}" },
            (rs.size - 1 downTo 0 step step).map { it to Fmt.dayMonth(dates[it].toLocalDate()) }.reversed(),
            "mmHg", { Fmt.num(it) }, "$title of the last ${rs.size} readings, from ${v.min().toInt()} to ${v.max().toInt()} mmHg",
            usual = usual, usualLabel = usual?.let { "your usual" },
        ),
        sel, { sel = it }, plot = 160.dp,
    )
}

@Composable
private fun RoutineBlock(s: UiState, all: List<BpReading>, today: LocalDate, zone: ZoneId) {
    val a = LocalActs.current
    val r = s.out.records
    val run = Recs.running(r.routines, today)
    if (run == null) {
        T("Seven days, morning and evening: two readings a minute apart each time. The averages leave day 1 out.", AirType.body)
        Gap()
        if (!s.past) FilledButton("Start the routine today") { a.out(OutCmd.Records(RecordsCmd.StartRoutine)) }
        return
    }
    val rt = Recs.routine(run, all, today, zone, s.insight?.year.orEmpty().associateBy { it.date })
    T("Day ${rt.today + 1} of ${Recs.ROUTINE_DAYS} · ${rt.done} of ${Recs.ROUTINE_DAYS * 2 * Recs.PER_SLOT} readings", AirType.bodyStrong)
    Gap(8)
    RoutineGrid(rt)
    Gap()
    val res = rt.result
    if (res == null) Note("The averages show from ${Recs.RESULT_MIN} readings in days 2 to 7 · ${rt.counted} so far.")
    else NumRows(listOf(Triple("Averages so far", routineLine(res), "${res.sys.roundToInt()}/${res.dia.roundToInt()} mmHg")))
    Gap()
    RowGroup {
        SwitchRow("Remind me at 07:00 and 21:00", "While the routine runs; off by default", s.out.on(Recs.REMIND_KEY)) { on ->
            a.out(OutCmd.Switch(Recs.REMIND_KEY, on))
        }
    }
    Gap()
    if (!s.past) OutlinedButton("Stop the routine") { a.out(OutCmd.Records(RecordsCmd.StopRoutine)) }
}

/** 7 days x morning / evening: each cell says how many of its 2 readings are in (never colour alone). */
@Composable
private fun RoutineGrid(rt: BpRoutine) {
    val c = air
    fun fill(d: Int, slot: BpSlot) = minOf(rt.fills.firstOrNull { it.day == d && it.slot == slot }?.n ?: 0, Recs.PER_SLOT)
    // above 1.3x text the 7 x 2 grid has no room: one row a day instead
    if (LocalDensity.current.fontScale > 1.3f) {
        RowGroup {
            for (d in 0 until Recs.ROUTINE_DAYS) {
                if (d > 0) Divider()
                ListRow("Day ${d + 1}" + if (d == rt.today) ", today" else "",
                    BpSlot.entries.joinToString(" · ") { "${it.word.lowercase()} ${fill(d, it)} of ${Recs.PER_SLOT}" })
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(84.dp))
            for (d in 0 until Recs.ROUTINE_DAYS) {
                T("${d + 1}", if (d == rt.today) AirType.bodyStrong else AirType.secondary, Modifier.weight(1f), color = if (d == rt.today) c.text else c.text2, align = TextAlign.Center)
            }
        }
        for (slot in BpSlot.entries) {
            Gap(6)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                T(slot.word, AirType.secondary, Modifier.width(84.dp), color = c.text2)
                for (d in 0 until Recs.ROUTINE_DAYS) {
                    val n = fill(d, slot)
                    val full = n >= Recs.PER_SLOT
                    Box(
                        Modifier.weight(1f).padding(horizontal = 2.dp).heightIn(min = 40.dp).clip(Radius.sm)
                            .background(if (full) c.accentC else c.surface).border(1.dp, if (d == rt.today) c.accent else c.outline, Radius.sm)
                            .semantics { contentDescription = "Day ${d + 1} ${slot.word.lowercase()}: ${minOf(n, Recs.PER_SLOT)} of ${Recs.PER_SLOT} readings" },
                        contentAlignment = Alignment.Center,
                    ) {
                        T("${minOf(n, Recs.PER_SLOT)}/${Recs.PER_SLOT}", AirType.secondary, color = if (full) c.onAccentC else c.text2)
                    }
                }
            }
        }
    }
}

@Composable
private fun BpAddScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val zone = ZoneId.systemDefault()
    val now = Instant.ofEpochMilli(clock.millis()).atZone(zone)
    val today = now.toLocalDate()
    var sys by rememberSaveable { mutableStateOf("") }
    var dia by rememberSaveable { mutableStateOf("") }
    var pulse by rememberSaveable { mutableStateOf("") }
    var arm by rememberSaveable { mutableStateOf(2) }
    var back by rememberSaveable { mutableStateOf(0) }
    var minute by rememberSaveable { mutableStateOf((now.hour * 60 + now.minute) / 5 * 5) }
    DetailScreen("Type a reading", BP_ADD_INFO) {
        Section("The cuff's numbers") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NumBox(sys, { sys = it.filter(Char::isDigit).take(3) }, "Upper", "Upper number", Modifier.weight(1f))
                T("/", AirType.titleM, Modifier.padding(horizontal = 12.dp))
                NumBox(dia, { dia = it.filter(Char::isDigit).take(3) }, "Lower", "Lower number", Modifier.weight(1f))
                T("mmHg", AirType.secondary, Modifier.padding(start = 12.dp), color = air.text2)
            }
            Gap()
            NumBox(pulse, { pulse = it.filter(Char::isDigit).take(3) }, "Pulse (optional)", "Pulse, optional", Modifier.fillMaxWidth())
            Gap()
            T("Arm", AirType.label, color = air.text2)
            Gap(4)
            ChoiceChips(listOf("Left", "Right", "Not said"), arm) { arm = it }
        }
        val day = today.minusDays(back.toLong())
        Section("When") {
            RowGroup {
                StepRow("Day", Fmt.date(day, today), { if (back < 30) back++ }, { if (back > 0) back-- })
                Divider()
                StepRow("Time", Fmt.clock(minute), { minute = (minute - 5 + 1440) % 1440 }, { minute = (minute + 5) % 1440 })
            }
        }
        val t = day.atStartOfDay(zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli()
        val problem = Recs.bpProblem(sys.toIntOrNull(), dia.toIntOrNull(), pulse.toIntOrNull()) ?: if (t > clock.millis()) "That time is still to come." else null
        if (problem != null && (sys.isNotEmpty() || dia.isNotEmpty())) { Note(problem); Gap() }
        FilledButton("Keep this reading") {
            if (problem == null) {
                a.out(OutCmd.Records(RecordsCmd.AddBp(BpReading(t, sys.toInt(), dia.toInt(), pulse.toIntOrNull(), listOf("left", "right", null)[arm]))))
                nav.back()
            }
        }
    }
}

// ---- O16

@Composable
private fun LabsScreen(s: UiState) {
    val r = s.out.records
    val nav = LocalNav.current
    val a = LocalActs.current
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("Blood tests", LABS_INFO) {
        val sum = Recs.labSum(r.labs)
        Section("Your results") {
            if (sum == null) EmptyBlock("No results yet. Type them from a lab report, each with the range printed on it.")
            else T("${plural(sum.entries, "result")} for ${plural(sum.markers, "marker")} · newest report ${Fmt.date(sum.newest, today)} · " +
                if (sum.outside == 0) "none of the newest outside its report's range" else "${sum.outside} of the newest outside the report's range", AirType.body)
            Gap()
            FilledButton("Type a result", Icons.Rounded.Add) { nav.open(X411.ROUTE + R_LAB_ADD) }
        }
        for ((_, es) in Recs.byMarker(r.labs)) {
            val newest = es.last()
            Section(newest.name) {
                if (es.size >= 2) {
                    var sel by remember(es.size) { mutableStateOf<Int?>(null) }
                    val rng = if (newest.low != null && newest.high != null) newest.low to newest.high else null
                    AirChart(
                        ChartData(
                            ChartKind.LINE, es.map { it.value }, es.map { Fmt.date(it.date, today) },
                            es.indices.filter { i -> es.size <= 5 || i % ((es.size + 3) / 4) == 0 || i == es.size - 1 }.map { it to Fmt.dayMonth(es[it].date) },
                            newest.unit, { Recs.num(Math.round(it * 100) / 100.0) }, "${newest.name}: ${es.size} results from ${Fmt.dayMonth(es.first().date)} to ${Fmt.dayMonth(newest.date)}",
                            usual = rng, usualLabel = rng?.let { "newest report's range" },
                        ),
                        sel, { sel = it }, plot = 150.dp,
                    )
                    Gap()
                }
                RowGroup {
                    es.reversed().forEachIndexed { i, e ->
                        if (i > 0) Divider()
                        NumRow(
                            Fmt.date(e.date, today), listOfNotNull(rangeWords(e), e.mark.words).joinToString(" · "),
                            "${Recs.num(e.value)} ${e.unit}",
                            trailing = { IconTarget(Icons.Rounded.Delete, "Delete the ${e.name} result of ${Fmt.date(e.date, today)}") { a.out(OutCmd.Records(RecordsCmd.DeleteLab(e.added))) } },
                        )
                    }
                }
            }
        }
    }
}

private fun rangeWords(e: LabEntry): String = when {
    e.low != null && e.high != null -> "report's range ${Recs.num(e.low)}–${Recs.num(e.high)}"
    e.low != null -> "report's range from ${Recs.num(e.low)}"
    e.high != null -> "report's range up to ${Recs.num(e.high)}"
    else -> "no range on the report"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LabAddScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    var pick by rememberSaveable { mutableStateOf(Recs.MARKERS.first().id) }
    var other by rememberSaveable { mutableStateOf("") }
    var value by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf(Recs.MARKERS.first().unit) }
    var low by rememberSaveable { mutableStateOf("") }
    var high by rememberSaveable { mutableStateOf("") }
    var back by rememberSaveable { mutableStateOf(0) }
    DetailScreen("Type a result", LAB_ADD_INFO) {
        Section("Marker") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in Recs.MARKERS) Chip(m.name, pick == m.id) { pick = m.id; unit = m.unit }
                Chip("Other", pick == Recs.OTHER) { pick = Recs.OTHER; unit = "" }
            }
            if (pick == Recs.OTHER) { Gap(); TextBox(other, { other = it.take(40) }, "Marker name", "Marker name", Modifier.fillMaxWidth()) }
        }
        Section("Result") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NumBox(value, { value = decimal(it) }, "Value", "Value", Modifier.weight(1f), KeyboardType.Decimal)
                Spacer(Modifier.width(12.dp))
                TextBox(unit, { unit = it.take(20) }, "Unit", "Unit as printed", Modifier.weight(1f))
            }
        }
        Section("The report's range") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NumBox(low, { low = decimal(it) }, "Low end", "Low end of the report's range", Modifier.weight(1f), KeyboardType.Decimal)
                T("–", AirType.titleM, Modifier.padding(horizontal = 12.dp))
                NumBox(high, { high = decimal(it) }, "High end", "High end of the report's range", Modifier.weight(1f), KeyboardType.Decimal)
            }
            Gap(8)
            Note("As printed on the report; leave an end blank when it has none.")
        }
        val date = today.minusDays(back.toLong())
        Section("Report date") {
            RowGroup {
                StepRow("Date", Fmt.date(date, today), { if (back < 3650) back++ }, { if (back > 0) back-- })
            }
            Gap(8)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton("A month earlier") { back = (back + 30).coerceAtMost(3650) }
                TextButton("A month later") { back = (back - 30).coerceAtLeast(0) }
            }
        }
        val name = if (pick == Recs.OTHER) other.trim() else Recs.marker(pick)?.name.orEmpty()
        val v = Recs.dec(value)
        val lo = Recs.dec(low)
        val hi = Recs.dec(high)
        val problem = Recs.labProblem(name, v, lo, hi)
        if (problem != null && value.isNotEmpty()) { Note(problem); Gap() }
        FilledButton("Keep this result") {
            if (problem == null && v != null) {
                a.out(OutCmd.Records(RecordsCmd.AddLab(LabEntry(clock.millis(), date, pick, name, v, unit.trim(), lo, hi))))
                nav.back()
            }
        }
    }
}

private fun decimal(s: String): String {
    val t = s.filter { it.isDigit() || it == '.' || it == ',' }.replace(',', '.')
    val i = t.indexOf('.')
    return (if (i < 0) t else t.substring(0, i + 1) + t.substring(i + 1).replace(".", "")).take(9)
}

// ---- O12

@Composable
private fun SheetScreen(s: UiState) {
    val r = s.out.records
    val a = LocalActs.current
    val clock = LocalClock.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(clock)
    val first = s.hist.store.first ?: s.insight?.year?.firstOrNull()?.date ?: today.minusDays(29)
    var span by rememberSaveable { mutableStateOf(1) }
    var cFrom by rememberSaveable { mutableStateOf(today.minusDays(29).toEpochDay()) }
    var cTo by rememberSaveable { mutableStateOf(today.toEpochDay()) }
    val (from, to) = when (span) {
        0 -> today.minusDays(6) to today
        1 -> today.minusDays(29) to today
        2 -> today.minusDays(89) to today
        else -> LocalDate.ofEpochDay(cFrom) to LocalDate.ofEpochDay(cTo)
    }
    LaunchedEffect(from, to) { a.out(OutCmd.Records(RecordsCmd.Prepare(from, to))) }
    val ex = r.extra?.takeIf { it.from == from && it.to == to }
    val year = s.insight?.year.orEmpty()
    val sheet = remember(from, to, year.size, year.lastOrNull(), r.bp.size, r.labs.size, ex, s.out.scale.weighIns.size) {
        val sh = Recs.sheet(from, to, year, s.out.scale.weighIns.map { it.t to it.kg }, ex?.active, r.bp, r.labs, ex?.notes.orEmpty(), zone)
        if (ex != null) sh else sh.copy(rows = sh.rows.map { if (it.kind == SheetKind.ACTIVE) it.copy(why = "being worked out on this phone") else it })
    }
    DetailScreen("Doctor sheet", SHEET_INFO) {
        Section("Dates") {
            Segmented(listOf("7 days", "30 days", "90 days", "Custom"), span) { span = it }
            if (span == 3) {
                Gap()
                RowGroup {
                    StepRow("From", Fmt.date(LocalDate.ofEpochDay(cFrom), today),
                        { if (cFrom > first.toEpochDay()) cFrom-- }, { if (cFrom < cTo) cFrom++ })
                    Divider()
                    StepRow("To", Fmt.date(LocalDate.ofEpochDay(cTo), today),
                        { if (cTo > cFrom) cTo-- }, { if (cTo < today.toEpochDay()) cTo++ })
                }
                Gap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton("From a month earlier") { cFrom = maxOf(first.toEpochDay(), cFrom - 30) }
                    TextButton("A month later") { cFrom = minOf(cTo, cFrom + 30) }
                }
                Gap(8)
                Note("Kept on this phone since ${Fmt.date(first, today)}.")
            }
        }
        Section("On the page") {
            Panel {
                T("Home numbers for a doctor", AirType.titleS)
                T(Recs.rangeWords(sheet.from, sheet.to), AirType.secondary, color = air.text2)
            }
            Gap(8)
            NumRows(sheet.rows.map { row ->
                if (row.n == 0) Triple(row.kind.label, row.why ?: "none in this range", "–")
                else Triple(
                    row.kind.label,
                    "lowest ${row.kind.fmt(row.low!!)} · highest ${row.kind.fmt(row.high!!)} · ${row.n} ${row.kind.per} · " + (row.dir?.word ?: "too few to give a direction"),
                    row.kind.fmt(row.avg!!),
                )
            })
            Gap(8)
            val reg = sheet.regular
            val bp = sheet.bp
            NumRows(listOf(
                Triple("Bed-time regularity", reg?.let { "spread of bed times over ${plural(it.nights, "night")}" } ?: "needs 5 nights in this range", reg?.let { Fmt.dur(it.bedSd) } ?: "–"),
                Triple("Blood pressure", bp?.let { "average of ${plural(it.n, "reading")} · upper ${Fmt.range(it.sysLo, it.sysHi)} · lower ${Fmt.range(it.diaLo, it.diaHi)}" } ?: "no readings in this range",
                    bp?.let { "${it.sys.roundToInt()}/${it.dia.roundToInt()}" } ?: "–"),
            ))
            Gap(8)
            if (sheet.labs.isNotEmpty()) {
                T("Blood tests", AirType.label, color = air.text2)
                Gap(4)
                NumRows(sheet.labs.map { e -> Triple(e.name, listOfNotNull(Fmt.date(e.date, today), rangeWords(e), e.mark.words).joinToString(" · "), "${Recs.num(e.value)} ${e.unit}") })
                Gap(8)
            } else { Note("No blood tests typed in this range."); Gap(8) }
            if (sheet.notes.isNotEmpty()) {
                T("Your notes", AirType.label, color = air.text2)
                Gap(4)
                NumRows(sheet.notes.map { n ->
                    val z = Instant.ofEpochMilli(n.t).atZone(zone)
                    Triple(n.words, null, "${Fmt.dayMonth(z.toLocalDate())} ${Fmt.clock(z.toLocalTime())}")
                })
                if (sheet.notesMore > 0) { Gap(4); Note("+${sheet.notesMore} older notes stay in the app.") }
                Gap(8)
            }
            Note("Footer on the page: \"Made by Air Live on this phone. Home readings, not a medical record.\"")
        }
        Section("Make it") {
            if (r.making) Note("Making the page…") else FilledButton("Make the PDF and share it", Icons.Rounded.Share) { a.out(OutCmd.Records(RecordsCmd.Make(from, to))) }
            r.note?.let { Gap(8); Note(it) }
            Gap(8)
            Note("Made on this phone; it leaves the phone only when you pick where to send it.")
        }
        if (r.made.isNotEmpty()) Section("Made before") {
            RowGroup {
                r.made.forEachIndexed { i, f ->
                    if (i > 0) Divider()
                    val at = Instant.ofEpochMilli(f.at).atZone(zone)
                    ListRow(
                        Recs.rangeWords(f.from, f.to), "made ${Fmt.date(at.toLocalDate(), today)} ${Fmt.clock(at.toLocalTime())}", Icons.Rounded.Description,
                        trailing = { IconTarget(Icons.Rounded.Share, "Share the sheet for ${Recs.rangeWords(f.from, f.to)} again") { a.out(OutCmd.Records(RecordsCmd.Resend(f.name))) } },
                    )
                }
            }
            Gap(8)
            Note("The newest ${Recs.KEEP_SHEETS} are kept on this phone.")
        }
    }
}

// ---------------------------------------------------------------- small inputs

@Composable
private fun NumBox(value: String, onChange: (String) -> Unit, hint: String, talk: String, modifier: Modifier = Modifier, kind: KeyboardType = KeyboardType.Number) {
    val c = air
    BasicTextField(
        value, onChange,
        modifier.heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md).padding(horizontal = 12.dp, vertical = 12.dp)
            .semantics { contentDescription = talk },
        textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(keyboardType = kind),
        decorationBox = { inner -> if (value.isEmpty()) T(hint, AirType.body, color = c.text2); inner() },
    )
}

@Composable
private fun TextBox(value: String, onChange: (String) -> Unit, hint: String, talk: String, modifier: Modifier = Modifier) =
    NumBox(value, onChange, hint, talk, modifier, KeyboardType.Text)

/** A row with a number: the usual ListRow, but above 1.3x text the number goes under the words so neither is squeezed. */
@Composable
private fun NumRow(title: String, sub: String?, value: String?, trailing: (@Composable RowScope.() -> Unit)? = null) {
    if (value == null || LocalDensity.current.fontScale <= 1.3f) { ListRow(title, sub, value = value, trailing = trailing); return }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T(title, AirType.body)
            T(value, AirType.bodyStrong)
            if (sub != null) T(sub, AirType.secondary, color = air.text2)
        }
        trailing?.let { Spacer(Modifier.width(12.dp)); it() }
    }
}

/** [ValueRows] with [NumRow]s. */
@Composable
private fun NumRows(rows: List<Triple<String, String?, String>>) = RowGroup {
    rows.forEachIndexed { i, (label, sub, value) ->
        if (i > 0) Divider()
        NumRow(label, sub, value)
    }
}

/** A row with a value and minus / plus (under the words at big text). */
@Composable
private fun StepRow(title: String, value: String, minus: () -> Unit, plus: () -> Unit) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    val stepper: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "Earlier $title", air.accent, minus)
            T(value, AirType.bodyStrong, Modifier.width(120.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "Later $title", air.accent, plus)
        }
    }
    if (!stacked) ListRow(title, null, trailing = { stepper() })
    else Column(Modifier.fillMaxWidth()) {
        ListRow(title, null)
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) { stepper() }
    }
}
