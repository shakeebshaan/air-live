package app.small.airlive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.14b, fork E on screen: X22 the everything dashboard ("x414b:dash", its arranging page "x414b:dash/arrange" and
 * the Today card "dash") and X23 dashboard replay ("x414b:dash/replay" or "x414b:dash/replay/<date>").
 *
 * Smooth by build: the board is a lazy grid (only the tiles on screen exist), every tile's value is worked out once per state
 * change and compared, so an unchanged tile is skipped; a count-up, line draw, ring fill or zone sweep runs only when its
 * value changed and is read in the draw phase (no recomposition per frame). Motion full, calm or off; the phone's Remove
 * animations means off. Replay moves its numbers in the draw phase too.
 */

/** The (i) sheets: the "what" lines are literals so the trust layer can read them (ExplainTest). */
private fun boardInfo() = InfoText(
    "One tile for every number Air Live shows, built from the app's own lists of numbers, so none is missed. A tile moves only " +
        "when its value changes; tap it for its own screen, hold it to pin it.",
    DashText.HOW, DashText.FROM,
)

private fun replayInfo() = InfoText(
    "A kept day played from 00:00 to 24:00 in 20 seconds, with the tiles that have minute data moving to their value at each " +
        "minute.",
    DashText.REPLAY_HOW, DashText.REPLAY_FROM,
)

private val TILE_NUM: TextStyle get() = AirType.numL.copy(fontSize = 28.sp, lineHeight = 34.sp)
/** P-8 (critic round 1): a value is never cut. Numbers shrink to fit down to titleM's size; a word value that still does
 *  not fit wraps to two lines of this smaller style, which fill the same slot (2 x 17 = 34 sp). */
private val TILE_WORDS: TextStyle get() = AirType.label.copy(fontWeight = FontWeight.SemiBold, lineHeight = 17.sp)
private val TILE_MIN_SP: Float get() = AirType.titleM.fontSize.value

private fun motionOf(s: UiState, still: Boolean): DashMotion = if (still) DashMotion.OFF else DashMotion.of(s.out.pref(Dash.MOTION))

/** Every tile's value (or only [only]): series worked out again when their sources change, own numbers per state change. */
@Composable
private fun rememberVals(s: UiState, only: Set<String>? = null): Map<String, DashVal> {
    val clock = LocalClock.current
    val zone = clock.zone
    val today = Dash.today(s, clock)
    val real = DayClock.today(clock)
    val defs = remember(only) { Dash.seriesDefs().let { l -> if (only == null) l else l.filter { "s:${it.key}" in only } } }
    val series = remember(s.insight, s.lab.results, s.out.dash.scores, today, real, defs) { Dash.seriesVals(s, today, zone, s.out.dash.scores, defs, real) }
    // the own numbers: the first time at once (the first frame and renders have them), then off the main thread on each change
    val first = remember { Dash.numVals(Dash.reg, DashCtx(s, today, clock.millis(), zone, real), only = only) }
    var nums by remember { mutableStateOf(first) }
    LaunchedEffect(s, today, real, only) {
        nums = withContext(Dispatchers.Default) { Dash.numVals(Dash.reg, DashCtx(s, today, clock.millis(), zone, real), only = only) }
    }
    return remember(series, nums) { series + nums }
}

private fun openTile(nav: Nav, open: String) {
    if (open.startsWith("tab:")) nav.tab(open.removePrefix("tab:").toIntOrNull() ?: 0) else nav.open(open)
}

// ---------------------------------------------------------------- Today card and Settings line

/**
 * Today card "dashboard" (TODAY_CARDS, after "Heart now"): the pinned tiles, or with nothing pinned (4.15.1, user ask, 13 Dec
 * "Nothing useful here show trends data") your trends: up to 6 numbers with a value and their 30-day lines; then the way in.
 */
@Composable
fun DashTodayCard(s: UiState) {
    if (s.past) return
    val nav = LocalNav.current
    val reg = Dash.reg
    val pins = s.out.dash.pins.mapNotNull { reg.byId[it] }.take(Dash.TODAY_PINS)
    val open = { nav.open(X414b.ROUTE + "dash") }
    val ids = remember(pins) { if (pins.isEmpty()) Dash.TODAY_AUTO_KEYS.map { "s:$it" }.toSet() else pins.map { it.id }.toSet() }
    val vals = rememberVals(s, ids)
    val tiles = if (pins.isEmpty()) remember(vals) { Dash.todayAuto(vals, reg) } else pins
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SummaryCard(
            Icons.Rounded.SpaceDashboard, "Everything dashboard", null,
            line = when {
                pins.isNotEmpty() -> "${pins.size} pinned of ${reg.tiles.size} numbers"
                tiles.isEmpty() -> "${reg.tiles.size} numbers in one place. Your trends show here once the band has synced a few days."
                else -> "Your trends over the last 30 days"
            },
            onClick = open,
        )
        if (tiles.isNotEmpty()) {
            val motion = motionOf(s, LocalStill.current)
            Spacer(Modifier.height(8.dp))
            TileRows(tiles, if (LocalDensity.current.fontScale > 1.5f) 1 else 2) { t, m ->
                Tile(t, vals[t.id] ?: DashVal.none("Nothing yet"), false, motion, { openTile(nav, t.open) }, null, m, small = true)
            }
            TextButton("All ${reg.tiles.size} numbers", onClick = open)
        }
    }
}

/** The second line of Settings > Everything dashboard (the row opens "x414b:dash"). */
fun dashLine(s: UiState): String {
    val n = Dash.reg.tiles.size
    val p = s.out.dash.pins.count { it in Dash.reg.byId }
    return "$n numbers" + (if (p > 0) ", $p pinned" else "") + ". Replay a day in 20 seconds"
}

// ---------------------------------------------------------------- screens

/** "x414b:dash" (the dashboard; "dash/find/<words>", "dash/group/<tab>"), "x414b:dash/arrange" and "x414b:dash/replay..." (X23). */
@Composable
fun DashScreen(id: String, s: UiState) {
    // M9: the frame meter's page is the screen's route; this counts the screen's recompositions a second under it
    Probe(X414b.ROUTE + id)
    when {
        id.startsWith("dash/replay") -> ReplayScreen(id, s)
        id.startsWith("dash/arrange") -> ArrangeScreen(s)
        // a link straight to some numbers: "dash/find/<words>" or "dash/group/<tab>"
        id.startsWith("dash/find/") -> Board(s, q0 = id.removePrefix("dash/find/"))
        id.startsWith("dash/group/") -> Board(s, filter0 = id.removePrefix("dash/group/"))
        else -> Board(s)
    }
}

/** The banners every detail shows (ClearApp's Banner is private there): a past day, the made-up heart rate, demo mode. */
@Composable
private fun Banners(s: UiState) {
    val a = LocalActs.current
    s.hist.past?.let { p -> PastDayBanner("Showing ${Fmt.date(p.date)} as it stood that evening") { a.hist(HistCmd.ViewDay(null)) } }
    SimBanner(s)
    SampleBanner(s)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Board(s: UiState, q0: String = "", filter0: String? = null) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val still = LocalStill.current
    val motion = motionOf(s, still)
    val reg = Dash.reg
    val u = s.out.dash
    val demo = Demo.on(s.out)
    val vals = rememberVals(s)
    var q by rememberSaveable { mutableStateOf(q0) }
    var filter by rememberSaveable { mutableStateOf(filter0) }
    val pins = u.pins.filter { it in reg.byId }
    val pinSet = pins.toSet()
    val secs = remember(reg, pins, u.order, q, filter) { Dash.sections(reg, pins, u.order, q, filter) }
    // 4.15.1: tiles with no value yet fold into one line of names per section (user ask, 13 Dec "Everything mostly empty")
    val folds = remember(secs, vals) { secs.map { it to Dash.fold(it, vals) } }
    val filled = remember(vals) { reg.tiles.count { vals[it.id]?.empty == false } }
    var opened by rememberSaveable { mutableStateOf(listOf<String>()) }
    val grid = rememberLazyGridState()
    val scrolled by remember { derivedStateOf { grid.firstVisibleItemIndex > 0 || grid.firstVisibleItemScrollOffset > 0 } }
    val fs = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    val info = boardInfo()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        DetailTopBar("Everything dashboard", info, scrolled)
        Banners(s)
        LazyVerticalGrid(
            GridCells.Adaptive(156.dp * fs), Modifier.fillMaxSize().navigationBarsPadding(), state = grid,
            // 6.0.1: room to scroll the last tiles clear of the bug button
            contentPadding = PaddingValues(start = Space.side, end = Space.side, top = 8.dp, bottom = 24.dp + bugRoom(underBar = false)),
            horizontalArrangement = Arrangement.spacedBy(Space.cardGap), verticalArrangement = Arrangement.spacedBy(Space.cardGap),
        ) {
            item(key = "head", span = { GridItemSpan(maxLineSpan) }, contentType = "head") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Note(
                        "$filled of ${reg.tiles.size} numbers have a value now. The rest wait for a test, a game or more days, " +
                            "listed by name under each group. Tap a tile to open it, hold it to pin it.",
                    )
                    s.insErr?.let { err ->
                        Panel {
                            T("Scores could not be worked out", AirType.label, color = air.text)
                            Note("A fault in the app, not in your data: Strain, Readiness and the other worked-out numbers stay empty until it is fixed. A screenshot of this card is enough to fix it.")
                            Spacer(Modifier.height(4.dp))
                            T(err, AirType.secondary, color = air.text2, maxLines = 6)
                        }
                    }
                    SearchField(q) { q = it }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("All", filter == null) { filter = null }
                        Chip("Pinned ${pins.size}", filter == Dash.PINNED) { filter = Dash.PINNED }
                        for (g in DashGroup.entries) {
                            val n = reg.tiles.count { it.group == g }
                            if (n > 0) Chip("${g.word} $n", filter == g.word) { filter = g.word }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TonalButton("Replay a day", Icons.Rounded.Replay) { nav.open(X414b.ROUTE + "dash/replay") }
                        OutlinedButton("Arrange", Icons.Rounded.SwapVert) { nav.open(X414b.ROUTE + "dash/arrange") }
                    }
                    if (demo) Note("Sample numbers. Pins, order and replay are off while demo mode is on.")
                }
            }
            for ((sec, fold) in folds) {
                item(key = "h:" + sec.key, span = { GridItemSpan(maxLineSpan) }, contentType = "group") {
                    GroupHead(sec.title, sec.tiles.size, fold.shown.size.takeIf { fold.empty.isNotEmpty() })
                }
                items(fold.shown, key = { sec.prefix + it.id }, contentType = { "tile" }) { t ->
                    val pinned = t.id in pinSet
                    Tile(
                        t, vals[t.id] ?: DashVal.none("Nothing yet"), pinned, motion, { openTile(nav, t.open) },
                        if (demo) null else ({ a.out(OutCmd.Dash(DashCmd.Pin(t.id, !pinned))) }),
                    )
                }
                if (fold.empty.isNotEmpty()) item(key = "f:" + sec.key, span = { GridItemSpan(maxLineSpan) }, contentType = "fold") {
                    val open = sec.key in opened
                    EmptyFold(sec.title, fold.empty, open, { opened = if (open) opened - sec.key else opened + sec.key }) { t -> openTile(nav, t.open) }
                }
            }
            if (secs.all { it.tiles.isEmpty() }) item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                EmptyBlock(if (q.isNotBlank()) "No number matches “${q.trim()}”." else "Nothing pinned yet. Hold a tile to pin it.")
            }
            item(key = "foot", span = { GridItemSpan(maxLineSpan) }, contentType = "foot") {
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Section("Motion") {
                        Segmented(DashMotion.entries.map { it.word }, DashMotion.of(s.out.pref(Dash.MOTION)).ordinal) { i ->
                            a.out(OutCmd.Pref(Dash.MOTION, DashMotion.entries[i].key))
                        }
                        Spacer(Modifier.height(8.dp))
                        Note(
                            if (still) "Remove animations is on for this phone, so every change shows at once."
                            else when (motion) {
                                DashMotion.FULL -> "When a value changes its number counts up, its line draws, its ring fills or its zone colour sweeps across. Nothing moves otherwise."
                                DashMotion.CALM -> "When a value changes its number counts up briefly; lines and rings follow quietly, colours change at once."
                                DashMotion.OFF -> "Every change shows at once."
                            },
                        )
                    }
                    val without = reg.without
                    if (without.isNotEmpty()) Section("Numbers without a tile") {
                        Note("Each of these is a chart, a list or a sentence with no single value; it stays on its own screen.")
                        Spacer(Modifier.height(8.dp))
                        RowGroup {
                            without.forEachIndexed { i, (name, why) ->
                                if (i > 0) Divider()
                                ListRow(name, why.replaceFirstChar { it.uppercase() })
                            }
                        }
                    }
                    WorkedOut(info)
                }
            }
        }
    }
}

@Composable
private fun SearchField(q: String, onChange: (String) -> Unit) {
    val c = air
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = c.text2)
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            q, { onChange(it.replace('\n', ' ').take(40)) },
            Modifier.weight(1f).padding(vertical = 12.dp).semantics { contentDescription = "Find a number" },
            textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), singleLine = true,
            decorationBox = { inner -> Box { if (q.isEmpty()) T("Find a number: sleep, steps, zone", AirType.body, color = c.text2, maxLines = 1); inner() } },
        )
        if (q.isNotEmpty()) TextButton("Clear") { onChange("") }
    }
}

@Composable
private fun GroupHead(title: String, n: Int, withValue: Int? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.Bottom) {
        T(title, AirType.titleM, Modifier.weight(1f).semantics { heading() })
        Note(
            when {
                withValue != null -> "$withValue of $n with a value"
                n == 1 -> "1 number"
                else -> "$n numbers"
            },
        )
    }
}

/**
 * 4.15.1: a section's numbers with no value yet, as one row ("14 not measured yet" and the first names); open, each name is a
 * button to its own screen (where its test, game or reason is). One TalkBack node for the row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyFold(group: String, tiles: List<DashTile>, open: Boolean, onToggle: () -> Unit, onOpen: (DashTile) -> Unit) {
    val c = air
    val n = tiles.size
    val head = if (n == 1) "1 not measured yet" else "$n not measured yet"
    Column(Modifier.fillMaxWidth().clip(Radius.card).border(1.dp, c.outline, Radius.card)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClickLabel = if (open) "Hide them" else "Show them", onClick = onToggle)
                .clearAndSetSemantics {
                    contentDescription = "$group: $head. " + (if (open) "Shown" else "Hidden")
                    role = Role.Button
                    onClick(if (open) "Hide them" else "Show them") { onToggle(); true }
                }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                T(head, AirType.label, color = c.text)
                if (!open) T(tiles.joinToString(", ") { it.name }, AirType.secondary, color = c.text2, maxLines = 1)
            }
            Icon(if (open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown, null, Modifier.size(24.dp), tint = c.text2)
        }
        if (open) {
            FlowRow(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (t in tiles) NameChip(t.name) { onOpen(t) }
            }
        }
    }
}

/** A number's name as a button to its own screen (48 dp target, outlined pill). */
@Composable
private fun NameChip(name: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Open $name", onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.heightIn(min = 36.dp).clip(Radius.full).border(1.dp, air.outline, Radius.full).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            T(name, AirType.label, color = air.text2, maxLines = 2)
        }
    }
}

/** Tiles in rows of [cols] (a non-lazy grid for a few tiles: the Today card and replay). */
@Composable
private fun <I> TileRows(items: List<I>, cols: Int, tile: @Composable (I, Modifier) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.cardGap)) {
        for (row in items.chunked(cols)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.cardGap)) {
                for (t in row) tile(t, Modifier.weight(1f))
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

// ---------------------------------------------------------------- one tile

/**
 * One tile: its name, its value (counting up on a change), the unit, the day and where it comes from, and its look: a
 * history line, a ring, a zone bar. One TalkBack node: name, value, unit, day, source; tap opens, a custom action pins.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    t: DashTile, v: DashVal, pinned: Boolean, motion: DashMotion, onOpen: () -> Unit, onPin: (() -> Unit)?,
    modifier: Modifier = Modifier, small: Boolean = false,
) {
    val c = air
    val zoneWord = v.zone?.takeIf { t.look == TileLook.ZONE && it in 1..5 && !v.text.startsWith("Zone") }?.let { "Zone $it" }
    val note = if (v.empty) v.note else listOf(v.unit, zoneWord.orEmpty(), v.note).filter { it.isNotEmpty() }.joinToString(" · ")
    val pinWord = if (pinned) "Unpin" else "Pin"
    val desc = buildString {
        append(t.name); append(". ")
        if (v.empty) append("No value. ") else { append(v.text); if (v.unit.isNotEmpty()) append(" ").append(v.unit); append(". ") }
        zoneWord?.let { append(it).append(". ") }
        if (!v.empty && v.note.isNotEmpty()) append(v.note).append(". ")
        if (v.empty && v.note.isNotEmpty()) append(v.note).append(". ")
        append(t.src.word)
        if (pinned) append(". Pinned")
    }
    // fixed slots (two lines of name, two of note, the line or bar) so every tile in a row is the same height
    val d = LocalDensity.current
    val two = with(d) { (AirType.label.lineHeight * 2).toDp() }
    val twoNote = with(d) { (AirType.secondary.lineHeight * 2).toDp() }
    Column(
        modifier.fillMaxWidth().clip(Radius.card).background(c.surface)
            .combinedClickable(onClickLabel = "Open ${t.name}", role = Role.Button, onLongClickLabel = if (onPin != null) pinWord else null, onLongClick = onPin, onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = desc
                role = Role.Button
                onClick("Open") { onOpen(); true }
                if (onPin != null) customActions = listOf(CustomAccessibilityAction(pinWord) { onPin(); true })
            }
            .padding(12.dp),
    ) {
        Row(Modifier.heightIn(min = two), verticalAlignment = Alignment.Top) {
            T(t.name, AirType.label, Modifier.weight(1f), c.text2, maxLines = 2)
            if (pinned) { Spacer(Modifier.width(4.dp)); Icon(Icons.Rounded.PushPin, null, Modifier.size(18.dp), tint = c.accent) }
        }
        Spacer(Modifier.height(4.dp))
        // P-8: the ring (40 + 8 dp) gives way when the value needs the whole width
        val tm = rememberTextMeasurer()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val room = with(d) { (maxWidth - 48.dp).toPx() }
            val ring = t.look == TileLook.RING && v.ring != null && !v.empty &&
                tm.measure(v.text, TILE_NUM, softWrap = false, maxLines = 1).size.width <= room
            Row(verticalAlignment = Alignment.CenterVertically) {
                TileNumber(v, motion, if (v.empty) c.text2 else c.text, Modifier.weight(1f))
                if (ring && v.ring != null) { Spacer(Modifier.width(8.dp)); TileRing(v.ring, motion, c.surface2, c.accent) }
            }
        }
        T(note, AirType.secondary, Modifier.heightIn(min = twoNote), c.text2, maxLines = 2)
        if (!small) T(t.src.word, AirType.secondary, color = c.text2, maxLines = 1)
        Box(Modifier.fillMaxWidth().height(30.dp), contentAlignment = Alignment.BottomStart) {
            when {
                (t.look == TileLook.LINE || t.look == TileLook.RING) && v.spark != null -> TileSpark(v.spark, v.num, motion, c.series, Modifier.fillMaxWidth().height(24.dp))
                t.look == TileLook.ZONE && v.zone != null && !v.empty -> ZoneBar(v.zone, motion, c.z, c.surface2)
            }
        }
    }
}

/** The value, drawn in the draw phase: a count-up from the old value (only when it changed), a fade for a word. */
@Composable
private fun TileNumber(v: DashVal, motion: DashMotion, color: Color, modifier: Modifier = Modifier, style: TextStyle = TILE_NUM) {
    val m = rememberTextMeasurer()
    val countable = v.num != null && v.fmt != NumFmt.NONE && !v.empty
    val target = (v.num ?: 0.0).toFloat()
    val count = remember { Animatable(target) }
    val fade = remember { Animatable(1f) }
    val seen = remember { arrayOf<Any?>(v.text) }
    val text = if (v.empty) "–" else v.text
    LaunchedEffect(v.text, motion) {
        if (seen[0] == v.text) { if (countable) count.snapTo(target); return@LaunchedEffect }
        seen[0] = v.text
        if (countable && motion.countMs > 0 && count.value != target) count.animateTo(target, tween(motion.countMs, easing = Motion.standard))
        else {
            if (countable) count.snapTo(target)
            if (!countable && motion.fadeMs > 0) { fade.snapTo(0f); fade.animateTo(1f, tween(motion.fadeMs, easing = Motion.decelerate)) }
        }
    }
    val h = with(LocalDensity.current) { style.lineHeight.toDp() }
    val st = style.copy(color = color)
    Box(
        modifier.fillMaxWidth().height(h).drawBehind {
            val shown = if (countable && count.isRunning) Dash.fmt(v.fmt, count.value.toDouble()) else text
            // P-8: never an ellipsis; shrink to fit (down to titleM's size), then a word wraps to two smaller lines
            var l = m.measure(shown, st, softWrap = false, maxLines = 1)
            var sp = st.fontSize.value
            while (l.size.width > size.width && sp > TILE_MIN_SP) {
                sp = (sp - 2f).coerceAtLeast(TILE_MIN_SP)
                l = m.measure(shown, st.copy(fontSize = sp.sp), softWrap = false, maxLines = 1)
            }
            if (l.size.width > size.width && !countable)
                l = m.measure(shown, TILE_WORDS.copy(color = color), softWrap = true, maxLines = 2, constraints = Constraints(maxWidth = size.width.toInt().coerceAtLeast(1)))
            drawText(l, topLeft = Offset(0f, ((size.height - l.size.height) / 2f).coerceAtLeast(0f)), alpha = fade.value)
        },
    )
}

/** A score's ring, filling to its new value on a change. */
@Composable
private fun TileRing(f: Float, motion: DashMotion, track: Color, fill: Color) {
    val a = remember { Animatable(f) }
    LaunchedEffect(f, motion) {
        if (motion.drawMs == 0 || a.value == f) a.snapTo(f) else a.animateTo(f, tween(motion.drawMs, easing = Motion.standard))
    }
    Canvas(Modifier.size(40.dp)) {
        val w = 5.dp.toPx()
        val sz = Size(size.width - w, size.height - w)
        val tl = Offset(w / 2, w / 2)
        drawArc(track, -90f, 360f, false, tl, sz, style = Stroke(w))
        drawArc(fill, -90f, 360f * a.value.coerceIn(0f, 1f), false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** The last 30 days as a line (a gap where a day has no value, never filled); draws itself in when the value changes. */
@Composable
private fun TileSpark(spark: List<Double?>, key: Double?, motion: DashMotion, color: Color, modifier: Modifier) {
    val p = remember { Animatable(1f) }
    val seen = remember { arrayOf<Any?>(key) }
    LaunchedEffect(key, motion) {
        if (seen[0] == key) return@LaunchedEffect
        seen[0] = key
        if (motion.drawMs == 0) p.snapTo(1f) else { p.snapTo(0f); p.animateTo(1f, tween(motion.drawMs, easing = Motion.decelerate)) }
    }
    val pts = remember(spark) {
        val vs = spark.filterNotNull()
        val lo = vs.minOrNull() ?: 0.0
        val hi = vs.maxOrNull() ?: 0.0
        val span = (hi - lo).takeIf { it > 0 } ?: 1.0
        spark.map { it?.let { v -> ((v - lo) / span).toFloat() } }
    }
    Canvas(modifier) {
        val n = pts.size
        if (n < 2) return@Canvas
        val dx = size.width / (n - 1)
        val pad = 3.dp.toPx()
        val hh = size.height - 2 * pad
        fun y(f: Float) = pad + hh * (1f - f)
        clipRect(right = size.width * p.value) {
            val path = Path()
            var open = false
            for (i in 0 until n) {
                val f = pts[i]
                if (f == null) { open = false; continue }
                if (!open) { path.moveTo(i * dx, y(f)); open = true } else path.lineTo(i * dx, y(f))
                val alone = (i == 0 || pts[i - 1] == null) && (i == n - 1 || pts[i + 1] == null)
                if (alone) drawCircle(color, 2.dp.toPx(), Offset(i * dx, y(f)))
            }
            drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            pts.indexOfLast { it != null }.takeIf { it >= 0 }?.let { i -> drawCircle(color, 3.dp.toPx(), Offset(i * dx, y(pts[i]!!))) }
        }
    }
}

/** The zone colour bar: the new zone's colour sweeps across the old one on a change (the zone is also in words). */
@Composable
private fun ZoneBar(zone: Int, motion: DashMotion, zones: List<Color>, none: Color) {
    val p = remember { Animatable(1f) }
    val seen = remember { arrayOf(zone) }
    val from = remember { mutableIntStateOf(zone) }
    LaunchedEffect(zone, motion) {
        if (seen[0] == zone) return@LaunchedEffect
        val old = seen[0]
        seen[0] = zone
        if (motion.sweepMs == 0) { from.intValue = zone; p.snapTo(1f) } else { from.intValue = old; p.snapTo(0f); p.animateTo(1f, tween(motion.sweepMs, easing = Motion.standard)) }
    }
    fun col(z: Int) = if (z in 1..5) zones[z - 1] else none
    Canvas(Modifier.fillMaxWidth().height(6.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(col(from.intValue), size = size, cornerRadius = r)
        clipRect(right = size.width * p.value) { drawRoundRect(col(zone), size = size, cornerRadius = r) }
    }
}

// ---------------------------------------------------------------- arrange

@Composable
private fun ArrangeScreen(s: UiState) {
    val a = LocalActs.current
    val reg = Dash.reg
    val u = s.out.dash
    val demo = Demo.on(s.out)
    val pins = u.pins.mapNotNull { reg.byId[it] }
    val pinSet = pins.map { it.id }.toSet()
    val groups = remember(reg, u.order) { DashGroup.entries.map { g -> g to DashLayout.sort(reg.group(g), u.order) }.filter { it.second.isNotEmpty() } }
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0 } }
    val c = air
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        DetailTopBar("Arrange the dashboard", null, scrolled)
        Banners(s)
        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), state = list, contentPadding = PaddingValues(start = Space.side, end = Space.side, top = 8.dp, bottom = 24.dp + bugRoom(underBar = false))) {
            item(key = "head") {
                Note(
                    if (demo) "Sample numbers: pins and order are off while demo mode is on."
                    // round 6 C-125: the Today card is CLEAR's; REDLINE has none, so the line names it only there
                    else "Pinned tiles come first on the dashboard" + (if (LookNow.look == AirLook.CLEAR) "; the first ${Dash.TODAY_PINS} also sit on the Today card" else "") +
                        ". Move a tile up or down within its group.",
                )
            }
            item(key = "h:pinned") { GroupHead("Pinned", pins.size) }
            if (pins.isEmpty()) item(key = "nopins") { Note("Nothing pinned yet. Tap the pin beside a number below.") }
            items(pins, key = { "p:" + it.id }) { t ->
                val i = pins.indexOf(t)
                ArrangeRow(
                    t.name, if (i < Dash.TODAY_PINS && LookNow.look == AirLook.CLEAR) "On the Today card · ${t.group.word}" else t.group.word, c,
                    pinned = true, enabled = !demo,
                    onPin = { a.out(OutCmd.Dash(DashCmd.Pin(t.id, false))) },
                    onUp = if (i > 0) ({ a.out(OutCmd.Dash(DashCmd.MovePin(t.id, -1))) }) else null,
                    onDown = if (i < pins.size - 1) ({ a.out(OutCmd.Dash(DashCmd.MovePin(t.id, 1))) }) else null,
                )
            }
            for ((g, tiles) in groups) {
                item(key = "h:" + g.name) { GroupHead(g.word, tiles.size) }
                val peers = tiles.map { it.id }
                items(tiles, key = { it.id }) { t ->
                    val i = peers.indexOf(t.id)
                    val on = t.id in pinSet
                    ArrangeRow(
                        t.name, t.src.word, c, pinned = on, enabled = !demo,
                        onPin = { a.out(OutCmd.Dash(DashCmd.Pin(t.id, !on))) },
                        onUp = if (i > 0) ({ a.out(OutCmd.Dash(DashCmd.Move(t.id, -1, peers))) }) else null,
                        onDown = if (i < peers.size - 1) ({ a.out(OutCmd.Dash(DashCmd.Move(t.id, 1, peers))) }) else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun ArrangeRow(name: String, sub: String, c: AirColors, pinned: Boolean, enabled: Boolean, onPin: () -> Unit, onUp: (() -> Unit)?, onDown: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            T(name, AirType.body)
            T(sub, AirType.secondary, color = c.text2)
        }
        if (enabled) {
            IconTarget(if (pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin, if (pinned) "Unpin $name" else "Pin $name", if (pinned) c.accent else c.text2, onPin)
            IconTarget(Icons.Rounded.KeyboardArrowUp, "Move $name up", if (onUp != null) c.text2 else c.divider) { onUp?.invoke() }
            IconTarget(Icons.Rounded.KeyboardArrowDown, "Move $name down", if (onDown != null) c.text2 else c.divider) { onDown?.invoke() }
        }
    }
}

// ---------------------------------------------------------------- X23 replay

@Composable
private fun ReplayScreen(id: String, s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val real = DayClock.today(clock)
    val ins = s.insight
    val days = remember(ins?.year, real) { Replay.days(ins?.year.orEmpty(), real) }
    val asked = id.removePrefix("dash/replay").removePrefix("/").takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    var pick by rememberSaveable { mutableStateOf((asked ?: days.firstOrNull { it != real } ?: days.firstOrNull())?.toString()) }
    val date = pick?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val demo = Demo.on(s.out)
    val u = s.out.dash
    val motion = motionOf(s, LocalStill.current)
    LaunchedEffect(date, demo) { if (date != null && !demo) a.out(OutCmd.Dash(DashCmd.Replay(date))) }
    val info = replayInfo()
    DetailScreen("Replay a day", info) {
        if (demo) EmptyBlock("Replay reads the minutes kept on this phone, so it is off while demo mode is on.")
        else if (days.isEmpty() || date == null) EmptyBlock("No kept day with worn minutes yet.")
        else {
            Section("Day") {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (d in (days + listOfNotNull(asked)).distinct().sortedDescending()) {
                        Chip(if (d == real) "Today so far" else Dash.dayWord(d, real), d == date) { pick = d.toString() }
                    }
                }
            }
            val day = u.replay?.takeIf { it.date == date }
            when {
                day != null -> ReplayBody(day, s.zones, motion, real)
                u.replayAsk == date && u.replayNone -> EmptyBlock("No minutes kept for this day.")
                else -> Panel { Note("Reading the day's minutes…") }
            }
            val totals = remember(date, ins?.year, u.scores) { Replay.dayVals(date, ins?.year.orEmpty(), u.scores) }
            Section("Day totals") {
                Note("No minutes are kept for these, so they stay at the day's value through the replay.")
                Spacer(Modifier.height(12.dp))
                val nav = LocalNav.current
                val reg = Dash.reg
                val rows = totals.mapNotNull { (d, v) -> reg.byId["s:${d.key}"]?.let { it to v } }
                TileRows(rows, if (LocalDensity.current.fontScale > 1.5f) 1 else 2) { (t, v), m ->
                    Tile(t, v, false, DashMotion.OFF, { nav.open(t.open) }, null, m, small = true)
                }
            }
            WorkedOut(info)
        }
    }
}

/** The clock, the scrub bar, play and pause, and the tiles that move by the minute (all read in the draw phase). */
@Composable
internal fun ReplayBody(day: ReplayDay, zones: Zones?, motion: DashMotion, real: LocalDate, start: Int? = null) {
    val c = air
    val minute = remember(day) { mutableIntStateOf((start ?: day.size).coerceIn(0, day.size)) }
    var playing by remember(day) { mutableStateOf(false) }
    var settled by remember(day) { mutableIntStateOf(minute.intValue) }
    val hours = motion == DashMotion.OFF
    LaunchedEffect(playing, day, hours) {
        if (!playing) return@LaunchedEffect
        if (minute.intValue >= day.size) minute.intValue = 0
        if (hours) {
            while (minute.intValue < day.size) {
                delay(Replay.SECONDS * 1000L / 24)
                minute.intValue = Replay.nextHour(minute.intValue, day.size)
            }
        } else {
            val from = minute.intValue
            val t0 = withFrameNanos { it }
            while (minute.intValue < day.size) {
                withFrameNanos { t -> minute.intValue = min(day.size, from + ((t - t0) / 1e9f * Replay.perSecond(day.size)).toInt()) }
            }
        }
        settled = minute.intValue
        playing = false
    }
    val seek: (Int) -> Unit = { m -> playing = false; minute.intValue = m.coerceIn(0, day.size); settled = minute.intValue }
    Panel {
        val m = rememberTextMeasurer()
        val st = AirType.numXL.copy(color = c.text)
        val h = with(LocalDensity.current) { st.lineHeight.toDp() }
        Box(
            Modifier.fillMaxWidth().height(h).clearAndSetSemantics { contentDescription = "Replay clock ${Replay.clock(settled)}" }.drawBehind {
                drawText(m.measure(Replay.clock(minute.intValue), st, softWrap = false, maxLines = 1))
            },
        )
        Note(Dash.dayWord(day.date, real) + (if (day.date == real) ", up to now" else "") + " · 00:00 to 24:00 in ${Replay.SECONDS} seconds")
        Spacer(Modifier.height(12.dp))
        Scrub(minute, day.size, settled, c, seek)
        // the hour marks spread edge to edge under the scrubber's ticks; at large text only 00:00, 12:00 and 24:00 (they fit)
        val big = LocalDensity.current.fontScale > 1.3f
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            for (l in if (big) listOf("00:00", "12:00", "24:00") else listOf("00:00", "06:00", "12:00", "18:00", "24:00")) {
                T(l, AirType.secondary, color = c.text2, maxLines = 1)
            }
        }
        Spacer(Modifier.height(12.dp))
        val play: @Composable () -> Unit = {
            FilledButton(
                if (playing) "Pause" else if (settled >= day.size) "Play from 00:00" else "Play",
                if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            ) { if (playing) { playing = false; settled = minute.intValue } else playing = true }
        }
        // stacked at large text: side by side the second button had no room and wrapped a letter a line
        if (big) {
            Column { play(); Spacer(Modifier.height(8.dp)); TextButton("To 24:00") { seek(day.size) } }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                play()
                Spacer(Modifier.width(8.dp))
                TextButton("To 24:00") { seek(day.size) }
            }
        }
        if (hours) { Spacer(Modifier.height(8.dp)); Note("Motion is off, so the day moves an hour at a time.") }
    }
    TileRows(Replay.TILES, if (LocalDensity.current.fontScale > 1.5f) 1 else 2) { t, mod -> ReplayTileView(t, day, minute, settled, zones, c, mod) }
}

/** The scrub bar: drawn from the minute in the draw phase; tap or drag to move; TalkBack sets the minute. */
@Composable
private fun Scrub(minute: MutableIntState, size: Int, settled: Int, c: AirColors, seek: (Int) -> Unit) {
    fun at(x: Float, w: Int): Int = ((x / w.coerceAtLeast(1)) * size).roundToInt().coerceIn(0, size)
    Canvas(
        Modifier.fillMaxWidth().height(Space.target)
            .pointerInput(size) { detectTapGestures { o -> seek(at(o.x, this.size.width)) } }
            .pointerInput(size) { detectHorizontalDragGestures { ch, _ -> seek(at(ch.position.x, this.size.width)) } }
            .semantics {
                contentDescription = "Time of day"
                progressBarRangeInfo = ProgressBarRangeInfo(settled.toFloat(), 0f..size.toFloat(), size / 60)
                setProgress("Move to") { v -> seek(v.roundToInt()); true }
            },
    ) {
        val y = this.size.height / 2
        val th = 6.dp.toPx()
        val f = minute.intValue.toFloat() / size.coerceAtLeast(1)
        drawRoundRect(c.surface2, Offset(0f, y - th / 2), Size(this.size.width, th), CornerRadius(th / 2))
        drawRoundRect(c.accent, Offset(0f, y - th / 2), Size(this.size.width * f, th), CornerRadius(th / 2))
        for (k in 1..3) drawLine(c.outline, Offset(this.size.width * k / 4, y - th), Offset(this.size.width * k / 4, y + th), 1.dp.toPx())
        drawCircle(c.accent, 10.dp.toPx(), Offset(this.size.width * f, y))
    }
}

/** A tile that moves by the minute: its number (and, for heart rate, its zone colour and word) read in the draw phase. */
@Composable
private fun ReplayTileView(t: ReplayTile, day: ReplayDay, minute: MutableIntState, settled: Int, zones: Zones?, c: AirColors, modifier: Modifier) {
    val arr = t.of(day)
    val needsZones = (t.id == "zone" || t.id == "active") && !day.zoned
    val m = rememberTextMeasurer()
    val st = TILE_NUM.copy(color = if (needsZones) c.text2 else c.text)
    val small = AirType.secondary.copy(color = c.text2)
    val d = LocalDensity.current
    val h = with(d) { st.lineHeight.toDp() }
    fun text(i: Int): String {
        val v = arr[i.coerceIn(0, day.size)]
        return if (needsZones || (t.id == "hr" && v == 0)) "–" else Dash.fmt(t.fmt, v.toDouble())
    }
    val desc = "${t.name}. ${text(settled)}" + (if (t.unit.isNotEmpty()) " ${t.unit}" else "") + " at ${Replay.clock(settled)}. ${t.src.word}"
    Column(
        modifier.fillMaxWidth().heightIn(min = 120.dp).clip(Radius.card).background(c.surface)
            .clearAndSetSemantics { contentDescription = desc }.padding(12.dp),
    ) {
        T(t.name, AirType.label, color = c.text2, maxLines = 2)
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier.fillMaxWidth().height(h).drawBehind {
                // P-8: shrink to fit, never an ellipsis
                val shown = text(minute.intValue)
                var l = m.measure(shown, st, softWrap = false, maxLines = 1)
                var sp = st.fontSize.value
                while (l.size.width > size.width && sp > TILE_MIN_SP) {
                    sp = (sp - 2f).coerceAtLeast(TILE_MIN_SP)
                    l = m.measure(shown, st.copy(fontSize = sp.sp), softWrap = false, maxLines = 1)
                }
                drawText(l, topLeft = Offset(0f, ((size.height - l.size.height) / 2f).coerceAtLeast(0f)))
            },
        )
        T(
            when {
                needsZones -> "Needs your age for the zones"
                t.id == "hr" -> "bpm · the minute just ended"
                else -> listOf(t.unit, "so far").filter { it.isNotEmpty() }.joinToString(" · ")
            },
            AirType.secondary, color = c.text2, maxLines = 2,
        )
        T(t.src.word, AirType.secondary, color = c.text2, maxLines = 1)
        if (t.look == TileLook.ZONE && zones != null) {
            Spacer(Modifier.height(8.dp))
            val zh = with(d) { small.lineHeight.toDp() }
            Box(
                Modifier.fillMaxWidth().height(zh + 10.dp).drawBehind {
                    val v = arr[minute.intValue.coerceIn(0, day.size)]
                    val z = if (v > 0) zones.zoneOf(v).coerceIn(0, 5) else -1
                    val col = if (z in 1..5) c.z[z - 1] else c.surface2
                    drawRoundRect(col, Offset.Zero, Size(size.width, 6.dp.toPx()), CornerRadius(3.dp.toPx()))
                    val w = when { z < 0 -> "No reading"; z == 0 -> "Below zones"; else -> "Zone $z · ${ZONE_WORDS[z]}" }
                    drawText(m.measure(w, small, softWrap = false, maxLines = 1), topLeft = Offset(0f, 10.dp.toPx()))
                },
            )
        }
    }
}
