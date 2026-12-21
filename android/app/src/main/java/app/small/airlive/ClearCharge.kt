package app.small.airlive

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

/*
 * Air Live 4.14 fork D: W3 the best time to charge the band. The Band sheet (ChargeRow: one row, the windows or why not yet)
 * and "x414:charge" (the window for today's kind of day, weekdays and weekends, the drain and the charge rate behind it, the
 * reminder switch and the method).
 */

private val chargeInfo = InfoText(
    what = "The best time to charge the band: the waking hour with no sleep and the fewest workouts and steps, weekdays and weekends apart.",
    how = "From the last 28 days with the band's steps and a night recorded, each hour of the day counts the days with sleep in it, the days with a workout or recording in it, and the median steps in it. Waking hours have steps on at least 3 days in 4 and sleep on none. The window starts on the hour with the fewest days with sleep, then with a workout, then the fewest steps. Its length is the time on the charger that puts back a day's drain once both rates are measured; until then, the whole hour.",
    from = "The band's own battery percentage over Bluetooth and in your recordings; the band's steps, sleep and workouts through Health Connect, and your recordings.",
    good = "A suggestion from your usual days: a day unlike them can still have a walk or a nap in that hour.",
)

private val drainInfo = InfoText(
    what = "How fast the band's battery falls, in percent an hour.",
    how = "The readings kept while the band was linked are cut into runs that only fall; a gap of more than 3 hours ends a run. Each run of half an hour or more gets a least-squares slope, and the drain is their mean weighted by hours. It shows from 6 hours of such runs.",
    from = "The band's own battery percentage over Bluetooth (kept whenever it changes, and every 30 minutes), and the battery column of your recordings.",
    good = "A day's drain is this times 24 hours.",
)

private val rateInfo = InfoText(
    what = "How fast the band's battery fills on its charger, in percent an hour.",
    how = "Runs of readings that only rise, by 5 percent or more, get a least-squares slope; the rate is their mean weighted by hours. Until the band has been seen charging while linked to this phone, it says not measured yet and no rate is assumed.",
    from = "The band's own battery percentage over Bluetooth while it charges.",
    good = "With both rates, the window's length is the time a day's drain takes to put back, rounded up to 10 minutes.",
)

@Composable
private fun CGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

/** The Band sheet's row: the windows, or why there is none yet. */
internal fun chargeRowWords(c: ChargeUi): String {
    val p = c.plan ?: return if (c.working) "Working it out…" else "Not worked out yet"
    if (!p.enough) return "Needs ${ChargeMath.MIN_DAYS} days of steps and sleep: has ${p.days}"
    return listOfNotNull(
        p.weekday?.let { "Weekdays ${ChargeMath.span(it)}" },
        p.weekend?.let { "weekends ${ChargeMath.span(it)}" },
    ).joinToString(" · ").replaceFirstChar { it.uppercase() }.ifEmpty { "No waking hour without sleep found yet" }
}

/** Why the card for today's kind of day has no window. */
internal fun chargeWhy(c: ChargeUi, weekend: Boolean): String {
    val p = c.plan ?: return if (c.working) "Working it out…" else "Not worked out yet: it needs the band's history on this phone."
    if (!p.enough) return "Needs ${ChargeMath.MIN_DAYS} days with the band's steps and a night recorded: has ${p.days} of the last ${ChargeMath.SPAN_DAYS}."
    val n = if (weekend) p.weekends else p.weekdays
    return if (n < ChargeMath.MIN_KIND_DAYS) "Needs ${ChargeMath.MIN_KIND_DAYS} ${if (weekend) "weekend days" else "weekdays"} of data: has $n."
    else "No waking hour without sleep on every ${if (weekend) "weekend day" else "weekday"} yet."
}

/** The Band sheet (ClearApp.kt BandSheet), after Last sync's RowGroup: one row opening "x414:charge" ([onClose] closes the sheet first). */
@Composable
fun ChargeRow(s: UiState, onClose: () -> Unit = {}) {
    val nav = LocalNav.current
    RowGroup {
        ListRow("Best time to charge", chargeRowWords(s.out.charge), Icons.Rounded.Schedule, chevron = true) { onClose(); nav.open(X414.ROUTE + "charge") }
    }
}

/** "x414:charge..." screens. */
@Composable
fun ChargeScreen(id: String, s: UiState) {
    val a = LocalActs.current
    LaunchedEffect(id) { a.out(OutCmd.Charge(ChargeCmd.Refresh)) }
    val c = s.out.charge
    val p = c.plan
    val weekend = ChargeRemind.weekendDay(LocalDate.now(LocalClock.current))
    val on = s.out.on(ChargeKeys.REMIND)
    DetailScreen("Best time to charge", chargeInfo) {
        val w = p?.let { if (weekend) it.weekend else it.weekday }
        SummaryCard(
            Icons.Rounded.BatteryFull, "Best time to charge", w?.let { ChargeMath.span(it) },
            line = w?.let { ChargeMath.sentence(it) },
            state = if (w != null) CardState.Normal else CardState.Empty(chargeWhy(c, weekend)),
        )
        if (p != null) {
            Section("Weekdays and weekends") {
                // Too few days in all: the card above says why, so only the counts below (no rows repeating it)
                if (p.enough) {
                    // The window in the title, not a value column: at large text a value column squeezes the line under it
                    RowGroup {
                        ListRow("Weekdays" + (p.weekday?.let { " " + ChargeMath.span(it) } ?: ""), p.weekday?.let { kindLine(it) } ?: chargeWhy(c, false), Icons.Rounded.Schedule)
                        Divider(56.dp)
                        ListRow("Weekends" + (p.weekend?.let { " " + ChargeMath.span(it) } ?: ""), p.weekend?.let { kindLine(it) } ?: chargeWhy(c, true), Icons.Rounded.Schedule)
                    }
                    CGap(8)
                }
                Note("From ${p.days} of the last ${ChargeMath.SPAN_DAYS} days with the band's steps and a night recorded: ${p.weekdays} weekdays and ${p.weekends} weekend days.")
            }
            Section("Drain", drainInfo) {
                val dr = p.drain
                if (dr == null) Note("Not enough yet: the drain shows from ${Fmt.num(ChargeMath.MIN_DRAIN_H)} hours of falling readings with the band linked; it has ${Fmt.num(p.drainHours, 1)} hours.")
                else ValueRows(listOf(
                    Triple("Drain", "${dr.stretches} falling ${if (dr.stretches == 1) "stretch" else "stretches"}, ${Fmt.num(dr.hours, if (dr.hours >= 10) 0 else 1)} hours with the band linked", "${Fmt.num(dr.perHour, 1)} % an hour"),
                    Triple("A day's drain", "the drain times 24 hours", "${Fmt.num(dr.perHour * 24)} %"),
                ))
            }
            Section("Charge rate", rateInfo) {
                val ch = p.charge
                val dr = p.drain
                if (ch == null) Note("Charge time not measured yet: the band has not been seen charging while linked to this phone, so no rate is assumed and the window is the whole hour.")
                else ValueRows(listOfNotNull(
                    Triple("Charge rate", "${ch.stretches} rising ${if (ch.stretches == 1) "stretch" else "stretches"}, ${Fmt.dur((ch.hours * 60).toInt())} on the charger", "${Fmt.num(ch.perHour)} % an hour"),
                    if (dr != null && p.minutes != null) Triple("Time for a day's drain", "${Fmt.num(dr.perHour * 24)} % at ${Fmt.num(ch.perHour)} % an hour, rounded up to 10 minutes", Fmt.dur(p.minutes)) else null,
                ))
            }
        }
        Section("Reminder") {
            RowGroup {
                SwitchRow("Remind me when the window starts", if (on) "At most once a day, as the window starts" else "Off: no reminder", on, Icons.Rounded.Notifications) {
                    a.out(OutCmd.Switch(ChargeKeys.REMIND, it))
                }
            }
            CGap(8)
            Note("At most once a day, at the start of that day's window. Android may move it by a few minutes; with One notification a day on, it waits like the other reminders.")
        }
        Section("Method") {
            Note("The band's battery: Air Live keeps the percentage whenever it changes while the band is linked, and every 30 minutes while it holds, and reads the battery column of your recordings.")
            CGap(4)
            Note("Your hours: the band's steps a minute, its nights and naps, its workouts and your recordings, for each of the last ${ChargeMath.SPAN_DAYS} days with steps and a night; weekdays and weekends are worked out apart.")
            CGap(4)
            Note("Fewer than ${ChargeMath.MIN_DAYS} such days: no window is suggested.")
        }
    }
}

/** "20 weekdays · nothing lost · 120 steps in it (median)". */
private fun kindLine(w: ChargeWindow): String {
    val lost = if (w.sleepDays == 0 && w.workDays == 0) "no sleep or workout in it" else ChargeMath.lost(w).removeSuffix(".")
    return "${w.days} ${if (w.weekend) "weekend days" else "weekdays"} · $lost · ${Fmt.count(w.steps)} steps in it (median)"
}
