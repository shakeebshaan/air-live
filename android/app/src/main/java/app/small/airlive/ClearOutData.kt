package app.small.airlive

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* Air Live 4.3, fork DATA: H11 share cards, H12 export, H19 Health Connect write-back, I5 NFC tags (CLEAR screens). */

/** Settings > Outside the app: H11 share cards, I5 NFC tags. */
@Composable
fun DataShareSection(s: UiState) {
    val nav = LocalNav.current
    val nfc = s.out.data.nfc
    Section("Share and tags") {
        RowGroup {
            ListRow("Share cards", "A picture or a 10-second clip of today, yesterday, your week or a workout", Icons.Rounded.IosShare, chevron = true) { nav.open("out:data/share") }
            Divider(56.dp)
            ListRow(
                "NFC tag buttons",
                when {
                    nfc.has == false -> "This phone has no NFC"
                    !nfc.enabled -> "NFC is off on this phone"
                    else -> "Tap the phone on a tag to start bedtime, a workout or focus"
                },
                Icons.Rounded.Nfc, chevron = true,
            ) { nav.open("out:data/nfc") }
        }
        Spacer(Modifier.height(8.dp))
        Note("Cards are made on this phone and leave it only when you tap Share. A tag holds only a link that opens Air Live, no health data.")
    }
}

/** Settings > Band and data: H12 export everything, H19 write sessions to Health Connect. */
@Composable
fun DataOutSection(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val d = s.out.data
    val ex = d.export
    val sdk = android.os.Build.VERSION.SDK_INT
    Section("Export everything") {
        RowGroup {
            ListRow(
                if (ex.running) "Exporting…" else "Export now",
                ex.lastAt?.let { "Last: ${whenWords(it, clock)} · ${Fmt.count(ex.files)} files · ${outSizeWords(ex.bytes)}" } ?: "Not exported yet",
                Icons.Rounded.Download, chevron = !ex.running,
            ) { if (!ex.running) a.out(OutCmd.Data(DataOutCmd.ExportNow)) }
            Divider(56.dp)
            // round 7 C-173: below Android 10 there is no nightly export (its zip would sit where no app can reach it): the row says so
            if (ExportPlan.nightOk(sdk)) SwitchRow("Every night", "Once a day while the phone charges", s.out.on("h12.night"), Icons.Rounded.Schedule) { a.out(OutCmd.Data(DataOutCmd.Night(it))) }
            else ListRow("Every night", "Not on Android 9 and older: they give apps no Downloads folder, so Export now opens the share sheet instead", Icons.Rounded.Schedule)
        }
        ex.error?.let { Spacer(Modifier.height(8.dp)); ToneLine(it, Tone.WATCH) }
        Spacer(Modifier.height(8.dp))
        Note(
            "One zip file in ${ex.where ?: ExportPlan.whereFirst(sdk)}: your days, heart minutes, live seconds, recordings (CSV and GPX), trails, " +
                "places, notes and test results, with a README naming each file. Your Groq key and the band buzz keys are never in it" +
                (if (ex.skipped > 0) " (${ex.skipped} files left out last time: keys, the AI insights' files, settings and caches)" else "") +
                ". The newest ${ExportPlan.KEEP} exports are kept; nothing is uploaded.",
        )
    }
    HcWriteSection(s)
}

@Composable
private fun HcWriteSection(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val hc = s.out.data.hc
    val on = s.out.on("h19.on")
    var confirm by remember { mutableStateOf(false) }
    Section("Write sessions to Health Connect") {
        RowGroup {
            SwitchRow("Write my sessions", "Recorded GPS workouts and breathing coach rounds", on, Icons.Rounded.HealthAndSafety) { a.out(OutCmd.Data(DataOutCmd.HcOn(it))) }
            if (on && hc.granted == true) {
                Divider(56.dp)
                ListRow(
                    "Written by Air Live",
                    // the time sits in the line, not as a value: a value squeezes the words at large text
                    "${hc.recordings} recording${if (hc.recordings == 1) "" else "s"} · ${hc.breaths} breathing round${if (hc.breaths == 1) "" else "s"}" +
                        (if (hc.busy) " · writing now" else hc.lastAt?.let { " · last ${whenWords(it, clock)}" } ?: ""),
                    Icons.Rounded.TaskAlt,
                )
            }
            if (hc.recordings + hc.breaths > 0) {
                Divider(56.dp)
                ListRow(
                    if (confirm) "Tap again to remove ${hc.recordings + hc.breaths}" else "Remove what Air Live wrote",
                    "Deletes only Air Live's own records",
                    Icons.Rounded.DeleteOutline,
                ) { if (confirm) { confirm = false; a.out(OutCmd.Data(DataOutCmd.HcRemove)) } else confirm = true }
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            on && !hc.available -> ToneLine("This phone has no Health Connect that Air Live can write to.", Tone.WATCH)
            on && hc.granted == false -> {
                ToneLine("Health Connect has not allowed Air Live to write exercise yet.", Tone.WATCH)
                Spacer(Modifier.height(8.dp))
                TonalButton("Allow in Health Connect") { a.out(OutCmd.Data(DataOutCmd.HcOn(true))) }
                Spacer(Modifier.height(8.dp))
            }
            else -> {}
        }
        hc.error?.let { ToneLine(it, Tone.WATCH); Spacer(Modifier.height(8.dp)) }
        if (on && hc.granted == true && !hc.route) { Note("Routes are left out: the exercise route permission is off in Health Connect."); Spacer(Modifier.height(8.dp)) }
        if (on && !hc.mindful) { Note("This phone's Health Connect cannot hold mindfulness sessions yet, so breathing rounds are not written."); Spacer(Modifier.height(8.dp)) }
        Note(
            "Each recording becomes an exercise session with its route (walk, run or ride when the phone saw you doing it, else " +
                "workout); each breathing round a mindfulness session as long as the seconds with a band reading. Air Live writes " +
                "only its own records, under its own ids, so writing again replaces them; it never changes Google Health's. Other " +
                "apps you let into Health Connect can then read them.",
        )
    }
}

/** "out:data/<name>". */
@Composable
fun DataOutScreen(name: String, s: UiState) = when (name) {
    "share" -> ShareCardsScreen(s)
    "nfc" -> NfcScreen(s)
    else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
}

// ---------------------------------------------------------------- H11

@Composable
private fun ShareCardsScreen(s: UiState) {
    val a = LocalActs.current
    val ctx = LocalContext.current
    val clock = LocalClock.current
    val dark = LocalDark.current
    val today = DayClock.today(clock) // 5.2 V10 (B11): the day you lived (the merged heart day's)
    val kind = CardKind.entries.firstOrNull { it.name == s.out.pref("h11.kind") } ?: CardKind.TODAY
    val recs = s.sessions.sortedByDescending { it.start }.take(4)
    val pick = recs.firstOrNull { it.start.toString() == s.out.pref("h11.rec") } ?: recs.firstOrNull()
    val days = LocalHeartDays.current
    var yHeart by remember { mutableStateOf<HeartDay?>(null) }
    var pts by remember(pick?.start) { mutableStateOf(if (pick != null && pick.start == s.shownSession && s.track.size >= 2) s.track else emptyList()) }
    if (kind == CardKind.YESTERDAY) LaunchedEffect(today, days) { yHeart = withContext(Dispatchers.IO) { try { days?.day(today.minusDays(1)) } catch (_: Exception) { null } } }
    if (kind == CardKind.WORKOUT && pick != null && pts.isEmpty()) LaunchedEffect(pick.start) {
        pts = withContext(Dispatchers.IO) {
            if (Demo.on(s.out)) emptyList() else try { File(ctx.filesDir, "tracks/${pick.file}").takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty() } catch (_: Exception) { emptyList() }
        }
    }
    val poster = remember(kind, today, s.history, s.heartToday, s.insight, yHeart, pick, pts, s.zones) {
        when (kind) {
            CardKind.TODAY -> Posters.today(s, today)
            CardKind.YESTERDAY -> Posters.yesterday(s.insight?.year?.firstOrNull { it.date == today.minusDays(1) }, yHeart, s.zones, today.minusDays(1))
            CardKind.WEEK -> Posters.week(s.insight?.year.orEmpty(), today)
            CardKind.WORKOUT -> pick?.let { m ->
                val t = HcPlan.exerciseType(s.marks, m.start, m.end)
                Posters.workout(m, pts, s.zones, clock.zone, if (t == HcPlan.OTHER) "Recording" else HcPlan.typeWords(t).replaceFirstChar { it.uppercase(Locale.UK) })
            }
        }
    }
    val fonts = remember { PosterDraw.Fonts.of(ctx) }
    val image = remember(poster, dark) { poster?.let { PosterDraw.bitmap(it, dark, fonts).asImageBitmap() } }
    val scope = rememberCoroutineScope()
    var clipP by remember { mutableStateOf<Float?>(null) }
    var clipErr by remember { mutableStateOf<String?>(null) }
    val info = InfoText(
        what = "A picture or a 10-second clip of a day, your week or a recorded workout, to send where you like.",
        how = "Drawn on this phone from Air Live's own numbers: steps, distance and sleep from your band through Health Connect, heart rate " +
            "from your band, Zone 2+ minutes worked out from your band's minutes and your zones, a route from this phone's GPS. The clip is " +
            "the same card with its chart drawing in (640 x 800, 30 frames a second, no sound).",
        from = "Your band, this phone's GPS; made by Air Live on this phone.",
        good = "Only you can share it: it leaves the phone only through Android's share sheet, to where you pick.",
    )
    DetailScreen("Share cards", info) {
        Column {
            ChoiceChips(CardKind.entries.map { it.label }, kind.ordinal) { a.out(OutCmd.Pref("h11.kind", CardKind.entries[it].name)) }
            if (kind == CardKind.WORKOUT && recs.size > 1) {
                Spacer(Modifier.height(8.dp))
                ChoiceChips(recs.map { m -> Instant.ofEpochMilli(m.start).atZone(clock.zone).let { "${Fmt.weekday(it.toLocalDate())} ${Fmt.clock(it.toLocalTime())}" } },
                    recs.indexOf(pick).coerceAtLeast(0)) { a.out(OutCmd.Pref("h11.rec", recs[it].start.toString())) }
            }
            Spacer(Modifier.height(16.dp))
            if (poster == null || image == null) {
                EmptyBlock("Record a route first: a workout card needs a recording.")
                return@Column
            }
            Image(
                image, null,
                Modifier.fillMaxWidth().aspectRatio(PosterDraw.W.toFloat() / PosterDraw.H).clip(Radius.card).border(1.dp, air.divider, Radius.card)
                    .semantics { contentDescription = "Card preview: ${poster.kicker}, ${poster.big} ${poster.unit} ${poster.bigLabel}" },
            )
            Spacer(Modifier.height(16.dp))
            val sharePicture: @Composable (Modifier) -> Unit = { m ->
                FilledButton("Share picture", Icons.Rounded.IosShare, m) {
                    scope.launch {
                        val bytes = withContext(Dispatchers.Default) { PosterDraw.png(poster, dark, fonts) }
                        a.shareFile("${poster.file}.png", "image/png", bytes)
                    }
                }
            }
            val shareClip: @Composable (Modifier) -> Unit = { m ->
                OutlinedButton(clipP?.let { "Clip ${Fmt.pct(it * 100)}" } ?: "Share clip", null, m) {
                    if (clipP != null) return@OutlinedButton
                    clipErr = null
                    clipP = 0f
                    scope.launch {
                        val bytes = withContext(Dispatchers.Default) {
                            val f = File(ctx.cacheDir, "airlive-clip.mp4")
                            try {
                                ClipEncoder.encode(f, poster, dark, fonts) { clipP = it }
                                f.readBytes()
                            } catch (e: Exception) {
                                clipErr = "This phone's video encoder refused the clip (${e.message ?: e.javaClass.simpleName}). The picture still works."
                                null
                            } finally { f.delete() }
                        }
                        clipP = null
                        if (bytes != null) a.shareFile("${poster.file}.mp4", "video/mp4", bytes)
                    }
                }
            }
            // side by side; stacked full width when large text would wrap the words (DESIGN.md 1.3)
            if (LocalDensity.current.fontScale > 1.3f) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { sharePicture(Modifier.fillMaxWidth()); shareClip(Modifier.fillMaxWidth()) }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { sharePicture(Modifier.weight(1f)); shareClip(Modifier.weight(1f)) }
            }
            clipErr?.let { Spacer(Modifier.height(8.dp)); ToneLine(it, Tone.WATCH) }
            Spacer(Modifier.height(8.dp))
            Note(
                (poster.empty?.let { "$it " } ?: "") + "Made on this phone; it goes only where you send it from Android's share sheet. " +
                    "The card follows the app's light or dark look.",
            )
        }
    }
}

// ---------------------------------------------------------------- I5

private fun tagIcon(d: TagDo) = when (d) {
    TagDo.BEDTIME -> Icons.Rounded.Bedtime
    TagDo.WORKOUT -> Icons.AutoMirrored.Rounded.DirectionsRun
    TagDo.FOCUS -> Icons.Rounded.CenterFocusStrong
    TagDo.BREATHE -> Icons.Rounded.Air
    TagDo.MARK -> Icons.Rounded.PushPin
}

@Composable
private fun NfcScreen(s: UiState) {
    val a = LocalActs.current
    val ctx = LocalContext.current
    val nfc = s.out.data.nfc
    LaunchedEffect(Unit) { a.out(OutCmd.Data(DataOutCmd.NfcCheck)) }
    // while a write waits, the screen owns the phone's NFC (reader mode); leaving the screen gives it back
    val act = ctx as? Activity
    DisposableEffect(nfc.writing, act) {
        val w = nfc.writing
        if (w != null && act != null) NfcWrite.start(act, w) { ok, words -> a.out(OutCmd.Data(DataOutCmd.NfcResult(ok, words))) }
        onDispose { if (w != null && act != null) NfcWrite.stop(act) }
    }
    val info = InfoText(
        what = "Stickers that start something in Air Live when you tap the phone on them: bedtime by the bed, a workout at the gym door, focus at the desk.",
        how = "A tag holds one link, airlive://do/<action>, and Air Live's name so Android opens Air Live for it. Tapping the unlocked phone on it opens Air Live, which starts the action and shows its screen.",
        from = "This phone's NFC. The tags are yours to buy; the app side is free.",
        good = "A tag holds no health data, so anyone who reads it sees only the link.",
    )
    DetailScreen("NFC tag buttons", info) {
        if (nfc.has == false) { EmptyBlock("This phone has no NFC, so it cannot read or write tags."); return@DetailScreen }
        if (!nfc.enabled) {
            ToneLine("NFC is off on this phone. Turn it on to write or use tags.", Tone.WATCH)
            TextButton("Open NFC settings") { try { ctx.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) } catch (_: Exception) { try { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) } catch (_: Exception) {} } }
        }
        Section("Write a tag") {
            val w = nfc.writing
            if (w != null) {
                Panel {
                    T("Hold a tag to the back of the phone", AirType.titleM)
                    Spacer(Modifier.height(4.dp))
                    Note("Writing “${w.label}” · ${TagUri.of(w)}")
                    Spacer(Modifier.height(8.dp))
                    TextButton("Cancel") { a.out(OutCmd.Data(DataOutCmd.NfcCancel)) }
                }
                Spacer(Modifier.height(12.dp))
            }
            nfc.result?.let { ToneLine(it, if (nfc.ok == true) Tone.GOOD else Tone.WATCH); Spacer(Modifier.height(12.dp)) }
            RowGroup {
                TagDo.entries.forEachIndexed { i, d ->
                    if (i > 0) Divider(56.dp)
                    ListRow(d.label, d.line, tagIcon(d), pill = if (w == d) Tone.NEUTRAL to "Waiting" else null, chevron = w != d) {
                        a.out(OutCmd.Data(DataOutCmd.NfcWrite(d)))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Tap an action, then hold a blank or rewritable tag (NTAG213, 215 or 216 stickers work) to the back of the phone until it says written.")
        }
        Section("Use a tag") {
            Note("Unlock the phone and touch its back to the tag: Air Live opens and starts the action. Bedtime starts the fall-asleep timer on Last night, where sleep sounds start too.")
            Spacer(Modifier.height(8.dp))
            Note("Blank NFC stickers are cheap and sold in packs; the app side is free.")
        }
    }
}

// ---------------------------------------------------------------- words

private fun whenWords(t: Long, clock: java.time.Clock): String {
    val z = Instant.ofEpochMilli(t).atZone(clock.zone)
    val today = LocalDate.now(clock)
    val d = z.toLocalDate()
    val day = when (d) { today -> "today"; today.minusDays(1) -> "yesterday"; else -> Fmt.dayMonth(d) }
    return "$day ${Fmt.clock(z.toLocalTime())}"
}

/** "3.4 MB", "820 KB". */
fun outSizeWords(bytes: Long): String = when {
    bytes >= 1_000_000 -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000 -> "${bytes / 1_000} KB"
    else -> "$bytes bytes"
}
