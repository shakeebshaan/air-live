package app.small.airlive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.roundToInt

/*
 * 4.0 CLEAR, fork A: Settings > Band and data (IA.md `settings-data`) and Settings > Screen speed (`settings-speed`).
 */

private fun dataHour(h: Int) = String.format(Locale.US, "%02d:00", h)

private fun dataMonth(d: LocalDate) = "${d.month.getDisplayName(DateStyle.FULL, Locale.UK)} ${d.year}"

/** "every 60 s", "every 5 min" for a record type's finest detail. */
private fun dataGrain(s: Long): String = if (s < 90) "every $s s" else "every ${Fmt.dur(((s + 30) / 60).toInt())}"

// ---------------------------------------------------------------- Band and data

@Composable
fun DataScreen(s: UiState) {
    DetailScreen("Band and data", InfoText(
        "Where every number in Air Live comes from and how fresh it is.",
        "Your band syncs to Google Health on this phone, which writes to Health Connect; Air Live reads Health Connect every minute while open. The live heart rate comes straight from the band over Bluetooth.",
        "Your band, Google Health, Health Connect and this phone.",
        "Kept on this phone only: never uploaded, left out of backups.",
    )) {
        DataSources(s)
        DataFresh(s)
        DataRecords(s)
        DataStepBins(s)
        DataWear(s)
        DataFill(s)
        DataStorage(s)
        DataLog()
        DataOrigins(s)
    }
}

@Composable
private fun DataSources(s: UiState) {
    val a = LocalActs.current
    val h = s.history
    val live = s.connected && s.bpm != null
    Section("Where it comes from") {
        RowGroup {
            ListRow(
                "Live heart rate", if (live) "Your band over Bluetooth, about once a second" else if (s.connected) "Linked · waiting for a heart reading" else "Your band over Bluetooth · not linked now",
                Icons.Rounded.Bluetooth, pill = if (live) Tone.GOOD to "Live" else null,
            )
            Divider(56.dp)
            ListRow(
                "Everything else", "Your band → Google Health → Health Connect → Air Live, checked every minute" + (h?.newest?.let { " · synced ${heartClock(it)}" } ?: ""),
                Icons.Rounded.Favorite,
            )
            s.batteryPct?.let { b -> Divider(56.dp); ListRow("Band battery", "From the band", Icons.Rounded.BatteryFull, value = Fmt.pct(b)) }
        }
        needs("band", s)?.let { Spacer(Modifier.height(12.dp)); NeedsBlock(it) }
        if (!s.connected && needs("band", s) == null) { Spacer(Modifier.height(12.dp)); TonalButton(if (s.scanning) "Searching…" else "Connect the band", Icons.Rounded.Bluetooth) { a.scan() } }
    }
}

@Composable
private fun DataFresh(s: UiState) {
    val h = s.history
    val now = Instant.now(LocalClock.current)
    val live = s.connected && s.bpm != null
    Section("How fresh it is") {
        ValueRows(listOf(
            Triple("Heart rate", if (live) "Live over Bluetooth" else "No live reading", if (live) (if (s.hrStaleS <= 1) "now" else "${s.hrStaleS} s ago") else "–"),
            Triple("Steps", h?.stepsNewest?.let { "The band's newest steps end ${heartClock(it)}" } ?: "No band steps synced today", h?.stepsNewest?.let { heartAgo(it, now) } ?: "–"),
            Triple("Sleep", h?.sleepEnd?.let { "Last night ended ${heartClock(it)}" } ?: "No night synced", h?.sleepEnd?.let { heartAgo(it, now) } ?: "–"),
            Triple("Newest record", h?.newest?.let { "At ${heartClock(it)} · checked every minute" } ?: "No band record synced yet", h?.newest?.let { heartAgo(it, now) } ?: "–"),
        ))
        Spacer(Modifier.height(8.dp))
        Note("The band syncs to Google Health every so often; a record 10 to 40 minutes old is normal.")
    }
}

private class DataRec(val title: String, val key: String, val kind: Kind, val value: String?)

@Composable
private fun DataRecords(s: UiState) {
    val nav = LocalNav.current
    val h = s.history
    Section("Today's records") {
        if (needs("history", s) != null) { NeedsBlock(needs("history", s)!!); return@Section }
        if (h == null) {
            EmptyBlock("Nothing read from Health Connect yet.")
            return@Section
        }
        val rows = listOf(
            DataRec("Steps", "steps", Kind.STEPS, h.steps?.let { Fmt.count(it) }),
            DataRec("Distance", "distance", Kind.DISTANCE, h.distanceM?.let { Fmt.dist(it) }),
            DataRec("Calories burned", "kcal", Kind.TOTAL_KCAL, h.totalKcal?.let { Fmt.kcal(it) }),
            DataRec("Heart rate today", "hrAvg", Kind.HEART_RATE, if (h.hrLow != null && h.hrHigh != null) Fmt.range(h.hrLow, h.hrHigh) + " bpm" else null),
            DataRec("Resting heart rate", "rest", Kind.RESTING_HR, h.restingHr?.let { Fmt.bpm(it) }),
            DataRec("HRV", "hrv", Kind.HRV, h.hrvMs?.let { "${it.roundToInt()} ms" }),
            DataRec("SpO2", "spo2", Kind.SPO2, h.spo2?.let { Fmt.pct(it) }),
            DataRec("Breathing", "breath", Kind.BREATHING, h.breathing?.let { "${Fmt.num(it, 1)} a minute" }),
            DataRec("VO2 max", "vo2", Kind.VO2MAX, h.vo2max?.let { "${Fmt.num(it, 1)} ml/kg/min" }),
        )
        RowGroup {
            rows.forEachIndexed { i, r ->
                if (i > 0) Divider()
                ListRow(
                    r.title, if (r.value == null) "Not shared today" else "From your band" + (h.grainS[r.kind]?.let { " · " + dataGrain(it) } ?: ""),
                    value = r.value ?: "–", chevron = true,
                ) { nav.open("number:${r.key}") }
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("Tap one for its history. The finest detail is how often the band writes that record.")
    }
}

@Composable
private fun DataStepBins(s: UiState) {
    val bins = s.history?.stepBins.orEmpty()
    if (bins.isEmpty() || bins.all { it == 0 }) return
    Section("Steps every 10 minutes") {
        val per = BandHistory.BIN_MIN
        val top = bins.indices.maxByOrNull { bins[it] }!!
        fun at(i: Int) = Fmt.clock(i * per)
        val ticks = listOf(0, 6, 12, 18).map { it * 60 / per to dataHour(it) }
        var sel by remember(bins.size) { mutableIntStateOf(-1) }
        Panel {
            AirChart(
                ChartData(
                    ChartKind.BARS, bins.map { it.toDouble() }, bins.indices.map { "${at(it)}–${at(it + 1)}" }, ticks, "steps", { Fmt.count(it) },
                    "Steps in each 10 minutes today, ${Fmt.count(bins.sum())} in all. Busiest ${at(top)} to ${at(top + 1)}: ${bins[top]} steps.",
                    yMin = 0.0,
                ),
                sel.takeIf { it in bins.indices }, { sel = it }, plot = 140.dp,
            )
        }
        Spacer(Modifier.height(8.dp))
        Note("Busiest: ${at(top)}–${at(top + 1)}, ${Fmt.count(bins[top])} steps · ${bins.count { it > 0 }} of ${bins.size} blocks moving. From your band, in Health Connect's 10-minute blocks.")
    }
}

@Composable
private fun DataWear(s: UiState) {
    val ins = s.ins ?: return
    val wd = ins.wear.takeIf { it.isNotEmpty() } ?: return
    val full = wd.count { it.minutes >= 20 * 60 || (it.date == ins.today && it.minutes >= it.size - 60) }
    Section("Time worn", InfoText(
        "How many hours a day the band recorded your heart rate.",
        "A minute counts as worn when the band has a heart reading in it; a gap is 15 minutes or more without one. A full day is 20 hours or more (today: all but an hour so far). $full of ${wd.size} days full.",
        "Your band's heart rate by the minute. Worked out by Air Live.",
        "Charging and taking it off make the gaps. Insights on a half day are built on half the data.",
    )) {
        var sel by remember(wd.size) { mutableIntStateOf(-1) }
        Row(verticalAlignment = Alignment.Bottom) {
            ValueUnit("$full", "of ${wd.size} days full", AirType.numL)
        }
        Spacer(Modifier.height(12.dp))
        Panel {
            AirChart(
                ChartData(
                    ChartKind.BARS, wd.map { it.minutes / 60.0 },
                    wd.map { "${heartDate(it.date)} · ${Fmt.dur(it.minutes)} worn · ${it.gaps.size} gap${if (it.gaps.size == 1) "" else "s"}" },
                    dayTicks(wd.map { it.date }, ins.today), "hours", { Fmt.dur((it * 60).roundToInt()) },
                    "Hours worn, the last ${wd.size} days: " + wd.joinToString(", ") { "${Fmt.weekday(it.date)} ${Fmt.dur(it.minutes)}" } + ". A full day is 20 hours.",
                    goal = 20.0, goalLabel = "20 h", yMin = 0.0, yMax = 24.0,
                ),
                sel.takeIf { it in wd.indices }, { sel = it }, plot = 140.dp,
            )
        }
        Spacer(Modifier.height(8.dp))
        val gaps = wd.lastOrNull()?.gaps.orEmpty()
        Note(if (gaps.isEmpty()) "No gaps of 15 minutes or more today." else "Today's gaps: " + gaps.joinToString(", ") { "${Fmt.clock(it.first)}–${Fmt.clock(it.last + 1)}" } + ".")
    }
}

@Composable
private fun DataFill(s: UiState) {
    val a = LocalActs.current
    val f = s.hist.fill
    val st = f.state
    val now = LocalClock.current.millis()
    Section("Your whole history") {
        val months = st?.monthsRead ?: 0
        ValueUnit("$months", if (months == 1) "month read back" else "months read back", AirType.numL)
        T(
            when {
                f.allowed != true -> "Health Connect gives Air Live 30 days until you allow it older data."
                st?.done == true -> "All of it: back to ${st.oldest?.let { "${it.month.getDisplayName(DateStyle.FULL, Locale.UK)} ${it.year}" } ?: "the first record"} (3 empty months in a row end the read)."
                f.running && !f.paused -> "Reading ${st?.next?.let { "${it.month.getDisplayName(DateStyle.FULL, Locale.UK)} ${it.year}" } ?: "back"}…"
                st != null && st.waitUntil > now -> "Health Connect asked to wait; carrying on soon."
                f.paused -> "Paused."
                else -> "Carries on while the app is open, and in the background when allowed."
            },
            AirType.body, color = air.text2,
        )
        st?.records?.takeIf { it > 0 }?.let { Note("${Fmt.count(it)} records read") }
        Spacer(Modifier.height(12.dp))
        when {
            f.allowed != true -> FilledButton("Allow older data") { a.allowOlder() }
            st?.done != true -> if (f.running && !f.paused) OutlinedButton("Pause") { a.hist(HistCmd.Fill(false)) } else TonalButton("Read it back") { a.hist(HistCmd.Fill(true)) }
        }
        f.error?.let { Spacer(Modifier.height(8.dp)); ToneLine(it, Tone.WATCH) }
    }
}

@Composable
private fun DataStorage(s: UiState) {
    val a = LocalActs.current
    val st = s.hist.store
    val today = LocalDate.now(LocalClock.current)
    var before by remember { mutableIntStateOf(12) }
    var ask by remember { mutableStateOf(0) } // 0 none, 1 delete before, 2 delete all
    Section("Storage") {
        ValueRows(listOf(
            Triple("Space used", "On this phone only", String.format(Locale.US, "%.1f MB", st.bytes / 1_048_576.0)),
            Triple("Days kept", "${Fmt.count(st.minuteDays)} of them by the minute", Fmt.count(st.days)),
            Triple("First day kept", null, st.first?.let { heartDate(it) } ?: "Nothing yet"),
        ))
        Spacer(Modifier.height(16.dp))
        val cut = today.minusMonths(before.toLong()).withDayOfMonth(1)
        val stacked = LocalDensity.current.fontScale > 1.3f
        val stepper: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTarget(Icons.Rounded.Remove, "Fewer months", air.accent) { before = (before - 1).coerceIn(1, 120); ask = 0 }
                T("$before", AirType.bodyStrong, Modifier.widthIn(min = 48.dp), align = TextAlign.Center)
                IconTarget(Icons.Rounded.Add, "More months", air.accent) { before = (before + 1).coerceIn(1, 120); ask = 0 }
            }
        }
        RowGroup {
            if (stacked) {
                ListRow("Delete before", "Months ago")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { stepper() }
            } else ListRow("Delete before", "Months ago", trailing = { stepper() })
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton("Delete before ${dataMonth(cut)}") { ask = 1 }
        }
        Spacer(Modifier.height(8.dp))
        TextButton("Delete all history") { ask = 2 }
        if (ask != 0) {
            Spacer(Modifier.height(8.dp))
            Panel {
                T(if (ask == 1) "Delete every day before ${heartDate(cut)}?" else "Delete all history on this phone?", AirType.titleS)
                Spacer(Modifier.height(4.dp))
                T(
                    if (ask == 1) "The kept days and scores before then go. Health Connect keeps its own copy." else "Every kept day, score and minute goes, and the read-back starts again. Health Connect keeps its own copy.",
                    AirType.body, color = air.text2,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TonalButton("Delete") { if (ask == 1) a.hist(HistCmd.DeleteBefore(cut)) else a.hist(HistCmd.DeleteAll); ask = 0 }
                    Spacer(Modifier.width(8.dp))
                    TextButton("Cancel") { ask = 0 }
                }
            }
        }
    }
}

/** LIVE-22's SHARE LOG key (IA.md `settings-data`): the last recording's CSV and the band's service list, sent only where you pick. */
@Composable
private fun DataLog() {
    val a = LocalActs.current
    Section("Recording log") {
        T("Your last recording as a CSV file (time, heart rate, beat gaps, place) and a list of what the band offers over Bluetooth. It leaves the phone only where you send it.", AirType.body, color = air.text2)
        Spacer(Modifier.height(12.dp))
        TonalButton("Share log", Icons.Rounded.Share) { a.share() }
    }
}

@Composable
private fun DataOrigins(s: UiState) {
    val a = LocalActs.current
    val o = s.hist.origins
    Section("Who wrote what") {
        if (o == null) {
            T(if (s.hist.scanning) "Counting…" else "Counts every record type Air Live may read, by the app that wrote it. Takes a while; counting only.", AirType.body, color = air.text2)
            if (!s.hist.scanning) { Spacer(Modifier.height(12.dp)); TonalButton("Count them") { a.hist(HistCmd.Scan) } }
            return@Section
        }
        if (o.isEmpty()) { EmptyBlock("Nothing readable yet."); return@Section }
        ValueRows(o.entries.map { (k, m) ->
            Triple(kindWord(k), m.entries.sortedByDescending { it.value }.take(3).joinToString(" · ") { "${appWord(it.key)} ${Fmt.count(it.value)}" }, Fmt.count(m.values.sum()))
        })
        Spacer(Modifier.height(8.dp))
        Note("Records per app in Health Connect, all time. Air Live reads only the band's app.")
    }
}

/** An app's last name part ("fitness"), first letter up; no full package names on screen. */
/** A record type as a row title: initialisms kept (HRV, SpO2), short forms spelled out. */
private fun kindWord(k: Kind): String = when (k) {
    Kind.HRV -> "HRV"; Kind.SPO2 -> "SpO2"; Kind.RESTING_HR -> "Resting heart rate"
    Kind.ACTIVE_KCAL -> "Active calories"; Kind.TOTAL_KCAL -> "Calories burned"
    else -> k.label.replaceFirstChar { it.uppercase() }
}

private fun appWord(pkg: String) = pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }

// ---------------------------------------------------------------- Screen speed

@Composable
fun SpeedScreen(s: UiState) {
    val a = LocalActs.current
    val m = s.hist.meter
    DetailScreen("Screen speed", InfoText(
        "How smoothly Air Live draws on this phone.",
        "The screen runs at its top refresh rate while anything moves and drops back when still. The frame meter times each frame per screen: late = longer than one refresh; p50, p95 and p99 = the frame time half, 95 in 100 and 99 in 100 frames beat.",
        "This phone's display and Air Live's own timing.",
        "The meter costs a little speed itself; leave it off unless you are checking.",
    )) {
        Section("Refresh rate") {
            val top = m.topHz ?: 60f
            val now = m.hz ?: 60f
            ValueRows(listOf(
                Triple("Now", if (now >= top - 1f && top > 61f) "At the top rate" else "Still: back to normal", "${now.roundToInt()} Hz"),
                Triple("This screen's top rate", null, "${top.roundToInt()} Hz"),
            ))
        }
        Section("Frame meter") {
            RowGroup { SwitchRow("Frame meter", "Times every frame on each screen", m.on) { a.hist(HistCmd.Meter(it)) } }
            if (m.on && m.pages.isEmpty()) { Spacer(Modifier.height(8.dp)); Note("Move through the screens: each one's frames show here.") }
            if (m.pages.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                RowGroup {
                    m.pages.take(12).forEachIndexed { i, p ->
                        if (i > 0) Divider()
                        ListRow(
                            p.page.lowercase(Locale.US).replaceFirstChar { it.uppercase() },
                            String.format(Locale.US, "%,d frames · p50 %.1f · p95 %.1f · p99 %.1f ms", p.frames, p.p50, p.p95, p.p99) +
                                (p.recomp?.let { String.format(Locale.US, " · %.1f redraws a second", it) } ?: ""),
                            value = Fmt.num(p.slowPct.toDouble(), 1) + " % late",
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                TonalButton("Copy report") { a.hist(HistCmd.CopyMeter) }
            }
        }
    }
}
