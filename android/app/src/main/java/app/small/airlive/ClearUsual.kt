package app.small.airlive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Event
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

// 4.6 your usual's screens (fork I): N11 the chance-link guard, O14 night 1 of 2, W2 day tags, W7 a usual that moved.

/** Sleep > What helps your sleep: N11 how many links were tested and how many passed. */
@Composable
fun ChanceGuardNote(s: UiState) {
    val h = s.insight?.helps ?: return
    val line = Chance.line(h) ?: return
    Panel {
        T(line.replaceFirstChar { it.uppercase() }, AirType.bodyStrong)
        Spacer(Modifier.height(4.dp))
        Note(
            "Testing many habits at once makes a few look linked by luck alone. Before any link is shown, the " +
                "Benjamini-Hochberg correction runs over every link tested, at 1 false find in 10. From ${h.nights} nights of the last 60 days.",
        )
    }
}

/** Heart > Readiness, inside the Off-day check: O14 one odd night stays Normal with "night 1 of 2". */
@Composable
fun OffDayNightOne(s: UiState) {
    val f = s.insight?.offFirst ?: return
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusPill(Tone.NEUTRAL, "Normal")
        Spacer(Modifier.width(8.dp))
        T("Night 1 of 2", AirType.bodyStrong)
    }
    Spacer(Modifier.height(8.dp))
    T("Off-day signs, night 1 of 2: " + heartWords(f.signs.joinToString(", ")) + ". Watch only if tonight shows them too.", AirType.body)
    Note("One odd night can be a single bad reading, so the flag waits for a second night in a row.")
}

/** Trends > Go to a day: W2 tag the chosen day; the tagged days of the last 90 days. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DayTagSection(s: UiState) {
    val a = LocalActs.current
    val real = LocalDate.now(LocalClock.current)
    val day = s.hist.viewDay ?: real
    val tags = s.out.tags.tags
    val cur = DayTag.of(tags[day])
    Section("Tag a day") {
        T(if (day == real) "Today, ${Fmt.date(day, real)}" else Fmt.date(day, real), AirType.bodyStrong)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DayTag.entries.forEach { t -> Chip(t.word, cur == t) { a.out(OutCmd.Tags(TagCmd.Set(day, if (cur == t) null else t))) } }
            Chip("None", cur == null) { a.out(OutCmd.Tags(TagCmd.Set(day, null))) }
        }
        Spacer(Modifier.height(8.dp))
        Note(
            "A tagged day stays on every screen but is left out of your usual ranges, so an illness or a trip does not " +
                "teach the app a new normal. Goals pause on it, and streaks freeze: it neither breaks nor extends them.",
        )
        val recent = tags.filterKeys { !it.isBefore(real.minusDays(90)) && !it.isAfter(real) }.toSortedMap(compareByDescending { it })
        if (recent.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            RowGroup {
                recent.entries.forEachIndexed { i, (d, k) ->
                    if (i > 0) Divider(56.dp)
                    ListRow(Fmt.date(d, real), DayTag.of(k)?.word ?: k, Icons.Rounded.Event, chevron = true) {
                        a.hist(HistCmd.ViewDay(if (d == real) null else d))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Tagged in the last 90 days: ${DayTags.countWords(recent.keys, tags)}. Tap one to open that day.")
        }
    }
}

/** Trends > Your numbers: W7 a usual range that moved over 6 weeks. */
@Composable
fun UsualMovedSection(s: UiState) {
    val ins = s.insight ?: return
    val nav = LocalNav.current
    val tags = s.out.tags.tags
    val checks = remember(ins, tags) { UsualMoves.all(ins.year, ins.today, tags.keys) }
    val ok = checks.filter { !it.thin }
    val moved = ok.filter { it.moved }
    val thin = checks.filter { it.thin }.mapNotNull { Metrics.byKey[it.key]?.name }
    Section("Your usual over 6 weeks") {
        if (ok.isEmpty()) {
            val best = checks.maxByOrNull { minOf(it.nowN, it.thenN) }
            Note(
                "Shows once a number has ${UsualMoves.MIN} days with a reading in the last 30 days and ${UsualMoves.MIN} in the same 30 days " +
                    "6 weeks before" + (best?.let { " · so far ${it.nowN} and ${it.thenN}" } ?: "") + ".",
            )
            return@Section
        }
        if (moved.isEmpty()) T("None of your ${ok.size} usual ranges moved over the last 6 weeks.", AirType.body)
        else RowGroup {
            moved.forEachIndexed { i, c ->
                val def = Metrics.byKey.getValue(c.key)
                if (i > 0) Divider()
                ListRow(def.name, UsualMoves.line(def, c), chevron = true) { nav.open("number:${c.key}") }
            }
        }
        Spacer(Modifier.height(8.dp))
        Note(
            "Your usual = the middle half of the 30 days before today, tagged days left out, against the same 30 days 6 weeks " +
                "earlier. Moved = this month's middle value lies outside the old middle half." +
                (if (thin.isNotEmpty()) " Not checked yet (under ${UsualMoves.MIN} days in a window): ${thin.joinToString(", ")}." else ""),
        )
    }
}

/** Every history screen: W2 the tagged days of the last 90 days, left out of the usual range. */
@Composable
fun HistoryTags(def: SeriesDef, s: UiState) {
    val data = s.hist.data?.takeIf { it.def.key == def.key } ?: return
    val tags = s.out.tags.tags
    if (tags.isEmpty()) return
    val today = LocalDate.now(LocalClock.current)
    val from = maxOf(data.first, today.minusDays(90))
    val inRange = tags.keys.filter { !it.isBefore(from) && !it.isAfter(today) }.sortedDescending()
    if (inRange.isEmpty()) return
    val n = inRange.size
    Panel {
        T("$n tagged day${if (n == 1) "" else "s"} left out of your usual", AirType.bodyStrong)
        Spacer(Modifier.height(4.dp))
        T(inRange.joinToString(" · ") { "${Fmt.dayMonth(it)} ${DayTag.of(tags[it])?.word?.lowercase() ?: ""}".trim() }, AirType.body, color = air.text2)
        Spacer(Modifier.height(4.dp))
        Note("The last 90 days: ${DayTags.countWords(inRange, tags)}. Their values stay on the chart; the usual range is worked out without them.")
    }
}
