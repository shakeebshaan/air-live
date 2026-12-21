package app.small.airlive

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.14b fork B screens: the Games card on Today, the Games place (Settings > Games, "x414b:games": every game with
 * its personal best or current run), and the day games' own screens: X1 carb-burn raids ("x414b:raid"), X2 fasted zone quest
 * ("x414b:quest"), X9 move bingo ("x414b:bingo", a 3 x 3 checklist grid) and X10 daily target ("x414b:boss", a target bar
 * against your usual day). CLEAR look and the PRO LOOK words: hours, minutes, lines, runs and personal bests; never a tally,
 * levels or monsters. Motion: the target bar fills with the CLEAR tokens and is still in renders and with animations off.
 */

private const val GR = X414b.ROUTE

private fun plural(n: Int, one: String, many: String = one + "s"): String = "$n ${if (n == 1) one else many}"
private fun andList(xs: List<String>): String = if (xs.size < 2) xs.joinToString("") else xs.dropLast(1).joinToString(", ") + " and " + xs.last()
private fun clockOf(ms: Long): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime())
private fun weekdayName(d: java.time.LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK)

/** A game screen asks the part for a fresh look when it opens. */
@Composable
private fun RefreshOnOpen() {
    val a = LocalActs.current
    LaunchedEffect(Unit) { a.out(OutCmd.DayGames(DayGamesCmd.Refresh)) }
}

/** A big value over its words (never squeezed beside it). */
@Composable
private fun BigValue(value: String, words: String, modifier: Modifier = Modifier) {
    Column(modifier.clearAndSetSemantics { contentDescription = "$value $words" }) {
        T(value, AirType.numL)
        T(words, AirType.body, color = air.text2)
    }
}

/** Two big values side by side; stacked at large text. */
@Composable
private fun DgTwo(a: Pair<String, String>, b: Pair<String, String>?) {
    if (b == null || LocalDensity.current.fontScale > 1.3f) {
        BigValue(a.first, a.second)
        if (b != null) { Spacer(Modifier.height(12.dp)); BigValue(b.first, b.second) }
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        BigValue(a.first, a.second, Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        BigValue(b.first, b.second, Modifier.weight(1f))
    }
}

/** A child centred at [f] of the width, kept inside the edges. */
@Composable
private fun AtFrac(f: Float, content: @Composable () -> Unit) {
    Layout(content, Modifier.fillMaxWidth()) { ms, cs ->
        val p = ms.first().measure(cs.copy(minWidth = 0))
        val w = cs.maxWidth
        layout(w, p.height) { p.place((f * w - p.width / 2f).roundToInt().coerceIn(0, max(0, w - p.width)), 0) }
    }
}

// ---------------------------------------------------------------- the Today card and the Settings line

/** Today card "games" (after Workout result): today's board in one card and the way into the Games place. */
@Composable
fun GamesTodayCard(s: UiState) {
    val g = s.out.dayGames
    if (!g.ready || g.day == null) return
    val nav = LocalNav.current
    val b = g.boss
    val bd = g.board
    val c = g.card
    val q = g.quest
    val parts = listOfNotNull(
        bd?.let { "${plural(it.raids.size, "effort")} in ${it.filled.size} of ${it.slots.size} waking hours" },
        c?.let { "Move grid ${plural(it.lines, "line")}, ${it.ticked.size} of 9 ticked" },
        q?.takeIf { it.fasting || it.run != null }?.let { qv ->
            val r = qv.run
            when {
                r == null -> "Fasted fat-burn minutes ready"
                qv.done -> "Fasted fat-burn minutes done"
                else -> "Fasted fat-burn minutes ${qv.minutes} of ${r.target} min"
            }
        },
    )
    val shown = b != null && b.shown
    if (!shown && parts.isEmpty()) return
    val u = b?.usual
    val line = parts.joinToString(" · ").ifEmpty { "Daily target only today" }
    SummaryCard(
        Icons.Rounded.Timer, "Games",
        if (shown) "${b!!.today}" else "${bd?.raids?.size ?: 0}",
        if (shown) "of your usual ${Fmt.num(u!!.median)} active min" else "carb-burn hours today",
        status = if (shown && b!!.beaten) Tone.GOOD to (if (b.ahead) "Ahead of usual time" else "Usual beaten") else null,
        line = if (shown) line else listOf(line, if (b == null) "Daily target: needs your heart zones" else "Daily target hidden: " + Usual8.thinWords(b.usual, b.date).replaceFirstChar { it.lowercase() }).joinToString(" · "),
        progress = if (shown) (b!!.today / u!!.median.coerceAtLeast(1.0)).toFloat() else null,
        progressDone = shown && b!!.beaten,
        action = CardAction("All games") { nav.open(GR + "games") },
    ) { nav.open(GR + "boss") }
}

/** The second line of Settings > Games. */
fun gamesLine(s: UiState): String {
    val n = LabKinds.games.size + 6
    val run = s.out.dayGames.sums.bossRun
    return "$n games, each with its personal best" + if (s.out.dayGames.ready && run > 1) " · daily target run $run days" else ""
}

/** "x414b:games" (the Games place) and the ids starting "raid", "quest", "bingo", "boss". */
@Composable
fun DayGamesScreen(id: String, s: UiState) {
    when {
        id.startsWith("raid") -> RaidScreen(s)
        id.startsWith("quest") -> QuestScreen(s)
        id.startsWith("bingo") -> BingoScreen(s)
        id.startsWith("boss") -> TargetScreen(s)
        else -> GamesPlace(s)
    }
}

// ---------------------------------------------------------------- the Games place

internal val GAMES_PLACE_INFO = InfoText(
    what = "The Games place: every game in Air Live, each with its personal best or current run and the way into it.",
    how = "Day games (carb-burn hours, the fasted fat-burn minutes, move grid, the daily target) run by themselves from what Air Live " +
        "already reads: your band's minutes, the circuit log, the fasting clock, meals you log and heart tests. Session games " +
        "are heart tests you start (Heart tests > Games); each keeps its result. A personal best is your highest kept result, or " +
        "the lowest where lower is better (reaction time). A run counts days in a row; a tagged day (sick, travel, band off) " +
        "pauses it without breaking it. Weekly challenges are set each Monday from your last 4 weeks; the zone capture map " +
        "claims map hexes you walk through in your fat-burn band.",
    from = "Your band, this phone and your logs; worked out and kept on this phone. No leaderboard and no one else.",
)

/** The personal best of a lab key: the highest kept result, or the lowest where lower is better. */
private fun placeBest(key: String, results: List<LabResult>): LabResult? {
    if (key in ArcadeKeys.NEITHER) return null
    val rs = results.filter { it.key == key }
    val lower = key in GameKeys.LOWER_BETTER || key in ArcadeKeys.LOWER_BETTER || LabMetrics.byKey[key]?.up == false
    return if (lower) rs.minByOrNull { it.value } else rs.maxByOrNull { it.value }
}

/** A Games-place row: at large text its value leads the second line, so the title is never broken mid-word beside it. */
@Composable
private fun PlaceRow(title: String, sub: String, icon: ImageVector, value: String?, onClick: () -> Unit) {
    if (value != null && LocalDensity.current.fontScale > 1.3f) ListRow(title, "$value · $sub", icon, chevron = true, onClick = onClick)
    else ListRow(title, sub, icon, value = value, chevron = true, onClick = onClick)
}

@Composable
private fun GamesPlace(s: UiState) {
    val nav = LocalNav.current
    val g = s.out.dayGames
    val m = g.sums
    RefreshOnOpen()
    DetailScreen("Games", GAMES_PLACE_INFO) {
        Section("Through the day") {
            val r = g.ready
            fun sub(parts: List<String?>, none: String): String = if (!r) "Not worked out yet" else parts.filterNotNull().joinToString(" · ").ifEmpty { none }
            RowGroup {
                val b = g.board
                PlaceRow(
                    "Carb-burn hours",
                    if (r && !g.zones) "Needs your heart zones" else sub(
                        listOf(m.bestHours.takeIf { it > 0 }?.let { "Personal best ${plural(it, "hour")}" }, m.fullRun.takeIf { it > 0 }?.let { "${plural(it, "full day")} in a row" }),
                        "An effort in every waking hour fills the day",
                    ),
                    Icons.Rounded.Bolt, value = b?.takeIf { r }?.let { "${it.filled.size} of ${it.slots.size} h" },
                ) { nav.open(GR + "raid") }
                Divider(56.dp)
                val q = g.quest
                PlaceRow(
                    "Fasted fat-burn minutes",
                    sub(
                        // 5.2 row 16 (P-20): days the fasted count met its target, not days fasted
                        listOf(m.questRun.takeIf { it > 0 }?.let { "${plural(it, "day")} on target in a row" }, m.questBest.takeIf { it > 0 }?.let { "personal best ${plural(it, "day")}" }),
                        "Minutes in your fat-burn band while fasting",
                    ),
                    Icons.Rounded.HourglassTop,
                    value = when {
                        !r || q == null -> null
                        q.run != null && q.done -> "Done"
                        q.run != null -> "${q.minutes} of ${q.run.target} min"
                        q.fasting -> "Ready"
                        else -> "Not fasting"
                    },
                ) { nav.open(GR + "quest") }
                Divider(56.dp)
                PlaceRow(
                    "Move grid",
                    sub(
                        listOf(m.fullCards.takeIf { it > 0 }?.let { plural(it, "full grid") }, m.bestLines.takeIf { it > 0 }?.let { "personal best ${plural(it, "line")}" }),
                        "Nine tasks a day that tick by themselves",
                    ),
                    Icons.Rounded.GridView, value = g.card?.takeIf { r }?.let { plural(it.lines, "line") },
                ) { nav.open(GR + "bingo") }
                Divider(56.dp)
                val bs = g.boss
                PlaceRow(
                    "Daily target",
                    sub(
                        listOf(m.bossRun.takeIf { it > 0 }?.let { "Current streak ${plural(it, "day")}" }, m.bossBest.takeIf { it > 0 }?.let { "personal best ${plural(it, "day")}" }),
                        "Your active minutes against your usual",
                    ),
                    Icons.Rounded.TrackChanges,
                    value = bs?.takeIf { r && it.shown }?.let { "${it.today} of ${Fmt.num(it.usual!!.median)} min" },
                ) { nav.open(GR + "boss") }
            }
            if (!r) { Spacer(Modifier.height(8.dp)); Note("Working out today's games from your band's minutes…") }
        }
        Section("Session games") {
            RowGroup {
                LabKinds.games.forEachIndexed { i, k ->
                    if (i > 0) Divider(56.dp)
                    val best = k.key?.let { placeBest(it, s.lab.results) }
                    PlaceRow(
                        k.name, best?.let { "Personal best · ${labWhen(it.t)}" } ?: "No run kept yet · ${k.takes}", labIcon(k.id),
                        value = best?.let { labValue(it) },
                    ) { nav.open("test:${k.id}") }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Each runs on its own screen with its history, as in Heart tests > Games.")
        }
        Section("Week and outdoors") {
            RowGroup {
                val w = s.out.games.week
                val weeksDone = s.out.games.badges.size
                ListRow(
                    "Weekly challenges",
                    (w?.let { "${it.goals.count { gl -> gl.met }} of ${it.goals.size} goals met this week" } ?: "Set each Monday from your last 4 weeks") +
                        if (weeksDone > 0) " · ${plural(weeksDone, "week")} completed" else "",
                    Icons.Rounded.DateRange, chevron = true,
                ) { nav.open("week") }
                Divider(56.dp)
                ListRow(
                    "Zone capture map", captureLine(s) ?: "Nothing claimed yet: map hexes you walk through in your fat-burn band while a route records",
                    Icons.Rounded.Map, chevron = true,
                ) { nav.open(GR + "capture") }
            }
        }
        Note("No leaderboard and no one else: every best is yours and stays on this phone.")
    }
}

// ---------------------------------------------------------------- X1 carb-burn raids

internal fun raidInfo(b: RaidBoard?) = InfoText(
    what = "Carb-burn hours: every waking hour is a slot to fill with an effort, 5 minutes or more in a row in heart zone 3 or above, or a circuit you log.",
    how = "Hours are clock hours from midnight (the day-end setting does not move them), from the hour nearest your wake to the " +
        "hour nearest your bedtime: your band's sleep, else the middle of your last 14 nights, else 07:00 and 23:00. An effort fills " +
        "the hour it starts in. A full day is an effort in every one of those hours; the run counts full days in a row, and a " +
        "tagged day pauses it. Earlier days are worked out once from your band's minutes with the zones you had then. " +
        DayGamesText.RAID_METHOD +
        (b?.let { " Today: zone 3 from ${it.z3} bpm; ${wakingWords(it)}; ${plural(it.raids.size, "effort")}, ${it.filled.size} of ${it.slots.size} hours filled." } ?: ""),
    from = "Heart rate: your band, live while linked and synced otherwise. Calories: your band through Health Connect. Circuits: your circuit log. The hours, the grams and the runs: worked out on this phone.",
    good = "No band or phone can measure the carbohydrate stored in your body. The grams are what published averages give for your heart rate and calories: a range, never a store or how much is left.",
)

internal fun carbInfo(b: RaidBoard) = InfoText(
    what = "The carbohydrate your efforts used, as an estimate range from band calories and a published share by heart rate.",
    how = DayGamesText.RAID_METHOD +
        (if (b.carbLo != null) " Today: ${Fmt.range(b.carbLo, b.carbHi ?: b.carbLo)} g over ${plural(b.raids.size - b.noGrams, "effort")}" +
            (if (b.noGrams > 0) "; ${plural(b.noGrams, "effort")} without an estimate." else ".") else ""),
    from = "Calories: your band through Health Connect (else the heart-rate formula from your age, sex and weight). Heart rate: your band. The share: ${Substrate.SOURCE}, averages. Worked out on this phone.",
    good = "Said as a range because both the calories and the share are uncertain; one number would claim more than anyone can know from a wrist.",
)

@Composable
private fun RaidScreen(s: UiState) {
    val g = s.out.dayGames
    val b = g.board
    RefreshOnOpen()
    val info = raidInfo(b)
    DetailScreen("Carb-burn hours", info) {
        when {
            !g.ready -> EmptyBlock("Working out today's hours from your band's minutes…")
            b == null -> EmptyBlock("Efforts need your heart zones: your age and a resting heart rate (Settings > Your body and goals).")
            else -> {
                Column {
                    DgTwo("${b.filled.size}" to "of ${b.slots.size} waking hours with an effort", "${b.raids.size}" to if (b.raids.size == 1) "effort today" else "efforts today")
                    Spacer(Modifier.height(8.dp))
                    if (b.full) ToneLine("Full day: an effort in every waking hour", Tone.GOOD)
                    else ToneLine("Zone 3 starts at ${b.z3} bpm. A circuit you log counts too.", null)
                    Spacer(Modifier.height(16.dp))
                    HourBoard(b)
                    Spacer(Modifier.height(8.dp))
                    Note("A tick marks an hour with an effort; outlined hours are still to come. ${wakingWords(b).replaceFirstChar { it.uppercase() }}.")
                }
                Section("Carbohydrate in efforts", carbInfo(b)) { CarbBlock(b) }
                Section("Today's efforts") {
                    if (b.raids.isEmpty()) EmptyBlock("No effort yet today. 5 minutes in a row at ${b.z3} bpm or more, or a circuit, fills this hour.")
                    else RowGroup {
                        b.raids.forEachIndexed { i, r ->
                            if (i > 0) Divider()
                            ListRow(
                                "${if (r.circuit) "Circuit" else "Effort"} ${Fmt.clock(r.start)}–${Fmt.clock(r.end)}",
                                listOfNotNull(
                                    "${r.minutes} min", r.topZone?.let { "up to zone $it" }, r.avgBpm?.let { "average $it bpm" },
                                    r.from?.let { if (it == KcalFrom.BAND) "estimate from band calories" else "estimate from the heart-rate formula" },
                                    r.why?.let { "no estimate ($it)" },
                                ).joinToString(" · "),
                                value = r.carbLo?.let { "${Fmt.range(it, r.carbHi ?: it)} g" } ?: "–",
                            )
                        }
                    }
                }
                val m = g.sums
                Section("Your day") {
                    ValueRows(listOf(
                        Triple("Full days in a row", "an effort in every waking hour; a tagged day pauses the run", "${m.fullRun}"),
                        Triple("Full days", "kept on this phone", "${m.fullBoards}"),
                        Triple("Personal best", m.bestHoursOn?.let { "most hours with an effort, ${Fmt.date(it, b.date)}" } ?: "most hours with an effort in a day", plural(m.bestHours, "hour")),
                    ))
                }
                WorkedOut(info)
            }
        }
    }
}

/** The waking hours as tiles: a tick for an hour with a raid (never colour alone), outlined hours still to come. */
@Composable
private fun HourBoard(b: RaidBoard) {
    val nowHour = b.upTo / 60
    val first = b.raids.groupBy { it.slot }
    val per = if (LocalDensity.current.fontScale > 1.5f) 4 else 6
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        b.slots.chunked(per).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { h -> HourTile(h, h in b.filled, h < nowHour, h == nowHour, first[h]?.firstOrNull()?.start, Modifier.weight(1f)) }
                repeat(per - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** "waking hours from 06:52 (your band's sleep) to 23:15 (the middle of your last 14 nights)". */
private fun wakingWords(b: RaidBoard): String =
    "waking hours from ${Fmt.clock(b.wake)} (${b.wakeFrom}) to ${Fmt.clock(b.bed % 1440)} (${b.bedFrom})"

@Composable
private fun HourTile(h: Int, filled: Boolean, past: Boolean, now: Boolean, raidAt: Int?, modifier: Modifier) {
    val c = air
    val talk = "${Fmt.clock(h * 60)} to ${Fmt.clock((h + 1) * 60)}: " + when {
        filled -> "effort at ${Fmt.clock(raidAt ?: h * 60)}"
        past -> "no effort"
        now -> "now, no effort yet"
        else -> "still to come"
    }
    val bg = when { filled -> c.accentC; past || now -> c.surface2; else -> c.surface }
    val edge = when { now -> Modifier.border(2.dp, c.text, Radius.md); !filled && !past -> Modifier.border(1.dp, c.outline, Radius.md); else -> Modifier }
    Column(
        modifier.heightIn(min = 64.dp).clip(Radius.md).background(bg).then(edge)
            .clearAndSetSemantics { contentDescription = talk }.padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        T(String.format(Locale.US, "%02d", h), AirType.label, color = if (filled) c.onAccentC else c.text)
        Spacer(Modifier.height(4.dp))
        if (filled) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = c.onAccentC)
        else T(if (past) "–" else if (now) "now" else " ", AirType.secondary, color = c.text2)
    }
}

@Composable
private fun CarbBlock(b: RaidBoard) {
    val lo = b.carbLo
    when {
        lo != null -> {
            BigValue("${Fmt.range(lo, b.carbHi ?: lo)} g", "carbohydrate in today's efforts, estimate")
            Spacer(Modifier.height(8.dp))
            Note(
                "By heart rate from published averages (${Substrate.SOURCE}), not measured in you." +
                    (if (b.noGrams > 0) " ${plural(b.noGrams, "effort")} without an estimate: see the list." else ""),
            )
        }
        b.raids.isEmpty() -> Note("No effort yet today: the estimate shows with the first one.")
        else -> Note("No estimate yet: ${b.raids.firstNotNullOfOrNull { it.why } ?: "too few readings"}.")
    }
}

// ---------------------------------------------------------------- X2 fasted zone quest

internal fun questInfo(q: QuestView?) = InfoText(
    what = "Fasted fat-burn minutes: while your fasting clock runs, a set number of minutes with your band's heart rate inside your fat-burn band.",
    how = "Offered only while the fasting clock (MOVE > Eating and fasting) runs. Pick 20, 30 or 45 minutes. A clock minute counts when " +
        "your band's heart rate for it sits inside the fat-burn band (60 to 70 % of your maximum, 220 − age until a measured one is " +
        "switched on, unless you changed it in HEART > Heart alerts > Zone coach): live while Air Live is open, from the band's synced minutes otherwise. Paused minutes do not count. The " +
        "count ends at its target, when you end it, or when the fast ends. A day on target is a day whose count met its target " +
        "(a fast without the minutes does not count); the run counts days on target in a row, and a tagged day pauses it." +
        (q?.let { v -> v.lo?.let { " Now: band ${it}–${v.hi} bpm" + (v.run?.let { r -> ", ${v.minutes} of ${r.target} minutes counted." } ?: ".") } } ?: ""),
    from = "Heart rate: your band. The fasting clock: your first- and last-bite taps. Minutes and runs: worked out on this phone.",
    good = "This is about time in a steady, easy band while fasting. It makes no claim that fasting changes how much fat you burn.",
)

internal fun fatInfo(q: QuestView) = InfoText(
    what = "The share of energy from fat in your fasted minutes, as an estimate range: 1 minus the carbohydrate share of a published curve.",
    how = "The median heart rate reserve of the minutes counted (Karvonen, with the resting heart rate Air Live has) on the " +
        "published crossover curve (${Substrate.SOURCE}, averages): carbohydrate 15 % at 30 % of reserve or under, 40 % at 50 %, " +
        "55 % at 65 %, 75 % at 80 %, 90 % at 90 % or over, straight lines between, each widened by 15 % of the energy either way; fat = 1 − carbohydrate." +
        (q.medianHrr?.let { " Now: median ${it.roundToInt()} % of reserve." } ?: ""),
    from = "Heart rate: your band. The curve: ${Substrate.SOURCE}. Worked out on this phone.",
    good = "By heart zone, a published average, not measured in you. Nothing here says fasting changes the split.",
)

@Composable
private fun QuestScreen(s: UiState) {
    val g = s.out.dayGames
    val q = g.quest
    val a = LocalActs.current
    val target = DayGamesMath.target(s.out.pref(DayGamesMath.TARGET_KEY))
    RefreshOnOpen()
    val info = questInfo(q)
    DetailScreen("Fasted fat-burn minutes", info) {
        val run = q?.run
        when {
            !g.ready -> EmptyBlock("Working out from your band's minutes…")
            q == null -> EmptyBlock("Offered while your fasting clock runs.")
            q.lo == null -> EmptyBlock("Fasted fat-burn minutes need your age for the fat-burn band (Settings > Your body and goals).")
            run == null && !q.fasting -> EmptyBlock("Offered while your fasting clock runs. Start the clock with Last bite in MOVE > Eating and fasting.")
            run == null -> Column {
                q.since?.let { T("Fasting since ${clockOf(it)}", AirType.bodyStrong) }
                Spacer(Modifier.height(4.dp))
                Note("Your fat-burn band: ${q.lo}–${q.hi} bpm. Every minute your band's heart rate sits inside it counts.")
                Spacer(Modifier.height(16.dp))
                T("Target", AirType.label, color = air.text2)
                ChoiceChips(DayGamesMath.TARGETS.map { "$it min" }, DayGamesMath.TARGETS.indexOf(target)) {
                    a.out(OutCmd.Pref(DayGamesMath.TARGET_KEY, "${DayGamesMath.TARGETS[it]}"))
                }
                Spacer(Modifier.height(16.dp))
                FilledButton("Start counting") { a.out(OutCmd.DayGames(DayGamesCmd.QuestStart(target))) }
            }
            run.end == null -> QuestLive(q, run, s)
            else -> Column {
                DgTwo("${q.minutes}" to "of ${run.target} min in your fat-burn band", null)
                Spacer(Modifier.height(8.dp))
                if (q.done) ToneLine("Target reached" + (q.doneAt?.let { " at ${clockOf(it)}" } ?: ""), Tone.GOOD)
                else ToneLine("Ended at ${q.minutes} of ${run.target} minutes" + if (!q.fasting) " (the fast ended)" else "", null)
                if (q.fasting) {
                    Spacer(Modifier.height(12.dp))
                    TextButton("Count again") { a.out(OutCmd.DayGames(DayGamesCmd.QuestStart(target))) }
                }
            }
        }
        if (q?.run != null && q.fat != null) Section("Fat share, estimate", fatInfo(q)) {
            val (lo, hi) = q.fat!!
            BigValue("${Fmt.range(lo * 100, hi * 100)} %", "of the energy from fat in the fasted minutes, estimate")
            Spacer(Modifier.height(8.dp))
            Note("By heart zone, a published average (${Substrate.SOURCE}), not measured in you. No claim that fasting changes the split.")
        }
        if (g.ready) {
            val m = g.sums
            // 5.2 row 16 (P-20): a day counts when the fasted count met its target, not for fasting alone
            Section("Days on target") {
                ValueRows(listOf(
                    Triple("Days on target in a row", "a count that met its target; a tagged day pauses the run", "${m.questRun}"),
                    Triple("Days on target", "kept on this phone", "${m.questDays}"),
                    Triple("Personal best", "most days on target in a row", plural(m.questBest, "day")),
                ))
            }
        }
        WorkedOut(info)
    }
}

@Composable
private fun QuestLive(q: QuestView, run: QuestRun, s: UiState) {
    val a = LocalActs.current
    val lo = q.lo ?: 0
    val hi = q.hi ?: 0
    val bpm = s.bpm?.takeIf { heartLive(s) }
    Column {
        DgTwo("${q.minutes}" to "of ${run.target} min in your fat-burn band", (bpm?.toString() ?: "–") to "bpm now")
        Spacer(Modifier.height(8.dp))
        ProgressBar(q.minutes / run.target.toFloat())
        Spacer(Modifier.height(12.dp))
        when {
            run.paused -> ToneLine("Paused: minutes do not count until you resume", null)
            bpm == null -> ToneLine("No live reading now: minutes count from your band's minutes once they sync", Tone.WATCH)
            bpm in lo..hi -> ToneLine("Inside your fat-burn band", Tone.GOOD)
            bpm > hi -> ToneLine("Above the band by ${bpm - hi} bpm: ease off", Tone.WATCH)
            else -> ToneLine("Below the band by ${lo - bpm} bpm: pick up", Tone.WATCH)
        }
        Spacer(Modifier.height(4.dp))
        Note("Band $lo–$hi bpm · started ${clockOf(run.start)}" + (q.since?.let { " · fasting since ${clockOf(it)}" } ?: ""))
        Spacer(Modifier.height(16.dp))
        if (!run.paused) OutlinedButton("Pause") { a.out(OutCmd.DayGames(DayGamesCmd.QuestPause)) }
        else Row(verticalAlignment = Alignment.CenterVertically) {
            FilledButton("Resume") { a.out(OutCmd.DayGames(DayGamesCmd.QuestResume)) }
            Spacer(Modifier.width(8.dp))
            TextButton("Stop counting") { a.out(OutCmd.DayGames(DayGamesCmd.QuestQuit)) }
        }
    }
}

// ---------------------------------------------------------------- X9 move bingo

internal val DAY_BINGO_INFO = InfoText(
    what = "Move grid: a 3 by 3 checklist of nine tasks a day that your band, this phone and your logs tick by themselves.",
    how = "Nine tasks are drawn each day from a fixed pool of ${DayGamesMath.POOL.size} by a shuffle seeded with the date, so a day " +
        "always gives the same grid; a task whose source this phone does not have is never drawn. The grid is kept once drawn " +
        "and a tick stays. Each task names what ticks it (below the grid). A line is a row, a column or a diagonal, 8 in all; a " +
        "full grid is all nine. Clock hours from midnight.",
    from = "Your band's steps, heart rate and sleep, Health Connect's floors, your circuit log, meals and heart tests. Ticks, lines and grids: worked out and kept on this phone.",
)

@Composable
private fun BingoScreen(s: UiState) {
    val g = s.out.dayGames
    val c = g.card
    RefreshOnOpen()
    DetailScreen("Move grid", DAY_BINGO_INFO) {
        when {
            !g.ready -> EmptyBlock("Drawing today's grid…")
            c == null -> EmptyBlock(
                "A grid needs 9 tasks this phone can tick by itself; it can tick ${g.cardHave} of the ${DayGamesMath.POOL.size} now." +
                    (if (g.cardMissing.isNotEmpty()) " More come with " + andList(g.cardMissing.map { it.words }) + "." else ""),
            )
            else -> {
                Column {
                    DgTwo("${c.lines}" to "${if (c.lines == 1) "line" else "lines"} today, of 8", "${c.ticked.size}" to "of 9 ticked")
                    if (c.full) { Spacer(Modifier.height(8.dp)); ToneLine("Full grid: all nine ticked", Tone.GOOD) }
                    Spacer(Modifier.height(16.dp))
                    BingoGrid(c)
                    Spacer(Modifier.height(8.dp))
                    Note("Tasks tick by themselves. A line is a row, a column or a diagonal.")
                }
                val m = g.sums
                Section("Your grids") {
                    ValueRows(listOf(
                        Triple("Lines today", null, "${c.lines}"),
                        Triple("Full grids", "all nine ticked in a day", "${m.fullCards}"),
                        Triple("Most lines in a day", m.bestLinesOn?.let { Fmt.date(it, c.date) }, "${m.bestLines}"),
                        Triple("Grids kept", null, "${m.cardDays}"),
                    ))
                }
                Section("What ticks each task") {
                    RowGroup {
                        c.tasks.forEachIndexed { i, t ->
                            if (i > 0) Divider(56.dp)
                            val on = i in c.ticked
                            ListRow(t.title, t.how, if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, value = if (on) "Ticked" else null)
                        }
                    }
                }
            }
        }
        WorkedOut(DAY_BINGO_INFO)
    }
}

/** The 3 x 3 checklist grid; at large text, the same three rows as lists. Cells in a complete line get a firmer edge. */
@Composable
private fun BingoGrid(c: BingoCard) {
    val inLine = DayGamesMath.LINES.filter { l -> l.all { it in c.ticked } }.flatMap { it.toList() }.toSet()
    if (LocalDensity.current.fontScale > 1.5f) {
        Column {
            for (r in 0 until 3) {
                if (r > 0) Spacer(Modifier.height(12.dp))
                T("Row ${r + 1}", AirType.label, color = air.text2)
                Spacer(Modifier.height(4.dp))
                RowGroup {
                    for (col in 0 until 3) {
                        val i = r * 3 + col
                        if (col > 0) Divider(56.dp)
                        val on = i in c.ticked
                        ListRow(c.tasks[i].title, null, if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, value = if (on) "Ticked" else null)
                    }
                }
            }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (r in 0 until 3) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (col in 0 until 3) {
                val i = r * 3 + col
                BingoCell(c.tasks[i], i in c.ticked, i in inLine, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun BingoCell(t: BingoTask, ticked: Boolean, line: Boolean, modifier: Modifier) {
    val c = air
    Column(
        modifier.heightIn(min = 104.dp).clip(Radius.md).background(if (ticked) c.goodC else c.surface)
            .border(if (line) 2.dp else 1.dp, if (ticked) c.good else c.outline, Radius.md)
            .clearAndSetSemantics { contentDescription = "${t.title}: ${if (ticked) "ticked" else "not yet"}" }
            .padding(12.dp),
    ) {
        Icon(if (ticked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null, Modifier.size(24.dp), tint = if (ticked) c.good else c.text2)
        Spacer(Modifier.height(8.dp))
        T(t.title, AirType.secondary, color = c.text)
    }
}

// ---------------------------------------------------------------- X10 daily target

internal fun targetInfo(b: BossView?) = InfoText(
    what = "Daily target: your active minutes against your usual for this weekday; reach it before the time you usually do and it is marked ahead of your usual time.",
    how = "Active minutes as Air Live counts them: a minute of your band's heart rate at 40 to 59 % of your heart rate reserve " +
        "counts once, at 60 % or more twice. Your usual is the median of the same weekday over the last 8 weeks (days worn 8 " +
        "hours or more, tagged days left out), with the middle half shaded as the normal spread; under 3 such days the target " +
        "hides and says why. Your usual time is the middle of the clock times those days reached the usual, on the days that " +
        "did (each day's curve in 15-minute steps). Clock minutes from midnight. The run counts days at or over the usual in a " +
        "row; a tagged day, a thin usual or a day worn under 8 hours that fell short pauses it." +
        (b?.usual?.takeIf { !it.thin }?.let { u -> " Today: ${b.today} active minutes to ${Fmt.clock(b.upTo)}; usual ${Fmt.num(u.median)} from ${plural(u.weeks, "week")}." } ?: ""),
    from = "Heart rate: your band, live while linked and synced otherwise. The usual, the times and the runs: worked out on this phone.",
)

internal fun usualInfo(b: BossView) = InfoText(
    what = "Your usual active minutes for this weekday: the median of the same weekday over the last 8 weeks, with the middle half as the normal spread.",
    how = "The same weekday in each of the 8 weeks before today, days worn 8 hours or more, tagged days left out; the median, and " +
        "the 25th to 75th percentile as the spread." + (b.usual?.let { u -> " Now: ${plural(u.weeks, weekdayName(b.date))} used, median ${Fmt.num(u.median)}, spread ${Fmt.range(u.lo, u.hi)}." } ?: ""),
    from = "Your band's heart rate by the minute, kept on this phone; worked out on this phone.",
)

@Composable
private fun TargetScreen(s: UiState) {
    val g = s.out.dayGames
    val b = g.boss
    RefreshOnOpen()
    val info = targetInfo(b)
    DetailScreen("Daily target", info) {
        when {
            !g.ready -> EmptyBlock("Working out your usual from your band's minutes…")
            b == null -> EmptyBlock("The daily target needs your heart zones: your age and a resting heart rate (Settings > Your body and goals).")
            else -> {
                val u = b.usual
                val wd = weekdayName(b.date)
                Column {
                    if (b.shown && u != null) {
                        DgTwo("${b.today}" to "active min today", Fmt.num(u.median) to "your usual $wd")
                        Spacer(Modifier.height(16.dp))
                        TargetBar(b, u)
                        Spacer(Modifier.height(12.dp))
                        when {
                            b.beaten && b.ahead -> ToneLine("Usual beaten at ${Fmt.clock(b.beatenAt!!)}: ahead of your usual time (${Fmt.clock(b.usualTime!!)})", Tone.GOOD)
                            b.beaten -> ToneLine("Usual beaten at ${Fmt.clock(b.beatenAt!!)}" + (b.usualTime?.let { ", after your usual time (${Fmt.clock(it)})" } ?: ""), Tone.GOOD)
                            else -> ToneLine(
                                "${plural(ceil(u.median - b.today).toInt().coerceAtLeast(1), "active minute")} to go" +
                                    (b.usualTime?.let { "; you usually get there by ${Fmt.clock(it)}" } ?: ""), null,
                            )
                        }
                    } else {
                        DgTwo("${b.today}" to "active min today", null)
                        Spacer(Modifier.height(8.dp))
                        ToneLine(Usual8.thinWords(u, b.date) + ", so there is no target today.", null)
                    }
                }
                if (b.shown && u != null) Section("Your usual active minutes", usualInfo(b)) {
                    ValueRows(listOf(
                        Triple("Your usual $wd", "the middle of ${plural(u.weeks, wd)} of the last 8 weeks", "${Fmt.num(u.median)} min"),
                        Triple("Normal spread", "the middle half of those days", "${Fmt.range(u.lo, u.hi)} min"),
                        Triple("Usual time to reach it", if (b.reachedDays > 0) "the middle of the ${plural(b.reachedDays, "day")} that got there" else "none of those days got there", b.usualTime?.let { Fmt.clock(it) } ?: "–"),
                        Triple("Today", "so far, to ${Fmt.clock(b.upTo)}", "${b.today} min"),
                    ))
                }
                val m = g.sums
                Section("Your run") {
                    ValueRows(listOf(
                        Triple("Current streak", "days in a row at or over your usual", plural(m.bossRun, "day")),
                        Triple("Personal best", "longest streak kept on this phone", plural(m.bossBest, "day")),
                        Triple("Days beaten", "of ${plural(m.bossJudged, "day")} judged", "${m.bossBeaten}"),
                        Triple("Ahead of your usual time", "beaten before your usual time", plural(m.bossAhead, "day")),
                    ))
                }
                WorkedOut(info)
            }
        }
    }
}

/**
 * The target bar: a flat track, the normal spread shaded with its edges drawn, the usual as a firm tick labelled above, and
 * today's active minutes as a fill (labelled below; never colour alone). The fill eases to its value (still in renders).
 */
@Composable
private fun TargetBar(b: BossView, u: UsualOf) {
    val c = air
    val top = maxOf(u.hi, u.median, b.today.toDouble(), 10.0) * 1.15
    val to = (b.today / top).toFloat().coerceIn(0f, 1f)
    val still = LocalStill.current
    val eased by animateFloatAsState(to, tween(Motion.LONG, easing = Motion.standard), label = "target")
    val fill = if (still) to else eased
    val talk = "Today ${b.today} active minutes against your usual ${Fmt.num(u.median)}; normal spread ${Fmt.range(u.lo, u.hi)}."
    Column(Modifier.fillMaxWidth()) {
        AtFrac((u.median / top).toFloat()) { T("Usual ${Fmt.num(u.median)}", AirType.label) }
        Spacer(Modifier.height(4.dp))
        Canvas(Modifier.fillMaxWidth().height(36.dp).clearAndSetSemantics { contentDescription = talk }) {
            val h = 24.dp.toPx()
            val y = (size.height - h) / 2
            fun x(v: Double) = (size.width * (v / top)).toFloat()
            drawRoundRect(c.surface2, Offset(0f, y), Size(size.width, h), CornerRadius(h / 2))
            val x0 = x(u.lo)
            val x1 = max(x(u.hi), x0 + 2.dp.toPx())
            drawRect(c.grid, Offset(x0, y), Size(x1 - x0, h))
            drawLine(c.outline, Offset(x0, y), Offset(x0, y + h), 1.dp.toPx())
            drawLine(c.outline, Offset(x1, y), Offset(x1, y + h), 1.dp.toPx())
            val fh = h * 0.5f
            if (fill > 0f) drawRoundRect(if (b.beaten) c.good else c.accent, Offset(0f, y + (h - fh) / 2), Size(max(fh, size.width * fill), fh), CornerRadius(fh / 2))
            val xm = x(u.median)
            drawLine(c.text, Offset(xm, 0f), Offset(xm, size.height), 3.dp.toPx())
        }
        Spacer(Modifier.height(4.dp))
        AtFrac(to) { T("Today ${b.today}", AirType.bodyStrong) }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            T("0", AirType.secondary, Modifier.weight(1f), air.text2)
            T("Normal spread ${Fmt.range(u.lo, u.hi)}", AirType.secondary, color = air.text2, align = TextAlign.End)
        }
    }
}
