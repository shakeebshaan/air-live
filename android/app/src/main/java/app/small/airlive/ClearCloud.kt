package app.small.airlive

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

/*
 * Air Live 4.4 Settings > Google account (IA.md `settings-account`): the one-time setup on a computer, the user's OAuth
 * client, the sign-in, I1 cloud-only readings and I4 cloud backup. Everything else in the app works without it.
 */

/** The Settings row's line. */
fun accountLine(s: UiState): String {
    val u = s.out.cloud
    return when {
        u.clientEnd == null -> "Not set up · cloud-only readings and backup"
        u.waiting -> "Waiting for Google's page"
        !u.signedIn -> "Client saved · not signed in"
        s.out.on("i4.on") && u.drive -> "Signed in · backup every night"
        else -> "Signed in"
    }
}

/** "today 14:05", "yesterday 03:10", "5 Dec 03:10". */
internal fun cloudWhen(t: Long, clock: Clock): String {
    val z = Instant.ofEpochMilli(t).atZone(clock.zone)
    val today = LocalDate.now(clock)
    val d = z.toLocalDate()
    val day = when (d) { today -> "today"; today.minusDays(1) -> "yesterday"; else -> Fmt.dayMonth(d) }
    return "$day ${Fmt.clock(z.toLocalTime())}"
}

private fun cloudDay(d: LocalDate, today: LocalDate): String = when (d) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> Fmt.date(d, today) }

private fun cloudOpen(ctx: android.content.Context, url: String) {
    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
}

private fun zoneWord(k: String) = when (k) { "LIGHT" -> "Light"; "MODERATE" -> "Moderate"; "VIGOROUS" -> "Vigorous"; else -> "Peak" }

private fun cm(mm: Long): String = "${Fmt.num(mm / 10.0)} cm"

@Composable
private fun Mono(text: String) {
    Panel { T(text, AirType.secondary.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null), color = air.text) }
}

@Composable
private fun SubLabel(text: String) {
    T(text, AirType.label, Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() }, air.text2)
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, label: String, secret: Boolean) {
    val c = air
    BasicTextField(
        value, { onChange(it.trim()) },
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
            .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = label },
        textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii, autoCorrectEnabled = false),
        decorationBox = { inner -> if (value.isEmpty()) T(hint, AirType.body, color = c.text2); inner() },
    )
}

/** IA.md `settings-account`. */
@Composable
fun AccountScreen(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val u = s.out.cloud
    LaunchedEffect(Unit) { a.out(OutCmd.Cloud(CloudCmd.Opened)) }
    val info = InfoText(
        what = "Your own Google account, for the numbers Google keeps only in its cloud and a backup on your own Google Drive.",
        how = "Google's sign-in page in your browser, with an OAuth client from your own free Google Cloud project. Air Live then reads the last 7 days " +
            "from the Google Health API and uploads backups to a hidden app folder on your Drive.",
        from = CloudText.SOURCE,
        good = "Optional: everything else in Air Live works without it.",
    )
    DetailScreen("Google account", info) {
        if (!NetGate.on) { T(NetGate.OFF_WORDS, AirType.body); return@DetailScreen } // 4.14 Z3
        T("Optional. Your band's live data over Bluetooth and its synced data from Health Connect need no account. Signing in adds the readings " +
            "Google keeps only in its cloud and a backup on your own Google Drive.", AirType.body)
        u.error?.let { Spacer(Modifier.height(12.dp)); ToneLine(it, Tone.LOW); TextButton("Dismiss") { a.out(OutCmd.Cloud(CloudCmd.Dismiss)) } }
        u.note?.let { Spacer(Modifier.height(12.dp)); ToneLine(it, Tone.GOOD) }
        if (u.clientEnd == null) SetupSection("Set up once, on a computer")
        ClientSection(u)
        SignInSection(u, clock)
        ReadingsSection(u, clock)
        BackupSection(s, u, clock)
        if (u.clientEnd != null) SetupSection("How it is set up")
    }
}

@Composable
private fun SetupSection(title: String) {
    val ctx = LocalContext.current
    Section(title) {
        Note("About 10 minutes, free, with your own Google account: only you can do it.")
        Spacer(Modifier.height(8.dp))
        CloudSetup.STEPS.forEachIndexed { i, step ->
            Row(Modifier.padding(vertical = 4.dp)) {
                T("${i + 1}", AirType.bodyStrong, Modifier.width(28.dp))
                T(step, AirType.body, Modifier.weight(1f))
            }
        }
        SubLabel("Authorised redirect URI")
        Mono(CloudSetup.REDIRECT)
        SubLabel("Scopes")
        Mono(CloudSetup.SCOPES.joinToString("\n"))
        Spacer(Modifier.height(8.dp))
        Note("Read your activity and fitness data, read your profile's stride, and keep files in Air Live's own hidden folder on your Drive. " +
            "While the project is in Testing, Google shows a warning that it is not verified (it is your own project) and ends each sign-in after 7 days.")
        TextButton("Open Google Cloud console") { cloudOpen(ctx, CloudSetup.CONSOLE) }
    }
}

@Composable
private fun ClientSection(u: CloudUi) {
    val a = LocalActs.current
    Section("Your OAuth client") {
        if (u.clientEnd == null) {
            // typed values live only in this screen's memory until Save
            var id by remember { mutableStateOf("") }
            var secret by remember { mutableStateOf("") }
            Field(id, { id = it }, "Client ID (…apps.googleusercontent.com)", "Client ID", secret = false)
            Spacer(Modifier.height(8.dp))
            Field(secret, { secret = it }, "Client secret", "Client secret", secret = true)
            Spacer(Modifier.height(12.dp))
            FilledButton("Save", Icons.Rounded.Key, Modifier.fillMaxWidth()) { a.out(OutCmd.Cloud(CloudCmd.SaveClient(id, secret))); id = ""; secret = "" }
            Spacer(Modifier.height(8.dp))
            Note("Kept encrypted on this phone (Android Keystore), never shown again, never in an export or a backup.")
        } else {
            RowGroup { ListRow("Client saved", "Web application · encrypted on this phone", Icons.Rounded.Key, value = "…${u.clientEnd}") }
            Spacer(Modifier.height(12.dp))
            OutlinedButton("Remove client", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Cloud(CloudCmd.RemoveClient)) }
            Spacer(Modifier.height(4.dp))
            Note("Remove also signs out and deletes the cached readings from this phone.")
        }
    }
}

@Composable
private fun SignInSection(u: CloudUi, clock: Clock) {
    val a = LocalActs.current
    Section("Google sign-in") {
        when {
            u.clientEnd == null -> EmptyBlock("Save your OAuth client first.")
            u.waiting -> {
                ToneLine("Finish on Google's page in your browser, then come back. Air Live waits up to 5 minutes.", Tone.NEUTRAL)
                Spacer(Modifier.height(12.dp))
                OutlinedButton("Cancel", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Cloud(CloudCmd.CancelSignIn)) }
            }
            !u.signedIn -> {
                FilledButton("Sign in with Google", Icons.Rounded.AccountCircle, Modifier.fillMaxWidth()) { a.out(OutCmd.Cloud(CloudCmd.SignIn)) }
                Spacer(Modifier.height(8.dp))
                Note("Google's page opens in your browser. Tick all three permissions; Google may say the app is not verified, because it is your own project.")
            }
            else -> {
                val granted = listOfNotNull("readings".takeIf { u.health }, "stride".takeIf { u.profile }, "backup".takeIf { u.drive })
                RowGroup {
                    ListRow("Signed in", u.signedAt?.let { "since ${cloudWhen(it, clock)}" }, value = null)
                    Divider()
                    ListRow("Sign-in ends", "Google ends it after 7 days while your project is in Testing", value = u.endsAt?.let { cloudWhen(it, clock) })
                    Divider()
                    val left = listOfNotNull("readings".takeIf { !u.health }, "stride".takeIf { !u.profile }, "backup".takeIf { !u.drive })
                    ListRow("Allowed", when {
                        granted.size == 3 -> "Readings, stride and backup: all three permissions"
                        granted.isEmpty() -> "Nothing: every permission was left unticked"
                        else -> granted.joinToString(", ").replaceFirstChar { it.uppercase() } + "; left unticked: " + left.joinToString(", ")
                    })
                }
                if (granted.size < 3) { Spacer(Modifier.height(8.dp)); Note("Sign out and in again, and tick every permission, to use the parts left unticked.") }
                Spacer(Modifier.height(12.dp))
                Row {
                    OutlinedButton("Sign out", modifier = Modifier.weight(1f)) { a.out(OutCmd.Cloud(CloudCmd.SignOut)) }
                    Spacer(Modifier.width(8.dp))
                    TonalButton("Sign in again", modifier = Modifier.weight(1f)) { a.out(OutCmd.Cloud(CloudCmd.SignIn)) }
                }
            }
        }
    }
}

@Composable
private fun ReadingsSection(u: CloudUi, clock: Clock) {
    val a = LocalActs.current
    val today = LocalDate.now(clock)
    val info = InfoText(
        what = "Readings Google keeps only in its cloud, not in Health Connect: Active Zone Minutes, time in Fitbit's heart zones, active minutes by level, sedentary time and your stride.",
        how = "The Google Health API's daily totals for the last 7 days (your band and other Fitbit or Google trackers only, never typed entries) and your profile's stride, read when this screen opens (at most once an hour) or on Refresh.",
        from = CloudText.SOURCE,
        good = "These are Google's numbers with Fitbit's zones, so they can differ from Air Live's own zones and minutes.",
    )
    Section("Cloud-only readings", info) {
        if (!u.signedIn) { EmptyBlock("Sign in to read Active Zone Minutes, time in Fitbit's heart zones, active minutes, sedentary time and your stride from Google's cloud."); return@Section }
        if (!u.health) { EmptyBlock(CloudError.NoScope.text); return@Section }
        u.busy?.let { ToneLine(it, Tone.NEUTRAL); Spacer(Modifier.height(8.dp)) }
        val r = u.readings
        if (r == null) {
            if (u.busy == null) EmptyBlock("Not read yet.", CardAction("Refresh") { a.out(OutCmd.Cloud(CloudCmd.Refresh)) })
            return@Section
        }
        Readings(r, today)
        Spacer(Modifier.height(8.dp))
        Note("Read ${cloudWhen(r.at, clock)}. ${CloudText.SOURCE}")
        if (u.busy == null) TextButton("Refresh") { a.out(OutCmd.Cloud(CloudCmd.Refresh)) }
    }
}

@Composable
private fun ColumnScope.Readings(r: CloudReadings, today: LocalDate) {
    if (r.days.all { it.empty } && r.stride?.walkMm == null) {
        EmptyBlock("Google had nothing for the last 7 days. Your band's data reaches Google once the Fitbit app syncs it with this Google account.")
    }
    SubLabel("Active Zone Minutes")
    RowGroup {
        r.days.reversed().forEachIndexed { i, d ->
            if (i > 0) Divider()
            ListRow(
                cloudDay(d.date, today),
                d.azm?.let { listOfNotNull(d.azmFatBurn?.let { v -> "fat burn $v" }, d.azmCardio?.let { v -> "cardio $v" }, d.azmPeak?.let { v -> "peak $v" }).joinToString(" · ") },
                value = d.azm?.let { Fmt.count(it) } ?: "no data",
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Note("Cardio and peak minutes count double: Fitbit's rule, applied by Google.")
    val zones = HealthApi.ZONE_KEYS.mapNotNull { k -> r.zoneTotal(k)?.let { Triple(zoneWord(k), null as String?, Fmt.durS(it)) } }
    if (zones.isNotEmpty()) { SubLabel("Time in Fitbit's heart zones, 7 days"); ValueRows(zones) }
    val levels = HealthApi.LEVEL_KEYS.mapNotNull { k -> r.activeTotal(k)?.let { Triple(zoneWord(k), null as String?, Fmt.dur(it.toInt())) } }
    if (levels.isNotEmpty()) { SubLabel("Active minutes by level, 7 days"); ValueRows(levels) }
    val sed = r.days.mapNotNull { d -> d.sedentaryS?.let { d to it } }
    if (sed.isNotEmpty()) {
        SubLabel("Sedentary time")
        val most = sed.maxBy { it.second }
        ValueRows(listOf(
            Triple("Average a day", "over ${sed.size} day${if (sed.size == 1) "" else "s"} with data", Fmt.durS(sed.sumOf { it.second } / sed.size)),
            Triple("Most", cloudDay(most.first.date, today), Fmt.durS(most.second)),
        ))
    }
    r.stride?.let { st ->
        val rows = listOfNotNull(
            st.walkMm?.let { Triple("Walking stride", if (st.walkSet) "set by you in the Fitbit app" else "worked out by Fitbit", cm(it)) },
            st.runMm?.let { Triple("Running stride", if ((st.runSetMm ?: 0) > 0) "set by you in the Fitbit app" else "worked out by Fitbit", cm(it)) },
        )
        if (rows.isNotEmpty()) {
            SubLabel("Stride")
            ValueRows(rows)
            Spacer(Modifier.height(8.dp))
            Note("Indoor pace (Tools > Phone sensors) uses the walking stride until you calibrate it with a walk.")
        }
    }
    if (r.missing.isNotEmpty()) {
        SubLabel("Not read")
        r.missing.forEach { Note(it); Spacer(Modifier.height(4.dp)) }
    }
}

@Composable
private fun BackupSection(s: UiState, u: CloudUi, clock: Clock) {
    val a = LocalActs.current
    Section("Cloud backup") {
        if (!u.signedIn) { EmptyBlock("Sign in to keep a backup in a hidden Air Live folder on your Google Drive."); return@Section }
        if (!u.drive) { EmptyBlock(CloudError.NoScope.text); return@Section }
        RowGroup {
            SwitchRow("Every night", "Once a day on Wi-Fi while charging; the newest 7 are kept", s.out.on("i4.on"), Icons.Rounded.Schedule) { a.out(OutCmd.Cloud(CloudCmd.Nightly(it))) }
        }
        Spacer(Modifier.height(12.dp))
        FilledButton(if (u.backingUp) "Backing up…" else "Back up now", Icons.Rounded.CloudUpload, Modifier.fillMaxWidth()) { if (!u.backingUp) a.out(OutCmd.Cloud(CloudCmd.BackupNow)) }
        Spacer(Modifier.height(8.dp))
        Note(u.lastBackupAt?.let { "Last backup ${cloudWhen(it, clock)}" + (u.lastBackupBytes?.let { b -> " · ${outSizeWords(b)}" } ?: "") } ?: "No backup yet.")
        val list = u.backups
        if (list != null) {
            SubLabel("In your Drive")
            if (list.isEmpty()) EmptyBlock("No Air Live backups in your Drive yet.")
            else RowGroup {
                list.forEachIndexed { i, f ->
                    if (i > 0) Divider()
                    ListRow(
                        f.created?.let { cloudWhen(it, clock).replaceFirstChar { c -> c.uppercase() } } ?: f.name,
                        listOfNotNull(f.size?.let { outSizeWords(it) }, "tap to download").joinToString(" · "),
                        trailing = { Icon(Icons.Rounded.CloudDownload, "Download", Modifier.size(24.dp), tint = air.accent) },
                    ) { a.out(OutCmd.Cloud(CloudCmd.Download(f.id, f.name))) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Note("The same zip as Export everything (CSV files, keys left out), in Drive's hidden app folder: only Air Live sees it, it counts toward your " +
            "Drive storage, and Drive > Settings > Manage apps can delete it. Restoring into the app is not built: Download saves a backup to Downloads > Air Live.")
    }
}
