package app.small.airlive

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

// 4.9 fork H on screen (sleep habits): P5 what a late night steals, P11 sleep by place and P9's entry (Sleep rhythm), P7 your
// real sleep need (Sleep debt), T11 screen in the dark (Phone at night), T15 your first hour (Today card, Trends card, its
// screen "x49:habits/firsthour"), P9 the jet-lag plan ("x49:habits/trip").

private const val R_TRIP = X49.ROUTE + "habits/trip"
private const val R_FIRST = X49.ROUTE + "habits/firsthour"

private val STEAL_INFO = InfoText(
    what = "What a late night costs your deep sleep and REM: your nights that began more than an hour after your usual bedtime " +
        "against your other nights, and nights an alarm cut short against mornings you woke by yourself.",
    how = "Your usual bedtime and wake time are the middle of the band's last ${HabitsMath.USUAL} nights. A late night began more than " +
        "${HabitsMath.LATE_MIN} minutes after the usual bedtime. Deep sleep and REM are averaged over the nights with the band's stages in " +
        "the last ${HabitsMath.WINDOW} days, tagged days left out. A night cut short ended at the phone's alarm (from ${Eve.ALARM_BEFORE} " +
        "minutes before it rang to ${Eve.ALARM_AFTER} after) more than an hour before your usual wake time; it is set against mornings " +
        "you woke before the alarm or with none set. Late nights show from ${HabitsMath.MIN_LATE} against ${HabitsMath.MIN_OTHER} others; " +
        "cut-short nights from ${HabitsMath.MIN_CUT} against ${HabitsMath.MIN_NATURAL}.",
    from = "Your band's nights and stages, and the alarm times this phone read each evening. Worked out by Air Live.",
    good = "A link in your own nights, not a cause: a late night may also be a night out.",
)

private val PLACE_INFO = InfoText(
    what = "Your sleep by where you slept: your nights grouped by the place they began, and the first night of a stay away against the later ones.",
    how = "A night's place is where the phone last stopped before the band's sleep began (the day's trail, within 36 hours): a place " +
        "you named, the place found as home, else Elsewhere. Without a trail, the place whose Wi-Fi the phone was on when sleep began " +
        "or in the 3 hours before (Wi-Fi places, kept with Air Live closed too while that switch is on in Places tools). A place " +
        "shows from ${HabitsMath.PLACE_MIN} nights. A stay away = nights " +
        "away from home on days in a row; its first night is set against the later ones from ${HabitsMath.AWAY_MIN} of each. Time to " +
        "fall asleep is the fall-asleep timer's where you ran it, else the band's minutes to its first sleep stage.",
    from = "Your band's nights and stages, the day's trail and your named places, all on this phone. Worked out by Air Live.",
    good = "Averages of your own nights: a hotel night may also be a travel day.",
)

private val TRIP_INFO = InfoText(
    what = "A plan to move your sleep to a new time zone before you fly: bed and wake times for the days before, and when to seek and avoid bright light.",
    how = "The destination's clock against yours on the travel date, the short way round. Bed and wake move ${JetLag.SHIFT} minutes a " +
        "day (or 30) towards it, for at most ${JetLag.MAX_BEFORE} days. Flying east: bright light for 2 hours from waking and dim light " +
        "for the 3 hours before bed; flying west the other way round. What is left is moved after landing at the same pace. Sunrise " +
        "and sunset at the zone's principal place (every zone of the public time zone database, ${TzCoords.VERSION}) are worked out on " +
        "this phone (the NOAA sun formula). It starts from your usual bedtime " +
        "and wake time (Sleep rhythm), else 23:00 and 07:00.",
    from = "The time zone and date you pick, and your band's nights. Worked out by Air Live.",
    good = JetLag.RULE,
)

private val NEED_INFO = InfoText(
    what = "Your real sleep need: how long you sleep when nothing wakes you and you are not catching up.",
    how = "The band's nights of the last ${HabitsMath.WINDOW} days that ended without an alarm (no alarm set, or you woke more than " +
        "${Eve.ALARM_BEFORE} minutes before it) and with under ${HabitsMath.DEBT_MAX} minutes of sleep debt going in (the debt over the 14 " +
        "nights before, at the need you set). The middle of their asleep minutes, from ${HabitsMath.NEED_MIN} nights. The offer is " +
        "rounded to 5 minutes and kept between 6 and 10 hours. Tagged days are left out.",
    from = "Your band's nights and the alarm times this phone read each evening. Worked out by Air Live.",
    good = "Nights before the alarm times were kept cannot be told apart and are left out.",
)

private val DARK_INFO = InfoText(
    what = "Minutes you used the phone in a dark room in the evening and night, from the phone's own light sensor.",
    how = "With the switch on, the phone's light sensor is read while the screen is on from 18:00 to 12:00, and one value is kept " +
        "a minute. A screen minute (from Android's screen on and off records) is dark when the room read under " +
        "${HabitsMath.DARK_LUX.roundToInt()} lux. By hour over the last ${HabitsMath.DARK_NIGHTS} nights. The link to falling asleep uses " +
        "nights whose 2 hours before sleep had half their screen minutes sampled, split at the middle of their dark minutes, from " +
        "${HabitsMath.LINK_MIN} nights a side; falling asleep is the fall-asleep timer's, else the band's minutes to its first stage.",
    from = "This phone's light sensor and screen records (never which apps), and your band's nights. Worked out by Air Live.",
    good = "Air Live samples only while it runs: minutes with no sample are counted apart, never as dark.",
)

private val FIRST_INFO = InfoText(
    what = "Your first hour each morning: minutes from the band's wake to your first steps, daylight, coffee and screen.",
    how = "Wake = the end of the band's night. First steps = the first minute with steps enough to be up (Your morning, 4.5). " +
        "Daylight = the first light sample of ${Fmt.count(HabitsMath.DAYLIGHT_LUX.roundToInt())} lux or more (only with Sample the room " +
        "light on). Coffee = your first coffee tap. Screen = the first screen use after waking. Early starts are the days with first " +
        "steps at or before the middle of the last ${HabitsMath.FIRST_DAYS} days; each comparison shows from ${HabitsMath.FIRST_MIN} days a side.",
    from = "Your band's nights and steps, this phone's light sensor, screen records and your taps. Worked out by Air Live.",
    good = "A link in your own days, not a cause: a busy day may start early and stay busy.",
)

private fun zone(): ZoneId = ZoneId.systemDefault()

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

private fun clockMs(ms: Long, z: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(z).toLocalTime())

/** "9 h" for whole hours, else "5 h 30 m" / "30 min" (sign dropped). */
private fun hrs(min: Int): String = abs(min).let { a -> if (a >= 60 && a % 60 == 0) "${a / 60} h" else Fmt.dur(a) }

/** "9 h ahead of yours" / "5 h behind yours" / "same clock as yours", as the clocks read. */
private fun clockWords(min: Int): String = when {
    min > 0 -> "${hrs(min)} ahead of yours"
    min < 0 -> "${hrs(min)} behind yours"
    else -> "same clock as yours"
}

/** Your usual bed or wake clock from Sleep rhythm (minutes from noon), to the nearest quarter hour. */
private fun quarter(fromNoon: Int): Int = Math.floorMod(((fromNoon + 720) / 15.0).roundToInt() * 15, 1440)

private fun range(p: Pair<Int, Int>): String = "${Fmt.clock(p.first)}–${Fmt.clock(p.second)}"

// ---------------------------------------------------------------- Sleep rhythm: P5, P11, P9's entry

/** Sleep > Sleep rhythm, at the end after the 4.7 worst night (P5, P11, P9's entry). */
@Composable
fun HabitsRhythmSections(s: UiState) {
    val h = s.out.habits
    if (!h.ready) return
    StealSection(s)
    PlacesSection(s)
    if (!s.past) TripEntry(s)
}

@Composable
private fun StealSection(s: UiState) {
    val res = s.out.habits.res
    Section("What a late night steals", STEAL_INFO) {
        if (res == null) { Note("Working out your nights…"); return@Section }
        val st = res.steal
        if (st == null) { EmptyBlock("Shows from ${HabitsMath.MIN_OTHER} band nights in the last ${HabitsMath.WINDOW} days."); return@Section }
        T("Usual bedtime ${Fmt.clock(st.usualBed)} · usual wake ${Fmt.clock(st.usualWake)}", AirType.label, color = air.text2)
        Gap(8)
        if (st.lateShows) {
            Sides("Late nights", st.late, "Other nights", st.other)
            Gap(8)
            T(HabitsWords.late(st) ?: "", AirType.body)
        } else Note("Shows once ${HabitsMath.MIN_LATE} late nights and ${HabitsMath.MIN_OTHER} others have the band's stages · " +
            "${st.late.staged} late and ${st.other.staged} others so far.")
        Gap()
        T("Cut short by an alarm", AirType.label, color = air.text2)
        Gap(4)
        when {
            st.cut == null || st.natural == null -> Note("Needs the alarm times this phone reads each evening; none were kept for these nights yet.")
            st.cutShows -> {
                Sides("Cut short", st.cut, "Woke by yourself", st.natural)
                Gap(8)
                T(HabitsWords.cut(st) ?: "", AirType.body)
            }
            else -> Note("Shows once ${HabitsMath.MIN_CUT} nights an alarm ended more than an hour early and ${HabitsMath.MIN_NATURAL} " +
                "mornings you woke by yourself have stages · ${st.cut.staged} and ${st.natural.staged} so far.")
        }
        if (st.tagged > 0) { Gap(8); Note("${st.tagged} tagged ${if (st.tagged == 1) "day" else "days"} left out.") }
    }
}

/** Two sides of a comparison: deep sleep, REM and asleep, each side's average. */
@Composable
private fun Sides(aName: String, a: StealSide, bName: String, b: StealSide) {
    fun m(v: Double?) = v?.let { Fmt.dur(it.roundToInt()) } ?: "–"
    RowGroup {
        ListRow("Deep sleep", "$aName ${m(a.deep)} · ${bName.lowercase()} ${m(b.deep)}")
        Divider()
        ListRow("REM", "$aName ${m(a.rem)} · ${bName.lowercase()} ${m(b.rem)}")
        Divider()
        ListRow("Asleep", "$aName ${m(a.asleep)} · ${bName.lowercase()} ${m(b.asleep)}")
    }
}

@Composable
private fun PlacesSection(s: UiState) {
    val nav = LocalNav.current
    val res = s.out.habits.res
    Section("Sleep by place", PLACE_INFO) {
        if (res == null) { Note("Working out your nights…"); return@Section }
        val p = res.places
        if (!res.placesOn) {
            Note("Needs WORKOUTS > Trails on, so each night has the place it began.")
            Gap(4)
            RowGroup { ListRow("Trails", null, Icons.Rounded.Place, chevron = true) { nav.open("places") } }
            return@Section
        }
        if (p == null || p.rows.isEmpty()) {
            EmptyBlock("Shows once ${HabitsMath.PLACE_MIN} nights began at the same place · ${p?.located ?: 0} of ${p?.nights ?: 0} nights placed so far.")
            return@Section
        }
        RowGroup {
            p.rows.forEachIndexed { i, r ->
                if (i > 0) Divider()
                ListRow(
                    r.place,
                    listOfNotNull(
                        "${r.n} nights",
                        r.deep?.let { "deep ${Fmt.dur(it.roundToInt())}" },
                        r.fall?.let { "asleep in ${Fmt.dur(it.roundToInt())}" },
                    ).joinToString(" · "),
                    value = Fmt.dur(r.asleep.roundToInt()),
                )
            }
        }
        Gap(8)
        val away = HabitsWords.away(p)
        when {
            away != null -> T(away, AirType.body)
            !p.homeKnown -> Note("Name Home in WORKOUTS > Trails to tell nights away from home.")
            else -> Note("The first night away against the later ones shows from ${HabitsMath.AWAY_MIN} of each · ${p.firstN} and ${p.laterN} so far.")
        }
        val unplaced = p.nights - p.located
        val extra = listOfNotNull(
            unplaced.takeIf { it > 0 }?.let { "$it ${if (it == 1) "night" else "nights"} with no place" },
            p.small.takeIf { it > 0 }?.let { "$it ${if (it == 1) "place" else "places"} under ${HabitsMath.PLACE_MIN} nights" },
            p.viaWifi.takeIf { it > 0 }?.let { "$it placed by Wi-Fi" },
        )
        if (extra.isNotEmpty()) { Gap(8); Note(extra.joinToString(" · ").replaceFirstChar { it.uppercase() } + ".") }
    }
}

@Composable
private fun TripEntry(s: UiState) {
    val nav = LocalNav.current
    val today = LocalDate.now(LocalClock.current)
    val trip = s.out.habits.trip
    Section("Before a trip") {
        RowGroup {
            ListRow(
                "Jet-lag plan",
                trip?.let { "${JetLag.cityName(it.zone)} · ${Fmt.date(it.date, today)}" } ?: "Move your sleep to the new clock before you fly",
                Icons.Rounded.Flight, chevron = true,
            ) { nav.open(R_TRIP) }
        }
    }
}

// ---------------------------------------------------------------- Sleep debt: P7

/** Sleep > Sleep debt, after Your need and the Sleep debt history row, before the H15 wake window (P7). */
@Composable
fun RealNeedSection(s: UiState) {
    val h = s.out.habits
    if (!h.ready) return
    val a = LocalActs.current
    val today = slToday(s)
    Section("Your real sleep need", NEED_INFO) {
        val r = h.res?.need
        if (r == null) { Note("Working out your nights…"); return@Section }
        val med = r.median
        if (med == null) {
            EmptyBlock("Shows from ${HabitsMath.NEED_MIN} nights that ended without an alarm and without sleep debt · ${r.nights.size} so far.")
            Gap(8)
            Note(HabitsWords.needLeftOut(r))
            return@Section
        }
        ValueRows(listOf(
            Triple("Your real need", "Middle of ${r.nights.size} nights with no alarm and no debt", Fmt.dur(med)),
            Triple("Your need now", "Set above", Fmt.dur(r.need)),
        ))
        val offer = r.offer
        if (!s.past && offer != null && offer != r.need) {
            Gap()
            FilledButton("Use ${Fmt.dur(offer)} as my sleep need", modifier = Modifier.fillMaxWidth()) { a.setSleepNeed(offer) }
            Gap(4)
            Note("Replaces ${Fmt.dur(r.need)}. The sleep debt, the sleep score's length and readiness's sleep count against it from then on.")
        } else if (offer != null && offer == r.need) {
            Gap(8)
            Note("Your need already matches it.")
        }
        Gap()
        T("The nights it stands on" + if (r.nights.size > 7) " (newest 7 of ${r.nights.size})" else "", AirType.label, color = air.text2)
        Gap(4)
        RowGroup {
            r.nights.take(7).forEachIndexed { i, n ->
                if (i > 0) Divider()
                ListRow(Fmt.date(n.date, today), HabitsWords.needNight(n), value = Fmt.dur(n.asleep))
            }
        }
        Gap(8)
        Note(HabitsWords.needLeftOut(r))
    }
}

// ---------------------------------------------------------------- Phone at night: T11

/** Sleep > Phone at night, after Screen time against sleep, before Bedroom check (T11). */
@Composable
fun ScreenDarkSection(s: UiState) {
    val h = s.out.habits
    if (!h.ready || s.past) return
    val a = LocalActs.current
    val on = s.out.on(HabitsKeys.T11_ON)
    Section("Screen in the dark", DARK_INFO) {
        RowGroup {
            SwitchRow("Sample the room light", "While the screen is on, 18:00 to 12:00 · kept ${60} days on this phone", on) {
                a.out(OutCmd.Switch(HabitsKeys.T11_ON, it))
            }
        }
        Gap(8)
        if (needs("sleepphone", s) != null) { Note("Needs usage access (above) for the screen minutes."); return@Section }
        val d = h.res?.dark
        if (d == null || (!on && d.sampled == 0)) {
            Note(if (on) "The first night shows the morning after." else "Off. With it on, each night's screen minutes are split into dark (under " +
                "${HabitsMath.DARK_LUX.roundToInt()} lux) and lit, and set against how long you took to fall asleep.")
            return@Section
        }
        var sel by remember { mutableStateOf<Int?>(null) }
        val labels = d.hours.map { "${Fmt.clock(it.hour * 60)}–${Fmt.clock(((it.hour + 1) % 24) * 60)}" }
        Panel {
            AirChart(ChartData(
                ChartKind.BARS, d.hours.map { it.dark.toDouble() }, labels, listOf(0 to "18", 3 to "21", 6 to "00", 9 to "03"),
                "minutes in the dark, last ${d.nights} nights", { Fmt.dur(it.roundToInt()) },
                "Screen minutes in a dark room by hour, last ${d.nights} nights. ${Fmt.dur(d.dark)} of ${Fmt.dur(d.screen)} in all.",
            ), sel, { sel = it }, plot = 160.dp)
        }
        Gap(8)
        T("${Fmt.dur(d.dark)} of ${Fmt.dur(d.screen)} on the screen was in a dark room, last ${d.nights} ${if (d.nights == 1) "night" else "nights"}.", AirType.body)
        val last = d.last
        if (last?.dark2h != null && last.screen2h != null) {
            Gap(8)
            ValueRows(listOf(Triple("Last night, 2 hours before sleep", "${Fmt.dur(last.screen2h)} on the screen in all", Fmt.dur(last.dark2h))))
        }
        Gap(8)
        val k = d.link
        if (k != null) T(HabitsWords.link(k), AirType.body)
        else Note("The link to falling asleep shows from ${HabitsMath.LINK_MIN} nights a side with light samples and a time to fall asleep · ${d.linkNights} nights so far.")
        if (d.screen > 0 && d.sampled < d.screen) {
            Gap(8)
            Note("${Fmt.share(100.0 * d.sampled / d.screen)} of these screen minutes had a light sample; the rest (switch off, or Air Live not running) are left out.")
        }
    }
}

// ---------------------------------------------------------------- T15 your first hour

/** Today card id "firsthour" ("Your first hour"), after Last night: from the band's wake to 12:00. */
@Composable
fun FirstHourTodayCard(s: UiState) {
    val f = s.out.habits.res?.first ?: return
    val m = f.mornings.firstOrNull()
    val z = zone()
    if (!HabitsMath.morningShows(m, LocalClock.current.millis(), z) || m == null) return
    val nav = LocalNav.current
    SummaryCard(
        Icons.Rounded.WbTwilight, "Your first hour", m.steps?.toString() ?: clockMs(m.wake, z),
        if (m.steps != null) "min to your first steps" else "woke",
        line = "Woke ${clockMs(m.wake, z)} · " + HabitsWords.firsts(m).removePrefix("steps " + (m.steps?.let { Fmt.dur(it) } ?: "not seen") + " · "),
    ) { nav.open(R_FIRST) }
}

/** Trends, the last card, after After effects (T15). */
@Composable
fun FirstHourTrendsCard(s: UiState) {
    val nav = LocalNav.current
    val h = s.out.habits
    val f = h.res?.first
    val state = when {
        !h.ready || h.res == null -> CardState.Loading
        f == null || f.mornings.isEmpty() -> CardState.Empty("Shows the morning after a band night")
        f.cut == null -> CardState.Empty("Shows once a morning has its first steps · ${f.mornings.size} mornings so far")
        else -> CardState.Normal
    }
    SummaryCard(
        Icons.Rounded.WbTwilight, "Your first hour", f?.cut?.toString(), "min to first steps, middle",
        line = f?.let { HabitsWords.trend(it) }, state = state,
    ) { nav.open(R_FIRST) }
}

// ---------------------------------------------------------------- screens

/** A fork H screen by its id ("habits/trip", "habits/firsthour"; after "x49:"). */
@Composable
fun HabitsScreen(id: String, s: UiState) {
    when (id.removePrefix(X49.ROUTE)) {
        "habits/trip" -> TripScreen(s)
        "habits/firsthour" -> FirstHourScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

@Composable
private fun FirstHourScreen(s: UiState) {
    val f = s.out.habits.res?.first
    val today = LocalDate.now(LocalClock.current)
    val z = zone()
    DetailScreen("Your first hour", FIRST_INFO) {
        if (f == null || f.mornings.isEmpty()) { EmptyBlock("Shows the morning after a band night."); return@DetailScreen }
        Section("Early and late starts") {
            val cut = f.cut
            if (cut == null) { Note("Shows once a morning has its first steps."); return@Section }
            T("On the middle morning your first steps came ${Fmt.dur(cut)} after waking (${f.stepsN} mornings).", AirType.body)
            Gap(8)
            val ps = HabitsWords.pairs(f)
            if (ps.isEmpty()) Note("Early against late starts shows from ${HabitsMath.FIRST_MIN} days a side, today left out · ${f.stepsN} days so far.")
            else RowGroup {
                ps.forEachIndexed { i, (t, sub) ->
                    if (i > 0) Divider()
                    ListRow(t, sub)
                }
            }
            Gap(8)
            Note("Early start = first steps within ${Fmt.dur(cut)} of waking. A link in your own days, not a cause.")
        }
        Section("Each morning") {
            Note("Minutes from the band's wake to each first.")
            Gap(8)
            RowGroup {
                f.mornings.take(14).forEachIndexed { i, m ->
                    if (i > 0) Divider()
                    ListRow(Fmt.date(m.date, today), HabitsWords.firsts(m), value = "Woke ${clockMs(m.wake, z)}")
                }
            }
            if (!s.out.on(HabitsKeys.T11_ON)) { Gap(8); Note("Daylight needs Sample the room light on (SLEEP > Phone at night).") }
        }
    }
}

/** P9: pick a destination and date, then the plan. */
@Composable
private fun TripScreen(s: UiState) {
    val h = s.out.habits
    val a = LocalActs.current
    val today = LocalDate.now(LocalClock.current)
    val z = zone()
    val trip = h.trip
    var editing by remember(trip) { mutableStateOf(trip == null) }
    val rh = s.insight?.rhythm
    val bed = rh?.let { quarter(it.bedMed) } ?: 23 * 60
    val wake = rh?.let { quarter(it.wakeMed) } ?: 7 * 60
    val from = rh?.nights?.size ?: 0
    DetailScreen("Jet-lag plan", TRIP_INFO) {
        if (editing || trip == null) TripForm(trip, today, z) { t -> a.out(OutCmd.Habits(HabitsCmd.SaveTrip(t))); editing = false }
        else {
            val p = JetLag.plan(trip, z, bed, wake, from)
            if (p == null) { EmptyBlock("This time zone is not known on this phone."); return@DetailScreen }
            TripPlan(p, today, z, rh == null)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton("Change the trip") { editing = true }
                TextButton("Delete") { a.out(OutCmd.Habits(HabitsCmd.DeleteTrip)) }
            }
        }
    }
}

@Composable
private fun TripForm(trip: Trip?, today: LocalDate, z: ZoneId, save: (Trip) -> Unit) {
    var query by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf(trip?.zone) }
    var date by remember { mutableStateOf(trip?.date?.takeIf { !it.isBefore(today) } ?: today.plusDays(7)) }
    var shift by remember { mutableStateOf(trip?.shift ?: JetLag.SHIFT) }
    val all = remember { ZoneId.getAvailableZoneIds() }
    Section("Where you are flying to") {
        SearchBox(query, { query = it })
        Gap(8)
        val list = JetLag.zones(all, query, 12).let { l -> pick?.takeIf { it !in l }?.let { listOf(it) + l } ?: l }
        if (list.isEmpty()) Note("No time zone matches \"$query\".")
        else RowGroup {
            list.forEachIndexed { i, id ->
                if (i > 0) Divider()
                val d = JetLag.clock(z, ZoneId.of(id), date)
                val mark: (@Composable RowScope.() -> Unit)? = if (id == pick) { { Icon(Icons.Rounded.Check, "Picked", Modifier.size(24.dp), tint = air.accent) } } else null
                ListRow(
                    JetLag.cityName(id), "$id · ${clockWords(d)}",
                    trailing = mark,
                ) { pick = id }
            }
        }
    }
    Section("When you fly") {
        RowGroup {
            DateStep("Travel date", Fmt.date(date, today), { if (date.isAfter(today)) date = date.minusDays(1) }, { if (date.isBefore(today.plusDays(90))) date = date.plusDays(1) })
        }
    }
    Section("How fast to move") {
        Segmented(listOf("1 hour a day", "30 minutes a day"), if (shift == 60) 0 else 1) { shift = if (it == 0) 60 else 30 }
        Gap(8)
        Note("1 hour a day reaches the new clock sooner; 30 minutes is gentler.")
    }
    val p = pick
    if (p == null) Note("Pick where you are flying to.")
    else FilledButton("Make the plan for ${JetLag.cityName(p)}", modifier = Modifier.fillMaxWidth()) { save(Trip(p, date, shift)) }
}

@Composable
private fun SearchBox(value: String, onChange: (String) -> Unit) {
    val c = air
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = c.text2)
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value, { v -> onChange(v.take(40)) },
            Modifier.weight(1f).padding(vertical = 12.dp).semantics { contentDescription = "Search a city or time zone" },
            textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
            decorationBox = { inner -> if (value.isEmpty()) T("Search a city or time zone", AirType.body, color = c.text2); inner() },
        )
    }
}

/** A row with a value and minus / plus (stacked under the words with big text). */
@Composable
private fun DateStep(title: String, value: String, minus: () -> Unit, plus: () -> Unit) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    val stepper: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "A day earlier", air.accent, minus)
            T(value, AirType.bodyStrong, Modifier.widthIn(min = 96.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "A day later", air.accent, plus)
        }
    }
    if (!stacked) ListRow(title, null, trailing = { stepper() })
    else Column(Modifier.fillMaxWidth()) {
        ListRow(title, null)
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) { stepper() }
    }
}

@Composable
private fun TripPlan(p: JetPlan, today: LocalDate, z: ZoneId, guessed: Boolean) {
    val nav = LocalNav.current
    val city = JetLag.cityName(p.trip.zone)
    Column {
        T("$city · ${Fmt.date(p.trip.date, today)}", AirType.titleS)
        Gap(4)
        T(
            when {
                p.diff == 0 -> "Same clock as yours on that date: nothing to move."
                p.clock != p.diff -> "Its clock is ${clockWords(p.clock)}, but the short way round for your body is ${hrs(p.diff)} " +
                    "${if (p.east) "forward" else "back"}: go to bed and get up ${if (p.east) "earlier" else "later"}."
                p.east -> "${hrs(p.diff)} ahead of you: go to bed and get up earlier."
                else -> "${hrs(p.diff)} behind you: go to bed and get up later."
            },
            AirType.body,
        )
        if (p.trip.date.isBefore(today)) { Gap(4); Note("This trip's date has passed.") }
    }
    if (p.days.isNotEmpty()) Section("The days before you fly") {
        T("Bed to wake on the right; the light to seek and to avoid under each day. All on your own clock.", AirType.label, color = air.text2)
        Gap(4)
        RowGroup {
            p.days.forEachIndexed { i, d ->
                if (i > 0) Divider()
                ListRow(
                    Fmt.date(d.date, today),
                    "Bright light ${range(d.seek)} · dim light ${range(d.avoid)}",
                    value = "${Fmt.clock(d.bed)}–${Fmt.clock(d.wake)}",
                )
            }
        }
        Gap(8)
        Note("Moving ${hrs(p.trip.shift)} a day. " +
            if (guessed) "Starts from 23:00 and 07:00: your usual times show after 5 band nights." else "Starts from your usual ${Fmt.clock(p.usualBed)} to ${Fmt.clock(p.usualWake)} (${p.usualFrom} nights, to the nearest quarter hour).")
    }
    Section("After you land") {
        T(
            when {
                p.diff == 0 -> "Nothing to move."
                p.rest == 0 -> "Your sleep is on the new clock when you land: keep the same hours there."
                else -> "${hrs(p.rest)} still to move: about ${p.after} more ${if (p.after == 1) "day" else "days"} at the same pace, on local time."
            },
            AirType.body,
        )
        val sun = p.sun
        if (sun != null) {
            Gap(8)
            val dz = ZoneId.of(p.trip.zone)
            ValueRows(listOf(
                Triple("Sunrise", "$city, local time", clockMs(sun.first, dz)),
                Triple("Sunset", "$city, local time", clockMs(sun.second, dz)),
            ))
            Gap(8)
            Note(if (p.east || p.diff == 0) "Seek the morning light there and keep evenings dim." else "Seek the afternoon and evening light there; keep early mornings dim.")
        } else if (p.city != null) {
            Gap(8)
            Note("The sun does not rise or set in ${p.city} that day (polar day or night), so there are no sun times.")
        }
        Gap(8)
        RowGroup { ListRow("Trails", "Once the phone changes time zone: your sleep there on both clocks", Icons.Rounded.Place, chevron = true) { nav.open("places") } }
    }
    Note(JetLag.RULE)
}
