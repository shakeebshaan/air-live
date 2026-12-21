package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId

// 4.6 the recorder's screens (fork R): Y2 the checkpoint dot on a recording, Y1 the reliability checklist and its
// 2-minute screen-off test (Settings > Permissions), W14 the coverage report (Settings > Band and data).

private val RELY_INFO = InfoText(
    what = "What recording with the screen off needs on this phone, and a real test of it.",
    how = "Each line is read from Android's own settings while this page is open. The test keeps Air Live's recording " +
        "notification on and, for 2 minutes with the screen off, checks every second that the screen is really off, that the " +
        "band's readings keep coming (a gap over ${ScreenTests.HEART_GAP_S} s fails), that Air Live was not paused (over " +
        "${ScreenTests.PAUSE_S} s without its 1-second timer fails) and that the recording service ran.",
    from = "This phone's settings, the band's live heart rate over Bluetooth and Air Live's own timer.",
    good = "A pass means this phone kept Air Live running this time; Android can still decide otherwise later, for example on " +
        "low battery. Do Not Disturb never stops a recording; it only keeps alerts quiet.",
)

private val COVER_INFO = InfoText(
    what = "Which Health Connect types your band writes, and how dense they are.",
    how = "Air Live reads the last 7 days of each type it is allowed to read and counts the readings per day, the usual " +
        "spacing between readings (the middle one), the biggest gap and the hours of the day with any reading. SpO2 readings " +
        "are counted inside each of the band's nights. No value goes into the report.",
    from = "Health Connect on this phone: the band's records (through Google Health); other apps' records are counted, never named.",
    good = "No values, names or device ids: safe to paste into a bug report. It leaves the phone only if you copy or share it.",
)

// ---------------------------------------------------------------- Y2 the checkpoint dot

/** Heart now's Record a session and Activity > Record a route: Y2 the checkpoint dot and a session picked up after a stop. */
@Composable
fun RecordHealth(s: UiState) {
    val r = s.out.rely
    val zone = ZoneId.systemDefault()
    if (s.recording) {
        val now = LocalClock.current.millis()
        val age = r.cpAt?.let { (now - it).coerceAtLeast(0) }
        val dot = age?.let { RecHealth.of(it) }
        Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.heightIn(min = 32.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(if (dot == null) air.text2 else toneColors(dot.tone).first))
                Spacer(Modifier.width(8.dp))
                T(if (dot == null || age == null) "Starting · the first checkpoint comes within a second" else RelyWords.dot(dot, age / 1000), AirType.body)
            }
            r.picked?.let { Note(RelyWords.picked(it, zone)) }
        }
    } else r.closed?.let { c ->
        Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(8.dp))
            Panel {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.Info, null, Modifier.padding(top = 2.dp).size(20.dp), tint = air.text2)
                    Spacer(Modifier.width(8.dp))
                    T(RelyWords.closed(c, zone), AirType.body, Modifier.weight(1f))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Y1 the checklist and the test

/** Settings > Permissions: Y1 the reliability checklist and the 2-minute screen-off test. */
@Composable
fun ReliabilitySection(s: UiState) {
    val a = LocalActs.current
    DisposableEffect(a) {
        a.out(OutCmd.Rely(RelyCmd.Watch(true)))
        onDispose { a.out(OutCmd.Rely(RelyCmd.Watch(false))) }
    }
    val r = s.out.rely
    Section("Recording with the screen off", RELY_INFO) {
        val c = r.checks
        if (c == null) Note("Reading this phone's settings…")
        else RowGroup {
            RelyList.rows(c).forEachIndexed { i, row ->
                if (i > 0) Divider(56.dp)
                CheckLine(row, c, fixOf(row, c, a))
            }
        }
        Spacer(Modifier.height(16.dp))
        TestBlock(s)
    }
}

/** One check. At large text the status goes under the words (as a card's pill does), so no word breaks mid-way. */
@Composable
private fun CheckLine(row: CheckRow, c: RelyChecks, fix: (() -> Unit)?) {
    val (tone, word) = pillOf(row, c)
    if (LocalDensity.current.fontScale <= 1.5f) {
        ListRow(row.title, row.line, iconOf(row.key), pill = tone to word, chevron = fix != null, onClick = fix)
        return
    }
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .then(if (fix != null) Modifier.clickable(role = Role.Button, onClick = fix) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
    ) {
        T(row.title, AirType.body)
        T(row.line, AirType.secondary, color = air.text2)
        Spacer(Modifier.height(8.dp))
        StatusPill(tone, word)
    }
}

private fun iconOf(key: String): ImageVector = when (key) {
    "battery" -> Icons.Rounded.BatteryFull
    "notify" -> Icons.Rounded.Notifications
    "bt" -> Icons.Rounded.Bluetooth
    "exact" -> Icons.Rounded.Alarm
    else -> Icons.Rounded.DoNotDisturbOn
}

private fun pillOf(row: CheckRow, c: RelyChecks): Pair<Tone, String> = when (row.ok) {
    true -> Tone.GOOD to "Ready"
    false -> Tone.WATCH to "Not ready"
    null -> Tone.NEUTRAL to if (c.dnd) "On" else "Off"
}

/** The tap that fixes a row: Setup's own Turn on for battery, notifications and Nearby devices, else the system page. */
private fun fixOf(row: CheckRow, c: RelyChecks, a: Actions): (() -> Unit)? = when {
    row.key == "dnd" -> if (c.dnd) ({ a.out(OutCmd.Rely(RelyCmd.Fix("dnd"))) }) else null
    row.ok != false -> null
    row.key == "battery" -> ({ a.setup(SetupCmd.TurnOn(Perm.BATTERY)) })
    row.key == "notify" -> ({ a.setup(SetupCmd.TurnOn(Perm.NOTIFY)) })
    row.key == "bt" && !c.btAllowed -> ({ a.setup(SetupCmd.TurnOn(Perm.NEARBY)) })
    else -> ({ a.out(OutCmd.Rely(RelyCmd.Fix(row.key))) })
}

@Composable
private fun TestBlock(s: UiState) {
    val a = LocalActs.current
    val r = s.out.rely
    val t = r.test
    val now = LocalClock.current.millis()
    val zone = ZoneId.systemDefault()
    if (t != null) {
        Panel {
            if (t.offAt == null) {
                T("Turn the screen off now", AirType.titleS)
                Spacer(Modifier.height(4.dp))
                T(
                    "Press the power button and leave the phone for 2 minutes, then turn the screen back on for the result. " +
                        "Waiting ${relySecs(((now - t.startedAt) / 1000).coerceAtLeast(0))} of ${ScreenTests.WAIT_S} s.",
                    AirType.body,
                )
            } else {
                T("Screen off for ${relySecs(t.offS(now).toLong())} of 2 min", AirType.titleS)
                Spacer(Modifier.height(4.dp))
                T("Leave the phone until the 2 minutes are up.", AirType.body)
            }
            Spacer(Modifier.height(8.dp))
            TextButton("Stop the test") { a.out(OutCmd.Rely(RelyCmd.StopTest)) }
        }
    } else {
        TonalButton("Run the 2-minute test", Icons.Rounded.Timer, Modifier.fillMaxWidth()) { a.out(OutCmd.Rely(RelyCmd.StartTest)) }
        r.testNote?.let { Spacer(Modifier.height(8.dp)); Note(it) }
        if (r.results.isEmpty()) { Spacer(Modifier.height(8.dp)); Note("No test run on this phone yet.") }
    }
    val last = r.results.lastOrNull()
    if (last != null) {
        Spacer(Modifier.height(12.dp))
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(last.verdict.tone, last.verdict.word)
                Spacer(Modifier.width(8.dp))
                T(whenText(last.at, now, zone), AirType.secondary, color = air.text2)
            }
            Spacer(Modifier.height(8.dp))
            T(last.reason, AirType.body)
        }
    }
    val older = r.results.dropLast(1).takeLast(3).reversed()
    if (older.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        ValueRows(older.map { Triple(whenText(it.at, now, zone), it.reason, it.verdict.word) })
    }
}

/** "Wed 9 Dec · 14:02". */
private fun whenText(ms: Long, now: Long, zone: ZoneId): String =
    Fmt.date(Instant.ofEpochMilli(ms).atZone(zone).toLocalDate(), Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) + " · " + relyClock(ms, zone)

// ---------------------------------------------------------------- W14 the coverage report

/** Settings > Band and data: W14 the coverage report (types, counts and gaps, no values), one tap to copy or share. */
@Composable
fun CoverageSection(s: UiState) {
    val a = LocalActs.current
    val c = s.out.rely.cover
    Section("Coverage report", COVER_INFO) {
        Note("Which Health Connect types your band really writes over 7 days, and how dense they are: counts and gaps only, no values, nothing personal. Safe to paste into a bug report.")
        Spacer(Modifier.height(12.dp))
        val rep = c?.report
        if (rep != null) {
            val writes = rep.rows.filter { it.state == CovState.WRITES }
            if (writes.isNotEmpty()) RowGroup {
                writes.forEachIndexed { i, row ->
                    if (i > 0) Divider()
                    ListRow(row.name, covSub(row))
                }
            }
            fun names(st: CovState) = rep.rows.filter { it.state == st }.joinToString(", ") { it.name }
            names(CovState.NONE).takeIf { it.isNotEmpty() }?.let { Spacer(Modifier.height(8.dp)); Note("None in 7 days: $it.") }
            names(CovState.NOT_ALLOWED).takeIf { it.isNotEmpty() }?.let { Spacer(Modifier.height(8.dp)); Note("Not allowed in Health Connect: $it.") }
            names(CovState.NOT_AVAILABLE).takeIf { it.isNotEmpty() }?.let { Spacer(Modifier.height(8.dp)); Note("Not in this phone's Health Connect: $it.") }
            Spacer(Modifier.height(8.dp))
            Note(Coverage.nightsLine(rep.nights) + ".")
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TonalButton("Copy", Icons.Rounded.ContentCopy, Modifier.weight(1f)) { a.out(OutCmd.Rely(RelyCmd.CopyReport)) }
                TonalButton("Share", Icons.Rounded.Share, Modifier.weight(1f)) { a.out(OutCmd.Rely(RelyCmd.ShareReport)) }
            }
            if (c.copied) { Spacer(Modifier.height(8.dp)); Note("Copied: paste it into your bug report.") }
            Spacer(Modifier.height(4.dp))
            if (c.busy) Note("Reading 7 days of Health Connect…")
            else TextButton("Make it again") { a.out(OutCmd.Rely(RelyCmd.MakeReport)) }
        } else if (c?.busy == true) {
            Note("Reading 7 days of Health Connect…")
        } else {
            TonalButton("Make the report", Icons.Rounded.Description, Modifier.fillMaxWidth()) { a.out(OutCmd.Rely(RelyCmd.MakeReport)) }
        }
        c?.error?.let { Spacer(Modifier.height(8.dp)); Note("Could not make it: $it.") }
    }
}

/** "8,402 a day (median) · every 10 s · biggest gap 3 h 10 min · 24 of 24 hours". */
internal fun covSub(r: CovRow): String = buildList {
    val days = r.perDay.filter { it > 0 }.sorted()
    if (days.isNotEmpty()) add("${Fmt.count(days[days.size / 2])} a day (median of ${days.size} day${if (days.size == 1) "" else "s"})")
    r.spacingS?.let { add("every ${relySecs(it).replace(' ', '\u00A0')}") }
    r.gapS?.let { add("biggest gap ${relySecs(it).replace(' ', '\u00A0')}") }
    r.hours?.let { add("$it of 24 hours") }
}.joinToString(" · ")
