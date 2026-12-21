package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.History
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

// 4.10 fork A on screen (the heart in the day): O2 minutes at each heart rate and O3 where your heartbeats went (Heart now,
// after Today's heart), O4 calm minutes and O15 the reset menu (Stress, after the spikes inbox), T2 meeting load (Your heart
// in your day, after Meetings; "x410:pulse/meetings" lists each day), T13 last time you looked like this (Readiness, after
// the illness look-back; "x410:pulse/lookalike" shows the search). Every section draws nothing until the part has run.

private const val R_MEET = "pulse/meetings"
private const val R_LOOK = "pulse/lookalike"

private val O2_INFO = InfoText(
    what = "How many minutes of the day your heart spent at each rate, in ${Pulse.BIN} bpm steps, with the shape of your usual day behind them.",
    how = "Each minute with a band reading is counted at its rate. The dashed line is your usual day: each of the ${Pulse.USUAL_SPAN} days " +
        "before with ${Pulse.DAY_MIN} minutes or more of readings gives its share of minutes at each rate, the shares are averaged and " +
        "scaled to this day's minutes, so the two shapes compare. The high mark is the rate 90 % of your usual days' minutes stay " +
        "at or under. Days you tagged (ill, travel and the like) are left out of the usual and counted.",
    from = "Your band's heart rate by the minute (live readings over Bluetooth and synced minutes). Counted on this phone.",
    good = "Minutes with no reading are left out, so a day with the band off for hours shows only the hours it was on.",
)

private val O3_INFO = InfoText(
    what = "The day's heartbeats split by what you were doing: asleep, in a workout, walking, cycling, in a vehicle or still.",
    how = "Each minute with a band reading goes in one block, the first that fits: asleep (inside a band sleep), in a workout (a band " +
        "workout or a route you recorded), then the phone's activity detection (each change it saw stands until the next one, at " +
        "most 12 hours), then a minute with ${Pulse.WALK_STEPS} or more band steps counts as walking; anything else is not known. A " +
        "block's beats are the sum of its minute rates (a minute at 70 bpm is 70 beats); its share is of the day's beats.",
    from = "Your band's heart rate, steps, sleep and workouts, and the phone's activity detection. Worked out by Air Live.",
    good = "The phone's activity detection can be late by minutes or miss a change, and minutes it did not see stay as not known.",
)

private val O4_INFO = InfoText(
    what = "Minutes awake, still and within 10 beats of your resting heart rate, the counterpart of the stressed minutes.",
    how = "A calm minute: outside a band sleep, no band steps in the 5 minutes around it (the same still rule the stressed minutes " +
        "use), and a heart rate no more than ${Pulse.CALM_OVER_REST} bpm over resting (below resting counts too). Resting is the band's " +
        "resting heart rate that day, else the middle of your last 30. The balance sets them against that day's stressed minutes " +
        "(${DayMath.STRESS_OVER_REST}+ bpm over resting, same still rule). Your usual is the middle of the ${Pulse.USUAL_SPAN} days " +
        "before with ${Pulse.CALM_WEAR / 60} hours or more of band wear, from ${Pulse.CALM_DAYS} such days; tagged days are left out.",
    from = "Your band's heart rate, steps, sleep and resting heart rate. Worked out by Air Live.",
    good = "Heart rate and movement only: a still minute with a low heart rate counts even when your head was busy.",
)

private val O15_INFO = InfoText(
    what = "Your own short reset actions, offered when stressed minutes pile up, with how your heart did after each.",
    how = "The offer shows when ${Pulse.PILE_MIN} or more of the last 60 minutes were stressed minutes, or when a spike was caught in " +
        "the last hour (the unexplained spikes inbox). It lists ${Pulse.OFFER} of your actions: those with ${Pulse.RANK_TAKES} or more " +
        "known results first, the biggest fall first, then the ones tried least. A tap logs the action and the time. Ten minutes " +
        "later: the band's average over minutes 9 to 11 after the tap minus the average of the 5 minutes before it (from 3 " +
        "readings before and 2 after).",
    from = "Your taps and your band's heart rate by the minute. Worked out by Air Live.",
    good = "Heart rate also falls by itself after a peak, so an action's fall is a link, not a cause.",
)

private val T2_INFO = InfoText(
    what = "Your meeting hours a day set against your stressed minutes, that night's sleep and the next morning's readiness.",
    how = "Each day of the last ${Pulse.MEET_DAYS}: the calendar's events that show you as busy, not declined and not all day (5 " +
        "minutes to 8 hours long), with overlaps counted once. Back to back = the next one starts ${Pulse.B2B_MIN} minutes or less " +
        "after the last ends. Days are grouped by meeting hours: none, light (under 1 h), medium (1 h to 3 h), heavy (over 3 h); " +
        "each group shows the averages of that day's stressed minutes, the sleep that ended the next morning and the next " +
        "morning's readiness, each with its own count, from ${Pulse.GROUP_DAYS} days a group. Days you tagged are left out.",
    from = "Your calendar's busy times (start and end only, never titles) and your band's data. Worked out by Air Live.",
    good = "Busy days differ in more than meetings, so this is a link, not a cause.",
)

private val T2_DAYS_INFO = InfoText(
    what = "Each day of the last 30 with its meetings: hours (overlaps once), how many, back-to-back runs and the longest run.",
    how = "From the calendar events that show you as busy, not declined and not all day. A run is two or more meetings that each " +
        "start ${Pulse.B2B_MIN} minutes or less after the one before ends.",
    from = "Your calendar's busy times on this phone. Titles are not read.",
)

private val T13_INFO = InfoText(
    what = "The past mornings closest to this one in resting heart rate, HRV, last night's sleep and skin temperature.",
    how = "For every earlier morning with at least 3 of the 4 numbers (the last ${Pulse.LOOK_SKIP} days and tagged days left out), " +
        "each number's gap to this morning is divided by its usual spread (the middle half of its last ${Pulse.SPREAD_DAYS} days, " +
        "from ${Pulse.SPREAD_MIN} values), and the closeness is the root of the mean of those gaps squared, over the numbers both " +
        "mornings have: 0 = the same morning, 1 = one usual spread away on average. Plain arithmetic, no model. Shown from " +
        "${Pulse.LOOK_NEED} earlier mornings.",
    from = "Your band's resting heart rate, HRV, sleep and skin temperature as kept by Air Live, with the day's steps and stressed minutes.",
    good = "Mornings that look alike can go differently: what you did that day matters more than how the morning looked.",
)

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

private fun plural(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

@Composable
private fun pulseOn(s: UiState): PulseUi? = s.out.pulse.takeIf { it.ready && it.at != 0L }

private fun blockColor(b: BeatBlock, c: AirColors): Color = when (b) {
    BeatBlock.ASLEEP -> c.deep
    BeatBlock.WORKOUT -> c.z[3]
    BeatBlock.WALK -> c.z[1]
    BeatBlock.BIKE -> c.z[2]
    BeatBlock.VEHICLE -> c.seriesPrev
    BeatBlock.STILL -> c.series
    BeatBlock.UNKNOWN -> c.grid
}

// ---------------------------------------------------------------- O2 + O3 (Heart now, after Today's heart)

/** Heart > Heart now, right after Today's heart (That day's heart on a past day): O2 heart histogram, O3 where your heartbeats went. */
@Composable
fun PulseTodaySections(s: UiState) {
    val p = pulseOn(s) ?: return
    val date = heartToday(s)
    val isToday = !s.past
    val day = p.days[date] ?: return
    val skip = DayTags.now.keys
    val dayWord = if (isToday) "today" else "that day"

    Section("Minutes at each heart rate", O2_INFO) {
        if (day.worn < Pulse.DAY_MIN) {
            EmptyBlock("Shows from ${Pulse.DAY_MIN} minutes of band readings $dayWord · ${day.worn} so far.")
            return@Section
        }
        val u = Pulse.usual(p.days, date, skip)
        val hv = Pulse.histo(day, u) ?: return@Section
        val high = hv.high
        T(
            if (high != null && hv.dayAbove != null && hv.usualAbove != null)
                "${Fmt.share(hv.dayAbove)} of ${if (isToday) "today's" else "that day's"} minutes were above $high bpm; on a usual day ${Fmt.share(hv.usualAbove)} are."
            else "Half of ${if (isToday) "today's" else "that day's"} minutes were at ${hv.dayMid} bpm or under.",
            AirType.bodyStrong,
        )
        Gap()
        HistoChart(hv)
        Gap(8)
        ValueRows(listOfNotNull(
            Triple("Middle minute", "Half the minutes $dayWord at or under it · ${Fmt.dur(day.worn)} with readings", Fmt.bpm(hv.dayMid)),
            hv.usualMid?.let { Triple("Your usual middle", "${plural(hv.usualDays, "day")} before", Fmt.bpm(it)) },
        ))
        Gap(8)
        Note(
            if (u == null) "Your usual shape shows from ${Pulse.USUAL_DAYS} days with ${Pulse.DAY_MIN} minutes of readings · ${Pulse.usualCount(p.days, date, skip)} so far."
            else "Bars: $dayWord. Dashed line: your usual day over the ${plural(hv.usualDays, "day")} before, scaled to the same minutes." +
                if (hv.skipped > 0) " ${plural(hv.skipped, "tagged day")} left out." else ""
        )
    }

    Section("Where your heartbeats went", O3_INFO) {
        val b = day.blocks
        val tot = b.sumOf { it.beats }
        if (b.isEmpty() || tot == 0L) { EmptyBlock("Shows once the band has readings $dayWord."); return@Section }
        // 6.0 C-91: shares only; the one beat count is Heartbeats today's estimate
        T("Shares of your beats in the ${Fmt.dur(b.sumOf { it.minutes })} with readings $dayWord", AirType.bodyStrong)
        Gap()
        ShareBar(b, tot)
        Gap()
        ValueRows(b.map { x ->
            Triple(x.block.word, "${Fmt.dur(x.minutes)} · average ${Fmt.bpm(x.avg)}", Fmt.share(100.0 * x.beats / tot))
        })
        Gap(8)
        val unknown = b.firstOrNull { it.block == BeatBlock.UNKNOWN }
        Note(
            "Asleep and workouts from the band; walking, cycling, in a vehicle and still from the phone's activity detection." +
                (unknown?.let { " Not known: ${Fmt.dur(it.minutes)} the phone saw no activity, shown as they are, never spread over the others." } ?: "")
        )
    }
}

/** O2: bars per 5-bpm bin with the usual day as a dashed line. */
@Composable
private fun HistoChart(h: Pulse.Histo) {
    var sel by remember { mutableStateOf<Int?>(null) }
    val labels = h.day.indices.map { i -> "${h.lo + i * Pulse.BIN}–${h.lo + i * Pulse.BIN + Pulse.BIN - 1} bpm" }
    val ticks = h.day.indices.filter { (h.lo + it * Pulse.BIN) % 20 == 0 }.map { it to "${h.lo + it * Pulse.BIN}" }
    val peak = h.day.indices.maxByOrNull { h.day[it] }
    AirChart(
        ChartData(
            ChartKind.BARS, h.day.map { it.toDouble() }, labels, ticks, "minutes", { Fmt.dur(it.roundToInt()) },
            "Minutes at each heart rate in ${Pulse.BIN} bpm steps from ${h.lo} bpm." +
                (peak?.let { " Most minutes at ${labels[it]}: ${Fmt.dur(h.day[it])}." } ?: "") +
                (h.usual?.let { " The dashed line is your usual day scaled to the same minutes." } ?: ""),
            prev = h.usual, yMin = 0.0,
        ),
        sel, { sel = it }, plot = 160.dp,
    )
}

/** O3: one bar split by block share, each segment named in the rows under it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareBar(b: List<BlockSum>, tot: Long) {
    val c = air
    val talk = "Share of the day's beats: " + b.joinToString(", ") { "${it.block.word} ${Fmt.share(100.0 * it.beats / tot)}" } + "."
    Column {
        Canvas(Modifier.fillMaxWidth().height(28.dp).clearAndSetSemantics { contentDescription = talk }) {
            var x = 0f
            val gap = 2.dp.toPx()
            b.forEach { s ->
                val w = size.width * s.beats / tot
                if (w > 0.5f) drawRoundRect(blockColor(s.block, c), Offset(x, 0f), Size((w - gap).coerceAtLeast(1f), size.height), CornerRadius(4.dp.toPx()))
                x += w
            }
        }
        Gap(8)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            b.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.width(12.dp).height(12.dp)) { drawRoundRect(blockColor(s.block, c), cornerRadius = CornerRadius(3.dp.toPx())) }
                    Spacer(Modifier.width(6.dp))
                    T(s.block.word, AirType.secondary, color = c.text2)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- O4 + O15 (Stress, after the spikes inbox)

/** Heart > Stress, after the spikes inbox, before History: O4 calm minutes, O15 the reset menu. */
@Composable
fun PulseStressSections(s: UiState) {
    val p = pulseOn(s) ?: return
    val date = heartToday(s)
    val isToday = !s.past
    val skip = DayTags.now.keys
    val day = p.days[date]
    val dayWord = if (isToday) "today" else "that day"

    Section("Calm minutes", O4_INFO) {
        val c = day?.calm
        if (day == null || c == null) {
            EmptyBlock(if (day == null) "Shows once the band has readings $dayWord." else "Needs a resting heart rate from your band to count calm minutes.")
            return@Section
        }
        val (u, have) = Pulse.calmUsual(p.days, date, skip)
        Row(verticalAlignment = Alignment.Bottom) {
            ValueUnit(Fmt.dur(c.calm), "", AirType.numL, Modifier.weight(1f))
            u?.let { StatusPill(if (c.calm < it.value * 0.7) Tone.WATCH else Tone.NEUTRAL, "usual ${Fmt.dur(it.value)}") }
        }
        T("awake, still and within ${Pulse.CALM_OVER_REST} bpm of resting (${c.rest} bpm), $dayWord", AirType.body, color = air.text2)
        Gap()
        if (c.longestLen > 0) T(
            "Longest calm stretch: ${Pulse.clock(c.longestFrom)} to ${Pulse.clock(c.longestFrom + c.longestLen)}, ${Fmt.dur(c.longestLen)}.",
            AirType.body,
        )
        Gap()
        BalanceBar(c)
        Gap(8)
        Note(
            (if (c.from == RestFrom.DAY) "Resting: the band's for $dayWord." else "Resting: the middle of your last 30 (the band has none for $dayWord yet).") +
                " " + (u?.let { "Usual: the middle of ${plural(it.days, "day")}" + (if (it.skipped > 0) ", ${plural(it.skipped, "tagged day")} left out" else "") + "." }
                ?: "Your usual shows from ${Pulse.CALM_DAYS} days with ${Pulse.CALM_WEAR / 60} hours of wear · $have so far.")
        )
    }

    if (isToday) ResetMenu(s, p)
}

/** O4: calm against stressed minutes of the same day, both numbers written out. */
@Composable
private fun BalanceBar(c: Calm) {
    val col = air
    val tot = (c.calm + c.stressed).coerceAtLeast(1)
    val ratio = if (c.stressed > 0) "${Fmt.num(c.calm.toDouble() / c.stressed, 1)} calm minutes for each stressed minute" else ""
    val talk = "Calm ${Fmt.dur(c.calm)} against stressed ${Fmt.dur(c.stressed)}." + if (ratio.isNotEmpty()) " $ratio." else ""
    Column(Modifier.clearAndSetSemantics { contentDescription = talk }) {
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val w = size.width * c.calm / tot
            val gap = if (c.calm > 0 && c.stressed > 0) 2.dp.toPx() else 0f
            if (c.calm > 0) drawRoundRect(col.good, Offset(0f, 0f), Size((w - gap).coerceAtLeast(1f), size.height), CornerRadius(4.dp.toPx()))
            if (c.stressed > 0) drawRoundRect(col.watch, Offset(w, 0f), Size((size.width - w).coerceAtLeast(1f), size.height), CornerRadius(4.dp.toPx()))
        }
        Gap(6)
        Row {
            T("Calm ${Fmt.dur(c.calm)}", AirType.label, Modifier.weight(1f))
            T("Stressed ${Fmt.dur(c.stressed)}", AirType.label)
        }
        if (ratio.isNotEmpty()) T("Balance: $ratio.", AirType.secondary, color = col.text2)
    }
}

/** O15: the offer, your list with each action's record, adding and editing, the nudge switch. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResetMenu(s: UiState, p: PulseUi) {
    val a = LocalActs.current
    var edit by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf("") }
    Section("Your reset menu", O15_INFO) {
        val pile = p.pile
        if (pile?.on == true) {
            Panel {
                T(
                    if (pile.stressed >= Pulse.PILE_MIN) "${plural(pile.stressed, "stressed minute")} in the last hour."
                    else "A heart-rate spike was caught in the last hour.",
                    AirType.bodyStrong,
                )
                Gap(8)
                val offer = Pulse.offer(p.resets, p.taken)
                if (offer.isEmpty()) T("Nothing to offer yet: your list below is empty.", AirType.body)
                else {
                    T("Try one of yours, then tap the one you took:", AirType.body)
                    Gap(8)
                    offer.forEach { r ->
                        TonalButton(r.action, modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Pulse(PulseCmd.Take(r.action))) }
                        Gap(8)
                    }
                }
            }
            Gap()
        }
        val recs = Pulse.records(p.resets, p.taken)
        if (recs.isEmpty()) {
            T("No actions yet. Add two or three short things that work for you; the app offers them when stressed minutes pile up.", AirType.body)
        } else {
            val best = recs.filter { it.known >= Pulse.RANK_TAKES && (it.avg ?: 0.0) < 0 }.minByOrNull { it.avg!! }
            RowGroup {
                recs.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    val sub = when {
                        r.taken == 0 -> "Not taken yet"
                        r.known == 0 -> "Taken ${plural(r.taken, "time")} · the heart 10 minutes later shows once the band's minutes cover it"
                        else -> "Taken ${plural(r.taken, "time")} · heart 10 minutes later: ${Fmt.num(r.avg!!, 0).let { v -> if (r.avg > 0.5) "+$v" else v }} bpm on average" +
                            (if (r.known < Pulse.RANK_TAKES) " (${r.known} known; ranks from ${Pulse.RANK_TAKES})" else " (${r.known} known)") +
                            (if (r == best) " · the biggest fall so far" else "")
                    }
                    ListRow(r.action, sub, trailing = {
                        if (edit) Column(horizontalAlignment = Alignment.End) {
                            TextButton("Up") { a.out(OutCmd.Pulse(PulseCmd.Move(r.action, true))) }
                            TextButton("Down") { a.out(OutCmd.Pulse(PulseCmd.Move(r.action, false))) }
                            TextButton("Remove") { a.out(OutCmd.Pulse(PulseCmd.Remove(r.action))) }
                        } else TextButton("Took it") { a.out(OutCmd.Pulse(PulseCmd.Take(r.action))) }
                    })
                }
            }
            Gap(8)
            TextButton(if (edit) "Done" else "Edit the list") { edit = !edit }
        }
        if (p.resets.size < Pulse.MAX_ACTIONS) {
            Gap()
            val left = Pulse.SUGGESTED.filter { sg -> p.resets.none { it.equals(sg, ignoreCase = true) } }
            if (left.isNotEmpty()) {
                T("Add one", AirType.label, color = air.text2)
                Gap(8)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    left.forEach { sg -> Chip(sg, false) { a.out(OutCmd.Pulse(PulseCmd.Add(sg))) } }
                }
                Gap(8)
            }
            AddBox(typed, { typed = it }) { if (typed.isNotBlank()) { a.out(OutCmd.Pulse(PulseCmd.Add(typed))); typed = "" } }
        }
        val recent = p.taken.takeLast(5).reversed()
        if (recent.isNotEmpty()) {
            Gap()
            T("Your last taps", AirType.label, color = air.text2)
            Gap(8)
            val clock = LocalClock.current
            val today = LocalDate.now(clock)
            val nowMs = clock.millis()
            ValueRows(recent.map { t ->
                val d = java.time.Instant.ofEpochMilli(t.t).atZone(heartZone)
                Triple(
                    t.action, "${Fmt.date(d.toLocalDate(), today)} · ${Fmt.clock(d.toLocalTime())}",
                    t.change?.let { "${Pulse.signed(it)} bpm" } ?: if (nowMs - t.t < 12 * Pulse.MIN_MS) "waiting" else "no reading",
                )
            })
        }
        Gap()
        RowGroup {
            SwitchRow(
                "Nudge me when they pile up", "A notification with your actions · at most one every 2 hours, 08:00 to 22:00",
                s.out.on(PulseWork.NUDGE_KEY),
            ) { a.out(OutCmd.Switch(PulseWork.NUDGE_KEY, it)) }
        }
        Gap(8)
        Note("Heart rate also falls by itself after a peak: an action's fall is a link, not a cause.")
    }
}

@Composable
private fun AddBox(value: String, onChange: (String) -> Unit, add: () -> Unit) {
    val c = air
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value, { v -> onChange(v.take(40)) },
                Modifier.weight(1f).padding(vertical = 12.dp).semantics { contentDescription = "Your own reset action" },
                textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
                decorationBox = { inner -> if (value.isEmpty()) T("Your own, e.g. a stretch", AirType.body, color = c.text2); inner() },
            )
        }
        Spacer(Modifier.width(8.dp))
        TonalButton("Add") { add() }
    }
}

// ---------------------------------------------------------------- T2 (Your heart in your day, after Meetings)

/** Heart > Your heart in your day, right after Meetings: T2 meeting load. */
@Composable
fun MeetingLoadSection(s: UiState) {
    val p = pulseOn(s) ?: return
    val nav = LocalNav.current
    Section("Meeting load", T2_INFO) {
        needs("context.meetings", s)?.let { NeedsBlock(it); return@Section }
        val m = p.meet
        if (m == null) { Note("Your calendar's busy times are read once Air Live has run a minute."); return@Section }
        val busy = m.days.filter { it.count > 0 }
        if (busy.isEmpty()) { EmptyBlock("No busy calendar events in the last ${Pulse.MEET_DAYS} days."); return@Section }
        val last = busy.last()
        val today = LocalDate.now(LocalClock.current)
        T(
            "${Fmt.date(last.date, today)}: ${Fmt.dur(last.minutes)} in ${plural(last.count, "meeting")}" +
                (if (last.runs > 0) ", up to ${last.longest} back to back" else "") + ".",
            AirType.bodyStrong,
        )
        Gap()
        MeetLead(m)?.let { T(it, AirType.body); Gap() }
        ValueRows(m.groups.filter { it.days > 0 }.map { g ->
            val parts = if (g.days < Pulse.GROUP_DAYS) "averages show from ${Pulse.GROUP_DAYS} days"
            else listOfNotNull(
                g.stress?.let { "stressed ${Fmt.dur(it.roundToInt())} (${g.stressN})" },
                g.asleep?.let { "asleep that night ${Fmt.dur(it.roundToInt())} (${g.asleepN})" },
                g.ready?.let { "readiness next morning ${it.roundToInt()} (${g.readyN})" },
            ).joinToString(" · ").ifEmpty { "no band data on these days" }
            Triple("${g.kind.word} · ${g.kind.rule}", parts, plural(g.days, "day"))
        })
        Gap(8)
        Note("Each average's own count of days is in brackets." + (if (m.skipped > 0) " ${plural(m.skipped, "tagged day")} left out." else "") + " A link, not a cause.")
        Gap()
        RowGroup {
            ListRow("Each day of the last ${Pulse.MEET_DAYS}", "Meeting hours, how many and back-to-back runs", Icons.Rounded.CalendarMonth, chevron = true) { nav.open(X410.ROUTE + R_MEET) }
        }
    }
}

/** T2's lead line: heavy (else medium) against light (else none) days, when both have [Pulse.GROUP_DAYS] days. */
private fun MeetLead(m: MeetLoad): String? {
    val g = m.groups.associateBy { it.kind }
    val hi = listOf(MeetKind.HEAVY, MeetKind.MEDIUM).mapNotNull { g[it] }.firstOrNull { it.days >= Pulse.GROUP_DAYS } ?: return null
    val lo = listOf(MeetKind.LIGHT, MeetKind.NONE).mapNotNull { g[it] }.firstOrNull { it.days >= Pulse.GROUP_DAYS } ?: return null
    val bits = listOfNotNull(
        if (hi.stress != null && lo.stress != null) (hi.stress - lo.stress).roundToInt().let { d -> "${Fmt.dur(abs(d))} ${if (d >= 0) "more" else "fewer"} stressed minutes" } else null,
        if (hi.asleep != null && lo.asleep != null) (hi.asleep - lo.asleep).roundToInt().let { d -> "${Fmt.dur(abs(d))} ${if (d >= 0) "more" else "less"} sleep that night" } else null,
        if (hi.ready != null && lo.ready != null) (hi.ready - lo.ready).roundToInt().let { d -> "readiness ${if (d >= 0) "+$d" else "−${abs(d)}"} the next morning" } else null,
    )
    if (bits.isEmpty()) return null
    return "On ${hi.kind.word.lowercase()} meeting days: " + bits.joinToString(", ") + " than on ${if (lo.kind == MeetKind.NONE) "days with none" else "light ones"}."
}

// ---------------------------------------------------------------- T13 (Readiness, after the illness look-back)

private fun morningLine(m: LookMorning): String = listOfNotNull(
    m.rest?.let { "resting ${Fmt.bpm(it)}" }, m.hrv?.let { "HRV ${Fmt.num(it)} ms" },
    m.asleep?.let { "asleep ${Fmt.dur(it)}" }, m.skin?.let { "skin ${Fmt.change(it, 1)} °C" },
).joinToString(" · ")

private fun wentLine(x: LookMatch): String = listOfNotNull(
    x.steps?.let { "${Fmt.count(it)} steps" }, x.stressed?.let { "${Fmt.dur(it)} stressed" },
    x.nextAsleep?.let { "then ${Fmt.dur(it)} asleep" }, x.nextRest?.let { "resting ${Fmt.bpm(it)} the morning after" },
).joinToString(" · ").ifEmpty { "no band data kept for that day" }

@Composable
private fun lookOf(s: UiState): LookAlike? {
    val year = s.insight?.year.orEmpty()
    val date = heartToday(s)
    val skip = DayTags.now.keys
    return remember(year.size, year.lastOrNull(), date, skip) { Pulse.lookAlike(year, date, skip) }
}

/** Readiness (Today's Readiness card and Heart), after the illness look-back, before History: T13 last time you looked like this. */
@Composable
fun LookAlikeSection(s: UiState) {
    pulseOn(s) ?: return
    val nav = LocalNav.current
    val la = lookOf(s)
    val today = LocalDate.now(LocalClock.current)
    Section("Last time you looked like this", T13_INFO) {
        if (la == null) { Note("Shows when the band gives at least 3 of this morning's resting heart rate, HRV, sleep and skin temperature."); return@Section }
        T("${if (s.past) "That morning" else "This morning"}: ${morningLine(la.today)}", AirType.body)
        Gap()
        if (la.matches.isEmpty()) { Note("Shows from ${Pulse.LOOK_NEED} earlier mornings with 3 of the numbers · ${la.searched} so far."); return@Section }
        RowGroup {
            la.matches.forEachIndexed { i, x ->
                if (i > 0) Divider()
                ListRow(Fmt.date(x.m.date, today) + " · closeness ${Fmt.num(x.distance, 2)}", morningLine(x.m) + "\n" + wentLine(x), Icons.Rounded.History)
            }
        }
        Gap(8)
        Note("Closeness: 0 = the same morning, 1 = one usual spread away on average. Plain arithmetic over ${la.searched} earlier mornings.")
        Gap()
        RowGroup {
            ListRow("How the search works", "The spreads used and every number side by side", chevron = true) { nav.open(X410.ROUTE + R_LOOK) }
        }
    }
}

/**
 * 5.2 B1, T13 on Today (Today card "lookalike"; REDLINE's moment slot): mornings 04:00 to noon, once this morning has 3 of
 * the 4 numbers and there are [Pulse.LOOK_NEED] earlier mornings to search: the closest one and how that day went. Opens
 * the side-by-side screen.
 */
@Composable
fun LookAlikeTodayCard(s: UiState) {
    val clock = LocalClock.current
    val now = java.time.LocalTime.now(clock)
    if (!Moments.shows("lookalike", DayMoment.WAKING, now.hour * 60 + now.minute)) return
    val la = lookOf(s) ?: return
    val best = la.matches.firstOrNull() ?: return
    val nav = LocalNav.current
    val today = LocalDate.now(clock)
    SummaryCard(
        Icons.Rounded.History, "Last time you looked like this", Fmt.date(best.m.date, today),
        line = "That day: " + wentLine(best) + ".",
        source = "The closest of ${la.searched} earlier mornings in resting heart rate, HRV, sleep and skin temperature",
        basis = Bases.at("lookalike", la.searched),
    ) { nav.open(X410.ROUTE + R_LOOK) }
}

// ---------------------------------------------------------------- the screens

/** A 4.10 fork A screen ("x410:pulse..."). */
@Composable
fun PulseScreen(id: String, s: UiState) {
    when (id) {
        R_MEET -> MeetDaysScreen(s)
        R_LOOK -> LookScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

@Composable
private fun MeetDaysScreen(s: UiState) {
    val m = s.out.pulse.meet
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("Meetings by day", T2_DAYS_INFO) {
        needs("context.meetings", s)?.let { NeedsBlock(it); return@DetailScreen }
        Section("The last ${Pulse.MEET_DAYS} days") {
            if (m == null || m.days.isEmpty()) { EmptyBlock("No days read yet."); return@Section }
            ValueRows(m.days.reversed().map { d ->
                Triple(
                    "${Fmt.date(d.date, today)}",
                    if (d.count == 0) "No meetings" else "${plural(d.count, "meeting")} · ${d.kind.word.lowercase()}" + (if (d.runs > 0) " · ${plural(d.runs, "back-to-back run")}, longest ${d.longest} meetings" else ""),
                    if (d.count == 0) "–" else Fmt.dur(d.minutes),
                )
            })
        }
    }
}

@Composable
private fun LookScreen(s: UiState) {
    val la = lookOf(s)
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("Mornings like this one", T13_INFO) {
        if (la == null) { EmptyBlock("Needs at least 3 of this morning's resting heart rate, HRV, sleep and skin temperature."); return@DetailScreen }
        Section("The usual spreads") {
            ValueRows(listOf(
                Triple("Resting heart rate", null, la.spreadRest?.let { Fmt.num(it, 1) + " bpm" } ?: "not used"),
                Triple("HRV", null, la.spreadHrv?.let { Fmt.num(it, 1) + " ms" } ?: "not used"),
                Triple("Asleep", null, la.spreadAsleep?.let { Fmt.dur(it.roundToInt()) } ?: "not used"),
                Triple("Skin temperature", null, la.spreadSkin?.let { Fmt.num(it, 2) + " °C" } ?: "not used"),
            ))
            Gap(8)
            Note("The middle half of each number over the last ${Pulse.SPREAD_DAYS} days; a number with fewer than ${Pulse.SPREAD_MIN} values or no spread is not used.")
        }
        Section("Side by side") {
            if (la.matches.isEmpty()) { EmptyBlock("Shows from ${Pulse.LOOK_NEED} earlier mornings · ${la.searched} so far."); return@Section }
            (listOf(null) + la.matches).forEach { x ->
                val m = x?.m ?: la.today
                Panel {
                    T(if (x == null) "${if (s.past) "That" else "This"} morning" else "${Fmt.date(m.date, today)} · closeness ${Fmt.num(x.distance, 2)}", AirType.bodyStrong)
                    Gap(8)
                    ValueRows(listOf<Triple<String, String?, String>>(
                        Triple("Resting", null, m.rest?.let { Fmt.bpm(it) } ?: "–"),
                        Triple("HRV", null, m.hrv?.let { "${Fmt.num(it)} ms" } ?: "–"),
                        Triple("Asleep", null, m.asleep?.let { Fmt.dur(it) } ?: "–"),
                        Triple("Skin", null, m.skin?.let { "${Fmt.change(it, 1)} °C" } ?: "–"),
                    ))
                    if (x != null) { Gap(8); Note("How it went: " + wentLine(x) + ".") }
                }
                Gap()
            }
            if (la.skipped > 0) Note("${plural(la.skipped, "tagged day")} left out.")
        }
    }
}
