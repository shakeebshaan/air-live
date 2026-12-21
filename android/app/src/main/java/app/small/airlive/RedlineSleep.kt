package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 6.0 REDLINE SLEEP, their model page (the user's 17 Dec screenshot; 6.0-focus.md rules 1-6, P-35): the header names the
 * night and its time in bed; three numbers (the sleep score, bedtime and wake time against ONE usual: the 30 nights
 * before, C-62); ONE chart of the last 7 nights against the need, last night's bar spelled out as asleep of in bed; two
 * cards that each answer one question (sleep debt, how much the bedtime moves, each with its window named); then the
 * deeper pages. The 5.2 giant numeral and stage bar moved to Last night in detail (stages live there).
 */

/** "Sat night 23:10 to Sun 07:05". */
private fun rlSpan(n: Sleep, zone: ZoneId): String = slSpan(n, zone) // round 5 C-98: one span for the tab and Last night

/** Minutes after noon as a clock time (F4's bedtimes are kept that way so a night does not wrap at midnight). */
private fun noonClock(m: Int): String = Fmt.clock(Math.floorMod(m + 720, 1440))

/** "15 min earlier" / "on time" for a time [d] minutes from your usual (the short way round, C-62). */
internal fun vsUsualTime(d: Int): String = when {
    abs(d) < 5 -> "on time"
    d < 0 -> "${rlDur(-d)} earlier"
    else -> "${rlDur(d)} later"
}

/** 6.0 P-35: a spread in plain words, rounded: under an hour to 5 min ("35 min"), above to the quarter hour ("2h", "1h 30m"). */
internal fun aboutDur(m: Int): String = if (m < 60) "${((m + 2) / 5) * 5} min" else rlDur(((m + 7) / 15) * 15)

/** 6.0 P-33: the sleep score in a word (the score is ours: length against the need weighs most). */
internal fun sleepScoreWord(score: Int): String = when {
    score >= 85 -> "very good"
    score >= 70 -> "good"
    score >= 50 -> "fair"
    else -> "poor"
}

/**
 * Round 4 P-65: the sleep score's verdict on SLEEP, the score page's own: "normal for you (82–89)" / "4 above your usual
 * (82–89)" against the stored scores of the 30 nights before [date] (SeriesData.usualOn, 7 scored nights at least);
 * with fewer, the score's word and whose score it is ("very good · Air Live's own"), never a made-up range.
 */
internal fun sleepScoreVerdict(score: Int, scores: Map<LocalDate, Double>, date: LocalDate): String =
    SeriesData.usualOn(Metrics.byKey.getValue("sleepScore"), scores, date)?.let { Fmt.vsUsual(score.toDouble(), it.first, it.second) }
        ?: "${sleepScoreWord(score)} · Air Live's own"

/** 6.0 P-35: last night's bar in words: "7h 26m asleep of 7h 44m in bed" (a night without stages: all of it in bed). */
internal fun asleepOfInBed(sl: Sleep): String =
    if (!sl.staged && sl.asleep < sl.inBed) "${rlDur(sl.asleep)} asleep of ${rlDur(sl.inBed)} in bed · the ${rlDur(sl.inBed - sl.asleep)} between its parts awake (no stages from the band)"
    else if (!sl.staged) "${rlDur(sl.inBed)} in bed · the band sent no stages, so all of it counts as asleep"
    else "${rlDur(sl.asleep)} asleep of ${rlDur(sl.inBed)} in bed"

/** 6.0 C-73: the debt's window in words, with the real count: "over the last 14 nights" / "over 9 nights in the last 14 days". */
internal fun debtWindow(nights: Int): String = if (nights >= 14) "over the last 14 nights" else "over $nights nights in the last 14 days"

@Composable
internal fun RlSleepTab(s: UiState) {
    val zone = LocalClock.current.zone
    val n = slNight(s, slToday(s), zone)
    val bar = when {
        needs("night", s) != null -> "Your nights come through Health Connect"
        n == null -> if (s.past) heartDate(heartToday(s)) else "No night yet"
        // rule 2: the exact window the numbers cover, and what it is (time in bed, not asleep)
        else -> rlSpan(n.sleep, zone) + " · " + rlDur(n.sleep.inBed) + " in bed"
    }
    TabScreen(3, s, "", null, bar = bar) { RlSleep(s) }
}

@Composable
private fun RlSleep(s: UiState) {
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val n = slNight(s, today, zone)
    val need = needs("night", s)
    RlNightBoard(s, n, need, zone)
    if (need == null && n != null) {
        RlSevenNights(s, n)
        RlDebtRhythm(s)
    }
    // P-38 / P-48: under a needs or empty state the rows carry no numbers
    RlSleepRows(s, today, n, quiet = need != null || n == null)
}

// ---------------------------------------------------------------- the three numbers: score, bedtime, wake

/** Round 6 C-53b: the last read answered, but not for sleep. */
internal fun sleepUnread(s: UiState): Boolean = s.hcPartial?.kinds?.contains(Kind.SLEEP) == true

@Composable
private fun RlNightBoard(s: UiState, n: SlNight?, need: Perm?, zone: ZoneId) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val held = !s.past && HcFresh.day(s, slToday(s), zone)?.sleepHeld == true
    Column(Modifier.fillMaxWidth().slamIn(0)) {
        when {
            need != null -> { PitNotice("Off", PermNeeds.line(need) + " to see your sleep.", CardAction("Turn on") { a.setup(SetupCmd.TurnOn(need)) }); return@Column }
            // 6.0 C-69: every error has a next step: Try again (reads again, then works everything out again)
            // 6.0 C-53b: a failed read is never blamed on the band, kept nights or not: it says so, with Try again
            n == null && s.hcError != null && (s.insight == null || !s.past) -> { PitNotice("No data", "Couldn't read Health Connect. Your nights show here once it reads again.", CardAction("Try again") { a.refreshHistory() }); return@Column }
            // round 6 C-53b: a read that answered for everything but sleep (hcPartial) has Try again too, as MOVE's steps;
            // round 7 C-173: it says what retries (a read that answered is READY: Engine reads again each minute on screen)
            n == null && !s.past && sleepUnread(s) -> { PitNotice("Sleep not read", "Health Connect didn't answer for your sleep. Air Live asks again each minute while it is open, or tap Try again.", CardAction("Try again") { a.refreshHistory() }); return@Column }
            n == null && s.insight == null && s.insErr != null -> { PitNotice("Couldn't work it out", RlErr.INSIGHTS, CardAction("Try again") { a.refreshHistory() }); return@Column }
            // 6.0 C-53b / C-68: during the first read of the day it says Reading, not "not synced yet"
            n == null && !s.past && s.day == null && s.insight == null -> { PitNotice("Reading", "Reading your band's nights.", null); return@Column }
            // round 5 P-79: a finished read with no night kept at all (a new band, the first day) says what to do, in
            // MOVE's form, never "Reading" or "not synced" for ever
            n == null && !s.past && s.insight?.year?.none { it.night != null } == true && s.history?.sleeps.isNullOrEmpty() && s.day?.sleepMin == null ->
                { PitNotice("No nights yet", "Wear your band tonight: your sleep shows here the morning after it syncs.", null); return@Column }
            // round 5 C-121: a short sleep held back until the user is up says so, never "not synced"
            n == null && !s.past && held -> { PitNotice(LastNight.HELD, LastNight.HELD_WAIT, null); return@Column }
            n == null -> { PitNotice(if (s.insight == null) "Reading" else LastNight.NOT_SYNCED, if (s.insight == null) "Reading your band's nights." else if (s.past) LastNight.NONE_THAT_DAY else LastNight.TODAY_WAIT, null); return@Column }
        }
        val sl = n!!.sleep
        // C-61: before last night syncs, the night shown is named as its own night, never as last night
        if (n.older) {
            // round 5 C-53b: a failed or partial read says so, with Try again, never only "not synced yet"
            if ((s.hcError != null || sleepUnread(s)) && !s.past) {
                PitNotice("Couldn't read", (if (s.hcError != null) "Couldn't read Health Connect" else "Health Connect didn't answer for your sleep") +
                    ", so last night may be missing. ${LastNight.showing(n, held, zone)}", CardAction("Try again") { a.refreshHistory() })
                Spacer(Modifier.height(8.dp))
            } else {
                T(LastNight.showing(n, held, zone), AirType.label, color = Rl.YELLOW, maxLines = 4)
                Spacer(Modifier.height(8.dp))
            }
        }
        val sc = s.insight?.sleepScore?.takeIf { it.date == n.date }
        // round 4 P-65: ONE verdict with the score page: against their usual, the stored scores of the 30 nights before
        // (the page's own helper), only with 7 or more scored nights; else the score's word, and no range line
        val scWord = sc?.let { sleepScoreVerdict(it.score, s.sleepScores, n.date) }
        // C-62: ONE usual, the 30 nights before this night (the score's REGULAR part reads the same)
        val usual = Insights.usualNight(s.insight?.year.orEmpty(), n.date, zone, s.out.tags.tags.keys)
        val bed = Insights.bedMin(sl, zone)
        val wake = bed + sl.inBed
        // round 4 C-98: the usual needs 3 nights BEFORE this one: said with the count so far
        val noUsual = "usual after 3 earlier nights · ${Insights.usualNights(s.insight?.year.orEmpty(), n.date, s.out.tags.tags.keys).size} so far"
        val bedSub = usual?.let { "usual ${noonClock(it.first)} · ${vsUsualTime(Insights.wrapDiff(bed - it.first))}" } ?: noUsual
        val wakeSub = usual?.let { "usual ${noonClock(it.second)} · ${vsUsualTime(Insights.wrapDiff(wake - it.second))}" } ?: noUsual
        val talk = (if (n.older) LastNight.showing(n, zone = zone) + ". " else "") + rlSpan(sl, zone) + ", " + asleepOfInBed(sl) + "." +
            (sc?.let { " Air Live sleep score ${it.score} of 100, $scWord, worked out on this phone." } ?: "") +
            " Bedtime ${slClock(sl.start, zone)}, $bedSub. Wake ${slClock(sl.end, zone)}, $wakeSub. Opens Last night."
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open Last night") { nav.open("night") }.clearAndSetSemantics { contentDescription = talk }) {
            RlReadouts(
                listOf(
                    // P-33 / C-57: the score's meaning in a word and whose it is; with no score yet the slot shows the night's length (P-48: no empty slot)
                    if (sc != null) { m -> Readout("Sleep score", "${sc.score}", m, color = Rl.YELLOW, sub = "of 100 · $scWord") }
                    else if (sl.staged) { m -> Readout("Asleep", rlDur(sl.asleep), m, sub = "of ${rlDur(sl.inBed)} in bed") }
                    else { m -> Readout("In bed", rlDur(sl.inBed), m, sub = if (sl.asleep < sl.inBed) "${rlDur(sl.inBed - sl.asleep)} awake between its parts · no stages from the band" else "no stages from the band") },
                    { m -> Readout("Bedtime", slClock(sl.start, zone), m, sub = bedSub) },
                    { m -> Readout("Wake", slClock(sl.end, zone), m, sub = wakeSub) },
                ),
            )
        }
    }
}

// ---------------------------------------------------------------- 7 NIGHTS against your need

@Composable
private fun RlSevenNights(s: UiState, n: SlNight) {
    val nav = LocalNav.current
    val by = s.insight?.year.orEmpty().associateBy { it.date }
    val days = (6 downTo 0).map { n.date.minusDays(it.toLong()) }
    val vals = days.map { d -> if (d == n.date) n.sleep.asleep else by[d]?.night?.asleep }
    val have = vals.filterNotNull()
    val avg = have.average().roundToInt()
    val need = s.sleepNeed
    val met = have.count { it >= need }
    val best = days.indices.filter { vals[it] != null }.maxByOrNull { vals[it]!! }?.takeIf { have.size >= 2 }
    // round 4 C-98: a past day's night is named, never "last night"
    val who = if (n.older || s.past) LastNight.name(n, LocalClock.current.zone) else "Last night"
    val line = "$who: ${asleepOfInBed(n.sleep)}"
    val talk = "7 nights: " + days.indices.joinToString(", ") { i -> Fmt.weekday(days[i]) + " " + (vals[i]?.let { Fmt.dur(it) } ?: "no night") } +
        ". Average ${Fmt.dur(avg)} asleep, your need met on $met of ${have.size}. $line. Opens Sleep history."
    RlBlock(talk.replace(' ', ' '), { nav.open("number:sleep") }, Modifier.slamIn(90)) {
        // rule 4: the summary in the header, of the nights it really has
        RlTitle("7 nights", "average ${rlDur(avg)} asleep · need met $met of ${have.size}")
        Spacer(Modifier.height(10.dp))
        LapBoard(
            days.indices.map { i -> Lap(Fmt.weekday(days[i]), vals[i]?.toDouble(), vals[i]?.let { rlDurShort(it) }, now = days[i] == n.date, best = i == best) },
            need.toDouble(), SleepNeed.target(s, rlDur(need)),
        )
        // P-35: the highlighted bar is time asleep; the header's window is time in bed: both said, so the numbers add up
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(14.dp, 12.dp)) { drawPath(lean(0f, 0f, size.width * 0.8f, size.height, 0.25f), Rl.YELLOW) }
            Spacer(Modifier.width(10.dp))
            T(line, AirType.secondary, color = air.text, maxLines = 3)
        }
    }
}

// ---------------------------------------------------------------- the two questions: SLEEP DEBT and BEDTIME MOVES

@Composable
private fun RlDebtRhythm(s: UiState) {
    val ins = s.insight ?: return
    val d = ins.debt
    val r = ins.rhythm
    val asks = listOfNotNull(
        d?.let {
            val v = if (it.owed == 0) "None" else rlDur(it.owed)
            // C-73: the real count of nights; C-60: the need it counts against
            val l = (if (it.owed == 0) "nothing owed " else "short of " + (if (s.sleepNeedSet) "your ${rlDur(s.sleepNeed)} need" else "the ${rlDur(s.sleepNeed)} default need") + ", ") + debtWindow(it.nights)
            RlAsk(
                // round 4 C-57: "worked out" on the screen too, not only in TalkBack
                "How much sleep do you owe?", "Sleep debt", v, "$l · worked out", "debt",
                "Sleep debt ${if (it.owed == 0) "none" else Fmt.dur(it.owed)}, $l, against ${SleepNeed.words(s)}, worked out on this phone. Opens Sleep debt.",
                if (it.owed > 60) Rl.YELLOW else null,
            )
        },
        r?.let {
            // P-35: "±121 min" in plain words; the window named (C-73: the real count)
            // round 4 C-98: the spread as the rhythm page gives it (31 min is not "30")
            val l = "Swings ${rlDur(it.bedSd)} either way, night to night · ${it.label.lowercase()}, ${it.nights.size} nights"
            RlAsk(
                "How regular is your bedtime?", "Bedtime moves", "±" + rlDur(it.bedSd), "$l · worked out", "rhythm",
                "Bedtime moves plus or minus ${it.bedSd} minutes: your bedtime $l. Worked out on this phone. Opens Sleep rhythm.",
                if (it.bedSd > 60) Rl.YELLOW else null,
            )
        },
    )
    RlAsks(asks)
    // no wall of empty tiles: what is not worked out yet, in one row (C-73: worked out, not measured)
    val missing = listOfNotNull(
        ("Sleep debt" to "debt").takeIf { d == null },
        ("Bedtime moves" to "rhythm").takeIf { r == null },
    )
    if (missing.isNotEmpty()) NotYetRow(missing, "not worked out yet")
}

/** One row naming the numbers without a value yet, each opening its screen (never a wall of empty tiles). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotYetRow(items: List<Pair<String, String>>, label: String = "not measured yet") {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth().clip(RlShape.card).background(air.surface).padding(horizontal = 16.dp, vertical = 12.dp)) {
        T("${items.size} $label", AirType.label, color = air.text2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items.forEach { (title, id) ->
                Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { nav.open(id) }.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    T(title, AirType.body, color = air.text)
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = air.text2)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- the deeper pages, one subject each

@Composable
private fun RlSleepRows(s: UiState, today: LocalDate, n: SlNight?, quiet: Boolean) {
    val zone = LocalClock.current.zone
    // C-73: the score row only with the shown night's own score, and its real number of parts
    val sc = n?.let { night -> s.insight?.sleepScore?.takeIf { it.date == night.date } }.takeIf { !quiet }
    val ph = if (quiet) null else slPhoneNight(s, today)
    RlDeeper(
        listOf(
            RlDeep(if (s.past) "That night in detail" else "Last night in detail", /* round 5 P-84 */ "Stages, night heart, vitals and naps", Icons.Rounded.Bedtime, "night"),
            RlDeep("Air Live sleep score", sc?.let { "${it.score} of 100 and its ${it.parts.size} parts" } ?: "What the score is made of", Icons.Rounded.Bedtime, "score"),
            RlDeep("Sleep debt and need", "What you owe and the need it counts against", Icons.Rounded.Bedtime, "debt"),
            // 6.0 C-73: the rhythm's real count of nights, as its card says it
            RlDeep("Rhythm", s.insight?.rhythm?.let { r -> "${r.nights.size} night${if (r.nights.size == 1) "" else "s"} of bed and wake times" } ?: "Your bed and wake times", Icons.Rounded.Bedtime, "rhythm"),
            // round 4 P-59: Body clock (the heart's daily low and peak) sits with the bed and wake times
            RlDeep("Body clock", "When your heart rests and peaks across the day", Icons.Rounded.Schedule, "clock"),
            RlDeep("What helps your sleep", "The days that go with your better nights", Icons.AutoMirrored.Rounded.TrendingUp, "helps"),
            RlDeep(
                "Phone at night", ph?.let { "${it.inBed} min on the phone in bed" + (it.lightsOut?.let { lo -> " · lights out ${slClock(lo, zone)}" } ?: "") } ?: "Phone use in bed, with usage access",
                Icons.Rounded.PhoneAndroid, "sleepphone",
            ),
            // 6.0 row 4 page map: Tonight and the Jet-lag plan belong to SLEEP
            RlDeep("Tonight", "Lights out for your alarm, and tonight's data check", Icons.Rounded.Alarm, Daily.ROUTE + "tonight"),
            RlDeep("Jet-lag plan", "Move your sleep before a trip", Icons.Rounded.Flight, X49.ROUTE + "habits/trip"),
        ),
    )
}
