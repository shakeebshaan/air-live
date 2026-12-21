package app.small.airlive

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

// 4.8 fork F on screen: R5 protein and water, R6 meal clock and R7 cravings (Activity > Eating and fasting), R7's craving chip
// and R12's doses due today (Today > Quick log), R12 reminders (Settings > Alerts and reminders), and the screens
// "x48:food/meds" (medicines and supplements), "x48:food/med/<id>" (one item) and "x48:food/cravings".

private const val R_MEDS = X48.ROUTE + "food/meds"
private const val R_MED = X48.ROUTE + "food/med/"
private const val R_CRAVE = X48.ROUTE + "food/cravings"

private val INTAKE_INFO = InfoText(
    what = "Protein and water from the apps you log food and drink in, a day at a time, against the targets you set.",
    how = "Health Connect's nutrition records (the protein each one carries) and hydration records from any app, summed by the day " +
        "they start on, over the last ${FoodMath.INTAKE_DAYS} days. Two apps often hold copies of the same meals, so when more than " +
        "one app logged a day, the day is the one app with the most, never the apps added together. The protein target is the grams per kilo you pick times your " +
        "newest weigh-in; the water target is the litres you pick. A day is hit at or over its target; a day with nothing logged is " +
        "left out, never counted as zero.",
    from = "Health Connect: nutrition and hydration written by any app on this phone (read only), and your weigh-ins.",
    good = "Only what an app logged; protein needs differ from person to person, so the target is yours to set.",
)

private val CLOCK_INFO = InfoText(
    what = "How regular your first and last bites are, how far they move at weekends, and the late-eating days this month.",
    how = "Your first-bite and last-bite taps over the last ${FoodMath.CLOCK_DAYS} days (a day with neither uses its meal taps, the first " +
        "and the last; a tap before 04:00 counts for the evening before). Regular = the middle half of the clock times: half your days " +
        "fall between its edges. Weekends = the middle of Saturdays and Sundays minus the middle of the other days, from " +
        "${FoodMath.MIN_WEEKEND} weekend days and ${FoodMath.MIN_WEEKDAYS} weekdays. A late-eating day: the last bite came under 3 " +
        "hours before the band's sleep start that night. Shown from ${FoodMath.MIN_CLOCK} days with both taps.",
    from = "Your taps on Eating and fasting, and your band's sleep and heart rate through Health Connect. Worked out by Air Live.",
    good = "Rests on your taps: a day you forgot to tap is missing.",
)

private val CRAVE_INFO = InfoText(
    what = "When your cravings come, and what they follow: short nights, long fasts and stressed hours.",
    how = "Your craving taps of the last ${FoodMath.CRAVE_DAYS} days, by clock hour. Each condition is judged the same way for a craving " +
        "and for your days: a night under 6 hours asleep that ended that morning (against the days that followed one); 5 hours or more " +
        "since the last bite, meal tap or food you typed, told only when something was eaten in the 24 hours before (against every full " +
        "hour from 08:00 to 21:00 on days with an eating tap); ${FoodMath.STRESS_HOUR} or more stressed minutes in the hour before, the " +
        "band's rule for stressed minutes: heart 20 bpm or more over resting while still and awake, the hour told only with " +
        "${FoodMath.WORN_HOUR}+ worn minutes (against every full hour from 08:00 to 21:00). \"More often\" needs " +
        "${FoodMath.MORE_POINTS.toInt()} points over your days and the chance check (p under 0.05). From ${FoodMath.MIN_CRAVINGS} cravings.",
    from = "Your craving taps, your eating taps, and your band's sleep, heart rate and steps through Health Connect. Worked out by Air Live.",
    good = "A link, not a cause: a short night and a long fast often come together.",
)

private val MEDS_INFO = InfoText(
    what = "A log of the medicines and supplements you take: the times you set, the doses you log and the count left.",
    how = "Each item has its times and days. A dose logged for a time answers it; a dose taken with no time is matched to the nearest " +
        "planned one within 3 hours. Taken more than ${MedMath.LATE_MIN} minutes after its time = late; nothing logged " +
        "${MedMath.MISSED_MIN / 60} hours after = not logged. The count left goes down by one for each dose taken; running low = " +
        "${MedMath.LOW_DAYS} days or fewer at your planned rate.",
    from = "Only what you type and tap on this phone.",
    good = "A plain log, not advice: Air Live says nothing about doses or medicines.",
)

private val REMIND_INFO = InfoText(
    what = "Reminders at the times you set for each medicine or supplement, with Taken and Skip on the notification.",
    how = "One alarm for the next time of an item whose reminder is on, on the days you set; it may come a few minutes late while " +
        "the phone rests. A time already logged is not reminded. Each reminder is off until you switch it on.",
    from = "Your own list on this phone.",
    good = "A notification on a locked screen says only Air Live reminder; the name shows once the phone is unlocked.",
)

// ---------------------------------------------------------------- Activity > Eating and fasting

/** Activity > Eating and fasting, at the end: R5 protein and water, R6 meal clock, R7 craving log. */
@Composable
fun FoodEatingSections(s: UiState) {
    if (!s.out.food.ready) return
    IntakeSection(s)
    MealClockSection(s)
    CravingSection(s)
}

@Composable
internal fun IntakeSection(s: UiState) {
    val a = LocalActs.current
    val today = DayClock.today(LocalClock.current) // round 5 C-123: the day you live
    val i = s.out.food.intake
    val perKg = FoodMath.parseTarget(s.out.pref(FoodKeys.PER_KG), FoodMath.PER_KG)
    val waterT = FoodMath.parseTarget(s.out.pref(FoodKeys.WATER), FoodMath.WATER_L)
    val kg = s.burn.ins?.weight?.weighs?.lastOrNull()?.kg
    val pT = FoodMath.proteinTarget(perKg, kg)
    Section("Protein and water", INTAKE_INFO) {
        when {
            i == null -> { Note("Reading Health Connect…"); return@Section }
            !i.proteinOk && !i.waterOk -> {
                EmptyBlock("Needs Health Connect's nutrition and hydration reads. Turn them on in Settings > Permissions.")
                return@Section
            }
            !i.any -> {
                EmptyBlock("Nothing logged in the last ${FoodMath.INTAKE_DAYS} days. Any app that saves food with its protein, or water, to Health Connect fills this in.")
                Spacer(Modifier.height(8.dp))
                Targets(perKg, waterT, kg)
                return@Section
            }
        }
        val t = i!!.on(today)
        ValueRows(listOf(
            Triple("Protein today", pT?.let { "Target ${Fmt.num(it)} g, ${Fmt.num(perKg!!, 1)} g per kg" } ?: "No target set",
                t?.protein?.let { "${Fmt.num(it)} g" } ?: "None logged"),
            Triple("Water today", waterT?.let { "Target ${Fmt.num(it, 1)} L" } ?: "No target set", t?.water?.let { "${Fmt.num(it, 1)} L" } ?: "None logged"),
        ))
        val w = FoodMath.week(i, today, pT, waterT)
        val parts = listOfNotNull(
            if (pT != null) "protein hit on ${w.proteinHit} of ${w.proteinDays} logged days" else if (w.proteinDays > 0) "protein logged on ${w.proteinDays} days" else null,
            if (waterT != null) "water on ${w.waterHit} of ${w.waterDays}" else if (w.waterDays > 0) "water logged on ${w.waterDays} days" else null,
        )
        if (parts.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Note("This week: " + parts.joinToString(", ") + ".") }
        var water by remember { mutableStateOf(i.days.none { it.protein != null }) }
        Spacer(Modifier.height(12.dp))
        Segmented(listOf("Protein", "Water"), if (water) 1 else 0) { water = it == 1 }
        Spacer(Modifier.height(8.dp))
        var sel by remember { mutableStateOf<Int?>(null) }
        val days = i.days
        val vals = days.map { if (water) it.water else it.protein }
        Panel {
            AirChart(
                ChartData(
                    ChartKind.BARS, vals, days.map { Fmt.date(it.date, today) }, foodDayTicks(days.map { it.date }, today),
                    if (water) "L" else "g", { if (water) "${Fmt.num(it, 1)} L" else "${Fmt.num(it)} g" },
                    (if (water) "Water" else "Protein") + " logged each day of the last ${days.size}; ${vals.count { it != null }} days with a record.",
                    goal = if (water) waterT else pT, goalLabel = if ((if (water) waterT else pT) != null) "Target" else null,
                ),
                sel, { sel = it },
            )
        }
        val apps = (if (water) i.waterApps else i.proteinApps)
        if (apps.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Note("Logged by " + apps.joinToString(", ") + ".") }
        Spacer(Modifier.height(16.dp))
        Targets(perKg, waterT, kg)
    }
}

@Composable
private fun Targets(perKg: Double?, waterT: Double?, kg: Double?) {
    val a = LocalActs.current
    T("Protein target, grams per kilo", AirType.label, color = air.text2)
    ChoiceChips(listOf("None") + FoodMath.PER_KG.map { Fmt.num(it, 1) }, perKg?.let { FoodMath.PER_KG.indexOf(it) + 1 } ?: 0) {
        a.out(OutCmd.Pref(FoodKeys.PER_KG, if (it == 0) null else FoodMath.PER_KG[it - 1].toString()))
    }
    if (perKg != null && kg == null) Note("Add a weigh-in on Weight to turn grams per kilo into grams.")
    Spacer(Modifier.height(8.dp))
    T("Water target, litres a day", AirType.label, color = air.text2)
    ChoiceChips(listOf("None") + FoodMath.WATER_L.map { Fmt.num(it, 1) }, waterT?.let { FoodMath.WATER_L.indexOf(it) + 1 } ?: 0) {
        a.out(OutCmd.Pref(FoodKeys.WATER, if (it == 0) null else FoodMath.WATER_L[it - 1].toString()))
    }
}

private fun foodDayTicks(dates: List<LocalDate>, today: LocalDate): List<Pair<Int, String>> =
    dates.indices.filter { it == 0 || it == dates.size - 1 || it == dates.size / 2 }.map { it to Fmt.date(dates[it], today) }

@Composable
internal fun MealClockSection(s: UiState) {
    val c = s.out.food.clock
    val today = DayClock.today(LocalClock.current) // round 5 C-123: the day you live
    Section("Meal clock", CLOCK_INFO) {
        if (c == null) { Note("Working out your meal clock…"); return@Section }
        if (c.first == null || c.last == null) {
            EmptyBlock("The meal clock shows from ${FoodMath.MIN_CLOCK} days with a first and a last bite tapped · ${c.days} so far. Tap First bite and Last bite above.")
        } else {
            ValueRows(listOfNotNull(
                Triple("First bite", "Half your days between ${FoodMath.clockOf(c.first.q1)} and ${FoodMath.clockOf(c.first.q3)}", "${Fmt.dur(c.first.width)} wide"),
                Triple("Last bite", "Half your days between ${FoodMath.clockOf(c.last.q1)} and ${FoodMath.clockOf(c.last.q3)}", "${Fmt.dur(c.last.width)} wide"),
                Triple("At weekends",
                    if (c.weekendFirst != null && c.weekendLast != null) "First bite ${FoodMath.shiftWords(c.weekendFirst)}, last bite ${FoodMath.shiftWords(c.weekendLast)}"
                    else "Needs ${FoodMath.MIN_WEEKEND} weekend days and ${FoodMath.MIN_WEEKDAYS} weekdays · ${c.weekendDays} and ${c.weekDays} so far",
                    c.weekendFirst?.let { (if (it >= 0) "+" else "−") + Fmt.dur(kotlin.math.abs(it)) } ?: "–"),
                Triple("Late-eating days this month", "Last bite under 3 h before your band's sleep start",
                    if (c.lateOf == 0) "–" else "${c.late} of ${c.lateOf}"),
            ))
            Spacer(Modifier.height(8.dp))
            Note("${c.days} days with both taps in the last ${FoodMath.CLOCK_DAYS}" + (if (c.fromMeals > 0) "; ${c.fromMeals} of them from meal taps" else "") + ".")
        }
        val strip = s.out.food.strip
        if (strip.any { it.first != null || it.last != null || it.meals.isNotEmpty() || it.nightAfter != null }) {
            Spacer(Modifier.height(12.dp))
            T("The last 7 days, 05:00 to 05:00", AirType.label, color = air.text2)
            Spacer(Modifier.height(8.dp))
            Panel { MealStrip(strip, today) }
        }
    }
}

private val STRIP_DAY = 48.dp
private val STRIP_HR = 72.dp

/** R6: one row a day from 05:00 to 05:00: sleep as a filled block, the eating window as a thin bar, meal taps as dots, the
 *  first and last bite as ticks; the night's average heart rate at the end. One Canvas a row; nothing moves. */
@Composable
private fun MealStrip(days: List<FoodStripDay>, today: LocalDate) {
    val c = air
    // The day and heart-rate columns have fixed widths so every row and the hour axis share one time axis; their text grows
    // at most 1.3 times (a chart axis, as on the other charts), so the tracks keep their room at large text.
    CappedScale(1.3f) { Column {
    for (d in days) {
        val a = d.date.atTime(5, 0).atZone(heartZone).toInstant().toEpochMilli()
        val span = 86_400_000f
        fun x(t: Long) = ((t - a) / span).coerceIn(0f, 1f)
        val talk = buildString {
            append(Fmt.date(d.date, today)).append(": ")
            append(listOfNotNull(
                d.first?.let { "first bite ${heartClock(it)}" }, d.last?.let { "last bite ${heartClock(it)}" },
                d.meals.size.takeIf { it > 0 }?.let { "$it meal ${if (it == 1) "tap" else "taps"}" },
                d.nightBefore?.let { "woke ${heartClock(it.second)}" }, d.nightAfter?.let { "asleep ${heartClock(it.first)}" },
                d.nightHr?.let { "night heart rate ${Fmt.bpm(it)}" },
            ).ifEmpty { listOf("nothing logged") }.joinToString(", "))
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).clearAndSetSemantics { contentDescription = talk }, verticalAlignment = Alignment.CenterVertically) {
            T(Fmt.weekday(d.date), AirType.label, Modifier.width(STRIP_DAY), color = c.text2)
            Canvas(Modifier.weight(1f).height(24.dp)) {
                val w = size.width
                val h = size.height
                drawRoundRect(c.surface2, Offset(0f, h * 0.2f), Size(w, h * 0.6f), CornerRadius(4f, 4f))
                for (n in listOfNotNull(d.nightBefore, d.nightAfter)) {
                    val x0 = x(n.first) * w
                    val x1 = x(n.second) * w
                    if (x1 > x0) drawRoundRect(c.deep, Offset(x0, h * 0.2f), Size(x1 - x0, h * 0.6f), CornerRadius(4f, 4f))
                }
                val f = d.first ?: d.meals.minOrNull()
                val l = d.last ?: d.meals.maxOrNull()
                if (f != null && l != null && l > f) drawRect(c.accent, Offset(x(f) * w, h * 0.44f), Size((x(l) - x(f)) * w, h * 0.12f))
                for (m in d.meals) drawCircle(c.accent, h * 0.16f, Offset(x(m) * w, h * 0.5f))
                for (t in listOfNotNull(d.first, d.last)) drawLine(c.text, Offset(x(t) * w, h * 0.05f), Offset(x(t) * w, h * 0.95f), 3f)
            }
            T(d.nightHr?.let { "$it bpm" } ?: "–", AirType.secondary, Modifier.width(STRIP_HR), color = c.text2, align = TextAlign.End)
        }
    }
    // Hour axis: each label sits in the middle of its 6-hour quarter of the 05:00 to 05:00 track.
    Row(Modifier.fillMaxWidth().padding(top = 2.dp).clearAndSetSemantics { }) {
        Spacer(Modifier.width(STRIP_DAY))
        Row(Modifier.weight(1f)) {
            for (h in listOf("08:00", "14:00", "20:00", "02:00")) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { T(h, AirType.secondary, color = c.text2) }
        }
        Spacer(Modifier.width(STRIP_HR))
    }
    } }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 16.dp, height = 10.dp).clip(Radius.sm).background(c.deep))
        Spacer(Modifier.width(6.dp)); Note("Sleep (band)"); Spacer(Modifier.width(12.dp))
        Box(Modifier.size(width = 16.dp, height = 3.dp).background(c.accent))
        Spacer(Modifier.width(6.dp)); Note("Eating window"); Spacer(Modifier.width(12.dp))
        Box(Modifier.size(8.dp).clip(CircleShape).background(c.accent))
        Spacer(Modifier.width(6.dp)); Note("Meal tap")
    }
    Spacer(Modifier.height(4.dp))
    Note("Ticks are your first and last bite. At the end: the band's average heart rate over the night that starts that evening.")
}

@Composable
internal fun CravingSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.out.food
    Section("Cravings", CRAVE_INFO) {
        val cr = u.crave
        val head = when {
            cr == null -> "Working out your cravings…"
            cr.total == 0 -> "No cravings logged yet. Tap Craving on Tools > Quick log, or here, the moment one comes."
            else -> "${cr.today} today, ${cr.week} this week, ${cr.total} in the last ${FoodMath.CRAVE_DAYS} days."
        }
        Note(head)
        Spacer(Modifier.height(8.dp))
        cr?.takeIf { it.enough }?.conds?.firstOrNull { it.more }?.let { top ->
            FoodMath.condLine(top)?.let { T(it.replaceFirstChar { c -> c.uppercase() } + ".", AirType.bodyStrong); Spacer(Modifier.height(8.dp)) }
        }
        if (cr != null && cr.total > 0 && !cr.enough) { Note("What they follow shows from ${FoodMath.MIN_CRAVINGS} cravings · ${cr.total} so far."); Spacer(Modifier.height(8.dp)) }
        // round 6 C-125: a craving is logged now, so a past day's page has no Craving now (it would land on today)
        if (!s.past) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TonalButton("Craving now") { a.out(OutCmd.Food(FoodCmd.Crave)) }
                if (u.cravings.isNotEmpty()) TextButton("Undo") { a.out(OutCmd.Food(FoodCmd.UndoCrave)) }
            }
            Spacer(Modifier.height(8.dp))
        }
        RowGroup { ListRow("When they come and what they follow", if (cr == null || cr.total == 0) "Your craving log" else "${cr.total} cravings", chevron = true) { nav.open(R_CRAVE) } }
    }
}

// ---------------------------------------------------------------- Today > Quick log

/** Today > Quick log, under your own buttons: R7 "Craving", R12 the doses planned today (a tap logs it taken). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FoodLogChips(s: UiState) {
    val u = s.out.food
    if (!u.ready) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val now = clock.millis()
    val today = heartToday(s)
    val n = u.cravings.count { DayClock.dayOfMs(it, heartZone) == today } // round 6 C-150: DayClock's day
    val due = MedMath.day(u.items, u.doses, today, now, heartZone)
    Spacer(Modifier.height(8.dp))
    T("Cravings and medicines", AirType.label, color = air.text2)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(if (n > 0) "Craving · $n" else "Craving", n > 0) { a.out(OutCmd.Food(FoodCmd.Crave)) }
        for (d in due) {
            val done = d.state == MedDoseState.TAKEN || d.state == MedDoseState.LATE
            val label = "${d.item.name} ${heartClock(d.due)}" + when (d.state) {
                MedDoseState.TAKEN, MedDoseState.LATE -> "" // the chip's check says taken; the label keeps its room at large text
                MedDoseState.SKIPPED -> " · skipped"
                else -> ""
            }
            Chip(label, done) {
                if (d.state == MedDoseState.OPEN || d.state == MedDoseState.MISSED) a.out(OutCmd.Food(FoodCmd.Log(d.item.id, true, d.due))) else nav.open(R_MED + d.item.id)
            }
        }
        Chip(if (u.items.isEmpty()) "Add a medicine" else "Medicines", false) { nav.open(R_MEDS) }
    }
    u.cravings.lastOrNull()?.takeIf { now - it in 0..15 * 60_000L }?.let { TextButton("Undo craving at ${heartClock(it)}") { a.out(OutCmd.Food(FoodCmd.UndoCrave)) } }
}

// ---------------------------------------------------------------- Settings > Alerts and reminders

/** Settings > Alerts and reminders: R12's reminders, one switch an item. */
@Composable
fun MedicineAlertsSection(s: UiState) {
    val u = s.out.food
    if (!u.ready) return
    val a = LocalActs.current
    val nav = LocalNav.current
    Section("Medicines and supplements", REMIND_INFO) {
        RowGroup {
            if (u.items.isEmpty()) ListRow("Add a medicine or supplement", "Its reminders show here, off until you switch one on", Icons.Rounded.Medication, chevron = true) { nav.open(R_MEDS) }
            u.items.forEachIndexed { i, it ->
                if (i > 0) Divider(56.dp)
                SwitchRow(it.name, it.schedule, it.remind && it.times.isNotEmpty(), Icons.Rounded.Medication) { on -> a.out(OutCmd.Food(FoodCmd.Remind(it.id, on))) }
            }
        }
        if (u.items.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Note("Taken and Skip on the notification log the dose.") }
    }
}

// ---------------------------------------------------------------- screens

/** A Food screen by its id ("x48:food..."). */
@Composable
fun FoodScreen(id: String, s: UiState) {
    when {
        id == "food/meds" -> MedsScreen(s)
        id.startsWith("food/med/") -> MedScreen(id.removePrefix("food/med/").toLongOrNull(), s)
        id == "food/cravings" -> CravingsScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

private fun stateTone(st: MedDoseState): Pair<Tone, String> = when (st) {
    MedDoseState.TAKEN -> Tone.GOOD to "Taken"
    MedDoseState.LATE -> Tone.GOOD to "Taken late"
    MedDoseState.SKIPPED -> Tone.NEUTRAL to "Skipped"
    MedDoseState.MISSED -> Tone.WATCH to "Not logged"
    MedDoseState.OPEN -> Tone.NEUTRAL to "To take"
}

@Composable
private fun MedsScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.out.food
    val now = LocalClock.current.millis()
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("Medicines and supplements", MEDS_INFO) {
        if (u.items.isNotEmpty()) {
            Section("Today") {
                val due = MedMath.day(u.items, u.doses, today, now, heartZone)
                if (due.isEmpty()) EmptyBlock("Nothing planned today.")
                else RowGroup {
                    due.forEachIndexed { i, d ->
                        if (i > 0) Divider()
                        val big = LocalDensity.current.fontScale > 1.3f
                        val open = d.state == MedDoseState.OPEN || d.state == MedDoseState.MISSED
                        val buttons: (@Composable RowScope.() -> Unit)? = if (open) { {
                            TextButton("Taken") { a.out(OutCmd.Food(FoodCmd.Log(d.item.id, true, d.due))) }
                            TextButton("Skip") { a.out(OutCmd.Food(FoodCmd.Log(d.item.id, false, d.due))) }
                        } } else null
                        // at large text the two buttons go under the line so the name keeps the row's width
                        val under = open && big
                        ListRow(
                            "${d.item.name}, ${heartClock(d.due)}",
                            d.dose?.let { "${if (it.taken) "Logged" else "Skipped"} at ${heartClock(it.t)}" } ?: if (d.state == MedDoseState.MISSED) "Nothing logged for this time" else "Not logged yet",
                            pill = if (open) null else stateTone(d.state),
                            trailing = if (under) null else buttons,
                        )
                        if (under) Row(Modifier.padding(start = 8.dp, bottom = 8.dp)) { buttons?.invoke(this) }
                    }
                }
            }
            Section("This week") {
                val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                ValueRows(MedMath.count(u.items, u.doses, mon, now, heartZone).map { c ->
                    Triple(c.item.name, MedMath.countWords(c), if (c.planned == 0) "–" else "${c.taken} of ${c.planned}")
                })
            }
        }
        Section("Your list") {
            if (u.items.isEmpty()) EmptyBlock("Nothing added yet. Add a medicine or supplement below with its times; log each dose from Tools > Quick log.")
            else RowGroup {
                u.items.forEachIndexed { i, it ->
                    if (i > 0) Divider()
                    // running low is said in the line (the item's screen shows the pill): a pill here leaves the name no room at large text
                    ListRow(
                        it.name, (if (MedMath.low(it)) "Running low · " else "") + it.kind.word + " · " + it.schedule,
                        value = it.left?.let { l -> "$l left" }, chevron = true,
                    ) { nav.open(R_MED + it.id) }
                }
            }
        }
        if (u.items.size < MedMath.MAX_ITEMS) AddMedSection(u)
        Note("A plain log of what you take: Air Live gives no advice on doses or medicines. It stays on this phone, never in the quick log and never in an AI request.")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddMedSection(u: FoodUi) {
    val a = LocalActs.current
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(MedKind.SUPP) }
    var times by remember { mutableStateOf(setOf(MedMath.TIMES[0].first)) }
    var other by remember { mutableStateOf("") }
    var days by remember { mutableStateOf(emptySet<DayOfWeek>()) }
    var left by remember { mutableStateOf("") }
    Section("Add one") {
        FoodField(name, { name = it.take(MedMath.NAME_LEN) }, "Name, like Vitamin D")
        Spacer(Modifier.height(8.dp))
        ChoiceChips(listOf("Supplement", "Medicine"), if (kind == MedKind.SUPP) 0 else 1) { kind = if (it == 0) MedKind.SUPP else MedKind.MED }
        Spacer(Modifier.height(8.dp))
        T("Times", AirType.label, color = air.text2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((m, label) in MedMath.TIMES) Chip(label, m in times) { times = if (m in times) times - m else times + m }
        }
        FoodField(other, { v -> other = v.filter { it.isDigit() || it == ':' }.take(5) }, "Another time, like 06:30", number = true)
        Spacer(Modifier.height(8.dp))
        T("Days", AirType.label, color = air.text2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Every day", days.isEmpty()) { days = emptySet() }
            for (d in DayOfWeek.entries) Chip(MedMath.dayWord(d), d in days) { days = if (d in days) days - d else days + d }
        }
        Spacer(Modifier.height(8.dp))
        FoodField(left, { v -> left = v.filter { it.isDigit() }.take(4) }, "How many are left (optional)", number = true)
        Spacer(Modifier.height(8.dp))
        val extra = parseClock(other)
        val all = (times + listOfNotNull(extra)).sorted()
        val clean = MedMath.clean(name)
        val dup = clean != null && u.items.any { it.name.equals(clean, ignoreCase = true) }
        FilledButton("Add", Icons.Rounded.Add) {
            if (clean != null && !dup) {
                a.out(OutCmd.Food(FoodCmd.AddItem(clean, kind, all, days, left.toIntOrNull())))
                name = ""; other = ""; left = ""
            }
        }
        Spacer(Modifier.height(4.dp))
        Note(when {
            dup -> "You have an item with that name."
            other.isNotEmpty() && extra == null -> "Type the other time as HH:MM, like 06:30."
            else -> "Reminders are off until you switch one on (here on the item, or in Settings > Alerts and reminders)."
        })
    }
}

/** "06:30" -> 390; null when it is not a clock time. */
internal fun parseClock(s: String): Int? {
    val p = s.split(':')
    if (p.size != 2) return null
    val h = p[0].toIntOrNull() ?: return null
    val m = p[1].toIntOrNull() ?: return null
    return if (h in 0..23 && m in 0..59 && p[1].length == 2) h * 60 + m else null
}

@Composable
private fun FoodField(text: String, onChange: (String) -> Unit, hint: String, number: Boolean = false) {
    val c = air
    BasicTextField(
        text, onChange,
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
            .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = hint },
        textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        decorationBox = { inner -> if (text.isEmpty()) T(hint, AirType.body, color = c.text2); inner() },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MedScreen(id: Long?, s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.out.food
    val it = u.items.firstOrNull { i -> i.id == id }
    if (it == null) { DetailScreen("Not found", null) { EmptyBlock("This item is not on your list any more.") }; return }
    val today = LocalDate.now(LocalClock.current)
    val now = LocalClock.current.millis()
    DetailScreen(it.name, MEDS_INFO) {
        Section("Plan") {
            ValueRows(listOfNotNull(
                Triple("Kind", null, it.kind.word),
                Triple("When", null, it.schedule),
                it.left?.let { l -> Triple("Left", MedMath.daysLeft(it)?.let { d -> "About $d days at your planned rate" }, "$l") },
            ))
            if (MedMath.low(it)) { Spacer(Modifier.height(8.dp)); Row(verticalAlignment = Alignment.CenterVertically) { StatusPill(Tone.WATCH, "Running low"); Spacer(Modifier.width(8.dp)); Note("${MedMath.LOW_DAYS} days or fewer left.") } }
            Spacer(Modifier.height(8.dp))
            RowGroup { SwitchRow("Remind me", if (it.times.isEmpty()) "Needs a set time" else "At " + it.times.joinToString(", ") { t -> Fmt.clock(t) }, it.remind && it.times.isNotEmpty()) { on -> a.out(OutCmd.Food(FoodCmd.Remind(it.id, on))) } }
            Spacer(Modifier.height(8.dp))
            var left by remember(it.id) { mutableStateOf(it.left?.toString() ?: "") }
            T("Count left (optional)", AirType.label, color = air.text2)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f)) { FoodField(left, { v -> left = v.filter { c -> c.isDigit() }.take(4) }, "How many are left", number = true) }
                Spacer(Modifier.width(12.dp))
                TonalButton(if (left.isEmpty()) "Stop counting" else "Set") { a.out(OutCmd.Food(FoodCmd.SetLeft(it.id, left.toIntOrNull()))) }
            }
        }
        Section("Dose log") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledButton("Taken now") { a.out(OutCmd.Food(FoodCmd.Log(it.id, true))) }
                OutlinedButton("Skipped") { a.out(OutCmd.Food(FoodCmd.Log(it.id, false))) }
            }
            Spacer(Modifier.height(8.dp))
            val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            MedMath.count(listOf(it), u.doses, mon, now, heartZone).firstOrNull()?.let { c -> Note(MedMath.countWords(c) + ".") }
            Spacer(Modifier.height(8.dp))
            val mine = u.doses.filter { d -> d.item == it.id }.takeLast(14).reversed()
            if (mine.isEmpty()) EmptyBlock("No doses logged yet.")
            else RowGroup {
                mine.forEachIndexed { i, d ->
                    if (i > 0) Divider()
                    val day = Instant.ofEpochMilli(d.t).atZone(heartZone).toLocalDate()
                    ListRow(
                        "${Fmt.date(day, today)}, ${heartClock(d.t)}",
                        (if (d.taken) "Taken" else "Skipped") + (d.due?.let { du -> " · for ${heartClock(du)}" } ?: " · extra"),
                        trailing = { TextButton("Delete") { a.out(OutCmd.Food(FoodCmd.DeleteDose(d.t))) } },
                    )
                }
            }
        }
        Section("Your heart after a dose") {
            val r = s.out.after.curves?.firstOrNull { c -> c.kind == Responses.MED + it.name }
            val taken = u.doses.count { d -> d.item == it.id && d.taken }
            Note(r?.let { c -> Responses.line(c) + "." } ?: "Its heart rate curve shows here and on Tools > Your heart in your day, next to coffee and meals, once ${Responses.MIN_TAPS} taken doses have the band's heart rate around them" + (if (taken < Responses.MIN_TAPS) " · $taken taken so far." else "."))
        }
        TestItSection(s, it)
        TextButton("Remove this item and its doses") { a.out(OutCmd.Food(FoodCmd.RemoveItem(it.id))); nav.back() }
    }
}

/** N1: start an experiment with this item as the habit (test days you take it, normal days you do not). */
@Composable
private fun TestItSection(s: UiState, item: MedItem) {
    val a = LocalActs.current
    val nav = LocalNav.current
    var out by remember { mutableStateOf(0) }
    Section("Test it in an experiment") {
        Note("Only for something you may leave out on normal days. Never stop a medicine to test it; that is a question for whoever prescribed it.")
        Spacer(Modifier.height(8.dp))
        val running = s.out.exp.list.any { it.running }
        if (running) { Note("An experiment is running; one runs at a time."); return@Section }
        ChoiceChips(ExpOutcome.entries.map { it.title }, out) { out = it }
        Spacer(Modifier.height(8.dp))
        val plan = ExpPlan(PlanKind.BLOCK)
        Note("${plan.words}. Each day is checked by your dose log.")
        Spacer(Modifier.height(8.dp))
        TonalButton("Start the experiment") {
            a.out(OutCmd.Exp(ExpCmd.Start(ExpHabit(HabitKind.DOSE, own = item.name), ExpOutcome.entries[out], plan)))
            nav.open(X47.ROUTE + "exp")
        }
    }
}

@Composable
private fun CravingsScreen(s: UiState) {
    val a = LocalActs.current
    val u = s.out.food
    val cr = u.crave
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("Cravings", CRAVE_INFO) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledButton("Craving now") { a.out(OutCmd.Food(FoodCmd.Crave)) }
            if (u.cravings.isNotEmpty()) TextButton("Undo") { a.out(OutCmd.Food(FoodCmd.UndoCrave)) }
        }
        Section("When they come") {
            if (cr == null) { Note("Working out your cravings…"); return@Section }
            if (cr.total == 0) { EmptyBlock("No cravings in the last ${FoodMath.CRAVE_DAYS} days. Tap Craving the moment one comes."); return@Section }
            var sel by remember { mutableStateOf<Int?>(null) }
            val top = cr.hours.indices.maxByOrNull { cr.hours[it] }
            Panel {
                AirChart(
                    ChartData(
                        ChartKind.BARS, cr.hours.map { it.toDouble() }, (0 until 24).map { "${Fmt.clock(it * 60)} to ${Fmt.clock((it + 1) * 60 % 1440)}" },
                        listOf(0 to "00", 6 to "06", 12 to "12", 18 to "18"), "cravings", { "${it.toInt()} cravings" },
                        "Cravings by clock hour over the last ${FoodMath.CRAVE_DAYS} days, ${cr.total} in all" + (top?.let { "; most at ${Fmt.clock(it * 60)}" } ?: "") + ".",
                    ),
                    sel, { sel = it },
                )
            }
            Spacer(Modifier.height(8.dp))
            Note("${cr.today} today, ${cr.week} this week, ${cr.total} in the last ${FoodMath.CRAVE_DAYS} days.")
        }
        Section("What they follow") {
            if (cr == null || cr.total == 0) return@Section
            if (!cr.enough) { EmptyBlock("Shows from ${FoodMath.MIN_CRAVINGS} cravings · ${cr.total} so far."); return@Section }
            RowGroup {
                cr.conds.forEachIndexed { i, c ->
                    if (i > 0) Divider()
                    ListRow(
                        c.title, FoodMath.condLine(c) ?: "Not known yet: ${if (c.known == 0) "no craving could be told" else "no days to set it against"}",
                        // the share is in the line; a row that stands out says so in a short pill instead of the number
                        value = if (c.more) null else c.share?.let { Fmt.share(it) },
                        pill = if (c.more) Tone.WATCH to "More often" else null,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("A link, not a cause: a short night and a long fast often come together. A craving that cannot be told for a condition (no band night, nothing eaten in the 24 h before, the band off) is left out of that line.")
        }
        Section("Your cravings") {
            if (u.cravings.isEmpty()) { Note("None yet."); return@Section }
            RowGroup {
                u.cravings.takeLast(20).reversed().forEachIndexed { i, t ->
                    if (i > 0) Divider()
                    val d = Instant.ofEpochMilli(t).atZone(heartZone).toLocalDate()
                    ListRow("${Fmt.date(d, today)}, ${heartClock(t)}", trailing = { TextButton("Delete") { a.out(OutCmd.Food(FoodCmd.DeleteCrave(t))) } })
                }
            }
        }
    }
}
