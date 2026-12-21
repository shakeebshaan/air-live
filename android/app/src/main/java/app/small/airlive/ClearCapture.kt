package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * Air Live 4.14b fork D: X8 zone capture map ("x414b:capture"). The hexes you claimed over the 3.0 D1 tile map (no tiles in
 * the zero-network build or a render: a plain grid, said on the map), the territory in numbers, the weeks' growth and how a
 * hex is claimed. CLEAR look; no game art: hexes are flat cells, "new this week" is outlined and named in the key.
 */

/** The Games place's line for X8 (fork B shows it under "Zone capture map"); null = nothing claimed yet. */
fun captureLine(s: UiState): String? = captureLine(s, LocalDate.now())

/** [captureLine] on a given day (renders pass the sample's day). */
fun captureLine(s: UiState, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String? {
    val c = s.out.capture
    if (!c.ready || c.claims.isEmpty()) return null
    return Capture.line(Capture.territory(c.claims.values, today, zone))
}

private fun captureInfo(c: CaptureUi): InfoText = InfoText(
    what = "Zone capture map: the map hexes you claimed by walking through them while the band's heart rate sat in your fat-burn band.",
    how = "The map is cut into hexes 100 m across (flat side to flat side), drawn in a flat projection for each whole degree of " +
        "latitude, so a hex is 100 m across to within 2 % up to 65° north or south (wider east to west near the poles). A GPS fix of a route you record claims its hex when the band's live heart rate " +
        "at that fix was inside your fat-burn band (60–70 % of 220 − your age unless you changed it" +
        (c.band?.let { "; now ${Fmt.range(it.first, it.second)} bpm" } ?: "") + ") and the fix was accurate to 50 m. A hex is yours " +
        "from the first such fix; later fixes add to its count. A saved route is read once, with the band as set then; the route " +
        "recording now shows its new hexes as this route until it is saved. Weeks run Monday to Sunday.",
    from = "Your recorded routes (the phone's GPS) with the band's live heart rate at each fix, kept on this phone. The street " +
        "map under the hexes: OpenStreetMap tiles, as the route map always was, or your offline map pack.",
    good = "It counts where you walked in a heart rate band, nothing more: it does not measure fat burned. Walks you did not " +
        "record claim nothing, and the zone capture map never samples GPS by itself.",
)

private fun territoryInfo(t: Territory, today: LocalDate): InfoText = InfoText(
    what = "Hexes claimed: map cells about 100 m across that your recorded routes crossed in your fat-burn band.",
    how = "Hexes claimed = every hex with at least one fix in your fat-burn band. New this week = hexes first claimed since " +
        "Monday. Best week = the week with the most hexes first claimed. Area = hexes × ${Fmt.count(HexGrid.AREA_M2)} m² " +
        "(one hex) = ${Capture.haWords(t.areaHa)}." + (t.first?.let { " First hex: ${Fmt.date(it, today)}." } ?: ""),
    from = "Your recorded routes and the band's live heart rate at each fix; counted on this phone.",
)

/** "x414b:capture...". */
@Composable
fun CaptureScreen(id: String, s: UiState) {
    val c = s.out.capture
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val zone = clock.zone
    val nav = LocalNav.current
    DetailScreen(CaptureText.SCREEN, captureInfo(c)) {
        if (!c.ready) { EmptyBlock("Reading your recorded routes…"); return@DetailScreen }
        val t = remember(c.claims, today, zone) { Capture.territory(c.claims.values, today, zone) }
        Section("Your territory", territoryInfo(t, today)) {
            CapStats(
                listOf(
                    "Hexes claimed" to Fmt.count(t.total),
                    "New this week" to Fmt.count(t.thisWeek),
                    "Best week" to (t.best?.let { "${it.second} · week of ${Fmt.dayMonth(it.first)}" } ?: "–"),
                    "Area" to Capture.haWords(t.areaHa),
                ),
            )
            Spacer(Modifier.height(8.dp))
            Note(
                when {
                    t.total == 0 && c.read == 0 -> "Nothing yet: record a route (WORKOUTS > Record a route) and walk in your fat-burn band."
                    t.total == 0 -> "Nothing yet: none of the ${c.read} route${if (c.read == 1) "" else "s"} read so far had a fix in your fat-burn band."
                    else -> "From ${c.read} recorded route${if (c.read == 1) "" else "s"}" + (t.first?.let { " since ${Fmt.date(it, today)}" } ?: "") + "." +
                        (if (c.waiting > 0) " ${c.waiting} more waiting to be read." else "")
                },
            )
            if (s.recording) {
                Spacer(Modifier.height(8.dp))
                ToneLine(
                    if (c.live.isEmpty()) "This route: no new hex in your fat-burn band yet." else "This route: ${c.live.size} new hex${if (c.live.size == 1) "" else "es"} so far, yours once the route is saved.",
                    null,
                )
            }
        }
        if (c.needAge) {
            EmptyBlock(
                "Set your age (Settings > Your body and goals) so Air Live knows your fat-burn band; your recorded routes then claim hexes.",
                CardAction("Set your age") { nav.open("settings-body") },
            )
        }
        Section("Map") {
            val newest = c.claims.values.maxByOrNull { it.first }
            val talk = if (t.total == 0) "Map: no hexes claimed yet." else
                "Map of ${t.total} claimed hexes, ${t.thisWeek} new this week" + (newest?.let { ", around the newest, first claimed ${Fmt.date(Capture.dayOf(it.first, zone), today)}" } ?: "") + "."
            HexMap(c.claims, c.live, Capture.monday(today).atStartOfDay(zone).toInstant().toEpochMilli(), talk, today, zone)
            Spacer(Modifier.height(8.dp))
            HexLegend(c.live.isNotEmpty())
            Spacer(Modifier.height(4.dp))
            Note(
                (if (!NetGate.on && OfflineTiles.pack == null) NetGate.OFF_WORDS + " The hexes sit on a plain grid. "
                else "Pinch and drag to look around, double tap to fit, tap a hex for its dates. ") +
                    "The view fits the hexes within 20 km of your newest one.",
            )
        }
        Section("Growth by week") {
            var sel by remember { mutableStateOf<Int?>(null) }
            val vals = t.weeks.map { it.second.toDouble() }
            val cd = ChartData(
                ChartKind.BARS, vals, t.weeks.map { "Week of ${Fmt.dayMonth(it.first)}" },
                t.weeks.indices.filter { it % 3 == 0 || it == t.weeks.lastIndex }.map { it to Fmt.dayMonth(t.weeks[it].first) },
                "new hexes", { v -> "${v.roundToInt()} new hex${if (v.roundToInt() == 1) "" else "es"}" },
                "New hexes each week, the last ${t.weeks.size} weeks: ${t.weeks.sumOf { it.second }} in all, ${t.thisWeek} this week.",
            )
            Panel { AirChart(cd, sel, { sel = it }, plot = 160.dp) }
            Spacer(Modifier.height(8.dp))
            Note("Each bar: hexes first claimed that week (Monday to Sunday). Your total is ${Fmt.count(t.total)}.")
        }
        Section("How a hex is claimed") {
            ValueRows(
                listOf(
                    Triple("Your fat-burn band", "60–70 % of 220 − your age unless changed", c.band?.let { "${Fmt.range(it.first, it.second)} bpm" } ?: "Not set"),
                    Triple("Fixes that count", "GPS accurate to 50 m, band heart rate at the fix", "In the band"),
                    Triple("Routes read", "Saved routes, each read once", Fmt.count(c.read)),
                    Triple("Hex size", "Flat side to flat side", "100 m"),
                ),
            )
            Spacer(Modifier.height(8.dp))
            Note("Only routes you record count: the map adds no GPS of its own, and the hexes stay on this phone.")
            Spacer(Modifier.height(8.dp))
            ForgetMap(t.total)
        }
    }
}

/** Delete the map, with a second tap to confirm. */
@Composable
private fun ForgetMap(total: Int) {
    if (total == 0) return
    val a = LocalActs.current
    var sure by rememberSaveable { mutableStateOf(false) }
    if (!sure) TextButton("Delete the map") { sure = true }
    else Column {
        Note("Delete all ${Fmt.count(total)} hexes? The routes you saved so far stay, but are not read again: the map starts over from your next route.")
        Row {
            TextButton("Delete") { a.out(OutCmd.Capture(CaptureCmd.Forget)); sure = false }
            TextButton("Keep") { sure = false }
        }
    }
}

/** Small labels over values (the territory numbers), wrapping at large text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CapStats(items: List<Pair<String, String>>) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEach { (label, value) ->
            Column(Modifier.widthIn(min = 72.dp).semantics(mergeDescendants = true) {}) {
                T(label, AirType.secondary, color = air.text2)
                T(value, AirType.titleM)
            }
        }
    }
}

/** The map's key: claimed, new this week (outlined), this route (dashed). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HexLegend(live: Boolean) {
    val c = air
    val items = listOfNotNull("Claimed" to 0, "New this week (outlined)" to 1, if (live) "This route, not saved yet (dashed)" to 2 else null)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((word, kind) in items) Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(18.dp)) {
                val p = hexPath(Offset(size.width / 2, size.height / 2), size.width / 2)
                when (kind) {
                    0 -> drawPath(p, c.series.copy(alpha = 0.35f))
                    1 -> { drawPath(p, c.series.copy(alpha = 0.6f)); drawPath(p, c.text, style = Stroke(2.dp.toPx())) }
                    else -> { drawPath(p, c.accent.copy(alpha = 0.18f)); drawPath(p, c.text, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())))) }
                }
            }
            Spacer(Modifier.width(6.dp))
            T(word, AirType.secondary, color = c.text2)
        }
    }
}

/** A pointy-top hexagon of radius [r] around [o]. */
private fun hexPath(o: Offset, r: Float): Path = Path().apply {
    for (k in 0 until 6) {
        val a = Math.toRadians(90.0 - 60.0 * k)
        val x = o.x + r * kotlin.math.cos(a).toFloat()
        val y = o.y - r * kotlin.math.sin(a).toFloat()
        if (k == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** One hex ready to draw: its corners and centre in world pixels at zoom 0. */
private class HexDraw(val key: String, val xs: DoubleArray, val ys: DoubleArray, val cx: Double, val cy: Double, val lat: Double, val lon: Double)

private fun hexDraw(key: String): HexDraw? {
    val h = Hex.parse(key) ?: return null
    val cs = HexGrid.corners(h)
    val (la, lo) = HexGrid.centre(h)
    return HexDraw(key, DoubleArray(6) { Mercator.x(cs[it].second, 0.0) }, DoubleArray(6) { Mercator.y(cs[it].first, 0.0) }, Mercator.x(lo, 0.0), Mercator.y(la, 0.0), la, lo)
}

/**
 * The hexes on the map: the street map's tiles (none in a render or the zero-network build: a plain grid, said on the map),
 * claimed hexes filled, this week's outlined, this route's dashed. Fits the hexes within 20 km of the newest claim. Pinch and
 * drag, double tap to fit, tap a hex for its dates.
 */
@Composable
private fun HexMap(claims: Map<String, Claim>, live: Set<String>, weekFrom: Long, talk: String, today: LocalDate, zone: ZoneId) {
    val tiles = LocalTiles.current
    val pack = if (tiles == null) null else OfflineTiles.pack
    val c = air
    val dark = c.dark
    var zoomAdj by remember { mutableFloatStateOf(0f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var picked by remember { mutableStateOf<String?>(null) }
    val all = remember(claims, live) { (claims.keys + live).mapNotNull { hexDraw(it) } }
    val newest = remember(claims) { claims.values.maxByOrNull { it.first }?.key }
    val fit = remember(all, newest) {
        val n = all.firstOrNull { it.key == newest } ?: all.firstOrNull()
        if (n == null) emptyList() else all.filter { TrackMath.dist(n.lat, n.lon, it.lat, it.lon) <= 20_000.0 }
    }
    val filter = remember(dark) {
        if (dark) ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
            -0.24f, -0.47f, -0.09f, 0f, 205f,
            -0.24f, -0.47f, -0.09f, 0f, 208f,
            -0.24f, -0.47f, -0.09f, 0f, 214f,
            0f, 0f, 0f, 1f, 0f,
        ))) else ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.55f) })
    }
    // the view's state, kept for taps: zoom scale k, and the world pixel at the top left
    val view = remember { DoubleArray(3) }
    CappedScale(1.3f) {
        val tm = rememberTextMeasurer()
        val small = AirType.secondary.copy(color = c.text)
        val faint = AirType.secondary.copy(color = c.text2)
        val tip = AirType.bodyStrong.copy(color = c.text)
        Canvas(
            Modifier.fillMaxWidth().height(320.dp).clip(Radius.md)
                .clearAndSetSemantics { contentDescription = talk }
                .pointerInput(Unit) {
                    detectTransformGestures { _, p, z, _ ->
                        pan += p
                        zoomAdj = (zoomAdj + log2(z)).coerceIn(-5f, 6f)
                    }
                }
                .pointerInput(claims, live) {
                    detectTapGestures(
                        onDoubleTap = { zoomAdj = 0f; pan = Offset.Zero; picked = null },
                        onTap = { p ->
                            val k = view[0]
                            if (k <= 0.0) return@detectTapGestures
                            val wx = (p.x + view[1]) / k
                            val wy = (p.y + view[2]) / k
                            val key = HexGrid.of(Mercator.lat(wy, 0.0), Mercator.lon(wx, 0.0)).key
                            picked = if (key == picked || (key !in claims && key !in live)) null else key
                        },
                    )
                },
        ) {
            val w = size.width
            val h = size.height
            drawRect(c.surface2)
            if (fit.isEmpty()) {
                capGrid(c.grid, 48.dp.toPx(), 0.0, 0.0, w, h)
                val m = tm.measure("No hexes yet. Record a route and walk in your fat-burn band.", faint.copy(textAlign = TextAlign.Center),
                    constraints = Constraints(maxWidth = (w - 48.dp.toPx()).roundToInt().coerceAtLeast(1)))
                drawText(m, topLeft = Offset((w - m.size.width) / 2f, (h - m.size.height) / 2f))
                view[0] = 0.0
                return@Canvas
            }
            var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
            for (d in fit) for (i in 0 until 6) { minX = min(minX, d.xs[i]); maxX = max(maxX, d.xs[i]); minY = min(minY, d.ys[i]); maxY = max(maxY, d.ys[i]) }
            val pad = 28.dp.toPx().toDouble()
            val fitZ = Mercator.fit(Mercator.lat(maxY, 0.0), Mercator.lat(minY, 0.0), Mercator.lon(minX, 0.0), Mercator.lon(maxX, 0.0), w.toDouble(), h.toDouble(), pad, maxZ = 17.0)
            val z = (fitZ + zoomAdj).coerceIn(3.0, 19.0)
            val k = 2.0.pow(z)
            val left = (minX + maxX) / 2 * k - w / 2 - pan.x
            val top = (minY + maxY) / 2 * k - h / 2 - pan.y
            view[0] = k; view[1] = left; view[2] = top
            fun sx(x: Double) = (x * k - left).toFloat()
            fun sy(y: Double) = (y * k - top).toFloat()
            val mpp = Mercator.metresPerPixel(Mercator.lat((top + h / 2) / k, 0.0), z)

            // the street map, or a plain grid at the scale's step
            var shown = 0
            if (tiles != null) {
                tiles.version.intValue
                val zi = floor(z).toInt().coerceIn(0, 19)
                val sc = 2.0.pow(z - zi)
                for ((tz, tx, ty) in TileStore.cover(zi, left / sc, top / sc, w / sc, h / sc)) {
                    val img = tiles.get(tz, tx, ty) ?: continue
                    val ox = tx * Mercator.TILE * sc - left
                    val oy = ty * Mercator.TILE * sc - top
                    val sz = (Mercator.TILE * sc).roundToInt() + 1
                    drawImage(img, IntOffset.Zero, IntSize(img.width, img.height), IntOffset(ox.roundToInt(), oy.roundToInt()), IntSize(sz, sz), colorFilter = filter)
                    shown++
                }
            }
            if (shown == 0) capGrid(c.grid, (niceMetres(mpp * w / 4) / mpp).toFloat(), left, top, w, h)

            // the hexes: claimed filled, this week's outlined, this route's dashed
            val line = 1.dp.toPx()
            for (d in all) {
                val p = Path()
                for (i in 0 until 6) { val x = sx(d.xs[i]); val y = sy(d.ys[i]); if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
                p.close()
                val cl = claims[d.key]
                when {
                    cl == null -> {
                        drawPath(p, c.accent.copy(alpha = 0.18f))
                        drawPath(p, c.text, style = Stroke(1.5f * line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4 * line, 3 * line))))
                    }
                    cl.first >= weekFrom -> { drawPath(p, c.series.copy(alpha = 0.6f)); drawPath(p, c.text, style = Stroke(2 * line)) }
                    else -> { drawPath(p, c.series.copy(alpha = 0.35f)); drawPath(p, c.surface, style = Stroke(line)) }
                }
                if (d.key == picked) drawPath(p, c.text, style = Stroke(3 * line))
            }

            // the scale bar, bottom left
            val m = niceMetres(mpp * w * 0.25)
            val px = (m / mpp).toFloat()
            val label = tm.measure(Fmt.dist(m), small)
            val bx = 12.dp.toPx()
            val by = h - 12.dp.toPx()
            drawRoundRect(c.surface.copy(alpha = 0.9f), Offset(bx - 6.dp.toPx(), by - label.size.height - 14.dp.toPx()), Size(max(px, label.size.width.toFloat()) + 12.dp.toPx(), label.size.height + 20.dp.toPx()), CornerRadius(8.dp.toPx()))
            drawText(label, topLeft = Offset(bx, by - label.size.height - 10.dp.toPx()))
            drawLine(c.text, Offset(bx, by - 2.dp.toPx()), Offset(bx + px, by - 2.dp.toPx()), 2.dp.toPx())
            drawLine(c.text, Offset(bx, by - 8.dp.toPx()), Offset(bx, by), 2.dp.toPx())
            drawLine(c.text, Offset(bx + px, by - 8.dp.toPx()), Offset(bx + px, by), 2.dp.toPx())
            // what the map is under the hexes
            if (shown > 0) {
                val l = tm.measure(if (pack != null) "${TileStore.ATTRIBUTION} · offline map" else TileStore.ATTRIBUTION, faint)
                drawRoundRect(c.surface.copy(alpha = 0.9f), Offset(w - l.size.width - 14.dp.toPx(), h - l.size.height - 10.dp.toPx()), Size(l.size.width + 8.dp.toPx(), l.size.height + 4.dp.toPx()), CornerRadius(4.dp.toPx()))
                drawText(l, topLeft = Offset(w - l.size.width - 10.dp.toPx(), h - l.size.height - 8.dp.toPx()))
            } else if (!NetGate.on && pack == null) {
                capBubble(tm.measure("No street map in this build: plain grid", small), Offset(12.dp.toPx(), 10.dp.toPx()), c.surface, w)
            }
            // a tapped hex: its dates at the top
            val pk = picked
            if (pk != null) {
                val cl = claims[pk]
                val txt = if (cl == null) "This route: yours once the route is saved"
                else "First ${Fmt.date(Capture.dayOf(cl.first, zone), today)} · last ${Fmt.date(Capture.dayOf(cl.last, zone), today)} · ${cl.fixes} fix${if (cl.fixes == 1) "" else "es"} in your band"
                val l = tm.measure(txt, tip, constraints = Constraints(maxWidth = (w - 40.dp.toPx()).roundToInt().coerceAtLeast(1)))
                val bw = l.size.width + 24.dp.toPx()
                val tx = ((w - bw) / 2f).coerceAtLeast(8.dp.toPx())
                val ty = 10.dp.toPx()
                drawRoundRect(c.surface, Offset(tx, ty), Size(bw, l.size.height + 16.dp.toPx()), CornerRadius(8.dp.toPx()))
                drawText(l, topLeft = Offset(tx + 12.dp.toPx(), ty + 8.dp.toPx()))
            }
        }
    }
}

/** Grid lines every [cell] pixels, anchored to the world so they move with the map (the route map's look). */
private fun DrawScope.capGrid(col: Color, cell: Float, left: Double, top: Double, w: Float, h: Float) {
    if (cell < 12f) return
    var gx = -(left.mod(cell.toDouble())).toFloat()
    while (gx < w) { drawLine(col, Offset(gx, 0f), Offset(gx, h), 1.dp.toPx()); gx += cell }
    var gy = -(top.mod(cell.toDouble())).toFloat()
    while (gy < h) { drawLine(col, Offset(0f, gy), Offset(w, gy), 1.dp.toPx()); gy += cell }
}

/** A word on the map on a soft surface, kept inside the map's width. */
private fun DrawScope.capBubble(l: TextLayoutResult, at: Offset, bg: Color, w: Float) {
    val p = 4.dp.toPx()
    val x = at.x.coerceAtMost(w - l.size.width - 2 * p).coerceAtLeast(p)
    drawRoundRect(bg.copy(alpha = 0.9f), Offset(x - p, at.y - 2.dp.toPx()), Size(l.size.width + 2 * p, l.size.height + 4.dp.toPx()), CornerRadius(6.dp.toPx()))
    drawText(l, topLeft = Offset(x, at.y))
}
