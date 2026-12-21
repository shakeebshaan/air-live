package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/* Air Live 4.3, fork PINGS: the in-app sections (each where IA.md puts it) for H4, H21, H9, H10, H13, H15, H16. */

@Composable
private fun PGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable
private fun PSub(text: String) = T(text, AirType.label, color = air.text2)

private fun pClock(t: Long, zone: ZoneId): String = Instant.ofEpochMilli(t).atZone(zone).let { String.format(Locale.US, "%02d:%02d", it.hour, it.minute) }

/** A row with a time and − / + 15 minutes. */
@Composable
private fun TimeRow(title: String, min: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, set: (Int) -> Unit) {
    ListRow(title, null, icon, trailing = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "15 minutes earlier", air.accent) { set(Math.floorMod(min - 15, 1440)) }
            T(PingKeys.clock(min), AirType.bodyStrong, Modifier.widthIn(min = 64.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "15 minutes later", air.accent) { set(Math.floorMod(min + 15, 1440)) }
        }
    })
}

private fun onOff(on: Boolean) = if (on) "1" else "0"

// ---------------------------------------------------------------- H9 voice coach (Activity > Record a route)

@Composable
fun VoiceCoachSection(s: UiState) {
    val a = LocalActs.current
    val p = s.out.prefs
    val on = PingKeys.flag(p, PingKeys.H9, false)
    val pu = s.out.ping
    Section("Voice coach") {
        RowGroup {
            SwitchRow("Voice coach", "Your phone's voice calls your zone, each kilometre and your pace while you record", on, Icons.Rounded.RecordVoiceOver) {
                a.out(OutCmd.Switch(PingKeys.H9, it))
            }
            if (on) {
                Divider(56.dp)
                SwitchRow("Zone changes", "When a new zone has held 20 seconds", PingKeys.flag(p, PingKeys.H9_ZONE, true), Icons.Rounded.MonitorHeart) {
                    a.out(OutCmd.Pref(PingKeys.H9_ZONE, onOff(it)))
                }
                Divider(56.dp)
                SwitchRow("Each kilometre", "Its time and your average heart rate", PingKeys.flag(p, PingKeys.H9_SPLITS, true), Icons.Rounded.Straighten) {
                    a.out(OutCmd.Pref(PingKeys.H9_SPLITS, onOff(it)))
                }
                Divider(56.dp)
                SwitchRow("Speak in Do Not Disturb", "Off: the coach stays quiet while Do Not Disturb is on", PingKeys.flag(p, PingKeys.H9_DND, false), Icons.Rounded.DoNotDisturbOn) {
                    a.out(OutCmd.Pref(PingKeys.H9_DND, onOff(it)))
                }
            }
        }
        if (on) {
            PGap()
            PSub("Time, distance and pace every")
            val pace = PingKeys.int(p, PingKeys.H9_PACE, 5)
            ChoiceChips(PingKeys.PACES.map { if (it == 0) "Off" else "$it min" }, PingKeys.PACES.indexOf(pace).coerceAtLeast(0)) {
                a.out(OutCmd.Pref(PingKeys.H9_PACE, PingKeys.PACES[it].toString()))
            }
            PGap(8)
            TextButton("Hear a sample") { a.out(OutCmd.Ping(PingCmd.TryVoice)) }
        }
        PGap(8)
        if (!pu.voiceOk) { ToneLine("This phone has no voice for its language: add one in Android's Settings > Text-to-speech output.", Tone.WATCH); PGap(8) }
        val last = pu.lastCall
        Note(
            if (last != null && on) "Last call at ${pClock(pu.lastCallAt, ZoneId.systemDefault())}: “$last”"
            else "Calls start with your next recording, at most one every 15 seconds; music gets quieter while it speaks. Heart rate from your band, distance and pace from the phone's GPS.",
        )
    }
}

// ---------------------------------------------------------------- H16 sleep sounds (Today > Last night)

@Composable
fun SleepSoundsSection(s: UiState) {
    val a = LocalActs.current
    val p = s.out.prefs
    val so = s.out.ping.sounds
    val zone = ZoneId.systemDefault()
    Section("Sleep sounds") {
        if (so != null) {
            Panel {
                T("${so.kind.label} · playing", AirType.titleS)
                PGap(4)
                val line = when {
                    so.fadeAt != null -> "Fading out" + (so.settledAt?.let { " · your heart settled at ${pClock(it, zone)}" } ?: "")
                    so.timerMin != null -> "Stops at ${pClock(so.startAt + so.timerMin * 60_000L, zone)} (${so.timerMin} minute timer)"
                    so.level != null -> "Fades out once your heart settles to ${so.level} bpm, your band's resting · started ${pClock(so.startAt, zone)}"
                    else -> "Your band has no resting heart rate yet: stops at ${pClock(so.startAt + SleepFade.FALLBACK_MIN * 60_000L, zone)}"
                }
                Note(line)
                PGap()
                TonalButton("Stop", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Ping(PingCmd.SoundsStop)) }
            }
        } else {
            val kind = SleepSound.entries.firstOrNull { it.name == p[PingKeys.H16_KIND] } ?: SleepSound.RAIN
            ChoiceChips(SleepSound.entries.map { it.label }, kind.ordinal) { a.out(OutCmd.Pref(PingKeys.H16_KIND, SleepSound.entries[it].name)) }
            Note(kind.line + ".")
            PGap()
            PSub("Stop")
            val timer = p[PingKeys.H16_MODE]?.toIntOrNull()?.takeIf { it in PingKeys.TIMERS }
            val opts = listOf("When my heart settles") + PingKeys.TIMERS.map { "$it min" }
            ChoiceChips(opts, timer?.let { PingKeys.TIMERS.indexOf(it) + 1 } ?: 0) { i ->
                a.out(OutCmd.Pref(PingKeys.H16_MODE, if (i == 0) null else PingKeys.TIMERS[i - 1].toString()))
            }
            if (timer == null && AsleepTest.bandRest(s) == null) { PGap(8); ToneLine("Your band has no resting heart rate yet, so this stops after ${SleepFade.FALLBACK_MIN} minutes.", Tone.WATCH) }
            PGap()
            FilledButton("Play", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Ping(PingCmd.SoundsStart)) }
        }
        PGap(8)
        Note("Made on this phone, no recordings. Settled = your 5-minute average at or under your band's resting heart rate, held 10 minutes (the fall-asleep timer's rule); then it fades out over 2 minutes, 90 minutes at the latest. The band link stays on while it plays.")
    }
}

// ---------------------------------------------------------------- H15 smart wake window (Sleep > Sleep debt)

@Composable
fun WakeWindowSection(s: UiState) {
    val a = LocalActs.current
    val p = s.out.prefs
    val pu = s.out.ping
    val w = pu.wake
    val zone = ZoneId.systemDefault()
    Section("Smart wake window") {
        if (w != null) {
            Panel {
                T("${pClock(w.startAt, zone)}–${pClock(w.endAt, zone)}", AirType.numL, Modifier.semantics { contentDescription = "Wake window from ${pClock(w.startAt, zone)} to ${pClock(w.endAt, zone)}" })
                PGap(4)
                Note(when {
                    // 4.9 P18
                    w.ringing == WakeWhy.PROOF -> "Ringing again: the wake proof saw your heart still near its overnight middle."
                    w.ringing != null -> "Ringing now."
                    w.snoozeTo != null -> "Snoozed until ${pClock(w.snoozeTo, zone)}."
                    else -> "Armed: it rings at the first light moment in the window, or at ${pClock(w.endAt, zone)} whatever happens."
                })
                PGap(4)
                Note(w.base?.let { "Your overnight low: $it bpm." } ?: "Your overnight low comes from 5 minutes of beats before the window, or your band's resting heart rate.")
                PGap()
                // 4.9 P16: while a wake mission holds Stop back, Turn off waits for it too (the alarm screen shows it)
                val m = s.out.bedside.mission
                if (w.ringing != null && m != null && !m.canStop) Note("Stop needs ${m.mission.label.lowercase()} on the alarm screen (${Missions.progress(m)}); a plain Stop comes back at ${pClock(m.plainAt, zone)}.")
                else TonalButton("Turn off", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Ping(PingCmd.WakeOff)) }
            }
        } else {
            val end = PingKeys.int(p, PingKeys.H15_END, PingKeys.END_DEFAULT)
            val len = PingKeys.int(p, PingKeys.H15_LEN, PingKeys.LEN_DEFAULT)
            RowGroup { TimeRow("Up by", end, Icons.Rounded.Alarm) { a.out(OutCmd.Pref(PingKeys.H15_END, it.toString())) } }
            PGap()
            PSub("Window")
            ChoiceChips(PingKeys.LENS.map { "$it min" }, PingKeys.LENS.indexOf(len).coerceAtLeast(0)) { a.out(OutCmd.Pref(PingKeys.H15_LEN, PingKeys.LENS[it].toString())) }
            Note("From ${PingKeys.clock(end - len)} to ${PingKeys.clock(end)}.")
            PGap()
            if (!pu.exact) {
                ToneLine("Alarms need Android's permission: Alarms and reminders.", Tone.WATCH)
                PGap(8)
                TonalButton("Allow alarms", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Ping(PingCmd.Allow("exact"))) }
                PGap(8)
            }
            FilledButton("Arm for tonight", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Ping(PingCmd.WakeArm)) }
        }
        if (!pu.fullScreen) {
            PGap(8)
            ToneLine("The alarm screen cannot show over the lock screen: the alarm still rings, with a notification.", Tone.WATCH)
            TextButton("Allow the alarm screen") { a.out(OutCmd.Ping(PingCmd.Allow("fullscreen"))) }
        }
        PGap(8)
        Note("A light moment: your heart's 1-minute average at least ${WakeDetector.RISE} bpm over its overnight low, with the phone moving in ${WakeDetector.MOVES} of those seconds (keep it on the bed). The band link stays on all night, which costs band battery like a recording. If the link drops, it rings at the window's end.")
    }
}

// ---------------------------------------------------------------- H21 rounds on the lock screen (Heart > Heart tests)

/** The rounds as the lock screen shows them: work and rest stretches at their length, filled up to now. */
@Composable
fun RoundsBar(r: Rounds) {
    val work = air.z[3]
    val rest = air.rem
    val track = air.surface2
    Canvas(Modifier.fillMaxWidth().height(12.dp).semantics { contentDescription = "${r.title}. ${r.segs.count { it.work && !it.current }} work and ${r.segs.count { !it.work && !it.current }} rest phases done." }) {
        val gap = 3.dp.toPx()
        val n = r.segs.size
        val wAll = size.width - gap * (n - 1)
        var x = 0f
        var at = 0
        r.segs.forEach { sg ->
            val w = wAll * sg.secs / r.max.coerceAtLeast(1)
            val c = if (sg.work) work else rest
            drawRoundRect(track, Offset(x, 0f), Size(w, size.height), CornerRadius(size.height / 2))
            val filled = ((r.progress - at).coerceIn(0, sg.secs)).toFloat() / sg.secs
            if (filled > 0f) drawRoundRect(c, Offset(x, 0f), Size(w * filled, size.height), CornerRadius(size.height / 2))
            x += w + gap
            at += sg.secs
        }
    }
}

@Composable
fun LockRoundsSection(s: UiState) {
    val a = LocalActs.current
    val p = s.out.prefs
    val on = PingKeys.flag(p, PingKeys.H21, false)
    val new = s.out.ping.sdk >= 36
    Section("Rounds on the lock screen") {
        RowGroup {
            SwitchRow("Interval rounds on the lock screen",
                if (new) "A bar cut into work and rest rounds, the round in the status bar chip" else "A bar of the rounds in the test's notification",
                on, Icons.Rounded.Timer) { a.out(OutCmd.Pref(PingKeys.H21, onOff(it))) }
        }
        val run = s.lab.run as? IntervalRun
        val r = if (s.lab.running) run?.let { RoundsNote.of(it) } else null
        if (on && r != null) {
            PGap()
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(r.title, AirType.bodyStrong, Modifier.weight(1f))
                    T(r.chip, AirType.label, color = air.text2)
                }
                PGap(8)
                RoundsBar(r)
                PGap(8)
                Note(r.text)
            }
        }
        PGap(8)
        Note(
            if (new) "Android 16 shows it on the lock screen and as a chip at the top only for something you started: while the interval trainer runs." +
                (if (!s.out.ping.promote) " Live Updates are off for Air Live in Android's settings." else "")
            else "This phone runs an Android older than 16: the rounds show as a progress bar in the test's notification.",
        )
        if (new && !s.out.ping.promote) TextButton("Allow Live Updates") { a.out(OutCmd.Ping(PingCmd.Allow("promote"))) }
    }
}

// ---------------------------------------------------------------- H10 / H13 (Settings > Alerts and reminders)

@Composable
fun PingAlertSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val p = s.out.prefs
    val pu = s.out.ping
    val am = PingKeys.flag(p, PingKeys.H10_AM, false)
    val pm = PingKeys.flag(p, PingKeys.H10_PM, false)
    val amAt = PingKeys.amAt(p, s.out.ping.bed) // round 5 C-61: after your usual wake unless you set a time
    val pmAt = PingKeys.int(p, PingKeys.H10_PM_AT, PingKeys.PM_DEFAULT)
    Column {
        Section("Morning and evening") {
            RowGroup {
                SwitchRow("Morning brief", "Readiness, last night's sleep and one insight", am, Icons.Rounded.WbSunny) { a.out(OutCmd.Switch(PingKeys.H10_AM, it)) }
                if (am) { Divider(56.dp); TimeRow("At", amAt, Icons.Rounded.Alarm) { a.out(OutCmd.Pref(PingKeys.H10_AM_AT, it.toString())) } }
                Divider(56.dp)
                SwitchRow("Evening nudge", "The bedtime that clears your sleep debt", pm, Icons.Rounded.Bedtime) { a.out(OutCmd.Switch(PingKeys.H10_PM, it)) }
                if (pm) { Divider(56.dp); TimeRow("At", pmAt, Icons.Rounded.Alarm) { a.out(OutCmd.Pref(PingKeys.H10_PM_AT, it.toString())) } }
            }
            PGap(8)
            val bed = pu.bed
            if (bed != null) {
                T(bed.line() + " tonight.", AirType.body)
                PGap(4)
                Note(bed.how())
            } else Note("Tonight's bedtime needs ${Brief.MIN_NIGHTS} nights from your band in the last ${Brief.PLAN_DAYS} days (${pu.bedNights} so far).")
            PGap(8)
            TextButton("Show the brief now") { a.out(OutCmd.Ping(PingCmd.TryBrief(true))) }
            TextButton("Show the nudge now") { a.out(OutCmd.Ping(PingCmd.TryBrief(false))) }
            Note("Each comes once a day, maybe a few minutes late while the phone sleeps. Worked out on this phone from your band's days.")
        }
        PGap(24)
        Section("Smart reminders") {
            RowGroup {
                ListRow("Move after an hour sitting", "The still alert: its time, quiet hours and snooze", Icons.AutoMirrored.Rounded.DirectionsRun, chevron = true) { nav.open("move") }
                Divider(56.dp)
                SwitchRow("Charge the band", "When its battery is at ${Reminders.LOW} % or under, once a day", PingKeys.flag(p, PingKeys.H13_CHARGE, false), Icons.Rounded.BatteryAlert) {
                    a.out(OutCmd.Switch(PingKeys.H13_CHARGE, it))
                }
                Divider(56.dp)
                SwitchRow("Band not on your wrist", "No skin contact or no beat for 10 minutes while you are awake", PingKeys.flag(p, PingKeys.H13_WRIST, false), Icons.Rounded.Watch) {
                    a.out(OutCmd.Switch(PingKeys.H13_WRIST, it))
                }
                Divider(56.dp)
                SwitchRow("Time for bed", pu.bed?.let { "15 minutes before ${it.bed}" } ?: "15 minutes before tonight's bedtime", PingKeys.flag(p, PingKeys.H13_BED, false), Icons.Rounded.Bedtime) {
                    a.out(OutCmd.Switch(PingKeys.H13_BED, it))
                }
            }
            PGap(8)
            Note("Charge and wrist read the band live, so they work while it is linked to this phone (Air Live open, recording, or holding the link). Awake = outside your usual bed and wake times.")
        }
    }
}

// ---------------------------------------------------------------- H4 / H21 (Settings > Outside the app)

@Composable
fun PingOutSection(s: UiState) {
    val a = LocalActs.current
    val p = s.out.prefs
    val pu = s.out.ping
    val new = pu.sdk >= 36
    PGap(24)
    Section("Status bar and lock screen") {
        RowGroup {
            SwitchRow("Heart rate in the status bar", if (new) "A chip with your live bpm while a recording or a test you started runs" else "Needs Android 16: here it stays in the recording's notification",
                PingKeys.flag(p, PingKeys.H4, false), Icons.Rounded.Favorite) { a.out(OutCmd.Pref(PingKeys.H4, onOff(it))) }
            Divider(56.dp)
            SwitchRow("Interval rounds on the lock screen", if (new) "Work and rest rounds as a bar, the round in the chip" else "A progress bar of the rounds in the test's notification",
                PingKeys.flag(p, PingKeys.H21, false), Icons.Rounded.Timer) { a.out(OutCmd.Pref(PingKeys.H21, onOff(it))) }
        }
        PGap(8)
        Note(
            if (new) "Android 16 Live Updates: Android allows them only for something you started, so the chip shows during a recording or a heart test and goes when it ends." +
                (if (!pu.promote) " Live Updates are off for Air Live in Android's settings." else "")
            else "This phone runs an Android older than 16, which has no status bar chip: nothing changes here except the rounds' bar.",
        )
        if (new && !pu.promote) TextButton("Allow Live Updates") { a.out(OutCmd.Ping(PingCmd.Allow("promote"))) }
    }
}

/** "out:ping/<name>": every ping lives in a section of its own screen (above), so there is no screen of its own. */
@Composable
fun PingScreen(name: String, s: UiState) = DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
