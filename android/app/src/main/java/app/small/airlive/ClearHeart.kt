package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 4.0 CLEAR, fork A: the Heart details (IA.md 3): readiness, Heart now, HRV, stress, recovery, fitness, heart alerts and
 * your heart in your day. Resting heart rate is the number detail pattern itself (ClearToday.kt dispatches it).
 */

// ---------------------------------------------------------------- shared pieces

/** A chart in a panel that keeps its own scrub (tap or drag reads a slot). */
@Composable
internal fun HeartScrubChart(d: ChartData, plot: Dp = 200.dp) {
    var sel by remember(d.values.size, d.summary) { mutableIntStateOf(-1) }
    Panel { AirChart(d, sel.takeIf { it in d.values.indices }, { sel = it }, plot = plot) }
}

/** Hour ticks every 6 hours over 24 slots. */
private val HOUR_TICKS = listOf(0 to "00:00", 6 to "06:00", 12 to "12:00", 18 to "18:00")
private fun hourWord(h: Int) = String.format(Locale.US, "%02d:00", h)

private fun heartCap(t: String) = t.replaceFirstChar { it.uppercase() }

/** A row with a value between − and +; at a large font scale the stepper sits under the words. */
@Composable
private fun StepRow(title: String, sub: String?, value: String, icon: ImageVector?, minus: () -> Unit, plus: () -> Unit) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    val stepper: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "Less $title", air.accent, minus)
            T(value, AirType.bodyStrong, Modifier.widthIn(min = 72.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "More $title", air.accent, plus)
        }
    }
    if (!stacked) ListRow(title, sub, icon, trailing = { stepper() })
    else Column(Modifier.fillMaxWidth()) {
        ListRow(title, sub, icon)
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) { stepper() }
    }
}

/** "History" over the number detail pattern that follows a screen's own sections. */
@Composable
private fun HistoryLabel() = T("History", AirType.titleM, Modifier.padding(top = 8.dp))

private fun rWords(r: Double?, over: String): String? = r?.let {
    when {
        abs(it) < 0.3 -> "No clear link with your heart rate"
        it > 0 -> "More goes with a higher heart rate"
        else -> "More goes with a lower heart rate"
    } + " (r = ${Fmt.num(it, 2)} over $over, worked out on this phone)."
}

// ---------------------------------------------------------------- `readiness` (F1, YOU-01, F26, YOU-02, YOU-03, YOU-04, F6, F30, M3)

private class ReadyRow(val part: String, val title: String, val open: String, val weight: Int)

private val READY_ROWS = listOf(
    ReadyRow("HRV", "Heart rate variability", "number:hrv", 30),
    ReadyRow("RESTING HR", "Resting heart rate", "number:rest", 25),
    ReadyRow("SLEEP", "Sleep", "night", 25),
    ReadyRow("SKIN TEMP", "Skin temperature", "number:skin", 10),
    ReadyRow("BREATHING", "Breathing", "number:breath", 10),
)

@Composable
internal fun ReadinessScreen(s: UiState) = NumberDetail("readiness", s, "Readiness", above = { ReadinessAbove(s) })

@Composable
private fun ColumnScope.ReadinessAbove(s: UiState) {
    val nav = LocalNav.current
    val ins = s.insight
    val r = ins?.readiness
    val ad = ins?.advice
    needs("readiness", s)?.let { NeedsBlock(it); return }
    if (r == null) {
        EmptyBlock("Needs 7 nights of HRV or resting heart rate to know your usual · ${ins?.baseNights ?: 0} so far.")
        HistoryLabel()
        return
    }
    val words = readinessWords(ad, r)
    val info = InfoText(
        what = "How ready your body is for effort today, a score out of 100 each morning.",
        how = "Each part is scored against your own last ${r.nights} days, then weighted: HRV 30 %, resting heart rate 25 %, sleep 25 %, skin temperature 10 %, breathing 10 %. Today: " +
            r.parts.joinToString("; ") { "${partTitle(it.name)} ${it.points} of ${it.max}" } + " = ${r.score}." +
            (ad?.let { " Today's effort: " + heartWords(it.reasons.joinToString(", ")) + "." } ?: ""),
        from = "Your band's night (HRV, resting heart rate, sleep, skin temperature, breathing). Worked out by Air Live.",
        good = "Advice only, never a diagnosis. A part your band did not share is left out and the rest are weighted up.",
    )
    // the headline: score, status word, today's effort
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ValueUnit("${r.score}", "of 100", AirType.numL, Modifier.weight(1f))
            val (tone, word) = readinessPill(r, ins.offDay != null)
            StatusPill(tone, word)
        }
        if (words != null) { T(words.first, AirType.titleM); Spacer(Modifier.height(4.dp)); T(words.second, AirType.body) }
        if (ad != null) { Spacer(Modifier.height(4.dp)); Note("Based on " + heartWords(ad.reasons.joinToString(", ")) + ".") }
        Note(if (r.date == heartToday(s)) "This morning" else "From ${heartDate(r.date)}")
        WorkedOut(info)
    }
    Section("What it is made of") {
        RowGroup {
            READY_ROWS.forEachIndexed { i, row ->
                if (i > 0) Divider()
                val p = r.parts.firstOrNull { it.name == row.part }
                ListRow(
                    row.title, (p?.let { heartCap(heartWords(it.text)) } ?: "Not shared last night") + " · weight ${row.weight} %",
                    value = p?.let { "${it.points} of ${it.max}" } ?: "–", chevron = true,
                ) { nav.open(row.open) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("Each part against your own last ${r.nights} days. Tap one for its history; sleep opens last night.")
    }
    val off = ins.offDay
    val back = ins.backNormal
    if (off != null || back != null) Section("Off-day check") {
        Panel {
            if (off != null) {
                Row(verticalAlignment = Alignment.CenterVertically) { StatusPill(Tone.WATCH, "Watch"); Spacer(Modifier.width(8.dp)); T("Off-day signs", AirType.bodyStrong) }
                Spacer(Modifier.height(8.dp))
                T("Your body may be under strain: " + heartWords(off.signs.joinToString(", ")) + ".", AirType.body)
                Note("A heads-up, not a diagnosis.")
            }
            if (back != null) {
                if (off != null) Spacer(Modifier.height(8.dp))
                T(
                    (if (back.back) "Back in your usual range ${back.days} day${if (back.days == 1) "" else "s"} after the signs of ${heartDate(back.since)}"
                    else if (back.days == 0) "Signs since today: resting heart rate and HRV not back in your usual range yet"
                    else "Day ${back.days} since the signs of ${heartDate(back.since)}: resting heart rate and HRV not back in your usual range yet") +
                        (back.lastDays?.let { " · last time it took $it day${if (it == 1) "" else "s"}" } ?: "") + ".",
                    AirType.body, color = air.text2,
                )
            }
        }
    }
    HistoryLabel()
}

private fun partTitle(name: String) = READY_ROWS.firstOrNull { it.part == name }?.title?.lowercase()?.replaceFirstChar { it.uppercase() } ?: name.lowercase()

// ---------------------------------------------------------------- `live` Heart now (DESIGN.md 4.7 + IA.md sections)

@Composable
internal fun LiveScreen(s: UiState) {
    val a = LocalActs.current
    // the heartbeat sound (Settings) plays only while this screen is on show
    DisposableEffect(a) { a.heartNow(true); onDispose { a.heartNow(false) } }
    val z = s.zones
    val info = InfoText(
        what = "Your heart rate now, sent by your band over Bluetooth about once a second.",
        how = z?.let { "Zones and the percent of reserve: maximum = 220 − your age (${it.age}) = ${it.max} bpm; reserve = maximum − resting (${it.rest}) = ${it.reserve} bpm. " +
            (s.bpm?.takeIf { heartLive(s) }?.let { b -> "Now: (${b} − ${z.rest}) ÷ ${z.reserve} = ${Fmt.pct(z.hrr(b))}, zone ${z.zoneOf(b)}." } ?: "") }
            ?: "Zones need your age and a resting heart rate (Settings > Your body and goals).",
        from = "Heart rate: your band, live. Zones, percent, strain and heartbeats: worked out by Air Live.",
        good = "Live numbers only work while the band is connected to this phone.",
    )
    DetailScreen("Heart now", info) {
        if (!s.past) { LiveHero(s); LastMinutes(s) }
        ZonesToday(s)
        if (!s.past) NowVsUsual(s)
        TodaysHeart(s)
        StrainToday(s)
        Heartbeats(s)
        if (!s.past) RecordSection(s)
    }
}

@Composable
private fun LiveHero(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val beats = LocalBeats.current
    val live = heartLive(s)
    val connecting = !live && ((s.connected && s.bpm == null) || (!s.connected && s.scanning))
    val need = needs("live", s)
    val z = s.zones
    val bpm = s.bpm
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (connecting) CircularProgressIndicator(Modifier.size(20.dp), color = air.text2, strokeWidth = 2.dp)
            else PulseHeart(live, if (live) beats else null)
            Spacer(Modifier.width(8.dp))
            T(if (live) "Live" else if (connecting) "Connecting…" else "No reading", AirType.label, color = if (live) air.text else air.text2)
        }
        CappedScale(1.5f) { ValueUnit(if (live) "$bpm" else "–", if (live) "bpm" else "", AirType.hero, color = if (live) air.text else air.text2) }
        if (live && bpm != null) {
            if (z != null) {
                val zn = z.zoneOf(bpm)
                ZoneChip(zn, ZONE_WORDS[zn])
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T("${Fmt.pct(z.hrr(bpm))} of your heart-rate reserve", AirType.body, Modifier.weight(1f, fill = false), air.text2, align = TextAlign.Center)
                    IconTarget(Icons.Rounded.Info, "How it is worked out") { nav.info(reserveInfo(z, bpm)) }
                }
            } else TextButton("Set your age for your zones") { nav.open("settings-body") }
            Note("From your band · updated every second")
        } else if (!connecting) Note(if (s.connected) "Linked; waiting for a heart reading." else "Band not connected")
        Spacer(Modifier.height(12.dp))
        when {
            need != null && !s.connected -> { Note(PermNeeds.line(need) + " to link your band."); Spacer(Modifier.height(8.dp)); TonalButton("Turn on") { a.setup(SetupCmd.TurnOn(need)) } }
            !s.connected -> FilledButton(if (s.scanning) "Searching…" else "Connect", Icons.Rounded.Bluetooth) { a.scan() }
            s.recording -> Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(Tone.NEUTRAL, "Recording ${TrackMath.clock(s.recordS)}")
                Spacer(Modifier.width(12.dp))
                TonalButton("Stop") { a.toggleRecord() }
            }
            else -> TonalButton("Record a session", Icons.Rounded.FiberManualRecord) { a.toggleRecord() }
        }
    }
}

private fun reserveInfo(z: Zones, bpm: Int) = InfoText(
    "How hard your heart is working: 0 % at rest, 100 % at your maximum.",
    "(now − resting) ÷ (maximum − resting). Now: ($bpm − ${z.rest}) ÷ (${z.max} − ${z.rest}) = ${Fmt.pct(z.hrr(bpm))}. Maximum = 220 − your age (${z.age}).",
    "Heart rate: your band, live. The percent and the zones: worked out by Air Live.",
    "220 − age is a population estimate; your real maximum may differ by 10 bpm or more.",
)

@Composable
private fun LastMinutes(s: UiState) {
    val hh = s.hrHistory.takeLast(180)
    Section("Last 3 minutes") {
        if (hh.size < 2) {
            EmptyBlock(if (s.connected) "Waiting for the band's readings." else "The last 3 minutes draw here while the band is connected.")
            return@Section
        }
        val n = hh.size
        val lo = hh.min(); val hi = hh.max(); val avg = hh.average().roundToInt()
        val ticks = listOfNotNull(
            0 to (if (n >= 180) "3 min ago" else "${n - 1} s ago"),
            (n - 121).takeIf { it >= 25 }?.let { it to "2 min" },
            (n - 61).takeIf { it >= 25 }?.let { it to "1 min" },
            n - 1 to "now",
        )
        HeartScrubChart(
            ChartData(
                ChartKind.LINE, hh.map { it.toDouble() }, List(n) { i -> if (i == n - 1) "now" else "${n - 1 - i} s ago" }, ticks, "bpm", { Fmt.bpm(it) },
                "Heart rate, the last ${if (n >= 180) "3 minutes" else "$n seconds"}. Lowest $lo, highest $hi, average $avg beats per minute.",
            ),
            160.dp,
        )
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth()) {
            HeartStat("Low", Fmt.bpm(lo), Modifier.weight(1f))
            HeartStat("Average", Fmt.bpm(avg), Modifier.weight(1f))
            HeartStat("High", Fmt.bpm(hi), Modifier.weight(1f))
            HeartStat("Resting", s.day?.restingHr?.let { Fmt.bpm(it) } ?: "–", Modifier.weight(1f))
        }
    }
}

@Composable
private fun ZonesToday(s: UiState) {
    val nav = LocalNav.current
    val z = s.zones
    val info = z?.let { zz ->
        InfoText(
            "Five heart zones from your own resting and maximum heart rate.",
            "Maximum = 220 − your age (${zz.age}) = ${zz.max} bpm. Reserve = maximum − resting (${zz.rest}) = ${zz.reserve} bpm. Zone 1 starts at 50 % of the reserve above resting, zones 2 to 5 at 60, 70, 80 and 90 %: " +
                (1..5).joinToString(", ") { "zone $it ${zz.rangeOf(it).let { r -> Fmt.range(r.first, r.last) }}" } + " bpm.",
            "Resting heart rate: " + (if (s.day?.restingHr != null) "your band's" else "the one you typed") + ". Age: the one you set. Minutes: your band's synced minutes. Worked out by Air Live.",
            "220 − age is a population estimate; your real maximum may differ by 10 bpm or more.",
        )
    }
    Section(if (s.past) "Zones that day" else "Zones today", info) {
        if (z == null) {
            EmptyBlock("Your zones need your age and a resting heart rate.", CardAction("Set your age") { nav.open("settings-body") })
            return@Section
        }
        val mins = s.day?.hrMin?.takeIf { m -> m.any { it != null } }?.let { Zones.minutes(it, z) }
        if (mins == null) {
            EmptyBlock("Minutes in each zone show here once the band syncs today's heart rate.")
            return@Section
        }
        val cur = if (heartLive(s)) s.bpm?.let { z.zoneOf(it) }?.takeIf { it > 0 } else null
        Panel { ZoneBars(mins.toList(), z.words(), cur) }
        Spacer(Modifier.height(8.dp))
        val sess = s.zoneSecs.drop(1).sum() / 60
        Note("From your band's synced minutes · below zone 1: ${Fmt.dur(mins[0])}" + (if (heartLive(s) && sess > 0) " · this session ${Fmt.dur(sess)} in zones" else ""))
    }
}

@Composable
private fun NowVsUsual(s: UiState) {
    val ins = s.insight ?: return
    val now = heartNowAt(s).atZone(heartZone)
    val wd = now.dayOfWeek.value - 1
    val hr = now.hour
    fun usualAt(h: Int) = ins.usual.getOrNull(wd)?.getOrNull(h) ?: ins.usualAll.getOrNull(h)
    val usual = usualAt(hr)
    val live = heartLive(s)
    val bpm = if (live) s.bpm else s.day?.hrMin?.lastOrNull { it != null }
    val info = InfoText(
        "Your heart now against what it usually is at this hour.",
        "Your usual for each hour = the middle of your last 30 days' readings at that hour on the same weekday (all days when a weekday has too few)." +
            (if (usual != null && bpm != null) " Now: $bpm bpm against ${usual.roundToInt()} bpm = ${Fmt.change(bpm - usual)} bpm." else ""),
        "Heart rate: your band. The usual: worked out by Air Live from your band's minutes.",
        "Walking, coffee or a warm room lift it; it says how today compares, not why.",
    )
    Section("Now against your usual for this hour") {
        if (usual == null || bpm == null) {
            EmptyBlock("Needs about 2 weeks of your band's minutes for your usual at each hour.")
            return@Section
        }
        val d = (bpm - usual).roundToInt()
        val day = now.dayOfWeek.getDisplayName(DateStyle.FULL, Locale.UK)
        val at = "${day} at ${hourWord(hr)}"
        ValueUnit(Fmt.change(d.toDouble()), "bpm", AirType.numL)
        ToneLine(
            when {
                abs(d) <= 3 -> "right at your usual for a $at (${usual.roundToInt()} bpm)"
                d > 0 -> "above your usual for a $at (${usual.roundToInt()} bpm)"
                else -> "below your usual for a $at (${usual.roundToInt()} bpm)"
            } + if (live) " · live" else " · the band's newest synced minute",
            null,
        )
        Spacer(Modifier.height(12.dp))
        // today's hourly average against the usual by hour (dashed)
        val mins = s.day?.hrMin.orEmpty()
        val today = (0..23).map { h -> if (h > hr) null else mins.subList((h * 60).coerceAtMost(mins.size), ((h + 1) * 60).coerceAtMost(mins.size)).filterNotNull().takeIf { it.isNotEmpty() }?.average() }
        val prev = (0..23).map { usualAt(it) }
        HeartScrubChart(
            ChartData(
                ChartKind.LINE, today, (0..23).map { hourWord(it) }, HOUR_TICKS, "bpm", { Fmt.bpm(it) },
                "Today's heart rate by hour against your usual for a $day. Now ${bpm} against ${usual.roundToInt()} beats per minute.",
                prev = prev,
            ),
            160.dp,
        )
        Spacer(Modifier.height(8.dp))
        Legend(listOf(air.series to "Today", air.seriesPrev to "Your usual"), dashedLast = true)
        WorkedOut(info)
    }
}

@Composable
private fun TodaysHeart(s: UiState) {
    val h = s.day ?: return
    val mins = h.hrMin
    Section(if (s.past) "That day's heart" else "Today's heart") {
        if (mins.none { it != null }) {
            if (h.hrLow != null && h.hrHigh != null) ValueRows(listOf(Triple("Lowest to highest", null, Fmt.range(h.hrLow, h.hrHigh) + " bpm")))
            else EmptyBlock("Your heart's day draws here once the band syncs its minutes.")
            return@Section
        }
        val hours = (0..23).map { hr -> mins.subList((hr * 60).coerceAtMost(mins.size), ((hr + 1) * 60).coerceAtMost(mins.size)).filterNotNull() }
        val day0 = heartToday(s).atStartOfDay(heartZone).toInstant()
        val shade = run {
            val a = h.sleepStart ?: return@run emptyList()
            val b = h.sleepEnd ?: return@run emptyList()
            val m0 = heartMinutes(day0, a).coerceIn(0, 1440)
            val m1 = heartMinutes(day0, b).coerceIn(0, 1440)
            if (m1 - m0 < 30) emptyList() else listOf((m0 / 60)..((m1 - 1) / 60).coerceAtMost(23))
        }
        val peak = mins.indices.filter { mins[it] != null }.maxByOrNull { mins[it]!! }
        val low = mins.indices.filter { mins[it] != null }.minByOrNull { mins[it]!! }
        HeartScrubChart(
            ChartData(
                ChartKind.RANGE, hours.map { it.takeIf { l -> l.isNotEmpty() }?.average() }, (0..23).map { "${hourWord(it)}–${hourWord((it + 1) % 24)}" }, HOUR_TICKS, "bpm", { Fmt.bpm(it) },
                "Today's heart rate by hour, lowest to highest." + (peak?.let { " Highest ${mins[it]} at ${Fmt.clock(it)}." } ?: "") + (low?.let { " Lowest ${mins[it]} at ${Fmt.clock(it)}." } ?: "") +
                    (if (shade.isNotEmpty()) " Asleep shaded." else ""),
                lows = hours.map { it.minOrNull()?.toDouble() }, highs = hours.map { it.maxOrNull()?.toDouble() }, shade = shade,
            ),
        )
        Spacer(Modifier.height(8.dp))
        Note("Each hour from its lowest to its highest, the dot its average." + if (shade.isNotEmpty()) " Shaded: asleep." else "")
        Spacer(Modifier.height(12.dp))
        ValueRows(listOfNotNull(
            low?.let { Triple("Lowest", Fmt.clock(it), Fmt.bpm(mins[it]!!)) },
            peak?.let { Triple("Highest", Fmt.clock(it), Fmt.bpm(mins[it]!!)) },
            h.restingHr?.let { Triple("Resting", "Your band's for the day", Fmt.bpm(it)) },
        ))
        Spacer(Modifier.height(8.dp))
        Note("From your band · synced minutes" + (h.newest?.let { " up to ${heartClock(it)}" } ?: ""))
    }
}

@Composable
private fun StrainToday(s: UiState) {
    val nav = LocalNav.current
    val st = s.insight?.strain
    val z = s.zones
    val session = s.zoneSecs.withIndex().sumOf { (i, v) -> i * v } / 60
    Section(if (s.past) "Strain that day" else "Strain today") {
        when {
            z == null -> EmptyBlock("Strain counts your minutes in each zone: it needs your age.", CardAction("Set your age") { nav.open("settings-body") })
            st == null -> EmptyBlock("Strain shows once today's minutes sync from the band.")
            else -> {
                val info = InfoText(
                    "How much effort your heart has put in today.",
                    "Each minute of the band's heart rate counts its zone: zone 1 = 1 point up to zone 5 = 5 points. Today so far: ${st.today}." +
                        (st.usualByNow?.let { " Your usual by this time: $it (the middle of your last 28 days worn)." } ?: "") + (st.usualDay?.let { " A usual whole day: $it." } ?: ""),
                    "Your band's synced minutes and your zones. Worked out by Air Live.",
                    "Counts the band's synced minutes only; a live session counts on its own line until it syncs.",
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    ValueUnit("${st.today}", "points", AirType.numL, Modifier.weight(1f))
                    st.usualByNow?.let { u -> if (u > 0) StatusPill(Tone.NEUTRAL, "${Fmt.pct(st.today * 100.0 / u)} of usual") }
                }
                T(
                    (if (s.past) "that day · " else "today so far · ") +
                        (st.usualByNow?.let { "your usual by this time $it" + (st.usualDay?.let { d -> ", a usual whole day $d" } ?: "") } ?: "your usual needs 5 days worn by the minute"),
                    AirType.body, color = air.text2,
                )
                if (!s.past && session > 0) { Spacer(Modifier.height(8.dp)); Note("This session: $session points, live") }
                WorkedOut(info)
            }
        }
    }
}

@Composable
private fun Heartbeats(s: UiState) {
    val ins = s.insight
    val today = ins?.beatsToday
    Section(if (s.past) "Heartbeats that day" else "Heartbeats today and since you started") {
        if (today == null) {
            EmptyBlock("Counted from today's synced minutes: shows once the band syncs.")
            return@Section
        }
        val info = InfoText(
            "Every beat of your heart, counted from your band's heart rate.",
            "Each minute's heart rate is that minute's beats; gaps up to 30 minutes are filled in a straight line, longer gaps count nothing. Today so far: ${Fmt.count(today)}." +
                (ins.beatsSince?.let { " Since ${ins.since?.let { d -> Fmt.date(d) } ?: "you started"}: ${Fmt.count(it)}." } ?: ""),
            "Your band's synced minutes. Worked out by Air Live.",
            "An estimate: a minute's average stands for all of its beats.",
        )
        ValueUnit(Fmt.count(today), "beats", AirType.numL)
        T(if (s.past) "that day" else "today, to the newest synced minute", AirType.body, color = air.text2)
        ins.beatsSince?.takeIf { !s.past }?.let { since ->
            Spacer(Modifier.height(12.dp))
            ValueRows(listOf(Triple("Since you started", ins.since?.let { heartDate(it) }, Fmt.count(since))))
        }
        WorkedOut(info)
    }
}

@Composable
private fun RecordSection(s: UiState) {
    Section("Record a session") {
        T(
            if (s.recording) "Recording ${TrackMath.clock(s.recordS)} · ${Fmt.count(s.rows)} readings kept" else "Record a session at the top: it keeps your heart rate and route with the screen off, and the notification shows your bpm.",
            AirType.body,
        )
        s.screenOff?.let { Spacer(Modifier.height(4.dp)); Note(it) }
        Spacer(Modifier.height(4.dp))
        Note("Kept on this phone. Disconnect is in the band sheet, the heartbeat sound in Settings > Sound and haptics.")
    }
}

// ---------------------------------------------------------------- `hrv` (F28, YOU-07 + the number detail)

@Composable
internal fun HrvScreen(s: UiState) = NumberDetail("hrv", s, "Heart rate variability", above = {
    val hs = s.insight?.hrvStatus
    Section("7-night status") {
        if (hs == null) {
            EmptyBlock("Needs 5 of the last 7 nights with HRV, and 14 nights before them for your range.")
            return@Section
        }
        val (tone, word, line) = hrvStatusWords(hs)
        Row(verticalAlignment = Alignment.CenterVertically) {
            ValueUnit("${hs.avg7.roundToInt()}", "ms", AirType.numL, Modifier.weight(1f))
            StatusPill(tone, word)
        }
        T("7-night average, $line · ${hs.nights} of the 7 nights measured", AirType.body, color = air.text2)
        Spacer(Modifier.height(12.dp))
        val pts = hs.rolling
        HeartScrubChart(
            ChartData(
                ChartKind.LINE, pts.map { it.value }, pts.map { heartDate(it.date) }, dayTicks(pts.map { it.date }, heartToday(s)), "ms", { "${it.roundToInt()} ms" },
                "Heart rate variability, 7-night average over the last ${pts.size} days. Your range ${hs.norm.lo.roundToInt()} to ${hs.norm.hi.roundToInt()} milliseconds.",
                usual = hs.norm.lo to hs.norm.hi, usualLabel = "Your range ${Fmt.range(hs.norm.lo, hs.norm.hi)}",
            ),
            160.dp,
        )
        WorkedOut(InfoText(
            "Your heart rate variability over the last 7 nights against your own range.",
            "The average of the last 7 nights' HRV (${hs.nights} of them had one): ${hs.avg7.roundToInt()} ms. Your range = the middle half of the ${hs.norm.n} nights before them: ${Fmt.range(hs.norm.lo, hs.norm.hi)} ms.",
            "Your band's night-time HRV (RMSSD). Worked out by Air Live.",
            "One low night is normal; a 7-night average below your range is worth an easier day.",
        ))
    }
    HistoryLabel()
})

// ---------------------------------------------------------------- `stress` (F29, YOU-06, F7, DAY-11 + the number detail)

private val STRESS_PARTS = mapOf("RESPONSIVENESS" to "Your body's response", "EXERTION BALANCE" to "Effort against recovery", "SLEEP PATTERNS" to "Sleep patterns")

@Composable
internal fun StressScreen(s: UiState) = NumberDetail("stressScore", s, "Stress", above = {
    val ins = s.insight
    val ss = ins?.stressScore
    needs("stress", s)?.let { NeedsBlock(it) }
    Section("Stress score and its three parts") {
        if (ss == null) {
            EmptyBlock("Needs 7 days of your band's data to know your usual.")
            return@Section
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ValueUnit("${ss.score}", "", AirType.numL, Modifier.weight(1f))
            stressPill(ss.score).let { StatusPill(it.first, it.second) }
        }
        T("Higher = handling it better", AirType.body, color = air.text2)
        Spacer(Modifier.height(12.dp))
        RowGroup {
            ss.parts.forEachIndexed { i, p ->
                if (i > 0) Divider()
                ListRow(STRESS_PARTS[p.name] ?: p.name.lowercase(), heartCap(heartWords(p.text)), value = "${p.points} of ${p.max}")
            }
        }
        WorkedOut(InfoText(
            "How well your body handled the day's stress, a score out of 100 (higher = better).",
            "Your body's response 30 (resting heart rate and HRV against your normal), effort against recovery 40 (this week's load against your usual), sleep patterns 30 (sleep score and bedtime spread). Today: " +
                ss.parts.joinToString("; ") { "${STRESS_PARTS[it.name] ?: it.name.lowercase()} ${it.points} of ${it.max}" } + " = ${ss.score}.",
            "Your band's days. Our own formula, worked out by Air Live.",
            "In the spirit of a stress management score; not a medical measure.",
        ))
    }
    Section("Stressed minutes by hour") {
        val n = ins?.stressToday
        if (n == null) {
            EmptyBlock("Shows once today's minutes sync from the band.")
            return@Section
        }
        val hours = (0..23).map { h -> (h * 6 until h * 6 + 6).sumOf { ins.stressBins.getOrElse(it) { 0 } } }
        Row(verticalAlignment = Alignment.Bottom) {
            ValueUnit(Fmt.dur(n), "", AirType.numL, Modifier.weight(1f))
            ins.stressUsual?.let { u -> StatusPill(if (n > u * 1.3) Tone.WATCH else Tone.NEUTRAL, "usual ${Fmt.dur(u)}") }
        }
        T("still, with your heart up, today", AirType.body, color = air.text2)
        val rest = s.day?.restingHr
        if (heartLive(s) && rest != null && s.bpm != null && (s.spm ?: 0) == 0 && s.bpm >= rest + DayMath.STRESS_OVER_REST) {
            Spacer(Modifier.height(4.dp)); ToneLine("Now: still and ${s.bpm - rest} bpm over resting", Tone.WATCH)
        }
        Spacer(Modifier.height(12.dp))
        HeartScrubChart(
            ChartData(
                ChartKind.BARS, hours.map { it.toDouble() }, (0..23).map { "${hourWord(it)}–${hourWord((it + 1) % 24)}" }, HOUR_TICKS, "minutes", { Fmt.dur(it.roundToInt()) },
                "Stressed minutes by hour today, $n in all." + (hours.indices.maxByOrNull { hours[it] }?.takeIf { hours[it] > 0 }?.let { " Most at ${hourWord(it)}: ${hours[it]} minutes." } ?: ""),
            ),
            140.dp,
        )
        Spacer(Modifier.height(8.dp))
        Note("Awake minutes with your heart ${DayMath.STRESS_OVER_REST}+ bpm over resting while nothing moved for 5 minutes. From your band's synced minutes.")
    }
    HistoryLabel()
})

// ---------------------------------------------------------------- `recovery` (A2, LIVE-15, -16, -17)

@Composable
internal fun RecoveryScreen(s: UiState) {
    val a = LocalActs.current
    val rv = s.recov?.takeIf { !s.past }
    val all = heartRecoveries(s)
    val last = all.lastOrNull()
    val tests = all.takeLast(8)
    val info = InfoText(
        "How fast your heart settles after an effort: the drop 1 and 2 minutes after you stop.",
        "From your highest reading at the end of the effort, how far the live heart rate has fallen 60 and 120 seconds later." +
            (last?.let { " Last test: from ${it.peak} bpm, ${Fmt.change(-it.drop60.toDouble())} in 1 minute, ${Fmt.change(-it.drop120.toDouble())} in 2 minutes." } ?: ""),
        "Your band's live heart rate. Measured by Air Live.",
        "Stand or sit still for the 2 minutes. A bigger drop = the heart settled faster; compare with your own tests, not others'.",
    )
    DetailScreen("Recovery test", info) {
        if (rv != null) Section("Measuring now") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ValueUnit(TrackMath.clock(rv.secs.toLong()), "of 2:00", AirType.numL, Modifier.weight(1f))
                StatusPill(Tone.NEUTRAL, "Measuring")
            }
            T((if (rv.auto) "Effort ended: " else "Test started: ") + "stay still for 2 minutes.", AirType.body)
            Spacer(Modifier.height(12.dp))
            ValueRows(listOfNotNull(
                Triple("From your peak", null, Fmt.bpm(rv.peak)),
                rv.dropNow?.let { Triple("Drop so far", null, Fmt.change(-it.toDouble()) + " bpm") },
                rv.drop60?.let { Triple("Drop in 1 minute", null, Fmt.change(-it.toDouble()) + " bpm") },
            ))
            Spacer(Modifier.height(12.dp))
            OutlinedButton("Cancel test", modifier = Modifier.fillMaxWidth()) { a.recoveryTest() }
        }
        Section("Last result") {
            if (last == null) {
                EmptyBlock("No test yet. One is found by itself after 2 minutes of hard effort (zone 3 and up, or 120+ bpm without zones), or start one when you stop.")
                return@Section
            }
            val at = Instant.ofEpochSecond(last.at)
            ValueUnit(Fmt.change(-last.drop120.toDouble()), "bpm", AirType.numXL)
            T("in 2 minutes · ${heartDate(at.atZone(heartZone).toLocalDate())} at ${heartClock(at)}", AirType.body, color = air.text2)
            Note("From your band's live heart rate · " + if (last.auto) "found by itself after an effort" else "started by you")
            Spacer(Modifier.height(12.dp))
            HeartScrubChart(
                ChartData(
                    ChartKind.LINE, listOf(last.peak.toDouble(), (last.peak - last.drop60).toDouble(), (last.peak - last.drop120).toDouble()),
                    listOf("At the peak", "After 1 minute", "After 2 minutes"), listOf(0 to "peak", 1 to "1 min", 2 to "2 min"), "bpm", { Fmt.bpm(it) },
                    "Your heart after the effort: ${last.peak} at the peak, ${last.peak - last.drop60} after 1 minute, ${last.peak - last.drop120} after 2 minutes.",
                ),
                140.dp,
            )
            Spacer(Modifier.height(12.dp))
            ValueRows(listOf(
                Triple("At the peak", null, Fmt.bpm(last.peak)),
                Triple("Drop in 1 minute", null, Fmt.change(-last.drop60.toDouble()) + " bpm"),
                Triple("Drop in 2 minutes", null, Fmt.change(-last.drop120.toDouble()) + " bpm"),
            ))
        }
        if (rv == null && !s.past) Section("Start a test") {
            T("Stop, stay still and start: it measures from your highest reading of the last 10 seconds. A test is also found by itself after a hard effort.", AirType.body)
            Spacer(Modifier.height(12.dp))
            val need = needs("recovery", s)
            when {
                need != null && !s.connected -> TonalButton("Turn on") { a.setup(SetupCmd.TurnOn(need)) }
                !s.connected || s.bpm == null -> { Note("Needs the band's live heart rate."); Spacer(Modifier.height(8.dp)); TonalButton("Connect", Icons.Rounded.Bluetooth) { a.scan() } }
                else -> FilledButton("Start test", modifier = Modifier.fillMaxWidth()) { a.recoveryTest() }
            }
        }
        if (tests.size >= 2) Section("Your last ${tests.size} tests") {
            val dates = tests.map { Instant.ofEpochSecond(it.at).atZone(heartZone).toLocalDate() }
            HeartScrubChart(
                ChartData(
                    ChartKind.BARS, tests.map { it.drop120.toDouble() }, tests.mapIndexed { i, t -> "${heartDate(dates[i])} · from ${t.peak}" }, dayTicks(dates, heartToday(s)), "bpm drop in 2 minutes", { "${Fmt.change(-it)} bpm" },
                    "Your last ${tests.size} recovery tests, the drop in 2 minutes: " + tests.joinToString(", ") { "${it.drop120}" } + " beats per minute.",
                ),
                160.dp,
            )
            Spacer(Modifier.height(8.dp))
            Note("Tap a bar to read a test. Taller = the heart settled faster.")
        }
    }
}

// ---------------------------------------------------------------- `fitness` (F13, YOU-10, DATA-16, F31, TRENDS-12)

@Composable
internal fun FitnessScreen(s: UiState) {
    val nav = LocalNav.current
    val f = s.insight?.fitness
    val vo2 = f?.vo2 ?: s.day?.vo2max
    val fitAgeInfo = InfoText(
        "The age whose average VO2 max matches yours, from published population norms (men and women together).",
        "Fitness age = 25 + (49 − VO2 max) ÷ 0.42, kept between 18 and 90." + (vo2?.let { v -> f?.fitAge?.let { " Today: 25 + (49 − ${Fmt.num(v, 1)}) ÷ 0.42 = $it." } } ?: ""),
        "VO2 max: your band's estimate. Fitness age: worked out by Air Live.",
        "A rough guide, not a test. " + (s.age?.let { "You set your age as $it." } ?: "It needs your age."),
    )
    DetailScreen("Fitness", fitAgeInfo) {
        needs("fitness", s)?.let { NeedsBlock(it) }
        Section("VO2 max") {
            if (vo2 == null) {
                EmptyBlock("Shows once your band shares a VO2 max estimate.")
                return@Section
            }
            ValueUnit(Fmt.num(vo2, 1), "ml/kg/min", AirType.numXL)
            T(f?.vo2Per30?.let { "${Fmt.change(it, 1)} in the last 30 days" + if (abs(it) < 0.5) ", about steady" else if (it > 0) ", rising" else ", falling" } ?: "the 30-day change needs 7 days with a value", AirType.body, color = air.text2)
            Note("From your band")
            Spacer(Modifier.height(12.dp))
            RowGroup {
                ListRow("Fitness age", "Published age norms · a rough guide", value = f?.fitAge?.let { "$it" } ?: if (s.age == null) "Needs your age" else "–", chevron = true) { nav.open("number:fitAge") }
            }
            WorkedOut(fitAgeInfo)
            Spacer(Modifier.height(8.dp))
            RowGroup {
                ListRow("Resting heart rate", f?.restPer30?.let { "${Fmt.change(it, 1)} bpm in 30 days" } ?: "From your band", value = (f?.rest ?: s.day?.restingHr?.toDouble())?.let { Fmt.bpm(it) } ?: "–", chevron = true) { nav.open("number:rest") }
                Divider()
                ListRow("VO2 max, every day", "History, compare, every year", chevron = true) { nav.open("number:vo2") }
            }
            if (s.age == null) { Spacer(Modifier.height(8.dp)); TextButton("Set your age") { nav.open("settings-body") } }
        }
        Section("Easy-walk efficiency") {
            val w = s.insight?.walk
            if (w == null) {
                EmptyBlock("Needs about an hour of steady walking in a month (5+ minutes at a time).")
                return@Section
            }
            val ms = w.months.takeLast(12)
            val last = ms.last()
            ValueUnit(Fmt.num(last.second, 2), "steps per heartbeat", AirType.numL)
            T(
                "${last.first.month.getDisplayName(DateStyle.FULL, Locale.UK)}" + (w.change?.let {
                    " · ${Fmt.change(it, 1)} % on the month before" + when { it >= 1.0 -> ": more ground per beat"; it <= -1.0 -> ": less ground per beat"; else -> ", about the same" }
                } ?: ""),
                AirType.body, color = air.text2,
            )
            Spacer(Modifier.height(12.dp))
            val step = maxOf(1, (ms.size + 4) / 5)
            HeartScrubChart(
                ChartData(
                    ChartKind.BARS, ms.map { it.second }, ms.map { "${it.first.month.getDisplayName(DateStyle.SHORT, Locale.UK).take(3)} ${it.first.year} · ${Fmt.count(it.third)} steps" },
                    (ms.size - 1 downTo 0 step step).map { it to ms[it].first.month.getDisplayName(DateStyle.SHORT, Locale.UK).take(3) }.reversed(), "steps per heartbeat", { Fmt.num(it, 2) },
                    "Easy-walk efficiency by month, steps per heartbeat: " + ms.joinToString(", ") { "${it.first.month.getDisplayName(DateStyle.SHORT, Locale.UK)} ${Fmt.num(it.second, 2)}" } + ".",
                    yMin = 0.0,
                ),
                140.dp,
            )
            WorkedOut(InfoText(
                "How much ground your heart buys on an easy walk.",
                "Steps ÷ heartbeats in steady walking (5+ minutes in a row at 90–135 steps a minute), by month. ${last.first.month.getDisplayName(DateStyle.FULL, Locale.UK)}: ${Fmt.count(last.third)} steps at ${Fmt.num(last.second, 2)} a beat.",
                "Your band's steps and heart rate by the minute. Worked out by Air Live.",
                "Rising = fitter for the same walk. Heat, hills and a cold change it too.",
            ))
        }
    }
}

// ---------------------------------------------------------------- `alerts` (A8, L7, BURN-14, BURN-16)

@Composable
internal fun AlertsScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val c = s.burn.alerts
    val b = s.burn
    val z = s.zones
    fun set(n: AlertCfg) = a.burn(BurnCmd.SetAlerts(n))
    DetailScreen("Heart alerts", null) {
        needs("alerts", s)?.let { NeedsBlock(it) }
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(if (heartLive(s)) Tone.GOOD else Tone.NEUTRAL, if (heartLive(s)) "Band live" else "Band not live")
            }
            Spacer(Modifier.height(8.dp))
            T("Alerts work only while the band is linked to this phone (Air Live open or recording). Not a medical alarm.", AirType.body, color = air.text2)
        }
        Section("Alerts") {
            RowGroup {
                SwitchRow("Heart alerts", "A buzz, a sound and a notification", c.on, Icons.Rounded.Favorite) { set(c.copy(on = it)) }
                Divider(56.dp)
                StepRow("High while still", "For 2 minutes without moving", Fmt.bpm(c.highStill), null,
                    { set(c.copy(highStill = (c.highStill - 5).coerceIn(70, 200))) }, { set(c.copy(highStill = (c.highStill + 5).coerceIn(70, 200))) })
                Divider()
                StepRow("Below a floor", "For a minute", Fmt.bpm(c.floor), null,
                    { set(c.copy(floor = (c.floor - 5).coerceIn(25, 80))) }, { set(c.copy(floor = (c.floor + 5).coerceIn(25, 80))) })
            }
            Spacer(Modifier.height(16.dp))
            T("Out of zone", AirType.titleS)
            Note("A buzz when you leave the zone you picked for 30 seconds.")
            Spacer(Modifier.height(8.dp))
            ChoiceChips(listOf("No zone") + (1..5).map { "Zone $it" }, c.zone) { set(c.copy(zone = it)) }
            if (c.zone in 1..5) {
                Spacer(Modifier.height(4.dp))
                Note(z?.let { "Zone ${c.zone} · ${ZONE_WORDS[c.zone]}: ${it.rangeOf(c.zone).let { r -> Fmt.range(r.first, r.last) }} bpm" } ?: "Zones need your age (Settings > Your body and goals).")
            }
            Spacer(Modifier.height(12.dp))
            val today = heartToday(s)
            val cue = b.cue?.takeIf { it.first in setOf(Cue.HIGH_STILL, Cue.LOW, Cue.LEFT_ZONE) }
            ToneLine(
                cue?.let { (k, t) ->
                    val d = Instant.ofEpochMilli(t).atZone(heartZone).toLocalDate()
                    "Last alert ${if (d == today) "today" else heartDate(d)} at ${heartClock(t)}: " + when (k) {
                        Cue.HIGH_STILL -> "high while still"; Cue.LOW -> "under the floor"; else -> "left zone ${c.zone}"
                    }
                } ?: "No alert since Air Live started.",
                if (cue != null) Tone.WATCH else null,
            )
            Spacer(Modifier.height(4.dp))
            Note("At most once in 10 minutes each.")
        }
        Section("Zone coach") {
            val age = s.age
            if (age == null) {
                EmptyBlock("The fat-burn band is 60–70 % of 220 minus your age: set your age first.", CardAction("Set your age") { nav.open("settings-body") })
                return@Section
            }
            val band = b.band
            ValueUnit(Fmt.range(band.lo(age), band.hi(age)), "bpm", AirType.numL)
            T("${band.loPct}–${band.hiPct} % of your maximum (220 − $age = ${220 - age} bpm)", AirType.body, color = air.text2)
            Spacer(Modifier.height(12.dp))
            RowGroup {
                SwitchRow("Buzz outside the band", "Three quick buzzes above it, one long buzz below it", b.coachOn) { a.burn(BurnCmd.SetCoach(it, band)) }
                Divider()
                StepRow("Band", "Share of your maximum", "${band.loPct}–${band.hiPct} %", null,
                    { a.burn(BurnCmd.SetCoach(b.coachOn, BurnBand(maxOf(40, band.loPct - 5), maxOf(45, band.hiPct - 5)))) },
                    { a.burn(BurnCmd.SetCoach(b.coachOn, BurnBand(minOf(85, band.loPct + 5), minOf(95, band.hiPct + 5)))) })
            }
            if (band != BurnBand()) TextButton("Back to 60–70 %") { a.burn(BurnCmd.SetCoach(b.coachOn, BurnBand())) }
            Spacer(Modifier.height(12.dp))
            val bi = b.ins
            ValueRows(listOf(
                Triple("In the band today", null, bi?.burnToday?.let { Fmt.dur(it) } ?: "–"),
                Triple("This week", "Last 7 days", bi?.burnWeek?.let { Fmt.dur(it) } ?: "–"),
            ))
            val days = bi?.burnDays.orEmpty()
            if (days.size >= 2) {
                Spacer(Modifier.height(12.dp))
                val today = heartToday(s)
                val dates = days.indices.map { today.minusDays((days.size - 1 - it).toLong()) }
                HeartScrubChart(
                    ChartData(
                        ChartKind.BARS, days.map { it.toDouble() }, dates.map { heartDate(it) }, dayTicks(dates, today), "minutes", { Fmt.dur(it.roundToInt()) },
                        "Minutes in your fat-burn band, the last ${days.size} days: " + days.joinToString(", ") + ".",
                        yMin = 0.0, yMax = maxOf(4.0, days.max().toDouble()),
                    ),
                    120.dp,
                )
            }
            b.cue?.takeIf { it.first == Cue.ABOVE || it.first == Cue.BELOW }?.let { (k, t) ->
                Spacer(Modifier.height(8.dp))
                ToneLine("Last cue at ${heartClock(t)}: " + if (k == Cue.ABOVE) "above the band (three quick buzzes)" else "below it (one long buzz)", null)
            }
            Spacer(Modifier.height(8.dp))
            Note("Minutes = your band's synced minutes inside the band. Burning fat is not measured: this is the heart-rate range often used for it.")
        }
    }
}

// ---------------------------------------------------------------- `context` Your heart in your day (E3-E5, E8, E13-E15, E17, E18, PHONE-01..18)

@Composable
internal fun ContextScreen(s: UiState) {
    val p = s.phone
    DetailScreen("Your heart in your day", InfoText(
        "Your band's heart rate set against your day on the phone: meetings, apps, calls, quiet time, loudness and crowds.",
        "Each section matches the band's synced minutes to the times the phone noted (an event, an app open, a call on). Counts and times only.",
        "Heart rate: your band. Times: this phone, each with its own permission. Worked out by Air Live.",
        "Nothing leaves this phone. Air Live never reads notifications, messages, numbers or sound.",
    )) {
        if (p.breathing > 0 && !s.past) CalmOrb(s)
        MeetingsSection(s)
        AppsSection(s)
        CallsSection(s)
        DndSection(s)
        LoudnessSection(s)
        PickupsSection(s)
        CrowdSection(s)
    }
}

/** One minute of calm (PHONE-03): 4 s in, 6 s out; the circle is the breath, nothing else. */
@Composable
private fun CalmOrb(s: UiState) {
    val still = LocalStill.current
    val clock = LocalClock.current
    val started = s.phone.breathing
    var t by remember(started) { mutableFloatStateOf(((clock.millis() - started) / 1000f).coerceAtLeast(0f)) }
    if (!still) LaunchedEffect(started) { while (true) withFrameMillis { t = ((clock.millis() - started) / 1000f).coerceAtLeast(0f) } }
    val phase by remember { derivedStateOf { if (t >= 60f) 2 else if (t % 10f < 4f) 0 else 1 } }
    val left by remember { derivedStateOf { (60 - t.toInt()).coerceAtLeast(0) } }
    Section("One minute of calm") {
        Panel {
            Box(Modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = listOf("Breathe in", "Breathe out", "Done")[phase] }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(180.dp).graphicsLayer {
                    val c = t % 10f
                    val k = if (still) 1f else if (t >= 60f) 0.6f else if (c < 4f) c / 4f else 1f - (c - 4f) / 6f
                    val sc = 0.5f + 0.5f * k
                    scaleX = sc; scaleY = sc
                }.clip(CircleShape).background(air.accentC))
                T(listOf("Breathe in", "Breathe out", "Done")[phase], AirType.titleM, color = air.onAccentC)
            }
            Note("In for 4 seconds, out for 6, for one minute" + if (phase < 2) " · $left s left" else "")
            if (heartLive(s)) Note("Heart now ${s.bpm} bpm, from your band")
        }
    }
}

@Composable
private fun MeetingsSection(s: UiState) {
    val a = LocalActs.current
    val p = s.phone
    Section("Meetings") {
        needs("context.meetings", s)?.let { NeedsBlock(it); return@Section }
        val now = heartNowAt(s).toEpochMilli()
        val next = p.nextMeeting?.takeIf { it.end > now }
        val rest = s.day?.restingHr ?: s.restTyped
        RowGroup {
            ListRow(
                next?.let { "Next: ${it.title}" } ?: "Nothing in the next day",
                next?.let { m -> "${heartDate(Instant.ofEpochMilli(m.start).atZone(heartZone).toLocalDate())} · ${heartClock(m.start)}–${heartClock(m.end)}" + (((m.start - now) / 60_000).toInt().takeIf { it > 0 }?.let { " · in ${Fmt.dur(it)}" } ?: "") },
                Icons.Rounded.CalendarMonth,
            )
            if (heartLive(s)) {
                Divider(56.dp)
                ListRow("Heart now", rest?.let { "From your band · resting $it" } ?: "From your band, live", Icons.Rounded.Favorite, value = Fmt.bpm(s.bpm!!))
            }
            Divider(56.dp)
            SwitchRow("Calm before meetings", "Two minutes before an event: a nudge with your heart rate and a one-minute breathing circle", p.calmOn, Icons.Rounded.SelfImprovement) { a.phone(PhoneCmd.Calm(it)) }
        }
        Spacer(Modifier.height(12.dp))
        TonalButton("Breathe for 1 minute", Icons.Rounded.SelfImprovement) { a.phone(PhoneCmd.Breathe) }
        val m = p.meetings
        Spacer(Modifier.height(16.dp))
        if (m.none { it.bpm != null }) {
            Note("Earlier meetings show here with your heart rate once the band's synced minutes cover them.")
            return@Section
        }
        val top = m.filter { it.start > now - 7 * 86_400_000L && it.bpm != null }.maxByOrNull { it.bpm!! }
        top?.let { Spacer(Modifier.height(4.dp)); ToneLine("Highest this week: ${it.title}, ${Fmt.bpm(it.bpm!!)}" + (rest?.let { r -> " (${Fmt.change((it.bpm!! - r).toDouble())} over resting)" } ?: ""), null, AirType.bodyStrong) }
        Spacer(Modifier.height(16.dp))
        T("Earlier meetings", AirType.titleS)
        Spacer(Modifier.height(8.dp))
        ValueRows(m.sortedBy { it.start }.takeLast(5).reversed().map { e ->
            Triple(e.title, "${heartDate(Instant.ofEpochMilli(e.start).atZone(heartZone).toLocalDate())} · ${heartClock(e.start)}", e.bpm?.let { Fmt.bpm(it) } ?: "–")
        })
        Spacer(Modifier.height(8.dp))
        Note("Heart in a meeting = your band's synced minutes during it. Titles stay on this phone.")
    }
}

@Composable
private fun AppsSection(s: UiState) {
    val p = s.phone
    Section("Apps") {
        needs("context.apps", s)?.let { NeedsBlock(it); return@Section }
        if (p.apps.isEmpty()) {
            EmptyBlock("Apps with 10+ minutes of your band's heart rate while open show here.")
            return@Section
        }
        ValueRows(p.apps.sortedByDescending { it.bpm }.take(6).map { Triple(it.app, "${Fmt.dur(it.minutes)} with a heart reading", Fmt.bpm(it.bpm)) })
        Spacer(Modifier.height(8.dp))
        Note("Your band's average heart rate while each app was open, the last 8 days. Counts and times only; nothing from inside the apps.")
    }
}

@Composable
private fun CallsSection(s: UiState) {
    val p = s.phone
    Section("Calls and headphones") {
        val need = needs("context.calls", s)
        if (need != null) NeedsBlock(need)
        else {
            val withHr = p.calls.filter { it.second != null }
            if (withHr.isEmpty()) Note("Calls show here once the band's synced minutes cover one. Only that a call is on is read, never the number or the sound.")
            else {
                val on = withHr.map { it.second!! }.average().roundToInt()
                ValueRows(listOfNotNull(
                    Triple("On calls", "${withHr.size} call${if (withHr.size == 1) "" else "s"} · 30 days", Fmt.bpm(on)),
                    p.callDayBpm?.let { Triple("Your 30-day average", null, Fmt.bpm(it)) },
                ))
                p.callDayBpm?.let { Spacer(Modifier.height(4.dp)); ToneLine("${Fmt.change((on - it).toDouble())} bpm on calls", null) }
            }
        }
        Spacer(Modifier.height(16.dp))
        val ph = p.phones
        if (ph == null) Note("Headphones: time with them on shows once some is noted.")
        else ValueRows(listOfNotNull(
            Triple("With headphones on", "14 days", Fmt.dur(ph.onMin)),
            ph.onBpm?.let { Triple("Heart with them on", null, Fmt.bpm(it)) },
            ph.offBpm?.let { Triple("Heart with them off", null, Fmt.bpm(it)) },
        ))
    }
}

@Composable
private fun DndSection(s: UiState) {
    val d = s.phone.dnd
    Section("Do Not Disturb") {
        if (d == null) EmptyBlock("Read from the phone's own setting, no access needed: noted when it changes while Air Live runs.")
        else {
            ValueRows(listOfNotNull(
                Triple("On for", "14 days", Fmt.dur(d.onMin)),
                d.onBpm?.let { Triple("Heart with it on", null, Fmt.bpm(it)) },
                d.offBpm?.let { Triple("Heart with it off", null, Fmt.bpm(it)) },
            ))
            Spacer(Modifier.height(8.dp))
            Note("Read from the phone's own setting, no access needed. Do Not Disturb often covers sleep, so its heart rate runs lower for that reason too.")
        }
    }
}

@Composable
private fun LoudnessSection(s: UiState) {
    val a = LocalActs.current
    val p = s.phone
    Section("Room loudness") {
        needs("context.noise", s)?.let { NeedsBlock(it); return@Section }
        RowGroup { SwitchRow("Measure loudness", "A number each second while this screen is open. No sound is ever kept.", p.noiseOn) { a.phone(PhoneCmd.Noise(it)) } }
        p.noiseNow?.let { db ->
            Spacer(Modifier.height(12.dp))
            ValueUnit("${db.roundToInt()}", "dB now", AirType.numL)
            Note("Rough: the microphone is not calibrated")
        }
        val pts = p.noiseDays.takeLast(120)
        if (pts.size >= 2) {
            Spacer(Modifier.height(12.dp))
            val n = pts.size
            HeartScrubChart(
                ChartData(
                    ChartKind.LINE, pts.map { it.second.toDouble() }, pts.map { heartClock(it.first) }, listOf(0, n / 2, n - 1).distinct().map { it to heartClock(pts[it].first) },
                    "dB", { "${it.roundToInt()} dB" },
                    "Room loudness, $n minute averages. Lowest ${pts.minOf { it.second }.roundToInt()}, highest ${pts.maxOf { it.second }.roundToInt()} decibels.",
                ),
                140.dp,
            )
            Spacer(Modifier.height(8.dp))
            Note("Minute averages while this screen was open." + (rWords(p.noiseR, "${pts.size} minutes")?.let { " $it" } ?: ""))
        }
        Spacer(Modifier.height(8.dp))
        Note("The bedroom check at night is in Sleep > Phone at night.")
    }
}

@Composable
private fun PickupsSection(s: UiState) {
    val p = s.phone
    Section("Phone pick-ups") {
        needs("context.apps", s)?.let { NeedsBlock(it); return@Section }
        val k = p.pickups
        if (k == null) {
            EmptyBlock("Unlocks show here once Usage access has counted some.")
            return@Section
        }
        ValueUnit("${k.today}", "today", AirType.numL)
        k.medianGapMin?.let { T("one every ${Fmt.dur(it)} (the middle gap)", AirType.body, color = air.text2) }
        Spacer(Modifier.height(12.dp))
        HeartScrubChart(
            ChartData(
                ChartKind.BARS, k.perHour.map { it.toDouble() }, (0..23).map { "${hourWord(it)}–${hourWord((it + 1) % 24)}" }, HOUR_TICKS, "unlocks", { "${it.roundToInt()} unlocks" },
                "Phone unlocks by hour today, ${k.today} in all." + (k.perHour.indices.maxByOrNull { k.perHour[it] }?.let { " Most at ${hourWord(it)}: ${k.perHour[it]}." } ?: ""),
            ),
            120.dp,
        )
        Spacer(Modifier.height(8.dp))
        Note(
            if (k.bursts.isEmpty()) "No bursts today (4+ unlocks inside 10 minutes). Counts only."
            else "Bursts (4+ unlocks inside 10 minutes): " + k.bursts.joinToString(", ") { (t, b) -> heartClock(t) + (b?.let { " at $it bpm" } ?: "") } +
                (k.dayBpm?.let { "; your day's average $it bpm" } ?: "") + ". Counts only.",
        )
    }
}

@Composable
private fun CrowdSection(s: UiState) {
    val a = LocalActs.current
    val p = s.phone
    Section("Crowd meter") {
        needs("band", s)?.let { NeedsBlock(it); return@Section }
        RowGroup { SwitchRow("Count devices nearby", "A 10-second Bluetooth listen every 2 minutes while this screen is open. Only the count is kept.", p.crowdOn) { a.phone(PhoneCmd.Crowd(it)) } }
        p.crowdNow?.let { Spacer(Modifier.height(12.dp)); ValueUnit("$it", "devices around", AirType.numL) }
        val c = p.crowd.takeLast(30)
        if (c.size >= 2) {
            Spacer(Modifier.height(12.dp))
            val n = c.size
            HeartScrubChart(
                ChartData(
                    ChartKind.BARS, c.map { it.second.toDouble() }, c.map { heartClock(it.first) }, listOf(0, n / 2, n - 1).distinct().map { it to heartClock(c[it].first) },
                    "devices", { "${it.roundToInt()} devices" },
                    "Bluetooth devices heard, the last $n counts. Most ${c.maxOf { it.second }}, fewest ${c.minOf { it.second }}.",
                ),
                120.dp,
            )
            Spacer(Modifier.height(8.dp))
            Note("A rough crowd size." + (rWords(p.crowdR, "${p.crowd.size} counts")?.let { " $it" } ?: ""))
        }
    }
}
