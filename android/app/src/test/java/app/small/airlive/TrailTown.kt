package app.small.airlive

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/*
 * 5.1 TRAILS renders: a made-up town in open sea (no real place, street or route) drawn in the offline map's style, and
 * made-up trails on its streets from March to the sample day (Sun 6 Dec, 19:30): weekday commutes by car with walks at
 * both ends, lunch walks, evening runs and walks, Saturday rides out of town, Sunday walks in the park; about one day in
 * ten not recorded. Heart rates are made up by way of moving.
 */
internal object TrailTown {
    val zone: ZoneId = Sample34.zone
    val today: LocalDate = Sample31.today
    val nowMs: Long = Sample.now.toEpochMilli()
    private const val LAT0 = -8.40
    private const val LON0 = -27.30
    private const val DLAT = 0.0011
    private const val DLON = 0.0012
    private const val NI = 14
    private const val NJ = 18

    fun lat(i: Int) = LAT0 + i * DLAT
    fun lon(j: Int) = LON0 + j * DLON
    val home = lat(-3) to lon(-6)
    val work = lat(5) to lon(9)
    val named = listOf(Place(1, home.first, home.second, PlaceKind.HOME), Place(2, work.first, work.second, PlaceKind.WORK))

    /** A repeatable noise in 0..1. */
    private fun noise(k: Int): Double { val x = sin(k * 12.9898) * 43758.5453; return x - kotlin.math.floor(x) }

    // ------------------------------------------------------------ the map: the town's streets as offline-map tiles

    /** One 256 px tile of the town at (z, x, y), in the offline map's light style (the app's dark filter turns it to night). */
    fun tile(z: Int, x: Int, y: Int): ImageBitmap {
        val img = ImageBitmap(256, 256)
        val c = Canvas(img)
        val p = Paint()
        val k = 2.0.pow(z)
        fun px(lo: Double) = (Mercator.x(lo, 0.0) * k - x * 256).toFloat()
        fun py(la: Double) = (Mercator.y(la, 0.0) * k - y * 256).toFloat()
        p.color = Color(0xFFF2EFE9); c.drawRect(0f, 0f, 256f, 256f, p)
        // the sea around the town, a river across it, two parks
        p.color = Color(0xFFAAD3DF)
        val sea = Path().apply {
            moveTo(-2000f, -2000f); lineTo(2256f, -2000f); lineTo(2256f, 2256f); lineTo(-2000f, 2256f); close()
            moveTo(px(lon(-NJ - 2)), py(lat(NI + 2))); lineTo(px(lon(NJ + 2)), py(lat(NI + 2))); lineTo(px(lon(NJ + 2)), py(lat(-NI - 2))); lineTo(px(lon(-NJ - 2)), py(lat(-NI - 2))); close()
        }
        sea.fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
        c.drawPath(sea, p)
        val river = Path().apply {
            moveTo(px(lon(-NJ - 2)), py(lat(1) + 0.00035)); lineTo(px(lon(NJ + 2)), py(lat(2) + 0.00035))
            lineTo(px(lon(NJ + 2)), py(lat(2) - 0.00020)); lineTo(px(lon(-NJ - 2)), py(lat(1) - 0.00020)); close()
        }
        c.drawPath(river, p)
        p.color = Color(0xFFC8FACC)
        c.drawRect(px(lon(-12)), py(lat(-6)), px(lon(-8)), py(lat(-9)), p)
        c.drawRect(px(lon(3)), py(lat(10)), px(lon(7)), py(lat(7)), p)
        // streets: a grey casing under a white fill, as an offline map draws them (the night filter turns the casing into a
        // dim outline); side streets only from zoom 15, as a real map leaves them out further out
        val zw = (z - 12).coerceIn(0, 5).toFloat()
        fun street(a: Pair<Double, Double>, b: Pair<Double, Double>, big: Boolean) {
            if (!big && z < 15) return
            val w = (if (big) 2.0f else 1.0f) * (1f + zw * 0.6f)
            p.strokeCap = StrokeCap.Round
            p.color = Color(if (big) 0xFF8C8C8C else 0xFFB4B4B4); p.strokeWidth = w + 1.6f
            c.drawLine(Offset(px(a.second), py(a.first)), Offset(px(b.second), py(b.first)), p)
            p.color = Color.White; p.strokeWidth = w
            c.drawLine(Offset(px(a.second), py(a.first)), Offset(px(b.second), py(b.first)), p)
        }
        for (i in -NI..NI) street(lat(i) to lon(-NJ), lat(i) to lon(NJ), i % 5 == 0)
        for (j in -NJ..NJ) street(lat(-NI) to lon(j), lat(NI) to lon(j), j % 6 == 0)
        street(lat(-NI) to lon(-NJ), lat(NI) to lon(NJ), true)
        return img
    }

    /** The made-up offline pack over the town (drawn at once, as a render needs). */
    class Pack : PackTiles {
        override val id = "town"
        override val box = PackBox(LAT0 - 0.03, LON0 - 0.04, LAT0 + 0.03, LON0 + 0.04)
        override val instant = true
        override fun render(z: Int, x: Int, y: Int): ImageBitmap = tile(z, x, y)
    }

    // ------------------------------------------------------------ the trails

    private class Gen(val day: LocalDate, val step: Int) {
        val pts = ArrayList<Pt>()
        val marks = ArrayList<DoingMark>()
        var t = day.atStartOfDay(zone).toInstant().toEpochMilli()
        var k = day.toEpochDay().toInt() * 1000

        fun at(h: Int, m: Int) { t = day.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 60 + m) * 60_000L }

        /** Along the grid from node [a] to node [b] (rows first or columns first), at [mps], heart by way of moving. */
        fun go(a: Pair<Int, Int>, b: Pair<Int, Int>, mode: Doing, mps: Double, rowsFirst: Boolean, hr: (Double) -> Int?) {
            marks += DoingMark(t, mode, 'g')
            val corner = if (rowsFirst) b.first to a.second else a.first to b.second
            val legs = listOf(a to corner, corner to b)
            var f = 0.0
            val total = legs.sumOf { (p, q) -> TrackMath.dist(lat(p.first), lon(p.second), lat(q.first), lon(q.second)) }.coerceAtLeast(1.0)
            for ((p, q) in legs) {
                val la0 = lat(p.first); val lo0 = lon(p.second); val la1 = lat(q.first); val lo1 = lon(q.second)
                val d = TrackMath.dist(la0, lo0, la1, lo1)
                val n = (d / (mps * step)).toInt().coerceAtLeast(1)
                for (s in 0 until n) {
                    val g = s.toDouble() / n
                    val jit = (noise(k++) - 0.5) * 0.00003
                    f += d / n / total
                    pts += Pt(t, la0 + (la1 - la0) * g + jit, lo0 + (lo1 - lo0) * g + jit, 6f, null, mps.toFloat(), hr(f))
                    t += step * 1000L
                }
            }
            pts += Pt(t, lat(b.first), lon(b.second), 6f, null, mps.toFloat(), hr(1.0))
            t += 60_000
            marks += DoingMark(t, Doing.STILL, 'g')
        }

        /** A loop round the block square of half-size [r] nodes from [c]. */
        fun loop(c: Pair<Int, Int>, r: Int, mode: Doing, mps: Double, hr: (Double) -> Int?) {
            val a = c.first - r to c.second - r
            val b = c.first + r to c.second + r
            go(c, a, mode, mps, true, hr)
            go(a, b.first to a.second, mode, mps, true, hr)
            go(b.first to a.second, b, mode, mps, false, hr)
            go(b, c, mode, mps, false, hr)
        }
    }

    private val HOME_N = -3 to -6
    private val WORK_N = 5 to 9
    private val CORNER = -3 to -2

    private fun walkHr(seed: Int): (Double) -> Int? = { f -> (114 + 16 * sin(f * 9 + seed) + 6 * noise((f * 977).toInt() + seed)).toInt() }
    private fun runHr(seed: Int): (Double) -> Int? = { f -> (128 + 44 * kotlin.math.min(1.0, f * 4) - 6 * cos(f * 13 + seed)).toInt().coerceAtMost(181) }
    private fun bikeHr(seed: Int): (Double) -> Int? = { f -> (134 + 28 * sin(f * 5 + seed) + 10 * noise((f * 331).toInt() + seed)).toInt() }
    private val carHr: (Double) -> Int? = { f -> if (f < 0.5) 82 else null }

    /** One made-up day of trail (null = not recorded that day). */
    fun day(d: LocalDate, firstWeek: Boolean = false): DayTrail? {
        val e = d.toEpochDay().toInt()
        if (!firstWeek && noise(e * 7 + 3) < 0.10 && d != today) return null
        val g = Gen(d, if (d.isBefore(today.minusDays(60))) 10 else 5)
        val wd = d.dayOfWeek
        val upto = if (d == today) nowMs else Long.MAX_VALUE
        when (wd) {
            DayOfWeek.SATURDAY -> {
                g.at(9, 20)
                val far = (if (noise(e) < 0.5) NI else -NI) to (if (noise(e + 1) < 0.5) NJ else -NJ + 2)
                g.go(HOME_N, far, Doing.BIKE, 5.6, noise(e + 2) < 0.5, bikeHr(e))
                g.go(far, HOME_N, Doing.BIKE, 5.2, noise(e + 3) < 0.5, bikeHr(e + 9))
            }
            DayOfWeek.SUNDAY -> {
                g.at(10, 5)
                g.go(HOME_N, -8 to -10, Doing.WALK, 1.35, true, walkHr(e))
                g.loop(-8 to -10, 2 + (e % 2), Doing.WALK, 1.35, walkHr(e + 4))
                g.go(-8 to -10, HOME_N, Doing.WALK, 1.35, false, walkHr(e + 8))
                if (e % 3 == 0) { g.at(17, 40); g.loop(HOME_N, 3, Doing.RUN, 3.1, runHr(e)) }
            }
            else -> {
                g.at(8, 5 + (e % 9))
                g.go(HOME_N, CORNER, Doing.WALK, 1.4, true, walkHr(e))
                g.go(CORNER, WORK_N, Doing.VEHICLE, 9.5, e % 2 == 0, carHr)
                g.at(12, 35)
                g.loop(WORK_N, 2, Doing.WALK, 1.35, walkHr(e + 2))
                g.at(17, 45 + (e % 7))
                g.go(WORK_N, CORNER, Doing.VEHICLE, 9.0, e % 2 == 1, carHr)
                g.go(CORNER, HOME_N, Doing.WALK, 1.4, false, walkHr(e + 5))
                g.at(18, 40)
                if (wd == DayOfWeek.MONDAY || wd == DayOfWeek.WEDNESDAY || wd == DayOfWeek.FRIDAY) g.loop(HOME_N, 4 + (e % 3), Doing.RUN, 3.0, runHr(e))
                else g.loop(HOME_N, 2, Doing.WALK, 1.4, walkHr(e + 7))
            }
        }
        val pts = g.pts.filter { it.t <= upto }
        val marks = g.marks.filter { it.t <= upto }
        if (pts.size < 2) return null
        return TrailMath.day(d, pts, marks, null, zone)
    }

    private val from = LocalDate.of(2026, 3, 2)

    /** Every made-up day, worked out once. */
    val bases: Map<LocalDate, DayBase> by lazy {
        val out = LinkedHashMap<LocalDate, DayBase>()
        var d = from
        while (!d.isAfter(today)) {
            day(d)?.let { t -> out[d] = DayBase.of(t, PlaceMath.stays(t, zone, if (d == today) nowMs else Long.MAX_VALUE), Sample34.zones) }
            d = d.plusDays(1)
        }
        out
    }

    /** The first week: only the last two days have a trail (the trail switched on on Saturday). */
    val firstWeekBases: Map<LocalDate, DayBase> by lazy {
        listOf(today.minusDays(1), today).associateWith { d -> day(d, firstWeek = true)!!.let { t -> DayBase.of(t, PlaceMath.stays(t, zone, if (d == today) nowMs else Long.MAX_VALUE), Sample34.zones) } }
    }

    /** The view TRAILS shows for [range] holding [ref], as the trail controller works it out. */
    fun view(range: TrailRange, ref: LocalDate = today, src: Map<LocalDate, DayBase> = bases): RangeView {
        val first = src.keys.minOrNull()
        val p = TrailRanges.period(range, ref, first, today)
        val cmp = TrailRanges.compare(p, today, nowMs, zone)
        val before = HashSet<Long>()
        src.values.filter { it.date.isBefore(p.from) }.forEach { before += it.cells.keys }
        val v = RangeMath.view(p, today, src.values.filter { p.has(it.date) }, src.values.toList(), cmp, home, before, src.keys.minOrNull()) { d -> src[d]?.walk == true }
        if (range != TrailRange.DAY) return v
        val full = (if (src === bases) day(p.from) else day(p.from, firstWeek = true)) ?: return v
        return v.withFull(full)
    }

    /** The sample app state with TRAILS on [range] (the full sample's other cards stay as they are). */
    fun state(range: TrailRange, colour: TrailColour = TrailColour.ZONE, ref: LocalDate = today, firstWeek: Boolean = false, rooms: RoomsUi = RoomsUi()): UiState {
        val src = if (firstWeek) firstWeekBases else bases
        val v = view(range, ref, src)
        val wk = view(TrailRange.WEEK, today, src)
        val base = RedSample.full
        return base.copy(
            lat = home.first, lon = home.second, noMap = false,
            trail = TrailUi(
                cfg = TrailCfg(on = true), allowed = true, bgAllowed = true, named = named, range = range, ref = ref, colour = colour,
                view = v, week = wk, first = src.keys.minOrNull(), bytes = 3_400_000L, rooms = rooms,
            ),
        )
    }
}
