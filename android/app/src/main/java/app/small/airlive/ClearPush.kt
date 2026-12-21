package app.small.airlive

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 4.14 fork B on screen: Z11 push to your own server. Settings > Outside the app > Your own server (the switch and
 * the way in) and "x414:push" (the server, the secret and your server's check, what is sent with the exact payload and
 * Send this, the sends with the last error). In the zero-network build both show one line instead.
 */

private val PUSH_INFO = InfoText(
    what = "Yesterday's day totals, signed, sent once a day to a server you run: a web address (a Home Assistant webhook is one) or an MQTT broker.",
    how = "After 08:00 Air Live takes the day before's line from its day table (steps, distance, calories burned, resting heart rate, " +
        "HRV, minutes asleep) and two numbers it works out (active zone minutes, readiness), writes them as JSON, signs the exact bytes " +
        "with HMAC-SHA256 under a secret made on this phone, and sends them. The first send waits for your Send this on the preview; " +
        "after that it goes by itself, at most 4 tries a day, 30 minutes apart.",
    from = "The band's day totals through Health Connect, and Air Live's own worked-out numbers.",
    good = "Your server checks the signature with the secret you copied (the lines are on this screen). Plain http only to an address " +
        "on your own network, labelled not encrypted; everything else HTTPS or TLS.",
)

/** The words of the switch row and the way-in row. */
internal object PushWords {
    fun row(u: PushUi, on: Boolean, today: LocalDate): String = when {
        !on -> "Off"
        Push.check(u.target) is TargetCheck.Bad -> "On · set your server first"
        u.secretTail == null -> "On · make the secret first"
        !u.approved -> "On · waiting for your Send this on the preview"
        else -> u.log.firstOrNull()?.let { l -> if (l.ok) "On · ${Fmt.date(l.day, today)}'s totals sent" else "On · the last try was not sent" }
            ?: "On · the first daily send after 08:00"
    }

    fun setup(u: PushUi): String = when (val c = Push.check(u.target)) {
        is TargetCheck.Bad -> "No server yet"
        is TargetCheck.Ok -> "${u.target.way.label} · ${c.host}" + if (c.plain) " · not encrypted" else ""
    }

    fun job(job: Boolean?): String? = when (job) {
        true -> "Android looks about every 3 hours; a look with nothing due ends at once."
        false -> "Android did not take the daily job, so the daily send goes only while Air Live is open."
        null -> null
    }

    /** "08:14" today, else "Sat 5 Dec 08:14". */
    fun at(t: Long, zone: ZoneId, today: LocalDate): String {
        val z = Instant.ofEpochMilli(t).atZone(zone)
        val time = Fmt.clock(z.toLocalTime())
        return if (z.toLocalDate() == today) time else "${Fmt.date(z.toLocalDate(), today)} $time"
    }
}

/** Settings > Outside the app, last: Z11 (a Section of its own). */
@Composable
fun PushSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.out.push
    val on = s.out.on(Push.ON)
    val today = LocalDate.now(LocalClock.current)
    Column(Modifier.padding(top = 24.dp)) {
        Section("Your own server") {
            if (!NetGate.on) { Note(NetGate.OFF_WORDS); return@Section }
            RowGroup {
                SwitchRow("Send daily totals", PushWords.row(u, on, today), on, Icons.Rounded.CloudUpload) { a.out(OutCmd.Switch(Push.ON, it)) }
                Divider(56.dp)
                ListRow("Server, secret and preview", PushWords.setup(u), Icons.Rounded.Dns, chevron = true) { nav.open(X414.ROUTE + "push") }
            }
            Spacer(Modifier.height(8.dp))
            Note("Yesterday's totals, signed, once a day, to a Home Assistant, MQTT broker or web address you run. The first send waits for your yes on the exact payload.")
        }
    }
}

@Composable
private fun PGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable
private fun PMono(text: String) {
    Panel { T(text, AirType.secondary.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null), color = air.text) }
}

@Composable
private fun PLabel(text: String) {
    T(text, AirType.label, Modifier.padding(top = 12.dp, bottom = 8.dp), air.text2)
}

@Composable
private fun PField(value: String, onChange: (String) -> Unit, hint: String, label: String, secret: Boolean = false, number: Boolean = false) {
    val c = air
    BasicTextField(
        value, onChange,
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
            .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = label },
        textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = when { secret -> KeyboardType.Password; number -> KeyboardType.Number; else -> KeyboardType.Uri },
            autoCorrectEnabled = false,
        ),
        decorationBox = { inner -> Box { if (value.isEmpty()) T(hint, AirType.body, color = c.text2); inner() } },
    )
}

/** "x414:push..." screens. */
@Composable
fun PushScreen(id: String, s: UiState) {
    if (!id.startsWith("push")) { DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }; return }
    val a = LocalActs.current
    val u = s.out.push
    val on = s.out.on(Push.ON)
    val clk = LocalClock.current
    val today = LocalDate.now(clk)
    DetailScreen("Your own server", PUSH_INFO) {
        if (!NetGate.on) { Panel { T(NetGate.OFF_WORDS, AirType.body) }; return@DetailScreen }
        Section("Daily totals") {
            RowGroup {
                SwitchRow("Send daily totals", PushWords.row(u, on, today), on, Icons.Rounded.CloudUpload) { a.out(OutCmd.Switch(Push.ON, it)) }
            }
            PGap(8)
            Note("Off by default. What leaves the phone: the totals below, to your own server only, once a day after 08:00 for the day before.")
        }
        PushServerSection(u)
        PushSecretSection(u)
        PushPayloadSection(u, today)
        PushSendsSection(u, on, clk.zone, today)
    }
}

@Composable
internal fun PushServerSection(u: PushUi) {
    val a = LocalActs.current
    val t0 = u.target
    var way by remember(t0) { mutableStateOf(t0.way) }
    var url by remember(t0) { mutableStateOf(t0.url) }
    var host by remember(t0) { mutableStateOf(t0.host) }
    var port by remember(t0) { mutableStateOf(if (t0.port == 0) "" else t0.port.toString()) }
    var tls by remember(t0) { mutableStateOf(t0.tls) }
    var topic by remember(t0) { mutableStateOf(t0.topic) }
    var user by remember(t0) { mutableStateOf(t0.user) }
    var pass by remember(t0) { mutableStateOf<String?>(null) }
    val draft = PushTarget(way, url.trim(), host.trim(), port.toIntOrNull() ?: 0, tls, topic.trim(), user.trim())
    val check = Push.check(draft)
    val typed = if (way == PushWay.WEB) url.isNotBlank() else host.isNotBlank()
    Section("Your server") {
        Segmented(PushWay.entries.map { it.label }, way.ordinal) { way = PushWay.entries[it] }
        if (way == PushWay.WEB) {
            PLabel("Address")
            PField(url, { url = it.replace('\n', ' ') }, "https://your-server/api/webhook/…", "Your server's address")
            PGap(8)
            Note("A Home Assistant webhook address works as it is. Air Live sends one POST of JSON and follows no redirect.")
        } else {
            PLabel("Broker")
            PField(host, { host = it.replace('\n', ' ') }, "192.168.1.20 or broker.example", "Your broker's name or IP address")
            PLabel("Port")
            PField(port, { port = it.filter(Char::isDigit).take(5) }, if (tls) "8883" else "1883", "Port", number = true)
            PGap()
            RowGroup { SwitchRow("TLS", if (tls) "Encrypted" else "Off: only for a broker on your own network", tls) { tls = it } }
            PLabel("Topic")
            PField(topic, { topic = it.replace('\n', ' ') }, Push.TOPIC, "Topic")
            PLabel("User name, if your broker asks for one")
            PField(user, { user = it.replace('\n', ' ') }, "None", "User name")
            PLabel("Password")
            PField(pass ?: "", { pass = it }, if (u.hasPass) "Kept on this phone: type to replace" else "None", "Password", secret = true)
        }
        PGap()
        when (check) {
            is TargetCheck.Ok -> ToneLine(Push.security(draft, check) + " · " + check.host + ":" + check.port, if (check.plain) Tone.WATCH else Tone.GOOD)
            is TargetCheck.Bad -> if (typed) ToneLine(check.why, Tone.LOW)
        }
        PGap()
        FilledButton("Save") { a.out(OutCmd.Push(PushCmd.Save(draft, pass))) }
        if (u.approvedFor != null && !u.approved) { PGap(8); Note("A new server asks for your Send this on the preview again before the daily send goes on.") }
    }
}

@Composable
internal fun PushSecretSection(u: PushUi) {
    val a = LocalActs.current
    @Suppress("DEPRECATION") val clip = LocalClipboardManager.current
    val big = LocalDensity.current.fontScale > 1.5f
    Section("Signing") {
        val once = u.secretOnce
        val tail = u.secretTail
        // C-50 (b): a new secret the phone's key store did not keep
        if (u.secretNotKept) { ToneLine("The phone's key store did not keep the new secret, so nothing changed. Try again in a moment.", Tone.WATCH); PGap(8) }
        when {
            once != null -> {
                T("Your secret, shown this once", AirType.label, color = air.text2)
                PGap(8)
                PMono(Ledger.spaced(once))
                PGap(8)
                Note("Copy it into your server now (the spaces are only for reading). It is kept on this phone only and never shown whole again; a new secret replaces it.")
                PGap(8)
                if (big) {
                    TonalButton("Copy", modifier = Modifier.fillMaxWidth()) { clip.setText(AnnotatedString(once)) }
                    TextButton("I copied it") { a.out(OutCmd.Push(PushCmd.Copied)) }
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    TonalButton("Copy") { clip.setText(AnnotatedString(once)) }
                    Spacer(Modifier.width(8.dp))
                    TextButton("I copied it") { a.out(OutCmd.Push(PushCmd.Copied)) }
                }
            }
            tail != null -> {
                ValueRows(listOf(Triple("Secret", "Made on this phone, kept only here", "…$tail")))
                PGap()
                OutlinedButton("Make a new secret") { a.out(OutCmd.Push(PushCmd.NewSecret)) }
            }
            else -> {
                Note("Air Live signs each send with a secret it makes on this phone. Your server keeps a copy, to check that a send came from your phone, unchanged.")
                PGap()
                FilledButton("Make the secret") { a.out(OutCmd.Push(PushCmd.NewSecret)) }
            }
        }
        PGap(16)
        T("Your server's check", AirType.label, color = air.text2)
        PGap(8)
        if (u.target.way == PushWay.WEB) {
            Note("The signature is HMAC-SHA256 of the exact body under the secret's text, in the header ${Push.HEADER} as sha256= and 64 hex characters:")
            PGap(8)
            PMono(Push.CHECK_WEB)
        } else {
            Note("The payload carries the signed JSON as text in body and its HMAC-SHA256 under the secret's text in sig:")
            PGap(8)
            PMono(Push.CHECK_MQTT)
        }
    }
}

@Composable
internal fun PushPayloadSection(u: PushUi, today: LocalDate) {
    val a = LocalActs.current
    Section("What is sent") {
        RowGroup {
            Push.FIELDS.forEachIndexed { i, (key, words, src) ->
                if (i > 0) Divider()
                ListRow(words, "$key · $src")
            }
        }
        PGap(8)
        Note("With the app's name, the payload's version and the day. A total the day does not have is left out, never sent as 0. Never minutes, places, notes or names.")
        PGap(16)
        val p = u.preview
        val why = u.previewWhy
        when {
            p != null -> {
                T("The exact payload for ${Fmt.date(p.day, today)}", AirType.label, color = air.text2)
                PGap(8)
                PMono(p.wire ?: p.body)
                if (p.missing.isNotEmpty()) { PGap(8); Note("Not in that day's line, so left out: " + p.missing.joinToString("; ") + ".") }
                val c = Push.check(u.target) as? TargetCheck.Ok
                if (p.wire != null && u.target.way == PushWay.WEB && c != null && !c.plain) {
                    PGap(8)
                    Note("Inside HTTPS, Android writes its own Host, Connection and Accept-Encoding lines; the body and the signature are as shown.")
                }
                PGap()
                when {
                    p.wire == null -> Note("Save a server and make the secret first, then show the payload again.")
                    !u.approved -> {
                        FilledButton("Send this") { a.out(OutCmd.Push(PushCmd.SendThis)) }
                        PGap(8)
                        Note("Nothing has been sent yet. Send this sends these bytes now, and from then on the daily send goes to this server by itself.")
                    }
                    else -> {
                        TonalButton("Send it now") { a.out(OutCmd.Push(PushCmd.SendNow)) }
                        PGap(8)
                        Note("Approved for this server: the daily send goes by itself after 08:00.")
                    }
                }
            }
            why != null -> {
                ToneLine(why, Tone.WATCH)
                PGap()
                TonalButton("Show the exact payload") { a.out(OutCmd.Push(PushCmd.Preview)) }
            }
            else -> TonalButton("Show the exact payload") { a.out(OutCmd.Push(PushCmd.Preview)) }
        }
    }
}

@Composable
internal fun PushSendsSection(u: PushUi, on: Boolean, zone: ZoneId, today: LocalDate) {
    Section("Sends") {
        if (u.busy) { ToneLine("Sending now…", null); PGap(8) }
        if (u.log.isEmpty()) EmptyBlock("Nothing sent yet.")
        else {
            val newest = u.log.first()
            val err = u.log.firstOrNull { !it.ok }
            if (!newest.ok) { ToneLine("Last try not sent: ${newest.words}", Tone.LOW); PGap(8) }
            else if (err != null) { Note("Last error, ${PushWords.at(err.at, zone, today)}: ${err.words}"); PGap(8) }
            RowGroup {
                u.log.take(14).forEachIndexed { i, p ->
                    if (i > 0) Divider()
                    ListRow(
                        "${Fmt.date(p.day, today)}'s totals",
                        PushWords.at(p.at, zone, today) + " · " + p.words,
                        pill = if (p.ok) Tone.GOOD to "Sent" else Tone.WATCH to "Not sent",
                    )
                }
            }
        }
        PGap(8)
        if (on) PushWords.job(u.job)?.let { Note(it); PGap(4) }
        Note("Once a day after 08:00, for the day before; at most 4 tries a day, 30 minutes apart. Each send is also a line in the request ledger.")
    }
}
