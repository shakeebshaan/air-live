package app.small.airlive

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Air Live 4.12 fork R, the screens of a recorded route: S12 auto-pause (AutoPauseRow, in Record a route's Live / This
 * route), S13 photo pins (PhotoButtonRow under Start / Stop recording, PhotoPinsSection after the pacing, the screen
 * "x412:outing/photos") and S8 pacing (PacingSection, after Splits). CLEAR look: rows, notes, the kit's charts; a photo is
 * drawn only from the phone's own small picture of it (a plain tile in renders and while it loads).
 */

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

private val zone: ZoneId get() = ZoneId.systemDefault()
private fun hm(ms: Long): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime())
private fun hms(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().let { String.format(java.util.Locale.US, "%02d:%02d:%02d", it.hour, it.minute, it.second) }
private fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

/** "4:10" (minutes and seconds) or "1:02:03". */
private fun clk(ms: Long): String = TrackMath.clock(max(0L, ms) / 1000)

private fun times(n: Int): String = when (n) { 1 -> "once"; 2 -> "twice"; else -> "$n times" }
private fun stops(n: Int): String = if (n == 1) "1 stop" else "$n stops"
private fun photos(n: Int): String = if (n == 1) "1 photo" else "$n photos"

/** A small label over a value, wrapping onto more lines at large text (the look of Record a route's numbers). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Figures(items: List<Pair<String, String>>) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEach { (label, value) ->
            Column(Modifier.widthIn(min = 72.dp).semantics(mergeDescendants = true) {}) {
                T(label, AirType.secondary, color = air.text2)
                T(value, AirType.titleM)
            }
        }
    }
}

// ---------------------------------------------------------------- the (i) sheets

private val PAUSE_INFO = InfoText(
    what = "Auto-pause stops the route's clock while you stand still, so pace and averages leave the stops out.",
    how = "A recording pauses when the GPS speed stays under 0.5 m/s for 5 seconds and the phone counts no step in those 5 seconds " +
        "(a fix without a GPS speed uses the straight distance from the fix 10 seconds before it, so a few metres of GPS wander read " +
        "as standing). It goes on at the first fix over 1.0 m/s, or at 3 steps within 5 seconds. Paused time is left out of moving " +
        "time, pace, each kilometre's time, the best kilometre and the heart averages; the distance, the heartbeats and the highest " +
        "heart rate keep every second.",
    from = "GPS speed and position: this phone. Steps: this phone's step sensor. The pauses: worked out on this phone.",
    good = "It reads only the GPS fixes and steps the recording already uses, so it adds no battery cost. Switch it off to count every second, stops included.",
)

private val PACING_INFO = InfoText(
    what = "How evenly you paced this route, from 0 to 100, with the first half set against the second.",
    how = "The route is cut into minutes of moving time (paused time left out). Each minute's pace is slope-adjusted with the " +
        "running-cost formula behind Pace as if flat (the published fit of Minetti and others, 2002): its time is scaled by how much " +
        "harder its slope is than flat ground. A minute under 30 m is a stop and is left out. Pacing = 100 minus the spread of those " +
        "paces: their coefficient of variation (standard deviation over mean, in %). First half against second half by moving time: " +
        "each half's adjusted pace. \"Started too fast\" when the first half was 5 % or more faster, \"Even\" within 5 %, else " +
        "\"Faster second half\". Heart drift: the second half's average heart rate minus the first half's.",
    from = "GPS position and height: this phone. Heart rate: your band, live. Pacing: worked out on this phone.",
    good = "Shown from 1 km and 10 moving minutes. Set routes of the same kind side by side: hills, crowds and crossings make any route less even.",
)

private val PINS_INFO = InfoText(
    what = "Photos you took on an outing, pinned to the route and the heart line at the time each was taken.",
    how = "Take photos with your phone's own camera app (Air Live asks for no camera permission), then choose them in Android's photo " +
        "picker (no media permission). Each photo's time comes from the picker (when it was taken), else from the photo's own EXIF " +
        "time in the phone's time zone; it pins to the route point nearest that time, with the band's heart rate there. A photo taken " +
        "before the route's first point or after its last is not pinned.",
    from = "Photo time: the photo picker or the photo's EXIF. Route point: this phone's GPS. Heart rate: your band, live.",
    good = "The photos stay in your gallery; Air Live keeps only which photo and where. A photo deleted from the gallery shows as not available: pick it again.",
)

// ---------------------------------------------------------------- S12 in the Live / This route section

/** Record a route, inside the Live / This route section: S12 auto-pause (paused now, the time paused, the switch; rows only). */
@Composable
fun AutoPauseRow(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.out.outing
    val on = AutoPauseRule.on(s.out)
    val now = LocalClock.current.millis()
    val start = s.trackStart
    val spans = when {
        !on -> emptyList()
        s.recording && start != null -> PauseMath.ofRecording(u.pauses, u.pausedFrom, start, now)
        else -> PauseMath.forTrack(u.pauses, null, s.track)
    }
    val open = u.pausedFrom.takeIf { on && s.recording }
    Gap(12)
    if (open != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(Tone.NEUTRAL, "Paused")
            Spacer(Modifier.width(12.dp))
            T("for ${clk(now - open)}", AirType.bodyStrong)
        }
        Gap(8)
        Note("Pace and averages leave paused time out. It goes on when you move.")
        Gap(12)
    }
    val noSteps = u.stepSensor == false
    val noActivity = PermLogic.applies(Perm.ACTIVITY, s.setup.snap.sdk) && !PermLogic.on(Perm.ACTIVITY, s.setup.snap)
    val sub = when {
        !on -> "Off: pace and averages count every second, stops included"
        noSteps -> "Pauses when the GPS speed stays under 0.5 m/s for 5 s; this phone has no step sensor"
        noActivity -> "Pauses when the GPS speed stays under 0.5 m/s for 5 s; Physical activity is off, so no steps are read"
        else -> "Pauses when you stand still for 5 s (GPS speed and steps), goes on when you move"
    }
    RowGroup {
        SwitchRow("Auto-pause", sub, on) { a.out(OutCmd.Pref(AutoPauseRule.KEY, if (it) null else "0")) }
    }
    if (spans.isNotEmpty()) {
        Gap(8)
        val total = PauseMath.total(spans)
        Note(
            if (s.recording) "Paused ${times(spans.size)} so far, ${clk(total)} in all."
            else "Auto-paused ${clk(total)} in ${stops(spans.size)}: left out of moving time, pace and the heart averages.",
        )
    }
    TextButton("How auto-pause decides") { nav.info(PAUSE_INFO) }
}

// ---------------------------------------------------------------- S13 under Start / Stop recording

/** The system photo picker (images only, no media permission), pinning what comes back to [session]; null where there is
 *  no result registry (previews and render tests: the row then does nothing). */
@Composable
private fun photoPicker(session: Long): (() -> Unit)? {
    val a = LocalActs.current
    if (LocalActivityResultRegistryOwner.current == null) return null
    val l = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PinMath.MAX_PICK)) { uris ->
        if (uris.isNotEmpty()) a.out(OutCmd.Outing(OutingCmd.Pick(session, uris.map { it.toString() })))
    }
    return {
        try { l.launch(PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()) } catch (_: Exception) {}
    }
}

/** Record a route, under Start / Stop recording: S13 take a photo with the phone's camera app, pin photos (rows only). */
@Composable
fun PhotoButtonRow(s: UiState) {
    val ctx = LocalContext.current
    val u = s.out.outing
    val session = if (s.recording) s.trackStart else s.shownSession?.takeIf { s.track.size >= 2 }
    if (session == null) return
    val pick = photoPicker(session)
    var noCamera by remember { mutableStateOf(false) }
    Gap(12)
    RowGroup {
        if (s.recording) {
            ListRow("Take a photo", "Opens your phone's own camera app; the photo goes to your gallery as usual", Icons.Rounded.PhotoCamera) {
                noCamera = !OutingPhotos.openCamera(ctx)
            }
            Divider()
        }
        ListRow(
            if (s.recording) "Pin photos" else "Pin photos to this route", "Choose this outing's photos: each pins to where you were when it was taken",
            Icons.Rounded.PhotoLibrary, chevron = true,
        ) { pick?.invoke() }
    }
    if (noCamera) { Gap(8); Note("No camera app answered on this phone.") }
    if (u.pinning > 0) { Gap(8); Note("Pinning ${photos(u.pinning)}…") }
    else u.pinNote?.let { Gap(8); Note(it) }
}

// ---------------------------------------------------------------- S8 after Splits

/** Record a route, after Splits: S8 the pacing of the route shown ([pts]: its points; draws its own Section). */
@Composable
fun PacingSection(s: UiState, pts: List<Pt>) {
    if (pts.size < 2) return
    val u = s.out.outing
    val on = AutoPauseRule.on(s.out)
    val open = u.pausedFrom.takeIf { s.recording }
    val tick = if (s.recording) pts.size / 60 else pts.size
    // C-44: the grades from the barometer kept with the route (RecBaro) when it has one, read off the screen's thread
    val ctx = LocalContext.current
    val start = if (s.recording) s.trackStart else s.shownSession
    val hpa by produceState(emptyList<Pair<Long, Float>>(), start, tick) {
        value = if (start == null) emptyList() else withContext(Dispatchers.IO) { RecBaro.load(ctx, start) }
    }
    // a route shown: once; a recording: at most once a minute
    val r = remember(pts.first().t, tick, u.pauses, open, on, hpa) {
        PacingMath.of(pts, if (on) PauseMath.forTrack(u.pauses, open, pts) else emptyList(), hpa = hpa)
    }
    Section(if (s.recording) "Pacing so far" else "Pacing", PACING_INFO) {
        when (r) {
            is PacingResult.TooShort -> Note(
                "Pacing shows for routes of 1 km and 10 moving minutes or more: " + (if (s.recording) "so far " else "this one has ") +
                    "${Fmt.dist(r.metres)} and ${r.minutes} min.",
            )
            is PacingResult.TooFew -> Note("Too few moving minutes to read the pacing: ${r.minutes} of ${PacingMath.MIN_MINUTES}, with ${r.stopped} left out as stops.")
            is PacingResult.Ok -> PacingBody(r.p)
        }
    }
}

@Composable
private fun PacingBody(p: Pacing) {
    Row(verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            T("Pacing", AirType.secondary, color = air.text2)
            ValueUnit("${p.evenness}", "of 100")
        }
        SourceTag(Src.WORKED)
    }
    Gap(8)
    T(PacingMath.verdict(p), AirType.titleS)
    Gap(4)
    val fb = p.firstBpm
    val sb = p.secondBpm
    Note(
        if (fb != null && sb != null) "Heart drift ${Fmt.change((sb - fb).toDouble(), 0, "bpm")}: ${Fmt.bpm(fb)} in the first half, ${Fmt.bpm(sb)} in the second."
        else "No heart rate on this route, so no heart drift.",
    )
    Gap(12)
    Figures(listOf("First half" to Fmt.pace(p.first), "Second half" to Fmt.pace(p.second), "Spread" to Fmt.pct(p.cv)))
    Gap(16)
    val n = p.total
    val half = n / 2
    val byK = remember(p) { p.minutes.associateBy { it.k } }
    var sel by remember(p) { mutableStateOf<Int?>(null) }
    AirChart(
        ChartData(
            ChartKind.LINE, List(n) { k -> byK[k]?.adjusted?.div(60.0) },
            List(n) { k ->
                byK[k]?.let { m ->
                    "Minute ${k + 1}: ${Fmt.pace(m.adjusted)} adjusted" +
                        (m.grade?.let { g -> ", ${Fmt.pace(m.pace)} as run on a ${Fmt.change(g * 100, 1)} % slope" } ?: "") +
                        (m.bpm?.let { " · ${Fmt.bpm(it)}" } ?: "")
                } ?: "Minute ${k + 1}: a stop, left out"
            },
            listOf(0 to "1", (n - half) to "${n - half + 1}", (n - 1) to "$n").distinctBy { it.first }, "min per km", { Fmt.pace(it * 60) },
            "Slope-adjusted pace for each of ${p.minutes.size} minutes, from ${Fmt.pace(p.minutes.minOf { it.adjusted })} to ${Fmt.pace(p.minutes.maxOf { it.adjusted })}; the second half shaded.",
            usual = (p.mean - p.sd) / 60.0 to (p.mean + p.sd) / 60.0, usualLabel = "typical spread",
            shade = listOf((n - half) until n),
        ),
        sel, { sel = it },
    )
    Gap(8)
    Note("Each point is one minute's pace, lower is faster; minutes counted along the bottom. Shaded: the second half. Tap a point for its minute.")
    Gap(8)
    Note(
        "Pacing = 100 minus the spread of ${p.minutes.size} one-minute paces (their coefficient of variation)" +
            (if (p.hills) ", each slope-adjusted with the running-cost formula behind Pace as if flat" else ", not slope-adjusted: this route has no GPS height") +
            (if (p.stopped > 0) "; ${p.stopped} ${if (p.stopped == 1) "minute" else "minutes"} under 30 m left out as stops" else "") +
            (if (p.pausedS > 0) "; ${clk(p.pausedS * 1000)} auto-paused left out" else "") + ".",
    )
    WorkedOut(PACING_INFO)
}

// ---------------------------------------------------------------- S13 after the pacing

/** Record a route, after the pacing: S13 the route's photo pins on the route and the heart line (own Section). */
@Composable
fun PhotoPinsSection(s: UiState, pts: List<Pt>) = PhotoPinsBody(s, pts, null)

/** [first] = the pin shown bigger at first (renders); null = none until a tap. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoPinsBody(s: UiState, pts: List<Pt>, first: Int?) {
    if (pts.size < 2) return
    val u = s.out.outing
    val pins = remember(u.pins, pts) { PinMath.ofRoute(u.pins, pts) }
    if (pins.isEmpty()) return
    val nav = LocalNav.current
    var sel by remember(pts, pins.size) { mutableStateOf(first) }
    Section("Photo pins", PINS_INFO) {
        PinRoute(pts, pins, sel) { i -> sel = if (sel == i) null else i }
        Gap(8)
        Note("${photos(pins.size)}, numbered in the order taken. Start: the dot; end: the ring. Tap a number or a photo to see it bigger.")
        Gap(16)
        PinHeart(pts, pins)
        Gap(16)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pins.forEachIndexed { i, p -> PinTile(p, i + 1, 72.dp, p.uri in u.gone, sel == i) { sel = if (sel == i) null else i } }
        }
        sel?.let { i -> pins.getOrNull(i)?.let { p -> Gap(12); PinDetail(p, i + 1, p.uri in u.gone) } }
        Gap(12)
        Note("The photos stay in your gallery; Air Live keeps only which photo and where.")
        Gap(8)
        val routes = u.pins.map { it.session }.distinct().size
        RowGroup {
            ListRow("All photo pins", "${photos(u.pins.size)} on ${if (routes == 1) "1 route" else "$routes routes"}", Icons.Rounded.PhotoLibrary, chevron = true) {
                nav.open(X412.ROUTE + "outing/photos")
            }
        }
    }
}

/** Where the route and its pins sit in a box of [w] x [h] with [pad] all round (north up, metres to pixels the same both ways). */
private class Fit(val k: Float, val ox: Float, val oy: Float, val minX: Float, val maxY: Float) {
    fun x(v: Float) = ox + (v - minX) * k
    fun y(v: Float) = oy + (maxY - v) * k
}

private fun fitOf(xy: List<Pair<Float, Float>>, w: Float, h: Float, pad: Float): Fit {
    val minX = xy.minOf { it.first }
    val maxX = xy.maxOf { it.first }
    val minY = xy.minOf { it.second }
    val maxY = xy.maxOf { it.second }
    val k = min((w - 2 * pad) / (maxX - minX).coerceAtLeast(1f), (h - 2 * pad) / (maxY - minY).coerceAtLeast(1f))
    return Fit(k, (w - (maxX - minX) * k) / 2f, (h - (maxY - minY) * k) / 2f, minX, maxY)
}

/** The route drawn small (no map: nothing is fetched) with the pins as numbered circles; a tap near one picks it. */
@Composable
private fun PinRoute(pts: List<Pt>, pins: List<PhotoPin>, sel: Int?, onSel: (Int) -> Unit) {
    val c = air
    val step = max(1, pts.size / 800)
    val route = remember(pts) { TrackMath.local(pts.filterIndexed { i, _ -> i % step == 0 || i == pts.lastIndex }) }
    val at = remember(pts, pins) { TrackMath.local(listOf(pts.first()) + pins.map { Pt(it.at, it.lat, it.lon) }).drop(1) }
    val all = remember(route, at) { route + at }
    CappedScale(1.3f) {
        val tm = rememberTextMeasurer()
        val num = AirType.label.copy(color = c.onAccent)
        val numSel = AirType.label.copy(color = c.surface)
        Canvas(
            Modifier.fillMaxWidth().height(220.dp).clip(Radius.md).background(c.surface2)
                .clearAndSetSemantics { contentDescription = "The route drawn small with ${pins.size} numbered photo pins; the photos below show the same numbers." }
                .pointerInput(all) {
                    detectTapGestures { o ->
                        val f = fitOf(all, size.width.toFloat(), size.height.toFloat(), 28.dp.toPx())
                        fun d2(i: Int): Float { val dx = f.x(at[i].first) - o.x; val dy = f.y(at[i].second) - o.y; return dx * dx + dy * dy }
                        val near = at.indices.minByOrNull { d2(it) }
                        val reach = 32.dp.toPx()
                        if (near != null && d2(near) <= reach * reach) onSel(near)
                    }
                },
        ) {
            val f = fitOf(all, size.width, size.height, 28.dp.toPx())
            val path = Path()
            route.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(f.x(x), f.y(y)) else path.lineTo(f.x(x), f.y(y)) }
            drawPath(path, c.series, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            route.firstOrNull()?.let { (x, y) -> drawCircle(c.text2, 5.dp.toPx(), Offset(f.x(x), f.y(y))) }
            route.lastOrNull()?.let { (x, y) -> drawCircle(c.text2, 6.dp.toPx(), Offset(f.x(x), f.y(y)), style = Stroke(2.dp.toPx())) }
            at.forEachIndexed { i, (x, y) ->
                val m = tm.measure("${i + 1}", if (i == sel) numSel else num)
                val r = max(13.dp.toPx(), max(m.size.width, m.size.height) / 2f + 4.dp.toPx())
                val ctr = Offset(f.x(x), f.y(y))
                drawCircle(c.surface, r + 2.dp.toPx(), ctr)
                drawCircle(if (i == sel) c.text else c.accent, r, ctr)
                drawText(m, topLeft = Offset(ctr.x - m.size.width / 2f, ctr.y - m.size.height / 2f))
            }
        }
    }
}

/** The heart line along the route with each pin's number at the time it was taken. */
@Composable
private fun PinHeart(pts: List<Pt>, pins: List<PhotoPin>) {
    if (pts.none { it.bpm != null }) { Note("No heart rate on this route, so the pins sit on the route only."); return }
    val step = max(1, pts.size / 120)
    val idx = remember(pts) { pts.indices.filter { it % step == 0 || it == pts.lastIndex } }
    val vals = remember(idx) { idx.map { pts[it].bpm?.toDouble() } }
    val marks = remember(idx, pins) {
        val has = idx.indices.filter { vals[it] != null }
        pins.mapIndexedNotNull { n, p -> has.minByOrNull { abs(pts[idx[it]].t - p.at) }?.let { it to "${n + 1}" } }
    }
    val t0 = pts.first().t
    // the bottom labels at whole minutes: every 2, 5, 10 or 20 by the route's length
    val ticks = remember(idx) {
        val mins = (pts.last().t - t0) / 60_000L
        val every = when { mins >= 60 -> 20L; mins >= 30 -> 10L; mins >= 10 -> 5L; else -> 2L }
        (0L..mins step every).mapNotNull { m -> idx.indices.minByOrNull { abs(pts[idx[it]].t - t0 - m * 60_000L) }?.let { it to "$m min" } }
            .distinctBy { it.first }
    }
    var sel by remember(pts) { mutableStateOf<Int?>(null) }
    T("Heart line", AirType.titleS)
    Gap(8)
    AirChart(
        ChartData(
            ChartKind.LINE, vals, idx.map { i -> "${hm(pts[i].t)} · ${pts[i].bpm?.let { Fmt.bpm(it) } ?: "no heart rate"}" },
            ticks, "heart, bpm", { Fmt.bpm(it) },
            "Heart rate along the route, with the ${photos(pins.size)} numbered at the times taken.", marks = marks,
        ),
        sel, { sel = it },
    )
}

/** The phone's own small picture of a photo, made off the main thread; null while it loads, in a render, or when the photo
 *  cannot be read (then the part marks it gone). */
@Composable
private fun rememberThumb(uri: String, px: Int): ImageBitmap? {
    if (Out.app() == null) return null
    val img by produceState<ImageBitmap?>(null, uri, px) { value = withContext(Dispatchers.IO) { OutingPhotos.thumb(uri, px) } }
    return img
}

/** A photo's tile with its number: the photo's small picture, or a plain tile (while loading, in renders) or a broken one. */
@Composable
private fun PinTile(pin: PhotoPin, n: Int, size: Dp, gone: Boolean, selected: Boolean, onClick: () -> Unit) {
    val c = air
    val px = with(LocalDensity.current) { size.roundToPx() }
    val img = if (gone) null else rememberThumb(pin.uri, px)
    Box(
        Modifier.size(size).clip(Radius.md).background(c.surface2)
            .border(if (selected) 3.dp else 1.dp, if (selected) c.accent else c.outline, Radius.md)
            .clickable(role = Role.Button, onClickLabel = "Show photo $n", onClick = onClick)
            .semantics { contentDescription = "Photo $n, taken at ${hm(pin.taken)}" + (if (gone) ", not available" else "") + (if (selected) ", shown bigger" else "") },
        contentAlignment = Alignment.Center,
    ) {
        if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (gone) Icons.Rounded.BrokenImage else Icons.Rounded.Photo, null, Modifier.size(28.dp), tint = c.text2)
        // the number badge stays small at large text (the tile itself says the number to a screen reader)
        Box(Modifier.align(Alignment.TopStart).padding(4.dp).clearAndSetSemantics {}) {
            CappedScale(1.3f) {
                Box(Modifier.clip(Radius.full).background(if (selected) c.text else c.accent).padding(horizontal = 7.dp)) {
                    T("$n", AirType.label, color = if (selected) c.surface else c.onAccent)
                }
            }
        }
    }
}

/** A tapped pin: the photo bigger, its time, distance and heart rate, open it or remove the pin. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PinDetail(pin: PhotoPin, n: Int, gone: Boolean) {
    val a = LocalActs.current
    val ctx = LocalContext.current
    val c = air
    Panel {
        val img = if (gone) null else rememberThumb(pin.uri, 960)
        Box(Modifier.fillMaxWidth().height(220.dp).clip(Radius.md).background(c.surface2), contentAlignment = Alignment.Center) {
            when {
                img != null -> Image(img, "Photo $n", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                gone -> Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.BrokenImage, null, Modifier.size(40.dp), tint = c.text2)
                    Gap(8)
                    T("Photo not available: pick it again", AirType.body, color = c.text2, align = TextAlign.Center)
                }
                else -> Icon(Icons.Rounded.Photo, "Photo $n", Modifier.size(40.dp), tint = c.text2)
            }
        }
        Gap(12)
        T("Photo $n · ${hm(pin.taken)}", AirType.titleS)
        Gap(4)
        Note(listOf("${Fmt.dist(pin.metres)} along the route", pin.bpm?.let { "${Fmt.bpm(it)} then" } ?: "no heart rate then").joinToString(" · "))
        if (abs(pin.at - pin.taken) >= 5_000) { Gap(4); Note("Pinned to the route point at ${hms(pin.at)}, the nearest in time to ${hms(pin.taken)}.") }
        Gap(8)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!gone) TextButton("Open in your gallery") { OutingPhotos.view(ctx, pin.uri) }
            TextButton("Remove this pin") { a.out(OutCmd.Outing(OutingCmd.Unpin(pin.session, pin.uri))) }
        }
    }
}

// ---------------------------------------------------------------- the screen "x412:outing/photos"

/** A 4.12 fork R screen by its id ("outing/photos": every photo pin, by recording). */
@Composable
fun OutingScreen(id: String, s: UiState) {
    when (id) {
        "outing", "outing/photos" -> PhotosScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

@Composable
private fun PhotosScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.out.outing
    val today = LocalDate.now(LocalClock.current)
    val show = { session: Long -> a.pickSession(session); nav.back() }
    DetailScreen("Photo pins", PINS_INFO) {
        if (u.pins.isEmpty()) {
            EmptyBlock("No photo pins yet. While you record a route, take photos with your camera app, then tap Pin photos under Stop recording.")
        } else {
            val groups = u.pins.groupBy { it.session }.entries.sortedByDescending { it.key }.take(20)
            for ((session, list) in groups) {
                val ps = list.sortedWith(compareBy({ it.at }, { it.taken }))
                Section("${Fmt.date(dateOf(session), today)}, ${hm(session)}") {
                    RowGroup {
                        ps.forEachIndexed { i, p ->
                            if (i > 0) Divider()
                            val gone = p.uri in u.gone
                            ListRow(
                                "Photo ${i + 1} · ${hm(p.taken)}",
                                listOf("${Fmt.dist(p.metres)} along", p.bpm?.let { Fmt.bpm(it) } ?: "no heart rate").joinToString(" · ") +
                                    if (gone) " · not available: pick it again" else "",
                                trailing = { PinTile(p, i + 1, 56.dp, gone, false) { show(session) } },
                            ) { show(session) }
                        }
                    }
                    Gap(8)
                    Note("Tap one to see its route on Record a route.")
                }
            }
        }
        Section("What is kept") {
            Note("The photos stay in your gallery; Air Live keeps only which photo and where: the link Android's photo picker gives, the time it was taken, the route point and the heart rate then. Nothing of it leaves the phone.")
        }
    }
}
