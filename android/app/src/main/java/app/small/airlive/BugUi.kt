package app.small.airlive

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * 6.0.1 bug button (Bug.kt has the logic). [BugHost] wraps the whole app once: the app draws into a recorded layer
 * and the button and the report sheet are drawn beside that layer, never in it, so the picture of the page can never
 * hold either of them. Scrolling, tabs and pages under tabs all keep the button where it is.
 */

/** What the report sheet holds: the picture (null = it could not be taken), the auto line and the note to start with. */
class BugReport(val shot: Painter?, val picture: ImageBitmap?, val line: String, val note: String = "")

/** Renders only: pages open scrolled to their end with this much more room under it (null in the app). */
val LocalPageEnd = staticCompositionLocalOf<Dp?> { null }

/**
 * The room under the end of a page while the button is on, so whatever sits under the plate can scroll clear of it:
 * [BugBounds.ROOM_DP] on a tab's page (it ends at the tab bar), and the tab bar's height more on a page without the bar
 * (it ends at the screen's bottom while the button keeps its height above the bar).
 */
@Composable
fun bugRoom(underBar: Boolean): Dp {
    val extra = LocalPageEnd.current ?: 0.dp
    if (!BugNow.on) return extra
    if (underBar) return BugBounds.ROOM_DP.dp + extra
    val d = LocalDensity.current
    val nav = WindowInsets.navigationBars.getBottom(d).toFloat()
    val bar = BugNow.barPx.floatValue.let { if (it > 0f) with(d) { (it - nav).coerceAtLeast(0f).toDp() } else BugBounds.BAR_FALLBACK_DP.dp }
    return BugBounds.ROOM_DP.dp + bar + extra
}

/** A page's first scroll position: 0, or its end in renders that ask for it ([LocalPageEnd]). */
@Composable
fun pageScrollStart(): Int = if (LocalPageEnd.current != null) Int.MAX_VALUE else 0

/** A bar pinned at the bottom of the screen (the tab bar): its measured height keeps the button above it. */
fun Modifier.bugBar(): Modifier = layout { m, c -> val p = m.measure(c); BugNow.bar(p.height.toFloat()); layout(p.width, p.height) { p.place(0, 0) } }

/**
 * The app with the bug button over it. [line] makes the auto line at the tap (the page, the band, the time).
 * Renders only: [open] shows the sheet at once with the page drawn live as its picture; [onLayer] gets the recorded
 * layer (what a tap would take).
 */
@Composable
fun BugHost(line: () -> String, open: String? = null, onLayer: ((GraphicsLayer) -> Unit)? = null, content: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer()
    onLayer?.invoke(layer)
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val words = LocalWords.current
    var report by remember { mutableStateOf(open?.let { BugReport(LayerPainter(layer), null, line(), it) }) }
    var busy by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().drawWithContent {
            // the page is drawn once into the layer and the layer onto the screen; a tap copies the layer
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }) { content() }
        if (BugNow.on && report == null) BugButton {
            if (busy) return@BugButton
            busy = true
            val text = line()
            // P-601-3: a note not sent yet (backed out of the share sheet, or Back) comes back within 10 minutes
            val kept = BugNow.draft(System.currentTimeMillis())
            scope.launch {
                val pic = try { layer.toImageBitmap() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; null }
                report = BugReport(pic?.let { BitmapPainter(it) }, pic, text, kept)
                busy = false
            }
        }
        report?.let { r ->
            BugSheet(
                r, sending = busy,
                onCancel = { BugNow.clearDraft(); report = null },
                onBack = { note -> BugNow.keepDraft(note, System.currentTimeMillis()); report = null },
            ) { note ->
                if (busy) return@BugSheet
                busy = true
                // kept until the share sheet says an app was picked (BugPicked); backing out of it keeps the note
                BugNow.keepDraft(note, System.currentTimeMillis())
                scope.launch {
                    send(ctx, r, note, words)
                    report = null
                    busy = false
                }
            }
        }
    }
}

/** Send: the JPEG written to cache/bug (the last one deleted), then Android's share sheet in the app's language. */
private suspend fun send(ctx: Context, r: BugReport, note: String, words: Words?) {
    val now = System.currentTimeMillis()
    val uri = r.picture?.let { p ->
        withContext(Dispatchers.IO) { BugShare.write(ctx, p.asAndroidBitmap(), now)?.let { f -> try { BugShare.uri(ctx, f) } catch (_: Exception) { null } } }
    }
    val spec = BugShareSpec.of(note, r.line, picture = uri != null)
    val title = words?.get(BugShareSpec.TITLE) ?: BugShareSpec.TITLE
    try { ctx.startActivity(BugShare.chooser(BugShare.intent(spec, uri), title, BugPicked.sender(ctx))) } catch (_: Exception) {}
}

/** The recorded page as a picture (the sheet's preview in renders: the same layer a tap copies). */
internal class LayerPainter(private val layer: GraphicsLayer) : Painter() {
    override val intrinsicSize: Size get() = layer.size.let { if (it.width > 0 && it.height > 0) Size(it.width.toFloat(), it.height.toFloat()) else Size(1080f, 2340f) }
    override fun DrawScope.onDraw() {
        val w = layer.size.width.takeIf { it > 0 } ?: return
        val k = size.width / w
        clipRect { scale(k, k, Offset.Zero) { drawLayer(layer) } }
    }
}

/** Renders only: the plate held by a finger at this top-left (px) on the given screen, as mid-drag (null in the app). */
val LocalBugDrag = staticCompositionLocalOf<((BugScreen) -> Offset)?> { null }

/**
 * C-6 / P-601-7: put in an in-app sheet and in a Setup step: while it is up the button shows as the right-edge tab
 * (BugBounds.shown), so it covers none of their pinned buttons; their plate is back when it closes. Nothing is saved.
 */
@Composable
fun BugCover() {
    DisposableEffect(Unit) {
        BugNow.cover()
        onDispose { BugNow.uncover() }
    }
}

/**
 * The button. At first (and wherever the user leaves it) a 44 x 36 dp slanted yellow plate with a black bug and a red base,
 * bottom right: 10 dp in from the right edge, 6 dp above the tab bar; it takes touches on a 48 dp box centred on it and
 * nowhere else. Tap = report. Hold, then drag = move it (kept on the screen, under the status bar and above the tab bar
 * at every move); the spot is kept. Pushed flat against a side edge it turns into a 16 x 44 dp tab under the finger
 * (P-601-6: it shows before the user lets go; drawn back out, the plate again), and let go there it docks (their choice),
 * taking touches on a 24 x 56 dp strip flush to the edge; only that strip is kept out of the system's back swipe. Hold
 * the tab and drag it in = the plate again. A slow tap (held, then let go within the touch slop) moves nothing, and
 * until the finger leaves the slop the button is drawn where it was (N-7). While an in-app sheet or a Setup step is up,
 * a plate shows as the right-edge tab (C-6); that stand-in tab is tap-only, a hold moves and saves nothing (C-7).
 */
@Composable
private fun BugButton(onReport: () -> Unit) {
    val d = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    // N-1: a tap calls the newest report action, not the first composition's
    val tap by rememberUpdatedState(onReport)
    val status = WindowInsets.statusBars.getTop(d).toFloat()
    val navBar = WindowInsets.navigationBars.getBottom(d).toFloat()
    val fallback = navBar + with(d) { BugBounds.BAR_FALLBACK_DP.dp.toPx() }
    // the plate's top-left while it is dragged, and whether the finger has left the touch slop yet
    var dragAt by remember { mutableStateOf<Offset?>(null) }
    var dragMoved by remember { mutableStateOf(false) }
    val held = LocalBugDrag.current
    val desc = LocalWords.current.say("Report a problem")
    // the screen's size from the constraints: what the button is (plate or tab) is known in the frame it is measured,
    // after a sheet or a Setup step has counted itself (BugCover)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sc = BugScreen(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), status, BugNow.barPx.floatValue.takeIf { it > 0f } ?: fallback, d.density)
        val screen by rememberUpdatedState(sc)
        val at = dragAt ?: held?.invoke(sc)
        // a render's held plate (LocalBugDrag) is past the slop
        val shape = BugBounds.now(sc, BugNow.spot, at?.let { it.x to it.y }, BugNow.covered, moved = dragAt == null || dragMoved)
        val box = shape.touch
        Box(
            Modifier
                // the button takes the whole screen as its room and puts its touch box at its spot; only that box takes
                // touches, so the page around it stays tappable and scrollable
                .layout { m, c ->
                    val p = m.measure(Constraints.fixed(box.width.roundToInt().coerceAtLeast(1), box.height.roundToInt().coerceAtLeast(1)))
                    layout(c.maxWidth, c.maxHeight) { p.place(box.left.roundToInt(), box.top.roundToInt()) }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        // up before the long-press time without moving = a tap; moved first = nothing; held = a drag
                        val first = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            var res: BugTouch? = null
                            while (res == null) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                res = BugTouch.early(c != null, c?.pressed == true, c?.let { (it.position - down.position).getDistance() } ?: 0f, viewConfiguration.touchSlop)
                            }
                            res
                        } ?: BugTouch.HOLD
                        when (first) {
                            BugTouch.TAP -> tap()
                            BugTouch.NONE -> {}
                            BugTouch.HOLD -> {
                                // C-7: null = the tab standing in for their plate while a sheet or Setup is up (tap-only)
                                val g = BugNow.holdDrag(screen, viewConfiguration.touchSlop)
                                if (g != null) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    dragMoved = false
                                    dragAt = Offset(g.x, g.y)
                                    // N-3: clamped at each move, so the plate follows the finger back at once from past an
                                    // edge; N-7: shown only once the finger leaves the slop (a slow tap moves nothing)
                                    drag(down.id) { c ->
                                        val ch = c.positionChange(); val (x, y) = g.move(ch.x, ch.y)
                                        dragAt = Offset(x, y); dragMoved = g.moved; c.consume()
                                    }
                                    BugNow.letGo(g)
                                    dragAt = null
                                }
                            }
                        }
                    }
                }
                .semantics {
                    contentDescription = desc
                    role = Role.Button
                    onClick(desc) { tap(); true }
                }
                // last in the chain, so switching it on mid-drag (the tab preview) leaves the drag's pointer input alone
                .then(if (shape.dock != 0) Modifier.systemGestureExclusion() else Modifier),
            // N-2: the tab stays on the screen's edge in a right-to-left system language too
            contentAlignment = when (shape.dock) { 1 -> AbsoluteAlignment.CenterRight; -1 -> AbsoluteAlignment.CenterLeft; else -> Alignment.Center },
        ) {
            if (shape.dock != 0) EdgeTab(shape.dock) else BugPlate()
        }
    }
}

/** The floating button: a 44 x 36 dp slanted yellow plate, a carbon edge, a red base and the 20 dp bug. */
@Composable
private fun BugPlate() {
    val plate = LeanShape(0.3f, 9f)
    Box(
        Modifier.size(BugBounds.PLATE_W_DP.dp, BugBounds.PLATE_H_DP.dp).clip(plate).background(Rl.YELLOW).border(2.dp, Rl.CARBON, plate),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(5.dp).background(Rl.RED))
        BugGlyph(Modifier.padding(bottom = 3.dp).size(20.dp), Rl.CARBON)
    }
}

/** The docked button: a 16 x 44 dp yellow tab on the edge ([side] 1 = right, -1 = left), its inner end cut on a slant. */
@Composable
private fun EdgeTab(side: Int) {
    Canvas(Modifier.size(BugBounds.TAB_W_DP.dp, BugBounds.TAB_H_DP.dp)) {
        val w = size.width; val h = size.height; val cut = 6.dp.toPx(); val red = 3.dp.toPx()
        // the inner edge (towards the page) slants: wider at the bottom, like the tab bar's plates
        val tab = Path().apply {
            if (side > 0) { moveTo(cut, 0f); lineTo(w, 0f); lineTo(w, h); lineTo(0f, h); close() }
            else { moveTo(0f, 0f); lineTo(w - cut, 0f); lineTo(w, h); lineTo(0f, h); close() }
        }
        drawPath(tab, Rl.YELLOW)
        // the redline along the screen's edge
        drawRect(Rl.RED, Offset(if (side > 0) w - red else 0f, 0f), Size(red, h))
        // the bug, upright, in the yellow
        val g = (w - red) * 0.92f
        val gx = if (side > 0) (w - red - g) / 2f else red + (w - red - g) / 2f
        translate(gx, (h - g) / 2f) { bug(g, Rl.CARBON) }
    }
}

/** A bug: body, head, a seam down the back, three legs a side, two feelers. */
@Composable
fun BugGlyph(modifier: Modifier, color: Color) = Canvas(modifier) { bug(size.width, color) }

/** The bug drawn [w] px wide from the top-left of the draw scope. */
private fun DrawScope.bug(w: Float, color: Color) {
    val s = Stroke(w * 0.09f, cap = StrokeCap.Round)
    drawOval(color, Offset(w * 0.28f, w * 0.30f), Size(w * 0.44f, w * 0.58f), style = s)
    drawArc(color, 180f, 180f, false, Offset(w * 0.36f, w * 0.14f), Size(w * 0.28f, w * 0.26f), style = s)
    drawLine(color, Offset(w * 0.5f, w * 0.42f), Offset(w * 0.5f, w * 0.84f), w * 0.07f)
    for ((y, dy) in listOf(0.46f to -0.06f, 0.62f to 0f, 0.78f to 0.08f)) {
        drawLine(color, Offset(w * 0.28f, w * y), Offset(w * 0.08f, w * (y + dy)), w * 0.08f, StrokeCap.Round)
        drawLine(color, Offset(w * 0.72f, w * y), Offset(w * 0.92f, w * (y + dy)), w * 0.08f, StrokeCap.Round)
    }
    drawLine(color, Offset(w * 0.42f, w * 0.17f), Offset(w * 0.32f, w * 0.04f), w * 0.07f, StrokeCap.Round)
    drawLine(color, Offset(w * 0.58f, w * 0.17f), Offset(w * 0.68f, w * 0.04f), w * 0.07f, StrokeCap.Round)
}

/**
 * The report sheet: a hazard stripe, REPORT A PROBLEM, Cancel and Send right under it (so the keyboard never covers
 * them, on every Android version: C-2), then the picture beside the note and the auto line. Cancel drops the note;
 * Back closes the sheet and keeps the note for the next tap (P-601-3). The page under it takes no tap.
 */
@Composable
private fun BugSheet(r: BugReport, sending: Boolean, onCancel: () -> Unit, onBack: (String) -> Unit, onSend: (String) -> Unit) {
    var note by remember(r) { mutableStateOf(r.note) }
    BackHandler { onBack(note) }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f))
            .clickable(remember { MutableInteractionSource() }, null) {},
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 16.dp).clip(RlShape.sheet).background(Rl.PANEL2)
                .clickable(remember { MutableInteractionSource() }, null) {}
                .imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()),
        ) {
            Canvas(Modifier.fillMaxWidth().height(8.dp)) { hazard() }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BugGlyph(Modifier.size(22.dp), Rl.YELLOW)
                    Spacer(Modifier.width(10.dp))
                    CappedScale(1.3f) { T("Report a problem", AirType.titleS, Modifier.semantics { heading() }, color = Rl.BONE, maxLines = 1) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton("Cancel", modifier = Modifier.weight(1f), onClick = onCancel)
                    FilledButton(if (sending) "Sending…" else "Send", modifier = Modifier.weight(1f)) { onSend(note) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Shot(r.shot)
                    NoteField(note, { note = it }, Modifier.weight(1f))
                }
                T(r.line, AirType.secondary, color = Rl.GREY)
            }
        }
    }
}

/** The picture, phone-shaped, 96 dp wide; or what is missing. */
@Composable
private fun Shot(shot: Painter?) {
    val ratio = shot?.intrinsicSize?.let { if (it.width > 0f && it.height > 0f) it.height / it.width else null } ?: 2.17f
    val h = (96f * ratio).coerceIn(120f, 216f).dp
    val w = LocalWords.current
    Box(Modifier.width(96.dp).height(h).border(2.dp, Rl.YELLOW, RlShape.sm).padding(2.dp).clip(RlShape.sm).background(Rl.CARBON), contentAlignment = Alignment.Center) {
        if (shot != null) Image(shot, w.say("The picture of the page that goes with the report"), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else T("No picture this time: the note and the line still go", AirType.secondary, Modifier.padding(6.dp), color = Rl.GREY)
    }
}

@Composable
private fun NoteField(note: String, onNote: (String) -> Unit, modifier: Modifier) {
    val desc = LocalWords.current.say("What went wrong? (optional)")
    BasicTextField(
        note, { if (it.length <= 2000) onNote(it) },
        modifier.heightIn(min = 120.dp).clip(RlShape.sm).background(Rl.ASPHALT).border(1.dp, Rl.DIM2, RlShape.sm)
            .padding(12.dp).semantics { contentDescription = desc },
        textStyle = AirType.body.copy(color = Rl.BONE), cursorBrush = SolidColor(Rl.YELLOW),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        decorationBox = { inner -> Box { if (note.isEmpty()) T("What went wrong? (optional)", AirType.body, color = Rl.GREY); inner() } },
    )
}

/** [en] in the app's language (a description read aloud; English when there is no table or no row). */
private fun Words?.say(en: String): String = this?.get(en) ?: en

/** Yellow and black hazard stripes at -45 degrees. */
private fun DrawScope.hazard() {
    drawRect(Rl.CARBON)
    val step = size.height * 2.4f
    var x = -size.height
    while (x < size.width + size.height) {
        drawPath(Path().apply { moveTo(x, size.height); lineTo(x + size.height, 0f); lineTo(x + size.height + step / 2f, 0f); lineTo(x + step / 2f, size.height); close() }, Rl.YELLOW)
        x += step
    }
}

/** A page's title bar names the page for the report while the page is on show (BugNow.title). */
@Composable
internal fun BugTitle(title: String) {
    DisposableEffect(title) {
        val k = BugNow.pushTitle(title)
        onDispose { BugNow.dropTitle(k) }
    }
}
