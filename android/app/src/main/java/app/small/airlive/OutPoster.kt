package app.small.airlive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.3 H11 share cards: a poster (1080 x 1350 PNG) or a 10-second clip (MP4) of today, yesterday, the last 7
 * days or a recorded workout, made on the phone from the app's own numbers and shared only by the user's tap through
 * Android's share sheet. The poster's content ([Poster]) is built by pure functions (tested); [PosterDraw] draws it in
 * CLEAR's colours and Inter; [ClipEncoder] draws 300 frames of it with the chart drawing itself in and encodes them.
 */

enum class CardKind(val label: String) { TODAY("Today"), YESTERDAY("Yesterday"), WEEK("Last 7 days"), WORKOUT("A workout") }

sealed interface PosterChart { val label: String }

/** A day's heart rate, one value per 5 minutes (NaN = no reading), with the zone floors behind it. */
class PosterLine(val v: FloatArray, val lo: Float, val hi: Float, val floors: List<Float>, val ticks: List<Pair<Float, String>>, override val label: String) : PosterChart

/** Steps a day for 7 days (null = no number that day), against the goal. */
class PosterBars(val v: List<Float?>, val labels: List<String>, val goal: Float?, override val label: String) : PosterChart

/** A recording's route shape (x, y pairs in 0..1, north up) with each point's heart zone (-1 = no reading). */
class PosterRoute(val xy: FloatArray, val zone: IntArray, override val label: String) : PosterChart

data class Poster(
    val kind: CardKind,
    val kicker: String,
    val big: String,
    val unit: String,
    val bigLabel: String,
    val stats: List<Pair<String, String>>,
    val chart: PosterChart?,
    val foot: String,
    /** Why the card has nothing to show (null = it has). */
    val empty: String? = null,
    val file: String,
)

object Posters {
    private const val DASH = "—"
    const val GOAL_STEPS = 10_000

    private fun dayWords(d: LocalDate) = "${Fmt.weekday(d)} ${Fmt.dayMonth(d)}"

    /** Zone 2+ minutes: the minutes whose band reading is in zone 2 or above (worked out from the band's minutes). */
    fun zone2(heart: HeartDay?, z: Zones?): Int? {
        if (heart == null || z == null || !heart.has()) return null
        return heart.bpm.count { it > 0 && z.zoneOf(it) >= 2 }
    }

    /**
     * A day's band minutes as one value per 5 minutes (the mean of the minutes with a reading). 5.2 V10 (B11): the merged heart
     * day runs from the day's end ([from], minutes after midnight), so the hour marks start there (04:00 to 04:00).
     */
    fun line(heart: HeartDay?, z: Zones?, from: Int = DayClock.endMin): PosterLine? {
        if (heart == null || !heart.has()) return null
        val n = (heart.minutes + 4) / 5
        val v = FloatArray(n) { b ->
            var s = 0; var c = 0
            for (i in b * 5 until min(heart.minutes, b * 5 + 5)) { val x = heart.bpm[i]; if (x > 0) { s += x; c++ } }
            if (c == 0) Float.NaN else s.toFloat() / c
        }
        val real = v.filter { !it.isNaN() }
        val lo = (real.min() - 8).coerceAtLeast(30f)
        val hi = real.max() + 8
        val ticks = if (from == 0) listOf(0f to "00:00", 0.25f to "06:00", 0.5f to "12:00", 0.75f to "18:00", 1f to "24:00")
            else (0..4).map { k -> k / 4f to Fmt.clock(from + k * 360) }
        return PosterLine(v, lo, hi, z?.bounds?.map { it.toFloat() }.orEmpty(), ticks, "Heart rate, every 5 minutes")
    }

    fun today(s: UiState, today: LocalDate): Poster {
        // round 5 C-123: the band's read of the day shown (HcFresh), so after midnight the poster never shows another day's km
        val h = HcFresh.day(s, today, java.time.ZoneId.systemDefault())
        val heart = s.heartToday?.takeIf { it.date == today }
        val z = s.zones
        val high = heart?.bpm?.filter { it > 0 }?.maxOrNull()
        val steps = StepsNow.steps(s, today, java.time.ZoneId.systemDefault()) // 6.0 C-56: the one steps number
        val stats = listOfNotNull(
            h?.distanceM?.let { "Distance" to Fmt.dist(it) },
            (h?.restingHr ?: s.restLatest?.takeIf { it.second == today }?.first)?.let { "Resting" to Fmt.bpm(it) },
            h?.sleepMin?.let { "Last night" to Fmt.dur(it) },
            zone2(heart, z)?.let { "Zone 2+" to Fmt.dur(it) },
            high?.let { "Day high" to Fmt.bpm(it) },
        ).take(4)
        val chart = line(heart, z)
        return Poster(
            CardKind.TODAY, "Today · ${dayWords(today)}",
            steps?.let { Fmt.count(it) } ?: DASH, "", if (steps != null) "steps" else "steps: not synced yet",
            stats, chart, FOOT_DAY,
            empty = if (steps == null && chart == null && stats.isEmpty()) "Nothing from your band yet today: wear it and let Google Health sync." else null,
            file = "airlive-today-$today",
        )
    }

    fun yesterday(rec: DayRec?, heart: HeartDay?, z: Zones?, d: LocalDate): Poster {
        val high = heart?.bpm?.filter { it > 0 }?.maxOrNull()
        val stats = listOfNotNull(
            rec?.distM?.let { "Distance" to Fmt.dist(it) },
            rec?.rest?.let { "Resting" to Fmt.bpm(it) },
            rec?.night?.let { "Night before" to Fmt.dur(it.asleep) },
            zone2(heart, z)?.let { "Zone 2+" to Fmt.dur(it) },
            high?.let { "Day high" to Fmt.bpm(it) },
        ).take(4)
        val chart = line(heart, z)
        val steps = rec?.steps
        return Poster(
            CardKind.YESTERDAY, "Yesterday · ${dayWords(d)}",
            steps?.let { Fmt.count(it) } ?: DASH, "", if (steps != null) "steps" else "steps: none kept for this day",
            stats, chart, FOOT_DAY,
            empty = if (rec == null && chart == null) "Air Live kept nothing for yesterday: the band was not synced." else null,
            file = "airlive-yesterday-$d",
        )
    }

    /** The 7 days up to [end]: steps a day (bars), the average over the days with steps, totals and averages. */
    fun week(days: List<DayRec>, end: LocalDate): Poster {
        val dates = (6 downTo 0).map { end.minusDays(it.toLong()) }
        val by = days.associateBy { it.date }
        val steps = dates.map { by[it]?.steps }
        val have = steps.filterNotNull()
        val avg = if (have.isEmpty()) null else have.sum() / have.size
        val dist = dates.mapNotNull { by[it]?.distM }.takeIf { it.isNotEmpty() }?.sum()
        val rests = dates.mapNotNull { by[it]?.rest }
        val sleeps = dates.mapNotNull { by[it]?.night?.asleep }
        val stats = listOfNotNull(
            have.takeIf { it.isNotEmpty() }?.let { "Total" to "${Fmt.count(it.sum())} steps" },
            dist?.let { "Distance" to Fmt.dist(it) },
            rests.takeIf { it.isNotEmpty() }?.let { "Resting, average" to Fmt.bpm(it.average()) },
            sleeps.takeIf { it.isNotEmpty() }?.let { "Sleep, average" to Fmt.dur(it.average().roundToInt()) },
        )
        val chart = if (have.isEmpty()) null else PosterBars(steps.map { it?.toFloat() }, dates.map { Fmt.weekday(it) }, GOAL_STEPS.toFloat(), "Steps a day · line = ${Fmt.count(GOAL_STEPS)}")
        return Poster(
            CardKind.WEEK, "Last 7 days · ${Fmt.dayMonth(dates.first())} to ${Fmt.dayMonth(end)}",
            avg?.let { Fmt.count(it) } ?: DASH, "", if (avg != null) "steps a day (${have.size} of 7 days)" else "steps a day: none kept",
            stats, chart, FOOT_WEEK,
            empty = if (have.isEmpty() && stats.isEmpty()) "No days kept for this week yet." else null,
            file = "airlive-week-$end",
        )
    }

    /** A recorded workout: distance, time, pace, average and highest heart rate, the route's shape in heart zones. */
    fun workout(m: SessionMeta, pts: List<Pt>, z: Zones?, zone: ZoneId, type: String = "Recording"): Poster {
        val st = if (pts.size >= 2) TrackMath.stats(pts) else null
        val metres = st?.distanceM ?: m.metres
        val secs = st?.elapsedS ?: ((m.end - m.start) / 1000)
        val moving = st?.movingS ?: secs
        val t = Instant.ofEpochMilli(m.start).atZone(zone)
        val stats = listOfNotNull(
            "Time" to TrackMath.clock(secs),
            if (metres >= 100 && moving > 0) "Pace" to Fmt.pace(moving / (metres / 1000)) else null,
            st?.avgBpm?.let { "Heart, average" to Fmt.bpm(it) },
            st?.maxBpm?.let { "Heart, highest" to Fmt.bpm(it) },
        )
        return Poster(
            CardKind.WORKOUT, "$type · ${dayWords(t.toLocalDate())} ${Fmt.clock(t.toLocalTime())}",
            String.format(Locale.US, "%.2f", metres / 1000), "km", "recorded with this phone's GPS",
            stats, route(pts, z), FOOT_WORKOUT,
            empty = if (pts.size < 2) "This recording kept no route points." else null,
            file = "airlive-workout-${t.toLocalDate()}-${String.format(Locale.US, "%02d%02d", t.hour, t.minute)}",
        )
    }

    /** The route's shape, north up, the longer side filling 0..1 (an equirectangular projection at the route's middle). */
    fun route(pts: List<Pt>, z: Zones?): PosterRoute? {
        if (pts.size < 2) return null
        val lat0 = (pts.minOf { it.lat } + pts.maxOf { it.lat }) / 2
        val k = cos(lat0 * PI / 180)
        val xs = pts.map { it.lon * k }
        val ys = pts.map { -it.lat }
        val x0 = xs.min(); val y0 = ys.min()
        val span = max(xs.max() - x0, ys.max() - y0).takeIf { it > 0 } ?: return null
        val xy = FloatArray(pts.size * 2)
        pts.indices.forEach { i -> xy[2 * i] = ((xs[i] - x0) / span).toFloat(); xy[2 * i + 1] = ((ys[i] - y0) / span).toFloat() }
        val zones = IntArray(pts.size) { i -> pts[i].bpm?.let { b -> z?.zoneOf(b) } ?: -1 }
        return PosterRoute(xy, zones, "Route · coloured by heart zone")
    }

    const val FOOT_DAY = "Steps, sleep and heart rate from my band · made on my phone with Air Live"
    const val FOOT_WEEK = "From my band's days · made on my phone with Air Live"
    const val FOOT_WORKOUT = "GPS from my phone, heart rate from my band · made with Air Live"
}

// ---------------------------------------------------------------- drawing

object PosterDraw {
    const val W = 1080
    const val H = 1350

    class Fonts(val regular: Typeface, val medium: Typeface, val semi: Typeface, val display: Typeface) {
        companion object {
            fun of(ctx: Context): Fonts {
                fun f(id: Int, fallback: Typeface) = try { ResourcesCompat.getFont(ctx, id) ?: fallback } catch (_: Exception) { fallback }
                return Fonts(f(R.font.inter_regular, Typeface.DEFAULT), f(R.font.inter_medium, Typeface.DEFAULT), f(R.font.inter_semibold, Typeface.DEFAULT_BOLD),
                    f(R.font.inter_display_semibold, Typeface.DEFAULT_BOLD))
            }
        }
    }

    private fun a(c: androidx.compose.ui.graphics.Color, alpha: Float = 1f): Int = c.copy(alpha = c.alpha * alpha).toArgb()

    /** Draws [p] at 1080 x 1350 units: [textAlpha] fades the words in, [chartFrac] draws the chart in (1 = all). */
    fun draw(c: Canvas, p: Poster, dark: Boolean, f: Fonts, textAlpha: Float = 1f, chartFrac: Float = 1f) {
        val air = if (dark) DarkAir else LightAir
        c.drawColor(a(air.bg))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(s: String, x: Float, y: Float, size: Float, face: Typeface, color: Int, align: Paint.Align = Paint.Align.LEFT, maxW: Float = 920f) {
            paint.reset(); paint.isAntiAlias = true
            paint.typeface = face; paint.textSize = size; paint.color = color; paint.textAlign = align
            var t = s
            if (paint.measureText(t) > maxW) { while (t.length > 1 && paint.measureText("$t…") > maxW) t = t.dropLast(1); t = "$t…" }
            c.drawText(t, x, y, paint)
        }
        val m = 80f
        // top: the name and what the card is
        text("Air Live", m, 132f, 40f, f.semi, a(air.accent, textAlpha), maxW = 260f)
        text(p.kicker, W - m, 132f, 36f, f.medium, a(air.text2, textAlpha), Paint.Align.RIGHT, maxW = 640f)
        // the big number and its unit (shrunk to fit the width)
        paint.reset(); paint.isAntiAlias = true; paint.typeface = f.display
        var size = 230f
        paint.textSize = size
        val unitW = if (p.unit.isEmpty()) 0f else Paint().apply { typeface = f.semi; textSize = 72f }.measureText(" " + p.unit)
        while (size > 90f && paint.measureText(p.big) + unitW > W - 2 * m) { size -= 10f; paint.textSize = size }
        val bigW = paint.measureText(p.big)
        text(p.big, m, 420f, size, f.display, a(air.text, textAlpha), maxW = W.toFloat())
        if (p.unit.isNotEmpty()) text(p.unit, m + bigW + 18f, 420f, 72f, f.semi, a(air.text2, textAlpha), maxW = 400f)
        text(p.bigLabel, m, 490f, 40f, f.regular, a(air.text2, textAlpha))
        // the stats, two by two
        paint.reset(); paint.color = a(air.divider, textAlpha)
        c.drawRect(m, 548f, W - m, 550f, paint)
        p.stats.take(4).forEachIndexed { i, (label, value) ->
            val x = if (i % 2 == 0) m else W / 2f + 20f
            val y = if (i < 2) 628f else 790f
            text(label, x, y, 34f, f.regular, a(air.text2, textAlpha), maxW = 440f)
            text(value, x, y + 74f, 62f, f.semi, a(air.text, textAlpha), maxW = 440f)
        }
        // the chart panel
        val panel = RectF(m, 920f, W - m, 1206f)
        paint.reset(); paint.isAntiAlias = true; paint.color = a(air.surface)
        c.drawRoundRect(panel, 32f, 32f, paint)
        val plot = RectF(panel.left + 40f, panel.top + 86f, panel.right - 40f, panel.bottom - 64f)
        when (val ch = p.chart) {
            is PosterLine -> { text(ch.label, panel.left + 40f, panel.top + 56f, 32f, f.medium, a(air.text2, textAlpha), maxW = 840f); line(c, ch, plot, air, f, chartFrac, textAlpha) }
            is PosterBars -> { text(ch.label, panel.left + 40f, panel.top + 56f, 32f, f.medium, a(air.text2, textAlpha), maxW = 840f); bars(c, ch, plot, air, f, chartFrac, textAlpha) }
            is PosterRoute -> { text(ch.label, panel.left + 40f, panel.top + 56f, 32f, f.medium, a(air.text2, textAlpha), maxW = 840f); route(c, ch, RectF(plot.left, panel.top + 80f, plot.right, panel.bottom - 22f), air, chartFrac) }
            null -> text(p.empty ?: "No chart for this card", panel.centerX(), panel.centerY() + 12f, 34f, f.regular, a(air.text2, textAlpha), Paint.Align.CENTER, maxW = 820f)
        }
        // the source line: one line, or two split at its " · " when it would not fit (never cut short)
        paint.reset(); paint.typeface = f.regular; paint.textSize = 30f
        val cut = p.foot.indexOf(" · ")
        if (paint.measureText(p.foot) > W - 2 * m && cut > 0) {
            text(p.foot.substring(0, cut), m, 1262f, 30f, f.regular, a(air.text2, textAlpha), maxW = W - 2 * m)
            text(p.foot.substring(cut + 3), m, 1304f, 30f, f.regular, a(air.text2, textAlpha), maxW = W - 2 * m)
        } else text(p.foot, m, 1282f, 30f, f.regular, a(air.text2, textAlpha), maxW = W - 2 * m)
    }

    private fun line(c: Canvas, ch: PosterLine, r: RectF, air: AirColors, f: Fonts, frac: Float, ta: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val span = (ch.hi - ch.lo).coerceAtLeast(1f)
        fun y(v: Float) = r.bottom - (v - ch.lo) / span * r.height()
        // zone floors as faint lines with the zone colour (zone 2 and up)
        ch.floors.forEachIndexed { i, b ->
            if (i == 0 || b <= ch.lo || b >= ch.hi) return@forEachIndexed
            p.color = a(air.z[i.coerceAtMost(air.z.lastIndex)], 0.55f * ta); p.strokeWidth = 2f
            p.pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
            c.drawLine(r.left, y(b), r.right, y(b), p)
        }
        p.pathEffect = null
        val n = ch.v.size
        val upto = (n * frac.coerceIn(0f, 1f)).roundToInt()
        val path = Path()
        var pen = false
        for (i in 0 until upto) {
            val v = ch.v[i]
            if (v.isNaN()) { pen = false; continue }
            val x = r.left + i.toFloat() / (n - 1).coerceAtLeast(1) * r.width()
            if (pen) path.lineTo(x, y(v)) else path.moveTo(x, y(v))
            pen = true
        }
        p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND; p.color = a(air.series)
        c.drawPath(path, p)
        p.style = Paint.Style.FILL; p.textSize = 28f; p.typeface = f.regular; p.color = a(air.text2, ta)
        for ((fx, label) in ch.ticks) {
            p.textAlign = when (fx) { 0f -> Paint.Align.LEFT; 1f -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
            c.drawText(label, r.left + fx * r.width(), r.bottom + 44f, p)
        }
    }

    private fun bars(c: Canvas, ch: PosterBars, r: RectF, air: AirColors, f: Fonts, frac: Float, ta: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val top = max(ch.v.filterNotNull().maxOrNull() ?: 0f, ch.goal ?: 0f).coerceAtLeast(1f) * 1.08f
        val n = ch.v.size
        val slot = r.width() / n
        val e = ease(frac)
        ch.v.forEachIndexed { i, v ->
            val cx = r.left + slot * (i + 0.5f)
            if (v != null && v > 0) {
                val h = v / top * r.height() * e
                p.color = a(if (ch.goal != null && v >= ch.goal) air.good else air.series)
                c.drawRoundRect(RectF(cx - slot * 0.3f, r.bottom - h, cx + slot * 0.3f, r.bottom), 10f, 10f, p)
            } else {
                p.color = a(air.divider)
                c.drawRect(cx - slot * 0.3f, r.bottom - 3f, cx + slot * 0.3f, r.bottom, p)
            }
            p.textSize = 28f; p.typeface = f.regular; p.textAlign = Paint.Align.CENTER; p.color = a(air.text2, ta)
            c.drawText(ch.labels.getOrElse(i) { "" }, cx, r.bottom + 44f, p)
        }
        ch.goal?.let { g ->
            val y = r.bottom - g / top * r.height()
            p.color = a(air.text2, 0.8f * ta); p.strokeWidth = 3f; p.pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
            c.drawLine(r.left, y, r.right, y, p)
        }
    }

    private fun route(c: Canvas, ch: PosterRoute, r: RectF, air: AirColors, frac: Float) {
        val n = ch.zone.size
        if (n < 2) return
        val s = min(r.width(), r.height())
        val ox = r.left + (r.width() - s) / 2
        val oy = r.top + (r.height() - s) / 2
        fun x(i: Int) = ox + ch.xy[2 * i] * s
        fun y(i: Int) = oy + ch.xy[2 * i + 1] * s
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8f; strokeCap = Paint.Cap.ROUND }
        val upto = (1 + (n - 1) * frac.coerceIn(0f, 1f)).roundToInt().coerceIn(1, n)
        for (i in 1 until upto) {
            val zz = ch.zone[i]
            p.color = a(if (zz < 1) air.outline else air.z[(zz - 1).coerceAtMost(air.z.lastIndex)])
            c.drawLine(x(i - 1), y(i - 1), x(i), y(i), p)
        }
        p.style = Paint.Style.FILL
        p.color = a(air.text); c.drawCircle(x(0), y(0), 12f, p)
        if (upto == n) { p.color = a(air.live); c.drawCircle(x(n - 1), y(n - 1), 12f, p) }
    }

    private fun ease(t: Float): Float { val x = t.coerceIn(0f, 1f); return x * x * (3 - 2 * x) }

    fun bitmap(p: Poster, dark: Boolean, f: Fonts, w: Int = W, h: Int = H): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(w.toFloat() / W, h.toFloat() / H)
        draw(c, p, dark, f)
        return b
    }

    fun png(p: Poster, dark: Boolean, f: Fonts): ByteArray {
        val b = bitmap(p, dark, f)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it); b.recycle() }.toByteArray()
    }
}

// ---------------------------------------------------------------- the clip

/** The clip's timeline: 10 s at 30 fps; the words fade in over 0.6 s, the chart draws in over 6 s, then it holds. */
object ClipPlan {
    const val FPS = 30
    const val FRAMES = 300
    fun textAlpha(f: Int): Float = (f / 18f).coerceIn(0f, 1f)
    fun chartFrac(f: Int): Float { val x = ((f - 15) / 180f).coerceIn(0f, 1f); return x * x * (3 - 2 * x) }
    fun ptsUs(f: Int): Long = f * 1_000_000L / FPS
}

/** RGB to YUV 4:2:0 (BT.601, studio range), the encoder's input; pure, tested. */
object Yuv {
    fun y(r: Int, g: Int, b: Int) = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
    fun u(r: Int, g: Int, b: Int) = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
    fun v(r: Int, g: Int, b: Int) = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128

    /** I420: w*h luma, then (w/2)*(h/2) U, then V; chroma from each 2 x 2 block's mean colour. [w] and [h] even. */
    fun i420(argb: IntArray, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h * 3 / 2)
        for (j in 0 until h) for (i in 0 until w) {
            val c = argb[j * w + i]
            out[j * w + i] = y((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF).toByte()
        }
        val cw = w / 2; val chh = h / 2
        val uo = w * h; val vo = uo + cw * chh
        for (j in 0 until chh) for (i in 0 until cw) {
            var r = 0; var g = 0; var b = 0
            for (dy in 0..1) for (dx in 0..1) {
                val c = argb[(2 * j + dy) * w + 2 * i + dx]
                r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF
            }
            r /= 4; g /= 4; b /= 4
            out[uo + j * cw + i] = u(r, g, b).toByte()
            out[vo + j * cw + i] = v(r, g, b).toByte()
        }
        return out
    }

    /** Copies an I420 frame into the codec's input image, whatever its strides (planar or interleaved chroma). */
    fun fill(img: Image, yuv: ByteArray, w: Int, h: Int) {
        val pl = img.planes
        val cw = w / 2; val chh = h / 2
        for ((k, plane) in pl.withIndex().take(3)) {
            val buf = plane.buffer
            val rs = plane.rowStride; val ps = plane.pixelStride
            val pw = if (k == 0) w else cw
            val ph = if (k == 0) h else chh
            val off = when (k) { 0 -> 0; 1 -> w * h; else -> w * h + cw * chh }
            for (j in 0 until ph) {
                if (ps == 1) { buf.position(j * rs); buf.put(yuv, off + j * pw, pw) }
                else for (i in 0 until pw) buf.put(j * rs + i * ps, yuv[off + j * pw + i])
            }
        }
    }
}

/** H11: the 10-second clip, 640 x 800 (4:5, a multiple of 16 each way), H.264 at 30 fps, no sound. */
object ClipEncoder {
    const val W = 640
    const val H = 800

    fun encode(out: File, p: Poster, dark: Boolean, f: PosterDraw.Fonts, progress: (Float) -> Unit) {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, ClipPlan.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        var muxer: MediaMuxer? = null
        var muxing = false
        try {
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp).apply { scale(W.toFloat() / PosterDraw.W, H.toFloat() / PosterDraw.H) }
            val px = IntArray(W * H)
            val info = MediaCodec.BufferInfo()
            var frame = 0
            var inputDone = false
            var outputDone = false
            var track = -1
            var guard = 0
            while (!outputDone && guard++ < 200_000) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        if (frame >= ClipPlan.FRAMES) {
                            codec.queueInputBuffer(i, 0, 0, ClipPlan.ptsUs(frame), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            PosterDraw.draw(cv, p, dark, f, ClipPlan.textAlpha(frame), ClipPlan.chartFrac(frame))
                            bmp.getPixels(px, 0, W, 0, 0, W, H)
                            val img = codec.getInputImage(i) ?: throw IllegalStateException("the video encoder gave no frame buffer")
                            Yuv.fill(img, Yuv.i420(px, W, H), W, H)
                            codec.queueInputBuffer(i, 0, W * H * 3 / 2, ClipPlan.ptsUs(frame), 0)
                            frame++
                            progress(frame.toFloat() / ClipPlan.FRAMES)
                        }
                    }
                }
                var o = codec.dequeueOutputBuffer(info, if (inputDone) 10_000 else 0)
                while (o != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxing = true
                    } else if (o >= 0) {
                        val buf = codec.getOutputBuffer(o)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (buf != null && info.size > 0 && muxing) {
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { outputDone = true; break }
                    }
                    o = codec.dequeueOutputBuffer(info, 0)
                }
            }
            bmp.recycle()
            if (!outputDone) throw IllegalStateException("the video encoder did not finish")
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            try { if (muxing) muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
        }
    }
}
