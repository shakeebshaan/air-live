package app.small.airlive

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.SignalCellularAlt1Bar
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// 4.6 the explanation layer's screens (fork S): W6 what a number stands on, W9 its method version, W10 its source tag,
// W11 the numbers behind a line, W12 what it is not. Each is placed once by the hub (ClearKit, NumberDetail, ClearData).

private fun srcIcon(s: Src): ImageVector = when (s) {
    Src.LIVE -> Icons.Rounded.Bluetooth
    Src.SYNCED -> Icons.Rounded.Sync
    Src.PHONE -> Icons.Rounded.PhoneAndroid
    Src.WORKED -> Icons.Rounded.Functions
    Src.STRAP -> Icons.Rounded.MonitorHeart
}

/** One small outlined tag: an icon and a word (never colour alone). */
@Composable
fun TrustTag(text: String, icon: ImageVector? = null) {
    Row(
        Modifier.heightIn(min = 28.dp).border(1.dp, air.outline, Radius.full).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(16.dp), tint = air.text2); Spacer(Modifier.width(4.dp)) }
        CappedScale(1.5f) { T(text, AirType.label, color = air.text2, maxLines = 1) }
    }
}

@Composable
fun SourceTag(src: Src) = TrustTag(src.word, srcIcon(src))

/** W6 (5.2 B7): Solid (full bars) or Thin (one bar), always with its word; nothing for Not shown (the card hides). */
@Composable
fun BasisTag(b: Basis) {
    when (b.word) {
        Word.SOLID -> TrustTag(b.word.word, Icons.Rounded.SignalCellularAlt)
        Word.THIN -> TrustTag(b.word.word, Icons.Rounded.SignalCellularAlt1Bar)
        Word.HIDDEN -> {}
    }
}

/** W10: the card's source tag (Band live, Band synced, Phone, Worked out); W6 (5.2 B7): beside it, what it stands on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CardTag(title: String, basis: Basis? = null) {
    val src = Sources.card(title) ?: return
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 6.0 row 3 (P-34): one plain line, as on the history screens; Not shown stays hidden (the card hides)
        val b = basis?.takeIf { it.word != Word.HIDDEN }
        TrustTag(TrustWords.of(src) + (b?.let { ", " + it.count() + if (it.word == Word.THIN) " (thin)" else "" } ?: ""), srcIcon(src).takeIf { src != Src.WORKED })
    }
}

/** W6 (5.2 B7): the basis behind a card's number: [given] (a Marks.SITE card's own count) or Marks.OF's; null = no word. */
@Composable
fun cardBasis(title: String, given: Basis?): Basis? = given ?: LocalState.current?.let { Marks.of(title, it) }

/** W6: a card whose number is too thin to stand on shows [CardState.Empty] with the reason instead; else [state]. */
@Composable
fun thinGuard(title: String, state: CardState, basis: Basis? = null): CardState {
    if (state != CardState.Normal) return state
    val s = LocalState.current ?: return state
    return Bases.hide(title, s, basis)?.let { CardState.Empty(it) } ?: state
}

/** W11: a card's plain line; when a sum exists, tapping it opens the readings and the arithmetic behind it. */
@Composable
fun CardLine(title: String, line: String, tone: Tone?) {
    val s = LocalState.current
    val clock = LocalClock.current
    val sum = if (s != null && title in Sums.OF) Sums.card(title, s, clock.instant(), clock.zone) else null
    if (sum == null) { ToneLine(line, tone); return }
    val host = LocalSheetHost.current
    val nav = LocalNav.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = Space.target).clickable(onClickLabel = "See the numbers behind it", role = Role.Button) {
            if (host != null) host.open { close -> SumSheetContent(sum, close) } else nav.info(sumInfo(sum))
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { ToneLine(line, tone) }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Rounded.Calculate, "The numbers behind it", Modifier.size(20.dp), tint = air.text2)
    }
}

/** The sum as an (i) sheet (when no sheet host is there). */
private fun sumInfo(sum: Sum) = InfoText(
    what = "The numbers behind ${sum.title.lowercase()}: ${sum.result}.",
    how = sum.lines.mapIndexed { i, l -> "${i + 1}. $l." }.joinToString(" "),
    from = "The readings named above, kept on this phone.",
    title = "The numbers behind it",
)

/** W11: "The numbers behind it": the readings and each step of the arithmetic, then the result. */
@Composable
fun SumSheetContent(sum: Sum, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        T("The numbers behind it", AirType.titleL, Modifier.semantics { heading() })
        Spacer(Modifier.height(4.dp))
        Note(sum.title)
        Spacer(Modifier.height(16.dp))
        SumSteps(sum)
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("Result", AirType.titleS, Modifier.weight(1f))
            T(sum.result, AirType.bodyStrong)
        }
        Spacer(Modifier.height(24.dp))
        FilledButton("Close", modifier = Modifier.fillMaxWidth(), onClick = onClose)
    }
}

@Composable
private fun SumSteps(sum: Sum) {
    sum.lines.forEachIndexed { i, l ->
        Row(Modifier.padding(bottom = 8.dp)) {
            // wide enough for "16." so a two-digit step never runs into its text
            T("${i + 1}.", AirType.bodyStrong, Modifier.widthIn(min = 36.dp).padding(end = 6.dp), air.text2)
            T(l, AirType.body, Modifier.weight(1f))
        }
    }
}

/** The (i) sheet's extra lines: W10 source, W6 what it stands on, W11 step by step, W9 method version, W12 what it is not. */
@Composable
fun InfoTrust(info: InfoText) {
    val num = Explain.num(info) ?: return
    val s = LocalState.current
    val clock = LocalClock.current
    val def = Metrics.byKey.values.firstOrNull { info.what.startsWith(it.name + ", ") }
    val basis = s?.let { st ->
        num.basis?.let { Bases.of(it, st) }
            ?: def?.let { d -> st.hist.data?.takeIf { st.hist.open == d.key && it.def.key == d.key }?.let { Bases.series(it, d) } }
    }
    val sum = if (s != null && num.card != null && num.card in Sums.OF) Sums.card(num.card, s, clock.instant(), clock.zone) else null
    val method = (num.method ?: def?.key)?.let { Methods.of(it) }
    Column {
        TrustBlock("Source") {
            SourceTag(def?.let { Sources.series(it) } ?: num.src)
            Spacer(Modifier.height(4.dp)); T((def?.let { Sources.series(it) } ?: num.src).means, AirType.body)
        }
        basis?.let { b ->
            TrustBlock("What it stands on") {
                // the pill on its own line, so big text never squeezes the facts into a narrow column
                StatusPill(basisTone(b.word), b.word.word)
                Spacer(Modifier.height(6.dp)); T(b.facts(), AirType.body)
                Spacer(Modifier.height(4.dp)); Note(b.why + ".")
            }
        }
        sum?.let { TrustBlock("Step by step") { SumSteps(it); T("Result: ${it.result}", AirType.bodyStrong) } }
        method?.let { m ->
            TrustBlock("Method") {
                T(Methods.line(m), AirType.body)
                val rw = s?.out?.trust?.reworks?.let { Methods.reworkFor(m, it) }
                if (rw != null) { Spacer(Modifier.height(4.dp)); Note("History worked out again with it on ${Methods.dateWords(rw.date)}, so old and new numbers never mix.") }
                if (m.log.size > 1) { Spacer(Modifier.height(4.dp)); Note("Before: " + m.log.dropLast(1).joinToString("; ") { "v${it.v} from ${Methods.dateWords(it.date)} (${it.build}): ${it.what}" } + ".") }
            }
        }
        TrustBlock("What it is not") { T(num.not, AirType.body) }
        TrustBlock("Known weakness") { T(num.weak, AirType.body) }
    }
}

@Composable
private fun TrustBlock(h: String, content: @Composable () -> Unit) {
    T(h, AirType.titleS)
    Spacer(Modifier.height(4.dp))
    content()
    Spacer(Modifier.height(16.dp))
}

private fun basisTone(w: Word): Tone = when (w) {
    Word.SOLID -> Tone.GOOD
    Word.THIN -> Tone.NEUTRAL
    Word.HIDDEN -> Tone.WATCH
}

/** Settings > Band and data: W6 what each worked-out number stands on (Solid, Thin, not shown). */
@Composable
fun BasisSection(s: UiState) {
    val rows = Bases.LIMITS.mapNotNull { (id, p) -> Bases.of(id, s)?.let { Triple(p.first, it, p.second) } }
    val info = InfoText(
        what = "What each number Air Live works out stands on: Solid, Thin or Not shown.",
        how = "Fixed limits per number on the nights or days behind it (and its window), the band hours worn today, or a missing input. Under the first limit the number hides itself and says why; between the two it shows as Thin.",
        from = "The days and minutes kept on this phone. Worked out by Air Live.",
        good = "A Thin number is still the true sum of what is there; it just rests on less.",
    )
    Section("What each number stands on", info) {
        if (rows.isEmpty()) { EmptyBlock("Fills in as your band's days sync."); return@Section }
        RowGroup {
            rows.forEachIndexed { i, (name, b, l) ->
                if (i > 0) Divider()
                ListRow(
                    name, listOfNotNull(b.count(), "Solid from ${l.solid}, shown from ${l.show}", b.src.word).joinToString(" · "),
                    pill = basisTone(b.word) to b.word.word,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("Each number's (i) says the same, with what it is not and its known weakness.")
    }
}

/** Every history screen: W10 source tag, W9 method version, W6 what its usual range stands on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryTrust(def: SeriesDef, s: UiState) {
    val data = s.hist.data?.takeIf { s.hist.open == def.key && it.def.key == def.key }
    val b = data?.let { Bases.series(it, def) }
    val m = Methods.of(def.key)
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 6.0 row 3 (P-34): the source and what it stands on as one line of words ("From your band, 30 of 30 days")
        val src = Sources.series(def)
        // round 5 C-97 / C-102: a history with the phone's steps or typed weigh-ins in it (HistOverlay) says so
        val line = TrustWords.line(src, b?.have, 30, b?.word == Word.THIN)
        val over = HistOverlay.words(def.key, s)
        // round 7 P-122: a worked-out number's page names its source once, in the header's "Worked out on this phone" with
        // its (i) (NumberDetail, for a series with no band day), so the tag here says only what it stands on
        if (src == Src.WORKED && def.ofDay == null && over == null) b?.have?.let { TrustTag(TrustWords.basis(it, 30, b?.word == Word.THIN)) }
        else TrustTag(over?.let { w -> w + line.removePrefix(TrustWords.of(src)) } ?: line, srcIcon(src).takeIf { src != Src.WORKED })
        // round 4 P-69: what a version number meant, in words: the date the counting last changed (none for the first way)
        // round 7 P-123 (4): never a "since" after the day the page stands on (a made-up sample day before the method date)
        if (m != null && m.v > 1 && !m.now.date.isAfter(DayClock.today(LocalClock.current))) TrustTag("Counted this way since ${Methods.dateWords(m.now.date)}")
    }
}
