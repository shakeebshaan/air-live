package app.small.airlive

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 4.14 fork C, the screens: Z6 open-format export (Settings > Band and data, its own section, and "x414:formats",
 * what each format holds) and Z7 the masked digest file ("x414:digest", reached from that section and from Settings > AI
 * insights). Z8's switches and the approval sheet live in ClearAi.kt with the rest of the AI insights.
 */

private val openInfo = InfoText(
    what = "Open formats: your kept days and the band's heart rate by the minute, written in a form other health tools read: FHIR R4, Open mHealth or CSV.",
    how = "Each complete day in the span goes in as it is kept on this phone: the band's day totals (steps, distance, calories, resting heart rate, HRV, " +
        "breathing rate, SpO2, skin temperature change, VO2 max, the night's sleep) and your logged weight, then the band's heart rate a minute at a time " +
        "(the mean of the band's readings in that minute). FHIR carries LOINC codes and UCUM units, Open mHealth its public schemas, CSV plain columns. " +
        "The file is written a day at a time, straight into the place you chose.",
    from = "Your kept day lines and the band's minutes from Health Connect, on this phone.",
    good = "Today joins once it is over. Air Live's own scores and the numbers it works out are left out of FHIR and Open mHealth; the CSV marks the three it adds.",
    title = "What it is",
)

private val digestInfo = InfoText(
    what = "Masked digest: one row a day, made by the same mask as the AI insights' requests, for pasting into a tool you choose.",
    how = "Each number is rounded by the AI insights' own rule for it (the file's first lines list every rule), days are offsets from today with " +
        "their weekday, sleep times go to 5 minutes, workouts as a type from a fixed list and their minutes, weight only as its change per week. " +
        "Groups you keep out with the never-send switches in AI insights are left out of the file too.",
    from = "Your kept day lines, the app's scores and the band's workouts, on this phone.",
    good = "No calendar date, place, name or note is in it. Air Live sends it nowhere: Share hands it only to the app you pick.",
    title = "What it is",
)

/** The words for a last export or digest time. */
private fun fmWhen(t: Long, clock: java.time.Clock): String {
    val z = Instant.ofEpochMilli(t).atZone(clock.zone)
    val today = LocalDate.now(clock)
    val d = z.toLocalDate()
    val day = when (d) { today -> "today"; today.minusDays(1) -> "yesterday"; else -> Fmt.dayMonth(d) }
    return "$day ${Fmt.clock(z.toLocalTime())}"
}

/** Android's Create document picker for an export ([mime]); null where there is no result registry (renders: does nothing). */
@Composable
private fun createPicker(mime: String, onPicked: (String) -> Unit): ((String) -> Unit)? {
    if (LocalActivityResultRegistryOwner.current == null) return null
    val cb by rememberUpdatedState(onPicked)
    val l = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri -> if (uri != null) cb(uri.toString()) }
    return { name -> try { l.launch(name) } catch (_: Exception) {} }
}

@Composable
private fun Mono(text: String) {
    Panel { T(text, AirType.secondary.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null), color = air.text) }
}

/** File rows as they are: one a line, never wrapped, scrolled sideways (the file's text, so not passed to translation). */
@Composable
private fun WideMono(text: String) {
    Panel {
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Text(text, style = AirType.secondary.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null), color = air.text, softWrap = false)
        }
    }
}

/** A thin bar of how far an export is (a plain fraction, no motion). */
@Composable
private fun FmBar(done: Int, all: Int) {
    val f = if (all <= 0) 0f else (done.toFloat() / all).coerceIn(0f, 1f)
    Box(Modifier.fillMaxWidth().height(8.dp).clip(Radius.full).background(air.surface2)) {
        Box(Modifier.fillMaxWidth(f).height(8.dp).clip(Radius.full).background(air.accent))
    }
}

// ---------------------------------------------------------------- Settings > Band and data: Z6 and the Z7 row

/** Settings > Band and data, last: Z6 export in open formats and the Z7 masked digest row (a Section of its own). */
@Composable
fun OpenExportSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val st = s.out.formats
    val fmt = OpenFmt.of(s.out.pref("z6.fmt"))
    val span = OpenSpan.of(s.out.pref("z6.span"))
    val pick = createPicker("application/zip") { uri -> a.out(OutCmd.Formats(FormatsCmd.ExportTo(fmt, span, uri))) }
    Section("Open formats", openInfo) {
        T("Your kept days and the band's heart rate by the minute, for other health tools.", AirType.body)
        Spacer(Modifier.height(16.dp))
        T("Format", AirType.label, color = air.text2)
        Spacer(Modifier.height(4.dp))
        ChoiceChips(OpenFmt.entries.map { it.label }, fmt.ordinal) { a.out(OutCmd.Pref("z6.fmt", OpenFmt.entries[it].key)) }
        Spacer(Modifier.height(4.dp))
        Note(fmt.words + ".")
        Spacer(Modifier.height(16.dp))
        T("Span", AirType.label, color = air.text2)
        Spacer(Modifier.height(4.dp))
        Segmented(OpenSpan.entries.map { it.label }, span.ordinal) { a.out(OutCmd.Pref("z6.span", OpenSpan.entries[it].key)) }
        Spacer(Modifier.height(4.dp))
        Note("Complete days only: today joins once it is over.")
        Spacer(Modifier.height(16.dp))
        val run = st.running
        if (run != null) {
            Panel {
                T("Writing ${run.label}", AirType.bodyStrong)
                Spacer(Modifier.height(8.dp))
                FmBar(st.done, st.all)
                Spacer(Modifier.height(8.dp))
                Note(if (st.all > 0) "${Fmt.count(st.done)} of ${Fmt.count(st.all)} days written" else "Reading your days")
            }
        } else {
            FilledButton("Save to Downloads", Icons.Rounded.Download, Modifier.fillMaxWidth()) { a.out(OutCmd.Formats(FormatsCmd.Export(fmt, span))) }
            Spacer(Modifier.height(8.dp))
            OutlinedButton("Choose where to save", Icons.Rounded.FolderOpen, Modifier.fillMaxWidth()) {
                pick?.invoke(OpenExport.name(fmt, span, Instant.now(clock), clock.zone))
            }
        }
        st.error?.let { Spacer(Modifier.height(8.dp)); ToneLine(it, Tone.WATCH) }
        st.last?.let { l ->
            Spacer(Modifier.height(8.dp))
            Note(
                "Last: ${l.fmt.label}, ${l.span.label.lowercase()}, ${fmWhen(l.at, clock)} · ${Fmt.count(l.days)} day${if (l.days == 1) "" else "s"}, " +
                    "${Fmt.count(l.minutes)} heart rate minute${if (l.minutes == 1L) "" else "s"} · ${outSizeWords(l.bytes)} · ${l.where}",
            )
        }
        Spacer(Modifier.height(16.dp))
        RowGroup {
            ListRow("What each format holds", "Codes, units and schemas, and what is left out", Icons.Rounded.Description, chevron = true) { nav.open(X414.ROUTE + "formats") }
            Divider(56.dp)
            ListRow("Masked digest file", "A row a day, masked like the AI insights' requests", Icons.Rounded.PrivacyTip, chevron = true) { nav.open(X414.ROUTE + "digest") }
        }
        Spacer(Modifier.height(8.dp))
        Note("Made on this phone and written only where you choose. Air Live sends neither file anywhere.")
    }
}

/** "x414:formats..." screens. */
@Composable
fun FormatsScreen(id: String, s: UiState) {
    // "x414:digest" (Z7) or "x414:formats" (Z6, what each format holds)
    when {
        id.startsWith("digest") -> DigestScreen(s)
        else -> OpenFormatsScreen()
    }
}

// ---------------------------------------------------------------- x414:formats, what each format holds

@Composable
fun OpenFormatsScreen() {
    DetailScreen("What each format holds", openInfo) {
        T("The same days in each: the band's day totals, your logged weight, the night's sleep and the band's heart rate a minute at a time. " +
            "Times are local with the UTC offset at that moment.", AirType.body)
        Section("FHIR R4") {
            val rows = ArrayList<Triple<String, String?, String>>()
            rows += Triple("Heart rate, each minute", "LOINC ${Fhir.HEART_RATE}", "/min")
            rows += Triple("Sleep duration", "LOINC ${Fhir.SLEEP} · stages as parts", "min")
            for (f in Fhir.FIELDS) rows += Triple(f.name, f.loinc?.let { "LOINC " + it.joinToString(" + ") { c -> c.first } } ?: "Air Live's own code", f.ucum)
            ValueRows(rows)
            Spacer(Modifier.height(8.dp))
            Note("Units are UCUM codes. A value the band measured names the band as its device; weight is logged by you, so it has none. " +
                "HRV is RMSSD, so it does not take LOINC 80404-7, which is a different HRV. The Bundle suits 30 days; NDJSON, one resource a line, suits a year or more.")
        }
        Section("Open mHealth") {
            val rows = ArrayList<Triple<String, String?, String>>()
            rows += Triple("Heart rate, each minute and resting", "omh:heart-rate", "1.0")
            rows += Triple("Sleep duration", "omh:sleep-duration", "1.0")
            for (f in Fhir.FIELDS) f.omh?.takeIf { f.key != "rest" }?.let { (n, v) -> rows += Triple(f.name, "omh:$n", v) }
            ValueRows(rows)
            Spacer(Modifier.height(8.dp))
            Note("Each data point has a header (its id, when it was made, its schema and where it came from) and a body. No Open mHealth schema " +
                "holds " + Fhir.FIELDS.filter { it.omh == null }.joinToString(", ") { omhGap(it) } + ": those are in the CSV.")
        }
        Section("CSV") {
            ValueRows(listOf(
                Triple("days.csv", "A row a day: each total, the night's times and stages", "${CsvOut.DAY_HEADER.size} columns"),
                Triple("heart-rate-minutes.csv", "A row a minute with a reading: the mean, low, high and readings", "5 columns"),
            ))
            Spacer(Modifier.height(8.dp))
            Note("Three columns are worked out by Air Live from the band's minutes, not measured by the band: " + Fhir.WORKED.joinToString("; ") { it.second } + ".")
        }
        Section("Left out") {
            Note("Air Live's own scores and the numbers it works out (left out of FHIR and Open mHealth), places, routes, notes and names. " +
                "Export everything, in Settings > Band and data, is the full private copy of what Air Live keeps.")
        }
    }
}

/** A day total with no Open mHealth schema, in a list's words ("HRV (RMSSD)", not "HRV, RMSSD"). */
private fun omhGap(f: OpenField): String = when (f.key) {
    "hrv" -> "HRV (RMSSD)"
    "skin" -> "skin temperature change"
    else -> plainName(f.name.substringBefore(" ("))
}

// ---------------------------------------------------------------- x414:digest, Z7

/** Z7's screen; [rulesOpen] = the file's first lines (its rounding rules) shown at once (renders). */
@Composable
fun DigestScreen(s: UiState, rulesOpen: Boolean = false) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val st = s.out.formats
    val days = st.digestDays
    LaunchedEffect(Unit) { if (st.digest == null && !st.digestBusy) a.out(OutCmd.Formats(FormatsCmd.Digest(days))) }
    val save = createPicker("text/csv") { uri -> a.out(OutCmd.Formats(FormatsCmd.DigestTo(uri))) }
    val off = AiGroups.offIn(s.out)
    DetailScreen("Masked digest", digestInfo) {
        T("One row a day, masked by the same rules as the AI insights' requests: rounded numbers, day offsets in place of dates, " +
            "no places, names or notes. For pasting into a tool you choose; Air Live itself sends nothing.", AirType.body)
        Section("Span") {
            Segmented(Digest.SPANS.map { Digest.spanLabel(it) }, Digest.SPANS.indexOf(days).coerceAtLeast(0)) { i ->
                a.out(OutCmd.Formats(FormatsCmd.Digest(Digest.SPANS[i])))
            }
        }
        Section("Never-send groups") {
            RowGroup {
                ListRow(
                    if (off.isEmpty()) "None kept out" else AiGroups.named(off).joinToString(", ") { it.name },
                    if (off.isEmpty()) "Every group the AI mask allows is in the file" else "Left out of this file, as from every AI request",
                    Icons.Rounded.PrivacyTip, chevron = true,
                ) { nav.open("settings-ai") }
            }
        }
        val text = st.digest
        Section("The file") {
            when {
                st.digestBusy && text == null -> Note("Making the digest from your kept days.")
                text == null -> EmptyBlock(st.digestMsg ?: "No kept days yet.")
                else -> {
                    val rows = Digest.rows(text)
                    val filled = rows.count { r -> r.split(',').drop(2).any { it.isNotEmpty() } }
                    Note("${Digest.spanLabel(days)}: ${Fmt.count(rows.size)} rows, ${Fmt.count(filled)} with numbers. " + (if (filled == 0) "No kept day in this span has a number yet." else "As it will be shared:"))
                    Spacer(Modifier.height(8.dp))
                    val lines = text.trimEnd().lines()
                    val head = lines.takeWhile { it.startsWith("#") }
                    val table = lines.drop(head.size)
                    var open by rememberSaveable { mutableStateOf(rulesOpen) }
                    RowGroup {
                        ListRow("The file's first lines", "${head.size} lines: each column's rounding rule and what is left out", Icons.Rounded.Description,
                            trailing = { Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Hide" else "Show", Modifier.size(24.dp), tint = air.text2) },
                        ) { open = !open }
                    }
                    if (open) { Spacer(Modifier.height(8.dp)); Mono(head.joinToString("\n")) }
                    Spacer(Modifier.height(12.dp))
                    // the columns, then the rows (a long span: the newest 14; the file holds them all); a row a line, sideways
                    val shown = if (table.size <= 32) table
                    else listOf(table[0]) + "… ${Fmt.count(table.size - 15)} older rows, in the file" + table.takeLast(14)
                    WideMono(shown.joinToString("\n"))
                    Spacer(Modifier.height(4.dp))
                    Note("A row a line: scroll sideways for every column.")
                    Spacer(Modifier.height(16.dp))
                    FilledButton("Share", Icons.Rounded.IosShare, Modifier.fillMaxWidth()) { a.shareFile(Digest.name(days), "text/csv", text.toByteArray(Charsets.UTF_8)) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton("Save as a file", Icons.Rounded.TableChart, Modifier.fillMaxWidth()) { save?.invoke(Digest.name(days)) }
                    st.digestMsg?.let { Spacer(Modifier.height(8.dp)); Note(it) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Share hands the file only to the app you pick in Android's share sheet; Save writes it where you pick. Air Live sends it nowhere.")
        }
    }
}
