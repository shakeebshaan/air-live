@file:OptIn(ExperimentalLayoutApi::class)

package app.small.airlive

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.LocalDate

// Air Live 4.13 fork B on screen: V8 saved chart views (the Trends card, the list, New view / Edit view, a view's screen
// with every number on one time axis and one readout at the touched day) and V9 your own numbers (the Trends card, the
// section in Trends > Your numbers, the formula editor, an own number's history screen, Share and Open a shared number).
// Every sum is Views.kt's or Formula.kt's; nothing here reads the real clock (LocalClock) or the engine.

// ---------------------------------------------------------------- what every screen reads

/** Every number by day for [s]: the kept day lines (else the last 370 days), the scores, the day table, active minutes, circuits. */
@Composable
internal fun rememberBook(s: UiState): Book {
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val r = s.out.read
    val v = s.out.views
    val days = r.days.ifEmpty { s.insight?.year.orEmpty() }
    val habits = s.phone.habits
    val tags = s.out.tags.tags
    val runs = s.burn.runs
    return remember(days, habits, r.bites, r.screen, today, tags, zone, v.scores, v.active, v.own, runs) {
        Book(ViewIn(
            days, { Reading.table(ReadIn(days, habits, r.bites, r.screen, zone, today, tags)) }, v.scores, v.active,
            Views.circuits(runs.map { it.start }, zone, today), v.own, today,
        ))
    }
}

private const val VW_FROM = "Your band's days kept on this phone, the scores Air Live works out from them, your quick log and, with Usage access, the phone's screen time; worked out by Air Live on this phone."

private val vwInfo = InfoText(
    what = "Saved chart views: two or three of your numbers on one time axis, each on its own scale, named and kept so your own question is one tap away.",
    how = "Each line runs from its lowest day in the range (the bottom of the chart) to its highest (the top), so numbers with different units fit one chart; the key under the chart gives each line's bottom and top, and the readout gives every number's own value on the day you touch. " +
        "A day with no value leaves a gap, never a zero. Today joins once its counts are complete: steps, distance, calories and the other counts that add up through the day join the next morning. " +
        "Your day notes show as dots under the days they fall on. The lines differ in style (solid, dashed, dotted) as well as in colour.",
    from = VW_FROM,
    good = "Two lines that rise together are a link, not a cause. Each line has its own scale, so the steepness of one says nothing about the size of the other.",
)

private val ownToolInfo = InfoText(
    what = "Own numbers: a formula you write over the numbers Air Live keeps (steps / sleep, active minutes x 2 + circuits), worked out for every day.",
    how = "Write + - x / and brackets over named numbers and plain constants; x and * both multiply, multiplying and dividing go before adding and subtracting, and a minus may stand before a number, a name or a bracket. " +
        "Each number counts in its own unit: sleep in hours, deep and REM sleep in minutes, distance in km, bedtime in minutes after noon (23:30 is 690), wake time in minutes after midnight, skin temperature in °C against your usual. " +
        "A day has a value only when every number in the formula has one that day; a division by zero gives no value that day. " +
        "Active minutes are Air Live's count from your band's minutes (a minute at 40 to 59 % of your heart rate reserve counts once, 60 % or more twice; a day needs 8 hours worn); circuits are the circuits you finish in Air Live each day, from your first one. " +
        "Each own number gets its own history and usual range (the middle half of the 30 days before). Up to ${Views.MAX}.",
    from = "Your formula over your band's days, the scores Air Live works out and your quick log; worked out by Air Live on this phone.",
    good = "Not kept per day, so not offered: the band's own active zone minutes (Health Connect does not carry them) and the band's workouts before the last 30 days.",
)

private fun ownNumInfo(o: OwnNum, days: Int, usual: String?) = InfoText(
    what = "An own number, worked out each day: ${o.name} = ${o.formula}.",
    how = "Worked out for each day from its formula, ${o.formula}. A day has a value only when every number in it has one that day; a division by zero gives no value. " +
        "Your usual is the middle half of the 30 days before (7 days at least), tagged days left out. Now: $days day${if (days == 1) "" else "s"} with a value" + (usual?.let { ", your usual $it" } ?: "") + ".",
    from = "Your formula over the numbers Air Live keeps; worked out by Air Live on this phone.",
    good = "A number of your own making: it means what your formula means and carries the weaknesses of every number in it.",
)

/** A number's name inside a sentence ("resting heart rate", "HRV", "deep share"; a name starting with two capitals kept). */
private fun vwLow(key: String, own: List<OwnNum>): String {
    if (!key.startsWith(Views.OWN)) ReadNums.byKey[key]?.let { return it.lower }
    val n = Views.of(key, own)?.name ?: return key
    return if (n.length > 1 && n[1].isUpperCase()) n else n.replaceFirstChar { it.lowercase() }
}

/** "Resting heart rate, sleep and steps". */
private fun vwKeyWords(keys: List<String>, own: List<OwnNum>): String {
    val l = keys.map { vwLow(it, own) }
    val s = if (l.size <= 1) l.joinToString("") else l.dropLast(1).joinToString(", ") + " and " + l.last()
    return s.replaceFirstChar { it.uppercase() }
}

private val VW_STYLES = listOf("Solid line", "Dashed line", "Dotted line")

@Composable
private fun vwColor(i: Int): Color = when (i) {
    0 -> air.series
    1 -> air.awake
    else -> air.z[3]
}

private fun DrawScope.vwEffect(i: Int): PathEffect? = when (i) {
    1 -> PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))
    2 -> PathEffect.dashPathEffect(floatArrayOf(0.5.dp.toPx(), 5.dp.toPx()))
    else -> null
}

/** A line's key: a short stretch drawn in its style and colour (decorative: the words beside it name the line). */
@Composable
private fun LineKey(i: Int) {
    val col = vwColor(i)
    Canvas(Modifier.size(28.dp, 14.dp).clearAndSetSemantics { }) {
        drawLine(col, Offset(2.dp.toPx(), size.height / 2), Offset(size.width - 2.dp.toPx(), size.height / 2), 3.dp.toPx(), cap = StrokeCap.Round, pathEffect = vwEffect(i))
    }
}

/** A short text field in the CLEAR look (48 dp and up, outline, hint in text2). */
@Composable
private fun VwField(value: String, max: Int, desc: String, hint: String, onChange: (String) -> Unit) {
    val c = air
    BasicTextField(
        value, { if (it.length <= max) onChange(it.replace('\n', ' ')) },
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
            .padding(horizontal = 12.dp, vertical = 16.dp).semantics { contentDescription = desc },
        textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), singleLine = true,
        decorationBox = { inner -> Box { if (value.isEmpty()) T(hint, AirType.body, color = c.text2); inner() } },
    )
}

// ---------------------------------------------------------------- the two Trends cards and Your numbers

/** Trends: V8 saved chart views (the views kept, each one tap to its screen) and New view. */
@Composable
fun SavedViewsTrendsCard(s: UiState) {
    val nav = LocalNav.current
    val st = s.out.views
    val views = st.views
    val state = needs("numbers", s)?.let { CardState.Needs(it) } ?: when {
        !st.ready -> CardState.Loading
        views.isEmpty() -> CardState.Empty("Lay two or three of your numbers over each other on one time axis, name the view and keep it")
        else -> CardState.Normal
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SummaryCard(
            Icons.Rounded.Timeline, "Saved chart views", "${views.size}", if (views.size == 1) "view kept" else "views kept",
            line = if (views.isEmpty()) null else "Each opens with one tap below",
            action = CardAction("New view") { nav.open(X413.ROUTE + "views/new") }, state = state,
        ) { nav.open(X413.ROUTE + if (views.isEmpty()) "views/new" else "views") }
        if (state == CardState.Normal) RowGroup {
            views.take(5).forEachIndexed { i, v ->
                if (i > 0) Divider()
                ListRow(v.name, "${vwKeyWords(v.keys, st.own)} · ${Views.rangeWord(v.days)}", chevron = true) { nav.open(X413.ROUTE + "views/v/${v.id}") }
            }
            if (views.size > 5) {
                Divider()
                ListRow("All ${views.size} views", chevron = true) { nav.open(X413.ROUTE + "views") }
            }
        }
    }
}

/** An own number's newest day with a value and the value in its words. */
private fun vwLatest(book: Book, o: OwnNum): Pair<LocalDate, String>? {
    val s = book.series(o.key)
    val d = s.keys.maxOrNull() ?: return null
    return d to Views.fmt(o.key, s.getValue(d), book.own, Views.dec(s.values))
}

/** Trends: V9 your own numbers (each one tap to its screen) and Make a number. */
@Composable
fun OwnNumbersTrendsCard(s: UiState) {
    val nav = LocalNav.current
    val st = s.out.views
    val own = st.own
    val book = rememberBook(s)
    val real = DayClock.today(LocalClock.current) // 5.2 V10 (B12): the day you lived, as the kept days are dated
    val state = needs("numbers", s)?.let { CardState.Needs(it) } ?: when {
        !st.ready -> CardState.Loading
        own.isEmpty() -> CardState.Empty("Make a number of your own from a formula over your numbers, like steps / sleep")
        else -> CardState.Normal
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SummaryCard(
            Icons.Rounded.Functions, "Your own numbers", "${own.size}", if (own.size == 1) "own number" else "own numbers",
            line = if (own.isEmpty()) null else "Worked out from your formulas, each opens with one tap below",
            action = CardAction("Make a number") { nav.open(X413.ROUTE + "views/own/new") }, state = state,
        ) { nav.open(X413.ROUTE + "views/own") }
        if (state == CardState.Normal) RowGroup {
            own.take(5).forEachIndexed { i, o ->
                if (i > 0) Divider()
                val l = vwLatest(book, o)
                ListRow(o.name, o.formula + "\n" + (l?.let { "${it.second} on ${Fmt.date(it.first, real)}" } ?: "No day with every number yet"), chevron = true) {
                    nav.open(X413.ROUTE + "views/own/${o.id}")
                }
            }
            if (own.size > 5) {
                Divider()
                ListRow("All ${own.size} own numbers", chevron = true) { nav.open(X413.ROUTE + "views/own") }
            }
        }
    }
}

/** The system file picker for Open a shared number (no permission: it grants the one file picked); null where there is no
 *  result registry (render tests: the row then does nothing). */
@Composable
private fun sharedPicker(): (() -> Unit)? {
    val a = LocalActs.current
    if (LocalActivityResultRegistryOwner.current == null) return null
    val l = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) a.out(OutCmd.Views(ViewsCmd.OpenShared(uri.toString())))
    }
    return { try { l.launch(arrayOf("*/*")) } catch (_: Exception) {} }
}

/** The own numbers (with their newest values), Make your own number, Open a shared number and its answer. */
@Composable
private fun OwnListBody(s: UiState, reorder: Boolean) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val st = s.out.views
    val own = st.own
    val book = rememberBook(s)
    val real = DayClock.today(LocalClock.current) // 5.2 V10 (B12): the day you lived, as the kept days are dated
    val pick = sharedPicker()
    if (own.isEmpty()) Note("Make a number of your own from a formula over the numbers above, like steps / sleep or active minutes x 2 + circuits. It gets its own history and usual range.")
    else RowGroup {
        own.forEachIndexed { i, o ->
            if (i > 0) Divider()
            val l = vwLatest(book, o)
            ListRow(
                o.name, "Worked out: ${o.formula}\n" + (l?.let { "${it.second} on ${Fmt.date(it.first, real)}" } ?: "No day with every number yet"),
                chevron = !reorder,
                trailing = {
                    if (reorder) {
                        if (i > 0) IconTarget(Icons.Rounded.KeyboardArrowUp, "Move ${o.name} up") { a.out(OutCmd.Views(ViewsCmd.MoveOwn(o.id, -1))) } else Spacer(Modifier.width(48.dp))
                        if (i < own.lastIndex) IconTarget(Icons.Rounded.KeyboardArrowDown, "Move ${o.name} down") { a.out(OutCmd.Views(ViewsCmd.MoveOwn(o.id, 1))) } else Spacer(Modifier.width(48.dp))
                    }
                },
            ) { nav.open(X413.ROUTE + "views/own/${o.id}") }
        }
    }
    Spacer(Modifier.height(12.dp))
    RowGroup {
        if (own.size < Views.MAX) {
            ListRow("Make your own number", "A formula over your numbers, with its own history", Icons.Rounded.Add, chevron = true) { nav.open(X413.ROUTE + "views/own/new") }
            Divider(56.dp)
        }
        ListRow("Open a shared number", "An .airnum file made in another Air Live, picked in the phone's files", Icons.Rounded.FolderOpen, chevron = true) { pick?.invoke() }
    }
    if (own.size >= Views.MAX) { Spacer(Modifier.height(8.dp)); Note("You keep ${Views.MAX} own numbers, the most there can be. Delete one to make another.") }
    st.msg?.let { m ->
        Spacer(Modifier.height(8.dp))
        ToneLine(m, if (m.startsWith("Added")) Tone.GOOD else Tone.WATCH)
        TextButton("Done") { a.out(OutCmd.Views(ViewsCmd.Seen)) }
    }
}

/** Trends > Your numbers, after the number groups: V9 your own numbers. */
@Composable
fun OwnNumbersSection(s: UiState) {
    Section("Your own numbers", ownToolInfo) { OwnListBody(s, reorder = false) }
}

// ---------------------------------------------------------------- the screens

/** "x413:views..." : "views" (the list), "views/new", "views/v/<id>", "views/edit/<id>", "views/own", "views/own/new",
 *  "views/own/<id>", "views/own/<id>/edit". */
@Composable
fun ViewsScreen(id: String, s: UiState) {
    val p = id.removePrefix("views").split('/').filter { it.isNotEmpty() }
    val st = s.out.views
    if (!st.ready) { DetailScreen("Saved chart views", null) { EmptyBlock("Reading your views…") }; return }
    when {
        p.isEmpty() -> ViewListScreen(s)
        p[0] == "new" -> ViewEditScreen(s, null)
        p[0] == "v" || p[0] == "edit" -> {
            val v = st.views.firstOrNull { it.id == p.getOrNull(1)?.toIntOrNull() }
            when {
                v == null -> DetailScreen("Saved chart views", null) { EmptyBlock("This view is no longer kept.") }
                p[0] == "v" -> ViewScreen(v, s)
                else -> ViewEditScreen(s, v)
            }
        }
        p[0] == "own" -> when {
            p.size == 1 -> DetailScreen("Your own numbers", ownToolInfo) { OwnListBody(s, reorder = true) }
            p[1] == "new" -> OwnEditScreen(s, null)
            else -> {
                val o = st.own.firstOrNull { it.id == p[1].toIntOrNull() }
                when {
                    o == null -> DetailScreen("Your own numbers", null) { EmptyBlock("This number is no longer kept.") }
                    p.getOrNull(2) == "edit" -> OwnEditScreen(s, o)
                    else -> OwnScreen(o, s)
                }
            }
        }
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

/** Every saved view, in order, with up and down to reorder. */
@Composable
private fun ViewListScreen(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val st = s.out.views
    val views = st.views
    DetailScreen("Saved chart views", vwInfo) {
        if (views.isEmpty()) {
            EmptyBlock("No view kept yet. A view lays two or three of your numbers over each other on one time axis.", CardAction("New view") { nav.open(X413.ROUTE + "views/new") })
            return@DetailScreen
        }
        Section("Your views") {
            RowGroup {
                views.forEachIndexed { i, v ->
                    if (i > 0) Divider()
                    ListRow(v.name, "${vwKeyWords(v.keys, st.own)} · ${Views.rangeWord(v.days)}", trailing = {
                        if (i > 0) IconTarget(Icons.Rounded.KeyboardArrowUp, "Move ${v.name} up") { a.out(OutCmd.Views(ViewsCmd.MoveView(v.id, -1))) } else Spacer(Modifier.width(48.dp))
                        if (i < views.lastIndex) IconTarget(Icons.Rounded.KeyboardArrowDown, "Move ${v.name} down") { a.out(OutCmd.Views(ViewsCmd.MoveView(v.id, 1))) } else Spacer(Modifier.width(48.dp))
                    }) { nav.open(X413.ROUTE + "views/v/${v.id}") }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Tap a view to open it; the arrows move it up or down. The Trends card lists the first five. Rename, change or delete a view on its own screen.")
        }
        if (views.size < Views.MAX) FilledButton("New view", Icons.Rounded.Add) { nav.open(X413.ROUTE + "views/new") }
        else Note("You keep ${Views.MAX} views, the most there can be. Delete one to keep another.")
    }
}

/** The day picked on a view and the buttons that move it a day at a time (TalkBack and large text need no drag). */
@Composable
private fun DayStepper(dates: List<LocalDate>, sel: Int, onSel: (Int) -> Unit) {
    val real = DayClock.today(LocalClock.current) // 5.2 V10 (B12): the day you lived, as the kept days are dated
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconTarget(Icons.Rounded.ChevronLeft, "Earlier day") { if (sel > 0) onSel(sel - 1) }
        T(dates.getOrNull(sel)?.let { Fmt.date(it, real) } ?: "", AirType.bodyStrong, Modifier.weight(1f), align = TextAlign.Center)
        IconTarget(Icons.Rounded.ChevronRight, "Later day") { if (sel < dates.lastIndex) onSel(sel + 1) }
    }
}

/** What a view's chart and key need: each line, its name, its unit words and its values in words. */
private class VwLines(val keys: List<String>, val lines: List<Views.Line>, val names: List<String>, val units: List<String>, val fmt: (Int, Double) -> String)

@Composable
private fun rememberLines(book: Book, keys: List<String>, dates: List<LocalDate>, own: List<OwnNum>): VwLines = remember(book, keys, dates, own) {
    val decs = keys.map { k -> if (k.startsWith(Views.OWN)) Views.dec(book.series(k).values) else 1 }
    VwLines(
        keys, keys.map { Views.line(book, it, dates) }, keys.map { Views.of(it, own)?.name ?: it }, keys.map { Views.of(it, own)?.unit.orEmpty() },
    ) { i, v -> Views.fmt(keys[i], v, own, decs[i]) }
}

/** The key under a view's chart: each line's style, name, unit and its own bottom and top. */
@Composable
private fun ChartKey(l: VwLines) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        l.lines.forEachIndexed { i, line ->
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Box(Modifier.padding(top = 4.dp)) { LineKey(i) }
                Spacer(Modifier.width(8.dp))
                Column {
                    T(l.names[i], AirType.bodyStrong)
                    val lo = line.lo
                    val hi = line.hi
                    val unit = l.units[i].takeIf { it.isNotBlank() }?.let { ", in $it" } ?: ""
                    T(
                        if (lo == null || hi == null) "${VW_STYLES[i]}$unit: no value in this range"
                        else "${VW_STYLES[i]}$unit: from ${l.fmt(i, lo)} (bottom) to ${l.fmt(i, hi)} (top) · ${line.n} day${if (line.n == 1) "" else "s"}",
                        AirType.secondary, color = air.text2,
                    )
                }
            }
        }
    }
}

private val VW_PLOT = 200.dp

private fun vwSlot(x: Float, w: Float, n: Int): Int? = if (n <= 0 || w <= 0f) null else (x / (w / n)).toInt().coerceIn(0, n - 1)

/**
 * A view's lines on one time axis, each on its own scale (its lowest day at the bottom, its highest at the top), gaps left
 * open; tap or drag picks a day ([onSel]); a guide line and a dot per line at the picked day; day notes as small outlined
 * dots under the days they fall on. One Canvas draw; TalkBack reads [talk] and has Earlier day / Later day.
 */
@Composable
private fun OverlayChart(l: VwLines, dates: List<LocalDate>, sel: Int?, onSel: (Int) -> Unit, notes: List<Pair<Int, String>>, talk: String) {
    CappedScale(1.3f) { OverlayBody(l, dates, sel, onSel, notes, talk) }
}

@Composable
private fun OverlayBody(l: VwLines, dates: List<LocalDate>, sel: Int?, onSel: (Int) -> Unit, notes: List<Pair<Int, String>>, talk: String) {
    val c = air
    val tm = rememberTextMeasurer()
    val axis = AirType.secondary.copy(color = c.text2)
    val real = DayClock.today(LocalClock.current) // 5.2 V10 (B12): the day you lived, as the kept days are dated
    val ticks = remember(dates, real) { dayTicks(dates, real) }
    val cols = l.lines.indices.map { vwColor(it) }
    val n = dates.size
    val pick by rememberUpdatedState(onSel)
    val now by rememberUpdatedState(sel)
    val labelH = with(LocalDensity.current) { tm.measure("Ag", axis).size.height.toDp() }
    Canvas(
        Modifier.fillMaxWidth().height(6.dp + VW_PLOT + 18.dp + labelH)
            .clearAndSetSemantics {
                contentDescription = talk
                if (n > 0) customActions = listOf(
                    CustomAccessibilityAction("Earlier day") { val i = (now ?: (n - 1)) - 1; if (i >= 0) pick(i); true },
                    CustomAccessibilityAction("Later day") { val i = (now ?: (n - 1)) + 1; if (i < n) pick(i); true },
                )
            }
            .pointerInput(n) { detectTapGestures { p -> vwSlot(p.x, size.width.toFloat(), n)?.let { pick(it) } } }
            .pointerInput(n) {
                var last = -1
                detectHorizontalDragGestures(onDragStart = { p ->
                    last = vwSlot(p.x, size.width.toFloat(), n) ?: -1
                    if (last >= 0) pick(last)
                }) { ch, _ ->
                    val i = vwSlot(ch.position.x, size.width.toFloat(), n) ?: return@detectHorizontalDragGestures
                    if (i != last) { last = i; pick(i) }
                }
            },
    ) {
        if (n == 0) return@Canvas
        val top = 6.dp.toPx()
        val h = VW_PLOT.toPx()
        val w = size.width
        val sw = w / n
        fun x(i: Int) = sw * (i + 0.5f)
        for (k in 0..2) drawLine(c.grid, Offset(0f, top + h * k / 2f), Offset(w, top + h * k / 2f), 1.dp.toPx())
        l.lines.forEachIndexed { li, line ->
            val lo = line.lo ?: return@forEachIndexed
            val hi = line.hi ?: return@forEachIndexed
            fun y(v: Double) = top + h - (0.06f + 0.88f * Views.frac(v, lo, hi).toFloat()) * h
            // a year of days: thinner lines so each stays readable where they cross (the dotted one a little wider to show its dots)
            val width = if (n > 120) (if (li == 2) 2.dp.toPx() else 1.5.dp.toPx()) else if (li == 2) 3.dp.toPx() else 2.5.dp.toPx()
            var path: Path? = null
            var lone: Offset? = null
            fun flush() {
                path?.let { drawPath(it, cols[li], style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = vwEffect(li))) }
                lone?.let { drawCircle(cols[li], width * 1.2f, it) }
                path = null
                lone = null
            }
            for (i in 0 until n) {
                val v = line.values.getOrNull(i)
                if (v == null) { flush(); continue }
                val p = Offset(x(i), y(v))
                if (path == null && lone == null) lone = p
                else {
                    if (path == null) { path = Path().apply { moveTo(lone!!.x, lone!!.y) }; lone = null }
                    path!!.lineTo(p.x, p.y)
                }
            }
            flush()
        }
        // the picked day: a guide line and a ringed dot on each line
        sel?.takeIf { it in 0 until n }?.let { i ->
            drawLine(c.text2, Offset(x(i), top), Offset(x(i), top + h), 1.dp.toPx())
            l.lines.forEachIndexed { li, line ->
                val lo = line.lo ?: return@forEachIndexed
                val hi = line.hi ?: return@forEachIndexed
                val v = line.values.getOrNull(i) ?: return@forEachIndexed
                val p = Offset(x(i), top + h - (0.06f + 0.88f * Views.frac(v, lo, hi).toFloat()) * h)
                drawCircle(c.surface, 6.dp.toPx(), p)
                drawCircle(cols[li], 4.5.dp.toPx(), p)
            }
        }
        // day notes: a small outlined dot under the day, above the dates, never over the lines
        val ny = top + h + 7.dp.toPx()
        for ((i, _) in notes) if (i in 0 until n) drawCircle(c.text, 3.dp.toPx(), Offset(x(i), ny), style = Stroke(1.5.dp.toPx()))
        var nextLeft = Float.MAX_VALUE
        for ((i, word) in ticks.sortedByDescending { it.first }) {
            if (i !in 0 until n) continue
            val m = tm.measure(word, axis)
            val xx = (x(i) - m.size.width / 2f).coerceIn(0f, (w - m.size.width).coerceAtLeast(0f))
            if (xx + m.size.width + 8.dp.toPx() > nextLeft) continue
            drawText(m, topLeft = Offset(xx, top + h + 14.dp.toPx()))
            nextLeft = xx
        }
    }
}

/** "Resting heart rate and sleep over the last 90 days, each on its own scale. ... Picked Tue 24 Nov: ..." */
private fun vwTalk(l: VwLines, range: String, dates: List<LocalDate>, sel: Int?, real: LocalDate, notes: List<Pair<Int, String>>): String = buildString {
    append("${l.names.joinToString(", ")} over the last $range, each on its own scale. ")
    l.lines.forEachIndexed { i, line ->
        if (line.lo == null || line.hi == null) append("${l.names[i]}: no value. ")
        else append("${l.names[i]} from ${l.fmt(i, line.lo)} to ${l.fmt(i, line.hi)}, ${line.n} days. ")
    }
    sel?.let { s ->
        dates.getOrNull(s)?.let { d ->
            append("Picked ${Fmt.date(d, real)}: ")
            append(l.lines.indices.joinToString("; ") { i -> "${l.names[i]} ${l.lines[i].values.getOrNull(s)?.let { v -> l.fmt(i, v) } ?: "no value"}" })
            append(".")
            notes.filter { it.first == s }.forEach { append(" Note: ${it.second}.") }
        }
    }
}

/** The day a view opens on: the newest with a value for every line, else the newest with any value (-1: none). */
private fun vwNewest(l: VwLines): Int {
    val n = l.lines.maxOfOrNull { it.values.size } ?: 0
    return (n - 1 downTo 0).firstOrNull { i -> l.lines.all { it.values.getOrNull(i) != null } }
        ?: (l.lines.maxOfOrNull { line -> line.values.indexOfLast { it != null } } ?: -1)
}

/** One number in the readout: its line key, name and value on the picked day. */
@Composable
private fun ReadoutRow(i: Int, name: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (i >= 0) { LineKey(i); Spacer(Modifier.width(12.dp)) }
        T(name, AirType.body, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        T(value, AirType.bodyStrong, align = TextAlign.End)
    }
}

/** A saved view: range chips, every number on one axis, the key, one readout at the picked day, edit and delete. */
@Composable
private fun ViewScreen(v: SavedView, s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val real = DayClock.today(LocalClock.current) // 5.2 V10 (B12): the day you lived, as the kept days are dated
    val book = rememberBook(s)
    val own = s.out.views.own
    val dates = remember(book.today, v.days) { Views.dates(book.today, v.days) }
    val l = rememberLines(book, v.keys, dates, own)
    val notes = noteSlots(dates, true, s)
    val pick0 = LocalPick.current
    var picked by remember(v.id, v.days) { mutableIntStateOf(pick0 ?: -1) }
    val newest = vwNewest(l)
    val sel = if (picked in dates.indices) picked else if (newest >= 0) newest else dates.lastIndex
    DetailScreen(v.name, vwInfo) {
        needs("numbers", s)?.let { NeedsBlock(it); return@DetailScreen }
        ChoiceChips(Views.RANGE_WORDS, Views.RANGES.indexOf(v.days).coerceAtLeast(0)) { k ->
            a.out(OutCmd.Views(ViewsCmd.SaveView(v.copy(days = Views.RANGES[k]))))
            picked = -1
        }
        if (l.lines.size < 2) Note("This view has one number left: the other was deleted. Edit the view to pick a second.")
        if (l.lines.all { it.n == 0 }) {
            EmptyBlock("No day of the last ${Views.rangeWord(v.days)} has a value for these numbers.")
        } else {
            Panel {
                OverlayChart(l, dates, sel, { picked = it }, notes, vwTalk(l, Views.rangeWord(v.days), dates, sel, real, notes))
                Spacer(Modifier.height(4.dp))
                DayStepper(dates, sel) { picked = it }
                Spacer(Modifier.height(12.dp))
                ChartKey(l)
            }
            val day = dates.getOrNull(sel)
            if (day != null) Section(Fmt.date(day, real)) {
                RowGroup {
                    l.lines.forEachIndexed { i, line ->
                        if (i > 0) Divider()
                        ReadoutRow(i, l.names[i], line.values.getOrNull(sel)?.let { l.fmt(i, it) } ?: "no value")
                    }
                    notes.filter { it.first == sel }.forEach { (_, words) ->
                        Divider()
                        ReadoutRow(-1, "Note", words)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Note("Each line on its own scale: its lowest day of the range at the bottom, its highest at the top. Lines that rise together are a link, not a cause. Counts that add up through the day join the next morning.")
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton("Edit this view", modifier = Modifier.fillMaxWidth()) { nav.open(X413.ROUTE + "views/edit/${v.id}") }
            TextButton("Delete this view") { a.out(OutCmd.Views(ViewsCmd.DeleteView(v.id))); nav.back() }
            TextButton("All your views") { nav.open(X413.ROUTE + "views") }
        }
    }
}

/** New view (or Edit view): pick two or three numbers, the range and a name; a preview once two are picked. [start]: picks to begin with. */
@Composable
internal fun ViewEditScreen(s: UiState, edit: SavedView?, start: List<String>? = null) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val real = DayClock.today(LocalClock.current) // 5.2 V10 (B12): the day you lived, as the kept days are dated
    val st = s.out.views
    val own = st.own
    val book = rememberBook(s)
    var picks by remember(edit?.id) { mutableStateOf(start ?: edit?.keys ?: emptyList()) }
    var days by remember(edit?.id) { mutableIntStateOf(edit?.days ?: 90) }
    var name by remember(edit?.id) { mutableStateOf(edit?.name ?: "") }
    var full by remember { mutableStateOf(false) }
    var pv by remember { mutableIntStateOf(-1) }
    val all = remember(own) { Views.pickable(own) }
    val counts = remember(book, all) { all.associate { it.key to book.series(it.key).size } }
    val offer = all.filter { (counts[it.key] ?: 0) >= 3 || it.key in picks }.ifEmpty { all }
    val suggestion = vwKeyWords(picks, own).take(40)
    DetailScreen(if (edit == null) "New view" else "Edit view", vwInfo) {
        if (edit == null && st.views.size >= Views.MAX) {
            EmptyBlock("You keep ${Views.MAX} views, the most there can be. Delete one to keep another.")
            return@DetailScreen
        }
        Section("Numbers") {
            Note("Pick two or three. Picked: ${picks.size} of 3.")
            if (picks.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                RowGroup {
                    picks.forEachIndexed { i, k ->
                        if (i > 0) Divider()
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            LineKey(i)
                            Spacer(Modifier.width(12.dp))
                            T(Views.of(k, own)?.name ?: k, AirType.body, Modifier.weight(1f))
                            TextButton("Remove") { picks = picks - k; full = false }
                        }
                    }
                }
            }
            for (g in 0..3) {
                val items = offer.filter { it.group == g }
                if (items.isEmpty()) continue
                Spacer(Modifier.height(12.dp))
                T(Views.GROUPS[g], AirType.label, color = air.text2)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items.forEach { n ->
                        Chip(n.name, n.key in picks) {
                            when {
                                n.key in picks -> { picks = picks - n.key; full = false }
                                picks.size >= 3 -> full = true
                                else -> picks = picks + n.key
                            }
                        }
                    }
                }
            }
            if (full) { Spacer(Modifier.height(8.dp)); ToneLine("Three at most: remove one to pick another.", Tone.WATCH) }
            Spacer(Modifier.height(8.dp))
            Note("Numbers with under 3 days kept are not listed.")
        }
        Section("Range") { ChoiceChips(Views.RANGE_WORDS, Views.RANGES.indexOf(days).coerceAtLeast(0)) { days = Views.RANGES[it] } }
        if (picks.size >= 2) {
            val dates = remember(book.today, days) { Views.dates(book.today, days) }
            val l = rememberLines(book, picks, dates, own)
            val newest = vwNewest(l)
            val sel = if (pv in dates.indices) pv else newest.takeIf { it >= 0 }
            Section("Preview") {
                Panel {
                    OverlayChart(l, dates, sel, { pv = it }, noteSlots(dates, true, s), vwTalk(l, Views.rangeWord(days), dates, sel, real, emptyList()))
                    Spacer(Modifier.height(12.dp))
                    ChartKey(l)
                }
            }
        } else Note("Pick at least two numbers to see them together.")
        Section("Name") { VwField(name, 40, "The view's name", suggestion.ifEmpty { "Name this view" }) { name = it } }
        FilledButton(if (edit == null) "Keep this view" else "Keep the changes", modifier = Modifier.fillMaxWidth()) {
            if (picks.size < 2) return@FilledButton
            val id = edit?.id ?: Views.nextId(st.views.map { it.id })
            a.out(OutCmd.Views(ViewsCmd.SaveView(SavedView(id, name.ifBlank { suggestion }, picks, days))))
            nav.back()
            if (edit == null) nav.open(X413.ROUTE + "views/v/$id")
        }
        if (picks.size < 2) Note("A view keeps two or three numbers: pick ${2 - picks.size} more to keep it.")
    }
}

// ---------------------------------------------------------------- V9 the formula editor and an own number's screen

/** [word] put in at the cursor of [tf], with a space before when it needs one; the cursor after it. */
private fun vwInsert(tf: TextFieldValue, word: String): TextFieldValue {
    val t = tf.text
    val a = tf.selection.min.coerceIn(0, t.length)
    val b = tf.selection.max.coerceIn(0, t.length)
    val before = t.substring(0, a)
    val after = t.substring(b)
    val ins = (if (before.isEmpty() || before.last().isWhitespace()) "" else " ") + word + " "
    val nt = (before + ins + after.trimStart()).take(Formula.MAX_LEN)
    return TextFieldValue(nt, TextRange((before.length + ins.length).coerceAtMost(nt.length)))
}

/** New own number (or Edit): the formula with a live check, the signs and names to put in, a preview, name, unit and better way. */
@Composable
internal fun OwnEditScreen(s: UiState, edit: OwnNum?, start: OwnNum? = null) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val c = air
    val real = DayClock.today(LocalClock.current) // 5.2 V10 (B12): the day you lived, as the kept days are dated
    val st = s.out.views
    val first = start ?: edit
    var tf by remember(edit?.id) { mutableStateOf(TextFieldValue(first?.formula.orEmpty(), TextRange(first?.formula?.length ?: 0))) }
    var name by remember(edit?.id) { mutableStateOf(first?.name.orEmpty()) }
    var unit by remember(edit?.id) { mutableStateOf(first?.unit.orEmpty()) }
    var up by remember(edit?.id) { mutableIntStateOf(when (first?.up) { true -> 0; false -> 1; null -> 2 }) }
    val parsed = remember(tf.text) { Formula.parse(tf.text) }
    val book = rememberBook(s)
    val vals = remember(book, parsed) { (parsed as? FParse.Ok)?.let { book.of(it) } }
    DetailScreen(if (edit == null) "New own number" else "Edit own number", ownToolInfo) {
        if (edit == null && st.own.size >= Views.MAX) {
            EmptyBlock("You keep ${Views.MAX} own numbers, the most there can be. Delete one to make another.")
            return@DetailScreen
        }
        Section("Formula", ownToolInfo) {
            BasicTextField(
                tf, { if (it.text.length <= Formula.MAX_LEN) tf = it.copy(text = it.text.replace('\n', ' ')) },
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                    .padding(horizontal = 12.dp, vertical = 16.dp).semantics { contentDescription = "The formula" },
                textStyle = AirType.bodyStrong.copy(color = c.text), cursorBrush = SolidColor(c.accent), maxLines = 4,
                decorationBox = { inner -> Box { if (tf.text.isEmpty()) T("For example steps / sleep", AirType.body, color = c.text2); inner() } },
            )
            Spacer(Modifier.height(8.dp))
            when (parsed) {
                is FParse.Ok -> {
                    ToneLine("Reads as: ${parsed.text}", Tone.GOOD)
                    val vv = vals.orEmpty()
                    val lastD = vv.keys.maxOrNull()
                    Note(
                        if (lastD == null) "No day has every number of this formula yet."
                        else "Newest: ${Fmt.num(vv.getValue(lastD), Views.dec(vv.values))} on ${Fmt.date(lastD, real)} · ${vv.size} day${if (vv.size == 1) "" else "s"} with a value",
                    )
                }
                is FParse.Err -> if (tf.text.isBlank()) Note("Tap the names and signs below, or type them.")
                else ToneLine(parsed.words + if (parsed.name != null) ". Pick a name below." else ".", Tone.WATCH)
            }
            Spacer(Modifier.height(12.dp))
            T("Signs", AirType.label, color = c.text2)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (sg in listOf("+", "-", "x", "/", "(", ")")) Chip(sg, false) { tf = vwInsert(tf, sg) }
            }
            for (g in listOf(0, 1, 2, 4)) {
                Spacer(Modifier.height(12.dp))
                T(Views.GROUPS[g], AirType.label, color = c.text2)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (Views.BASE + Views.FORMULA_ONLY).filter { it.group == g }.forEach { n -> Chip(n.name, false) { tf = vwInsert(tf, Formula.nameOf(n.key)) } }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note(
                "Each number counts in its own unit: sleep in hours, deep and REM sleep in minutes, distance in km, bedtime in minutes after noon (23:30 is 690), wake time in minutes after midnight. " +
                    "Active minutes: Air Live's count from your band's minutes, on days worn 8 hours or more. Circuits: the circuits you finish in Air Live each day. Own numbers cannot be used inside a formula.",
            )
            st.activeWhy?.let { Spacer(Modifier.height(4.dp)); Note(it) }
        }
        if (vals != null && vals.isNotEmpty()) Section("Preview, last 30 days") {
            val dates = remember(book.today) { Views.dates(book.today, 30) }
            val dec = Views.dec(vals.values)
            val f: (Double) -> String = { Fmt.num(it, dec) + (unit.trim().takeIf { u -> u.isNotEmpty() }?.let { u -> " $u" } ?: "") }
            Panel {
                AirChart(
                    ChartData(
                        ChartKind.LINE, dates.map { vals[it] }, dates.map { Fmt.date(it, real) }, dayTicks(dates, real), unit.trim(), f,
                        "Your formula over the last 30 days: ${dates.count { vals[it] != null }} days with a value.",
                    ),
                    null, null,
                )
            }
        }
        Section("Name") { VwField(name, 40, "The number's name", (parsed as? FParse.Ok)?.text?.replaceFirstChar { it.uppercase() } ?: "Name this number") { name = it } }
        Section("Unit words") { VwField(unit, 24, "The number's unit words", "For example steps an hour") { unit = it } }
        Section("Which way is better") { Segmented(listOf("Higher", "Lower", "Neither"), up) { up = it } }
        FilledButton(if (edit == null) "Keep this number" else "Keep the changes", modifier = Modifier.fillMaxWidth()) {
            val p = parsed as? FParse.Ok ?: return@FilledButton
            val id = edit?.id ?: Views.nextId(st.own.map { it.id })
            val better = when (up) { 0 -> true; 1 -> false; else -> null }
            a.out(OutCmd.Views(ViewsCmd.SaveOwn(OwnNum(id, name.ifBlank { p.text.replaceFirstChar { it.uppercase() } }, p.text, unit, better))))
            nav.back()
            if (edit == null) nav.open(X413.ROUTE + "views/own/$id")
        }
        if (parsed is FParse.Err && tf.text.isNotBlank()) Note("The formula needs to read before it can be kept.")
    }
}

/** An own number's history: header with the picked day against its usual, range chips, the chart with note dots, the
 *  summary, where the day ranks, its formula and inputs, Share, Edit and Delete. */
@Composable
private fun OwnScreen(o: OwnNum, s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val real = DayClock.today(LocalClock.current) // 5.2 V10 (B12): the day you lived, as the kept days are dated
    val book = rememberBook(s)
    val parsed = remember(o.formula) { Formula.parse(o.formula) }
    val values = remember(book, o) { book.series(o.key) }
    val data = remember(values, o, book.today) { Views.history(o, values, book.today) }
    val tags = s.out.tags.tags.keys
    var range by rememberSaveable(o.id) { mutableIntStateOf(1) }
    val pick0 = LocalPick.current
    var picked by remember(o.id, range) { mutableIntStateOf(pick0 ?: -1) }
    val lastIdx = data?.let { d -> (d.size - 1 downTo 0).firstOrNull { !d.values[it].isNaN() } }
    val usualEnd = if (data != null && lastIdx != null) data.usual(lastIdx, tags) else null
    val dec = data?.def?.dec ?: 1
    val info = ownNumInfo(o, values.size, usualEnd?.let { Fmt.range(it.first, it.second, dec) + (o.unit.takeIf { u -> u.isNotBlank() }?.let { u -> " $u" } ?: "") })
    DetailScreen(o.name, info) {
        if (parsed is FParse.Err) {
            EmptyBlock("This formula does not read: ${parsed.words}. Edit it to fix it.")
            OwnActions(o, a, nav)
            return@DetailScreen
        }
        if (data == null || lastIdx == null) {
            EmptyBlock("No day has every number of this formula yet (${o.formula}). It fills in as your band syncs.")
            OwnFormula(o, parsed as FParse.Ok, book, values.size)
            OwnActions(o, a, nav)
            return@DetailScreen
        }
        val weeks = remember(data) { Rollups.of(data, Level.WEEK) }
        val months = remember(data) { Rollups.of(data, Level.MONTH) }
        val view = remember(data, range, lastIdx, real) { buildView(data, range, lastIdx, 0, weeks, months, real) }
        val sel = if (picked in view.chart.values.indices) picked else view.chart.values.lastIndex
        val selDate = if (view.days) view.dates.getOrNull(sel) else null
        val selValue = view.chart.values.getOrNull(sel)
        val selUsual = selDate?.let { data.usual(data.indexOf(it), tags) }
        val def = data.def
        // 1. the picked day against your usual
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selValue != null) numText(def, selValue).let { (v, u) -> ValueUnit(v, u, AirType.numXL, Modifier.weight(1f)) }
                else T("–", AirType.numXL, Modifier.weight(1f), air.text2)
                if (selValue != null && selUsual != null) StatusPill(toneOf(selValue, selUsual.first, selUsual.second, o.up, YourUsual.step(def.dec)), toneWord(selValue, selUsual.first, selUsual.second, o.up, YourUsual.step(def.dec))) // 5.2 row 16 (C-48 a): as the line below writes it
            }
            Spacer(Modifier.height(4.dp))
            val vs = when {
                selValue == null -> "no value"
                selUsual != null -> Fmt.vsUsual(selValue, selUsual.first, selUsual.second, def.unit, def.dec)
                !view.days -> "average"
                else -> "not enough days yet for your usual"
            }
            T("${view.chart.labels.getOrElse(sel) { "" }} · $vs", AirType.body, color = air.text2)
            T("Worked out: ${o.formula}", AirType.body)
            WorkedOut(info)
        }
        // 2. range, 3. the chart with your day notes
        ChoiceChips(RANGE_WORDS, range) { range = it; picked = -1 }
        Panel { AirChart(view.chart.copy(notes = noteSlots(view.dates, view.days, s)), sel, { picked = it }) }
        // 4. the summary
        val shown = view.chart.values.filterNotNull()
        if (shown.isNotEmpty()) {
            val ix = view.chart.values.indices.filter { view.chart.values[it] != null }
            val rows = ArrayList<Triple<String, String?, String>>()
            rows += Triple(if (view.days) "Average" else "Average of the ${if (range == 3) "weeks" else "months"}", null, numLine(def, shown.average()))
            val hiI = ix.maxBy { view.chart.values[it]!! }
            val loI = ix.minBy { view.chart.values[it]!! }
            if (o.up != null) {
                val best = if (o.up) hiI else loI
                val worst = if (o.up) loI else hiI
                rows += Triple(if (view.days) "Best day" else "Best", view.chart.labels[best], numLine(def, view.chart.values[best]!!))
                rows += Triple(if (view.days) "Weakest day" else "Weakest", // round 4 P-69: the worst day by the number's better way, never "hardest"
                     view.chart.labels[worst], numLine(def, view.chart.values[worst]!!))
            } else {
                rows += Triple("Highest", view.chart.labels[hiI], numLine(def, view.chart.values[hiI]!!))
                rows += Triple("Lowest", view.chart.labels[loI], numLine(def, view.chart.values[loI]!!))
            }
            ValueRows(rows)
        }
        // 5. where the day ranks among your days (V3)
        WhereTodayRanks(o.name, o.up, { numLine(def, it) }, values, selDate ?: data.dateAt(lastIdx), s)
        if (selDate != null) OutlinedButton("Open ${Fmt.date(selDate, real)}", modifier = Modifier.fillMaxWidth()) { a.hist(HistCmd.ViewDay(if (selDate == real) null else selDate)) }
        if (selDate != null) HistoryNoteRow(selDate, s)
        // 6. the formula and its numbers
        OwnFormula(o, parsed as FParse.Ok, book, values.size)
        OwnActions(o, a, nav)
    }
}

/** The formula, each number in it with its days, and the days all of them meet. */
@Composable
private fun OwnFormula(o: OwnNum, p: FParse.Ok, book: Book, days: Int) {
    Section("Its formula") {
        T("${o.name} = ${o.formula}", AirType.bodyStrong)
        Spacer(Modifier.height(8.dp))
        ValueRows(p.keys.map { k -> Triple(Views.of(k, book.own)?.name ?: k, "days with a value", "${book.series(k).size}") } +
            Triple("Every number on the same day", "the days this number has", "$days"))
        Spacer(Modifier.height(8.dp))
        Note("A day has a value only when every number in the formula has one that day; a division by zero gives no value. Your usual leaves tagged days out.")
    }
}

/** Share (a small text file through the app you pick), Edit, Delete. */
@Composable
private fun OwnActions(o: OwnNum, a: Actions, nav: Nav) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton("Share as a file", Icons.Rounded.Share, Modifier.fillMaxWidth()) {
            a.shareFile(ViewsStore.fileName(o), "text/plain", ViewsStore.fileText(o).toByteArray(Charsets.UTF_8))
        }
        Note("Sends the name, the formula, the unit words and the better way as a small .airnum file through the app you pick: no values and none of your data. Another Air Live opens it in WEEK > All ${Metrics.all.size} numbers > Open a shared number.") // round 5 C-125: a REDLINE place
        OutlinedButton("Edit this number", modifier = Modifier.fillMaxWidth()) { nav.open(X413.ROUTE + "views/own/${o.id}/edit") }
        TextButton("Delete this number") { a.out(OutCmd.Views(ViewsCmd.DeleteOwn(o.id))); nav.back() }
    }
}

/** The end of an own number's screen on its own (its formula, Share, Edit, Delete): the render tests show Share with it. */
@Composable
internal fun OwnEnd(o: OwnNum, s: UiState) {
    val p = Formula.parse(o.formula) as? FParse.Ok ?: return
    val book = rememberBook(s)
    OwnFormula(o, p, book, book.series(o.key).size)
    OwnActions(o, LocalActs.current, LocalNav.current)
}
