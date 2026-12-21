package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Hotel
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * 4.0 CLEAR, the Sleep tab (IA.md 2 Sleep, six cards) and its details (IA.md 3: night, score, debt, rhythm, helps,
 * sleepphone). The night shown is the band's day (s.day: today's, or the open past day's), the scores, debt, rhythm and
 * links are Insights.kt's (s.insight), phone use at night is PhoneUi's. Nothing here reads the real clock.
 */

val SLEEP_IDS = setOf("night", "score", "debt", "rhythm", "helps", "sleepphone")

// ---------------------------------------------------------------- shared with the Trends file (names start with sl / Sl)

/** The day the screens show: the open past day, else the clock's date (4.13 V10: the day you are living, DayClock). */
@Composable
internal fun slToday(s: UiState): LocalDate = s.hist.past?.date ?: DayClock.today(LocalClock.current)

/** "Mon 16 Nov" (+ the year when not this year, against the clock's year). */
@Composable
internal fun slDateFn(): (LocalDate) -> String {
    val now = LocalDate.now(LocalClock.current)
    return { d -> Fmt.date(d, now) }
}

internal fun slClock(t: Instant, zone: ZoneId): String = Fmt.clock(t.atZone(zone).toLocalTime())
internal fun slClock(ms: Long, zone: ZoneId): String = slClock(Instant.ofEpochMilli(ms), zone)

/**
 * The usual of a day number at [date]: the middle half of the 30 days before it, 7 values at least (as SeriesData.usual);
 * 4.6 W2: tagged days left out. 5.2 row 16 (P-16): the one usual, YourUsual.
 */
internal fun slUsual(days: List<DayRec>, date: LocalDate, f: (DayRec) -> Double?, skip: Set<LocalDate> = DayTags.now.keys): Pair<Double, Double>? =
    slUsualOf(days.filter { YourUsual.inWindow(it.date, date) && it.date !in skip }.mapNotNull(f))

internal fun slUsualOf(values: List<Double>): Pair<Double, Double>? = YourUsual.ofValues(values)?.let { it.lo to it.hi }

/** A number's value as the app writes it (DESIGN.md 2): "58 bpm", "6 h 27 m", "96.4 %", "+0.3 °C". */
internal fun slValue(def: SeriesDef, v: Double): String = when (def.key) {
    "spo2" -> Fmt.num(v, 1) + " %"
    "skin" -> Fmt.change(v, 1, "°C")
    "breath" -> Fmt.num(v, 1) + " a minute"
    "load" -> Fmt.num(v, 2) + "×"
    else -> numLine(def, v)
}

/** A difference in a number's own unit ("33 min", "3 bpm", "0.4 °C"). */
internal fun slDiff(def: SeriesDef, d: Double): String = when (def.key) {
    "sleep", "wear" -> Fmt.dur((d * 60).roundToInt())
    "deep", "rem", "debt" -> Fmt.dur(d.roundToInt())
    "spo2" -> Fmt.num(d, 1) + " %"
    "skin" -> Fmt.num(d, 1) + " °C"
    "breath" -> Fmt.num(d, 1) + " a minute"
    "load" -> Fmt.num(d, 2) + "×"
    "fitAge" -> d.roundToInt().let { if (it == 1) "1 year" else "$it years" }
    else -> numLine(def, d)
}

/**
 * The short vs-usual line of a list row: "normal for you", "3 bpm above your usual". 5.2 row 16 (P-16, C-48 a): judged
 * as the row writes the number (YourUsual.step), the gap from the nearer end, the same as the Heart tab and the headline.
 */
internal fun slVs(def: SeriesDef, v: Double, u: Pair<Double, Double>): String {
    val st = YourUsual.step(def)
    val g = YourUsual.gap(v, u.first, u.second, st)
    return when (YourUsual.side(v, u.first, u.second, st)) {
        1 -> "${slDiff(def, g)} above your usual"
        -1 -> "${slDiff(def, g)} below your usual"
        else -> "normal for you"
    }
}

/** The value header of a detail (DESIGN.md 3): big value + unit, status pill, a line, the source (with its (i)). */
@Composable
internal fun SlHeader(value: String, unit: String, pill: Pair<Tone, String>? = null, line: String? = null, source: String? = null, info: InfoText? = null) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ValueUnit(value, unit, AirType.numXL, Modifier.weight(1f))
            pill?.let { Spacer(Modifier.width(8.dp)); StatusPill(it.first, it.second) }
        }
        line?.let { Spacer(Modifier.height(4.dp)); T(it, AirType.body, color = air.text2) }
        if (source != null) {
            if (info != null) Row(
                Modifier.heightIn(min = 32.dp).clickable(role = Role.Button, onClickLabel = "How it is worked out") { nav.info(info) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Note(source)
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.Info, null, Modifier.size(16.dp), tint = air.text2)
            } else Note(source)
        }
    }
}

/**
 * One number as a list row (Your numbers, night vitals): name, the vs-usual line led by its status icon, the value, an
 * optional sparkline; the whole row opens the number's history. One TalkBack node: "name, value, status. Opens history."
 */
@Composable
internal fun SlNumberRow(name: String, value: String?, line: String, tone: Tone?, word: String, spark: List<Double?>?, side: Boolean = true, chevron: Boolean = false, onClick: () -> Unit) {
    val big = LocalDensity.current.fontScale > 1.5f
    Box(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open history", onClick = onClick)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = if (side) 16.dp else 0.dp, vertical = 10.dp)
                .clearAndSetSemantics { contentDescription = "$name, ${value ?: "no reading"}, $word. Opens history." },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                T(name, AirType.body)
                Row(verticalAlignment = Alignment.Top) {
                    if (tone != null) toneIcon(tone)?.let {
                        Icon(it, null, Modifier.padding(top = 2.dp).size(16.dp), tint = toneColors(tone).first)
                        Spacer(Modifier.width(4.dp))
                    }
                    T(line, AirType.secondary, color = air.text2)
                }
            }
            Spacer(Modifier.width(12.dp))
            T(value ?: "–", AirType.bodyStrong, color = if (value == null) air.text2 else air.text, align = TextAlign.End)
            if (spark != null && !big && spark.count { it != null } >= 2) {
                Spacer(Modifier.width(12.dp))
                Sparkline(spark, Modifier.size(64.dp, 32.dp))
            }
            if (chevron) { Spacer(Modifier.width(4.dp)); Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2) }
        }
    }
}

/** The state a card shows before its data: Health Connect failed, or still reading. */
internal fun slWait(s: UiState): CardState = if (s.hc == HcState.ERROR || s.hcError != null && s.insight == null) CardState.Error() else CardState.Loading

// ---------------------------------------------------------------- the night shown

/** One night: the day it ended on, the sleep, the band's stage rows of it (today only) and that day's line. */
/** [older] = last night has not synced yet and this is the night before it (6.0 C-61: always named as its own night). */
internal class SlNight(val date: LocalDate, val sleep: Sleep, val stages: List<HcRow>, val rec: DayRec?, val older: Boolean = false)

/**
 * The band's main sleep that ended on the shown day or the day before: the band's day first (today's, or the past day's
 * as it was kept), else the newest night of the day history.
 */
internal fun slNight(s: UiState, today: LocalDate, zone: ZoneId): SlNight? {
    // 6.0 C-61 / C-70: one rule with the Today board (LastNight): the night that ended on the day shown, by the day's end,
    // from a read made that day (HcFresh); before it syncs, the night before it, marked older
    val p = LastNight.pick(HcFresh.day(s, today, zone), s.insight?.year.orEmpty(), today, zone, s.out.effort.nights)
    return p.night ?: p.older
}

/** "6 h 27 m asleep, 33 min less than you need". */
private fun slHeadline(asleep: Int, need: Int): String = when {
    asleep < need -> "${Fmt.dur(asleep)} asleep, ${Fmt.dur(need - asleep)} less than you need"
    asleep > need -> "${Fmt.dur(asleep)} asleep, ${Fmt.dur(asleep - need)} more than you need"
    else -> "${Fmt.dur(asleep)} asleep, just what you need"
}

/**
 * "Mon night 23:23 to Tue 06:18". Round 4/5 C-98: a sleep that starts after noon on the day it ends is that day's
 * ("Wed 13:00 to 20:00"), never "the night before"; the Sleep tab and the Last night page say the same. Round 5 C-121:
 * so is a daytime main sleep that starts from 06:00 on the day it ends ("Wed 08:00 to 15:00"); 00:00-05:59 is still the night before.
 */
internal fun slSpan(n: Sleep, zone: ZoneId): String {
    val end = n.end.atZone(zone).toLocalDate()
    val st = n.start.atZone(zone)
    if (st.toLocalDate() == end && st.hour >= 6) return "${Fmt.weekday(end)} ${slClock(n.start, zone)} to ${slClock(n.end, zone)}"
    return "${Fmt.weekday(end.minusDays(1))} night ${slClock(n.start, zone)} to ${Fmt.weekday(end)} ${slClock(n.end, zone)}"
}

/** Stage minutes in StageChart order (0 Awake, 1 REM, 2 Light, 3 Deep); null when the night came without stages. */
internal fun slTotals(n: Sleep): List<Int>? =
    if (n.deep == null || n.light == null || n.rem == null) null else listOf(n.awake ?: 0, n.rem, n.light, n.deep)

private fun slStageIndex(k: Kind): Int = when (k) { Kind.AWAKE -> 0; Kind.REM -> 1; Kind.LIGHT -> 2; else -> 3 }

private fun slPartName(n: String): String = when (n) {
    "LENGTH" -> "Length"
    "DEEP + REM" -> "Deep + REM"
    "AWAKE" -> "Awake"
    "REGULAR" -> "Regular bedtime"
    "HEART DIP" -> "Heart dip"
    else -> n.lowercase().replaceFirstChar { it.uppercase() }
}

/** A habit or day factor of F10 in words after "after": "days with 8,400+ steps", "coffee after 15:00". */
private fun slFactor(f: String): String = when {
    f.endsWith("+ steps") -> "days with $f"
    f.startsWith("bed before") -> "going to $f"
    // 5.2 F10: the phone's day
    f.endsWith(" of screen time") || f == "daylight before noon" -> "days with $f"
    else -> f.replace("3 pm", "15:00")
}

private fun slFactorTitle(f: String): String = slFactor(f).replaceFirstChar { it.uppercase() }

/** "+24 min" / "−3 ms". */
private fun slLinkChange(l: Link): String = Fmt.change(l.yes - l.no, 0, l.unit)

internal fun slLinkLine(l: Link): String {
    val up = l.yes >= l.no
    return when (l.outcome) {
        "deep sleep" -> "${if (up) "more" else "less"} deep sleep after ${slFactor(l.factor)}"
        else -> "${if (up) "higher" else "lower"} heart rate variability the morning after ${slFactor(l.factor)}"
    }
}

/** The link that moved its outcome most, for its share of the value without it. */
internal fun slTopLink(h: Helps): Link? = h.links.maxByOrNull { abs(it.yes - it.no) / max(1.0, abs(it.no)) }

// ---------------------------------------------------------------- the tab (IA.md 2 Sleep)

@Composable
fun SleepTab(s: UiState) {
    // 5.0: REDLINE's Sleep is the night board (RedlineSleep.kt); these cards stay one row away
    if (LookNow.redline) { RlSleepTab(s); return }
    val clock = LocalClock.current
    val zone = clock.zone
    val today = slToday(s)
    val n = slNight(s, today, zone)
    val miss = needs("night", s)
    val head = when {
        miss != null -> "Turn on Health Connect to see your sleep"
        n == null && s.insight == null -> "Reading your band's nights…"
        n == null -> "No night from your band yet"
        else -> slHeadline(n.sleep.asleep, s.sleepNeed)
    }
    val sub = when {
        miss != null -> "Your band's nights reach Air Live through Health Connect"
        n == null -> "Wear your band tonight; your sleep shows here in the morning."
        else -> slSpan(n.sleep, zone)
    }
    TabScreen(3, s, head, sub) { SleepCards(s) }
}

/** The Sleep tab's cards (also REDLINE's "All Sleep cards" screen). */
@Composable
internal fun ColumnScope.SleepCards(s: UiState) {
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val n = slNight(s, today, zone)
    SlLastNightCard(s, n, zone)
    SlScoreCard(s)
    SlDebtCard(s, today)
    SlRhythmCard(s, today)
    SlHelpsCard(s)
    SlPhoneCard(s, today, zone)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlLastNightCard(s: UiState, n: SlNight?, zone: ZoneId) {
    val nav = LocalNav.current
    val open = { nav.open("night") }
    val st = needs("night", s)?.let { CardState.Needs(it) }
        ?: if (n == null) (if (s.insight == null) slWait(s) else CardState.Empty("Wear your band tonight; your sleep shows here in the morning.")) else null
    if (st != null || n == null) {
        SummaryCard(Icons.Rounded.Bedtime, "Last night", null, state = st ?: CardState.Loading, onClick = open)
        return
    }
    val sl = n.sleep
    val totals = slTotals(sl)
    val line = "asleep · ${slClock(sl.start, zone)} to ${slClock(sl.end, zone)} · in bed ${Fmt.dur(sl.inBed)}"
    // round 6 C-149: a past day's (or an older) night is named as its own night, never "Last night"
    val title = if (n.older || s.past) LastNight.name(n, zone) else "Last night"
    val desc = "$title. ${Fmt.dur(sl.asleep)} asleep, $line." +
        (totals?.let { t -> " " + listOf(3, 2, 1, 0).joinToString(", ") { "${STAGES[it]} ${Fmt.dur(t[it])}" } + "." } ?: "")
    SlRichCard(Icons.Rounded.Bedtime, title, Fmt.dur(sl.asleep), "", line, desc, open) {
        if (totals != null && totals.sum() > 0) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().height(12.dp).clip(Radius.full)) {
                for (i in 0..3) if (totals[i] > 0) Box(Modifier.weight(totals[i].toFloat()).fillMaxHeight().background(stageColor(i)))
            }
            Spacer(Modifier.height(8.dp))
            SlStageKey(totals)
        }
    }
}

/** The stage colours with their totals, wrapping to a second line when narrow (Deep, Light, REM, Awake). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlStageKey(totals: List<Int>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (i in listOf(3, 2, 1, 0)) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(Radius.sm).background(stageColor(i)))
            Spacer(Modifier.width(6.dp))
            T("${STAGES[i]} ${Fmt.dur(totals[i])}", AirType.secondary, color = air.text2)
        }
    }
}

/**
 * The kit's StageChart with two work-arounds (named in the 4.0 report): it ticks every hour when the night is under 8 h,
 * which overlaps on a phone (the span is padded to 8 h 1 min, so it ticks every 2 hours; a few empty minutes at the right),
 * and its legend is one row that squeezes the 4th item into a column (the canvas is kept, the legend under it is clipped
 * off and drawn again here as a wrapping key).
 */
@Composable
private fun SlStages(blocks: List<StageBlock>, start: Int, span: Int, totals: List<Int>) {
    val talk = "Sleep stages. " + listOf(3, 2, 1, 0).joinToString(", ") { "${STAGES[it]} ${Fmt.dur(totals[it])}" } + "."
    Box(Modifier.fillMaxWidth().height(168.dp).clipToBounds().clearAndSetSemantics { contentDescription = talk }) {
        StageChart(blocks, start, max(span, 8 * 60 + 1), totals)
    }
    Spacer(Modifier.height(8.dp))
    SlStageKey(totals)
}

/** A summary card (DESIGN.md 4.4, normal state) with content of its own under the value (the stage bar). */
@Composable
private fun SlRichCard(icon: ImageVector, title: String, value: String, unit: String, line: String?, desc: String, onClick: () -> Unit, extra: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 112.dp).clip(Radius.card).background(air.surface)
            .clickable(onClickLabel = "Open $title", role = Role.Button, onClick = onClick).padding(16.dp),
    ) {
        Column(Modifier.clearAndSetSemantics { contentDescription = "$desc Opens details." }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(24.dp), tint = air.text2)
                Spacer(Modifier.width(8.dp))
                T(title, AirType.titleS, Modifier.weight(1f))
                Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
            }
            Spacer(Modifier.height(8.dp))
            ValueUnit(value, unit)
            if (line != null) { Spacer(Modifier.height(4.dp)); ToneLine(line, null) }
            extra()
        }
    }
}

@Composable
private fun SlScoreCard(s: UiState) {
    val nav = LocalNav.current
    val sc = s.insight?.sleepScore
    val st = needs("score", s)?.let { CardState.Needs(it) } ?: when {
        s.insight == null -> slWait(s)
        sc == null -> CardState.Empty("Wear your band tonight; your sleep score shows here in the morning.")
        else -> null
    }
    val weak = sc?.parts?.filter { it.points < it.max }?.minByOrNull { it.points.toDouble() / it.max }
    SummaryCard(
        Icons.Rounded.Bedtime, "Sleep score", sc?.score?.toString(),
        line = sc?.let { if (weak == null) "every part full · out of 100" else "lowest part: ${slPartName(weak.name).lowercase()}, ${weak.points} of ${weak.max}" },
        state = st ?: CardState.Normal,
    ) { nav.open("score") }
}

@Composable
private fun SlDebtCard(s: UiState, today: LocalDate) {
    val nav = LocalNav.current
    val d = s.insight?.debt
    val nights = s.insight?.year?.count { it.night != null && !it.date.isAfter(today) && !it.date.isBefore(today.minusDays(13)) } ?: 0
    val st = needs("debt", s)?.let { CardState.Needs(it) } ?: when {
        s.insight == null -> slWait(s)
        d == null -> CardState.Empty("Needs 3 nights in the last 14 · $nights so far")
        else -> null
    }
    SummaryCard(
        Icons.Rounded.Schedule, "Sleep debt", d?.let { Fmt.dur(it.owed) },
        status = d?.let { if (it.owed == 0) Tone.GOOD to "None" else if (it.owed > 60) Tone.WATCH to "Watch" else null },
        line = d?.let { "owed ${debtWindow(it.nights)} · your need ${slNb(Fmt.dur(it.need))}" }, // round 5 C-121: the real count
        state = st ?: CardState.Normal,
    ) { nav.open("debt") }
}

/** A duration that never breaks across lines ("8 h 0 m"). */
internal fun slNb(t: String): String = t.replace(' ', '\u00A0')

/**
 * Large text (font scale over 1.5). Kit work-around: SummaryCard keeps its status pill on the title row, so at large text a
 * long word ("Fairly regular") squeezes the title until it breaks mid-word; there the word moves into the line, with its tone.
 */
@Composable
internal fun slBigText(): Boolean = LocalDensity.current.fontScale > 1.5f

private fun slRhythmPill(r: Rhythm): Pair<Tone, String> = when {
    r.bedSd <= 30 -> Tone.GOOD to "Very regular"
    r.bedSd <= 60 -> Tone.NEUTRAL to "Fairly regular"
    else -> Tone.WATCH to "Irregular"
}

@Composable
private fun SlRhythmCard(s: UiState, today: LocalDate) {
    val nav = LocalNav.current
    val r = s.insight?.rhythm
    val nights = s.insight?.year?.count { it.night != null && !it.date.isAfter(today) && !it.date.isBefore(today.minusDays(29)) } ?: 0
    val st = needs("rhythm", s)?.let { CardState.Needs(it) } ?: when {
        s.insight == null -> slWait(s)
        r == null -> CardState.Empty("Needs 5 nights in the last 30 · $nights so far")
        else -> null
    }
    val big = slBigText()
    val pill = r?.let { slRhythmPill(it) }
    SummaryCard(
        Icons.Rounded.Hotel, "Sleep rhythm", r?.let { "±${it.bedSd}" }, "min",
        status = if (big) null else pill,
        line = (if (big && pill != null) "${pill.second} · " else "") + "how much your bedtime moves, 30 nights",
        lineTone = if (big) pill?.first else null,
        state = st ?: CardState.Normal,
    ) { nav.open("rhythm") }
}

@Composable
private fun SlHelpsCard(s: UiState) {
    val nav = LocalNav.current
    val h = s.insight?.helps
    val l = h?.let { slTopLink(it) }
    val st = needs("helps", s)?.let { CardState.Needs(it) } ?: when {
        s.insight == null -> slWait(s)
        // 4.6 N11: links tested but none passed the chance check say so
        l == null -> CardState.Empty(Chance.line(h)?.let { "$it · ${h?.nights ?: 0} nights" } ?: "A link shows once it has 5 nights on each side · ${h?.nights ?: 0} nights so far")
        else -> null
    }
    SummaryCard(
        Icons.AutoMirrored.Rounded.TrendingUp, "What helps your sleep",
        l?.let { Fmt.change(it.yes - it.no) }, l?.unit ?: "",
        line = l?.let { slLinkLine(it) + " · ${h?.links?.size ?: 0} of ${h?.tested ?: 0} passed the chance check" },
        state = st ?: CardState.Normal,
    ) { nav.open("helps") }
}

/** The phone-at-night line for the shown night (the night that ended on it or the day before). */
internal fun slPhoneNight(s: UiState, today: LocalDate): NightUse? =
    s.phone.nights.filter { !it.date.isAfter(today) && !it.date.isBefore(today.minusDays(1)) }.maxByOrNull { it.date }

@Composable
private fun SlPhoneCard(s: UiState, today: LocalDate, zone: ZoneId) {
    val nav = LocalNav.current
    val n = slPhoneNight(s, today)
    val st = needs("sleepphone", s)?.let { CardState.Needs(it) }
        ?: if (n == null) CardState.Empty("Shows the morning after a night with usage access on.") else null
    SummaryCard(
        Icons.Rounded.PhoneAndroid, "Phone at night", n?.inBed?.toString(), "min",
        line = n?.let { "on the phone in bed" + (it.lightsOut?.let { lo -> " · lights out ${slClock(lo, zone)}" } ?: "") },
        state = st ?: CardState.Normal,
    ) { nav.open("sleepphone") }
}

// ---------------------------------------------------------------- details (IA.md 3)

@Composable
fun SleepDetail(id: String, s: UiState) = when (id) {
    "night" -> SlNightScreen(s)
    "score" -> SlScoreScreen(s)
    "debt" -> SlDebtScreen(s)
    "rhythm" -> SlRhythmScreen(s)
    "helps" -> SlHelpsScreen(s)
    else -> SlPhoneScreen(s)
}

// ---------------------------------------------------------------- `night` Last night

@Composable
private fun SlNightScreen(s: UiState) {
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val date = slDateFn()
    val n = slNight(s, today, zone)
    val sl = n?.sleep
    val info = InfoText(
        what = "Your band's main sleep that ended on the morning shown: how long you slept, its stages, your heart through the night, the night's body numbers and your naps.",
        how = "Asleep = light, deep and REM minutes; in bed = from the start of the sleep to its end; awake minutes in between are left out of asleep." +
            (sl?.let { " This night: ${Fmt.dur(it.asleep)} asleep of ${Fmt.dur(it.inBed)} in bed." } ?: ""),
        from = "Your band, through Health Connect. The lowest heart rate and the nap comparison: worked out by Air Live on this phone.",
        good = "Stages are the band's estimate from your movement and heart rate.",
    )
    // round 6 C-134: an older night (last night not synced yet) and a past day's night are titled by their own name
    // (C-149: never "Last night" on a past day), with the tab's showing line above the header
    val held = !s.past && HcFresh.day(s, today, zone)?.sleepHeld == true
    DetailScreen(when { n != null && (n.older || s.past) -> LastNight.name(n, zone); s.past -> LastNight.name(today); else -> "Last night" }, info) {
        // 4.4 C16: bed motion is the phone's own, so it can start before the band has a night here
        needs("night", s)?.let { NeedsBlock(it); BedMotionSection(s); return@DetailScreen }
        if (n == null || sl == null) {
            // round 7 C-173 (C-53b): a failed or partial read says so, with what tries again (Engine's tick: a failed read
            // after 30 s, 2 min, then every 5 min; a read that answered, each minute; both only while Air Live is on screen)
            // and Try again, as the Sleep tab does: never "Wear your band tonight"
            val failed = s.hcError != null && (s.insight == null || !s.past)
            if (failed || !s.past && sleepUnread(s)) {
                val a = LocalActs.current
                EmptyBlock(
                    if (failed) "Couldn't read Health Connect, so last night may be missing. Air Live reads again within 5 minutes while it is open, or tap Try again."
                    else "Health Connect didn't answer for your sleep, so last night may be missing. Air Live asks again each minute while it is open, or tap Try again.",
                    CardAction("Try again") { a.refreshHistory() },
                )
                BedMotionSection(s)
                return@DetailScreen
            }
            // round 5 C-121: a short sleep that synced but is held until the user is up says so, here as on the Sleep tab
            EmptyOrWait(if (s.insight == null && s.day == null) "Reading your band's nights…" else if (held) LastNight.HELD_WAIT else "Wear your band tonight; your sleep shows here in the morning.")
            BedMotionSection(s)
            return@DetailScreen
        }
        // 4.11 Y7: a night whose times were corrected by hand says so, with the band's own times
        // 6.0 C-63: the edit of the night shown, never today's on an older night; round 5: only when it is in the night
        // shown (an edit the band's later night no longer matches is not applied, and the band's times show)
        val edit = s.out.effort.nights[n.date]?.takeIf { e -> NightEdits.shows(sl, e) }
        if (n.older && !s.past) { ToneLine(LastNight.showing(n, held, zone), Tone.WATCH); Spacer(Modifier.height(8.dp)) }
        SlHeader(
            Fmt.dur(sl.asleep), "",
            // round 6 C-80: only the end that applied (a bed+wake edit on a night 6.0 joins can keep only the bed)
            line = "asleep · ${slSpan(sl, zone)}" + (edit?.let { e -> " · " + NightEdits.words(sl, e) { slClock(it, zone) } } ?: ""),
            source = if (edit != null) "From your band, times edited by you" else "From your band",
        )

        // SLEEP-01, DATA-11
        Section("Asleep, in bed, bed and wake") {
            ValueRows(listOfNotNull(
                Triple("Asleep", "light, deep and REM", Fmt.dur(sl.asleep)),
                Triple("In bed", "from the start of the sleep to its end", Fmt.dur(sl.inBed)),
                Triple("Bedtime", date(sl.start.atZone(zone).toLocalDate()), slClock(sl.start, zone)),
                Triple("Wake time", date(sl.end.atZone(zone).toLocalDate()), slClock(sl.end, zone)),
                sl.awake?.let { Triple("Awake in the night", null, Fmt.dur(it)) },
            ))
        }

        // SLEEP-02, SLEEP-04, DATA-09, DATA-10
        Section("Stages") {
            val totals = slTotals(sl)
            when {
                totals == null -> EmptyBlock("Your band shared this night without its stages.")
                n.stages.isNotEmpty() -> {
                    val from = minOf(sl.start, n.stages.minOf { it.start })
                    val to = maxOf(sl.end, n.stages.maxOf { it.end })
                    val span = Duration.between(from, to).toMinutes().toInt().coerceAtLeast(1)
                    val start = from.atZone(zone).let { it.hour * 60 + it.minute }
                    val blocks = n.stages.map { r ->
                        StageBlock(slStageIndex(r.kind), Duration.between(from, r.start).toMinutes().toInt(), Duration.between(r.start, r.end).toMinutes().toInt().coerceAtLeast(1))
                    }
                    Panel { SlStages(blocks, start, span, totals) }
                    Spacer(Modifier.height(12.dp))
                    SlStageShares(totals)
                }
                else -> {
                    Note("Stage by stage is kept for the newest night only; this night's totals:")
                    SlStageShares(totals)
                }
            }
        }

        // 4.9 P3 sleep cycles, P4 wake-ups and your usual wake-up minute
        CyclesStageSections(s)

        // F5, SLEEP-03, SLEEP-08
        val c = s.insight?.night?.takeIf { abs(Duration.between(it.start, sl.start).toMinutes()) < 180 }
        val heartInfo = InfoText(
            what = "Your heart rate through the night, and its lowest stretch: how low it went and when.",
            how = "Your band's heart rate in 5-minute steps; the lowest = the lowest 15 minutes in a row." +
                (c?.let { " This night: ${it.low} bpm at ${slClock(it.lowAt, zone)}, ${Fmt.pct(it.frac * 100)} of the way into the night" + (it.dayAvg?.let { a -> ", ${Fmt.pct((1 - it.low.toDouble() / a) * 100)} under ${dipAgainst(it)}, $a bpm" } ?: "") + "." } ?: ""),
            from = "Your band's heart rate by the minute; the lowest point worked out by Air Live on this phone.",
            good = "An early low is good recovery; a late one often follows a late meal, alcohol or late exercise.",
        )
        Section("Night heart", heartInfo) {
            if (c == null) EmptyBlock("Needs an hour or more of your band's heart rate through the night.")
            else {
                SlNightHeart(c, zone)
                Spacer(Modifier.height(8.dp))
                T(
                    // round 5 P-77: named for what it is (the lowest 15 minutes in a row, not the lowest single minute the heart graph shows)
                    "Lowest 15 minutes in a row ${c.low} bpm, at ${slClock(c.lowAt, zone)}, ${Fmt.pct(c.frac * 100)} of the way into the night" +
                        (c.usualFrac?.let { " (usually ${Fmt.pct(it * 100)})" } ?: "") + ".",
                    AirType.body,
                )
                // round 6 C-127: names the day it measured against (the day before the night's lived date) and how
                // round 7 P-109: the one dip (Insights.dipOf), as the sleep score and the Heart graph's Night dip read it
                Insights.dipOf(c)?.let { x -> T("${Fmt.pct(x * 100)} under ${dipAgainst(c)} of ${c.dayAvg} bpm.", AirType.body, color = air.text2) }
                Note("Worked out on this phone. Early is good recovery; late often follows a late meal, alcohol or late exercise.")
            }
        }

        // 4.9 P6 wind-down slope, P13 fast-heart minutes while asleep, P14 waking heart response
        CyclesHeartSections(s)

        // SLEEP-09, DATA-14, DATA-15
        Section("Night vitals") {
            // 6.0 C-75: the day's readings belong to the day shown; an older night never borrows them
            val b = s.day?.takeIf { !n.older }
            val year = s.insight?.year.orEmpty()
            val rec = n.rec
            // round 7 C-155: the band read's newest row stands in only when that row is this night's (its lived date), never
            // an older night's value under this night's name
            fun <T> own(v: T?, end: java.time.Instant?): T? = HeartFacts.onNight(v, end, n.date, n.sleep, zone)
            val vitals = listOf(
                "rest" to (rec?.rest ?: b?.restingHr?.toDouble()),
                "hrv" to (rec?.hrv ?: own(b?.hrvMs, b?.hrvEnd)),
                "breath" to (rec?.breath ?: own(b?.breathing, b?.breathingEnd)),
                "spo2" to (rec?.spo2 ?: own(b?.spo2, b?.spo2End)),
                "skin" to (rec?.skin ?: own(b?.skinTempDeltaC, b?.skinEnd)),
            )
            val nav = LocalNav.current
            RowGroup {
                vitals.forEachIndexed { i, (key, v) ->
                    val def = Metrics.byKey.getValue(key)
                    val u = def.ofDay?.let { f -> slUsual(year, n.date, f) }
                    val name = when (key) { "hrv" -> "Heart rate variability"; "spo2" -> "Blood oxygen (SpO2)"; "breath" -> "Breathing"; else -> def.name }
                    if (i > 0) Divider()
                    SlNumberRow(
                        name, v?.let { slValue(def, it) },
                        when { v == null -> "no reading this night"; u == null -> "not enough nights yet for your usual"; else -> slVs(def, v, u) + " (${slRange(def, u)})" },
                        if (v != null && u != null) toneOf(v, u.first, u.second, def.up, YourUsual.step(def)) else null,
                        if (v != null && u != null) toneWord(v, u.first, u.second, def.up, YourUsual.step(def)) else "no usual yet",
                        null, chevron = true,
                    ) { nav.open("number:$key") }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("From your band. Tap one for its whole history.")
        }

        // 4.9 P10 night oxygen spread
        NightOxygenSection(s)

        // F21, SLEEP-12, SLEEP-13
        Section("Naps") {
            val naps = s.insight?.naps
            if (naps == null || naps.list.isEmpty()) EmptyBlock("No naps in the last 30 days.")
            else {
                ValueRows(naps.list.take(5).map { p ->
                    Triple(date(p.start.atZone(zone).toLocalDate()), "${slClock(p.start, zone)} to ${slClock(p.end, zone)}", Fmt.dur(p.asleep))
                })
                Spacer(Modifier.height(8.dp))
                if (naps.list.size > 5) Note("${naps.list.size} naps in the last 30 days; the newest 5 above.")
                T(
                    naps.after?.let { (w, wo) -> "The night after a nap: ${Fmt.dur(w.roundToInt())} asleep, against ${Fmt.dur(wo.roundToInt())} after days without one (${naps.nNap} and ${naps.nNo} nights)." }
                        ?: "How a nap changes that night's sleep shows once there are 3 nights after naps and 3 without (${naps.nNap} and ${naps.nNo} so far).",
                    AirType.body,
                )
                Note("Worked out on this phone from your band's naps.")
            }
        }
        if (!s.past) AsleepSection(s)
        // 4.9 P15 wind-down exercises that end when your heart settles
        if (!s.past) WindDownSection(s)
        // 4.3 H16: sleep sounds that fade when you do
        if (!s.past) SleepSoundsSection(s)
        // 4.5 P2 alarm against natural wake, P12 out of bed after
        AlarmWakeSection(s)
        // 4.4 C16: bed motion from the phone on the mattress
        BedMotionSection(s)
    }
}

private fun slRange(def: SeriesDef, u: Pair<Double, Double>): String = when (def.key) {
    "skin" -> Fmt.range(u.first, u.second, 1) + " °C"
    "spo2", "breath" -> Fmt.range(u.first, u.second, 1)
    else -> Fmt.range(u.first, u.second, def.dec)
}

/** Each stage's minutes and share of the time asleep (awake: of the time in bed). */
@Composable
private fun SlStageShares(t: List<Int>) {
    val asleep = (t[1] + t[2] + t[3]).coerceAtLeast(1)
    ValueRows(listOf(3, 2, 1, 0).map { i ->
        Triple(STAGES[i], if (i == 0) "awake in the night" else "${Fmt.share(t[i] * 100.0 / asleep)} of the time asleep", Fmt.dur(t[i]))
    })
}

/** The night's heart rate in 5-minute steps, the lowest stretch ringed, clock times on the x axis. */
@Composable
private fun SlNightHeart(c: NightCurve, zone: ZoneId) {
    var sel by remember { mutableStateOf<Int?>(null) }
    val n = c.pts.size
    val times = (0 until n).map { c.start.plusSeconds(it * 300L).atZone(zone) }
    val ticks = times.indices.filter { times[it].minute < 5 && times[it].hour % 2 == 0 }.map { it to Fmt.clock(times[it].hour * 60) }
    val low = (Duration.between(c.start, c.lowAt).seconds / 300).toInt().coerceIn(0, max(0, n - 1))
    val d = ChartData(
        ChartKind.LINE, c.pts.map { it?.toDouble() }, times.map { Fmt.clock(it.toLocalTime()) }, ticks, "bpm", { Fmt.bpm(it) },
        "Heart rate through the night, ${slClock(c.start, zone)} to ${slClock(c.end, zone)}. Lowest ${c.low} beats per minute at ${slClock(c.lowAt, zone)}.",
        marks = listOf(low to "Lowest ${c.low}"),
    )
    Panel { AirChart(d, sel, { sel = it }) }
}

// ---------------------------------------------------------------- `score` Sleep score

@Composable
private fun SlScoreScreen(s: UiState) {
    val sc = s.insight?.sleepScore
    val zone = LocalClock.current.zone
    val date = slDateFn()
    NumberDetail("sleepScore", s, "Sleep score", above = {
        val info = InfoText(
            what = "Our own sleep score out of 100, from up to five parts of the night.",
            how = "Length against your need 40 points, deep + REM share against 40 % of the night 20, time awake 15 (a point lost every 3 minutes after the first 15; none left at 60 min), bedtime against your usual of the 30 nights before 15, the heart's dip below the day 10." +
                (sc?.let { " Last night: " + it.parts.joinToString(", ") { p -> "${slPartName(p.name).lowercase()} ${p.points} of ${p.max}" } + " = ${it.score}." } ?: ""),
            from = "Worked out by Air Live on this phone from your band's night and heart rate.",
            good = "Missing parts (a night without stages, no heart readings) are left out and the rest scaled to 100.",
        )
        Section("Score and its parts", info) {
            if (needs("score", s) != null) { NeedsBlock(needs("score", s)!!); return@Section }
            if (sc == null) { EmptyBlock("Wear your band tonight; your sleep score shows here in the morning."); return@Section }
            val night = s.insight?.year?.lastOrNull { it.date == sc.date }?.night
            val debt = s.insight?.debt
            Note("The night that ended on ${date(sc.date)}: ${sc.score} out of 100.")
            Spacer(Modifier.height(8.dp))
            RowGroup {
                sc.parts.forEachIndexed { i, p ->
                    if (i > 0) Divider()
                    val text = when (p.name) {
                        "LENGTH" -> (night?.let { "${Fmt.dur(it.asleep)} asleep ${SleepNeed.ofNeed(s)}" } ?: p.text) +
                            (debt?.let { " · sleep debt ${Fmt.dur(it.owed)}" } ?: "")
                        "DEEP + REM" -> night?.let { n -> if (n.deep != null && n.rem != null && n.asleep > 0) "${Fmt.share((n.deep + n.rem) * 100.0 / n.asleep)} of the night in deep and REM sleep" else null } ?: p.text
                        "AWAKE" -> night?.awake?.let { "${Fmt.dur(it)} awake in the night" } ?: p.text
                        "HEART DIP" -> p.text.replace(" %", " %").replace("below the day", "lower than in the day")
                        else -> p.text
                    }
                    Column(Modifier.fillMaxWidth().padding(16.dp).semantics(mergeDescendants = true) {}) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            T(slPartName(p.name), AirType.bodyStrong, Modifier.weight(1f))
                            T("${p.points} of ${p.max}", AirType.bodyStrong)
                        }
                        Spacer(Modifier.height(8.dp))
                        ProgressBar(p.points.toFloat() / max(1, p.max), p.points == p.max)
                        Spacer(Modifier.height(6.dp))
                        Note(text)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (debt != null) Note("Length counts your sleep against your need; the debt it leaves is on Sleep debt.")
            // round 7 P-122: the page's one source tag is the header's "Worked out on this phone" with its (i)
            night?.let { Note("Bedtime ${slClock(it.start, zone)}, up ${slClock(it.end, zone)}.") }
        }
    })
}

// ---------------------------------------------------------------- `debt` Sleep debt

@Composable
private fun SlDebtScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val today = slToday(s)
    val date = slDateFn()
    val d = s.insight?.debt
    val need = s.sleepNeed
    val info = InfoText(
        what = "The sleep you owe over the last 14 nights.",
        how = "Each night short of your need adds the minutes it was short; each night over it pays minutes back; it never goes below 0. An early night = an hour more." +
            (d?.let { " Now: ${Fmt.dur(it.owed)} owed over ${it.nights} nights against a need of ${Fmt.dur(it.need)}." } ?: ""),
        from = "Your band's nights; worked out by Air Live on this phone. Your need is kept on this phone.",
        good = "Your need is 8 h until you change it below.",
    )
    DetailScreen("Sleep debt", info) {
        needs("debt", s)?.let { NeedsBlock(it); return@DetailScreen }
        val year = s.insight?.year.orEmpty()
        val nights = year.count { it.night != null && !it.date.isAfter(today) && !it.date.isBefore(today.minusDays(13)) }
        if (d == null) EmptyOrWait(if (s.insight == null) "Reading your band's nights…" else "Needs 3 nights in the last 14 · $nights so far")
        else SlHeader(
            Fmt.dur(d.owed), "", if (d.owed == 0) Tone.GOOD to "None" else if (d.owed > 60) Tone.WATCH to "Watch" else null,
            "owed ${debtWindow(d.nights)} · " + if (d.early == 0) "nothing to clear" else "${d.early} early night${if (d.early == 1) "" else "s"} (an hour more each) clear it",
            "Worked out on this phone", info,
        )

        // F3, SLEEP-05
        Section("Your last 14 nights") {
            var sel by remember { mutableStateOf<Int?>(null) }
            val by = year.associateBy { it.date }
            val dates = (13 downTo 0).map { today.minusDays(it.toLong()) }
            val vals = dates.map { x -> by[x]?.night?.asleep?.let { it / 60.0 } }
            if (vals.none { it != null }) EmptyBlock("Wear your band tonight; your nights show here in the morning.")
            else {
                val short = vals.count { it != null && it * 60 < need }
                val cd = ChartData(
                    ChartKind.BARS, vals, dates.map(date), dayTicks(dates, today), "hours asleep", { Fmt.dur((it * 60).roundToInt()) },
                    "Hours asleep each night, last 14 nights, against your need of ${Fmt.dur(need)}. $short of ${vals.count { it != null }} nights under it.",
                    goal = need / 60.0, goalLabel = "Your need ${Fmt.dur(need)}",
                )
                Panel { AirChart(cd, sel, { sel = it }) }
                Spacer(Modifier.height(8.dp))
                Note("One bar a night (the night that ended on that day). Under the line adds to the debt, over it pays it back.")
            }
        }

        Section("Your need") {
            RowGroup {
                Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T("Sleep you need a night", AirType.body)
                        Note("Kept on this phone · 15 minutes a step")
                    }
                    SlStep(Icons.Rounded.Remove, "Need 15 minutes less", need > SleepNeed.MIN) { a.setSleepNeed(SleepNeed.clamp(need - SleepNeed.STEP)) }
                    T(Fmt.dur(need), AirType.bodyStrong, Modifier.padding(horizontal = 8.dp).semantics { contentDescription = "Your need, ${Fmt.dur(need)}" })
                    SlStep(Icons.Rounded.Add, "Need 15 minutes more", need < SleepNeed.MAX) { a.setSleepNeed(SleepNeed.clamp(need + SleepNeed.STEP)) }
                }
            }
            Spacer(Modifier.height(8.dp))
            // 6.0 row 3 (C-60): one range with Settings (SleepNeed), and the default says it is one
            Note("Between 5 h and 11 h. The debt, the sleep score's length and readiness's sleep all count against it.")
            if (!s.sleepNeedSet) Note("8 h is the default until you set yours.")
        }

        RowGroup {
            ListRow("Sleep debt, every day", "Ranges, a year earlier, every year", Icons.Rounded.Schedule, chevron = true) { nav.open("number:debt") }
        }
        // 4.9 P7 your real sleep need, from nights with no alarm and no debt
        RealNeedSection(s)
        // 4.3 H15: the smart wake window
        if (!s.past) WakeWindowSection(s)
        // 4.9 P16 wake missions, P18 wake proof from the wrist (the wake window's alarm)
        if (!s.past) WakeMissionSection(s)
        // 4.5 P1: tonight's sleep opportunity from the phone's next alarm
        if (!s.past) SleepOpportunitySection(s)
    }
}

/** A round − / + step button (48 target, 1 outline ring); at its limit it says so instead of greying out. */
@Composable
private fun SlStep(icon: ImageVector, label: String, can: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(enabled = can, role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = if (can) label else "$label: at the limit" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.dp).border(1.dp, air.outline, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = if (can) air.accent else air.text2)
        }
    }
}

// ---------------------------------------------------------------- `rhythm` Sleep rhythm

@Composable
private fun SlRhythmScreen(s: UiState) {
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val date = slDateFn()
    val r = s.insight?.rhythm
    fun noon(m: Int) = Fmt.clock(((m + 720) % 1440 + 1440) % 1440)
    val info = InfoText(
        what = "How regular your bed and wake times are over the last 30 nights.",
        how = "The spread is the standard deviation of your bedtimes (and of your wake times); weekends are Friday and Saturday nights against the rest." +
            (r?.let { " Now: bedtime ${noon(it.bedMed)} ±${it.bedSd} min, wake ${noon(it.wakeMed)} ±${it.wakeSd} min over ${it.nights.size} nights." } ?: ""),
        from = "Your band's nights; worked out by Air Live on this phone.",
        good = "Up to ±30 min is very regular, up to ±60 min fairly regular.",
    )
    DetailScreen("Sleep rhythm", info) {
        needs("rhythm", s)?.let { NeedsBlock(it); return@DetailScreen }
        val year = s.insight?.year.orEmpty()
        val nights = year.count { it.night != null && !it.date.isAfter(today) && !it.date.isBefore(today.minusDays(29)) }
        if (r == null) EmptyOrWait(if (s.insight == null) "Reading your band's nights…" else "Needs 5 nights in the last 30 · $nights so far")
        else {
            SlHeader("±${r.bedSd}", "min", slRhythmPill(r), "how much your bedtime moves over ${r.nights.size} nights", "Worked out on this phone", info)

            // F4, SLEEP-10, SLEEP-11
            Section("Bed and wake times, 30 nights") {
                var sel by remember { mutableStateOf<Int?>(null) }
                val by = year.associateBy { it.date }
                val dates = (29 downTo 0).map { today.minusDays(it.toLong()) }
                val bed = dates.map { d -> by[d]?.night?.let { Insights.wrapDiff(Insights.bedMin(it, zone) - r.bedMed).toDouble() } }
                val wake = dates.map { d -> by[d]?.night?.let { Insights.wrapDiff(Insights.bedMin(it, zone) + it.inBed - r.wakeMed).toDouble() } }
                val cd = ChartData(
                    ChartKind.LINE, bed, dates.map(date), dayTicks(dates, today), "minutes from your usual", { Fmt.change(it, 0, "min") },
                    "Bedtime and wake time against your usual, last 30 nights. Usual bedtime ${noon(r.bedMed)}, wake time ${noon(r.wakeMed)}. Bedtime spread plus or minus ${r.bedSd} minutes.",
                    prev = wake,
                )
                Panel {
                    AirChart(cd, sel, { sel = it })
                    Spacer(Modifier.height(8.dp))
                    Legend(listOf(air.series to "Bedtime", air.seriesPrev to "Wake time"), dashedLast = true)
                }
                Spacer(Modifier.height(8.dp))
                Note("0 = your usual; above it = later than usual, below = earlier. A gap is a night without the band.")
                Spacer(Modifier.height(12.dp))
                ValueRows(listOfNotNull(
                    Triple("Usual bedtime", "the middle of the 30 nights before your newest", noon(r.bedMed)),
                    Triple("Usual wake time", null, noon(r.wakeMed)),
                    Triple("Bedtime spread", r.label.lowercase().replaceFirstChar { it.uppercase() }, "±${r.bedSd} min"),
                    Triple("Wake time spread", null, "±${r.wakeSd} min"),
                    r.shift?.let { Triple("Weekends", "middle of the night on Friday and Saturday nights", if (it == 0) "the same" else "${abs(it)} min ${if (it > 0) "later" else "earlier"}") },
                    r.type?.let { Triple("By your weekend sleep", null, it.replaceFirstChar { c -> c.uppercase() }) },
                ))
            }
        }

        // PLACES-23
        val sun = s.trail.sun.sortedBy { it.date }.takeLast(14)
        val pairs = s.trail.sun.filter { it.sleep != null }
        val med = Stats.median(pairs.map { it.outdoor.toDouble() })
        val bright = med?.let { m -> pairs.filter { it.outdoor >= m && it.outdoor > 0 } }.orEmpty()
        val dim = med?.let { m -> pairs.filter { !(it.outdoor >= m && it.outdoor > 0) } }.orEmpty()
        val sunInfo = InfoText(
            what = "Your minutes outdoors in daylight against the next night's sleep.",
            how = "Daylight minutes = time on foot or by bike between sunrise and sunset, from your day's trail. The days are split at their middle value; each side's next nights are averaged." +
                (if (bright.size >= 3 && dim.size >= 3) " Now: ${Fmt.dur(bright.mapNotNull { it.sleep }.average().roundToInt())} after brighter days, ${Fmt.dur(dim.mapNotNull { it.sleep }.average().roundToInt())} after dimmer ones." else ""),
            from = "Your place (kept on this phone) and your band's nights; worked out by Air Live.",
            good = "A link, not a cause.",
        )
        Section("Daylight and your sleep", sunInfo) {
            if (sun.isEmpty()) EmptyBlock("Shows once Air Live keeps your day's trail (WORKOUTS > Trails).")
            else {
                var sel by remember { mutableStateOf<Int?>(null) }
                val dates = sun.map { it.date }
                val cd = ChartData(
                    ChartKind.BARS, sun.map { it.outdoor.toDouble() }, dates.map(date), dayTicks(dates, today), "minutes outdoors in daylight", { Fmt.dur(it.roundToInt()) },
                    "Minutes outdoors in daylight, last ${sun.size} days. Today ${Fmt.dur(sun.last().outdoor)}.",
                )
                Panel { AirChart(cd, sel, { sel = it }) }
                Spacer(Modifier.height(8.dp))
                T(
                    if (med != null && bright.size >= 3 && dim.size >= 3)
                        "After days with ${Fmt.dur(med.roundToInt())} or more outdoors: ${Fmt.dur(bright.mapNotNull { it.sleep }.average().roundToInt())} asleep; after less: ${Fmt.dur(dim.mapNotNull { it.sleep }.average().roundToInt())} (${bright.size} and ${dim.size} nights)."
                    else "The link to your sleep shows once 3 brighter and 3 dimmer days each have a night after them · ${pairs.size} days so far.",
                    AirType.body,
                )
                Note("Worked out on this phone (i). A link, not a cause.")
            }
        }
        // 4.7 P8: the worst night of the week
        WorstNightSection(s)
        // 4.9 P5 what a late night steals, P11 sleep by place, P9 jet-lag plan before a trip
        HabitsRhythmSections(s)
    }
}

// ---------------------------------------------------------------- `helps` What helps your sleep

@Composable
private fun SlHelpsScreen(s: UiState) {
    val h = s.insight?.helps
    val cost = s.insight?.cost
    val info = InfoText(
        what = "What the day before went with: your deep sleep and your heart rate variability the next morning.",
        how = "Each night of the last 60 days is set against what the day before held (steps, a workout, late activity, bedtime, and what you logged: coffee after 15:00, alcohol, a late meal, a nap). " +
            "The phone's day counts too: screen time under your middle day (with Usage access), daylight before noon (the light sensor saw 1,000 lux or more for ${Insights.DAYLIGHT_MIN} minutes; it samples only while the screen is on and Phone at night's light switch is on, and a morning with under ${Insights.LIGHT_SAMPLED_MIN} minutes sampled is not known), a rainy day and a day hotter than your middle top temperature (from the weather Places keeps). A day without the reading is left out of that link, never counted as a no. " +
            "Nights tagged sick, injured, travel, festival or band off, and nights after a tagged day, are left out. " +
            "A link is tested only with 5 or more nights on each side: a Welch t-test of the nights after a yes day against the nights after a no day. Then the Benjamini-Hochberg correction runs over every link tested, at 1 false find in 10, and only the links that pass are shown." +
            (h?.let { " Now: ${it.nights} nights, ${it.tested} links tested, ${it.links.size} passed" + (if (it.tagged > 0) "; ${it.tagged} tagged left out." else ".") } ?: ""),
        from = "Your band's nights and days, your quick log, and the phone's screen time, light sensor and weather where they are on; worked out by Air Live on this phone.",
        good = "A link, not a cause: it shows what went with better nights for you. Testing many habits at once makes a few look linked by luck alone; the correction keeps those out.",
    )
    DetailScreen("What helps your sleep", info) {
        needs("helps", s)?.let { NeedsBlock(it); return@DetailScreen }
        // 4.6 N11: how many links were tested and how many passed the chance-link correction
        ChanceGuardNote(s)
        // F10, SLEEP-14
        Section("What helps") {
            val links = h?.links.orEmpty().sortedByDescending { (it.yes - it.no) / max(1.0, abs(it.no)) }
            if (links.isEmpty()) EmptyOrWait(
                if (s.insight == null) "Reading your band's nights…"
                else if ((h?.tested ?: 0) > 0) "No link passed the chance check yet. More nights make a real link stand out."
                else "A link shows once it has 5 nights on each side · ${h?.nights ?: 0} nights so far.",
            )
            else {
                RowGroup {
                    links.forEachIndexed { i, l ->
                        if (i > 0) Divider()
                        val what = if (l.outcome == "deep sleep") "Deep sleep" else "Heart rate variability next morning"
                        ListRow(
                            slFactorTitle(l.factor),
                            "$what: ${Fmt.num(l.yes)} against ${Fmt.num(l.no)} ${l.unit} without · ${l.nYes} and ${l.nNo} nights · ${Chance.pWords(l.p)}",
                            value = slLinkChange(l),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                // 5.2 W2: the tagged nights left out, counted
                val left = h?.tagged?.takeIf { it > 0 }?.let { "; $it tagged ${if (it == 1) "night" else "nights"} left out" } ?: ""
                Note("From ${h?.nights ?: 0} nights of the last 60 days$left. Worked out on this phone (i). A link, not a cause.")
            }
        }
        // 4.7 N7: the bedtime version of sweet spots
        BedtimeSweetSpot(s)
        // F11
        Section("What a bad night costs") {
            if (cost == null) EmptyOrWait(if (s.insight == null) "Reading your band's nights…" else "Needs 3 short nights and 3 good ones in the last 60 days.")
            else {
                // 6.0 C-112: a difference counts only when it passes the chance check; the others say so
                fun tested(key: String, words: String, change: String): Pair<String, String> =
                    if (key in cost.passed) "$words · ${Chance.pWords(cost.p[key] ?: 1.0)}" to change
                    else "$words · could be chance (${Chance.pWords(cost.p[key] ?: 1.0)})" to "No clear change"
                ValueRows(listOfNotNull(
                    cost.rest?.let { (a, b) -> tested("rest", "${Fmt.bpm(a)} after short nights, ${Fmt.bpm(b)} after good ones", Fmt.change(a - b, 0, "bpm")).let { Triple("Resting heart rate the next day", it.first, it.second) } },
                    cost.steps?.let { (a, b) -> tested("steps", "${Fmt.count(a)} after short nights, ${Fmt.count(b)} after good ones", Fmt.change(a - b, 0, "steps")).let { Triple("Steps the next day", it.first, it.second) } },
                    cost.stress?.let { (a, b) -> tested("stress", "${Fmt.dur(a.roundToInt())} after short nights, ${Fmt.dur(b.roundToInt())} after good ones", Fmt.change(a - b, 0, "min")).let { Triple("Stress minutes the next day", it.first, it.second) } },
                ))
                Spacer(Modifier.height(8.dp))
                Note("Short = an hour or more under your need (${cost.shortN} nights); good = within 15 minutes of it or over (${cost.goodN} nights). Last 60 days, tagged days left out; each difference is tested (Welch t-test, Benjamini-Hochberg correction), worked out on this phone.")
            }
        }
    }
}

// ---------------------------------------------------------------- `sleepphone` Phone at night

@Composable
private fun SlPhoneScreen(s: UiState) {
    val a = LocalActs.current
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val date = slDateFn()
    val p = s.phone
    val last = slPhoneNight(s, today)
    val shown = p.nights.filter { !it.date.isAfter(today) }.sortedBy { it.date }.takeLast(7)
    // 6.0 C-112: the link is tested on the kept nights (60 days) and said only with 20+ nights and p < 0.05
    val linkN = p.deepNights.size
    val link = PhoneMath.deepLink(p.deepNights)
    val info = InfoText(
        what = "Your phone use around your band's nights: the hour before bed, in bed, and when the screen really went dark.",
        how = "From the phone's screen on and off times (usage access) set against your band's sleep. Lights out = the end of the last screen use in the first 3 hours of the night. " +
            "The link between screen time in the hour before bed and deep sleep is a correlation over the nights of the last 60 days (each kept here, as the phone holds about a week of screen use), tested from ${PhoneMath.LINK_NIGHTS} nights and said only when chance alone would give it under 1 time in 20." +
            (last?.let { " Last night: ${it.hourBefore} min in the hour before, ${it.inBed} min in bed." } ?: ""),
        from = "This phone's screen use (never what you do inside apps) and your band's nights; worked out by Air Live.",
        good = "The bedroom check measures light and loudness only; no sound is kept.",
    )
    DetailScreen("Phone at night", info) {
        val miss = needs("sleepphone", s)
        if (miss != null) NeedsBlock(miss)
        else if (last != null) SlHeader(
            "${last.inBed}", "min", null,
            "on the phone in bed · ${Fmt.weekday(last.date.minusDays(1))} night" + (last.lightsOut?.let { " · lights out ${slClock(it, zone)}" } ?: ""),
            "From this phone and your band", info,
        )

        // E1, E2, PHONE-07, PHONE-08
        if (miss == null) Section("Screen time against sleep, 7 nights") {
            if (shown.isEmpty()) EmptyBlock("Shows the morning after a night with usage access on.")
            else {
                var sel by remember { mutableStateOf<Int?>(null) }
                val eves = shown.map { it.date.minusDays(1) }
                val cd = ChartData(
                    ChartKind.BARS, shown.map { it.hourBefore.toDouble() }, eves.map { "${date(it)}, night" }, dayTicks(eves, today), "minutes on the phone, hour before bed",
                    { Fmt.dur(it.roundToInt()) },
                    "Minutes on the phone in the hour before bed, last ${shown.size} nights. Most ${Fmt.dur(shown.maxOf { it.hourBefore })}.",
                )
                Panel { AirChart(cd, sel, { sel = it }) }
                Spacer(Modifier.height(12.dp))
                RowGroup {
                    shown.reversed().forEachIndexed { i, n ->
                        if (i > 0) Divider()
                        ListRow(
                            "${Fmt.weekday(n.date.minusDays(1))} night",
                            listOfNotNull(
                                n.lightsOut?.let { "lights out ${slClock(it, zone)}" },
                                "band's sleep ${slClock(n.bedStart, zone)}",
                                n.deep?.let { "deep ${Fmt.dur(it)}" },
                            ).joinToString(" · "),
                            value = "${Fmt.dur(n.inBed)} on the phone in bed", // round 5 C-121: phone minutes, not time in bed
                        )
                    }
                }
                T(
                    when {
                        link == null -> "The link between screen time before bed and deep sleep is tested from ${PhoneMath.LINK_NIGHTS} nights · $linkN so far."
                        link.second < 0.05 && link.first < 0 -> "More screen time in the hour before bed went with less deep sleep ($linkN nights, ${Chance.pWords(link.second)})."
                        link.second < 0.05 -> "More screen time in the hour before bed went with more deep sleep ($linkN nights, ${Chance.pWords(link.second)})."
                        else -> "No clear link yet between screen time before bed and deep sleep ($linkN nights, ${Chance.pWords(link.second)})."
                    },
                    AirType.body,
                )
                Spacer(Modifier.height(8.dp))
                Note("Lights out comes from the phone, sleep from the band. Worked out on this phone (i).")
            }
        }

        // 4.9 T11 screen in the dark
        ScreenDarkSection(s)

        // E9
        Section("Bedroom check") {
            val mic = needs("sleepphone.bedroom", s)
            if (mic != null) NeedsBlock(mic)
            else if (!s.past) RowGroup {
                SwitchRow("Bedroom check", "Light and loudness through the night while the phone charges; stops at 10:00", p.bedroom) { a.phone(PhoneCmd.Bedroom(it)) }
            }
            Spacer(Modifier.height(16.dp))
            if (s.past) Note("The bedroom check keeps the latest night only: it shows on today's Sleep page.")
            else if (p.bedLog.size >= 4) SlBedroom(p.bedLog, zone)
            else Note("Start it at bedtime with the phone on charge (Android does not let the microphone start by itself). The night shows here in the morning.")
        }
    }
}

/** Last night's bedroom: loudness and light in 10-minute steps. */
@Composable
private fun SlBedroom(log: List<BedLog>, zone: ZoneId) {
    val t0 = log.minOf { it.t } / 600_000L * 600_000L
    val n = ((log.maxOf { it.t } - t0) / 600_000L + 1).toInt().coerceIn(1, 24 * 6)
    val db = Array(n) { ArrayList<Float>() }
    val lux = Array(n) { ArrayList<Float>() }
    for (b in log) {
        val i = ((b.t - t0) / 600_000L).toInt()
        if (i !in 0 until n) continue
        b.db?.let { db[i] += it }
        b.lux?.let { lux[i] += it }
    }
    val times = (0 until n).map { Instant.ofEpochMilli(t0 + it * 600_000L).atZone(zone) }
    val labels = times.map { Fmt.clock(it.toLocalTime()) }
    val ticks = times.indices.filter { times[it].minute == 0 && times[it].hour % 2 == 0 }.map { it to Fmt.clock(times[it].hour * 60) }
    val dbV = db.map { l -> l.takeIf { it.isNotEmpty() }?.average() }
    val luxV = lux.map { l -> l.takeIf { it.isNotEmpty() }?.max()?.toDouble() }
    var s1 by remember { mutableStateOf<Int?>(null) }
    var s2 by remember { mutableStateOf<Int?>(null) }
    T("Loudness", AirType.titleS)
    Spacer(Modifier.height(8.dp))
    Panel {
        AirChart(ChartData(ChartKind.LINE, dbV, labels, ticks, "dB (rough)", { "${it.roundToInt()} dB" },
            "Bedroom loudness, ${labels.first()} to ${labels.last()}, in 10-minute steps. Loudest ${dbV.filterNotNull().maxOrNull()?.roundToInt() ?: 0} decibels."), s1, { s1 = it })
    }
    Spacer(Modifier.height(16.dp))
    T("Light", AirType.titleS)
    Spacer(Modifier.height(8.dp))
    Panel {
        AirChart(ChartData(ChartKind.LINE, luxV, labels, ticks, "lux", { "${it.roundToInt()} lux" },
            "Bedroom light, ${labels.first()} to ${labels.last()}, the brightest of each 10 minutes. Brightest ${luxV.filterNotNull().maxOrNull()?.roundToInt() ?: 0} lux."), s2, { s2 = it })
    }
    Spacer(Modifier.height(8.dp))
    Note("Loudness from the microphone, not calibrated (against the phone's full scale); never recorded. Light from the phone's light sensor. A spike just before you woke is the likely cause.")
}

/**
 * Round 6 C-127: what a night's dip is measured against, named: the waking average of the day before the night's lived date
 * (Insights.dipDay: a 05:00 bedtime is measured against the day before it, never the morning the user slept through), or that
 * day's band average when its minutes are not kept.
 */
internal fun dipAgainst(c: NightCurve): String {
    val on = c.avgOn?.let { " on ${Fmt.weekday(it)} ${Fmt.dayMonth(it)}" } ?: " the day before"
    return if (c.avgWhole) "your band's average heart rate$on" else "your waking average$on (08:00 to 22:00, until you went to bed)"
}
