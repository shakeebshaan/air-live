package app.small.airlive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * Air Live 4.5, fork E: the evening and the band on screen. Today: tonight's sleep (P1), tonight's data check (P17), the
 * Share heart rate check (Y5); the band sheet's Tonight and syncing (P17, W8, Y5); Heart now's Share heart rate (Y5); Last
 * night's alarm and waking (P2, P12); Sleep debt's sleep opportunity (P1); Settings > Alerts and reminders > Tonight; the
 * Tonight screen ("d45:tonight"); the band chip's note and the synced cards' "Fresh as of" (W8). Nothing shows until the
 * part has read its state ([EveUi.ready]).
 */

/** Fork E's screen ids (routed as "d45:<id>"). */
val EVE_IDS: Set<String> = setOf("tonight")

@Composable
fun EveScreen(id: String, s: UiState) = TonightScreen(s)

private val eveZone: ZoneId get() = ZoneId.systemDefault()

@Composable
private fun eveNow(): Long = LocalClock.current.millis()

private fun openTonight(nav: Nav) = nav.open(Daily.ROUTE + "tonight")

private fun p1Info(o: Opportunity?, zone: ZoneId) = InfoText(
    what = "When to put the lights out tonight for your sleep need before your next alarm.",
    how = o?.let { Eve.how(it, zone) } ?: "Your next alarm (or, without one, your usual wake time) minus your sleep need minus your usual time to fall asleep.",
    from = "The phone's next alarm (no permission needed), your sleep need (Settings > Your body and goals), the fall-asleep timer or your band's nights.",
    good = "A plan, not a measurement: the minutes you take to fall asleep change night to night.",
)

// ---------------------------------------------------------------- Today cards

/** P1: tonight's lights-out time, in the evening only. */
@Composable
fun SleepOpportunityCard(s: UiState) {
    if (!s.out.eve.ready) return
    val nav = LocalNav.current
    val now = eveNow()
    val o = eveOpportunity(s, now, eveZone) ?: return
    if (!Eve.eveningShows(o, now, eveZone)) return
    val past = now > o.lightsOut
    // round 7 P-122: the card's one source tag is its badge (CardTag: Tonight's sleep is worked out on this phone), no line
    SummaryCard(
        Icons.Rounded.Bedtime, "Tonight's sleep", Eve.clock(o.lightsOut, eveZone), "lights out",
        line = Eve.cardLine(o, now, eveZone), lineTone = if (past) Tone.WATCH else null,
    ) { openTonight(nav) }
}

/** P17: tonight's data check, before bed only. */
@Composable
fun DataCheckCard(s: UiState) {
    if (!s.out.eve.ready) return
    val nav = LocalNav.current
    val a = LocalActs.current
    val now = eveNow()
    if (!Eve.checkShows(eveOpportunity(s, now, eveZone)?.lightsOut, now, eveZone)) return
    val c = eveCheck(s, now, eveZone)
    val fix = c.fix
    SummaryCard(
        Icons.Rounded.TaskAlt, "Tonight's data", null,
        status = checkPill(c),
        line = c.summary, lineTone = if (fix != null) Tone.WATCH else null,
        action = if (fix?.item == CheckItem.SYNC || fix?.item == CheckItem.SHARING) CardAction("Open Google Health") { a.out(OutCmd.Eve(EveCmd.OpenBandApp)) } else null,
    ) { openTonight(nav) }
}

/** Y5: only while the band is near but sends no heart rate. */
@Composable
fun ShareGuardCard(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val o = Eve.shareOf(s, eveNow()) ?: return
    SummaryCard(
        Icons.Rounded.MonitorHeart, "Share heart rate", null,
        status = if (o.why == ShareWhy.STOPPED) Tone.WATCH to "Check" else Tone.WATCH to "Off",
        line = Eve.shareWords(o) + " To fix it: ${Eve.SHARE_TAPS}.", lineTone = Tone.WATCH,
        action = CardAction("Open Google Health") { a.out(OutCmd.Eve(EveCmd.OpenBandApp)) },
    ) { nav.open("live") }
}

private fun checkPill(c: DataCheck): Pair<Tone, String> = when {
    c.fix != null -> Tone.WATCH to "Fix"
    c.lines.all { it.state == CheckState.OK } -> Tone.GOOD to "Ready"
    else -> Tone.NEUTRAL to "Check"
}

// ---------------------------------------------------------------- placements

/** The band sheet: tonight's data check, the Share heart rate check, how old the synced records are and Open Google Health. */
@Composable
fun BandDataSection(s: UiState) {
    if (!s.out.eve.ready) return
    val now = eveNow()
    Column(Modifier.fillMaxWidth()) {
        T("Tonight and syncing", AirType.titleS, Modifier.semantics { heading() })
        Spacer(Modifier.height(8.dp))
        Eve.shareOf(s, now)?.let { ShareBlock(it) ; Spacer(Modifier.height(12.dp)) }
        val c = eveCheck(s, now, eveZone)
        ToneLine(c.summary, checkPill(c).first.takeIf { it != Tone.NEUTRAL })
        Spacer(Modifier.height(8.dp))
        CheckRows(c)
        Spacer(Modifier.height(16.dp))
        SyncBlock(s, now, warn = c.fix?.item != CheckItem.SYNC)
    }
}

/** Y5 on Heart now. */
@Composable
fun ShareGuardSection(s: UiState) {
    val o = Eve.shareOf(s, eveNow()) ?: return
    Section("Share heart rate") { ShareBlock(o) }
}

@Composable
private fun ShareBlock(o: ShareOff) {
    val a = LocalActs.current
    Panel {
        ToneLine(Eve.shareWords(o), Tone.WATCH)
        Spacer(Modifier.height(8.dp))
        T("To fix it: ${Eve.SHARE_TAPS}. Air Live links again by itself.", AirType.body)
        Spacer(Modifier.height(12.dp))
        TonalButton("Open Google Health") { a.out(OutCmd.Eve(EveCmd.OpenBandApp)) }
        Spacer(Modifier.height(8.dp))
        Note("Seen from the band's Bluetooth link on this phone: " + when (o.why) {
            ShareWhy.NEVER -> "linked, and no heart rate packet came."
            ShareWhy.STOPPED -> "linked, and the heart rate packets stopped."
            ShareWhy.NO_SERVICE -> "linked, and the band lists no heart rate service."
            ShareWhy.ADVERT -> "the band shows up nearby without its heart rate service."
        })
    }
}

@Composable
private fun CheckRows(c: DataCheck) {
    RowGroup {
        c.lines.forEachIndexed { i, l ->
            if (i > 0) Divider(56.dp)
            ListRow(l.item.label, l.text, checkIcon(l.item), pill = when (l.state) {
                CheckState.OK -> Tone.GOOD to "OK"
                CheckState.FIX -> Tone.WATCH to "Fix"
                CheckState.UNKNOWN -> Tone.NEUTRAL to "Not known"
            })
        }
    }
}

private fun checkIcon(i: CheckItem): ImageVector = when (i) {
    CheckItem.BATTERY -> Icons.Rounded.BatteryFull
    CheckItem.SYNC -> Icons.Rounded.Sync
    CheckItem.WRIST -> Icons.Rounded.Watch
    CheckItem.SHARING -> Icons.Rounded.MonitorHeart
}

/** W8: the newest synced record by type and Open Google Health. */
@Composable
private fun SyncBlock(s: UiState, now: Long, warn: Boolean) {
    val a = LocalActs.current
    val ages = Eve.syncAges(s.history)
    val newest = s.history?.newest?.toEpochMilli()
    if (ages.isEmpty()) {
        Note("Nothing synced from your band is in Health Connect yet.")
    } else {
        if (warn && Eve.stale(newest, now)) { ToneLine("The newest record from your band is ${Eve.ago(newest!!, now)}: open Google Health so it syncs.", Tone.WATCH); Spacer(Modifier.height(8.dp)) }
        RowGroup {
            ages.forEachIndexed { i, g ->
                if (i > 0) Divider()
                ListRow(g.what, value = g.at?.let { "${Eve.stamp(it, now, eveZone)} · ${Eve.ago(it, now)}" } ?: "–")
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    TonalButton("Open Google Health to sync", Icons.Rounded.Sync, Modifier.fillMaxWidth()) { a.out(OutCmd.Eve(EveCmd.OpenBandApp)) }
    s.out.eve.openNote?.let { Spacer(Modifier.height(8.dp)); Note(it) }
    Spacer(Modifier.height(8.dp))
    Note("Your band's records reach Air Live when Google Health syncs them into Health Connect. Opening Google Health usually starts a sync.")
}

/** P2 alarm against natural wake and P12 out of bed after, on Last night. */
@Composable
fun AlarmWakeSection(s: UiState) {
    val e = s.out.eve
    if (!e.ready) return
    val today = heartToday(s)
    val firstUse = s.phone.nights.mapNotNull { n -> n.firstUse?.let { n.date to it } }.toMap()
    val all = Eve.mornings(s.insight?.year.orEmpty(), today, e.alarms, e.stages, e.outOfBed, firstUse)
    if (all.isEmpty()) return
    val info = InfoText(
        what = "How each night ended: your phone's alarm, before it, or after it; the band's stage when the alarm rang; and how long until you were up.",
        how = "A night's alarm is the first alarm that rang from the night's start to 3 h after the band's final wake. The alarm ended " +
            "your sleep when the band's final wake is from ${Eve.ALARM_BEFORE} min before to ${Eve.ALARM_AFTER} min after it. The stage is the band's " +
            "stage at the alarm minute, from that night's stages (Health Connect's sleep sessions of the last 60 days, else the stages Air Live " +
            "kept), kept once found. Out of bed: minutes from the band's " +
            "final wake to the minute its steps since waking reach ${Eve.UP_STEPS}.",
        from = "The phone's alarm times (kept from the day this version first ran), your band's nights, stages and steps, and the phone's first use (usage access). Worked out on this phone.",
        good = "The REM comparison is an average over mornings, not a measured effect of the alarm.",
    )
    Section("Alarm and waking", info) {
        val last = all.first()
        val classed = all.filter { it.kind != null }
        T(Eve.morningLine(last, eveZone) + ".", AirType.body)
        Eve.upLine(last, eveZone, s.phone.usage)?.let { Spacer(Modifier.height(4.dp)); Note(it + ".") }
        Spacer(Modifier.height(12.dp))
        if (classed.isEmpty()) {
            Note("Air Live keeps your phone's alarm times from now on; each morning is sorted once its night has synced.")
        } else {
            val n = { k: WakeKind -> classed.count { it.kind == k } }
            ValueRows(listOf(
                Triple("The alarm ended your sleep", null, "${n(WakeKind.ALARM)}"),
                Triple("Woke before the alarm", null, "${n(WakeKind.BEFORE)}"),
                Triple("Woke after the alarm", null, "${n(WakeKind.AFTER)}"),
                Triple("No alarm set", null, "${n(WakeKind.NONE)}"),
            ))
            Spacer(Modifier.height(8.dp))
            Note("Of ${classed.size} mornings with your alarm times kept.")
            val st = classed.filter { it.kind == WakeKind.ALARM }.mapNotNull { it.stage }
            if (st.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                T("The alarm rang into: " + listOf("light", "deep", "REM", "awake").mapNotNull { w -> st.count { it == w }.takeIf { it > 0 }?.let { "$w $it" } }.joinToString(" · "), AirType.body)
            }
            Spacer(Modifier.height(8.dp))
            val r = Eve.remCompare(classed)
            if (r != null) {
                T("REM on alarm mornings: ${r.alarmAvg.roundToInt()} min on average (${r.nAlarm} mornings); on the others ${r.naturalAvg.roundToInt()} min (${r.nNatural}).", AirType.body)
                Note(if (r.less >= 0.5) "${Fmt.dur(r.less.roundToInt())} less REM on alarm mornings: an average, from your band's stages." else "No less REM on alarm mornings: an average, from your band's stages.")
            } else {
                val al = classed.count { it.kind == WakeKind.ALARM && it.rem != null }
                val nat = classed.count { (it.kind == WakeKind.BEFORE || it.kind == WakeKind.NONE) && it.rem != null }
                Note("The REM comparison needs 3 alarm mornings and 3 others with REM from your band ($al and $nat so far).")
            }
        }
        val ups = all.take(Eve.NIGHTS).mapNotNull { it.outOfBed }
        Eve.medianInt(ups)?.takeIf { ups.size >= 3 }?.let {
            Spacer(Modifier.height(12.dp))
            T("Usually out of bed ${Fmt.dur(it)} after waking: the middle of ${ups.size} mornings.", AirType.body)
        }
        Spacer(Modifier.height(12.dp))
        val rows = all.take(Eve.NIGHTS).filter { it.kind != null || it.outOfBed != null }
        if (rows.isNotEmpty()) RowGroup {
            rows.forEachIndexed { i, m ->
                if (i > 0) Divider()
                ListRow(Fmt.date(m.date, today), Eve.morningLine(m, eveZone), value = m.outOfBed?.let { "up +${Fmt.dur(it)}" })
            }
        }
    }
}

/** P1 on Sleep debt. */
@Composable
fun SleepOpportunitySection(s: UiState) {
    if (!s.out.eve.ready) return
    val now = eveNow()
    val o = eveOpportunity(s, now, eveZone)
    Section("Tonight's sleep opportunity", p1Info(o, eveZone)) { OpportunityBlock(o, now) }
}

@Composable
private fun OpportunityBlock(o: Opportunity?, now: Long) {
    if (o == null) { EmptyBlock("Set an alarm on this phone, or wear your band for 3 nights, and the lights-out time for your sleep need shows here."); return }
    Panel {
        ValueUnit(Eve.clock(o.lightsOut, eveZone), "lights out", AirType.numL)
        Spacer(Modifier.height(4.dp))
        T(Eve.sentence(o, now, eveZone), AirType.body)
        Spacer(Modifier.height(8.dp))
        Note(Eve.how(o, eveZone))
    }
}

/** Settings > Alerts and reminders: the evening notification's two switches. */
@Composable
fun EveAlertsSection(s: UiState) {
    val a = LocalActs.current
    Section("Tonight") {
        RowGroup {
            SwitchRow("Tonight's sleep opportunity", "Lights out for your next alarm, 30 minutes before", s.out.on(EveKeys.P1_NOTE), Icons.Rounded.Bedtime) {
                a.out(OutCmd.Switch(EveKeys.P1_NOTE, it))
            }
            Divider(56.dp)
            SwitchRow("Tonight's data check", "Only when something needs fixing: the band's battery, its sync, the wrist, Share heart rate", s.out.on(EveKeys.P17_NOTE), Icons.Rounded.TaskAlt) {
                a.out(OutCmd.Switch(EveKeys.P17_NOTE, it))
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("Once an evening, 30 minutes before lights out, maybe a few minutes late while the phone sleeps. The data check says only what Air Live knows then, so it never warns about an old reading.")
    }
}

// ---------------------------------------------------------------- the Tonight screen

@Composable
private fun TonightScreen(s: UiState) {
    val now = eveNow()
    val o = if (s.out.eve.ready) eveOpportunity(s, now, eveZone) else null
    DetailScreen("Tonight", p1Info(o, eveZone)) {
        if (!s.out.eve.ready) { EmptyBlock("Reading your alarm and your band…"); return@DetailScreen }
        Section("Sleep opportunity") { OpportunityBlock(o, now) }
        Eve.shareOf(s, now)?.let { sh -> Section("Share heart rate") { ShareBlock(sh) } }
        Section("Tonight's data check") {
            val c = eveCheck(s, now, eveZone)
            ToneLine(c.summary, checkPill(c).first.takeIf { it != Tone.NEUTRAL })
            Spacer(Modifier.height(8.dp))
            CheckRows(c)
            Spacer(Modifier.height(8.dp))
            Note("Battery: ${Eve.LOW_BATTERY} % or more is enough for a night (a reading from the last 12 hours). Sync: the newest band record within 2 hours. Wrist: a heart reading in the last 10 minutes. The Air has no screen, so a lost night is otherwise found out in the morning.")
        }
        Section("Syncing") { SyncBlock(s, now, warn = eveCheck(s, now, eveZone).fix?.item != CheckItem.SYNC) }
        RowGroup {
            ListRow("Alarm", if (s.out.eve.nextAlarm == null) "No alarm set on this phone" else "Next alarm on this phone", Icons.Rounded.Alarm,
                value = s.out.eve.nextAlarm?.let { Eve.stamp(it, now, eveZone) })
        }
    }
}

// ---------------------------------------------------------------- W8 for the hub

/** W8: the source line of a card that depends on synced band data ("Fresh as of 14:05"); null = nothing to add. */
fun freshAsOf(s: UiState, nowMs: Long): String? {
    if (!s.out.eve.ready) return null
    return Eve.fresh(s.history?.newest?.toEpochMilli(), nowMs, ZoneId.systemDefault())
}

/** W8: the band chip's words and whether they are a Watch ("Air · synced 3 h ago"); null = the chip's own words. */
fun bandChipNote(s: UiState, nowMs: Long): Pair<String, Boolean>? {
    val e = s.out.eve
    if (!e.ready) return null
    return Eve.chipNote(s.connected, s.contact, e.battery, e.batteryAt, s.history?.newest?.toEpochMilli(), nowMs)
}
