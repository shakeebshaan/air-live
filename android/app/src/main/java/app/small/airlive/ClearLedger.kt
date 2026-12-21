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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/*
 * Air Live 4.14 fork B on screen: Settings > Privacy and licences > Network requests (Z4 the ledger row, Z3 this build's line,
 * Z5 check this copy), "x414:ledger" (every request by day and kind, search), "x414:ledger/<day>/<kind>" (its lines) and
 * "x414:verify" (this copy's certificate and file checksum, and where to compare them).
 */

private val LEDGER_INFO = InfoText(
    what = "Every request Air Live made to the Internet, one line each: when, what it was for, the address and exactly what was sent.",
    how = "Each request writes its line just before it connects, at the place in the app that makes it, so nothing goes out without " +
        "one. Keys, sign-in tokens and passwords are named, never copied. The lines are grouped by day and kind; tap a kind for its " +
        "lines, or search all of them.",
    from = "Air Live's own requests on this phone, counted as they happen.",
    good = "Your Wi-Fi (the TV page, room lights) and Bluetooth (the band, a strap) are not the Internet and are not listed. The " +
        "zero-network build has no Internet permission at all: its list stays empty, or shows a request it held back.",
)

private val VERIFY_INFO = InfoText(
    what = "Two fingerprints of the copy of Air Live on this phone, to compare with the ones on the release page.",
    how = "The signing certificate's SHA-256 comes from Android's record of who signed this copy. The file's SHA-256 is worked out " +
        "from the installed APK, byte by byte, when you tap.",
    from = "This phone: Android's package manager and the installed file.",
    good = "Both must match the release page exactly. The certificate is the same for every release signed with the same key; the " +
        "file's checksum matches only the one download it came from.",
)

/** Settings > Privacy and licences, after the Z1 switch: Z4 the ledger row (opens x414:ledger), Z3 this build's network, Z5 check this copy (a Section of its own). */
@Composable
fun LedgerSection(s: UiState) {
    val nav = LocalNav.current
    val today = LocalDate.now(LocalClock.current)
    val u = s.out.ledger
    val net = NetGate.on
    Section("Network requests") {
        RowGroup {
            ListRow("Request ledger", Ledger.rowWords(u, today), Icons.Rounded.Public, chevron = true) { nav.open(X414.ROUTE + "ledger") }
            Divider(56.dp)
            ListRow(Ledger.buildWords(net), icon = if (net) Icons.Rounded.Wifi else Icons.Rounded.WifiOff)
            Divider(56.dp)
            ListRow("Check this copy", "Its signing certificate and file checksum, to compare with the release page", Icons.Rounded.VerifiedUser, chevron = true) {
                nav.open(X414.ROUTE + "verify")
            }
        }
    }
}

/** "x414:ledger..." and "x414:verify" screens. */
@Composable
fun LedgerScreen(id: String, s: UiState) {
    when {
        id == "ledger" -> LedgerHome(s)
        id.startsWith("ledger/") -> LedgerLinesScreen(id.removePrefix("ledger/"), s)
        id.startsWith("verify") -> VerifyScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

private fun ledgerDay(d: LocalDate, today: LocalDate): String = when (d) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> Fmt.date(d, today)
}

private fun ledgerClock(t: Long, zone: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime())

private fun ledgerGroupWords(g: LedgerGroup, zone: ZoneId): String {
    val span = if (g.count == 1 || ledgerClock(g.first, zone) == ledgerClock(g.last, zone)) ledgerClock(g.first, zone) else "${ledgerClock(g.first, zone)} to ${ledgerClock(g.last, zone)}"
    return if (g.held > 0) "$span · ${Fmt.count(g.held)} held back" else span
}

@Composable
private fun Mono(text: String) {
    Panel { T(text, AirType.secondary.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null), color = air.text) }
}

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable
private fun LedgerHome(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val clk = LocalClock.current
    val today = LocalDate.now(clk)
    val zone = clk.zone
    val u = s.out.ledger
    val c = air
    var query by rememberSaveable { mutableStateOf(u.find?.query.orEmpty()) }
    var all by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (query.trim() == u.find?.query) return@LaunchedEffect
        delay(400)
        a.out(OutCmd.Ledger(LedgerCmd.Find(query)))
    }
    DetailScreen("Request ledger", LEDGER_INFO) {
        if (!NetGate.on) ToneLine(Ledger.buildWords(false), Tone.GOOD)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(24.dp), tint = c.text2)
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                query, { query = it.replace('\n', ' ').take(80) },
                Modifier.weight(1f).padding(vertical = 16.dp).semantics { contentDescription = "Search every request" },
                textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), singleLine = true,
                decorationBox = { inner -> Box { if (query.isEmpty()) T("Search: a host, a kind, a word sent", AirType.body, color = c.text2); inner() } },
            )
            if (query.isNotEmpty()) TextButton("Clear") { query = "" }
        }
        val f = u.find
        if (query.isNotBlank()) {
            Section("Found") {
                when {
                    f == null || f.query != query.trim() || f.busy -> Note("Searching every line…")
                    f.total == 0 -> EmptyBlock("No request matches \"${f.query}\".")
                    else -> {
                        Note(if (f.total > f.lines.size) "${Ledger.count(f.total)} match; the newest ${Fmt.count(f.lines.size)} are shown." else "${Ledger.count(f.total)} match.")
                        Gap(8)
                        RowGroup {
                            f.lines.forEachIndexed { i, l ->
                                if (i > 0) Divider()
                                LineRow(l, today, zone)
                            }
                        }
                    }
                }
            }
            return@DetailScreen
        }
        val days = Ledger.days(u.groups)
        if (days.isEmpty()) {
            EmptyBlock(
                if (NetGate.on) "Empty until you switch on something that goes online: the street map, the weather, the offline map download, the Google account, AI insights or the push to your own server."
                else "Nothing has gone online: this build cannot. A request a part of the app would have made shows here as held back.",
            )
        } else {
            for ((d, gs) in if (all) days else days.take(Ledger.DAYS)) {
                Section(ledgerDay(d, today)) {
                    val n = gs.sumOf { it.count }
                    Note("${Ledger.count(n)} · ${if (gs.size == 1) "1 kind" else "${gs.size} kinds"}")
                    Gap(8)
                    RowGroup {
                        gs.forEachIndexed { i, g ->
                            if (i > 0) Divider()
                            ListRow(g.kind, ledgerGroupWords(g, zone), value = Fmt.count(g.count), chevron = true) { nav.open(X414.ROUTE + "ledger/${g.date}/${g.kind}") }
                        }
                    }
                }
            }
            if (!all && days.size > Ledger.DAYS) TextButton("Show ${Fmt.count(days.size - Ledger.DAYS)} older days") { all = true }
        }
        Section("Not in this list") { Note(Ledger.LOCAL) }
        Section("Kept on this phone") {
            Note("Every line stays on this phone until you delete it here or with Delete all history. The ledger itself is never sent anywhere.")
            if (u.total > 0) {
                Gap()
                if (!ask) OutlinedButton("Delete the ledger", Icons.Rounded.Delete) { ask = true }
                else {
                    Note("Delete all ${Ledger.count(u.total)}? This cannot be undone.")
                    Gap(8)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton("Keep them") { ask = false }
                        Spacer(Modifier.width(8.dp))
                        FilledButton("Delete") { a.out(OutCmd.Ledger(LedgerCmd.Forget)); ask = false }
                    }
                }
            }
        }
    }
}

/** One request: its time and method, the address, what was sent; held back = the zero-network build stopped it. */
@Composable
private fun LineRow(l: NetLine, today: LocalDate?, zone: ZoneId) {
    val t = Instant.ofEpochMilli(l.at).atZone(zone)
    val time = String.format(Locale.US, "%02d:%02d:%02d", t.hour, t.minute, t.second)
    val head = buildString {
        if (today != null) append(ledgerDay(t.toLocalDate(), today)).append(' ')
        append(time).append(" · ").append(l.method)
        if (today != null) append(" · ").append(l.kind)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(head, AirType.label, Modifier.weight(1f), air.text2)
            if (!l.went) { Spacer(Modifier.width(8.dp)); StatusPill(Tone.NEUTRAL, "Held back") }
        }
        Spacer(Modifier.height(4.dp))
        T(l.address, AirType.secondary.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null), color = air.text)
        Spacer(Modifier.height(4.dp))
        T((if (l.went) "Sent: " else "Not sent, would have been: ") + l.sent.ifEmpty { Ledger.ADDRESS_ONLY }, AirType.secondary, color = air.text2)
    }
}

@Composable
private fun LedgerLinesScreen(rest: String, s: UiState) {
    val a = LocalActs.current
    val clk = LocalClock.current
    val today = LocalDate.now(clk)
    val date = try { LocalDate.parse(rest.substringBefore('/')) } catch (_: Exception) { null }
    val kind = rest.substringAfter('/', "")
    if (date == null || kind.isEmpty()) {
        DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
        return
    }
    LaunchedEffect(rest) { a.out(OutCmd.Ledger(LedgerCmd.Open(date, kind))) }
    val u = s.out.ledger
    val o = u.open?.takeIf { it.date == date && it.kind == kind }
    val g = u.groups.firstOrNull { it.date == date && it.kind == kind }
    DetailScreen(kind, null) {
        Column {
            T(ledgerDay(date, today), AirType.titleM)
            g?.let { Note(Ledger.count(it.count) + if (it.held > 0) " · ${Fmt.count(it.held)} held back by the zero-network build" else "") }
        }
        when {
            o == null || o.busy -> Note("Reading the ledger…")
            o.lines.isEmpty() -> EmptyBlock("No lines kept for this day and kind.")
            else -> RowGroup {
                o.lines.forEachIndexed { i, l ->
                    if (i > 0) Divider()
                    LineRow(l, null, clk.zone)
                }
            }
        }
        if (o != null && o.more > 0) Note("${Fmt.count(o.more)} older lines of this day are kept but not shown here: search finds them.")
    }
}

@Composable
private fun VerifyScreen(s: UiState) {
    val a = LocalActs.current
    val k = s.out.ledger.check
    LaunchedEffect(Unit) { a.out(OutCmd.Ledger(LedgerCmd.CheckCopy)) }
    DetailScreen("Check this copy", VERIFY_INFO) {
        Section("This copy") {
            ValueRows(listOf(
                Triple("Version", null, k.version.ifEmpty { "–" }),
                Triple("Build", if (NetGate.on) "Can go online when you switch a feature on" else "No Internet permission", if (NetGate.on) "Standard" else "Zero-network"),
            ))
            Gap(16)
            T("Signing certificate, SHA-256", AirType.label, color = air.text2)
            Gap(8)
            val cert = k.cert
            if (cert != null) Mono(Ledger.spaced(cert)) else Panel { T(k.certWhy ?: "Reading Android's record…", AirType.body, color = air.text2) }
            if (cert != null && k.certWhy != null) { Gap(8); Note(k.certWhy) }
        }
        Section("The installed file") {
            val sha = k.apkSha
            when {
                sha != null -> {
                    T("APK file, SHA-256", AirType.label, color = air.text2)
                    Gap(8)
                    Mono(Ledger.spaced(sha))
                    Gap(8)
                    Note("Worked out on this phone from the installed file" + (k.apkBytes?.let { ", ${String.format(Locale.US, "%.1f", it / 1_000_000.0)} MB" } ?: "") + ". Nothing was sent.")
                    k.apkWhy?.let { Gap(8); ToneLine(it, Tone.WATCH) }
                }
                k.apkBusy -> Panel { T("Reading the installed file…", AirType.body, color = air.text2) }
                else -> {
                    k.apkWhy?.let { ToneLine(it, Tone.WATCH); Gap(8) }
                    TonalButton("Work out the file's SHA-256") { a.out(OutCmd.Ledger(LedgerCmd.HashApk)) }
                    Gap(8)
                    Note("Reads the installed APK once, on this phone; a few seconds. Nothing is sent.")
                }
            }
        }
        Section("Where to compare") {
            RowGroup {
                ListRow("SHA256SUMS", "On the release page: the APK file's SHA-256. It matches the file's number above when you installed from that file.")
                Divider()
                ListRow("signer.txt", "On the release page: the signing certificate's SHA-256. A different one means someone else signed this copy.")
                Divider()
                ListRow("VERIFY.md", "The same check on a computer, in three lines: sha256sum and apksigner.")
            }
            Gap(8)
            Note("The spaces are only for reading: compare every character.")
        }
    }
}
