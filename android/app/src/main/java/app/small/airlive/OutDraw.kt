package app.small.airlive

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import java.time.Instant
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * Air Live 4.3, fork SURFACES: the pictures drawn outside the app's screen with android.graphics (widget rings and the
 * zone gauge as small bitmaps, the live wallpaper, the bedside screen saver). CLEAR colours from ClearTheme.kt in both
 * themes, Inter for every word and number, flat, no shadows.
 */
object OutDraw {
    fun air(dark: Boolean): AirColors = if (dark) DarkAir else LightAir

    /** The system's night mode (widgets, the wallpaper and the tile follow the phone, not the app's own setting). */
    fun dark(ctx: Context): Boolean = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** Inter (display = the numbers' cut); the default sans when the font cannot load. */
    fun inter(ctx: Context, display: Boolean = false): Typeface =
        try { ResourcesCompat.getFont(ctx, if (display) R.font.inter_display_semibold else R.font.inter_medium) } catch (_: Exception) { null } ?: Typeface.SANS_SERIF

    private fun c(color: androidx.compose.ui.graphics.Color): Int = color.toArgb()

    private fun stroke(w: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = w; strokeCap = Paint.Cap.ROUND; this.color = color
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color }

    private fun text(size: Float, color: Int, face: Typeface) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; this.color = color; typeface = face; textAlign = Paint.Align.CENTER
    }

    /** The zone colour (1..5), the accent for "below zones", the outline with no reading. */
    fun zoneColor(a: AirColors, zone: Int?): Int = when {
        zone == null -> c(a.outline)
        zone <= 0 -> c(a.accent)
        else -> c(a.z[(zone - 1).coerceIn(0, 4)])
    }

    // ---------------------------------------------------------------- H2 widget pictures

    /** The heart widget's gauge: five zone segments on a 270° arc, the current zone full strength, the rest faint. */
    fun gauge(size: Int, zone: Int?, dark: Boolean): Bitmap {
        val bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawGauge(Canvas(bm), size.toFloat(), zone, dark)
        return bm
    }

    fun drawGauge(cv: Canvas, size: Float, zone: Int?, dark: Boolean) {
        val a = air(dark)
        val sw = size * 0.12f
        val r = RectF(sw / 2 + 1, sw / 2 + 1, size - sw / 2 - 1, size - sw / 2 - 1)
        val gap = 6f
        val seg = (270f - gap * 4) / 5
        for (i in 0 until 5) {
            val on = zone != null && zone == i + 1
            val p = stroke(sw, if (zone == null) c(a.grid) else c(a.z[i])).apply { if (!on) alpha = if (zone == null) 255 else 70 }
            p.strokeCap = Paint.Cap.BUTT
            cv.drawArc(r, 135f + i * (seg + gap), seg, false, p)
        }
    }

    /** The Today widget's rings: steps (accent), zone 2+ minutes (zone 2's colour), sleep (the sleep colour), outside in. */
    fun rings(size: Int, rings: List<SurfText.Ring>, dark: Boolean): Bitmap {
        val bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawRings(Canvas(bm), size.toFloat(), rings, dark)
        return bm
    }

    fun ringColors(a: AirColors): List<Int> = listOf(c(a.accent), c(a.z[1]), c(a.core))

    fun drawRings(cv: Canvas, size: Float, rings: List<SurfText.Ring>, dark: Boolean) {
        val a = air(dark)
        val cols = ringColors(a)
        val sw = size * 0.1f
        rings.take(3).forEachIndexed { i, ring ->
            val inset = sw / 2 + 1 + i * (sw + size * 0.035f)
            val r = RectF(inset, inset, size - inset, size - inset)
            cv.drawArc(r, 0f, 360f, false, stroke(sw, c(a.surface2)))
            val f = ring.frac ?: return@forEachIndexed
            val sweep = 360f * f.coerceIn(0f, 1f)
            if (sweep > 0.5f) cv.drawArc(r, -90f, sweep, false, stroke(sw, cols[i]))
        }
    }

    // ---------------------------------------------------------------- H3 live wallpaper

    /** C-19: the pulse's Paints, kept by the caller (the wallpaper keeps one set: no new Paint each frame). */
    class PulsePaints {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        val unit = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    }

    /** Pulse: a ring that swells and brightens with each beat (level 1 at the beat, [PulseShape.IDLE] at rest). */
    fun pulse(cv: Canvas, w: Float, h: Float, level: Float, heart: SurfText.Heart, dark: Boolean, num: Typeface, body: Typeface, p: PulsePaints = PulsePaints()) {
        val a = air(dark)
        cv.drawColor(c(a.bg))
        val cx = w / 2
        val cy = h * 0.4f
        val base = min(w, h) * 0.26f
        val col = zoneColor(a, heart.zone)
        val r = base * (1f + 0.06f * (level - PulseShape.IDLE) / (1 - PulseShape.IDLE))
        p.fill.color = col; p.fill.alpha = (20 + 50 * level).toInt().coerceIn(0, 255)
        cv.drawCircle(cx, cy, r, p.fill)
        p.ring.color = col; p.ring.strokeWidth = min(w, h) * 0.018f; p.ring.alpha = (120 + 135 * level).toInt().coerceIn(0, 255)
        cv.drawCircle(cx, cy, r, p.ring)
        p.big.textSize = base * 0.62f; p.big.color = c(a.text); p.big.typeface = num
        cv.drawText(heart.big, cx, cy + p.big.textSize * 0.36f, p.big)
        p.unit.textSize = base * 0.15f; p.unit.color = c(a.text2); p.unit.typeface = body
        if (heart.big != "–") cv.drawText("bpm", cx, cy + p.big.textSize * 0.36f + p.unit.textSize * 1.5f, p.unit)
        p.line.textSize = min(w, h) * 0.04f; p.line.color = c(a.text2); p.line.typeface = body
        cv.drawText(fit(heart.line, p.line, w * 0.86f), cx, cy + r + p.line.textSize * 2.2f, p.line)
    }

    /** Day clock: a 24-hour ring (00 at the top), each hour tinted by its heart zone, last night's sleep on an inner
     *  track, the now hand, the time and today's steps in the middle. */
    fun dayClock(cv: Canvas, w: Float, h: Float, s: LiveSnap, now: Long, zone: ZoneId, dark: Boolean, num: Typeface, body: Typeface) {
        val a = air(dark)
        cv.drawColor(c(a.bg))
        val cx = w / 2
        val cy = h * 0.4f
        val rad = min(w, h) * 0.34f
        val sw = rad * 0.12f
        val ring = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        val today = DayClock.dayOfMs(now, zone) // 5.2 V10 (B11): the day you lived
        val sameDay = s.day(zone) == today
        for (hr in 0 until 24) {
            val z = if (sameDay) s.hours[hr] else -1
            // no minutes: the faint grid; below zone 1: the outline grey; zones 1-5: their colours
            val p = stroke(sw, when { z < 0 -> c(a.grid); z == 0 -> c(a.outline); else -> zoneColor(a, z) }).apply { strokeCap = Paint.Cap.BUTT }
            cv.drawArc(ring, -90f + hr * 15f + 0.8f, 13.4f, false, p)
        }
        // sleep on the inner track
        val inner = rad - sw * 1.6f
        val ir = RectF(cx - inner, cy - inner, cx + inner, cy + inner)
        cv.drawArc(ir, 0f, 360f, false, stroke(sw * 0.45f, c(a.surface2)))
        if (sameDay && s.sleepFrom != null && s.sleepTo != null && s.sleepTo > s.sleepFrom) {
            val m0 = minuteOf(s.sleepFrom, zone)
            val span = ((s.sleepTo - s.sleepFrom) / 60_000f).coerceAtMost(24 * 60f)
            cv.drawArc(ir, -90f + m0 * 0.25f, span * 0.25f, false, stroke(sw * 0.45f, c(a.core)))
        }
        // hour ticks at 00, 06, 12, 18
        val tick = text(sw * 0.9f, c(a.text2), body)
        listOf(0, 6, 12, 18).forEach { hr ->
            val ang = Math.toRadians((-90 + hr * 15).toDouble())
            val tr = rad + sw * 1.6f
            cv.drawText(String.format(java.util.Locale.US, "%02d", hr), cx + (tr * cos(ang)).toFloat(), cy + (tr * sin(ang)).toFloat() + tick.textSize * 0.35f, tick)
        }
        // the now hand
        val nm = minuteOf(now, zone)
        val ang = Math.toRadians((-90 + nm * 0.25).toDouble())
        val hx = cx + ((rad + sw * 0.7f) * cos(ang)).toFloat()
        val hy = cy + ((rad + sw * 0.7f) * sin(ang)).toFloat()
        val inx = cx + ((rad - sw * 0.7f) * cos(ang)).toFloat()
        val iny = cy + ((rad - sw * 0.7f) * sin(ang)).toFloat()
        cv.drawLine(inx, iny, hx, hy, stroke(sw * 0.3f, c(a.text)))
        val big = text(rad * 0.42f, c(a.text), num)
        cv.drawText(SurfText.clock(now, zone), cx, cy + big.textSize * 0.2f, big)
        val small = text(rad * 0.12f, c(a.text2), body)
        val steps = s.steps?.takeIf { sameDay || s.stepsAt != null }?.let { "${Fmt.count(it)} steps" } ?: "Steps after your band syncs"
        cv.drawText(fit(steps, small, rad * 1.4f), cx, cy + big.textSize * 0.2f + small.textSize * 1.8f, small)
    }

    private fun minuteOf(ms: Long, zone: ZoneId): Int = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }

    // ---------------------------------------------------------------- H5 bedside screen saver

    /** Deep red on black, dim: the clock, the heart line and the night so far, moved by [shift] px against burn-in. */
    fun bedside(cv: Canvas, w: Float, h: Float, clock: String, heart: String, night: String, shift: Pair<Int, Int>, num: Typeface, body: Typeface) {
        cv.drawColor(BED_BG)
        val cx = w / 2 + shift.first
        val cy = h * 0.42f + shift.second
        val big = text(min(w, h) * 0.26f, BED_CLOCK, num)
        cv.drawText(clock, cx, cy, big)
        val mid = text(min(w, h) * 0.075f, BED_HEART, num)
        cv.drawText(heart, cx, cy + mid.textSize * 2.0f, mid)
        val small = text(min(w, h) * 0.042f, BED_NIGHT, body)
        cv.drawText(fit(night, small, w * 0.9f), cx, cy + mid.textSize * 2.0f + small.textSize * 2.2f, small)
    }

    /** Dim reds that keep night vision (no blue light): the clock brightest, the rest dimmer. */
    const val BED_BG = 0xFF000000.toInt()
    const val BED_CLOCK = 0xFF9A1C14.toInt()
    const val BED_HEART = 0xFF7A1610.toInt()
    const val BED_NIGHT = 0xFF5E120D.toInt()

    /** Shorten [s] with "…" until it fits [maxW]. */
    fun fit(s: String, p: Paint, maxW: Float): String {
        if (p.measureText(s) <= maxW) return s
        var t = s
        while (t.length > 1 && p.measureText("$t…") > maxW) t = t.dropLast(1)
        return "$t…"
    }
}
