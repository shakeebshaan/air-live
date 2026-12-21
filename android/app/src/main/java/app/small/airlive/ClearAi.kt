package app.small.airlive

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Visibility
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId

/*
 * 4.1b AI insights in CLEAR: Settings > AI insights, What is sent, Ask your data (I2), the AI card at the foot of
 * Today and "Explain this number" on a history view. Every AI text sits apart from the measured cards and says who
 * wrote it.
 * 4.14: Z8 the never-send switches and "Approve each request" (its sheet: [AiApproveLayer], and a panel where the run was
 * asked), Z7's row to the masked digest file, and Z3's line in the zero-network build (no AI controls at all there).
 */

val AI_IDS = setOf("settings-ai", "ai-sent", "ai")

object AiText {
    const val GROQ_DATA = "Groq says it does not keep API requests by default. It may log a request for up to 30 days to fix " +
        "errors or look into abuse, unless you turn on Zero Data Retention in your Groq account's Data Controls. Groq keeps " +
        "data in the United States. (Groq's \"Your data\" page, read 8 Dec 2026.)"
    const val ALLOWED = "Rounded daily and weekly summaries of your band's numbers (heart rate to 1 bpm, " +
        "HRV to 1 ms, sleep times to 5 min, steps to 100, distance to 0.1 km, calories to 10, SpO2 to 1 %, skin temperature as " +
        "the change from your usual to 0.1 °C, VO2 max to 1), the app's own scores with your usual ranges, and each workout's " +
        "type, length and average and top heart rate. Days go as \"day -1\" and a weekday, never as a date. Age goes as a " +
        "10-year band and weight only as its change per week, and only for a question that needs them."
    const val NEVER = "Never sent: your name, email or phone number, the band's name or any id, any place, route or town, " +
        "the weather's location or your time zone, calendar entries, contacts or texts, app names, notes you typed elsewhere, " +
        "photos, beat-by-beat or minute-by-minute readings, birth date, sex, height or your weight itself."
    const val QUESTION = "A question you type is sent as you write it, with emails, phone numbers, links and dates taken out. " +
        "Don't type names or places."
    const val CHECK = "Every number in an AI point is checked against the numbers sent. A point with a number that does not " +
        "match is left out, never shown. AI points never replace a measured number or one of the app's own scores."

    fun byLine(model: String) = "AI-written by $model (Groq) from your rounded numbers"
    fun left(u: AiUi): String? = u.leftToday?.let { l -> "Groq free tier: ${Fmt.count(l)}" + (u.limitToday?.let { " of ${Fmt.count(it)}" } ?: "") + " requests left today" }
}

@Composable
fun AiScreens(id: String, s: UiState) = when (id) {
    "settings-ai" -> AiSettingsScreen(s)
    "ai-sent" -> AiSentScreen(s)
    else -> AiAskScreen(s)
}

private fun openUrl(ctx: android.content.Context, url: String) {
    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
}

// ---------------------------------------------------------------- Settings > AI insights

@Composable
fun AiSettingsScreen(s: UiState, net: Boolean = NetGate.on) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val u = s.ai
    DetailScreen("AI insights", null) {
        if (!net) {
            // 4.14 Z3: no AI controls in the zero-network build; the digest file is made on the phone, so it stays
            ToneLine(NO_NET_LINE, Tone.NEUTRAL)
            DigestRowSection()
            return@DetailScreen
        }
        T("Plain-word notes on your numbers, written by an AI at Groq with your own free Groq key. Off until you save a key, " +
            "read What is sent and switch it on. Nothing is sent without your tap, apart from the daily read if you switch it on.", AirType.body)
        Section("Your Groq key") {
            if (u.keyEnd == null) {
                // the typed key lives only in this screen's memory (not in saved state) until Save
                var key by remember { mutableStateOf("") }
                val c = air
                BasicTextField(
                    key, { key = it.trim() },
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                        .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = "Groq key" },
                    textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    decorationBox = { inner -> if (key.isEmpty()) T("Paste your key (gsk_…)", AirType.body, color = c.text2); inner() },
                )
                Spacer(Modifier.height(12.dp))
                FilledButton("Save key", Icons.Rounded.Key, Modifier.fillMaxWidth()) { a.ai(AiCmd.SaveKey(key)); key = "" }
                Spacer(Modifier.height(8.dp))
                Note("Get a free key at console.groq.com > API Keys. It is stored encrypted on this phone (Android Keystore), never shown again, never backed up and never in a log.")
                TextButton("Open Groq's key page") { openUrl(ctx, GroqClient.KEYS_PAGE) }
            } else {
                RowGroup { ListRow("Key saved", "Encrypted on this phone", Icons.Rounded.Key, value = "•••• ${u.keyEnd}") }
                Spacer(Modifier.height(12.dp))
                OutlinedButton("Remove key", modifier = Modifier.fillMaxWidth()) { a.ai(AiCmd.RemoveKey) }
            }
            u.keyError?.let { Spacer(Modifier.height(12.dp)); ToneLine(it, Tone.LOW) }
        }
        Section("AI insights") {
            RowGroup {
                SwitchRow("AI insights", when {
                    u.keyEnd == null -> "Save a key first"
                    !u.seenSent -> "Read What is sent first"
                    else -> "Off stops every AI send at once"
                }, u.on, Icons.Rounded.AutoAwesome) { on ->
                    if (on && u.keyEnd != null && !u.seenSent) nav.open("ai-sent") else a.ai(AiCmd.On(on))
                }
                Divider(56.dp)
                SwitchRow("Daily read", "Once a morning, after last night's sleep syncs", u.daily, Icons.Rounded.Schedule) { a.ai(AiCmd.Daily(it)) }
                Divider(56.dp)
                // 4.14 Z8
                SwitchRow("Approve each request", "Every request waits for your Send, with its exact text; the daily read too",
                    s.out.on(AiGroups.APPROVE), Icons.Rounded.HourglassTop) { a.out(OutCmd.Switch(AiGroups.APPROVE, it)) }
            }
            Spacer(Modifier.height(8.dp))
            Note("With Approve each request on, a request not approved within 10 minutes is dropped, never sent.")
        }
        NeverSendSection(s)
        Section("Model") {
            if (u.models.isEmpty()) {
                Note(if (u.keyEnd == null) "The list comes from Groq once your key is saved. The default is the first available of ${AiPrompt.PREFER.take(2).joinToString(" and ")}."
                else if (u.loadingModels) "Reading Groq's model list…" else "Using ${u.modelShown}.")
                if (u.keyEnd != null && !u.loadingModels) TextButton("Load the list from Groq") { a.ai(AiCmd.LoadModels) }
            } else RowGroup {
                u.models.forEachIndexed { i, m ->
                    if (i > 0) Divider()
                    ListRow(m, if (i == 0 && m in AiPrompt.PREFER) "Default" else null, trailing = if (m == u.modelShown) ({ Icon(Icons.Rounded.Check, "Chosen", Modifier.size(24.dp), tint = air.accent) }) else null) {
                        a.ai(AiCmd.Model(m))
                    }
                }
            }
        }
        Section("What is sent") {
            RowGroup {
                ListRow("What is sent", if (!u.seenSent) "Read it once before the first send" else "${u.sent.size} of the last 20 kept on this phone", Icons.Rounded.Visibility, chevron = true) { nav.open("ai-sent") }
                Divider(56.dp)
                // 4.14 Z7: the same mask, as a file you keep; the app sends nothing
                ListRow("Masked digest file", "A row a day, masked like these requests, to paste where you choose", Icons.Rounded.PrivacyTip, chevron = true) { nav.open(X414.ROUTE + "digest") }
            }
            Spacer(Modifier.height(12.dp))
            Note(AiText.GROQ_DATA)
            AiText.left(u)?.let { Spacer(Modifier.height(8.dp)); Note(it) }
        }
    }
}

// ---------------------------------------------------------------- What is sent

@Composable
private fun Mono(text: String) {
    Panel { T(text, AirType.secondary.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null), color = air.text) }
}

@Composable
fun AiSentScreen(s: UiState) {
    val a = LocalActs.current
    val ctx = LocalContext.current
    val u = s.ai
    LaunchedEffect(Unit) { a.ai(AiCmd.OpenSent) }
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    DetailScreen("What is sent", null) {
        RowGroup {
            SwitchRow("AI sends", if (u.keyEnd == null) "Save a key in AI insights first" else "Off stops every AI request at once", u.on, Icons.Rounded.AutoAwesome) { a.ai(AiCmd.On(it)) }
        }
        Section("What may leave the phone") {
            T(AiText.ALLOWED, AirType.body); Spacer(Modifier.height(12.dp))
            T(AiText.NEVER, AirType.body); Spacer(Modifier.height(12.dp))
            T(AiText.QUESTION, AirType.body); Spacer(Modifier.height(12.dp))
            T(AiText.CHECK, AirType.body)
        }
        // 4.14 Z8: the groups the switches keep out, on top of the fixed mask
        Section("Kept out by your switches") {
            val off = AiGroups.named(AiGroups.offIn(s.out))
            if (off.isEmpty()) Note("None: every group on the list above may be sent. Never send, in AI insights, keeps a group out of every request.")
            else {
                ValueRows(off.map { Triple(it.name, it.what, "Never sent") })
                Spacer(Modifier.height(8.dp))
                Note("Left out of every request, the daily read, Ask your data and the masked digest file, on top of the fixed mask. The next request below is already without them.")
            }
            if (s.out.on(AiGroups.APPROVE)) { Spacer(Modifier.height(8.dp)); Note("Approve each request is on: each request waits for your Send with its exact text.") }
        }
        Section("Groq and your data") {
            T(AiText.GROQ_DATA, AirType.body)
            TextButton("Read Groq's page") { openUrl(ctx, GroqClient.DOCS_DATA) }
        }
        Section("The next request") {
            Note("For \"${AiQuestions.text(AiQuestions.WEEK)}\" with ${u.modelShown}. Your numbers in it:")
            Spacer(Modifier.height(8.dp))
            Mono(u.previewData ?: "Building it from your numbers…")
            Spacer(Modifier.height(12.dp))
            Note("Exactly as sent to ${GroqClient.BASE}/chat/completions. The key goes in a separate header, never in here:")
            Spacer(Modifier.height(8.dp))
            Mono(u.previewBody ?: "…")
        }
        Section("Sent, kept on this phone") {
            if (u.sent.isEmpty()) Note("Nothing sent yet. The last 20 requests are kept here, each one viewable and deletable.")
            else {
                RowGroup {
                    u.sent.forEachIndexed { i, x ->
                        if (i > 0) Divider()
                        ListRow(x.question, sentTime(x.at), chevron = open != x.id) { open = if (open == x.id) null else x.id }
                        if (open == x.id) {
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                Mono(x.body)
                                TextButton("Delete this one") { a.ai(AiCmd.DeleteSent(x.id)); open = null }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton("Delete all ${u.sent.size}", modifier = Modifier.fillMaxWidth()) { a.ai(AiCmd.DeleteSent(null)) }
            }
        }
    }
}

private fun sentTime(at: Long): String {
    val t = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    return Fmt.date(t.toLocalDate()) + " · " + Fmt.clock(t.toLocalTime())
}

// ---------------------------------------------------------------- Ask your data (I2) and the preset questions

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiAskScreen(s: UiState, net: Boolean = NetGate.on) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.ai
    DetailScreen("Ask your data", null) {
        if (!net) { ToneLine(NO_NET_LINE, Tone.NEUTRAL); return@DetailScreen }
        if (!u.ready) {
            EmptyBlock(
                if (u.keyEnd == null) "AI insights are off. They need your own free Groq key." else if (!u.seenSent) "Read What is sent once, then switch AI insights on." else "AI insights are off.",
                CardAction("Open AI insights") { nav.open("settings-ai") },
            )
            return@DetailScreen
        }
        Section("Ask") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (id in AiQuestions.PRESETS) Chip(AiQuestions.text(id), u.answers[id] != null) { a.ai(AiCmd.Ask(AiQ.Preset(id))) }
            }
            Spacer(Modifier.height(12.dp))
            AskBox()
        }
        for (h in u.held) HeldPanel(h)
        for (k in u.busy) Panel { T(qLabel(k), AirType.titleS); Spacer(Modifier.height(8.dp)); Note("Asking Groq…") }
        for ((k, e) in u.errors) Panel { T(qLabel(k), AirType.titleS); Spacer(Modifier.height(8.dp)); ToneLine(e, Tone.LOW) }
        for (ans in u.answers.values.sortedByDescending { it.at }) AnswerPanel(ans)
        AiText.left(u)?.let { Note(it) }
    }
}

/** A question key as a title: a preset's words, "Your question", or "Explain: <number>". */
private fun qLabel(k: String): String = when {
    k.startsWith("ask:") -> "Your question"
    k.startsWith("explain:") -> "Explain: " + plainName(AiMask.nameOf(k.removePrefix("explain:")))
    else -> AiQuestions.text(k)
}

@Composable
private fun AskBox() {
    val a = LocalActs.current
    val c = air
    // the question stays in memory only; it is cleaned before it is sent
    var q by remember { mutableStateOf("") }
    val today = java.time.LocalDate.now(LocalClock.current)
    val clean = remember(q, today) { QuestionGuard.clean(q, today) }
    T("Or ask in your own words", AirType.label, color = c.text2)
    Spacer(Modifier.height(4.dp))
    BasicTextField(
        q, { if (it.length <= QuestionGuard.MAX) q = it },
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
            .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = "Your question" },
        textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), maxLines = 4,
        decorationBox = { inner -> if (q.isEmpty()) T("Why was Tuesday a bad day?", AirType.body, color = c.text2); inner() },
    )
    if (q.isNotBlank() && clean != q.trim().replace(Regex("\\s+"), " ")) { Spacer(Modifier.height(6.dp)); Note("Will be sent as: $clean") }
    Spacer(Modifier.height(6.dp))
    Note(AiText.QUESTION)
    Spacer(Modifier.height(12.dp))
    FilledButton("Ask", Icons.Rounded.AutoAwesome, Modifier.fillMaxWidth()) { if (q.isNotBlank()) { a.ai(AiCmd.AskText(q)); q = "" } }
}

@Composable
fun AnswerPanel(ans: AiAnswer, title: Boolean = true) {
    val nav = LocalNav.current
    Panel {
        if (title) { T(ans.question, AirType.titleS, Modifier.semantics { heading() }); Spacer(Modifier.height(4.dp)) }
        AiByLine(ans.model)
        Spacer(Modifier.height(12.dp))
        AnswerPoints(ans)
        Spacer(Modifier.height(4.dp))
        TextButton("What was sent") { nav.open("ai-sent") }
    }
}

@Composable
fun AiByLine(model: String, icon: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon) { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp), tint = air.text2); Spacer(Modifier.width(6.dp)) }
        T(AiText.byLine(model), AirType.secondary, color = air.text2)
    }
}

@Composable
private fun AnswerPoints(ans: AiAnswer, max: Int = Int.MAX_VALUE) {
    if (ans.points.isEmpty()) T("No point passed the number check, so nothing is shown.", AirType.body, color = air.text2)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (p in ans.points.take(max)) Row {
            T("•", AirType.body, Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                T(p.text, AirType.body)
                if (p.metrics.isNotEmpty()) Note("Rests on: " + p.metrics.joinToString(", ") { plainName(AiMask.nameOf(it)) })
            }
        }
    }
    if (ans.dropped > 0) { Spacer(Modifier.height(8.dp)); Note("${ans.dropped} ${if (ans.dropped == 1) "point was" else "points were"} left out: a number in it did not match your data, or it read like medical advice.") }
}

/** "Resting heart rate" -> "resting heart rate"; names with capitals inside (HRV, SpO2, VO2 max) stay as they are. */
internal fun plainName(n: String): String = if (n.count { it.isUpperCase() } >= 2) n else n.lowercase(java.util.Locale.UK)

// ---------------------------------------------------------------- the AI card on Today (apart from the measured cards)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiTodayCard(s: UiState) {
    val u = s.ai
    // 4.14 Z3: simply absent in the zero-network build
    if (u.keyEnd == null || !u.on || !NetGate.on) return
    val a = LocalActs.current
    val nav = LocalNav.current
    T("Written by AI", AirType.titleS, Modifier.padding(top = 12.dp).semantics { heading() }, air.text2)
    val ans = u.answers[AiQuestions.TODAY] ?: u.answers.values.maxByOrNull { it.at }
    Column(
        Modifier.fillMaxWidth().clip(Radius.card).border(1.dp, air.outline, Radius.card).background(air.bg)
            .clickable(onClickLabel = "Open Ask your data", role = Role.Button) { nav.open("ai") }.padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T("AI read", AirType.titleS, Modifier.weight(1f))
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
        }
        Spacer(Modifier.height(4.dp))
        AiByLine(u.modelShown, icon = false)
        Spacer(Modifier.height(12.dp))
        when {
            u.held.isNotEmpty() && ans == null -> Note("Waiting for your approval: open it to read the request and send it.")
            u.busy.isNotEmpty() && ans == null -> Note("Asking Groq…")
            ans != null -> { T(ans.question, AirType.bodyStrong); Spacer(Modifier.height(8.dp)); AnswerPoints(ans, max = 3) }
            else -> Note("Ask about your week, last night or your recovery. Only rounded numbers are sent.")
        }
        u.errors.values.firstOrNull()?.let { Spacer(Modifier.height(8.dp)); ToneLine(it, Tone.LOW) }
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (id in AiQuestions.PRESETS) Chip(AiQuestions.chip(id), u.answers[id] != null) { a.ai(AiCmd.Ask(AiQ.Preset(id))) }
        }
    }
}

// ---------------------------------------------------------------- Explain this number (a history view)

@Composable
fun AiExplainBlock(key: String, s: UiState) {
    val u = s.ai
    if (u.keyEnd == null || !u.on || s.past || !NetGate.on) return
    val a = LocalActs.current
    val q = AiQ.Explain(key)
    Column(Modifier.fillMaxWidth().clip(Radius.card).border(1.dp, air.outline, Radius.card).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T("Explain this number", AirType.titleS, Modifier.semantics { heading() })
        }
        Spacer(Modifier.height(4.dp))
        AiByLine(u.modelShown, icon = false)
        Spacer(Modifier.height(12.dp))
        val ans = u.answers[q.key]
        val held = u.held.firstOrNull { it.qKey == q.key }
        val group = AiGroups.of(key).takeIf { it in AiGroups.offIn(s.out) }?.let { AiGroups.byId[it] }
        when {
            ans != null -> AnswerPoints(ans)
            held != null -> HeldPanel(held, title = false)
            group != null -> Note("Not sent: ${plainName(AiMask.nameOf(key))} is in ${group.name}, a group you keep out (Never send, in AI insights).")
            q.key in u.busy -> Note("Asking Groq…")
            else -> {
                Note("Sends only this number's rounded days and weeks, with your usual range.")
                u.errors[q.key]?.let { Spacer(Modifier.height(8.dp)); ToneLine(it, Tone.LOW) }
                Spacer(Modifier.height(12.dp))
                TonalButton("Explain with AI", Icons.Rounded.AutoAwesome) { a.ai(AiCmd.Ask(q)) }
            }
        }
    }
}

// ---------------------------------------------------------------- 4.14 Z8: never send, and approving each request

/** Settings > AI insights: one switch per group of the allow-list; on = the group never leaves the phone. */
@Composable
fun NeverSendSection(s: UiState) {
    val a = LocalActs.current
    val off = AiGroups.offIn(s.out)
    Section("Never send") {
        Note("Switch a group on to keep it out of every request, on top of the fixed mask: the taps, Ask your data, Explain this number, the daily read and the masked digest file.")
        Spacer(Modifier.height(12.dp))
        RowGroup {
            // no icons: the switch says on or off, and the eleven names line up
            AiGroups.ALL.forEachIndexed { i, g ->
                if (i > 0) Divider()
                SwitchRow(g.name, g.what, g.id in off) { a.out(OutCmd.Switch(AiGroups.pref(g.id), it)) }
            }
        }
        if (off.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Note("${off.size} of ${AiGroups.ALL.size} groups kept out. A question that needs only those is not sent, and says why.")
        }
    }
}

/** Z7's row where the AI controls are absent (the zero-network build). */
@Composable
private fun DigestRowSection() {
    val nav = LocalNav.current
    Section("Masked digest file") {
        RowGroup {
            ListRow("Masked digest file", "A row a day, masked by the AI insights' rules, made on this phone", Icons.Rounded.PrivacyTip, chevron = true) { nav.open(X414.ROUTE + "digest") }
        }
    }
}

/** A held request where it was asked: what it is, when it drops, Read and send (the sheet) or Don't send. */
@Composable
fun HeldPanel(h: AiHeld, title: Boolean = true) {
    val a = LocalActs.current
    val host = LocalSheetHost.current
    Panel {
        if (title) { T(qLabel(h.qKey), AirType.titleS, Modifier.semantics { heading() }); Spacer(Modifier.height(4.dp)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.HourglassTop, null, Modifier.size(20.dp), tint = air.text2)
            Spacer(Modifier.width(6.dp))
            T("Waiting for your approval until ${heldClock(h.until)}", AirType.body, color = air.text2)
        }
        Spacer(Modifier.height(4.dp))
        Note("Not sent yet. ${Fmt.count(h.body.length)} characters to ${h.model}; dropped if not approved by then.")
        Spacer(Modifier.height(12.dp))
        TonalButton("Read and send", Icons.Rounded.Visibility, Modifier.fillMaxWidth()) { host?.open { close -> AiApproveContent(h, close) } }
        Spacer(Modifier.height(4.dp))
        TextButton("Don't send") { a.ai(AiCmd.Approve(h.id, false)) }
    }
}

/** A long request text in a box of its own height that scrolls inside the sheet (so Send stays in reach). */
@Composable
private fun HeldText(text: String) {
    Column(
        Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(Radius.card).background(air.surface)
            .verticalScroll(rememberScrollState()).padding(16.dp),
    ) { T(text, AirType.secondary.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null), color = air.text) }
}

private fun heldClock(t: Long): String = Fmt.clock(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalTime())

/** The approval sheet's content: the exact request text, Send / Don't send. */
@Composable
fun AiApproveContent(h: AiHeld, close: () -> Unit) {
    val a = LocalActs.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        T("Send this request?", AirType.titleL, Modifier.semantics { heading() })
        Spacer(Modifier.height(8.dp))
        T(h.question, AirType.bodyStrong)
        Spacer(Modifier.height(4.dp))
        Note("To ${GroqClient.BASE}/chat/completions with ${h.model}. Not approved by ${heldClock(h.until)} = dropped, never sent.")
        Spacer(Modifier.height(16.dp))
        T("Your numbers in it", AirType.titleS)
        Spacer(Modifier.height(8.dp))
        HeldText(h.data)
        Spacer(Modifier.height(16.dp))
        T("Exactly as it would be sent", AirType.titleS)
        Spacer(Modifier.height(4.dp))
        Note("${Fmt.count(h.body.length)} characters. The key goes in a separate header, never in here.")
        Spacer(Modifier.height(8.dp))
        HeldText(h.body)
        Spacer(Modifier.height(16.dp))
        FilledButton("Send", Icons.AutoMirrored.Rounded.Send, Modifier.fillMaxWidth()) { a.ai(AiCmd.Approve(h.id, true)); close() }
        Spacer(Modifier.height(8.dp))
        OutlinedButton("Don't send", Icons.Rounded.Block, Modifier.fillMaxWidth()) { a.ai(AiCmd.Approve(h.id, false)); close() }
    }
}

/**
 * The approval sheet at the app's root (ClearApp's Tabs box calls it after MomentsLayer): it opens by itself on the
 * oldest held request wherever you are (the daily read can be held while another tab is open). Closing it without a
 * choice leaves the request held; the panel where it was asked has Read and send.
 */
@Composable
fun BoxScope.AiApproveLayer(s: UiState) {
    val h = s.ai.held.firstOrNull()
    var closed by rememberSaveable { mutableStateOf<Long?>(null) }
    Sheet(visible = h != null && closed != h.id, onClose = { closed = h?.id }) { h?.let { AiApproveContent(it) { closed = it.id } } }
}
