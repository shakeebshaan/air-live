package app.small.airlive

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/*
 * Air Live 4.14 fork A, the screens: Z1 history encrypted (the switch in Settings > Privacy and licences, "x414:safe" with what
 * is covered, where the key is and the read time measured on this phone, the lost-key block) and W4 the backup file (Settings >
 * Band and data, "x414:backup" to make one, "x414:backup/restore" to read one back in).
 */

private fun mb(b: Long): String = if (b < 1_048_576) String.format(Locale.US, "%d KB", (b + 1023) / 1024) else String.format(Locale.US, "%.1f MB", b / 1_048_576.0)

private fun ms(v: Double): String = if (v < 10) String.format(Locale.US, "%.1f ms", v) else String.format(Locale.US, "%.0f ms", v)

private fun whenWords(atMs: Long, today: LocalDate): String {
    val z = Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault())
    return Fmt.date(z.toLocalDate(), today) + ", " + Fmt.clock(z.toLocalTime())
}

/** 5.2 B8: "1,374 of 1,374" for the Files encrypted row; in big text on two lines, so the row's title keeps room for whole
 *  words (one line squeezed "encrypted" into "encrypte / d"). */
internal fun filesCount(sealed: Int, files: Int, big: Boolean): String =
    Fmt.count(sealed) + (if (big) "\n" else " ") + "of " + Fmt.count(files)

private fun whereShort(where: String?): String = when (where) {
    null -> "No key yet"
    "TEE" -> "TEE"
    else -> where
}

/** The switch's line: what Z1 is doing now. */
private fun z1Line(st: SafeUi, on: Boolean): String = when {
    st.making -> "Making the key in the phone's secure hardware"
    st.phase == Z1Phase.LOST -> "Off · the key was lost: see above"
    st.phase == Z1Phase.ENCRYPTING -> if (st.total > 0) "Encrypting what is kept: ${Fmt.count(st.done)} of ${Fmt.count(st.total)} files" else "Encrypting what is kept"
    st.phase == Z1Phase.DECRYPTING -> if (st.total > 0) "Turning off: decrypting ${Fmt.count(st.done)} of ${Fmt.count(st.total)} files" else "Turning off: decrypting"
    st.phase == Z1Phase.ON || on -> "On · key in ${if (st.where == "TEE") "the TEE" else whereShort(st.where)}, never in a file"
    else -> "Off · a copied history file can be read"
}

@Composable
private fun RunBar(st: SafeUi) {
    if (st.total > 0 && st.done < st.total) {
        Spacer(Modifier.height(12.dp))
        ProgressBar(st.done.toFloat() / st.total)
        Spacer(Modifier.height(4.dp))
        Note("One file at a time in the background; a closed app carries on where it stopped.")
    }
}

@Composable
private fun LostPanel(l: LostKey) {
    val a = LocalActs.current
    val nav = LocalNav.current
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Warning, null, Modifier.size(24.dp), tint = air.watch)
            Spacer(Modifier.width(8.dp))
            T("The history key was lost", AirType.bodyStrong)
        }
        Spacer(Modifier.height(4.dp))
        T(l.why, AirType.body)
        Spacer(Modifier.height(8.dp))
        Note(
            "${Fmt.count(l.files)} ${if (l.files == 1) "file" else "files"} (${mb(l.bytes)}) could not be opened and are set aside, untouched; " +
                "Air Live keeps working and keeps new readings from now. Restore from a file adds your history back from a backup file. " +
                "Start fresh deletes the unreadable files.",
        )
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TonalButton("Restore from a file", Icons.Rounded.Restore, Modifier.fillMaxWidth()) { nav.open(X414.ROUTE + "backup/restore") }
            OutlinedButton("Start fresh", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Safe(SafeCmd.FreshStart)) }
        }
    }
}

@Composable
private fun MsgPanel(text: String) {
    Panel { ToneLine(text, Tone.WATCH) }
}

/** Settings > Privacy and licences, near the top: the Z1 switch and its state (a Section of its own). */
@Composable
fun SafeSettings(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val st = s.out.safe
    val on = s.out.on(SafeText.KEY_ON)
    Section("History encrypted on this phone", SafeText.INFO) {
        st.lost?.let { LostPanel(it); Spacer(Modifier.height(12.dp)) }
        RowGroup {
            SwitchRow("Encrypt the stored history", z1Line(st, on), on = on || st.phase == Z1Phase.ENCRYPTING, icon = Icons.Rounded.Lock) {
                a.out(OutCmd.Safe(SafeCmd.Turn(it)))
            }
            Divider(56.dp)
            ListRow(
                "What is covered, the key, the speed",
                if (st.groups.isEmpty()) "History, recordings, trails, notes, places and the parts' logs" else {
                    val f = st.groups.sumOf { it.files }
                    "${Fmt.count(st.groups.sumOf { it.sealed })} of ${Fmt.count(f)} files encrypted"
                },
                Icons.Rounded.Key, chevron = true,
            ) { nav.open(X414.ROUTE + "safe") }
        }
        RunBar(st)
        st.msg?.let { Spacer(Modifier.height(12.dp)); MsgPanel(it) }
    }
}

/** Settings > Band and data, after Export everything: W4 Make a backup file / Restore from a file (a Section of its own). */
@Composable
fun BackupSection(s: UiState) {
    val nav = LocalNav.current
    val st = s.out.safe
    val today = LocalDate.now(LocalClock.current)
    Section("Backup file", SafeText.BACKUP_INFO) {
        RowGroup {
            ListRow(
                "Make a backup file", st.made?.let { "Last one ${whenWords(it.atMs, today)}, ${mb(it.bytes)}" } ?: "One password-protected file you keep yourself",
                Icons.Rounded.Save, chevron = true,
            ) { nav.open(X414.ROUTE + "backup") }
            Divider(56.dp)
            ListRow(
                "Restore from a file", st.restored?.let { "Last read ${whenWords(it.atMs, today)}: ${addedWords(it)}" } ?: "Adds only what this phone lacks, never a day twice",
                Icons.Rounded.Restore, chevron = true,
            ) { nav.open(X414.ROUTE + "backup/restore") }
        }
        Spacer(Modifier.height(8.dp))
        Note("Lost password = lost backup.")
        if (st.waiting > 0) Note("${Fmt.count(st.waiting)} files of the other parts wait for Air Live's next start.")
    }
}

private fun addedWords(r: Restored): String = when {
    r.added == 0 -> "nothing new, this phone had it all"
    r.days > 0 -> "${Fmt.count(r.days)} ${if (r.days == 1) "day" else "days"} added"
    else -> "${Fmt.count(r.added)} added"
}

/** "x414:safe..." and "x414:backup..." screens. */
@Composable
fun SafeScreen(id: String, s: UiState) {
    when {
        id == "safe" -> Z1Screen(s)
        id == "backup/restore" -> RestoreScreen(s)
        id.startsWith("backup") -> MakeScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---------------------------------------------------------------- Z1

@Composable
private fun Z1Screen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val st = s.out.safe
    val on = s.out.on(SafeText.KEY_ON)
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("History encrypted", SafeText.INFO) {
        st.lost?.let { LostPanel(it) }
        Section("Now") {
            RowGroup {
                SwitchRow("Encrypt the stored history", z1Line(st, on), on = on || st.phase == Z1Phase.ENCRYPTING, icon = Icons.Rounded.Lock) {
                    a.out(OutCmd.Safe(SafeCmd.Turn(it)))
                }
            }
            RunBar(st)
            st.msg?.let { Spacer(Modifier.height(12.dp)); MsgPanel(it) }
            Spacer(Modifier.height(12.dp))
            val files = st.groups.sumOf { it.files }
            val big = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f
            ValueRows(listOfNotNull(
                Triple("Where the key is", st.whereWhy ?: if (st.where == null) "Made when you switch this on" else SafeMove.whereWords(st.where), whereShort(st.where)),
                Triple("Method", "GCM: a new random 12-byte IV for every record, a 16-byte tag that finds a changed byte", "AES-256"),
                Triple("Copied out of the phone", "Android marks the key not exportable", "Never"),
                if (st.groups.isEmpty()) null else Triple("Files encrypted", "Of the files below, on this phone now", filesCount(st.groups.sumOf { it.sealed }, files, big)),
            ))
        }
        Section("What is covered") {
            if (st.groups.isEmpty()) Note("Counted once Air Live has read its folder.")
            else RowGroup {
                st.groups.forEachIndexed { i, g ->
                    if (i > 0) Divider()
                    val pill = when {
                        g.files == 0 -> Tone.NEUTRAL to "None yet"
                        g.sealed == g.files -> Tone.GOOD to "Encrypted"
                        g.sealed == 0 -> Tone.NEUTRAL to "Plain"
                        // half way is expected while the rewrite runs; only a half-done folder with nothing running is worth a look
                        else -> (if (st.phase == Z1Phase.ENCRYPTING || st.phase == Z1Phase.DECRYPTING) Tone.NEUTRAL else Tone.WATCH) to
                            "${Fmt.count(g.sealed)} of ${Fmt.count(g.files)}"
                    }
                    ListRow(g.name, "${Fmt.count(g.files)} ${if (g.files == 1) "file" else "files"} · ${mb(g.bytes)}", pill = pill)
                }
            }
        }
        Section("Left plain, and why") {
            RowGroup {
                SafeInventory.NOT_COVERED.forEachIndexed { i, n ->
                    if (i > 0) Divider()
                    ListRow(n)
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Everything else Air Live keeps is covered, written by the receivers and jobs that run with the app closed too. Export everything, Share and the backup file read it opened, so they work with this on.")
        }
        Section("Speed on this phone", SafeText.SPEED_INFO) {
            val sp = st.speed
            if (sp == null) Note("Not measured yet: Air Live times reading the last 30 days right after the history is encrypted.")
            else {
                val plain = (sp.totalMs - sp.openMs).coerceAtLeast(0.01)
                ValueRows(listOf(
                    Triple("Reading the last ${sp.days} days", "${Fmt.count(sp.files)} files, ${mb(sp.bytes)} · measured on this phone ${whenWords(sp.atMs, today)}", ms(sp.totalMs)),
                    Triple("Of that, opening the encryption", "${Fmt.pct(sp.openMs / plain * 100)} more than reading the same files plain", ms(sp.openMs)),
                ))
            }
            if (st.phase == Z1Phase.ON) { Spacer(Modifier.height(8.dp)); TextButton("Measure again") { a.out(OutCmd.Safe(SafeCmd.Measure)) } }
        }
        Section("If the key is ever lost") {
            Note(
                "Some phones drop app keys when the screen lock is reset or removed. Air Live then says so here, sets the files it cannot " +
                    "open aside and offers Restore from a file or Start fresh; it keeps working either way. A backup file made now and then " +
                    "is what brings the history back.",
            )
            Spacer(Modifier.height(12.dp))
            RowGroup { ListRow("Make a backup file", "Settings > Band and data", Icons.Rounded.Save, chevron = true) { nav.open(X414.ROUTE + "backup") } }
        }
    }
}

// ---------------------------------------------------------------- W4

@Composable
private fun PwBox(value: String, onChange: (String) -> Unit, hint: String, talk: String) {
    val c = air
    BasicTextField(
        value, onChange,
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md).padding(horizontal = 12.dp, vertical = 12.dp)
            .semantics { contentDescription = talk },
        textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
        decorationBox = { inner -> if (value.isEmpty()) T(hint, AirType.body, color = c.text2); inner() },
    )
}

/** The system Create document picker (no permission: it grants the one file); null where there is no result registry (renders). */
@Composable
private fun savePicker(cb: (String) -> Unit): ((String) -> Unit)? {
    if (LocalActivityResultRegistryOwner.current == null) return null
    val l = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SafeFile.MIME)) { uri -> if (uri != null) cb(uri.toString()) }
    return { name -> try { l.launch(name) } catch (_: Exception) {} }
}

@Composable
private fun openPicker(cb: (String) -> Unit): (() -> Unit)? {
    if (LocalActivityResultRegistryOwner.current == null) return null
    val l = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) cb(uri.toString()) }
    return { try { l.launch(arrayOf("*/*")) } catch (_: Exception) {} }
}

@Composable
private fun Running(st: SafeUi) {
    Panel {
        T(st.busy ?: "", AirType.bodyStrong)
        Spacer(Modifier.height(4.dp))
        Note(if (st.busyBytes > 0) "${mb(st.busyBytes)} so far. Stay on this screen or leave it: it carries on." else "Working out the key from the password takes a few seconds.")
    }
}

@Composable
private fun MakeScreen(s: UiState) {
    val a = LocalActs.current
    val st = s.out.safe
    val today = LocalDate.now(LocalClock.current)
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    val save = savePicker { uri -> a.out(OutCmd.Safe(SafeCmd.Make(uri, pw.toCharArray()))); pw = ""; pw2 = "" }
    DetailScreen("Make a backup file", SafeText.BACKUP_INFO) {
        Section("What goes in") {
            RowGroup {
                ListRow("Your history", "Day lines, the band's minutes, kept lanes, live heart rate and HRV, notes on the heart graph, day notes")
                Divider()
                ListRow("Recordings and trails", "Each recording with its GPS points, and the day trails")
                Divider()
                ListRow("The parts' own logs", "Experiments, food, sleep habits, heart checks, training and the rest of 4.3 to 4.13")
            }
            Spacer(Modifier.height(8.dp))
            Note("Never in it: the Groq key, Google sign-in, any other key or any setting. With History encrypted on, the history goes in opened and the file's own password locks it.")
        }
        Section("Password") {
            PwBox(pw, { pw = it }, "Password, at least 8 characters", "Password")
            Spacer(Modifier.height(8.dp))
            PwBox(pw2, { pw2 = it }, "The same password again", "Password again")
            Spacer(Modifier.height(8.dp))
            when {
                pw.isNotEmpty() && pw.length < SafeFile.MIN_PASSWORD -> Note("At least ${SafeFile.MIN_PASSWORD} characters: ${pw.length} so far.")
                pw2.isNotEmpty() && pw2 != pw -> Note("The two do not match yet.")
            }
            Note("Lost password = lost backup: nobody can open the file without it, Air Live included. Air Live never keeps it.")
        }
        val ok = pw.length >= SafeFile.MIN_PASSWORD && pw == pw2
        when {
            st.busy != null -> Running(st)
            ok -> FilledButton("Choose where to save it", Icons.Rounded.Save, Modifier.fillMaxWidth()) {
                save?.invoke(SafeBackup.name(Instant.now(), ZoneId.systemDefault()))
            }
            else -> Note("Type the password twice to choose where the file goes.")
        }
        st.fileMsg?.let { MsgPanel(it) }
        st.made?.let { m ->
            Section("Last backup file") {
                ValueRows(listOf(
                    Triple("Made", null, whenWords(m.atMs, today)),
                    Triple("Size", null, mb(m.bytes)),
                    Triple("Files in it", null, Fmt.count(m.files)),
                    Triple("Day lines", null, Fmt.count(m.days)),
                ))
                Spacer(Modifier.height(8.dp))
                Note("Keep it somewhere other than this phone: a computer, a memory card, your own cloud folder.")
            }
        }
    }
}

@Composable
private fun RestoreScreen(s: UiState) {
    val a = LocalActs.current
    val st = s.out.safe
    val today = LocalDate.now(LocalClock.current)
    var pw by remember { mutableStateOf("") }
    val open = openPicker { uri -> a.out(OutCmd.Safe(SafeCmd.Pick(uri))) }
    DetailScreen("Restore from a file", SafeText.BACKUP_INFO) {
        Section("How it adds") {
            RowGroup {
                ListRow("A day this phone has keeps its own", "Only the days it lacks are added, never one twice")
                Divider()
                ListRow("Notes and recordings joined by their time", "Notes, day notes and recordings this phone has stay as they are")
                Divider()
                ListRow("The same file twice changes nothing", "History encrypted on or off, here or on the phone that made it")
            }
        }
        when {
            st.busy != null -> Running(st)
            st.picked != null -> Section("The file") {
                RowGroup { ListRow(st.picked, "Picked in the phone's files", Icons.Rounded.Description) }
                Spacer(Modifier.height(12.dp))
                PwBox(pw, { pw = it }, "Its password", "The backup file's password")
                Spacer(Modifier.height(12.dp))
                if (pw.length >= SafeFile.MIN_PASSWORD) {
                    FilledButton("Restore", Icons.Rounded.Restore, Modifier.fillMaxWidth()) {
                        st.pickedUri?.let { u -> a.out(OutCmd.Safe(SafeCmd.Restore(u, pw.toCharArray()))) }
                        pw = ""
                    }
                } else Note("The password it was made with (at least ${SafeFile.MIN_PASSWORD} characters).")
                Spacer(Modifier.height(4.dp))
                TextButton("Pick another file") { open?.invoke() }
            }
            else -> FilledButton("Pick the backup file", Icons.Rounded.FolderOpen, Modifier.fillMaxWidth()) { open?.invoke() }
        }
        st.fileMsg?.let { MsgPanel(it) }
        st.restored?.let { r ->
            Section("Last restore, ${whenWords(r.atMs, today)}") {
                ValueRows(listOf(
                    Triple("Days added", "Days this phone did not have", Fmt.count(r.days)),
                    Triple("Days already here", "Kept as this phone had them", Fmt.count(r.daysKept)),
                    Triple("Day files added", "Minutes, lanes, live heart rate and HRV", Fmt.count(r.dayFiles)),
                    Triple("Notes added", "On the heart graph and on days", Fmt.count(r.notes + r.dayNotes)),
                    Triple("Recordings and trails added", null, Fmt.count(r.recordings + r.trails)),
                    Triple("Other parts' files", "Added at Air Live's next start", Fmt.count(r.parts)),
                    // 6.0 C-141: lines joined into the logs this phone also has; files kept as it had them are named below
                    Triple("Log lines added", "Heart tests, places and logs this phone also has", Fmt.count(r.logLines)),
                ))
                r.keptWords()?.let { Spacer(Modifier.height(8.dp)); Note(it) }
                if (r.skipped > 0) { Spacer(Modifier.height(8.dp)); Note("${Fmt.count(r.skipped)} files in it are not read by this version and were left out.") }
                if (st.waiting > 0) {
                    Spacer(Modifier.height(8.dp))
                    Note("${Fmt.count(st.waiting)} files of the other parts go in the next time Air Live starts, before anything reads them. To start it again now: App info > Force stop, then open Air Live.")
                    Spacer(Modifier.height(8.dp))
                    TonalButton("Open App info") { a.out(OutCmd.Safe(SafeCmd.Restart)) }
                }
            }
        }
    }
}
