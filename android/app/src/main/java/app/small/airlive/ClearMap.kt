package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Work
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * 4.0 CLEAR: the plain 2D map under a route (Record a route) and the day's trail (Today's trail and places). OpenStreetMap
 * tiles through the engine's TileStore (no key; the tile server sees only the area shown) and Web Mercator from
 * Tiles.kt; without tiles (trail only, offline, a render) the route sits on a plain surface with a grid at the scale
 * bar's step. Colour is never the only signal: the legend names every colour and "no heart rate" is dashed.
 * 4.10 D24: while an offline map pack is on ([OfflineTiles]) the same tiles come from the pack, drawn on the phone; the
 * attribution says so, and a view outside the pack's area says that it shows the plain grid.
 */

/** How one kind of stretch is drawn: its colour, dashed or solid, and the word the legend gives it. */
internal class RouteInk(val color: Color, val word: String, val dashed: Boolean = false)

/** The heart trail's inks by [trailIndex]: zones 1-5 on the warm ramp, below zone 1, and no heart rate (dashed). */
@Composable
internal fun routeHeartInks(z: Zones?): Map<Int, RouteInk> {
    val c = air
    val words = if (z != null) (1..5).map { "Zone $it · ${ZONE_WORDS[it]}" }
        else listOf("Under 70 bpm", "70–99 bpm", "100–129 bpm", "130–154 bpm", "155 bpm and up")
    val m = LinkedHashMap<Int, RouteInk>()
    for (k in 1..5) m[k] = RouteInk(c.z[k - 1], words[k - 1])
    // 6.0 P-49: below zone 1 in a cool ink of its own, never a second grey next to zone 1
    if (z != null) m[0] = RouteInk(c.core, "Below zone 1")
    m[-1] = RouteInk(c.outline, "No heart rate", dashed = true)
    return m
}

/** The day trail's inks by way of moving ([Doing.ordinal]); stretches with no way of moving are not drawn. */
@Composable
internal fun routeMoveInks(): Map<Int, RouteInk> {
    val c = air
    return linkedMapOf(
        Doing.WALK.ordinal to RouteInk(c.series, "Walking"),
        Doing.RUN.ordinal to RouteInk(c.z[3], "Running"),
        Doing.BIKE.ordinal to RouteInk(c.good, "Cycling"),
        Doing.VEHICLE.ordinal to RouteInk(c.seriesPrev, "In a vehicle", dashed = true),
    )
}

/** Screen positions of the drawn points, kept for taps. */
private class MapHits {
    var xs = FloatArray(0)
    var ys = FloatArray(0)
    var n = 0
}

/**
 * A route on the map. [keyOf] gives each point's ink key ([inks]; a key not in [inks] is not drawn). [here] = the phone
 * now (drawn while [live]); [waiting] = recording with no GPS fix: the head says so. [stops] = rings, [pins] = named
 * places, [marker] = the replay's point, [dots] = explored spots. Pinch and drag to look around, double tap to fit,
 * tap the route for that point's reading ([readout]).
 */
@Composable
internal fun ClearRouteMap(
    pts: List<Pt>,
    keyOf: (Int) -> Int,
    inks: Map<Int, RouteInk>,
    talk: String,
    modifier: Modifier = Modifier,
    height: Dp = 280.dp,
    noMap: Boolean = false,
    live: Boolean = false,
    here: Pair<Double, Double>? = null,
    waiting: Boolean = false,
    breakMs: Long = TrailMath.GAP_MS,
    stops: List<Stop> = emptyList(),
    pins: List<Place> = emptyList(),
    marker: Int? = null,
    dots: List<Pair<Double, Double>> = emptyList(),
    dotColor: ((Int) -> Color)? = null,
    dotSize: Dp = 3.dp,
    readout: ((Int) -> String?)? = null,
    empty: String = "No route to show yet.",
    // 5.1 TRAILS (all default to the route map as before)
    fill: Boolean = false,
    insetTop: Dp = 0.dp,
    insetBottom: Dp = 0.dp,
    weightOf: ((Int) -> Int)? = null,
    upto: Int? = null,
    bead: (() -> Float)? = null,
    spots: List<StaySpot> = emptyList(),
    spotWords: ((StaySpot) -> String?)? = null,
    maxPts: Int = 2500,
    onPick: ((Int?) -> Unit)? = null,
    startEnd: Boolean = true,
    fitKey: Any? = Unit,
    /** 5.1: the line breaks before point i (a thinned line's kept points can be minutes apart on a straight street). */
    breakAt: ((Int) -> Boolean)? = null,
) {
    val tiles = if (noMap) null else LocalTiles.current
    val pack = if (tiles == null) null else OfflineTiles.pack
    val c = air
    val dark = c.dark
    var zoomAdj by remember(fitKey) { mutableFloatStateOf(0f) }
    var pan by remember(fitKey) { mutableStateOf(Offset.Zero) }
    val sel = remember(fitKey) { mutableIntStateOf(-1) }
    val hits = remember { MapHits() }
    val step = max(1, pts.size / maxPts)
    val idx = remember(pts) { pts.indices.filter { it % step == 0 || it == pts.size - 1 }.toIntArray() }
    val wx = remember(pts) { DoubleArray(idx.size) { Mercator.x(pts[idx[it]].lon, 0.0) } }
    val wy = remember(pts) { DoubleArray(idx.size) { Mercator.y(pts[idx[it]].lat, 0.0) } }
    val keys = remember(pts, keyOf) { IntArray(idx.size) { keyOf(idx[it]) } }
    val wts = remember(pts, weightOf) { weightOf?.let { f -> IntArray(idx.size) { f(idx[it]) } } }
    val sxs = remember(spots) { DoubleArray(spots.size) { Mercator.x(spots[it].lon, 0.0) } }
    val sys = remember(spots) { DoubleArray(spots.size) { Mercator.y(spots[it].lat, 0.0) } }
    val spotMax = remember(spots) { spots.maxOfOrNull { it.minutes }?.coerceAtLeast(1) ?: 1 }
    val dx = remember(dots) { DoubleArray(dots.size) { Mercator.x(dots[it].second, 0.0) } }
    val dy = remember(dots) { DoubleArray(dots.size) { Mercator.y(dots[it].first, 0.0) } }
    val home = rememberVectorPainter(Icons.Rounded.Home)
    val work = rememberVectorPainter(Icons.Rounded.Work)
    val gym = rememberVectorPainter(Icons.Rounded.FitnessCenter)
    val other = rememberVectorPainter(Icons.Rounded.Place)
    val filter = remember(dark) {
        if (dark) ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
            -0.24f, -0.47f, -0.09f, 0f, 205f,
            -0.24f, -0.47f, -0.09f, 0f, 208f,
            -0.24f, -0.47f, -0.09f, 0f, 214f,
            0f, 0f, 0f, 1f, 0f,
        ))) else ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.55f) })
    }
    CappedScale(1.3f) {
        val tm = rememberTextMeasurer()
        val small = AirType.secondary.copy(color = c.text)
        val faint = AirType.secondary.copy(color = c.text2)
        val tip = AirType.bodyStrong.copy(color = c.text)
        Canvas(
            (if (fill) modifier.fillMaxSize() else modifier.fillMaxWidth().height(height).clip(Radius.md))
                .clearAndSetSemantics { contentDescription = talk }
                .pointerInput(Unit) {
                    detectTransformGestures { _, p, z, _ ->
                        pan += p
                        zoomAdj = (zoomAdj + log2(z)).coerceIn(-5f, 6f)
                    }
                }
                .pointerInput(readout != null, onPick != null, fitKey) {
                    detectTapGestures(
                        onDoubleTap = { zoomAdj = 0f; pan = Offset.Zero },
                        onTap = { p ->
                            if (readout == null && onPick == null) return@detectTapGestures
                            var best = -1
                            var bd = (28.dp.toPx()).let { it * it }
                            for (i in 0 until hits.n) {
                                val ddx = hits.xs[i] - p.x; val ddy = hits.ys[i] - p.y
                                val d = ddx * ddx + ddy * ddy
                                if (d < bd) { bd = d; best = i }
                            }
                            sel.intValue = if (best == sel.intValue) -1 else best
                            onPick?.invoke(sel.intValue.takeIf { it >= 0 }?.let { idx[it] })
                        },
                    )
                },
        ) {
            val w = size.width
            val h = size.height
            drawRect(c.surface2)
            val hx = here?.let { Mercator.x(it.second, 0.0) }
            val hy = here?.let { Mercator.y(it.first, 0.0) }
            var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
            fun take(x: Double, y: Double) { minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y) }
            for (i in wx.indices) take(wx[i], wy[i])
            for (i in dx.indices) take(dx[i], dy[i])
            for (i in sxs.indices) take(sxs[i], sys[i])
            if (hx != null && hy != null && (live || (wx.isEmpty() && dx.isEmpty()))) take(hx, hy)
            if (minX == Double.MAX_VALUE) {
                val m = tm.measure(empty, faint.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), constraints = androidx.compose.ui.unit.Constraints(maxWidth = (w - 48.dp.toPx()).roundToInt().coerceAtLeast(1)))
                drawGrid(c.grid, 48.dp.toPx(), 0.0, 0.0, w, h)
                drawText(m, topLeft = Offset((w - m.size.width) / 2f, (h - m.size.height) / 2f))
                hits.n = 0
                return@Canvas
            }
            val pad = 36.dp.toPx().toDouble()
            val iT = insetTop.toPx(); val iB = insetBottom.toPx()
            val fitZ = Mercator.fit(Mercator.lat(maxY, 0.0), Mercator.lat(minY, 0.0), Mercator.lon(minX, 0.0), Mercator.lon(maxX, 0.0), w.toDouble(), (h - iT - iB).toDouble().coerceAtLeast(80.0), pad, maxZ = 17.0)
            val z = (fitZ + zoomAdj).coerceIn(3.0, 19.0)
            val k = 2.0.pow(z)
            val cx = if (live && hx != null && zoomAdj > 0.5f) hx * k else (minX + maxX) / 2 * k
            // 5.1: the fitted route sits in the map's open part, between the glass windows on top and below
            val cy = (if (live && hy != null && zoomAdj > 0.5f) hy * k else (minY + maxY) / 2 * k) - (iT - iB) / 2.0
            val left = cx - w / 2 - pan.x
            val top = cy - h / 2 - pan.y
            fun sx(x: Double) = (x * k - left).toFloat()
            fun sy(y: Double) = (y * k - top).toFloat()
            val mpp = Mercator.metresPerPixel(Mercator.lat(cy / k, 0.0), z)

            // the map: OpenStreetMap tiles, or a plain surface with a grid at the scale's step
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
            if (shown == 0) {
                val cell = niceMetres(mpp * w / 4) / mpp
                drawGrid(c.grid, cell.toFloat(), left, top, w, h)
            }
            // 4.10 D24: a view wholly outside the offline map pack shows the plain grid, and says so
            val outsidePack = pack != null &&
                !pack.box.touches(Mercator.lat(top + h, z), Mercator.lon(left, z), Mercator.lat(top, z), Mercator.lon(left + w, z))

            // explored spots
            for (i in dx.indices) {
                val o = Offset(sx(dx[i]), sy(dy[i]))
                if (dotColor != null) { drawCircle(c.surface, dotSize.toPx() + 1.5.dp.toPx(), o); drawCircle(dotColor(i), dotSize.toPx(), o) }
                else drawCircle(c.series.copy(alpha = 0.55f), dotSize.toPx(), o)
            }

            // the route: a surface halo under every stretch, then each stretch in its ink
            val nAll = idx.size
            if (hits.xs.size < nAll) { hits.xs = FloatArray(nAll); hits.ys = FloatArray(nAll) }
            for (i in 0 until nAll) { hits.xs[i] = sx(wx[i]); hits.ys[i] = sy(wy[i]) }
            // 5.1 REPLAY: only the points up to [upto] are drawn (and tapped)
            val n = if (upto == null) nAll else (idx.indexOfFirst { it > upto }.let { if (it < 0) nAll else it }).coerceIn(0, nAll)
            hits.n = n
            if (n >= 2) {
                class Run(val path: Path, val key: Int, val wt: Int)
                val runs = ArrayList<Run>()
                var path: Path? = null
                var key = Int.MIN_VALUE
                var wt = 1
                for (i in 1 until n) {
                    val kk = keys[i]
                    val ww = wts?.get(i) ?: 1
                    val gap = if (breakAt != null) (idx[i - 1] + 1..idx[i]).any { breakAt(it) } else pts[idx[i]].t - pts[idx[i - 1]].t > breakMs
                    if (gap || kk != key || ww != wt || path == null) {
                        path = Path().apply { moveTo(hits.xs[i - 1], hits.ys[i - 1]) }
                        key = kk; wt = ww
                        if (gap) path.moveTo(hits.xs[i], hits.ys[i])
                        runs += Run(path, kk, ww)
                    }
                    if (!gap) path.lineTo(hits.xs[i], hits.ys[i])
                }
                val lw = 4.dp.toPx()
                // paths walked on many days draw thicker (5.1: 1 day, 2-3, 4-7, 8+)
                fun lwOf(r: Run) = if (wts == null) lw else lw * (0.75f + 0.45f * (r.wt - 1))
                for (r in runs) if (inks.containsKey(r.key)) drawPath(r.path, c.surface, style = Stroke(lwOf(r) + 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                for (r in runs) {
                    val ink = inks[r.key] ?: continue
                    drawPath(r.path, ink.color, style = Stroke(lwOf(r), cap = if (ink.dashed) StrokeCap.Butt else StrokeCap.Round, join = StrokeJoin.Round,
                        pathEffect = if (ink.dashed) PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx())) else null))
                }
            }
            // 5.1 stays: bone dots sized by the time there (a carbon ring keeps them apart from the line)
            for (i in sxs.indices) {
                val o = Offset(sx(sxs[i]), sy(sys[i]))
                val r = (4.dp.toPx() + 10.dp.toPx() * kotlin.math.sqrt(spots[i].minutes.toFloat() / spotMax)).coerceAtMost(14.dp.toPx())
                drawCircle(c.bg, r + 2.dp.toPx(), o)
                drawCircle(c.text, r, o)
                spotWords?.invoke(spots[i])?.let { word -> bubble(tm.measure(word, small), Offset(o.x + r + 4.dp.toPx(), o.y - 10.dp.toPx()), c.surface, w) }
            }

            // stops: rings where you stayed
            for (st in stops) {
                val o = Offset(sx(Mercator.x(st.lon, 0.0)), sy(Mercator.y(st.lat, 0.0)))
                drawCircle(c.surface, 7.dp.toPx(), o)
                drawCircle(c.text, 7.dp.toPx(), o, style = Stroke(2.dp.toPx()))
            }
            // the start (a ring) and the end or you now (a filled dot)
            if (n >= 1 && startEnd) {
                val s0 = Offset(hits.xs[0], hits.ys[0])
                drawCircle(c.surface, 6.dp.toPx(), s0)
                drawCircle(c.text, 6.dp.toPx(), s0, style = Stroke(2.5.dp.toPx()))
                val head = if (live && hx != null && hy != null && !waiting) Offset(sx(hx), sy(hy)) else Offset(hits.xs[n - 1], hits.ys[n - 1])
                drawCircle(c.surface, 8.dp.toPx(), head)
                drawCircle(if (live && !waiting) c.live else c.text, 6.dp.toPx(), head)
                if (waiting) bubble(tm.measure("Waiting for GPS", small), Offset(head.x + 12.dp.toPx(), head.y - 10.dp.toPx()), c.surface, w)
            } else if (n == 0 && hx != null && hy != null) {
                val o = Offset(sx(hx), sy(hy))
                drawCircle(c.surface, 8.dp.toPx(), o)
                drawCircle(c.live, 6.dp.toPx(), o)
            }
            // named places: a pin with the kind's icon and its name
            for (pl in pins) {
                val o = Offset(sx(Mercator.x(pl.lon, 0.0)), sy(Mercator.y(pl.lat, 0.0)))
                if (o.x < -40 || o.y < -40 || o.x > w + 40 || o.y > h + 40) continue
                val r = 14.dp.toPx()
                drawCircle(c.accent, r, o)
                drawCircle(c.surface, r, o, style = Stroke(2.dp.toPx()))
                val icon = when (pl.kind) { PlaceKind.HOME -> home; PlaceKind.WORK -> work; PlaceKind.GYM -> gym; PlaceKind.OTHER -> other }
                drawIconAt(icon, o, 16.dp.toPx(), c.onAccent)
                bubble(tm.measure(pl.name, small), Offset(o.x + r + 4.dp.toPx(), o.y - 10.dp.toPx()), c.surface, w)
            }
            // 5.1 REPLAY: the bone head bead on the newest drawn point, pulsing with the band's heart rate recorded there
            if (upto != null && n >= 1) {
                val o = Offset(hits.xs[n - 1], hits.ys[n - 1])
                val e = bead?.invoke() ?: 0f
                drawCircle(c.text.copy(alpha = 0.28f * e), 9.dp.toPx() + 10.dp.toPx() * e, o)
                drawCircle(c.bg, 9.dp.toPx(), o)
                drawCircle(c.text, 7.dp.toPx() * (1f + 0.18f * e), o)
            }
            // the replay's point
            marker?.let { mi ->
                val j = idx.indexOfFirst { it >= mi }.takeIf { it >= 0 } ?: (n - 1)
                if (j in 0 until n) {
                    val o = Offset(hits.xs[j], hits.ys[j])
                    drawCircle(c.surface, 11.dp.toPx(), o)
                    drawCircle(c.series, 9.dp.toPx(), o)
                    drawCircle(c.surface, 3.dp.toPx(), o)
                }
            }

            // the scale bar, bottom left
            val m = niceMetres(mpp * w * 0.25)
            val px = (m / mpp).toFloat()
            val label = tm.measure(Fmt.dist(m), small)
            val bx = 12.dp.toPx()
            val by = h - 12.dp.toPx() - iB
            drawRoundRect(c.surface.copy(alpha = 0.9f), Offset(bx - 6.dp.toPx(), by - label.size.height - 14.dp.toPx()), Size(max(px, label.size.width.toFloat()) + 12.dp.toPx(), label.size.height + 20.dp.toPx()), CornerRadius(8.dp.toPx()))
            drawText(label, topLeft = Offset(bx, by - label.size.height - 10.dp.toPx()))
            drawLine(c.text, Offset(bx, by - 2.dp.toPx()), Offset(bx + px, by - 2.dp.toPx()), 2.dp.toPx())
            drawLine(c.text, Offset(bx, by - 8.dp.toPx()), Offset(bx, by), 2.dp.toPx())
            drawLine(c.text, Offset(bx + px, by - 8.dp.toPx()), Offset(bx + px, by), 2.dp.toPx())
            // the tiles' attribution, bottom right, whenever a tile is on screen
            if (outsidePack) bubble(tm.measure("Outside your offline map: plain grid", small), Offset(12.dp.toPx(), 10.dp.toPx() + iT), c.surface, w)
            if (shown > 0) {
                var l = tm.measure(if (pack != null) "${TileStore.ATTRIBUTION} · offline map" else TileStore.ATTRIBUTION, faint)
                // 5.1: on the full-screen map (TRAILS), where its words would run into the scale bar's (large text), it keeps
                // only the required credit; if even that does not fit, it moves to the top of the open map, under the top glass
                // (the other maps keep their place as before)
                val scaleRight = bx + max(px, label.size.width.toFloat())
                fun clash(t: TextLayoutResult) = fill && w - t.size.width - 10.dp.toPx() < scaleRight + 2.dp.toPx()
                if (clash(l) && pack != null) l = tm.measure(TileStore.ATTRIBUTION, faint)
                val lift = if (clash(l)) (h - l.size.height - 8.dp.toPx() - iB) - (iT + 10.dp.toPx()) else 0f
                drawRoundRect(c.surface.copy(alpha = 0.9f), Offset(w - l.size.width - 14.dp.toPx(), h - l.size.height - 10.dp.toPx() - iB - lift), Size(l.size.width + 8.dp.toPx(), l.size.height + 4.dp.toPx()), CornerRadius(4.dp.toPx()))
                drawText(l, topLeft = Offset(w - l.size.width - 10.dp.toPx(), h - l.size.height - 8.dp.toPx() - iB - lift))
            }
            // a tapped point: a ring and its reading in a tooltip at the top
            val si = sel.intValue
            if (si in 0 until n && readout != null) {
                val o = Offset(hits.xs[si], hits.ys[si])
                drawCircle(c.text, 9.dp.toPx(), o, style = Stroke(2.dp.toPx()))
                readout(idx[si])?.let { txt ->
                    val l = tm.measure(txt, tip, constraints = androidx.compose.ui.unit.Constraints(maxWidth = (w - 40.dp.toPx()).roundToInt().coerceAtLeast(1)))
                    val bw = l.size.width + 24.dp.toPx()
                    val tx = (o.x - bw / 2f).coerceIn(8.dp.toPx(), w - bw - 8.dp.toPx())
                    val ty = if (o.y > l.size.height + 40.dp.toPx() + iT) o.y - l.size.height - 30.dp.toPx() else o.y + 16.dp.toPx()
                    drawRoundRect(c.surface, Offset(tx, ty), Size(bw, l.size.height + 16.dp.toPx()), CornerRadius(8.dp.toPx()))
                    drawText(l, topLeft = Offset(tx + 12.dp.toPx(), ty + 8.dp.toPx()))
                }
            }
        }
    }
}

/** Grid lines every [cell] pixels, anchored to the world so they move with the map. */
private fun DrawScope.drawGrid(col: Color, cell: Float, left: Double, top: Double, w: Float, h: Float) {
    if (cell < 12f) return
    var gx = -(left.mod(cell.toDouble())).toFloat()
    while (gx < w) { drawLine(col, Offset(gx, 0f), Offset(gx, h), 1.dp.toPx()); gx += cell }
    var gy = -(top.mod(cell.toDouble())).toFloat()
    while (gy < h) { drawLine(col, Offset(0f, gy), Offset(w, gy), 1.dp.toPx()); gy += cell }
}

/** A word on the map on a soft surface, kept inside the map's width. */
private fun DrawScope.bubble(l: TextLayoutResult, at: Offset, bg: Color, w: Float) {
    val p = 4.dp.toPx()
    val x = at.x.coerceAtMost(w - l.size.width - 2 * p).coerceAtLeast(p)
    drawRoundRect(bg.copy(alpha = 0.9f), Offset(x - p, at.y - 2.dp.toPx()), Size(l.size.width + 2 * p, l.size.height + 4.dp.toPx()), CornerRadius(6.dp.toPx()))
    drawText(l, topLeft = Offset(x, at.y))
}

private fun DrawScope.drawIconAt(icon: VectorPainter, centre: Offset, s: Float, tint: Color) {
    translate(centre.x - s / 2f, centre.y - s / 2f) {
        with(icon) { draw(Size(s, s), colorFilter = ColorFilter.tint(tint)) }
    }
}

/** The map's key: a short line in each ink (dashed where the route is dashed) and its word; wraps at large text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClearMapLegend(inks: Collection<RouteInk>, extra: List<Pair<String, Boolean>> = emptyList()) {
    val c = air
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (ink in inks) Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(22.dp, 10.dp)) {
                drawLine(ink.color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 4.dp.toPx(),
                    cap = if (ink.dashed) StrokeCap.Butt else StrokeCap.Round,
                    pathEffect = if (ink.dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx())) else null)
            }
            Spacer(Modifier.width(6.dp))
            T(ink.word, AirType.secondary, color = c.text2)
        }
        // the start ring and the end dot (and you now while recording)
        for ((word, filled) in extra) Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(14.dp)) {
                if (filled) drawCircle(c.text, 6.dp.toPx()) else drawCircle(c.text, 5.dp.toPx(), style = Stroke(2.dp.toPx()))
            }
            Spacer(Modifier.width(6.dp))
            T(word, AirType.secondary, color = c.text2)
        }
    }
}

/** The ink key of each point of a day's trail: its leg's way of moving, -1 between legs (not drawn). */
internal fun routeLegKeys(n: Int, legs: List<Leg>): (Int) -> Int {
    val k = IntArray(n) { -1 }
    for (l in legs) for (i in l.from..l.to.coerceAtMost(n - 1)) k[i] = l.mode.ordinal
    return { i -> k.getOrElse(i) { -1 } }
}
