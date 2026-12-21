package app.small.airlive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.rounded.Close
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.Icons
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 4.2 Show, fork B: G3 body figure, G9 sleep field, G10 30-day ridges, G11 steps skyline, G25 year rings, G26 body
 * weather. CLEAR language (PRO LOOK): flat CLEAR tokens in both themes (read in composition, handed to the draw
 * blocks), Inter, no gradient or shadow, nothing loops by itself; the one glow is G3's, as its idea asks (5.2 G-b).
 * Each stage draws in once on open (600 ms at most) and then moves only with the band's beats, a drag or a replay the
 * user starts; with Motion in Show off it is the still frame with the final values. The numbers come from ShowViz.kt
 * and are listed under "Driven by". Round 7 P-111: G26's sky is the one exception, in REDLINE's broadcast look as its
 * finding asks (a horizon gradient by the call, cloud and rain layers drifting slowly while on screen; still in Lite).
 */

// ---------------------------------------------------------------- shared stage bits

/** Stage words grow at most 1.2x with the phone's text size (the same words are in full size under "Driven by"). */
@Composable
private fun stageStyle(base: TextStyle = AirType.label, color: Color = air.text): TextStyle {
    val k = min(1f, 1.2f / LocalDensity.current.fontScale)
    return base.copy(color = color, fontSize = base.fontSize * k, lineHeight = base.lineHeight * k)
}

/** Draws [text] with its left edge (align 0), middle (0.5) or right edge (1) at [at] (its top). */
private fun DrawScope.word(tm: TextMeasurer, text: String, style: TextStyle, at: Offset, align: Float = 0f): Rect {
    val l = tm.measure(text, style)
    val tl = Offset(at.x - l.size.width * align, at.y)
    drawText(l, topLeft = tl)
    return Rect(tl, Size(l.size.width.toFloat(), l.size.height.toFloat()))
}

/** The open draw-in (CLEAR 1.6: once per open, decelerate, [len] s, at most 0.6); 1 with Motion in Show off. */
private fun drawIn(env: ShowEnv, t: Float, len: Float = 0.6f): Float =
    if (!env.motion) 1f else Motion.decelerate.transform((t / len).coerceIn(0f, 1f))

private val dashes = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))

private fun monthShort(m: Int) = Month.of(m).getDisplayName(DateStyle.SHORT, Locale.UK).take(3)

// ================================================================ G3 body figure

@Composable
fun ShowHologram(s: UiState) {
    val nav = LocalNav.current
    val today = heartToday(s)
    val live = heartLive(s)
    val d = s.day
    val prior = s.insight?.year.orEmpty().filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(30)) && it.date !in DayTags.now } // 4.6 W2
    val input = HoloIn(
        liveBpm = if (live) s.bpm else null, liveZone = if (live) s.bpm?.let { s.zones?.zoneOf(it) } else null,
        rest = d?.restingHr, restUsual = Stats.norm(prior.mapNotNull { it.rest }),
        breath = d?.breathing, breathUsual = Stats.norm(prior.mapNotNull { it.breath }),
        steps = stepsToday(s), goal = stepGoal(s), sleepMin = d?.sleepMin, need = s.sleepNeed, skinDelta = d?.skinTempDeltaC, // round 6 C-146
    )
    val parts = remember(input) { Hologram.parts(input) }
    val info = InfoText(
        what = "A figure of you, each part tinted by one reading: head = last night's sleep, heart = heart rate, lungs = breathing, skin = skin temperature, legs = steps today.",
        how = "The tint has four steps, stronger = more: sleep and steps against your need and goal; resting heart rate and breathing against your usual (the middle half of your last 30 days); skin temperature by how much warmer than usual. A part outside its usual the way that needs a look is drawn in the Watch colour. Each part glows as strongly as its tint (four steps too); a part with no reading has no glow. While the band is live the heart takes its zone's colour and its glow swells with each beat. " +
            parts.joinToString("; ") { "${it.title}: ${it.value ?: "no reading"}" } + ".",
        from = "Your band (live over Bluetooth, and its synced night and day). Tints worked out by Air Live.",
        good = "A picture, not a measure: the numbers are under Driven by and on each part's own page.",
    )
    val missing = parts.count { it.level == null }
    ShowFrame(
        "hologram", info,
        driven = parts.map { Triple(it.title, "${it.word} · ${it.source}", it.value ?: "–") },
        notes = listOfNotNull(
            "Tap a part or its label to open its page.",
            if (missing > 0) "A part drawn as a dashed outline has no reading yet; it fills once the band syncs it." else null,
        ),
        stageLabel = "Body figure. " + parts.joinToString(". ") { "${it.title}: ${it.value ?: "no reading"}, ${it.word}" } + ".",
    ) { env -> HoloStage(parts, env, live, input.liveZone) { nav.open(it) } }
}

/** The figure in a unit box (x 0..1 across, y 0..1 down); [half] is the left half of the body outline. */
/**
 * P-15 (critic round 1): a proportioned standing figure, about 7.5 heads tall, arms at the sides, drawn as one smooth
 * outline (each point a control point of a rounded curve); the organs inside are plain shapes. Units: x across the
 * figure's box (half the height wide), y down its height. [half] runs down the left side from the neck to the crotch.
 */
private object Figure {
    val half = listOf(
        Offset(0.462f, 0.128f), Offset(0.455f, 0.150f), Offset(0.360f, 0.170f), Offset(0.300f, 0.190f), Offset(0.268f, 0.235f),
        Offset(0.258f, 0.300f), Offset(0.248f, 0.390f), Offset(0.240f, 0.470f), Offset(0.232f, 0.530f), Offset(0.240f, 0.565f),
        Offset(0.262f, 0.560f), Offset(0.272f, 0.500f), Offset(0.285f, 0.400f), Offset(0.318f, 0.300f), Offset(0.338f, 0.255f),
        Offset(0.345f, 0.310f), Offset(0.362f, 0.400f), Offset(0.345f, 0.470f), Offset(0.342f, 0.540f), Offset(0.355f, 0.640f),
        Offset(0.378f, 0.740f), Offset(0.372f, 0.830f), Offset(0.398f, 0.930f), Offset(0.372f, 0.968f), Offset(0.452f, 0.972f),
        Offset(0.448f, 0.930f), Offset(0.458f, 0.830f), Offset(0.462f, 0.740f), Offset(0.482f, 0.610f), Offset(0.500f, 0.545f),
    )
    /** The whole outline: [half], then its mirror back up the right side. */
    val loop: List<Offset> = half + half.reversed().map { Offset(1f - it.x, it.y) }
    /** One leg, from the outer hip down and back up the inside (its mirror is the other leg). */
    val leg = listOf(
        Offset(0.343f, 0.505f), Offset(0.342f, 0.540f), Offset(0.355f, 0.640f), Offset(0.378f, 0.740f), Offset(0.372f, 0.830f),
        Offset(0.398f, 0.930f), Offset(0.372f, 0.968f), Offset(0.452f, 0.972f), Offset(0.448f, 0.930f), Offset(0.458f, 0.830f),
        Offset(0.462f, 0.740f), Offset(0.482f, 0.610f), Offset(0.500f, 0.545f), Offset(0.500f, 0.505f),
    )
    val HEAD = Rect(0.405f, 0.0f, 0.595f, 0.128f)
    val LUNGS = Rect(0.375f, 0.195f, 0.625f, 0.345f)
    val HEART_C = Offset(0.528f, 0.300f)
    val LEGS = Rect(0.34f, 0.505f, 0.66f, 1f)
    val BODY = Rect(0.22f, 0.15f, 0.78f, 0.505f)
}

/** A closed rounded outline through the control points [u] (figure units), mapped by [fx] / [fy]: midpoint quadratics. */
private fun Path.smoothLoop(u: List<Offset>, fx: (Float) -> Float, fy: (Float) -> Float, mirror: Boolean = false) {
    val n = u.size
    fun px(i: Int) = fx(if (mirror) 1f - u[i].x else u[i].x)
    fun py(i: Int) = fy(u[i].y)
    moveTo((px(n - 1) + px(0)) / 2f, (py(n - 1) + py(0)) / 2f)
    for (i in 0 until n) {
        val j = (i + 1) % n
        quadraticTo(px(i), py(i), (px(i) + px(j)) / 2f, (py(i) + py(j)) / 2f)
    }
    close()
}

/** The four tint steps (alpha of the reading's colour over the stage). */
private val TINT = floatArrayOf(0.16f, 0.32f, 0.5f, 0.72f)

private val LUNG_X = floatArrayOf(0.44f, 0.56f)

/** Where the figure stands on a stage of [sw] x [sh] px: [h] tall from [top], [w] wide from [left] (figure units -> px). */
private class HoloGeo(sw: Float, sh: Float) {
    val h = sh * 0.86f
    val top = sh * 0.07f
    val w = h * 0.5f
    val left = sw / 2 - w / 2
    fun x(u: Float) = left + u * w
    fun y(v: Float) = top + v * h

    fun outline(p: Path) = p.apply { reset(); smoothLoop(Figure.loop, ::x, ::y) }
    fun head(p: Path) = p.apply { reset(); addOval(Rect(x(Figure.HEAD.left), y(Figure.HEAD.top), x(Figure.HEAD.right), y(Figure.HEAD.bottom))) }
    /** Two upright ovals under the collarbones, the left one a little narrower (the heart sits beside it). */
    fun lungs(p: Path) = p.apply {
        reset()
        for ((i, cx) in LUNG_X.withIndex()) {
            val half = w * (if (i == 0) 0.058f else 0.052f)
            addOval(Rect(x(cx) - half, y(0.205f), x(cx) + half, y(0.335f)))
        }
    }
    /** The outline's own legs, so their tint fills them exactly. */
    fun legs(p: Path) = p.apply { reset(); smoothLoop(Figure.leg, ::x, ::y); smoothLoop(Figure.leg, ::x, ::y, mirror = true) }
    val heartC get() = Offset(x(Figure.HEART_C.x), y(Figure.HEART_C.y))
    fun heartR(pulse: Float) = w * 0.042f * pulse
    fun heart(p: Path, pulse: Float) = p.apply {
        reset()
        val c = heartC; val s = heartR(pulse)
        addOval(Rect(c.x - s, c.y - s * 1.15f, c.x + s, c.y + s * 1.15f))
    }
}

/**
 * 5.2 G-b, G3 "a glowing figure": a soft halo round [path] in [col], [strength] 0..1 (Hologram.glow): eight strokes along
 * its edge, widest and faintest outside, so the light falls off away from the part. [lw] = the outline width.
 */
private fun DrawScope.glowPath(path: Path, col: Color, strength: Float, lw: Float) {
    if (strength <= 0f) return
    for (n in 0 until Hologram.GLOW_RINGS) drawPath(path, col.copy(alpha = Hologram.GLOW_ALPHA * strength), style = Stroke(lw * (2f + 3f * n)))
}

@Composable
private fun BoxScope.HoloStage(parts: List<HoloPart>, env: ShowEnv, live: Boolean, zone: Int?, open: (String) -> Unit) {
    val tm = rememberTextMeasurer(64)
    val small = stageStyle(AirType.secondary, air.text2)
    val strong = stageStyle(AirType.label, air.text)
    val c = air
    val beats = LocalBeats.current
    // C-35: the band's beats are read on the page clock (seconds since Band.clockStartNanos, set when this stage opens),
    // never the absolute System.nanoTime() (that put every beat hours in the past, so the heart never pulsed)
    val real = beats === Band.feed
    val inspect = androidx.compose.ui.platform.LocalInspectionMode.current
    val t0 = remember { System.nanoTime() }
    DisposableEffect(real) { if (real && !inspect) Band.clockStartNanos = t0; onDispose {} }
    // tap areas, filled while drawing (labels first, then the parts, the body outline last), read on tap
    val hits = remember { ArrayList<Pair<Rect, HoloId>>() }
    val byId = parts.associateBy { it.id }
    // C-23: the figure's five Paths are kept and refilled each frame (no new Path per frame)
    val pp = remember { Array(5) { Path() } }
    fun glowCol(p: HoloPart) = if (p.watch) c.watch else c.series
    // the live heart: the zone's own colour, solid (below zone 1 = the live colour)
    val liveCol = zone?.takeIf { it in 1..5 }?.let { c.z[it - 1] } ?: c.live
    Canvas(
        Modifier.fillMaxSize().pointerInput(parts) {
            detectTapGestures { p -> hits.firstOrNull { it.first.contains(p) }?.let { (_, id) -> byId[id]?.let { open(it.route) } } }
        }.drawWithCache {
            // G3 glow (5.2 G-b): the lit parts' halos drawn once per size and readings into a half-size layer (soft by
            // its own scaling), then laid behind the figure each frame at the draw-in's strength; the live heart's halo
            // follows its beats, so it is drawn with the heart below
            val g = HoloGeo(size.width, size.height)
            val bw = max(1, (size.width / 2).toInt()); val bh = max(1, (size.height / 2).toInt())
            val layer = ImageBitmap(bw, bh)
            val lw = 1.5f * density
            val shapes = listOf(
                HoloId.SKIN to g.outline(Path()), HoloId.HEAD to g.head(Path()), HoloId.LUNGS to g.lungs(Path()), HoloId.LEGS to g.legs(Path()),
            ) + (if (live) emptyList() else listOf(HoloId.HEART to g.heart(Path(), 1f)))
            val fw = size.width; val fh = size.height
            CanvasDrawScope().draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(layer), Size(bw.toFloat(), bh.toFloat())) {
                withTransform({ scale(bw / fw, bh / fh, pivot = Offset.Zero) }) {
                    for ((id, path) in shapes) {
                        val p = byId[id] ?: continue
                        glowPath(path, glowCol(p), Hologram.glow(p.level), lw)
                    }
                }
            }
            onDrawBehind {
                drawImage(layer, dstSize = IntSize(size.width.toInt(), size.height.toInt()), alpha = drawIn(env, env.time()), filterQuality = FilterQuality.Low)
            }
        },
    ) {
        val t = env.time()
        val k = drawIn(env, t)
        val dp = density
        val g = HoloGeo(size.width, size.height)
        fun x(u: Float) = g.x(u)
        fun y(v: Float) = g.y(v)
        val lw = 1.5f * dp
        fun tint(p: HoloPart): Color = (if (p.watch) c.watch else c.series).copy(alpha = TINT[Hologram.step(p.level!!)] * k)
        fun part(path: Path, p: HoloPart?, base: Boolean = false) {
            if (p?.level == null) { drawPath(path, c.outline, style = Stroke(lw, pathEffect = dashes)); return }
            if (!base) drawPath(path, c.surface) // a part reads its own tint, not the skin's under it
            drawPath(path, tint(p))
            drawPath(path, (if (p.watch) c.watch else c.text2).copy(alpha = k), style = Stroke(lw))
        }
        drawLine(c.divider, Offset(x(0.05f), y(0.975f)), Offset(x(0.95f), y(0.975f)), strokeWidth = 1f * dp)
        // skin: the body outline, one smooth curve
        part(g.outline(pp[0]), byId[HoloId.SKIN], base = true)
        part(g.head(pp[1]), byId[HoloId.HEAD])
        part(g.lungs(pp[2]), byId[HoloId.LUNGS])
        part(g.legs(pp[3]), byId[HoloId.LEGS])
        // heart: a plain rounded shape left of centre, one pulse per real band beat (only while live and Motion in Show is on)
        val pulse = if (env.motion && live) pulseScale(beats, if (real && !inspect) Band.pageSeconds() else t) else 1f
        val hc = g.heartC
        val hs = g.heartR(pulse)
        val heartP = g.heart(pp[4], pulse)
        val hp = byId[HoloId.HEART]
        if (hp?.level != null && live) {
            // its halo swells with each beat (G3 glow): rings of the zone colour, faint and wide outside
            val lift = Hologram.heartGlow(pulse)
            for (n in 0 until Hologram.GLOW_RINGS) drawCircle(liveCol.copy(alpha = Hologram.GLOW_ALPHA * 1.3f * lift * k), hs * (1.25f + 0.32f * n), hc)
            drawPath(heartP, c.surface)
            drawPath(heartP, liveCol.copy(alpha = k))
        } else part(heartP, hp)

        // the labels: short name + value, joined to their part by a thin line
        hits.clear()
        fun area(r: Rect) = Rect(x(r.left), y(r.top), x(r.right), y(r.bottom))
        val partAreas = listOf(
            Rect(hc.x - hs * 2f, hc.y - hs * 2f, hc.x + hs * 2f, hc.y + hs * 2f) to HoloId.HEART,
            area(Figure.HEAD) to HoloId.HEAD, area(Figure.LUNGS) to HoloId.LUNGS, area(Figure.LEGS) to HoloId.LEGS, area(Figure.BODY) to HoloId.SKIN,
        )
        val pad = 12f * dp
        val tags = listOf(
            Triple(HoloId.HEAD, "Sleep", Offset(x(0.592f), y(0.07f)) to true),
            Triple(HoloId.HEART, "Heart", Offset(hc.x - hs * 1.4f, hc.y) to false),
            Triple(HoloId.LUNGS, "Breathing", Offset(x(0.608f), y(0.26f)) to true),
            Triple(HoloId.SKIN, "Skin", Offset(x(0.262f), y(0.44f)) to false),
            Triple(HoloId.LEGS, "Steps", Offset(x(0.622f), y(0.78f)) to true),
        )
        for ((id, name, anchor) in tags) {
            val p = byId[id] ?: continue
            val (a, right) = anchor
            val ax = if (right) size.width - pad else pad
            val al = if (right) 1f else 0f
            val r1 = word(tm, name, small, Offset(ax, a.y - 18f * dp), al)
            val r2 = word(tm, p.value ?: "No reading", strong, Offset(ax, r1.bottom), al)
            val box = Rect(min(r1.left, r2.left), r1.top, max(r1.right, r2.right), r2.bottom)
            val ex = if (right) box.left - 6 * dp else box.right + 6 * dp
            drawLine(c.outline, Offset(ex, box.center.y), a, strokeWidth = 1f * dp)
            drawCircle(if (p.level == null) c.outline else c.text2, 2.5f * dp, a)
            hits += box.inflate(6 * dp) to id
        }
        hits += partAreas
    }
}

// ================================================================ G9 sleep field (sleep-stage dots)

@Composable
fun ShowNightSky(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val today = heartToday(s)
    val zone = ZoneId.systemDefault()
    val nights = remember(s.insight?.year, s.day?.sleeps, today) {
        val fromDays = s.insight?.year.orEmpty().filter { !it.date.isAfter(today) && it.date.isAfter(today.minusDays(30)) }
            .mapNotNull { r -> r.night?.let { n -> NightIn(r.date, n.asleep, n.deep, n.light, n.rem, n.awake) } }
        fromDays.ifEmpty {
            s.day?.sleeps.orEmpty().map { n -> NightIn(n.end.atZone(zone).toLocalDate(), n.asleep, n.deep, n.light, n.rem, n.awake) }
                .filter { !it.date.isAfter(today) }.groupBy { it.date }.map { (_, v) -> v.maxBy { it.asleep } }
        }
    }
    val sky = remember(nights) { NightSky.galaxy(nights) }
    var pick by remember { mutableStateOf<Int?>(null) }
    val newest = sky.firstOrNull()?.night
    val deepest = nights.filter { it.deep != null }.maxByOrNull { it.deep!! }
    val unstaged = nights.any { !it.staged }
    val info = InfoText(
        what = "Each night your band shared is a cluster of dots, one colour per sleep stage; up to 30 nights make the field.",
        how = "Dots: one for every 6 minutes of deep sleep (near the middle of its night), every 15 of light sleep, every 10 of REM (the widest); awake time adds none. A night shared without stages gets a grey dot for every 15 minutes asleep. A night has at most 16 deep, 18 light and 14 REM dots (24 grey), so past about 1 h 36 m deep, 4 h 30 m light or 2 h 20 m REM (6 h asleep without stages) more sleep adds no dots; lines join its deep-sleep dots. The newest night sits in the middle and is drawn largest; older nights spiral outwards." +
            (newest?.let { " Newest night: ${Fmt.dur(it.asleep)} asleep" + (it.deep?.let { d -> ", ${Fmt.dur(d)} deep" } ?: "") + "." } ?: ""),
        from = "Your band's sleep stages, through Health Connect. Dot counts worked out by Air Live.",
        good = "Where a dot sits inside its night means nothing; the same night always draws the same.",
    )
    ShowFrame(
        "sky", info,
        driven = listOfNotNull(
            Triple("Nights shown", "your band, last 30 nights", "${nights.size}"),
            newest?.let { Triple("Newest night", heartDate(it.date) + (it.deep?.let { d -> " · ${Fmt.dur(d)} deep" } ?: " · no stages"), Fmt.dur(it.asleep)) },
            deepest?.let { Triple("Most deep sleep, 30 nights", heartDate(it.date), Fmt.dur(it.deep!!)) },
        ),
        notes = listOf("Drag the field to move it; tap a night for its stages."),
        stageLabel = if (sky.isEmpty()) "Sleep field: no nights synced yet." else "Sleep field of ${sky.size} nights, the newest in the middle.",
        controls = {
            if (sky.isNotEmpty()) Legend(listOfNotNull(air.deep to "Deep", air.core to "Light", air.rem to "REM", if (unstaged) air.text2 to "No stages" else null))
            val c = pick?.let { sky.getOrNull(it) }?.night
            if (c != null) Section(heartDate(c.date)) {
                ValueRows(listOfNotNull(
                    Triple("Asleep", null, Fmt.dur(c.asleep)),
                    c.deep?.let { Triple("Deep", null, Fmt.dur(it)) },
                    c.light?.let { Triple("Light", null, Fmt.dur(it)) },
                    c.rem?.let { Triple("REM", null, Fmt.dur(it)) },
                    c.awake?.let { Triple("Awake", null, Fmt.dur(it)) },
                ).let { if (c.staged) it else it + Triple("Stages", null, "Not shared") })
                Spacer(Modifier.height(8.dp))
                TonalButton("Open this night") {
                    if (c.date != today) a.hist(HistCmd.ViewDay(c.date))
                    nav.open("night")
                }
            }
        },
    ) { env -> SkyStage(sky, env, pick) { pick = it } }
}

@Composable
private fun BoxScope.SkyStage(sky: List<Constellation>, env: ShowEnv, pick: Int?, onPick: (Int?) -> Unit) {
    val tm = rememberTextMeasurer(32)
    val small = stageStyle(AirType.secondary, air.text2)
    val strong = stageStyle(AirType.bodyStrong, air.text)
    val c = air
    val stageCol = listOf(c.text2, c.rem, c.core, c.deep) // by Star.stage: unstaged, REM, light, deep
    val centres = remember(sky) { FloatArray(sky.size * 3) }
    val pan = remember { mutableStateOf(Offset.Zero) }
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(sky) {
                detectDragGestures { ch, drag ->
                    ch.consume()
                    val lim = size.width * 0.45f
                    pan.value = Offset((pan.value.x + drag.x).coerceIn(-lim, lim), (pan.value.y + drag.y).coerceIn(-lim, lim))
                }
            }
            .pointerInput(sky) {
                detectTapGestures { p ->
                    var best: Int? = null; var bd = Float.MAX_VALUE
                    for (i in sky.indices) {
                        val r = centres[i * 3 + 2]
                        if (r <= 0f) continue
                        val d = hypot(p.x - centres[i * 3], p.y - centres[i * 3 + 1])
                        if (d < max(r * 1.1f, 28f * density) && d < bd) { bd = d; best = i }
                    }
                    onPick(best)
                }
            },
    ) {
        val t = env.time()
        val dp = density
        if (sky.isEmpty()) {
            word(tm, "No nights synced yet", strong, Offset(size.width / 2, size.height / 2 - 24 * dp), 0.5f)
            word(tm, "Each night appears once your band shares its sleep.", small, Offset(size.width / 2, size.height / 2 + 4 * dp), 0.5f)
            return@Canvas
        }
        val R = min(size.width, size.height) / 2
        val cx0 = size.width / 2 + pan.value.x
        val cy0 = size.height / 2 + pan.value.y
        centres.fill(0f)
        var newestLabel: Offset? = null
        var pickLabel: Pair<Offset, String>? = null
        for (i in sky.indices.reversed()) {
            val cst = sky[i]
            // the open draw-in: newest first, each night fades in over 150 ms, all in by 600 ms
            val appear = if (env.motion) ((t - NightSky.appearAt(i, sky.size)) / NightSky.APPEAR).coerceIn(0f, 1f) else 1f
            if (appear <= 0f) continue
            val px = cx0 + cst.cx * R * 0.92f
            val py = cy0 + cst.cy * R * 0.92f
            val k = cst.size * R * sqrt((cst.night.asleep / 480f).coerceIn(0.45f, 1.3f))
            centres[i * 3] = px; centres[i * 3 + 1] = py; centres[i * 3 + 2] = k
            fun sp(st: Star) = Offset(px + st.x * k, py + st.y * k)
            for ((p, q) in cst.links) drawLine(c.grid.copy(alpha = appear), sp(cst.stars[p]), sp(cst.stars[q]), strokeWidth = 1f * dp)
            val big = (cst.size / 0.17f).coerceIn(0.75f, 2f)
            for (st in cst.stars) {
                val rr = when (st.stage) { 3 -> 2.6f; 2 -> 2.1f; 1 -> 1.7f; else -> 1.9f } * dp * big
                drawCircle(stageCol[st.stage].copy(alpha = appear), rr, sp(st))
            }
            if (i == pick) drawCircle(c.text, k * 1.12f + 6 * dp, Offset(px, py), style = Stroke(1.5f * dp))
            if (i == 0) newestLabel = Offset(px, py + k * 1.12f + 8 * dp)
            if (i == pick && i != 0) pickLabel = Offset(px, py + k * 1.12f + 10 * dp) to Fmt.dayMonth(cst.night.date)
        }
        // the words last, so no dot covers them
        newestLabel?.let { word(tm, "Newest night", small, it, 0.5f) }
        pickLabel?.let { (o, s) -> word(tm, s, strong, o, 0.5f) }
    }
}

// ================================================================ G10 30 days as ridges

@Composable
fun ShowLandscape(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val today = heartToday(s)
    val src = LocalHeartDays.current
    val avgOf = remember(s.insight?.year) { s.insight?.year.orEmpty().associate { it.date to it.hrAvg } }
    fun build(): List<Ridge> = (29 downTo 0).map { k ->
        val d = today.minusDays(k.toLong())
        val hd = if (d == today && s.heartToday?.date == d) s.heartToday else src?.day(d)
        // the whole day's width (5.2 V10: the day you lived, from the day's end to the next; midnight to midnight with midnight
        // set); minutes after upTo count as no reading
        Landscape.ridge(d, hd?.bpm?.let { b -> if (hd.upTo < b.size) b.copyOf().also { java.util.Arrays.fill(it, hd.upTo.coerceAtLeast(0), it.size, 0) } else b }, avgOf[d])
    }
    val inline = src == null || src.inline
    val ridges by produceState(if (inline) build() else null, today, src, avgOf, (s.heartToday?.upTo ?: 0) / 30) {
        value = if (inline) build() else withContext(Dispatchers.Default) { build() }
    }
    var pick by remember { mutableStateOf<Int?>(null) }
    // 5.2 G-c, G10: Fly over turns the stage into a camera flight over the same ridges (renders pin the camera: LocalFlyAt)
    val flyAt = LocalFlyAt.current
    var fly by remember { mutableStateOf(flyAt != null) }
    val flight = remember { Flight(flyAt) }
    val list = ridges
    val held = list?.count { it.kind == RidgeKind.MINUTES } ?: 0
    val summary = list?.count { it.kind == RidgeKind.SUMMARY } ?: 0
    val span = list?.let { Landscape.span(it) }
    val info = InfoText(
        what = "Your last 30 days as a range of ridges: each day one ridge, shaped by its heart rate from ${DayClock.spanWords()}.",
        how = "Each ridge is the day's heart rate in 48 half hours (the mean of the minutes with a reading; a half hour needs 5). Height runs from ${span?.first ?: "–"} to ${span?.second ?: "–"} bpm, the same for every ridge. A day kept only as a summary is a low dashed hill at its average; a day with nothing is a flat dashed line. " +
            "This range: $held days minute by minute, $summary as a summary.",
        from = "Your band's heart rate minute by minute (kept on this phone), else the day's average. Ridges drawn by Air Live.",
        good = "Older days sit further back. Tap a ridge to open that day. Fly over: a camera flies over the ridges from behind the oldest day to just in front of today in " +
            "${FlyOver.SECONDS.toInt()} s, the same ridges in perspective, the day ahead named at the top; drag to fly back or forward.",
    )
    val todayR = list?.lastOrNull()
    ShowFrame(
        "landscape", info,
        driven = listOfNotNull(
            Triple("Days drawn", "your band, last 30 days", "$held of 30"),
            if (summary > 0) Triple("Days kept as a summary", "a low dashed hill at the day's average", "$summary") else null,
            span?.let { Triple("Height", "the same scale for every ridge", "${it.first}–${it.second} bpm") },
            todayR?.avg?.let { Triple("Today so far", "average · " + (todayR.lo?.let { lo -> "${lo}–${todayR.hi} bpm" } ?: "summary"), Fmt.bpm(it)) },
        ),
        notes = listOf(if (fly) "Drag sideways to fly back or forward; tap a ridge for its day." else "Drag sideways to bring older days to the front; tap a ridge for its day."),
        stageLabel = if (list == null) "Ridges, loading." else "30 days as ridges: $held days drawn from your heart rate.",
        controls = {
            val r = pick?.let { list?.getOrNull(it) }
            if (r != null) Section(heartDate(r.date)) {
                ValueRows(when (r.kind) {
                    RidgeKind.MINUTES -> listOf(Triple("Average", "minutes with a reading", Fmt.bpm(r.avg!!)), Triple("Lowest – highest", null, "${r.lo}–${r.hi} bpm"))
                    RidgeKind.SUMMARY -> listOf(Triple("Average", "only the day's summary is kept", Fmt.bpm(r.avg!!)))
                    RidgeKind.NONE -> listOf(Triple("Heart rate", "nothing kept for this day", "–"))
                })
                Spacer(Modifier.height(8.dp))
                TonalButton("Open this day") {
                    if (r.date != today) a.hist(HistCmd.ViewDay(r.date))
                    nav.open("live")
                }
            }
        },
    ) { env ->
        if (fly) FlyStage(list, span, env, pick, today, flight) { pick = it } else LandStage(list, span, env, pick, today) { pick = it }
        // the stage's own button: Fly over (top left, over the far ridges' empty sky) / back to the ridges (top right)
        if (fly) Box(
            Modifier.align(Alignment.TopEnd).padding(8.dp).size(48.dp).clip(CircleShape).background(air.accentC)
                .clickable(role = Role.Button) { fly = false; pick = null },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Close, "Back to the ridges", Modifier.size(24.dp), tint = air.onAccentC) }
        else Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
            TonalButton("Fly over", Icons.Rounded.PlayArrow) { flight.restart(); fly = true; pick = null }
        }
    }
}

/** Renders: the flight's camera pinned at this day (0 = the oldest ridge), the stage already flying. */
internal val LocalFlyAt = staticCompositionLocalOf<Float?> { null }

/**
 * G10 flight state: the dragged camera ([cam]), when the flight started on the Show clock ([t0], -1 = at the next frame)
 * and whether a drag took over ([manual]: the camera then stays where the finger left it). Still (Motion in Show off):
 * the camera waits at the start until dragged.
 */
private class Flight(start: Float?) {
    val cam = mutableFloatStateOf(start ?: FlyOver.START)
    var manual = start != null
    private var t0 = -1f
    private var last = start ?: FlyOver.START

    fun restart() { manual = false; t0 = -1f; last = FlyOver.START; cam.floatValue = FlyOver.START }

    /** A drag takes over from the flight where it is now. */
    fun hold() { if (!manual) { cam.floatValue = last; manual = true } }

    fun camAt(env: ShowEnv, t: Float, n: Int): Float {
        if (manual || !env.motion) return FlyOver.clamp(cam.floatValue, n).also { last = it }
        if (t0 < 0f) t0 = t
        last = FlyOver.camAt(t - t0, n)
        return last
    }
}

/**
 * G10 flying (5.2 G-c): the 30 ridges in perspective (FlyOver), drawn back to front so a ridge hides the ones behind it,
 * over hour lines running into the distance; far ridges fade into the haze. The HUD (top left) names the day ahead with
 * its average. A drag scrubs the camera, a tap picks the ridge under the finger (the day sheet below the stage).
 */
@Composable
private fun BoxScope.FlyStage(ridges: List<Ridge>?, span: Pair<Int, Int>?, env: ShowEnv, pick: Int?, today: LocalDate, flight: Flight, onPick: (Int?) -> Unit) {
    val tm = rememberTextMeasurer(48)
    val small = stageStyle(AirType.secondary, air.text2)
    val strong = stageStyle(AirType.label, air.text)
    val c = air
    val rl = LookNow.redline
    val n = ridges?.size ?: 0
    val bases = remember(ridges) { FloatArray(n) { -1000f } }
    val tops = remember(ridges) { FloatArray(n) { -1000f } }
    val pp = remember { Array(4) { Path() } } // C-23: the fill, the line, the HUD plate and its bar, refilled per frame
    val pt = remember { FloatArray(2) }
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(ridges) {
                detectHorizontalDragGestures(onDragStart = { flight.hold() }) { ch, dx ->
                    ch.consume()
                    flight.cam.floatValue = FlyOver.clamp(flight.cam.floatValue - dx / (28f * density), n)
                }
            }
            .pointerInput(ridges) {
                detectTapGestures { p ->
                    // the nearest ridge whose body (top to base) holds the finger; else nothing
                    var best: Int? = null
                    for (i in 0 until n) if (bases[i] > -999f && p.y in (tops[i] - 12f * density)..(bases[i] + 12f * density)) { best = i; break }
                    onPick(best)
                }
            },
    ) {
        val dp = density
        if (ridges == null || span == null || n == 0) {
            word(tm, "Loading 30 days…", small, Offset(size.width / 2, size.height / 2), 0.5f)
            return@Canvas
        }
        val t = env.time()
        val k = drawIn(env, t)
        val cam = flight.camAt(env, t, n)
        val w = size.width; val h = size.height
        val (lo, hi) = span
        bases.fill(-1000f); tops.fill(-1000f)
        // the floor: the hour lines (the day's start, 6, 12 and 18 hours on, its end: midnight, 06, 12, 18, midnight with
        // midnight set; 04:00, 10:00, 16:00, 22:00, 04:00 with 04:00) from just ahead of the camera to past today
        val nearDay = cam + (FlyOver.NEAR + 0.01f) / FlyOver.DZ
        for (q in 0..4) {
            val x = -FlyOver.HALF_W + 2f * FlyOver.HALF_W * q / 4f
            if (!FlyOver.project(x, 0f, nearDay, cam, w, h, pt)) continue
            val a = Offset(pt[0], pt[1])
            if (!FlyOver.project(x, 0f, n + 2f, cam, w, h, pt)) continue
            drawLine(c.grid.copy(alpha = k), a, Offset(pt[0], pt[1]), strokeWidth = 1f * dp)
        }
        val fill = pp[0]; val line = pp[1]; val plate = pp[2]
        val bins = Landscape.BINS
        for (i in n - 1 downTo 0) { // back to front
            val day = i.toFloat()
            val a = FlyOver.fade(day, cam) * k
            if (a <= 0f) continue
            val r = ridges[i]
            if (!FlyOver.project(-FlyOver.HALF_W, 0f, day, cam, w, h, pt)) continue
            val x0 = pt[0]; val base = pt[1]
            FlyOver.project(FlyOver.HALF_W, 0f, day, cam, w, h, pt)
            val x1 = pt[0]
            val d = (day - cam) * FlyOver.DZ
            val isToday = r.date == today
            val col = if (isToday) c.series else lerp(c.seriesPrev, c.series, (1.6f - d).coerceIn(0f, 1f))
            val sw = ((if (isToday) 3f else 2f) * (0.5f / d).coerceIn(0.6f, 1.6f)) * dp
            fill.reset(); line.reset()
            var top = base
            when (r.kind) {
                RidgeKind.MINUTES -> {
                    fill.moveTo(x0, base)
                    var pen = false
                    for (b in 0 until bins) {
                        val v = r.pts[b]
                        FlyOver.project(FlyOver.x(b), if (v.isNaN()) 0f else FlyOver.y(v, lo, hi), day, cam, w, h, pt)
                        fill.lineTo(pt[0], pt[1])
                        if (v.isNaN()) { pen = false; continue }
                        if (pen) line.lineTo(pt[0], pt[1]) else line.moveTo(pt[0], pt[1])
                        pen = true
                        if (pt[1] < top) top = pt[1]
                    }
                    fill.lineTo(x1, base); fill.close()
                    drawPath(fill, c.surface)
                    drawPath(fill, c.usualBand.copy(alpha = a))
                    drawPath(line, col.copy(alpha = a), style = Stroke(sw, cap = StrokeCap.Round))
                }
                RidgeKind.SUMMARY -> {
                    val peak = FlyOver.y(r.avg!!.toFloat(), lo, hi)
                    fill.moveTo(x0, base)
                    for (b in 0..24) {
                        val u = b / 24f
                        FlyOver.project(-FlyOver.HALF_W + 2f * FlyOver.HALF_W * u, peak * sin(u * PI.toFloat()).pow(2), day, cam, w, h, pt)
                        if (b == 0) line.moveTo(pt[0], pt[1]) else line.lineTo(pt[0], pt[1])
                        fill.lineTo(pt[0], pt[1])
                        if (pt[1] < top) top = pt[1]
                    }
                    fill.close()
                    drawPath(fill, c.surface)
                    drawPath(line, col.copy(alpha = a), style = Stroke(1.25f * dp, pathEffect = dashes))
                }
                RidgeKind.NONE -> drawLine(c.outline.copy(alpha = a), Offset(x0, base), Offset(x1, base), strokeWidth = 1f * dp, pathEffect = dashes)
            }
            bases[i] = base; tops[i] = min(top, base - 8f * dp)
            if (i == pick) drawLine(c.text.copy(alpha = k), Offset(x0, base + 3 * dp), Offset(x1, base + 3 * dp), strokeWidth = 1.5f * dp)
        }
        // the HUD: the day ahead, its average, how far through the 30 days (REDLINE: a slanted plate with a livery bar)
        val ahead = ridges[FlyOver.dayAhead(cam, n)]
        val title = if (ahead.date == today) "Today" else Fmt.date(ahead.date, today)
        val sub = when (ahead.kind) {
            RidgeKind.MINUTES -> "${ahead.avg} bpm average · ${ahead.lo}–${ahead.hi}"
            RidgeKind.SUMMARY -> "${ahead.avg} bpm average · summary only"
            RidgeKind.NONE -> "No heart rate kept"
        }
        val third = "Day ${FlyOver.dayAhead(cam, n) + 1} of $n · scale $lo–$hi bpm"
        val l1 = tm.measure(title, strong); val l2 = tm.measure(sub, small); val l3 = tm.measure(third, small)
        val pw = maxOf(l1.size.width, l2.size.width, l3.size.width) + (if (rl) 30f else 24f) * dp
        val ph = (l1.size.height + l2.size.height + l3.size.height) + 16f * dp
        val px = 12f * dp; val py = 12f * dp
        plate.reset()
        if (rl) {
            val o = min(ph * 0.25f, 10f * dp)
            plate.moveTo(px + o, py); plate.lineTo(px + pw, py); plate.lineTo(px + pw - o, py + ph); plate.lineTo(px, py + ph); plate.close()
            drawPath(plate, c.surface2.copy(alpha = 0.94f * k))
            val bar = pp[3].apply { reset(); moveTo(px + o, py); lineTo(px + o + 5f * dp, py); lineTo(px + 5f * dp, py + ph); lineTo(px, py + ph); close() }
            drawPath(bar, c.accent.copy(alpha = k))
        } else {
            plate.addRoundRect(RoundRect(Rect(px, py, px + pw, py + ph), 12f * dp, 12f * dp))
            drawPath(plate, c.surface2.copy(alpha = 0.94f * k))
        }
        val tx = px + (if (rl) 18f else 12f) * dp
        drawText(l1, topLeft = Offset(tx, py + 8f * dp), alpha = k)
        drawText(l2, topLeft = Offset(tx, py + 8f * dp + l1.size.height), alpha = k)
        drawText(l3, topLeft = Offset(tx, py + 8f * dp + l1.size.height + l2.size.height), alpha = k)
    }
}

@Composable
private fun BoxScope.LandStage(ridges: List<Ridge>?, span: Pair<Int, Int>?, env: ShowEnv, pick: Int?, today: LocalDate, onPick: (Int?) -> Unit) {
    val tm = rememberTextMeasurer(48)
    val small = stageStyle(AirType.secondary, air.text2)
    val strong = stageStyle(AirType.label, air.text)
    val c = air
    val bases = remember(ridges) { FloatArray(ridges?.size ?: 0) }
    val ridgeP = remember { Path() to Path() } // C-23: one fill and one line Path, refilled per ridge
    val shift = remember { mutableFloatStateOf(0f) }
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(ridges) {
                detectHorizontalDragGestures { ch, dx ->
                    ch.consume()
                    shift.floatValue = Landscape.clampShift(shift.floatValue + dx / (24f * density), ridges?.size ?: 0)
                }
            }
            .pointerInput(ridges) {
                detectTapGestures { p ->
                    var best: Int? = null; var bd = Float.MAX_VALUE
                    for (i in bases.indices) { val d = abs(p.y - (bases[i] - 14f * density)); if (d < bd) { bd = d; best = i } }
                    onPick(if (bd < 40f * density) best else null)
                }
            },
    ) {
        val t = env.time()
        val k = drawIn(env, t)
        val dp = density
        if (ridges == null || span == null) {
            word(tm, "Loading 30 days…", small, Offset(size.width / 2, size.height / 2), 0.5f)
            return@Canvas
        }
        val n = ridges.size
        val sh = shift.floatValue
        val (lo, hi) = span
        bases.fill(-1000f)
        val gutter = 60 * dp // the day labels sit in a gutter of their own, left of every ridge
        val x0 = gutter
        val w = size.width - gutter - 12 * dp
        val labels = ArrayList<Triple<Float, String, Boolean>>()
        for (i in 0 until n) {
            val r = ridges[i]
            val p = (i + sh) / (n - 1).toFloat() // 0 = furthest back, 1 = the front; past 1 = moved off the front
            if (p > 1.0001f) continue
            val base = size.height * (0.22f + 0.72f * p.pow(1.7f))
            val amp = size.height * (0.07f + 0.16f * p) * k
            bases[i] = base
            val near = p >= 0.5f
            val isToday = r.date == today
            fun yv(v: Float) = base - amp * ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
            val fill = ridgeP.first.apply { reset() }
            val line = ridgeP.second.apply { reset() }
            val bins = Landscape.BINS
            when (r.kind) {
                RidgeKind.MINUTES -> {
                    fill.moveTo(x0, base)
                    var pen = false
                    for (b in 0 until bins) {
                        val x = x0 + w * b / (bins - 1)
                        val v = r.pts[b]
                        if (v.isNaN()) { fill.lineTo(x, base); pen = false; continue }
                        val y = yv(v)
                        fill.lineTo(x, y)
                        if (pen) line.lineTo(x, y) else line.moveTo(x, y)
                        pen = true
                    }
                    fill.lineTo(x0 + w, base); fill.close()
                    // a ridge hides the ones behind it: the stage surface, then (front half) a flat usual-band tint
                    drawPath(fill, c.surface)
                    if (near) drawPath(fill, c.usualBand)
                    drawPath(line, if (near || isToday) c.series else c.seriesPrev, style = Stroke((if (isToday) 2.5f else if (near) 2f else 1.25f) * dp, cap = StrokeCap.Round))
                }
                RidgeKind.SUMMARY -> {
                    val topY = yv(r.avg!!.toFloat())
                    fill.moveTo(x0, base)
                    for (b in 0..24) {
                        val u = b / 24f
                        val y = base - (base - topY) * sin(u * PI.toFloat()).pow(2)
                        if (b == 0) line.moveTo(x0, y) else line.lineTo(x0 + w * u, y)
                        fill.lineTo(x0 + w * u, y)
                    }
                    fill.close()
                    drawPath(fill, c.surface)
                    drawPath(line, if (near) c.series else c.seriesPrev, style = Stroke(1.25f * dp, pathEffect = dashes))
                }
                RidgeKind.NONE -> {
                    drawRect(c.surface, Offset(x0, base - 2 * dp), Size(w, 4 * dp))
                    drawLine(c.outline, Offset(x0, base), Offset(x0 + w, base), strokeWidth = 1f * dp, pathEffect = dashes)
                }
            }
            if (i == pick) drawLine(c.text, Offset(x0, base + 3 * dp), Offset(x0 + w, base + 3 * dp), strokeWidth = 1.5f * dp)
            val front = p > 0.97f
            if (front || i % 7 == 1 || i == pick) labels += Triple(base, if (isToday) "Today" else Fmt.dayMonth(r.date), i == pick)
        }
        // the words last, in the gutter, so no ridge covers them; labels keep 22 dp apart (the picked one always shows)
        var lastY = Float.MAX_VALUE
        for ((ly, s, picked) in labels.sortedByDescending { it.first }) {
            if (!picked && lastY - ly < 22 * dp) continue
            word(tm, s, if (picked) strong else small, Offset(gutter - 8 * dp, ly - 20 * dp), 1f)
            lastY = ly
        }
        word(tm, "$lo–$hi bpm", small, Offset(size.width - 12 * dp, 10 * dp), 1f)
    }
}

// ================================================================ G11 steps skyline (flat towers)

@Composable
fun ShowSkyline(s: UiState) {
    val clock = LocalClock.current
    val zone = clock.zone
    val today = heartToday(s)
    val isToday = !s.past
    val now = clock.millis()
    // 5.2 V10 (B12): the day you lived, from its end hour: tower 0 is the day's first hour (00:00 with midnight set), the
    // band's blocks count from that day's midnight (the day starts [from] minutes in), now is minutes since the day's start
    val from = DayClock.padOff(today, zone)
    val nowMin = if (isToday) ((now - DayClock.startMs(today, zone)) / 60_000L).toInt().coerceIn(0, 24 * 60) else null
    val bins = s.day?.stepBins.orEmpty().drop(from / BandHistory.BIN_MIN)
    val towers = remember(bins, nowMin?.div(5)) { Skyline.towers(bins, nowMin) }
    val place = SkyNow.place(s)
    val sun = place?.let { (la, lo) -> Sun.times(today, la, lo, zone) }
    fun toMin(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).let { it.hour * 60 + it.minute }
    val rise = sun?.first?.let { toMin(it) }
    val set = sun?.second?.let { toMin(it) }
    val total = towers.sumOf { it.steps }
    val top = towers.maxByOrNull { it.steps }?.takeIf { it.steps > 0 }
    fun at(tow: Tower) = Fmt.clock(from + tow.hour * 60)
    // the replay: only when the user taps it, 4 s from the day's start to now, then it holds (never by itself)
    val look = LocalLook.current
    val canReplay = look.showMotion && !look.lite && !LocalStill.current && bins.isNotEmpty()
    val replay = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val info = InfoText(
        what = "The day as a skyline: each hour a tower as tall as that hour's steps; the hours before sunrise and after sunset sit in the shaded night band.",
        how = "Steps from your band in 10-minute blocks, added up by the hour. The tallest tower is the busiest hour" + (top?.let { " (${Fmt.count(it.steps)} at ${at(it)})" } ?: "") +
            ". Sunrise and sunset are worked out for where the phone is (the NOAA sun formula)" +
            (if (rise != null && set != null) ": ${Fmt.clock(rise)} and ${Fmt.clock(set)}." else "; there is no location yet, so no night band is drawn."),
        from = "Your band's steps through Health Connect; your phone's last location (or where it last linked the band) for the sun.",
        good = "Hours still to come have no tower yet. Only the band's steps are counted here.",
    )
    ShowFrame(
        "skyline", info,
        driven = listOfNotNull(
            Triple("Steps", "your band, ${if (isToday) "today" else heartDate(today)}, in 10-minute blocks", Fmt.count(total)),
            top?.let { Triple("Busiest hour", "the tallest tower", "${at(it)} · ${Fmt.count(it.steps)}") },
            if (rise != null && set != null) Triple("Sunrise · sunset", "worked out for where the phone is", "${Fmt.clock(rise)} · ${Fmt.clock(set)}")
            else Triple("Sunset", if (place == null) "no location yet" else "the sun does not set here today", "–"),
        ),
        notes = listOfNotNull(if (bins.isEmpty()) "No steps synced for this day yet; towers rise as the band syncs." else null),
        stageLabel = "Steps skyline: ${Fmt.count(total)} steps" + (top?.let { ", busiest hour ${at(it)}" } ?: "") + ".",
        controls = {
            if (canReplay) TonalButton("Replay the day") {
                scope.launch { replay.snapTo(0f); replay.animateTo(1f, tween(4000, easing = LinearEasing)) }
            }
        },
    ) { env ->
        // the sun's times on the day's axis (minutes since its start), kept inside the day
        fun onAxis(m: Int) = (m - from).coerceIn(0, 24 * 60)
        SkylineStage(towers, nowMin ?: 24 * 60, rise?.let(::onAxis), set?.let(::onAxis), env, bins.isEmpty(), place == null, from) { replay.value }
    }
}

@Composable
private fun BoxScope.SkylineStage(
    towers: List<Tower>, nowMin: Int, rise: Int?, set: Int?, env: ShowEnv, empty: Boolean, noPlace: Boolean, fromMin: Int, replay: () -> Float,
) {
    // [nowMin], [rise], [set] and each tower's hour count from the day's start ([fromMin] after midnight: 0 with midnight set)
    val tm = rememberTextMeasurer(48)
    val small = stageStyle(AirType.secondary, air.text2)
    val strong = stageStyle(AirType.label, air.text)
    val c = air
    Canvas(Modifier.fillMaxSize()) {
        val t = env.time()
        val dp = density
        val r = replay()
        val replaying = r < 1f
        val shown = if (replaying) Skyline.grownTo(r * 4f, nowMin) else nowMin
        val k = drawIn(env, t)
        val axisH = 30 * dp
        val topPad = 64 * dp
        val ground = size.height - axisH
        val sideX = 12 * dp
        val slot = (size.width - 2 * sideX) / 24f
        val tw = slot * 0.74f
        fun xm(min: Int) = sideX + slot * min / 60f
        // the night band: before sunrise and after sunset, flat surface2 behind the towers
        if (rise != null && set != null) {
            drawRect(c.surface2, Offset(sideX, topPad), Size(xm(rise) - sideX, ground - topPad))
            drawRect(c.surface2, Offset(xm(set), topPad), Size(size.width - sideX - xm(set), ground - topPad))
            drawLine(c.outline, Offset(xm(rise), topPad), Offset(xm(rise), ground), strokeWidth = 1f * dp)
            drawLine(c.outline, Offset(xm(set), topPad), Offset(xm(set), ground), strokeWidth = 1f * dp)
            word(tm, "Sunrise ${Fmt.clock(fromMin + rise)}", small, Offset(xm(rise), topPad - 24 * dp), if (rise < 4 * 60) 0f else 0.5f)
            word(tm, "Sunset ${Fmt.clock(fromMin + set)}", small, Offset(xm(set), topPad - 24 * dp), if (set > 20 * 60) 1f else 0.5f)
        }
        val maxSteps = max(1, towers.maxOf { it.steps })
        val maxH = (ground - topPad) * 0.92f
        val busiest = towers.maxByOrNull { it.steps }?.takeIf { it.steps > 0 }
        var topWord: Pair<Offset, String>? = null
        for (tow in towers) {
            if (tow.future) continue
            val grown = ((shown - tow.hour * 60) / 60f).coerceIn(0f, 1f)
            if (grown <= 0f) continue
            // the open draw-in: towers rise left to right, all up by 600 ms
            val up = if (!replaying) ((k * 1.5f) - tow.hour / 46f).coerceIn(0f, 1f) else 1f
            val hgt = max(2f * dp, maxH * tow.steps / maxSteps * grown * up)
            val x = sideX + slot * tow.hour + (slot - tw) / 2
            drawRect(c.series, Offset(x, ground - hgt), Size(tw, hgt))
            if (tow == busiest && !replaying) topWord = Offset((x + tw / 2).coerceIn(sideX + 28 * dp, size.width - sideX - 28 * dp), ground - maxH * tow.steps / maxSteps - 22 * dp) to Fmt.count(tow.steps)
        }
        drawLine(c.divider, Offset(sideX, ground), Offset(size.width - sideX, ground), strokeWidth = 1f * dp)
        for (h in listOf(0, 6, 12, 18)) word(tm, Fmt.clock(fromMin + h * 60), small, Offset(sideX + slot * h, ground + 6 * dp))
        if (k >= 1f) topWord?.let { (o, s) -> word(tm, s, strong, o, 0.5f) }
        val head = when {
            empty -> "No steps synced yet"
            replaying -> "Replay: " + Fmt.clock(fromMin + shown)
            noPlace -> "No location yet, so no night band"
            else -> null
        }
        if (head != null) word(tm, head, strong, Offset(sideX, 8 * dp))
    }
}

// ================================================================ G25 year rings (flat rings)

@Composable
fun ShowTreeRings(s: UiState) {
    val a = LocalActs.current
    val today = heartToday(s)
    // every day kept (the history engine): the steps series, opened the way the year grids open it
    LaunchedEffect(Unit) { if (s.hist.open != "steps") a.hist(HistCmd.Open("steps")) }
    val series = s.hist.data?.takeIf { s.hist.open == "steps" && it.def.key == "steps" }
    val days = remember(series, s.insight?.year, today) {
        if (series != null) (0 until series.size).mapNotNull { i -> series.values[i].takeIf { !it.isNaN() }?.let { series.dateAt(i) to it } }.filter { !it.first.isAfter(today) }
        else s.insight?.year.orEmpty().mapNotNull { r -> r.steps?.let { r.date to it.toDouble() } }.filter { !it.first.isAfter(today) }
    }
    val rings = remember(days, today) { TreeRings.build(days, today) }
    var pick by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val busiest = rings.flatMap { r -> r.months.filter { it.avg != null }.map { r.year to it } }.maxByOrNull { it.second.avg!! }
    val quiet = rings.sumOf { r -> r.scars.count { it.low } }
    val gaps = rings.sumOf { r -> r.scars.count { !it.low } }
    val info = InfoText(
        what = "Each year your band has been worn is a ring, the oldest in the middle; each month is a band of its ring.",
        how = "A month's band is as thick as its average steps a day against your busiest month (never thinner than a quarter, so a quiet month still shows), and its tint has four steps by the same measure. A mark in the Watch colour crosses each whole week under half your usual week (the median of every week kept); a dashed mark, each week with no steps at all. 1 January is at the top; the year runs clockwise." +
            (busiest?.let { " Busiest month: ${monthShort(it.second.month)} ${it.first}, ${Fmt.count(it.second.avg!!)} steps a day." } ?: ""),
        from = "Your band's steps for every day kept on this phone. Ring shapes worked out by Air Live.",
        good = "It fills up as the app keeps its history: a new ring each January.",
    )
    ShowFrame(
        "rings", info,
        driven = listOfNotNull(
            Triple("Years", "your band's steps, every day kept", if (rings.isEmpty()) "–" else "${rings.size}" + (rings.firstOrNull()?.let { " since ${it.year}" } ?: "")),
            Triple("Days kept", null, Fmt.count(days.size)),
            busiest?.let { Triple("Busiest month", "${monthShort(it.second.month)} ${it.first}", "${Fmt.count(it.second.avg!!)} a day") },
            Triple("Quiet weeks · weeks with no data", "quiet = under half your usual week", "$quiet · $gaps"),
        ),
        notes = listOf("Drag sideways to turn the rings; tap a band for its month." + if (series == null && days.isNotEmpty()) " Showing the last 12 months until every day kept has loaded." else ""),
        stageLabel = if (rings.isEmpty()) "Year rings: no steps kept yet." else "Year rings: ${rings.size} years, $quiet quiet weeks.",
        controls = {
            val pk = pick
            val ring = pk?.let { p -> rings.firstOrNull { it.year == p.first } }
            val mb = ring?.months?.getOrNull(pk.second - 1)
            if (ring != null && mb != null) Section("${Month.of(mb.month).getDisplayName(DateStyle.FULL, Locale.UK)} ${ring.year}") {
                val sc = ring.scars.filter { it.weekStart.plusDays(3).monthValue == mb.month }
                ValueRows(listOf(
                    Triple("Steps a day", "average of the days kept", mb.avg?.let { Fmt.count(it) } ?: "–"),
                    Triple("Days kept", null, "${mb.days}"),
                    Triple("Quiet weeks · no data", null, "${sc.count { it.low }} · ${sc.count { !it.low }}"),
                ))
            }
        },
    ) { env -> RingStage(rings, env, pick) { pick = it } }
}

/** The four tint steps of a month's band (alpha of the series colour over the stage). */
private val RING_TINT = floatArrayOf(0.16f, 0.30f, 0.46f, 0.64f)

@Composable
private fun BoxScope.RingStage(rings: List<YearRing>, env: ShowEnv, pick: Pair<Int, Int>?, onPick: (Pair<Int, Int>?) -> Unit) {
    val tm = rememberTextMeasurer(48)
    val small = stageStyle(AirType.secondary, air.text2)
    val strong = stageStyle(AirType.bodyStrong, air.text)
    val c = air
    val spin = remember { mutableFloatStateOf(0f) }
    val ringP = remember { Path() to Path() }
    // the boundaries: per ring, the outer radius (0..1 of the disc) at every 2 degrees
    val bounds = remember(rings) {
        val steps = 180
        val raw = Array(rings.size) { FloatArray(steps + 1) }
        for (a in 0..steps) {
            var acc = 0f
            for ((k, r) in rings.withIndex()) { acc += TreeRings.thickAt(r, a * 2f); raw[k][a] = acc }
        }
        val top = raw.lastOrNull()?.maxOrNull()?.coerceAtLeast(0.001f) ?: 1f
        Array(rings.size) { k -> FloatArray(steps + 1) { 0.06f + 0.94f * raw[k][it] / top } }
    }
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(rings) { detectHorizontalDragGestures { ch, dx -> ch.consume(); spin.floatValue += dx * 0.4f } }
            .pointerInput(rings) {
                detectTapGestures { p ->
                    val ctr = Offset(size.width / 2f, size.height / 2f)
                    val R = min(size.width, size.height) * 0.40f
                    val d = hypot(p.x - ctr.x, p.y - ctr.y) / R
                    var ang = Math.toDegrees(atan2((p.x - ctr.x).toDouble(), -(p.y - ctr.y).toDouble())).toFloat() - spin.floatValue
                    ang = ((ang % 360f) + 360f) % 360f
                    val ai = (ang / 2f).toInt().coerceIn(0, 180)
                    val k = bounds.indexOfFirst { d <= it[ai] }
                    onPick(if (k < 0 || d < 0.06f) null else rings[k].year to TreeRings.monthAt(ang, rings[k].year))
                }
            },
    ) {
        val t = env.time()
        val grow = drawIn(env, t)
        val dp = density
        val ctr = Offset(size.width / 2, size.height / 2)
        val R = min(size.width, size.height) * 0.40f * (0.85f + 0.15f * grow)
        if (rings.isEmpty()) {
            drawCircle(c.outline, R * 0.3f, ctr, style = Stroke(1.5f * dp, pathEffect = dashes))
            word(tm, "No steps kept yet", strong, Offset(ctr.x, ctr.y + R * 0.4f), 0.5f)
            return@Canvas
        }
        val rot = spin.floatValue
        fun pt(i: Int, r: Float): Offset {
            val a = Math.toRadians((i * 2f).toDouble()).toFloat()
            return Offset(ctr.x + r * sin(a), ctr.y - r * cos(a))
        }
        fun band(k: Int, m: Int, year: Int): Path {
            val a0 = TreeRings.angle(LocalDate.of(year, m, 1))
            val a1 = if (m == 12) 360f else TreeRings.angle(LocalDate.of(year, m + 1, 1))
            val i0 = (a0 / 2f).toInt(); val i1 = (a1 / 2f).toInt().coerceAtMost(180)
            val p = ringP.first.apply { reset() } // C-23: one kept Path, drawn before the next band is made
            for (i in i0..i1) { val o = pt(i, bounds[k][i] * R); if (i == i0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y) }
            for (i in i1 downTo i0) { val o = pt(i, (if (k == 0) 0f else bounds[k - 1][i]) * R); p.lineTo(o.x, o.y) }
            p.close()
            return p
        }
        rotate(rot, ctr) {
            for (k in rings.indices.reversed()) {
                val ring = rings[k]
                val b = bounds[k]
                val inner = if (k == 0) null else bounds[k - 1]
                for (m in 1..12) {
                    val p = band(k, m, ring.year)
                    val step = TreeRings.step(ring.months[m - 1].thick)
                    drawPath(p, c.surface)
                    if (step >= 0) drawPath(p, c.series.copy(alpha = RING_TINT[step]))
                }
                drawPath(ringP.second.apply {
                    reset()
                    for (i in b.indices) { val o = pt(i, b[i] * R); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
                    close()
                }, c.outline, style = Stroke(1f * dp))
                for (sc in ring.scars) {
                    val ai = (sc.angle / 2f).toInt().coerceIn(0, 180)
                    val p0 = pt(ai, ((inner?.get(ai) ?: 0.06f) * R) + 1.5f * dp)
                    val p1 = pt(ai, b[ai] * R - 1.5f * dp)
                    if (sc.low) drawLine(c.watch, p0, p1, strokeWidth = 2f * dp, cap = StrokeCap.Round)
                    else drawLine(c.outline, p0, p1, strokeWidth = 1.5f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * dp, 3f * dp)))
                }
            }
            drawCircle(c.outline, 0.06f * R, ctr, style = Stroke(1f * dp))
            // the picked month: a 2 dp outline in the text colour, over its neighbours
            if (pick != null) {
                val k = rings.indexOfFirst { it.year == pick.first }
                if (k >= 0) drawPath(band(k, pick.second, pick.first), c.text, style = Stroke(2f * dp))
            }
        }
        // month initials round the outside (they turn with the rings)
        val outerR = bounds.last().max() * R + 16 * dp
        for (m in 1..12) {
            val ang = Math.toRadians((TreeRings.monthMid(rings.last().year, m) + rot).toDouble()).toFloat()
            val o = Offset(ctr.x + outerR * sin(ang), ctr.y - outerR * cos(ang) - 10 * dp)
            word(tm, monthShort(m).take(1), small, o, 0.5f)
        }
        word(tm, if (rings.size == 1) "${rings.first().year}" else "${rings.first().year}–${rings.last().year}", strong, Offset(12 * dp, 10 * dp))
        word(tm, "Middle = oldest", small, Offset(12 * dp, 34 * dp))
    }
}

// ================================================================ G26 body weather (round 7 P-111: a horizon sky)

private class ReasonRow(val part: String, val title: String, val open: String)

private val REASONS = listOf(
    ReasonRow("HRV", "Heart rate variability", "number:hrv"),
    ReasonRow("RESTING HR", "Resting heart rate", "number:rest"),
    ReasonRow("SLEEP", "Sleep", "night"),
    ReasonRow("SKIN TEMP", "Skin temperature", "number:skin"),
    ReasonRow("BREATHING", "Breathing", "number:breath"),
)

@Composable
fun ShowWeather(s: UiState) {
    val nav = LocalNav.current
    val ins = s.insight
    val r = ins?.readiness
    val off = ins?.offDay != null
    val sky = skyOf(r, off, ins?.advice) // round 6 P-94 / P-99: the day's call, as the pill
    val words = readinessWords(ins?.advice, r)
    // round 7 P-110 (U2 Guess, then see): while this morning's rating is still to give, the sky shows (no number is in it)
    // but the score and its parts' points wait, as they do on HEART > Ready for today
    val ask = guessAsk(s) != null
    val info = InfoText(
        what = "Your readiness as weather, by its call: a clear sky on a ready day, a few clouds on a steady day, cloud on a take-it-easy day, a storm when this morning shows off-day signs.",
        how = "Readiness is the app's own score (HRV 30 %, resting heart rate 25 %, sleep 25 %, skin temperature 10 %, breathing 10 %, each against your last 30 days). The sky follows the day's call, the word on Readiness (the score and this week's effort together), never the score alone: Ready = a clear sky over a yellow dawn, Steady = the sun behind a few clouds, Take it easy = clouded over with a dim horizon; off-day signs (resting heart rate up while HRV is down) = a storm with rain and a red horizon, whatever the score. The cloud and rain drift slowly while the page is open; with Lite, battery saver or animations off the sky holds still." +
            (r?.let { (if (ask) " This morning: ${RL_READY_ASK.replaceFirstChar { c -> c.lowercase() }}" else " This morning: ${it.score}") + (sky?.let { k -> ", ${k.title.lowercase()}" } ?: "") + "." } ?: ""),
        from = "Your band's night, worked out by Air Live (HEART > Ready for today).",
        good = "One glance, no numbers on the picture; the reasons are below and on Readiness.",
    )
    ShowFrame(
        "weather", info,
        driven = listOfNotNull(
            r?.let {
                if (ask) Triple("Readiness", RlSkyAsk.SUB, RlSkyAsk.VALUE)
                else Triple("Readiness", (if (r.date == heartToday(s)) "this morning" else "from ${heartDate(r.date)}") + " · worked out by Air Live", "${it.score} of 100")
            }
                ?: Triple("Readiness", "needs 7 nights of HRV or resting heart rate · ${ins?.baseNights ?: 0} so far", "–"),
            if (off) Triple("Off-day signs", heartWords(ins!!.offDay!!.signs.joinToString(", ")), "Yes") else null,
        ),
        notes = listOf("Tap the picture to open Readiness."),
        stageLabel = sky?.let { "Body weather: ${it.title}. ${(if (it == BodySky.STORM) null else words?.first) ?: it.line}" } ?: "Body weather: no weather yet. Readiness needs more nights.",
        controls = {
            RowGroup { BodyWeatherOnTodayRow(s) }
            // round 7 P-110: the parts' points add up to the score, so they wait for the rating too (the row opens it)
            if (r != null && ask) RowGroup { ListRow(RL_READY_ASK, null, Icons.Rounded.Speed, chevron = true) { nav.open("readiness") } }
            else if (r != null) Section("The reasons") {
                RowGroup {
                    REASONS.forEachIndexed { i, row ->
                        if (i > 0) Divider()
                        val p = r.parts.firstOrNull { it.name == row.part }
                        ListRow(row.title, p?.let { heartWords(it.text).replaceFirstChar { ch -> ch.uppercase() } } ?: "Not shared last night",
                            value = p?.let { "${it.points} of ${it.max}" } ?: "–", chevron = true) { nav.open(row.open) }
                    }
                }
                if (off) {
                    Spacer(Modifier.height(8.dp))
                    Note("Off-day signs: " + heartWords(ins!!.offDay!!.signs.joinToString(", ")) + ". A heads-up, not a diagnosis.")
                }
            }
        },
    ) { env -> WeatherStage(sky, if (sky == BodySky.STORM) null else words?.first, env) { nav.open("readiness") } }
}

/**
 * Round 6 P-94 / P-99: the sky of the day's call ([ReadyWords.word]: Ready = clear, Steady = fair, Take it easy = clouded
 * over, off-day signs = a storm), so a clear sky never stands beside a "Take it easy" pill.
 */
internal fun skyOf(r: Readiness?, off: Boolean, ad: Advice?): BodySky? = r?.let { BodyWeather.sky(ReadyWords.word(it, off, ad).uppercase(), off) }

/**
 * 5.2 G-c, G26: the switch that puts the sky on Today (here and in Settings > Today layout; off by default). Round 6 P-99:
 * REDLINE has no Today, so there it draws the sky on HEART > Ready for today and says so. Round 7 P-111: both say the
 * picture's own rule, the day's call (a READY score under a "Take it easy" call is clouded over), never the score's height.
 */
@Composable
internal fun BodyWeatherOnTodayRow(s: UiState) {
    val a = LocalActs.current
    val on = s.out.on(BoardKeys.G26_SKY)
    if (LookNow.redline) SwitchRow(RlSky.TITLE, RlSky.SUB, on) { a.out(OutCmd.Switch(BoardKeys.G26_SKY, it)) }
    else SwitchRow("Body weather on Today", "A sky at the top of Today: clear on a ready day, a few clouds on a steady day, cloud on a take-it-easy day, a storm on an off day. Tap it for the reasons.",
        on) { a.out(OutCmd.Switch(BoardKeys.G26_SKY, it)) }
}

/** Round 7 P-111: the sky strip's least height (the words grow it at a large text size). */
private val SKY_H = 136.dp

/** Round 7 P-111: the drift redraws at most this often (a slow drift needs no more than 30 a second). */
private const val SKY_FRAME_MS = 33L

/**
 * 5.2 G-c, G26 as the ideas page writes it ("the home screen is a sky ... one glance, no numbers; tap for the reasons"),
 * behind its own switch (Body weather on Today, off by default): this morning's readiness as a sky at the head of the
 * Today board (CLEAR), and in REDLINE across the top of HEART > Ready for today (round 6 P-99, [modifier] its entrance).
 * Nothing until readiness is worked out (no empty tile). Round 7 P-111: a sky strip in REDLINE's broadcast look behind the
 * words ([drawHorizon]: a horizon gradient by the call, the sun on a clear or fair day, cloud bands drifting at their own
 * speeds, rain on a storm, the track's ground under the horizon), never clip-art clouds in a box. The layers slide in once
 * (300 ms) and then drift slowly while the strip is on screen ([rememberSkyClock]: frame time, so it stops with the frames
 * when the screen is off or the app is away: no wake-up); Remove animations, battery saver, a hot or slow phone, Lite:
 * still. A tap opens Show > Body weather and its reasons.
 */
@Composable
fun TodaySky(s: UiState, modifier: Modifier = Modifier) {
    if (s.past || !s.out.on(BoardKeys.G26_SKY) || needs("readiness", s) != null) return
    val ins = s.insight ?: return
    val r = ins.readiness ?: return
    val sky = skyOf(r, ins.offDay != null, ins.advice) ?: return
    val line = (if (sky == BodySky.STORM) null else readinessWords(ins.advice, r)?.first) ?: sky.line
    val nav = LocalNav.current
    val rl = LookNow.redline
    val fx = LocalFxAt.current // the demo clip's pinned clock: the drift at that moment
    val still = fx == null && (LocalStill.current || LocalLook.current.lite || Lite.on || LocalPulseAt.current != null)
    val k = remember { Animatable(if (still || fx != null) 1f else 0f) }
    LaunchedEffect(still) { if (still || fx != null) k.snapTo(1f) else k.animateTo(1f, tween(Motion.COUNT, easing = Motion.decelerate)) }
    val clock = rememberSkyClock(still || fx != null)
    Box(
        modifier.fillMaxWidth().heightIn(min = SKY_H).clip(if (rl) RlShape.card else Radius.card).background(Rl.CARBON)
            .clickable(role = Role.Button, onClickLabel = "Open the reasons") { nav.open("show:weather") }
            .clearAndSetSemantics { contentDescription = "Body weather: ${sky.title}. $line Opens the reasons." },
    ) {
        Canvas(Modifier.matchParentSize()) { drawHorizon(sky, fx?.t ?: clock.floatValue, k.value, still) }
        // the words on the sky's dark ground: REDLINE's bone and grey in either look (the sky is always dark)
        Row(Modifier.fillMaxWidth().heightIn(min = SKY_H), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 8.dp)) {
                T(sky.title, AirType.titleM, color = Rl.BONE, maxLines = 2)
                T(line, AirType.secondary, color = Rl.GREY, maxLines = 3)
            }
            Icon(Icons.Rounded.ChevronRight, null, Modifier.padding(end = 6.dp).size(24.dp), tint = Rl.GREY)
        }
    }
}

/**
 * Round 7 P-111: seconds the sky has drifted since it showed: frame time, redrawn at most every [SKY_FRAME_MS] (read in the
 * draw phase only, so nothing recomposes). Frames stop when the screen is off or the app is away, so this never wakes the
 * phone; 0 while [still].
 */
@Composable
private fun rememberSkyClock(still: Boolean): MutableFloatState {
    val t = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(still) {
        if (still) { t.floatValue = 0f; return@LaunchedEffect }
        val t0 = withFrameMillis { it }
        var last = t0
        while (true) withFrameMillis { n -> if (n - last >= SKY_FRAME_MS) { last = n; t.floatValue = (n - t0) / 1000f } }
    }
    return t
}

/**
 * Round 7 P-111: the sky's look for each call, in REDLINE's broadcast colours: a horizon gradient from the night at the top
 * through the call's own colour ([mid]) to its glow on the horizon ([glow] by [glowA]: Ready a yellow dawn, Steady bone,
 * Take it easy a dim yellow under grey cloud, an off day red), the sun's strength ([sunA], 0 = none), the cloud layers and
 * their colour, and rain. Pure, so a test pins it.
 */
internal object SkyLook {
    class Look(val top: Color, val mid: Color, val glow: Color, val glowA: Float, val sunA: Float, val clouds: Int, val cloud: Color, val rain: Boolean) {
        val sun: Boolean get() = sunA > 0f
        val horizon: Color get() = lerp(mid, glow, glowA)

        /** The sky's colour [f] of the way down to the horizon (0 = the top). */
        fun at(f: Float): Color = if (f <= 0.6f) lerp(top, mid, (f / 0.6f).coerceIn(0f, 1f)) else lerp(mid, horizon, ((f - 0.6f) / 0.4f).coerceIn(0f, 1f))
    }

    fun of(sky: BodySky?): Look = when (sky) {
        BodySky.CLEAR -> Look(Color(0xFF0A1322), Color(0xFF2B2418), Rl.YELLOW, 0.8f, 1f, 0, Rl.TRACE, false)
        BodySky.FAIR -> Look(Color(0xFF0C1320), Color(0xFF2A2B2E), Rl.BONE, 0.45f, 0.6f, 2, Color(0xFF55565B), false)
        BodySky.CLOUD -> Look(Color(0xFF121214), Color(0xFF2A2B2E), Rl.YELLOW, 0.22f, 0f, 3, Color(0xFF4A4B50), false)
        BodySky.STORM -> Look(Rl.CARBON, Color(0xFF3F150E), Rl.RED, 0.7f, 0f, 3, Color(0xFF26272A), true)
        null -> Look(Rl.CARBON, Rl.ASPHALT, Rl.DIM, 0.2f, 0f, 0, Rl.TRACE, false)
    }

    /** Cloud layer [i]'s speed in laps a second (a lap is 1.6 widths): the far layer slowest, the near one fastest. */
    fun speed(i: Int): Float = 0.006f + 0.005f * i

    /** Rain falls this share of the sky a second. */
    const val RAIN = 0.9f

    /** How far a layer at [speed] laps a second has moved after [t] s, 0 until 1 (a lap); still = 0, whatever [t]. */
    fun drift(t: Float, speed: Float, still: Boolean): Float = if (still || t <= 0f) 0f else (t * speed) % 1f
}

/** REDLINE's lean (12 degrees): the rain falls along it. */
private const val SKY_LEAN = 0.2126f

@Composable
private fun BoxScope.WeatherStage(sky: BodySky?, headline: String?, env: ShowEnv, open: () -> Unit) {
    val tm = rememberTextMeasurer(16)
    // round 7 P-111: the words sit on the sky's dark ground in REDLINE's bone and grey (the sky is dark in either look)
    val big = stageStyle(AirType.headline, Rl.BONE)
    val small = stageStyle(AirType.body, Rl.GREY)
    Canvas(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { open() } }) {
        val t = env.time()
        val k = drawIn(env, t, 0.3f)
        val dp = density
        drawHorizon(sky, t, k, !env.motion, hzFrac = 0.62f)
        if (sky == null) drawCircle(Rl.DIM2, size.height * 0.1f, Offset(size.width * 0.78f, size.height * 0.36f), style = Stroke(1.5f * dp, pathEffect = dashes))
        // the one-glance words (no numbers), always drawn last
        val maxW = (size.width - 32 * dp).toInt()
        val bottom = size.height - 16 * dp
        val l2 = tm.measure(headline ?: sky?.line ?: "Readiness needs 7 nights of HRV or resting heart rate.", small, constraints = Constraints(maxWidth = maxW))
        drawText(l2, topLeft = Offset(16 * dp, bottom - l2.size.height))
        val l1 = tm.measure(sky?.title ?: "No weather yet", big, constraints = Constraints(maxWidth = maxW))
        drawText(l1, topLeft = Offset(16 * dp, bottom - l2.size.height - l1.size.height - 2 * dp))
    }
}

/**
 * Round 7 P-111: the Body weather sky in REDLINE's broadcast look over the whole draw area: the horizon gradient by the
 * call ([SkyLook]) with its glow, the sun rising on a clear or fair day (cut by the broadcast's slits), cloud bands lit from
 * the horizon drifting at their own speeds, rain along REDLINE's lean on a storm, the horizon line, and under it the
 * track's dark ground with its lines running to the horizon; a scrim on the left so the words read. [t] = seconds of drift,
 * [k] = the entrance (the layers slide in 24 dp once), [still] = no drift; [hzFrac] = where the horizon sits.
 */
private fun DrawScope.drawHorizon(sky: BodySky?, t: Float, k: Float, still: Boolean, hzFrac: Float = 0.78f) {
    val w = size.width; val h = size.height
    val u = density
    val lk = SkyLook.of(sky)
    val hz = h * hzFrac
    // the sun and the ground's vanishing point sit right of the words, so a line at a large text size never crosses the sun
    val vx = w * 0.78f
    // the sky, night at the top to the call's glow on the horizon
    drawRect(Brush.verticalGradient(0f to lk.top, 0.6f to lk.mid, 1f to lk.horizon, startY = 0f, endY = hz), size = Size(w, hz))
    drawRect(Brush.radialGradient(listOf(lk.glow.copy(alpha = lk.glowA * 0.6f), Color.Transparent), center = Offset(vx, hz), radius = w * 0.5f), size = Size(w, hz))
    // the sun on a clear or fair day: a disc rising on the horizon, cut by slits of the sky behind it
    if (lk.sun) clipRect(0f, 0f, w, hz) {
        val r = min(h * 0.3f, w * 0.13f)
        val c = Offset(vx, hz + r * 0.2f)
        drawCircle(Brush.verticalGradient(listOf(Rl.YELLOW, Rl.AMBER), startY = c.y - r, endY = c.y + r), r, c, alpha = lk.sunA * k)
        for (i in 0 until 4) {
            val y = c.y - r * (0.1f + 0.17f * i)
            drawRect(lk.at(y / hz), Offset(c.x - r, y), Size(r * 2, (3.2f - 0.7f * i) * u))
        }
    }
    // cloud bands: each layer a few long streaks, lit from the horizon, drifting at its own speed
    val lap = w * 1.6f
    for (i in 0 until lk.clouds) {
        val d = SkyLook.drift(t, SkyLook.speed(i), still)
        val y = hz * (0.14f + 0.22f * i)
        // thin bands on a tall stage too (by the width there), never round cartoon clouds
        val bh = min(h, w * 0.34f) * (0.06f + 0.025f * i)
        val col = lk.cloud.copy(alpha = (0.7f + 0.1f * i) * k)
        for (j in 0 until 3) {
            val bw = w * (0.3f + 0.08f * ((i + j) % 3))
            val x = ((j / 3f + 0.29f * i + d) % 1f) * lap - 0.3f * w - (1f - k) * 24 * u
            val yy = y + bh * 0.4f * ((j * 2 + i) % 3 - 1)
            drawRoundRect(col, Offset(x, yy), Size(bw, bh), CornerRadius(bh / 2, bh / 2))
            drawOval(col, Offset(x + bw * 0.22f, yy - bh * 0.5f), Size(bw * 0.4f, bh * 1.2f))
            drawLine(lk.glow.copy(alpha = lk.glowA * 0.6f * k), Offset(x + bh / 2, yy + bh), Offset(x + bw - bh / 2, yy + bh), strokeWidth = u)
        }
    }
    // rain on a storm: short streaks along REDLINE's lean, falling from the cloud to the horizon; faint where the words
    // sit (left), full on the right, so a streak never reads as a slash between two words
    if (lk.rain) clipRect(0f, 0f, w, hz) {
        val fall = SkyLook.drift(t, SkyLook.RAIN, still)
        for (i in 0 until 28) {
            val x = ((i * 0.618034f) % 1f) * w * 1.1f
            val f = ((i * 0.381966f + 0.13f * (i % 3)) % 1f + fall) % 1f
            val y = hz * (0.3f + 0.75f * f)
            val len = (10f + 6f * ((i * 7) % 3)) * u
            val a = 0.5f * ((x / w - 0.45f) / 0.45f).coerceIn(0.2f, 1f)
            drawLine(Rl.GREY.copy(alpha = a * k), Offset(x, y - len), Offset(x - len * SKY_LEAN, y), strokeWidth = 1.2f * u, cap = StrokeCap.Round)
        }
    }
    // the horizon, and the track's ground under it with its lines running to the horizon
    drawLine(lk.glow.copy(alpha = maxOf(lk.glowA, 0.35f)), Offset(0f, hz), Offset(w, hz), strokeWidth = 2f * u)
    drawRect(Brush.verticalGradient(listOf(Rl.PANEL2, Rl.CARBON), startY = hz, endY = h), Offset(0f, hz + u), Size(w, h - hz - u))
    for (i in -4..4) drawLine(Rl.TRACE, Offset(vx + i * w * 0.05f, hz + u), Offset(vx + i * w * 0.42f, h), strokeWidth = u)
    for (f in floatArrayOf(0.25f, 0.6f)) drawLine(Rl.TRACE, Offset(0f, hz + (h - hz) * f), Offset(w, hz + (h - hz) * f), strokeWidth = u)
    // the scrim the words sit on (left), so they read on any sky
    drawRect(Brush.horizontalGradient(0f to Rl.CARBON.copy(alpha = 0.9f), 0.45f to Rl.CARBON.copy(alpha = 0.6f), 0.85f to Color.Transparent))
}
