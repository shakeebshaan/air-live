package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.QuestionMark
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SignalCellularConnectedNoInternet0Bar
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WatchOff
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

// 4.6 the live link's screens (fork L): Y6 the Simulated banner, the Band sheet's dropouts (Y4) and dropped readings
// (W13), Settings > Band and data's audit (W1), glitch filter (W13) and simulated source (Y6), Heart now's stretches (Y3).

/** Y6: the "Simulated" banner over every screen while the made-up heart rate runs. */
@Composable
fun SimBanner(s: UiState) {
    val g = s.out.guard
    if (!g.sim) return
    val a = LocalActs.current
    Row(
        Modifier.fillMaxWidth().background(air.watchC).padding(start = 16.dp, end = 4.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Science, null, Modifier.size(20.dp), tint = air.text)
        Spacer(Modifier.width(8.dp))
        T("Simulated heart rate · ${g.simPattern.words.lowercase()}: made up, nothing is saved", AirType.body, Modifier.weight(1f).padding(vertical = 8.dp), air.text)
        Box(
            Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Stop the simulated heart rate") { a.out(OutCmd.Guard(GuardCmd.Sim(false))) }
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { T("Stop", AirType.bodyStrong, color = air.text) }
    }
}

// ---------------------------------------------------------------- Y4 on the Band sheet

/** The Band sheet: Y4 cause of a dropout, W13 readings dropped. */
@Composable
fun BandTrustSection(s: UiState) {
    val g = s.out.guard
    val zone = ZoneId.systemDefault()
    val now = LocalClock.current.millis()
    T("When the live heart stopped", AirType.titleS)
    if (g.sim) ToneLine("A simulated heart rate is on show: the band's own readings are kept, not shown.", Tone.WATCH)
    val list = g.dropouts.takeLast(4).reversed()
    if (list.isEmpty()) Note("No stop of a minute or more in the last 7 days.")
    else RowGroup {
        list.forEachIndexed { i, d ->
            if (i > 0) Divider(56.dp)
            ListRow(dropTitle(d, now), dropSpan(d, now, zone) + " · " + Causes.why(d), dropIcon(d))
        }
    }
    RowGroup {
        ListRow("Readings dropped", glitchRule(), Icons.Rounded.FilterAlt, value = "${g.dropsToday} today")
    }
    Note("A cause is said only once the band's next sync covers the stop: its own record shows whether it was worn.")
}

private fun dropTitle(d: Dropout, now: Long): String = when {
    d.cause != null -> d.cause.words
    d.toMs != null && d.toMs - d.fromMs < DropoutTracker.JUDGE_MS -> "Too short to judge"
    else -> "Not known yet"
}

private fun dropIcon(d: Dropout): ImageVector = when (d.cause) {
    Cause.OUT_OF_RANGE -> Icons.Rounded.SignalCellularConnectedNoInternet0Bar
    Cause.OFF_WRIST -> Icons.Rounded.WatchOff
    Cause.SHARING_OFF -> Icons.Rounded.LinkOff
    Cause.BT_OFF -> Icons.Rounded.BluetoothDisabled
    Cause.UNCLEAR, null -> Icons.Rounded.QuestionMark
}

/** "19:02–19:40 · 38 min", "Since 19:02 · 12 min so far", a date in front when not today. */
private fun dropSpan(d: Dropout, now: Long, zone: ZoneId): String {
    val day = Instant.ofEpochMilli(d.fromMs).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val on = if (day == today) "" else Fmt.dayMonth(day) + " "
    val m = d.minutes(now)
    return if (d.toMs == null) "Since $on${clockOf(d.fromMs, zone)} · ${Fmt.dur(m)} so far"
    else "$on${clockOf(d.fromMs, zone)}–${clockOf(d.toMs, zone)} · ${Fmt.dur(m)}"
}

private fun glitchRule() = "A jump of more than ${GlitchFilter.JUMP} beats that the next reading does not confirm"

// ---------------------------------------------------------------- Settings > Band and data

private val AUDIT_INFO = InfoText(
    what = "Your band's heart rate reaches the phone two ways: live over Bluetooth while Air Live holds the link, and synced by Google Health later. This sets the two against each other for the minutes where both exist.",
    how = "Over the last 7 days, each minute with 20 or more live readings: their average against the minute Google Health synced. " +
        "Within 2 beats = the share of those minutes where the two differ by 2 or less. Average gap = live minus synced, averaged. " +
        "Smoothing = how much the synced line moves from one minute to the next, against the live line. Needs 60 shared minutes.",
    from = "Both are your band's own readings: the live ones Air Live kept, the synced ones from Health Connect.",
    good = "A big gap or a low share means one source is off: often a loose band. Nothing here is a health reading.",
)

/** Settings > Band and data: W1 accuracy audit, W13 glitch filter count, Y6 simulated source switch. */
@Composable
fun LiveCheckSection(s: UiState) {
    val g = s.out.guard
    val a = LocalActs.current
    val zone = ZoneId.systemDefault()
    LaunchedEffect(Unit) { LiveGuard.auditIfOld(System.currentTimeMillis()) }
    // W1
    Section("Live against synced", AUDIT_INFO) {
        val au = g.audit
        if (au == null) {
            EmptyBlock(if (g.auditBusy) "Checking the last 7 days…" else "Not checked yet.", if (g.auditBusy) null else CardAction("Check now") { a.out(OutCmd.Guard(GuardCmd.Audit)) })
            return@Section
        }
        AuditBlock(au, zone)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Note("Checked " + (if (g.auditAt > 0) clockOf(g.auditAt, zone) else "–") + " · the last ${AccuracyAudit.DAYS} days", Modifier.weight(1f))
            if (!g.auditBusy) TextButton("Check again") { a.out(OutCmd.Guard(GuardCmd.Audit)) }
        }
    }
    // W13
    Section("Glitch filter") {
        T(Glitches.words(g.dropsToday), AirType.titleM)
        Spacer(Modifier.height(4.dp))
        Note("A live reading is dropped when it jumps more than ${GlitchFilter.JUMP} beats from the one before and the next reading does not confirm it (or no next reading comes within 3 s). It is dropped before any number uses it.")
        Spacer(Modifier.height(12.dp))
        ValueRows(listOf(Triple("Today", null, "${g.dropsToday}"), Triple("Last 7 days", null, "${g.drops7}")))
        if (g.lastDrops.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            RowGroup {
                g.lastDrops.forEachIndexed { i, x ->
                    if (i > 0) Divider()
                    ListRow(Glitches.line(x, zone), null)
                }
            }
        }
    }
    // Y6
    Section("Simulated heart source") {
        RowGroup {
            SwitchRow("Simulated heart rate", "A made-up live heart rate, to try alerts, zones and recordings without the band", g.sim, Icons.Rounded.Science) {
                a.out(OutCmd.Guard(GuardCmd.Sim(it)))
            }
        }
        // round 7 C-173: the reason stays on screen while a band test runs (the switch is refused)
        SimGate.refusal(true, s.lab.run?.kind?.takeIf { s.lab.running })?.takeIf { !g.sim }?.let { Spacer(Modifier.height(4.dp)); Note(it) }
        Spacer(Modifier.height(12.dp))
        ChoiceChips(SimPattern.entries.map { it.words }, g.simPattern.ordinal) { a.out(OutCmd.Guard(GuardCmd.Pattern(SimPattern.entries[it]))) }
        Spacer(Modifier.height(4.dp))
        Note(g.simPattern.words + ": " + g.simPattern.line + ".")
        Spacer(Modifier.height(8.dp))
        Note("While on, every screen shows a Simulated banner. Nothing simulated is saved: not your heart history, not a lab test, and a recording made with it is discarded at Stop. It stops when you switch it off, let the band go or leave Air Live.")
    }
}

@Composable
private fun AuditBlock(au: Audit, zone: ZoneId) {
    val w = AccuracyAudit.word(au)
    ToneLine(AccuracyAudit.verdict(au), when (w) {
        AuditWord.AGREE -> Tone.GOOD
        AuditWord.CLOSE -> Tone.NEUTRAL
        AuditWord.APART -> Tone.WATCH
        AuditWord.THIN -> null
    })
    Spacer(Modifier.height(12.dp))
    if (w == AuditWord.THIN) {
        ValueRows(listOf(
            Triple("Live minutes", "20 or more live readings", Fmt.count(au.liveMin)),
            Triple("Synced minutes", null, Fmt.count(au.syncedMin)),
            Triple("Both", null, Fmt.count(au.shared)),
        ))
        return
    }
    val gap = au.meanGap
    ValueRows(listOfNotNull(
        Triple("Shared minutes", "on ${au.days} day${if (au.days == 1) "" else "s"}", Fmt.count(au.shared)),
        Triple("Within 2 beats", "${Fmt.count(au.within2)} minutes", Fmt.pct(au.share * 100)),
        Triple("Average gap", "live minus synced", (if (gap >= 0.05) "+" else if (gap <= -0.05) "−" else "") + String.format(java.util.Locale.US, "%.1f", abs(gap)) + " beats"),
        Triple("Average size of the gap", null, String.format(java.util.Locale.US, "%.1f", au.meanAbs) + " beats"),
        au.smooth?.let { Triple("Smoothing", AccuracyAudit.smoothWords(it), String.format(java.util.Locale.US, "%.2f", it)) },
    ))
    if (au.worst.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        T("The 5 minutes furthest apart", AirType.bodyStrong)
        Spacer(Modifier.height(4.dp))
        ValueRows(au.worst.map { m ->
            val d = Instant.ofEpochMilli(m.t).atZone(zone).toLocalDate()
            Triple("${Fmt.weekday(d)} ${Fmt.dayMonth(d)} ${clockOf(m.t, zone)}", null, "live ${m.live} · synced ${m.synced}")
        })
    }
}

// ---------------------------------------------------------------- Y3 on Heart now

/** Heart > Heart now: W13 readings dropped, Y3 gaps filled from the synced minutes. */
@Composable
fun LiveTrustSection(s: UiState) {
    val g = s.out.guard
    val zone = ZoneId.systemDefault()
    val now = LocalClock.current.millis()
    // round 6 P-100: today's stretches come from the merged day Zones and the Heart graph count their live minutes from;
    // until the guard's once-a-minute pass has run, they are lined up here from that same day (never "no live stretch
    // yet" beside Zones' "1 h 46 m live")
    val day = s.heartToday?.takeIf { it.has() }
    val own = remember(day, g.today == null, now / 60_000L) {
        if (g.today != null || day == null) null else runCatching { GapHealer.heal(listOf(day), day.startMs, now, afterFirstLive = true) }.getOrNull()
    }
    Section("Where each stretch comes from", STRETCH_INFO) {
        if (g.sim) { ToneLine("Simulated: the live numbers above are made up. The record below is your band's own.", Tone.WATCH); Spacer(Modifier.height(8.dp)) }
        val t = g.today ?: own
        when {
            s.heartToday?.has() != true -> Note("No heart reading today yet.")
            // round 5 C-122: live now but no whole live minute counted yet is not "no live link"
            t == null && heartLive(s) -> Note("Live now: today's live stretch shows here after its first full minute.")
            t == null -> Note("No live link today yet: every minute on the graph is the band's sync.")
            else -> HealBlock(t, zone, "Today since the first live minute, ${clockOf(t.fromMs, zone)}")
        }
        g.session?.let { h ->
            Spacer(Modifier.height(16.dp))
            val d = Instant.ofEpochMilli(h.fromMs).atZone(zone).toLocalDate()
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            HealBlock(h, zone, "Newest recording, " + (if (d == today) "" else Fmt.dayMonth(d) + " ") + "${clockOf(h.fromMs, zone)}–${clockOf(h.toMs, zone)}")
        }
        Spacer(Modifier.height(16.dp))
        RowGroup { ListRow("Readings dropped", glitchRule(), Icons.Rounded.FilterAlt, value = "${g.dropsToday} today") }
    }
}

/**
 * 5.2 B6 Y3: Record a route with a recording on the map (its own screen): where each stretch of that recording's heart comes
 * from, any recording, not only the newest. Shown once the stretches of the recording picked are worked out.
 */
@Composable
fun RecordingStretchSection(s: UiState) {
    val r = s.out.guard.recFor(s.shownSession, s.recording) ?: return
    val zone = ZoneId.systemDefault()
    Section("Where each stretch comes from", REC_STRETCH_INFO) {
        val h = r.heal
        if (h == null) Note("No heart record is kept for this recording's minutes.")
        else HealBlock(h, zone, "This recording")
    }
}

private val REC_STRETCH_INFO = InfoText(
    what = "Which source each stretch of this recording's heart comes from, and the holes in the live link that the band's sync filled.",
    how = "Minute by minute, the source with more readings in that minute: Band live (Bluetooth, about one a second) or Band synced (Google Health, later). The two are never averaged. A hole of 1 or 2 minutes joins the stretch before it; 3 minutes or more is a gap.",
    from = "Your band, live and synced. Air Live only counts and lines them up.",
    good = "Filled minutes come in after the band's next sync: a fresh hole stays a gap until then.",
)

private val STRETCH_INFO = InfoText(
    what = "Which source each stretch of today's heart record comes from, and the holes in the live link that the band's sync filled.",
    how = "Minute by minute, the source with more readings in that minute: Band live (Bluetooth, about one a second) or Band synced (Google Health, later). The two are never averaged. A hole of 1 or 2 minutes joins the stretch before it; 3 minutes or more is a gap.",
    from = "Your band, live and synced. Air Live only counts and lines them up.",
    good = "Filled minutes come in after the band's next sync: a fresh hole stays a gap until then.",
)

@Composable
private fun HealBlock(h: Heal, zone: ZoneId, title: String) {
    T(title, AirType.bodyStrong)
    Spacer(Modifier.height(4.dp))
    Note(
        if (h.healed == 0) "No live gap filled: ${Fmt.dur(h.liveMin)} live, ${Fmt.dur(h.syncedMin)} synced."
        else "${Fmt.dur(h.healed)} of live gaps filled from the sync · ${Fmt.dur(h.liveMin)} live, ${Fmt.dur(h.syncedMin)} synced" +
            (if (h.noneMin > 0) ", ${Fmt.dur(h.noneMin)} with no reading." else "."),
    )
    Spacer(Modifier.height(8.dp))
    val rows = h.stretches.takeLast(6).reversed()
    RowGroup {
        rows.forEachIndexed { i, r ->
            if (i > 0) Divider(56.dp)
            ListRow(
                GapHealer.srcWords(r.src), "${clockOf(r.fromMs, zone)}–${clockOf(r.toMs, zone)}",
                when (r.src) { HrSrc.LIVE -> Icons.Rounded.Bluetooth; HrSrc.SYNCED -> Icons.Rounded.Sync; HrSrc.NONE -> Icons.Rounded.HorizontalRule },
                value = Fmt.dur(r.minutes),
            )
        }
    }
    if (h.stretches.size > rows.size) { Spacer(Modifier.height(4.dp)); Note("The newest ${rows.size} of ${h.stretches.size} stretches.") }
}
