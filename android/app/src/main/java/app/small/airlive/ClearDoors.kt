package app.small.airlive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId

/*
 * Air Live 4.14 fork D: the screens of Z9 the read-only door, Z10 start and stop from automation apps and Z12 the buzz inbox.
 * Settings > Outside the app (DoorsSection: the three switches and a row to each screen); "x414:doors" (who may read, the
 * contract, the reads), "x414:doors-auto" (the commands to paste, the commands received), "x414:doors-buzz" (L2's check, who
 * may buzz, the coach, the requests).
 */

private val doorsInfo = InfoText(
    what = "Doors other apps on this phone can use to work with Air Live: a read-only door to some worked-out numbers, commands that start and stop a recording or a session, and a buzz inbox.",
    how = "Each is off until you switch it on here. Before an app may read a group or ask for a buzz, Android's own dialog asks you, and Air Live's allow list must name the app too. Every read, command and buzz request is logged with the app, the time and the result.",
    from = "Readiness, the sleep score, strain, training load and sleep debt, worked out on this phone; your zones from your band's heart rate; the band buzz.",
    good = "These doors open only to apps on this phone. Air Live itself sends nothing anywhere through them.",
)

private val readInfo = InfoText(
    what = "A read-only door other apps you allow can read a copy of some worked-out numbers through, one group at a time.",
    how = "Scores (readiness, sleep score, strain, training load, sleep debt) and Zones (the five zones' bounds and today's minutes in each) are two groups, each behind its own Android permission. An app asks Android for a group, you answer Android's dialog, its first read is refused and listed here, and you allow it. Air Live writes the numbers for the door once a minute while it runs; every row carries the day it belongs to and when it was written.",
    from = "Air Live's own worked-out numbers on this phone, the same as on its screens.",
    good = "Read only: no app can write, delete or open a file through it. Switching it off closes it for every app and deletes its copy of the numbers.",
)

private val autoInfo = InfoText(
    what = "Commands an automation app on this phone can send to start or stop a recording or a session.",
    how = "The app sends an intent to Air Live's command screen with one of four actions. Air Live does what the launcher shortcuts and the NFC tags do: Record starts or stops a recording, Session starts or stops a heart session (with a tag the command carries, else the last one you used). Each command is logged with the app Android names, if any, and what happened.",
    from = "Commands from apps on this phone; nothing from the Internet.",
    good = "The counterpart of Hooks for automation apps, which only announce: these act. Off, the command screen does not exist for other apps.",
)

private val buzzInfo = InfoText(
    what = "Wrist buzzes other apps on this phone ask for (a timer done, a build done), and the breathing coach paced by buzz.",
    how = "An app holding the buzz permission and on your allow list sends one request; Air Live passes it to the band buzz, which keeps its own rules: one band buzz per request, none within 20 seconds of the last, Google Health's sync first, off after 2 refusals. Every request is logged: the app, the time, buzzed or why not.",
    from = "Requests from apps on this phone; the band buzz talks only to your band, over Bluetooth.",
    good = "Only while the band buzz is on and has buzzed this band once: until then the switches stay greyed with the reason.",
)

@Composable
private fun DGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

/** "19:02" today, "5 Dec 19:02" another day. */
private fun whenWords(t: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val z = Instant.ofEpochMilli(t).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val clock = Fmt.clock(z.toLocalTime())
    return if (z.toLocalDate() == today) clock else Fmt.dayMonth(z.toLocalDate()) + " " + clock
}

private fun proven(s: UiState): Boolean = s.out.pref(DoorKeys.Z12_PROVEN) != null || BuzzInboxRules.proven(s.buzz)

private fun copy(ctx: Context, label: String, text: String) {
    try { (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText(label, text)) } catch (_: Exception) {}
}

/** Settings > Outside the app, after Share: Z9, Z10, Z12 (a Section of its own). */
@Composable
fun DoorsSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val o = s.out
    val d = o.doors
    val allow9 = DoorRules.allowSet(o.pref(DoorKeys.Z9_ALLOW))
    val asked9 = DoorRules.asked(d.reads, allow9).size
    val gate = BuzzInboxRules.gate(s.buzz, proven(s))
    Column(Modifier.padding(top = 24.dp)) {
        Section("Doors for other apps", doorsInfo) {
            RowGroup {
                SwitchRow("Read-only door", if (o.on(DoorKeys.Z9)) "Open to the apps you allow" else "Off: no app can read anything", o.on(DoorKeys.Z9), Icons.Rounded.Shield) {
                    a.out(OutCmd.Switch(DoorKeys.Z9, it))
                }
                Divider(56.dp)
                ListRow("Who may read, and what", "${DoorRules.allowed(allow9).size} allowed · $asked9 asked", Icons.Rounded.Apps, chevron = true) { nav.open(X414.ROUTE + "doors") }
            }
            DGap(8)
            RowGroup {
                SwitchRow("Start and stop from automation apps", if (o.on(DoorKeys.Z10)) "Commands from apps on this phone are carried out" else "Off: no app can send a command", o.on(DoorKeys.Z10), Icons.Rounded.PlayArrow) {
                    a.out(OutCmd.Switch(DoorKeys.Z10, it))
                }
                Divider(56.dp)
                ListRow("Commands to paste, and the log", "${d.autos.size} received", Icons.Rounded.ContentCopy, chevron = true) { nav.open(X414.ROUTE + "doors-auto") }
            }
            DGap(8)
            RowGroup {
                if (gate == null) {
                    SwitchRow("Buzz inbox", if (o.on(DoorKeys.Z12)) "Apps you allow may ask for one wrist buzz" else "Off: requests are refused", o.on(DoorKeys.Z12), Icons.Rounded.Vibration) {
                        a.out(OutCmd.Switch(DoorKeys.Z12, it))
                    }
                } else ListRow("Buzz inbox", gate, Icons.Rounded.Vibration, pill = Tone.NEUTRAL to "Not yet")
                Divider(56.dp)
                ListRow("Who may buzz, the coach and the log", "${d.buzzes.size} requests", Icons.Rounded.History, chevron = true) { nav.open(X414.ROUTE + "doors-buzz") }
            }
            DGap(8)
            Note("Each is off until you switch it on and opens only to apps on this phone. Nothing here sends anything off the phone.")
        }
    }
}

/** "x414:doors..." screens. */
@Composable
fun DoorsScreen(id: String, s: UiState) {
    val a = LocalActs.current
    LaunchedEffect(id) { a.out(OutCmd.Doors(DoorsCmd.Refresh)) }
    when (id) {
        "doors" -> ReadDoorScreen(s)
        "doors-auto" -> AutoDoorScreen(s)
        "doors-buzz" -> BuzzDoorScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---------------------------------------------------------------- Z9

@Composable
private fun ReadDoorScreen(s: UiState) {
    val a = LocalActs.current
    val ctx = LocalContext.current
    val now = LocalClock.current.millis()
    val o = s.out
    val d = o.doors
    val on = o.on(DoorKeys.Z9)
    val allow = DoorRules.allowSet(o.pref(DoorKeys.Z9_ALLOW))
    DetailScreen("Read-only door", readInfo) {
        Column {
            RowGroup {
                SwitchRow("Read-only door", if (on) "Open to the apps you allow" else "Off: no app can read anything", on, Icons.Rounded.Shield) { a.out(OutCmd.Switch(DoorKeys.Z9, it)) }
            }
            DGap(8)
            Note(when {
                !on -> "Off: the door does not exist for other apps, and Air Live keeps no copy of the numbers for it."
                d.numbersAt != null -> "Numbers for the door last written at ${whenWords(d.numbersAt, now)}. Each row says the day it belongs to, so a reader never takes an old number for today's."
                else -> "No numbers written for the door yet: Air Live writes them within a minute while it runs."
            })
        }
        Section("Asked, not allowed yet") {
            val asked = DoorRules.asked(d.reads, allow)
            if (asked.isEmpty()) Note("No app has asked yet. An app asks Android for a group's permission, then reads; that first read is refused and listed here for you to allow.")
            else RowGroup {
                asked.forEachIndexed { i, (app, g) ->
                    if (i > 0) Divider(56.dp)
                    ListRow(d.name(app), "${g.title}: ${g.what}", Icons.Rounded.Apps,
                        trailing = { TextButton("Allow") { a.out(OutCmd.Doors(DoorsCmd.Allow(Door.READ, DoorRules.item(app, g), true))) } })
                }
            }
        }
        Section("Allowed") {
            val allowed = DoorRules.allowed(allow)
            if (allowed.isEmpty()) Note("No app allowed: every read is refused and logged.")
            else RowGroup {
                allowed.forEachIndexed { i, (app, g) ->
                    if (i > 0) Divider(56.dp)
                    ListRow(d.name(app), g.title + " · " + app, Icons.Rounded.CheckCircle,
                        trailing = { TextButton("Remove") { a.out(OutCmd.Doors(DoorsCmd.Allow(Door.READ, DoorRules.item(app, g), false))) } })
                }
            }
            DGap(8)
            Note("Android's permission is a second lock: the app's page in the phone's Settings > Apps > Permissions takes it back.")
        }
        Section("Reads") {
            LogRows(d.reads, d, "No read yet.") { e -> DoorGroup.of(e.what)?.title ?: e.what.replaceFirstChar { it.uppercase() } }
        }
        Section("What an app can read") {
            Note("Authority ${DoorKeys.AUTHORITY}. Query only: insert, update, delete and files are refused. Each read gets the whole list; selection and sort are not applied.")
            for (p in DoorContract.PATHS) {
                DGap(8)
                Panel {
                    T(p.uri, AirType.bodyStrong)
                    T("${p.group.title} · ${p.group.perm}", AirType.secondary, color = air.text2)
                    DGap(8)
                    for ((c, w) in p.columns) T("$c: $w", AirType.secondary)
                }
            }
            DGap(8)
            TonalButton("Copy the contract", Icons.Rounded.ContentCopy, Modifier.fillMaxWidth()) { copy(ctx, "Air Live door", DoorContract.text()) }
        }
    }
}

// ---------------------------------------------------------------- Z10

@Composable
private fun AutoDoorScreen(s: UiState) {
    val a = LocalActs.current
    val ctx = LocalContext.current
    val o = s.out
    val on = o.on(DoorKeys.Z10)
    DetailScreen("Automation commands", autoInfo) {
        Column {
            RowGroup {
                SwitchRow("Start and stop from automation apps", if (on) "Commands from apps on this phone are carried out" else "Off: no app can send a command", on, Icons.Rounded.PlayArrow) {
                    a.out(OutCmd.Switch(DoorKeys.Z10, it))
                }
            }
            DGap(8)
            Note(if (on) "Each command is carried out and logged below." else "Off: Air Live's command screen does not exist for other apps; switching on adds it.")
        }
        Section("Commands received") {
            LogRows(d = o.doors, list = o.doors.autos, empty = "No command received yet.") { e -> e.what }
        }
        Section("For the automation app") {
            Panel {
                AutoCmd.entries.forEachIndexed { i, c ->
                    if (i > 0) DGap(8)
                    T(c.words, AirType.label, color = air.text2)
                    T(c.action, AirType.body)
                }
                DGap(12)
                T("Package", AirType.label, color = air.text2)
                T(DoorKeys.PKG, AirType.body)
                DGap(8)
                T("Target", AirType.label, color = air.text2)
                T("Activity: ${DoorKeys.AUTO_CLASS}", AirType.body)
                DGap(8)
                T("Extra for Start a session (optional)", AirType.label, color = air.text2)
                T("${DoorKeys.EXTRA_TAG}: the session's tag, a word or two; without it, the last tag you used", AirType.body)
            }
            DGap(8)
            TonalButton("Copy the commands", Icons.Rounded.ContentCopy, Modifier.fillMaxWidth()) {
                copy(ctx, "Air Live commands", AutoCmd.entries.joinToString("\n") { "${it.words}: ${it.action}" } +
                    "\nPackage: ${DoorKeys.PKG}\nTarget: Activity ${DoorKeys.AUTO_CLASS}\nExtra (Start a session): ${DoorKeys.EXTRA_TAG}")
            }
            DGap(8)
            Note("In the automation app, add an action that sends an intent (often called Send intent) with Target Activity, one of the actions and the package above.")
            DGap(12)
            Note("Why a screen and not a broadcast: Android 12 and newer stop an app in the background from starting a recording's foreground service, and Android 14 gives no location to one started that way. So a command opens a see-through Air Live screen for a moment, which closes by itself. The automation app may send it while it is on screen itself or has Display over other apps.")
            DGap(12)
            Note("To try one from a computer over USB: ${AutoRules.shell(AutoCmd.RECORD_START)}")
        }
    }
}

// ---------------------------------------------------------------- Z12

@Composable
private fun BuzzDoorScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val o = s.out
    val d = o.doors
    val gate = BuzzInboxRules.gate(s.buzz, proven(s))
    val on = o.on(DoorKeys.Z12)
    val coach = o.on(DoorKeys.Z12_COACH)
    val pace = BreathTest.paceOf(s.lab.prefs[BreathTest.PACE_PREF])
    val allow = DoorRules.allowSet(o.pref(DoorKeys.Z12_ALLOW))
    DetailScreen("Buzz inbox", buzzInfo) {
        if (gate != null) {
            Panel {
                ToneLine(gate, Tone.WATCH)
                DGap(12)
                TonalButton("Open Move reminder") { nav.open("move") }
            }
        }
        Column {
            RowGroup {
                if (gate == null) SwitchRow("Buzz inbox", if (on) "Apps you allow may ask for one wrist buzz" else "Off: requests are refused", on, Icons.Rounded.Vibration) { a.out(OutCmd.Switch(DoorKeys.Z12, it)) }
                else ListRow("Buzz inbox", "Greyed until the band buzz passes its check", Icons.Rounded.Vibration, pill = Tone.NEUTRAL to "Not yet")
                Divider(56.dp)
                if (gate == null) SwitchRow("Pace the breathing coach by buzz", if (coach) "The band marks ${CoachRules.words(pace)}" else "Off: the coach as before", coach, Icons.Rounded.SelfImprovement) { a.out(OutCmd.Switch(DoorKeys.Z12_COACH, it)) }
                else ListRow("Pace the breathing coach by buzz", "Greyed until the band buzz passes its check", Icons.Rounded.SelfImprovement, pill = Tone.NEUTRAL to "Not yet")
            }
            DGap(8)
            Note("The coach paced by buzz: the phone buzzes at each breath in and each breath out (with Settings > Vibrate on), and at your pace of ${Pace.word(pace)} breaths a minute the band marks ${CoachRules.words(pace)}, never more often than every 20 seconds. Each band buzz needs a fresh link to the band, so it lands a few seconds after the breath starts.")
        }
        Section("Asked, not allowed yet") {
            val asked = DoorRules.askedApps(d.buzzes, allow)
            if (asked.isEmpty()) Note("No app has asked yet. An app asks Android for the buzz permission, then sends a request; that first request is refused and listed here for you to allow.")
            else RowGroup {
                asked.forEachIndexed { i, app ->
                    if (i > 0) Divider(56.dp)
                    ListRow(d.name(app), app, Icons.Rounded.Apps, trailing = { TextButton("Allow") { a.out(OutCmd.Doors(DoorsCmd.Allow(Door.BUZZ, app, true))) } })
                }
            }
        }
        Section("Allowed") {
            val allowed = allow.filter { DoorRules.isPkg(it) }.sorted()
            if (allowed.isEmpty()) Note("No app allowed: every request is refused and logged.")
            else RowGroup {
                allowed.forEachIndexed { i, app ->
                    if (i > 0) Divider(56.dp)
                    ListRow(d.name(app), app, Icons.Rounded.CheckCircle, trailing = { TextButton("Remove") { a.out(OutCmd.Doors(DoorsCmd.Allow(Door.BUZZ, app, false))) } })
                }
            }
        }
        Section("Requests") {
            LogRows(d.buzzes, d, "No request yet.") { e -> e.what.replaceFirstChar { it.uppercase() } }
        }
        Section("Rules every band buzz keeps") {
            Panel {
                listOf(
                    "One band buzz per request, never tried again.",
                    "None within 20 seconds of the last band buzz.",
                    "Google Health's sync comes first: while the band is busy the buzz is skipped.",
                    "After 2 refusals from the band, the band buzz switches itself off, and these requests stop with it.",
                ).forEachIndexed { i, t -> if (i > 0) DGap(8); T(t, AirType.body) }
            }
        }
        Section("For the app that asks") {
            Panel {
                T("Broadcast action", AirType.label, color = air.text2)
                T(DoorKeys.BUZZ_ACTION, AirType.body)
                DGap(8)
                T("Send it to the package", AirType.label, color = air.text2)
                T(DoorKeys.PKG, AirType.body)
                DGap(8)
                T("Permission the app declares and asks for", AirType.label, color = air.text2)
                T(DoorKeys.BUZZ_PERM, AirType.body)
                DGap(8)
                T("Extras", AirType.label, color = air.text2)
                T("${DoorKeys.EXTRA_APP}: a PendingIntent the app made itself, so Android names the app; ${DoorKeys.EXTRA_WHY}: a few words for the log (${BuzzInboxRules.WHY_MAX} characters at most)", AirType.body)
            }
            DGap(8)
            TonalButton("Copy the names", Icons.Rounded.ContentCopy, Modifier.fillMaxWidth()) {
                copy(ctx, "Air Live buzz inbox", "Action: ${DoorKeys.BUZZ_ACTION}\nPackage: ${DoorKeys.PKG}\nPermission: ${DoorKeys.BUZZ_PERM}\n" +
                    "Extras: ${DoorKeys.EXTRA_APP} (a PendingIntent the app made), ${DoorKeys.EXTRA_WHY} (text, ${BuzzInboxRules.WHY_MAX} characters)")
            }
            DGap(8)
            Note("On Android 14 and newer, Android names the sender itself when the app shares its identity; before that, the PendingIntent names it.")
        }
    }
}

// ---------------------------------------------------------------- the logs

private const val LOG_ROWS = 20

/** A door's newest lines: the app, what, when, and done or why not (an icon and the words, never colour alone). */
@Composable
private fun LogRows(list: List<DoorLog>, d: DoorsUi, empty: String, what: (DoorLog) -> String) {
    val now = LocalClock.current.millis()
    val shown = list.takeLast(LOG_ROWS).asReversed()
    if (shown.isEmpty()) { Note(empty); return }
    RowGroup {
        shown.forEachIndexed { i, e ->
            if (i > 0) Divider(56.dp)
            ListRow(d.name(e.app), "${what(e)} · ${whenWords(e.t, now)} · ${e.why}", if (e.ok) Icons.Rounded.CheckCircle else Icons.Rounded.Close)
        }
    }
    if (list.size > LOG_ROWS) { DGap(8); Note("The newest $LOG_ROWS of ${list.size} shown; the log keeps up to ${DoorLogs.KEEP} on this phone.") }
}
