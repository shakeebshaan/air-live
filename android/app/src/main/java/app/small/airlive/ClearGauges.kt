package app.small.airlive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Stairs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

// 4.10 fork P on screen (the phone's own gauges): T9 air pressure (Your heart in your day; Trends card; "x410:gauges/pressure"),
// T10 phone held low (Phone sensors), T12 loud listening minutes (inside Calls and headphones), T14 lift or stairs (Steps;
// "x410:gauges/climbs"). Each sampler has its own switch, off until turned on, and says what it costs the battery.

private const val R_PRESSURE = X410.ROUTE + "gauges/pressure"
private const val R_CLIMBS = X410.ROUTE + "gauges/climbs"

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

private fun zone(): ZoneId = ZoneId.systemDefault()

private fun hm(t: Long, z: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(t).atZone(z).toLocalTime())

private fun missActivity(s: UiState): Boolean = PermLogic.applies(Perm.ACTIVITY, s.setup.snap.sdk) && !PermLogic.on(Perm.ACTIVITY, s.setup.snap)

private val PRESSURE_INFO = InfoText(
    what = "The air pressure from this phone's pressure sensor, through the day, and its change from one night to the next. Nights " +
        "the sensor has no reading for can come from the weather service.",
    how = "With the switch on, the sensor is read once every 15 minutes (Android may bunch the readings while the phone sleeps). " +
        "The night-to-night change takes the middle reading from ${PressureMath.NIGHT_FROM}:00 to ${PressureMath.NIGHT_TO}:00 " +
        "(at least ${PressureMath.NIGHT_MIN} readings) and sets it against the night before: the phone usually rests in one place " +
        "then. A drop day is a day whose pressure fell ${Fmt.num(PressureMath.DROP_HPA)} hPa or more from the night before it to the night after it. " +
        "With the weather on (WORKOUTS > Trails > Places tools), a night with no sensor reading asks Open-Meteo for the last " +
        "${PressureMath.WX_PAST_H} hours' pressure corrected to the sea, at most once an hour, for your place rounded to about 1 km. " +
        "A change never mixes the two: the sensor reads the pressure where the phone is, the weather service at sea level.",
    from = "This phone's pressure sensor, and Open-Meteo's hourly sea-level pressure for nights it missed. Worked out by Air Live.",
    good = "In the day the reading moves with floors and hills too (about ${PressureMath.HPA_PER_M} hPa a metre), so only the small hours are compared.",
)

private val PRESSURE_VIEW_INFO = InfoText(
    what = "Air pressure through the day and how you feel on days it drops, set against your taps, your sleep and your heart.",
    how = "Drop days (a fall of ${Fmt.num(PressureMath.DROP_HPA)} hPa or more from the small hours before the day to the small hours " +
        "after it) against your other measured days of the last ${PressureMath.KEEP_DAYS} days: the day's mood and energy taps " +
        "(1 to 5), whether you logged a headache, that night's sleep and the next morning's resting heart rate and HRV. Averages " +
        "from ${PressureMath.MIN_DAYS} days a side; Welch's test with a false-discovery check across the rows says clear or could be chance. " +
        "Tagged days are left out.",
    from = "This phone's pressure sensor (or the weather service's for nights it missed), your Quick log taps and your band's nights and mornings. Worked out by Air Live.",
    good = "A link, not a cause: weather days differ in other ways too, and a few days a side make any average jumpy.",
)

private val TILT_INFO = InfoText(
    what = "Minutes a day you used the phone tilted steeply down, from the phone's gravity sensor while the screen is on.",
    how = "With the switch on, one reading every ${TiltMath.EVERY_S} s while the screen is on. Held low: the screen faces up and lies " +
        "${TiltMath.LOW_DEG.roundToInt()} degrees or less from flat (the angle from the gravity reading). Flatter than " +
        "${TiltMath.FLAT_DEG.roundToInt()} degrees counts as lying on a table, not held. Each reading stands for its ${TiltMath.EVERY_S} s. " +
        "The longest stretch is the longest run of minutes mostly held low. The nudge comes after ${TiltMath.NUDGE_S / 60} minutes held " +
        "low in one go (a run ends after 30 s not held low or the screen going off), at most one an hour.",
    from = "This phone's gravity sensor (the accelerometer on phones without one). Measured on this phone.",
    good = "The phone's angle, not your neck's: reading in bed or with the phone on your knees counts too.",
)

private val LOUD_INFO = InfoText(
    what = "Minutes with headphones on and the volume above ${LoudMath.LOUD_PCT} % of its maximum, today and over the last 7 days.",
    how = "With the switch on, while headphones are connected (wired, USB, Bluetooth or a hearing aid) the phone's media volume is " +
        "read once a minute as a share of its maximum. A minute above ${LoudMath.LOUD_PCT} % counts as loud.",
    from = "This phone's audio settings (no sound is recorded). Measured on this phone.",
    good = "A volume setting, not decibels: the same setting plays louder on some headphones than on others.",
)

private val CLIMB_INFO = InfoText(
    what = "Climbs of a floor or more seen by the phone's pressure sensor, and whether you took the stairs or the lift.",
    how = "With the switch on, the pressure sensor is read once a second in batches. A climb is a rise of ${Fmt.num(ClimbMath.RISE_M, 1)} m " +
        "or more within 2 minutes (height from the standard atmosphere, the middle of 5 readings), ending at its top. With " +
        "${ClimbMath.STAIRS_STEPS} or more phone steps during it, it was the stairs; with ${ClimbMath.LIFT_STEPS} or fewer, the lift " +
        "(a ride with no steps over 90 s is not sure); in between, not sure. Climbs while the phone says you are in a vehicle or " +
        "cycling are left out. The place is the Wi-Fi place or, with the day's trail on, the named place within 150 m.",
    from = "This phone's pressure sensor and step counter, and your named places. Measured on this phone.",
    good = "An escalator reads as a lift, and a climb while the phone sleeps can be missed.",
)

private val CLIMBS_VIEW_INFO = InfoText(
    what = "Climbs the phone noticed from the air pressure over the last ${ClimbMath.KEEP_DAYS} days, each with its steps.",
    how = "Each climb as the Lift or stairs section finds it: a rise of ${Fmt.num(ClimbMath.RISE_M, 1)} m or more within 2 minutes, " +
        "stairs from ${ClimbMath.STAIRS_STEPS} phone steps, the lift at ${ClimbMath.LIFT_STEPS} or fewer.",
    from = "This phone's pressure sensor and step counter. Measured on this phone.",
)

// ---------------------------------------------------------------- T9 air pressure

/** Heart > Your heart in your day, after Crowd, before the tilt guard: T9 air pressure and how you feel. */
@Composable
fun PressureSection(s: UiState) {
    val g = s.out.gauges
    if (!g.ready) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val z = zone()
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val day = heartToday(s)
    val on = s.out.on(GaugesKeys.T9_ON)
    val p = g.res?.pressure
    val noBaro = g.baro == false
    val wxOn = s.trail.wxOn
    if (s.past && p == null) return
    Section("Air pressure", PRESSURE_INFO) {
        // on with the weather off and nothing kept: the note under the switch says what it needs instead
        if (noBaro && !(on && !wxOn && p == null)) {
            Note("This phone has no pressure sensor. With the weather on (WORKOUTS > Trails > Places tools), the weather service's pressure stands in.")
            Gap(8)
        }
        if (!s.past) RowGroup {
            SwitchRow(
                "Read the air pressure",
                if (noBaro) "From the weather service, with the weather on · kept ${PressureMath.KEEP_DAYS} days on this phone"
                else "Every 15 minutes from the phone's pressure sensor · kept ${PressureMath.KEEP_DAYS} days on this phone",
                on,
            ) {
                a.out(OutCmd.Switch(GaugesKeys.T9_ON, it))
            }
        }
        if (p == null) {
            Gap(8)
            Note(when {
                !on -> "Off. With it on, the pressure through the day and its change from one night to the next show here, set against how you feel."
                noBaro && !wxOn -> "Needs the weather on (WORKOUTS > Trails > Places tools): this phone has no sensor to read."
                noBaro -> "The weather service's pressure shows here after the next small hours."
                else -> "The first reading shows here within 15 minutes."
            })
            if (!noBaro && (on || g.res?.costs?.get(GaugesKeys.T9_ON)?.onH?.let { it > 0 } == true)) { Gap(8); Note(GaugesWords.cost(g.res?.costs?.get(GaugesKeys.T9_ON))) }
            return@Section
        }
        Gap(8)
        val latest = if (s.past) null else PressureMath.latest(p.readings, clock.millis())
        val latestWx = if (s.past || latest != null) null else PressureMath.latest(p.wx, clock.millis(), PressureMath.WX_NOW_MS)
        val ch = p.changes.lastOrNull { it.date.isBefore(day) || (s.past && it.date == day) }
        ValueRows(listOfNotNull(
            latest?.let { Triple("Now", "${hm(it.t, z)} · this phone", GaugesWords.hpa(it.hpa)) },
            latestWx?.let { Triple("Now", "${hm(it.t, z)} · weather service, at sea level", GaugesWords.hpa(it.hpa)) },
            ch?.let {
                Triple("Night to night", "Small hours of ${Fmt.dayMonth(it.date)} to ${Fmt.dayMonth(it.date.plusDays(1))}" +
                    (if (it.wx) " · weather service" else "") + if (it.drop) " · a drop day" else "",
                    GaugesWords.hpaChange(it.change))
            },
        ))
        val own = PressureMath.hourly(p.readings, day, z)
        val fromWx = own.size < 2
        val hours = if (fromWx) PressureMath.hourly(p.wx, day, z) else own
        if (hours.size >= 2) {
            Gap(8)
            var sel by remember { mutableStateOf<Int?>(null) }
            val last = hours.last().first
            val vals = (0..last).map { h -> hours.firstOrNull { it.first == h }?.second }
            Panel {
                AirChart(ChartData(
                    ChartKind.LINE, vals, (0..last).map { h -> "${Fmt.clock(h * 60)}" + (vals[h]?.let { " · " + GaugesWords.hpa(it) } ?: " · no reading") },
                    listOf(0, 6, 12, 18).filter { it <= last }.map { it to Fmt.clock(it * 60) }, "hPa", { Fmt.num(it, 1) },
                    "The air pressure by the hour, ${Fmt.date(day, today)}, from ${GaugesWords.hpa(hours.minOf { it.second })} to ${GaugesWords.hpa(hours.maxOf { it.second })}" +
                        if (fromWx) ", from the weather service at sea level." else ".",
                ), sel, { sel = it }, plot = 140.dp)
            }
        }
        if (p.readings.isNotEmpty()) {
            Gap(8)
            Note("In the day, floors and hills move the reading too (about ${PressureMath.HPA_PER_M} hPa a metre), so the change compares the small hours only.")
        }
        val wxDays = p.changes.count { it.wx }
        if (wxDays > 0) {
            Gap(8)
            Note(GaugesWords.wxLine(wxDays, p.changes.size))
        }
        Gap(8)
        RowGroup { ListRow("Pressure and how you feel", "Drop days against your other days", Icons.Rounded.Air, chevron = true) { nav.open(R_PRESSURE) } }
        if (!s.past && !noBaro) { Gap(8); Note(GaugesWords.cost(g.res?.costs?.get(GaugesKeys.T9_ON))) }
    }
}

/** Trends, the last card: T9 pressure drops and how you feel. */
@Composable
fun PressureTrendsCard(s: UiState) {
    val g = s.out.gauges
    val p = g.res?.pressure
    if (!g.ready || (g.baro == false && p == null && !s.trail.wxOn)) return
    val nav = LocalNav.current
    val c = p?.cmp
    val on = s.out.on(GaugesKeys.T9_ON)
    val measured = c?.let { it.dropDays + it.otherDays } ?: 0
    val state = when {
        p == null -> CardState.Empty(if (on) "Shows after two nights of readings" else "Off: switch on Air pressure on Your heart in your day")
        p.changes.isEmpty() -> CardState.Empty("Shows after two nights with readings from 01:00 to 05:00 · ${p.nights.size} so far")
        else -> CardState.Normal
    }
    val top = c?.rows?.firstOrNull { it.clear && it.drop != null }
    SummaryCard(
        Icons.Rounded.Air, "Pressure and how you feel", c?.dropDays?.toString(), "drop days",
        line = c?.let {
            top?.let { r -> "${r.name}: ${GaugesWords.cmpValue(r)} on drop days / other days" }
                ?: "${it.dropDays} of $measured measured days fell ${Fmt.num(PressureMath.DROP_HPA)} hPa or more"
        },
        state = state,
    ) { nav.open(R_PRESSURE) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PressureScreen(s: UiState) {
    val g = s.out.gauges
    val a = LocalActs.current
    val z = zone()
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val p = g.res?.pressure
    DetailScreen("Pressure and how you feel", PRESSURE_VIEW_INFO) {
        if (g.baro == false && p == null) {
            EmptyBlock("This phone has no pressure sensor. With Read the air pressure and the weather (WORKOUTS > Trails > Places tools) on, the weather service's pressure shows here.")
            return@DetailScreen
        }
        if (!s.past) Section("How you feel today") {
            val todays = s.phone.habits.filter { Instant.ofEpochMilli(it.first).atZone(z).toLocalDate() == today }
            val head = todays.count { it.second == FeelKinds.HEADACHE }
            val energy = todays.lastOrNull { it.second.startsWith(FeelKinds.ENERGY) }?.second?.removePrefix(FeelKinds.ENERGY)?.toIntOrNull()
            Note("A tap logs it with the time, in the Quick log's own file. Mood is on Tools > Quick log.")
            Gap(8)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(if (head > 0) "Headache · $head today" else "Headache", head > 0) { a.phone(PhoneCmd.Habit(FeelKinds.HEADACHE)) }
            }
            Gap(8)
            T("Energy", AirType.label, color = air.text2)
            Gap(4)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in 1..5) Chip("$i ${FeelKinds.ENERGY_WORDS[i - 1]}", energy == i) { a.phone(PhoneCmd.Habit(FeelKinds.ENERGY + i)) }
            }
        }
        if (p == null) {
            EmptyBlock(if (s.out.on(GaugesKeys.T9_ON)) "The first readings show within 15 minutes." else "Switch on Read the air pressure under Tools > Your heart in your day.")
            return@DetailScreen
        }
        Section("The last 3 days") {
            val from = (clock.millis() / 3_600_000L - 71) * 3_600_000L
            fun byHour(rs: List<Hpa>): List<Double?> {
                val by = rs.filter { it.t >= from }.groupBy { (it.t - from) / 3_600_000L }
                return (0 until 72).map { h -> by[h.toLong()]?.map { it.hpa }?.sorted()?.let { it[it.size / 2] } }
            }
            val own = byHour(p.readings)
            val fromWx = own.count { it != null } < 2
            val vals = if (fromWx) byHour(p.wx) else own
            if (vals.count { it != null } < 2) { Note("Shows once there are readings in two different hours."); return@Section }
            var sel by remember { mutableStateOf<Int?>(null) }
            val lbl = (0 until 72).map { h -> val t = from + h * 3_600_000L; "${Fmt.date(Instant.ofEpochMilli(t).atZone(z).toLocalDate(), today)} ${hm(t, z)}" + (vals[h]?.let { " · " + GaugesWords.hpa(it) } ?: " · no reading") }
            val ticks = (0 until 72).filter { h -> Instant.ofEpochMilli(from + h * 3_600_000L).atZone(z).hour == 0 }
                .map { it to Fmt.dayMonth(Instant.ofEpochMilli(from + it * 3_600_000L).atZone(z).toLocalDate()) }
            Panel {
                AirChart(ChartData(
                    ChartKind.LINE, vals, lbl, ticks, "hPa", { Fmt.num(it, 1) },
                    "The air pressure by the hour over the last 3 days, ${vals.count { it != null }} hours with readings" +
                        if (fromWx) ", from the weather service at sea level." else ".",
                ), sel, { sel = it }, plot = 160.dp)
            }
            Gap(8)
            Note(if (fromWx) "From the weather service, corrected to the sea: no readings from this phone's sensor in these days." else "Steps up and down in the day are floors and hills; the weather moves it slowly, over hours.")
        }
        Section("Night to night") {
            val ch = p.changes.takeLast(30)
            if (ch.isEmpty()) { Note("Shows after two nights with readings from 01:00 to 05:00 · ${p.nights.size} so far."); return@Section }
            var sel by remember { mutableStateOf<Int?>(null) }
            Panel {
                AirChart(ChartData(
                    ChartKind.LINE, ch.map { it.change },
                    ch.map { "${Fmt.dayMonth(it.date)} · ${GaugesWords.hpaChange(it.change)}" + (if (it.wx) " · weather service" else "") + if (it.drop) " · a drop day" else "" },
                    dayTicks(ch.map { it.date }, today), "hPa", { Fmt.change(it, 1) },
                    "The change from each night to the next, ${ch.size} days, ${ch.count { it.drop }} of them drop days.",
                    goal = -PressureMath.DROP_HPA, goalLabel = "drop day",
                ), sel, { sel = it }, plot = 140.dp)
            }
            Gap(8)
            Note("${p.cmp.dropDays} drop ${if (p.cmp.dropDays == 1) "day" else "days"} of ${p.cmp.dropDays + p.cmp.otherDays} compared in the last ${PressureMath.KEEP_DAYS} days" +
                if (p.cmp.tagged > 0) " (${p.cmp.tagged} tagged days left out)." else ".")
            val wxDays = p.changes.count { it.wx }
            if (wxDays > 0) { Gap(8); Note(GaugesWords.wxLine(wxDays, p.changes.size)) }
        }
        Section("Drop days against other days") {
            val rows = p.cmp.rows
            RowGroup {
                rows.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    ListRow(r.name, GaugesWords.cmpSub(r), value = GaugesWords.cmpValue(r))
                }
            }
            Gap(8)
            if (rows.none { it.name == "A headache" }) Note("A headache row shows once you log one (above).")
            Note("A link, not a cause: drop days differ in other ways too.")
        }
        if (g.baro != false) { Gap(8); Note(GaugesWords.cost(g.res?.costs?.get(GaugesKeys.T9_ON))) }
    }
}

// ---------------------------------------------------------------- T10 phone held low

/** Activity > Phone sensors, at the end: T10 phone held low. */
@Composable
fun PhoneLowSection(s: UiState) {
    val g = s.out.gauges
    if (!g.ready) return
    val a = LocalActs.current
    val today = LocalDate.now(LocalClock.current)
    val day = heartToday(s)
    val on = s.out.on(GaugesKeys.T10_ON)
    val t = g.res?.tilt
    val d = t?.days?.firstOrNull { it.date == day }
    if (s.past && (d == null || d.sampledSec == 0)) return
    Section("Phone held low", TILT_INFO) {
        if (g.gravity == false) { Note("This phone has no gravity sensor or accelerometer to read its angle."); return@Section }
        if (!s.past) RowGroup {
            SwitchRow("Note the phone's angle", "One reading every ${TiltMath.EVERY_S} s while the screen is on · kept ${TiltMath.KEEP_DAYS} days", on) {
                a.out(OutCmd.Switch(GaugesKeys.T10_ON, it))
            }
            if (on) {
                Divider()
                SwitchRow("Nudge after ${TiltMath.NUDGE_S / 60} minutes", "Held low in one go · at most one an hour", s.out.on(GaugesKeys.T10_NUDGE)) {
                    a.out(OutCmd.Switch(GaugesKeys.T10_NUDGE, it))
                }
            }
        }
        if (t == null || d == null || t.days.all { it.sampledSec == 0 }) {
            Gap(8)
            Note(if (on) "Shows after the screen has been on for a minute." else "Off. With it on, the minutes you hold the phone low (the screen within 30 degrees of flat) show here.")
            return@Section
        }
        Gap(8)
        ValueRows(listOf(
            Triple("Held low", "${Fmt.date(day, today)} · of ${Fmt.durS(d.sampledSec.toLong())} with the screen on and read", Fmt.durS(d.lowSec.toLong())),
            Triple("Longest in one go", "Minutes mostly held low, in a row", Fmt.dur(d.longestMin)),
        ))
        val days = t.days
        if (days.count { it.sampledSec > 0 } >= 2) {
            Gap(8)
            var sel by remember { mutableStateOf<Int?>(null) }
            Panel {
                AirChart(ChartData(
                    ChartKind.BARS, days.map { it.lowSec / 60.0 }, days.map { "${Fmt.date(it.date, today)} · " + if (it.sampledSec == 0) "no readings" else Fmt.durS(it.lowSec.toLong()) + " held low" },
                    dayTicks(days.map { it.date }, today), "minutes", { Fmt.dur(it.roundToInt()) },
                    "Minutes held low each day, last ${days.size} days: ${Fmt.durS(days.sumOf { it.lowSec }.toLong())} in all.",
                ), sel, { sel = it }, plot = 120.dp)
            }
        }
        Gap(8)
        Note("The phone's angle, not your neck's: reading in bed or with the phone on your knees counts too.")
        if (!s.past) { Gap(8); Note(GaugesWords.cost(g.res?.costs?.get(GaugesKeys.T10_ON))) }
    }
}

// ---------------------------------------------------------------- T12 loud listening

/** Inside Calls and headphones, after the headphone rows: T12 loud listening minutes (rows and notes, not a Section). */
@Composable
fun LoudListeningRows(s: UiState) {
    val g = s.out.gauges
    if (!g.ready) return
    val a = LocalActs.current
    val today = LocalDate.now(LocalClock.current)
    val day = heartToday(s)
    val on = s.out.on(GaugesKeys.T12_ON)
    val l = g.res?.loud
    val d = l?.days?.firstOrNull { it.date == day }
    if (s.past && (d == null || d.connected == 0)) return
    Gap(16)
    if (!s.past) RowGroup {
        SwitchRow("Count loud listening", "Headphones on and the volume above ${LoudMath.LOUD_PCT} %, checked once a minute", on) {
            a.out(OutCmd.Switch(GaugesKeys.T12_ON, it))
        }
    }
    if (l == null || d == null || l.days.all { it.connected == 0 }) {
        Gap(8)
        Note(if (on) "Shows after a minute with headphones on." else "Off. With it on, the minutes with headphones on and the volume above ${LoudMath.LOUD_PCT} % show here.")
        return
    }
    Gap(8)
    val wk = l.days
    ValueRows(listOf(
        Triple("Loud listening", "Volume above ${LoudMath.LOUD_PCT} % · ${Fmt.date(day, today)}, of ${Fmt.dur(d.connected)} with headphones on", Fmt.dur(d.loud)),
        Triple("Last 7 days", "Of ${Fmt.dur(wk.sumOf { it.connected })} with headphones on", Fmt.dur(wk.sumOf { it.loud })),
    ))
    Gap(8)
    Note("A volume setting, not decibels: the same setting plays louder on some headphones.")
    WorkedOut(LOUD_INFO)
    if (!s.past) Note(GaugesWords.cost(g.res?.costs?.get(GaugesKeys.T12_ON)))
}

// ---------------------------------------------------------------- T14 lift or stairs

/** Activity > Steps, the last section: T14 lift or stairs. */
@Composable
fun LiftStairsSection(s: UiState) {
    val g = s.out.gauges
    if (!g.ready) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val z = zone()
    val day = heartToday(s)
    val on = s.out.on(GaugesKeys.T14_ON)
    val cs = g.res?.climbs?.climbs.orEmpty()
    val dayClimbs = cs.filter { Instant.ofEpochMilli(it.t0).atZone(z).toLocalDate() == day }
    if (s.past && (dayClimbs.isEmpty() || g.baro == false)) return
    Section("Lift or stairs", CLIMB_INFO) {
        if (g.baro == false) { Note("This phone has no pressure sensor, so climbs cannot be seen here."); return@Section }
        if (!s.past) RowGroup {
            SwitchRow("Notice climbs from the air pressure", "Read once a second in batches · kept ${ClimbMath.KEEP_DAYS} days", on) {
                a.out(OutCmd.Switch(GaugesKeys.T14_ON, it))
            }
        }
        if (on && !s.past && (missActivity(s) || g.stepCounter == false)) {
            Gap(8)
            Note(if (g.stepCounter == false) "This phone has no step counter, so every climb shows as not sure." else "Needs Physical activity for the steps; without it every climb shows as not sure.")
        }
        if (cs.isEmpty()) {
            Gap(8)
            Note(if (on) "The first climb of a floor or more shows here." else "Off. With it on, each climb of a floor or more is told apart: with steps the stairs, without steps the lift.")
            if (on) { Gap(8); Note(GaugesWords.cost(g.res?.costs?.get(GaugesKeys.T14_ON))) }
            return@Section
        }
        Gap(8)
        if (!s.past) {
            val w = ClimbMath.week(cs, day, z)
            T(GaugesWords.climbLine(w), AirType.body)
            if (w.places.isNotEmpty()) {
                Gap(8)
                ValueRows(w.places.take(4).map(::placeRow))
            }
        }
        if (dayClimbs.isNotEmpty()) {
            Gap(8)
            T(if (s.past) "That day" else "Today", AirType.label, color = air.text2)
            ValueRows(dayClimbs.takeLast(5).reversed().map { c -> climbRow(c, z) })
        }
        Gap(8)
        RowGroup { ListRow("Every climb", "The last ${ClimbMath.KEEP_DAYS} days", Icons.Rounded.Stairs, chevron = true) { nav.open(R_CLIMBS) } }
        if (!s.past) { Gap(8); Note(GaugesWords.cost(g.res?.costs?.get(GaugesKeys.T14_ON))) }
    }
}

private fun climbRow(c: Climb, z: ZoneId): Triple<String, String?, String> {
    val floors = (c.riseM / ClimbMath.FLOOR_M).roundToInt().coerceAtLeast(1)
    val steps = c.steps?.let { "$it ${if (it == 1) "step" else "steps"}" } ?: "steps not counted"
    return Triple(hm(c.t0, z) + (c.place?.let { " · $it" } ?: ""), "${Fmt.num(c.riseM, 1)} m up (about $floors ${if (floors == 1) "floor" else "floors"}) · $steps", cap(c.kind.word))
}

private fun cap(w: String): String = w.replaceFirstChar { it.uppercase() }

/** A place's week: stairs of the climbs told apart there; none told apart = not sure. */
private fun placeRow(p: Triple<String, Int, Int>): Triple<String, String?, String> {
    val (pl, st, li) = p
    return Triple(pl, "Stairs $st, lift $li", if (st + li == 0) "Not sure" else "$st of ${st + li}")
}

@Composable
private fun ClimbsScreen(s: UiState) {
    val g = s.out.gauges
    val z = zone()
    val today = LocalDate.now(LocalClock.current)
    val cs = g.res?.climbs?.climbs.orEmpty()
    DetailScreen("Climbs", CLIMBS_VIEW_INFO) {
        if (cs.isEmpty()) { EmptyBlock("Climbs of a floor or more show here once Notice climbs is on (MOVE > Steps today)."); return@DetailScreen }
        Section("Last 7 days") {
            val w = ClimbMath.week(cs, today, z)
            T(GaugesWords.climbLine(w), AirType.body)
            if (w.places.isNotEmpty()) { Gap(8); ValueRows(w.places.map(::placeRow)) }
        }
        Section("Every climb, newest first") {
            val byDay = cs.sortedByDescending { it.t0 }.take(60).groupBy { Instant.ofEpochMilli(it.t0).atZone(z).toLocalDate() }
            byDay.entries.forEachIndexed { i, (d, list) ->
                if (i > 0) Gap(8)
                T(Fmt.date(d, today), AirType.label, color = air.text2)
                ValueRows(list.map { climbRow(it, z) })
            }
            if (cs.size > 60) { Gap(8); Note("The newest 60 of ${cs.size} climbs.") }
        }
    }
}

// ---------------------------------------------------------------- screens

/** A 4.10 fork P screen ("gauges/pressure", "gauges/climbs"; after "x410:"). */
@Composable
fun GaugesScreen(id: String, s: UiState) {
    when (id.removePrefix(X410.ROUTE)) {
        "gauges/pressure" -> PressureScreen(s)
        "gauges/climbs" -> ClimbsScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
