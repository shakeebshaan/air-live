package app.small.airlive

import android.content.Context
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Air Live 4.14b fork D: X8 zone capture map, on the outside hub ([Out]). A map hex (about 100 m across) is claimed when a GPS
 * fix of a route you recorded falls inside it while the band's heart rate at that fix sat inside your fat-burn band (L7,
 * [BurnBand]). Points come only from the routes Air Live already records (each saved route's fixes, read once, and the fixes
 * of the route recording now, shown as "this route" until it is saved), so nothing samples GPS for it. The hexes are kept in
 * filesDir/capture (private, no backup) and never leave the phone; the map under them is the 3.0 D1 tile map (Tiles.kt).
 * Pure maths here (CaptureTest): the hex grid, the claims, the territory by week.
 */

// ---------------------------------------------------------------- the hex grid

/**
 * One hex: [band] = the whole degree of latitude it is drawn in, [q] and [r] its axial coordinates (pointy-top) in that band's
 * local projection.
 */
data class Hex(val band: Int, val q: Int, val r: Int) {
    val key: String get() = "$band:$q:$r"

    companion object {
        fun parse(k: String): Hex? {
            val p = k.split(':')
            if (p.size != 3) return null
            return try { Hex(p[0].toInt(), p[1].toInt(), p[2].toInt()) } catch (_: NumberFormatException) { null }
        }
    }
}

/**
 * The hex grid: pointy-top hexes [ACROSS_M] across (flat side to flat side) in a local projection per whole degree of latitude:
 * metres north from the band's lower edge, and metres east from longitude 0 at the cosine of the band's middle latitude. So a
 * hex is 100 m across to within 2 % up to 65 degrees north or south (wider east to west near the poles); rows restart at each whole degree of latitude and at longitude 180 (a seam is about 111 km
 * apart north to south). Latitude is held just inside the poles.
 */
object HexGrid {
    const val EARTH_M = 6_371_008.8
    const val ACROSS_M = 100.0
    /** Centre to corner. */
    val SIZE_M: Double = ACROSS_M / sqrt(3.0)
    /** One hex's area in square metres (about 8,660). */
    val AREA_M2: Double = 1.5 * sqrt(3.0) * SIZE_M * SIZE_M
    const val MAX_LAT = 89.999999
    private val S3 = sqrt(3.0)

    fun band(lat: Double): Int = floor(lat.coerceIn(-MAX_LAT, MAX_LAT)).toInt()

    /** Longitude folded into -180 until 180. */
    fun lon180(lon: Double): Double = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** Metres per radian of longitude in a band. */
    private fun east(band: Int): Double = EARTH_M * cos(Math.toRadians(band + 0.5))

    /** A point in its band's projection: (band, metres east, metres north of the band's edge). */
    fun project(lat: Double, lon: Double): Triple<Int, Double, Double> {
        val la = lat.coerceIn(-MAX_LAT, MAX_LAT)
        val b = band(la)
        return Triple(b, east(b) * Math.toRadians(lon180(lon)), EARTH_M * Math.toRadians(la - b))
    }

    /** The hex a point falls in. */
    fun of(lat: Double, lon: Double): Hex {
        val (b, x, y) = project(lat, lon)
        val qf = (S3 / 3 * x - y / 3) / SIZE_M
        val rf = (2.0 / 3 * y) / SIZE_M
        val (q, r) = round(qf, rf)
        return Hex(b, q, r)
    }

    /** Cube rounding of fractional axial coordinates. */
    fun round(qf: Double, rf: Double): Pair<Int, Int> {
        val sf = -qf - rf
        var q = Math.round(qf).toDouble()
        var r = Math.round(rf).toDouble()
        val s = Math.round(sf).toDouble()
        val dq = abs(q - qf)
        val dr = abs(r - rf)
        val ds = abs(s - sf)
        if (dq > dr && dq > ds) q = -r - s else if (dr > ds) r = -q - s
        return q.roundToInt() to r.roundToInt()
    }

    /** Back to (lat, lon); a hex reaching past a pole is drawn up to the pole. */
    private fun toLatLon(band: Int, x: Double, y: Double): Pair<Double, Double> =
        (band + Math.toDegrees(y / EARTH_M)).coerceIn(-90.0, 90.0) to lon180(Math.toDegrees(x / east(band)))

    /** A hex's centre (lat, lon). */
    fun centre(h: Hex): Pair<Double, Double> = toLatLon(h.band, SIZE_M * (S3 * h.q + S3 / 2 * h.r), SIZE_M * 1.5 * h.r)

    /** A hex's six corners (lat, lon), clockwise from the top. */
    fun corners(h: Hex): List<Pair<Double, Double>> {
        val cx = SIZE_M * (S3 * h.q + S3 / 2 * h.r)
        val cy = SIZE_M * 1.5 * h.r
        return (0 until 6).map { k ->
            val a = Math.toRadians(90.0 - 60.0 * k)
            toLatLon(h.band, cx + SIZE_M * cos(a), cy + SIZE_M * sin(a))
        }
    }
}

// ---------------------------------------------------------------- claims

/** One claimed hex: when it was first and last claimed (epoch ms) and how many fixes in your fat-burn band fell in it. */
data class Claim(val key: String, val first: Long, val last: Long, val fixes: Int) {
    fun line(): String = "$key,$first,$last,$fixes"

    companion object {
        fun parse(s: String): Claim? {
            val p = s.trim().split(',')
            if (p.size < 4 || Hex.parse(p[0]) == null) return null
            return try { Claim(p[0], p[1].toLong(), p[2].toLong(), p[3].toInt()) } catch (_: NumberFormatException) { null }
        }
    }
}

/**
 * The territory on a day: [total] hexes, [thisWeek] first claimed this week (from Monday), [weeks] = new hexes per week, the
 * oldest of the last [Capture.WEEKS] first; [best] = the week with the most new hexes ever (its Monday and count), [area] in
 * hectares; [first] = the day of the first claim.
 */
data class Territory(
    val total: Int, val thisWeek: Int, val weeks: List<Pair<LocalDate, Int>>, val best: Pair<LocalDate, Int>?, val areaHa: Double,
    val first: LocalDate?,
)

object Capture {
    /** A fix claims only when its GPS accuracy is this good (the recorder keeps none worse). */
    const val MAX_ACC_M = 50f
    /** Weeks of growth drawn. */
    const val WEEKS = 12

    /** True when [p] can claim: the band's heart rate at it inside [lo]..[hi] and accuracy within [MAX_ACC_M]. */
    fun inBand(p: Pt, lo: Int, hi: Int): Boolean {
        val b = p.bpm ?: return false
        return b in lo..hi && p.acc <= MAX_ACC_M && p.lat in -90.0..90.0 && p.lon in -180.0..180.0
    }

    /** The claims of one route's fixes. */
    fun claims(pts: List<Pt>, lo: Int, hi: Int): Map<String, Claim> {
        val out = HashMap<String, Claim>()
        for (p in pts) {
            if (!inBand(p, lo, hi)) continue
            val k = HexGrid.of(p.lat, p.lon).key
            val c = out[k]
            out[k] = if (c == null) Claim(k, p.t, p.t, 1) else Claim(k, minOf(c.first, p.t), maxOf(c.last, p.t), c.fixes + 1)
        }
        return out
    }

    /** Two sets of claims together (the earliest first claim, the latest last, the fixes added). */
    fun merge(a: Map<String, Claim>, b: Map<String, Claim>): Map<String, Claim> {
        val out = HashMap(a)
        for ((k, c) in b) {
            val o = out[k]
            out[k] = if (o == null) c else Claim(k, minOf(o.first, c.first), maxOf(o.last, c.last), o.fixes + c.fixes)
        }
        return out
    }

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    fun dayOf(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    /** The territory on [today]: totals and new hexes by the week each was first claimed. */
    fun territory(claims: Collection<Claim>, today: LocalDate, zone: ZoneId, weeks: Int = WEEKS): Territory {
        val byWeek = HashMap<LocalDate, Int>()
        var first: LocalDate? = null
        for (c in claims) {
            val d = dayOf(c.first, zone)
            byWeek[monday(d)] = (byWeek[monday(d)] ?: 0) + 1
            if (first == null || d.isBefore(first)) first = d
        }
        val now = monday(today)
        val list = (weeks - 1 downTo 0).map { k -> now.minusWeeks(k.toLong()).let { it to (byWeek[it] ?: 0) } }
        val best = byWeek.entries.filter { it.value > 0 }.maxWithOrNull(compareBy<Map.Entry<LocalDate, Int>> { it.value }.thenBy { it.key })?.let { it.key to it.value }
        return Territory(claims.size, byWeek[now] ?: 0, list, best, claims.size * HexGrid.AREA_M2 / 10_000.0, first)
    }

    fun parse(text: String): Map<String, Claim> = text.lineSequence().mapNotNull { Claim.parse(it) }.associateBy { it.key }

    fun format(m: Map<String, Claim>): String = m.values.sortedBy { it.first }.joinToString("") { it.line() + "\n" }

    fun parseScanned(text: String): Set<Long> = text.lineSequence().mapNotNull { it.trim().toLongOrNull() }.toSet()

    fun formatScanned(s: Set<Long>): String = s.sorted().joinToString("") { "$it\n" }

    /** The L7 fat-burn band in bpm for [age] (null = no age set: nothing can be claimed); [max] = the zones' maximum. */
    fun band(b: BurnBand, age: Int?, max: Int? = null): Pair<Int, Int>? = age?.takeIf { it in 10..100 }?.let { b.lo(it, max) to b.hi(it, max) }

    /** Round 6 C-146: the band HEART shows: from the zones' own maximum (your measured one when it is on), else 220 − age. */
    fun bandOf(s: UiState): Pair<Int, Int>? = band(s.burn.band, s.age, s.zones?.max)

    /** The Games place's line: "42 hexes · 5 new this week"; null = nothing claimed yet. */
    fun line(t: Territory): String? =
        if (t.total == 0) null else "${Fmt.count(t.total)} hex${if (t.total == 1) "" else "es"} claimed · ${t.thisWeek} new this week"

    /** "0.4 ha" / "12 ha". */
    fun haWords(ha: Double): String = if (ha < 10) "${Fmt.num(ha, 1)} ha" else "${Fmt.count(ha)} ha"
}

// ---------------------------------------------------------------- the part

/**
 * What this part draws (OutUi.capture). [claims] = every claimed hex by key; [read] = saved routes read; [waiting] = saved
 * routes not read yet (they are read in the background, newest band setting); [live] = hexes the route recording now has
 * claimed that were not yet yours; [band] = the fat-burn band last used (lo, hi bpm); [needAge] = no age set, so no band.
 */
data class CaptureUi(
    val ready: Boolean = false,
    val claims: Map<String, Claim> = emptyMap(),
    val read: Int = 0,
    val waiting: Int = 0,
    val live: Set<String> = emptySet(),
    val band: Pair<Int, Int>? = null,
    val needAge: Boolean = false,
)

sealed interface CaptureCmd {
    /** Delete all data removed filesDir/capture: drop the live state. */
    data object Cleared : CaptureCmd
    /** Delete the map: every hex goes; the routes saved so far are not read again, so it starts over from the next route. */
    data object Forget : CaptureCmd
}

object CaptureText {
    const val PRIVACY = "Zone capture map (4.14b X8): the map hexes (about 100 m across) your recorded routes crossed while the " +
        "band's heart rate sat in your fat-burn band are kept on this phone in private storage (filesDir/capture: each hex's " +
        "grid key, when it was first and last claimed and how many fixes fell in it, and which saved routes were read) until you " +
        "delete the map or all data. It reads only routes Air Live already records; it adds no GPS sampling. The hexes never leave " +
        "the phone. Only the map tiles under them are fetched, as the 3.0 map always was (OpenStreetMap sees the area shown, " +
        "nothing else), or drawn from your offline map pack."

    const val SCREEN = "Zone capture map"

    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Zone capture map: the map hexes you claimed" to "a map of the hexes claimed on your recorded routes in your fat-burn band",
    )
    val NUMS: List<Num> = listOf(
        Num("x8Hexes", Src.WORKED, listOf("Hexes claimed: map cells about 100 m across"),
            "Not fat burned and not a fitness test: a count of map cells your recorded routes crossed while the band's heart rate sat in your fat-burn band.",
            "A GPS fix can stray tens of metres near tall buildings, wrist heart rate lags on hills and at the start, and a walk you did not record counts nothing.",
            keys = listOf("Your territory")),
    )
}

object CapturePart : OutPart {
    private var dir: File? = null
    private var tracks: File? = null
    @Volatile private var busy = false
    @Volatile private var gen = 0
    @Volatile private var scanned: Set<Long> = emptySet()
    private var lastCheck = 0L

    private fun read(name: String): String = try { dir?.let { File(it, name) }?.takeIf { it.exists() }?.zText() ?: "" } catch (_: Exception) { "" }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    override fun init(app: Context) {
        dir = File(app.filesDir, "capture")
        tracks = File(app.filesDir, "tracks")
        val claims = Capture.parse(read("claims.csv"))
        scanned = Capture.parseScanned(read("scanned.txt"))
        Out.set { it.copy(capture = it.capture.copy(ready = true, claims = claims, read = scanned.size)) }
    }

    /** A fix of the route recording now: a new hex in your fat-burn band shows as "this route" until the route is saved and read. */
    override fun onFix(p: Pt) {
        val s = Out.ui()
        if (!s.recording || LiveGuard.simOn) return
        val (lo, hi) = Capture.bandOf(s) ?: return
        if (!Capture.inBand(p, lo, hi)) return
        val k = HexGrid.of(p.lat, p.lon).key
        val c = Out.state.capture
        if (k in c.claims || k in c.live) return
        Out.set { it.copy(capture = it.capture.copy(live = it.capture.live + k)) }
    }

    /** Every 30 seconds: reads saved routes it has not read yet (off the main thread); drops "this route" once recording stops. */
    override fun onSecond(now: Long, s: UiState) {
        val c = s.out.capture
        if (!s.recording && c.live.isNotEmpty()) Out.set { it.copy(capture = it.capture.copy(live = emptySet())) }
        if (now - lastCheck < 30_000L) return
        lastCheck = now
        val band = Capture.bandOf(s)
        val todo = s.sessions.filter { it.start !in scanned && !(s.recording && it.start == s.trackStart) }
        val needAge = band == null
        if (c.needAge != needAge || c.waiting != todo.size || c.band != band) {
            Out.set { it.copy(capture = it.capture.copy(needAge = needAge, waiting = todo.size, band = band ?: it.capture.band)) }
        }
        if (band == null || todo.isEmpty() || busy) return
        scan(todo, band.first, band.second)
    }

    private fun scan(todo: List<SessionMeta>, lo: Int, hi: Int) {
        val folder = tracks ?: return
        busy = true
        val g = gen
        val t = Thread {
            try {
                var add = emptyMap<String, Claim>()
                val done = HashSet<Long>()
                for (m in todo) {
                    val pts = try { File(folder, m.file).takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty() } catch (_: Exception) { emptyList() }
                    add = Capture.merge(add, Capture.claims(pts, lo, hi))
                    done += m.start
                }
                if (g != gen) return@Thread
                val now = Capture.merge(Out.state.capture.claims, add)
                val sc = scanned + done
                scanned = sc
                write("claims.csv", Capture.format(now))
                write("scanned.txt", Capture.formatScanned(sc))
                Out.set { st -> st.copy(capture = st.capture.copy(claims = now, read = sc.size, waiting = 0)) }
            } catch (_: Exception) {
            } finally {
                busy = false
            }
        }
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Capture) return
        gen++
        // both start the map over: the routes kept now are marked read (their hexes are not claimed again)
        val sessions = Out.ui().sessions.map { it.start }.toSet()
        scanned = sessions
        write("claims.csv", "")
        write("scanned.txt", Capture.formatScanned(sessions))
        Out.set { it.copy(capture = CaptureUi(ready = true, read = sessions.size, needAge = it.capture.needAge, band = it.capture.band)) }
    }
}
